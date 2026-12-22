package gamecenter.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.pm.PackageManager;
import android.os.*;
import gamecenter.core.CoolerTelemetry;
import java.util.*;

/** User-started, visible-screen-only GATT subscription. All mutable state belongs to main looper. */
final class CoolerReader {
    static final int PERMISSION_REQUEST=807;
    private static final UUID SERVICE=UUID.fromString("d52082ad-e805-9f97-9d4e-1c682d9c9ce6");
    private static final UUID STREAM=UUID.fromString("00001015-0000-1000-8000-00805f9b34fb");
    private static final UUID CCCD=UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final int NUBIA=0x08ca;
    private final Activity activity;
    private final ControlCenterView view;
    private final Handler main=new Handler(Looper.getMainLooper());
    private int epoch;
    private boolean permissionPending, active, subscribed, received;
    private BluetoothLeScanner scanner;
    private ScanCallback scan;
    private AlertDialog chooser;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic stream;
    private final Map<String,BluetoothDevice> matches=new LinkedHashMap<>();
    private CoolerTelemetry telemetry=new CoolerTelemetry();
    private String lastText="";
    private final Runnable timeout=()->end("连接超时。请确认散热器已供电，并断开其他蓝牙控制应用。");
    private final Runnable firstFrameTimeout=()->{
        if(subscribed&&!received)status("已订阅，但未收到兼容数据。可断开后重连。");
    };
    private final Runnable expire=this::render;
    private final Runnable scanDone=this::choose;

