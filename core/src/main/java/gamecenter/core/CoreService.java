package gamecenter.core;

import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static gamecenter.core.CorePolicy.*;

/** One serialized coordinator. A privileged host must enforce process-level uniqueness and caller authorization. */
public final class CoreService implements AutoCloseable {
    public interface Platform {
        Snapshot observe() throws Exception;
        default boolean runRequested() { return true; }
        /** Publish cache invalidation only; must not trigger a new observation. */
        default void statusChanged() {}
        default boolean restoreDisplay() throws Exception { return true; }
        /**
         * Re-read and validate physical display/session and action preconditions immediately
         * before changing the system. Return only after submission; observe() verifies results.
         * No game termination, blind input override, or arbitrary command execution.
         */
        void perform(Action action, Snapshot expected) throws Exception;
    }
    public enum Command { START, STOP, STATUS, OPEN_LIBRARY, RETURN_FOCUS, READ_TV_FOCUS }
    public enum Lifecycle { STOPPED, RUNNING, CLEANUP_REQUIRED }
    public record Status(State state, String reason, Snapshot observation, Action pending,
                         int attempts, long generation, Lifecycle lifecycle) {}
    private final Platform platform;
    private final ScheduledThreadPoolExecutor queue = new ScheduledThreadPoolExecutor(1);
    private final AtomicBoolean changeQueued = new AtomicBoolean();
    private static final class HdmiSession {
        ScheduledFuture<?> retry;
        String identity;
        int failedReads, display = -1, modeReads, libraryReads;
        boolean modeDone;
    }
    private final HdmiSession hdmi=new HdmiSession();
    private final long retryMillis;
    private volatile boolean closed;
    private boolean active;
    private volatile long generation;
    private volatile Status status = new Status(State.STOPPED, "not started", null, Action.NONE, 0, 0, Lifecycle.STOPPED);

