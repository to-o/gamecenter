package gamecenter.app;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import com.topjohnwu.superuser.ipc.RootService;

/** Page-lifetime observation. Root opt-in and non-daemon binding are independent of TV mode. */
final class DeviceMonitor implements AutoCloseable {
    private static final String ALLOWED="monitor_allowed";
    private static final long INTERVAL_MS=2000, ROOT_TIMEOUT_MS=15000, SAMPLE_TIMEOUT_MS=1800, DETAIL_TIMEOUT_MS=3200;
    private final Activity activity;
    private final DeviceStatusCard card;
    private final android.content.SharedPreferences prefs;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final PowerManager power;
    private final PowerManager.OnThermalStatusChangedListener heat;
    private boolean visible, closed, batteryRegistered, thermalRegistered, allowed, connecting, inFlight, detailsOpen, temperaturePending;
    private ServiceConnection binding;
    private IDeviceTelemetry remote;
    private long generation, request;

    DeviceMonitor(Activity activity, DeviceStatusCard card){
        this.activity=activity;
        this.card=card;
        prefs=activity.getSharedPreferences("device_monitor",Context.MODE_PRIVATE);
        allowed=prefs.getBoolean(ALLOWED,false);
        power=activity.getSystemService(PowerManager.class);
        heat=status->{if(visible)card.thermal(status);};
        card.setMonitorAction(this::toggle);
        card.setDetailsAction(this::toggleDetails);
        card.reading(null,allowed,false,"");
    }