    CoolerReader(Activity activity,ControlCenterView view){this.activity=activity;this.view=view;}
    private void status(String s){lastText=s;view.coolerStatus(s,active || permissionPending);}
    void toggle(){
        if(active||permissionPending){end("已断开");return;}
        String[] perms=Build.VERSION.SDK_INT>=31
            ?new String[]{Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT}
            :new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
        boolean missing=false;
        for(String p:perms)missing|=activity.checkSelfPermission(p)!=PackageManager.PERMISSION_GRANTED;
        if(missing){
            permissionPending=true; status("等待蓝牙权限");
            activity.requestPermissions(perms,PERMISSION_REQUEST);
        }else start();
    }
    void permissionResult(int[] grants){
        if(!permissionPending)return;
        permissionPending=false;
        if(grants.length==0){end("未授予蓝牙权限");return;}
        for(int n:grants)if(n!=PackageManager.PERMISSION_GRANTED){end("未授予蓝牙权限，仍可正常使用电视模式。");return;}
        start();
    }
    void leave(){if(active||permissionPending)end("已断开");}
    private void start(){
        final int e=++epoch;
        active=true;
        try{
            BluetoothManager bm=activity.getSystemService(BluetoothManager.class);
            BluetoothAdapter a=bm==null?null:bm.getAdapter();
            if(a==null||!a.isEnabled()||(scanner=a.getBluetoothLeScanner())==null){end("请先打开手机蓝牙");return;}
            scan=new ScanCallback(){
                @Override public void onScanResult(int type,ScanResult r){main.post(()->found(e,r));}
                @Override public void onBatchScanResults(List<ScanResult> rs){main.post(()->{for(ScanResult r:rs)found(e,r);});}
                @Override public void onScanFailed(int code){main.post(()->{if(e==epoch && scan==this)end("扫描失败："+code);});}
            };
            scanner.startScan(null,new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(),scan);
            status("正在附近查找红魔 8 Pro…");
            main.postDelayed(scanDone,6000);
        }catch(RuntimeException ex){end("无法启动蓝牙扫描，请检查权限与蓝牙状态");}
    }
    private void found(int e,ScanResult result){
        if(e!=epoch||scan==null||result==null||result.getScanRecord()==null)return;
        try{
            ScanRecord r=result.getScanRecord();
            if(CoolerTelemetry.identifies8Pro(r.getDeviceName(),r.getManufacturerSpecificData(NUBIA))){
                BluetoothDevice d=result.getDevice();
                matches.put(d.getAddress(),d);
            }
        }catch(SecurityException ex){end("蓝牙权限已撤销");}
    }
    private void stopScan(){
        if(scanner!=null&&scan!=null)try{scanner.stopScan(scan);}catch(RuntimeException ignored){}
        scanner=null;scan=null;main.removeCallbacks(scanDone);
    }
    private void choose(){
        stopScan();
        if(matches.isEmpty()){end("未找到红魔 8 Pro。确认已供电，且未被头玩等应用占用。");return;}
        List<BluetoothDevice> choices=new ArrayList<>(matches.values());matches.clear();
        if(choices.size()==1){connect(choices.get(0));return;}
        int e=epoch;
        String[] names=new String[choices.size()];
        try{for(int i=0;i<names.length;i++){String addr=choices.get(i).getAddress();names[i]="红魔 8 Pro · "+addr.substring(addr.length()-5);}}
        catch(RuntimeException ex){end("无法识别附近设备");return;}
        chooser=new AlertDialog.Builder(activity).setTitle("选择散热器").setItems(names,(d,i)->{if(e==epoch){chooser=null;connect(choices.get(i));}})
            .setOnCancelListener(d->{if(e==epoch)end("已取消连接");}).show();
        status("请选择要连接的散热器");
    }
    private void connect(BluetoothDevice device){
        final int e=epoch;
        status("已找到设备，正在连接…"); deadline(15000);
        try{
            gatt=device.connectGatt(activity,false,new BluetoothGattCallback(){
                private void dispatch(BluetoothGatt source,Runnable job){main.post(()->{
                    if(epoch!=e||gatt!=source)return;
                    try{job.run();}catch(RuntimeException ex){end("蓝牙操作失败，请重新连接");}
                });}
                @Override public void onConnectionStateChange(BluetoothGatt g,int code,int state){dispatch(g,()->{
                    if(code!=BluetoothGatt.GATT_SUCCESS||state==BluetoothProfile.STATE_DISCONNECTED){end("设备已断开（"+code+"）");return;}
                    if(state==BluetoothProfile.STATE_CONNECTED){
                        status("正在核对设备服务…");deadline(10000);
                        if(!g.discoverServices())end("无法读取设备服务");
                    }
                });}
                @Override public void onServicesDiscovered(BluetoothGatt g,int code){dispatch(g,()->subscribe(g,code));}
                @Override public void onDescriptorWrite(BluetoothGatt g,BluetoothGattDescriptor d,int code){dispatch(g,()->{
                    if(!CCCD.equals(d.getUuid())||d.getCharacteristic()!=stream)return;
                    if(code!=BluetoothGatt.GATT_SUCCESS){end("设备拒绝只读订阅："+code);return;}
                    subscribed=true;main.removeCallbacks(timeout);status("已订阅  ·  等待首个读数");main.postDelayed(firstFrameTimeout,12000);
                });}
                private void data(BluetoothGatt g,BluetoothGattCharacteristic c,byte[] data){
                    byte[] bytes=data==null?null:data.clone();
                    dispatch(g,()->{if(stream==c&&subscribed&&telemetry.update(bytes,SystemClock.elapsedRealtime())){received=true; main.removeCallbacks(firstFrameTimeout);render();}});
                }
                @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c,byte[] v){data(g,c,v);}
                @SuppressWarnings("deprecation")
                @Override public void onCharacteristicChanged(BluetoothGatt g,BluetoothGattCharacteristic c){data(g,c,c.getValue());}
            },BluetoothDevice.TRANSPORT_LE);
            if(gatt==null)end("无法创建蓝牙连接");
        }catch(RuntimeException ex){end("无法连接散热器，请检查蓝牙权限");}
    }
    @SuppressWarnings("deprecation")
    private void subscribe(BluetoothGatt g,int code){
        BluetoothGattService svc=code==BluetoothGatt.GATT_SUCCESS?g.getService(SERVICE):null;
        stream=svc==null?null:svc.getCharacteristic(STREAM);
        BluetoothGattDescriptor d=stream==null?null:stream.getDescriptor(CCCD);
        if(d==null||(stream.getProperties()&BluetoothGattCharacteristic.PROPERTY_NOTIFY)==0){end("设备未提供兼容的遥测服务");return;}
        if(!g.setCharacteristicNotification(stream,true)){end("不能启用本地遥测通知");return;}
        // Only write the standard notification subscription. Never write a vendor characteristic.
        boolean accepted;
        if(Build.VERSION.SDK_INT>=33)accepted=g.writeDescriptor(d,BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)==BluetoothStatusCodes.SUCCESS;
        else accepted=d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)&&g.writeDescriptor(d);
        if(!accepted){end("订阅请求未提交");return;}
        status("正在订阅设备读数…");deadline(10000);
    }
    private void deadline(int ms){main.removeCallbacks(timeout);main.postDelayed(timeout,ms);}
    private static String val(Integer n,String unit){return n==null?"—":n+unit;}
    private void render(){
        if(!subscribed)return;
        long now=SystemClock.elapsedRealtime();
        String t="散热器估温 "+val(telemetry.temperature(now)," °C")+"   ·   风扇 "+val(telemetry.rpm(now)," RPM")
          +"\n设备上报功率 "+val(telemetry.watts(now)," W")+"   ·   非手机温度";
        if(telemetry.temperature(now)==null && telemetry.rpm(now)==null && telemetry.watts(now)==null)
            t="已订阅  ·  超过 15 秒没有新读数";
        if(!t.equals(lastText))status(t);
        main.removeCallbacks(expire);long delay=telemetry.untilExpiry(now);
        if(delay!=Long.MAX_VALUE)main.postDelayed(expire,delay);
    }
    private void end(String reason){
        epoch++; active=false;permissionPending=false;subscribed=false;received=false;
        main.removeCallbacks(firstFrameTimeout);
        main.removeCallbacks(timeout);main.removeCallbacks(expire);stopScan();
        if(chooser!=null){chooser.dismiss();chooser=null;}
        if(gatt!=null){
            BluetoothGatt old=gatt;gatt=null;
            try{old.disconnect();}catch(RuntimeException ignored){}
            try{old.close();}catch(RuntimeException ignored){}
        }
        stream=null;matches.clear();telemetry=new CoolerTelemetry();status(reason);
    }
}
