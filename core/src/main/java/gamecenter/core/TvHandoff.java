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
    private static final class Root {
        final int id,display,user;
        int size,leaf=-1;boolean owns,unsafe,game;
        Root(Matcher m){id=Integer.parseInt(m.group(1));display=Integer.parseInt(m.group(2));user=Integer.parseInt(m.group(3));}
    }
    public static boolean eligible(CorePolicy.Frontend front) {
        return front==CorePolicy.Frontend.EMPTY || front==CorePolicy.Frontend.LIBRARY || front==CorePolicy.Frontend.GAME;
    }
    public static Plan plan(String stacks,int target,CorePolicy.Frontend front) {return plan(stacks,target,front,PeanutTarget.STABLE);}
    public static Plan plan(String stacks,int target,CorePolicy.Frontend front,PeanutTarget edition) {
        if(edition==null)return BLOCK;
        String prefix=edition.pkg+"/";
        if(target<=1 || !eligible(front))return BLOCK;
        List<Root> roots=new ArrayList<>();Root current=null;
        for(String raw:stacks.split("\\R")){
            String line=raw.trim();if(line.isEmpty())continue;
            Matcher rm=ROOT.matcher(line),lm=LEAF.matcher(line);
            if(rm.matches()){current=new Root(rm);roots.add(current);continue;}
            if(current!=null && line.startsWith("configuration={") && line.endsWith("}"))continue;
            if(current==null || !lm.matches())return BLOCK;
            current.size++;
            boolean owned=lm.group(2).startsWith(prefix);
            Matcher top=TOP.matcher(line);
            String component=top.find()?top.group(1):"";
            if((edition==PeanutTarget.STABLE?PeanutTarget.TEST:PeanutTarget.STABLE).game().equals(component))return BLOCK;
            if(owned){
                current.owns=true;
                current.leaf=Integer.parseInt(lm.group(1));
                current.game=component.equals(edition.game());
            }
            if(!owned || !component.startsWith(prefix) || !lm.group(3).equals("0"))current.unsafe=true;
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
    public enum Focus { TV, ELSEWHERE, UNKNOWN }
    private static final Pattern GLOBAL=Pattern.compile("^FocusedDisplayId:\\s*(\\d+)$");
    private static final Pattern WINDOW=Pattern.compile("^displayId=(\\d+),\\s*name='([^']+)'(?:\\s.*)?$");
    public static Focus focus(String input,int target){return focus(input,target,PeanutTarget.STABLE);}
    public static Focus focus(String input,int target,PeanutTarget edition){
        if(edition==null)return Focus.UNKNOWN;
        if(input==null||target<=1)return Focus.UNKNOWN;
        int global=-1;boolean section=false,foundWindows=false;
        String window=null;java.util.Set<Integer> windowDisplays=new java.util.HashSet<>();
        for(String raw:input.split("\\R")){
            String line=raw.trim();
            if(line.startsWith("FocusedDisplayId:")){
                Matcher m=GLOBAL.matcher(line);
                if(!m.matches()||global!=-1)return Focus.UNKNOWN;
                try{global=Integer.parseInt(m.group(1));}catch(NumberFormatException e){return Focus.UNKNOWN;}
            }
            if(line.equals("FocusedWindows:")){if(foundWindows)return Focus.UNKNOWN;foundWindows=section=true;continue;}
            if(section&&!line.startsWith("displayId=")){section=false;continue;}
            if(section){
                Matcher w=WINDOW.matcher(line);
                if(!w.matches())return Focus.UNKNOWN;
                int display;try{display=Integer.parseInt(w.group(1));}catch(NumberFormatException e){return Focus.UNKNOWN;}
                if(w.group(2).isBlank()||!windowDisplays.add(display))return Focus.UNKNOWN;
                if(display==target){
                    if(window!=null)return Focus.UNKNOWN;
                    window=w.group(2);
                }
            }
        }
        if(global<0||!foundWindows)return Focus.UNKNOWN;
        if(global!=target)return windowDisplays.contains(global)?Focus.ELSEWHERE:Focus.UNKNOWN;
        // Keyguard, overlay or absent focus is not a verified target window. Never steal it.
        return window!=null&&edition.window.matcher(window).matches()?Focus.TV:Focus.UNKNOWN;
    }
    public static boolean focused(String input,int target){return focus(input,target)==Focus.TV;}
    public static boolean onTv(CorePolicy.Frontend f){return f==CorePolicy.Frontend.LIBRARY||f==CorePolicy.Frontend.GAME;}
    /** Readbacks include a fresh, stable physical HDMI identity, current foreground, owned task and input. */
    public record Proof(CorePolicy.Frontend front,Plan plan,Focus focus){}
    public interface Verification {
        Proof read() throws Exception;
        void focus(Plan expected) throws Exception;
        void waitForRead() throws Exception;
    }
    public static void verify(Plan original,Verification v) throws Exception {
        if(original.op()==Operation.BLOCK)throw new IllegalStateException("handoff blocked");
        Plan pinned=original.op()==Operation.LAUNCH?null:original;
        boolean sent=false;
        for(int n=0;n<5;n++){
            if(n!=0)v.waitForRead();
            Proof evidence=v.read();
            if(evidence.front()==CorePolicy.Frontend.OTHER)throw new IllegalStateException("TV occupied");
            if(!onTv(evidence.front())||evidence.plan().op()!=Operation.FOCUS)continue;
            Plan current=evidence.plan();
            if(pinned!=null&&(current.root()!=pinned.root()||current.leaf()!=pinned.leaf()))
                throw new IllegalStateException("Peanuts task replaced");
            pinned=current;
            if(evidence.focus()==Focus.TV)return;
            if(!sent&&evidence.focus()==Focus.ELSEWHERE){v.focus(current);sent=true;}
        }
        throw new IllegalStateException("HDMI task or input focus not verified");
    }
    public enum HomeAction { OPEN, RETURN, CHECK, NONE }
    public static HomeAction home(CorePolicy.Frontend f,Focus focus){
        if(f==CorePolicy.Frontend.EMPTY)return HomeAction.OPEN;
        if(!onTv(f))return HomeAction.NONE;
        return switch(focus){case TV -> HomeAction.NONE;case ELSEWHERE -> HomeAction.RETURN;case UNKNOWN -> HomeAction.CHECK;};
    }
}
