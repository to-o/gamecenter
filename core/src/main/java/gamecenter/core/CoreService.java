package gamecenter.core;

import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static gamecenter.core.CorePolicy.*;

/** One serialized coordinator. A privileged host must enforce process-level uniqueness and caller authorization. */
public final class CoreService implements AutoCloseable {
    public interface Platform {
        default boolean allowGameLaunch(Snapshot fresh) throws Exception {return false;}
        Snapshot observe() throws Exception;
        default boolean cleanupPending() {return false;}
        default void setCleanupPending(boolean pending) throws Exception {}
        default Snapshot observeForeground(Snapshot last) throws Exception {return observe();}
        default boolean runRequested() { return true; }
        /** Publish cache invalidation only; must not trigger a new observation. */
        default void statusChanged() {}
        default boolean restoreDisplay() throws Exception { return true; }
        /**
         * Re-read and validate physical display/session and action preconditions immediately
         * before changing the system. Return only after submission; observe() verifies results.
         * No game termination, blind input override, or arbitrary command execution.
         */
        default ModeReceipt requestPhysicalMode(Snapshot expected) throws Exception {
            perform(Action.PREFER_HDMI_MODE,expected);
            return ModeReceipt.SUBMITTED;
        }
        // -1: wrong/unproven connected sink, 0: disconnected, 1: approved sink.
        default int replugSink(Snapshot observed) throws Exception { return -1; }
        default boolean finishManualReplug() throws Exception { return true; }
        default ModeReceipt requestManualPhysicalMode(Snapshot expected) throws Exception { return requestPhysicalMode(expected); }
        default boolean prepareManualReplug(Snapshot expected) throws Exception { return false; }
        void perform(Action action, Snapshot expected) throws Exception;
    }
    /** Thrown only by explicit pre-write guards, never inferred from an arbitrary platform exception. */
    public static final class ModeBlocked extends Exception {
        private static final long serialVersionUID=1L;
        public ModeBlocked(){super("physical mode precondition failed");}
    }
    public static final class ReplugCleanupUnverified extends Exception{
        private static final long serialVersionUID=1L;
        public ReplugCleanupUnverified(Exception cause){super("HDMI replug cleanup not verified",cause);}
    }
    public enum ModeReceipt { SUBMITTED, ALREADY_PREFERRED, TARGET_CHANGED }
    public enum ModeStatus { UNKNOWN, PHYSICAL_1080P60, NON_4K, NO_TARGET, PROTECTED, REQUESTING, REQUESTED,
        ALREADY_PREFERRED, VERIFIED, NOT_APPLIED, PREFERENCE_NOT_APPLIED, TARGET_CHANGED, REQUEST_BLOCKED, REQUEST_FAILED, REPLUG_ARMED, REPLUG_BLOCKED, REPLUG_EXPIRED, REPLUG_CLEANUP_FAILED }
    public enum Command { PREPARE_GAME, START, STOP, STATUS, OPEN_LIBRARY, RETURN_FOCUS, READ_TV_FOCUS, MANUAL_1080, CONFIRM_REPLUG }
    public enum Lifecycle { STOPPED, RUNNING, CLEANUP_REQUIRED }
    public record Status(State state, String reason, Snapshot observation, Action pending,
                         int attempts, long generation, Lifecycle lifecycle, ModeStatus mode) {}
    private final Platform platform;
    private final ScheduledThreadPoolExecutor queue = new ScheduledThreadPoolExecutor(1);
    private final AtomicBoolean changeQueued = new AtomicBoolean();
    private static final class HdmiSession {
        ScheduledFuture<?> retry;
        String identity;
        int failedReads, display = -1, modeReadsLeft, libraryReads;
        // Null means never dispatched. Latch before calling the platform: even an exception may follow a write.
        ModeStatus receipt;
        boolean manualQhd,autoBlocked,sawUnsafe,retried;
    }
    private final HdmiSession hdmi=new HdmiSession();
    private ScheduledFuture<?> replugDeadline;
    private boolean replugCleanupFailed;
    private final long retryMillis,replugMillis;
    private volatile boolean closed;
    private boolean active;
    private volatile long generation;
    private volatile Status status = new Status(State.STOPPED, "not started", null, Action.NONE, 0, 0, Lifecycle.STOPPED,ModeStatus.UNKNOWN);

