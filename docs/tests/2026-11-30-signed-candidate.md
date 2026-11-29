# First signed candidate — 2026-11-30

## Provisioning and build
The user confirmed signing configuration. GitHub CLI metadata lists GAMECENTER_KEYSTORE_B64, GAMECENTER_KEY_ALIAS, GAMECENTER_KEY_PASSWORD, GAMECENTER_KS_PASSWORD, and variable GAMECENTER_CERT_SHA256. No secret values were requested or read. Previous core checks run 46280975674 passed 79/79; previous dual-variant unsigned Android build run 46280975665 succeeded, including boot policy checks.

Dispatched [signed candidate run 46282295117](https://github.com/to-o/gamecenter/actions/runs/46282295117) on develop/core-foundation commit c29f694dd0e41edbb020f988f821d687ca7e7da0 with trial_writes=true. This includes local explicit opt-in; default remains read-only. The actual signature and certificate comparison must pass before artifact is accepted.

## Device preflight (read-only)
SM-F7310, existing ADB transport reachable, sys.boot_completed=1, user 0 RUNNING_UNLOCKED. GameCenter not installed, official Extend and Jarn installed, both previous Python watcher processes still present. HDMI display 11 Jarn Deck foreground, internal Samsung launcher foreground, focused display 0. This is a preflight, not a real controller test. No phone state changed.

## Acceptance sequence
- Verify signed artifact, certificate, package identity, SHA256. Obtain explicit installation approval under AGENTS.md. Keep old setup intact.
- Install signed APK only; open it on a known accessible display. Confirm Root authorization via existing Magisk access, UID 0, authenticated IPC, stable daemon PID after UI closes, actual diagnostics, manual stop/restart, no changes to routing in read-only mode.
- Establish independently usable rescue channel, verify user can stop service and restore old configuration; obtain separate trial-write consent, avoid concurrent routing writers.
- Exercise HDMI/USB/Bluetooth reconnect, association readback, physical button input, task focus, Jarn Stage/Deck, protected game, Home behavior and stop cleanup. Record actual screen evidence and result.
- Only after the above and explicit authorization, test one-shot Magisk startup and cold boot/unlock; retain old setup until verified. No process supervisor, no forced reboot.

Status: NOT TESTED on device; no APK installed, no system writes, no module installed, no reboot.

## Final CI result
Run 46282295117 SUCCESS: regression tests, APK compile, existing project key signing, expected certificate SHA256 comparison, package verification, boot ZIP packaging, artifact upload all completed successfully. No device installation or system change.
