package gamecenter.core;

import java.util.*;
import java.util.regex.*;

/** Conservative parser for the One UI dumpsys format. No raw identifiers in UI/log output. */
public final class SystemObservation {
    private SystemObservation() {}
    private static final Pattern DISPLAY = Pattern.compile(
        "mBaseDisplayInfo=DisplayInfo\\{\"([^\"]*)\", displayId (\\d+),");
    private static final Pattern EXTERNAL=Pattern.compile("\\btype EXTERNAL(?:[, }]|$)");
    private static final Pattern TRUSTED=Pattern.compile("\\bFLAG_TRUSTED\\b");
    private static final Pattern PORT=Pattern.compile("\\baddress \\{port=[0-9]{1,3}(?:[,}])");
    private static final Pattern UID = Pattern.compile("uniqueId \"((?:physical|local):[^\"]+)\"");
    private static final Pattern TASK_DISPLAY = Pattern.compile("^Display #(\\d+) .*");
    private static final Pattern TOP = Pattern.compile("topResumedActivity=ActivityRecord\\{[^}]*? u\\d+ (\\S+) t\\d+");
    public static boolean isPhysicalUniqueId(String value) {
        return value!=null && value.matches("(?:physical|local):[^\\s\\\"]+");
    }
    public record Hdmi(int id, String uniqueId) {}
    public record Displays(boolean known, Hdmi target) {}
    public static Displays displays(String dump) {
        List<Hdmi> targets = new ArrayList<>();
        boolean recognized = false;
        for (String line : dump.split("\\R")) {
            Matcher m = DISPLAY.matcher(line);
            if (!m.find()) continue;
            recognized = true;
            int id = Integer.parseInt(m.group(2));
            if(id<=1)continue;
            // Friendly names are localized and user-controlled. Only parse structural fields after the name.
            String fields=line.substring(m.end());
            boolean external=EXTERNAL.matcher(fields).find();
            if(!external&&!m.group(1).toLowerCase(Locale.ROOT).contains("hdmi"))continue;
            Matcher unique=UID.matcher(fields);
            if(!external||!TRUSTED.matcher(fields).find()||!PORT.matcher(fields).find()||!unique.find()||!isPhysicalUniqueId(unique.group(1)))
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
    public static final String PACKAGE = "dev.nxnative.android.peanuts";
    public static final String LIBRARY = PACKAGE + "/dev.nxnative.android.MainActivity";
    private static final String GAME = PACKAGE + "/dev.nxnative.android.GameActivity";

    // Current task/resumed records precede this top-level AOSP/One UI section marker.
    // Orientation/transition history after it can retain a GameActivity long after its process exits.
    private static boolean endOfTaskInventory(String line) {
        return line.stripTrailing().equals("ActivityTaskSupervisor state:");
    }
    /** A missing, duplicated or truncated section is never an empty television. */
    public static CorePolicy.Frontend frontend(String dump, int target) {
        if (target <= 1) return CorePolicy.Frontend.UNKNOWN;
        boolean inside = false, seen = false, complete = false, occupied = false;
        String top = null;
        for (String line : dump.split("\\R")) {
            if (endOfTaskInventory(line)) { complete = true; break; }
            Matcher d = TASK_DISPLAY.matcher(line);
            if (d.matches()) {
                inside = Integer.parseInt(d.group(1)) == target;
                if (inside && seen) return CorePolicy.Frontend.UNKNOWN;
                seen |= inside;
                continue;
            }
            if (line.startsWith("  ResumedActivity:") ||
                (!line.isBlank() && !Character.isWhitespace(line.charAt(0)))) inside = false;
            if (!inside) continue;
            if (line.contains("ActivityRecord{") || line.contains("Task{") || line.contains("* Hist")) occupied = true;
            Matcher m = TOP.matcher(line);
            if (m.find()) {
                if (top != null || !m.group().contains(" u0 ")) return CorePolicy.Frontend.UNKNOWN;
                top = m.group(1);
            }
        }
        if (!complete || !seen) return CorePolicy.Frontend.UNKNOWN;
        if (top == null) return occupied ? CorePolicy.Frontend.UNKNOWN : CorePolicy.Frontend.EMPTY;
        if (top.equals(LIBRARY)) return CorePolicy.Frontend.LIBRARY;
        if (top.equals(GAME)) return CorePolicy.Frontend.GAME;
        return CorePolicy.Frontend.OTHER;
    }

    /** Restore on an empty TV or in a library-only stack; never over a hidden game or foreign task. */
    public static boolean safePhysicalModeTarget(String dump, int target, CorePolicy.Frontend expected) {
        if ((expected != CorePolicy.Frontend.EMPTY && expected != CorePolicy.Frontend.LIBRARY)
                || frontend(dump, target) != expected) return false;
        boolean inside = false;
        int history = 0;
        for (String line : dump.split("\\R")) {
            if (endOfTaskInventory(line)) return expected == CorePolicy.Frontend.EMPTY || history == 1;
            // All displays AND the global resumed record, not just the target/top activity.
            // Fail closed on any game reference within the live inventory, even an unfamiliar record shape.
            if (line.contains(GAME)) return false;
            Matcher d = TASK_DISPLAY.matcher(line);
            if (d.matches()) { inside = Integer.parseInt(d.group(1)) == target; continue; }
            if (inside && line.contains("* Hist")) {
                if (!line.contains(" u0 " + LIBRARY + " t")) return false;
                history++;
            }
        }
        return false; // Missing end marker: never authorize from a partial dump.
    }
}
