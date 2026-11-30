package gamecenter.core;

import java.util.EnumMap;
import java.util.ArrayDeque;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static gamecenter.core.CorePolicy.*;

/** One serialized coordinator. A privileged host must enforce process-level uniqueness and caller authorization. */
public final class CoreService implements AutoCloseable {
    public enum Cleanup { NONE, CHANGED, BLOCKED }
    public interface Platform {
        Snapshot observe() throws Exception;
        default boolean allows(Action action) { return true; }
        default boolean allowsHome() { return true; }
        default boolean allowsInputRecovery() { return true; }
        default boolean verifiedProgress(Action action) { return false; }
        default Cleanup cleanupInput(boolean staleOnly) throws Exception { return Cleanup.NONE; }
        default Cleanup recoverInput() throws Exception {return Cleanup.BLOCKED;}
        default void returnHome(int displayId, Snapshot expected) throws Exception {throw new UnsupportedOperationException("Home unavailable");}
        /**
         * Re-read and validate physical display/session and action preconditions immediately
         * before changing the system. Return only after submission; observe() verifies results.
         * No game termination, blind input override, or arbitrary command execution.
         */
        void perform(Action action, Snapshot expected) throws Exception;
    }
    public enum Command { START, STOP, RESTART, REPAIR, STATUS, RECOVER_INPUT, REPAIR_ENV }
    public record Status(State state, String reason, Snapshot observation, Action pending,
                         int attempts, long generation) {}
    private final Platform platform;
    private final ScheduledThreadPoolExecutor queue = new ScheduledThreadPoolExecutor(1);
    private final ArrayDeque<String> eventLog=new ArrayDeque<>();
    public synchronized String recentLog() {return String.join("\n",eventLog);}
    private synchronized void log(String line) {
        if(eventLog.size()>=80)eventLog.removeFirst();
        eventLog.addLast(Instant.now()+" "+line);
    }
    private final AtomicBoolean changeQueued = new AtomicBoolean();
    private final EnumMap<Action, Integer> attempts = new EnumMap<>(Action.class);
    private final long retryMillis;
    private ScheduledFuture<?> retry;
    private volatile boolean closed;
    private boolean active, automaticLauncher, manualFocus, manualManagement;
    private String session;
    private int uncertainReads;
    private volatile long generation;
    private Status status = new Status(State.STOPPED, "not started", null, Action.NONE, 0, 0);