    public CoreService(Platform platform) { this(platform, 1000); }
    CoreService(Platform platform, long retryMillis) {
        this(platform,retryMillis,60_000);
    }
    CoreService(Platform platform,long retryMillis,long replugMillis) {
        this.platform = Objects.requireNonNull(platform);
        if(replugMillis<1)throw new IllegalArgumentException("replugMillis");
        this.replugMillis=replugMillis;
        if (retryMillis < 1) throw new IllegalArgumentException("retryMillis");
        this.retryMillis = retryMillis;
        queue.setRemoveOnCancelPolicy(true);
        if(platform.cleanupPending())set(State.DEGRADED,"previous stop needs cleanup",null,Action.NONE,0);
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
                        case PREPARE_GAME -> {
                            result.complete(prepareGame(expectedGeneration));
                            return;
                        }
                        case START -> {
                            if(status.lifecycle()==Lifecycle.CLEANUP_REQUIRED || platform.cleanupPending()){
                                active=false;set(State.DEGRADED,"retry stop to finish prior cleanup",null,Action.NONE,0);
                            }else if (!active) { active = true; reset(); reconcile(); }
                        }
                        case STOP -> {
                            stopDispatch();
                        }
                        case OPEN_LIBRARY, RETURN_FOCUS -> openLibrary(expectedGeneration,command==Command.RETURN_FOCUS);
                        case READ_TV_FOCUS -> {result.complete(inspectFocus(expectedGeneration));return;}
                        case MANUAL_1080, CONFIRM_REPLUG -> manualMode(expectedGeneration,command==Command.CONFIRM_REPLUG);
                        case STATUS -> {}
                    }
                    result.complete(status);
                } catch (RuntimeException e) { result.completeExceptionally(e); }
            });
        } catch (RejectedExecutionException e) { result.completeExceptionally(e); }
        return result;
    }
    /** User action only. Revalidate identity, never auto-repeat a singleTask launch. */
    // One-shot read-only preflight. Never authorizes a component or a root activity launch.
    private Status prepareGame(long expected) {
        if(!active || closed || !platform.runRequested() || generation!=expected || hdmi.identity==null
                || status.state()!=State.READY || hdmi.libraryReads!=0 || replugDeadline!=null || replugCleanupFailed)
            throw new IllegalStateException("stale game selection");
        try {
            Snapshot fresh=platform.observe();
            if(fresh.available() && hdmi.identity.equals(fresh.hdmi().sessionKey())
                    && (fresh.frontend()==Frontend.EMPTY || fresh.frontend()==Frontend.LIBRARY)
                    && platform.allowGameLaunch(fresh) && platform.runRequested())
                return new Status(State.READY,"checked game display",fresh,Action.NONE,0,generation,Lifecycle.RUNNING,reportMode(fresh));
        } catch(Exception e){throw new IllegalStateException("cannot verify display",e);}
        throw new IllegalStateException("display occupied or changed");
    }
    private Status inspectFocus(long expectedGeneration) {
        Status previous=status; Snapshot fresh=null;
        if(active&&!closed&&generation==expectedGeneration&&hdmi.identity!=null){
            try{var read=platform.observeForeground(previous.observation());
                if(read!=null&&read.available()&&hdmi.identity.equals(read.hdmi().sessionKey()))fresh=read;
            }catch(Exception ignored){/* An unconfirmed snapshot cannot authorize a write. */}
        }
        // Do not reconcile, dispatch, change mode, arm retries, or publish recursive notifications.
        Status observed=new Status(previous.state(),previous.reason(),fresh,previous.pending(),previous.attempts(),generation,previous.lifecycle(),reportMode(fresh));
        if(expectedGeneration==generation)status=observed;
        return observed;
    }
    /** A user gesture may retry the once-per-session automatic request. Never rearm on a callback. */
    private void manualMode(long expectedGeneration,boolean confirmedReplug) {
        if (!active||closed||replugCleanupFailed||replugDeadline!=null||!platform.runRequested()||generation!=expectedGeneration||hdmi.identity==null
                ||hdmi.modeReadsLeft!=0||hdmi.libraryReads!=0)
            throw new IllegalStateException("stale HDMI selection or operation pending");
        Snapshot s;
        try{s=platform.observe();}catch(Exception e){throw new IllegalStateException("HDMI unavailable",e);}
        if(!s.available()||!hdmi.identity.equals(s.hdmi().sessionKey())
                || !(confirmedReplug?vendorReplugEligible(s):manualModeEligible(s)))
            throw new IllegalStateException("HDMI or foreground changed");
        if(confirmedReplug){
            ModeStatus before=reportMode(s);
            if(before!=ModeStatus.NOT_APPLIED && before!=ModeStatus.PREFERENCE_NOT_APPLIED && before!=ModeStatus.REPLUG_EXPIRED && before!=ModeStatus.REPLUG_BLOCKED)
                throw new IllegalStateException("ordinary request not yet verified");
            try{
                if(!platform.prepareManualReplug(s))throw new ModeBlocked();
                hdmi.receipt=ModeStatus.REPLUG_ARMED;
                replugDeadline=queue.schedule(()->{
                    boolean original=hdmi.identity!=null&&hdmi.identity.equals(s.hdmi().sessionKey());
                    finishReplug(original?ModeStatus.REPLUG_EXPIRED:null);
                    if(active&&!closed)reconcile();
                },replugMillis,TimeUnit.MILLISECONDS);
            }catch(ReplugCleanupUnverified disputed){
                replugCleanupFailed=true;
                set(State.DEGRADED,"temporary selector release unconfirmed",s,Action.NONE,0);
                return;
            }catch(Exception e){
                hdmi.receipt=ModeStatus.REPLUG_BLOCKED;
                set(State.DEGRADED,"compatibility mode unavailable",s,Action.NONE,0);
                return;
            }
            set(State.READY,"same-TV replug window",s,Action.NONE,0);
        }else{
            hdmi.receipt=null;
            hdmi.manualQhd=isQhd(s.hdmi().physicalWidth(),s.hdmi().physicalHeight());
            requestMode(s,true);
            if(hdmi.modeReadsLeft>0)scheduleRetry();
            set(State.CONFIGURING,"checking actual TV mode",s,Action.PREFER_HDMI_MODE,1);
        }
    }
    private void openLibrary(long expectedGeneration,boolean focusOnly) {
        if (!active || closed || (status.state() != State.READY && status.state()!=State.GAMING && status.state()!=State.DEGRADED && status.pending()!=Action.PREFER_HDMI_MODE) || generation != expectedGeneration || hdmi.identity == null
                || hdmi.libraryReads != 0 || (hdmi.retry != null && hdmi.modeReadsLeft==0) || !platform.runRequested())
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
    // Service deadline is for UI and early release; the independent bounded lease is authoritative.
    private void finishReplug(ModeStatus terminal){
        if(replugDeadline==null)return;
        replugDeadline.cancel(false);
        replugDeadline=null;
        try{
            if(!platform.finishManualReplug())throw new IllegalStateException("release not verified");
            if(terminal!=null)hdmi.receipt=terminal;
            else if(hdmi.receipt==ModeStatus.REPLUG_ARMED)hdmi.receipt=ModeStatus.ALREADY_PREFERRED;
        }catch(Exception e){replugCleanupFailed=true;}
    }
    private void stopDispatch() {
        active=false;
        boolean marked=false;
        try{platform.setCleanupPending(true);marked=true;}catch(Exception ignored){}
        finishReplug(null);reset();
        boolean displayRestored=false;
        try {
            if(marked && platform.restoreDisplay()){
                platform.setCleanupPending(false);
                displayRestored=true;
            }
        }catch(Exception ignored){}
        if(displayRestored)replugCleanupFailed=false;
        if (displayRestored) set(State.STOPPED,"user stopped",null,Action.NONE,0);
        else set(State.DEGRADED,"display cleanup incomplete; reconnect TV or exit game and retry stop",null,Action.NONE,0);
    }
    /** Foreground events are hints only and run on the same serialized queue.
     * Do not wake expensive probes for unrelated phone tasks without HDMI. */
    public void onForegroundChanged(){
        if(closed||!foregroundQueued.compareAndSet(false,true))return;
        try{queue.schedule(()->{
            foregroundQueued.set(false);
            if(!active||hdmi.identity==null)return;
            Snapshot last=status.observation();
            if(last==null||hdmi.retry!=null||hdmi.libraryReads!=0||hdmi.modeReadsLeft!=0||replugDeadline!=null){reconcile();return;}
            try{
                Snapshot now=platform.observeForeground(last);
                if(!platform.runRequested()||now==null||!now.available()||!now.hdmi().equals(last.hdmi())
                   ||!hdmi.identity.equals(now.hdmi().sessionKey())||now.frontend()==Frontend.UNKNOWN
                   || (physicalModeEligible(now) && (hdmi.receipt==null || (hdmi.autoBlocked&&!hdmi.retried&&hdmi.sawUnsafe)))){
                    reconcile();return;
                }
                if(hdmi.autoBlocked&&(now.frontend()==Frontend.GAME||now.frontend()==Frontend.OTHER))hdmi.sawUnsafe=true;
                State state=switch(now.frontend()){case GAME->State.GAMING;case LIBRARY,EMPTY->State.READY;default->State.DEGRADED;};
                set(state,"refreshed TV foreground",now,Action.NONE,0);
            }catch(Exception ignored){reconcile();}
        },500,TimeUnit.MILLISECONDS);}catch(RejectedExecutionException e){foregroundQueued.set(false);}
    }
    private final AtomicBoolean foregroundQueued=new AtomicBoolean();
    private void reset() {
        cancelRetry();
        hdmi.identity = null;
        hdmi.display = -1;
        hdmi.failedReads = hdmi.modeReadsLeft = hdmi.libraryReads = 0;
        hdmi.receipt=null;hdmi.manualQhd=false;
        hdmi.autoBlocked=hdmi.sawUnsafe=hdmi.retried=false;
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
        if(replugDeadline!=null){
            try{
                int sink=platform.replugSink(s);
                if(sink<0 || (sink>0 && (s.hdmi().physical1080p60() || !vendorReplugEligible(s))))
                    finishReplug(sink>0 && s.hdmi().physical1080p60()?ModeStatus.ALREADY_PREFERRED:null);
            }catch(Exception e){finishReplug(null);}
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
        // Mode verification and foreground/handoff are independent. A fresh observation can prove
        // physical success on any foreground, but cannot authorize a write unless its task proof passed.
        boolean tick=hdmi.retry==null;
        reconcileMode(s,tick);
        if (s.frontend() == Frontend.UNKNOWN) {
            retryObservation("HDMI task observation uncertain", s);
            return;
        }
        hdmi.failedReads = 0;
        if (s.frontend() != Frontend.EMPTY) {
            if(hdmi.modeReadsLeft>0)scheduleRetry();else cancelRetry();
            hdmi.libraryReads = 0;
            switch (s.frontend()) {
                case GAME -> set(State.GAMING,"game protected",s,Action.NONE,0);
                case LIBRARY -> set(State.READY,"Peanuts library on TV; fullscreen not verified",s,Action.NONE,0);
                default -> set(State.DEGRADED,"other TV application protected",s,Action.NONE,0);
            }
            return;
        }
        if (hdmi.libraryReads > 0) {
            if(!tick)return;
            if (++hdmi.libraryReads <= 3) { scheduleRetry(); return; }
            hdmi.libraryReads = 0;
            if(hdmi.modeReadsLeft>0)scheduleRetry();
            set(State.DEGRADED,"library not observed on TV",s,Action.NONE,0);
            return;
        }
        if (hdmi.modeReadsLeft>0) {
            scheduleRetry();
            set(State.CONFIGURING,"checking actual TV mode",s,Action.PREFER_HDMI_MODE,1);
            return;
        }
        cancelRetry();
        set(State.READY, "physical TV observed",s,Action.NONE,0);
    }

    private void reconcileMode(Snapshot s,boolean tick) {
        // TARGET_CHANGED is issued only before any write. Rearm only after an independently observed
        // non-4K physical mode, never on a callback or on a possibly submitted request.
        if(hdmi.manualQhd && s.hdmi().physicalUhd4k()){
            hdmi.manualQhd=false;hdmi.receipt=null;hdmi.modeReadsLeft=0;
        }
        if(hdmi.receipt==ModeStatus.TARGET_CHANGED && !s.hdmi().physicalUhd4k()){
            hdmi.receipt=null;hdmi.modeReadsLeft=0;
        }
        if(s.hdmi().physical1080p60()){
            hdmi.modeReadsLeft=0;
            return;
        }
        if(hdmi.receipt==ModeStatus.REQUEST_BLOCKED && hdmi.autoBlocked && !hdmi.retried){
            if(!physicalModeEligible(s)){
                // Only an affirmative observation of a protected game/foreign foreground is an edge.
                if(s.frontend()==Frontend.GAME || s.frontend()==Frontend.OTHER)hdmi.sawUnsafe=true;
            }else if(hdmi.sawUnsafe){
                hdmi.retried=true;hdmi.receipt=null;hdmi.modeReadsLeft=0;
            }
        }
        if(hdmi.receipt!=null){
            // Callback storms can show success immediately but do not consume the timed read budget.
            if(tick && hdmi.modeReadsLeft>0)hdmi.modeReadsLeft--;
            return;
        }
        if(replugCleanupFailed||replugDeadline!=null || !physicalModeEligible(s) || !platform.runRequested())return;
        requestMode(s,false);
    }
    private void requestMode(Snapshot s,boolean manual){
        hdmi.autoBlocked=false;hdmi.sawUnsafe=false;
        hdmi.receipt=ModeStatus.REQUESTING;
        set(State.CONFIGURING,"checking 1080p60 preference",s,Action.PREFER_HDMI_MODE,1);
        try {
            hdmi.receipt=switch(manual?platform.requestManualPhysicalMode(s):platform.requestPhysicalMode(s)){
                case SUBMITTED -> ModeStatus.REQUESTED;
                case ALREADY_PREFERRED -> ModeStatus.ALREADY_PREFERRED;
                case TARGET_CHANGED -> ModeStatus.TARGET_CHANGED;
            };
        } catch(ModeBlocked blocked){hdmi.receipt=ModeStatus.REQUEST_BLOCKED;hdmi.autoBlocked=!manual;}
          catch(Exception failure){hdmi.receipt=ModeStatus.REQUEST_FAILED;}
        // A preference receipt (even successful) is never proof of actual output. Exceptions may follow a write.
        hdmi.modeReadsLeft=3;
    }
    private void retryObservation(String reason,Snapshot s){
        if(hdmi.failedReads>=3){cancelRetry();hdmi.libraryReads=0;set(State.DEGRADED,reason,s,Action.NONE,hdmi.failedReads);return;}
        if(hdmi.retry==null||hdmi.retry.isDone()){hdmi.failedReads++;scheduleRetry();}
        set(State.RECOVERING,reason,s,Action.NONE,hdmi.failedReads);
    }
    /** Project the retained receipt onto the actual same-session snapshot; never dispatch or change timers. */
    private ModeStatus reportMode(Snapshot s) {
        if(replugCleanupFailed)return ModeStatus.REPLUG_CLEANUP_FAILED;
        if(s==null || !s.available() || hdmi.identity==null || !hdmi.identity.equals(s.hdmi().sessionKey()))return ModeStatus.UNKNOWN;
        if(replugDeadline!=null&&!s.hdmi().physical1080p60())return ModeStatus.REPLUG_ARMED;
        if(s.hdmi().physical1080p60())return hdmi.receipt==ModeStatus.REQUESTED || hdmi.receipt==ModeStatus.ALREADY_PREFERRED
            ?ModeStatus.VERIFIED:ModeStatus.PHYSICAL_1080P60;
        if(!s.hdmi().physicalUhd4k() && !(hdmi.manualQhd && isQhd(s.hdmi().physicalWidth(),s.hdmi().physicalHeight())))return ModeStatus.NON_4K;
        if(hdmi.receipt!=null){
            if(hdmi.modeReadsLeft>0)return hdmi.receipt;
            return switch(hdmi.receipt){
                case REQUESTED -> ModeStatus.NOT_APPLIED;
                case ALREADY_PREFERRED -> ModeStatus.PREFERENCE_NOT_APPLIED;
                default -> hdmi.receipt;
            };
        }
        if(!near60(s.hdmi().preferred1080Hz()))return ModeStatus.NO_TARGET;
        if(!physicalModeEligible(s))return ModeStatus.PROTECTED;
        return ModeStatus.UNKNOWN; // eligible fresh snapshot received outside reconcile; no request yet
    }
    private void set(State state, String reason, Snapshot s, Action action, int count) {
        status = new Status(state, reason, s, action, count, generation,active?Lifecycle.RUNNING:state==State.STOPPED?Lifecycle.STOPPED:Lifecycle.CLEANUP_REQUIRED,
            reportMode(s));
        try{platform.statusChanged();}catch(RuntimeException ignored){}
    }
    @Override public void close() {
        closed = true;
        queue.shutdownNow();
    }
}
