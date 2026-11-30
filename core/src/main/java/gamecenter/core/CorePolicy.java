package gamecenter.core;

import java.util.Objects;

/** Pure JVM policy; Android observations and side effects belong to Platform. */
public final class CorePolicy {
    public enum State { WAIT_SYSTEM, WAIT_UNLOCK, IDLE, CONNECTING, CONFIGURING,
        READY, GAMING, RECOVERING, DEGRADED, STOPPED }
    public enum Frontend { UNKNOWN, EMPTY, STAGE, DECK, GAME, MANAGEMENT_ONLY, OTHER }
    public enum Input { NONE, VERIFIED, NEEDS_BIND, CONFLICT, UNKNOWN }
    public enum Action { NONE, PREFER_HDMI_MODE, APPLY_DISPLAY, RESTORE_LAUNCHER, BIND_INPUT, RESTORE_FOCUS }
    public record Display(int id, String uniqueId, int physicalWidth, int physicalHeight,
                          int logicalWidth, int logicalHeight, float physicalHz, float preferred1080Hz) {
        // Compatibility constructor for JVM fixtures without a supported-mode inventory.
        public Display(int id,String uniqueId,int physicalWidth,int physicalHeight,int logicalWidth,int logicalHeight){
            this(id,uniqueId,physicalWidth,physicalHeight,logicalWidth,logicalHeight,0,0);
        }
        public Display {
            if (id <= 0 || uniqueId == null || uniqueId.isBlank())
                throw new IllegalArgumentException("physical HDMI identity required");
        }
        public boolean uhd() {
            return physicalWidth >= 3840 && physicalHeight >= 2160;
        }
        public boolean physical1080p60() {
            return physicalWidth==1920&&physicalHeight==1080&&near60(physicalHz);
        }
        public boolean supports1080p60(){return near60(preferred1080Hz);}
        public boolean displayReady() {
            return !(uhd()||physical1080p60()) || (logicalWidth == 1920 && logicalHeight == 1080);
        }
        public String sessionKey() { return id + ":" + uniqueId; }
    }
    /** An adapter must filter to trusted physical HDMI; ambiguous/failed discovery is not absence. */
    public record Snapshot(boolean systemReady, boolean unlocked, boolean dependencyReady,
                           boolean displayKnown, Display hdmi, Frontend frontend, Input input,
                           boolean focusKnown, boolean externalFocus) {
        public Snapshot {
            Objects.requireNonNull(frontend);
            Objects.requireNonNull(input);
            if (!displayKnown && hdmi != null) throw new IllegalArgumentException("unknown HDMI");
        }
    }
    public record Decision(State state, Action action, String reason) {
        public Decision {
            Objects.requireNonNull(state); Objects.requireNonNull(action); Objects.requireNonNull(reason);
        }
    }
    public static boolean near60(float hz){return Float.isFinite(hz)&&hz>=59.9f&&hz<=60.1f;}
    public static boolean physicalModeEligible(Snapshot s){
        return s.systemReady()&&s.unlocked()&&s.dependencyReady()&&s.displayKnown()&&s.hdmi()!=null
            &&s.hdmi().supports1080p60()&&!s.hdmi().physical1080p60()
            &&(s.frontend()==Frontend.EMPTY||s.frontend()==Frontend.STAGE||s.frontend()==Frontend.DECK);
    }
    private CorePolicy() {}
    public static Decision evaluate(Snapshot s, boolean active, boolean automaticLauncher,
                                    boolean manualFocus) {
        return evaluate(s,active,automaticLauncher,manualFocus,false);
    }
    public static Decision evaluate(Snapshot s, boolean active, boolean automaticLauncher,
                                    boolean manualFocus, boolean explicitManagement) {
        if (!active) return waitAt(State.STOPPED, "user stopped");
        if (!s.systemReady()) return waitAt(State.WAIT_SYSTEM, "system not ready");
        if (!s.unlocked()) return waitAt(State.WAIT_UNLOCK, "user not unlocked");
        if (!s.dependencyReady()) return waitAt(State.RECOVERING, "privileged interface unavailable");
        if (!s.displayKnown()) return waitAt(State.DEGRADED, "HDMI discovery uncertain");
        if (s.hdmi() == null) return waitAt(State.IDLE, "no physical HDMI");
        // Never change display or launch over an unknown or active game/other application.
        if (s.frontend() == Frontend.UNKNOWN)
            return waitAt(State.DEGRADED, "foreground unknown");
        boolean game = s.frontend() == Frontend.GAME;
        boolean protectedSession = game || s.frontend() == Frontend.OTHER || s.frontend()==Frontend.MANAGEMENT_ONLY;
        if (s.frontend()==Frontend.MANAGEMENT_ONLY && explicitManagement && automaticLauncher)
            return new Decision(State.CONFIGURING, Action.RESTORE_LAUNCHER, "explicit management-only handoff");
        if (!protectedSession && automaticLauncher &&
            (s.frontend() == Frontend.EMPTY || s.frontend() == Frontend.STAGE)) {
            // One UI may reject wm size before an Activity exists; initialize frontend first.
            return new Decision(State.CONFIGURING, Action.RESTORE_LAUNCHER, "initialize Jarn");
        }
        if (s.frontend()==Frontend.DECK && !s.hdmi().displayReady())
            return new Decision(State.CONFIGURING, Action.APPLY_DISPLAY, "UHD logical size differs");
        if (s.input() == Input.NEEDS_BIND)
            return new Decision(State.CONFIGURING, Action.BIND_INPUT, "unassociated external gamepad");
        if (s.input() == Input.CONFLICT || s.input() == Input.UNKNOWN)
            return waitAt(State.DEGRADED, "input ownership or association uncertain");
        if (manualFocus && s.focusKnown() && !s.externalFocus()
            && s.frontend() == Frontend.DECK)
            return new Decision(State.CONFIGURING, Action.RESTORE_FOCUS, "explicit focus repair");
        if (game) return waitAt(State.GAMING, "game session retained");
        if (s.frontend() == Frontend.DECK && s.hdmi().displayReady())
            return waitAt(State.READY,s.focusKnown()&&s.externalFocus()?"observed ready":"deck ready; focus separate");
        return waitAt(State.DEGRADED, "frontend not ready; explicit repair available");
    }
    private static Decision waitAt(State state, String reason) {
        return new Decision(state, Action.NONE, reason);
    }
}
