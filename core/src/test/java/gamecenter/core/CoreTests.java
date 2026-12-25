package gamecenter.core;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static gamecenter.core.CorePolicy.*;
import static gamecenter.core.CoreService.Command.*;

public final class CoreTests {
    private static int passed;
    static final Display UHD = new Display(6,"physical:test",3840,2160,30,60);
    static final Display HD = new Display(6,"physical:test",1920,1080,59.94f,60);
    static Snapshot snap(Display d, Frontend f) {
        return new Snapshot(true,true,true,true,d,f,TvHandoff.Focus.UNKNOWN,f==Frontend.EMPTY||f==Frontend.LIBRARY);
    }
    static void check(boolean value, String name) {
        if (!value) throw new AssertionError(name);
        passed++; System.out.println("PASS " + name);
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
    private static CoreService.Status observed(CoreService c) throws Exception {
        c.onObservationChanged();
        return cmd(c,STATUS); // queue barrier
    }
    private static CoreService.Status awaitMode(CoreService c,CoreService.ModeStatus mode) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        CoreService.Status last;
        do{
            last=cmd(c,STATUS);
            if(last.mode()==mode)return last;
            Thread.sleep(5);
        }while(System.nanoTime()<deadline);
        throw new AssertionError("expected "+mode+", got "+last);
    }
    private static void testManualHdmi() throws Exception {
        final class ManualFake extends Fake{
            int selected,armed,finished,sink=1;
            boolean approved=true,releaseOk=true,cleanupDisputed=false;
            ManualFake(){super(snap(UHD,Frontend.LIBRARY));}
            public CoreService.ModeReceipt requestManualPhysicalMode(Snapshot s){selected++;return CoreService.ModeReceipt.ALREADY_PREFERRED;}
            public boolean prepareManualReplug(Snapshot s) throws CoreService.ReplugCleanupUnverified{if(cleanupDisputed)throw new CoreService.ReplugCleanupUnverified(new Exception("test"));if(approved)armed++;return approved;}
            public boolean finishManualReplug(){finished++;return releaseOk;}
            public int replugSink(Snapshot s){return s.hdmi()==null?0:sink;}
        }
        ManualFake f=new ManualFake();
        try(CoreService c=new CoreService(f,15,250)){
            long gen=cmd(c,START).generation();
            awaitMode(c,CoreService.ModeStatus.NOT_APPLIED);
            check(f.armed==0,"auto never arms compatibility selector");
            c.submit(MANUAL_1080,gen).get(3,TimeUnit.SECONDS);
            awaitMode(c,CoreService.ModeStatus.PREFERENCE_NOT_APPLIED);
            check(f.selected==1 && f.armed==0,"explicit retry dispatches once; preference is not physical success");
            for(var blocked:new Snapshot[]{snap(UHD,Frontend.GAME),snap(UHD,Frontend.UNKNOWN),snap(UHD,Frontend.OTHER),
                snap(HD,Frontend.EMPTY),snap(null,Frontend.EMPTY),snap(new Display(6,"physical:test",3440,1440,60,60),Frontend.EMPTY),
                snap(new Display(7,"physical:other",3840,2160,30,60),Frontend.EMPTY),
                snap(new Display(6,"physical:test",3840,2160,30,0),Frontend.EMPTY),
                new Snapshot(true,true,true,true,UHD,Frontend.LIBRARY,TvHandoff.Focus.TV,false)}){
                f.snapshot=blocked;
                for(var op:new CoreService.Command[]{MANUAL_1080,CONFIRM_REPLUG}){
                    try{c.submit(op,gen).get();throw new AssertionError("unsafe selection accepted");}
                    catch(ExecutionException expected){check(f.selected==1 && f.armed==0,"fresh state rejects "+op+" "+blocked.frontend());}
                }
            }
            f.snapshot=snap(UHD,Frontend.LIBRARY);
            try{c.submit(CONFIRM_REPLUG,gen-1).get();throw new AssertionError("stale generation");}
            catch(ExecutionException expected){check(f.armed==0,"dialog's stale generation cannot arm");}
            f.approved=false;
            check(c.submit(CONFIRM_REPLUG,gen).get().mode()==CoreService.ModeStatus.REPLUG_BLOCKED
                && f.armed==0,"unsupported sink cannot arm and never prompts unplug");
            f.approved=true;
            check(c.submit(CONFIRM_REPLUG,gen).get().mode()==CoreService.ModeStatus.REPLUG_ARMED,"explicit same-TV handshake needs physical readback");
            try{c.submit(CONFIRM_REPLUG,gen).get();throw new AssertionError("duplicate arm");}
            catch(ExecutionException expected){check(f.armed==1,"no overlapping compatibility windows");}
            awaitMode(c,CoreService.ModeStatus.REPLUG_EXPIRED);
            check(f.finished==1&&f.selected==1,"timeout releases window without resubmission");
            c.submit(CONFIRM_REPLUG,gen).get();
            c.onDisplayRemoved(UHD.id());
            f.snapshot=snap(null,Frontend.EMPTY); observed(c);
            check(f.finished==1,"expected unplug may await same television");
            f.snapshot=snap(new Display(9,"physical:test",1920,1080,60,60),Frontend.LIBRARY);
            check(observed(c).observation().hdmi().physical1080p60()&&f.finished==2,"verified same-TV replug releases immediately, new display id");
        }
        ManualFake dciAllowed=new ManualFake();
        dciAllowed.snapshot=snap(new Display(6,"physical:dci",4096,2160,30,60),Frontend.LIBRARY);
        try(CoreService c=new CoreService(dciAllowed,12,500)){
            long gen=cmd(c,START).generation();
            awaitMode(c,CoreService.ModeStatus.NOT_APPLIED);
            check(dciAllowed.armed==0,"approved DCI still never automatically arms vendor selector");
            check(c.submit(CONFIRM_REPLUG,gen).get().mode()==CoreService.ModeStatus.REPLUG_ARMED
                && dciAllowed.armed==1,"explicit confirmed DCI replug may arm after exact platform approval");
            dciAllowed.sink=-1;dciAllowed.snapshot=snap(UHD,Frontend.LIBRARY);observed(c);
            check(dciAllowed.finished==1,"different sink cancels DCI lease immediately");
        }
        ManualFake qhd=new ManualFake(); qhd.snapshot=snap(new Display(6,"physical:qhd",2560,1440,60,60),Frontend.LIBRARY);
        try(CoreService c=new CoreService(qhd,12,250)){
            long gen=cmd(c,START).generation();
            check(cmd(c,STATUS).mode()==CoreService.ModeStatus.NON_4K&&qhd.calls.get()==0,"QHD untouched until explicit button press");
            c.submit(MANUAL_1080,gen).get();
            awaitMode(c,CoreService.ModeStatus.PREFERENCE_NOT_APPLIED);
            check(qhd.selected==1 && qhd.calls.get()==0,"manual QHD request once; no false physical success");
            try{c.submit(CONFIRM_REPLUG,gen).get();throw new AssertionError("QHD vendor lease");}
            catch(ExecutionException expected){check(qhd.armed==0,"QHD never arms global selector");}
            qhd.snapshot=snap(new Display(6,"physical:qhd",1920,1080,60,60),Frontend.LIBRARY);
            check(observed(c).mode()==CoreService.ModeStatus.VERIFIED,"manual QHD switch requires matching physical 1080p60 readback");
        }
        ManualFake disputed=new ManualFake();disputed.cleanupDisputed=true;
        try(CoreService c=new CoreService(disputed,12,250)){
            long gen=cmd(c,START).generation();awaitMode(c,CoreService.ModeStatus.NOT_APPLIED);
            check(c.submit(CONFIRM_REPLUG,gen).get().mode()==CoreService.ModeStatus.REPLUG_CLEANUP_FAILED,
                "indeterminate arm never prompts replug and surfaces rollback failure");
        }
        ManualFake failed=new ManualFake();
        try(CoreService c=new CoreService(failed,10,500)){
            long gen=cmd(c,START).generation();awaitMode(c,CoreService.ModeStatus.NOT_APPLIED);
            c.submit(CONFIRM_REPLUG,gen).get();failed.releaseOk=false;
            failed.snapshot=snap(new Display(9,"physical:test",1920,1080,60,60),Frontend.LIBRARY);
            var result=observed(c);
            check(result.observation().hdmi().physical1080p60() && result.mode()==CoreService.ModeStatus.REPLUG_CLEANUP_FAILED,
                "actual 1080 never hides failed lease cleanup, including on new display id");
            c.onDisplayRemoved(9);failed.snapshot=snap(null,Frontend.EMPTY);
            check(observed(c).mode()==CoreService.ModeStatus.REPLUG_CLEANUP_FAILED,"cleanup warning survives unplug");
        }
        for(boolean changed:new boolean[]{true,false}){
            ManualFake x=new ManualFake();
            try(CoreService c=new CoreService(x,12,500)){
                long gen=cmd(c,START).generation();awaitMode(c,CoreService.ModeStatus.NOT_APPLIED);
                c.submit(CONFIRM_REPLUG,gen).get();
                if(changed){x.sink=-1;x.snapshot=snap(new Display(8,"physical:other",2560,1440,60,60),Frontend.EMPTY);
                    observed(c);
                }else cmd(c,STOP);
                check(x.finished==1&&x.armed==1,"cancel once on "+(changed?"different connected sink":"manual stop"));
            }
        }
    }
    private static void testHdmiReconcile() throws Exception {
        // One known Hisense-like session: empty 1080 -> explicit handoff -> library at physical UHD@30.
        for(boolean failHandoff:new boolean[]{false,true}){
            AtomicInteger handoffs=new AtomicInteger(),preferences=new AtomicInteger();
            Fake f=new Fake(snap(HD,Frontend.EMPTY)){
                @Override public void perform(Action action,Snapshot s){
                    if(action==Action.OPEN_LIBRARY){
                        handoffs.incrementAndGet();
                        if(failHandoff)throw new IllegalStateException("failed handoff");
                        snapshot=snap(HD,Frontend.LIBRARY);
                    }else if(action==Action.PREFER_HDMI_MODE)preferences.incrementAndGet();
                    else throw new AssertionError(action);
                }
            };
            try(CoreService c=new CoreService(f,30)){
                long gen=cmd(c,START).generation();
                var handoff=c.submit(OPEN_LIBRARY,gen).get(3,TimeUnit.SECONDS);
                check(failHandoff?handoff.state()==State.DEGRADED:awaitState(c,State.READY,2000).observation().frontend()==Frontend.LIBRARY,
                    "handoff reported independently; fail="+failHandoff);
                f.snapshot=snap(UHD,Frontend.LIBRARY);
                var late=observed(c);
                check(late.mode()==CoreService.ModeStatus.REQUESTED && preferences.get()==1 && handoffs.get()==1,
                    "late UHD on verified library requests once even after handoff; fail="+failHandoff);
                f.snapshot=snap(UHD,Frontend.GAME);
                check(observed(c).state()==State.GAMING,"game protected during physical readback");
                f.snapshot=snap(HD,Frontend.GAME); // no callback: outstanding physical read must survive game appearance
                var actual=awaitMode(c,CoreService.ModeStatus.VERIFIED);
                check(actual.state()==State.GAMING && actual.observation().hdmi().physical1080p60() && preferences.get()==1,
                    "timer confirms actual physical 59.94 while gaming; no game write");
                f.snapshot=snap(UHD,Frontend.LIBRARY);
                check(observed(c).mode()==CoreService.ModeStatus.NOT_APPLIED && preferences.get()==1,"later drift cannot replay write");
                c.onDisplayRemoved(UHD.id());
                check(observed(c).generation()!=gen && preferences.get()==2,"genuine reattach starts a fresh bounded session");
            }
        }
        AtomicInteger physicalReads=new AtomicInteger();
        Fake hidden=new Fake(new Snapshot(true,true,true,true,UHD,Frontend.LIBRARY)){
            @Override public Snapshot observe(){physicalReads.incrementAndGet();return super.observe();}
        };
        try(CoreService c=new CoreService(hidden,25)){
            check(cmd(c,START).mode()==CoreService.ModeStatus.PROTECTED && hidden.calls.get()==0,"mixed library evidence prevents dispatch");
            hidden.snapshot=snap(UHD,Frontend.OTHER);
            check(observed(c).mode()==CoreService.ModeStatus.PROTECTED && hidden.calls.get()==0,"foreign task protected");
            hidden.snapshot=snap(UHD,Frontend.LIBRARY);
            check(observed(c).mode()==CoreService.ModeStatus.REQUESTED && hidden.calls.get()==1,"later clean task proof eligible");
            check(awaitMode(c,CoreService.ModeStatus.NOT_APPLIED).state()==State.READY,"unchanged 4K truthfully reported with library still visible");
            int probes=physicalReads.get();Thread.sleep(110);
            check(physicalReads.get()==probes && hidden.calls.get()==1,"no polling or redispatch after read budget expires");
        }
        for(int outcome:new int[]{0,1,2,3}){
            Fake f=new Fake(snap(UHD,Frontend.EMPTY)){
                @Override public CoreService.ModeReceipt requestPhysicalMode(Snapshot s) throws Exception {
                    calls.incrementAndGet();
                    if(outcome==1)throw new CoreService.ModeBlocked();
                    if(outcome==2)throw new IllegalStateException("private diagnostic");
                    if(outcome==3)throw new SecurityException("could follow write");
                    return CoreService.ModeReceipt.ALREADY_PREFERRED;
                }
            };
            try(CoreService c=new CoreService(f,18)){
                var r=cmd(c,START);
                var expect=outcome==0?CoreService.ModeStatus.ALREADY_PREFERRED:
                    outcome==1?CoreService.ModeStatus.REQUEST_BLOCKED:CoreService.ModeStatus.REQUEST_FAILED;
                check(r.mode()==expect && !r.reason().contains("private"),"distinct no-write/rejection receipt "+outcome);
                Thread.sleep(140);r=observed(c);
                check(r.mode()==(outcome==0?CoreService.ModeStatus.PREFERENCE_NOT_APPLIED:expect) && f.calls.get()==1,
                    "failure/existing preference never claims actual 1080 or writes twice "+outcome);
            }
        }
        // A definite pre-write mode race can rearm, but only after an observed non-UHD epoch.
        Fake changed=new Fake(snap(UHD,Frontend.LIBRARY)){
            @Override public CoreService.ModeReceipt requestPhysicalMode(Snapshot s){
                return calls.incrementAndGet()==1?CoreService.ModeReceipt.TARGET_CHANGED:CoreService.ModeReceipt.SUBMITTED;
            }
        };
        try(CoreService c=new CoreService(changed,35)){
            var first=cmd(c,START);
            check(first.mode()==CoreService.ModeStatus.TARGET_CHANGED && changed.calls.get()==1,"explicit pre-write skip is not a submitted preference");
            for(int i=0;i<6;i++)observed(c);
            check(changed.calls.get()==1,"stable UHD callbacks cannot replay pre-write skip");
            changed.snapshot=snap(HD,Frontend.LIBRARY);
            check(observed(c).mode()==CoreService.ModeStatus.PHYSICAL_1080P60,"independent physical read rearms known no-write");
            changed.snapshot=snap(UHD,Frontend.LIBRARY);
            check(observed(c).mode()==CoreService.ModeStatus.REQUESTED && changed.calls.get()==2,"later transition allows first actual write");
            changed.snapshot=snap(HD,Frontend.LIBRARY);awaitMode(c,CoreService.ModeStatus.VERIFIED);
            changed.snapshot=snap(UHD,Frontend.LIBRARY);
            var focus=c.submit(READ_TV_FOCUS,first.generation()).get(2,TimeUnit.SECONDS);
            check(focus.observation().hdmi().physicalUhd4k() && focus.mode()==CoreService.ModeStatus.NOT_APPLIED && changed.calls.get()==2,
                "fresh read-only focus does not show stale 1080p confirmation or replay");
        }
        Fake overlap=new Fake(snap(UHD,Frontend.EMPTY)){
            @Override public void perform(Action a,Snapshot s){
                calls.incrementAndGet();
                if(a==Action.OPEN_LIBRARY)snapshot=snap(UHD,Frontend.LIBRARY);
            }
        };
        try(CoreService c=new CoreService(overlap,80)){
            long gen=cmd(c,START).generation();
            check(c.submit(OPEN_LIBRARY,gen).get(2,TimeUnit.SECONDS).pending()==Action.OPEN_LIBRARY && overlap.calls.get()==2,
                "explicit handoff may proceed while only a read-only mode confirmation is pending");
            check(awaitMode(c,CoreService.ModeStatus.NOT_APPLIED).observation().frontend()==Frontend.LIBRARY && overlap.calls.get()==2,
                "handoff success neither verifies nor cancels independent physical confirmation");
        }
        for(Display d:new Display[]{new Display(6,"physical:test",2560,1440,60,60),
                new Display(6,"physical:test",1920,1080,120,60),new Display(6,"physical:test",4000,2160,60,60)}){
            Fake keep=new Fake(snap(d,Frontend.LIBRARY));
            try(CoreService c=new CoreService(keep,20)){
                check(cmd(c,START).mode()==CoreService.ModeStatus.NON_4K && keep.calls.get()==0,
                    "library never changes non-target "+d.physicalWidth()+"x"+d.physicalHeight()+"@"+d.physicalHz());
            }
        }
        Fake dci=new Fake(snap(new Display(6,"physical:test",4096,2160,30,60),Frontend.LIBRARY));
        try(CoreService c=new CoreService(dci,20)){
            long gen=cmd(c,START).generation();
            awaitMode(c,CoreService.ModeStatus.NOT_APPLIED);
            check(dci.calls.get()==1,"DCI 4096x2160 receives exactly one standard automatic request");
            check(c.submit(CONFIRM_REPLUG,gen).get().mode()==CoreService.ModeStatus.REPLUG_BLOCKED
                && dci.calls.get()==1,"DCI without an approved exact sink profile is blocked");
        }
        Fake noTarget=new Fake(snap(new Display(6,"physical:test",3840,2160,30,0),Frontend.LIBRARY));
        try(CoreService c=new CoreService(noTarget,20)){
            check(cmd(c,START).mode()==CoreService.ModeStatus.NO_TARGET && noTarget.calls.get()==0,"missing EDID target untouched");
        }
    }
    private static void testDisplayCleanup() throws Exception {
        var tv=new SystemObservation.Hdmi(7,"local:100");
        var monitor=new SystemObservation.Hdmi(7,"local:200"); // reused Android display ID
        var a=new SystemObservation.Displays(true,tv);
        var b=new SystemObservation.Displays(true,monitor);
        var offline=new SystemObservation.Displays(true,null);
        var unknown=new SystemObservation.Displays(false,null);
        class Switching extends Fake {
            final java.util.List<String> rows=new java.util.ArrayList<>(java.util.List.of(tv.uniqueId()));
            boolean marker=true, globalOk=true, safe=true;
            int writes;
            SystemObservation.Displays displays=b;
            Switching(){super(snap(new Display(7,monitor.uniqueId(),2560,1440,60,60),Frontend.EMPTY));}
            public boolean cleanupPending(){return marker;}
            public void setCleanupPending(boolean value){marker=value;}
            int restore(DisplayCleanup.Probe probe) throws Exception {
                return DisplayCleanup.finish(rows,id->id,probe,(id,target)->{
                    if(!safe || !id.equals(target.uniqueId()))return false;
                    writes++;
                    return rows.remove(id);
                });
            }
            public boolean restoreDisplay() throws Exception {return globalOk && restore(()->displays)>=0;}
        }
        Switching p=new Switching();
        try(CoreService c=new CoreService(p,20)){
            check(cmd(c,START).lifecycle()==CoreService.Lifecycle.CLEANUP_REQUIRED,"legacy marker still requires explicit cleanup");
            p.globalOk=false;
            check(cmd(c,STOP).lifecycle()==CoreService.Lifecycle.CLEANUP_REQUIRED&&p.marker,"global failure cannot be deferred");
            p.globalOk=true;p.displays=unknown;
            check(cmd(c,STOP).lifecycle()==CoreService.Lifecycle.CLEANUP_REQUIRED&&p.marker,"ambiguous displays block cleanup");
            p.displays=b;
            check(cmd(c,STOP).lifecycle()==CoreService.Lifecycle.STOPPED&&!p.marker&&p.rows.size()==1&&p.writes==0,"other QHD screen allows stop without losing old TV");
        }
        try(CoreService c=new CoreService(p,20)){
            check(cmd(c,START).state()==State.READY&&p.calls.get()==0,"recreated service ready without QHD mode change");
            p.rows.add(monitor.uniqueId());
            check(cmd(c,STOP).lifecycle()==CoreService.Lifecycle.STOPPED&&p.rows.equals(java.util.List.of(tv.uniqueId()))&&p.writes==1,"restore only connected monitor");
        }
        check(p.restore(()->offline)==1&&p.writes==1,"unplugged journal retained");
        AtomicInteger reads=new AtomicInteger();
        check(p.restore(()->reads.getAndIncrement()==0?b:a)==-1&&p.writes==1,"replug during defer requires retry");
        p.safe=false;
        check(p.restore(()->a)==-1&&p.rows.size()==1,"busy original TV retains record");
        p.safe=true;
        check(p.restore(()->a)==0&&p.rows.isEmpty()&&p.writes==2,"returning TV restored on explicit stop");
        check(p.restore(()->unknown)==0&&p.writes==2,"repeat cleanup is idempotent");
    }

