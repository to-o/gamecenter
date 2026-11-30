package gamecenter.app;

import android.content.Context;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/** Separate authorization for input routing, resolution and focus; launcher recovery is independent. */
final class AdvancedPolicy {
    private final AtomicFile file;
    AdvancedPolicy(Context c) {
        file=new AtomicFile(new File(c.createDeviceProtectedStorageContext().getFilesDir(),"advanced-action-policy"));
    }
    boolean enabled() {
        if(!BuildConfig.TRIAL_WRITES)return false;
        try {return "ENABLED\n".equals(new String(file.readFully(),StandardCharsets.US_ASCII));}
        catch(Exception e){return false;}
    }
    void set(boolean enable) throws Exception {
        if(enable&&!BuildConfig.TRIAL_WRITES)throw new IllegalStateException("advanced actions unavailable");
        FileOutputStream stream=file.startWrite();
        try{
            stream.write((enable?"ENABLED\n":"DISABLED\n").getBytes(StandardCharsets.US_ASCII));
            file.finishWrite(stream);
        }catch(Exception e){file.failWrite(stream);throw e;}
    }
}
