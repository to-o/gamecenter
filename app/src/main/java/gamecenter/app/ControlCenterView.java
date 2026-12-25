package gamecenter.app;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Phone-cover and wide-window presentation of the same single physical HDMI session. */
final class ControlCenterView extends LinearLayout {
    private static final int BG=0xff080f20, CARD=0xff111e32, EDGE=0xff2a3d56;
    private static final int TEXT=0xfff3f8ff, MUTED=0xffb3c5dc, CYAN=0xff77e8ff;
    private static final int GOOD=0xff9af0c7, WARN=0xffffd594, INK=0xff071622;
    private static final int DISABLED=0xff91a5bf;
    private static final int MATCH=LayoutParams.MATCH_PARENT, WRAP=LayoutParams.WRAP_CONTENT;

    private enum Page {HOME, MONITOR, RECOVERY}
    private Page page=Page.HOME;
    private final Activity activity;
    private final ScrollView scroll;
    private android.window.OnBackInvokedCallback pageBack;
    private final FrameLayout frame;
    private final LinearLayout content, dashboard, controls, tv, primary, advanced, utility;
    private final TextView title, tagline, tvHeading, service, signal, tvNote, window, recovery, message, version;
    private final DockArtwork artwork;
    private final DeviceStatusCard deviceStatus;
    private final Button expand, coolerButton;
    private final LinearLayout coolerPanel;
    private final TextView coolerInfo;
    private Runnable coolerLeave;
    private Button start, open, stop;
    private Bundle data;
    private Insets insets=Insets.NONE;
    private boolean connected, pending, stopped, canOpen;
    private int layoutClass=-1;

    ControlCenterView(Activity a) {
        super(a);
        activity=a;
        setOrientation(VERTICAL);
        setBackground(shape(BG,BG,0,0));

        scroll=new ScrollView(a);
        scroll.setClipToPadding(false);
        addView(scroll,new LayoutParams(MATCH,0,1));
        frame=new FrameLayout(a);
        scroll.addView(frame,new ScrollView.LayoutParams(MATCH,WRAP));
        content=column();
        frame.addView(content,new FrameLayout.LayoutParams(MATCH,WRAP,Gravity.TOP|Gravity.CENTER_HORIZONTAL));

        LinearLayout brand=new LinearLayout(a);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        View mark=new View(a);
        mark.setBackground(shape(0xff5bddfb,0xff449be5,4,0));
        mark.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        LayoutParams marker=new LayoutParams(dp(6),dp(26));
        marker.rightMargin=dp(12);
        brand.addView(mark,marker);
        title=label("GameCenter",24,TEXT,true);
        title.setAccessibilityHeading(true);
        title.setLetterSpacing(-0.035f);
        brand.addView(title,new LayoutParams(0,WRAP,1));
        content.addView(brand,new LayoutParams(MATCH,WRAP));
        tagline=label("电视游戏底座  /  HDMI",13,MUTED,false);
        content.addView(tagline,new LayoutParams(MATCH,WRAP));

        dashboard=column();
        content.addView(dashboard,new LayoutParams(MATCH,WRAP));
        tv=column();
        tv.setBackground(shape(0xff142139,CARD,20,EDGE));
        dashboard.addView(tv,new LayoutParams(MATCH,WRAP));

        artwork=new DockArtwork();
        tv.addView(artwork,new LayoutParams(MATCH,dp(138)));
        tvHeading=label("电视模式 · 实际 HDMI 输出",13,CYAN,true);
        tvHeading.setAccessibilityHeading(true);
        tv.addView(tvHeading,new LayoutParams(MATCH,WRAP));
        signal=label("",27,TEXT,true);
        signal.setLetterSpacing(-0.027f);
        addWithGap(tv,signal,3);
        tvNote=label("",14,MUTED,false);
        addWithGap(tv,tvNote,4);

        controls=column();
        addWithGap(tv,controls,8);
        service=label("",13,MUTED,true);
        service.setPadding(dp(10),dp(4),dp(10),dp(4));
        service.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        controls.addView(service,new LayoutParams(WRAP,WRAP));
        primary=column();
        addWithGap(controls,primary,8);
        // The activity owns the two handlers; exactly one is shown for the current lifecycle.
        recovery=label("",13,WARN,false);
        addWithGap(controls,recovery,6);
        message=label("",13,MUTED,false);
        message.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        deviceStatus=new DeviceStatusCard(a);
        deviceStatus.setNavigate(()->navigate(page==Page.MONITOR?Page.HOME:Page.MONITOR));
        addWithGap(dashboard,deviceStatus,8);
        coolerPanel=column();
        coolerPanel.setBackground(shape(CARD,CARD,16,EDGE));
        coolerPanel.setPadding(dp(12),dp(10),dp(12),dp(10));
        TextView coolerTitle=label("红魔 8 Pro  ·  散热器",16,TEXT,true);
        coolerTitle.setAccessibilityHeading(true);
        coolerPanel.addView(coolerTitle);
        coolerInfo=label("未连接  ·  只读监测",14,MUTED,false);
        addWithGap(coolerPanel,coolerInfo,4);
        coolerButton=button("连接散热器",false);
        addWithGap(coolerPanel,coolerButton,6);
        addWithGap(content,coolerPanel,7);
        addWithGap(content,message,5);
        expand=button("诊断与恢复",false);
        expand.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        expand.setOnClickListener(v->navigate(page==Page.RECOVERY?Page.HOME:Page.RECOVERY));
        addWithGap(content,expand,7);
        advanced=column();
        advanced.setBackground(shape(CARD,CARD,16,EDGE));
        advanced.setPadding(dp(12),dp(10),dp(12),dp(10));
        addWithGap(content,advanced,6);
        window=label("",13,MUTED,false);
        advanced.addView(window,new LayoutParams(MATCH,WRAP));
        utility=column();
        addWithGap(advanced,utility,6);
        version=label("版本 "+ BuildConfig.VERSION_NAME,12,MUTED,false);
        addWithGap(advanced,version,4);

        renderPage();
        render();
    }

