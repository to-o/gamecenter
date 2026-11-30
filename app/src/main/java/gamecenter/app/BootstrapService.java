package gamecenter.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.UserManager;
import android.util.Log;
import com.topjohnwu.superuser.ipc.RootService;

/** Short-lived startup bridge in the normal app process; no resident supervisor. */
public final class BootstrapService extends Service {
    private static final String TAG = "GameCenterBoot";
    private static final String CHANNEL = "gamecenter_boot";
    private static final int NOTICE = 202603;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean requested;
    private volatile boolean finished;
    private ServiceConnection connection;
    private final Runnable bindTimeout = () -> finish("bind timeout");
    private final Runnable ipcTimeout = () -> finish("IPC timeout");

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (requested || finished) return START_NOT_STICKY;
        requested = true;
        // Return from this callback promptly so libsu's Binder broadcast can be delivered.
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL,
                "GameCenter startup", NotificationManager.IMPORTANCE_LOW));
            Notification notice = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("GameCenter")
                .setContentText("Starting game center service")
                .setOngoing(true).build();
            if (Build.VERSION.SDK_INT >= 34)
                startForeground(NOTICE, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE);
            else startForeground(NOTICE, notice);
        } catch (RuntimeException e) {
            finish("foreground start rejected: " + e.getClass().getSimpleName());
            return START_NOT_STICKY;
        }
        if (intent == null || !(getPackageName() + ".action.BOOT_START").equals(intent.getAction())
                || !allowed()) {
            finish("startup policy rejected");
            return START_NOT_STICKY;
        }
        Intent daemon = new Intent(this, GameCenterRootService.class)
            .addCategory(RootService.CATEGORY_DAEMON_MODE);
        connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                if (finished) { unbind(this); return; }
                handler.removeCallbacks(bindTimeout);
                if (!allowed()) { finish("startup policy changed"); return; }
                handler.postDelayed(ipcTimeout, 20000);
                IRootControl remote = IRootControl.Stub.asInterface(binder);
                new Thread(() -> {
                    String result;
                    try {
                        if (finished || !allowed()) result = "startup cancelled";
                        else {
                            Bundle b = remote.startDiagnostics();
                            String state = b == null ? null : b.getString("state");
                            result = state == null || "STOPPED".equals(state)
                                ? "core start not confirmed"
                                : "core START confirmed: " + state;
                        }
                    } catch (Exception e) {
                        result = "bootstrap IPC failed: " + e.getClass().getSimpleName();
                    }
                    String finalResult = result;
                    handler.post(() -> finish(finalResult));
                }, "gamecenter-bootstrap").start();
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                finish("root connection disconnected");
            }
            @Override public void onNullBinding(ComponentName name) {
                finish("null root binding");
            }
        };
        handler.postDelayed(bindTimeout, 15000);
        try { RootService.bind(daemon, connection); }
        catch (RuntimeException e) { finish("bind rejected: " + e.getClass().getSimpleName()); }
        return START_NOT_STICKY;
    }

    private boolean allowed() {
        UserManager user = getSystemService(UserManager.class);
        StartupPolicy.Value p = new StartupPolicy(this).read();
        return user != null && user.isUserUnlocked() && p.auto() && p.run();
    }

    private void unbind(ServiceConnection c) {
        if (c != null) try { RootService.unbind(c); } catch (RuntimeException ignored) {}
    }

    private void finish(String result) {
        if (finished) return;
        finished = true;
        handler.removeCallbacksAndMessages(null);
        Log.i(TAG, result);
        ServiceConnection c = connection;
        connection = null;
        unbind(c);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onTimeout(int startId) { finish("short service timeout"); }

    @Override public void onTimeout(int startId, int fgsType) { finish("foreground service timeout"); }

    @Override public void onDestroy() {
        if (!finished) {
            finished = true;
            handler.removeCallbacksAndMessages(null);
            unbind(connection);
            connection = null;
            Log.w(TAG, "bootstrap destroyed before confirmation");
        }
        super.onDestroy();
    }
}
