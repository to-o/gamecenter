package gamecenter.app;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.IBinder;
import android.widget.Button;
import android.widget.TextView;
import com.topjohnwu.superuser.ipc.RootService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private IRootControl remote;
    private ServiceConnection binding;
    private int lastPid=-1;
    private int restartingPid=-1;
    private boolean restartPending;
    private IBinder restartBinder;
    private IBinder.DeathRecipient restartDeath;
    private boolean requested, destroyed, busy, stopOnly, confirmedStopped;
    private long generation;
    private TextView output;
    private ControlCenterView dashboard;
    private Button connect, refresh, stop, library, restart;
    private enum Request { START, STATUS, CACHED, OPEN_LIBRARY }
    private final android.os.Handler uiHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean visible, cacheInFlight;
    private Bundle lastSnapshot;
    private boolean statusDirty,compatible,awaitingLibrary;
    private final Runnable refreshEvent=()->{
        if(!visible||destroyed||remote==null||!compatible)return;
        if(busy||restartPending||cacheInFlight){statusDirty=true;return;}
        statusDirty=false;
        query(Request.CACHED);
    };
    private final IStatusListener listener=new IStatusListener.Stub(){
        @Override public void onStatusChanged(){
            uiHandler.post(()->requestCached());
        }
    };
    private void requestCached(){
        if(!visible||destroyed||remote==null||!compatible)return;
        statusDirty=true;
        if(!uiHandler.hasCallbacks(refreshEvent))uiHandler.postDelayed(refreshEvent,150);
    }
    private void listen(IRootControl service,boolean enabled){
        if(service==null||!compatible)return;
        worker.execute(()->{
            try{service.setStatusListener(listener,enabled);}catch(Exception ignored){}
            if(enabled)uiHandler.post(()->{if(remote==service)requestCached();});
        });
    }
    private Intent daemonIntent() {
        return new Intent(this, GameCenterRootService.class)
            .addCategory(RootService.CATEGORY_DAEMON_MODE);
    }
    private ServiceConnection newConnection() { return new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (destroyed || !requested || binding!=this) return;
            remote = IRootControl.Stub.asInterface(binder);
            generation++;
            busy = false;compatible=false;
            renderButtons();
            if(stopOnly){stopOnly=false;stopForRestart(false);}else handshake();
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            if(destroyed||binding!=this)return;
            remote = null;compatible=false;
            busy = false;
            requested = false;
            stopOnly=false;
            generation++;
            lastSnapshot=null;statusDirty=false;
            uiHandler.removeCallbacks(refreshEvent);
            if(!restartPending) output.setText("Root 服务连接已断开；可手动重新连接。");
            renderButtons();
        }
    }; }
    /** Old daemons understand getStatus(false). Do not send new methods or START before handshake. */
    private void handshake(){
        IRootControl service=remote;
        if(service==null)return;
        busy=true;renderButtons();
        long attempt=generation;
        worker.execute(()->{
            Bundle b=null;
            try{b=service.getStatus(false);}catch(Exception ignored){}
            Bundle result=b;
            runOnUiThread(()->{
                if(destroyed||generation!=attempt||remote!=service)return;
                busy=false;
                lastPid=result==null?-1:result.getInt("pid",-1);
                compatible=CoreIdentity.matches(result);
                lastSnapshot=result==null?null:new Bundle(result);
                if(lastSnapshot!=null)lastSnapshot.putBoolean("versionMismatch",!compatible);
                dashboard.snapshot(lastSnapshot);
                if(!compatible){
                    output.setText("核心版本不一致或无法确认；请点击重启（或停止后启动）。未发送 START。");
                    renderButtons();return;
                }
                if(!persist(true)){renderButtons();return;}
                if(visible)listen(remote,true);
                query(Request.START);
            });
        });
    }
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setDecorFitsSystemWindows(false);
        dashboard = new ControlCenterView(this);
        connect = dashboard.action("start", "启动", v -> connect());
        refresh = dashboard.action("refresh", "刷新设备状态", v -> query(Request.STATUS));
        library = dashboard.action("library", "在电视打开花生", v -> query(Request.OPEN_LIBRARY));
        restart = dashboard.action("restart", "重启", v -> stopForRestart(true));
        stop = dashboard.action("stop", "停止并恢复输出", v -> stop());
        output = dashboard.message();
        output.setText("请手动启动或连接核心服务；打开 App 不会启动服务。");
        setContentView(dashboard);
        dashboard.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets safe=insets.getInsets(android.view.WindowInsets.Type.systemBars()
                | android.view.WindowInsets.Type.displayCutout());
            dashboard.safeInsets(safe);
            return insets;
        });
        dashboard.requestApplyInsets();
        renderButtons();
        dashboard.initialFocus();
    }
    private void renderButtons() {
        connect.setEnabled(!requested && !busy && !restartPending);
        refresh.setEnabled(remote != null && !busy && !restartPending);
        library.setEnabled(remote!=null && compatible && !busy && !restartPending && lastSnapshot!=null
            && lastSnapshot.getBoolean("hdmiKnown",false) && lastSnapshot.containsKey("physicalHdmi")
            && "EMPTY".equals(lastSnapshot.getString("frontend"))
            && "READY".equals(lastSnapshot.getString("state")));
        restart.setEnabled(remote != null && !busy && !restartPending && lastPid>0);
        stop.setEnabled(!busy && !restartPending);
        dashboard.connection(remote != null, busy || restartPending || (requested && remote == null), confirmedStopped);
        if(remote==null){lastSnapshot=null;awaitingLibrary=false;}
    }
    private boolean persist(boolean run) {
        try { new RunIntentStore(this).write(new RunIntentStore.Value(run)); return true; }
        catch (Exception e) { output.setText("启动策略保存失败，未执行操作。"); return false; }
    }
    private void connect() { bindCore(false); }
    private void bindCore(boolean stopping) {
        if (requested || restartPending) return;
        if (stopping && !persist(false)) return;
        stopOnly=stopping;confirmedStopped=false;
        requested = true;
        generation++;
        long attempt = generation;
        output.setText(stopping?"连接核心以完成停止及资源清理……":"等待 Root 授权和 Binder 连接……");
        renderButtons();
        try {
            releaseBinding();
            binding=newConnection();
            RootService.bind(daemonIntent(), binding);
        } catch (RuntimeException e) {
            requested = false;
            stopOnly=false;
            releaseBinding();
            persist(false);
            output.setText("连接失败：" + e.getClass().getSimpleName());
            renderButtons();
            return;
        }
        output.postDelayed(() -> {
            if (!destroyed && attempt == generation && remote == null) {
                // Retire this request and reject late callbacks; do not start an unattended core.
                generation++;
                requested=false;
                stopOnly=false;
                remote=null;
                releaseBinding();
                persist(false);
                output.setText("Root 连接超时。请在小外屏检查 Magisk 授权；若授权窗口不可见，需使用独立 ADB/scrcpy 恢复通道。");
                renderButtons();
            }
        }, 15000);
    }
    private void query(Request request) {
        IRootControl service = remote;
        long targetGeneration=lastSnapshot==null?-1:lastSnapshot.getLong("generation",-1);
        boolean passive=request==Request.CACHED;
        if (service == null || busy || (!compatible&&request!=Request.STATUS) || (passive&&cacheInFlight)) return;
        if(passive)cacheInFlight=true;else busy=true;
        long attempt = generation;
        if(!passive)renderButtons();
        worker.execute(() -> {
            String result;
            Bundle observed = null;
            int observedPid=-1;
            try {
                Bundle b = switch(request) {
                    case STATUS -> service.getStatus(compatible);
                    case CACHED -> service.getStatus(false);
                    case OPEN_LIBRARY -> service.execute("OPEN_LIBRARY",targetGeneration);
                    default -> service.execute(request.name(),-1);
                };
                if (b == null || b.containsKey("error")) {
                    result = "调用未确认：" + (b == null ? "无返回数据" : b.getString("error")
                        + (b.containsKey("taskId")?" · 任务 "+b.getLong("taskId")+" / "+b.getString("taskState","UNKNOWN"):""));
                } else {
                    observed=b;
                    observedPid=b.getInt("pid",-1);
                    result = request == Request.OPEN_LIBRARY
                        ? ("CONFIGURING".equals(b.getString("state")) ? "已请求启动，等待电视前台确认。" : "未确认启动，请检查外屏占用或已有花生任务。")
                        : "状态已读取 · " + b.getString("state","UNKNOWN");
                }
            } catch (Exception e) { result = "IPC 失败：" + e.getClass().getSimpleName(); }
            String message = result;
            Bundle snapshot=observed;
            int pid=observedPid;
            runOnUiThread(() -> {
                if(passive)cacheInFlight=false;
                if (destroyed || attempt != generation || (passive&&(!visible||busy))) {
                    if(!destroyed&&statusDirty)requestCached();
                    return;
                }
                if(!passive)busy = false;
                if(snapshot!=null){
                    if(pid>0)lastPid=pid;
                    lastSnapshot=new Bundle(snapshot);
                    if(lastSnapshot!=null)lastSnapshot.putBoolean("versionMismatch",!compatible);
                    dashboard.snapshot(lastSnapshot);
                }
                if(request==Request.OPEN_LIBRARY){
                    awaitingLibrary=snapshot!=null && "CONFIGURING".equals(snapshot.getString("state"));
                } else if(awaitingLibrary && snapshot!=null &&
                        !"CONFIGURING".equals(snapshot.getString("state")) && !"RECOVERING".equals(snapshot.getString("state"))) {
                    awaitingLibrary=false;
                    output.setText(switch(snapshot.getString("frontend","")){
                        case "LIBRARY" -> "已在电视前台检测到花生游戏库。";
                        case "GAME" -> "游戏在前台，不干预。";
                        default -> "未确认游戏库已打开。请检查电视和手机上的花生任务。";
                    });
                }
                if(restartingPid>0 && pid>0) {
                    output.setText((pid!=restartingPid?"已确认新 Root 进程":"进程 PID 未变化，重启未确认")+" · "+message);
                    restartingPid=-1;
                } else if(!compatible)output.setText("核心版本不一致；请重启或停止。");
                else if(!passive||snapshot==null)output.setText(message);
                if(!passive&&visible)android.widget.Toast.makeText(this,output.getText(),android.widget.Toast.LENGTH_SHORT).show();
                renderButtons();
                if(statusDirty)requestCached();
            });
        });
    }
    private void stop() { stopForRestart(false); }
    private void stopForRestart(boolean restartAfter) {
        if (busy || restartPending || (restartAfter && (remote==null||lastPid<=0))) return;
        if (!persist(false)) return;
        IRootControl service = remote;
        if (service != null) {
            busy = true; renderButtons();
            long attempt = generation;
            worker.execute(() -> {
                boolean clean = false;
                try { Bundle b = service.execute("STOP",-1); clean = "STOPPED".equals(b.getString("state")); }
                catch (Exception ignored) {}
                boolean confirmed = clean;
                runOnUiThread(() -> {
                    if(destroyed || attempt != generation)return;
                    busy = false;
                    if(confirmed) {
                        requestTermination(service.asBinder(),restartAfter);
                    }
                    else {output.setText("停止调度或清理未确认，保留服务连接以便恢复。");renderButtons();}
                });
            });
            return;
        }
        // Explicit Stop may bind an existing (or inert new) daemon solely for cleanup.
        // Never send START on this path.
        if(requested){stopOnly=true;output.setText("连接完成后执行停止；不会启动业务。");renderButtons();}
        else bindCore(true);
    }
    private void requestTermination(IBinder binder,boolean restartAfter) {
        int oldPid=lastPid;
        restartPending=true;
        restartBinder=binder;
        restartDeath=()->runOnUiThread(()->{
            if(destroyed||!restartPending||restartBinder!=binder)return;
            clearRestartWait();
            releaseBinding();
            requested=false;remote=null;busy=false;compatible=false;
            if(restartAfter){
                restartingPid=oldPid;
                connect();
            }else{
                lastPid=-1;lastSnapshot=null;confirmedStopped=true;
                dashboard.snapshot(null);
                output.setText("已确认 Root 服务退出，资源清理完成。");
                renderButtons();
            }
        });
        try {
            binder.linkToDeath(restartDeath,0);
            RootService.stop(daemonIntent());
            output.setText(restartAfter?"等待旧 Root 服务进程退出；退出后才重新启动。":"等待 Root 服务进程退出确认……");
            renderButtons();
            output.postDelayed(()->{
                if(!destroyed&&restartPending&&restartBinder==binder){
                    clearRestartWait();
                    generation++;releaseBinding();remote=null;requested=false;busy=false;stopOnly=false;
                    output.setText("Root 服务退出未确认，未重新启动；请手动连接检查。");
                    renderButtons();
                }
            },15000);
        } catch(Exception e) {
            clearRestartWait();
            output.setText("停止进程请求失败："+e.getClass().getSimpleName());
            renderButtons();
        }
    }
    private void clearRestartWait() {
        if(restartBinder!=null&&restartDeath!=null) {
            try {restartBinder.unlinkToDeath(restartDeath,0);}catch(RuntimeException ignored){}
        }
        restartBinder=null;restartDeath=null;restartPending=false;
    }
    private void releaseBinding() {
        ServiceConnection old=binding;
        binding=null;
        if(old!=null)try{RootService.unbind(old);}catch(RuntimeException ignored){}
    }
    @Override protected void onResume(){
        super.onResume();visible=true;
        if(remote!=null&&compatible)listen(remote,true);
    }
    @Override protected void onPause(){
        visible=false;statusDirty=false;uiHandler.removeCallbacks(refreshEvent);
        if(remote!=null)listen(remote,false);
        super.onPause();
    }
    @Override public void onDestroy() {
        destroyed = true;visible=false;uiHandler.removeCallbacksAndMessages(null);
        generation++;
        clearRestartWait();
        releaseBinding();
        // Let a queued listener unregister finish; callbacks are ignored after destruction.
        worker.shutdown();
        super.onDestroy();
    }
}
