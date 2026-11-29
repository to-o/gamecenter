package gamecenter.core;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static gamecenter.core.CorePolicy.*;
import static gamecenter.core.CoreService.Command.*;

public final class CoreTests {
    private static int passed;
    static final Display UHD = new Display(6, "physical-A", 4096,2160,4096,2160);
    static final Display HD = new Display(6, "physical-A", 4096,2160,1920,1080);
    static Snapshot snap(Display d, Frontend f, Input i, boolean focused) {
        return new Snapshot(true,true,true,true,d,f,i,true,focused);
    }
    static void check(boolean value, String name) {
        if (!value) throw new AssertionError(name);
        passed++; System.out.println("PASS " + name);
    }
    static void decision(Snapshot s, boolean launcher, boolean focus, State state, Action action, String name) {
        Decision d = CorePolicy.evaluate(s,true,launcher,focus);
        check(d.state()==state && d.action()==action, name);
    }
    static final class Fake implements CoreService.Platform {
        volatile Snapshot snapshot;
        final AtomicInteger calls = new AtomicInteger();
        volatile boolean fail;
        Fake(Snapshot s) { snapshot=s; }
        public Snapshot observe() { return snapshot; }
        public void perform(Action action, Snapshot expected) {
            calls.incrementAndGet();
            if (fail) throw new IllegalStateException("fake failure");
        }
    }
    static CoreService.Status cmd(CoreService c, CoreService.Command command) throws Exception {
        return c.submit(command).get(3,TimeUnit.SECONDS);
    }
    static CoreService.Status awaitState(CoreService c, State state, long millis) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(millis);
        CoreService.Status last;
        do {
            last=cmd(c,STATUS);
            if(last.state()==state) return last;
            Thread.sleep(10);
        } while(System.nanoTime()<deadline);
        throw new AssertionError("expected "+state+", got "+last);
    }
    public static void main(String[] args) throws Exception {
        decision(new Snapshot(false,false,false,false,null,Frontend.UNKNOWN,Input.UNKNOWN,false,false),
            true,false,State.WAIT_SYSTEM,Action.NONE,"boot gate");
        decision(new Snapshot(true,false,true,true,HD,Frontend.EMPTY,Input.NONE,false,false),
            true,false,State.WAIT_UNLOCK,Action.NONE,"first unlock gate");
        decision(snap(null,Frontend.EMPTY,Input.NONE,false),true,false,State.IDLE,Action.NONE,"no HDMI");
        decision(new Snapshot(true,true,true,false,null,Frontend.UNKNOWN,Input.UNKNOWN,false,false),
            true,false,State.DEGRADED,Action.NONE,"unknown HDMI is not disconnect");
        decision(snap(UHD,Frontend.STAGE,Input.NEEDS_BIND,true),true,false,State.CONFIGURING,
            Action.RESTORE_LAUNCHER,"cold frontend before UHD override");
        decision(snap(UHD,Frontend.DECK,Input.NONE,true),true,false,State.CONFIGURING,
            Action.APPLY_DISPLAY,"UHD logical override");
        decision(snap(UHD,Frontend.GAME,Input.VERIFIED,true),true,false,State.GAMING,
            Action.NONE,"game protected from launcher and resolution");
        decision(snap(HD,Frontend.GAME,Input.NEEDS_BIND,true),true,false,State.CONFIGURING,
            Action.BIND_INPUT,"gamepad reconnect during game");
        decision(snap(HD,Frontend.DECK,Input.CONFLICT,true),true,false,State.DEGRADED,
            Action.NONE,"never overwrite conflicting association");
        decision(snap(HD,Frontend.DECK,Input.VERIFIED,false),true,false,State.DEGRADED,
            Action.NONE,"focus not verified");
        decision(snap(HD,Frontend.DECK,Input.VERIFIED,false),true,true,State.CONFIGURING,
            Action.RESTORE_FOCUS,"explicit focus repair");
        decision(snap(HD,Frontend.DECK,Input.VERIFIED,true),true,false,State.READY,
            Action.NONE,"observed ready");
        Fake p=new Fake(snap(HD,Frontend.DECK,Input.NEEDS_BIND,true));
        try(CoreService c=new CoreService(p,80)) {
            cmd(c,START);
            for(int j=0;j<30;j++) c.onObservationChanged();
            CoreService.Status exhausted=awaitState(c,State.DEGRADED,3000);
            check(p.calls.get()==3 && exhausted.attempts()==3,"callback storm bounded retry budget");
            p.snapshot=snap(HD,Frontend.DECK,Input.VERIFIED,true);
            c.onObservationChanged();
            awaitState(c,State.READY,1000);
            check(p.calls.get()==3,"readback, not return value, confirms success");
            p.snapshot=snap(HD,Frontend.DECK,Input.NEEDS_BIND,true);
            c.onObservationChanged(); cmd(c,STATUS);
            check(p.calls.get()==4,"new unbound controller after verified state");
            cmd(c,STOP);
            int before=p.calls.get();
            for(int j=0;j<30;j++) c.onObservationChanged();
            Thread.sleep(300);
            check(cmd(c,STATUS).state()==State.STOPPED && p.calls.get()==before,
                "stop cancels queued retries and ignores callbacks");
        }
        Fake q=new Fake(snap(HD,Frontend.DECK,Input.VERIFIED,true));
        try(CoreService c=new CoreService(q,80)) {
            cmd(c,START);
            q.snapshot=snap(HD,Frontend.EMPTY,Input.VERIFIED,true);
            c.onObservationChanged(); cmd(c,STATUS);
            check(q.calls.get()==0,"no periodic launcher reclaim on same connection");
            q.snapshot=snap(null,Frontend.EMPTY,Input.NONE,false);
            c.onObservationChanged(); cmd(c,STATUS);
            q.snapshot=snap(HD,Frontend.EMPTY,Input.VERIFIED,true);
            c.onObservationChanged(); cmd(c,STATUS);
            check(q.calls.get()==1,"physical reconnect permits launcher");
            cmd(c,STOP);
        }
        Fake r=new Fake(snap(HD,Frontend.DECK,Input.NEEDS_BIND,true)); r.fail=true;
        try(CoreService c=new CoreService(r,80)) {
            cmd(c,START);
            awaitState(c,State.DEGRADED,3000);
            check(r.calls.get()==3,"throwing platform calls exhaust bounded retries");
        }
        System.out.println("TOTAL PASS: "+passed);
    }
}
