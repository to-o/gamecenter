package gamecenter.app;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.IBinder;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import com.topjohnwu.superuser.ipc.RootService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private IRootControl remote;
    private ServiceConnection binding;
    private int lastPid=-1;
    private int restartingPid=-1;
    private boolean restartPending;
    private IBinder restartBinder;
    private IBinder.DeathRecipient restartDeath;
    private boolean requested, destroyed, busy, stopOnly, confirmedStopped;
    private long generation;
    private TextView output;
    private ControlCenterView dashboard;
    private DeviceMonitor monitor;
    private CoolerReader cooler;
    private Button games;
    private boolean loadingGames;
    private Button connect, refresh, stop, library, restart, mode1080;
    private enum Request { START, STATUS, CACHED, FOCUS_READ, OPEN_LIBRARY, RETURN_FOCUS, MANUAL_1080, CONFIRM_REPLUG }
    private final android.os.Handler uiHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean visible, cacheInFlight;
    private Bundle lastSnapshot;
    private boolean statusDirty,compatible,awaitingLibrary,focusReadPending;
    private final Runnable refreshEvent=()->{
        if(!visible||destroyed||remote==null||!compatible)return;
        if(busy||restartPending||cacheInFlight){statusDirty=true;return;}
        statusDirty=false;
        query(Request.CACHED);
    };
    private final IStatusListener listener=new IStatusListener.Stub(){
        @Override public void onStatusChanged(){
            uiHandler.post(()->requestCached());
        }
    };
    private void requestCached(){
        if(!visible||destroyed||remote==null||!compatible)return;
        statusDirty=true;
        if(!uiHandler.hasCallbacks(refreshEvent))uiHandler.postDelayed(refreshEvent,150);
    }
    private void listen(IRootControl service,boolean enabled){
        if(service==null||!compatible)return;
        worker.execute(()->{
            try{service.setStatusListener(listener,enabled);}catch(Exception ignored){}
            if(enabled)uiHandler.post(()->{if(remote==service)requestCached();});
        });
    }
    private Intent daemonIntent() {
        return new Intent(this, GameCenterRootService.class)
            .addCategory(RootService.CATEGORY_DAEMON_MODE);
    }
    private ServiceConnection newConnection() { return new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (destroyed || !requested || binding!=this) return;
            remote = IRootControl.Stub.asInterface(binder);
            generation++;
            busy = false;compatible=false;
            renderButtons();
            if(stopOnly){stopOnly=false;stopForRestart(false);}else handshake();
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            if(destroyed||binding!=this)return;
            remote = null;compatible=false;
            busy = false;
            requested = false;
            stopOnly=false;
            generation++;
            lastSnapshot=null;statusDirty=false;
            uiHandler.removeCallbacks(refreshEvent);
            if(!restartPending) output.setText("核心连接中断，未确认已停止。点「启动核心」重新连接。");
            renderButtons();
        }
    }; }
    /** Old daemons understand getStatus(false). Do not send new methods or START before handshake. */
    private static final String SAVED_CORE="existing_core_handle";
    private IBinder restoredBinder;
    private IBinder.DeathRecipient restoredDeath;
    private boolean checkOnly;
    @Override protected void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);
        if(remote!=null&&compatible)out.putBinder(SAVED_CORE,remote.asBinder());
    }
    private void forgetRestored(){
        if(restoredBinder!=null&&restoredDeath!=null){try{restoredBinder.unlinkToDeath(restoredDeath,0);}catch(RuntimeException ignored){}}
        restoredBinder=null;restoredDeath=null;
    }
    private void restoreExisting(Bundle saved){
        if(saved==null)return;
        IBinder b=saved.getBinder(SAVED_CORE);if(b==null||!b.isBinderAlive())return;
        restoredBinder=b;restoredDeath=()->runOnUiThread(()->{
            if(destroyed||restartPending||restoredBinder!=b)return;
            forgetRestored();remote=null;compatible=false;requested=false;busy=false;generation++;
            lastSnapshot=null;confirmedStopped=false;output.setText("原核心连接中断，运行状态未知。");renderButtons();
        });
        try{b.linkToDeath(restoredDeath,0);}catch(android.os.RemoteException e){forgetRestored();return;}
        remote=IRootControl.Stub.asInterface(b);requested=true;generation++;checkOnly=true;handshake();
    }
    private void handshake(){
        IRootControl service=remote;
        final boolean observing=checkOnly;checkOnly=false;
        if(service==null)return;
        busy=true;renderButtons();
        long attempt=generation;
        worker.execute(()->{
            Bundle b=null;
            try{b=service.getStatus(false);}catch(Exception ignored){}
            Bundle result=b;
            runOnUiThread(()->{
                if(destroyed||generation!=attempt||remote!=service)return;
                busy=false;
                lastPid=result==null?-1:result.getInt("pid",-1);
                compatible=CoreIdentity.matches(result);
                lastSnapshot=result==null?null:new Bundle(result);
                if(lastSnapshot!=null)lastSnapshot.putBoolean("versionMismatch",!compatible);
                dashboard.snapshot(lastSnapshot);
                if(!compatible){
                    output.setText(lastPid>0
                        ? "核心身份不匹配，未启动。点「重启核心」切换到当前版本。"
                        : "未确认核心身份，未启动。请先「停止并恢复输出」，再启动电视模式。");
                    renderButtons();return;
                }
                String life=result.getString("lifecycle","");
                if("CLEANUP_REQUIRED".equals(life)||result.getBoolean("cleanupRequired",false)){
                    if(visible)listen(remote,true);
                    output.setText("上次停止未完成。点「停止并恢复输出」重试，离线屏幕的记录会保留。");renderButtons();return;
                }
                if("RUNNING".equals(life)){
                    if(visible)listen(remote,true);
                    output.setText("已连接正在运行的核心，未重启。");renderButtons();
                    if(lastSnapshot.containsKey("physicalHdmi")){focusReadPending=true;drainFocusRead();}
                    return;
                }
                if(observing || !"STOPPED".equals(life)){
                    releaseBinding();remote=null;requested=false;compatible=false;lastSnapshot=null;generation++;
                    confirmedStopped="STOPPED".equals(life);output.setText(confirmedStopped?"已确认电视业务停止。":"未确认核心状态，未启动。");renderButtons();return;
                }
                if(!persist(true)){renderButtons();return;}
                if(visible)listen(remote,true);
                query(Request.START);
            });
        });
    }
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setDecorFitsSystemWindows(false);
        dashboard = new ControlCenterView(this);
        cooler=new CoolerReader(this,dashboard);
        dashboard.coolerActions(cooler::toggle,cooler::leave);
        monitor=new DeviceMonitor(this,dashboard.deviceStatus(),this::updateUiObservation);
        connect = dashboard.action("start", "连接或启动电视模式", v -> connect());
        refresh = dashboard.action("refresh", "刷新状态", v -> query(Request.STATUS));
        library = dashboard.action("library", "在电视打开花生", v -> query(switch(homeAction(lastSnapshot)){
            case OPEN -> Request.OPEN_LIBRARY; case RETURN -> Request.RETURN_FOCUS; default -> Request.FOCUS_READ;
        }));
        games = dashboard.action("games", "选择其他游戏", v -> showGames());
        mode1080 = dashboard.action("mode", "切换 1080p60", v -> select1080());
        restart = dashboard.action("restart", "重启核心", v -> stopForRestart(true));
        stop = dashboard.action("stop", "停止并恢复输出", v -> stop());
        output = dashboard.message();
        output.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        output.setText("看设备状态不需要启动电视模式。");
        setContentView(dashboard);
        dashboard.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets safe=insets.getInsets(android.view.WindowInsets.Type.systemBars()
                | android.view.WindowInsets.Type.displayCutout());
            dashboard.safeInsets(safe);
            return insets;
        });
        dashboard.requestApplyInsets();
        renderButtons();
        dashboard.initialFocus();
        restoreExisting(saved);
    }
    private void renderButtons() {
        games.setEnabled(!loadingGames&&!busy&&!restartPending&&!awaitingLibrary);
        connect.setEnabled(!requested && !busy && !restartPending);
        refresh.setEnabled(remote != null && !busy && !restartPending);
        String blocked = libraryBlockedBy();
        library.setText(switch(homeAction(lastSnapshot)){
            case RETURN -> "输入焦点切回电视";
            case CHECK, NONE -> "确认系统输入焦点";
            default -> "在电视打开花生";
        });
        library.setEnabled(blocked==null);
        library.setStateDescription(blocked);
        dashboard.libraryAvailability(blocked==null);
        boolean modeReady=remote!=null&&compatible&&!needsCleanup()&&!busy&&!restartPending&&!awaitingLibrary&&lastSnapshot!=null
            && lastSnapshot.getBoolean("manual1080") && !"QUEUED_OR_RUNNING".equals(lastSnapshot.getString("taskState"))
            && switch(lastSnapshot.getString("physicalModeStatus","")){
                case "REQUESTING","REQUESTED","ALREADY_PREFERRED","REPLUG_ARMED","REPLUG_CLEANUP_FAILED" -> false; default -> true;};
        mode1080.setVisibility(modeReady?View.VISIBLE:View.GONE);
        mode1080.setEnabled(modeReady);
        restart.setText(needsCleanup()&&compatible?"重试恢复并重启核心":"重启核心");
        restart.setEnabled(remote != null && !busy && !restartPending && lastPid>0 && (!needsCleanup()||compatible));
        stop.setEnabled(!busy && !restartPending);
        dashboard.connection(remote != null, busy || restartPending || (requested && remote == null), confirmedStopped);
        if(remote==null){lastSnapshot=null;awaitingLibrary=false;focusReadPending=false;}
        drainFocusRead();
    }
    private void showGames(){
        if(loadingGames||busy||restartPending)return;
        loadingGames=true;
        games.setText("正在读取应用…");
        renderButtons();
        worker.execute(()->{
            java.util.List<GamePicker.Entry> found;
            try{found=GamePicker.load(this);}catch(RuntimeException e){found=java.util.List.of();}
            var entries=found;
            runOnUiThread(()->{
                if(destroyed)return;
                loadingGames=false;
                games.setText("选择其他游戏");
                renderButtons();
                if(!visible||isFinishing())return;
                if(entries.isEmpty()){notice("没有可用的其他桌面应用。");return;}
                GamePicker.show(this,entries,this::confirmGame);
            });
        });
    }
    private void notice(String message){
        output.setText(message);
        android.widget.Toast.makeText(this,message,android.widget.Toast.LENGTH_SHORT).show();
    }
    private void confirmGame(GamePicker.Entry entry){
        String reason=libraryBlockedBy();
        if(reason==null && !"READY".equals(lastSnapshot.getString("state")))
            reason="请先退出当前游戏，等待电视就绪。";
        String message=entry.component().getPackageName()+"\n"+(reason==null?
            "将在当前外接屏打开。部分游戏可能只支持手机屏幕。":reason+"。可先记住选择。");
        long session=lastSnapshot==null?-1:lastSnapshot.getLong("generation",-1);
        long bindingId=generation;
        boolean canSend=reason==null;
        new android.app.AlertDialog.Builder(this).setTitle(entry.label()).setMessage(message)
            .setNegativeButton("取消",null).setPositiveButton(canSend?"在电视打开":"记住选择",(dialog,which)->{
                getPreferences(0).edit().putString("lastChoice",entry.component().flattenToString()).apply();
                if(!canSend){notice("已记住，下次选择时排在第一位。");return;}
                if(bindingId!=generation || libraryBlockedBy()!=null || session!=lastSnapshot.getLong("generation",-1)){
                    notice("电视状态已变，请重新选择。");return;
                }
                launchGame(entry,session);
            }).show();
    }
    private void launchGame(GamePicker.Entry entry,long session){
        var service=remote;
        long attempt=generation;
        long startedAt=android.os.SystemClock.elapsedRealtime();
        busy=true;
        renderButtons();
        output.setText("正在核对外接屏和前台游戏…");
        worker.execute(()->{
            Bundle received=null;
            try{received=service.execute("PREPARE_GAME",session);}catch(Exception ignored){}
            Bundle proof=received;
            runOnUiThread(()->{
                if(destroyed||attempt!=generation||remote!=service)return;
                busy=false;
                renderButtons();
                if(!visible || !CoreIdentity.matches(proof) || proof.getLong("generation",-1)!=session
                        || proof.getInt("launchDisplay",-1)<=1 || android.os.SystemClock.elapsedRealtime()-startedAt>5000){
                    notice("未能确认电视空闲，请检查连接和前台游戏后重试。");
                    requestCached();return;
                }
                try{
                    GamePicker.open(this,entry,proof.getInt("launchDisplay"));
                    output.setText("已请求打开 "+entry.label()+"，请在外接屏确认画面。");
                }catch(RuntimeException e){
                    notice("系统或游戏未允许外接启动，请检查应用和 HDMI 连接。");
                }
                requestCached();
            });
        });
    }
    private void select1080(){
        Bundle selected=lastSnapshot;
        if(needsCleanup()||selected==null||!selected.getBoolean("manual1080")||busy||!compatible)return;
        if(!selected.getBoolean("manualReplug")){query(Request.MANUAL_1080);return;}
        final long selectedSession=selected.getLong("generation",-1), selectedBinding=generation;
        new android.app.AlertDialog.Builder(this).setTitle("让这台电视重新握手？")
            .setMessage("系统已请求 1080p60，但电视仍输出 4K。确认后请在 60 秒内拔插同一台电视的 HDMI，不要换屏。握手完成或等待到期后会清理临时设置。")
            .setNegativeButton("取消",null).setPositiveButton("准备拔插",(dialog,button)->{
                if(selectedBinding==generation && lastSnapshot!=null
                    && selectedSession==lastSnapshot.getLong("generation",-1) && lastSnapshot.getBoolean("manualReplug"))
                    query(Request.CONFIRM_REPLUG);
                else output.setText("连接或电视状态已变，请重新选择。");
            }).show();
    }
    private String libraryBlockedBy() {
        if(needsCleanup())return "请先停止并恢复上次会话";
        if (busy || restartPending || awaitingLibrary) return "正在处理上一项操作";
        if (remote==null) return "请先启动电视模式";
        if (!compatible) return "请先切换到当前核心版本";
        Bundle s=lastSnapshot;
        if (s==null) return "电视输出未确认，请刷新状态";
        if ("QUEUED_OR_RUNNING".equals(s.getString("taskState"))) return "核心正在处理上一项操作";
        String state=s.getString("state","");
        if ("WAIT_UNLOCK".equals(state)) return "请先解锁手机，再刷新状态";
        if ("WAIT_SYSTEM".equals(state)) return "请等待系统就绪，再刷新状态";
        if (!"RUNNING".equals(s.getString("lifecycle"))) return "核心未运行。请停止并恢复后重新启动";
        if (!s.getBoolean("hdmiKnown")) return "电视输出未确认，请检查 HDMI 并刷新";
        if (!s.containsKey("physicalHdmi")) return "请连接物理 HDMI；不使用投屏或虚拟输出";
        return switch (s.getString("frontend","")) {
            case "LIBRARY", "GAME", "EMPTY" -> ("READY".equals(state) || "GAMING".equals(state) || "DEGRADED".equals(state) || ("CONFIGURING".equals(state) && "PREFER_HDMI_MODE".equals(s.getString("pending")))) ? null : "尚未就绪，请等待或刷新";
            case "OTHER" -> "电视被其他应用占用，请退出该应用";
            default -> "电视前台未确认，请刷新状态";
        };
    }

    private static boolean libraryPending(Bundle s) {
        return "OPEN_LIBRARY".equals(s.getString("pending")) || "RECOVERING".equals(s.getString("state"))
            || "QUEUED_OR_RUNNING".equals(s.getString("taskState"));
    }

    private static String libraryReceipt(Bundle s) {
        String front=s.getString("frontend","UNKNOWN");
        if("LIBRARY".equals(front)||"GAME".equals(front)){
            String picture="GAME".equals(front)?"游戏在电视前台。":"花生游戏库在电视前台。";
            return picture+focusLabel(s)+"；是否铺满以电视画面为准。";
        }
        return switch(front){
            case "OTHER" -> "电视被其他应用占用，未确认打开花生。";
            case "EMPTY" -> "未确认花生已在电视前台，未确认系统输入焦点。";
            default -> "未确认电视前台或系统输入焦点，请检查 HDMI 并刷新。";
        };
    }
    static String focusLabel(Bundle s){return switch(s.getString("tvFocus","UNKNOWN")){
        case "TV" -> "系统输入焦点：电视上的花生";
        case "ELSEWHERE" -> "系统输入焦点：其他屏幕";
        default -> "系统输入焦点：未确认";
    };}
    static gamecenter.core.TvHandoff.HomeAction homeAction(Bundle s){
        if(s==null)return gamecenter.core.TvHandoff.HomeAction.NONE;
        try{return gamecenter.core.TvHandoff.home(gamecenter.core.CorePolicy.Frontend.valueOf(s.getString("frontend","UNKNOWN")),
            gamecenter.core.TvHandoff.Focus.valueOf(s.getString("tvFocus","UNKNOWN")));}
        catch(IllegalArgumentException e){return gamecenter.core.TvHandoff.HomeAction.NONE;}
    }

    private boolean persist(boolean run) {
        try { new RunIntentStore(this).write(new RunIntentStore.Value(run)); return true; }
        catch (Exception e) { output.setText("启动策略保存失败，未执行操作。"); return false; }
    }
    private void connect() { bindCore(false); }
    private void bindCore(boolean stopping) {
        if (requested || restartPending) return;
        if (stopping && !persist(false)) return;
        stopOnly=stopping;confirmedStopped=false;
        requested = true;
        generation++;
        long attempt = generation;
        output.setText(stopping?"连接核心以完成停止及资源清理……":"等待 Root 授权和 Binder 连接……");
        renderButtons();
        try {
            releaseBinding();
            binding=newConnection();
            RootService.bind(daemonIntent(), binding);
        } catch (RuntimeException e) {
            requested = false;
            stopOnly=false;
            releaseBinding();
            output.setText("连接失败：" + e.getClass().getSimpleName());
            renderButtons();
            return;
        }
        output.postDelayed(() -> {
            if (!destroyed && attempt == generation && remote == null) {
                // Retire this request and reject late callbacks; do not start an unattended core.
                generation++;
                requested=false;
                stopOnly=false;
                remote=null;
                releaseBinding();
                output.setText("Root 连接超时。请在小外屏检查 Magisk 授权；若授权窗口不可见，需使用独立 ADB/scrcpy 恢复通道。");
                renderButtons();
            }
        }, 15000);
    }
    private void query(Request request) {
        IRootControl service = remote;
        long targetGeneration=lastSnapshot==null?-1:lastSnapshot.getLong("generation",-1);
        boolean mayReconcile=compatible&&!needsCleanup();
        boolean passive=request==Request.CACHED||request==Request.FOCUS_READ;
        if (service == null || busy || (!compatible&&request!=Request.STATUS) || (passive&&cacheInFlight)) return;
        if(passive)cacheInFlight=true;else busy=true;
        long attempt = generation;
        if (!passive) {
            output.setText(switch(request) {
                case START -> "正在启动核心并检测电视…";
                case OPEN_LIBRARY -> "正在将花生送到电视…";
                case RETURN_FOCUS -> "正在核对电视并切回系统输入焦点…";
                default -> "正在核对设备状态…";
            });
            renderButtons();
        }
        worker.execute(() -> {
            Bundle received=null;
            try {
                received = switch(request) {
                    case STATUS -> service.getStatus(mayReconcile);
                    case CACHED -> service.getStatus(false);
                    case FOCUS_READ -> service.execute("READ_TV_FOCUS",targetGeneration);
                    case MANUAL_1080, CONFIRM_REPLUG -> service.execute(request.name(),targetGeneration);
                    case RETURN_FOCUS -> service.execute("RETURN_FOCUS",targetGeneration);
                    case OPEN_LIBRARY -> service.execute("OPEN_LIBRARY",targetGeneration);
                    default -> service.execute(request.name(),-1);
                };
            } catch (Exception ignored) {}
            Bundle result=received;
            runOnUiThread(() -> {
                if(passive)cacheInFlight=false;
                if (destroyed || attempt != generation || (passive&&(!visible||busy))) {
                    if(!destroyed&&statusDirty)requestCached();
                    return;
                }
                if(!passive)busy=false;
                if(result==null || result.containsKey("error")){
                    if(request==Request.FOCUS_READ && lastSnapshot!=null){
                        lastSnapshot.putString("tvFocus","UNKNOWN");dashboard.snapshot(lastSnapshot);
                    }
                    if (!passive) {
                        String taskState=result==null?"":result.getString("taskState","");
                        if(request==Request.OPEN_LIBRARY||request==Request.RETURN_FOCUS)awaitingLibrary="RUNNING_UNCONFIRMED".equals(taskState);
                        output.setText(switch(taskState) {
                            case "CANCELLED_BEFORE_START" -> "操作尚未执行，已取消。";
                            case "RUNNING_UNCONFIRMED" -> "操作可能还在运行。先刷新状态，不要重复点击。";
                            default -> "未确认操作结果。请刷新状态后再决定是否重试。";
                        });
                        lastSnapshot=null;
                        dashboard.snapshot(null);
                    }
                } else {
                    int pid=result.getInt("pid",-1);
                    if(pid>0)lastPid=pid;
                    lastSnapshot=new Bundle(result);
                    lastSnapshot.putBoolean("versionMismatch",!compatible);
                    dashboard.snapshot(lastSnapshot);
                    if(!compatible)output.setText("核心身份不匹配，请重启核心或先停止。");
                    else if(restartingPid>0 && pid>0) {
                        output.setText(pid!=restartingPid?"已确认换为新的核心进程。":"未确认更换核心进程，请刷新状态。");
                        restartingPid=-1;
                    } else if (request==Request.OPEN_LIBRARY || request==Request.RETURN_FOCUS || awaitingLibrary) {
                        awaitingLibrary=libraryPending(result);
                        if(!awaitingLibrary)output.setText(libraryReceipt(result));
                        else if(!passive)output.setText("正在回读电视前台，请稍候。");
                    } else if(request==Request.MANUAL_1080 || request==Request.CONFIRM_REPLUG) {
                        output.setText(request==Request.CONFIRM_REPLUG?("REPLUG_ARMED".equals(result.getString("physicalModeStatus"))?"拔插方式已启用，请看电视模式卡片。":"未启用拔插方式；请以上方当前状态为准。"):"已检查切换请求；以上方实际输出为准。");
                    } else if(request==Request.START) {
                        output.setText("RUNNING".equals(result.getString("lifecycle"))
                            ? "核心已启动；电视与花生状态以上方为准。"
                            : "未确认核心已启动。请查看上方状态或刷新。");
                    } else if(!passive)output.setText("已刷新设备状态。");
                }
                renderButtons();
                if(statusDirty)requestCached();
            });
        });
    }
    private boolean needsCleanup(){
        return lastSnapshot!=null&&(lastSnapshot.getBoolean("cleanupRequired",false)
            ||"CLEANUP_REQUIRED".equals(lastSnapshot.getString("lifecycle","")));
    }
    private void stop() { stopForRestart(false); }
    private void stopForRestart(boolean restartAfter) {
        if (busy || restartPending || (restartAfter && (remote==null||lastPid<=0||(needsCleanup()&&!compatible)))) return;
        if (!persist(false)) return;
        IRootControl service = remote;
        if (service != null) {
            busy = true;
            awaitingLibrary=false;
            output.setText("正在停止核心并恢复其占用的显示设置…");
            renderButtons();
            long attempt = generation;
            worker.execute(() -> {
                Bundle received=null;
                try { received=service.execute("STOP",-1); }
                catch (Exception ignored) {}
                Bundle result=received;
                boolean confirmed=result!=null && "STOPPED".equals(result.getString("state"));
                runOnUiThread(() -> {
                    if(destroyed || attempt != generation)return;
                    busy = false;
                    if(confirmed) {
                        deferredOnStop=result.getInt("deferredResources",0);
                        requestTermination(service.asBinder(),restartAfter);
                    }
                    else {
                        if(result!=null && compatible && !result.containsKey("error")){
                            lastSnapshot=new Bundle(result);
                            dashboard.snapshot(lastSnapshot);
                        } else {
                            lastSnapshot=null;
                            dashboard.snapshot(null);
                        }
                        String task=result==null?"":result.getString("taskState","");
                        output.setText(switch(task){
                            case "RUNNING_UNCONFIRMED" -> "操作仍可能在执行。请刷新状态，确认结果后再重试停止。";
                            case "CANCELLED_BEFORE_START" -> "停止请求排队超时，未执行。请稍后重试停止。";
                            default -> "未确认停止。请检查连接、退出当前游戏后重试停止。";
                        });
                        if(statusDirty)requestCached();
                        renderButtons();
                    }
                });
            });
            return;
        }
        // Explicit Stop may bind an existing (or inert new) daemon solely for cleanup.
        // Never send START on this path.
        if(requested){stopOnly=true;output.setText("连接完成后执行停止；不会启动业务。");renderButtons();}
        else bindCore(true);
    }
    private int deferredOnStop;
    private void requestTermination(IBinder binder,boolean restartAfter) {
        int oldPid=lastPid;
        restartPending=true;
        restartBinder=binder;
        restartDeath=()->runOnUiThread(()->{
            if(destroyed||!restartPending||restartBinder!=binder)return;
            clearRestartWait();
            releaseBinding();
            requested=false;remote=null;busy=false;compatible=false;
            if(restartAfter){
                restartingPid=oldPid;
                connect();
            }else{
                lastPid=-1;lastSnapshot=null;confirmedStopped=true;
                dashboard.snapshot(null);
                output.setText(deferredOnStop>0
                    ?"服务已退出。保留 "+deferredOnStop+" 条离线屏幕记录，可启动当前屏。接回原屏后点停止恢复。"
                    :"已确认 Root 服务退出，资源清理完成。");
                renderButtons();
            }
        });
        try {
            binder.linkToDeath(restartDeath,0);
            RootService.stop(daemonIntent());
            output.setText(restartAfter?"等待旧 Root 服务进程退出；退出后才重新启动。":"等待 Root 服务进程退出确认……");
            renderButtons();
            output.postDelayed(()->{
                if(!destroyed&&restartPending&&restartBinder==binder){
                    clearRestartWait();
                    generation++;releaseBinding();remote=null;requested=false;busy=false;stopOnly=false;
                    output.setText("Root 服务退出未确认，未重新启动；请手动连接检查。");
                    renderButtons();
                }
            },15000);
        } catch(Exception e) {
            clearRestartWait();
            output.setText("停止进程请求失败："+e.getClass().getSimpleName());
            renderButtons();
        }
    }
    private void clearRestartWait() {
        if(restartBinder!=null&&restartDeath!=null) {
            try {restartBinder.unlinkToDeath(restartDeath,0);}catch(RuntimeException ignored){}
        }
        restartBinder=null;restartDeath=null;restartPending=false;
    }
    private void releaseBinding() {
        forgetRestored();
        ServiceConnection old=binding;
        binding=null;
        if(old!=null)try{RootService.unbind(old);}catch(RuntimeException ignored){}
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(monitor!=null)monitor.windowFocusChanged(focused);
        updateUiObservation();
        if(focused && visible && compatible && lastSnapshot!=null && lastSnapshot.containsKey("physicalHdmi")
                && ("GAME".equals(lastSnapshot.getString("frontend"))||"LIBRARY".equals(lastSnapshot.getString("frontend")))){
            focusReadPending=true;
            drainFocusRead();
        }
    }
    private void drainFocusRead(){
        if(!focusReadPending||!visible||destroyed||remote==null||!compatible||busy||restartPending||awaitingLibrary||cacheInFlight)return;
        focusReadPending=false;query(Request.FOCUS_READ);
    }
    @Override public void onBackPressed(){
        if(dashboard!=null&&dashboard.back())return;
        super.onBackPressed();
    }
    private boolean started;
    private void updateUiObservation(){
        View decor=getWindow().getDecorView();android.view.Display d=decor.getDisplay();
        boolean now=started&&!destroyed&&decor.isAttachedToWindow()&&decor.getWindowVisibility()==View.VISIBLE
                &&d!=null&&d.isValid()&&d.getState()==android.view.Display.STATE_ON;
        if(now==visible)return;
        visible=now;
        if(now){if(remote!=null&&compatible)listen(remote,true);}
        else{statusDirty=false;focusReadPending=false;uiHandler.removeCallbacks(refreshEvent);if(remote!=null)listen(remote,false);}
    }
    @Override protected void onStart(){super.onStart();started=true;monitor.resume();updateUiObservation();}
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] grants){
        super.onRequestPermissionsResult(code,permissions,grants);
        if(code==CoolerReader.PERMISSION_REQUEST && cooler!=null)cooler.permissionResult(grants);
    }
    @Override protected void onStop(){
        started=false;updateUiObservation();monitor.pause();
        if(cooler!=null)cooler.leave();
        super.onStop();
    }
    @Override public void onDestroy() {
        if(cooler!=null)cooler.leave();
        if(monitor!=null)monitor.close();
        destroyed = true;visible=false;uiHandler.removeCallbacksAndMessages(null);
        generation++;
        clearRestartWait();
        releaseBinding();
        // Let a queued listener unregister finish; callbacks are ignored after destruction.
        worker.shutdown();
        super.onDestroy();
    }
}
