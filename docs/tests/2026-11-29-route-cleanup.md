# GC-05 / GC-07 — Route cleanup and management controls (2026-11-29)

Previous Android input backend build 46274629819 succeeded. No device operations, installation, signing, route changes or reboot in this iteration.

## Implementation
- InputRouter records a pending intent before each system write and marks it verified only after global map + Input Reader readback. Journal failure blocks the write. Confirmed in-process ownership still required for removal; previous process records are never automatically adopted.
- AndroidRouteJournal uses AtomicFile, a versioned boot-scoped JSON document in device-protected app files, max 16 entries/64 KiB. Old-boot records are not adopted; current global map must still be read before any mutation. Corrupt/unreadable journal fails closed. Actual persistence and permissions on One UI remain untested.
- releaseStaleOne retains connected mappings on the same physical target and cleans a confirmed owned mapping when controller or display disconnects, with readback and external-change protection.
- CoreService serializes cleanup and normal reconcile; follows a successful stale cleanup with readback. Stop cancels dispatch/retries before cleanup; incomplete cleanup reports DEGRADED rather than claiming clean STOPPED. Current candidate stop handles one mapping per request; additional mappings require repeated stop, and unresolved prior-process entries require a future explicit recovery action.
- DiagnosticPlatform connects journal and cleanup hooks; INPUT_WRITE_ENABLED=false remains mandatory until real signed host and recovery authorization. No system mutation is enabled.
- AIDL/management UI add repair diagnostics and logical core restart, route counts, pending action. Graceful stop first waits for core cleanup confirmation before libsu.stop; offline stop persists intent but cannot confirm termination. True process-level restart and explicit stale-journal recovery UI still pending; logical restart is not process restart. Focus restore remains pending.
- No supervisor, heartbeat, polling for process recovery, or automatic process restart. One-shot Magisk startup unchanged.

## CI
[Core run 46276356784](https://github.com/to-o/gamecenter/actions/runs/46276356784), commit c72cd0c7440a67d806a3fcdd99a1f0279ff7c169: 61/61 PASS (49 prior +12 new). Tests use simulated backends and journal: attached mappings retained, detached pad/HDMI cleanup, verified intent persistence, previous process non-adoption, pending intent, journal failure prevents writes, cleanup-before-idle, incomplete stop/no resume. Boot-only CI previously 7/7; combined current suite 68 checks. [Android build 46276356787](https://github.com/to-o/gamecenter/actions/runs/46276356787) pending at initial check.

## Remaining gates
Validate real root/IPC and AtomicFile on device, fix multi-pad stop and manual prior-process recovery, verify libsu stop/actual process restart and reconnect behavior, implement display/focus/Jarn operations, then signed build and opt-in trial. Android mapping has no owner token/CAS; exclusive writer migration is required. Existing app and service remain intact. Do not enable writes or install modules without explicit consent and independent recovery.
