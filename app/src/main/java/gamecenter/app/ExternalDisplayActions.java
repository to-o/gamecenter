package gamecenter.app;

import android.os.Process;
import android.hardware.display.DisplayManager;
import android.view.Display;
import gamecenter.core.CorePolicy;
import gamecenter.core.PeanutTarget;
import gamecenter.core.CoreService.ModeReceipt;
import gamecenter.core.CoreService.ModeBlocked;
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
    static ModeReceipt preferPhysicalMode(DisplayManager manager,CorePolicy.Snapshot expected,DisplayResourceJournal journal,PeanutTarget edition,java.util.function.BooleanSupplier running) throws Exception {
        return preferPhysicalMode(manager,expected,journal,edition,running,false);
    }
    static ModeReceipt preferPhysicalMode(DisplayManager manager,CorePolicy.Snapshot expected,DisplayResourceJournal journal,PeanutTarget edition,
            java.util.function.BooleanSupplier running,boolean manual) throws Exception {
        if(Process.myUid()!=0||manager==null||!(manual?CorePolicy.manualModeEligible(expected):CorePolicy.physicalModeEligible(expected)))
            throw new ModeBlocked();
        var target=new SystemObservation.Hdmi(expected.hdmi().id(),expected.hdmi().uniqueId());
        var identity=new SystemObservation.Displays(true,target);
        if(!identity.equals(SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY)))
            ||!SystemObservation.safePhysicalModeTarget(SystemProbe.read(SystemProbe.Query.ACTIVITY),target.id(),expected.frontend(),edition))
            throw new ModeBlocked();
        Display display=manager.getDisplay(target.id());
        if(display==null||!display.isValid())throw new IllegalStateException("HDMI disappeared");
        float rate=preferredRate(display);
        if(!CorePolicy.near60(rate))throw new IllegalStateException("1080p60 not advertised");
        Display.Mode mode=display.getMode();
        if(mode.getPhysicalWidth()==1920&&mode.getPhysicalHeight()==1080&&CorePolicy.near60(mode.getRefreshRate()))return ModeReceipt.TARGET_CHANGED;
        if(mode.getPhysicalWidth()!=expected.hdmi().physicalWidth()||mode.getPhysicalHeight()!=expected.hdmi().physicalHeight())return ModeReceipt.TARGET_CHANGED;
        // Explicit per-display preference only. Android can persist it for this display.
        String value=DisplayResourceJournal.readValue(DisplayResourceJournal.Kind.PREFERRED,target.id());
        if(value!=null){
            String[] parts=value.split("\\s+");
            if(parts.length!=3)throw new IllegalStateException("preferred mode unknown");
            int width=Integer.parseInt(parts[0]),height=Integer.parseInt(parts[1]);
            float hz=Float.parseFloat(parts[2]);
            if(width==1920&&height==1080&&CorePolicy.near60(hz))return ModeReceipt.ALREADY_PREFERRED;
        }
        if(!identity.equals(SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY)))
            ||!SystemObservation.safePhysicalModeTarget(SystemProbe.read(SystemProbe.Query.ACTIVITY),target.id(),expected.frontend(),edition))
            throw new ModeBlocked();
        Display fresh=manager.getDisplay(target.id());
        if(fresh==null||!fresh.isValid()||Float.compare(rate,preferredRate(fresh))!=0)
            throw new IllegalStateException("supported mode changed");
        if (!unchangedMode(manager, expected)) return ModeReceipt.TARGET_CHANGED;
        journal.apply(target,DisplayResourceJournal.Kind.PREFERRED,value,"1920 1080 "+Float.toString(rate),()->{
            if(!running.getAsBoolean())throw new ModeBlocked();
            requireSafe(target,expected.frontend(),edition);
            if(!unchangedMode(manager,expected))throw new IllegalStateException("physical mode changed before write");
        });
        return ModeReceipt.SUBMITTED;
    }
    static void requireSafe(SystemObservation.Hdmi target,CorePolicy.Frontend front,PeanutTarget edition) throws Exception {
        var identity=new SystemObservation.Displays(true,target);
        if(Process.myUid()!=0||!gameProcessAbsent()||!identity.equals(SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY)))
            ||!SystemObservation.safePhysicalModeTarget(SystemProbe.read(SystemProbe.Query.ACTIVITY),target.id(),front,edition))
            throw new ModeBlocked();
    }
    static boolean unchangedMode(DisplayManager displays, CorePolicy.Snapshot expected) {
        Display d = displays.getDisplay(expected.hdmi().id());
        if (d == null || !d.isValid()) return false;
        Display.Mode mode = d.getMode();
        return mode.getPhysicalWidth()==expected.hdmi().physicalWidth()&&mode.getPhysicalHeight()==expected.hdmi().physicalHeight()
            && CorePolicy.near60(preferredRate(d));
    }

    private static boolean gameProcessAbsent() throws Exception {
        return gameProcessAbsent(PeanutTarget.STABLE)&&gameProcessAbsent(PeanutTarget.TEST);
    }
    private static boolean gameProcessAbsent(PeanutTarget edition) throws Exception {
        java.lang.Process p = new ProcessBuilder("/system/bin/timeout", "2", "/system/bin/pidof",
            edition.pkg + ":game").redirectErrorStream(true).start();
        try (InputStream in = p.getInputStream()) {
            return p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 1 && in.read() == -1;
        } finally { p.destroyForcibly(); }
    }

    /** Explicit only. Cold launch, move an existing root, or refocus its leaf; never restart an activity. */
    static void openLibrary(CorePolicy.Snapshot expected, boolean focusOnly, PeanutTarget edition, java.util.function.BooleanSupplier running) throws Exception {
        if (Process.myUid()!=0 || !expected.available() || !TvHandoff.eligible(expected.frontend()))
            throw new SecurityException("unlocked physical TV required");
        int id=expected.hdmi().id();
        var identity=new SystemObservation.Displays(true,new SystemObservation.Hdmi(id,expected.hdmi().uniqueId()));
        TvHandoff.Plan previous=null;
        for(int i=0;i<2;i++){
            var front=SystemObservation.frontend(SystemProbe.read(SystemProbe.Query.ACTIVITY),id,edition);
            var plan=TvHandoff.plan(run("/system/bin/am","stack","list"),id,front,edition);
            if(plan.op()==TvHandoff.Operation.BLOCK || (focusOnly && plan.op()!=TvHandoff.Operation.FOCUS) || (previous!=null && !previous.equals(plan))
                    || !identity.equals(SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY)))
                    || !running.getAsBoolean())
                throw new IllegalStateException("TV or task changed");
            previous=plan;
        }
        if(previous.op()!=TvHandoff.Operation.FOCUS && (!gameProcessAbsent(edition==PeanutTarget.STABLE?PeanutTarget.TEST:PeanutTarget.STABLE)
                || (previous.op()==TvHandoff.Operation.LAUNCH && !gameProcessAbsent(edition)) || !running.getAsBoolean()))
            throw new IllegalStateException("running game or unavailable target before handoff");
        if(previous.op()==TvHandoff.Operation.MOVE)
            run("/system/bin/am","display","move-stack",Integer.toString(previous.root()),Integer.toString(id));
        else if(previous.op()==TvHandoff.Operation.LAUNCH)
            run("/system/bin/am","start","-W","--user","0","--display",Integer.toString(id),
                "--windowingMode", "1","-a","android.intent.action.MAIN","-c","android.intent.category.LAUNCHER","-n",edition.library());
        TvHandoff.verify(previous,new TvHandoff.Verification(){
            private void requireTarget() throws Exception{
                if(!running.getAsBoolean()||!identity.equals(SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY))))
                    throw new IllegalStateException("HDMI or user state changed");
            }
            public TvHandoff.Proof read() throws Exception{
                requireTarget();
                var front=SystemObservation.frontend(SystemProbe.read(SystemProbe.Query.ACTIVITY),id,edition);
                var now=TvHandoff.plan(run("/system/bin/am","stack","list"),id,front,edition);
                var focus=TvHandoff.onTv(front)?TvHandoff.focus(SystemProbe.read(SystemProbe.Query.INPUT),id,edition):TvHandoff.Focus.UNKNOWN;
                requireTarget();
                return new TvHandoff.Proof(front,now,focus);
            }
            public void focus(TvHandoff.Plan expectedTask) throws Exception{
                // Read and write belong to the one user-initiated operation, with no deferred retry of the write.
                // Recheck foreground and ownership immediately before writing. Never promote a replaced leaf.
                if(!gameProcessAbsent(edition==PeanutTarget.STABLE?PeanutTarget.TEST:PeanutTarget.STABLE))
                    throw new IllegalStateException("another game is active or unknown");
                var latest=read();
                if(!TvHandoff.onTv(latest.front()) || latest.plan().op()!=TvHandoff.Operation.FOCUS
                        || !latest.plan().equals(expectedTask) || latest.focus()==TvHandoff.Focus.UNKNOWN)
                    throw new IllegalStateException("TV focus target changed before handoff");
                if(latest.focus()!=TvHandoff.Focus.TV)
                    run("/system/bin/am","task","focus",Integer.toString(expectedTask.leaf()));
            }
            public void waitForRead() throws InterruptedException{Thread.sleep(180);}
        });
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
