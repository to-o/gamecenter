# Core foundation — GC-01 / 2026-11-29

Status: JVM foundation implemented and tested; Android host, IPC and Magisk integration NOT TESTED / not implemented.

## Implementation

- CorePolicy: immutable observations and explicit decisions, boot/unlock gates, dynamic HDMI identity, UHD logical-size policy, frontend protection, conservative input ownership, separate focus state.
- CoreService: a single scheduled executor, serialized start/stop/logical restart/repair/status, coalesced observation callbacks, per-action three-attempt budget, readback rather than Binder return value, connection generation and stop cancellation.
- Platform interface: adapters must discover trusted physical HDMI and current foreground, validate the current session immediately before performing an action, read back system association, avoid stealing unrelated input or stopping games. No actual privileged implementation yet.
- Logical restart is not a process restart. Process uniqueness, supervisor, persistent user-stop/boot-enable flags, caller UID/signature authorization and independent recovery endpoint remain open.
- Current snapshot aggregates gamepad association state; per-device descriptor, ownership and restoration are required in the Android adapter.
- Observation failures, dependency recovery and missed display events currently rely on future observation callbacks or manual repair; bounded readiness polling/debounce and generation-aware async operation handling must be added with the real adapter. Executor shutdown/future cancellation and IPC backpressure need host integration review. No claims of Android physical-input or hardware verification.

## CI evidence

[Run 46270134995](https://github.com/to-o/gamecenter/actions/runs/46270134995), commit 24fe408e9b31eacbca59a1a4fca16d953cc6f1cf.

JDK 21, javac --release 17 -Xlint:all -Werror; actual log TOTAL PASS: 19. Tests use a fake Platform, including boot gate, first unlock, unknown vs absent HDMI, UHD, game protection, reconnect, conflict avoidance, explicit focus repair, readback, retry limits, stop and physical reconnect. No phone settings, APK installation, input bindings or Magisk configuration changed.

## Next implementation gate

Choose and prototype a Root Java host with an authenticated, independently recoverable control channel. Review Shizuku UserService and maintained libsu RootService approaches and their startup/IPC lifecycle; verify target Android/One UI behavior rather than assuming a normal app service is root. Establish real read-only Android Platform observations before enabling write operations. Keep official Extend, Jarn and the existing recovery scripts running until migration is explicitly authorized and proven.

After that: supervisor with bounded crash recovery, per-controller input association verification, management UI and fixed-key signed APK CI. No forced reboot until recovery access is confirmed.
