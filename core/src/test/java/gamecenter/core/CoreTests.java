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
    static class Fake implements CoreService.Platform {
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
        check(ManualRunIntent.allowed(ManualRunIntent.encode(true)), "manual run authorization");
        check(!ManualRunIntent.allowed(ManualRunIntent.encode(false)), "manual stop revokes authorization");
        check(!ManualRunIntent.allowed("AUTO_RUN\n")&&!ManualRunIntent.allowed("AUTO_STOP\n"), "legacy automatic intent rejected");
        check(!ManualRunIntent.allowed(null)&&!ManualRunIntent.allowed("MANUAL_RUN")&&!ManualRunIntent.allowed("CORRUPT"), "missing or corrupt intent rejected");
        Fake cold=new Fake(snap(HD,Frontend.EMPTY,Input.NEEDS_BIND,false));
        try(CoreService c=new CoreService(cold,80)){
            c.onObservationChanged();cmd(c,REPAIR);cmd(c,REPAIR_ENV);c.onExternalHome(6);
            check(cmd(c,STATUS).state()==State.STOPPED&&cold.calls.get()==0,"cold events never start core");
            cmd(c,START);check(cold.calls.get()>0,"explicit start processes existing HDMI");
            cmd(c,STOP);int before=cold.calls.get();
            c.onObservationChanged();cmd(c,REPAIR_ENV);Thread.sleep(180);
            check(cmd(c,STATUS).state()==State.STOPPED&&cold.calls.get()==before,"stopped events never restart core");
        }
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
        decision(snap(HD,Frontend.DECK,Input.VERIFIED,false),true,false,State.READY,
            Action.NONE,"cover focus does not degrade ready deck");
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
        Fake cover=new Fake(snap(HD,Frontend.DECK,Input.VERIFIED,false));
        try(CoreService c=new CoreService(cover,80)){
            cmd(c,START);cmd(c,REPAIR_ENV);
            check(cover.calls.get()==0,"cover repair never forces HDMI focus");
            cover.snapshot=snap(HD,Frontend.GAME,Input.VERIFIED,false);
            cmd(c,REPAIR_ENV);
            check(cover.calls.get()==0&&cmd(c,STATUS).state()==State.GAMING,"cover repair preserves active game");
            cover.snapshot=snap(HD,Frontend.MANAGEMENT_ONLY,Input.NONE,false);
            cmd(c,REPAIR_ENV);
            check(cover.calls.get()==0,"cover repair does not reclaim HDMI management task");
            cover.snapshot=snap(HD,Frontend.EMPTY,Input.NONE,false);
            cmd(c,REPAIR_ENV);
            check(cover.calls.get()==1,"cover repair can restore empty HDMI");
            cmd(c,STOP);
        }
        Fake passive=new Fake(snap(HD,Frontend.DECK,Input.VERIFIED,true));
        try(CoreService c=new CoreService(passive,80)){
            cmd(c,START);passive.snapshot=snap(HD,Frontend.DECK,Input.NEEDS_BIND,true);
            cmd(c,STATUS);cmd(c,STATUS);
            check(passive.calls.get()==0,"cached UI status does not reconcile or write");
        }
        Fake r=new Fake(snap(HD,Frontend.DECK,Input.NEEDS_BIND,true)); r.fail=true;
        try(CoreService c=new CoreService(r,80)) {
            cmd(c,START);
            awaitState(c,State.DEGRADED,3000);
            check(r.calls.get()==3,"throwing platform calls exhaust bounded retries");
        }
        String hdmiLine="    mBaseDisplayInfo=DisplayInfo{\"HDMI 屏幕\", displayId 11, FLAG_TRUSTED, type EXTERNAL, uniqueId \"physical:test\", address {port=1}}";
        String internal="    mBaseDisplayInfo=DisplayInfo{\"Built-in\", displayId 0, type INTERNAL}";
        var displays=SystemObservation.displays(internal+"\n"+hdmiLine);
        check(displays.known()&&displays.target().id()==11,"physical HDMI detection");
        var oneUiHdmi=SystemObservation.displays(hdmiLine.replace("physical:test","local:123456"));
        check(oneUiHdmi.known()&&oneUiHdmi.target().uniqueId().equals("local:123456"),"One UI local physical display ID");
        check(!SystemObservation.displays(hdmiLine.replace("physical:test","virtual:123456")).known(),"virtual unique ID rejected");
        check(!SystemObservation.displays(hdmiLine.replace("address {port=1}","address null")).known(),"missing physical port rejected");
        check(!SystemObservation.isPhysicalUniqueId("local:")&&!SystemObservation.isPhysicalUniqueId("local:a b"),"malformed local ID rejected");
        check(!SystemObservation.displays(hdmiLine+"\n"+hdmiLine.replace("displayId 11","displayId 12")).known(),"ambiguous HDMI rejected");
        check(!SystemObservation.displays(hdmiLine.replace("FLAG_TRUSTED","FLAG_PRIVATE")).known(),"untrusted HDMI rejected");
        check(SystemObservation.displays(internal).known()&&SystemObservation.displays(internal).target()==null,"known absent HDMI");
        check(!SystemObservation.displays("garbled").known(),"unrecognized display output");
        String reader="Input Reader State (Nums of device: 1):\n  Device 17: Test Controller\n    IsExternal: true\n    AssociatedDisplayPort: <none>\n    AssociatedDisplayUniqueIdByPort: <none>\n    AssociatedDisplayUniqueIdByDescriptor: <none>\n    Sources: KEYBOARD | GAMEPAD | JOYSTICK\nInput Dispatcher State:\n  FocusedDisplayId: 0\n";
        var obs=SystemObservation.inputs(reader);
        check(obs.known()&&obs.focusId()==0&&obs.routes().get(17).classify("physical:test")==Input.NEEDS_BIND,"One UI unbound and separate focus");
        check(SystemObservation.inputs(reader.replace("ByDescriptor: <none>","ByDescriptor: physical:test")).routes().get(17).classify("physical:test")==Input.VERIFIED,"descriptor readback");
        check(SystemObservation.inputs(reader.replace("ByDescriptor: <none>","ByDescriptor: physical:other")).routes().get(17).classify("physical:test")==Input.CONFLICT,"foreign mapping protected");
        check(SystemObservation.inputs(reader.replace("DisplayPort: <none>","DisplayPort: 1")).routes().get(17).classify("physical:test")==Input.CONFLICT,"port conflict protected");
        check(SystemObservation.inputs(reader.replace("    AssociatedDisplayUniqueIdByDescriptor: <none>\n","")).routes().get(17).classify("physical:test")==Input.UNKNOWN,"missing association is not unbound");
        check(!SystemObservation.inputs("garbled").known(),"unknown input dump");
        String activities="Display #11 (activities from top to bottom):\n    topResumedActivity=ActivityRecord{123 u0 jr.brian.home/jr.brian.jarnfe.shell.JarnDeckActivity t162}\nDisplay #0 (activities from top to bottom):\n";
        check(SystemObservation.frontend(activities,11)==Frontend.DECK,"Jarn Deck observation");
        check(SystemObservation.frontend(activities,0)==Frontend.EMPTY,"empty display section");
        check(SystemObservation.frontend(activities,99)==Frontend.UNKNOWN,"missing display section");
        String global="  ResumedActivity: ActivityRecord{123 u0 io.github.to_o.gamecenter/gamecenter.app.MainActivity t220}\nActivityTaskSupervisor state:\n  topResumedActivity=ActivityRecord{456 u0 dev.eden.eden_emulator/.MainActivity t217}\n";
        check(SystemObservation.frontend(activities+global,0)==Frontend.EMPTY,"global resumed activity is not a task on final HDMI");
        check(SystemObservation.frontend(activities+global,11)==Frontend.DECK,"global task summary cannot contaminate HDMI deck");
        check(SystemObservation.frontend(activities+"    Task{123 #91 type=standard}\n"+global,0)==Frontend.UNKNOWN,"unresolved local task is not empty");
        check(SystemObservation.gameTask(activities+global,0)==null,"global game summary cannot authorize Home");
        check(SystemObservation.deckTask(activities+global,0)==null,"global summary cannot authorize focus");
        check(SystemObservation.frontend(activities.replace("jr.brian.home/jr.brian.jarnfe.shell.JarnDeckActivity","other.game/.Activity"),11)==Frontend.OTHER,"unclassified foreground protected");
        String own=activities.replace("jr.brian.home/jr.brian.jarnfe.shell.JarnDeckActivity","io.github.to_o.gamecenter/gamecenter.app.MainActivity")
            .replace("Display #0", "    * Hist  #0: ActivityRecord{123 u0 io.github.to_o.gamecenter/gamecenter.app.MainActivity t162}\nDisplay #0");
        check(SystemObservation.frontend(own,11)==Frontend.MANAGEMENT_ONLY,"exact sole management task");
        check(SystemObservation.frontend(own.replace("Display #0","    * Hist  #0: ActivityRecord{456 u0 dev.eden.eden_emulator/.GameActivity t163}\nDisplay #0"),11)==Frontend.OTHER,"management with hidden game protected");
        check(SystemObservation.frontend(own.replace("* Hist  #0","* Unknown  #0"),11)==Frontend.OTHER,"unverified management history protected");
        decision(snap(HD,Frontend.MANAGEMENT_ONLY,Input.NONE,true),true,false,State.DEGRADED,Action.NONE,"management startup never reclaims display");
        check(CorePolicy.evaluate(snap(HD,Frontend.MANAGEMENT_ONLY,Input.NONE,true),true,true,false,true).action()==Action.RESTORE_LAUNCHER,"explicit sole management handoff");
        check(CorePolicy.evaluate(snap(HD,Frontend.OTHER,Input.NONE,true),true,true,false,true).action()==Action.NONE,"explicit handoff protects unrelated foreground");
        Fake ownPlatform=new Fake(snap(HD,Frontend.MANAGEMENT_ONLY,Input.NONE,true));
        try(CoreService coordinator=new CoreService(ownPlatform,80)) {
            cmd(coordinator,START); check(ownPlatform.calls.get()==0,"startup does not launch over management");
            cmd(coordinator,REPAIR); check(ownPlatform.calls.get()==1,"manual sole-task repair submitted");
            ownPlatform.snapshot=snap(HD,Frontend.GAME,Input.NONE,true); coordinator.onObservationChanged(); cmd(coordinator,STATUS);
            Thread.sleep(180); check(ownPlatform.calls.get()==1,"handoff retries cancelled for game");
        }
        Fake normal=new Fake(snap(HD,Frontend.DECK,Input.NEEDS_BIND,true)) {
            @Override public void perform(Action action,Snapshot expected){
                if(action!=Action.BIND_INPUT)throw new AssertionError("expected bind");
                calls.incrementAndGet();snapshot=snap(HD,Frontend.DECK,Input.VERIFIED,true);
            }
        };
        try(CoreService cc=new CoreService(normal,80)){
            cmd(cc,START);awaitState(cc,State.READY,2000);
            check(normal.calls.get()==1,"manual start enables normal input binding");
            cmd(cc,STOP);
        }
        Fake normalDisplay=new Fake(snap(UHD,Frontend.DECK,Input.NONE,true)){
            @Override public void perform(Action action,Snapshot expected){
                if(action!=Action.APPLY_DISPLAY)throw new AssertionError("expected UHD policy");
                calls.incrementAndGet();snapshot=snap(HD,Frontend.DECK,Input.NONE,true);
            }
        };
        try(CoreService cc=new CoreService(normalDisplay,80)){
            cmd(cc,START);awaitState(cc,State.READY,2000);
            check(normalDisplay.calls.get()==1,"manual start enables verified UHD policy");
        }
        Fake normalFocus=new Fake(snap(HD,Frontend.DECK,Input.NONE,false)){
            @Override public void perform(Action action,Snapshot expected){
                if(action!=Action.RESTORE_FOCUS)throw new AssertionError("expected focus repair");
                calls.incrementAndGet();snapshot=snap(HD,Frontend.DECK,Input.NONE,true);
            }
        };
        try(CoreService cc=new CoreService(normalFocus,80)){
            cmd(cc,START);check(normalFocus.calls.get()==0,"no unsolicited focus steal");
            cmd(cc,REPAIR);awaitState(cc,State.READY,2000);
            check(normalFocus.calls.get()==1,"explicit focus repair needs no extra mode");
        }
        Fake noPadHome=new Fake(snap(HD,Frontend.GAME,Input.NONE,true)){
            @Override public void returnHome(int displayId,Snapshot expected){calls.incrementAndGet();}
        };
        try(CoreService cc=new CoreService(noPadHome,80)){
            cmd(cc,START);cc.onExternalHome(HD.id());Thread.sleep(450);
            check(noPadHome.calls.get()==0,"Home compensation requires verified input route");
        }
        Fake reconnect=new Fake(snap(null,Frontend.EMPTY,Input.NONE,false)){
            @Override public void perform(Action action,Snapshot expected){
                if(action!=Action.RESTORE_LAUNCHER)throw new AssertionError("unexpected action");
                calls.incrementAndGet();snapshot=snap(expected.hdmi(),Frontend.DECK,Input.NONE,true);
            }
        };
        try(CoreService cc=new CoreService(reconnect,80)){
            cmd(cc,START);
            reconnect.snapshot=snap(HD,Frontend.UNKNOWN,Input.NONE,false);cc.onObservationChanged();
            check(cmd(cc,STATUS).state()==State.RECOVERING&&reconnect.calls.get()==0,"transient unknown HDMI never writes");
            reconnect.snapshot=snap(HD,Frontend.EMPTY,Input.NONE,false);
            awaitState(cc,State.READY,2000);
            check(reconnect.calls.get()==1,"hotplug settling restores launcher in normal mode");
            reconnect.snapshot=snap(null,Frontend.EMPTY,Input.NONE,false);cc.onObservationChanged();awaitState(cc,State.IDLE,1000);
            Display newHd=new Display(7,"physical-A",1920,1080,1920,1080);
            reconnect.snapshot=snap(newHd,Frontend.EMPTY,Input.NONE,false);cc.onObservationChanged();awaitState(cc,State.READY,2000);
            check(reconnect.calls.get()==2,"new logical display session restores again");
            cmd(cc,STOP);cc.onObservationChanged();check(cmd(cc,STATUS).state()==State.STOPPED&&reconnect.calls.get()==2,"manual stop still prevents automatic launch");
        }
        String javaDump="Input Manager Service (Java) State:\n  Static Associations:\n    port: x display: 1\n  mAdditionalDisplayInputProperties:\n";
        check(SystemObservation.associations(javaDump).known()&&SystemObservation.associations(javaDump).entries().isEmpty(),"global empty map");
        String mapped=javaDump.replace("  mAdditional","  Unique Id Associations:\n    descriptor: pad uniqueId: physical:test\n  mAdditional");
        check(SystemObservation.associations(mapped).known()&&"physical:test".equals(SystemObservation.associations(mapped).entries().get("pad")),"global descriptor map");
        check(!SystemObservation.associations(mapped.replace("uniqueId: ","invalid: ")).known(),"malformed descriptor map rejected");
        check(!SystemObservation.associations(mapped.replace("  mAdditionalDisplayInputProperties:","")).known(),"truncated global map rejected");
        Fake cleanupFailure=new Fake(snap(HD,Frontend.DECK,Input.VERIFIED,true)) {
            @Override public CoreService.Cleanup cleanupInput(boolean staleOnly) {
                return staleOnly?CoreService.Cleanup.NONE:CoreService.Cleanup.BLOCKED;
            }
        };
        try(CoreService c=new CoreService(cleanupFailure,80)){
            cmd(c,START);
            check(cmd(c,STOP).state()==State.DEGRADED,"stop reports incomplete cleanup");
            c.onObservationChanged();Thread.sleep(120);
            check(cleanupFailure.calls.get()==0,"incomplete stop does not automatically resume");
        }
        Fake staleRoute=new Fake(snap(null,Frontend.EMPTY,Input.NONE,false)) {
            private boolean removed;
            @Override public CoreService.Cleanup cleanupInput(boolean staleOnly) {
                if(staleOnly&&!removed){removed=true;return CoreService.Cleanup.CHANGED;}
                return CoreService.Cleanup.NONE;
            }
        };
        try(CoreService c=new CoreService(staleRoute,80)){
            check(cmd(c,START).state()==State.CONFIGURING,"HDMI removal schedules cleanup readback");
            Thread.sleep(200);
            check(cmd(c,STATUS).state()==State.IDLE,"stale cleanup completes before normal idle");
        }
        check(SystemObservation.deckTask(activities,11)==162,"resolve exact Jarn task for explicit focus");
        check(SystemObservation.deckTask(activities,0)==null,"never focus unrelated display");
        check(SystemObservation.deckTask(activities+"\nDisplay #11 (activities from top to bottom):\n    topResumedActivity=ActivityRecord{456 u0 jr.brian.home/jr.brian.jarnfe.shell.JarnDeckActivity t163}",11)==null,"ambiguous Jarn task rejected");
        String gameDump=activities.replace("jr.brian.home/jr.brian.jarnfe.shell.JarnDeckActivity","dev.eden.eden_emulator/.GameActivity");
        check(SystemObservation.frontend(gameDump,11)==Frontend.GAME&&"dev.eden.eden_emulator/.GameActivity#162".equals(SystemObservation.gameTask(gameDump,11)),"known game task identity");
        HomeEventPolicy home=new HomeEventPolicy();
        String down="D/PhoneWindowManagerExt: interceptKeyTi code=3 down=true repeatCount=0 displayId=11 interactive=true";
        String up=down.replace("down=true","down=false");
        check(home.accept(up,100)==null,"Home up alone ignored");
        check(home.accept(down,200)==null&&Integer.valueOf(11).equals(home.accept(up,350)),"paired short external Home");
        check(home.accept(down,500)==null&&home.accept(up,600)==null,"Home debounce");
        check(home.accept(down,2000)==null&&home.accept(up,2900)==null,"long Home ignored");
        check(home.accept(down.replace("displayId=11","displayId=0"),4000)==null&&home.accept(up.replace("displayId=11","displayId=0"),4100)==null,"inner Home ignored");
        check(home.accept(down.replace("code=3","code=96"),5000)==null&&home.accept(up,5100)==null,"other controller key ignored");
        Fake homePlatform=new Fake(snap(HD,Frontend.GAME,Input.VERIFIED,true)) {
            @Override public void returnHome(int displayId,Snapshot expected){calls.incrementAndGet();}
        };
        try(CoreService c=new CoreService(homePlatform,80)){
            cmd(c,START);
            c.onExternalHome(0);Thread.sleep(450);
            check(homePlatform.calls.get()==0,"no inner Home dispatch");
            c.onExternalHome(HD.id());Thread.sleep(650);
            check(homePlatform.calls.get()==1,"Home event reaches single core queue");
            c.onExternalHome(HD.id());cmd(c,STOP);Thread.sleep(450);
            check(homePlatform.calls.get()==1,"stopped service ignores queued Home");
            cmd(c,START);
            c.onExternalHome(HD.id());cmd(c,RESTART);Thread.sleep(450);
            check(homePlatform.calls.get()==1,"old-generation Home ignored after restart");
        }
        Fake protectedHome=new Fake(snap(HD,Frontend.OTHER,Input.VERIFIED,true)) {
            @Override public void returnHome(int displayId,Snapshot expected){calls.incrementAndGet();}
        };
        try(CoreService c=new CoreService(protectedHome,80)){
            cmd(c,START);c.onExternalHome(HD.id());Thread.sleep(450);
            check(protectedHome.calls.get()==0,"unclassified foreground protected from Home");
        }
        // Test stop intent changes independently of UI attachment.
        java.util.concurrent.atomic.AtomicBoolean permitted=new java.util.concurrent.atomic.AtomicBoolean(true);
        Fake revocable=new Fake(snap(HD,Frontend.DECK,Input.NONE,true)){
            @Override public boolean runRequested(){return permitted.get();}
        };
        try(CoreService cc=new CoreService(revocable,80)){
            check(cmd(cc,START).lifecycle()==CoreService.Lifecycle.RUNNING,"lifecycle independent of business");
            permitted.set(false);cc.onObservationChanged();
            check(cmd(cc,STATUS).lifecycle()==CoreService.Lifecycle.STOPPED,"revoked run intent stops dispatch");
        }
        Fake rapid=new Fake(snap(HD,Frontend.DECK,Input.NONE,true));
        try(CoreService cc=new CoreService(rapid,80)){
            cmd(cc,START);cc.onDisplayRemoved(HD.id());rapid.snapshot=snap(HD,Frontend.EMPTY,Input.NONE,false);
            cc.onObservationChanged();cmd(cc,STATUS);
            check(rapid.calls.get()==1,"rapid same-id reconnect re-arms launcher");
            cmd(cc,STOP);
        }
        Fake blocked=new Fake(snap(HD,Frontend.EMPTY,Input.NEEDS_BIND,false)){
            @Override public CoreService.Cleanup cleanupInput(boolean staleOnly){return CoreService.Cleanup.BLOCKED;}
            @Override public void perform(Action action,Snapshot expected){
                if(action!=Action.RESTORE_LAUNCHER)throw new AssertionError("blocked input must never bind");
                calls.incrementAndGet();snapshot=snap(HD,Frontend.DECK,Input.NEEDS_BIND,false);
            }
        };
        try(CoreService cc=new CoreService(blocked,80)){
            cmd(cc,START);awaitState(cc,State.DEGRADED,1000);
            check(blocked.calls.get()==1&&cmd(cc,STATUS).lifecycle()==CoreService.Lifecycle.RUNNING,"input cleanup failure does not block launcher");
            check(cmd(cc,STOP).lifecycle()==CoreService.Lifecycle.CLEANUP_REQUIRED,"incomplete stop separate from running");
        }
        Fake transientRead=new Fake(new Snapshot(true,true,true,false,null,Frontend.UNKNOWN,Input.UNKNOWN,false,false)){
            @Override public void perform(Action action,Snapshot expected){
                calls.incrementAndGet();snapshot=snap(HD,Frontend.DECK,Input.NONE,true);
            }
        };
        try(CoreService cc=new CoreService(transientRead,80)){
            check(cmd(cc,START).state()==State.RECOVERING,"unknown HDMI schedules bounded observation");
            transientRead.snapshot=snap(HD,Frontend.EMPTY,Input.NONE,false);
            awaitState(cc,State.READY,2000);
            check(transientRead.calls.get()==1,"transient discovery recovers without new callback");
        }
        InputRouter emptyRouter=new InputRouter(new InputRouter.Backend(){
            public InputRouter.View read(){throw new AssertionError("no backend query needed");}
            public void add(String a,String b){throw new AssertionError();}
            public void remove(String a){throw new AssertionError();}
        });
        check(emptyRouter.canSkipStaleCleanup(null),"empty owned routes skip redundant cleanup observation");
        java.util.concurrent.atomic.AtomicInteger remoteCalls=new java.util.concurrent.atomic.AtomicInteger();
        Fake remotePlatform=new Fake(snap(HD,Frontend.DECK,Input.NONE,false)){
            @Override public void remote(CoreService.RemoteKey key,Snapshot expected){remoteCalls.incrementAndGet();}
        };
        try(CoreService cc=new CoreService(remotePlatform,80)){
            long gen=cmd(cc,START).generation();
            cc.remote(CoreService.RemoteKey.RIGHT,gen).get(3,TimeUnit.SECONDS);
            check(remoteCalls.get()==1,"explicit remote key dispatch");
            remotePlatform.snapshot=snap(HD,Frontend.OTHER,Input.NONE,false);
            try{cc.remote(CoreService.RemoteKey.OK,gen).get(3,TimeUnit.SECONDS);throw new AssertionError("other accepted");}
            catch(ExecutionException expected){check(remoteCalls.get()==1,"remote protects unrelated app");}
            remotePlatform.snapshot=snap(HD,Frontend.DECK,Input.NONE,false);
            cc.onDisplayRemoved(HD.id());cmd(cc,STATUS);
            try{cc.remote(CoreService.RemoteKey.LEFT,gen).get(3,TimeUnit.SECONDS);throw new AssertionError("stale accepted");}
            catch(ExecutionException expected){check(remoteCalls.get()==1,"remote rejects stale session");}
            cmd(cc,STOP);
            try{cc.remote(CoreService.RemoteKey.HOME,gen).get(3,TimeUnit.SECONDS);throw new AssertionError("stopped accepted");}
            catch(ExecutionException expected){check(remoteCalls.get()==1,"remote rejects stopped service");}
        }
        check(!CoreService.RemoteKey.BACK.permits(Frontend.GAME)&&CoreService.RemoteKey.HOME.permits(Frontend.GAME),"remote limited to deck and explicit known game home");
        InputRouterTests.run();
        passed+=InputRouterTests.passed;
        String coverStage="  * Task{abc #276 type=standard A=10313:jr.brian.home.jarnfe.stage U=0 visible=false visibleRequested=false mode=fullscreen translucent=true sz=1}\n"
            +"    * Hist  #0: ActivityRecord{123 u0 jr.brian.home/jr.brian.jarnfe.shell.JarnStageActivity t276}\n";
        String coverDeck="  * Task{def #277 type=standard A=10313:jr.brian.home.jarnfe.deck U=0 visible=false visibleRequested=false mode=fullscreen translucent=true sz=1}\n"
            +"    * Hist  #0: ActivityRecord{456 u0 jr.brian.home/jr.brian.jarnfe.shell.JarnDeckActivity t277}\n";
        String hdmiHeader="Display #15 (activities from top to bottom):\n";
        String coverHeader="Display #1 (activities from top to bottom):\n";
        String endTasks="  ResumedActivity: ActivityRecord{999 u0 io.github.to_o.gamecenter/gamecenter.app.MainActivity t272}\n\nActivityTaskSupervisor state:\n";
        String stale=coverHeader+coverStage+coverDeck+hdmiHeader+endTasks;
        check(SystemObservation.launcherPlan(stale,15,Frontend.EMPTY).equals(new SystemObservation.LauncherPlan(SystemObservation.LauncherOp.MOVE_STAGE,1,276)),"hotplug migrates existing stage rather than relaunching singleTask");
        String hdmiStage=coverStage.replace("    * Hist","    topResumedActivity=ActivityRecord{123 u0 jr.brian.home/jr.brian.jarnfe.shell.JarnStageActivity t276}\n    * Hist");
        String partial=coverHeader+coverDeck+hdmiHeader+hdmiStage+endTasks;
        check(SystemObservation.launcherPlan(partial,15,Frontend.STAGE).equals(new SystemObservation.LauncherPlan(SystemObservation.LauncherOp.MOVE_DECK,1,277)),"next cycle migrates retained deck");
        check(SystemObservation.launcherPlan(coverHeader+coverDeck+hdmiHeader+endTasks,15,Frontend.EMPTY).op()==SystemObservation.LauncherOp.MOVE_DECK,"deck-only retained task reused");
        check(SystemObservation.launcherPlan(coverHeader+hdmiHeader+endTasks,15,Frontend.EMPTY).op()==SystemObservation.LauncherOp.START_STAGE,"fresh session starts stage once");
        check(SystemObservation.launcherPlan(coverHeader+hdmiHeader+hdmiStage+endTasks,15,Frontend.STAGE).op()==SystemObservation.LauncherOp.SWITCH_DECK,"confirmed HDMI stage switches deck");
        check(SystemObservation.launcherPlan(stale.replace("sz=1","sz=2"),15,Frontend.EMPTY).op()==SystemObservation.LauncherOp.BLOCKED,"mixed task protected");
        check(SystemObservation.launcherPlan(stale.replace("Display #1 (","Display #14 ("),15,Frontend.EMPTY).op()==SystemObservation.LauncherOp.BLOCKED,"other external display protected");
        check(SystemObservation.launcherPlan(stale.replace(endTasks,""),15,Frontend.EMPTY).op()==SystemObservation.LauncherOp.BLOCKED,"truncated activity history protected");
        check(SystemObservation.launcherPlan(coverHeader+coverStage+coverStage+hdmiHeader+endTasks,15,Frontend.EMPTY).op()==SystemObservation.LauncherOp.BLOCKED,"duplicate stage protected");
        check(SystemObservation.launcherPlan(stale,15,Frontend.GAME).op()==SystemObservation.LauncherOp.BLOCKED,"game foreground never migrates");
        String display4k=hdmiLine.replace("displayId 11,","displayId 11, real 3840 x 2160,");
        var target4k=SystemObservation.displays(display4k).target();
        String override4k=display4k.replace("mBaseDisplayInfo","mOverrideDisplayInfo").replace("3840 x 2160","1920 x 1080");
        check(target4k!=null&&new SystemObservation.Size(3840,2160).equals(SystemObservation.logicalSize(display4k,target4k)),"logical size uses base without override");
        check(new SystemObservation.Size(1920,1080).equals(SystemObservation.logicalSize(display4k+"\n"+override4k,target4k)),"4K physical with verified 1080p logical override");
        check(SystemObservation.logicalSize(display4k+"\n"+override4k+"\n"+override4k,target4k)==null,"ambiguous logical size rejected");
        Fake migrateThenResize=new Fake(snap(UHD,Frontend.EMPTY,Input.NONE,false)){
            @Override public void perform(Action action,Snapshot s){
                int n=calls.incrementAndGet();
                if(n==1&&action==Action.RESTORE_LAUNCHER)snapshot=snap(UHD,Frontend.STAGE,Input.NONE,false);
                else if(n==2&&action==Action.RESTORE_LAUNCHER)snapshot=snap(UHD,Frontend.DECK,Input.NONE,true);
                else if(n==3&&action==Action.APPLY_DISPLAY)snapshot=snap(HD,Frontend.DECK,Input.NONE,true);
                else throw new AssertionError("unexpected migration/resize action "+action+" at "+n);
            }
        };
        try(CoreService c=new CoreService(migrateThenResize,80)){
            cmd(c,START);awaitState(c,State.READY,3000);
            check(migrateThenResize.calls.get()==3,"hotplug stage migration then deck migration then UHD logical resize");
            cmd(c,STOP);
        }
        Display physical4k=new Display(6,"physical-A",3840,2160,3840,2160,30,60);
        Display physicalHd=new Display(6,"physical-A",1920,1080,1920,1080,59.94f,59.94f);
        check(physicalHd.physical1080p60()&&physicalHd.displayReady(),"59.94 accepted as 60Hz physical mode");
        check(physicalModeEligible(snap(physical4k,Frontend.EMPTY,Input.NONE,false)),"supported physical mode preferred before launch");
        check(!physicalModeEligible(snap(physical4k,Frontend.GAME,Input.NONE,false)),"physical mode never changes over game");
        check(!physicalModeEligible(snap(UHD,Frontend.EMPTY,Input.NONE,false)),"no advertised 1080p60 means no physical request");
        check(SystemObservation.safePhysicalModeTarget(stale,15,Frontend.EMPTY),"empty HDMI safe for mode selection");
        check(!SystemObservation.safePhysicalModeTarget(partial.replace("    * Hist  #0: ActivityRecord{123 u0 jr.brian.home/jr.brian.jarnfe.shell.JarnStageActivity t276}","    * Hist  #0: ActivityRecord{123 u0 jr.brian.home/jr.brian.jarnfe.shell.JarnStageActivity t276}\n    * Hist  #0: ActivityRecord{999 u0 dev.eden.eden_emulator/.Game t999}"),15,Frontend.STAGE),"hidden game blocks mode selection");
        Fake physicalFirst=new Fake(snap(physical4k,Frontend.EMPTY,Input.NONE,false)){
            @Override public void perform(Action a,Snapshot s){
                int n=calls.incrementAndGet();
                if(n==1&&a==Action.PREFER_HDMI_MODE)snapshot=snap(physicalHd,Frontend.EMPTY,Input.NONE,false);
                else if(n==2&&a==Action.RESTORE_LAUNCHER)snapshot=snap(physicalHd,Frontend.DECK,Input.NONE,true);
                else throw new AssertionError("physical mode must precede launch: "+a);
            }
        };
        try(CoreService c=new CoreService(physicalFirst,80)){
            cmd(c,START);awaitState(c,State.READY,3000);
            check(physicalFirst.calls.get()==2,"verified physical mode then launcher without logical resize");cmd(c,STOP);
        }
        Fake physicalIgnored=new Fake(snap(physical4k,Frontend.EMPTY,Input.NONE,false)){
            @Override public void perform(Action a,Snapshot s){
                int n=calls.incrementAndGet();
                if(n==1&&a==Action.PREFER_HDMI_MODE)return;
                if(n==2&&a==Action.RESTORE_LAUNCHER)snapshot=snap(physical4k,Frontend.DECK,Input.NONE,true);
                else if(n==3&&a==Action.APPLY_DISPLAY)snapshot=snap(new Display(6,"physical-A",3840,2160,1920,1080,30,60),Frontend.DECK,Input.NONE,true);
                else throw new AssertionError("physical fallback failed: "+a);
            }
        };
        try(CoreService c=new CoreService(physicalIgnored,80)){
            cmd(c,START);awaitState(c,State.READY,3000);
            check(physicalIgnored.calls.get()==3,"ignored physical preference bounded then logical fallback");cmd(c,STOP);
        }
        AtomicInteger prepareCalls=new AtomicInteger(),restoreCalls=new AtomicInteger();
        Fake vendor=new Fake(snap(null,Frontend.EMPTY,Input.NONE,false)){
            @Override public boolean prepareDisplay(Snapshot s){prepareCalls.incrementAndGet();return true;}
            @Override public boolean restoreDisplay(){restoreCalls.incrementAndGet();return true;}
            @Override public void perform(Action a,Snapshot s){
                if(a==Action.PREFER_HDMI_MODE)throw new AssertionError("vendor mode must not trigger repeated standard mode switch");
                super.perform(a,s);
                if(a==Action.RESTORE_LAUNCHER)snapshot=snap(physical4k,Frontend.DECK,Input.NONE,true);
                else if(a==Action.APPLY_DISPLAY)snapshot=snap(new Display(6,"physical-A",3840,2160,1920,1080,30,60),Frontend.DECK,Input.NONE,true);
            }
        };
        try(CoreService c=new CoreService(vendor,80)){
            cmd(c,STATUS);check(prepareCalls.get()==0,"vendor mode never armed on cold status");
            cmd(c,START);check(prepareCalls.get()==1,"manual start pre-arms before HDMI");
            vendor.snapshot=snap(physical4k,Frontend.EMPTY,Input.NONE,false);
            c.onObservationChanged();awaitState(c,State.READY,3000);
            check(vendor.calls.get()==2&&prepareCalls.get()==2,"vendor attach revalidated then launcher and logical fallback");
            for(int i=0;i<10;i++)c.onObservationChanged();
            cmd(c,STATUS);check(prepareCalls.get()==2,"no vendor property rewrite on unchanged session callbacks");
            cmd(c,STOP);check(restoreCalls.get()==1,"manual stop restores owned vendor mode");
        }
        Fake hdmiCleanupFailure=new Fake(snap(null,Frontend.EMPTY,Input.NONE,false)){
            @Override public boolean restoreDisplay(){return false;}
        };
        try(CoreService c=new CoreService(hdmiCleanupFailure,80)){
            cmd(c,START);check(cmd(c,STOP).lifecycle()==CoreService.Lifecycle.CLEANUP_REQUIRED,"failed HDMI restore visible and retryable");
        }
        AtomicInteger notices=new AtomicInteger(),observes=new AtomicInteger();
        Fake lowPower=new Fake(snap(null,Frontend.EMPTY,Input.NONE,false)){
            @Override public Snapshot observe(){observes.incrementAndGet();return super.observe();}
            @Override public void statusChanged(){notices.incrementAndGet();}
        };
        try(CoreService c=new CoreService(lowPower,80)){
            cmd(c,START);
            int initial=observes.get(),published=notices.get();
            for(int i=0;i<10;i++)cmd(c,STATUS);
            Thread.sleep(200);
            check(observes.get()==initial&&notices.get()==published,"cached status does not trigger system observation or notice");
            lowPower.snapshot=snap(new Display(6,"physical-A",1920,1080,1920,1080,60,60),Frontend.GAME,Input.VERIFIED,true);
            c.onObservationChanged();awaitState(c,State.GAMING,1000);
            int gameReads=observes.get();
            Thread.sleep(200);
            check(observes.get()==gameReads&&notices.get()>published,"stable game has no periodic diagnostic");
            lowPower.snapshot=snap(new Display(6,"physical-A",1920,1080,1920,1080,60,60),Frontend.GAME,Input.NEEDS_BIND,true);
            c.onObservationChanged();
            cmd(c,STATUS);
            check(lowPower.calls.get()>0,"gamepad event still processed during game");
            cmd(c,STOP);
        }
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        Fake delayed=new Fake(snap(null,Frontend.EMPTY,Input.NONE,false)){
            @Override public Snapshot observe(){
                entered.countDown();
                try{release.await(2,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}
                return super.observe();
            }
        };
        try(CoreService c=new CoreService(delayed,80)){
            var running=c.submit(START);
            check(entered.await(1,TimeUnit.SECONDS)&&!running.cancelBeforeStart(),"running operation cannot claim cancellation");
            check(c.cachedStatus()!=null,"cached status available while observation blocked");
            var queued=c.submit(STOP);
            check(queued.cancelBeforeStart()&&queued.isCancelled(),"queued operation cancelled before execution");
            release.countDown();running.get(3,TimeUnit.SECONDS);
            check(cmd(c,STATUS).lifecycle()==CoreService.Lifecycle.RUNNING,"cancelled stop never executes late");
            cmd(c,STOP);
        }
        Fake foreground=new Fake(snap(physicalHd,Frontend.DECK,Input.NONE,true));
        try(CoreService c=new CoreService(foreground,80)){
            cmd(c,START);
            foreground.snapshot=snap(physicalHd,Frontend.GAME,Input.NONE,true);
            c.onForegroundChanged();awaitState(c,State.GAMING,2000);
            foreground.snapshot=snap(physicalHd,Frontend.DECK,Input.NONE,true);
            c.onForegroundChanged();awaitState(c,State.READY,2000);
            check(foreground.calls.get()==0,"foreground hints refresh state without game interruption");
            cmd(c,STOP);
        }
        check(ResourceValue.validSize("1920x1080")&&!ResourceValue.validSize("0x1080")&&!ResourceValue.validSize("1920x1080;id"),"strict logical size resource");
        check(ResourceValue.validMode("1920 1080 60.000004")&&!ResourceValue.validMode("1920 1080 NaN")&&!ResourceValue.validMode("1920 1080 60;id"),"strict physical mode resource");
        check(ResourceValue.sameMode("1920 1080 60","1920 1080 60.000004")&&!ResourceValue.sameMode("1920 1080 59.94","1920 1080 60")&&!ResourceValue.sameMode(null,"1920 1080 60"),"compare exact mode with float readback tolerance");
        System.out.println("TOTAL PASS: "+passed);
    }
}
