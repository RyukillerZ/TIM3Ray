#!/bin/bash
# Looks at every part of the main screen on an emulator the way a user meets it, and checks what the
# design promises: it lights up only once connected, nothing keeps moving, every function is one tap away.
# usage: ui-tour.sh <apk> <server-xray>
set -u
APK=$(realpath "$1"); SERVER=$(realpath "$2"); PKG=my.tim3.ray; MAIN=$PKG/com.v2ray.ang.ui.main.MainActivity
U=11111111-2222-4333-8444-555555555555; PA=18801; WEB=18809; MUTE=18822
OUT=${SMOKE_OUT:-$PWD/ui-out}; mkdir -p "$OUT"; W=$(mktemp -d); cd "$W"
head -c 90000 /dev/urandom > pic.bin; head -c 60000 /dev/zero | tr '\0' x > filler.txt
python3 - <<'PY'
import struct, zlib
# 30 different pictures on one page, as a shop or a feed has, and a line that says how many came
raw = b"".join(b"\0" + open("pic.bin", "rb").read()[i * 300:i * 300 + 300] for i in range(100))
part = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d))
open("p.png", "wb").write(b"\x89PNG\r\n\x1a\n" + part(b"IHDR", struct.pack(">IIBBBBB", 100, 100, 8, 2, 0, 0, 0)) + part(b"IDAT", zlib.compress(raw, 0)) + part(b"IEND", b""))
open("page.html", "w").write("<body><h1 id=s>LOADING</h1><script>var n=0,t=Date.now();function d(){n++;s.textContent='CAME '+n+' OF 30';}</script>" + "".join(f"<img width=40 src='p.png?{i}' onload=d()>" for i in range(30)))
PY
python3 -m http.server $WEB --bind 127.0.0.1 >/dev/null 2>&1 & P=$!
# accepts and never answers: an SSH login that stays on "Connecting"
python3 -c "
import socket,time
s=socket.socket(); s.setsockopt(1,2,1); s.bind(('0.0.0.0',$MUTE)); s.listen(9); k=[]
while True: k.append(s.accept())" & P="$P $!"
cat > s.json <<J
{"log":{"loglevel":"info"},"inbounds":[{"listen":"0.0.0.0","port":$PA,"protocol":"vless","settings":{"clients":[{"id":"$U"}],"decryption":"none"},"streamSettings":{"network":"tcp","security":"none"}}],
 "outbounds":[{"tag":"net","protocol":"freedom"},{"tag":"web","protocol":"freedom","settings":{"redirect":"127.0.0.1:$WEB"}}],
 "routing":{"rules":[{"ip":["93.184.215.14"],"outboundTag":"web"}]}}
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
switch_is(){ dump; python3 - "$1" "$2" <<'PY'
import sys, xml.etree.ElementTree as ET
for n in ET.parse("ui.xml").getroot().iter("node"):
    t = [c.get("text") for c in n.iter("node")]
    if n.get("checkable") == "true" and sys.argv[1] in t and len(t) < 8: sys.exit(0 if n.get("checked") == sys.argv[2] else 1)
sys.exit(1)
PY
}
bounds(){ dump; python3 - "$1" <<'PY'
import re, sys, xml.etree.ElementTree as ET
b = [int(re.findall(r"\d+", n.get("bounds"))[3]) for n in ET.parse("ui.xml").getroot().iter("node") if n.get("text") == sys.argv[1]]
print(b[0] if b else 0)
PY
}

echo "Android $(adb shell getprop ro.build.version.release | tr -d '\r'), $(adb shell wm size | tr -d '\r'), $(adb shell wm density | tr -d '\r')"
adb shell settings put global hide_error_dialogs 1; sleep 15   # a slow emulator: its launcher "is not responding" at first
adb install "$APK" | tail -1
adb shell am force-stop com.google.android.apps.nexuslauncher
adb shell appops set $PKG ACTIVATE_VPN allow; adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null; adb shell pm grant $PKG android.permission.ACCESS_LOCAL_NETWORK 2>/dev/null
adb shell input keyevent WAKEUP; adb shell wm dismiss-keyguard; adb shell svc power stayon true
open_app; shot 01-home-empty
check "a new install: Home says there is no config" says "No config yet"

