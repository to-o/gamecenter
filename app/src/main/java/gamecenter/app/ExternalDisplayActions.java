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
        if (!unchangedMode(manager, expected)) return;
        journal.apply(target,DisplayResourceJournal.Kind.PREFERRED,value.equals("null")?null:value,
            "1920 1080 "+Float.toString(rate),()->requireSafe(target,expected.frontend()));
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
        return mode.getPhysicalWidth() == expected.hdmi().physicalWidth()
            && mode.getPhysicalHeight() == expected.hdmi().physicalHeight()
            && CorePolicy.near60(preferredRate(d));
    }

    private static boolean gameProcessAbsent() throws Exception {
        java.lang.Process p = new ProcessBuilder("/system/bin/timeout", "2", "/system/bin/pidof",
            SystemObservation.PACKAGE + ":game").redirectErrorStream(true).start();
        try (InputStream in = p.getInputStream()) {
            return p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 1 && in.read() == -1;
        } finally { p.destroyForcibly(); }
    }

    /** The exported library is the only launch target. No key injection or task moves. */
    static void openLibrary(CorePolicy.Snapshot expected, java.util.function.BooleanSupplier running) throws Exception {
        if (Process.myUid() != 0 || !expected.available() || expected.frontend() != CorePolicy.Frontend.EMPTY)
            throw new SecurityException("empty, unlocked TV required");
        int id = expected.hdmi().id();
        var target = new SystemObservation.Hdmi(id, expected.hdmi().uniqueId());
        var identity = new SystemObservation.Displays(true, target);
        for (int i = 0; i < 2; i++) {
            if (!identity.equals(SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY)))
                    || !SystemObservation.mayOpenLibrary(SystemProbe.read(SystemProbe.Query.ACTIVITY), id)
                    || !gameProcessAbsent() || !running.getAsBoolean())
                throw new IllegalStateException("TV changed, existing task or game protected");
        }
        run("/system/bin/am", "start", "-W", "--user", "0", "--display", Integer.toString(id),
            "--windowingMode", "1", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
            "-n", SystemObservation.LIBRARY);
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