    private static void testStability() throws Exception {
        testDisplayCleanup();
        for(int outcome:new int[]{0,1,2}){
            Fake p=new Fake(snap(UHD,Frontend.EMPTY)){
                public CoreService.ModeReceipt requestPhysicalMode(Snapshot s)throws Exception {
                    calls.incrementAndGet();if(outcome==0)throw new CoreService.ModeBlocked();
                    if(outcome==1)throw new java.io.IOException("unconfirmed");return CoreService.ModeReceipt.SUBMITTED;
                }};
            try(CoreService c=new CoreService(p,25)){
                cmd(c,START);for(int n=0;n<5;n++)observed(c);
                check(p.calls.get()==1,"no replay from callback storms "+outcome);
                p.snapshot=snap(UHD,Frontend.UNKNOWN);observed(c);p.snapshot=snap(UHD,Frontend.LIBRARY);observed(c);
                check(p.calls.get()==1,"unknown task is not an observed safe edge "+outcome);
                for(int n=0;n<3;n++){
                    p.snapshot=snap(UHD,Frontend.GAME);observed(c);p.snapshot=snap(UHD,Frontend.LIBRARY);observed(c);
                }
                check(p.calls.get()==(outcome==0?2:1),"one retry only on confirmed zero-write and safe edge "+outcome);
            }
        }
        final class P extends Fake {
            boolean marker,normalJournal=true;
            P(){super(snap(UHD,Frontend.LIBRARY));}
            public boolean cleanupPending(){return marker;}
            public void setCleanupPending(boolean b){marker=b;}
            public boolean restoreDisplay(){
                if(snapshot.hdmi()==null||!snapshot.hdmi().uniqueId().equals(UHD.uniqueId())||snapshot.frontend()!=Frontend.LIBRARY)return false;
                normalJournal=false;return true;
            }
        }
        P p=new P();
        try(CoreService c=new CoreService(p,20)){
            check(cmd(c,START).lifecycle()==CoreService.Lifecycle.RUNNING&&p.normalJournal,"normal live journal is not a failed stop");
            p.snapshot=snap(null,Frontend.EMPTY);observed(c);
            check(cmd(c,STOP).lifecycle()==CoreService.Lifecycle.CLEANUP_REQUIRED&&p.marker,"persist failed STOP");
            check(cmd(c,START).lifecycle()==CoreService.Lifecycle.CLEANUP_REQUIRED,"START cannot erase pending cleanup");
        }
        try(CoreService c=new CoreService(p,20)){
            check(cmd(c,STATUS).lifecycle()==CoreService.Lifecycle.CLEANUP_REQUIRED,"recreated core sees incomplete stop");
            p.snapshot=snap(new Display(UHD.id(),"physical:B",1920,1080,60,60),Frontend.LIBRARY);
            check(cmd(c,STOP).lifecycle()==CoreService.Lifecycle.CLEANUP_REQUIRED,"unverified platform failure remains blocking");
            p.snapshot=snap(HD,Frontend.GAME);check(cmd(c,STOP).lifecycle()==CoreService.Lifecycle.CLEANUP_REQUIRED,"game prevents stop cleanup");
            p.snapshot=snap(HD,Frontend.LIBRARY);check(cmd(c,STOP).lifecycle()==CoreService.Lifecycle.STOPPED&&!p.marker,"verified cleanup clears marker");
        }
        class R implements CheckedRestore.Access{
            int ids,writes,reads,loseAt,changeAt;String v="own";
            public boolean identity(){return ++ids!=loseAt;}
            public String read(){if(++reads==changeAt)v="external";return v;}
            public boolean same(String a,String b){return java.util.Objects.equals(a,b);}
            public void guard(){}public void write(String next){writes++;v=next;}
        }
        R r=new R();check(CheckedRestore.finish(r,"own",null)&&r.writes==1&&r.v==null,"verified owned value restored");
        r=new R();r.v="external";check(CheckedRestore.finish(r,"own",null)&&r.writes==0,"verified external value not overwritten");
        r=new R();r.v="external";r.loseAt=3;check(!CheckedRestore.finish(r,"own",null)&&r.writes==0,"lost identity before forget keeps row");
        r=new R();r.loseAt=5;check(!CheckedRestore.finish(r,"own",null)&&r.writes==0,"lost identity before restore keeps row");
        r=new R();r.changeAt=3;check(!CheckedRestore.finish(r,"own",null)&&r.writes==0,"external change before restore keeps row");
        r=new R();r.loseAt=7;check(!CheckedRestore.finish(r,"own",null)&&r.writes==1,"lost identity after write keeps row");
    }
    private static void testGamePicker() throws Exception {
        class Probe extends Fake {
            boolean safe=true;
            Probe(){super(snap(HD,Frontend.EMPTY));}
            public boolean allowGameLaunch(Snapshot s){return safe;}
        }
        Probe p=new Probe();
        try(CoreService c=new CoreService(p,20)){
            long token=cmd(c,START).generation();
            for(var front:Frontend.values()){
                p.snapshot=snap(HD,front);
                boolean ok=false;
                try{ok=c.submit(PREPARE_GAME,token).get(2,TimeUnit.SECONDS).observation().hdmi().equals(HD);}
                catch(ExecutionException e){if(!(e.getCause() instanceof IllegalStateException))throw e;}
                check(ok==(front==Frontend.EMPTY||front==Frontend.LIBRARY),"game preflight front "+front);
            }
            for(int i=0;i<5;i++){
                p.safe=i!=3;
                p.snapshot=snap(i==0?null:i==1?new Display(HD.id(),"physical:other",1920,1080,60,60):HD,Frontend.EMPTY);
                if(i==4)cmd(c,STOP);
                try{c.submit(PREPARE_GAME,i==2?token+1:token).get(2,TimeUnit.SECONDS);throw new AssertionError("unsafe game preflight");}
                catch(ExecutionException e){check(e.getCause() instanceof IllegalStateException,"reject "+java.util.List.of("disconnect","reused id","old generation","unsafe task","stop").get(i));}
            }
            check(p.calls.get()==0,"no privileged launch on game preflight");
        }
    }

