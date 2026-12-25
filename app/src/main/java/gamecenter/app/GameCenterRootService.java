package gamecenter.app;

import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteCallbackList;
import com.topjohnwu.superuser.ipc.RootService;
import gamecenter.core.CoreService;
import java.util.concurrent.TimeUnit;

public final class GameCenterRootService extends RootService {
    private CoreService core;
    private DiagnosticPlatform platform;
    private ForegroundObserver foreground;
    private int allowedUid = -1;
    private final java.util.concurrent.atomic.AtomicLong taskSequence=new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicBoolean mutationInFlight=new java.util.concurrent.atomic.AtomicBoolean();
    private record Task(long id,String state) {}
    private volatile Task lastTask=new Task(0,"NONE");
    private Bundle taskError(long id,String state,String error){
        Bundle b=new Bundle();CoreIdentity.put(b);b.putLong("taskId",id);b.putString("taskState",state);b.putString("error",error);return b;
    }
    private CoreService.Status await(CoreService.Ticket ticket,long id) throws Exception {
        try{return ticket.get(16,TimeUnit.SECONDS);}
        catch(java.util.concurrent.TimeoutException e){
            if(ticket.cancelBeforeStart())throw new TaskTimeout(id,"CANCELLED_BEFORE_START");
            if(ticket.isDone())return ticket.get();
            throw new TaskTimeout(id,"RUNNING_UNCONFIRMED");
        }
    }
    private static final class TaskTimeout extends Exception {
        final long id;final String state;
        TaskTimeout(long id,String state){this.id=id;this.state=state;}
    }
    private CoreService.Ticket track(CoreService.Ticket ticket,long id,CoreService.Command command){
        ticket.whenComplete((state,error)->{
            lastTask=new Task(id,ticket.isCancelled()?"CANCELLED_BEFORE_START":error==null?"COMPLETED":"FAILED");
            try{
                if(state!=null){
                    if(state.lifecycle()!=CoreService.Lifecycle.RUNNING)foreground.close();
                    else if(command!=null&&new RunIntentStore(this).read().run())foreground.start();
                }
            }finally{mutationInFlight.set(false);publishStatus();}
        });
        return ticket;
    }
    private final RemoteCallbackList<IStatusListener> listeners=new RemoteCallbackList<>();
    // Notifications contain no privileged data. The authorized client reads cached status.
    private synchronized void publishStatus(){
        int n=listeners.beginBroadcast();
        try{for(int i=0;i<n;i++){
            try{listeners.getBroadcastItem(i).onStatusChanged();}catch(android.os.RemoteException ignored){}
        }}finally{listeners.finishBroadcast();}
    }

