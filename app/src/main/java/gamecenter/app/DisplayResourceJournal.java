package gamecenter.app;

import android.os.Process;
import android.util.AtomicFile;
import gamecenter.core.CorePolicy;
import gamecenter.core.SystemObservation;
import gamecenter.core.ResourceValue;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/** Durable compare-before-write/restore for per-display preferences and logical overrides.
 * A matching value is not an ownership token: exclusive display configuration is required.
 * Explicit stop restores only a connected, freshly verified, non-game physical target.
 * Records survive reboot because Android may persist preferences/overrides.
 */
final class DisplayResourceJournal {
    enum Kind { PREFERRED, LOGICAL }
    interface Guard {void check() throws Exception;}
    private record Entry(String unique,Kind kind,String previous,String applied){}
    private final AtomicFile file=new AtomicFile(new File("/data/adb/gamecenter-display-resources.json"));
    private static String key(String unique,Kind kind){return unique+"|"+kind.name();}
    private Map<String,Entry> load() throws Exception {
        byte[] data;
        try(FileInputStream in=file.openRead()){data=in.readNBytes(16385);}
        catch(FileNotFoundException e){
            File base=file.getBaseFile();
            if(base.exists()||new File(base.getPath()+".bak").exists()||new File(base.getPath()+".new").exists())throw e;
            return new LinkedHashMap<>();
        }
        if(data.length>16384)throw new IOException("display resource journal too large");
        JSONObject root=new JSONObject(new String(data,StandardCharsets.UTF_8));
        if(root.getInt("version")!=1)throw new IOException("display resource journal version");
        JSONObject rows=root.getJSONObject("entries");
        if(rows.length()>16)throw new IOException("display resource journal limit");
        Map<String,Entry> out=new LinkedHashMap<>();
        var keys=rows.keys();
        while(keys.hasNext()){
            String k=keys.next();JSONObject o=rows.getJSONObject(k);
            String unique=o.getString("unique");Kind kind=Kind.valueOf(o.getString("kind"));
            String before=o.isNull("previous")?null:o.getString("previous");
            String applied=o.getString("applied");
            if(!SystemObservation.isPhysicalUniqueId(unique)||!k.equals(key(unique,kind))||!valid(kind,before)||!valid(kind,applied)||applied.isBlank())
                throw new IOException("invalid display resource");
            out.put(k,new Entry(unique,kind,before,applied));
        }
        return out;
    }
    private static boolean valid(Kind kind,String v){
        return v==null||(kind==Kind.PREFERRED?ResourceValue.validMode(v):ResourceValue.validSize(v));
    }
    private void save(Map<String,Entry> entries) throws Exception {
        if(entries.size()>16)throw new IOException("display resource journal limit");
        JSONObject rows=new JSONObject();
        for(var e:entries.entrySet()){
            Entry v=e.getValue();
            rows.put(e.getKey(),new JSONObject().put("unique",v.unique()).put("kind",v.kind().name())
                .put("previous",v.previous()==null?JSONObject.NULL:v.previous()).put("applied",v.applied()));
        }
        byte[] data=new JSONObject().put("version",1).put("entries",rows).toString().getBytes(StandardCharsets.UTF_8);
        if(data.length>16384)throw new IOException("display resource journal too large");
        FileOutputStream stream=file.startWrite();
        try{stream.write(data);file.finishWrite(stream);}catch(Exception e){file.failWrite(stream);throw e;}
    }
    int count() throws Exception{return load().size();}
    static String readValue(Kind kind,int id) throws Exception {
        String d=Integer.toString(id);
        if(kind==Kind.PREFERRED){
            return ResourceValue.preferredModeReadback(
                ExternalDisplayActions.run("/system/bin/cmd","display","get-user-preferred-display-mode",d));
        }
        String s=ExternalDisplayActions.run("/system/bin/wm","size","-d",d).trim();
        Matcher physical=Pattern.compile("(?m)^Physical size: ([0-9]+x[0-9]+)$").matcher(s);
        if(!physical.find()||!ResourceValue.validSize(physical.group(1)))throw new IOException("physical size unreadable");
        Matcher override=Pattern.compile("(?m)^Override size: ([0-9]+x[0-9]+)$").matcher(s);
        if(!override.find()){
            if(s.contains("Override size:"))throw new IOException("logical override unreadable");
            return null;
        }
        String v=override.group(1);
        if(!valid(kind,v))throw new IOException("logical override invalid");
        return v;
    }
    private static boolean same(Kind kind,String a,String b){
        return kind==Kind.PREFERRED?ResourceValue.sameMode(a,b):Objects.equals(a,b);
    }
    private static void write(Kind kind,int id,String value) throws Exception {
        if(!valid(kind,value)||Process.myUid()!=0)throw new SecurityException("invalid display resource");
        String d=Integer.toString(id);
        if(kind==Kind.LOGICAL){
            ExternalDisplayActions.run("/system/bin/wm","size",value==null?"reset":value,"-d",d);
        }else if(value==null){
            ExternalDisplayActions.run("/system/bin/cmd","display","clear-user-preferred-display-mode",d);
        }else{
            String[] v=value.split(" ");
            ExternalDisplayActions.run("/system/bin/cmd","display","set-user-preferred-display-mode",v[0],v[1],v[2],d);
        }
    }
    void apply(SystemObservation.Hdmi target,Kind kind,String before,String applied,Guard guard) throws Exception {
        if(Process.myUid()!=0||!valid(kind,before)||!valid(kind,applied)||applied==null)throw new SecurityException("invalid display mutation");
        guard.check();
        if(!same(kind,before,readValue(kind,target.id())))throw new IOException("display value changed");
        if(same(kind,before,applied))return; // existing value not owned
        var entries=load();String k=key(target.uniqueId(),kind);Entry old=entries.get(k);
        if(old!=null&&(!same(kind,old.applied(),applied)||!same(kind,old.previous(),before)))
            throw new IOException("unresolved display resource");
        if(old==null){entries.put(k,new Entry(target.uniqueId(),kind,before,applied));save(entries);}
        guard.check();
        if(!same(kind,before,readValue(kind,target.id())))throw new IOException("display value changed before write");
        guard.check(); // Revalidate the physical mode/target after the final preference read.
        write(kind,target.id(),applied);
        if(!same(kind,applied,readValue(kind,target.id())))throw new IOException("display resource readback not verified");
    }
    boolean restore(gamecenter.core.PeanutTarget edition) throws Exception {
        if(Process.myUid()!=0)return false;
        var entries=load();
        if(entries.isEmpty())return true;
        // Never assume a disconnected display is the previously recorded device.
        var current=SystemObservation.displays(SystemProbe.read(SystemProbe.Query.DISPLAY));
        if(!current.known()||current.target()==null)return false;
        var target=current.target();
        for(var e:new ArrayList<>(entries.entrySet())){
            Entry row=e.getValue();
            if(!row.unique().equals(target.uniqueId()))continue;
            String actual=readValue(row.kind(),target.id());
            // No change required, or another component changed the value. Do not overwrite.
            if(!same(row.kind(),actual,row.applied())){
                entries.remove(e.getKey());save(entries);continue;
            }
            // Restore only our own verified journal entry, even if the preference was lost or
            // changed since the entry was written. Do not authorize any new launch or mode request.
            String activity=SystemProbe.read(SystemProbe.Query.ACTIVITY);
            var cleanupEdition=edition==null?gamecenter.core.PeanutTarget.STABLE:edition;
            var front=SystemObservation.frontend(activity,target.id(),cleanupEdition);
            if(front==CorePolicy.Frontend.OTHER){
                cleanupEdition=cleanupEdition==gamecenter.core.PeanutTarget.STABLE?gamecenter.core.PeanutTarget.TEST:gamecenter.core.PeanutTarget.STABLE;
                front=SystemObservation.frontend(activity,target.id(),cleanupEdition);
            }
            if(front!=CorePolicy.Frontend.EMPTY&&front!=CorePolicy.Frontend.LIBRARY)return false;
            ExternalDisplayActions.requireSafe(target,front,cleanupEdition);
            if(!same(row.kind(),actual,readValue(row.kind(),target.id())))return false;
            write(row.kind(),target.id(),row.previous());
            if(!same(row.kind(),row.previous(),readValue(row.kind(),target.id())))return false;
            entries.remove(e.getKey());save(entries);
        }
        return entries.isEmpty();
    }
}
