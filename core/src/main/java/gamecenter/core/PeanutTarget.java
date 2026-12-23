package gamecenter.core;

import java.util.regex.Pattern;

/** Closed set of launchable distributions. Component classes are not relative to the applicationId. */
public enum PeanutTarget {
    STABLE("dev.nxnative.android.peanuts", "正式版"), TEST("dev.nxnative.android.ittpr3310", "双人成行测试版");
    public static final String LIBRARY_CLASS="dev.nxnative.android.MainActivity", GAME_CLASS="dev.nxnative.android.GameActivity";
    public final String pkg, label;
    final Pattern window;
    private final String library,game;
    PeanutTarget(String pkg,String label){
        this.pkg=pkg;this.label=label;library=pkg+"/"+LIBRARY_CLASS;game=pkg+"/"+GAME_CLASS;
        window=Pattern.compile("^(?:[0-9a-fA-F]+\\s+)?"+Pattern.quote(pkg+"/")+"[^\\s']+(?:\\s.*)?$");
    }
    public String library(){return library;}
    public String game(){return game;}
    public static PeanutTarget parse(String id){
        for(PeanutTarget t:values())if(t.pkg.equals(id))return t;
        return null;
    }
}
