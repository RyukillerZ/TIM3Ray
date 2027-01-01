#!/bin/bash
# The new version installed over the one users have: nothing they set up may be lost, and it must still connect.
# usage: update-test.sh <old apk> <new apk> <server-xray>
set -u
OLD=$(realpath "$1"); NEW=$(realpath "$2"); SERVER=$(realpath "$3"); PKG=my.tim3.ray
U=11111111-2222-4333-8444-555555555555; PA=18801; WEB=18809
OUT=${SMOKE_OUT:-$PWD/update-out}; mkdir -p "$OUT"; W=$(mktemp -d); cd "$W"; : > web.log
cat > web.py <<'PY'
import http.server
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        open("web.log", "a").write(self.path + "\n"); b = b"OK\n"
        self.send_response(200); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def log_message(self, *a): pass
http.server.ThreadingHTTPServer(("127.0.0.1", 18809), H).serve_forever()
PY
python3 web.py & P=$!
cat > s.json <<J
{"log":{"loglevel":"info"},"inbounds":[{"listen":"0.0.0.0","port":$PA,"protocol":"vless","settings":{"clients":[{"id":"$U"}],"decryption":"none"},"streamSettings":{"network":"tcp","security":"none"}}],
 "outbounds":[{"protocol":"freedom","settings":{"redirect":"127.0.0.1:$WEB"}},{"tag":"net","protocol":"freedom"}],"routing":{"rules":[{"port":"53,443","outboundTag":"net"}]}}
J
"$SERVER" run -c s.json > server.log 2>&1 & P="$P $!"; trap 'kill $P 2>/dev/null' EXIT
fail=0; check(){ local l=$1; shift; if "$@"; then echo "OK   $l"; else echo "FAIL $l"; fail=1; fi; }
text(){ adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml | grep -oE '(text|content-desc)="[^"]+"' | sed -E 's/^[a-z-]+=//' | tr '\n' ' '; }
says(){ local i; for i in 1 2 3 4 5 6 7 8; do text | grep -qF "$1" && return 0; sleep 1; done; return 1; }
tun(){ local i; for i in $(seq 1 40); do adb shell ip -o link | grep -qE "^[0-9]+: tun[0-9]+" && { sleep 3; return 0; }; sleep 1; done; return 1; }
through(){ local i; for i in 1 2 3; do adb shell "printf 'GET /$1 HTTP/1.0\r\n\r\n' | nc -w 8 93.184.215.14 80" >/dev/null 2>&1; grep -qx "/$1" web.log && return 0; sleep 2; done; return 1; }
link(){ python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=''))" "vless://${2:-$U}@10.0.2.2:$PA?type=tcp&security=none&encryption=none#$1"; }
open_app(){ adb shell am start -W -n $PKG/com.v2ray.ang.ui.main.MainActivity >/dev/null 2>&1; sleep 5; }
version(){ adb shell dumpsys package $PKG | grep -m1 versionName | tr -d ' \r'; }
echo "Android $(adb shell getprop ro.build.version.release | tr -d '\r')"
adb shell settings put global hide_error_dialogs 1; sleep 15; adb shell am force-stop com.google.android.apps.nexuslauncher   # a slow emulator: "is not responding"
adb install "$OLD" | tail -1; adb shell appops set $PKG ACTIVATE_VPN allow; adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null; adb shell pm grant $PKG android.permission.ACCESS_LOCAL_NETWORK 2>/dev/null
echo "  old: $(version)"; open_app
adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$(link Config-Kedua 99999999-2222-4333-8444-555555555555)&connect=1' $PKG" >/dev/null 2>&1; sleep 12
adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$(link Config-Lama)&connect=1' $PKG" >/dev/null 2>&1
check "old version connects" tun; check "old version: traffic goes through" through old
# the list is on the Config tab since 1.0.9; before, on the only screen
names(){ local xy; xy=$(python3 - <<'PY'
import re, subprocess, xml.etree.ElementTree as ET
subprocess.run("adb shell uiautomator dump /sdcard/u.xml", shell=True, capture_output=True)
root = ET.fromstring(subprocess.run("adb shell cat /sdcard/u.xml", shell=True, capture_output=True).stdout)
if any(n.get("text") == "Home" for n in root.iter("node")):
    for n in root.iter("node"):
        if n.get("text") == "Config": a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds"))); print((a + c) // 2, (b + d) // 2); break
PY
); [ -n "$xy" ] && { adb shell input tap $xy; sleep 2; }
  text | grep -oE '"Config-[A-Za-z]+"' | sort | uniq -c | tr -s " \n" " "; }
