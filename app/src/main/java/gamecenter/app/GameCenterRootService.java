package gamecenter.app;

import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import com.topjohnwu.superuser.ipc.RootService;
import gamecenter.core.CoreService;
import java.util.concurrent.TimeUnit;

public final class GameCenterRootService extends RootService {
    private CoreService core;
    private DiagnosticPlatform platform;
    private HomeObserver home;
    private int allowedUid = -1;

    @Override public void onCreate() {
        super.onCreate();
        if (Process.myUid() != 0) throw new SecurityException("Root host requires UID 0");
        allowedUid = getApplicationInfo().uid;
        if (allowedUid < 10000) throw new SecurityException("Invalid client application UID");
        platform = new DiagnosticPlatform(this);
        core = new CoreService(platform);
        home = new HomeObserver(core::onExternalHome);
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
            if ((command == CoreService.Command.START || command == CoreService.Command.RESTART) && !new StartupPolicy(this).read().run()) {
                command = CoreService.Command.STOP;
            }
            if (command == CoreService.Command.STOP || command == CoreService.Command.RECOVER_INPUT) home.close();
            if (command == CoreService.Command.STATUS && refresh) core.onObservationChanged();
            CoreService.Status state = core.submit(command).get(16, TimeUnit.SECONDS);
            if ((command == CoreService.Command.START || command == CoreService.Command.RESTART || command == CoreService.Command.REPAIR || command == CoreService.Command.REPAIR_ENV)
                && state.lifecycle()==CoreService.Lifecycle.RUNNING && new StartupPolicy(this).read().run()) home.start();
            if(state.lifecycle()!=CoreService.Lifecycle.RUNNING)home.close();
            Bundle b = platform.diagnostics();
            b.putInt("pid",Process.myPid());b.putInt("rootUid",Process.myUid());
            b.putString("lifecycle",state.lifecycle().name());
            b.putBoolean("homeObserver",home.running());
            b.putString("state", state.state().name());
            b.putString("reason", state.reason());
            b.putString("pending", state.pending().name());
            b.putString("logs",core.recentLog());
            return b;
        } catch (Exception e) {
            Bundle b = new Bundle();
            b.putString("error", e.getClass().getSimpleName());
            return b;
        } finally { Binder.restoreCallingIdentity(token); }
    }
    private final IRootControl.Stub api = new IRootControl.Stub() {
        @Override public Bundle getDiagnostics() { return query(CoreService.Command.STATUS); }
        @Override public Bundle startDiagnostics() { return query(CoreService.Command.START); }
        @Override public Bundle stopDiagnostics() { return query(CoreService.Command.STOP); }
        @Override public Bundle restartDiagnostics() { return query(CoreService.Command.RESTART); }
        @Override public Bundle repairDiagnostics() { return query(CoreService.Command.REPAIR); }
        @Override public Bundle recoverInputIntent() { return query(CoreService.Command.RECOVER_INPUT); }
        @Override public Bundle getCachedDiagnostics() { return query(CoreService.Command.STATUS,false); }
        @Override public Bundle repairEnvironment() { return query(CoreService.Command.REPAIR_ENV); }
    };
    @Override public IBinder onBind(Intent intent) { return api; }
    @Override public void onDestroy() {
        if (home != null) home.close();
        if (platform != null) platform.close();
        if (core != null) core.close();
        super.onDestroy();
    }
}
