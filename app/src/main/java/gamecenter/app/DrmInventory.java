package gamecenter.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Read-only connector inventory. Sysfs mode names do not contain refresh/DRM flags.
 * Never infer a Qualcomm selector from a mode list index.
 */
final class DrmInventory {
    record Connector(String name,String edidSha256,List<String> resolutions) {}
    private static byte[] read(File file,int max) throws IOException {
        try(InputStream in=new FileInputStream(file)){
            byte[] b=in.readNBytes(max+1);if(b.length>max)throw new IOException("DRM data limit");return b;
        }
    }
    static Connector connected() throws Exception {
        File[] dirs=new File("/sys/class/drm").listFiles((d,name)->name.matches("card[0-9]+-(DP|HDMI-A)-[0-9]+"));
        if(dirs==null)return null;
        Connector found=null;
        for(File dir:dirs){
            String state=new String(read(new File(dir,"status"),64),StandardCharsets.US_ASCII).trim();
            if(!state.equals("connected"))continue;
            if(found!=null)return null;
            byte[] edid=read(new File(dir,"edid"),4096);
            if(edid.length<128||edid.length%128!=0)return null;
            byte[] signature={(byte)0x00,(byte)0xff,(byte)0xff,(byte)0xff,(byte)0xff,(byte)0xff,(byte)0xff,(byte)0x00};
            for(int i=0;i<signature.length;i++)if(edid[i]!=signature[i])return null;
            for(int i=0;i<edid.length;i+=128){int sum=0;for(int j=i;j<i+128;j++)sum+=edid[j]&255;if((sum&255)!=0)return null;}
            if((edid[126]&255)+1!=edid.length/128)return null;
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(edid);
            StringBuilder hex=new StringBuilder();
            for(byte b:digest)hex.append(String.format(Locale.ROOT,"%02x",b&255));
            Set<String> modes=new LinkedHashSet<>();
            for(String m:new String(read(new File(dir,"modes"),16384),StandardCharsets.US_ASCII).split("\\R"))
                if(gamecenter.core.ResourceValue.validSize(m.trim()))modes.add(m.trim());
            found=new Connector(dir.getName(),hex.toString(),List.copyOf(modes));
        }
        return found;
    }
}
