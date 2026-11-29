# Android Root host prototype — GC-01

## ADR-002: Root host

Use libsu 6.0.0 (Apache-2.0) RootService daemon mode as the first host candidate rather than implementing a custom root process transport. Upstream documents daemon lifetime independent of the UI client, but daemon mode is not boot persistence or crash supervision. See https://github.com/topjohnwu/libsu and https://topjohnwu.github.io/libsu/com/topjohnwu/superuser/ipc/RootService.html . A reported startup pending-state issue (https://github.com/topjohnwu/libsu/issues/210) makes failure handling and independent recovery mandatory. Evaluate Shizuku UserService if the libsu host does not pass on-device checks.

## Implementation

- Android app/Java core Gradle modules; AGP 8.13.2, Gradle 8.13, JDK 21, compile/target SDK 36, minSdk 30, Java 17. Chosen to match target Android 16 and avoid unnecessary preview SDK 37 dependency.
- Proposed stable release applicationId io.github.to_o.gamecenter; debug suffix .debug. Unsigned build only at this stage; no key created or uploaded.
- GameCenterRootService: libsu daemon mode, require UID 0, reject callers whose UID differs from the application's package UID; fixed typed AIDL calls, no arbitrary command endpoint.
- DiagnosticPlatform: enumerate public DisplayManager and InputManager, user unlock status, root UID and PID. Public enumeration is not physical HDMI identification, routing readback, or system readiness. Snapshot deliberately fails closed and perform() rejects every write.
- MainActivity: native, scrollable, focusable controls, explicit Root authorization request, asynchronous diagnostic calls, connect/refresh/stop request. No automatic Root request on launch.
- Stop request is not verified process termination. Restart, retry/reconnect, independent supervisor, logging and persistent startup configuration are pending. IPC caller UID and root context behavior must be verified on device; current prototype is not a production permission model.

## Build

Actions workflow android-host.yml uses pinned Gradle and SDK; first run https://github.com/to-o/gamecenter/actions/runs/46270558445 . It publishes only an explicitly unsigned compile-only artifact on success. Build outcome pending at time of this record.

## Next gate

Confirm actual Android build. After stable signing and authorized install, verify root UID, authorized IPC, rejected foreign callers, real display/controller observations, exit/reopen UI daemon PID stability, stop/termination and explicit rebind. Only then integrate verified Android privileged display/input APIs. Keep current phone services and original Extend intact. No device modifications in this round.
