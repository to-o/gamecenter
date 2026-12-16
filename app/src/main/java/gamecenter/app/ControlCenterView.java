package gamecenter.app;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Native, adaptive control center. No system mutations or IPC in this view. */
final class ControlCenterView extends LinearLayout {
    private static final int BG=0xff10151c, PANEL=0xff1b2532, BORDER=0xff304052,
        WHITE=0xffedf5ff, MUTED=0xffa4b6ce, CYAN=0xff60a5fa,
        GREEN=0xff65e5a2, AMBER=0xffffcb76;
    private final Activity activity;
    private final boolean compact;
    private final int horizontalPad, topPad, bottomPad;
    private final TextView status, signal, foreground, message, warning, reason;
    private final LinearLayout actions, tools;
    private Button start;
    private Bundle data;
    private boolean connected, pending, stopped;

    ControlCenterView(Activity a) {
        super(a);
        activity=a;
        var cfg=a.getResources().getConfiguration();
        compact=cfg.screenWidthDp<500 || cfg.screenHeightDp<500;
        horizontalPad=dp(compact?10:24);
        topPad=bottomPad=dp(compact?6:16);
        setOrientation(VERTICAL);
        setBackground(gradient(new int[]{BG,0xff111b2b,BG},0,0));
        setPadding(horizontalPad,topPad,horizontalPad,bottomPad);
        LinearLayout title=horizontal();
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.addView(text("GameCenter",compact?19:26,WHITE,true),new LayoutParams(0,-2,1));
        title.addView(text("v"+BuildConfig.VERSION_NAME.replace("-candidate",""),13,CYAN,true));
        addView(title);
        space(this,compact?6:16);

        ScrollView scroll=new ScrollView(a);
        addView(scroll,new LayoutParams(-1,0,1));
        LinearLayout content=vertical();
        scroll.addView(content,new ScrollView.LayoutParams(-1,-2));
        LinearLayout tv=panel("电视 · HDMI","",CYAN);
        content.addView(tv);
        signal=text("",compact?17:22,WHITE,true);
        foreground=text("",compact?13:15,MUTED,false);
        status=text("",compact?13:15,MUTED,false);
        warning=text("",compact?13:15,AMBER,false);
        tv.addView(signal);
        tv.addView(foreground);
        tv.addView(status);
        tv.addView(warning);
        space(content,compact?4:12);
        actions=vertical();
        content.addView(actions);
        message=text("",compact?12:14,MUTED,false);
        message.setPadding(dp(4),dp(6),dp(4),dp(10));
        content.addView(message);
        tools=horizontal();
        content.addView(tools);
        reason=text("",compact?12:14,MUTED,false);
        reason.setPadding(dp(4),dp(8),dp(4),dp(8));
        content.addView(reason);
        render();
    }

