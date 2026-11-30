package gamecenter.core;

import java.util.*;
import java.util.regex.*;

/** Conservative parser for the One UI dumpsys format. No raw identifiers in UI/log output. */
public final class SystemObservation {
    private SystemObservation() {}
    private static final Pattern DISPLAY = Pattern.compile(
        "mBaseDisplayInfo=DisplayInfo\\{\"([^\"]*)\", displayId (\\d+),");
    private static final Pattern UID = Pattern.compile("uniqueId \"((?:physical|local):[^\"]+)\"");
    private static final Pattern DEVICE = Pattern.compile("^  Device (-?\\d+): (.*)$");
    private static final Pattern FOCUS = Pattern.compile("^\\s*FocusedDisplayId:\\s*(-?\\d+)\\s*$");
    private static final Pattern TASK_DISPLAY = Pattern.compile("^Display #(\\d+) .*");
    private static final Pattern TOP = Pattern.compile("topResumedActivity=ActivityRecord\\{[^}]*? u\\d+ (\\S+) t\\d+");
    public static boolean isPhysicalUniqueId(String value) {
        return value!=null && value.matches("(?:physical|local):[^\\s\\\"]+");
    }
    public record Hdmi(int id, String uniqueId) {}
    public record Displays(boolean known, Hdmi target) {}
    public record Route(String name, boolean external, String port, String uniquePort,
                        String descriptorTarget, boolean complete) {
        public CorePolicy.Input classify(String expected) {
            if (!complete || !external) return CorePolicy.Input.UNKNOWN;
            if (!"<none>".equals(port) || !"<none>".equals(uniquePort))
                return CorePolicy.Input.CONFLICT;
            if ("<none>".equals(descriptorTarget)) return CorePolicy.Input.NEEDS_BIND;
            return expected.equals(descriptorTarget) ? CorePolicy.Input.VERIFIED : CorePolicy.Input.CONFLICT;
        }
    }
    public record Inputs(boolean known, Map<Integer,Route> routes, Integer focusId) {}
    public static Displays displays(String dump) {
        List<Hdmi> targets = new ArrayList<>();
        boolean recognized = false;
        for (String line : dump.split("\\R")) {
            Matcher m = DISPLAY.matcher(line);
            if (!m.find()) continue;
            recognized = true;
            int id = Integer.parseInt(m.group(2));
            if (id <= 1 || !m.group(1).toLowerCase(Locale.ROOT).contains("hdmi")) continue;
            Matcher unique = UID.matcher(line);
            if (!line.contains("FLAG_TRUSTED") || !line.contains("type EXTERNAL")
                || !line.contains("address {port=") || !unique.find() || !isPhysicalUniqueId(unique.group(1)))
                return new Displays(false,null);
            targets.add(new Hdmi(id,unique.group(1)));
        }
        return recognized && targets.size() <= 1
            ? new Displays(true,targets.isEmpty()?null:targets.get(0))
            : new Displays(false,null);
    }
    /** WindowManager's effective size, not the physical mode or app-context metrics. */
    public record Size(int width,int height) {}
    public static Size logicalSize(String dump,Hdmi target) {
        if(target==null || !new Displays(true,target).equals(displays(dump)))return null;
        Pattern p=Pattern.compile("m(Base|Override)DisplayInfo=DisplayInfo\\{\"[^\"]*\", displayId (\\d+),.*?\\breal (\\d+) x (\\d+),");
        Size base=null,override=null;
        for(String line:dump.split("\\R")){
            Matcher m=p.matcher(line);
            if(!m.find()||Integer.parseInt(m.group(2))!=target.id())continue;
            Size v=new Size(Integer.parseInt(m.group(3)),Integer.parseInt(m.group(4)));
            if(v.width()<=0||v.height()<=0)return null;
            if(m.group(1).equals("Base")){if(base!=null)return null;base=v;}
            else {if(override!=null)return null;override=v;}
        }
        return base==null?null:override!=null?override:base;
    }
    /** No unknown, foreign or game Activity in the target display history. */
    public static boolean safePhysicalModeTarget(String dump,int target,CorePolicy.Frontend expected){
        if(target<=1||frontend(dump,target)!=expected||
            (expected!=CorePolicy.Frontend.EMPTY&&expected!=CorePolicy.Frontend.STAGE&&expected!=CorePolicy.Frontend.DECK))return false;
        boolean inside=false,seen=false,complete=false;
        for(String line:dump.split("\\R")){
            if(line.startsWith("ActivityTaskSupervisor state:")){complete=true;break;}
            Matcher d=TASK_DISPLAY.matcher(line);
            if(d.matches()){
                inside=Integer.parseInt(d.group(1))==target;
                if(inside){if(seen)return false;seen=true;}continue;
            }
            if(inside&&taskSectionEnd(line)){inside=false;continue;}
            if(!inside||!line.contains("* Hist"))continue;
            Matcher h=JARN_HISTORY.matcher(line);
            if(!h.matches()||(!STAGE_COMPONENT.equals(h.group(1))&&!DECK_COMPONENT.equals(h.group(1))))return false;
        }
        return seen&&complete;
    }
    private static final String STAGE_COMPONENT="jr.brian.home/jr.brian.jarnfe.shell.JarnStageActivity";
    private static final String DECK_COMPONENT="jr.brian.home/jr.brian.jarnfe.shell.JarnDeckActivity";
    private static final Pattern ROOT_TASK=Pattern.compile("^  \\* Task\\{\\S+ #(\\d+) .*?\\btype=standard\\b.*?\\bU=0\\b.*?\\bsz=1\\}$");
    private static final Pattern JARN_HISTORY=Pattern.compile("^\\s*\\* Hist\\s*#0: ActivityRecord\\{[^}]*? u0 (\\S+) t(\\d+)\\}\\s*$");
    private record JarnTask(int display,int id) {}
    public enum LauncherOp { START_STAGE, SWITCH_DECK, MOVE_STAGE, MOVE_DECK, BLOCKED }
    public record LauncherPlan(LauncherOp op,int source,int task) {}
    private static LauncherPlan launcher(LauncherOp op,JarnTask task){
        return new LauncherPlan(op,task==null?-1:task.display(),task==null?-1:task.id());
    }
    /**
     * Identify only standalone, user-zero Jarn root tasks in complete per-display activity history.
     * Never migrate other packages, mixed stacks, duplicated tasks, or another external display.
     */
    public static LauncherPlan launcherPlan(String dump,int target,CorePolicy.Frontend expected) {
        LauncherPlan blocked=launcher(LauncherOp.BLOCKED,null);
        if(target<=1||frontend(dump,target)!=expected||
            (expected!=CorePolicy.Frontend.EMPTY&&expected!=CorePolicy.Frontend.STAGE&&expected!=CorePolicy.Frontend.MANAGEMENT_ONLY))
            return blocked;
        Set<Integer> seen=new HashSet<>();
        JarnTask stage=null,deck=null;
        Integer display=null,root=null;
        boolean complete=false;
        for(String line:dump.split("\\R")){
            if(line.startsWith("ActivityTaskSupervisor state:")){complete=true;break;}
            Matcher d=TASK_DISPLAY.matcher(line);
            if(d.matches()){
                display=Integer.parseInt(d.group(1));root=null;
                if(!seen.add(display))return blocked;
                continue;
            }
            if(display==null)continue;
            if(taskSectionEnd(line)){display=null;root=null;continue;}
            if(line.trim().startsWith("* Task{")){
                Matcher t=ROOT_TASK.matcher(line);
                root=t.matches()?Integer.parseInt(t.group(1)):null;
            }
            if(!line.contains("* Hist")||!line.contains("jr.brian.home/"))continue;
            Matcher h=JARN_HISTORY.matcher(line);
            if(!h.matches())return blocked;
            String component=h.group(1);
            if(!STAGE_COMPONENT.equals(component)&&!DECK_COMPONENT.equals(component))continue;
            int id=Integer.parseInt(h.group(2));
            if(root==null||root!=id||id<=0)return blocked;
            JarnTask task=new JarnTask(display,id);
            if(STAGE_COMPONENT.equals(component)){if(stage!=null)return blocked;stage=task;}
            else {if(deck!=null)return blocked;deck=task;}
        }
        if(!complete||!seen.contains(target)||(stage!=null&&deck!=null&&stage.id()==deck.id()))return blocked;
        if((stage!=null&&stage.display()>1&&stage.display()!=target)||
            (deck!=null&&deck.display()>1&&deck.display()!=target))return blocked;
        if(expected==CorePolicy.Frontend.STAGE){
            if(stage==null||stage.display()!=target)return blocked;
            if(deck!=null&&deck.display()!=target)return launcher(LauncherOp.MOVE_DECK,deck);
            return launcher(LauncherOp.SWITCH_DECK,null);
        }
        if((stage!=null&&stage.display()==target)||(deck!=null&&deck.display()==target))return blocked;
        if(stage!=null)return launcher(LauncherOp.MOVE_STAGE,stage);
        if(deck!=null)return launcher(LauncherOp.MOVE_DECK,deck);
        return launcher(LauncherOp.START_STAGE,null);
    }
    private static final class Builder {
        String name, external, port, uniquePort, desc;
        boolean duplicate;
        Route build() {
            boolean complete = !duplicate && ("true".equals(external) || "false".equals(external))
                && port != null && uniquePort != null && desc != null
                && !port.isBlank() && !uniquePort.isBlank() && !desc.isBlank();
            return new Route(name,"true".equals(external),port,uniquePort,desc,complete);
        }
        String field(String old,String value) { if(old!=null) duplicate=true; return value; }
        void read(String line) {
            int sep=line.indexOf(':');
            if(sep<0)return;
            String v=line.substring(sep+1).trim();
            switch(line.substring(0,sep).trim()) {
                case "IsExternal" -> external=field(external,v);
                case "AssociatedDisplayPort" -> port=field(port,v);
                case "AssociatedDisplayUniqueIdByPort" -> uniquePort=field(uniquePort,v);
                case "AssociatedDisplayUniqueIdByDescriptor" -> desc=field(desc,v);
                default -> {}
            }
        }
    }
    public static Inputs inputs(String dump) {
        Map<Integer,Route> routes=new HashMap<>();
        boolean reader=false, seen=false, duplicate=false;
        Integer focus=null, id=null;
        Builder b=null;
        for(String line:dump.split("\\R")) {
            Matcher fm=FOCUS.matcher(line);
            if(fm.matches()) {
                int f=Integer.parseInt(fm.group(1));
                if(focus!=null && focus!=f) duplicate=true;
                focus=f;
            }
            if(line.startsWith("Input Reader State")) { reader=true;seen=true; continue; }
            if(!reader)continue;
            Matcher m=DEVICE.matcher(line);
            if(m.matches()) {
                if(b!=null && routes.put(id,b.build())!=null)duplicate=true;
                id=Integer.parseInt(m.group(1)); b=new Builder(); b.name=m.group(2);
            } else if(!line.isBlank() && !Character.isWhitespace(line.charAt(0))) {
                if(b!=null && routes.put(id,b.build())!=null)duplicate=true;
                b=null;reader=false;
            } else if(b!=null && line.startsWith("    ") && !line.startsWith("     ")) b.read(line);
        }
        if(b!=null && routes.put(id,b.build())!=null)duplicate=true;
        return new Inputs(seen && !duplicate,Map.copyOf(routes),duplicate?null:focus);
    }
    public record Associations(boolean known, Map<String,String> entries) {}
    /** Java service map includes disconnected devices; Reader alone cannot prove cleanup. */
    public static Associations associations(String dump) {
        boolean javaState=false, end=false, inUnique=false, invalid=false;
        Map<String,String> entries=new HashMap<>();
        for(String raw:dump.split("\\R")) {
            String line=raw.trim();
            if(line.equals("Input Manager Service (Java) State:")) {
                if(javaState)invalid=true;
                javaState=true; continue;
            }
            if(!javaState)continue;
            if(line.equals("mAdditionalDisplayInputProperties:")) {end=true;break;}
            if(line.equals("Unique Id Associations:")) {inUnique=true;continue;}
            if(line.endsWith(":")) {inUnique=false;continue;}
            if(line.startsWith("descriptor:")) {
                int pos=line.indexOf(" uniqueId: ");
                if(!inUnique || pos<12) {invalid=true;continue;}
                String key=line.substring("descriptor:".length(),pos).trim();
                String value=line.substring(pos+" uniqueId: ".length()).trim();
                if(key.isBlank()||value.isBlank()||entries.put(key,value)!=null)invalid=true;
            } else if(inUnique && !line.isBlank()
                && !(line.startsWith("port: ")&&line.contains(" uniqueId: "))) invalid=true;
        }
        return new Associations(javaState&&end&&!invalid,Map.copyOf(entries));
    }
    private static boolean taskSectionEnd(String line) {
        return line.startsWith("  ResumedActivity:") || line.startsWith("ActivityTaskSupervisor state:")
            || (!line.isBlank() && !Character.isWhitespace(line.charAt(0)));
    }
    /** Resolve only an unambiguous existing Jarn Deck task on the requested display. */
    public static Integer deckTask(String dump,int target) {
        if(frontend(dump,target)!=CorePolicy.Frontend.DECK)return null;
        boolean inside=false;
        Integer task=null;
        Pattern p=Pattern.compile("topResumedActivity=ActivityRecord\\{[^}]*? u0 jr\\.brian\\.home/jr\\.brian\\.jarnfe\\.shell\\.JarnDeckActivity t(\\d+)");
        for(String line:dump.split("\\R")) {
            Matcher d=TASK_DISPLAY.matcher(line);
            if(d.matches()){inside=Integer.parseInt(d.group(1))==target;continue;}
            if(inside&&taskSectionEnd(line))inside=false;
            if(!inside)continue;
            Matcher m=p.matcher(line);
            if(m.find()) {
                int value=Integer.parseInt(m.group(1));
                if(value<=0||(task!=null&&task!=value))return null;
                task=value;
            }
        }
        return task;
    }
    /** Exact current allowlisted game identity, including task, for Home compensation. */
    public static String gameTask(String dump,int target) {
        if(frontend(dump,target)!=CorePolicy.Frontend.GAME)return null;
        boolean inside=false;
        String result=null;
        Pattern p=Pattern.compile("topResumedActivity=ActivityRecord\\{[^}]*? u0 ((?:org\\.nx2a\\.supermarioodyssey|dev\\.eden\\.eden_emulator)/\\S+) t(\\d+)");
        for(String line:dump.split("\\R")) {
            Matcher d=TASK_DISPLAY.matcher(line);
            if(d.matches()){inside=Integer.parseInt(d.group(1))==target;continue;}
            if(inside&&taskSectionEnd(line))inside=false;
            if(!inside)continue;
            Matcher m=p.matcher(line);
            if(m.find()) {
                String value=m.group(1)+"#"+m.group(2);
                if(result!=null&&!result.equals(value))return null;
                result=value;
            }
        }
        return result;
    }
    /** Only an explicit known Jarn component or a known empty task section is classified. */
    public static CorePolicy.Frontend frontend(String dump,int target) {
        boolean inside=false, seen=false, hasActivity=false;
        int histories=0;
        boolean managementOnly=true;
        String top=null;
        String management="io.github.to_o.gamecenter/gamecenter.app.MainActivity";
        Pattern history=Pattern.compile("\\* Hist\\s*#\\d+: ActivityRecord\\{[^}]*? u0 (\\S+) t\\d+");
        for(String line:dump.split("\\R")) {
            Matcher m=TASK_DISPLAY.matcher(line);
            if(m.matches()) {inside=Integer.parseInt(m.group(1))==target;seen|=inside;continue;}
            if(inside&&taskSectionEnd(line))inside=false;
            if(!inside)continue;
            if(line.contains("ActivityRecord{") || line.contains("Task{"))hasActivity=true;
            if(line.contains("* Hist")) {
                Matcher h=history.matcher(line);
                if(!h.find() || !management.equals(h.group(1))) managementOnly=false;
                else histories++;
            }
            Matcher t=TOP.matcher(line);
            if(t.find()) {
                if(top!=null && !top.equals(t.group(1)))return CorePolicy.Frontend.UNKNOWN;
                top=t.group(1);
            }
        }
        if(top==null)return seen && !hasActivity ? CorePolicy.Frontend.EMPTY : CorePolicy.Frontend.UNKNOWN;
        if(top.equals(management) && managementOnly && histories==1)return CorePolicy.Frontend.MANAGEMENT_ONLY;
        if(top.equals("jr.brian.home/jr.brian.jarnfe.shell.JarnDeckActivity"))return CorePolicy.Frontend.DECK;
        if(top.equals("jr.brian.home/jr.brian.jarnfe.shell.JarnStageActivity"))return CorePolicy.Frontend.STAGE;
        if(top.startsWith("org.nx2a.supermarioodyssey/") || top.startsWith("dev.eden.eden_emulator/"))return CorePolicy.Frontend.GAME;
        return CorePolicy.Frontend.OTHER;
    }
}
