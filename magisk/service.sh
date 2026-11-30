#!/system/bin/sh
# One-shot boot entry. No daemon supervision, heartbeat, or automatic crash restart.
PKG=io.github.to_o.gamecenter
POLICY=/data/user_de/0/$PKG/files/startup-policy
COMPONENT=$PKG/gamecenter.app.BootstrapService
can_start() { [ "$1" = AUTO_RUN ] && [ "$2" = 1 ] && [ "$3" = RUNNING_UNLOCKED ]; }
self_test() {
    n=0
    assert() { "$@" || { echo "FAIL $*"; exit 1; }; n=$((n+1)); echo "PASS $*"; }
    reject() { if "$@"; then echo "FAIL expected false: $*"; exit 1; fi; n=$((n+1)); echo "PASS reject $*"; }
    assert can_start AUTO_RUN 1 RUNNING_UNLOCKED
    reject can_start AUTO_STOP 1 RUNNING_UNLOCKED
    reject can_start MANUAL_RUN 1 RUNNING_UNLOCKED
    reject can_start MANUAL_STOP 1 RUNNING_UNLOCKED
    reject can_start CORRUPT 1 RUNNING_UNLOCKED
    reject can_start AUTO_RUN 0 RUNNING_UNLOCKED
    reject can_start AUTO_RUN 1 RUNNING_LOCKED
    echo "TOTAL PASS: $n"
}
if [ "${1:-}" = "--self-test" ]; then self_test; exit 0; fi
[ "$(id -u)" = 0 ] || exit 1
command -v timeout >/dev/null 2>&1 || exit 1
MODDIR="${0%/*}"
# Wait only during boot, at most 10 minutes plus bounded system queries.
# If the phone remains locked longer, use the management UI.
i=0
while [ "$i" -lt 120 ]; do
    [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
    if [ "$(getprop sys.boot_completed)" = 1 ]; then
        unlocked=$(timeout 3 am get-started-user-state 0 2>/dev/null) || unlocked=
        if [ "$unlocked" = RUNNING_UNLOCKED ]; then
            policy=
            if [ -f "$POLICY" ] && [ ! -L "$POLICY" ]; then
                policy=$(timeout 2 head -c 32 "$POLICY" 2>/dev/null) || policy=
            fi
            if can_start "$policy" 1 "$unlocked"; then
                # Exactly one request, never retry after failure.
                result=$(timeout 12 am start-foreground-service --user 0 -n "$COMPONENT" -a "$PKG.action.BOOT_START" 2>&1)
                rc=$?
                printf '%s\n' "$result"
                case "$result" in *Error:*|*Exception*|*"Permission Denial"*) exit 1;; esac
                # The service records the actual START outcome; this is request delivery only.
                exit "$rc"
            fi
            exit 0
        fi
    fi
    i=$((i+1))
    sleep 5
done
/system/bin/log -t GameCenterBoot "boot readiness timed out; manual start required" 2>/dev/null || :
exit 0
