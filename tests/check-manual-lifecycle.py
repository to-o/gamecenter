from pathlib import Path
import re
import xml.etree.ElementTree as ET

root = Path(__file__).resolve().parents[1]
app = root / "app/src/main"
manifest = ET.parse(app / "AndroidManifest.xml").getroot()
ns = "{http://schemas.android.com/apk/res/android}"
def check(ok, label):
    if not ok:
        raise AssertionError(label)
    print("PASS", label)

check(not (root / "magisk/service.sh").exists() and not (root / "magisk/module.prop").exists(), "no boot module source")
check(not (app / "java/gamecenter/app/BootstrapService.java").exists(), "no bootstrap bridge")
check(not any("BOOT" in a.get(ns + "name", "") for a in manifest.iter("action")), "no boot receiver")
check(not any("Bootstrap" in s.get(ns + "name", "") for s in manifest.iter("service")), "no bootstrap declaration")
main = (app / "java/gamecenter/app/MainActivity.java").read_text()
check(main.count("RootService.bind(") == 1 and "private void connect()" in main, "one explicit root binding path")
check(len(re.findall(r"\bconnect\(\)", main)) == 3 and 'v -> connect()' in main and 'restartingPid=oldPid;\n            connect();' in main, "connect callers are start and explicit restart")
check("toggleAuto" not in main and "autostart" not in main, "no auto-start UI")
widget = (app / "java/gamecenter/app/CoverWidgetProvider.java").read_text()
check("MainActivity.class" in widget and "RootService" not in widget and "startDiagnostics" not in widget, "widget opens UI only")
check("GameCenter-Magisk" not in (root / ".github/workflows/release-candidate.yml").read_text(), "APK-only release")
print("TOTAL PASS: 9")
