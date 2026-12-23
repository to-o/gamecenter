package gamecenter.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.PowerManager;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import gamecenter.core.MonitorAccess;
import java.util.Locale;
import java.util.function.Consumer;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Device telemetry remains visually and behaviorally separate from TV controls. */
final class DeviceStatusCard extends LinearLayout {
    private static final int TEXT=0xfff2f8ff, CYAN=0xff77e8ff, MUTED=0xffb3c5dc, WARN=0xffffd594;
    private final TextView battery, note, overview, advanced, sensor, source;
    private final Button details, permission;
    private final LinearLayout pane;
    private String charge="充电状态待检测", heat="温控待检测";
    private boolean expanded;
    private Consumer<Boolean> detailsAction;
    private Runnable navigate,windowStateAction;
    private Consumer<Boolean> shownAction;

    DeviceStatusCard(Context c){
        super(c);
        setOrientation(VERTICAL);
        setPadding(dp(12),dp(7),dp(12),dp(7));
        setBackground(fill(0xff14263a,0xff112034,16,0xff2a465e));
        LinearLayout row=new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        addView(row,new LayoutParams(MATCH_PARENT,WRAP_CONTENT));
        LinearLayout readouts=new LinearLayout(c);
        readouts.setOrientation(VERTICAL);
        row.addView(readouts,new LayoutParams(0,WRAP_CONTENT,1));
        battery=label("电池待检测",16,TEXT,true);
        battery.setAccessibilityHeading(true);
        readouts.addView(battery,new LayoutParams(MATCH_PARENT,WRAP_CONTENT));
        note=label(charge+" · "+heat,12,MUTED,false);
        readouts.addView(note,new LayoutParams(MATCH_PARENT,WRAP_CONTENT));
        details=button("监测详情");
        LayoutParams p=new LayoutParams(WRAP_CONTENT,WRAP_CONTENT);
        p.leftMargin=dp(6);
        row.addView(details,p);
        details.setOnClickListener(v->{if(navigate!=null)navigate.run();});
        LinearLayout monitorRow=new LinearLayout(c);
        monitorRow.setGravity(Gravity.CENTER_VERTICAL);
        add(this,monitorRow,1);
        overview=label("",13,CYAN,true);
        monitorRow.addView(overview,new LayoutParams(0,WRAP_CONTENT,1));
        permission=button("连接监测");
        LayoutParams action=new LayoutParams(WRAP_CONTENT,WRAP_CONTENT);
        action.leftMargin=dp(6);
        monitorRow.addView(permission,action);

        pane=new LinearLayout(c);
        pane.setOrientation(VERTICAL);
        add(this,pane,7);
        advanced=label("",13,TEXT,false);
        add(pane,advanced,2);
        sensor=label("",13,TEXT,false);
        sensor.setVisibility(GONE);
        add(pane,sensor,2);
        source=label("",12,MUTED,false);
        source.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        add(pane,source,3);
        expand();
    }
    private void expand(){
        pane.setVisibility(expanded?VISIBLE:GONE);
        set(details,expanded?"返回首页":"监测详情");
    }
    void setDetailsAction(Consumer<Boolean> action){detailsAction=action;}
    void setNavigate(Runnable action){navigate=action;}
    void setShownAction(Consumer<Boolean> action){shownAction=action;}
    void setWindowStateAction(Runnable action){windowStateAction=action;}
    @Override protected void onWindowVisibilityChanged(int visibility){
        super.onWindowVisibilityChanged(visibility);
        if(windowStateAction!=null)windowStateAction.run();
    }
    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        if(windowStateAction!=null)windowStateAction.run();
    }
    @Override protected void onDetachedFromWindow(){
        super.onDetachedFromWindow();
        if(windowStateAction!=null)windowStateAction.run();
    }
    void shown(boolean value){if(shownAction!=null)shownAction.accept(value);}
    void pageExpanded(boolean active){
        if(expanded==active)return;
        expanded=active;expand();
        if(detailsAction!=null)detailsAction.accept(active);
    }
    void setMonitorAction(Runnable action){permission.setOnClickListener(v->action.run());}
    void battery(int percent,int tenths,int status,int plugged){
        set(battery,"电池 "+percent(percent)+" · "+(tenths==Integer.MIN_VALUE?"温度待检测":celsius(tenths/10.0)));
        charge=switch(status){
            case BatteryManager.BATTERY_STATUS_CHARGING -> "正在充电";
            case BatteryManager.BATTERY_STATUS_FULL -> plugged>0?"已充满 · 接电":"已充满";
            case BatteryManager.BATTERY_STATUS_NOT_CHARGING, BatteryManager.BATTERY_STATUS_DISCHARGING ->
                plugged>0?"接电 · 未充电":plugged==0?"未充电":"充电待检测";
            default -> plugged>0?"已接电":"充电待检测";
        };
        set(note,charge+" · "+heat);
    }
    void thermal(int status){
        heat=switch(status){
            case PowerManager.THERMAL_STATUS_NONE -> "温控：未报告限制";
            case PowerManager.THERMAL_STATUS_LIGHT -> "温控：轻度";
            case PowerManager.THERMAL_STATUS_MODERATE -> "温控：中度";
            case PowerManager.THERMAL_STATUS_SEVERE -> "温控：重度";
            case PowerManager.THERMAL_STATUS_CRITICAL -> "温控：危急";
            case PowerManager.THERMAL_STATUS_EMERGENCY -> "温控：紧急";
            case PowerManager.THERMAL_STATUS_SHUTDOWN -> "温控：即将关机";
            default -> "温控待检测";
        };
        note.setTextColor(status>=PowerManager.THERMAL_STATUS_SEVERE?WARN:MUTED);
        set(note,charge+" · "+heat);
    }
    void reading(Bundle b,MonitorAccess access,boolean waiting,String reason){
        int cpu=b==null?-1:b.getInt("cpu",-1),gpu=b==null?-1:b.getInt("gpu",-1);
        long current=b==null?-1:b.getLong("clockHz",-1),cap=b==null?-1:b.getLong("ceilingHz",-1);
        boolean allowed=access==MonitorAccess.GRANTED;
        String cpuWord=cpu<0&&b!=null&&b.getBoolean("cpuSource")?"采样中":percent(cpu);
        String state=waiting?"监测连接中":switch(access){
            case FRESH -> "连接后显示 CPU / GPU";
            case RETRY -> "监测未连接";
            case OFF -> "详细监测已关闭";
            case GRANTED -> "CPU "+cpuWord+" · GPU "+percent(gpu)+(current>0?" · "+mhz(current):"");
        };
        set(overview,state);
        if(!reason.isEmpty()){
            overview.setContentDescription(state+"。"+reason);
        }else overview.setContentDescription(null);
        set(advanced,"整机 GPU 当前频率："+mhz(current)+"\nGPU 驱动频率上限："+mhz(cap));
        String help=waiting?"如出现 Magisk 窗口，请确认是否允许；不会启动电视模式。":allowed?
            "仅在小屏可见且亮起时读取：首页约 5 秒，详情约 2 秒。GPU 是整机总负载。— 表示暂无读数。":
            "详细负载独立授权，不启动电视模式。";
        set(source,reason.isEmpty()?help:reason+"\n"+help);
        set(permission,waiting?"取消":allowed&&!reason.isEmpty()?"重新连接":allowed?"停用":access==MonitorAccess.RETRY?"重新连接":
            access==MonitorAccess.OFF?"启用监测":"连接监测");
        permission.setContentDescription(waiting?"取消监测连接":allowed&&!reason.isEmpty()?"重新连接监测":allowed?"停用详细监测":
            access==MonitorAccess.RETRY?"重新连接监测":"启用详细监测");
    }
    void temperatures(Bundle b,boolean awaiting){
        sensor.setVisibility(b!=null||awaiting?VISIBLE:GONE);
        set(sensor,awaiting?"等待机身 / AP 温度读数…":b==null?"":"机身温度："+celsius(b.getFloat("skinC",Float.NaN))+
            "\n处理器（AP）传感器："+celsius(b.getFloat("apC",Float.NaN))+"\n展开详情时单次读取。");
    }
    private static String celsius(double n){return Double.isFinite(n)?String.format(Locale.ROOT,"%.1f°C",n):"—";}
    private static String percent(int n){return n<0||n>100?"—":n+"%";}
    private static String mhz(long n){return n>=1_000_000&&n<=10_000_000_000L?Math.round(n/1_000_000.0)+" MHz":"—";}
    private int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private static void set(TextView t,String v){if(!v.contentEquals(t.getText()))t.setText(v);}
    private void add(LinearLayout group,android.view.View child,int gap){
        LayoutParams layout=new LayoutParams(MATCH_PARENT,WRAP_CONTENT);
        layout.topMargin=dp(gap);group.addView(child,layout);
    }
    private TextView label(String value,int size,int color,boolean bold){
        TextView t=new TextView(getContext());t.setText(value);t.setTextSize(size);t.setTextColor(color);
        if(bold)t.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));return t;
    }
    private Button button(String value){
        Button b=new Button(getContext());
        b.setText(value);b.setAllCaps(false);b.setTextSize(13);
        b.setMinHeight(dp(48));b.setMinimumHeight(dp(48));b.setMinWidth(dp(48));b.setMinimumWidth(dp(48));
        b.setPadding(dp(8),dp(5),dp(8),dp(5));b.setBackgroundTintList(null);b.setStateListAnimator(null);
        int[][] states={{android.R.attr.state_focused},{android.R.attr.state_pressed},{}};
        StateListDrawable bg=new StateListDrawable();
        bg.addState(states[0],fill(0xffddf6ff,0xffb4eefd,12,CYAN));
        bg.addState(states[1],fill(0xff2a4663,0xff2a4663,12,CYAN));
        bg.addState(states[2],fill(0xff192f46,0xff192f46,12,0xff38566e));
        b.setTextColor(new ColorStateList(states,new int[]{0xff071622,TEXT,CYAN}));
        b.setBackground(bg);return b;
    }
    private GradientDrawable fill(int a,int b,int radius,int border){
        GradientDrawable d=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{a,b});
        d.setCornerRadius(dp(radius));d.setStroke(dp(1),border);return d;
    }
}
