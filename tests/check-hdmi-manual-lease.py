"""Run the production lease worker against a temp fake sysfs + fake property store, never Android properties.
Linux: python3 tests/check-hdmi-manual-lease.py .  Android: --emit-android prints a standalone sh smoke test.
The Android test runs the stock mksh/setsid/flock/timeout/clock but never calls setprop/resetprop/getprop/pidof.
"""
import codecs
import pathlib
import subprocess
import sys
import textwrap

src = pathlib.Path(__file__).resolve().parents[1] / "app/src/main/java/gamecenter/app/HdmiModeController.java"
worker = codecs.decode(textwrap.dedent(src.read_text().split('String WORKER="""',1)[1].split('""";',1)[0]),
                       "unicode_escape")
android = "--emit-android" in sys.argv
base = "/system/bin" if android else "/usr/bin:/bin"
shell = "/system/bin/sh" if android else "/bin/sh"
tmp = "/data/local/tmp" if android else "/tmp"
worker = worker.replace("PATH=/system/bin;", 'PATH="$1/bin":'+base+';')
worker = worker.replace("/product/bin/resetprop", '"$dir/bin/resetprop"').replace("/system/bin/setprop", '"$dir/bin/setprop"')
worker = worker.replace("drm=/sys/class/drm", 'drm="$dir/drm"').replace("/proc/sys/kernel/random/boot_id", '"$dir/bootid"')
worker = worker.replace("sec+60", "sec+4").replace("sec+16", "sec+4")
if not android:
    worker = worker.replace("toybox flock", "flock")