    Button action(String key,String label,OnClickListener listener) {
        boolean mainAction=key.equals("start")||key.equals("library");
        Button b=button(label,mainAction);
        b.setOnClickListener(listener);
        if(mainAction) {
            primary.addView(b,new LayoutParams(MATCH,WRAP));
            if(key.equals("start"))start=b;else open=b;
        } else if(key.equals("mode")||key.equals("games")){
            addWithGap(controls,b,6);
        } else if(key.equals("stop")){
            // Keep stop reachable even offline so an older daemon can restore its owned mode.
            stop=b;
            placeStop();
        } else {
            addWithGap(utility,b,6);
        }
        render();
        return b;
    }

    void coolerActions(Runnable toggle,Runnable leave){coolerButton.setOnClickListener(v->toggle.run());coolerLeave=leave;}
    void coolerStatus(String note,boolean active){set(coolerInfo,note);set(coolerButton,active?"断开 / 取消":"连接散热器");}
    void initialFocus(){ if(start!=null && start.isShown())start.requestFocus(); }
    TextView message(){ return message; }
    DeviceStatusCard deviceStatus(){return deviceStatus;}
    void connection(boolean connected,boolean pending,boolean stopped){
        this.connected=connected;
        this.pending=pending;
        this.stopped=stopped;
        if(!connected)data=null;
        render();
    }
    void snapshot(Bundle b){ data=b; render(); }
    void libraryAvailability(boolean allowed){canOpen=allowed;render();}
    boolean back(){
        if(page==Page.HOME)return false;
        navigate(Page.HOME);
        return true;
    }
    private void navigate(Page target){
        if(target==page)return;
        if(page==Page.MONITOR && coolerLeave!=null)coolerLeave.run();
        page=target;
        renderPage();
        render();
        scroll.scrollTo(0,0);
        if(target==Page.RECOVERY)expand.requestFocus();
    }
    private void renderPage(){
        boolean home=page==Page.HOME, monitor=page==Page.MONITOR;
        title.setText(home?"GameCenter":monitor?"监测详情":"诊断与恢复");
        tagline.setText(home?"电视游戏底座  /  HDMI":monitor?"设备状态 · 只读":"HDMI · 恢复和核心状态");
        dashboard.setVisibility(page==Page.RECOVERY?GONE:VISIBLE);
        tv.setVisibility(home?VISIBLE:GONE);
        coolerPanel.setVisibility(monitor?VISIBLE:GONE);
        deviceStatus.pageExpanded(monitor);
        deviceStatus.shown(page!=Page.RECOVERY);
        expand.setVisibility(monitor?GONE:VISIBLE);
        set(expand,home?"诊断与恢复  ›":"‹  返回首页");
        expand.setContentDescription(home?"打开诊断与恢复":"返回首页");
        advanced.setVisibility(page==Page.RECOVERY?VISIBLE:GONE);
        message.setVisibility(monitor?GONE:VISIBLE);
        placeStop();
        layoutClass=-1;
        requestLayout();
        updateBack();
    }
    private void placeStop(){
        if(stop==null)return;
        boolean inRecovery=page==Page.RECOVERY;
        LinearLayout target=inRecovery?utility:content;
        if(stop.getParent()!=target){
            if(stop.getParent() instanceof LinearLayout parent)parent.removeView(stop);
            if(inRecovery)target.addView(stop,0,gapParams(6));
            else target.addView(stop,target.indexOfChild(expand),gapParams(5));
        }
        stop.setVisibility(inRecovery||page==Page.HOME&&connected?VISIBLE:GONE);
    }
    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        updateBack();
    }
    @Override protected void onDetachedFromWindow(){
        clearBack();
        super.onDetachedFromWindow();
    }
    private void updateBack(){
        if(android.os.Build.VERSION.SDK_INT<33||!isAttachedToWindow())return;
        if(page==Page.HOME){clearBack();return;}
        if(pageBack!=null)return;
        pageBack=this::back;
        activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,pageBack);
    }
    private void clearBack(){
        if(android.os.Build.VERSION.SDK_INT>=33&&pageBack!=null){
            activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(pageBack);
            pageBack=null;
        }
    }
    void safeInsets(Insets value){
        if(value.equals(insets))return;
        insets=value;
        layoutClass=-1;
        requestLayout();
    }

    @Override protected void onMeasure(int w,int h) {
        int width=Math.max(1,MeasureSpec.getSize(w)-insets.left-insets.right);
        float scale=getResources().getConfiguration().fontScale;
        int fitted=width>=dp(800) && scale<=1.25f ? 2 : width<dp(510)?0:1;
        if(fitted!=layoutClass)applyLayout(fitted);
        var outer=(FrameLayout.LayoutParams)content.getLayoutParams();
        int limit=dp(fitted==2?1056:630);
        int pad=dp(fitted==0?12:24);
        int desired=Math.min(limit,Math.max(1,width-2*pad));
        if(outer.width!=desired)outer.width=desired;
        super.onMeasure(w,h);
    }

    private void applyLayout(int type){
        layoutClass=type;
        boolean compact=type==0, wide=type==2;
        frame.setPadding(insets.left,insets.top+dp(compact?8:wide?28:18),insets.right,insets.bottom+dp(16));
        title.setTextSize(compact?22:wide?38:31);
        tagline.setVisibility(compact?GONE:VISIBLE);
        dashboard.setOrientation(wide?HORIZONTAL:VERTICAL);
        dashboard.setLayoutParams(gapParams(wide?22:compact?8:16));
        tv.setPadding(dp(compact?12:wide?22:17),dp(compact?10:17),dp(compact?12:wide?22:17),dp(compact?10:17));
        signal.setTextSize(compact?22:wide?32:27);
        service.setVisibility(compact?GONE:VISIBLE);
        updateTvHeading();
        artwork.setVisibility(wide?VISIBLE:GONE);
        tv.setLayoutParams(wide?new LayoutParams(0,WRAP,1.14f):new LayoutParams(MATCH,WRAP));
        LayoutParams rail=wide?new LayoutParams(0,WRAP,1):gapParams(compact?6:12);
        if(wide&&page==Page.HOME)rail.leftMargin=dp(16);
        deviceStatus.setLayoutParams(rail);
    }

    private void updateTvHeading(){
        String phase=String.valueOf(service.getContentDescription());
        set(tvHeading,layoutClass==0?"电视模式 · "+phase:"电视模式 · 实际 HDMI 输出");
    }
    private void render() {
        boolean mismatch=connected&&data!=null&&data.getBoolean("versionMismatch");
        boolean valid=connected&&data!=null&&!mismatch;
        boolean cleanup=valid&&data.getBoolean("cleanupRequired",false);
        String state=valid?data.getString("state",""):"";
        boolean known=valid&&data.getBoolean("hdmiKnown");
        String actual=known?data.getString("physicalHdmi",""):"";
        boolean physical=!actual.isBlank();
        String front=physical?data.getString("frontend","UNKNOWN"):"";
        String phase=pending?"处理中":mismatch?"需重启服务":cleanup?"上次停止未完成":switch(state){
            case "WAIT_SYSTEM" -> "等待系统";
            case "WAIT_UNLOCK" -> "等待解锁";
            case "IDLE" -> "等候电视";
            case "CONFIGURING", "RECOVERING" -> "检测中";
            case "READY" -> "服务就绪";
            case "GAMING" -> "游戏中";
            case "DEGRADED" -> "OTHER".equals(front)?"其他应用运行中":"操作受限";
            case "STOPPED" -> "服务已停止";
            default -> stopped?"服务已停止":connected?"正在连接":"未连接 · 状态未知";
        };
        int tone=pending?CYAN:mismatch||"DEGRADED".equals(state)?WARN:
            "READY".equals(state)||"GAMING".equals(state)?GOOD:MUTED;
        if(service.getCurrentTextColor()!=tone || service.getBackground()==null) {
            service.setTextColor(tone);
            service.setBackground(shape(0xff16283a,0xff16283a,50,EDGE));
        }
        set(service,"●  "+phase);
        service.setContentDescription(phase);
        updateTvHeading();
        String physicalLabel=physical?modeLabel(actual):known?"未连接电视":cleanup?"等待恢复确认":"输出待检测";
        set(signal,physicalLabel);
        signal.setContentDescription("HDMI 实际物理输出："+physicalLabel);
        signal.setTextColor(physical&&data.getBoolean("physical1080p60")?GOOD:TEXT);
        artwork.setSignal(physical);
        String observer=valid?data.getString("foregroundObserver",""):"";
        String observerHint=switch(observer){
            case "RECONNECTING" -> "前台监听正在重连；以下为上次读数。";
            case "UNAVAILABLE" -> "前台监听已断开；以下为上次读数，可手动刷新。";
            default -> "";
        };
        set(tvNote,(observerHint.isEmpty()?"":observerHint+"\n")+switch(front){
            case "EMPTY" -> canOpen?"电视空闲，可以打开花生。":"电视已检测到，等待核心就绪。";
            case "LIBRARY" -> "花生游戏库在电视前台。"+MainActivity.focusLabel(data)+"。";
            case "GAME" -> "游戏在电视前台。"+MainActivity.focusLabel(data)+"。";
            case "OTHER" -> "外接屏正在显示其他应用，退出后可选择下一个游戏。";
            case "UNKNOWN" -> "前台未确认，暂不启动花生。";
            default -> mismatch?"先在诊断与恢复中重启服务。":
                cleanup?"点「停止并恢复输出」，或在诊断页重试恢复并重启核心。":
                known?"接上 HDMI 后将自动检测。":
                pending?"等待系统回读实际输出。":
                connected?"可从诊断与恢复手动刷新。":"未连接核心，不能判断是否仍在运行。手动连接时若核心已退出，将启动。";
        });
        String reason=valid?data.getString("reason",""):"";
        String warning=valid?data.getString("migrationNotice",""):"";
        String detail=switch(reason){
            case "library launch blocked or not confirmed", "library not observed on TV" ->
                "未确认花生已投到电视，请刷新后重试。";
            case "previous stop needs cleanup", "retry stop to finish prior cleanup",
                 "display cleanup incomplete; reconnect TV or exit game and retry stop" ->
                "请重试停止。离线屏幕的设置会保留，接回后可单独恢复。";
            case "HDMI discovery uncertain", "observation failed" -> "请检查 HDMI 连接后刷新。";
            default -> "";
        };
        String modeDetail=switch(valid?data.getString("physicalModeStatus",""):""){
            case "NON_4K" -> "自动策略只调整 4K，保留当前模式。";
            case "NO_TARGET" -> "电视未报告可用的 1080p60 / 59.94 模式。";
            case "PROTECTED" -> "当前应用或任务未经确认，未更改电视模式。";
            case "REQUESTING" -> "正在检查是否可以设置 1080p60。";
            case "REQUESTED" -> "已请求 1080p60，正在读取电视实际输出。";
            case "ALREADY_PREFERRED" -> "系统已偏好 1080p60，正在读取实际输出。";
            case "VERIFIED" -> "已读取到电视实际输出为 1080p60。";
            case "NOT_APPLIED" -> "已请求 1080p60，但本次读取的实际输出不是 1080p60。";
            case "PREFERENCE_NOT_APPLIED" -> "已读取到 1080p60 偏好，但电视实际输出尚未切换。";
            case "REQUEST_BLOCKED" -> "安全检查未通过，未确认切换；本次连接不再重试。";
            case "REQUEST_FAILED" -> "系统未确认 1080p60 设置；本次连接不再重试。";
            case "REPLUG_BLOCKED" -> "未能准备拔插方式：请先确认仍是同一台电视、已解锁且未进游戏；现在不需要拔线。";
            case "REPLUG_EXPIRED" -> "拔插等待已结束，临时设置已撤销；仍可手动重试。";
            case "REPLUG_CLEANUP_FAILED" -> "未确认临时设置已恢复，请停止电视模式并核实，勿换屏。";
            case "REPLUG_ARMED" -> "请在 60 秒内拔插同一台电视；实际输出变为 1080p60 才算成功。点「停止并恢复输出」可取消。";
            case "TARGET_CHANGED" -> "设置前电视模式已变化，未写入新偏好。";
            default -> "";
        };
        if(!modeDetail.isEmpty())detail=detail.isEmpty()?modeDetail:detail+"\n"+modeDetail;
        set(recovery,warning.isEmpty()?detail:detail.isEmpty()?warning:warning+"\n"+detail);
        recovery.setVisibility(recovery.length()==0?GONE:VISIBLE);

        String logical=physical?data.getString("logicalHdmi",""):"";
        int saved=valid?data.getInt("displayResources",-1):-1;
        String contentStatus=logical.isBlank()?"窗口可用尺寸：未确认":"窗口可用尺寸："+modeLabel(logical);
        if(physical)contentStatus+="\n窗口尺寸不能用来确认游戏是否全屏。";
        if(saved>=0)contentStatus+="\n显示恢复记录："+saved;
        if(saved>0)contentStatus+="（可能含离线屏幕，接回后点停止恢复）";
        set(window,"电视核心："+phase+"\nHDMI 实际输出："+physicalLabel+"\n"+contentStatus);

        if(start!=null)start.setVisibility(!connected&&!pending?VISIBLE:GONE);
        if(open!=null)open.setVisibility(connected&&canOpen&&!pending?VISIBLE:GONE);
        primary.setVisibility(!connected&&!pending||connected&&canOpen&&!pending?VISIBLE:GONE);
        placeStop();
    }

    private static String modeLabel(String mode){return mode.replace('x','×').replaceAll("\\s*Hz\\b"," Hz");}
    private static void set(TextView view,String value){if(!value.contentEquals(view.getText()))view.setText(value);}
    private LayoutParams gapParams(int gap){
        LayoutParams p=new LayoutParams(MATCH,WRAP);p.topMargin=dp(gap);return p;
    }
    private void addWithGap(LinearLayout c,View child,int gap){c.addView(child,gapParams(gap));}
    private int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private LinearLayout column(){ LinearLayout l=new LinearLayout(getContext());l.setOrientation(VERTICAL);return l; }
    private TextView label(String title,float size,int color,boolean strong){
        TextView t=new TextView(getContext());t.setText(title);t.setTextColor(color);t.setTextSize(size);
        if(strong)t.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        return t;
    }
    private GradientDrawable shape(int a,int b,int radius,int border){
        GradientDrawable d=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{a,b});
        d.setCornerRadius(dp(radius));
        if(border!=0)d.setStroke(dp(1),border);
        return d;
    }
    private Button button(String text,boolean primary){
        Button b=new Button(getContext());
        b.setId(View.generateViewId());
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(primary?17:14);
        b.setMinHeight(dp(primary?52:48));
        b.setMinimumHeight(dp(primary?52:48));
        b.setPadding(dp(14),dp(9),dp(14),dp(9));
        b.setStateListAnimator(null);
        b.setBackgroundTintList(null);
        int[][] states={{-android.R.attr.state_enabled},{android.R.attr.state_focused},
            {android.R.attr.state_pressed},{}};
        StateListDrawable fill=new StateListDrawable();
        fill.addState(states[0],shape(0xff152236,0xff152236,12,EDGE));
        fill.addState(states[1],shape(0xfff4fcff,0xffaeedfc,12,0xfff4fcff));
        fill.addState(states[2],shape(primary?0xff47c1db:0xff235572,primary?0xff47c1db:0xff235572,12,0));
        fill.addState(states[3],primary?shape(0xff70e7fa,0xff62c6ff,12,0):shape(0xff132338,0xff132338,12,EDGE));
        b.setTextColor(new ColorStateList(states,new int[]{DISABLED,INK,primary?INK:TEXT,primary?INK:TEXT}));
        b.setBackground(fill);
        return b;
    }

    /** Decorative, static and visible only in wide layouts; never receives input. */
    private final class DockArtwork extends View {
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path cable=new Path();
        private boolean signal;
        DockArtwork(){ super(ControlCenterView.this.getContext());setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO); }
        void setSignal(boolean value){if(value!=signal){signal=value;if(isShown())invalidate();}}
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            float scale=Math.min(getWidth()/400f,getHeight()/145f);
            c.save();
            c.translate((getWidth()-400*scale)/2f,(getHeight()-145*scale)/2f);
            c.scale(scale,scale);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xff0c192d);
            c.drawRoundRect(10,4,390,138,22,22,p);
            p.setColor(0xff192e49);
            for(int y=16;y<=127;y+=12)for(int x=24;x<=376;x+=16)c.drawCircle(x,y,1,p);
            p.setColor(0xff183650);
            c.drawRoundRect(27,46,76,130,9,9,p);
            p.setColor(0xff2e5574);
            c.drawRoundRect(32,51,71,85,6,6,p);
            p.setColor(0xff203b57);
            c.drawRoundRect(210,12,358,100,10,10,p);
            p.setColor(0xff102845);
            c.drawRoundRect(218,20,350,92,5,5,p);
            p.setColor(signal?CYAN:0xff65839f);
            c.drawCircle(338,81,2.5f,p);
            c.drawRoundRect(272,105,296,109,2,2,p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2.5f);
            p.setStrokeCap(Paint.Cap.ROUND);
            cable.reset();
            cable.moveTo(79,95);
            cable.cubicTo(129,95,120,49,154,49);
            cable.lineTo(201,49);
            c.drawPath(cable,p);
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(151,49,4,p);
            c.restore();
        }
    }
}
