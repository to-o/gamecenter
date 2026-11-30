package gamecenter.core;

/** A persisted authorization is never a trigger. Legacy automatic values fail closed. */
public final class ManualRunIntent {
    private ManualRunIntent() {}
    public static boolean allowed(String raw) { return "MANUAL_RUN\n".equals(raw); }
    public static String encode(boolean run) { return run ? "MANUAL_RUN\n" : "MANUAL_STOP\n"; }
}
