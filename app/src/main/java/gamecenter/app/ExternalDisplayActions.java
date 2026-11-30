package gamecenter.app;

import android.os.Process;
import android.hardware.display.DisplayManager;
import android.view.Display;
import gamecenter.core.CorePolicy;
import gamecenter.core.SystemObservation;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** Fixed operations only, always scoped to a freshly observed physical HDMI. */
final class ExternalDisplayActions {
    private static final String STAGE="jr.brian.home/jr.brian.jarnfe.shell.JarnStageActivity";
    private ExternalDisplayActions() {}
    static float preferredRate(Display d){
        float best=0;
        for(Display.Mode m:d.getSupportedModes()){
            float rate=m.getRefreshRate();
            if(m.getPhysicalWidth()==1920&&m.getPhysicalHeight()==1080&&CorePolicy.near60(rate)
                &&(best==0||Math.abs(rate-60f)<Math.abs(best-60f)))best=rate;
        }
        return best;
    }
    static void preferPhysicalMode(DisplayManager manager,CorePolicy.Snapshot expected,DisplayResourceJournal journal) throws Exception {
        if(Process.myUid()!=0||manager==null||!CorePolicy.physicalModeEligible(expected))
            throw new SecurityException("physical mode precondition");
        var target=new SystemObservation.Hdmi(expected.hdmi().id(),expected.hdmi().uniqueId());
        String d=Integer.toString(target.id());
        var identity=new SystemObservation.Displays(true,target);
        if(!identity.equals(SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY)))
            ||!SystemObservation.safePhysicalModeTarget(SystemProbe.read(SystemProbe.Query.ACTIVITY),target.id(),expected.frontend()))
            throw new IllegalStateException("HDMI or activity changed");
        Display display=manager.getDisplay(target.id());
        if(display==null||!display.isValid())throw new IllegalStateException("HDMI disappeared");
        float rate=preferredRate(display);
        if(!CorePolicy.near60(rate))throw new IllegalStateException("1080p60 not advertised");
        Display.Mode mode=display.getMode();
        if(mode.getPhysicalWidth()==1920&&mode.getPhysicalHeight()==1080&&CorePolicy.near60(mode.getRefreshRate()))return;
        // Explicit per-display preference only. Existing matching preference is not rewritten
        // on logical-ID re-enumeration. Android persists the user preference for this display.
        String prior=run("/system/bin/cmd","display","get-user-preferred-display-mode",d).trim();
        String prefix="User preferred display mode: ";
        if(!prior.startsWith(prefix))throw new IllegalStateException("preferred mode query unavailable");
        String value=prior.substring(prefix.length()).trim();
        if(!value.equals("null")){
            String[] parts=value.split("\\s+");
            if(parts.length!=3)throw new IllegalStateException("preferred mode unknown");
            int width=Integer.parseInt(parts[0]),height=Integer.parseInt(parts[1]);
            float hz=Float.parseFloat(parts[2]);
            if(width==1920&&height==1080&&CorePolicy.near60(hz))return;
        }
        if(!identity.equals(SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY)))
            ||!SystemObservation.safePhysicalModeTarget(SystemProbe.read(SystemProbe.Query.ACTIVITY),target.id(),expected.frontend()))
            throw new IllegalStateException("physical mode target changed");
        Display fresh=manager.getDisplay(target.id());
        if(fresh==null||!fresh.isValid()||Float.compare(rate,preferredRate(fresh))!=0)
            throw new IllegalStateException("supported mode changed");
        journal.apply(target,DisplayResourceJournal.Kind.PREFERRED,value.equals("null")?null:value,
            "1920 1080 "+Float.toString(rate),()->requireSafe(target,expected.frontend()));
    }
    static void perform(CorePolicy.Action action,CorePolicy.Snapshot expected) throws Exception {
        perform(action,expected,null);
    }
    static void requireSafe(SystemObservation.Hdmi target,CorePolicy.Frontend front) throws Exception {
        var identity=new SystemObservation.Displays(true,target);
        if(Process.myUid()!=0||!identity.equals(SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY)))
            ||!SystemObservation.safePhysicalModeTarget(SystemProbe.read(SystemProbe.Query.ACTIVITY),target.id(),front))
            throw new IllegalStateException("display or protected task changed");
    }
    static void perform(CorePolicy.Action action,CorePolicy.Snapshot expected,DisplayResourceJournal journal) throws Exception {
        if(Process.myUid()!=0||expected.hdmi()==null||!expected.unlocked())
            throw new SecurityException("root and unlocked HDMI required");
        int id=expected.hdmi().id();
        var target=new SystemObservation.Hdmi(id,expected.hdmi().uniqueId());
        var before=SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY));
        if(!before.known()||!target.equals(before.target()))throw new IllegalStateException("display changed");
        var front=SystemObservation.frontend(SystemProbe.read(SystemProbe.Query.ACTIVITY),id);
        if(front!=expected.frontend())throw new IllegalStateException("foreground changed");
        if(!before.equals(SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY))))
            throw new IllegalStateException("display changed");
        String d=Integer.toString(id);
        switch(action) {
            case APPLY_DISPLAY -> {
                if(expected.hdmi().displayReady()
                    ||front!=CorePolicy.Frontend.DECK)throw new IllegalStateException("display policy precondition");
                if(journal==null)throw new IllegalStateException("display resource journal required");
                String prior=DisplayResourceJournal.readValue(DisplayResourceJournal.Kind.LOGICAL,target.id());
                journal.apply(target,DisplayResourceJournal.Kind.LOGICAL,prior,"1920x1080",()->requireSafe(target,front));
            }
            case RESTORE_LAUNCHER -> {
                var plan=SystemObservation.launcherPlan(SystemProbe.read(SystemProbe.Query.ACTIVITY),id,front);
                if(plan.op()==SystemObservation.LauncherOp.BLOCKED)
                    throw new IllegalStateException("Jarn tasks uncertain or protected");
                // Fresh target and task identity before every individual operation. A new
                // HDMI session may have inherited singleTask activities on an internal display.
                if(!before.equals(SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY)))
                    ||!plan.equals(SystemObservation.launcherPlan(SystemProbe.read(SystemProbe.Query.ACTIVITY),id,front)))
                    throw new IllegalStateException("Jarn task or display changed");
                switch(plan.op()){
                    case MOVE_STAGE, MOVE_DECK -> run("/system/bin/am","display","move-stack",
                        Integer.toString(plan.task()),d);
                    case START_STAGE -> run("/system/bin/am","start","-W","--display",d,"--windowingMode","1","-n",STAGE);
                    case SWITCH_DECK -> run("/system/bin/input","-d",d,"keyevent","99");
                    default -> throw new IllegalStateException("foreground protected");
                }
            }
            case RESTORE_FOCUS -> {
                if(front!=CorePolicy.Frontend.DECK)
                    throw new IllegalStateException("focus repair limited to known Jarn foreground");
                // Explicit repair of the existing Jarn task only. No simulated touch or
                // arbitrary task IDs. The platform's permission checks remain in effect.
                String dump=SystemProbe.read(SystemProbe.Query.ACTIVITY);
                Integer task=SystemObservation.deckTask(dump,id);
                if(task==null)throw new IllegalStateException("Jarn task not confirmed");
                if(!before.equals(SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY)))
                    ||!task.equals(SystemObservation.deckTask(SystemProbe.read(SystemProbe.Query.ACTIVITY),id)))
                    throw new IllegalStateException("focus target changed");
                Class<?> manager=Class.forName("android.app.ActivityTaskManager");
                Object service=manager.getMethod("getService").invoke(null);
                Class.forName("android.app.IActivityTaskManager")
                    .getMethod("setFocusedTask",int.class).invoke(service,task);
            }
            default -> throw new IllegalArgumentException("unsupported action");
        }
    }
    static void remote(gamecenter.core.CoreService.RemoteKey key,CorePolicy.Snapshot expected) throws Exception {
        if(Process.myUid()!=0||!expected.unlocked()||expected.hdmi()==null||!key.permits(expected.frontend()))
            throw new SecurityException("verified remote target required");
        if(key==gamecenter.core.CoreService.RemoteKey.HOME){
            if(expected.frontend()==CorePolicy.Frontend.GAME){returnHome(expected.hdmi().id(),expected);return;}
            if(expected.frontend()==CorePolicy.Frontend.DECK)return;
            perform(CorePolicy.Action.RESTORE_LAUNCHER,expected);return;
        }
        if(key==gamecenter.core.CoreService.RemoteKey.FOCUS){perform(CorePolicy.Action.RESTORE_FOCUS,expected);return;}
        int id=expected.hdmi().id();
        var target=new SystemObservation.Hdmi(id,expected.hdmi().uniqueId());
        var before=SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY));
        Integer task=SystemObservation.deckTask(SystemProbe.read(SystemProbe.Query.ACTIVITY),id);
        if(!before.known()||!target.equals(before.target())||task==null
            ||!before.equals(SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY)))
            ||!task.equals(SystemObservation.deckTask(SystemProbe.read(SystemProbe.Query.ACTIVITY),id)))
            throw new IllegalStateException("remote deck changed");
        run("/system/bin/input","-d",Integer.toString(id),"keyevent",Integer.toString(key.code));
    }
    static void returnHome(int displayId,CorePolicy.Snapshot expected) throws Exception {
        if(Process.myUid()!=0||!expected.unlocked()||expected.hdmi()==null
            ||expected.hdmi().id()!=displayId||expected.frontend()!=CorePolicy.Frontend.GAME)
            throw new SecurityException("known game HDMI required");
        var target=new SystemObservation.Hdmi(displayId,expected.hdmi().uniqueId());
        var d=SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY));
        String game=SystemObservation.gameTask(SystemProbe.read(SystemProbe.Query.ACTIVITY),displayId);
        if(!d.known()||!target.equals(d.target())||game==null)
            throw new IllegalStateException("game session changed");
        if(!d.equals(SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY)))
            ||!game.equals(SystemObservation.gameTask(SystemProbe.read(SystemProbe.Query.ACTIVITY),displayId)))
            throw new IllegalStateException("HDMI changed");
        run("/system/bin/am","start","-W","--display",Integer.toString(displayId),"--windowingMode","1","-n",STAGE);
    }
    static String run(String... args) throws Exception {
        String[] command=new String[args.length+2];
        command[0]="/system/bin/timeout";command[1]="5";
        System.arraycopy(args,0,command,2,args.length);
        java.lang.Process p=new ProcessBuilder(command).redirectErrorStream(true).start();
        try(InputStream in=p.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] b=new byte[4096];
            for(int n;(n=in.read(b))!=-1;){
                if(out.size()+n>65536)throw new IllegalStateException("command output limit");
                out.write(b,0,n);
            }
            if(!p.waitFor(1,TimeUnit.SECONDS)||p.exitValue()!=0)
                throw new IllegalStateException("system operation failed");
            String result=out.toString(StandardCharsets.UTF_8.name());
            if(result.contains("Error:")||result.contains("Exception")||result.contains("Permission Denial"))
                throw new IllegalStateException("system operation rejected");
            return result;
        }finally{p.destroyForcibly();}
    }
}
