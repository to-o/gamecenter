package gamecenter.app;

import android.content.Context;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.os.Bundle;
import android.os.Process;
import android.os.UserManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.InputDevice;
import gamecenter.core.CorePolicy;
import gamecenter.core.CoreService;
import gamecenter.core.SystemObservation;
import gamecenter.core.InputRouter;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

final class DiagnosticPlatform implements CoreService.Platform, AutoCloseable,
        DisplayManager.DisplayListener, InputManager.InputDeviceListener {
    private final Context context;
    private final DisplayManager displays;
    private final InputManager inputs;
    // Enable only after signed on-device authorization and independent recovery checks.
    private final AdvancedPolicy advancedPolicy;
    private final InputRouter router;
    private boolean progress;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile Runnable changed;
    private volatile Bundle latest = new Bundle();
    DiagnosticPlatform(Context context) {
        this.context = context;
        advancedPolicy = new AdvancedPolicy(context);
        displays = context.getSystemService(DisplayManager.class);
        inputs = context.getSystemService(InputManager.class);
        router = inputs == null ? null : new InputRouter(new AndroidInputBackend(inputs),new AndroidRouteJournal(context));
    }
    void register(Runnable callback) {
        changed = callback;
        if(displays!=null) displays.registerDisplayListener(this,handler);
        if(inputs!=null) inputs.registerInputDeviceListener(this,handler);
    }
    private final Runnable dispatch = () -> { Runnable cb=changed; if(cb!=null)cb.run(); };
    private void notifyChange() {
        handler.removeCallbacks(dispatch);
        handler.postDelayed(dispatch,500);
    }
    @Override public void onDisplayAdded(int id) { notifyChange(); }
    @Override public void onDisplayRemoved(int id) { notifyChange(); }
    @Override public void onDisplayChanged(int id) { notifyChange(); }
    @Override public void onInputDeviceAdded(int id) { notifyChange(); }
    @Override public void onInputDeviceRemoved(int id) { notifyChange(); }
    @Override public void onInputDeviceChanged(int id) { notifyChange(); }
    @Override public void close() {
        changed=null;
        handler.removeCallbacks(dispatch);
        if(displays!=null)displays.unregisterDisplayListener(this);
        if(inputs!=null)inputs.unregisterInputDeviceListener(this);
    }
    private record Pad(String name,String descriptor) {}
    private Map<Integer,Pad> pads() {
        Map<Integer,Pad> result=new HashMap<>();
        for(int id:inputs.getInputDeviceIds()) {
            InputDevice d=inputs.getInputDevice(id);
            if(d==null)throw new IllegalStateException("device list changed");
            if(d.isVirtual()||!d.isExternal())continue;
            if(!d.supportsSource(InputDevice.SOURCE_GAMEPAD)&&!d.supportsSource(InputDevice.SOURCE_JOYSTICK))continue;
            String descriptor=d.getDescriptor();
            if(descriptor==null||descriptor.isBlank())throw new IllegalStateException("descriptor absent");
            result.put(id,new Pad(d.getName(),descriptor));
        }
        return result;
    }
    Bundle diagnostics() { return new Bundle(latest); }
    @Override public CorePolicy.Snapshot observe() {
        Bundle b=new Bundle();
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
                Display.Mode m=d.getMode(); Point size=new Point(); d.getRealSize(size);
                hdmi=new CorePolicy.Display(d.getDisplayId(),target.target().uniqueId(),
                    m.getPhysicalWidth(),m.getPhysicalHeight(),size.x,size.y);
                b.putString("hdmi",d.getDisplayId()+" / "+size.x+"x"+size.y);
                b.putFloat("refreshHz",m.getRefreshRate());
            }
            Map<Integer,Pad> before=pads();
            String inputDump=SystemProbe.read(SystemProbe.Query.INPUT);
            SystemObservation.Inputs obs=SystemObservation.inputs(inputDump);
            var global=SystemObservation.associations(inputDump);
            Map<Integer,Pad> after=pads();
            boolean stable=before.equals(after)&&obs.known()&&global.known();
            route=stable?CorePolicy.Input.NONE:CorePolicy.Input.UNKNOWN;
            StringBuilder ps=new StringBuilder();
            for(var e:after.entrySet()) {
                SystemObservation.Route row=obs.routes().get(e.getKey());
                CorePolicy.Input v=stable&&hdmi!=null&&row!=null&&Objects.equals(row.name(),e.getValue().name())
                    ?row.classify(hdmi.uniqueId()):CorePolicy.Input.UNKNOWN;
                String mapping=global.entries().get(e.getValue().descriptor());
                if((v==CorePolicy.Input.VERIFIED&&!Objects.equals(mapping,hdmi.uniqueId()))
                    ||(v==CorePolicy.Input.NEEDS_BIND&&mapping!=null)) {
                    v=CorePolicy.Input.UNKNOWN;
                    b.putString("observationError","Input Reader and Java association map disagree");
                }
                ps.append(e.getValue().name()).append(" / ").append(v).append("\n");
                if(v==CorePolicy.Input.UNKNOWN||route==CorePolicy.Input.UNKNOWN)route=CorePolicy.Input.UNKNOWN;
                else if(v==CorePolicy.Input.CONFLICT||route==CorePolicy.Input.CONFLICT)route=CorePolicy.Input.CONFLICT;
                else if(v==CorePolicy.Input.NEEDS_BIND||route==CorePolicy.Input.NEEDS_BIND)route=CorePolicy.Input.NEEDS_BIND;
                else route=CorePolicy.Input.VERIFIED;
            }
            b.putString("gamepads",ps.length()==0?"none visible":ps.toString());
            focusKnown=stable&&obs.focusId()!=null&&obs.focusId()>=0;
            focused=focusKnown&&hdmi!=null&&obs.focusId()==hdmi.id();
            if(hdmi!=null)front=SystemObservation.frontend(SystemProbe.read(SystemProbe.Query.ACTIVITY),hdmi.id());
            SystemObservation.Displays end=SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY));
            if(!target.equals(end))throw new IllegalStateException("HDMI changed during observation");
        } catch(Exception e) {
            // An observation failure never implies a disconnected or unbound device.
            known=false;hdmi=null;route=CorePolicy.Input.UNKNOWN;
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
        latest=b;
        return new CorePolicy.Snapshot(systemReady,unlocked,dependency,known,hdmi,front,route,focusKnown,focused);
    }
    boolean advancedEnabled() { return advancedPolicy.enabled(); }
    @Override public boolean allows(CorePolicy.Action action) {
        return gamecenter.core.ActionAuthorization.allows(action,advancedEnabled());
    }
    @Override public boolean allowsHome() { return gamecenter.core.ActionAuthorization.allowsHome(advancedEnabled()); }
    @Override public boolean allowsInputRecovery() { return advancedEnabled(); }
    @Override public CoreService.Cleanup cleanupInput(boolean staleOnly) throws Exception {
        if(router==null)return CoreService.Cleanup.NONE;
        if(!advancedEnabled())return router.ownedCount()==0&&router.unresolvedCount()==0?CoreService.Cleanup.NONE:CoreService.Cleanup.BLOCKED;
        if(router.unresolvedCount()!=0)return CoreService.Cleanup.BLOCKED;
        var r=staleOnly?router.releaseStaleOne():router.releaseAll(false,16);
        if(r==InputRouter.Result.NO_CHANGE)return CoreService.Cleanup.NONE;
        if(r!=InputRouter.Result.CHANGED)return CoreService.Cleanup.BLOCKED;
        if(staleOnly)return CoreService.Cleanup.CHANGED;
        return router.ownedCount()==0?CoreService.Cleanup.NONE:CoreService.Cleanup.BLOCKED;
    }
    @Override public CoreService.Cleanup recoverInput() throws Exception {
        if(!advancedPolicy.enabled()||router==null||new StartupPolicy(context).read().run())
            return CoreService.Cleanup.BLOCKED;
        var r=router.recoverUnresolvedOne();
        return r==InputRouter.Result.CHANGED?CoreService.Cleanup.CHANGED:
            r==InputRouter.Result.NO_CHANGE?CoreService.Cleanup.NONE:CoreService.Cleanup.BLOCKED;
    }
    @Override public boolean verifiedProgress(CorePolicy.Action action) {return action==CorePolicy.Action.BIND_INPUT&&progress;}
    @Override public void returnHome(int displayId, CorePolicy.Snapshot expected) throws Exception {
        if(!allowsHome()||!new StartupPolicy(context).read().run())throw new SecurityException("Home authorization required");
        ExternalDisplayActions.returnHome(displayId,expected);
    }
    @Override public void perform(CorePolicy.Action action, CorePolicy.Snapshot expected) {
        progress=false;
        if (!allows(action) || !new StartupPolicy(context).read().run() || expected.hdmi() == null) throw new SecurityException("action not authorized");
        try {
            if (action != CorePolicy.Action.BIND_INPUT) { ExternalDisplayActions.perform(action,expected); return; }
            if(router==null)throw new IllegalStateException("input service unavailable");
            var result = router.bindOne(new SystemObservation.Hdmi(expected.hdmi().id(), expected.hdmi().uniqueId()));
            progress=result==InputRouter.Result.CHANGED;
            if (result != InputRouter.Result.CHANGED && result != InputRouter.Result.NO_CHANGE)
                throw new IllegalStateException("binding not verified: " + result);
        } catch (Exception e) { throw new IllegalStateException("binding failed", e); }
    }
}