    public CoreService(Platform platform) { this(platform, 1000); }
    CoreService(Platform platform, long retryMillis) {
        this.platform = Objects.requireNonNull(platform);
        if (retryMillis < 1) throw new IllegalArgumentException("retryMillis");
        this.retryMillis = retryMillis;
        queue.setRemoveOnCancelPolicy(true);
    }
    /** Queue cancellation is atomic with the beginning of execution.
     * Once running, do not claim cancellation; privileged operations may already have happened. */
    public static final class Ticket extends CompletableFuture<Status> {
        private final java.util.concurrent.atomic.AtomicInteger phase=new java.util.concurrent.atomic.AtomicInteger();
        private boolean begin(){return phase.compareAndSet(0,1);}
        public boolean cancelBeforeStart(){
            if(isDone()||!phase.compareAndSet(0,2))return false;
            return super.cancel(false);
        }
        @Override public boolean cancel(boolean mayInterruptIfRunning){return cancelBeforeStart();}
    }
    public Status cachedStatus(){return status;}
    public Ticket submit(Command command) { return submit(command, -1); }
    public Ticket submit(Command command, long expectedGeneration) {
        Objects.requireNonNull(command);
        Ticket result = new Ticket();
        try {
            queue.execute(() -> {
                if(!result.begin())return;
                try {
                    switch (command) {
                        case START -> {
                            if (!active) { active = true; reset(); reconcile(); }
                        }
                        case STOP -> {
                            stopDispatch();
                        }
                        case OPEN_LIBRARY, RETURN_FOCUS -> openLibrary(expectedGeneration,command==Command.RETURN_FOCUS);
                        case READ_TV_FOCUS -> {result.complete(inspectFocus(expectedGeneration));return;}
                        case STATUS -> {}
                    }
                    result.complete(status);
                } catch (RuntimeException e) { result.completeExceptionally(e); }
            });
        } catch (RejectedExecutionException e) { result.completeExceptionally(e); }
        return result;
    }
    /** User action only. Revalidate identity, never auto-repeat a singleTask launch. */
    private Status inspectFocus(long expectedGeneration) {
        Status previous=status; Snapshot fresh=null;
        if(active&&!closed&&generation==expectedGeneration&&hdmi.identity!=null){
            try{var read=platform.observe();
                if(read.available()&&hdmi.identity.equals(read.hdmi().sessionKey()))fresh=read;
            }catch(Exception ignored){/* An unconfirmed snapshot cannot authorize a write. */}
        }
        // Do not reconcile, dispatch, change mode, arm retries, or publish recursive notifications.
        Status observed=new Status(previous.state(),previous.reason(),fresh,previous.pending(),previous.attempts(),generation,previous.lifecycle());
        if(expectedGeneration==generation)status=observed;
        return observed;
    }
    private void openLibrary(long expectedGeneration,boolean focusOnly) {
        if (!active || closed || (status.state() != State.READY && status.state()!=State.GAMING && status.state()!=State.DEGRADED) || generation != expectedGeneration || hdmi.identity == null
                || hdmi.libraryReads != 0 || hdmi.retry != null || !platform.runRequested())
            throw new IllegalStateException("wait for current HDMI session");
        Snapshot s;
        try { s = platform.observe(); }
        catch (Exception e) { throw new IllegalStateException("HDMI check failed", e); }
        if (!s.available() || !hdmi.identity.equals(s.hdmi().sessionKey())
                || !TvHandoff.eligible(s.frontend()) || (focusOnly&&!TvHandoff.onTv(s.frontend())) || !platform.runRequested()) {
            set(State.DEGRADED, "TV unavailable or already occupied", s, Action.NONE, 0);
            return;
        }
        hdmi.libraryReads = 1;
        if(!focusOnly)hdmi.modeDone = true;
        set(State.CONFIGURING, "sending Peanuts to TV", s, Action.OPEN_LIBRARY, 1);
        try { platform.perform(focusOnly?Action.RETURN_FOCUS:Action.OPEN_LIBRARY, s); }
        catch (Exception e) {
            hdmi.libraryReads = 0;
            // A move/launch may have succeeded before the input proof failed. Never return the pre-action snapshot.
            Snapshot actual=null;
            try{var read=platform.observe();if(read.available()&&s.hdmi().sessionKey().equals(read.hdmi().sessionKey()))actual=read;}
            catch(Exception ignored){/* Unknown readback is not success. */}
            set(State.DEGRADED, "library launch blocked or not confirmed", actual, Action.NONE, 0);
            return;
        }
        scheduleRetry();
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
    /** Preserve removal even when the debounced add observes the same logical ID again. */
    public void onDisplayRemoved(int id) {
        if(closed||id<=0)return;
        try {queue.execute(()->{
            if(active&&id==hdmi.display){
                reset();
                set(State.IDLE,"HDMI removed",null,Action.NONE,0);
            }
        });}catch(RejectedExecutionException ignored){}
    }
    private void stopDispatch() {
        active=false;reset();
        boolean displayRestored=false;
        try {displayRestored=platform.restoreDisplay();}catch(Exception ignored){}
        if (displayRestored) set(State.STOPPED,"user stopped",null,Action.NONE,0);
        else set(State.DEGRADED,"display cleanup incomplete; reconnect TV or exit game and retry stop",null,Action.NONE,0);
    }
    /** Foreground events are hints only and run on the same serialized queue.
     * Do not wake expensive probes for unrelated phone tasks without HDMI. */
    public void onForegroundChanged(){
        if(closed||!foregroundQueued.compareAndSet(false,true))return;
        try{queue.schedule(()->{
            foregroundQueued.set(false);
            if(active&&hdmi.identity!=null)reconcile();
        },500,TimeUnit.MILLISECONDS);}catch(RejectedExecutionException e){foregroundQueued.set(false);}
    }
    private final AtomicBoolean foregroundQueued=new AtomicBoolean();
    private void reset() {
        cancelRetry();
        hdmi.identity = null;
        hdmi.display = -1;
        hdmi.failedReads = hdmi.modeReads = hdmi.libraryReads = 0;
        hdmi.modeDone = false;
        generation++;
    }
    private void cancelRetry() {
        if (hdmi.retry != null) { hdmi.retry.cancel(false); hdmi.retry = null; }
    }
    private void scheduleRetry() {
        if (hdmi.retry != null && !hdmi.retry.isDone()) return;
        hdmi.retry = queue.schedule(() -> {
            hdmi.retry = null;
            if (active) reconcile();
        }, retryMillis, TimeUnit.MILLISECONDS);
    }
    private void reconcile() {
        if (!active || closed) return;
        if(!platform.runRequested()){stopDispatch();return;}
        Snapshot s;
        try { s = Objects.requireNonNull(platform.observe()); }
        catch (Exception e) {
            retryObservation("observation failed",null);return;
        }
        if (!s.systemReady() || !s.unlocked() || !s.dependencyReady()) {
            cancelRetry();
            set(!s.systemReady() ? State.WAIT_SYSTEM : !s.unlocked() ? State.WAIT_UNLOCK : State.DEGRADED,
                "waiting for system, unlock or root", s, Action.NONE, 0);
            return;
        }
        if (!s.displayKnown()) { retryObservation("HDMI discovery uncertain",s); return; }
        String current = s.hdmi() == null ? null : s.hdmi().sessionKey();
        if (!Objects.equals(current, hdmi.identity)) {
            reset();
            hdmi.identity = current;
            hdmi.display = s.hdmi() == null ? -1 : s.hdmi().id();
        }
        if (s.hdmi() == null) {
            hdmi.failedReads = 0;
            set(State.IDLE, "no physical HDMI",s,Action.NONE,0);
            return;
        }
        if (s.frontend() == Frontend.UNKNOWN) {
            retryObservation("HDMI task observation uncertain", s);
            return;
        }
        hdmi.failedReads = 0;
        if (s.frontend() != Frontend.EMPTY) {
            cancelRetry();
            hdmi.libraryReads = 0;
            hdmi.modeDone |= hdmi.modeReads > 0;
            switch (s.frontend()) {
                case GAME -> set(State.GAMING,"game protected",s,Action.NONE,0);
                case LIBRARY -> set(State.READY,"Peanuts library on TV; fullscreen not verified",s,Action.NONE,0);
                default -> set(State.DEGRADED,"other TV application protected",s,Action.NONE,0);
            }
            return;
        }
        if (hdmi.retry != null) return;
        if (hdmi.libraryReads > 0) {
            if (++hdmi.libraryReads <= 3) { scheduleRetry(); return; }
            hdmi.libraryReads = 0;
            set(State.DEGRADED,"library not observed on TV",s,Action.NONE,0);
            return;
        }
        // Read physical output first. No vendor preparation or logical override at native 1080p.
        if (!hdmi.modeDone && physicalModeEligible(s)) {
            if (hdmi.modeReads == 0) {
                hdmi.modeReads = 1;
                set(State.CONFIGURING,"requesting physical 1080p60",s,Action.PREFER_HDMI_MODE,1);
                // An automatic request must be scoped to this display: a global hotplug
                // selector cannot distinguish a replug from swapping to a different monitor.
                if (platform.runRequested()) {
                    try { platform.perform(Action.PREFER_HDMI_MODE, s); }
                    catch (Exception ignored) { /* Only the physical readback determines the result. */ }
                }
                scheduleRetry();
                return;
            }
            if (++hdmi.modeReads <= 3) { scheduleRetry(); return; }
        }
        // Not qualifying yet is not an attempt. A later physical 4K mode in the
        // same idle HDMI connection may qualify, but a previous attempt is never repeated.
        hdmi.modeDone |= hdmi.modeReads > 0;
        String reason = s.hdmi().physical1080p60() ? "physical 1080p60"
            : !s.hdmi().physicalUhd4k() ? "retaining non-4K TV mode"
            : hdmi.modeReads == 0 ? "4K TV has no eligible 1080p60 request"
            : "retaining actual TV mode";
        set(State.READY,reason,s,Action.NONE,0);
    }
    private void retryObservation(String reason,Snapshot s){
        if(hdmi.failedReads>=3){cancelRetry();hdmi.libraryReads=0;set(State.DEGRADED,reason,s,Action.NONE,hdmi.failedReads);return;}
        if(hdmi.retry==null||hdmi.retry.isDone()){hdmi.failedReads++;scheduleRetry();}
        set(State.RECOVERING,reason,s,Action.NONE,hdmi.failedReads);
    }
    private void set(State state, String reason, Snapshot s, Action action, int count) {
        status = new Status(state, reason, s, action, count, generation,active?Lifecycle.RUNNING:state==State.STOPPED?Lifecycle.STOPPED:Lifecycle.CLEANUP_REQUIRED);
        try{platform.statusChanged();}catch(RuntimeException ignored){}
    }
    @Override public void close() {
        closed = true;
        queue.shutdownNow();
    }
}
