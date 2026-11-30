package gamecenter.app;

import android.os.SystemClock;
import gamecenter.core.HomeEventPolicy;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.function.IntConsumer;

/** One optional One UI event source inside the root host. Not a watchdog. */
final class HomeObserver implements AutoCloseable {
    private final IntConsumer listener;
    private final Runnable foreground;
    private Thread worker;
    private java.lang.Process process;
    private long generation;
    HomeObserver(IntConsumer listener,Runnable foreground){this.listener=listener;this.foreground=foreground;}
    synchronized void start() {
        if(worker!=null)return;
        long token=++generation;
        worker=new Thread(()->read(token),"gamecenter-home-events");
        worker.setDaemon(true);
        worker.start();
    }
    private void read(long token) {
        java.lang.Process local=null;
        try {
            local=new ProcessBuilder("/system/bin/logcat","-b","main","-b","system","-b","events","-T","1","-v","brief",
                "-s","PhoneWindowManagerExt:D","wm_set_resumed_activity:I","wm_task_moved:I","wm_task_removed:I","*:S").redirectErrorStream(true).start();
            synchronized(this) {
                if(token!=generation)return;
                process=local;
            }
            HomeEventPolicy policy=new HomeEventPolicy();
            try(BufferedReader reader=new BufferedReader(new InputStreamReader(local.getInputStream(),StandardCharsets.UTF_8))) {
                for(String line;(line=reader.readLine())!=null;) {
                    synchronized(this) {if(token!=generation)return;}
                    if(line.length()>4096)continue;
                    if(line.startsWith("I/wm_set_resumed_activity(")||line.startsWith("I/wm_task_moved(")
                        ||line.startsWith("I/wm_task_removed(")){foreground.run();continue;}
                    Integer id=policy.accept(line,SystemClock.elapsedRealtime());
                    if(id!=null)listener.accept(id);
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
    synchronized boolean running(){return worker!=null;}
    @Override public synchronized void close() {
        generation++;
        if(process!=null)process.destroyForcibly();
        if(worker!=null)worker.interrupt();
        process=null;worker=null;
    }
}
