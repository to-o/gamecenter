package gamecenter.app;

import android.os.Process;
import android.hardware.display.DisplayManager;
import android.view.Display;
import gamecenter.core.CorePolicy;
import gamecenter.core.TvHandoff;
import gamecenter.core.SystemObservation;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** Fixed operations only, always scoped to a freshly observed physical HDMI. */
final class ExternalDisplayActions {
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
        if (!CorePolicy.isUhd4k(mode.getPhysicalWidth(),mode.getPhysicalHeight())) return;
        // Explicit per-display preference only. Android can persist it for this display.
        String value=DisplayResourceJournal.readValue(DisplayResourceJournal.Kind.PREFERRED,target.id());
        if(value!=null){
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
        if (!unchangedMode(manager, expected)) return;
        journal.apply(target,DisplayResourceJournal.Kind.PREFERRED,value,"1920 1080 "+Float.toString(rate),()->{
            requireSafe(target,expected.frontend());
            if(!unchangedMode(manager,expected))throw new IllegalStateException("physical 4K mode changed before write");
        });
    }
    static void requireSafe(SystemObservation.Hdmi target,CorePolicy.Frontend front) throws Exception {
        var identity=new SystemObservation.Displays(true,target);
        if(Process.myUid()!=0||!gameProcessAbsent()||!identity.equals(SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY)))
            ||!SystemObservation.safePhysicalModeTarget(SystemProbe.read(SystemProbe.Query.ACTIVITY),target.id(),front))
            throw new IllegalStateException("display or protected task changed");
    }
    static boolean unchangedMode(DisplayManager displays, CorePolicy.Snapshot expected) {
        Display d = displays.getDisplay(expected.hdmi().id());
        if (d == null || !d.isValid()) return false;
        Display.Mode mode = d.getMode();
        return CorePolicy.isUhd4k(mode.getPhysicalWidth(),mode.getPhysicalHeight())
            && CorePolicy.near60(preferredRate(d));
    }

    private static boolean gameProcessAbsent() throws Exception {
        java.lang.Process p = new ProcessBuilder("/system/bin/timeout", "2", "/system/bin/pidof",
            SystemObservation.PACKAGE + ":game").redirectErrorStream(true).start();
        try (InputStream in = p.getInputStream()) {
            return p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 1 && in.read() == -1;
        } finally { p.destroyForcibly(); }
    }

    /** Explicit only. Cold launch, move an existing root, or refocus its leaf; never restart an activity. */
    static void openLibrary(CorePolicy.Snapshot expected, java.util.function.BooleanSupplier running) throws Exception {
        if (Process.myUid()!=0 || !expected.available() || !TvHandoff.eligible(expected.frontend()))
            throw new SecurityException("unlocked physical TV required");
        int id=expected.hdmi().id();
        var identity=new SystemObservation.Displays(true,new SystemObservation.Hdmi(id,expected.hdmi().uniqueId()));
        TvHandoff.Plan previous=null;
        for(int i=0;i<2;i++){
            var front=SystemObservation.frontend(SystemProbe.read(SystemProbe.Query.ACTIVITY),id);
            var plan=TvHandoff.plan(run("/system/bin/am","stack","list"),id,front);
            if(plan.op()==TvHandoff.Operation.BLOCK || (previous!=null && !previous.equals(plan))
                    || !identity.equals(SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY)))
                    || !running.getAsBoolean())
                throw new IllegalStateException("TV or task changed");
            previous=plan;
        }
        switch(previous.op()){
            case MOVE, FOCUS -> {
                if(previous.op()==TvHandoff.Operation.MOVE)
                    run("/system/bin/am","display","move-stack",Integer.toString(previous.root()),Integer.toString(id));
                boolean acquired=false,focused=false;
                for(int n=0;n<6 && !acquired;n++){
                    if(n!=0)Thread.sleep(180);
                    if(!running.getAsBoolean() || !identity.equals(SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY))))
                        throw new IllegalStateException("HDMI disappeared");
                    var front=SystemObservation.frontend(SystemProbe.read(SystemProbe.Query.ACTIVITY),id);
                    var now=TvHandoff.plan(run("/system/bin/am","stack","list"),id,front);
                    if(now.op()!=TvHandoff.Operation.FOCUS || now.root()!=previous.root() || now.leaf()!=previous.leaf())continue;
                    // Only focus the verified task on this physical output; never move another display's windows.
                    if(!focused){
                        run("/system/bin/am","task","focus",Integer.toString(previous.leaf()));
                        focused=true;
                    }
                    acquired=(front==CorePolicy.Frontend.GAME || front==CorePolicy.Frontend.LIBRARY)
                        && TvHandoff.focused(SystemProbe.read(SystemProbe.Query.INPUT),id);
                }
                if(!acquired)throw new IllegalStateException("HDMI task and input focus not observed");
            }
            case LAUNCH -> run("/system/bin/am","start","-W","--user","0","--display",Integer.toString(id),
                "--windowingMode", "1","-a","android.intent.action.MAIN","-c","android.intent.category.LAUNCHER","-n",SystemObservation.LIBRARY);
            default -> throw new IllegalStateException("handoff blocked");
        }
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
