package gamecenter.app;

import android.content.Context;
import android.util.AtomicFile;
import gamecenter.core.InputRouter;
import gamecenter.core.SystemObservation;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Boot-scoped durable intent; only used by the single root core queue. */
final class AndroidRouteJournal implements InputRouter.Journal {
    private static final int MAX_BYTES=64*1024;
    private final AtomicFile file;
    AndroidRouteJournal(Context context) {
        file=new AtomicFile(new File(context.createDeviceProtectedStorageContext().getFilesDir(),"input-route-journal.json"));
    }
    private static String bootId() throws IOException {
        try (BufferedReader r=new BufferedReader(new FileReader("/proc/sys/kernel/random/boot_id"))) {
            String id=r.readLine();
            if(id==null||!id.matches("[0-9a-fA-F-]{36}"))throw new IOException("invalid boot identity");
            return id;
        }
    }
    @Override public Map<String,InputRouter.Entry> read() throws Exception {
        byte[] bytes;
        try(FileInputStream in=file.openRead()) {
            bytes=in.readNBytes(MAX_BYTES+1);
            if(bytes.length>MAX_BYTES)throw new IOException("route journal too large");
        } catch(FileNotFoundException e) {
            File base=file.getBaseFile();
            if(base.exists()||new File(base.getPath()+".bak").exists()
                ||new File(base.getPath()+".new").exists())throw e;
            return Map.of();
        }
        JSONObject root=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
        if(root.getInt("version")!=1)throw new IOException("route journal version");
        String savedBoot=root.getString("boot");
        if(!savedBoot.matches("[0-9a-fA-F-]{36}"))throw new IOException("invalid stored boot identity");
        if(!bootId().equals(savedBoot))return Map.of(); // Old runtime map is not adopted.
        JSONObject entries=root.getJSONObject("entries");
        if(entries.length()>16)throw new IOException("route journal entry limit");
        Map<String,InputRouter.Entry> out=new HashMap<>();
        Iterator<String> keys=entries.keys();
        while(keys.hasNext()) {
            String key=keys.next(); JSONObject row=entries.getJSONObject(key);
            String target=row.getString("target");
            if(key.isBlank()||key.length()>256||!SystemObservation.isPhysicalUniqueId(target)||target.length()>256)
                throw new IOException("invalid journal entry");
            out.put(key,new InputRouter.Entry(target,row.getBoolean("verified")));
        }
        return Map.copyOf(out);
    }
    private void save(Map<String,InputRouter.Entry> values) throws Exception {
        JSONObject entries=new JSONObject();
        for(var e:values.entrySet())entries.put(e.getKey(),new JSONObject()
            .put("target",e.getValue().target()).put("verified",e.getValue().verified()));
        byte[] bytes=new JSONObject().put("version",1).put("boot",bootId()).put("entries",entries)
            .toString().getBytes(StandardCharsets.UTF_8);
        if(values.size()>16||bytes.length>MAX_BYTES)throw new IOException("route journal limit");
        FileOutputStream stream=file.startWrite();
        try {stream.write(bytes);file.finishWrite(stream);}
        catch(Exception e){file.failWrite(stream);throw e;}
    }
    @Override public void put(String descriptor,InputRouter.Entry entry) throws Exception {
        Map<String,InputRouter.Entry> values=new HashMap<>(read());values.put(descriptor,entry);save(values);
    }
    @Override public void remove(String descriptor) throws Exception {
        Map<String,InputRouter.Entry> values=new HashMap<>(read());values.remove(descriptor);save(values);
    }
}
