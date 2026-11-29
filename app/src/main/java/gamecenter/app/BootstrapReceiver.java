package gamecenter.app;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.UserManager;
import android.util.Log;
import com.topjohnwu.superuser.ipc.RootService;

/** Non-exported receiver, invoked by the root Magisk boot entry, not ordinary apps. */
public final class BootstrapReceiver extends BroadcastReceiver {
    private static boolean inFlight;
    @Override public void onReceive(Context context, Intent intent) {
        if (! (context.getPackageName() + ".action.BOOT_START").equals(intent.getAction())) return;
        UserManager user = context.getSystemService(UserManager.class);
        StartupPolicy.Value policy = new StartupPolicy(context).read();
        if (inFlight || user == null || !user.isUserUnlocked() || !policy.auto() || !policy.run()) return;
        inFlight = true;
        PendingResult pending = goAsync();
        Context app = context.getApplicationContext();
        Handler handler = new Handler(Looper.getMainLooper());
        Intent daemon = new Intent(app, GameCenterRootService.class)
            .addCategory(RootService.CATEGORY_DAEMON_MODE);
        final class Attempt implements ServiceConnection {
            boolean finished;
            void finish() {
                if (finished) return;
                finished = true;
                inFlight = false;
                try { RootService.unbind(this); } catch (RuntimeException ignored) {}
                pending.finish();
            }
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                if (finished) {
                    try { RootService.unbind(this); } catch (RuntimeException ignored) {}
                    return;
                }
                // The host also checks persisted intent before starting core. No UI is opened.
                StartupPolicy.Value current = new StartupPolicy(app).read();
                if (!current.auto() || !current.run()) { finish(); return; }
                IRootControl remote = IRootControl.Stub.asInterface(binder);
                new Thread(() -> {
                    try { remote.startDiagnostics(); }
                    catch (Exception e) { Log.w("GameCenter", "bootstrap IPC failed"); }
                    finally { handler.post(this::finish); }
                }, "gamecenter-bootstrap").start();
            }
            @Override public void onServiceDisconnected(ComponentName name) { finish(); }
        }
        Attempt attempt = new Attempt();
        handler.postDelayed(attempt::finish, 8000);
        try { RootService.bind(daemon, attempt); }
        catch (RuntimeException e) { attempt.finish(); }
    }
}
