# GC-03 / GC-05 — Android system observation, 2026-11-29

## Actual device read-only baseline

ADB transport verified model SM-F7310. HDMI display ID 11, trusted external physical display, AOC Q24G4, current physical 2560x1440; JarnDeckActivity is top-resumed on HDMI, Samsung launcher on inner display. Nintendo Switch Pro Controller (device 17) is external and exposes KEYBOARD/GAMEPAD/JOYSTICK; AssociatedDisplayPort, AssociatedDisplayUniqueIdByPort and AssociatedDisplayUniqueIdByDescriptor all <none>. FocusedDisplayId=0. This confirms an unbound input and separate focus problem, not a physical button test. No settings, routes, processes or APKs changed.

## Implementation

- SystemObservation parses target-device One UI dump format with trusted physical HDMI checks, dynamic ID, external type, unique ID and physical port; uncertain or multiple targets fail closed. Separates Input Reader associations and dispatcher focus, identifies Jarn Stage/Deck and protects unknown applications.
- SystemProbe issues fixed bounded read-only dumpsys calls with timeout and output cap; no shell interpolation or arbitrary command endpoint.
- DiagnosticPlatform combines public DisplayManager/InputManager observations with readback, validates device identity before/after and target across observation, uses callback debounce, aggregates per-gamepad route state and exposes HDMI, foreground, association and focus in diagnostic UI.
- CoreService reports proposed operations when platform writes are disabled. No binding, launcher, display, or focus mutation enabled. Root host diagnostics still require actual device validation; current parser may need further adaptation for OEM versions, root context or dumpsys permissions. Focus is a separate sampled observation, not a guarantee of physical control.
- Extend is GPLv3. Reviewed InputRouting and GamepadAutoRouter to identify the system descriptor-association API; this round independently implements observation and policy rather than copying GPL implementation. No licensing decision for future direct source reuse made.
- No supervisor/heartbeat reintroduced. Boot-only APK build 46272707760 completed successfully.

## CI
[Core JVM run 46273920260](https://github.com/to-o/gamecenter/actions/runs/46273920260), commit c0211c16c46667a8ff13fbe33215dc93494f31c3: 35/35 PASS (19 prior +16 new). New assertions cover physical/ambiguous/untrusted HDMI, missing fields, descriptor readback, conflicts, focus, Jarn and protected foreground, no writes in diagnostics. Fixtures are sanitized and synthetic, not a full replay of raw device dumps. [Android build 46273920326](https://github.com/to-o/gamecenter/actions/runs/46273920326) in progress when first checked. Device observation via ADB only; installed root host NOT TESTED.

## Next gate
Implement actual privileged descriptor association backend, verify current descriptor+target, handle ownership and cleanup across disconnect/stop/restart, verify readback, then explicit opt-in trial on real device with independent recovery. Avoid blind removal of other bindings. Investigate focus repair separately; no automatic focus theft while scrcpy operates. Do not install or enable a write-capable service until signing and recovery prerequisites are met. No supervisor module.