    public static void main(String[] args) throws Exception {
        testGamePicker();
        testStability();
        check(ManualRunIntent.allowed(ManualRunIntent.encode(true)), "manual run authorization");
        check(!ManualRunIntent.allowed(ManualRunIntent.encode(false)), "manual stop revokes authorization");
        check(!ManualRunIntent.allowed("AUTO_RUN\n")&&!ManualRunIntent.allowed("AUTO_STOP\n"), "legacy automatic intent rejected");
        check(!ManualRunIntent.allowed(null)&&!ManualRunIntent.allowed("MANUAL_RUN")&&!ManualRunIntent.allowed("CORRUPT"), "missing or corrupt intent rejected");
        String hdmiLine="    mBaseDisplayInfo=DisplayInfo{\"HDMI 屏幕\", displayId 11, FLAG_TRUSTED, type EXTERNAL, uniqueId \"physical:test\", address {port=1}}";
        String internal="    mBaseDisplayInfo=DisplayInfo{\"Built-in\", displayId 0, type INTERNAL}";
        var displays=SystemObservation.displays(internal+"\n"+hdmiLine);
        check(displays.known()&&displays.target().id()==11,"physical HDMI detection");
        String namedTv=hdmiLine.replace("HDMI 屏幕","海信电视");
        check(SystemObservation.displays(namedTv).equals(displays),"named trusted physical external, no HDMI string");
        check(SystemObservation.displays(namedTv.replace("type EXTERNAL","type WIFI")).target()==null,"unrelated wireless display not accepted");
        check(SystemObservation.displays(namedTv.replace("type EXTERNAL","type VIRTUAL")).target()==null,"nonphysical virtual display not accepted");
        check(!SystemObservation.displays(namedTv.replace("port=1","port=unknown")).known(),"unknown physical port not accepted");
        check(!SystemObservation.displays(namedTv.replace("FLAG_TRUSTED","FLAG_PRIVATE")).known(),"private non-HDMI named target rejected");
        check(!SystemObservation.displays(namedTv+"\n"+hdmiLine.replace("displayId 11","displayId 12")).known(),"two physical outputs ambiguous by identity, not name");
        var oneUiHdmi=SystemObservation.displays(hdmiLine.replace("physical:test","local:123456"));
        check(oneUiHdmi.known()&&oneUiHdmi.target().uniqueId().equals("local:123456"),"One UI local physical display ID");
        check(!SystemObservation.displays(hdmiLine.replace("physical:test","virtual:123456")).known(),"virtual unique ID rejected");
        check(!SystemObservation.displays(hdmiLine.replace("address {port=1}","address null")).known(),"missing physical port rejected");
        check(!SystemObservation.isPhysicalUniqueId("local:")&&!SystemObservation.isPhysicalUniqueId("local:a b"),"malformed local ID rejected");
        check(!SystemObservation.displays(hdmiLine+"\n"+hdmiLine.replace("displayId 11","displayId 12")).known(),"ambiguous HDMI rejected");
        check(!SystemObservation.displays(hdmiLine.replace("FLAG_TRUSTED","FLAG_PRIVATE")).known(),"untrusted HDMI rejected");
        check(SystemObservation.displays(internal).known()&&SystemObservation.displays(internal).target()==null,"known absent HDMI");
        check(!SystemObservation.displays("garbled").known(),"unrecognized display output");
        String display4k=hdmiLine.replace("displayId 11,","displayId 11, real 3840 x 2160,");
        var target4k=SystemObservation.displays(display4k).target();
        String override4k=display4k.replace("mBaseDisplayInfo","mOverrideDisplayInfo").replace("3840 x 2160","1920 x 1080");
        check(target4k!=null&&new SystemObservation.Size(3840,2160).equals(SystemObservation.logicalSize(display4k,target4k)),"logical size uses base without override");
        check(new SystemObservation.Size(1920,1080).equals(SystemObservation.logicalSize(display4k+"\n"+override4k,target4k)),"4K physical with verified 1080p logical override");
        check(SystemObservation.logicalSize(display4k+"\n"+override4k+"\n"+override4k,target4k)==null,"ambiguous logical size rejected");

        String header="Display #6 (activities from top to bottom):\n";
        String cover="Display #1 (activities from top to bottom):\n";
        String tail="  ResumedActivity: ActivityRecord{999 u0 another/.App t272}\n\nActivityTaskSupervisor state:\n";
        String library=SystemObservation.LIBRARY;
        String game=SystemObservation.PACKAGE+"/dev.nxnative.android.GameActivity";
        String stack="  * Task{abc #1 type=standard U=0 visible=true mode=fullscreen sz=1}\n"
            +"    topResumedActivity=ActivityRecord{123 u0 "+library+" t1}\n"
            +"    * Hist  #0: ActivityRecord{123 u0 "+library+" t1}\n";
        String empty=cover+header+tail;
        String libraryDump=cover+header+stack+tail;
        check(SystemObservation.frontend(empty,6)==Frontend.EMPTY,"empty TV with global resumed line");
        check(SystemObservation.frontend(libraryDump,6)==Frontend.LIBRARY,"exact exported library");
        check(SystemObservation.frontend(libraryDump.replace(library,game),6)==Frontend.GAME,"exact game protected");
        check(SystemObservation.frontend(libraryDump.replace(library,library+"Extra"),6)==Frontend.OTHER,"no prefix match");
        check(SystemObservation.frontend(libraryDump.replace(" u0 "," u10 "),6)==Frontend.UNKNOWN,"other user protected");
        check(SystemObservation.frontend(libraryDump+header,1)==Frontend.UNKNOWN,"never a cover target");
        check(SystemObservation.frontend(header+header+tail,6)==Frontend.UNKNOWN,"duplicate display rejected");
        check(SystemObservation.frontend(header+stack+stack+tail,6)==Frontend.UNKNOWN,"duplicate foreground rejected");
        check(SystemObservation.frontend(header,6)==Frontend.UNKNOWN,"truncated empty section rejected");
        check(SystemObservation.frontend(cover+tail,6)==Frontend.UNKNOWN,"missing external section rejected");
        check(SystemObservation.frontend(header+"  * Task{unresolved}\n"+tail,6)==Frontend.UNKNOWN,"unresolved task not empty");
        String owned="RootTask id=874 bounds=[0,0][748,720] displayId=1 userId=0\n"
            +" configuration={1.0 ?mcc0mnc}\n"
            +"  taskId=874: "+library+" bounds=[0,0][748,720] userId=0 visible=false topActivity=ComponentInfo{"+library+"}\n";
        String unrelated=owned.replace("874","3").replace(SystemObservation.PACKAGE,"com.android.systemui");
        check(TvHandoff.plan(unrelated,6,Frontend.EMPTY).op()==TvHandoff.Operation.LAUNCH,"cold start without Peanuts task");
        check(TvHandoff.plan(owned,6,Frontend.EMPTY).equals(new TvHandoff.Plan(TvHandoff.Operation.MOVE,874,874,1)),"existing cover root moved even if not visible");
        check(TvHandoff.plan(owned.replace("displayId=1","displayId=6"),6,Frontend.LIBRARY).op()==TvHandoff.Operation.FOCUS,"already on TV: refocus");
        check(TvHandoff.plan(owned,6,Frontend.OTHER).op()==TvHandoff.Operation.BLOCK,"never displace a foreign app");
        check(TvHandoff.plan(owned.replace("userId=0","userId=10"),6,Frontend.EMPTY).op()==TvHandoff.Operation.BLOCK,"foreign user task protected");
        check(TvHandoff.plan(owned+unrelated.substring(unrelated.indexOf("  taskId")),6,Frontend.EMPTY).op()==TvHandoff.Operation.BLOCK,"mixed root never moved");
        check(TvHandoff.plan(owned+owned.replace("874","875"),6,Frontend.EMPTY).op()==TvHandoff.Operation.BLOCK,"ambiguous roots protected");
        check(TvHandoff.plan(owned+owned.replace("874","875").replace("ComponentInfo{"+library,"ComponentInfo{"+game),6,Frontend.EMPTY).root()==875,"current game preferred over old library");
        String tvLibrary=owned.replace("displayId=1","displayId=6");
        String coverGame=owned.replace("874","875").replace("ComponentInfo{"+library,"ComponentInfo{"+game);
        check(TvHandoff.plan(tvLibrary+coverGame,6,Frontend.LIBRARY).equals(new TvHandoff.Plan(TvHandoff.Operation.MOVE,875,875,1)),"running game may replace own library on HDMI");
        check(TvHandoff.plan(tvLibrary+coverGame,6,Frontend.OTHER).op()==TvHandoff.Operation.BLOCK,"running game must not replace other HDMI app");
        String focusDump="  FocusedDisplayId: 6\n  FocusedWindows:\n    displayId=6, name='abc "+library+"'\n";

        var otherDisplay=focusDump.replace("FocusedDisplayId: 6","FocusedDisplayId: 1")+
            "    displayId=1, name='abcd cover.launcher/.Main'\n";
        check(TvHandoff.focus(otherDisplay,6)==TvHandoff.Focus.ELSEWHERE,"cover holds global focus despite HDMI-local game window");
        check(TvHandoff.focus(focusDump.replace(library,"abc "+library),6)==TvHandoff.Focus.UNKNOWN,"substring owner is not proof");
        check(TvHandoff.focus(focusDump.replace("FocusedWindows:","MissingWindows:"),6)==TvHandoff.Focus.UNKNOWN,"missing input proof is unknown");
        check(TvHandoff.focus(focusDump.replace("FocusedDisplayId: 6","FocusedDisplayId: 9999999999999999999"),6)==TvHandoff.Focus.UNKNOWN,"malformed global display fails closed");
        check(TvHandoff.focus(focusDump+focusDump,6)==TvHandoff.Focus.UNKNOWN,"duplicate focus block is ambiguous");
        check(TvHandoff.home(Frontend.EMPTY,TvHandoff.Focus.UNKNOWN)==TvHandoff.HomeAction.OPEN,"empty TV offers open");
        check(TvHandoff.home(Frontend.GAME,TvHandoff.Focus.ELSEWHERE)==TvHandoff.HomeAction.RETURN,"game on TV can reclaim focus");
        check(TvHandoff.home(Frontend.LIBRARY,TvHandoff.Focus.UNKNOWN)==TvHandoff.HomeAction.CHECK,"unknown focus is read-only check");
        check(TvHandoff.home(Frontend.GAME,TvHandoff.Focus.TV)==TvHandoff.HomeAction.NONE&&
            TvHandoff.home(Frontend.OTHER,TvHandoff.Focus.ELSEWHERE)==TvHandoff.HomeAction.NONE,"confirmed and occupied TVs need no action");
        check(TvHandoff.focus(focusDump.replace("FocusedDisplayId: 6","FocusedDisplayId: 1"),6)==TvHandoff.Focus.UNKNOWN,
            "unobserved active window is not permission to steal focus");
        Fake noWrite=new Fake(snap(HD,Frontend.GAME));
        try(CoreService c=new CoreService(noWrite,5000)){
            var ready=cmd(c,START);
            noWrite.snapshot=snap(UHD,Frontend.EMPTY);
            var checkOnly=c.submit(READ_TV_FOCUS,ready.generation()).get(3,TimeUnit.SECONDS);
            check(checkOnly.observation().hdmi().physicalUhd4k()&&noWrite.calls.get()==0,"focus inspection observes but never reconciles UHD");
            c.submit(RETURN_FOCUS,ready.generation()).get(3,TimeUnit.SECONDS);
            check(noWrite.calls.get()==0,"refocus when game exited never launches or moves");
        }
        AtomicInteger modeAfterGame=new AtomicInteger();
        Fake active4k=new Fake(snap(UHD,Frontend.GAME)){
            @Override public void perform(Action action,Snapshot expected){
                super.perform(action,expected);
                if(action==Action.PREFER_HDMI_MODE){modeAfterGame.incrementAndGet();snapshot=snap(HD,Frontend.EMPTY);}
            }
        };
        try(CoreService c=new CoreService(active4k,20)){
            var gameReady=cmd(c,START);
            c.submit(RETURN_FOCUS,gameReady.generation()).get(3,TimeUnit.SECONDS);
            awaitState(c,State.GAMING,1000);
            check(modeAfterGame.get()==0,"focus-only does not reconfigure a playing 4K game");
            active4k.snapshot=snap(UHD,Frontend.EMPTY);c.onObservationChanged();
            awaitState(c,State.READY,1000);
            check(modeAfterGame.get()==1,"focus-only does not consume later eligible idle UHD policy");
        }
        var targetPlan=new TvHandoff.Plan(TvHandoff.Operation.FOCUS,101,201,6);
        var tvProof=new TvHandoff.Proof(Frontend.GAME,targetPlan,TvHandoff.Focus.TV);
        var coverProof=new TvHandoff.Proof(Frontend.GAME,targetPlan,TvHandoff.Focus.ELSEWHERE);
        var missingProof=new TvHandoff.Proof(Frontend.GAME,targetPlan,TvHandoff.Focus.UNKNOWN);
        class Receiver implements TvHandoff.Verification {
            int reads,writes;final TvHandoff.Proof[] evidence;
            Receiver(TvHandoff.Proof... evidence){this.evidence=evidence;}
            public TvHandoff.Proof read(){return evidence[Math.min(reads++,evidence.length-1)];}
            public void focus(TvHandoff.Plan expected){if(expected.root()!=101||expected.leaf()!=201)throw new AssertionError("wrong task");writes++;}
            public void waitForRead(){}
        }
        for(var op:new TvHandoff.Operation[]{TvHandoff.Operation.LAUNCH,TvHandoff.Operation.MOVE,TvHandoff.Operation.FOCUS}){
            var original=new TvHandoff.Plan(op,101,201,op==TvHandoff.Operation.MOVE?1:6);
            Receiver already=new Receiver(tvProof);TvHandoff.verify(original,already);
            check(already.writes==0&&already.reads==1,"already verified zero focus writes: "+op);
            Receiver transfer=new Receiver(coverProof,coverProof,tvProof);TvHandoff.verify(original,transfer);
            check(transfer.writes==1&&transfer.reads==3,"one focus write observed after "+op);
            Receiver unknown=new Receiver(missingProof);
            try{TvHandoff.verify(original,unknown);throw new AssertionError("missing input accepted");}
            catch(IllegalStateException expected){check(unknown.writes==0&&unknown.reads==5,"unknown focus is never success: "+op);}
        }
        Receiver replaced=new Receiver(coverProof,new TvHandoff.Proof(Frontend.GAME,
            new TvHandoff.Plan(TvHandoff.Operation.FOCUS,102,202,6),TvHandoff.Focus.TV));
        try{TvHandoff.verify(targetPlan,replaced);throw new AssertionError("replaced task accepted");}
        catch(IllegalStateException expected){check(replaced.writes==1&&replaced.reads==2,"replaced task never gets another focus");}
        Receiver occupied=new Receiver(new TvHandoff.Proof(Frontend.OTHER,targetPlan,TvHandoff.Focus.ELSEWHERE));
        try{TvHandoff.verify(targetPlan,occupied);throw new AssertionError("occupied TV accepted");}
        catch(IllegalStateException expected){check(occupied.writes==0,"other TV app never displaced");}
        check(TvHandoff.focused(focusDump,6),"global input display and Peanuts window agree");
        check(!TvHandoff.focused(focusDump.replace("FocusedDisplayId: 6","FocusedDisplayId: 1"),6),"per-display window alone is not global focus");
        check(!TvHandoff.focused(focusDump.replace(library,"other.pkg/.Main"),6),"HDMI focus alone is not gamepad ownership");
        check(TvHandoff.plan(owned,1,Frontend.EMPTY).op()==TvHandoff.Operation.BLOCK,"never target physical cover");
        check(TvHandoff.plan("bogus",6,Frontend.EMPTY).op()==TvHandoff.Operation.BLOCK,"unrecognized inventory is not empty");

        check(SystemObservation.safePhysicalModeTarget(empty,6,Frontend.EMPTY),"empty physical target");
        check(SystemObservation.safePhysicalModeTarget(libraryDump,6,Frontend.LIBRARY),"library only cleanup");
        String orientation="      source=ActivityRecord{103509780 u0 "+game+" t931} SCREEN_ORIENTATION_SENSOR_LANDSCAPE\n";
        check(SystemObservation.safePhysicalModeTarget(libraryDump+orientation,6,Frontend.LIBRARY),
            "completed HDMI-only library inventory ignores stale One UI orientation history");
        check(SystemObservation.safePhysicalModeTarget(empty+orientation,6,Frontend.EMPTY),
            "completed empty display ignores same stale orientation history");
        String liveElsewhere=cover+"    * Hist  #2: ActivityRecord{103509780 u0 "+game+" t931}\n"+header+stack+tail;
        check(!SystemObservation.safePhysicalModeTarget(liveElsewhere+orientation,6,Frontend.LIBRARY),
            "hidden game on another display blocks a clean HDMI library despite historical suffix");
        check(!SystemObservation.safePhysicalModeTarget(libraryDump.replace("another/.App",game),6,Frontend.LIBRARY),
            "global currently-resumed game before supervisor marker blocks clean library");
        check(!SystemObservation.safePhysicalModeTarget(header+stack+orientation,6,Frontend.LIBRARY),
            "no final supervisor marker fails closed");
        check(!SystemObservation.safePhysicalModeTarget(libraryDump.replace("ActivityTaskSupervisor state:","ActivityTaskSupervisor state: incomplete")+orientation,6,Frontend.LIBRARY)
                && !SystemObservation.safePhysicalModeTarget(empty.replace("ActivityTaskSupervisor state:","  ActivityTaskSupervisor state:"),6,Frontend.EMPTY),
            "partial/indented lookalike marker is not the live inventory boundary");
        check(!SystemObservation.safePhysicalModeTarget(libraryDump,6,Frontend.EMPTY),"changed foreground blocked");
        check(!SystemObservation.safePhysicalModeTarget(header+stack+"    * Hist  #1: ActivityRecord{888 u0 another/.App t2}\n"+tail,6,Frontend.LIBRARY),"mixed history not safe for restore");
        check(!SystemObservation.safePhysicalModeTarget(cover+stack.replace(library,game)+header+tail,6,Frontend.EMPTY),"hidden game blocks mode changes");

        check(HD.physical1080p60() && !physicalModeEligible(snap(HD,Frontend.EMPTY)),"native 59.94 untouched");
        check(physicalModeEligible(snap(UHD,Frontend.EMPTY)),"4K with 1080p60 support");
        for(float hz:new float[]{60,100,120})
            check(!physicalModeEligible(snap(new Display(6,"local:4",2560,1440,hz,59.94f),Frontend.EMPTY)),"2K remains untouched at "+hz);
        check(!physicalModeEligible(snap(new Display(6,"local:5",1920,1080,120,60),Frontend.EMPTY)),"1080p120 remains untouched");
        for(float hz:new float[]{30,60}){
            Display dci=new Display(6,"local:4",4096,2160,hz,60);
            check(physicalModeEligible(snap(dci,Frontend.EMPTY)),"DCI 4K auto eligible "+hz);
            check(manualModeEligible(snap(dci,Frontend.LIBRARY)),"DCI 4K manual eligible "+hz);
            check(vendorReplugEligible(snap(dci,Frontend.LIBRARY)),"DCI preliminary vendor mode gate; exact profile required "+hz);
            check(!physicalModeEligible(snap(dci,Frontend.GAME)),"DCI game protection "+hz);
        }
        check(!physicalModeEligible(snap(new Display(6,"local:4",4096,2160,30,0),Frontend.EMPTY)),"DCI with no 1080p60 blocked");
        check(!physicalModeEligible(snap(new Display(6,"local:4",4000,2160,30,60),Frontend.EMPTY)),"other 2160 width untouched");
        check(vendorReplugEligible(snap(UHD,Frontend.LIBRARY)),"original UHD vendor gate retained");
        var original=HdmiVendorProfile.forSourceMode(3840,2160);
        var hec47=HdmiVendorProfile.forSourceMode(4096,2160);
        String oldEdid="a2a2d008afe74e08e18caa085ceaf4522af88369aad763a3c2b28665395ac968";
        String newEdid="a3dbdef55f0db61bb616ce00a2f02cf545c321bfe796aca7b96aaf565033f9e9";
        check(original==HdmiVendorProfile.HISENSE_UHD && original.matchesEdid(oldEdid)
            && !original.matchesEdid(newEdid),"original exact UHD pair cannot accept new EDID");
        check(hec47==HdmiVendorProfile.HISENSE_HEC47_DCI && hec47.matchesEdid(newEdid)
            && !hec47.matchesEdid(oldEdid),"new exact DCI pair cannot accept old EDID");
        check(!hec47.matchesEdid(null) && !hec47.matchesEdid(newEdid+"0"),"unknown/malformed EDID fails closed");
        check(HdmiVendorProfile.forSourceMode(2560,1440)==null && HdmiVendorProfile.forSourceMode(4096,2161)==null
            && HdmiVendorProfile.forSourceMode(4000,2160)==null,"no generalized vendor profile");
        Display dciSource=new Display(6,"physical:dci",4096,2160,30,60);
        check(hec47.acceptsReplugMode(dciSource) && hec47.acceptsReplugMode(HD)
            && !hec47.acceptsReplugMode(UHD),"DCI lease accepts only own source and verified target");
        check(original.acceptsReplugMode(UHD) && original.acceptsReplugMode(HD)
            && !original.acceptsReplugMode(dciSource),"UHD lease accepts only own source and verified target");
        check(!vendorReplugEligible(snap(dciSource,Frontend.GAME))
            && !vendorReplugEligible(snap(dciSource,Frontend.UNKNOWN)),"DCI vendor path remains game and unknown protected");
        check(!physicalModeEligible(snap(new Display(6,"local:4",3840,2160,60,30),Frontend.EMPTY)),"1080p30 does not qualify");
        check(physicalModeEligible(snap(new Display(6,"local:4",3840,2160,60,59.94f),Frontend.EMPTY)),"UHD supports 1080p59.94");
        check(!physicalModeEligible(snap(new Display(6,"local:4",3440,1440,60,60),Frontend.EMPTY)),"ultrawide not targeted");
        check(!physicalModeEligible(snap(new Display(6,"local:4",3840,2160,60,0),Frontend.EMPTY)),"no advertised 1080p mode");
        check(!physicalModeEligible(new Snapshot(true,false,true,true,UHD,Frontend.EMPTY)),"locked phone");
        check(!physicalModeEligible(new Snapshot(true,true,false,true,UHD,Frontend.EMPTY)),"missing dependency");
        check(physicalModeEligible(snap(UHD,Frontend.LIBRARY)),"verified singleton library eligible on actual 4K");
        check(!physicalModeEligible(new Snapshot(true,true,true,true,UHD,Frontend.LIBRARY)),"library label alone is not task proof");
        for(Frontend front:Frontend.values())if(front!=Frontend.EMPTY && front!=Frontend.LIBRARY)
            check(!physicalModeEligible(snap(UHD,front)),"protected: "+front);

        Fake idle=new Fake(snap(HD,Frontend.EMPTY));
        try(CoreService c=new CoreService(idle,20)){
            c.onObservationChanged();
            check(cmd(c,STATUS).state()==State.STOPPED && idle.calls.get()==0,"cold events never start core");
            long generation=cmd(c,START).generation();
            check(cmd(c,START).state()==State.READY && idle.calls.get()==0,"start is idempotent with no launcher");
            var requested=c.submit(OPEN_LIBRARY,generation).get(3,TimeUnit.SECONDS);
            check(requested.pending()==Action.OPEN_LIBRARY && idle.calls.get()==1,"only explicit action dispatches once");
            awaitState(c,State.DEGRADED,2000);
            check(idle.calls.get()==1,"unconfirmed library never replayed");
            c.onDisplayRemoved(HD.id());
            c.onObservationChanged();
            check(cmd(c,STATUS).generation()!=generation,"reused id changes session");
            try{
                c.submit(OPEN_LIBRARY,generation).get(3,TimeUnit.SECONDS);
                throw new AssertionError("stale launch accepted");
            }catch(ExecutionException e){
                check(e.getCause() instanceof IllegalStateException && idle.calls.get()==1,"stale TV request rejected");
            }
            idle.snapshot=snap(HD,Frontend.OTHER);
            check(c.submit(OPEN_LIBRARY,c.cachedStatus().generation()).get(3,TimeUnit.SECONDS).state()==State.DEGRADED
                && idle.calls.get()==1,"last-moment app change protected");
            cmd(c,STOP);
        }
        Fake confirmed=new Fake(snap(HD,Frontend.EMPTY)){
            @Override public void perform(Action a,Snapshot s){
                if(a!=Action.OPEN_LIBRARY)throw new AssertionError(a);
                super.perform(a,s);
                snapshot=snap(HD,Frontend.LIBRARY);
            }
        };
        try(CoreService c=new CoreService(confirmed,30)){
            c.submit(OPEN_LIBRARY,cmd(c,START).generation()).get(3,TimeUnit.SECONDS);
            var result=awaitState(c,State.READY,2000);
            check(result.observation().frontend()==Frontend.LIBRARY && confirmed.calls.get()==1,"library read back independently");
        }
        AtomicInteger restoreCalls=new AtomicInteger();
        Display qhd=new Display(UHD.id(),UHD.uniqueId(),2560,1440,100,60);
        Fake physical=new Fake(snap(null,Frontend.EMPTY)){
            @Override public boolean restoreDisplay(){restoreCalls.incrementAndGet();return true;}
        };
        try(CoreService c=new CoreService(physical,20)){
            cmd(c,STATUS);check(physical.calls.get()==0,"cold status never changes display");
            check(cmd(c,START).state()==State.IDLE && physical.calls.get()==0,"no write before physical attach");
            physical.snapshot=snap(qhd,Frontend.EMPTY);
            c.onObservationChanged();
            check(awaitState(c,State.READY,1000).mode()==CoreService.ModeStatus.NON_4K
                && physical.calls.get()==0,"physical 2K session has zero mutations and truthful status");
            physical.snapshot=snap(UHD,Frontend.GAME);
            c.onObservationChanged();awaitState(c,State.GAMING,1000);
            check(physical.calls.get()==0,"no write over a game");
            physical.snapshot=snap(UHD,Frontend.EMPTY);
            c.onObservationChanged();
            var actual=awaitState(c,State.READY,2000);
            check(physical.calls.get()==1,"same session may request mode once when actually 4K and idle");
            check(!actual.observation().hdmi().physical1080p60()&&actual.mode()==CoreService.ModeStatus.NOT_APPLIED,"no false claim after unconfirmed mode");
            for(int i=0;i<10;i++)c.onObservationChanged();
            cmd(c,STATUS);check(physical.calls.get()==1,"no repeated system preference writes on callbacks");
            cmd(c,STOP);check(restoreCalls.get()==1,"manual stop still restores owned legacy resources");
        }
        Fake standard=new Fake(snap(UHD,Frontend.EMPTY)){
            @Override public void perform(Action a,Snapshot s){
                if(a!=Action.PREFER_HDMI_MODE)throw new AssertionError(a);
                super.perform(a,s);
                snapshot=snap(HD,Frontend.EMPTY);
            }
        };
        try(CoreService c=new CoreService(standard,20)){
            cmd(c,START);
            check(awaitState(c,State.READY,2000).observation().hdmi().physical1080p60()&&standard.calls.get()==1,"standard physical fallback confirmed");
        }
        testHdmiReconcile();
        testManualHdmi();
        Fake unknown=new Fake(snap(UHD,Frontend.UNKNOWN));
        try(CoreService c=new CoreService(unknown,20)){
            cmd(c,START);
            var result=awaitState(c,State.DEGRADED,2000);
            check(result.attempts()==3 && unknown.calls.get()==0,"bounded uncertain foreground, no side effects");
        }
        Fake revoked=new Fake(snap(UHD,Frontend.EMPTY)){
            @Override public boolean runRequested(){return false;}
        };
        try(CoreService c=new CoreService(revoked,20)){
            check(cmd(c,START).state()==State.STOPPED && revoked.calls.get()==0,"run authorization enforced");
        }
        Fake hdmiCleanupFailure=new Fake(snap(null,Frontend.EMPTY)){
            @Override public boolean restoreDisplay(){return false;}
        };
        try(CoreService c=new CoreService(hdmiCleanupFailure,80)){
            cmd(c,START);check(cmd(c,STOP).lifecycle()==CoreService.Lifecycle.CLEANUP_REQUIRED,"failed HDMI restore visible and retryable");
        }
        AtomicInteger notices=new AtomicInteger(),observes=new AtomicInteger();
        Fake lowPower=new Fake(snap(null,Frontend.EMPTY)){
            @Override public Snapshot observe(){observes.incrementAndGet();return super.observe();}
            @Override public void statusChanged(){notices.incrementAndGet();}
        };
        try(CoreService c=new CoreService(lowPower,80)){
            cmd(c,START);
            int initial=observes.get(),published=notices.get();
            for(int i=0;i<10;i++)cmd(c,STATUS);
            Thread.sleep(200);
            check(observes.get()==initial&&notices.get()==published,"cached status does not trigger system observation or notice");
            lowPower.snapshot=snap(HD,Frontend.GAME);
            c.onObservationChanged();awaitState(c,State.GAMING,1000);
            int gameReads=observes.get();
            Thread.sleep(200);
            check(observes.get()==gameReads&&notices.get()>published,"stable game has no periodic diagnostic");
            cmd(c,STOP);
        }
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        Fake delayed=new Fake(snap(null,Frontend.EMPTY)){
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
        Fake foreground=new Fake(snap(HD,Frontend.LIBRARY));
        try(CoreService c=new CoreService(foreground,80)){
            cmd(c,START);
            foreground.snapshot=snap(HD,Frontend.GAME);
            c.onForegroundChanged();awaitState(c,State.GAMING,2000);
            foreground.snapshot=snap(HD,Frontend.LIBRARY);
            c.onForegroundChanged();awaitState(c,State.READY,2000);
            check(foreground.calls.get()==0,"foreground hints refresh state without game interruption");
            cmd(c,STOP);
        }
        check(ResourceValue.validSize("1920x1080")&&!ResourceValue.validSize("0x1080")&&!ResourceValue.validSize("1920x1080;id"),"strict logical size resource");
        check(ResourceValue.validMode("1920 1080 60.000004")&&!ResourceValue.validMode("1920 1080 NaN")&&!ResourceValue.validMode("1920 1080 60;id"),"strict physical mode resource");
        check(ResourceValue.preferredModeReadback("User preferred display mode: null")==null
            &&ResourceValue.preferredModeReadback("User preferred display mode: -1 -1 0.0")==null,"Android and One UI unset modes normalize to no preference");
        check(ResourceValue.preferredModeReadback("User preferred display mode: 2560 1440 60.0").equals("2560 1440 60.0"),"explicit user preference is kept verbatim");
        try {
            ResourceValue.preferredModeReadback("User preferred display mode: -1 1080 60.0");
            throw new AssertionError("malformed mode normalized");
        }catch(IllegalArgumentException e){check(true,"partial/invalid preference fails closed");}
        check(ResourceValue.sameMode("1920 1080 60","1920 1080 60.000004")&&!ResourceValue.sameMode("1920 1080 59.94","1920 1080 60")&&!ResourceValue.sameMode(null,"1920 1080 60"),"compare exact mode with float readback tolerance");
        var cpuBefore=TelemetryNumbers.cpu("cpu 10 0 5 70 10 1 3 1 2 1");
        var cpuAfter=TelemetryNumbers.cpu("cpu 25 0 12 90 10 2 5 2 5 2");
        check(cpuBefore!=null&&cpuBefore.total()==100&&cpuBefore.busy()==20,"cpu does not double-count guest");
        check(TelemetryNumbers.cpuPercent(cpuBefore,cpuAfter)==57,"cpu weighted delta treats iowait as idle");
        check(TelemetryNumbers.cpuPercent(cpuBefore,cpuBefore)==-1&&TelemetryNumbers.cpuPercent(cpuAfter,cpuBefore)==-1,"no cpu delta or reset unavailable");
        check(TelemetryNumbers.cpu("cpu0 5 0 0 85 0 0 0 0")==null&&TelemetryNumbers.cpu("cpu 9223372036854775807 2 0 7 0 0 0 0")==null,"reject non-total and overflow");
        check(TelemetryNumbers.gpuPercent(" 10 50 ")==20&&TelemetryNumbers.gpuPercent("0 5")==0,"GPU represents one driver window");
        check(TelemetryNumbers.gpuPercent("0 0")==-1&&TelemetryNumbers.gpuPercent("5 2")==-1&&TelemetryNumbers.gpuPercent("bad")==-1,"invalid GPU window unavailable");
        check(TelemetryNumbers.percentage(" 10 % ")==10&&TelemetryNumbers.percentage("0")==0&&TelemetryNumbers.percentage("110%")==-1,"strict GPU percentage");
        check(TelemetryNumbers.clockHz(" 719000000 ")==719000000L&&TelemetryNumbers.clockHz("719")==-1&&TelemetryNumbers.clockHz("0")==-1,"only valid Hz shown");
        String headerHal="Current temperatures from HAL:\n", footerHal="Current cooling devices from HAL:\n";
        String skinHal=" Temperature{mValue=35.5, mType=3, mName=SKIN, mStatus=0}\n";
        String apHal=" Temperature{mValue=36.3, mType=0, mName=AP, mStatus=0}\n";
        var temps=TelemetryNumbers.sensors("Cached temperatures:\n"+skinHal.replace("35.5","90")+headerHal+skinHal+apHal+footerHal);
        check(temps.skin()==35.5f&&temps.ap()==36.3f,"thermal detail uses current exact typed HAL");
        check(Float.isNaN(TelemetryNumbers.sensors(headerHal+skinHal+apHal).skin()),"truncated HAL unavailable");
        check(Float.isNaN(TelemetryNumbers.sensors(headerHal+skinHal+skinHal+footerHal).skin()),"duplicated sensor unavailable");
        check(Float.isNaN(TelemetryNumbers.sensors(headerHal+apHal.replace("mType=0","mType=3")+footerHal).ap()),"no guessed vendor sensors");
        check(Float.isNaN(TelemetryNumbers.sensors(headerHal+apHal+footerHal+"DUMP TIMEOUT").ap()),"timeout output unavailable");
        check(MonitorAccess.restore(null,null)==MonitorAccess.FRESH&&MonitorAccess.FRESH.automatic(),
              "fresh install may request telemetry once");
        check(MonitorAccess.restore(null,true)==MonitorAccess.GRANTED&&MonitorAccess.GRANTED.automatic(),
              "existing opt-in can connect on open");
        check(MonitorAccess.restore(null,false)==MonitorAccess.OFF&&!MonitorAccess.OFF.automatic(),
              "recorded disabled never prompts automatically");
        check(MonitorAccess.restore("RETRY",true)==MonitorAccess.RETRY&&!MonitorAccess.RETRY.automatic(),
              "durable pending/denied latch overrides old allowed state");
        check(MonitorAccess.restore("OFF",true)==MonitorAccess.OFF&&MonitorAccess.restore("GRANTED",false)==MonitorAccess.GRANTED,
              "new explicit selection overrides legacy");
        check(MonitorAccess.restore("unexpected",true)==MonitorAccess.RETRY&&MonitorAccess.restore("FRESH",false)==MonitorAccess.RETRY,
              "invalid old/stored state cannot re-arm a prompt");
        System.out.println("TOTAL PASS: "+passed);
    }
}
