from pathlib import Path
import re
import sys
import subprocess
import xml.etree.ElementTree as ET

root = Path(__file__).resolve().parents[1]
app = root / "app/src/main"
manifest = ET.parse(app / "AndroidManifest.xml").getroot()
ns = "{http://schemas.android.com/apk/res/android}"
passed = 0
def check(ok, label):
    global passed
    if not ok:
        raise AssertionError(label)
    passed += 1
    print("PASS", label)

check(not (root / "magisk/service.sh").exists() and not (root / "magisk/module.prop").exists(), "no boot module source")
check(not (app / "java/gamecenter/app/BootstrapService.java").exists(), "no bootstrap bridge")
check(not any("BOOT" in a.get(ns + "name", "") for a in manifest.iter("action")), "no boot receiver")
check(not any("Bootstrap" in s.get(ns + "name", "") for s in manifest.iter("service")), "no bootstrap declaration")
main = (app / "java/gamecenter/app/MainActivity.java").read_text()
check(main.count("RootService.bind(") == 1 and "private void connect()" in main, "one explicit root binding path")
check(len(re.findall(r"\bconnect\(\)", main)) == 3 and 'v -> connect()' in main and 'restartingPid=oldPid;\n                connect();' in main, "connect callers are start and explicit restart")
check("toggleAuto" not in main and "autostart" not in main, "no auto-start UI")
widget = (app / "java/gamecenter/app/CoverWidgetProvider.java").read_text()
check("MainActivity.class" in widget and "RootService" not in widget and "startDiagnostics" not in widget, "widget opens UI only")
check("GameCenter-Magisk" not in (root / ".github/workflows/release.yml").read_text(), "APK-only release")
sources = "\n".join(p.read_text() for p in (app / "java").rglob("*.java"))
core = "\n".join(p.read_text() for p in (root / "core/src/main/java").rglob("*.java"))
build = (root / "app/build.gradle").read_text()
workflows = "\n".join(p.read_text() for p in (root / ".github/workflows").glob("*.yml"))
check(not any(x in sources+core for x in ("AdvancedPolicy", "WritePolicy", "ActionAuthorization", "advanced-action-policy", "write-policy")), "no runtime mode gate")
check("TRIAL_WRITES" not in sources+build+workflows and "gamecenterTrialWrites" not in build+workflows and "trial_writes" not in workflows, "one build variant")
check("manual run and known HDMI required" in sources and "!running.getAsBoolean()" in sources, "explicit manual run guard preserved")
check("LegacyRouteNotice" in sources and "input-route-journal.json" in sources and "bootId().equals(savedBoot)" in sources, "old boot-scoped route warning retained")
check("if(stopOnly){stopOnly=false;stopForRestart(false);}else handshake();" in main and "else bindCore(true);" in main, "explicit offline stop binds cleanup only")
check("if (stopping && !persist(false)) return;" in main and "if(!persist(true))" in main and "compatible=CoreIdentity.matches(result);" in main, "run intent granted only after identity handshake")
check("requestTermination(service.asBinder(),restartAfter);" in main and "binder.linkToDeath(restartDeath,0)" in main and "已确认 Root 服务退出" in main, "stop and restart share process death confirmation")
aidl=(app / "aidl/gamecenter/app/IRootControl.aidl").read_text()
check(aidl.count("Bundle ")==2 and "execute(String operation, long expectedGeneration)" in aidl and "getStatus(boolean refresh)" in aidl and "setStatusListener(IStatusListener listener, boolean enabled)" in aidl, "fixed IPC operations plus authorized cache listener")
check('service.execute("OPEN_LIBRARY",targetGeneration)' in main and '"--windowingMode", "1"' in sources and "SystemObservation.LIBRARY" in sources, "explicit library uses existing authorized service")
check(not any(x in sources+core for x in ("jr.brian", "Jarn", "InputRouter", "ControllerInventory", "REMOTE_", "AndroidInputBackend", "HomeEventPolicy", "keyevent", "InputDeviceListener", "addUniqueIdAssociation", "removeUniqueIdAssociation", "setFocusedTask", "move-task")), "no legacy input, Home or migration paths")
check('case "OPEN_LIBRARY" ->' in sources and "gameProcessAbsent()" in sources and '"move-stack"' in sources and '"focus"' in sources and "TvHandoff.plan" in sources, "explicit handoff replans a unique owned task; resolution write safety remains separate")
check(len(list((root / ".github/workflows").glob("*.yml")))==2, "two CI workflows")
check("stop.setEnabled(!busy && !restartPending);" in main and "confirmedStopped=true;" in main, "stop retry remains available and exit confirmation is separate")
check("FLAG_KEEP_SCREEN_ON" not in main and "refreshTick" not in main and "postDelayed(this,3000)" not in main, "no cover forced wake or status polling")
check("case CACHED -> service.getStatus(false)" in main and "listen(remote,false)" in main and "requestCached()" in main, "event-only cached UI and visibility-based unsubscribe")
check("oneway interface IStatusListener" in (app / "aidl/gamecenter/app/IStatusListener.aidl").read_text(), "one-way cache invalidation")
check("if(next==null||!next.equals(before))notifyChange();" in sources, "unchanged callback filtering")
handshake = main.split("private void handshake()", 1)[1].split("@Override public void onCreate", 1)[0]
reject = handshake.split("if(!compatible)", 1)[1].split("if(!persist(true))", 1)[0]
check("getStatus(false)" in handshake and "CoreIdentity.matches(result)" in handshake
      and "return;" in reject and "query(Request.START)" not in reject, "legacy-compatible version gate")
