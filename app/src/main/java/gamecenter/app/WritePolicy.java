package gamecenter.app;

import android.content.Context;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/** A trial-capable signed build still requires explicit local user opt-in. */
final class WritePolicy {
    private final AtomicFile file;
    WritePolicy(Context c) {
        file=new AtomicFile(new File(c.createDeviceProtectedStorageContext().getFilesDir(),"write-policy"));
    }
    boolean enabled() {
        if(!BuildConfig.TRIAL_WRITES)return false;
        try {return "ENABLED\n".equals(new String(file.readFully(),StandardCharsets.US_ASCII));}
        catch(Exception e){return false;}
    }
    void set(boolean enable) throws Exception {
        if(enable&&!BuildConfig.TRIAL_WRITES)throw new IllegalStateException("read-only build");
        FileOutputStream stream=file.startWrite();
        try{
            stream.write((enable?"ENABLED\n":"DISABLED\n").getBytes(StandardCharsets.US_ASCII));
            file.finishWrite(stream);
        }catch(Exception e){file.failWrite(stream);throw e;}
    }
}
