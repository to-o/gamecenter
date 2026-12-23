package gamecenter.core;

/** Optimistic compare/restore; the caller only forgets its journal when this returns true.
 * WindowManager takes a numeric ID, not an atomic compare-and-set token. */
public final class CheckedRestore {
    private CheckedRestore(){}
    public interface Access {
        boolean identity() throws Exception;
        String read() throws Exception;
        boolean same(String a,String b);
        void guard() throws Exception;
        void write(String v) throws Exception;
    }
    private static boolean confirm(Access a,String value) throws Exception {
        return a.identity() && a.same(value,a.read()) && a.identity();
    }
    public static boolean finish(Access a,String own,String prior) throws Exception {
        if(!a.identity())return false;
        String current=a.read();
        if(!confirm(a,current))return false;
        if(!a.same(own,current))return true; // consistent external replacement: never overwrite
        a.guard();
        if(!confirm(a,own))return false;
        a.guard(); // validate foreground + physical target after the final value read
        a.write(prior);
        return confirm(a,prior) && confirm(a,prior);
    }
}
