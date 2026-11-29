package gamecenter.core;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One UI Home compensation only; does not consume or intercept physical keys. */
public final class HomeEventPolicy {
    private static final Pattern EVENT=Pattern.compile(
        "interceptKeyTi code=3 down=(true|false) repeatCount=(\\d+) displayId=(\\d+) interactive=true\\b");
    private final Map<Integer,Long> downs=new HashMap<>();
    private long last=-1500;
    public Integer accept(String line,long now) {
        Matcher m=EVENT.matcher(line);
        if(!m.find())return null;
        int repeat,id;
        try {repeat=Integer.parseInt(m.group(2));id=Integer.parseInt(m.group(3));}
        catch(NumberFormatException e){return null;}
        if(id<=1)return null;
        downs.entrySet().removeIf(e->now-e.getValue()>800);
        if("true".equals(m.group(1))) {
            if(repeat==0 && downs.size()<16)downs.put(id,now);
            else downs.remove(id);
            return null;
        }
        Long began=downs.remove(id);
        if(repeat!=0||began==null||now<began||now-began>800||now-last<1500)return null;
        last=now;
        return id;
    }
}
