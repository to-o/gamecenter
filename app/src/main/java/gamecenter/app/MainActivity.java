package gamecenter.app;

import android.app.Activity;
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
    private boolean requested, destroyed, busy;
    private long generation;
    private TextView output;
    private Button connect, refresh, stop, autostart, repair, restart;
    private enum Request { START, STATUS, REPAIR, RESTART }
    private Intent daemonIntent() {
        return new Intent(this, GameCenterRootService.class)
            .addCategory(RootService.CATEGORY_DAEMON_MODE);
    }
    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (destroyed || !requested) return;
            remote = IRootControl.Stub.asInterface(binder);
            generation++;
            busy = false;
            renderButtons();
            query(Request.START);
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            if(destroyed)return;
            remote = null;
            busy = false;
            requested = false;
            generation++;
            output.setText("Root 服务连接已断开；可手动重新连接。");
            renderButtons();
        }
    };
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
        repair = button(layout, "重新检查外屏与手柄", v -> query(Request.REPAIR));
        restart = button(layout, "重启核心调度（不重启进程）", v -> query(Request.RESTART));
        stop = button(layout, "停止 Root 服务", v -> stop());
        autostart = button(layout, "开机自启", v -> toggleAuto());
        output = new TextView(this);
        output.setTextSize(16);
        output.setText("只读验证版。连接需用户授权 Root；不会修改 HDMI 或手柄绑定。");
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
        connect.setEnabled(!requested && !busy);
        refresh.setEnabled(remote != null && !busy);
        repair.setEnabled(remote != null && !busy);
        restart.setEnabled(remote != null && !busy);
        StartupPolicy.Value policy = new StartupPolicy(this).read();
        stop.setEnabled(!busy && (remote != null || requested || policy.run()));
        autostart.setText(policy.auto() ? "关闭开机自启" : "启用开机自启");
        autostart.setEnabled(!busy && (policy.auto() || remote != null));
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
        if (requested) return;
        if (!persist(new StartupPolicy(this).read().auto(), true)) return;
        requested = true;
        generation++;
        long attempt = generation;
        output.setText("等待 Root 授权和 Binder 连接……");
        renderButtons();
        try {
            RootService.bind(daemonIntent(), connection);
        } catch (RuntimeException e) {
            requested = false;
            output.setText("连接失败：" + e.getClass().getSimpleName());
            renderButtons();
            return;
        }
        output.postDelayed(() -> {
            if (!destroyed && attempt == generation && remote == null) {
                output.setText("连接尚未完成。检查 Magisk Root 授权；若仍失败，关闭并重新打开界面。");
            }
        }, 15000);
    }
    private void query(Request request) {
        IRootControl service = remote;
        if (service == null || busy) return;
        busy = true;
        long attempt = generation;
        renderButtons();
        worker.execute(() -> {
            String result;
            try {
                Bundle b = switch(request) {
                    case START -> service.startDiagnostics();
                    case STATUS -> service.getDiagnostics();
                    case REPAIR -> service.repairDiagnostics();
                    case RESTART -> service.restartDiagnostics();
                };
                if (b.containsKey("error")) result = "调用失败：" + b.getString("error");
                else result = "Root UID: " + b.getInt("rootUid", -1)
                    + "\nPID: " + b.getInt("pid", -1)
                    + "\n状态: " + b.getString("state")
                    + "\n说明: " + b.getString("reason")
                    + "\n用户解锁: " + b.getString("userUnlocked")
                    + "\nHDMI: " + b.getString("hdmi", "unknown")
                    + "\n路由: " + b.getString("route", "unknown")
                    + "\n前台: " + b.getString("frontend", "unknown")
                    + "\n焦点: " + b.getString("focus", "unknown")
                    + "\n待执行: " + b.getString("pending", "NONE")
                    + "\n本进程绑定记录: " + b.getInt("ownedRoutes", 0)
                    + "\n待人工核对记录: " + b.getInt("unresolvedRoutes", -1)
                    + "\n\n显示器（枚举，不代表已绑定）\n" + b.getString("displays")
                    + "\n手柄（枚举，不代表可操作）\n" + b.getString("gamepads");
            } catch (Exception e) { result = "IPC 失败：" + e.getClass().getSimpleName(); }
            String message = result;
            runOnUiThread(() -> {
                if (destroyed || attempt != generation) return;
                busy = false;
                output.setText(message);
                renderButtons();
            });
        });
    }
    private void stop() {
        if (busy) return;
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
                    if(confirmed) finishStop();
                    else {output.setText("停止调度或清理未确认，保留服务连接以便恢复。");renderButtons();}
                });
            });
            return;
        }
        // Offline stop only persists intent, not an unverified process termination.
        output.setText("已保存停止意图；服务未连接，无法确认进程状态。");
        renderButtons();
    }
    private void finishStop() {
        generation++;
        remote = null;
        busy = false;
        try {
            RootService.stop(daemonIntent());
            if (requested) RootService.unbind(connection);
            output.setText("已提交停止请求；进程退出需进一步验证。");
        } catch (RuntimeException e) {
            output.setText("停止请求异常：" + e.getClass().getSimpleName());
        } finally { requested = false; renderButtons(); }
    }
    @Override public void onDestroy() {
        destroyed = true;
        generation++;
        if (requested) {
            try { RootService.unbind(connection); } catch (RuntimeException ignored) {}
        }
        worker.shutdownNow();
        super.onDestroy();
    }
}
