package gamecenter.core;

import java.util.Objects;

/** Android owns input. The core only manages a trusted physical television. */
public final class CorePolicy {
    private CorePolicy() {}
    public enum State { WAIT_SYSTEM, WAIT_UNLOCK, IDLE, CONFIGURING, READY, GAMING, RECOVERING, DEGRADED, STOPPED }
    public enum Frontend { UNKNOWN, EMPTY, LIBRARY, GAME, OTHER }
    public enum Action { NONE, PREFER_HDMI_MODE, OPEN_LIBRARY, RETURN_FOCUS }
    public record Display(int id, String uniqueId, int physicalWidth, int physicalHeight,
                          float physicalHz, float preferred1080Hz) {
        public Display {
            if (id <= 1 || !SystemObservation.isPhysicalUniqueId(uniqueId))
                throw new IllegalArgumentException("physical HDMI identity required");
        }
        public boolean physical1080p60() {
            return physicalWidth == 1920 && physicalHeight == 1080 && near60(physicalHz);
        }
        public boolean physicalUhd4k() {
            return isUhd4k(physicalWidth, physicalHeight);
        }
        public String sessionKey() { return id + ":" + uniqueId; }
    }
    public record Snapshot(boolean systemReady, boolean unlocked, boolean dependencyReady,
                           boolean displayKnown, Display hdmi, Frontend frontend, TvHandoff.Focus focus, boolean safeModeTask) {
        public Snapshot(boolean ready,boolean unlocked,boolean dependency,boolean known,Display hdmi,Frontend frontend){
            this(ready,unlocked,dependency,known,hdmi,frontend,TvHandoff.Focus.UNKNOWN,false);
        }
        public Snapshot {
            Objects.requireNonNull(frontend);Objects.requireNonNull(focus);
            if (!displayKnown && hdmi != null) throw new IllegalArgumentException("unknown HDMI");
        }
        public boolean available() {
            return systemReady && unlocked && dependencyReady && displayKnown && hdmi != null;
        }
    }
    public static boolean isUhd4k(int width,int height) { return height==2160 && (width==3840 || width==4096); }
    public static boolean near60(float hz) { return Float.isFinite(hz) && hz >= 59.9f && hz <= 60.1f; }
    public static boolean isQhd(int width,int height){return width==2560 && height==1440;}
    /** Standard 2160p modes; QHD remains explicit user choice only. */
    public static boolean manualModeEligible(Snapshot s) {
        return s!=null && s.available() && s.safeModeTask()
            && (s.frontend()==Frontend.EMPTY||s.frontend()==Frontend.LIBRARY)
            && (s.hdmi().physicalUhd4k()||isQhd(s.hdmi().physicalWidth(),s.hdmi().physicalHeight()))
            && near60(s.hdmi().preferred1080Hz());
    }
    /** Preliminary mode gate; the platform must match the exact EDID/size pair before arming. */
    public static boolean vendorReplugEligible(Snapshot s) {
        return s!=null && physicalModeEligible(s)
            && HdmiVendorProfile.forSourceMode(s.hdmi().physicalWidth(),s.hdmi().physicalHeight())!=null;
    }
    public static boolean physicalModeEligible(Snapshot s) {
        return s.available() && s.safeModeTask() && (s.frontend() == Frontend.EMPTY || s.frontend() == Frontend.LIBRARY)
            && s.hdmi().physicalUhd4k()
            && near60(s.hdmi().preferred1080Hz());
    }
}
