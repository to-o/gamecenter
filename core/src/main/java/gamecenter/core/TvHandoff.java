package gamecenter.core;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Fixed-package, primary-user handoff. Never infer movable roots from recent tasks or process names. */
public final class TvHandoff {
    private TvHandoff() {}
    public enum Operation { LAUNCH, MOVE, FOCUS, BLOCK }
    public record Plan(Operation op,int root,int leaf,int source) {}
    private static final Plan BLOCK=new Plan(Operation.BLOCK,-1,-1,-1);
    private static final Plan LAUNCH=new Plan(Operation.LAUNCH,-1,-1,-1);
    private static final Pattern ROOT=Pattern.compile("^RootTask id=(\\d+)\\b.*?\\bdisplayId=(\\d+)\\b.*?\\buserId=(\\d+)\\b.*$");
    private static final Pattern LEAF=Pattern.compile("^taskId=(\\d+):\\s*(\\S+).*?\\buserId=(\\d+)\\b.*$");
    private static final Pattern TOP=Pattern.compile("\\btopActivity=ComponentInfo\\{([^}]+)\\}");
    private static final String PREFIX=SystemObservation.PACKAGE+"/";
    private static final class Root {
        final int id,display,user;
        int size,leaf=-1;boolean owns,unsafe,game;
        Root(Matcher m){id=Integer.parseInt(m.group(1));display=Integer.parseInt(m.group(2));user=Integer.parseInt(m.group(3));}
    }
    public static boolean eligible(CorePolicy.Frontend front) {
        return front==CorePolicy.Frontend.EMPTY || front==CorePolicy.Frontend.LIBRARY || front==CorePolicy.Frontend.GAME;
    }
    public static Plan plan(String stacks,int target,CorePolicy.Frontend front) {
        if(target<=1 || !eligible(front))return BLOCK;
        List<Root> roots=new ArrayList<>();Root current=null;
        for(String raw:stacks.split("\\R")){
            String line=raw.trim();if(line.isEmpty())continue;
            Matcher rm=ROOT.matcher(line),lm=LEAF.matcher(line);
            if(rm.matches()){current=new Root(rm);roots.add(current);continue;}
            if(current!=null && line.startsWith("configuration={") && line.endsWith("}"))continue;
            if(current==null || !lm.matches())return BLOCK;
            current.size++;
            boolean owned=lm.group(2).startsWith(PREFIX);
            Matcher top=TOP.matcher(line);
            String component=top.find()?top.group(1):"";
            if(owned){
                current.owns=true;
                current.leaf=Integer.parseInt(lm.group(1));
                current.game=component.equals(PREFIX+"dev.nxnative.android.GameActivity");
            }
            if(!owned || !component.startsWith(PREFIX) || !lm.group(3).equals("0"))current.unsafe=true;
        }
        if(roots.isEmpty())return BLOCK;
        Root selected=null;int candidates=0,games=0;
        for(Root r:roots){
            if(!r.owns)continue;
            if(r.unsafe || r.user!=0 || r.size!=1)return BLOCK;
            candidates++;
            if(r.game){games++;selected=r;}else if(selected==null)selected=r;
        }
        if(candidates==0)return front==CorePolicy.Frontend.EMPTY?LAUNCH:BLOCK;
        if(games>1 || (candidates>1 && games!=1))return BLOCK;
        if(selected.display!=target && front!=CorePolicy.Frontend.EMPTY
                && !(selected.game && front==CorePolicy.Frontend.LIBRARY))return BLOCK;
        return new Plan(selected.display==target?Operation.FOCUS:Operation.MOVE,selected.id,selected.leaf,selected.display);
    }
    public static boolean focused(String input,int id) {
        boolean global=false,inWindows=false,owner=false;
        for(String raw:input.split("\\R")){
            String line=raw.trim();
            if(line.startsWith("FocusedDisplayId:"))global=line.equals("FocusedDisplayId: "+id);
            if(line.equals("FocusedWindows:")){inWindows=true;continue;}
            if(inWindows && !line.startsWith("displayId="))inWindows=false;
            if(inWindows && line.startsWith("displayId="+id+", name='")
                    && line.contains(" "+PREFIX))owner=true;
        }
        return global && owner;
    }
}
