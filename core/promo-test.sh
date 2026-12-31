#!/bin/bash
# The in-app ad on the real screens, with an ad of our own: the test server answers for api.tim3.org
# (its certificate is added to the emulator), so the app itself is not changed for this.
# usage: promo-test.sh <apk> <server-xray>
set -u
APK=$(realpath "$1"); SERVER=$(realpath "$2"); PKG=my.tim3.ray; MAIN=$PKG/com.v2ray.ang.ui.main.MainActivity
U=11111111-2222-4333-8444-555555555555; PA=18801; TLS=18843
OUT=${SMOKE_OUT:-$PWD/ui-out}; mkdir -p "$OUT"; W=$(mktemp -d); cd "$W"
openssl req -x509 -newkey rsa:2048 -nodes -keyout ca.key -out ca.pem -days 30 -subj "/CN=TIM3 test CA" >/dev/null 2>&1
openssl req -newkey rsa:2048 -nodes -keyout s.key -out s.csr -subj "/CN=api.tim3.org" >/dev/null 2>&1
printf 'subjectAltName=DNS:api.tim3.org\n' > san; openssl x509 -req -in s.csr -CA ca.pem -CAkey ca.key -CAcreateserial -days 30 -extfile san -out s.pem >/dev/null 2>&1
cat > ad.py <<'PY'
import http.server, json, os, ssl, struct, sys, zlib
def png(w, h):
    rows = b"".join(b"\0" + b"".join(bytes((255 - y * 160 // h, 120 + x * 100 // w, 40)) for x in range(w)) for y in range(h))
    c = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d))
    return b"\x89PNG\r\n\x1a\n" + c(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + c(b"IDAT", zlib.compress(rows)) + c(b"IEND", b"")
PNG = png(540, 720)
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        open("ad.log", "a").write(self.path.split("?")[0] + "\n")
        body = PNG if self.path.startswith("/ad.png") else open("promo.json", "rb").read() if self.path.startswith("/promo.json") else b"{}"
        self.send_response(200); self.send_header("Content-Type", "image/png" if body is PNG else "application/json")
        self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body)
    def log_message(self, *a): pass
s = http.server.ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), H)
c = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER); c.load_cert_chain("s.pem", "s.key"); s.socket = c.wrap_socket(s.socket, server_side=True)
s.serve_forever()
PY
ad(){ echo "$1" > promo.json; }
ad '{"active":false}'; : > ad.log
python3 ad.py $TLS & P=$!
cat > s.json <<J
{"log":{"loglevel":"warning"},"inbounds":[{"listen":"0.0.0.0","port":$PA,"protocol":"vless","settings":{"clients":[{"id":"$U"}],"decryption":"none"},"streamSettings":{"network":"tcp","security":"none"}}],
 "outbounds":[{"tag":"net","protocol":"freedom"},{"tag":"ad","protocol":"freedom","settings":{"redirect":"127.0.0.1:$TLS"}}],
 "routing":{"rules":[{"domain":["full:api.tim3.org"],"outboundTag":"ad"}]}}
J
"$SERVER" run -c s.json > server.log 2>&1 & P="$P $!"; trap 'kill $P 2>/dev/null' EXIT
cat > ui.py <<'PY'
import re, sys, xml.etree.ElementTree as ET
try: root = ET.parse("ui.xml").getroot()
except Exception: sys.exit(1)
want = sys.argv[1].lower()
words = lambda n: [(n.get("text") or "").lower(), (n.get("content-desc") or "").lower()]
for fits in (lambda n: want in words(n), lambda n: any(want in w for w in words(n))):  # exact first
    for n in root.iter("node"):
        if fits(n):
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds"))); print((x1 + x2) // 2, (y1 + y2) // 2); sys.exit(0)
sys.exit(1)
PY
fail=0; check(){ local l=$1; shift; if "$@"; then echo "OK   $l"; else echo "FAIL $l"; fail=1; echo "  screen: $(screen | cut -c1-500)"; fi; }
not(){ ! "$@"; }
dump(){ adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml > ui.xml 2>/dev/null; }
screen(){ dump; grep -oE '(text|content-desc)="[^"]+"' ui.xml | sed -E 's/^[a-z-]+=//' | tr '\n' ' '; }
says(){ local i; for i in 1 2 3 4 5; do screen | grep -qF "$1" && return 0; sleep 1; done; return 1; }
tap(){ local i xy; for i in 1 2 3 4; do dump; xy=$(python3 ui.py "$1") && { adb shell input tap $xy; sleep 1; return 0; }; sleep 1; done; echo "  not on screen: $1: $(screen | cut -c1-300)"; return 1; }
shot(){ adb exec-out screencap -p > "$OUT/$1.png" 2>/dev/null; }
enc(){ python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=''))" "$1"; }
animations(){ local k; for k in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $k "$1"; done; }
frames(){ adb shell dumpsys gfxinfo $PKG 2>/dev/null | tr -d '\r' | awk -v p="[$PKG]" 'index($0,"** Graphics info for pid"){on=index($0,p)>0} on&&/Total frames rendered/{print $NF; exit}'; }
still(){ # seconds, most frames: what the app draws in that time
  adb shell dumpsys gfxinfo $PKG reset >/dev/null 2>&1; sleep "$1"; DRAWN=$(frames); echo "  frames in $1 s: ${DRAWN:-?}"; [ "${DRAWN:-99}" -le "$2" ]; }
