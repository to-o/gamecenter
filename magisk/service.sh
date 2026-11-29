#!/system/bin/sh
# Single lifecycle supervisor. No display, input or game operations here.
# Installed by Magisk only after explicit validation/authorization.
PKG=io.github.to_o.gamecenter
STATE=/data/adb/gamecenter
POLICY=/data/user_de/0/$PKG/files/startup-policy
COMPONENT=$PKG/gamecenter.app.BootstrapReceiver
INTERVAL=15
MAX_AGE=25
MAX_ATTEMPTS=3

is_number() {
    case "$1" in ''|*[!0-9]*) return 1;; *) return 0;; esac
}

# Pure decision functions also exercised in CI, no root required.
can_supervise() { [ "$1" = AUTO_RUN ] && [ "$2" = 1 ] && [ "$3" = RUNNING_UNLOCKED ]; }
fresh() {
    [ "$1" = "$2" ] || return 1
    is_number "$3" && is_number "$4" || return 1
    [ "$4" -ge "$3" ] && [ "$(( $4 - $3 ))" -le "$MAX_AGE" ]
}
can_retry() { is_number "$1" && [ "$1" -lt "$MAX_ATTEMPTS" ]; }

self_test() {
    n=0
    assert() { "$@" || { echo "FAIL $*"; exit 1; }; n=$((n+1)); echo "PASS $*"; }
    reject() { if "$@"; then echo "FAIL expected false: $*"; exit 1; fi; n=$((n+1)); echo "PASS reject $*"; }
    assert can_supervise AUTO_RUN 1 RUNNING_UNLOCKED
    reject can_supervise AUTO_STOP 1 RUNNING_UNLOCKED
    reject can_supervise MANUAL_RUN 1 RUNNING_UNLOCKED
    reject can_supervise CORRUPT 1 RUNNING_UNLOCKED
    reject can_supervise AUTO_RUN 0 RUNNING_UNLOCKED
    reject can_supervise AUTO_RUN 1 RUNNING_LOCKED
    assert fresh boot boot 100 120
    reject fresh old boot 100 120
    reject fresh boot boot 100 126
    reject fresh boot boot 120 100
    reject fresh boot boot x 120
    assert can_retry 0
    assert can_retry 2
    reject can_retry 3
    echo "TOTAL PASS: $n"
}
if [ "${1:-}" = "--self-test" ]; then self_test; exit 0; fi

# Do not make changes when launched outside Magisk or from an unexpected UID.
[ "$(id -u)" = 0 ] || exit 1
umask 077
[ ! -L "$STATE" ] || exit 1
[ -d "$STATE" ] || mkdir "$STATE" || exit 1
[ "$(stat -c '%u:%a' "$STATE" 2>/dev/null)" = "0:700" ] || exit 1
# Require supported bounded command execution and process-level locking.
command -v flock >/dev/null 2>&1 && command -v timeout >/dev/null 2>&1 || exit 1
exec 9>"$STATE/supervisor.lock"
flock -n 9 || exit 0

log() { /system/bin/log -t GameCenterSupervisor "$*" 2>/dev/null || :; }
healthy() {
    [ -r "$STATE/health" ] || return 1
    IFS=' ' read -r hb_boot hb_time hb_pid hb_start extra < "$STATE/health" || return 1
    [ -z "$extra" ] && is_number "$hb_pid" && is_number "$hb_start" || return 1
    [ "$hb_pid" -gt 1 ] || return 1
    boot=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null) || return 1
    now=$(cut -d. -f1 /proc/uptime 2>/dev/null) || return 1
    fresh "$hb_boot" "$boot" "$hb_time" "$now" || return 1
    [ "$(awk '/^Uid:/ {print $2; exit}' "/proc/$hb_pid/status" 2>/dev/null)" = 0 ] || return 1
    proc=$(cat "/proc/$hb_pid/stat" 2>/dev/null) || return 1
    rest="${proc##*) }"
    [ "$(printf '%s\n' "$rest" | awk '{print $20}')" = "$hb_start" ]
}

attempts=0
last_policy=
while :; do
    # Disable/removal markers stop supervision without touching games or unrelated processes.
    MODDIR="${0%/*}"
    [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
    policy=
    if [ -f "$POLICY" ] && [ ! -L "$POLICY" ]; then
        policy=$(timeout 2 head -c 32 "$POLICY" 2>/dev/null) || policy=
    fi
    if [ "$policy" != "$last_policy" ]; then
        attempts=0
        last_policy="$policy"
    fi
    if [ "$policy" = AUTO_RUN ] && [ "$(getprop sys.boot_completed)" = 1 ]; then
        unlocked=$(timeout 5 am get-started-user-state 0 2>/dev/null) || unlocked=
        if can_supervise "$policy" 1 "$unlocked"; then
            if healthy; then
                attempts=0
            elif can_retry "$attempts"; then
                attempts=$((attempts+1))
                log "root host unavailable; wake request $attempts/$MAX_ATTEMPTS"
                # No force-stop, no kill, no UI launch, no root permission bypass.
                timeout 12 am broadcast --user 0 -n "$COMPONENT" -a "$PKG.action.SUPERVISE" >/dev/null 2>&1 || log "wake request failed"
                [ "$attempts" -lt "$MAX_ATTEMPTS" ] || log "recovery budget exhausted; manual recovery required if still unhealthy"
            fi
        fi
    fi
    sleep "$INTERVAL"
done
