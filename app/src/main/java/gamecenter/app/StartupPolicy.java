package gamecenter.app;

import android.content.Context;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/** Device-protected, atomically persisted user intent. Missing/corrupt means disabled. */
final class StartupPolicy {
    record Value(boolean auto, boolean run) {}
    private final AtomicFile file;

    StartupPolicy(Context context) {
        file = new AtomicFile(new File(context.createDeviceProtectedStorageContext()
            .getFilesDir(), "startup-policy"));
    }
    Value read() {
        try {
            String s = new String(file.readFully(), StandardCharsets.US_ASCII);
            return switch (s) {
                case "AUTO_RUN\n" -> new Value(true, true);
                case "AUTO_STOP\n" -> new Value(true, false);
                case "MANUAL_RUN\n" -> new Value(false, true);
                case "MANUAL_STOP\n" -> new Value(false, false);
                default -> new Value(false, false);
            };
        } catch (Exception e) { return new Value(false, false); }
    }
    void write(Value value) throws java.io.IOException {
        String s = (value.auto() ? "AUTO" : "MANUAL") + (value.run() ? "_RUN\n" : "_STOP\n");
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
