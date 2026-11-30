package gamecenter.app;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.os.Bundle;
import android.os.Process;
import android.os.UserManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import gamecenter.core.CorePolicy;
import gamecenter.core.CoreService;
import gamecenter.core.SystemObservation;
import gamecenter.core.InputRouter;
import java.util.Objects;

final class DiagnosticPlatform implements CoreService.Platform, AutoCloseable,
        DisplayManager.DisplayListener, InputManager.InputDeviceListener {
    private final Context context;
    private final DisplayManager displays;
    private final InputManager inputs;
    private final InputRouter router;
    private final HdmiModeController hdmiMode=new HdmiModeController();
    private final DisplayResourceJournal displayResources=new DisplayResourceJournal();
    private boolean progress;
    private InputRouter.View lastRouteView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile Runnable changed;
    private volatile java.util.function.IntConsumer removed;
    private volatile Bundle latest = new Bundle();
    private volatile Runnable statusChanged;
    // Handler-thread hints only; never authorize actions from these caches.
    private final java.util.Map<Integer,DisplayHint> displayHints=new java.util.HashMap<>();
    private record DisplayHint(int mode,int state,int width,int height,int rotation,int flags) {}
    private java.util.List<ControllerInventory.Pad> padHints;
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
    private void inputEvent(int id){
        try{
            var next=ControllerInventory.read(inputs);
            var before=padHints;padHints=next;
            // A known pad's callback may represent a route change even if its name/id did not change.
            if(before==null||!before.equals(next)||next.stream().anyMatch(p->p.id()==id))notifyChange();
        }catch(RuntimeException e){padHints=null;notifyChange();}
    }
    DiagnosticPlatform(Context context) {
        this.context = context;
        displays = context.getSystemService(DisplayManager.class);
        inputs = context.getSystemService(InputManager.class);
        router = inputs == null ? null : new InputRouter(new AndroidInputBackend(inputs),new AndroidRouteJournal(context));
    }
    void register(Runnable callback,java.util.function.IntConsumer removal) {
        changed = callback;removed=removal;
        if(displays!=null){
            for(Display d:displays.getDisplays())refreshDisplayHint(d.getDisplayId());
            displays.registerDisplayListener(this,handler);
        }
        if(inputs!=null){
            try{padHints=ControllerInventory.read(inputs);}catch(RuntimeException ignored){}
            inputs.registerInputDeviceListener(this,handler);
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
    @Override public void onInputDeviceAdded(int id) {inputEvent(id);}
    @Override public void onInputDeviceRemoved(int id) {inputEvent(id);}
    @Override public void onInputDeviceChanged(int id) {inputEvent(id);}
    @Override public void close() {
        changed=null;removed=null;statusChanged=null;
        handler.removeCallbacks(dispatch);
        if(displays!=null)displays.unregisterDisplayListener(this);
        if(inputs!=null)inputs.unregisterInputDeviceListener(this);
    }
    Bundle diagnostics() { return new Bundle(latest); }
    @Override public boolean runRequested(){return new RunIntentStore(context).read().run();}
    @Override public boolean prepareDisplay(CorePolicy.Snapshot expected) throws Exception {
        if(!runRequested()||Process.myUid()!=0||!expected.displayKnown())return false;
        var current=SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY));
        if(!current.known())return false;
        if(expected.hdmi()==null){
            if(current.target()!=null)return false;
        }else{
            var target=new SystemObservation.Hdmi(expected.hdmi().id(),expected.hdmi().uniqueId());
            if(!target.equals(current.target())||!expected.hdmi().supports1080p60()
                ||!SystemObservation.safePhysicalModeTarget(SystemProbe.read(SystemProbe.Query.ACTIVITY),target.id(),expected.frontend()))return false;
        }
        if(!runRequested())return false;
        return hdmiMode.prepare(expected.hdmi()!=null);
    }
    @Override public boolean restoreDisplay() throws Exception {
        boolean resources=false,vendor=false;
        try{resources=displayResources.restore();}catch(Exception ignored){}
        try{vendor=hdmiMode.restore();}catch(Exception ignored){}
        return resources&&vendor;
    }
    @Override public CorePolicy.Snapshot observe() {
        Bundle b=new Bundle();lastRouteView=null;
        b.putInt("rootUid",Process.myUid());
        b.putInt("pid",Process.myPid());
        boolean unlocked=false;
        boolean systemReady=false;
        boolean known=false;
        boolean dependency=Process.myUid()==0&&displays!=null&&inputs!=null;
        CorePolicy.Display hdmi=null;
        CorePolicy.Frontend front=CorePolicy.Frontend.UNKNOWN;
        CorePolicy.Input route=CorePolicy.Input.UNKNOWN;
        boolean focusKnown=false,focused=false;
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
            StringBuilder ds=new StringBuilder();
            for(Display d:displays.getDisplays()) {
                Display.Mode m=d.getMode();
                ds.append("Display ").append(d.getDisplayId()).append(": ").append(d.getName())
                    .append(" / ").append(m.getPhysicalWidth()).append("x").append(m.getPhysicalHeight()).append("\n");
            }
            b.putString("displays",ds.toString());
            if(!known)b.putString("observationError","HDMI identity not confirmed");
            if(known&&target.target()!=null) {
                Display d=displays.getDisplay(target.target().id());
                if(d==null||!d.isValid())throw new IllegalStateException("HDMI disappeared");
                Display.Mode m=d.getMode();
                var size=SystemObservation.logicalSize(displayDump,target.target());
                if(size==null)throw new IllegalStateException("HDMI logical size uncertain");
                hdmi=new CorePolicy.Display(d.getDisplayId(),target.target().uniqueId(),
                    m.getPhysicalWidth(),m.getPhysicalHeight(),size.width(),size.height(),m.getRefreshRate(),ExternalDisplayActions.preferredRate(d));
                b.putString("hdmi",d.getDisplayId()+" / "+size.width()+"x"+size.height());
                b.putFloat("refreshHz",m.getRefreshRate());
                b.putString("physicalHdmi",m.getPhysicalWidth()+"x"+m.getPhysicalHeight()+" @ "+m.getRefreshRate()+"Hz");
                b.putBoolean("physical1080p60",hdmi.physical1080p60());
                StringBuilder modes=new StringBuilder();
                for(Display.Mode mode:d.getSupportedModes()){
                    if(modes.length()>4096)break;
                    modes.append(mode.getPhysicalWidth()).append("x").append(mode.getPhysicalHeight())
                        .append(" @ ").append(mode.getRefreshRate()).append("Hz\n");
                }
                b.putString("supportedModes",modes.toString());
                try{
                    var drm=DrmInventory.connected();
                    if(drm!=null){
                        b.putString("drmConnector",drm.name());
                        b.putString("edidFingerprint",drm.edidSha256().substring(0,12));
                        b.putString("drmModes",String.join(", ",drm.resolutions()));
                    }
                }catch(Exception ignored){}
            }
            // No HDMI and no owned/unresolved route: stable public enumeration suffices.
            // No mutation is authorized from this fast path.
            try {
                var before=ControllerInventory.read(inputs);
                if(hdmi==null&&known&&router.ownedCount()==0&&router.unresolvedCount()==0
                    &&before.equals(ControllerInventory.read(inputs))){
                    // No physical target or owned route to inspect. Pads are inventory only.
                    route=before.isEmpty()?CorePolicy.Input.NONE:CorePolicy.Input.UNKNOWN;
                    StringBuilder pads=new StringBuilder();
                    for(var pad:before)pads.append(pad.name()).append(" / waiting for HDMI\n");
                    b.putString("gamepads",before.isEmpty()?"none visible":pads.toString());
                }else{
                    String inputDump=SystemProbe.read(SystemProbe.Query.INPUT);
                    var obs=SystemObservation.inputs(inputDump);
                    var global=SystemObservation.associations(inputDump);
                    var after=ControllerInventory.read(inputs);
                    boolean stable=before.equals(after)&&obs.known()&&global.known();
                    route=stable?CorePolicy.Input.NONE:CorePolicy.Input.UNKNOWN;
                    StringBuilder ps=new StringBuilder();
                    java.util.List<InputRouter.Device> observed=new java.util.ArrayList<>();
                    for(var pad:after){
                        var row=obs.routes().get(pad.id());
                        CorePolicy.Input v=stable&&hdmi!=null&&row!=null&&Objects.equals(row.name(),pad.name())
                            ?row.classify(hdmi.uniqueId()):CorePolicy.Input.UNKNOWN;
                        String mapping=global.entries().get(pad.descriptor());
                        if((v==CorePolicy.Input.VERIFIED&&!Objects.equals(mapping,hdmi.uniqueId()))
                            ||(v==CorePolicy.Input.NEEDS_BIND&&mapping!=null)){
                            v=CorePolicy.Input.UNKNOWN;
                            b.putString("observationError","Input Reader and Java association map disagree");
                        }
                        String readerTarget=stable&&row!=null&&row.complete()&&row.external()&&Objects.equals(row.name(),pad.name())
                            ?row.descriptorTarget():null;
                        observed.add(new InputRouter.Device(pad.descriptor(),v,readerTarget));
                        ps.append(pad.name()).append(" / ").append(v).append("\n");
                        if(v==CorePolicy.Input.UNKNOWN||route==CorePolicy.Input.UNKNOWN)route=CorePolicy.Input.UNKNOWN;
                        else if(v==CorePolicy.Input.CONFLICT||route==CorePolicy.Input.CONFLICT)route=CorePolicy.Input.CONFLICT;
                        else if(v==CorePolicy.Input.NEEDS_BIND||route==CorePolicy.Input.NEEDS_BIND)route=CorePolicy.Input.NEEDS_BIND;
                        else route=CorePolicy.Input.VERIFIED;
                    }
                    b.putString("gamepads",ps.length()==0?"none visible":ps.toString());
                    focusKnown=stable&&obs.focusId()!=null&&obs.focusId()>=0;
                    focused=focusKnown&&hdmi!=null&&obs.focusId()==hdmi.id();
                    lastRouteView=new InputRouter.View(known&&stable,target.target(),observed,global.entries());
                }
            }catch(Exception e){
                lastRouteView=null;route=CorePolicy.Input.UNKNOWN;focusKnown=false;focused=false;
                b.putString("gamepads","unknown");b.putString("observationError","input: "+e.getClass().getSimpleName());
            }
            if(hdmi!=null){
                try{front=SystemObservation.frontend(SystemProbe.read(SystemProbe.Query.ACTIVITY),hdmi.id());}
                catch(Exception e){front=CorePolicy.Frontend.UNKNOWN;b.putString("observationError","activity: "+e.getClass().getSimpleName());}
            }
            SystemObservation.Displays end=SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY));
            if(!target.equals(end))throw new IllegalStateException("HDMI changed during observation");
        } catch(Exception e) {
            // An observation failure never implies a disconnected or unbound device.
            lastRouteView=null;known=false;hdmi=null;route=CorePolicy.Input.UNKNOWN;
            front=CorePolicy.Frontend.UNKNOWN;focusKnown=false;focused=false;
            b.putString("observationError",e.getClass().getSimpleName());
            b.putString("gamepads","unknown");
        }
        if(router!=null) {
            b.putInt("ownedRoutes",router.ownedCount());
            try {b.putInt("unresolvedRoutes",router.unresolvedCount());}
            catch(Exception e){b.putInt("unresolvedRoutes",-1);}
        }
        b.putBoolean("hdmiKnown",known);
        b.putString("route",route.name());
        b.putString("frontend",front.name());
        b.putString("focus",focusKnown?(focused?"HDMI":"other display"):"unknown");
        try{b.putInt("displayResources",displayResources.count());}catch(Exception e){b.putInt("displayResources",-1);}
        b.putLong("observedAt",System.currentTimeMillis());
        latest=b;
        return new CorePolicy.Snapshot(systemReady,unlocked,dependency,known,hdmi,front,route,focusKnown,focused);
    }
    @Override public CoreService.Cleanup cleanupInput(boolean staleOnly) throws Exception {
        if(router==null)return CoreService.Cleanup.NONE;
        if(router.unresolvedCount()!=0)return CoreService.Cleanup.BLOCKED;
        if(staleOnly&&router.canSkipStaleCleanup(lastRouteView))return CoreService.Cleanup.NONE;
        var r=staleOnly?router.releaseStaleOne():router.releaseAll(false,16);
        if(r==InputRouter.Result.NO_CHANGE)return CoreService.Cleanup.NONE;
        if(r!=InputRouter.Result.CHANGED)return CoreService.Cleanup.BLOCKED;
        if(staleOnly)return CoreService.Cleanup.CHANGED;
        return router.ownedCount()==0?CoreService.Cleanup.NONE:CoreService.Cleanup.BLOCKED;
    }
    @Override public CoreService.Cleanup recoverInput() throws Exception {
        if(router==null||new RunIntentStore(context).read().run())
            return CoreService.Cleanup.BLOCKED;
        var r=router.recoverUnresolvedOne();
        return r==InputRouter.Result.CHANGED?CoreService.Cleanup.CHANGED:
            r==InputRouter.Result.NO_CHANGE?CoreService.Cleanup.NONE:CoreService.Cleanup.BLOCKED;
    }
    @Override public boolean verifiedProgress(CorePolicy.Action action) {return action==CorePolicy.Action.BIND_INPUT&&progress;}
    @Override public void remote(CoreService.RemoteKey key,CorePolicy.Snapshot expected) throws Exception {
        if(!new RunIntentStore(context).read().run())throw new SecurityException("manual run required");
        ExternalDisplayActions.remote(key,expected);
    }
    @Override public void returnHome(int displayId, CorePolicy.Snapshot expected) throws Exception {
        if(!new RunIntentStore(context).read().run())throw new SecurityException("manual run required");
        ExternalDisplayActions.returnHome(displayId,expected);
    }
    @Override public void perform(CorePolicy.Action action, CorePolicy.Snapshot expected) {
        progress=false;
        if (!new RunIntentStore(context).read().run() || expected.hdmi() == null) throw new SecurityException("manual run and known HDMI required");
        try {
            if(action==CorePolicy.Action.PREFER_HDMI_MODE){ExternalDisplayActions.preferPhysicalMode(displays,expected,displayResources);return;}
            if (action != CorePolicy.Action.BIND_INPUT) { ExternalDisplayActions.perform(action,expected,displayResources); return; }
            if(router==null)throw new IllegalStateException("input service unavailable");
            var result = router.bindOne(new SystemObservation.Hdmi(expected.hdmi().id(), expected.hdmi().uniqueId()));
            progress=result==InputRouter.Result.CHANGED;
            if (result != InputRouter.Result.CHANGED && result != InputRouter.Result.NO_CHANGE)
                throw new IllegalStateException("binding not verified: " + result);
        } catch (Exception e) { throw new IllegalStateException("binding failed", e); }
    }
}
