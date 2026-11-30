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
        default boolean runRequested() { return true; }
        /** Publish cache invalidation only; must not trigger a new observation. */
        default void statusChanged() {}
        default boolean prepareDisplay(Snapshot expected) throws Exception { return false; }
        default boolean restoreDisplay() throws Exception { return true; }
        default void remote(RemoteKey key,Snapshot expected) throws Exception {throw new UnsupportedOperationException("remote unavailable");}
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
    public enum RemoteKey {
        UP(19),DOWN(20),LEFT(21),RIGHT(22),OK(23),BACK(4),FOCUS(0),HOME(0);
        public final int code;
        RemoteKey(int code){this.code=code;}
        public boolean permits(Frontend f){
            return this==HOME?(f==Frontend.DECK||f==Frontend.GAME||f==Frontend.EMPTY||f==Frontend.STAGE):f==Frontend.DECK;
        }
    }
    public enum Command { START, STOP, RESTART, REPAIR, STATUS, RECOVER_INPUT, REPAIR_ENV }
    public enum Lifecycle { STOPPED, RUNNING, CLEANUP_REQUIRED }
    public record Status(State state, String reason, Snapshot observation, Action pending,
                         int attempts, long generation, Lifecycle lifecycle) {}
    private final Platform platform;
    private final ScheduledThreadPoolExecutor queue = new ScheduledThreadPoolExecutor(1);
    private final ArrayDeque<String> eventLog=new ArrayDeque<>();
    public synchronized String recentLog() {return String.join("\n",eventLog);}
    private synchronized void log(String line) {
        if(eventLog.size()>=80)eventLog.removeFirst();
        eventLog.addLast(Instant.now()+" "+line);
    }
    private final AtomicBoolean changeQueued = new AtomicBoolean();
    private static final class HdmiSession {
        final EnumMap<Action,Integer> attempts=new EnumMap<>(Action.class);
        ScheduledFuture<?> retry;
        boolean automaticLauncher,manualFocus,manualManagement;
        String identity;
        int uncertainReads,failedReads,display=-1,modeReads;
        boolean modeDone;
    }
    private final HdmiSession hdmi=new HdmiSession();
    private final long retryMillis;
    private volatile boolean closed;
    private boolean active;
    private boolean displayPrepared,vendorModeArmed;
    private String preparedKey;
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
    public Ticket submit(Command command) {
        Objects.requireNonNull(command);
        Ticket result = new Ticket();
        try {
            queue.execute(() -> {
                if(!result.begin())return;
                try {
                    if(command!=Command.STATUS)log("command "+command);
                    switch (command) {
                        case START -> {
                            if (!active) { active = true; displayPrepared=false; vendorModeArmed=false; reset(); reconcile(); }
                        }
                        case STOP -> {
                            stopDispatch();
                        }
                        case RESTART -> {
                            // Logical restart only. Process restart is a separate manual control operation.
                            active = true; displayPrepared=false; vendorModeArmed=false; reset(); reconcile();
                        }
                        case REPAIR -> {
                            if (active) {
                                cancelRetry(); hdmi.attempts.clear(); hdmi.uncertainReads=0;hdmi.failedReads=0;
                                hdmi.automaticLauncher = true; hdmi.manualFocus = true; hdmi.manualManagement = true; hdmi.modeDone=false;hdmi.modeReads=0;
                                reconcile();
                            }
                        }
                        case REPAIR_ENV -> {
                            if(active){
                                cancelRetry();hdmi.attempts.clear();hdmi.uncertainReads=0;hdmi.failedReads=0;
                                hdmi.automaticLauncher=true;hdmi.manualFocus=false;hdmi.manualManagement=false;hdmi.modeDone=false;hdmi.modeReads=0;
                                reconcile();
                            }
                        }
                        case RECOVER_INPUT -> {
                            active=false; reset();
                            Cleanup recovered=Cleanup.BLOCKED;
                            try {recovered=platform.recoverInput();}
                            catch(Exception ignored){}
                            try {platform.observe();}catch(Exception ignored){}
                            set(State.DEGRADED,recovered==Cleanup.CHANGED
                                ? "one stale intent reconciled; check remaining records before stop"
                                : recovered==Cleanup.NONE ? "no unresolved route; explicit stop to finish"
                                : "manual route recovery not verified",null,Action.NONE,0);
                        }
                        case STATUS -> {}
                    }
                    result.complete(status);
                } catch (RuntimeException e) { result.completeExceptionally(e); }
            });
        } catch (RejectedExecutionException e) { result.completeExceptionally(e); }
        return result;
    }
    /** Explicit single-shot input, on the same queue as lifecycle and routing. */
    public Ticket remote(RemoteKey key,long expectedGeneration){
        Objects.requireNonNull(key);
        var result=new Ticket();
        try{queue.execute(()->{
            if(!result.begin())return;
            try{
                if(!active||closed||!platform.runRequested()||generation!=expectedGeneration||hdmi.identity==null)
                    throw new IllegalStateException("remote session expired");
                Snapshot now=platform.observe();
                if(!now.systemReady()||!now.unlocked()||!now.dependencyReady()||!now.displayKnown()||now.hdmi()==null
                    ||!hdmi.identity.equals(now.hdmi().sessionKey())||!key.permits(now.frontend()))
                    throw new IllegalStateException("remote target not verified");
                if(!platform.runRequested())throw new IllegalStateException("remote stopped");
                platform.remote(key,now);
                log("remote "+key+" submitted");
                if(key==RemoteKey.HOME&&now.frontend()!=Frontend.DECK){
                    hdmi.automaticLauncher=true;hdmi.attempts.remove(Action.RESTORE_LAUNCHER);
                    scheduleRetry();
                }
                // Schedule a single fresh business observation; never repeat the remote key.
                onObservationChanged();
                result.complete(status);
            }catch(Exception ex){result.completeExceptionally(ex);}
        });}catch(RejectedExecutionException ex){result.completeExceptionally(ex);}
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
    /** Preserve removal even when the debounced add observes the same logical ID again. */
    public void onDisplayRemoved(int id) {
        if(closed||id<=0)return;
        try {queue.execute(()->{
            if(active&&id==hdmi.display){
                reset();displayPrepared=false;vendorModeArmed=false;
                log("HDMI session removed");
            }
        });}catch(RejectedExecutionException ignored){}
    }
    private void stopDispatch() {
        active=false;reset();
        displayPrepared=false;vendorModeArmed=false;
        boolean displayRestored=false;
        try {displayRestored=platform.restoreDisplay();}catch(Exception ignored){}
        Cleanup result=cleanup(false);
        if(result==Cleanup.NONE&&displayRestored)set(State.STOPPED,"user stopped",null,Action.NONE,0);
        else set(State.DEGRADED,displayRestored?"stopped dispatch; input cleanup incomplete":"stopped dispatch; display resource cleanup incomplete; reconnect display or exit game and retry stop",null,Action.NONE,0);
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
    private final AtomicBoolean homeQueued=new AtomicBoolean();
    /** Only the known external game session may be returned to Jarn; no game termination. */
    public void onExternalHome(int displayId) {
        if(closed||displayId<=1||!homeQueued.compareAndSet(false,true))return;
        long eventGeneration=generation;
        try {
            queue.schedule(()->{
                homeQueued.set(false);
                if(!active||closed||eventGeneration!=generation||!platform.runRequested())return;
                try {
                    Snapshot s=platform.observe();
                    if(!s.systemReady()||!s.unlocked()||!s.dependencyReady()||!s.displayKnown()
                        ||s.hdmi()==null||s.hdmi().id()!=displayId||s.frontend()!=Frontend.GAME||s.input()!=Input.VERIFIED)return;
                    platform.returnHome(displayId,s);
                    hdmi.automaticLauncher=true;
                    hdmi.attempts.remove(Action.RESTORE_LAUNCHER);
                    scheduleRetry();
                }catch(Exception e){set(State.DEGRADED,"Home compensation not verified",null,Action.NONE,0);}
            },350,TimeUnit.MILLISECONDS);
        } catch(RejectedExecutionException e){homeQueued.set(false);}
    }
    private void reset() {
        cancelRetry(); hdmi.attempts.clear(); hdmi.identity = null; hdmi.display=-1; hdmi.uncertainReads=0;hdmi.failedReads=0;
        hdmi.automaticLauncher = false; hdmi.manualFocus = false; hdmi.manualManagement = false; hdmi.modeDone=false;hdmi.modeReads=0;generation++;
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
        if(!s.displayKnown()&&s.systemReady()&&s.unlocked()&&s.dependencyReady()){
            retryObservation("HDMI discovery uncertain",s);return;
        }
        if(s.displayKnown())hdmi.failedReads=0;
        // A disconnected display cannot establish EDID identity. Try once per observed session,
        // and always revalidate on attach even if an existing property matched while disconnected.
        String prepareKey=s.displayKnown()?(s.hdmi()==null?"":s.hdmi().sessionKey()):null;
        if(prepareKey!=null&&(!displayPrepared||!Objects.equals(preparedKey,prepareKey))){
            if(s.systemReady()&&s.unlocked()&&s.dependencyReady()
                &&(s.hdmi()==null||s.frontend()==Frontend.EMPTY||s.frontend()==Frontend.STAGE||s.frontend()==Frontend.DECK)){
                displayPrepared=true;preparedKey=prepareKey;vendorModeArmed=false;
                try{
                    vendorModeArmed=platform.prepareDisplay(s);
                    if(vendorModeArmed)log("vendor HDMI hotplug mode armed; actual output verified separately");
                }catch(Exception e){log("vendor HDMI mode unavailable; retaining standard fallback");}
            }else if(!Objects.equals(preparedKey,prepareKey)){
                displayPrepared=false;vendorModeArmed=false;
            }
        }
        boolean inputBlocked=false;
        if (s.displayKnown() && s.systemReady() && s.unlocked() && s.dependencyReady()) {
            Cleanup cleanup = cleanup(true);
            if (cleanup == Cleanup.BLOCKED) {
                inputBlocked=true;
            }
            if (cleanup == Cleanup.CHANGED) {
                set(State.CONFIGURING, "released stale input; awaiting readback", s, Action.NONE, 0);
                scheduleRetry(); return;
            }
        }
        if (s.displayKnown()) {
            String current = s.hdmi() == null ? null : s.hdmi().sessionKey();
            if (!Objects.equals(hdmi.identity, current)) {
                cancelRetry(); hdmi.attempts.clear();
                hdmi.identity = current; hdmi.display=s.hdmi()==null?-1:s.hdmi().id(); generation++; hdmi.uncertainReads=0;
                hdmi.automaticLauncher = current != null; hdmi.manualFocus = false; hdmi.manualManagement = false; hdmi.modeDone=false;hdmi.modeReads=0;
            }
        }
        // Hotplug may arrive before the activity section settles. Never act on UNKNOWN.
        if(s.systemReady()&&s.unlocked()&&s.dependencyReady()&&s.displayKnown()&&s.hdmi()!=null
            &&hdmi.automaticLauncher&&s.frontend()==Frontend.UNKNOWN&&hdmi.uncertainReads<3){
            if(hdmi.retry==null||hdmi.retry.isDone()){hdmi.uncertainReads++;scheduleRetry();}
            set(State.RECOVERING,"waiting for HDMI task observation",s,Action.NONE,hdmi.uncertainReads);
            return;
        }
        if(s.frontend()!=Frontend.UNKNOWN)hdmi.uncertainReads=0;
        if (s.frontend() == Frontend.DECK || s.frontend() == Frontend.GAME ||
            s.frontend() == Frontend.OTHER ||
            (s.frontend()==Frontend.MANAGEMENT_ONLY && !hdmi.manualManagement)) hdmi.automaticLauncher = false;
        if (s.frontend()!=Frontend.MANAGEMENT_ONLY) hdmi.manualManagement=false;
        if (s.focusKnown() && s.externalFocus()) hdmi.manualFocus = false;
        // Clear an action's retry budget only after affirmative observation of success.
        if (s.hdmi() != null && s.hdmi().displayReady()) hdmi.attempts.remove(Action.APPLY_DISPLAY);
        if (s.frontend() == Frontend.DECK) hdmi.attempts.remove(Action.RESTORE_LAUNCHER);
        if (s.input() == Input.VERIFIED || s.input() == Input.NONE) hdmi.attempts.remove(Action.BIND_INPUT);
        if (s.focusKnown() && s.externalFocus()) hdmi.attempts.remove(Action.RESTORE_FOCUS);
        // One preference submission per session, with bounded readback before launcher.
        // Never change the mode over a game/unknown application. A failed preference
        // must not consume the launcher's separate retry budget or prevent its fallback.
        if(!hdmi.modeDone&&s.systemReady()&&s.unlocked()&&s.dependencyReady()&&s.displayKnown()&&s.hdmi()!=null
            &&s.frontend()!=Frontend.UNKNOWN){
            if(s.hdmi().physical1080p60()){
                hdmi.modeDone=true;log("physical HDMI 1080p60 confirmed");
            }else if(vendorModeArmed){
                hdmi.modeDone=true;log("vendor HDMI armed but physical mode differs; replug required; logical fallback");
            }else if(!physicalModeEligible(s)){
                hdmi.modeDone=true;log("physical HDMI preference unavailable or foreground protected");
            }else if(hdmi.retry!=null&&!hdmi.retry.isDone()){
                set(State.CONFIGURING,"awaiting physical HDMI readback",s,Action.PREFER_HDMI_MODE,hdmi.modeReads);return;
            }else if(hdmi.modeReads==0){
                hdmi.modeReads=1;
                set(State.CONFIGURING,"requesting physical HDMI 1080p60",s,Action.PREFER_HDMI_MODE,1);
                try{platform.perform(Action.PREFER_HDMI_MODE,s);}
                catch(Exception e){log("physical HDMI preference failed; checking fallback");}
                scheduleRetry();return;
            }else if(hdmi.modeReads<3){
                hdmi.modeReads++;
                set(State.CONFIGURING,"awaiting physical HDMI readback",s,Action.PREFER_HDMI_MODE,hdmi.modeReads);
                scheduleRetry();return;
            }else{
                hdmi.modeDone=true;log("physical HDMI 1080p60 unconfirmed; retaining logical fallback");
            }
        }
        Decision d = CorePolicy.evaluate(s, active, hdmi.automaticLauncher, hdmi.manualFocus, hdmi.manualManagement);
        // Input ownership uncertainty must not prevent independently verified launcher
        // restoration or the Deck-only logical resolution policy.
        if(inputBlocked&&d.action()!=Action.RESTORE_LAUNCHER&&d.action()!=Action.APPLY_DISPLAY){
            cancelRetry();set(State.DEGRADED,"input cleanup uncertain; manual recovery required",s,Action.NONE,0);return;
        }
        if (d.action() == Action.NONE) {
            cancelRetry(); set(d.state(), d.reason(), s, Action.NONE, 0); return;
        }
        int count = hdmi.attempts.getOrDefault(d.action(), 0);
        if (count >= 3) {
            cancelRetry(); set(State.DEGRADED, "retry budget exhausted: " + d.action(), s, d.action(), count);
            return;
        }
        // Callback storms must not bypass the retry interval.
        if (hdmi.retry != null && !hdmi.retry.isDone()) {
            set(d.state(), "awaiting readback", s, d.action(), count); return;
        }
        hdmi.attempts.put(d.action(), ++count);
        set(d.state(), d.reason(), s, d.action(), count);
        try {
            platform.perform(d.action(), s);
            if(d.action()==Action.BIND_INPUT && platform.verifiedProgress(d.action()))hdmi.attempts.remove(d.action());
        }
        catch (Exception e) {
            set(State.RECOVERING, "operation failed: " + d.action(), s, d.action(), count);
        }
        // A successful call is not proof of success. Always re-observe on the next cycle.
        scheduleRetry();
    }
    private void retryObservation(String reason,Snapshot s){
        if(hdmi.failedReads>=3){cancelRetry();set(State.DEGRADED,reason,s,Action.NONE,hdmi.failedReads);return;}
        if(hdmi.retry==null||hdmi.retry.isDone()){hdmi.failedReads++;scheduleRetry();}
        set(State.RECOVERING,reason,s,Action.NONE,hdmi.failedReads);
    }
    private Cleanup cleanup(boolean staleOnly) {
        try { return platform.cleanupInput(staleOnly); }
        catch (Exception e) { return Cleanup.BLOCKED; }
    }
    private void set(State state, String reason, Snapshot s, Action action, int count) {
        if(status.state()!=state || !status.reason().equals(reason) || status.pending()!=action || status.attempts()!=count)
            log(state+" / "+reason+" / "+action+" / attempt="+count);
        status = new Status(state, reason, s, action, count, generation,active?Lifecycle.RUNNING:state==State.STOPPED?Lifecycle.STOPPED:Lifecycle.CLEANUP_REQUIRED);
        try{platform.statusChanged();}catch(RuntimeException ignored){}
    }
    @Override public void close() {
        closed = true;
        queue.shutdownNow();
    }
}
