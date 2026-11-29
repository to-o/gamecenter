# GC-05 — Descriptor association backend (2026-11-29)

## Scope and evidence
Previous Android observation APK CI 46273920326 succeeded. A fresh read-only ADB inspection on SM-F7310 confirms One UI dumpsys input includes Input Reader State, Input Dispatcher State and Input Manager Service (Java) State, with Static Associations followed by mAdditionalDisplayInputProperties and no runtime descriptor entries at inspection. Identifiers are not stored in docs. No settings, APK, process or route changes.

AOSP InputManagerService confirms add/remove descriptor association methods require ASSOCIATE_INPUT_DEVICE_TO_DISPLAY and modify a global runtime map, without an atomic compare-and-set or ownership token:
https://android.googlesource.com/platform/frameworks/base/+/master/services/core/java/com/android/server/input/InputManagerService.java

## Implementation
- InputRouter: serialized transaction, at most one descriptor per invocation, checks fresh target and device list twice, refuses unknown/foreign/port mappings, verifies both global descriptor map and reader association before recording local ownership; does not adopt pre-existing mappings. releaseOne() removes only a confirmed process-local mapping whose current value still matches, verifies global removal, handles detached devices.
- SystemObservation.associations(): bounded Java service section parsing, reject malformed/truncated and duplicate descriptor entries; empty-map format matches the current read-only target inspection. Nonempty fixtures follow AOSP format and still require OEM verification.
- AndroidInputBackend: read-only snapshots combine public InputManager enumeration and fixed dumpsys calls; reflective InputManager add/remove methods on UID 0 host, no hidden API enforcement changes, no shell interpolation. Actual reflective lookup and authorization on One UI NOT TESTED.
- DiagnosticPlatform includes candidate backend; writesEnabled remains false and INPUT_WRITE_ENABLED=false. No write path enabled, no UI exposure. releaseOne not yet wired to stop/disconnect. Core routing still uses existing generic per-action budget; multi-controller scaling and cleanup integration pending.

## Tests
Initial JVM compile failed due to ambiguous enum constants in InputRouterTests; fixed in ebef77c07c64dfd04afa9454e066d293ae210c33.
[Core CI 46274629816](https://github.com/to-o/gamecenter/actions/runs/46274629816) passed 49/49 (35 previous + 14 new); boot-only policy tests separately 7/7. [APK CI 46274629819](https://github.com/to-o/gamecenter/actions/runs/46274629819) in progress at check. Tests use simulated backend, not actual Binder writes.

## Outstanding risks and gates
1. Android global map has no exclusive ownership primitive; two concurrent routing writers may race after a read. Disable other automatic input routing only during explicit authorized migration; do not claim conflict protection is absolute.
2. Confirmed ownership is process-local. Crash, failed readback after a successful write, or process restart may leave a mapping that is intentionally not adopted/removed. Implement recoverable ownership/cleanup policy (boot identity, explicit consent and verification), wire stop/unplug cleanup and manual UI controls before enabling writes.
3. Validate actual Android Host UID, signed APK, root authorization, AIDL, API availability, permissions and both readback formats. Ensure independently usable recovery access. No device modifications or reboot this round.
4. Focus restoration is separate; binding does not prove physical button delivery. Validate real controller and scrcpy coexistence; do not blindly inject input or change global Home.
5. No independent supervisor; retain one-shot boot entry and a single business core.
