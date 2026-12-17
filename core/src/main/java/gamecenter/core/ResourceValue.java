package gamecenter.core;

import java.util.Objects;

/** Strict values for fixed display command arguments and normalized readback. */
public final class ResourceValue {
    private ResourceValue(){}
    public static boolean validSize(String s){
        if(s==null||!s.matches("[0-9]{1,5}x[0-9]{1,5}"))return false;
        String[] v=s.split("x");
        return positive(v[0])&&positive(v[1]);
    }
    private static boolean positive(String s){int n=Integer.parseInt(s);return n>0&&n<=32768;}
    public static boolean validMode(String s){
        if(s==null||!s.matches("[0-9]{1,5} [0-9]{1,5} [0-9]{1,4}(\\.[0-9]{1,9})?"))return false;
        String[] v=s.split(" ");
        float hz=Float.parseFloat(v[2]);
        return positive(v[0])&&positive(v[1])&&Float.isFinite(hz)&&hz>0&&hz<=1000;
    }
    /** Normalize only the unset values emitted by standard Android and this One UI build. */
    public static String preferredModeReadback(String output){
        final String prefix="User preferred display mode: ";
        if(output==null||!output.trim().startsWith(prefix))
            throw new IllegalArgumentException("preferred mode unreadable");
        String value=output.trim().substring(prefix.length()).trim();
        if(value.equals("null")||value.equals("-1 -1 0.0"))return null;
        if(!validMode(value))throw new IllegalArgumentException("preferred mode invalid");
        return value;
    }
    public static boolean sameMode(String a,String b){
        if(a==null||b==null)return Objects.equals(a,b);
        if(!validMode(a)||!validMode(b))return false;
        String[] x=a.split(" "),y=b.split(" ");
        return Integer.parseInt(x[0])==Integer.parseInt(y[0])&&Integer.parseInt(x[1])==Integer.parseInt(y[1])
            &&Math.abs(Float.parseFloat(x[2])-Float.parseFloat(y[2]))<0.001f;
    }
}
