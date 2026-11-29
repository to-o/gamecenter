package gamecenter.core;

import java.util.*;
import static gamecenter.core.CorePolicy.Input.NEEDS_BIND;
import static gamecenter.core.CorePolicy.Input.VERIFIED;
import static gamecenter.core.InputRouter.Result.*;

final class InputRouterTests {
    static int passed;
    private static final SystemObservation.Hdmi HDMI=new SystemObservation.Hdmi(11,"physical:test");
    private static final class Fake implements InputRouter.Backend {
        SystemObservation.Hdmi target=HDMI;
        boolean known=true, attached=true, verify=true, changeOnSecondRead, staleReader;
        String lastRemoved;
        int adds,removes,reads;
        final Map<String,String> associations=new HashMap<>();
        @Override public InputRouter.View read() {
            reads++;
            if(changeOnSecondRead&&reads==2)target=new SystemObservation.Hdmi(12,"physical:other");
            var existing=associations.get("pad");
            String reader=existing==null && staleReader ? lastRemoved : existing;
            var route=reader==null?NEEDS_BIND:
                target!=null&&target.uniqueId().equals(reader)&&verify?VERIFIED:CorePolicy.Input.CONFLICT;
            return new InputRouter.View(known,target,attached?List.of(new InputRouter.Device("pad",route,reader==null?"<none>":reader)):List.of(),associations);
        }
        @Override public void add(String descriptor,String target) {adds++;associations.put(descriptor,target);}
        @Override public void remove(String descriptor) {removes++;lastRemoved=associations.remove(descriptor);}
    }
    private static void check(boolean ok,String msg) {
        if(!ok)throw new AssertionError(msg);
        passed++;System.out.println("PASS "+msg);
    }
    private static final class Journal implements InputRouter.Journal {
        final Map<String,InputRouter.Entry> entries=new HashMap<>();
        boolean fail;
        public Map<String,InputRouter.Entry> read(){return Map.copyOf(entries);}
        public void put(String d,InputRouter.Entry e) throws Exception {if(fail)throw new java.io.IOException("journal failure");entries.put(d,e);}
        public void remove(String d){entries.remove(d);}
    }
    static void run() throws Exception {
        Fake f=new Fake(); InputRouter router=new InputRouter(f);
        check(router.bindOne(HDMI)==CHANGED&&router.ownedCount()==1&&f.adds==1,"bind only after both readbacks");
        check(router.bindOne(HDMI)==NO_CHANGE&&f.adds==1,"idempotent bound route");
        f.target=null;f.attached=false;
        check(router.releaseOne()==CHANGED&&f.removes==1&&router.ownedCount()==0,"release owned mapping after unplug");
        Fake foreign=new Fake(); foreign.associations.put("pad","physical:other"); InputRouter r=new InputRouter(foreign);
        check(r.bindOne(HDMI)==CONFLICT&&foreign.adds==0,"foreign route never overwritten");
        foreign.associations.put("pad",HDMI.uniqueId());
        check(r.bindOne(HDMI)==NO_CHANGE&&r.ownedCount()==0&&r.releaseOne()==NO_CHANGE&&foreign.removes==0,"preexisting correct route not adopted");
        Fake failed=new Fake(); failed.verify=false;InputRouter bad=new InputRouter(failed);
        check(bad.bindOne(HDMI)==NOT_VERIFIED&&bad.ownedCount()==0&&bad.releaseOne()==NO_CHANGE,"unverified write not adopted");
        Fake changed=new Fake();changed.changeOnSecondRead=true;
        check(new InputRouter(changed).bindOne(HDMI)==UNKNOWN&&changed.adds==0,"HDMI race aborts mutation");
        Fake unavailable=new Fake();unavailable.known=false;
        check(new InputRouter(unavailable).bindOne(HDMI)==UNKNOWN&&unavailable.adds==0,"unknown global mapping blocks write");
        Fake replaced=new Fake();InputRouter owned=new InputRouter(replaced);owned.bindOne(HDMI);
        replaced.associations.put("pad","physical:other");
        check(owned.releaseOne()==CONFLICT&&replaced.removes==0,"changed association never removed");
        Fake unreadable=new Fake();InputRouter u=new InputRouter(unreadable);u.bindOne(HDMI);unreadable.known=false;
        check(u.releaseOne()==UNKNOWN&&unreadable.removes==0&&u.ownedCount()==1,"unknown cleanup state retains ownership");
        Fake active=new Fake();InputRouter a=new InputRouter(active);a.bindOne(HDMI);
        check(a.releaseStaleOne()==NO_CHANGE&&active.removes==0,"attached same HDMI mapping retained");
        active.attached=false;
        check(a.releaseStaleOne()==CHANGED&&active.removes==1,"detached controller mapping released");
        Fake unplug=new Fake();InputRouter unplugged=new InputRouter(unplug);unplugged.bindOne(HDMI);unplug.target=null;
        check(unplugged.releaseStaleOne()==CHANGED,"HDMI removal releases owned mapping");
        Fake persistent=new Fake();Journal journal=new Journal();InputRouter first=new InputRouter(persistent,journal);
        check(first.bindOne(HDMI)==CHANGED&&journal.entries.get("pad").verified(),"verified route journal persisted");
        InputRouter restarted=new InputRouter(persistent,journal);
        check(restarted.unresolvedCount()==1&&restarted.bindOne(HDMI)==UNKNOWN&&restarted.releaseOne()==NO_CHANGE&&persistent.removes==0,"prior process intent never adopted");
        check(first.releaseOne()==CHANGED&&journal.entries.isEmpty(),"confirmed cleanup clears journal");
        Fake pending=new Fake();pending.verify=false;Journal pendingJournal=new Journal();InputRouter pendingRouter=new InputRouter(pending,pendingJournal);
        check(pendingRouter.bindOne(HDMI)==NOT_VERIFIED&&!pendingJournal.entries.get("pad").verified()&&pendingRouter.unresolvedCount()==1,"unverified write leaves durable intent");
        Fake recovery=new Fake();Journal recoveredJournal=new Journal();
        InputRouter original=new InputRouter(recovery,recoveredJournal);original.bindOne(HDMI);
        InputRouter recovered=new InputRouter(recovery,recoveredJournal);
        check(recovered.recoverUnresolvedOne()==CHANGED&&recovery.removes==1&&recovered.unresolvedCount()==0,"explicit previous-process recovery");
        Fake other=new Fake();Journal otherJournal=new Journal();
        new InputRouter(other,otherJournal).bindOne(HDMI);
        other.associations.put("pad","physical:other");
        check(new InputRouter(other,otherJournal).recoverUnresolvedOne()==CHANGED&&other.removes==0&&otherJournal.entries.isEmpty(),"recovery preserves changed system mapping");
        Fake uncertain=new Fake();Journal uncertainJournal=new Journal();
        new InputRouter(uncertain,uncertainJournal).bindOne(HDMI);uncertain.known=false;
        check(new InputRouter(uncertain,uncertainJournal).recoverUnresolvedOne()==UNKNOWN&&uncertain.removes==0&&!uncertainJournal.entries.isEmpty(),"uncertain recovery preserves intent");
        Fake stale=new Fake();Journal staleJournal=new Journal();InputRouter staleRouter=new InputRouter(stale,staleJournal);
        staleRouter.bindOne(HDMI);stale.staleReader=true;
        check(staleRouter.releaseOne()==NOT_VERIFIED&&stale.associations.isEmpty()&&staleRouter.ownedCount()==1&&!staleJournal.entries.isEmpty(),"Java removal with stale Input Reader retains ownership");
        check(staleRouter.releaseOne()==NOT_VERIFIED&&stale.removes==1,"no repeated removal when Java map absent");
        check(new InputRouter(stale,staleJournal).recoverUnresolvedOne()==NOT_VERIFIED&&!staleJournal.entries.isEmpty(),"prior-process stale reader keeps recovery intent");
        stale.attached=false;
        check(staleRouter.releaseOne()==NO_CHANGE&&staleRouter.ownedCount()==0&&staleJournal.entries.isEmpty(),"disconnected controller confirms pending cleanup");
        Fake disk=new Fake();Journal broken=new Journal();broken.fail=true;
        try {new InputRouter(disk,broken).bindOne(HDMI);throw new AssertionError("journal write should fail");}
        catch(java.io.IOException expected){check(disk.adds==0,"journal failure blocks system write");}
    }
}
