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
    private HomeObserver home;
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
                    if(state.lifecycle()!=CoreService.Lifecycle.RUNNING)home.close();
                    else if(command!=null&&new RunIntentStore(this).read().run())home.start();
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
        home = new HomeObserver(core::onExternalHome,core::onForegroundChanged);
        platform.register(core::onObservationChanged,core::onDisplayRemoved);
    }
    private void authorize() {
        if (Binder.getCallingUid() != allowedUid) throw new SecurityException("Unauthorized caller");
    }
    private Bundle query(CoreService.Command command) { return query(command,true); }
    private Bundle query(CoreService.Command command,boolean refresh) {
        authorize();
        long token = Binder.clearCallingIdentity();
        try {
            if ((command == CoreService.Command.START || command == CoreService.Command.RESTART) && !new RunIntentStore(this).read().run()) {
                command = CoreService.Command.STOP;
            }
            boolean mutating=command!=CoreService.Command.STATUS;
            long id=0;
            CoreService.Ticket ticket=null;
            if(mutating){
                if(!mutationInFlight.compareAndSet(false,true)){
                    Task t=lastTask;return taskError(t.id(),"RUNNING_UNCONFIRMED","previous operation still running");
                }
                id=taskSequence.incrementAndGet();lastTask=new Task(id,"QUEUED_OR_RUNNING");
                if(command==CoreService.Command.STOP||command==CoreService.Command.RECOVER_INPUT)home.close();
                ticket=track(core.submit(command),id,command);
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
            b.putString("lifecycle",state.lifecycle().name());
            b.putLong("generation",state.generation());
            b.putBoolean("homeObserver",home.running());
            b.putString("state", state.state().name());
            b.putString("reason", state.reason());
            b.putString("pending", state.pending().name());
            b.putString("logs",core.recentLog());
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
            if(operation.startsWith("REMOTE_")){
                long token=Binder.clearCallingIdentity();
                try{
                    var key=CoreService.RemoteKey.valueOf(operation.substring(7));
                    if(!mutationInFlight.compareAndSet(false,true)){
                        Task t=lastTask;return taskError(t.id(),"RUNNING_UNCONFIRMED","previous operation still running");
                    }
                    long id=taskSequence.incrementAndGet();lastTask=new Task(id,"QUEUED_OR_RUNNING");
                    await(track(core.remote(key,expectedGeneration),id,null),id);
                }catch(TaskTimeout ex){return taskError(ex.id,ex.state,"remote timeout; check status before retry");}
                catch(Exception ex){Bundle b=new Bundle();b.putString("error","remote rejected or unconfirmed");return b;}
                finally{Binder.restoreCallingIdentity(token);}
                return query(CoreService.Command.STATUS,false);
            }
            return switch(operation){
                case "START" -> query(CoreService.Command.START);
                case "STOP" -> query(CoreService.Command.STOP);
                case "REPAIR" -> query(CoreService.Command.REPAIR);
                case "REPAIR_ENV" -> query(CoreService.Command.REPAIR_ENV);
                case "RECOVER_INPUT" -> query(CoreService.Command.RECOVER_INPUT);
                default -> throw new IllegalArgumentException("unsupported operation");
            };
        }
    };
    @Override public IBinder onBind(Intent intent) { return api; }
    @Override public void onDestroy() {
        if (home != null) home.close();
        if (platform != null) platform.close();
        if (core != null) core.close();
        listeners.kill();
        super.onDestroy();
    }
}
