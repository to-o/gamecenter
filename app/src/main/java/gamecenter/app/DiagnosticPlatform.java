package gamecenter.app;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Process;
import android.os.UserManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import gamecenter.core.CorePolicy;
import gamecenter.core.CoreService;
import gamecenter.core.SystemObservation;
import gamecenter.core.TvHandoff;
import android.app.KeyguardManager;
final class DiagnosticPlatform implements CoreService.Platform, AutoCloseable,
        DisplayManager.DisplayListener {
    private final Context context;
    private final DisplayManager displays;
    private final HdmiModeController hdmiMode=new HdmiModeController();
    private final DisplayResourceJournal displayResources=new DisplayResourceJournal();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile Runnable changed;
    private volatile java.util.function.IntConsumer removed;
    private volatile Bundle latest = new Bundle();
    private volatile Runnable statusChanged;
    // Handler-thread hints only; never authorize actions from these caches.
    private final java.util.Map<Integer,DisplayHint> displayHints=new java.util.HashMap<>();
    private record DisplayHint(int mode,int state,int width,int height,int rotation,int flags) {}
    private volatile String compatibleSession;
    boolean compatibleSink(CorePolicy.Snapshot s){return CorePolicy.vendorReplugEligible(s) && s.hdmi().sessionKey().equals(compatibleSession);}
    private final String migrationNotice;
    void setStatusChanged(Runnable listener){statusChanged=listener;}
    @Override public void statusChanged(){
        Runnable listener=statusChanged;if(listener!=null)listener.run();
    }
    private DisplayHint displayHint(int id){
        Display d=displays==null?null:displays.getDisplay(id);
        if(d==null||!d.isValid())return null;
        android.graphics.Point size=new android.graphics.Point();
        d.getRealSize(size);
        return new DisplayHint(d.getMode().getModeId(),d.getState(),size.x,size.y,d.getRotation(),d.getFlags());
    }
    private void refreshDisplayHint(int id){
        try{DisplayHint hint=displayHint(id);if(hint!=null)displayHints.put(id,hint);else displayHints.remove(id);}
        catch(RuntimeException e){displayHints.remove(id);}
    }
    DiagnosticPlatform(Context context) {
        this.context = context;
        displays = context.getSystemService(DisplayManager.class);
        String warning;
        try {
            warning = new LegacyRouteNotice(context).pending()
                ? "检测到旧版手柄记录；请先停止旧核心，或在方便时重启手机。未改动系统输入。" : "";
        } catch (Exception e) { warning = "无法确认旧版手柄记录，未改动系统输入。"; }
        migrationNotice = warning;
    }
    void register(Runnable callback,java.util.function.IntConsumer removal) {
        changed = callback;removed=removal;
        if(displays!=null){
            for(Display d:displays.getDisplays())refreshDisplayHint(d.getDisplayId());
            displays.registerDisplayListener(this,handler);
        }
    }
    private final Runnable dispatch = () -> { Runnable cb=changed; if(cb!=null)cb.run(); };
    private void notifyChange() {
        // Bounded first-event window: sustained storms cannot postpone dispatch forever.
        if(!handler.hasCallbacks(dispatch))handler.postDelayed(dispatch,500);
    }
    @Override public void onDisplayAdded(int id) {refreshDisplayHint(id);notifyChange();}
    @Override public void onDisplayRemoved(int id) {displayHints.remove(id);var cb=removed;if(cb!=null)cb.accept(id);notifyChange();}
    @Override public void onDisplayChanged(int id) {
        try{
            DisplayHint next=displayHint(id);
            DisplayHint before=next==null?displayHints.remove(id):displayHints.put(id,next);
            // Ignore cosmetic/brightness callbacks with unchanged geometry, mode and power state.
            // Unknown display or real mode/state changes still reconcile normally.
            if(next==null||!next.equals(before))notifyChange();
        }catch(RuntimeException e){displayHints.remove(id);notifyChange();}
    }
    @Override public void close() {
        changed=null;removed=null;statusChanged=null;
        handler.removeCallbacks(dispatch);
        if(displays!=null)displays.unregisterDisplayListener(this);
    }
    Bundle diagnostics() { return new Bundle(latest); }
    @Override public boolean runRequested(){return new RunIntentStore(context).read().run();}
    private final android.util.AtomicFile cleanupFile=new android.util.AtomicFile(new java.io.File("/data/adb/gamecenter-stop-pending"));
    @Override public boolean cleanupPending(){
        // A receipt from an explicit STOP is distinct from a healthy live resource journal.
        String path=cleanupFile.getBaseFile().getPath();
        for(String name:new String[]{path,path+".new",path+".bak"}){
            try{android.system.Os.lstat(name);return true;}
            catch(android.system.ErrnoException e){if(e.errno!=android.system.OsConstants.ENOENT)return true;}
            catch(RuntimeException e){return true;}
        }
        return false;
    }
    @Override public void setCleanupPending(boolean pending) throws Exception {
        if(pending&&!cleanupPending()){
            var out=cleanupFile.startWrite();
            try{out.write(1);cleanupFile.finishWrite(out);}catch(Exception e){cleanupFile.failWrite(out);throw e;}
        }else if(!pending)cleanupFile.delete();
        if(cleanupPending()!=pending)throw new java.io.IOException("cleanup intent not confirmed");
    }
    @Override public CorePolicy.Snapshot observeForeground(CorePolicy.Snapshot last) throws Exception {
        if(last==null||!last.available())return null;
        var expected=last.hdmi();int id=expected.id();
        // Read-only hint: no DRM EDID, journal or supported-mode scan. Writes always use fresh full guards.
        var identity=SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY));
        if(!identity.known()||identity.target()==null||identity.target().id()!=id
            ||!identity.target().uniqueId().equals(expected.uniqueId()))return null;
        Display d=displays.getDisplay(id);
        if(d==null||!d.isValid())return null;
        var mode=d.getMode();
        if(mode.getPhysicalWidth()!=expected.physicalWidth() || mode.getPhysicalHeight()!=expected.physicalHeight()
            ||Float.compare(mode.getRefreshRate(),expected.physicalHz())!=0)return null;
        var um=context.getSystemService(UserManager.class);
        if(um==null||!um.isUserUnlocked())return null;
        String activity=SystemProbe.read(SystemProbe.Query.ACTIVITY);
        var front=SystemObservation.frontend(activity,id);
        boolean safe=(expected.physicalUhd4k()||CorePolicy.isQhd(expected.physicalWidth(),expected.physicalHeight()))
            && SystemObservation.safePhysicalModeTarget(activity,id,front);
        var focus=TvHandoff.onTv(front)?TvHandoff.focus(SystemProbe.read(SystemProbe.Query.INPUT),id):TvHandoff.Focus.UNKNOWN;
        return new CorePolicy.Snapshot(true,true,true,true,expected,front,focus,safe);
    }
    private volatile int deferredResources;
    int deferredResources(){return deferredResources;}
    @Override public boolean restoreDisplay() throws Exception {
        deferredResources=0;
        // Global state is never scoped to one display. Release it even if the journal is bad.
        if(!hdmiMode.restore())return false;
        int retained=displayResources.restore();
        if(retained<0)return false;
        deferredResources=retained;
        return true;
    }
    @Override public CorePolicy.Snapshot observe() {
        Bundle b=new Bundle();
        b.putString("migrationNotice",migrationNotice);
        b.putInt("rootUid",Process.myUid());
        b.putInt("pid",Process.myPid());
        boolean unlocked=false;
        boolean systemReady=false;
        boolean known=false, safeModeTask=false;
        boolean dependency=Process.myUid()==0&&displays!=null;
        CorePolicy.Display hdmi=null;
        CorePolicy.Frontend front=CorePolicy.Frontend.UNKNOWN;
        TvHandoff.Focus focus=TvHandoff.Focus.UNKNOWN;
        try {
            UserManager um=context.getSystemService(UserManager.class);
            unlocked=um!=null&&um.isUserUnlocked();
            b.putString("userUnlocked",um==null?"unknown":String.valueOf(unlocked));
            systemReady=dependency;
            if(!dependency||!unlocked)throw new IllegalStateException("dependencies or unlock pending");
            String displayDump=SystemProbe.read(SystemProbe.Query.DISPLAY);
            SystemObservation.Displays target=SystemObservation.displays(displayDump);
            known=target.known();
            // A successful platform query does not imply a recognized HDMI format.
            if(!known)b.putString("observationError","HDMI identity not confirmed");
            if(known&&target.target()!=null) {
                Display d=displays.getDisplay(target.target().id());
                if(d==null||!d.isValid())throw new IllegalStateException("HDMI disappeared");
                Display.Mode m=d.getMode();
                var size=SystemObservation.logicalSize(displayDump,target.target());
                hdmi=new CorePolicy.Display(d.getDisplayId(),target.target().uniqueId(),
                    m.getPhysicalWidth(),m.getPhysicalHeight(),m.getRefreshRate(),ExternalDisplayActions.preferredRate(d));
                if(size!=null)b.putString("logicalHdmi",size.width()+"x"+size.height());
                b.putString("physicalHdmi",m.getPhysicalWidth()+"x"+m.getPhysicalHeight()+" @ "+m.getRefreshRate()+"Hz");
                b.putBoolean("physical1080p60",hdmi.physical1080p60());
            }
            if(hdmi!=null){
                try{String activity=SystemProbe.read(SystemProbe.Query.ACTIVITY);
                    front=SystemObservation.frontend(activity,hdmi.id());
                    if((hdmi.physicalUhd4k() || CorePolicy.isQhd(hdmi.physicalWidth(),hdmi.physicalHeight())) && CorePolicy.near60(hdmi.preferred1080Hz()))
                        safeModeTask=SystemObservation.safePhysicalModeTarget(activity,hdmi.id(),front);
                }
                catch(Exception e){front=CorePolicy.Frontend.UNKNOWN;b.putString("observationError","activity: "+e.getClass().getSimpleName());}
            }
            if(hdmi!=null && TvHandoff.onTv(front)) {
                try { focus=TvHandoff.focus(SystemProbe.read(SystemProbe.Query.INPUT),hdmi.id()); }
                catch(Exception ignored){ /* Video state remains independently useful. */ }
            }
            SystemObservation.Displays end=SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY));
            if(!target.equals(end))throw new IllegalStateException("HDMI changed during observation");
        } catch(Exception e) {
            known=false;hdmi=null;front=CorePolicy.Frontend.UNKNOWN;focus=TvHandoff.Focus.UNKNOWN;
            b.remove("physicalHdmi");b.remove("logicalHdmi");b.remove("physical1080p60");
            b.putString("observationError",e.getClass().getSimpleName());
        }
        b.putBoolean("hdmiKnown",known);
        b.putString("frontend",front.name());
        try{b.putInt("displayResources",displayResources.count());}catch(Exception e){b.putInt("displayResources",-1);}
        b.putLong("observedAt",System.currentTimeMillis());
        latest=b;
        var result=new CorePolicy.Snapshot(systemReady,unlocked,dependency,known,hdmi,front,focus,safeModeTask);
        String compatible=null;
        if(CorePolicy.vendorReplugEligible(result)){
            try{if(hdmiMode.compatibleHisense(hdmi))compatible=hdmi.sessionKey();}catch(Exception ignored){}
        }
        compatibleSession=compatible;
        return result;
    }
    @Override public boolean allowGameLaunch(CorePolicy.Snapshot s) throws Exception {
        if(!manualPermitted())return false;
        var target=new SystemObservation.Hdmi(s.hdmi().id(),s.hdmi().uniqueId());
        ExternalDisplayActions.requireSafe(target,s.frontend());
        return manualPermitted() && new SystemObservation.Displays(true,target).equals(
            SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY)));
    }
    private boolean manualPermitted(){
        KeyguardManager k=context.getSystemService(KeyguardManager.class);
        return runRequested()&&k!=null&&!k.isKeyguardLocked();
    }
    @Override public CoreService.ModeReceipt requestManualPhysicalMode(CorePolicy.Snapshot s) throws Exception{
        if(!manualPermitted())throw new CoreService.ModeBlocked();
        return ExternalDisplayActions.preferPhysicalMode(displays,s,displayResources,this::manualPermitted,true);
    }
    @Override public boolean prepareManualReplug(CorePolicy.Snapshot s) throws Exception {
        if(!CorePolicy.vendorReplugEligible(s))return false;
        var target=new SystemObservation.Hdmi(s.hdmi().id(),s.hdmi().uniqueId());
        try{return hdmiMode.armSameTv(s.hdmi(),()->{
            if(!manualPermitted()||!ExternalDisplayActions.unchangedMode(displays,s))
                throw new CoreService.ModeBlocked();
            ExternalDisplayActions.requireSafe(target,s.frontend());
        });}catch(HdmiModeController.CleanupUnverified e){throw new CoreService.ReplugCleanupUnverified(e);}
    }
    @Override public int replugSink(CorePolicy.Snapshot s) throws Exception {
        if(!s.displayKnown()||!s.systemReady()||!s.unlocked()||!s.dependencyReady())return -1;
        if(s.hdmi()==null)return 0;
        return hdmiMode.compatibleArmedSink(s.hdmi())?1:-1;
    }
    @Override public boolean finishManualReplug() throws Exception {return hdmiMode.finishManual();}
    @Override public CoreService.ModeReceipt requestPhysicalMode(CorePolicy.Snapshot expected) throws Exception {
        if(!runRequested())throw new CoreService.ModeBlocked();
        return ExternalDisplayActions.preferPhysicalMode(displays,expected,displayResources,this::runRequested);
    }
    @Override public void perform(CorePolicy.Action action, CorePolicy.Snapshot expected) throws Exception {
        if (!runRequested() || !expected.available()) throw new SecurityException("manual run and known HDMI required");
        switch (action) {
            case PREFER_HDMI_MODE -> requestPhysicalMode(expected);
            case OPEN_LIBRARY, RETURN_FOCUS -> ExternalDisplayActions.openLibrary(expected,action==CorePolicy.Action.RETURN_FOCUS, () -> {
                KeyguardManager lock=context.getSystemService(KeyguardManager.class);
                return runRequested() && lock!=null && !lock.isKeyguardLocked();
            });
            default -> throw new IllegalArgumentException("unsupported operation");
        }
    }
}
