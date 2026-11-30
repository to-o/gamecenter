# 0.2.3 release / boot preflight — 2026-11-30

- Device SM-F7310 reachable, user unlocked, HDMI 6 / 1920x1080 with Jarn Deck on external display. Installed APK remains 0.2.2-candidate, versionCode 4; root daemon stopped. No game interrupted.
- `gh run list` on localhost could not connect to api.github.com; unauthenticated HTTPS probe timed out in DNS resolution. x-pc has no gh CLI. No device DNS, VPN, proxy, boot policy or routing changed.
- Added restricted push trigger for explicit candidate-request.json on develop/core-foundation, preserving manual dispatch, existing signing secrets and certificate validation. Request commit 9fccea2c2048418a3532c49770d668959f2a2fcf requests 0.2.3 with trial writes. Connector returned no combined status or PR workflow runs; build execution and result are NOT VERIFIED. No APK upgrade.
- Rechecked locally retained signed 0.2.2 artifacts: SHA256SUMS passes for APK and Magisk ZIP, archive contains module.prop and service.sh, shell syntax passes, boot policy self-test 7/7. This is not proof of module installation or boot behavior.
- Existing ADB transports both originate from localhost; independent post-reboot recovery is not confirmed. No boot module installed, no reboot, no unverified write.
- Remaining: obtain and verify 0.2.3 signed artifact, install, test UI handoff and focus repair, then verify boot module install and one-shot auto-start with independent recovery. Preserve original components and no watchdog.
