package gamecenter.app;

import android.os.Build;
import android.os.Process;
import android.util.AtomicFile;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** Qualcomm hotplug profile validated on SM-F7310/F7310ZCS7FZA1.
 * Reference: LibreDeX UserService and taowen/android-change-resolution (MIT).
 * No active modeset, global display preference, listener or periodic write.
 */
final class HdmiModeController {
    private static final String KEY="vendor.display.hdmi_cfg_idx";
    private static final String TARGET="1920:1080:60:5";
    // Validated Sony EDID; selector 5 was verified via DRM probe, not derived from a mode index.
    private static final String VALIDATED_EDID="bb5ea9c16dade56a95bd7b6579887d50f08bac7a6353a15b1018bb85b903f6e4";
    private final AtomicFile journal=new AtomicFile(new File("/data/adb/gamecenter-hdmi-mode.json"));
    private record Saved(String boot, String previous) {}

    private static boolean supported(){
        return Process.myUid()==0 && "SM-F7310".equals(Build.MODEL)
            && Build.VERSION.SDK_INT==36 && "F7310ZCS7FZA1".equals(Build.VERSION.INCREMENTAL);
    }
    private static String boot() throws IOException {
        try(BufferedReader r=new BufferedReader(new FileReader("/proc/sys/kernel/random/boot_id"))){
            String id=r.readLine();
            if(id==null||!id.matches("[0-9a-fA-F-]{36}"))throw new IOException("invalid boot");
            return id;
        }
    }
    private static String command(String... args) throws Exception {
        String[] cmd=new String[args.length+2];
        cmd[0]="/system/bin/timeout";cmd[1]="3";
        System.arraycopy(args,0,cmd,2,args.length);
        java.lang.Process p=new ProcessBuilder(cmd).redirectErrorStream(true).start();
        try(InputStream in=p.getInputStream()){
            byte[] data=in.readNBytes(256*1024+1);
            if(data.length>256*1024||p.waitFor()!=0)throw new IOException("property operation failed");
            return new String(data,StandardCharsets.UTF_8);
        }finally{p.destroyForcibly();}
    }
    private static String read() throws Exception {
        String prefix="["+KEY+"]: [";
        for(String line:command("/system/bin/getprop").split("\\R")){
            if(line.startsWith(prefix)&&line.endsWith("]"))return line.substring(prefix.length(),line.length()-1);
        }
        return null;
    }
    private Saved load() throws Exception {
        byte[] data;
        try(FileInputStream in=journal.openRead()){data=in.readNBytes(2049);}
        catch(FileNotFoundException e){
            File f=journal.getBaseFile();
            if(f.exists()||new File(f.getPath()+".bak").exists()||new File(f.getPath()+".new").exists())throw e;
            return null;
        }
        if(data.length>2048)throw new IOException("invalid journal size");
        JSONObject o=new JSONObject(new String(data,StandardCharsets.UTF_8));
        if(o.getInt("version")!=1)throw new IOException("invalid journal version");
        String savedBoot=o.getString("boot");
        if(!savedBoot.matches("[0-9a-fA-F-]{36}"))throw new IOException("invalid journal boot");
        String previous=o.isNull("previous")?null:o.getString("previous");
        if(previous!=null&&!previous.isEmpty())throw new IOException("invalid prior value");
        return new Saved(savedBoot,previous);
    }
    private void save(String previous) throws Exception {
        byte[] data=new JSONObject().put("version",1).put("boot",boot())
            .put("previous",previous==null?JSONObject.NULL:previous).toString().getBytes(StandardCharsets.UTF_8);
        FileOutputStream out=journal.startWrite();
        try{out.write(data);journal.finishWrite(out);}
        catch(Exception e){journal.failWrite(out);throw e;}
    }
    boolean prepare(boolean connected) throws Exception {
        if(!supported())return false;
        Saved saved=load();
        String current=read();
        // Preserve an already configured external value, but never claim its ownership.
        // Without a connected EDID we cannot verify a new television's selector.
        if(!connected)return TARGET.equals(current);
        var drm=DrmInventory.connected();
        if(drm==null||!VALIDATED_EDID.equals(drm.edidSha256())||!drm.resolutions().contains("1920x1080"))
            return false;
        if(saved!=null){
            if(!saved.boot().equals(boot())||!TARGET.equals(current))journal.delete();
            else return true;
        }
        if(TARGET.equals(current))return true; // external/manual setting: not ours
        if(current!=null&&!current.isEmpty())return false;
        save(current);
        if(!Objects.equals(current,read())){journal.delete();return false;}
        command("/system/bin/setprop",KEY,TARGET);
        return TARGET.equals(read());
    }
    boolean restore() throws Exception {
        if(Process.myUid()!=0)return false;
        Saved saved=load();
        if(saved==null)return true;
        if(!saved.boot().equals(boot())){journal.delete();return true;}
        if(!TARGET.equals(read())){journal.delete();return true;}
        if(saved.previous()==null){
            command("/product/bin/resetprop","--delete",KEY);
        }else{
            command("/system/bin/setprop",KEY,saved.previous());
        }
        if(!Objects.equals(saved.previous(),read()))return false;
        journal.delete();
        return true;
    }
}