assert "sec+4" in worker and "/product/bin" not in worker and "link=" in worker
script = r'''#!__SH__
set -eu
umask 077
base=$(mktemp -d "__TMP__/gc-manual-mock.XXXXXXXX")
case "$base" in __TMP__/gc-manual-mock.*) ;; *) exit 2;; esac
trap 'rm -rf "$base"' EXIT
key=vendor.display.hdmi_cfg_idx
target=1920:1080:60:5
bootid=11111111-1111-1111-1111-111111111111
mkdir "$base/bin" "$base/drm" "$base/drm/card0-DP-1"
ln -s "$base/drm/card0-DP-1" "$base/link"
printf '%s\n' connected > "$base/link/status"
printf '%s\n' mocked-hisense > "$base/link/edid"
digest=$(sha256sum "$base/link/edid"); digest=${digest%% *}
printf '%s\n' "$bootid" > "$base/bootid"
cat > "$base/bin/getprop" <<'END'
#!__SH__
printf '%s\n' '[ro.build.version.sdk]: [36]'
if [ -f prop ]; then printf '[vendor.display.hdmi_cfg_idx]: [%s]\n' "$(cat prop)"; fi
END
cat > "$base/bin/setprop" <<'END'
#!__SH__
[ "$1" = vendor.display.hdmi_cfg_idx ] || exit 1
printf '%s' "$2" > prop
printf 'set:%s\n' "$2" >> trace
END
cat > "$base/bin/resetprop" <<'END'
#!__SH__
[ "$1" = --delete ] && [ "$2" = vendor.display.hdmi_cfg_idx ] || exit 1
rm -f prop
printf '%s\n' delete >> trace
END
cat > "$base/bin/pidof" <<'END'
#!__SH__
[ "$1" = dev.nxnative.android.peanuts:game ] || exit 2
if [ -f game ]; then echo 123; exit 0; fi
exit 1
END
chmod 700 "$base/bin/"*
cat > "$base/worker" <<'END'
__WORKER__
END
cd "$base"
# Launcher exits immediately; no UI, remote transport, Java daemon or parent required.
launch() {
  token=$1
  __SH__ -c 'setsid "$@" </dev/null >/dev/null 2>&1 &' helper __SH__ "$base/worker" "$base" "$token" "$bootid" "$key" "$target" "$digest" arm
}
waitstatus() { n=0; while ! grep -qs " $token [AE] $1$" owner; do n=$((n+1)); [ "$n" -le 35 ] || { echo "no $1" >&2; return 1; }; sleep 0.1; done; }
finished() { n=0; while [ -e owner ]; do n=$((n+1)); [ "$n" -le 80 ] || { echo 'no cleanup' >&2; return 1; }; sleep 0.1; done; }
arm() { launch "$1"; waitstatus ready; : > "go-$token"; waitstatus armed; [ "$(cat prop)" = "$target" ]; }
a=22222222-2222-2222-2222-222222222222
b=33333333-3333-3333-3333-333333333333

arm "$a"; finished; [ ! -e prop ]; [ "$(wc -l < trace)" -eq 2 ]; echo 'PASS detached expiry, absent restored'
: > prop; arm "$b"; : > "stop-$b"; finished; [ -f prop ]; [ ! -s prop ]; rm prop; echo 'PASS early finish, empty restored distinctly'
arm "$a"; printf '%s\n' disconnected > link/status; printf '%s\n' wrong-edid > link/edid; printf '%s\n' connected > link/status
n=0; while [ -e owner ]; do n=$((n+1)); [ "$n" -le 22 ] || { echo "did not revoke before normal expiry"; exit 1; }; sleep 0.1; done; [ ! -e prop ]; printf '%s\n' mocked-hisense > link/edid; echo 'PASS live lease revoked on different EDID'
# The two approved profiles must still be different sinks to the production worker.
old_digest=$digest
printf '%s\n' mocked-hec47-dci > link/edid
new_digest=$(sha256sum link/edid); new_digest=${new_digest%% *}
digest=$new_digest; arm "$b"; printf '%s\n' disconnected > link/status; printf '%s\n' mocked-hisense > link/edid; printf '%s\n' connected > link/status
n=0; while [ -e owner ]; do n=$((n+1)); [ "$n" -le 22 ] || { echo "DCI lease accepted old sink"; exit 1; }; sleep 0.1; done
[ ! -e prop ]; echo 'PASS DCI lease cancelled on original UHD sink'
digest=$old_digest; arm "$a"; printf '%s\n' disconnected > link/status; printf '%s\n' mocked-hec47-dci > link/edid; printf '%s\n' connected > link/status
n=0; while [ -e owner ]; do n=$((n+1)); [ "$n" -le 22 ] || { echo "UHD lease accepted new sink"; exit 1; }; sleep 0.1; done
[ ! -e prop ]; printf '%s\n' mocked-hisense > link/edid; echo 'PASS UHD lease cancelled on new DCI sink'
mkdir drm/card1-HDMI-A-1; printf '%s\n' disconnected > drm/card1-HDMI-A-1/status
arm "$a"; printf '%s\n' connected > drm/card1-HDMI-A-1/status
n=0; while [ -e owner ]; do n=$((n+1)); [ "$n" -le 22 ] || { echo "other connector failed to revoke"; exit 1; }; sleep 0.1; done
[ ! -e prop ]; echo 'PASS second connected physical connector cancels lease'
rm -r drm/card1-HDMI-A-1
arm "$a"; rm prop; finished; [ "$(tail -n 1 trace)" = "set:$target" ]; echo 'PASS firmware consumption, no redundant write'
arm "$a"; printf '%s' external > prop; : > "stop-$a"; finished; [ "$(cat prop)" = external ]; echo 'PASS external replacement not overwritten'
: > trace; launch "$b"; sleep 0.4; [ ! -e owner ]; [ ! -s trace ]; [ "$(cat prop)" = external ]; rm prop; echo 'PASS external original rejected'
: > game; launch "$a"; waitstatus ready; : > "go-$a"; finished; [ ! -e prop ]; [ ! -s trace ]; rm game; echo 'PASS game appeared before GO'
launch "$a"; waitstatus ready; printf '%s\n' other > link/edid; : > "go-$a"; finished; [ ! -e prop ]; [ ! -s trace ]; printf '%s\n' mocked-hisense > link/edid; echo 'PASS changed EDID before GO'
arm "$b"; : > "stop-$a"; sleep 0.4; waitstatus armed; __SH__ "$base/worker" "$base" "$a" "$bootid" "$key" "$target" "$digest" recover && exit 3 || :; [ "$(cat prop)" = "$target" ]; : > "stop-$b"; finished; echo 'PASS stale token and concurrent recovery cannot cancel new lease'
# Orphaned journal after unexpected worker kill: test a different boot never undoes a current setting.
printf '%s %s A armed\n' "$bootid" "$a" > owner; printf '%s\n' "different-boot" > bootid; printf '%s' "$target" > prop
__SH__ "$base/worker" "$base" "$a" "$bootid" "$key" "$target" "$digest" recover
[ ! -e owner ]; [ "$(cat prop)" = "$target" ]; echo 'PASS stale boot never clears current selector'
printf '%s\n' "$bootid" > bootid; printf '%s %s A armed\n' "$bootid" "$a" > owner
__SH__ "$base/worker" "$base" "$a" "$bootid" "$key" "$target" "$digest" recover
[ ! -e owner ]; [ ! -e prop ]; echo 'PASS token-checked abandoned journal recovery'
'''.replace("__SH__",shell).replace("__TMP__",tmp).replace("__WORKER__",worker)
if "--debug" in sys.argv:
    script = script.replace('PATH="$1/bin":', 'set -x\nPATH="$1/bin":').replace('  token=$1', '  export HDMIMOCKLOG="$base/trace-debug"\n  token=$1').replace('>/dev/null 2>&1 &', '>/dev/null 2>"$HDMIMOCKLOG" &').replace('echo "no $1" >&2;', 'echo "no $1" >&2; tail -n 80 "$HDMIMOCKLOG" >&2;')
if android or "--emit-linux" in sys.argv:
    sys.stdout.buffer.write(script.encode())
else:
    subprocess.run([shell], input=script.encode(), check=True, timeout=50)