    Button action(String key,String label,OnClickListener listener) {
        boolean auxiliary=key.equals("refresh") || key.equals("restart");
        Button button=styledButton(label,key.equals("stop")?AMBER:CYAN);
        button.setOnClickListener(listener);
        LayoutParams p=auxiliary?new LayoutParams(0,-2,1):lp(-1,-2);
        if (key.equals("restart")) p.leftMargin=dp(6);
        p.bottomMargin=dp(compact?4:8);
        (auxiliary?tools:actions).addView(button,p);
        if(key.equals("start")) start=button;
        return button;
    }
    void initialFocus(){ start.requestFocus(); }
    TextView message(){return message;}
    void connection(boolean connected,boolean pending,boolean stopped){
        this.connected=connected;
        this.pending=pending;
        this.stopped=stopped;
        if(!connected)data=null;
        render();
    }
    void snapshot(Bundle b){ data=b; render(); }
    private void render() {
        boolean valid=connected && data!=null && !data.getBoolean("versionMismatch");
        String state=valid?data.getString("state",""):"";
        String phase=switch(state){
            case "WAIT_SYSTEM" -> "等待系统";
            case "WAIT_UNLOCK" -> "等待解锁";
            case "IDLE" -> "等待接入电视";
            case "CONFIGURING" -> "等待回读";
            case "READY" -> "服务就绪";
            case "GAMING" -> "游戏中，不打扰";
            case "RECOVERING" -> "重新检测中";
            case "DEGRADED" -> "操作受限";
            case "STOPPED" -> "已停止";
            default -> stopped?"已停止":connected?"等待版本确认":"未连接";
        };
        status.setText(pending?"处理中…":phase);
        status.setTextColor("READY".equals(state)?GREEN:"DEGRADED".equals(state)?AMBER:MUTED);
        boolean known=valid && data.getBoolean("hdmiKnown");
        signal.setText(known?data.getString("physicalHdmi","未检测到电视"):"输出未确认");
        signal.setTextColor(known && data.getBoolean("physical1080p60")?GREEN:WHITE);
        String front=known && data.containsKey("physicalHdmi")?data.getString("frontend","UNKNOWN"):"";
        foreground.setText(switch(front){
            case "EMPTY" -> "电视空闲";
            case "GAME" -> "花生游戏在前台";
            case "LIBRARY" -> "花生游戏库在前台，未验证全屏";
            case "OTHER" -> "电视已被占用。请退出电视应用，从手机小外屏操作。";
            case "UNKNOWN" -> "无法确认前台，不操作";
            default -> "";
        });
        foreground.setVisibility(front.isEmpty()?GONE:VISIBLE);
        warning.setText(valid?data.getString("migrationNotice",""):"");
        warning.setVisibility(warning.length()==0?GONE:VISIBLE);
        String detail=valid?data.getString("reason",""):"";
        reason.setText(switch(detail){
            case "retaining actual TV mode" -> "未确认 1080p60，以上方实际输出为准。";
            case "requesting physical 1080p60" -> "正在请求 1080p60。";
            case "library launch blocked or not confirmed", "library not observed on TV" ->
                "请先退出其他屏幕上的花生任务，然后刷新。";
            case "display cleanup incomplete; reconnect TV or exit game and retry stop" ->
                "恢复未完成。请接回原电视、退出游戏，再点停止。";
            case "HDMI discovery uncertain", "observation failed" -> "请检查 HDMI 连接并刷新。";
            default -> "";
        });
        reason.setVisibility(reason.length()==0?GONE:VISIBLE);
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
    private Button styledButton(String title,int accent){
        Button b=new Button(activity);b.setText(title);b.setAllCaps(false);b.setTextSize(compact?14:15);
        b.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(48));b.setMinimumHeight(dp(48));b.setPadding(dp(8),dp(6),dp(8),dp(6));
        b.setStateListAnimator(null);b.setFocusable(true);b.setFocusableInTouchMode(false);b.setId(View.generateViewId());
        b.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},new int[]{0xff71809a,WHITE}));
        StateListDrawable state=new StateListDrawable();
        state.addState(new int[]{-android.R.attr.state_enabled},tile(0xff182238,0xff28344a,1));
        state.addState(new int[]{android.R.attr.state_focused},tile(0xff205276,accent,3));
        state.addState(new int[]{android.R.attr.state_pressed},tile(0xff284764,accent,2));
        state.addState(new int[]{},tile(0xff293747,0xff354d73,1));
        b.setBackground(state);
        return b;
    }
    private LinearLayout panel(String title,String subtitle,int color){
        LinearLayout l=vertical();l.setPadding(dp(compact?9:14),dp(compact?5:12),dp(compact?9:14),dp(compact?5:14));
        l.setBackground(gradient(new int[]{PANEL,PANEL},16,BORDER));
        l.addView(text(title,compact?12:19,color,true));if(!subtitle.isEmpty()){TextView sub=text(subtitle,12,MUTED,false);sub.setPadding(0,dp(4),0,dp(compact?6:10));l.addView(sub);}return l;
    }
}