L="vless://$U@10.0.2.2:$PA?type=tcp&security=none&encryption=none#TIME%20Fibre%201
vless://$U@10.0.2.2:$PA?type=ws&path=%2Fa&host=my.tim3.org&security=none&encryption=none#Eastel%20payload
vless://$U@172.67.9.10:443?type=ws&path=%2F&host=my.tim3.org&security=tls&sni=my.tim3.org&encryption=none#Backup%20SG
ssh://user:pass@10.0.2.2:$MUTE#SSH%20Slow"
adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$(enc "$L")' $PKG" >/dev/null 2>&1; sleep 4; open_app
check "after an import Home shows a config at once" not says "No config yet"
tap "Config"; tap "TIME Fibre 1"; tap "Home"
check "Home names the chosen one" says "TIME Fibre 1"
shot 02-home-off
check "off: Home says how to connect" says "Tap to connect"
check "Home: Block ads is on in a new install" switch_is "Block ads" true
check "Home: Auto-switch asks to be set up" says "Set up"
check "Home: Battery saver is off in a new install" switch_is "Battery saver" false

# ---- the four tabs, and back
tap "Config"; shot 03-config-off; check "Config lists every config" sh -c "echo '$(screen)' | grep -q 'Eastel payload.*Backup SG.*SSH Slow'"
check "Config: the chosen one is announced" sh -c "grep -q 'Options for TIME Fibre 1' ui.xml"
tap "Options for Eastel payload"; shot 04-config-options
check "a config's button offers everything" sh -c "echo '$(screen)' | grep -q 'QR.*Edit.*Move to group.*Delete'"
adb shell input keyevent BACK; sleep 1
tap "Search"; adb shell input text "Backup"; sleep 2; shot 05-config-search
check "Search finds by name" sh -c "echo '$(screen)' | grep -q 'Options for Backup SG' && ! grep -q 'Options for Eastel payload' ui.xml"
adb shell input keyevent BACK; sleep 1; adb shell input keyevent BACK; sleep 1; dump
grep -q "Options for Backup SG" ui.xml && { adb shell input keyevent BACK; sleep 1; }
check "Back from Config goes to Home" says "Tap to connect"
tap "Config"; check "and the search is over" says "Options for Eastel payload"
tap "More options"; shot 06-config-menu; check "Config's menu is complete" sh -c "echo '$(screen)' | grep -q 'New group.*Restart'"; adb shell input keyevent BACK; sleep 1
both(){ dump; grep -qF "$1" ui.xml && grep -qF "$2" ui.xml; }   # the words hold apostrophes, which a quoted echo does not survive
tap "Hotspot"; shot 07-hotspot; check "Hotspot: what devices use, and the proxy way" both "Full VPN" "Share by proxy and QR code"
tap "Share by proxy and QR code"; sleep 1; check "the proxy hotspot opens" says "Share VPN with hotspot devices"; shot 08-hotspot-proxy; adb shell input keyevent BACK; sleep 1
tap "More"; shot 09-more; check "More: everything else" sh -c "echo '$(screen)' | grep -q 'Settings.*Per-app.*Routing.*Auto-switch.*subscriptions.*Asset.*Backup.*update.*About'"
check "More: no Logcat for users" not sh -c "echo '$(screen)' | grep -q Logcat"
tap "Settings"; sleep 1; shot 10-settings; adb shell input keyevent BACK; sleep 1
tap "Home"

# ---- tiles
tap "Block ads"; check "Block ads: one tap turns it off" switch_is "Block ads" false; shot 11-ads-off
adb shell am force-stop $PKG; open_app; check "and it is still off after reopening" switch_is "Block ads" false
tap "Block ads"; check "one tap turns it on again" switch_is "Block ads" true
tap "Auto-switch"; sleep 1; check "Auto-switch without a backup opens its screen" says "Add backups"
tap "Add backups"; tap "Eastel payload"; tap "Add"; sleep 1; adb shell input keyevent BACK; sleep 2
check "with a backup it is a switch, still off" switch_is "Auto-switch" false
tap "Auto-switch"; check "one tap turns it on" switch_is "Auto-switch" true
tap "Auto-switch"; check "and off" switch_is "Auto-switch" false
tap "Hotspot"; sleep 1; dump
grep -q "What devices use" ui.xml && echo "OK   Hotspot opens its screen while it is not set up" || { echo "FAIL Hotspot tile/tab"; fail=1; }
tap "Home"

