package gamecenter.app;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.hardware.display.DisplayManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.Display;
import android.view.View;
import com.topjohnwu.superuser.ipc.RootService;
import gamecenter.core.MonitorAccess;

/** Page-lifetime observation. Root opt-in and non-daemon binding are independent of TV mode. */
final class DeviceMonitor implements AutoCloseable {
    private static final String LEGACY_ALLOWED="monitor_allowed", ACCESS="monitor_access";
    // Android Activities can overlap during a fold. Serialize reading and the pre-bind latch.
    private static final Object CONSENT_LOCK=new Object();
    private static final long HOME_INTERVAL_MS=5000,DETAIL_INTERVAL_MS=2000, ROOT_TIMEOUT_MS=15000, SAMPLE_TIMEOUT_MS=1800, DETAIL_TIMEOUT_MS=3200;
    private final Activity activity;
    private final DeviceStatusCard card;
    private final android.content.SharedPreferences prefs;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final PowerManager power;
    private final DisplayManager displays;
    private boolean displayRegistered,hasSample;
    private final PowerManager.OnThermalStatusChangedListener heat;
    private boolean pageShown=true, previousGrant;
    private boolean visible, closed, batteryRegistered, thermalRegistered, connecting, inFlight, detailsOpen, temperaturePending;
    private ServiceConnection binding;
    private MonitorAccess access;
    private String notice="";
    private boolean retryManually; private int busyCount;
    private final Runnable uiVisibilityChanged;
    private IDeviceTelemetry remote;
    private long generation, request, detailsEpoch;

