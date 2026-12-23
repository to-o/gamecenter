package gamecenter.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** Exercise the production reader through its start/close entry points; no Android events or devices. */
public final class ForegroundObserverTests {
    private static void await(BooleanSupplier condition) throws Exception{
        long deadline=System.nanoTime()+3_000_000_000L;
        while(!condition.getAsBoolean() && System.nanoTime()<deadline) Thread.sleep(1);
        if(!condition.getAsBoolean()) throw new AssertionError("timed out");
    }
    private static void check(boolean v){if(!v)throw new AssertionError();}
    private static final class Pipe extends Process{
        final PipedInputStream in=new PipedInputStream();
        final PipedOutputStream out;
        Pipe()throws IOException{out=new PipedOutputStream(in);}
        public InputStream getInputStream(){return in;}
        public OutputStream getOutputStream(){return OutputStream.nullOutputStream();}
        public InputStream getErrorStream(){return InputStream.nullInputStream();}
        public int waitFor(){return 0;}
        public int exitValue(){return 0;}
        public void destroy(){try{out.close();}catch(IOException ignored){}}
        @Override public Process destroyForcibly(){destroy();return this;}
        void line(String s)throws IOException{out.write((s+"\n").getBytes(StandardCharsets.UTF_8));out.flush();}
    }
    public static void main(String[] args)throws Exception{
        AtomicInteger calls=new AtomicInteger(),events=new AtomicInteger(),changes=new AtomicInteger();
        Pipe p=new Pipe();
        try(ForegroundObserver o=new ForegroundObserver(events::incrementAndGet,changes::incrementAndGet,()->{
            int n=calls.incrementAndGet();if(n==1)throw new IOException("fault");
            if(n==3)return p;Pipe dead=new Pipe();dead.destroy();return dead;
        },5)){
            o.start();o.start();await(()->calls.get()==3&&o.health().equals("LISTENING"));
            p.line("I/other( 1): ignored");p.line("I/wm_task_moved( 1): selected");await(()->events.get()==1);
            p.destroy();await(()->o.health().equals("UNAVAILABLE"));
            check(calls.get()==4);int done=changes.get();o.start();Thread.sleep(40);check(calls.get()==4&&done==changes.get());
            o.close();check(o.health().equals("STOPPED"));
            o.start();await(()->o.health().equals("UNAVAILABLE"));check(calls.get()==8);
        }
        AtomicInteger once=new AtomicInteger();Pipe live=new Pipe();
        try(ForegroundObserver o=new ForegroundObserver(once::incrementAndGet,()->{},()->live,1)){
            o.start();await(()->o.health().equals("LISTENING"));o.close();
            check(o.health().equals("STOPPED")&&once.get()==0);
        }
        System.out.println("PASS foreground observer: launch error, EOF, event filtering, retry budget, duplicate start, stop and fresh session");
    }
}