check("libraryBlockedBy()" in main and '"RUNNING".equals(s.getString("lifecycle"))' in main
      and '"QUEUED_OR_RUNNING".equals(s.getString("taskState"))' in main
      and "library.setStateDescription(blocked)" in main, "safe launch gating is accessible")
check("libraryReceipt(result)" in main and "是否铺满以电视画面为准" in main and
      "if(!awaitingLibrary)" in main, "library receipt is separate from fullscreen and follows observation")
check("CANCELLED_BEFORE_START" in sources and "RUNNING_UNCONFIRMED" in sources and "cancelBeforeStart()" in core, "explicit task timeout states")
check("wm_set_resumed_activity:I" in sources and "onForegroundChanged()" in core, "single event source foreground hints")
check("DisplayResourceJournal" in sources and "readValue" in sources and "requireSafe" in sources, "display writes journaled with fresh guard")
check("DrmInventory.connected()" in sources and "profile.matchesEdid(drm.edidSha256())" in sources
      and "HdmiVendorProfile.forSourceMode(" in sources, "reserved vendor profile requires exact source-mode/EDID pair")
check("hdmiMode.prepare(" not in sources and "prepareDisplay(" not in sources+core,
      "automatic HDMI never invokes a global vendor write")
monitor = (app / "java/gamecenter/app/DeviceMonitor.java").read_text()
reader = (app / "java/gamecenter/app/TelemetryRootService.java").read_text()
monitorAidl = (app / "aidl/gamecenter/app/IDeviceTelemetry.aidl").read_text()
check("monitor.resume();" in main and "monitor.pause();" in main and "monitor.close();" in main, "foreground page owns monitor lifecycle")
check("ACTION_BATTERY_CHANGED" in monitor and "addThermalStatusListener" in monitor and "removeThermalStatusListener" in monitor, "basic metrics do not use root")
check("new Intent(activity,TelemetryRootService.class)" in monitor and "CATEGORY_DAEMON_MODE" not in monitor
      and "GameCenterRootService" not in monitor+reader and "RunIntentStore" not in monitor+reader,
      "dedicated non-daemon capability, never HDMI")
begin=monitor.split("private void bind(boolean explicit)",1)[1].split("private void sample()",1)[0]
gate=monitor.split("private boolean beginConsent",1)[1].split("private MonitorAccess readAccess()",1)[0]
check("!explicit&&(retryManually||!access.automatic())" in gate and "!explicit&&prefs.contains(PENDING_BIND)" in gate
      and "if(!edit.commit())" in gate and begin.index("if(!beginConsent(explicit))return;")<begin.index("RootService.bind("),
      "durable prompt latch must succeed before automatic or explicit root binding")
check("if(readAccess()==MonitorAccess.OFF)" in monitor and "if(connecting&&!hasSource)" in monitor and "if(!completeConsent())" in monitor
      and "if(!previousGrant)edit.putString(ACCESS,MonitorAccess.RETRY.name())" in gate and "id.equals(prefs.getString(PENDING_BIND" in gate
      and "readAccess()==MonitorAccess.OFF" in gate and "private void retirePageConnection(){disconnect();}" in monitor,
      "explicit OFF and attempt ownership prevent stale grants; confirmed access survives incomplete bind")
check("!surfaceVisible()||binding!=null||!activity.hasWindowFocus()" in begin
      and "surfaceVisible()&&(!connecting||previousGrant||activity.hasWindowFocus())" in monitor
      and "if(!canRead()){suspendSamples();return;}" in monitor
      and "if(monitor!=null)monitor.windowFocusChanged(focused);" in main,
      "initial root binding requires focus, existing grant does not")
