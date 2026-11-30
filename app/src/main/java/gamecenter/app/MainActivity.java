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
    private Button connect, refresh, stop, autostart, repair, restart, trial, recover;
    private enum Request { START, STATUS, REPAIR, RESTART, RECOVER_INPUT }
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
            if(!restartPending) output.setText("Root 服务连接已断开；可手动重新连接。");
            renderButtons();
        }
    }; }
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        ScrollView scroll = new ScrollView(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(24 * getResources().getDisplayMetrics().density);
        layout.setPadding(pad, pad, pad, pad);
        TextView title = new TextView(this);
        title.setText("GameCenter · Root 服务诊断");
        title.setTextSize(24);
        layout.addView(title);
        connect = button(layout, "连接 / 启动 Root 服务", v -> connect());
        refresh = button(layout, "刷新设备状态", v -> query(Request.STATUS));
        repair = button(layout, "退出管理界面并重新检查外屏与手柄", v -> repairAfterHandoff());
        restart = button(layout, "重启 Root 服务进程", v -> stopForRestart(true));
        stop = button(layout, "停止 Root 服务", v -> stop());
        autostart = button(layout, "开机自启", v -> toggleAuto());
        recover = button(layout, "人工恢复遗留手柄绑定", v -> recoverInput());
        recover.setVisibility(BuildConfig.TRIAL_WRITES ? View.VISIBLE : View.GONE);
        trial = button(layout, "系统操作试验模式", v -> toggleTrial());
        trial.setVisibility(BuildConfig.TRIAL_WRITES ? View.VISIBLE : View.GONE);
        output = new TextView(this);
        output.setTextSize(16);
        output.setTextIsSelectable(true);
        output.setText(BuildConfig.TRIAL_WRITES ? "试验版默认只读；必须明确启用系统操作。" : "只读验证版。连接需用户授权 Root；不会修改 HDMI 或手柄绑定。");
        layout.addView(output);
        scroll.addView(layout);
        setContentView(scroll);
        renderButtons();
    }
    private Button button(LinearLayout layout, String label, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(label);
        b.setOnClickListener(listener);
        layout.addView(b, new LinearLayout.LayoutParams(-1, -2));
        return b;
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
                output.setText("Root 连接超时。请通过 scrcpy 查看内屏 Magisk 授权，再点击连接重试。");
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
        if (service == null || busy) return;
        busy = true;
        long attempt = generation;
        renderButtons();
        worker.execute(() -> {
            String result;
            int observedPid=-1;
            try {
                Bundle b = switch(request) {
                    case START -> service.startDiagnostics();
                    case STATUS -> service.getDiagnostics();
                    case REPAIR -> service.repairDiagnostics();
                    case RESTART -> service.restartDiagnostics();
                    case RECOVER_INPUT -> service.recoverInputIntent();
                };
                observedPid=b.getInt("pid",-1);
                if (b.containsKey("error")) result = "调用失败：" + b.getString("error");
                else result = "Root UID: " + b.getInt("rootUid", -1)
                    + "\nPID: " + b.getInt("pid", -1)
                    + "\n运行模式: " + (b.getBoolean("readOnly",true)?"只读":"试验写入")
                    + "\n状态: " + b.getString("state")
                    + "\n说明: " + b.getString("reason")
                    + "\n用户解锁: " + b.getString("userUnlocked")
                    + "\nHDMI: " + b.getString("hdmi", "unknown")
                    + "\n检测异常: " + b.getString("observationError", "无")
                    + "\n路由: " + b.getString("route", "unknown")
                    + "\n前台: " + b.getString("frontend", "unknown")
                    + "\n焦点: " + b.getString("focus", "unknown")
                    + "\n待执行: " + b.getString("pending", "NONE")
                    + "\nHome 事件源: " + (b.getBoolean("homeObserver")?"运行中":"未运行")
                    + "\n本进程绑定记录: " + b.getInt("ownedRoutes", 0)
                    + "\n待人工核对记录: " + b.getInt("unresolvedRoutes", -1)
                    + "\n\n显示器（枚举，不代表已绑定）\n" + b.getString("displays")
                    + "\n手柄（枚举，不代表可操作）\n" + b.getString("gamepads")
                    + "\n\n本次服务运行日志（最多80条）\n" + b.getString("logs","");
            } catch (Exception e) { result = "IPC 失败：" + e.getClass().getSimpleName(); }
            String message = result;
            int pid=observedPid;
            runOnUiThread(() -> {
                if (destroyed || attempt != generation) return;
                busy = false;
                lastPid=pid;
                if(restartingPid>0 && pid>0) {
                    output.setText((pid!=restartingPid?"进程 PID 已变化，需实机验收完整重启":"进程 PID 未变化，重启未确认")+"\n"+message);
                    restartingPid=-1;
                } else output.setText(message);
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
    @Override public void onDestroy() {
        destroyed = true;
        generation++;
        clearRestartWait();
        releaseBinding();
        worker.shutdownNow();
        super.onDestroy();
    }
}
