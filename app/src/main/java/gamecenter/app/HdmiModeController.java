package gamecenter.app;

import android.os.Build;
import android.os.Process;
import android.util.AtomicFile;
import org.json.JSONObject;
import gamecenter.core.CorePolicy;
import gamecenter.core.HdmiVendorProfile;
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
    // Reserved for an explicit same-display replug flow; never used for automatic policy.
    // The timing flags were independently verified using DRM, not a mode index.

    private final AtomicFile journal=new AtomicFile(new File("/data/adb/gamecenter-hdmi-mode.json"));
    private record Saved(String boot, String previous) {}
    private record ActiveLease(HdmiVendorProfile profile, String boot, String token) {}
    private ActiveLease activeLease;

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
    private static final File DIR=new File("/data/adb/gamecenter-hdmi-manual");
    private static final String UUID="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final String OWNER=UUID+" "+UUID+" [AE] (ready|writing|armed)";
    private static final File OWNER_FILE=new File(DIR,"owner");

    private static HdmiVendorProfile profile(CorePolicy.Display source){
        return source==null?null:HdmiVendorProfile.forSourceMode(source.physicalWidth(),source.physicalHeight());
    }
    private boolean compatible(HdmiVendorProfile profile) throws Exception {
        if(profile==null || !supported())return false;
        var drm=DrmInventory.connected();
        return drm!=null && "card0-DP-1".equals(drm.name())
            && profile.matchesEdid(drm.edidSha256()) && drm.resolutions().contains("1920x1080");
    }
    boolean compatibleHisense(CorePolicy.Display source) throws Exception {
        return compatible(profile(source));
    }
    synchronized boolean compatibleArmedSink(CorePolicy.Display actual) throws Exception {
        ActiveLease lease=activeLease;
        if(lease==null || !lease.profile().acceptsReplugMode(actual))return false;
        String current=owner();
        String prefix=lease.boot()+" "+lease.token()+" ";
        return current!=null && (current.equals(prefix+"A armed")||current.equals(prefix+"E armed"))
            && compatible(lease.profile());
    }

    /*
     * Sole writer of the manual selector. The detached, short-lived worker holds a kernel
     * lock across prepare -> set -> restore. No permanent polling, Android alarms or boot hooks.
     * The per-lease token, boot ID and original absent/empty state are published BEFORE mutation.
     * ARGUMENTS come only from constants/validated records; no shell evaluation of device data.
     */
    private static final String WORKER="""
        PATH=/system/bin; export PATH; umask 077
        dir=$1; token=$2; bid=$3; key=$4; target=$5; edid=$6; op=$7
        cd "$dir" || exit 3
        # Android mksh closes custom FDs on external exec. fd 0 is inherited by flock;
        # the worker retains that same open-file description. All reads redirect explicitly.
        exec 0>lock || exit 3
        toybox flock -n 0 || exit 4
        line() { cat owner 2>/dev/null; }
        phase() { printf '%s %s %s %s\n' "$bid" "$token" "$prev" "$1" > owner.tmp && mv -f owner.tmp owner; }
        property() {
          props=$(timeout 3 getprop) || return 1
          case "$props" in *"[ro.build.version.sdk]: [36]"*) ;; *) return 1;; esac
          val=$(printf '%s\n' "$props" | sed -n 's/^\\[vendor\\.display\\.hdmi_cfg_idx\\]: \\[\\(.*\\)\\]$/P:\\1/p') || return 1
          case "$val" in '') prop=A;; P:) prop=E;; "P:$target") prop=T;; *) prop=X;; esac
        }
        # Never synthesize a missing property after HWC consumed it or overwrite an outsider's value.
        undo() {
          l=$(line) || return 1
          case "$l" in "$bid $token $prev ready") ;;
            "$bid $token $prev writing"|"$bid $token $prev armed")
              actual_boot=$(cat /proc/sys/kernel/random/boot_id) && [ -n "$actual_boot" ] || return 1
              if [ "$actual_boot" = "$bid" ]; then
                property || return 1
                if [ "$prop" = T ]; then
                  case "$prev" in A) timeout 3 /product/bin/resetprop --delete "$key" || return 1;;
                                  E) timeout 3 setprop "$key" "" || return 1;; *) return 1;; esac
                  property && [ "$prop" = "$prev" ] || return 1
                fi
              fi;;
            *) return 1;;
          esac
          rm -f "go-$token" "stop-$token" owner || return 1
        }
        if [ "$op" = recover ]; then
          [ -f owner ] || exit 0
          read -r b t prev stage < owner || exit 5
          [ "$b" = "$bid" ] && [ "$t" = "$token" ] || exit 0
          case "$prev" in A|E) ;; *) exit 5;; esac
          undo; exit $?
        fi
        [ "$op" = arm ] && [ ! -e owner ] || exit 6
        [ -x /product/bin/resetprop ] && [ -x /system/bin/setprop ] || exit 6
        [ "$(cat /proc/sys/kernel/random/boot_id)" = "$bid" ] || exit 6
        read -r me comm state ppid grp sid rest < /proc/$$/stat || exit 6
        [ "$me" = "$$" ] && [ "$sid" = "$$" ] && [ "$grp" = "$$" ] || exit 6
        property || exit 6
        case "$prop" in A|E) prev=$prop;; *) exit 6;; esac
        phase ready || exit 7
        trap 'undo' EXIT
        trap 'exit 1' HUP INT TERM
        now() { read -r up rest < /proc/uptime && sec=${up%%.*}; }
        now || exit 7; end=$((sec+16))
        while [ ! -f "go-$token" ]; do
          [ ! -e "stop-$token" ] && now && [ "$sec" -lt "$end" ] && sleep 0.1 || exit 7
        done
        drm=/sys/class/drm
        link="$drm/card0-DP-1"
        no_other_sink() {
          for connector in "$drm"/card[0-9]*-DP-[0-9]* "$drm"/card[0-9]*-HDMI-A-[0-9]*; do
            [ -d "$connector" ] || continue
            [ "$connector" = "$link" ] && continue
            [ "$(timeout 2 cat "$connector/status")" = disconnected ] || return 1
          done
        }
        same_sink() {
          [ "$(timeout 2 cat "$link/status")" = connected ] && no_other_sink &&
            digest=$(timeout 2 sha256sum "$link/edid") && [ "${digest%% *}" = "$edid" ]
        }
        idle_game() {
          game=$(timeout 2 pidof dev.nxnative.android.peanuts:game 2>&1); rc=$?
          [ "$rc" -eq 1 ] && [ -z "$game" ]
        }
        same_sink || exit 8
        property && [ "$prop" = "$prev" ] && [ ! -e "stop-$token" ] || exit 8
        idle_game || exit 8
        now || exit 8; end=$((sec+60))
        phase writing && same_sink && [ ! -e "stop-$token" ] && timeout 3 setprop "$key" "$target" &&
            property && [ "$prop" = T ] && same_sink && [ ! -e "stop-$token" ] && idle_game && phase armed || exit 8
        while [ ! -e "stop-$token" ] && now && [ "$sec" -lt "$end" ]; do
          no_other_sink && idle_game || exit 9
          status=$(cat "$link/status") || exit 9
          case "$status" in disconnected) ;; connected) same_sink || exit 9;; *) exit 9;; esac
          sleep 1 || exit 9
        done
        exit 0
        """;
    private static String owner() throws Exception {
        try(FileInputStream f=new FileInputStream(OWNER_FILE)){
            String s=new String(f.readNBytes(160),StandardCharsets.US_ASCII).trim();
            if(!s.matches(OWNER))throw new IOException("invalid manual HDMI journal");
            return s;
        }catch(FileNotFoundException e){if(OWNER_FILE.exists())throw e;return null;}
    }
    private static boolean waitFor(String bid,String token,String phase,long ms) throws Exception {
        long until=android.os.SystemClock.elapsedRealtime()+ms;
        do{
            String s=owner();
            boolean ours=s!=null && s.startsWith(bid+" "+token+" ");
            if(phase==null?!ours:(ours && s.endsWith(" "+phase)))return true;
            Thread.sleep(60);
        }while(android.os.SystemClock.elapsedRealtime()<until);
        return false;
    }
    private static String[] worker(String bid,String token,HdmiVendorProfile profile,String op){
        return new String[]{"/system/bin/sh","-c",WORKER,"gamecenter-hdmi-lease",
            DIR.getPath(),token,bid,KEY,TARGET,profile.edidSha256(),op};
    }
    private static boolean cancel(String bid,String token) throws Exception {
        File stop=new File(DIR,"stop-"+token);
        stop.createNewFile();
        try{
            // If the worker died, flock is released; a token-checked recovery can take its place.
            for(int i=0;i<2;i++){
                // Recovery uses the shared exact target only; worker's recover path never reads EDID.
                try{command(worker(bid,token,HdmiVendorProfile.HISENSE_UHD,"recover"));}catch(IOException busy){/* worker may own lock */}
                if(waitFor(bid,token,null,1600))return true;
            }
            return false;
        } finally {if(!Objects.toString(owner(),"").startsWith(bid+" "+token+" ")){stop.delete();new File(DIR,"go-"+token).delete();}}
    }
    static final class CleanupUnverified extends IOException {}
    synchronized boolean armSameTv(CorePolicy.Display source,DisplayResourceJournal.Guard idle4k) throws Exception {
        HdmiVendorProfile profile=profile(source);
        if(!compatible(profile) || load()!=null)return false;
        if(!DIR.isDirectory() && !DIR.mkdir())return false;
        android.system.Os.chmod(DIR.getPath(),0700);
        if(owner()!=null)return false;
        idle4k.check();
        String bid=boot(), token=java.util.UUID.randomUUID().toString();
        // Launcher must EXIT first. A session leader with detached I/O then owns the deadline,
        // independent of the root service process, the UI, USB, ADB and the cable.
        String[] args=worker(bid,token,profile,"arm");
        String[] launch=new String[args.length+4];
        launch[0]="/system/bin/sh"; launch[1]="-c";
        launch[2]="/system/bin/setsid \"$@\" </dev/null >/dev/null 2>&1 &"; launch[3]="launch";
        System.arraycopy(args,0,launch,4,args.length);
        command(launch);
        if(!waitFor(bid,token,"ready",2200))return false; // before GO the worker cannot write
        boolean armed=false;
        try{
            idle4k.check();
            if(!compatible(profile))return false;
            if(!new File(DIR,"go-"+token).createNewFile())return false;
            armed=waitFor(bid,token,"armed",3200);
            if(armed)activeLease=new ActiveLease(profile,bid,token);
            return armed;
        }finally{if(!armed&&!cancel(bid,token))throw new CleanupUnverified();}
    }
    synchronized boolean finishManual() throws Exception {
        if(Process.myUid()!=0)return false;
        String s=owner();if(s==null){activeLease=null;return true;}
        String[] f=s.split(" ");
        boolean done=cancel(f[0],f[1]);
        if(done)activeLease=null;
        return done;
    }
    synchronized boolean restore() throws Exception {
        if(!finishManual())return false;
        // Compatibility with the old v1 journal; never create a v1 journal for a new lease.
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
