package gamecenter.app;

import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.os.SystemClock;
import com.topjohnwu.superuser.ipc.RootService;
import gamecenter.core.TelemetryNumbers;
import java.io.BufferedInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Non-daemon and read-only. No display, arbitrary arguments, listener or sampling clock. */
public final class TelemetryRootService extends RootService {
    static final int PROTOCOL=1;
    private static final String GPU="/sys/class/kgsl/kgsl-3d0/";
    private int allowedUid=-1;
    private final AtomicBoolean reading=new AtomicBoolean();
    private final ThreadPoolExecutor io=new ThreadPoolExecutor(0,1,5,TimeUnit.SECONDS,new ArrayBlockingQueue<>(1));
    private TelemetryNumbers.Cpu before;
    private long previousAt;
    @Override public void onCreate(){
        super.onCreate();
        if(Process.myUid()!=0)throw new SecurityException("monitor requires root");
        allowedUid=getApplicationInfo().uid;
        if(allowedUid<10000)throw new SecurityException("invalid client uid");
    }
    private static void busy(ITelemetrySample callback){
        Bundle b=new Bundle();b.putInt("protocol",PROTOCOL);b.putBoolean("busy",true);
        try{callback.onSample(b);}catch(android.os.RemoteException ignored){}
    }
    private final IDeviceTelemetry.Stub api=new IDeviceTelemetry.Stub(){
        @Override public void readSample(boolean onDemandTemperature, ITelemetrySample callback){
            if(Binder.getCallingUid()!=allowedUid)throw new SecurityException("unauthorized telemetry caller");
            if(callback==null)return; if(!reading.compareAndSet(false,true)){busy(callback);return;}
            try{
                io.execute(()->{
                    try{callback.onSample(read(onDemandTemperature));}
                    catch(android.os.RemoteException ignored){}
                    finally{reading.set(false);}
                });
            }catch(RejectedExecutionException ignored){reading.set(false);busy(callback);}
        }
    };
    @Override public IBinder onBind(Intent intent){return api;}
    @Override public void onDestroy(){io.shutdownNow();super.onDestroy();}

    private Bundle read(boolean onDemandTemperature){
        long now=SystemClock.elapsedRealtime();
        TelemetryNumbers.Cpu current=TelemetryNumbers.cpu(firstLine("/proc/stat"));
        long previousAge=now-previousAt;
        int cpu=previousAge>=500&&previousAge<=6000?TelemetryNumbers.cpuPercent(before,current):-1;
        before=current;
        previousAt=now;
        int gpu=TelemetryNumbers.percentage(firstLine(GPU+"gpu_busy_percentage"));
        if(gpu<0)gpu=TelemetryNumbers.gpuPercent(firstLine(GPU+"gpubusy"));
        long clock=TelemetryNumbers.clockHz(firstLine(GPU+"devfreq/cur_freq"));
        if(clock<0)clock=TelemetryNumbers.clockHz(firstLine(GPU+"gpuclk"));
        long ceiling=TelemetryNumbers.clockHz(firstLine(GPU+"devfreq/max_freq"));
        if(ceiling<0)ceiling=TelemetryNumbers.clockHz(firstLine(GPU+"max_gpuclk"));
        Bundle result=new Bundle();
        result.putInt("protocol",PROTOCOL);
        result.putLong("readAt",now);
        result.putBoolean("cpuSource",current!=null);
        if(cpu>=0)result.putInt("cpu",cpu);
        if(gpu>=0)result.putInt("gpu",gpu);
        if(clock>0)result.putLong("clockHz",clock);
        if(ceiling>0)result.putLong("ceilingHz",ceiling);
        if(onDemandTemperature)readTemperatures(result);
        return result;
    }
    /** One explicit detail request, fixed read-only command, never part of the interval. */
    private static void readTemperatures(Bundle result){
        java.lang.Process report=null;
        try{
            report=new ProcessBuilder("/system/bin/timeout","2","/system/bin/dumpsys","-t","1","thermalservice")
                .redirectErrorStream(true).start();
            try(var input=report.getInputStream()){
                byte[] bytes=input.readNBytes(65537);
                if(bytes.length>65536||!report.waitFor(200,TimeUnit.MILLISECONDS)||report.exitValue()!=0)return;
                var parsed=TelemetryNumbers.sensors(new String(bytes,StandardCharsets.UTF_8));
                if(Float.isFinite(parsed.skin()))result.putFloat("skinC",parsed.skin());
                if(Float.isFinite(parsed.ap()))result.putFloat("apC",parsed.ap());
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();}
        catch(IOException|RuntimeException ignored){}
        finally{if(report!=null)report.destroyForcibly();}
    }
    /** Only the first small line of fixed kernel files; never store raw contents. */
    private static String firstLine(String fixedFile){
        try(var in=new BufferedInputStream(new FileInputStream(fixedFile),512)){
            byte[] buf=new byte[320];
            int size=0;
            while(size<buf.length){
                int value=in.read();
                if(value=='\n'||value==-1)return new String(buf,0,size,StandardCharsets.US_ASCII);
                buf[size++]=(byte)value;
            }
        }catch(IOException|SecurityException ignored){}
        return null;
    }
}
