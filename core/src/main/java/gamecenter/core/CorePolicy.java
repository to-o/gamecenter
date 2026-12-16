package gamecenter.core;

import java.util.Objects;

/** Android owns input. The core only manages a trusted physical television. */
public final class CorePolicy {
    private CorePolicy() {}
    public enum State { WAIT_SYSTEM, WAIT_UNLOCK, IDLE, CONFIGURING, READY, GAMING, RECOVERING, DEGRADED, STOPPED }
    public enum Frontend { UNKNOWN, EMPTY, LIBRARY, GAME, OTHER }
    public enum Action { NONE, PREFER_HDMI_MODE, OPEN_LIBRARY }
    public record Display(int id, String uniqueId, int physicalWidth, int physicalHeight,
                          float physicalHz, float preferred1080Hz) {
        public Display {
            if (id <= 1 || !SystemObservation.isPhysicalUniqueId(uniqueId))
                throw new IllegalArgumentException("physical HDMI identity required");
        }
        public boolean physical1080p60() {
            return physicalWidth == 1920 && physicalHeight == 1080 && near60(physicalHz);
        }
        public boolean highResolution() {
            return (physicalWidth == 3840 && physicalHeight == 2160)
                || (physicalWidth == 2560 && physicalHeight == 1440);
        }
        public String sessionKey() { return id + ":" + uniqueId; }
    }
    public record Snapshot(boolean systemReady, boolean unlocked, boolean dependencyReady,
                           boolean displayKnown, Display hdmi, Frontend frontend) {
        public Snapshot {
            Objects.requireNonNull(frontend);
            if (!displayKnown && hdmi != null) throw new IllegalArgumentException("unknown HDMI");
        }
        public boolean available() {
            return systemReady && unlocked && dependencyReady && displayKnown && hdmi != null;
        }
    }
    public static boolean near60(float hz) { return Float.isFinite(hz) && hz >= 59.9f && hz <= 60.1f; }
    public static boolean physicalModeEligible(Snapshot s) {
        return s.available() && s.frontend() == Frontend.EMPTY && s.hdmi().highResolution()
            && near60(s.hdmi().preferred1080Hz());
    }
}
