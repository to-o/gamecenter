package gamecenter.app;

import android.os.Process;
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
    static void perform(CorePolicy.Action action,CorePolicy.Snapshot expected) throws Exception {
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
                if(!expected.hdmi().uhd()||expected.hdmi().displayReady()
                    ||front!=CorePolicy.Frontend.DECK)throw new IllegalStateException("display policy precondition");
                run("/system/bin/wm","size","1920x1080","-d",d);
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
    private static void run(String... args) throws Exception {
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
        }finally{p.destroyForcibly();}
    }
}
