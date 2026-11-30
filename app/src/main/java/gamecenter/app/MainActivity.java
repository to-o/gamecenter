package gamecenter.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.IBinder;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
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
    private boolean requested, destroyed, busy;
    private long generation;
    private TextView output;
    private ControlCenterView dashboard;
    private Button connect, refresh, stop, autostart, repair, restart, trial, recover;
    private enum Request { START, STATUS, CACHED, REPAIR, REPAIR_ENV, RESTART, RECOVER_INPUT }
    private final android.os.Handler uiHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean visible, cacheInFlight;
    private Bundle lastSnapshot;
    private final Runnable refreshTick=new Runnable() {
        @Override public void run() {
            if(!visible||destroyed)return;
            if(remote!=null&&!busy&&!restartPending&&!cacheInFlight)query(Request.CACHED);
            uiHandler.postDelayed(this,3000);
        }
    };
    private Intent daemonIntent() {
        return new Intent(this, GameCenterRootService.class)
            .addCategory(RootService.CATEGORY_DAEMON_MODE);
    }
    private ServiceConnection newConnection() { return new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (destroyed || !requested || binding!=this) return;
            remote = IRootControl.Stub.asInterface(binder);
            generation++;
            busy = false;
            renderButtons();
            query(Request.START);
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            if(destroyed||binding!=this)return;
            remote = null;
            busy = false;
            requested = false;
            generation++;
            lastSnapshot=null;
            if(!restartPending) output.setText("Root 服务连接已断开；可手动重新连接。");
            renderButtons();
        }
    }; }
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        dashboard = new ControlCenterView(this);
        connect = dashboard.action("start", "启动", v -> connect());
        refresh = dashboard.action("refresh", "刷新设备状态", v -> query(Request.STATUS));
        repair = dashboard.action("repair", "一键修复外屏与手柄", v -> repairAfterHandoff());
        restart = dashboard.action("restart", "重启", v -> stopForRestart(true));
        stop = dashboard.action("stop", "停止", v -> stop());
        autostart = dashboard.action("auto", "开机自启", v -> toggleAuto());
        recover = dashboard.action("recover", "恢复遗留手柄绑定", v -> recoverInput());
        recover.setVisibility(BuildConfig.TRIAL_WRITES ? View.VISIBLE : View.GONE);
        trial = dashboard.action("trial", "系统操作试验模式", v -> toggleTrial());
        trial.setVisibility(BuildConfig.TRIAL_WRITES ? View.VISIBLE : View.GONE);
        output = dashboard.message();
        output.setText(BuildConfig.TRIAL_WRITES ? "试验版默认只读；必须明确启用系统操作。" : "只读验证版；不会修改 HDMI 或手柄绑定。");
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
        boolean enabled = new WritePolicy(this).enabled();
        trial.setText(enabled ? "关闭试验模式（先停止核心服务）" : "启用系统操作试验模式");
        trial.setEnabled(!requested && !busy && !restartPending && !new StartupPolicy(this).read().run());
        refresh.setEnabled(remote != null && !busy && !restartPending);
        repair.setEnabled(remote != null && !busy && !restartPending);
        recover.setEnabled(remote != null && !busy && !restartPending && enabled);
        restart.setEnabled(remote != null && !busy && !restartPending && lastPid>0);
        StartupPolicy.Value policy = new StartupPolicy(this).read();
        stop.setEnabled(!busy && !restartPending && (remote != null || requested || policy.run()));
        autostart.setText(policy.auto() ? "关闭开机自启" : "启用开机自启");
        autostart.setEnabled(!busy && !restartPending && (policy.auto() || remote != null));
        dashboard.connection(remote != null, busy || restartPending || (requested && remote == null), policy.auto(), policy.run(), enabled);
        if(remote==null)lastSnapshot=null;
    }
    private void recoverInput() {
        if(remote==null||busy||restartPending||!new WritePolicy(this).enabled())return;
        new AlertDialog.Builder(this).setTitle("人工恢复遗留绑定")
            .setMessage("先停止其他自动绑定组件并确认独立恢复通道可用。本操作停止核心调度，逐次处理一条遗留记录；若系统关联与历史意图完全一致，可能移除该关联。Android 无法证明归属。其他不同关联不会被删除。")
            .setNegativeButton("取消",null).setPositiveButton("确认恢复",(d,w)->{
                if(persist(new StartupPolicy(this).read().auto(),false))query(Request.RECOVER_INPUT);
            }).show();
    }
    private void toggleTrial() {
        if(requested||busy||restartPending||new StartupPolicy(this).read().run())return;
        WritePolicy policy=new WritePolicy(this);
        boolean enable=!policy.enabled();
        new AlertDialog.Builder(this).setTitle(enable?"启用试验模式？":"关闭试验模式？")
            .setMessage(enable?"仅在已验证 ADB/scrcpy 恢复通道、已停止其他自动路由写入者且确认可恢复时启用。此模式尚未通过真机验收，可能影响外屏输入。开启后由你手动启动服务。":"确认服务已退出、绑定已清理；关闭后仅执行只读诊断。")
            .setNegativeButton("取消",null).setPositiveButton("确认",(d,w)->{
                try{policy.set(enable);output.setText(enable?"已保存试验授权，手动启动后生效。":"已关闭试验模式。");}
                catch(Exception e){output.setText("保存试验配置失败。");}
                renderButtons();
            }).show();
    }
    private boolean persist(boolean auto, boolean run) {
        try { new StartupPolicy(this).write(new StartupPolicy.Value(auto, run)); return true; }
        catch (Exception e) { output.setText("启动策略保存失败，未执行操作。"); return false; }
    }
    private void toggleAuto() {
        StartupPolicy.Value policy = new StartupPolicy(this).read();
        if (persist(!policy.auto(), policy.run())) {
            output.setText(policy.auto() ? "已关闭开机自启。" : "已保存自启意图；需安装并验证 Magisk 启动模块。");
            renderButtons();
        }
    }
    private void connect() {
        if (requested || restartPending) return;
        if (!persist(new StartupPolicy(this).read().auto(), true)) return;
        requested = true;
        generation++;
        long attempt = generation;
        output.setText("等待 Root 授权和 Binder 连接……");
        renderButtons();
        try {
            releaseBinding();
            binding=newConnection();
            RootService.bind(daemonIntent(), binding);
        } catch (RuntimeException e) {
            requested = false;
            releaseBinding();
            persist(new StartupPolicy(this).read().auto(),false);
            output.setText("连接失败：" + e.getClass().getSimpleName());
            renderButtons();
            return;
        }
        output.postDelayed(() -> {
            if (!destroyed && attempt == generation && remote == null) {
                // Retire this request and reject late callbacks; do not start an unattended core.
                generation++;
                requested=false;
                remote=null;
                releaseBinding();
                persist(new StartupPolicy(this).read().auto(), false);
                output.setText("Root 连接超时。请在小外屏检查 Magisk 授权；若授权窗口不可见，需使用独立 ADB/scrcpy 恢复通道。");
                renderButtons();
            }
        }, 15000);
    }
    /** Explicit user action: remove our own management task from foreground before repair.
     * The core still revalidates the target and protects any unrelated foreground app.
     * No periodic checks, no global focus override, and no action after destruction.
     */
    private void repairAfterHandoff() {
        if(remote==null||busy||restartPending)return;
        // Only hand off our Activity if a confirmed HDMI observation identifies
        // this Activity's own display as the HDMI target. Never hide the cover UI.
        int own=getDisplay()==null?-1:getDisplay().getDisplayId();
        Bundle s=lastSnapshot;
        boolean onHdmi=false;
        if(s!=null&&s.getBoolean("hdmiKnown",false)&&own>=0){
            String hd=s.getString("hdmi","");
            try{onHdmi=!hd.isEmpty()&&Integer.parseInt(hd.split(" / ",2)[0])==own;}
            catch(RuntimeException ignored){}
        }
        if(!onHdmi){
            output.setText("正在重新检查 HDMI 与手柄；保留本机管理界面。");
            query(Request.REPAIR_ENV);
            return;
        }
        long attempt=generation;
        busy=true;renderButtons();
        output.setText("退出管理界面后重新检查外屏；其他应用不会被强制退出。");
        // When this is the only external task, One UI may keep it foreground.
        // Core permits launcher recovery only for a freshly verified sole management task.
        moveTaskToBack(true);
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(()->{
            if(destroyed||attempt!=generation||remote==null)return;
            busy=false;
            query(Request.REPAIR);
        },500);
    }
    private void query(Request request) {
        IRootControl service = remote;
        boolean passive=request==Request.CACHED;
        if (service == null || busy || (passive&&cacheInFlight)) return;
        if(passive)cacheInFlight=true;else busy=true;
        long attempt = generation;
        if(!passive)renderButtons();
        worker.execute(() -> {
            String result;
            Bundle observed = null;
            int observedPid=-1;
            try {
                Bundle b = switch(request) {
                    case START -> service.startDiagnostics();
                    case STATUS -> service.getDiagnostics();
                    case CACHED -> service.getCachedDiagnostics();
                    case REPAIR -> service.repairDiagnostics();
                    case REPAIR_ENV -> service.repairEnvironment();
                    case RESTART -> service.restartDiagnostics();
                    case RECOVER_INPUT -> service.recoverInputIntent();
                };
                if (b == null || b.containsKey("error")) {
                    result = "调用失败：" + (b == null ? "无返回数据" : b.getString("error"));
                } else {
                    observed=b;
                    observedPid=b.getInt("pid",-1);
                    result="状态已读取 · " + b.getString("state","UNKNOWN");
                }
            } catch (Exception e) { result = "IPC 失败：" + e.getClass().getSimpleName(); }
            String message = result;
            Bundle snapshot=observed;
            int pid=observedPid;
            runOnUiThread(() -> {
                if(passive)cacheInFlight=false;
                if (destroyed || attempt != generation || (passive&&(!visible||busy))) return;
                if(!passive)busy = false;
                lastPid=pid;
                lastSnapshot=snapshot==null?null:new Bundle(snapshot);
                dashboard.snapshot(snapshot);
                if(restartingPid>0 && pid>0) {
                    output.setText((pid!=restartingPid?"进程 PID 已变化，需实机验收完整重启":"进程 PID 未变化，重启未确认")+" · "+message);
                    restartingPid=-1;
                } else if(!passive||snapshot==null)output.setText(message);
                if(!passive&&visible)android.widget.Toast.makeText(this,output.getText(),android.widget.Toast.LENGTH_SHORT).show();
                renderButtons();
            });
        });
    }
    private void stop() { stopForRestart(false); }
    private void stopForRestart(boolean restartAfter) {
        if (busy || restartPending || (restartAfter && (remote==null||lastPid<=0))) return;
        if (!persist(new StartupPolicy(this).read().auto(), false)) return;
        IRootControl service = remote;
        if (service != null) {
            busy = true; renderButtons();
            long attempt = generation;
            worker.execute(() -> {
                boolean clean = false;
                try { Bundle b = service.stopDiagnostics(); clean = "STOPPED".equals(b.getString("state")); }
                catch (Exception ignored) {}
                boolean confirmed = clean;
                runOnUiThread(() -> {
                    if(destroyed || attempt != generation)return;
                    busy = false;
                    if(confirmed) {
                        if(restartAfter) requestRestart(service.asBinder());
                        else finishStop();
                    }
                    else {output.setText("停止调度或清理未确认，保留服务连接以便恢复。");renderButtons();}
                });
            });
            return;
        }
        // Offline stop only persists intent, not an unverified process termination.
        output.setText("已保存停止意图；服务未连接，无法确认进程状态。");
        renderButtons();
    }
    private void requestRestart(IBinder binder) {
        int oldPid=lastPid;
        restartPending=true;
        restartBinder=binder;
        restartDeath=()->runOnUiThread(()->{
            if(destroyed||!restartPending||restartBinder!=binder)return;
            clearRestartWait();
            releaseBinding();
            requested=false;remote=null;busy=false;
            restartingPid=oldPid;
            connect();
        });
        try {
            binder.linkToDeath(restartDeath,0);
            RootService.stop(daemonIntent());
            output.setText("等待旧 Root 服务进程退出；退出后才重新启动。");
            renderButtons();
            output.postDelayed(()->{
                if(!destroyed&&restartPending&&restartBinder==binder){
                    clearRestartWait();
                    output.setText("旧进程退出未确认，未重新启动。请检查连接后手动恢复。");
                    renderButtons();
                }
            },15000);
        } catch(Exception e) {
            clearRestartWait();
            output.setText("重启请求失败："+e.getClass().getSimpleName());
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
    private void finishStop() {
        generation++;
        remote = null;
        busy = false;
        try {
            RootService.stop(daemonIntent());
            releaseBinding();
            output.setText("已提交停止请求；进程退出需进一步验证。");
        } catch (RuntimeException e) {
            output.setText("停止请求异常：" + e.getClass().getSimpleName());
        } finally { requested = false; renderButtons(); }
    }
    @Override protected void onResume(){
        super.onResume();visible=true;
        uiHandler.removeCallbacks(refreshTick);uiHandler.postDelayed(refreshTick,3000);
    }
    @Override protected void onPause(){
        visible=false;uiHandler.removeCallbacks(refreshTick);super.onPause();
    }
    @Override public void onDestroy() {
        destroyed = true;visible=false;uiHandler.removeCallbacksAndMessages(null);
        generation++;
        clearRestartWait();
        releaseBinding();
        worker.shutdownNow();
        super.onDestroy();
    }
}