    private final BroadcastReceiver battery=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent i){if(visible)readBattery(i);}
    };
    private void readBattery(Intent i){
        if(i==null||!Intent.ACTION_BATTERY_CHANGED.equals(i.getAction()))return;
        boolean present=i.getBooleanExtra(BatteryManager.EXTRA_PRESENT,true);
        int level=i.getIntExtra(BatteryManager.EXTRA_LEVEL,-1);
        int scale=i.getIntExtra(BatteryManager.EXTRA_SCALE,-1);
        int temp=i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,Integer.MIN_VALUE);
        int status=i.getIntExtra(BatteryManager.EXTRA_STATUS,BatteryManager.BATTERY_STATUS_UNKNOWN);
        int plugged=i.getIntExtra(BatteryManager.EXTRA_PLUGGED,-1);
        int percent=present&&level>=0&&scale>0&&level<=scale?(int)Math.round(100.0*level/scale):-1;
        card.battery(percent,present&&temp>=-400&&temp<=1000?temp:Integer.MIN_VALUE,status,plugged);
    }

    void resume(){
        if(closed||visible)return;
        visible=true;
        temperaturePending=detailsOpen;
        try{
            IntentFilter f=new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
            Intent value=Build.VERSION.SDK_INT>=33?activity.registerReceiver(battery,f,Context.RECEIVER_NOT_EXPORTED):
                activity.registerReceiver(battery,f);
            batteryRegistered=true;
            readBattery(value);
        }catch(RuntimeException ignored){}
        if(power!=null){
            try{
                power.addThermalStatusListener(activity.getMainExecutor(),heat);
                thermalRegistered=true;
                card.thermal(power.getCurrentThermalStatus());
            }catch(RuntimeException ignored){card.thermal(-1);}
        }
        if(remote!=null)sample();
        else if(allowed&&binding==null)bind();
    }
    void pause(){
        if(!visible)return;
        visible=false;
        card.temperatures(null,false);
        if(batteryRegistered){activity.unregisterReceiver(battery);batteryRegistered=false;}
        if(thermalRegistered){power.removeThermalStatusListener(heat);thermalRegistered=false;}
        handler.removeCallbacks(next);
        handler.removeCallbacks(sampleDeadline);
        // During the first Magisk prompt a callback may arrive while paused. Do not
        // sample then; let this explicit authorization finish within the existing deadline.
        if(!connecting||inFlight)disconnect();
        card.reading(null,allowed,connecting,"");
    }
    @Override public void close(){
        pause();
        closed=true;
        disconnect();
    }
    private void remember(boolean value){
        if(allowed==value)return;
        allowed=value;
        prefs.edit().putBoolean(ALLOWED,value).apply();
    }
    private void toggle(){
        if(!visible||closed)return;
        if(allowed||binding!=null){
            remember(false);
            disconnect();
            card.reading(null,false,false,"已停止详细监测。");
            card.temperatures(null,false);
        }else{
            bind();
        }
    }

    private void toggleDetails(boolean open){
        detailsOpen=open;
        temperaturePending=open;
        if(!open)card.temperatures(null,false);
        else if(allowed)card.temperatures(null,true);
    }
    private final Runnable connectDeadline=()->{
        if(connecting)fail("读取权限未确认。请检查 Magisk 授权后重试。");
    };
    private final Runnable sampleDeadline=()->{
        if(inFlight)fail("读取超时，已停止监测。");
    };
    private final Runnable next=this::sample;

    private void bind(){
        if(!visible||closed||binding!=null)return;
        long token=++generation;
        ServiceConnection conn=new ServiceConnection(){
            @Override public void onServiceConnected(ComponentName name,IBinder binder){
                if(closed||binding!=this||token!=generation){unbind(this);return;}
                remote=IDeviceTelemetry.Stub.asInterface(binder);
                if(remote==null){fail("未取得监测服务。");return;}
                if(visible)sample();
            }
            @Override public void onServiceDisconnected(ComponentName name){
                if(binding==this&&token==generation)fail("监测服务已断开。");
            }
            @Override public void onNullBinding(ComponentName name){
                if(binding==this&&token==generation)fail("未取得监测服务。");
            }
            @Override public void onBindingDied(ComponentName name){
                if(binding==this&&token==generation)fail("监测服务已退出。");
            }
        };
        connecting=true;
        binding=conn;
        card.reading(null,allowed,true,"等待只读权限…");
        handler.postDelayed(connectDeadline,ROOT_TIMEOUT_MS);
        try{RootService.bind(new Intent(activity,TelemetryRootService.class),conn);}
        catch(RuntimeException e){fail("监测服务未启动，请检查 Root 授权。");}
    }
    private void sample(){
        if(!visible||closed||remote==null||inFlight)return;
        long token=generation,id=++request;
        boolean details=detailsOpen&&temperaturePending&&allowed;
        if(details)temperaturePending=false;
        long deadline=details?DETAIL_TIMEOUT_MS:SAMPLE_TIMEOUT_MS;
        inFlight=true;
        handler.postDelayed(sampleDeadline,deadline);
        try{
            remote.readSample(details,new ITelemetrySample.Stub(){
                @Override public void onSample(Bundle b){handler.post(()->accept(token,id,b,details,deadline));}
            });
        }catch(android.os.RemoteException|RuntimeException e){fail("读取失败，请检查 Root 授权。");}
    }
    private void accept(long token,long id,Bundle b,boolean details,long deadline){
        if(!visible||closed||!inFlight||generation!=token||request!=id)return;
        inFlight=false;
        handler.removeCallbacks(sampleDeadline);
        long at=b==null?-1:b.getLong("readAt",-1);
        long age=SystemClock.elapsedRealtime()-at;
        if(b==null||b.getInt("protocol")!=TelemetryRootService.PROTOCOL||at<0||age<0||age>deadline){
            fail("未确认监测服务版本或数据有效性。");
            return;
        }
        boolean hasSource=b.getBoolean("cpuSource")||b.containsKey("gpu")||b.containsKey("clockHz")||b.containsKey("ceilingHz");
        if(connecting&&!hasSource){
            fail("当前设备未开放 CPU / GPU 统计。");
            return;
        }
        if(connecting){
            remember(true);
            connecting=false;
            handler.removeCallbacks(connectDeadline);
        }
        card.reading(b,allowed,false,"");
        if(details&&detailsOpen)card.temperatures(b,false);
        handler.postDelayed(next,Math.max(0,INTERVAL_MS-age));
    }
    private void fail(String reason){
        disconnect();
        remember(false);
        card.reading(null,false,false,reason);
        card.temperatures(null,false);
    }
    private void disconnect(){
        generation++;
        connecting=false;
        inFlight=false;
        handler.removeCallbacks(connectDeadline);
        handler.removeCallbacks(sampleDeadline);
        handler.removeCallbacks(next);
        remote=null;
        ServiceConnection old=binding;
        binding=null;
        if(old!=null)unbind(old);
    }
    private static void unbind(ServiceConnection conn){
        try{RootService.unbind(conn);}catch(RuntimeException ignored){}
    }
}