open_app; BEFORE=$(names); echo "  before: $BEFORE"; check "old version lists the config" [ -n "$BEFORE" ]; adb exec-out screencap -p > "$OUT/update-1-old.png"
U1=$(adb shell dumpsys package $PKG | grep -m1 -oE "(userId|appId)=[0-9]+")
R=$(adb install -r "$NEW" 2>&1 | tail -1); echo "  $R"
check "the new version installs over it (same key, no uninstall)" [ "$R" = Success ]
echo "  new: $(version)"; check "it is the same app" [ "$U1" = "$(adb shell dumpsys package $PKG | grep -m1 -oE "(userId|appId)=[0-9]+")" ]
sleep 3; open_app; adb exec-out screencap -p > "$OUT/update-2-new.png"
AFTER=$(names); echo "  after:  $AFTER"; check "the list of configs is the same" [ "$BEFORE" = "$AFTER" ]
adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$(link Config-Lama)&connect=1' $PKG" >/dev/null 2>&1
check "new version connects" tun; check "new version: traffic goes through" through new
# ---- Battery saver: off after an update, and then whatever the user chose, until the user changes it
MAIN=$PKG/com.v2ray.ang.ui.main.MainActivity
saver(){ adb shell am start -W -n $MAIN >/dev/null 2>&1; sleep 4; adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml > u.xml; python3 - "$1" <<'PY'
import sys, xml.etree.ElementTree as ET
for n in ET.parse("u.xml").getroot().iter("node"):
    t = [c.get("text") for c in n.iter("node")]
    if n.get("checkable") == "true" and "Battery saver" in t and len(t) < 8: sys.exit(0 if n.get("checked") == sys.argv[1] else 1)
sys.exit(1)
PY
}
press(){ local xy; adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml > u.xml; xy=$(python3 - "$1" <<'PY'
import re, sys, xml.etree.ElementTree as ET
for n in ET.parse("u.xml").getroot().iter("node"):
    if n.get("text") == sys.argv[1]: a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds"))); print((a + c) // 2, (b + d) // 2); break
PY
); [ -n "$xy" ] && adb shell input tap $xy; sleep 2; }
again(){ R=$(adb install -r "$NEW" 2>&1 | tail -1); [ "$R" = Success ]; }
reboot_phone(){ adb reboot; sleep 20; adb wait-for-device; local i; for i in $(seq 1 90); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done; sleep 20; adb shell input keyevent WAKEUP; adb shell wm dismiss-keyguard; adb shell am force-stop com.google.android.apps.nexuslauncher; }
connect(){ adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$(link Config-Lama)&connect=1' $PKG" >/dev/null 2>&1; tun; }
shared(){ grep -c "common/mux: received request" server.log; }
check "after the update Battery saver is off" saver false; N=$(shared); through saver-0; check "and a web request has its own connection" [ "$(shared)" = "$N" ]   # not all traffic: VLESS always carried UDP the shared way (XUDP)
press "Battery saver"; press "Turn on"; check "turned on" saver true; sleep 4; tun; check "it works" through saver-a; check "over a shared connection" [ "$(shared)" -gt 0 ]
check "updated again" again; sleep 3; check "still on after an update" saver true
reboot_phone; check "still on after the phone restarted" saver true
echo "  VPN permission after the restart: $(adb shell appops get $PKG ACTIVATE_VPN | tr -d '\r' | xargs)"
adb shell appops set $PKG ACTIVATE_VPN allow   # Android writes such a change late; an abrupt restart can lose what this test gave
connect || { echo "  screen: $(text | cut -c1-500)"; false; }; check "connects after the restart" tun; N=$(shared); check "traffic goes through" through saver-b; check "and it is shared" [ "$(shared)" -gt "$N" ]
saver true; press "Battery saver"; check "turned off" saver false; sleep 4; tun; check "it works" through saver-c; N=$(shared); through saver-d; check "and nothing is shared" [ "$(shared)" = "$N" ]
check "updated once more" again; sleep 3; check "still off after an update" saver false
reboot_phone; check "still off after the phone restarted" saver false
check "USB debugging was not touched" [ "$(adb shell settings get global adb_enabled | tr -d '\r')" = 1 ]
C=$(adb logcat -d -b crash | grep -c "$PKG"); check "no crash ($C)" [ "$C" = 0 ]
[ $fail = 0 ] && echo "UPDATE TEST: PASSED" || echo "UPDATE TEST: FAILED"; exit $fail