tun(){ local i; for i in $(seq 1 30); do adb shell ip -o link | grep -qE "^[0-9]+: tun[0-9]+" && return 0; sleep 1; done; return 1; }
open_app(){ adb shell am start -W -n $MAIN >/dev/null 2>&1; sleep 3; }

adb shell settings put global hide_error_dialogs 1; sleep 15
echo "Android $(adb shell getprop ro.build.version.release | tr -d '\r')"
adb root >/dev/null 2>&1; sleep 4; adb wait-for-device
H=$(openssl x509 -inform PEM -subject_hash_old -in ca.pem | head -1); D=/data/misc/user/0/cacerts-added
adb push ca.pem /data/local/tmp/ca.pem >/dev/null
adb shell "mkdir -p $D && cp /data/local/tmp/ca.pem $D/$H.0 && chown -R system:system $D && chmod 755 $D && chmod 644 $D/$H.0 && restorecon -R $D"
adb install "$APK" | tail -1
adb shell appops set $PKG ACTIVATE_VPN allow; adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null
adb shell input keyevent WAKEUP; adb shell wm dismiss-keyguard; adb shell svc power stayon true; animations 1
adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$(enc "vless://$U@10.0.2.2:$PA?type=tcp&security=none&encryption=none#Config%20Iklan")' $PKG" >/dev/null 2>&1; sleep 5
open_app; tap "Config"; tap "Config Iklan"; tap "Home"
at(){ dump; python3 ui.py "$1"; }
POWER=$(at "Start service"); CONFIG=$(at "Config")
gone(){ dump; ! grep -q "Iklan Ujian" ui.xml; }
ad_up(){ local i; for i in $(seq 1 25); do dump; grep -q "Iklan Ujian" ui.xml && return 0; sleep 1; done; return 1; }

ad '{"active":true,"id":"ujian1","title":"Iklan Ujian","text":"Baris **pertama** iklan.\n\nPerenggan kedua.","image":"https://api.tim3.org/ad.png","button_text":"Buka","button_url":"https://t.me/example","skip_after":45,"frequency":"every"}'
sleep 6; check "not connected: no ad" gone
adb shell input tap $POWER; check "connected: the ad comes up" ad_up; shot ad-1-countdown
echo "  asked for: $(sort ad.log | uniq -c | tr '\n' ' ')"
check "it counts down before it can be closed" sh -c "grep -qE 'Close \([0-9]+\)' ui.xml"
check "nothing of the app is in reach behind it" not grep -qE "Stop service|text=\"Connected\"|Block ads" ui.xml
adb shell input keyevent BACK; sleep 1; check "Back does not close it before the time" not gone
adb shell input tap $CONFIG; sleep 1; check "a tap on the tabs behind it does nothing" not gone
tap "Close"; sleep 1; check "nor does its button, still counting" not gone
sleep 44; dump; check "after the countdown the button is free" sh -c "grep -q 'text=\"Close\"' ui.xml"; shot ad-2-closable
tap "Close"; sleep 1; check "Close closes it" gone
check "and the app is there, on Home, connected" says '"Connected"'; shot ad-3-after
tap "Config"; check "and can be used" says "Options for Config Iklan"
tap "Hotspot"; tap "Home"

ad '{"active":true,"id":"ujian2","title":"Iklan Ujian","text":"Tanpa gambar dan pautan.","skip_after":0,"frequency":"every"}'
# The other tab at once: this ad may be closed from the start, and it can come up within a second. A tap that
# arrives after it lands beside it, which closes it, and the test then looked for an ad that had been there.
: > ad.log; adb shell input tap $POWER; sleep 4; adb shell "input tap $POWER; input tap $CONFIG"
check "connecting again, on another tab: the next ad comes over it" ad_up; shot ad-4-over-config; echo "  asked for: $(sort ad.log | uniq -c | tr '\n' ' ')"
check "nothing of that tab is in reach" not grep -q "Options for Config Iklan" ui.xml
tap "Close"; sleep 1; check "closed at once when it has no countdown" gone; check "the tab under it is as it was" says "Options for Config Iklan"
tap "Home"
ad '{"active":true,"id":"ujian3","title":"Iklan Ujian","text":"Sekali sahaja.","frequency":"once"}'
adb shell input tap $POWER; sleep 4; adb shell input tap $POWER; check "an ad for once comes" ad_up; tap "Close"; sleep 1
adb shell input tap $POWER; sleep 4; adb shell input tap $POWER; sleep 22; check "and does not come again" gone
ad '{"active":false}'; adb shell input tap $POWER; sleep 4; adb shell input tap $POWER; sleep 18; check "no active ad: nothing comes" gone
check "with the ad gone nothing keeps moving" still 10 0
C=$(adb logcat -d -b crash | grep -c "$PKG"); check "no crash ($C)" [ "$C" = 0 ]; [ "$C" = 0 ] || adb logcat -d -b crash | head -60
[ $fail = 0 ] && echo "AD TEST: PASSED" || echo "AD TEST: FAILED"; exit $fail
