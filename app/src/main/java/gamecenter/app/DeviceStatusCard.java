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
        details.setOnClickListener(v->{
            expanded=!expanded; expand();
            if(detailsAction!=null)detailsAction.accept(expanded);
        });
        overview=label("",13,CYAN,true);
        add(this,overview,3);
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
        permission=button("开启详细监测");
        add(pane,permission,5);
        expand();
    }
    private void expand(){
        pane.setVisibility(expanded?VISIBLE:GONE);
        set(details,expanded?"收起详情":"监测详情");
        details.setStateDescription(expanded?"已展开":"已折叠");
    }
    void setDetailsAction(Consumer<Boolean> action){detailsAction=action;}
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
    void reading(Bundle b,boolean allowed,boolean waiting,String reason){
        int cpu=b==null?-1:b.getInt("cpu",-1),gpu=b==null?-1:b.getInt("gpu",-1);
        long current=b==null?-1:b.getLong("clockHz",-1),cap=b==null?-1:b.getLong("ceilingHz",-1);
        set(overview,allowed?"CPU "+percent(cpu)+" · GPU "+percent(gpu)+(current>0?" · "+mhz(current):""):"");
        overview.setVisibility(allowed?VISIBLE:GONE);
        set(advanced,"GPU 当前频率："+mhz(current)+"\nGPU 驱动频率上限："+mhz(cap));
        String state=waiting?"等待只读权限，不启动电视模式。":allowed?
            "仅本页面前台约每 2 秒刷新。— 表示暂无可用读数。":
            "详细负载未授权。授权后自动读取，不启动电视模式。";
        set(source,reason.isEmpty()?state:reason+"\n"+state);
        set(permission,waiting?"取消授权请求":allowed?"停用详细监测":"开启详细监测");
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
