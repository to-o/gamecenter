package gamecenter.app;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** One optional One UI event source inside the root host. Not a watchdog. */
final class ForegroundObserver implements AutoCloseable {
    private final Runnable foreground;
    private Thread worker;
    private java.lang.Process process;
    private long generation;
    ForegroundObserver(Runnable foreground){this.foreground=foreground;}
    synchronized void start() {
        if(worker!=null)return;
        long token=++generation;
        worker=new Thread(()->read(token),"gamecenter-foreground-events");
        worker.setDaemon(true);
        worker.start();
    }
    private void read(long token) {
        java.lang.Process local=null;
        try {
            local=new ProcessBuilder("/system/bin/logcat","-b","events","-T","1","-v","brief",
                "-s","wm_set_resumed_activity:I","wm_task_moved:I","wm_task_removed:I","*:S").redirectErrorStream(true).start();
            synchronized(this) {
                if(token!=generation)return;
                process=local;
            }
            try(BufferedReader reader=new BufferedReader(new InputStreamReader(local.getInputStream(),StandardCharsets.UTF_8))) {
                for(String line;(line=reader.readLine())!=null;) {
                    synchronized(this) {if(token!=generation)return;}
                    if(line.length()>4096)continue;
                    if(line.startsWith("I/wm_set_resumed_activity(")||line.startsWith("I/wm_task_moved(")
                        ||line.startsWith("I/wm_task_removed("))foreground.run();
                }
            }
        } catch(Exception ignored) {
            // No automatic restart of this event source; manual service restart can reconnect.
        } finally {
            if(local!=null)local.destroyForcibly();
            synchronized(this) {
                if(token==generation){process=null;worker=null;}
            }
        }
    }
    @Override public synchronized void close() {
        generation++;
        if(process!=null)process.destroyForcibly();
        if(worker!=null)worker.interrupt();
        process=null;worker=null;
    }
}
