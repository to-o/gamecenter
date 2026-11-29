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
        boolean known=true, attached=true, verify=true, changeOnSecondRead;
        int adds,removes,reads;
        final Map<String,String> associations=new HashMap<>();
        @Override public InputRouter.View read() {
            reads++;
            if(changeOnSecondRead&&reads==2)target=new SystemObservation.Hdmi(12,"physical:other");
            var existing=associations.get("pad");
            var route=existing==null?NEEDS_BIND:
                target!=null&&target.uniqueId().equals(existing)&&verify?VERIFIED:CorePolicy.Input.CONFLICT;
            return new InputRouter.View(known,target,attached?List.of(new InputRouter.Device("pad",route)):List.of(),associations);
        }
        @Override public void add(String descriptor,String target) {adds++;associations.put(descriptor,target);}
        @Override public void remove(String descriptor) {removes++;associations.remove(descriptor);}
    }
    private static void check(boolean ok,String msg) {
        if(!ok)throw new AssertionError(msg);
        passed++;System.out.println("PASS "+msg);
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
    }
}
