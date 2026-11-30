package gamecenter.app;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Locale;

/** Native, adaptive control center. No system mutations or IPC in this view. */
final class ControlCenterView extends LinearLayout {
    private static final int BG=0xff080f20, PANEL=0xff111e34, BORDER=0xff283e5d,
        WHITE=0xffedf5ff, MUTED=0xffa4b6ce, CYAN=0xff4bd9f4, PURPLE=0xffb5a0ff,
        GREEN=0xff65e5a2, AMBER=0xffffcb76, RED=0xffff899d;
    private final Activity activity;
    private final boolean wide;
    private final boolean dual;
    private final ScrollView scroll;
    private final LinearLayout content, controls, options, metrics, detailRows;
    private final TextView message, serviceValue, serviceSub, hdmiValue, hdmiSub, padValue, padSub, policyValue, policySub;
    private final TextView displays, pads, logs, recent, reason;
    private final Map<String,TextView> fields=new LinkedHashMap<>();
    private final Map<String,View> anchors=new LinkedHashMap<>();
    private final Map<String,Button> nav=new LinkedHashMap<>();
    private final Map<String,Button> actions=new LinkedHashMap<>();
    private Bundle data;
    private boolean connected, pending, auto, run, trial;
    private String selected="overview";

    ControlCenterView(Activity a) {
        super(a); activity=a;
        int w=a.getResources().getConfiguration().screenWidthDp;
        wide=w>=1000; dual=w>=700;
        setOrientation(wide?HORIZONTAL:VERTICAL);
        setBackground(gradient(new int[]{BG,0xff101c3c,BG},0,0));
        setPadding(dp(wide?14:10),dp(12),dp(wide?14:10),dp(12));
        LinearLayout sidebar=vertical();
        sidebar.setPadding(dp(10),dp(12),dp(10),dp(12));
        sidebar.setBackground(gradient(new int[]{0xff172748,0xff101a32},18,BORDER));
        if(wide) {
            addView(sidebar,new LayoutParams(dp(160),-1));
            TextView logo=text("◈",36,CYAN,true);
            logo.setGravity(Gravity.CENTER); sidebar.addView(logo,lp(-1,dp(48)));
            TextView brand=text("GameCenter",19,WHITE,true);
            brand.setGravity(Gravity.CENTER); sidebar.addView(brand);
            TextView label=text("CONTROL CENTER",10,MUTED,true);
            label.setGravity(Gravity.CENTER);sidebar.addView(label);
            space(sidebar,24);
        } else {
            addView(sidebar,lp(-1,-2));
            sidebar.setPadding(dp(6),dp(6),dp(6),dp(6));
        }
        LinearLayout navigation=wide?vertical():horizontal();
        sidebar.addView(navigation,lp(-1,-2));
        String[][] items={{"overview","总览"},{"devices","设备"},{"controls","控制"},{"diagnostics","诊断"},{"logs","日志"},{"settings","设置"}};
        for(String[] item:items) {
            Button b=styledButton(item[1],CYAN,true);
            b.setTag(item[0]);
            b.setOnClickListener(v->navigate(item[0]));
            LayoutParams p=wide?lp(-1,dp(48)):new LayoutParams(0,dp(48),1);
            p.setMargins(dp(2),dp(3),dp(2),dp(3));
            navigation.addView(b,p);nav.put(item[0],b);
        }
        if(wide) {
            View fill=new View(a);sidebar.addView(fill,new LayoutParams(1,0,1));
            TextView hint=text("方向键  ·  移动\n确认键  ·  操作\n返回键  ·  退出",12,MUTED,false);
            hint.setLineSpacing(dp(4),1);sidebar.addView(hint);
        }
        scroll=new ScrollView(a);scroll.setFillViewport(true);scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        LayoutParams sc=wide?new LayoutParams(0,-1,1):new LayoutParams(-1,0,1);
        if(wide)sc.leftMargin=dp(16);else sc.topMargin=dp(10);
        addView(scroll,sc);
        content=vertical();content.setPadding(dp(2),dp(2),dp(2),dp(8));
        scroll.addView(content,new ScrollView.LayoutParams(-1,-2));
        LinearLayout header=horizontal(); header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout title=vertical();
        title.addView(text("GameCenter 控制中心",wide?26:23,WHITE,true));
        title.addView(text("游戏中心  /  设备与服务管理",12,MUTED,false));
        header.addView(title,new LayoutParams(0,-2,1));
        TextView version=text("v"+BuildConfig.VERSION_NAME.replace("-candidate",""),12,CYAN,true);
        version.setPadding(dp(12),dp(7),dp(12),dp(7));version.setBackground(gradient(new int[]{0xff183c58,0xff152c49},20,0xff33607e));header.addView(version);
        content.addView(header);anchors.put("overview",header);space(content,14);
        metrics=vertical();content.addView(metrics);
        LinearLayout[] cards=new LinearLayout[4];
        String[] names={"ROOT 服务","外接显示器","手柄设备","启动策略"};
        String[] icons={"▣","▤","✛","↗"};
        int[] colors={CYAN,CYAN,PURPLE,PURPLE};
        TextView[] values=new TextView[4],subs=new TextView[4];
        for(int i=0;i<4;i++){
            LinearLayout card=vertical();card.setPadding(dp(13),dp(11),dp(13),dp(11));
            card.setBackground(gradient(i<2?new int[]{0xff16344a,0xff142439}:new int[]{0xff27264c,0xff1b213c},16,i<2?0xff31556e:0xff4a4277));
            card.addView(text(icons[i]+"  "+names[i],13,colors[i],true));
            values[i]=text("未读取",20,WHITE,true);values[i].setMaxLines(2);card.addView(values[i]);
            subs[i]=text("连接服务后获取",12,MUTED,false);subs[i].setMaxLines(3);card.addView(subs[i]);cards[i]=card;
        }
        serviceValue=values[0];serviceSub=subs[0];hdmiValue=values[1];hdmiSub=subs[1];
        padValue=values[2];padSub=subs[2];policyValue=values[3];policySub=subs[3];
        if(wide)rowCards(metrics,cards,0,4);else {rowCards(metrics,cards,0,2);rowCards(metrics,cards,2,4);}
        space(content,8);
        LinearLayout body=dual?horizontal():vertical();body.setGravity(Gravity.TOP);
        content.addView(body,lp(-1,-2));
        LinearLayout left=vertical(),right=vertical();
        if(dual){body.addView(left,new LayoutParams(0,-2,3));LayoutParams rp=new LayoutParams(0,-2,2);rp.leftMargin=dp(12);body.addView(right,rp);}
        else {body.addView(left,lp(-1,-2));body.addView(right,lp(-1,-2));}
        LinearLayout actionCard=panel("快速操作","服务生命周期与外屏恢复",CYAN);
        left.addView(actionCard);anchors.put("controls",actionCard);
        controls=vertical();actionCard.addView(controls);
        space(left,12);
        LinearLayout settings=panel("启动与高级设置","试验操作需明确授权；不会自动开启",PURPLE);
        left.addView(settings);anchors.put("settings",settings);
        options=vertical();settings.addView(options);
        space(left,12);
        LinearLayout recentPanel=panel("最近运行日志","仅显示本次服务返回的记录",CYAN);
        recent=text("暂无记录",12,MUTED,false);recent.setLineSpacing(dp(4),1);
        recentPanel.addView(recent);left.addView(recentPanel);space(left,12);
        LinearLayout diag=panel("系统状态","最后一次已确认的服务观测",CYAN);
        right.addView(diag);anchors.put("diagnostics",diag);
        detailRows=vertical();diag.addView(detailRows);
        String[][] labels={{"mode","运行模式"},{"state","核心状态"},{"userUnlocked","用户解锁"},{"route","输入路由"},{"frontend","外屏前台"},{"focus","显示焦点"},{"pending","待执行"},{"home","Home 事件源"},{"owned","本进程绑定"},{"unresolved","待核对记录"},{"error","检测异常"}};
        for(String[] label:labels){
            LinearLayout row=horizontal();row.setGravity(Gravity.TOP);row.setPadding(0,dp(7),0,dp(7));
            TextView k=text(label[1],13,MUTED,false),v=text("—",13,WHITE,true);
            row.addView(k,new LayoutParams(0,-2,1));v.setGravity(Gravity.END);
            row.addView(v,new LayoutParams(0,-2,1));detailRows.addView(row);fields.put(label[0],v);
            View line=new View(a);line.setBackgroundColor(0xff26354d);detailRows.addView(line,lp(-1,dp(1)));
        }
        reason=text("连接服务后显示详细诊断。",12,MUTED,false);reason.setPadding(0,dp(10),0,0);diag.addView(reason);
        space(right,12);
        LinearLayout device=panel("设备详情","枚举不代表手柄已绑定或可操作",PURPLE);
        content.addView(device);anchors.put("devices",device);
        device.addView(text("显示器",14,CYAN,true));displays=text("尚未读取",14,WHITE,false);displays.setPadding(0,dp(6),0,dp(12));device.addView(displays);
        device.addView(text("游戏手柄",14,PURPLE,true));pads=text("尚未读取",14,WHITE,false);pads.setPadding(0,dp(6),0,0);device.addView(pads);
        space(content,12);
        LinearLayout logPanel=panel("完整运行日志","最多 80 条 · 可选择复制",CYAN);
        content.addView(logPanel);anchors.put("logs",logPanel);
        logs=text("暂无记录",13,WHITE,false);logs.setTypeface(Typeface.MONOSPACE);logs.setTextIsSelectable(true);logs.setLineSpacing(dp(4),1);logPanel.addView(logs);
        space(content,12);
        message=text("试验版默认只读；必须明确启用系统操作。",13,CYAN,false);
        message.setPadding(dp(13),dp(12),dp(13),dp(12));message.setBackground(gradient(new int[]{0xff122f49,0xff12243b},12,0xff31567b));
        // Keep action feedback on screen while navigating long content.
        if(wide) { space(sidebar,12); sidebar.addView(message,lp(-1,-2)); }
        else { addView(message,lp(-1,-2)); }
        updateNav();
        redraw();
    }
    private int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private LayoutParams lp(int w,int h){return new LayoutParams(w,h);}
    private LinearLayout vertical(){LinearLayout l=new LinearLayout(activity);l.setOrientation(VERTICAL);return l;}
    private LinearLayout horizontal(){LinearLayout l=new LinearLayout(activity);l.setOrientation(HORIZONTAL);return l;}
    private void space(LinearLayout l,int h){l.addView(new View(activity),lp(1,dp(h)));}
    private TextView text(String s,float size,int color,boolean bold){
        TextView t=new TextView(activity);t.setText(s);t.setTextSize(size);t.setTextColor(color);
        t.setTypeface(Typeface.create("sans-serif",bold?Typeface.BOLD:Typeface.NORMAL));t.setIncludeFontPadding(false);return t;
    }
    private GradientDrawable gradient(int[] colors,int radius,int stroke){
        GradientDrawable d=new GradientDrawable(GradientDrawable.Orientation.TL_BR,colors);d.setCornerRadius(dp(radius));
        if(stroke!=0)d.setStroke(dp(1),stroke);return d;
    }
    private GradientDrawable tile(int color,int edge,int width){
        GradientDrawable d=gradient(new int[]{color,0xff17243d},12,0);d.setStroke(dp(width),edge);return d;
    }
    private Button styledButton(String title,int accent,boolean navigation){
        Button b=new Button(activity);b.setText(title);b.setAllCaps(false);b.setTextSize(navigation?14:15);
        b.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(48));b.setMinimumHeight(dp(48));b.setPadding(dp(8),dp(6),dp(8),dp(6));
        b.setStateListAnimator(null);b.setFocusable(true);b.setFocusableInTouchMode(false);b.setId(View.generateViewId());
        b.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},new int[]{0xff71809a,WHITE}));
        StateListDrawable state=new StateListDrawable();
        state.addState(new int[]{-android.R.attr.state_enabled},tile(0xff182238,0xff28344a,1));
        state.addState(new int[]{android.R.attr.state_focused},tile(0xff205276,accent,3));
        state.addState(new int[]{android.R.attr.state_pressed},tile(0xff284764,accent,2));
        state.addState(new int[]{android.R.attr.state_selected},tile(0xff1a4266,0xff4597bd,2));
        state.addState(new int[]{},tile(navigation?0xff17233c:0xff23365a,0xff354d73,1));
        b.setBackground(state);
        return b;
    }
    private LinearLayout panel(String title,String subtitle,int color){
        LinearLayout l=vertical();l.setPadding(dp(14),dp(12),dp(14),dp(14));
        l.setBackground(gradient(new int[]{PANEL,0xff0e192d},16,BORDER));
        l.addView(text(title,19,color,true));TextView sub=text(subtitle,12,MUTED,false);sub.setPadding(0,dp(4),0,dp(10));l.addView(sub);return l;
    }
    private void rowCards(LinearLayout parent,LinearLayout[] cards,int first,int end){
        LinearLayout row=horizontal();
        for(int i=first;i<end;i++){LayoutParams p=new LayoutParams(0,-1,1);p.setMargins(0,0,dp(i==end-1?0:10),dp(8));row.addView(cards[i],p);}
        parent.addView(row,lp(-1,-2));
    }
    private void navigate(String key){
        selected=key;updateNav();View v=anchors.get(key);
        if(v!=null)scroll.post(()->{android.graphics.Rect r=new android.graphics.Rect();v.getDrawingRect(r);content.offsetDescendantRectToMyCoords(v,r);scroll.smoothScrollTo(0,r.top);});
    }
    private void updateNav(){for(var e:nav.entrySet())e.getValue().setSelected(e.getKey().equals(selected));}
    Button action(String key,String label,View.OnClickListener click){
        boolean advanced=key.equals("auto")||key.equals("trial")||key.equals("recover");
        LinearLayout container=advanced?options:controls;
        int color=key.equals("stop")?RED:(advanced||key.equals("restart")?PURPLE:CYAN);
        Button b=styledButton(label,color,false);b.setOnClickListener(click);actions.put(key,b);
        LinearLayout row;
        int n=container.getChildCount();
        boolean pair=dual;
        if(pair&&n>0&&((LinearLayout)container.getChildAt(n-1)).getChildCount()==1)row=(LinearLayout)container.getChildAt(n-1);
        else {row=horizontal();container.addView(row,lp(-1,-2));}
        LayoutParams p=new LayoutParams(0,-2,1);p.setMargins(dp(3),dp(4),dp(3),dp(4));row.addView(b,p);
        return b;
    }
    TextView message(){return message;}
    void initialFocus(){Button b=actions.get("start");if(b!=null)b.requestFocus();}
    void connection(boolean connected,boolean pending,boolean auto,boolean run,boolean trial){
        this.connected=connected;this.pending=pending;this.auto=auto;this.run=run;this.trial=trial;
        if(!connected)data=null;
        redraw();
    }
    void snapshot(Bundle b){data=b==null?null:new Bundle(b);redraw();}
    private String get(String key,String fallback){return data==null?fallback:data.getString(key,fallback);}
    private void value(TextView t,String val,int color){t.setText(val);t.setTextColor(color);}
    private void field(String key,String val,int color){value(fields.get(key),val,color);}
    private String friendly(String state){
        return switch(state){case "READY"->"就绪";case "GAMING"->"游戏中";case "DEGRADED"->"待检查";case "CONFIGURING"->"配置中";case "RECOVERING"->"恢复中";case "STOPPED"->"已停止";case "IDLE"->"待机";case "WAIT_UNLOCK"->"等待解锁";case "WAIT_SYSTEM"->"等待系统";default->state;};
    }
    private void redraw(){
        value(serviceValue,pending?"处理中":connected?"已连接":"未连接",connected?GREEN:MUTED);
        serviceSub.setText(data==null?(run?"已保存运行意图 · 状态待确认":"无已验证的服务状态"):"PID "+data.getInt("pid",-1)+"  ·  UID "+data.getInt("rootUid",-1));
        boolean known=data!=null&&data.getBoolean("hdmiKnown",false);
        String hd=get("hdmi","");
        value(hdmiValue,!known?"未确认":hd.isEmpty()?"未连接":"HDMI 已连接",known&&!hd.isEmpty()?GREEN:MUTED);
        float hz=data==null?0:data.getFloat("refreshHz",0);
        hdmiSub.setText(!known?"等待有效显示观测":hd.isEmpty()?"暂无物理外屏":hd+(hz>0?String.format(Locale.ROOT," · %.0fHz",hz):""));
        String pad=get("gamepads","unknown").trim();
        int count=pad.isEmpty()||pad.equals("unknown")?-1:pad.equals("none visible")?0:pad.split("\\R").length;
        value(padValue,count<0?"未确认":count+" 个设备",count>0?CYAN:MUTED);
        padSub.setText(count<0?"等待输入枚举":count==0?"等待手柄连接":"路由："+get("route","UNKNOWN"));
        value(policyValue,auto?"开机自启":"手动启动",auto?CYAN:WHITE);
        policySub.setText((auto?"AUTO_":"MANUAL_")+(run?"RUN":"STOP")+(auto?" · 已保存意图":""));
        String state=get("state","—");
        field("mode",data==null?"—":data.getBoolean("readOnly",true)?"只读":"试验写入",data!=null&&!data.getBoolean("readOnly",true)?AMBER:WHITE);
        field("state",state.equals("—")?"—":friendly(state)+" / "+state,state.equals("READY")||state.equals("GAMING")?GREEN:state.equals("DEGRADED")?AMBER:WHITE);
        String unlocked=get("userUnlocked","—");
        field("userUnlocked",unlocked.equals("true")?"已解锁":unlocked.equals("false")?"未解锁":unlocked,WHITE);
        field("route",get("route","—"),WHITE);field("frontend",get("frontend","—"),WHITE);
        field("focus",get("focus","—"),WHITE);field("pending",get("pending","—"),WHITE);
        field("home",data==null?"—":data.getBoolean("homeObserver")?"运行中":"未运行",WHITE);
        field("owned",data==null?"—":String.valueOf(data.getInt("ownedRoutes",-1)),WHITE);
        field("unresolved",data==null||data.getInt("unresolvedRoutes",-1)<0?"未确认":String.valueOf(data.getInt("unresolvedRoutes")),data!=null&&data.getInt("unresolvedRoutes",0)>0?AMBER:WHITE);
        field("error",get("observationError",data==null?"—":"无"),WHITE);
        reason.setText(get("reason","连接服务后显示详细诊断。"));
        displays.setText(get("displays","尚未读取").trim());
        pads.setText(pad.equals("unknown")?"尚未确认":pad.equals("none visible")?"未检测到手柄":pad);
        String log=get("logs","").trim();logs.setText(log.isEmpty()?"暂无记录":log);
        String[] entries=log.split("\\R");StringBuilder b=new StringBuilder();
        if(!log.isEmpty())for(int i=Math.max(0,entries.length-4);i<entries.length;i++){
            if(b.length()>0)b.append('\n');
            String s=entries[i];if(s.length()>20&&s.charAt(10)=='T'){int split=s.indexOf(" ");if(split>0)s=s.substring(11,19)+"  "+s.substring(split+1);}
            b.append("•  ").append(s);
        }
        recent.setText(b.length()==0?"暂无记录":b.toString());
    }
}
