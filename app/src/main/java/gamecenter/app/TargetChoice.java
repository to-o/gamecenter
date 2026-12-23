package gamecenter.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.util.AtomicFile;
import gamecenter.core.PeanutTarget;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** UI writes; the daemon pins the value once at construction. This file has no control/START semantics. */
final class TargetChoice {
    private final AtomicFile file;
    TargetChoice(Context c){
        file=new AtomicFile(new File(c.createDeviceProtectedStorageContext().getFilesDir(),"peanut-target"));
    }
    PeanutTarget read(){
        try { return PeanutTarget.parse(new String(file.readFully(),StandardCharsets.US_ASCII)); }
        catch(FileNotFoundException e){return definitelyMissing()?PeanutTarget.STABLE:null;}
        catch(IOException|RuntimeException e){return null;}
    }
    private boolean definitelyMissing(){
        String base=file.getBaseFile().getPath();
        for(String path:new String[]{base,base+".bak",base+".new"}){
            try{android.system.Os.lstat(path);return false;}
            catch(android.system.ErrnoException e){if(e.errno!=android.system.OsConstants.ENOENT)return false;}
            catch(RuntimeException e){return false;}
        }
        return true;
    }
    void write(PeanutTarget target) throws IOException {
        FileOutputStream out=file.startWrite();
        try {out.write(target.pkg.getBytes(StandardCharsets.US_ASCII));file.finishWrite(out);}
        catch(IOException|RuntimeException e){file.failWrite(out);throw e;}
        if(read()!=target)throw new IOException("target preference not confirmed");
    }
    static String installed(Context c,PeanutTarget target){
        if(target==null)return null;
        PackageManager pm=c.getPackageManager();
        try{
            Intent i=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(new ComponentName(target.pkg,PeanutTarget.LIBRARY_CLASS));
            var r=pm.resolveActivity(i,0);
            if(r==null||r.activityInfo==null||!r.activityInfo.enabled||!r.activityInfo.exported
                    ||!r.activityInfo.applicationInfo.enabled||!target.pkg.equals(r.activityInfo.packageName)
                    ||!PeanutTarget.LIBRARY_CLASS.equals(r.activityInfo.name))return null;
            String v=pm.getPackageInfo(target.pkg,0).versionName;
            return v==null?"":v;
        }catch(PackageManager.NameNotFoundException|RuntimeException e){return null;}
    }
}
