# Virtual gamepad acceptance — 2026-11-30

Device SM-F7310 rebooted and unlocked; ADB reconnected. Physical HDMI L2278WP, display 6, 1920x1080, USB host active. GameCenter versionCode 4 / 0.2.2-candidate. Original Python watchers and Extend processes absent throughout trial. No boot module installed.

## Actual results
- PASS: Root UID 0, PID 14295; observed HDMI 6 and no controller (NONE), zero owned/unresolved routes at start.
- PASS: bounded Android uinput registration as `GameCenter Test Gamepad`, USB bus, external=true, GAMEPAD | JOYSTICK | KEYBOARD. First device ID 11. Native Reader descriptor association and Java global map both matched current HDMI unique ID. No physical controller needed.
- PASS: closing virtual device stream simulated unplug. Device disappeared and Java global descriptor map returned to zero; daemon stayed running. Second registration (device 12) was automatically bound again.
- PASS (safety behavior): stop while virtual device attached reproduced stale Reader after Java entry removed. Daemon PID 14295 remained alive, rather than incorrectly declaring complete stop. After virtual device disappeared, second stop exited daemon; Java map zero. Live Reader cleanup while device remains attached is still incomplete (One UI limitation, not a PASS for unbinding).
- PASS (manual baseline only): empty HDMI restored by exported Jarn Stage using ADB, followed by keyevent 99 once Stage was confirmed. Final top JarnDeckActivity and FocusedDisplayId 6. NOT TESTED: automatic Jarn cold start by GameCenter itself. Attempt to open management on internal display returned black screenshot in folded state; did not inject blind touches.

## Remaining
Virtual input event delivery (buttons, axes), concurrent controllers, physical Bluetooth/USB and hotplug, focus recovery, HDMI hotplug and UHD logical size, Home event compensation/game preservation, Magisk boot module installation and one-shot startup with independent recovery. No new system boot settings changed. Root daemon stopped at end; trial preference remains enabled; do not start alongside another automatic writer. No game started, no reboot during this trial, no test device left attached.
