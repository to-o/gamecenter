# 2026-11-30 — signed 0.2.1 and physical HDMI routing trial

User explicitly authorized modifications and restart tests. Model SM-F7310, Android unlocked, existing ADB transport reachable. x-pc ADB server has no connected device; independent post-reboot recovery not confirmed.

## PASS
- Signed run 46283593563 completed, checksum and original project certificate matched. Stopped previous read-only root PID 21101 through UI; verified exit, installed versionCode 3 (0.2.1-candidate) via adb install -r. Root authorization retained.
- One UI local: physical HDMI identity accepted with trusted EXTERNAL and port checks, actual UI reports 2560x1440, route NEEDS_BIND, no observation error, Nintendo Switch Pro Controller.
- Manual root process restart: PID 24464 -> 24718, UID 0 and Binder result observed after restart. Not just a logical restart. Earlier close/reopen reused PID 21101.
- Extend 0.0.27 automatic input binding was ON; switched OFF via official External Input Device Binding settings (original setting ON recorded). Extend accessibility and Jarn preserved. Old Python watchers remain running, no HDMI changes or Home event tested.
- Stopped read-only core, explicitly confirmed trial mode with ADB available, started root PID 26282. Native descriptor association API succeeded; independent dumpsys comparison equals current HDMI unique ID (redacted). UI showed VERIFIED, ownedRoutes 1, unresolvedRoutes 0 and Home event source running. Real controller button delivery not tested.
- Read-only UI evidence and trial screenshots retained only on device, not committed.

## PARTIAL / FAIL
- Stop request removed Java runtime association entry and root daemon exited, but Input Reader still reports a nonempty descriptor association after settling. Do not claim complete cleanup. Prior candidate discarded its ownership record upon Java-only removal. On-device state needs physical controller reconnect or another verified recovery step.
- Implemented 0.2.2 candidate dual-source verification: retain intent and report NOT_VERIFIED when a connected controller's Reader association is stale after Java removal; no repeated deletion of absent map; explicit recovery also checks Reader. Diagnostic route is UNKNOWN if Java and Reader disagree. Device remains on 0.2.1 until updated; tests/build pending at initial record.
- No global Home or game changes, no module installed, no phone reboot. Need independent recovery before cold boot test. Physical button, HDMI unplug/replug, focus repair and actual Magisk autostart still NOT TESTED.

## Final result
- Signed CI [46285282233](https://github.com/to-o/gamecenter/actions/runs/46285282233) succeeded, 87/87 JVM + 7/7 boot policy tests, original certificate verified. Artifact 15319758216. APK 0.2.2-candidate versionCode 4 installed via adb install -r after checksum verification; core not started after upgrade.
- Restored Extend automatic input binding to ON (verified in actual UI), Jarn Deck foreground restored; both original watchers running. GameCenter Root daemon stopped and boot module not installed. Trial preference remains enabled from authorized test, but persisted run intent is stopped; do not start GameCenter with another automatic writer enabled. Reader still nonempty and global map entry absent at last read. Physical controller disconnect/reconnect is required to investigate stale Reader state; no blind removal or reboot attempted. User authorized reboot, but independent post-reboot recovery on another computer was not verified.
