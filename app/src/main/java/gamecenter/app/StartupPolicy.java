package gamecenter.app;

import android.content.Context;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/** Manual run authorization only; never a boot or automatic start trigger. */
final class StartupPolicy {
    record Value(boolean run) {}
    private final AtomicFile file;

    StartupPolicy(Context context) {
        file = new AtomicFile(new File(context.createDeviceProtectedStorageContext()
            .getFilesDir(), "startup-policy"));
    }
    Value read() {
        try {
            String s = new String(file.readFully(), StandardCharsets.US_ASCII);
            return new Value(gamecenter.core.ManualRunIntent.allowed(s));
        } catch (Exception e) { return new Value(false); }
    }
    void write(Value value) throws java.io.IOException {
        String s = gamecenter.core.ManualRunIntent.encode(value.run());
        FileOutputStream out = file.startWrite();
        try {
            out.write(s.getBytes(StandardCharsets.US_ASCII));
            file.finishWrite(out);
        } catch (java.io.IOException | RuntimeException e) {
            file.failWrite(out);
            throw e;
        }
    }
}
