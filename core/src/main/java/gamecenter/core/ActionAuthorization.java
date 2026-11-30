package gamecenter.core;

/** Ordinary launcher recovery is not an experimental system mutation. */
public final class ActionAuthorization {
    private ActionAuthorization() {}
    public static boolean allows(CorePolicy.Action action, boolean advanced) {
        return switch(action) {
            case NONE, RESTORE_LAUNCHER -> true;
            case BIND_INPUT, APPLY_DISPLAY, RESTORE_FOCUS -> advanced;
        };
    }
    public static boolean allowsHome(boolean advanced) { return advanced; }
}
