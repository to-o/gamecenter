package gamecenter.app;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.os.Bundle;
import android.os.Process;
import android.os.UserManager;
import android.view.Display;
import android.view.InputDevice;
import gamecenter.core.CorePolicy;
import gamecenter.core.CoreService;

final class DiagnosticPlatform implements CoreService.Platform {
    private final Context context;
    DiagnosticPlatform(Context context) { this.context = context; }

    Bundle diagnostics() {
        Bundle b = new Bundle();
        b.putInt("rootUid", Process.myUid());
        b.putInt("pid", Process.myPid());
        try {
            UserManager um = context.getSystemService(UserManager.class);
            b.putString("userUnlocked", um == null ? "unknown" : String.valueOf(um.isUserUnlocked()));
        } catch (RuntimeException e) { b.putString("userUnlocked", "unknown"); }
        try {
            DisplayManager dm = context.getSystemService(DisplayManager.class);
            if (dm == null) throw new IllegalStateException("display service absent");
            StringBuilder result = new StringBuilder();
            for (Display d : dm.getDisplays()) {
                Display.Mode mode = d.getMode();
                result.append("Display ").append(d.getDisplayId()).append(": ")
                    .append(d.getName()).append(" / ")
                    .append(mode.getPhysicalWidth()).append("x").append(mode.getPhysicalHeight())
                    .append("\n");
            }
            b.putString("displays", result.toString());
        } catch (RuntimeException e) { b.putString("displays", "unknown"); }
        try {
            InputManager im = context.getSystemService(InputManager.class);
            if (im == null) throw new IllegalStateException("input service absent");
            StringBuilder result = new StringBuilder();
            for (int id : im.getInputDeviceIds()) {
                InputDevice d = im.getInputDevice(id);
                if (d == null || d.isVirtual() || !d.isExternal()) continue;
                int source = d.getSources();
                if ((source & InputDevice.SOURCE_GAMEPAD) != InputDevice.SOURCE_GAMEPAD
                    && (source & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK) continue;
                result.append(d.getName()).append(" (id ").append(id).append(")\n");
            }
            b.putString("gamepads", result.length() == 0 ? "none visible" : result.toString());
        } catch (RuntimeException e) { b.putString("gamepads", "unknown"); }
        return b;
    }

    @Override public CorePolicy.Snapshot observe() {
        Bundle b = diagnostics();
        // Read-only probe: public enumeration cannot prove physical identity,
        // foreground, input association or boot readiness. Fail closed.
        return new CorePolicy.Snapshot(false, "true".equals(b.getString("userUnlocked")),
            Process.myUid() == 0, false, null, CorePolicy.Frontend.UNKNOWN,
            CorePolicy.Input.UNKNOWN, false, false);
    }
    @Override public void perform(CorePolicy.Action action, CorePolicy.Snapshot expected) {
        throw new UnsupportedOperationException("read-only diagnostic build");
    }
}
