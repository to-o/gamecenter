package gamecenter.app;

import android.content.Context;
import android.util.AtomicFile;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** Upgrade warning only. A 0.5.x intent cannot prove ownership of a system association. */
final class LegacyRouteNotice {
    private static final int MAX_BYTES=64*1024;
    private final AtomicFile file;
    LegacyRouteNotice(Context context) {
        file=new AtomicFile(new File(context.createDeviceProtectedStorageContext().getFilesDir(),"input-route-journal.json"));
    }
    private static String bootId() throws IOException {
        try (BufferedReader r=new BufferedReader(new FileReader("/proc/sys/kernel/random/boot_id"))) {
            String id=r.readLine();
            if(id==null||!id.matches("[0-9a-fA-F-]{36}"))throw new IOException("invalid boot identity");
            return id;
        }
    }
    boolean pending() throws Exception {
        byte[] bytes;
        try(FileInputStream in=file.openRead()) {
            bytes=in.readNBytes(MAX_BYTES+1);
            if(bytes.length>MAX_BYTES)throw new IOException("route journal too large");
        } catch(FileNotFoundException e) {
            File base=file.getBaseFile();
            if(base.exists()||new File(base.getPath()+".bak").exists()
                ||new File(base.getPath()+".new").exists())throw e;
            return false;
        }
        JSONObject root=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
        if(root.getInt("version")!=1)throw new IOException("route journal version");
        String savedBoot=root.getString("boot");
        if(!savedBoot.matches("[0-9a-fA-F-]{36}"))throw new IOException("invalid stored boot identity");
        if(!bootId().equals(savedBoot))return false; // Old runtime map is not adopted.
        return root.getJSONObject("entries").length() > 0;
    }
}