    public CoreService(Platform platform) { this(platform, 1000); }
    CoreService(Platform platform, long retryMillis) {
        this.platform = Objects.requireNonNull(platform);
        if (retryMillis < 1) throw new IllegalArgumentException("retryMillis");
        this.retryMillis = retryMillis;
        queue.setRemoveOnCancelPolicy(true);
    }
    public CompletableFuture<Status> submit(Command command) {
        Objects.requireNonNull(command);
        CompletableFuture<Status> result = new CompletableFuture<>();
        try {
            queue.execute(() -> {
                try {
                    if(command!=Command.STATUS)log("command "+command);
                    switch (command) {
                        case START -> {
                            if (!active) { active = true; reset(); reconcile(); }
                        }
                        case STOP -> {
                            active = false; reset();
                            Cleanup cleanup = cleanup(false);
                            if (cleanup == Cleanup.NONE) set(State.STOPPED, "user stopped", null, Action.NONE, 0);
                            else set(State.DEGRADED, "stopped dispatch; input cleanup incomplete", null, Action.NONE, 0);
                        }
                        case RESTART -> {
                            // Logical restart only. Process restart is a separate manual control operation.
                            active = true; reset(); reconcile();
                        }
                        case REPAIR -> {
                            if (active) {
                                cancelRetry(); attempts.clear(); uncertainReads=0;
                                automaticLauncher = true; manualFocus = true; manualManagement = true;
                                reconcile();
                            }
                        }
                        case REPAIR_ENV -> {
                            if(active){
                                cancelRetry();attempts.clear();uncertainReads=0;
                                automaticLauncher=true;manualFocus=false;manualManagement=false;
                                reconcile();
                            }
                        }
                        case RECOVER_INPUT -> {
                            active=false; reset();
                            Cleanup recovered=Cleanup.BLOCKED;
                            try {if(platform.allowsInputRecovery())recovered=platform.recoverInput();}
                            catch(Exception ignored){}
                            set(State.DEGRADED,recovered==Cleanup.CHANGED
                                ? "one stale intent reconciled; check remaining records before stop"
                                : recovered==Cleanup.NONE ? "no unresolved route; explicit stop to finish"
                                : "manual route recovery not verified",null,Action.NONE,0);
                            try {platform.observe();}catch(Exception ignored){}
                        }
                        case STATUS -> {}
                    }
                    result.complete(status);
                } catch (RuntimeException e) { result.completeExceptionally(e); }
            });
        } catch (RejectedExecutionException e) { result.completeExceptionally(e); }
        return result;
    }
    /** Coalesces callbacks; never executes a second concurrent controller task. */
    public void onObservationChanged() {
        if (closed || !changeQueued.compareAndSet(false, true)) return;
        try {
            queue.execute(() -> {
                changeQueued.set(false);
                if (active) reconcile();
            });
        } catch (RejectedExecutionException e) { changeQueued.set(false); }
    }
    private final AtomicBoolean homeQueued=new AtomicBoolean();
    /** Only the known external game session may be returned to Jarn; no game termination. */
    public void onExternalHome(int displayId) {
        if(closed||displayId<=1||!homeQueued.compareAndSet(false,true))return;
        long eventGeneration=generation;
        try {
            queue.schedule(()->{
                homeQueued.set(false);
                if(!active||closed||eventGeneration!=generation||!platform.allowsHome())return;
                try {
                    Snapshot s=platform.observe();
                    if(!s.systemReady()||!s.unlocked()||!s.dependencyReady()||!s.displayKnown()
                        ||s.hdmi()==null||s.hdmi().id()!=displayId||s.frontend()!=Frontend.GAME)return;
                    platform.returnHome(displayId,s);
                    automaticLauncher=true;
                    attempts.remove(Action.RESTORE_LAUNCHER);
                    scheduleRetry();
                }catch(Exception e){set(State.DEGRADED,"Home compensation not verified",null,Action.NONE,0);}
            },350,TimeUnit.MILLISECONDS);
        } catch(RejectedExecutionException e){homeQueued.set(false);}
    }
    private void reset() {
        cancelRetry(); attempts.clear(); session = null; uncertainReads=0;
        automaticLauncher = false; manualFocus = false; manualManagement = false; generation++;
    }
    private void cancelRetry() {
        if (retry != null) { retry.cancel(false); retry = null; }
    }
    private void scheduleRetry() {
        if (retry != null && !retry.isDone()) return;
        retry = queue.schedule(() -> {
            retry = null;
            if (active) reconcile();
        }, retryMillis, TimeUnit.MILLISECONDS);
    }
    private void reconcile() {
        if (!active || closed) return;
        Snapshot s;
        try { s = Objects.requireNonNull(platform.observe()); }
        catch (Exception e) {
            cancelRetry();
            set(State.DEGRADED, "observation failed", null, Action.NONE, 0);
            return;
        }
        if (s.displayKnown() && s.systemReady() && s.unlocked() && s.dependencyReady()) {
            Cleanup cleanup = cleanup(true);
            if (cleanup == Cleanup.BLOCKED) {
                cancelRetry(); set(State.DEGRADED, "input cleanup uncertain; manual recovery required", s, Action.NONE, 0); return;
            }
            if (cleanup == Cleanup.CHANGED) {
                set(State.CONFIGURING, "released stale input; awaiting readback", s, Action.NONE, 0);
                scheduleRetry(); return;
            }
        }
        if (s.displayKnown()) {
            String current = s.hdmi() == null ? null : s.hdmi().sessionKey();
            if (!Objects.equals(session, current)) {
                cancelRetry(); attempts.clear();
                session = current; generation++; uncertainReads=0;
                automaticLauncher = current != null; manualFocus = false; manualManagement = false;
            }
        }
        // Hotplug may arrive before the activity section settles. Never act on UNKNOWN.
        if(s.systemReady()&&s.unlocked()&&s.dependencyReady()&&s.displayKnown()&&s.hdmi()!=null
            &&automaticLauncher&&s.frontend()==Frontend.UNKNOWN&&uncertainReads<3){
            if(retry==null||retry.isDone()){uncertainReads++;scheduleRetry();}
            set(State.RECOVERING,"waiting for HDMI task observation",s,Action.NONE,uncertainReads);
            return;
        }
        if(s.frontend()!=Frontend.UNKNOWN)uncertainReads=0;
        if (s.frontend() == Frontend.DECK || s.frontend() == Frontend.GAME ||
            s.frontend() == Frontend.OTHER ||
            (s.frontend()==Frontend.MANAGEMENT_ONLY && !manualManagement)) automaticLauncher = false;
        if (s.frontend()!=Frontend.MANAGEMENT_ONLY) manualManagement=false;
        if (s.focusKnown() && s.externalFocus()) manualFocus = false;
        // Clear an action's retry budget only after affirmative observation of success.
        if (s.hdmi() != null && s.hdmi().displayReady()) attempts.remove(Action.APPLY_DISPLAY);
        if (s.frontend() == Frontend.DECK) attempts.remove(Action.RESTORE_LAUNCHER);
        if (s.input() == Input.VERIFIED || s.input() == Input.NONE) attempts.remove(Action.BIND_INPUT);
        if (s.focusKnown() && s.externalFocus()) attempts.remove(Action.RESTORE_FOCUS);
        Decision d = CorePolicy.evaluate(s, active, automaticLauncher, manualFocus, manualManagement);
        if (d.action() == Action.NONE) {
            cancelRetry(); set(d.state(), d.reason(), s, Action.NONE, 0); return;
        }
        if (!platform.allows(d.action())) {
            cancelRetry(); set(State.DEGRADED, "authorization required: " + d.action(), s, d.action(), 0); return;
        }
        int count = attempts.getOrDefault(d.action(), 0);
        if (count >= 3) {
            cancelRetry(); set(State.DEGRADED, "retry budget exhausted: " + d.action(), s, d.action(), count);
            return;
        }
        // Callback storms must not bypass the retry interval.
        if (retry != null && !retry.isDone()) {
            set(d.state(), "awaiting readback", s, d.action(), count); return;
        }
        attempts.put(d.action(), ++count);
        set(d.state(), d.reason(), s, d.action(), count);
        try {
            platform.perform(d.action(), s);
            if(d.action()==Action.BIND_INPUT && platform.verifiedProgress(d.action()))attempts.remove(d.action());
        }
        catch (Exception e) {
            set(State.RECOVERING, "operation failed: " + d.action(), s, d.action(), count);
        }
        // A successful call is not proof of success. Always re-observe on the next cycle.
        scheduleRetry();
    }
    private Cleanup cleanup(boolean staleOnly) {
        try { return platform.cleanupInput(staleOnly); }
        catch (Exception e) { return Cleanup.BLOCKED; }
    }
    private void set(State state, String reason, Snapshot s, Action action, int count) {
        if(status.state()!=state || !status.reason().equals(reason) || status.pending()!=action || status.attempts()!=count)
            log(state+" / "+reason+" / "+action+" / attempt="+count);
        status = new Status(state, reason, s, action, count, generation);
    }
    @Override public void close() {
        closed = true;
        queue.shutdownNow();
    }
}
