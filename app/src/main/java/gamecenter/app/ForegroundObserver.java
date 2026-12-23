package gamecenter.app;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** One optional One UI event source inside the root host. Not a watchdog. */
final class ForegroundObserver implements AutoCloseable {
    private final Runnable foreground, changed;
    private boolean armed;
    private volatile String health="STOPPED";
    String health(){return health;}
    private void report(long token,String value){
        synchronized(this){if(token!=generation||!armed)return;health=value;}
        changed.run();
    }
    private Thread worker;
    private java.lang.Process process;
    private long generation;
    interface Source { java.lang.Process open() throws java.io.IOException; }
    private final Source source;
    private final long backoff;
    ForegroundObserver(Runnable foreground,Runnable changed){this(foreground,changed,ForegroundObserver::openEvents,500);}
    ForegroundObserver(Runnable foreground,Runnable changed,Source source,long backoff){
        this.foreground=foreground;this.changed=changed;this.source=source;this.backoff=backoff;
    }
    private static java.lang.Process openEvents() throws java.io.IOException{
        return new ProcessBuilder("/system/bin/logcat","-b","events","-T","1","-v","brief",
                "-s","wm_set_resumed_activity:I","wm_task_moved:I","wm_task_removed:I","*:S").redirectErrorStream(true).start();
    }
    synchronized void start() {
        if(armed)return;
        armed=true;
        long token=++generation;
        worker=new Thread(()->observe(token),"gamecenter-foreground-events");
        worker.setDaemon(true);
        worker.start();
    }
    private void observe(long token) {
        try{
            for(int attempt=0;attempt<4;attempt++){
                synchronized(this){if(token!=generation||!armed)return;}
                if(attempt!=0){report(token,"RECONNECTING");Thread.sleep(backoff << (attempt-1));}
                synchronized(this){if(token!=generation||!armed)return;}
                read(token);
            }
            report(token,"UNAVAILABLE");
        }catch(InterruptedException ignored){Thread.currentThread().interrupt();}
        finally{synchronized(this){if(token==generation)worker=null;}}
    }
    private void read(long token) {
        java.lang.Process local=null;
        try {
            local=source.open();
            synchronized(this) {
                if(token!=generation)return;
                process=local;
            }
            report(token,"LISTENING");
            try(BufferedReader reader=new BufferedReader(new InputStreamReader(local.getInputStream(),StandardCharsets.UTF_8))) {
                for(String line;(line=reader.readLine())!=null;) {
                    synchronized(this) {if(token!=generation)return;}
                    if(line.length()>4096)continue;
                    if(line.startsWith("I/wm_set_resumed_activity(")||line.startsWith("I/wm_task_moved(")
                        ||line.startsWith("I/wm_task_removed(")){ synchronized(this){if(token==generation && armed)foreground.run();} }
                }
            }
        } catch(Exception ignored) {
            // The outer loop retries EOF and launch/read errors with the same bounded budget.
        } finally {
            if(local!=null)local.destroyForcibly();
            synchronized(this) {
                if(token==generation)process=null;
            }
        }
    }
    @Override public synchronized void close() {
        armed=false;health="STOPPED";generation++;
        if(process!=null)process.destroyForcibly();
        if(worker!=null)worker.interrupt();
        process=null;worker=null;
    }
}