    @Override public void onCreate() {
        super.onCreate();
        if (Process.myUid() != 0) throw new SecurityException("Root host requires UID 0");
        allowedUid = getApplicationInfo().uid;
        if (allowedUid < 10000) throw new SecurityException("Invalid client application UID");
        platform = new DiagnosticPlatform(this);
        platform.setStatusChanged(this::publishStatus);
        core = new CoreService(platform);
        foreground = new ForegroundObserver(core::onForegroundChanged,this::publishStatus);
        platform.register(core::onObservationChanged,core::onDisplayRemoved);
    }
    private void authorize() {
        if (Binder.getCallingUid() != allowedUid) throw new SecurityException("Unauthorized caller");
    }
    private Bundle query(CoreService.Command command) { return query(command,true); }
    private Bundle query(CoreService.Command command,boolean refresh) { return query(command,refresh,-1); }
    private Bundle query(CoreService.Command command,boolean refresh,long expectedGeneration) {
        authorize();
        long token = Binder.clearCallingIdentity();
        try {
            if (command == CoreService.Command.START && !new RunIntentStore(this).read().run()) {
                command = CoreService.Command.STOP;
            }
            boolean mutating=command!=CoreService.Command.STATUS && command!=CoreService.Command.READ_TV_FOCUS;
            long id=0;
            CoreService.Ticket ticket=null;
            if(mutating){
                if(!mutationInFlight.compareAndSet(false,true)){
                    Task t=lastTask;return taskError(t.id(),"RUNNING_UNCONFIRMED","previous operation still running");
                }
                id=taskSequence.incrementAndGet();lastTask=new Task(id,"QUEUED_OR_RUNNING");
                if(command==CoreService.Command.STOP)foreground.close();
                ticket=track(core.submit(command,expectedGeneration),id,command);
            }else if(command==CoreService.Command.READ_TV_FOCUS){
                ticket=core.submit(command,expectedGeneration);
            }else if(refresh&&!mutationInFlight.get()){
                core.onObservationChanged();
                ticket=core.submit(command);
            }
            // A cache read must not queue behind a long privileged operation.
            CoreService.Status state = ticket==null?core.cachedStatus():await(ticket,id);
            Bundle b = platform.diagnostics();
            CoreIdentity.put(b);
            Task t=lastTask;b.putLong("taskId",t.id());b.putString("taskState",t.state());
            b.putInt("pid",Process.myPid());b.putInt("rootUid",Process.myUid());
            if(state.lifecycle()==CoreService.Lifecycle.STOPPED)
                b.putInt("deferredResources",platform.deferredResources());
            b.putString("lifecycle", state.lifecycle().name());
            b.putBoolean("cleanupRequired",state.lifecycle()==CoreService.Lifecycle.CLEANUP_REQUIRED);
            b.putString("foregroundObserver",foreground.health());
            b.putLong("generation",state.generation());
            b.putString("state", state.state().name());
            b.putString("reason", state.reason());
            b.putString("physicalModeStatus",state.mode().name());
            b.putString("pending", state.pending().name());
            var observation=state.observation();
            boolean manualEligible=state.lifecycle()==CoreService.Lifecycle.RUNNING && observation!=null
                && gamecenter.core.CorePolicy.manualModeEligible(observation);
            b.putBoolean("manual1080",manualEligible);
            b.putBoolean("manualReplug",manualEligible && platform.compatibleSink(observation)
                && (state.mode()==CoreService.ModeStatus.NOT_APPLIED||state.mode()==CoreService.ModeStatus.PREFERENCE_NOT_APPLIED||state.mode()==CoreService.ModeStatus.REPLUG_EXPIRED||state.mode()==CoreService.ModeStatus.REPLUG_BLOCKED));
            b.putString("tvFocus",observation==null?"UNKNOWN":observation.focus().name());
            b.putString("frontend",observation==null?"UNKNOWN":observation.frontend().name());
            if(observation!=null && observation.hdmi()!=null) {
                // Do not pair a cached receipt with a newer DiagnosticPlatform probe on another thread.
                var d=observation.hdmi();
                if(command==CoreService.Command.PREPARE_GAME)b.putInt("launchDisplay",d.id());
                b.putString("physicalHdmi",d.physicalWidth()+"x"+d.physicalHeight()+" @ "+d.physicalHz()+"Hz");
                b.putBoolean("physical1080p60",d.physical1080p60());
            } else {
                b.remove("physicalHdmi");b.remove("logicalHdmi");b.remove("physical1080p60");
            }
            b.putBoolean("hdmiKnown",observation!=null && observation.displayKnown());
            return b;
        } catch(TaskTimeout e){return taskError(e.id,e.state,"operation timeout; check status before retry");}
        catch (Exception e) {
            Bundle b = new Bundle();
            b.putString("error", e.getClass().getSimpleName());
            return b;
        } finally { Binder.restoreCallingIdentity(token); }
    }
    private final IRootControl.Stub api = new IRootControl.Stub() {
        @Override public Bundle getStatus(boolean refresh){return query(CoreService.Command.STATUS,refresh);}
        @Override public void setStatusListener(IStatusListener listener,boolean enabled){
            authorize();
            if(listener==null)return;
            if(enabled)listeners.register(listener);else listeners.unregister(listener);
        }
        @Override public Bundle execute(String operation,long expectedGeneration){
            authorize();
            if(operation==null||operation.length()>32)throw new IllegalArgumentException("invalid operation");
            return switch(operation){
                case "PREPARE_GAME" -> query(CoreService.Command.PREPARE_GAME,true,expectedGeneration);
                case "START" -> query(CoreService.Command.START);
                case "STOP" -> query(CoreService.Command.STOP);
                case "OPEN_LIBRARY" -> query(CoreService.Command.OPEN_LIBRARY,true,expectedGeneration);
                case "RETURN_FOCUS" -> query(CoreService.Command.RETURN_FOCUS,true,expectedGeneration);
                case "MANUAL_1080" -> query(CoreService.Command.MANUAL_1080,true,expectedGeneration);
                case "CONFIRM_REPLUG" -> query(CoreService.Command.CONFIRM_REPLUG,true,expectedGeneration);
                case "READ_TV_FOCUS" -> query(CoreService.Command.READ_TV_FOCUS,false,expectedGeneration);
                default -> throw new IllegalArgumentException("unsupported operation");
            };
        }
    };
    @Override public IBinder onBind(Intent intent) { return api; }
    @Override public void onDestroy() {
        if (foreground != null) foreground.close();
        if (platform != null) platform.close();
        if (core != null) core.close();
        listeners.kill();
        super.onDestroy();
    }
}
