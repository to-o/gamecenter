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
    private static final int BG=0xff10151c, PANEL=0xff1b2532, BORDER=0xff304052,
        WHITE=0xffedf5ff, MUTED=0xffa4b6ce, CYAN=0xff60a5fa, PURPLE=0xffa78bfa,
        GREEN=0xff65e5a2, AMBER=0xffffcb76, RED=0xffff899d;
    private final Activity activity;
    private final boolean wide;
    private final boolean dual;
    private final boolean compact;
    private final int horizontalPad, topPad, bottomPad;
    private final LinearLayout primary;
    private Button mainStart, mainRepair;

    private final ScrollView scroll;
    private final LinearLayout content, controls, options, metrics, detailRows;
    private final TextView message, serviceValue, serviceSub, hdmiValue, hdmiSub, padValue, padSub, policyValue, policySub;
    private final TextView displays, pads, logs, recent, reason;
    private final Map<String,TextView> fields=new LinkedHashMap<>();
    private final Map<String,View> anchors=new LinkedHashMap<>();
    private final Map<String,Button> nav=new LinkedHashMap<>();
    private final Map<String,Button> actions=new LinkedHashMap<>();
    private final Map<gamecenter.core.CoreService.RemoteKey,Button> remoteButtons=new LinkedHashMap<>();
    private TextView remoteStatus;
    private Bundle data;
    private boolean connected, pending, run, confirmedStopped;
    private String selected="overview";

    private final LinearLayout quick;
    private final Map<String,LinearLayout> pages=new LinkedHashMap<>();
    ControlCenterView(Activity a) {
        super(a); activity=a;
        var cfg=a.getResources().getConfiguration();
        int w=cfg.screenWidthDp;
        wide=w>=1000; dual=w>=700;
        compact=w<500 || (w<700&&cfg.screenHeightDp<500);
        horizontalPad=dp(compact?10:wide?24:16);topPad=dp(compact?6:16);bottomPad=dp(compact?4:12);
        setOrientation(VERTICAL);setBackground(gradient(new int[]{BG,0xff111b2b,BG},0,0));
        setPadding(horizontalPad,topPad,horizontalPad,bottomPad);
        LinearLayout header=horizontal();header.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ImageView logo=new android.widget.ImageView(a);
        logo.setImageResource(gamecenter.app.R.drawable.ic_gamecenter);
        LayoutParams icon=lp(dp(compact?24:48),dp(compact?24:48));icon.rightMargin=dp(compact?7:12);header.addView(logo,icon);
        LinearLayout title=vertical();
        title.addView(text("GameCenter",compact?19:26,WHITE,true));
        if(!compact)title.addView(text("游戏中心 · 设备管理",13,MUTED,false));
        header.addView(title,new LayoutParams(0,-2,1));
        TextView ver=text("v"+BuildConfig.VERSION_NAME.replace("-candidate",""),13,CYAN,true);
        header.addView(ver);addView(header);space(this,compact?4:16);
        scroll=new ScrollView(a);scroll.setFillViewport(true);scroll.setVerticalScrollBarEnabled(false);
        addView(scroll,new LayoutParams(-1,0,1));
        content=vertical();scroll.addView(content,new ScrollView.LayoutParams(-1,-2));
        for(String key:new String[]{"overview","remote","manage"}){
            LinearLayout page=vertical();pages.put(key,page);content.addView(page,lp(-1,-2));
        }
        LinearLayout overview=pages.get("overview"), body=dual?horizontal():vertical(),left=vertical(),right=vertical();
        body.setGravity(Gravity.TOP);overview.addView(body);
        if(dual){body.addView(left,new LayoutParams(0,-2,1));LayoutParams p=new LayoutParams(0,-2,1);p.leftMargin=dp(16);body.addView(right,p);}
        else {body.addView(left);space(body,compact?2:12);body.addView(right);}
        LinearLayout svc=compact?vertical():panel("核心服务","ROOT · 统一后台服务",CYAN);left.addView(svc);
        serviceValue=text("未连接",compact?19:26,WHITE,true);
        serviceSub=text("等待连接",compact?11:13,MUTED,false);
        if(compact){
            svc.setPadding(dp(10),dp(5),dp(10),dp(5));
            svc.setBackground(gradient(new int[]{0xff1a303d,PANEL},14,0xff304a59));
            LinearLayout statusRow=horizontal();statusRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView caption=text("核心服务",13,CYAN,true);
            statusRow.addView(caption,new LayoutParams(0,-2,1));statusRow.addView(serviceValue);
            svc.addView(statusRow);serviceSub.setMaxLines(1);serviceSub.setEllipsize(TextUtils.TruncateAt.END);
            // Keep the compact home status to a single line; PID and UID are in diagnostics.
        }else{
            svc.addView(serviceValue);serviceSub.setPadding(0,dp(3),0,dp(12));svc.addView(serviceSub);
        }
        primary=vertical();if(!compact)svc.addView(primary);
        controls=vertical();if(!compact)svc.addView(controls);if(!compact)space(left,12);
        LinearLayout common=panel("常用功能","设备恢复",CYAN);
        quick=vertical();common.addView(quick);
        Button link=styledButton("运行日志与故障诊断  ›",CYAN,false);link.setOnClickListener(x->navigate("manage"));common.addView(link,lp(-1,dp(50)));
        if(!compact)left.addView(common);
        metrics=vertical();right.addView(metrics);
        LinearLayout hd=panel(compact?"HDMI":"外接显示器",compact?"":"物理 HDMI",CYAN),pad=panel("游戏手柄",compact?"":"USB / 蓝牙",PURPLE);
        hdmiValue=text("未确认",compact?16:22,WHITE,true);hd.addView(hdmiValue);hdmiSub=text("等待观测",compact?11:13,MUTED,false);hd.addView(hdmiSub);
        padValue=text("未确认",compact?16:22,WHITE,true);pad.addView(padValue);padSub=text("等待枚举",compact?11:13,MUTED,false);pad.addView(padSub);
        if(compact){hdmiSub.setMaxLines(1);hdmiSub.setEllipsize(TextUtils.TruncateAt.END);padSub.setMaxLines(1);padSub.setEllipsize(TextUtils.TruncateAt.END);}
        rowCards(metrics,new LinearLayout[]{hd,pad},0,2);
        if(compact){
            right.addView(primary);right.addView(controls);
        }
        LinearLayout policy=panel("运行方式","仅由用户手动启动",PURPLE);
        policyValue=text("手动启动",compact?16:22,WHITE,true);policy.addView(policyValue);policySub=text("退出界面不停止服务",13,MUTED,false);policy.addView(policySub);
        if(!compact){right.addView(policy);space(right,12);}
        LinearLayout rec=panel("最近运行日志","本次服务 · 最近 4 条",CYAN);if(!compact)right.addView(rec);
        recent=text("暂无记录",13,MUTED,false);recent.setLineSpacing(dp(4),1);rec.addView(recent);
        LinearLayout remotePage=pages.get("remote");
        remoteStatus=text("等待已确认的 HDMI 游戏桌面",compact?12:15,MUTED,false);
        remotePage.addView(remoteStatus);space(remotePage,compact?1:4);
        LinearLayout devices=pages.get("manage"), dev=panel("设备详情",compact?"":"枚举不代表已绑定或可操作",CYAN);devices.addView(dev);
        dev.addView(text("显示器",compact?14:16,CYAN,true));displays=text("尚未读取",compact?13:15,WHITE,false);displays.setPadding(0,dp(compact?3:8),0,dp(compact?8:16));dev.addView(displays);
        dev.addView(text("游戏手柄",compact?14:16,PURPLE,true));pads=text("尚未读取",compact?13:15,WHITE,false);dev.addView(pads);
        LinearLayout logPage=pages.get("manage"),diag=panel("系统诊断","最后一次已确认的服务观测",CYAN);logPage.addView(diag);
        detailRows=vertical();diag.addView(detailRows);
        String[][] labels={{"process","Root 进程"},{"version","界面 / 核心版本"},{"protocol","核心协议 / 构建"},{"task","最近操作"},{"mode","运行模式"},{"lifecycle","核心生命周期"},{"state","业务状态"},{"userUnlocked","用户解锁"},{"route","输入路由"},{"frontend","外屏前台"},{"focus","显示焦点"},{"pending","待执行"},{"home","Home 事件源"},{"owned","本进程绑定"},{"unresolved","待核对记录"},{"displayResources","显示恢复记录"},{"edid","DRM / EDID"},{"modes","支持物理模式"},{"error","检测异常"}};
        for(String[] label:labels){
            LinearLayout row=horizontal();row.setPadding(0,dp(compact?5:8),0,dp(compact?5:8));TextView k=text(label[1],compact?12:14,MUTED,false),v=text("—",compact?12:14,WHITE,true);
            row.addView(k,new LayoutParams(0,-2,1));v.setGravity(Gravity.END);row.addView(v,new LayoutParams(0,-2,1));detailRows.addView(row);fields.put(label[0],v);
            View line=new View(a);line.setBackgroundColor(BORDER);detailRows.addView(line,lp(-1,dp(1)));
        }
        reason=text("连接服务后显示详细诊断。",13,MUTED,false);diag.addView(reason);space(logPage,12);
        LinearLayout logPanel=panel("完整运行日志","最多 80 条 · 可选择复制",CYAN);logPage.addView(logPanel);
        logs=text("暂无记录",13,WHITE,false);logs.setTypeface(Typeface.MONOSPACE);logs.setTextIsSelectable(true);logs.setLineSpacing(dp(4),1);logPanel.addView(logs);
        Button copy=styledButton("复制运行日志",CYAN,false);copy.setOnClickListener(v->{
            String log=get("logs","");if(log.isBlank())return;
            android.content.ClipboardManager cm=a.getSystemService(android.content.ClipboardManager.class);
            if(cm!=null){cm.setPrimaryClip(android.content.ClipData.newPlainText("GameCenter",log));android.widget.Toast.makeText(a,"已复制日志",android.widget.Toast.LENGTH_SHORT).show();}
        });logPanel.addView(copy,lp(-1,dp(50)));
        LinearLayout settings=pages.get("manage"),adv=panel("故障恢复","仅在绑定异常时人工处理",PURPLE);if(compact){settings.addView(policy);space(settings,8);}settings.addView(adv);options=vertical();adv.addView(options);space(settings,12);
        LinearLayout about=panel("关于 GameCenter",BuildConfig.VERSION_NAME,CYAN);settings.addView(about);about.addView(text("统一 Root 核心服务 · HDMI 自动恢复",14,MUTED,false));
        message=text("启动后自动恢复 HDMI 游戏桌面。",compact?11:13,MUTED,false);
        message.setPadding(dp(6),dp(compact?4:8),dp(6),dp(compact?4:8));
        if(compact){message.setMaxLines(2);message.setEllipsize(TextUtils.TruncateAt.END);message.setOnClickListener(x->new android.app.AlertDialog.Builder(activity).setTitle("操作反馈").setMessage(message.getText()).setPositiveButton("确定",null).show());message.setContentDescription("操作反馈，点击查看完整信息");}
        if(compact){content.addView(message,lp(-1,-2));}else addView(message,lp(-1,-2));
        LinearLayout navigation=horizontal();navigation.setPadding(dp(2),dp(2),dp(2),dp(2));navigation.setBackground(gradient(new int[]{PANEL,PANEL},16,BORDER));addView(navigation);
        String[][] items={{"overview","首页"},{"remote","遥控"},{"manage","管理"}};
        for(String[] item:items){Button b=styledButton(item[1],CYAN,true);b.setOnClickListener(v->navigate(item[0]));LayoutParams p=new LayoutParams(0,dp(48),1);p.setMargins(dp(2),0,dp(2),0);navigation.addView(b,p);nav.put(item[0],b);}
        navigate("overview");redraw();
    }
    void remoteActions(java.util.function.Consumer<gamecenter.core.CoreService.RemoteKey> click){
        var page=pages.get("remote");
        var keys=gamecenter.core.CoreService.RemoteKey.values();
        // 3x3 cross, followed by explicit back/home/focus. No repeat on hold.
        int[][] order={{-1,0,-1},{2,4,3},{-1,1,-1},{5,7,6}};
        String[] labels={"↑","↓","←","→","OK","返回","焦点","桌面"};
        for(int[] row:order){
            LinearLayout line=horizontal();
            for(int index:row){
                LayoutParams lp=new LayoutParams(0,dp(compact?48:60),1);
                lp.setMargins(dp(2),dp(compact?0:1),dp(2),dp(compact?0:2));
                if(index<0){line.addView(new View(activity),lp);continue;}
                var key=keys[index];Button b=styledButton(labels[index],CYAN,false);
                b.setContentDescription(switch(key){case UP->"上";case DOWN->"下";case LEFT->"左";case RIGHT->"右";case OK->"确认";case BACK->"返回";case HOME->"返回游戏桌面";case FOCUS->"恢复电视焦点";});
                b.setOnClickListener(x->click.accept(key));line.addView(b,lp);remoteButtons.put(key,b);
            }
            page.addView(line);
        }
        redraw();
    }
    void safeInsets(android.graphics.Insets safe){setPadding(horizontalPad+safe.left,topPad+safe.top,horizontalPad+safe.right,bottomPad+safe.bottom);}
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
        GradientDrawable d=gradient(new int[]{color,color},12,0);d.setStroke(dp(width),edge);return d;
    }
    private Button styledButton(String title,int accent,boolean navigation){
        Button b=new Button(activity);b.setText(title);b.setAllCaps(false);b.setTextSize(navigation?(compact?12:14):(compact?14:15));
        b.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(48));b.setMinimumHeight(dp(48));b.setPadding(dp(8),dp(6),dp(8),dp(6));
        b.setStateListAnimator(null);b.setFocusable(true);b.setFocusableInTouchMode(false);b.setId(View.generateViewId());
        b.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},new int[]{0xff71809a,WHITE}));
        StateListDrawable state=new StateListDrawable();
        state.addState(new int[]{-android.R.attr.state_enabled},tile(0xff182238,0xff28344a,1));
        state.addState(new int[]{android.R.attr.state_focused},tile(0xff205276,accent,3));
        state.addState(new int[]{android.R.attr.state_pressed},tile(0xff284764,accent,2));
        state.addState(new int[]{android.R.attr.state_selected},tile(0xff1a4266,0xff4597bd,2));
        state.addState(new int[]{},tile(navigation?0xff192331:0xff293747,0xff354d73,1));
        b.setBackground(state);
        return b;
    }
    private LinearLayout panel(String title,String subtitle,int color){
        LinearLayout l=vertical();l.setPadding(dp(compact?9:14),dp(compact?5:12),dp(compact?9:14),dp(compact?5:14));
        l.setBackground(gradient(new int[]{PANEL,PANEL},16,BORDER));
        l.addView(text(title,compact?12:19,color,true));if(!subtitle.isEmpty()){TextView sub=text(subtitle,12,MUTED,false);sub.setPadding(0,dp(4),0,dp(compact?6:10));l.addView(sub);}return l;
    }
    private void rowCards(LinearLayout parent,LinearLayout[] cards,int first,int end){
        LinearLayout row=horizontal();
        for(int i=first;i<end;i++){LayoutParams p=new LayoutParams(0,-1,1);p.setMargins(0,0,dp(i==end-1?0:compact?6:10),dp(compact?4:8));row.addView(cards[i],p);}
        parent.addView(row,lp(-1,-2));
    }
    private void navigate(String key){
        if(!pages.containsKey(key))return;
        selected=key;
        for(var e:pages.entrySet())e.getValue().setVisibility(e.getKey().equals(key)?View.VISIBLE:View.GONE);
        updateNav();scroll.scrollTo(0,0);scroll.post(()->scroll.scrollTo(0,0));
    }
    private void updateNav(){for(var e:nav.entrySet())e.getValue().setSelected(e.getKey().equals(selected));}
    Button action(String key,String label,View.OnClickListener click){
        boolean advanced=key.equals("recover");
        boolean common=key.equals("repair");
        LinearLayout container=advanced?options:common?quick:controls;
        int color=key.equals("stop")?RED:advanced?PURPLE:CYAN;
        Button b=styledButton(label,color,false);b.setOnClickListener(click);actions.put(key,b);
        if(compact&&(key.equals("start")||key.equals("repair"))){
            b.setText(key.equals("start")?"一键启动 / 连接":"一键修复游戏环境");
            b.setBackground(primaryBackground());
            primary.addView(b,lp(-1,dp(48)));
            if(key.equals("start"))mainStart=b;else mainRepair=b;
            updatePrimary();return b;
        }
        if(compact&&key.equals("refresh")){
            // Device page has the explicit refresh control; the home view receives passive updates.
            pages.get("manage").addView(b,0,lp(-1,dp(48)));return b;
        }
        if(common){b.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);b.setPadding(dp(14),dp(6),dp(12),dp(6));}
        if(key.equals("start")||key.equals("restart")||key.equals("stop")){
            LinearLayout row;
            View first=container.getChildCount()==0?null:container.getChildAt(0);
            if(first instanceof LinearLayout && "lifecycle".equals(first.getTag()))row=(LinearLayout)first;
            else{row=horizontal();row.setTag("lifecycle");container.addView(row,0,lp(-1,-2));}
            LayoutParams p=new LayoutParams(0,dp(compact?48:56),1);p.setMargins(dp(compact?2:3),dp(compact?3:4),dp(compact?2:3),dp(compact?1:4));row.addView(b,p);
        }else{LayoutParams p=lp(-1,dp(50));p.setMargins(0,dp(4),0,dp(4));container.addView(b,p);}
        return b;
    }
    private StateListDrawable primaryBackground(){
        StateListDrawable d=new StateListDrawable();
        d.addState(new int[]{-android.R.attr.state_enabled},tile(0xff253142,0xff35445c,1));
        d.addState(new int[]{android.R.attr.state_focused},tile(0xff236394,CYAN,3));
        d.addState(new int[]{android.R.attr.state_pressed},tile(0xff2679ae,CYAN,2));
        d.addState(new int[]{},gradient(new int[]{0xff2376b2,0xff22538c},12,0xff4da7dc));return d;
    }
    private void updatePrimary(){
        if(mainStart!=null)mainStart.setVisibility(connected?GONE:VISIBLE);
        if(mainRepair!=null)mainRepair.setVisibility(connected?VISIBLE:GONE);
    }
    TextView message(){return message;}
    void initialFocus(){Button b=actions.get("start");if(b!=null)b.requestFocus();}
    void connection(boolean connected,boolean pending,boolean run,boolean confirmedStopped){
        this.connected=connected;this.pending=pending;this.run=run;this.confirmedStopped=confirmedStopped;
        if(!connected)data=null;
        updatePrimary();redraw();
    }
    void snapshot(Bundle b){data=b==null?null:new Bundle(b);redraw();}
    private String get(String key,String fallback){return data==null?fallback:data.getString(key,fallback);}
    private void value(TextView t,String val,int color){t.setText(val);t.setTextColor(color);}
    private void field(String key,String val,int color){value(fields.get(key),val,color);}
    private String friendly(String state){
        return switch(state){case "READY"->"就绪";case "GAMING"->"游戏中";case "DEGRADED"->"待检查";case "CONFIGURING"->"配置中";case "RECOVERING"->"恢复中";case "STOPPED"->"已停止";case "IDLE"->"待机";case "WAIT_UNLOCK"->"等待解锁";case "WAIT_SYSTEM"->"等待系统";default->state;};
    }
    private void redraw(){
        String stateNow=get("state","");
        String life=get("lifecycle","");
        String front=get("frontend","UNKNOWN");
        boolean remoteReady=connected&&!pending&&data!=null&&!data.getBoolean("versionMismatch",false)&&life.equals("RUNNING")&&data!=null&&data.getBoolean("hdmiKnown",false)
            &&!get("hdmi","").isEmpty()&&data.getLong("generation",-1)>=0;
        if(remoteStatus!=null)remoteStatus.setText(remoteReady?(front.equals("DECK")?"电视游戏桌面 · 定向遥控":"电视前台："+front+" · 仅允许安全操作"):"等待 HDMI 与核心服务");
        for(var entry:remoteButtons.entrySet()){
            boolean allowed=false;
            try{allowed=entry.getKey().permits(gamecenter.core.CorePolicy.Frontend.valueOf(front));}catch(IllegalArgumentException ignored){}
            entry.getValue().setEnabled(remoteReady&&allowed);
        }
        if(mainStart!=null)mainStart.setContentDescription("一键启动或连接 Root 服务");
        if(mainRepair!=null)mainRepair.setContentDescription("一键修复游戏环境");
        value(serviceValue,pending?"处理中":!connected?(confirmedStopped?"已停止":"未连接"):life.equals("RUNNING")?"运行中":life.equals("STOPPED")?"已停止":life.equals("CLEANUP_REQUIRED")?"待清理":"已连接",pending?CYAN:!connected?MUTED:life.equals("RUNNING")?GREEN:life.equals("CLEANUP_REQUIRED")?AMBER:CYAN);
        serviceSub.setText(data==null?(run?"曾请求运行 · 请手动连接确认":"请点击启动"):"PID "+data.getInt("pid",-1)+"  ·  UID "+data.getInt("rootUid",-1));
        boolean known=data!=null&&data.getBoolean("hdmiKnown",false);
        String hd=get("hdmi","");
        value(hdmiValue,!known?"未确认":hd.isEmpty()?"未连接":compact?(front.equals("DECK")?"桌面就绪":front.equals("GAME")?"游戏中":"已连接"):"HDMI 已连接",known&&!hd.isEmpty()?GREEN:MUTED);
        float hz=data==null?0:data.getFloat("refreshHz",0);
        String res=hd.contains(" / ")?hd.split(" / ",2)[1]:hd;
        hdmiSub.setText(!known?"等待观测":hd.isEmpty()?"暂无物理外屏":(compact?res:hd)+(hz>0?String.format(Locale.ROOT," · %.0fHz",hz):""));
        String pad=get("gamepads","unknown").trim();
        int count=pad.isEmpty()||pad.equals("unknown")?-1:pad.equals("none visible")?0:pad.split("\\R").length;
        value(padValue,count<0?"未确认":count+" 个设备",count>0?CYAN:MUTED);
        padSub.setText(count<0?"等待输入枚举":count==0?"等待手柄连接":"路由："+get("route","UNKNOWN"));
        value(policyValue,"手动启动",WHITE);
        policySub.setText("退出界面不停止服务；异常需手动恢复");
        String state=get("state","—");
        field("process",data==null?"—":"PID "+data.getInt("pid",-1)+" / UID "+data.getInt("rootUid",-1),WHITE);
        boolean mismatch=data!=null&&data.getBoolean("versionMismatch",false);
        field("version",BuildConfig.VERSION_NAME+" / "+get("coreVersion","旧版或未确认"),mismatch?AMBER:WHITE);
        String commit=get("buildCommit","—");
        field("protocol",data==null?"—":data.getInt("protocolVersion",-1)+" / "+commit.substring(0,Math.min(commit.length(),12)),mismatch?AMBER:WHITE);
        field("task",data==null?"—":data.getLong("taskId",0)+" / "+get("taskState","—"),WHITE);
        field("mode",data==null?"—":mismatch?"核心版本不一致":"正常运行",mismatch?AMBER:GREEN);
        field("lifecycle",life.equals("RUNNING")?"运行中":life.equals("STOPPED")?"已停止":life.equals("CLEANUP_REQUIRED")?"待清理":"—",life.equals("RUNNING")?GREEN:life.equals("CLEANUP_REQUIRED")?AMBER:WHITE);
        field("state",state.equals("—")?"—":friendly(state)+" / "+state,state.equals("READY")||state.equals("GAMING")?GREEN:state.equals("DEGRADED")?AMBER:WHITE);
        String unlocked=get("userUnlocked","—");
        field("userUnlocked",unlocked.equals("true")?"已解锁":unlocked.equals("false")?"未解锁":unlocked,WHITE);
        field("route",get("route","—"),WHITE);field("frontend",get("frontend","—"),WHITE);
        field("focus",get("focus","—"),WHITE);field("pending",get("pending","—"),WHITE);
        field("home",data==null?"—":data.getBoolean("homeObserver")?"运行中":"未运行",WHITE);
        field("owned",data==null?"—":String.valueOf(data.getInt("ownedRoutes",-1)),WHITE);
        field("unresolved",data==null||data.getInt("unresolvedRoutes",-1)<0?"未确认":String.valueOf(data.getInt("unresolvedRoutes")),data!=null&&data.getInt("unresolvedRoutes",0)>0?AMBER:WHITE);
        field("displayResources",data==null?"—":String.valueOf(data.getInt("displayResources",-1)),WHITE);
        field("edid",get("drmConnector","—")+" / "+get("edidFingerprint","—"),WHITE);
        field("modes",get("supportedModes","—").trim(),WHITE);
        field("error",get("observationError",data==null?"—":"无"),WHITE);
        reason.setText(get("reason","连接服务后显示详细诊断。"));
        String inventory=get("displays","尚未读取").trim();
        android.view.Display own=activity.getDisplay();
        if(own!=null&&own.isValid()){
            android.view.Display.Mode dm=own.getMode();
            String ownLine="当前控制屏幕 · Display "+own.getDisplayId()+" / "+dm.getPhysicalWidth()+"x"+dm.getPhysicalHeight()+" · "+Math.round(dm.getRefreshRate())+"Hz";
            inventory=ownLine+"\n"+inventory;
        }
        displays.setText(inventory);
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
