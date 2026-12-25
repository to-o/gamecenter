package gamecenter.core;

import java.util.Collection;
import java.util.List;
import java.util.function.Function;
import gamecenter.core.SystemObservation.Displays;
import gamecenter.core.SystemObservation.Hdmi;

/** Explicit STOP only. Global vendor state must be released separately.
 * Returns the number of retained offline resources, or -1 if cleanup is unconfirmed. */
public final class DisplayCleanup {
    private DisplayCleanup() {}
    public interface Probe { Displays read() throws Exception; }
    public interface Restore<T> { boolean finish(T row, Hdmi target) throws Exception; }

    public static <T> int finish(Collection<T> rows, Function<T,String> identity,
                                 Probe probe, Restore<T> restore) throws Exception {
        if (rows.isEmpty()) return 0;
        Displays before = probe.read();
        if (!before.known()) return -1;
        Hdmi target = before.target();
        int deferred = 0;
        for (T row : List.copyOf(rows)) {
            String id = identity.apply(row);
            if (!SystemObservation.isPhysicalUniqueId(id)) return -1;
            if (target == null || !id.equals(target.uniqueId())) {
                deferred++;
                continue;
            }
            // Callback checks identity and foreground again around the actual write.
            if (!restore.finish(row, target)) return -1;
        }
        // Never classify a transient disconnect as a stable switch.
        return deferred == 0 || before.equals(probe.read()) ? deferred : -1;
    }
}