    DeviceMonitor(Activity activity, DeviceStatusCard card,Runnable uiVisibilityChanged){
        this.uiVisibilityChanged=uiVisibilityChanged;
        this.activity=activity;
        this.card=card;
        prefs=activity.getSharedPreferences("device_monitor",Context.MODE_PRIVATE);
        access=readAccess();
        power=activity.getSystemService(PowerManager.class);
        displays=activity.getSystemService(DisplayManager.class);
        heat=status->{if(visible)card.thermal(status);};
        card.setMonitorAction(this::toggle);
        card.setDetailsAction(this::toggleDetails);
        card.setShownAction(this::pageShown);
        card.setWindowStateAction(()->{
            // Run after Android has finished transitioning the view's attachment/visibility.
            handler.removeCallbacks(windowChanged);
            handler.post(windowChanged);
        });
        show(null);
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

    private final Runnable windowChanged=this::foreground;
    private final DisplayManager.DisplayListener displayListener=new DisplayManager.DisplayListener(){
        @Override public void onDisplayAdded(int id){foreground();}
        @Override public void onDisplayRemoved(int id){foreground();}
        @Override public void onDisplayChanged(int id){
            Display d=card.getDisplay();
            if(d==null||d.getDisplayId()==id)foreground();
        }
    };

    private void observeDisplay(){
        if(displays==null)return;
        if(Build.VERSION.SDK_INT>=36){
            try{
                displays.registerDisplayListener(activity.getMainExecutor(),
                    DisplayManager.EVENT_TYPE_DISPLAY_ADDED|DisplayManager.EVENT_TYPE_DISPLAY_REMOVED
                    |DisplayManager.EVENT_TYPE_DISPLAY_CHANGED|DisplayManager.EVENT_TYPE_DISPLAY_STATE,
                    displayListener);
                displayRegistered=true;
                return;
            }catch(NoSuchMethodError ignored){/* Vendor backport without the API 36 overload. */}
        }
        displays.registerDisplayListener(displayListener,handler);
        displayRegistered=true;
    }
    void resume(){
        if(closed||visible)return;
        visible=true;
        temperaturePending=detailsOpen;
        observeDisplay();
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
        foreground();
    }
    void windowFocusChanged(boolean focused){foreground();}
    private void pageShown(boolean shown){
        if(pageShown==shown)return;
        pageShown=shown;
        if(shown)foreground();
        else retirePageConnection();
    }
    private boolean surfaceVisible(){
        if(!visible||!pageShown||closed||!card.isAttachedToWindow()||!card.isShown()
                ||card.getWindowVisibility()!=View.VISIBLE)return false;
        Display display=card.getDisplay();
        return display!=null&&display.isValid()&&display.getState()==Display.STATE_ON;
    }
    private boolean canRead(){
        // HDMI can own gamepad focus while this existing authorized cover window is visible.
        return surfaceVisible()&&(!connecting||previousGrant||activity.hasWindowFocus());
    }
    private void suspendSamples(){
        if(inFlight){
            request++;
            inFlight=false;
            temperaturePending=detailsOpen;
        }
        handler.removeCallbacks(next);
        handler.removeCallbacks(sampleDeadline);
        if(hasSample){
            temperaturePending=detailsOpen;
            show(null);
            card.temperatures(null,false);
        }
    }
    private void foreground(){
        uiVisibilityChanged.run();
        if(!visible||closed)return;
        if(!canRead()){suspendSamples();return;}
        if(remote!=null){
            if(!handler.hasCallbacks(next))sample();
        }else if(binding==null)bind(false);
    }
    void pause(){
        if(!visible)return;
        visible=false;
        handler.removeCallbacks(windowChanged);
        if(displayRegistered){displays.unregisterDisplayListener(displayListener);displayRegistered=false;}
        card.temperatures(null,false);
        if(batteryRegistered){activity.unregisterReceiver(battery);batteryRegistered=false;}
        if(thermalRegistered){power.removeThermalStatusListener(heat);thermalRegistered=false;}
        handler.removeCallbacks(next);
        handler.removeCallbacks(sampleDeadline);
        // During the first Magisk prompt a callback may arrive while paused. Do not
        // sample then; let this single authorization attempt finish within the existing deadline.
        if(!connecting||inFlight)retirePageConnection();
        show(null);
    }
    @Override public void close(){
        pause();
        closed=true;
        retirePageConnection();
    }
    private void retirePageConnection(){disconnect();}
    private static final String PENDING_BIND="pending_bind_token";
    private static String processBindOwner;
    private String localBindOwner;

    // Keep a prior grant separate from a durable, single-use prompt latch.
    private boolean beginConsent(boolean explicit){
        synchronized(CONSENT_LOCK){
            access=readAccess();
            if(!explicit&&access==MonitorAccess.OFF){notice="";show(null);return false;}
            if(processBindOwner!=null||(!explicit&&prefs.contains(PENDING_BIND))){
                notice="上次监测连接尚未确认，点击重新连接。";retryManually=true;show(null);return false;
            }
            if(!explicit&&(retryManually||!access.automatic())){show(null);return false;}
            previousGrant=access==MonitorAccess.GRANTED;
            String id=java.util.UUID.randomUUID().toString();
            android.content.SharedPreferences.Editor edit=prefs.edit().putString(PENDING_BIND,id);
            if(!previousGrant)edit.putString(ACCESS,MonitorAccess.RETRY.name());
            if(!edit.commit()){notice="未保存连接记录，未请求权限。";retryManually=true;show(null);return false;}
            if(!previousGrant)access=MonitorAccess.RETRY;
            processBindOwner=localBindOwner=id;return true;
        }
    }
    private boolean completeConsent(){
        synchronized(CONSENT_LOCK){
            String id=localBindOwner;
            if(id==null||!id.equals(processBindOwner)||!id.equals(prefs.getString(PENDING_BIND,""))||readAccess()==MonitorAccess.OFF)return false;
            if(!prefs.edit().remove(PENDING_BIND).putString(ACCESS,MonitorAccess.GRANTED.name()).commit())return false;
            access=MonitorAccess.GRANTED;processBindOwner=localBindOwner=null;return true;
        }
    }
    private void releaseConsentOwner(){
        synchronized(CONSENT_LOCK){if(localBindOwner!=null&&localBindOwner.equals(processBindOwner))processBindOwner=null;localBindOwner=null;}
    }
    private MonitorAccess readAccess(){
        try{
            String saved=prefs.getString(ACCESS,null);
            Boolean legacy=prefs.contains(LEGACY_ALLOWED)?prefs.getBoolean(LEGACY_ALLOWED,false):null;
            return MonitorAccess.restore(saved,legacy);
        }catch(ClassCastException e){return MonitorAccess.RETRY;}
    }
    private boolean saveAccess(MonitorAccess next){
        access=next;
        // A prompt is allowed only after the latch is durable, even if this Activity is destroyed.
        return prefs.edit().putString(ACCESS,next.name()).commit();
    }
    private void show(Bundle sample){hasSample=sample!=null;card.reading(sample,access,connecting,notice);}
    private void toggle(){
        if(!visible||closed)return;
        if(binding!=null || (access==MonitorAccess.GRANTED&&!retryManually)){
            disconnect();
            notice=saveAccess(MonitorAccess.OFF)?"":"已停用；未确认保存。";
            show(null);
            card.temperatures(null,false);
        }else{
            bind(true);
        }
    }

    private void toggleDetails(boolean open){
        detailsOpen=open;
        detailsEpoch++;
        temperaturePending=open;
        if(!open)card.temperatures(null,false);
        else if(access==MonitorAccess.GRANTED)card.temperatures(null,true);
    }
    private final Runnable connectDeadline=()->{
        if(connecting)fail("读取权限未确认。请检查 Magisk 授权后重试。");
    };
    private final Runnable sampleDeadline=()->{
        if(!canRead()){suspendSamples();return;}
        if(inFlight)fail("读取超时，已停止监测。");
    };
    private final Runnable next=this::sample;

    private void bind(boolean explicit){
        if(!surfaceVisible()||binding!=null||!activity.hasWindowFocus())return;
        if(!beginConsent(explicit))return;
        notice="";
        retryManually=false;busyCount=0;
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
        show(null);
        handler.postDelayed(connectDeadline,ROOT_TIMEOUT_MS);
        try{RootService.bind(new Intent(activity,TelemetryRootService.class),conn);}
        catch(RuntimeException e){fail("监测服务未启动，请检查 Root 授权。");}
    }
    private void sample(){
        if(!canRead()){suspendSamples();return;}
        if(remote==null||inFlight)return;
        if(readAccess()==MonitorAccess.OFF){fail("");return;}
        long token=generation,id=++request,temperatureRequest=detailsEpoch;
        boolean details=detailsOpen&&temperaturePending&&access==MonitorAccess.GRANTED;
        if(details)temperaturePending=false;
        long deadline=details?DETAIL_TIMEOUT_MS:SAMPLE_TIMEOUT_MS;
        inFlight=true;
        handler.postDelayed(sampleDeadline,deadline);
        try{
            remote.readSample(details,new ITelemetrySample.Stub(){
                @Override public void onSample(Bundle b){handler.post(()->accept(token,id,b,details,deadline,temperatureRequest));}
            });
        }catch(android.os.RemoteException|RuntimeException e){fail("读取失败，请检查 Root 授权。");}
    }
    private void accept(long token,long id,Bundle b,boolean details,long deadline,long temperatureRequest){
        if(!inFlight||generation!=token||request!=id)return;
        if(!canRead()){suspendSamples();return;}
        if(readAccess()==MonitorAccess.OFF){fail("");return;}
        inFlight=false;
        handler.removeCallbacks(sampleDeadline);
        if(b!=null&&b.getInt("protocol",-1)==TelemetryRootService.PROTOCOL&&b.getBoolean("busy",false)){
            if(details)temperaturePending=detailsOpen;
            if(++busyCount>=4){fail("监测服务忙，可稍后重新连接。");return;}
            handler.removeCallbacks(next);handler.postDelayed(next,busyCount*400L);return;
        }
        busyCount=0;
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
            if(!completeConsent()){
                fail("未保存授权状态；可在首页重试。");
                return;
            }
            connecting=false;
            handler.removeCallbacks(connectDeadline);
        }
        notice="";
        show(b);
        if(details&&detailsOpen&&temperatureRequest==detailsEpoch)card.temperatures(b,false);
        handler.postDelayed(next,Math.max(0,(detailsOpen?DETAIL_INTERVAL_MS:HOME_INTERVAL_MS)-age));
    }
    private void fail(String reason){
        disconnect();
        retryManually=true;access=readAccess();
        notice=reason;
        show(null);
        card.temperatures(null,false);
    }
    private void disconnect(){
        releaseConsentOwner();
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
