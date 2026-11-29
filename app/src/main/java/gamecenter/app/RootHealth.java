package gamecenter.app;

import android.os.Process;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.AtomicFile;
import gamecenter.core.CorePolicy;
import gamecenter.core.CoreService;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Health contract with Magisk. Never writes outside the root-owned module state directory. */
final class RootHealth implements AutoCloseable {
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private final CoreService core;
    private final File directory = new File("/data/adb/gamecenter");
    RootHealth(CoreService core, String packageName) {
        this.core = core;
        if (Process.myUid() == 0 && "io.github.to_o.gamecenter".equals(packageName)) {
            timer.scheduleWithFixedDelay(this::beat, 0, 5, TimeUnit.SECONDS);
        }
    }
    private void beat() {
        try {
            StructStat stat = Os.lstat(directory.getPath());
            if (!OsConstants.S_ISDIR(stat.st_mode) || stat.st_uid != 0 || (stat.st_mode & 077) != 0) return;
            CoreService.Status s = core.submit(CoreService.Command.STATUS).get(3, TimeUnit.SECONDS);
            if (s.state() == CorePolicy.State.STOPPED) return;
            String boot = new String(Files.readAllBytes(new File("/proc/sys/kernel/random/boot_id").toPath()),
                StandardCharsets.US_ASCII).trim();
            String proc = new String(Files.readAllBytes(new File("/proc/self/stat").toPath()),
                StandardCharsets.US_ASCII);
            String start = proc.substring(proc.lastIndexOf(')') + 2).trim().split("\\s+")[19];
            if (!boot.matches("[0-9a-fA-F-]{36}") || !start.matches("[0-9]+")) return;
            String line = boot + " " + (SystemClock.elapsedRealtime() / 1000) + " "
                + Process.myPid() + " " + start + "\n";
            AtomicFile file = new AtomicFile(new File(directory, "health"));
            FileOutputStream out = file.startWrite();
            try {
                out.write(line.getBytes(StandardCharsets.US_ASCII));
                file.finishWrite(out);
            } catch (Exception e) { file.failWrite(out); }
        } catch (Exception ignored) {
            // No fresh heartbeat: supervisor reports unavailable and limits recovery attempts.
        }
    }
    @Override public void close() { timer.shutdownNow(); }
}