# ---- Battery saver, while off: it says what it does before it goes on
tap "Battery saver"; check "Battery saver explains itself first" says "What you get"; shot 11a-saver-dialog
check "what it costs is told too" says "Something does not load with it on"
check "nothing about the speed display, which is off" not grep -q "speed in the notification" ui.xml
tap "Not now"; check "Not now: it stays off" switch_is "Battery saver" false
tap "Battery saver"; adb shell input keyevent BACK; sleep 1; check "Back: it stays off" switch_is "Battery saver" false
tap "Battery saver"; tap "Turn on"; check "Turn on: it is on" switch_is "Battery saver" true; shot 11b-saver-on
adb shell am force-stop $PKG; open_app; check "and still on after the app was closed" switch_is "Battery saver" true
tap "More"; tap "Settings"; sleep 1
for i in 1 2 3 4 5 6 7 8; do dump; python3 ui.py "Mux Settings" >/dev/null && break; adb shell input swipe 500 1500 500 700 300; sleep 1; done
tap "Mux Settings"; adb shell input swipe 500 1500 500 900 300; sleep 1; check "Settings say that Battery saver sets Mux" says "Battery saver is on and sets this"; shot 11c-saver-settings
adb shell input keyevent BACK; sleep 1; tap "Home"; tap "Battery saver"; check "one tap turns it off, without a question" switch_is "Battery saver" false
adb shell am force-stop $PKG; open_app; check "and it stays off" switch_is "Battery saver" false

# ---- connecting: the ring waits, nothing is lit, nothing moves
animations 1; adb shell am force-stop $PKG; open_app
tap "Config"; tap "SSH Slow"; tap "Home"
# touches by hand while recording: uiautomator cannot read a screen that moves
dump; XY=$(python3 ui.py "Start service")
adb shell screenrecord --time-limit 9 --bit-rate 12000000 /sdcard/wait.mp4 & REC=$!; sleep 1.5
adb shell input tap $XY; sleep 5; shot 12-connecting
wait $REC; adb pull /sdcard/wait.mp4 "$OUT/wait.mp4" >/dev/null 2>&1
check "while connecting nothing moves" still 3 0
check "it says Connecting, and how to cancel" says "Tap again to cancel"
adb shell input tap $XY; sleep 2; check "a tap cancels" says "Tap to connect"

# ---- connected
tap "Config"; tap "TIME Fibre 1"; tap "Home"
# the whole movement several times, then once more for the recording
for i in 1 2 3; do adb shell input tap $XY; sleep 7; tun || echo "  round $i: no tunnel"; adb shell input tap $XY; sleep 3; done
check "the emulator is still there after three rounds" says "Tap to connect"
adb shell screenrecord --time-limit 9 --bit-rate 12000000 /sdcard/on.mp4 & REC=$!; sleep 1.5
adb shell input tap $XY; wait $REC; adb pull /sdcard/on.mp4 "$OUT/on.mp4" >/dev/null 2>&1
check "the VPN is up" tun; sleep 4; shot 13-home-on
check "it says since when" says "Since "
check "connected: nothing is drawn" still 15 0
check "it says Connected" says '"Connected"'
check "the ping is there without a tap" says ' ms"'
B1=$(bounds "Block ads"); tap " ms"; sleep 1; shot 14a-pinging; sleep 7; shot 14-ping; echo "  after the test: $(screen | cut -c1-240)"
check "the result does not move the tiles" [ "$B1" = "$(bounds "Block ads")" ]
# the tiles while they are in use: each choice reaches the running VPN
# the sleep keeps the sending side open until the answer came, as apps do: a shared connection ends with either side
web(){ adb shell "(printf 'GET / HTTP/1.0\r\nHost: $1\r\n\r\n'; sleep 2) | nc -w 6 93.184.215.14 80" 2>/dev/null | grep -q "HTTP/1"; }
soon(){ local i; for i in 1 2 3 4 5 6 7 8; do "$@" && return 0; sleep 3; done; return 1; }
check "connected: an ordinary site answers" soon web example.com
check "connected, Block ads on: an ad address does not" not web doubleclick.net
tap "Block ads"; sleep 4; check "Block ads off while connected: the VPN comes back by itself" says "Since "
check "and the ad address answers now" soon web doubleclick.net; shot 14b-ads-off-connected
tap "Block ads"; sleep 4; check "on again while connected: back by itself" says "Since "
check "an ordinary site answers" soon web example.com; check "and the ad address is stopped again" not web doubleclick.net
tap "Auto-switch"; check "Auto-switch on while connected" switch_is "Auto-switch" true; sleep 3
check "it stays connected and works" soon web example.com; shot 14c-both-lit; tap "Auto-switch"; check "and off" switch_is "Auto-switch" false
shared(){ grep -c "common/mux: received request" server.log; }
# a real browser with a page of 30 pictures
chrome_page(){ adb shell "am start -W -a android.intent.action.VIEW -d 'http://93.184.215.14/page.html?$RANDOM' com.android.chrome" >/dev/null 2>&1; sleep 6; screen | grep -q "No thanks" && tap "No thanks"; check "Chrome shows all 30 pictures $1" says "CAME 30 OF 30"; shot "14x-chrome-${1// /-}"; }
adb shell "echo 'chrome --disable-fre --no-first-run --no-default-browser-check' > /data/local/tmp/chrome-command-line"; adb shell am set-debug-app --persistent com.android.chrome
chrome_page "without Battery saver"; open_app
B2=$(bounds "Battery saver"); check "no connection was shared so far" [ "$(shared)" = 0 ]
tap "Battery saver"; shot 14d-saver-dialog-connected; tap "Turn on"; sleep 4; check "Battery saver on while connected: the VPN comes back by itself" says "Since "
check "an ordinary site answers" soon web example.com; N=$(shared); check "over a shared connection ($N)" [ "$N" -gt 0 ]
chrome_page "with Battery saver"; open_app
check "an ad address is still stopped" not web doubleclick.net; shot 14e-saver-lit
check "connected with Battery saver: nothing is drawn" still 10 0
check "the tiles have not moved" [ "$B2" = "$(bounds "Battery saver")" ]
tap " ms"; sleep 6; check "a ping works with it" says ' ms"'
tap "Battery saver"; sleep 4; check "off while connected: back by itself" says "Since "; soon web example.com >/dev/null; N=$(shared)
check "an ordinary site answers" soon web example.com; sleep 1; check "and nothing is shared any more" [ "$(shared)" = "$N" ]
tap "Config"; sleep 1; shot 15-config-on; tap "Home"; shot 16-home-again
SINCE=$(screen | grep -oE 'Since [^"]+'); adb shell am force-stop $PKG 2>/dev/null
adb shell am kill $PKG; open_app; echo "  since: $SINCE / $(screen | grep -oE 'Since [^"]+|Tap to [a-z]+')"
# closing the app from recents keeps the VPN: connect again, end only the screen
says "Tap to connect" && { tap "Start service"; tun; sleep 5; }
SINCE=$(screen | grep -oE 'Since [^"]+'); adb shell input keyevent BACK; adb shell input keyevent HOME; sleep 1
MP=$(adb shell pidof $PKG | tr -d '\r'); adb root >/dev/null 2>&1; sleep 3; adb wait-for-device; adb shell kill -9 $MP; sleep 1; adb shell am start -W -n $MAIN >/dev/null 2>&1; sleep 4
check "opened again while connected: lit at once, with the same time ($SINCE)" says "$SINCE"; shot 17-home-reopened
check "off: one tap" tap "Stop service"; sleep 3; check "off again" says "Tap to connect"; shot 18-home-off-again

