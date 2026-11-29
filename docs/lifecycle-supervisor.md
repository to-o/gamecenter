# GC-02 — lifecycle supervisor prototype

2026-11-29. Implementation only; not installed on target phone.

## One service / one lifecycle supervisor

- StartupPolicy persists the user's intent in device-protected app-private files, using AtomicFile. Four states AUTO_RUN, AUTO_STOP, MANUAL_RUN, MANUAL_STOP; default and corrupt input fail closed. Manual stop persists across reboots until explicitly started; disabling auto leaves an already running service alone.
- MainActivity persists intent before explicit start/stop and exposes an auto-start toggle. The stop button can persist the stopped state even if the remote endpoint is unavailable. A stop request is not proof of process death.
- Magisk service.sh is the sole lifecycle supervisor, not a second business controller. It requires a root-owned 0700 state directory and flock; checks boot_completed and user 0 RUNNING_UNLOCKED; sends only a fixed explicit wake request to the same libsu daemon via a non-exported BootstrapReceiver. Missing tools or uncertain readiness fail closed. No UI launch, kill, force-stop, arbitrary commands or bypass of Root authorization.
- BootstrapReceiver coalesces supervisor requests, rechecks persisted intent and uses an eight-second broadcast completion deadline; remote diagnostic call runs off main thread. A late or failed connection is not treated as success.
- RootHealth writes a root-owned atomic heartbeat when the core queue responds and is not STOPPED. Boot ID, elapsed time, UID and process start ticks distinguish stale health and PID reuse. Heartbeat age limit 25 s; supervisor interval 15 s; at most three wake requests per outage; successful heartbeat or changed policy resets budget. This proves host responsiveness, not HDMI readiness.
- Magisk module disable/remove markers stop supervision. App stops are persisted before requesting libsu.stop; auto-stop is not auto-started. No forced restart of a wedged existing daemon; manual recovery remains necessary if libsu bind stays pending.

## Evidence

GitHub Actions lifecycle run [46271428489](https://github.com/to-o/gamecenter/actions/runs/46271428489), commit 1d2d8cfe5b01b6b8e3d055c5b9984b45c173e4b2: shell syntax check and **14/14** pure policy assertions passed (locked boot, disabled/stopped policy, corrupt policy, stale/wrong-boot heartbeat, retry limits). No Android shell integration is implied. Prior JVM core tests 19/19 and first unsigned APK build passed. Latest Android build [46271434137](https://github.com/to-o/gamecenter/actions/runs/46271434137) was in progress when recording this entry.

## Remaining implementation/verification gates

1. Validate on Android 16 the actual libsu root context, UID, caller authorization, non-exported receiver delivery from Magisk, access to app device-protected policy and root health directory, Android shell commands and libsu launch after prior explicit Root authorization. No assumption of automatic grant or first-unlock bypass.
2. Verify race handling between UI connect/stop, supervisor wake, and daemon binding; stop/restart process identity, late callbacks and libsu pending startup failures. A hung core needs an independently authenticated, PID-identity-safe recovery operation; do not blindly kill.
3. Improve supervisor health diagnostics and user-visible status, log rotation and bounded command behavior; validate lock and process identity checks in target Magisk environment. Persisted policy and current process health are separate states.
4. Package/install Magisk module only after fixed APK signing, explicit authorization and a verified independent recovery channel. Current module files are a source prototype, not a tested installable ZIP. Keep original device services in place.
5. Next development: real read-only HDMI/InputManager privileged adapter, followed by descriptor association readback, protected Jarn startup and actual controller operation. No device state modified this round.

Reference: libsu RootService API (https://topjohnwu.github.io/libsu/com/topjohnwu/superuser/ipc/RootService.html), Magisk guides (https://topjohnwu.github.io/Magisk/guides.html), AOSP ActivityManagerShellCommand (https://android.googlesource.com/platform/frameworks/base/+/master/services/core/java/com/android/server/am/ActivityManagerShellCommand.java).