dashboard=(app / "java/gamecenter/app/ControlCenterView.java").read_text()
monitor_card=(app / "java/gamecenter/app/DeviceStatusCard.java").read_text()
check("card.getWindowVisibility()!=View.VISIBLE" in monitor and "display.getState()==Display.STATE_ON" in monitor
      and "card.getDisplay()" in monitor and "registerDisplayListener(displayListener,handler)" in monitor
      and "DisplayManager.EVENT_TYPE_DISPLAY_STATE" in monitor
      and "unregisterDisplayListener(displayListener)" in monitor and "onWindowVisibilityChanged" in monitor_card
      and "onDetachedFromWindow" in monitor_card and "else retirePageConnection();" in monitor,
      "observe only the lit visible window's own display, suspend on hide or screen off")
suspend=monitor.split("private void suspendSamples()",1)[1].split("private void foreground()",1)[0]
check("request++" in suspend and "handler.removeCallbacks(next)" in suspend
      and "if(hasSample){\n            temperaturePending=detailsOpen;" in suspend
      and "handler.removeCallbacks(sampleDeadline)" in suspend and "disconnect()" not in suspend
      and "if(!canRead()){suspendSamples();return;}" in monitor,
      "screen off retires stale reads, never revokes access or steals focus")
check('dashboard.libraryAvailability(blocked==null)' in main and 'open.setVisibility(connected&&canOpen&&!pending?VISIBLE:GONE)' in dashboard
      and 'start.setVisibility(!connected&&!pending?VISIBLE:GONE)' in dashboard, "one contextual TV action, gated by verified core state")
check("monitorRow.addView(permission,action)" in monitor_card and "重新连接" in monitor_card
      and "registerOnBackInvokedCallback(" in dashboard and "unregisterOnBackInvokedCallback(" in dashboard,
      "inline consent control and native back for monitor/recovery")
check(dashboard.index('dashboard.addView(tv,')<dashboard.index('addWithGap(dashboard,deviceStatus,')
      and 'stop.setVisibility(inRecovery||page==Page.HOME&&connected?VISIBLE:GONE);' in dashboard,
      "TV-first discovery preserves offline recovery")
check('Binder.getCallingUid()!=allowedUid' in reader and monitorAidl.count("void ")==1
      and 'void readSample(boolean onDemandTemperature, ITelemetrySample callback);' in monitorAidl
      and 'if(onDemandTemperature)readTemperatures(result);' in reader,
      "fixed uid-checked read-only sample plus on-demand sensors")
check('token!=generation){unbind(this);return;}' in monitor and 'generation!=token||request!=id' in monitor
      and "if(!connecting||inFlight)retirePageConnection();" in monitor and "handler.removeCallbacks(next)" in monitor,
      "late bind, timeout, stale sample retired")
root_service=(app / "java/gamecenter/app/GameCenterRootService.java").read_text()
platform=(app / "java/gamecenter/app/DiagnosticPlatform.java").read_text()
handoff=(app / "java/gamecenter/app/ExternalDisplayActions.java").read_text()
read_branch=root_service.split("else if(command==CoreService.Command.READ_TV_FOCUS)",1)[1].split("}else",1)[0]
check("core.submit(command,expectedGeneration)" in read_branch and "onObservationChanged" not in read_branch and
      'case FOCUS_READ -> service.execute("READ_TV_FOCUS",targetGeneration);' in main, "checking input uses read-only queue, not policy reconciliation")
check("focusReadPending=true" in main and "drainFocusRead();" in main and
      'lastSnapshot.putString("tvFocus","UNKNOWN")' in main, "a cover-focus hint survives a busy cache and failed reads lose their proof")
check('case RETURN -> Request.RETURN_FOCUS' in main and 'case RETURN_FOCUS -> service.execute("RETURN_FOCUS"' in main
      and "(focusOnly && plan.op()!=TvHandoff.Operation.FOCUS)" in handoff, "explicit focus cannot turn into launch or move")
check("!lock.isKeyguardLocked()" in platform and "latest.plan().equals(expectedTask)" in handoff and
      "TvHandoff.verify(previous" in handoff, "all three user actions share protected post-action evidence")
check('case MANUAL_1080, CONFIRM_REPLUG -> service.execute(request.name(),targetGeneration)' in main
      and 'selectedSession==lastSnapshot.getLong("generation",-1)' in main
      and 'setPositiveButton("准备拔插"' in main, "manual switch and replug bind to the user's chosen session")
check('case "CONFIRM_REPLUG" -> query(CoreService.Command.CONFIRM_REPLUG,true,expectedGeneration)' in root_service
      and 'if(!manualPermitted())throw new CoreService.ModeBlocked();' in platform
      and 'return ExternalDisplayActions.preferPhysicalMode(displays,s,displayResources,this::manualPermitted,true)' in platform,
      "fixed session-bound Binder command; keyguard rechecked on manual standard writes")