# ---- other phones: small screen, large text, light theme
adb shell wm size 720x1280; adb shell wm density 320; sleep 2; open_app; shot 20-small-home; check "small screen: Battery saver is in view too" [ "$(bounds "Battery saver")" -gt 0 ]
check "small screen (360x640): the tiles are in view" [ "$(bounds "Auto-switch")" -gt 0 ]
adb shell settings put system font_scale 1.3; sleep 2; open_app; shot 21-small-large-text; adb shell input swipe 360 800 360 300 300; sleep 1; tap "Battery saver"; shot 21a-small-saver; check "small screen, large text: the buttons are in reach" says "Turn on"; tap "Not now"; tap "Config"; shot 22-small-config; tap "Home"
adb shell settings put system font_scale 1.0; adb shell wm size reset; adb shell wm density reset; sleep 2; open_app
tap "More"; tap "Settings"; sleep 1
for i in 1 2 3 4 5 6; do dump; python3 ui.py "UI mode settings" >/dev/null && break; adb shell input swipe 500 1500 500 700 300; sleep 1; done
tap "UI mode settings" && sleep 1 && tap "Light" && sleep 1; adb shell input keyevent BACK; sleep 1; tap "Home"; shot 30-light-home
tap "Battery saver"; shot 30a-light-saver; tap "Turn on"; tap "Start service"; tun; sleep 6; shot 31-light-home-on; tap "Config"; shot 32-light-config; tap "Hotspot"; shot 33-light-hotspot; tap "More"; shot 34-light-more; tap "Home"; tap "Stop service"; sleep 2
adb shell input keyevent HOME; sleep 1; adb shell input swipe 500 1800 500 500 300; sleep 2; shot 40-launcher
C=$(adb logcat -d -b crash | grep -c "$PKG"); check "no crash ($C)" [ "$C" = 0 ]; [ "$C" = 0 ] || adb logcat -d -b crash | head -60
adb logcat -d > "$OUT/logcat.txt"
[ $fail = 0 ] && echo "UI TOUR: PASSED" || echo "UI TOUR: FAILED"; exit $fail