check('hdmiMode.armSameTv(' in platform and platform.count('hdmiMode.armSameTv(')==1
      and platform.index('prepareManualReplug(')<platform.index('hdmiMode.armSameTv(')<platform.index('int replugSink(')
      and 'ExternalDisplayActions.requireSafe(target,s.frontend());' in platform, "vendor preparation is isolated from automatic/in-game writes")
hdmi=(app / "java/gamecenter/app/HdmiModeController.java").read_text()
check("compatibleArmedSink(s.hdmi())" in platform and "new ActiveLease(profile,bid,token)" in hdmi
      and 'worker(bid,token,profile,"arm")' in hdmi and "profile.edidSha256()" in hdmi
      and "lease.profile().acceptsReplugMode(actual)" in hdmi and "compatible(lease.profile())" in hdmi,
      "exact armed profile, boot and token remain bound through same-sink replug")
check("手柄焦点" not in main+dashboard and "系统输入焦点" in main,"window focus is not represented as a physical gamepad binding")
check('data.getString("foregroundObserver"' in dashboard and 'case "UNAVAILABLE"' in dashboard and 'case "RECONNECTING"' in dashboard,"surface stale or reconnecting foreground observer without writing")
check(gate.index("!explicit&&access==MonitorAccess.OFF")<gate.index("prefs.contains(PENDING_BIND)"),"explicit monitoring opt-out takes precedence over incomplete bind")
restore=main.split("private void restoreExisting",1)[1].split("private void handshake()",1)[0]
check("handshake()" in restore and all(x not in restore for x in ["RootService.bind","persist(","query(Request.START"]),"passive reattachment only uses existing binder")
handshake=main.split("private void handshake()",1)[1].split("public void onCreate",1)[0]
check(all("return;" in handshake[handshake.index(x):handshake.index(y)] for x,y in [
    ('if("CLEANUP_REQUIRED".equals(life)','if("RUNNING".equals(life)'),('if("RUNNING".equals(life)','if(observing')])
    and handshake.index("if(observing")<handshake.index("persist(true)")<handshake.index("query(Request.START)"),"observed or already-running core cannot replay start")
check("super.onStart();started=true;monitor.resume()" in main and "started=false;updateUiObservation();monitor.pause();" in main
      and "void onPause()" not in main, "visible unfocused cover may continue existing authorized monitoring; stop retires it")
busy=monitor.split('b.getBoolean("busy",false)',1)[1].split("long at=",1)[0]
check("++busyCount>=4" in busy and "handler.postDelayed(next" in busy and "saveAccess" not in busy,"bounded BUSY retry returns without changing grant")
picker=(app/"java/gamecenter/app/GamePicker.java").read_text()
check("QUERY_ALL_PACKAGES" not in (app/"AndroidManifest.xml").read_text() and "CATEGORY_LAUNCHER" in picker and "!info.exported" in picker, "only user-visible launcher entries")
check("setLaunchDisplayId(display)" in picker and "isActivityStartAllowedOnDisplay" in picker and "ProcessBuilder" not in picker and 'service.execute("PREPARE_GAME",session)' in main, "normal UID dispatch after queued preflight")
check("requireSafe(target,s.frontend())" in platform and "platform.allowGameLaunch(fresh)" in core and 'if(command==CoreService.Command.PREPARE_GAME)b.putInt("launchDisplay",d.id())' in root_service,"game display proof requires current session")
# The reader uses only JDK APIs; run its production event loop without a phone.
journal=(app/"java/gamecenter/app/DisplayResourceJournal.java").read_text()
platform=(app/"java/gamecenter/app/DiagnosticPlatform.java").read_text()
check("DisplayCleanup.finish(entries.values(),Entry::unique" in journal and "CheckedRestore.finish" in journal and "entries.equals(load())" in journal,"scoped physical cleanup retains write and persistence checks")
check(platform.index("if(!hdmiMode.restore())return false")<platform.index("displayResources.restore()") and "if(retained<0)return false" in platform,"global cleanup and uncertain display remain blocking")
check('if(confirmed)' in main and main.index("if(confirmed)")<main.index("requestTermination(service.asBinder(),restartAfter)") and "重试恢复并重启核心" in main,"recovery restart still waits for STOP confirmation")
import subprocess, tempfile
with tempfile.TemporaryDirectory() as d:
    subprocess.run(["javac","--release","17","-encoding","UTF-8","-d",d,str(app/"java/gamecenter/app/ForegroundObserver.java"),
                    str(Path(__file__).resolve().parent/"observer/ForegroundObserverTests.java")],check=True)
    subprocess.run(["java","-cp",d,"gamecenter.app.ForegroundObserverTests"],check=True)
print("TOTAL PASS:", passed, flush=True)
# The real detached shell body is exercised against temporary mock data on Linux CI.
if sys.platform.startswith("linux"):
    subprocess.run([sys.executable, str(root/"tests/check-hdmi-manual-lease.py")], check=True)
