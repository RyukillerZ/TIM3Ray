#!/bin/bash
# What each part of TIM3Ray costs that a user can turn on or off: ad blocking, the speed display, screen on or off.
# usage: features.sh <apk> <server-xray>
set -u; APK=$1; XS=$(realpath "$2"); PKG=my.tim3.ray; U=11111111-2222-3333-4444-555555555555
s(){ timeout 60 adb shell "$@" 2>/dev/null | tr -d '\r'; }
cat > srv.json <<J
{"log":{"loglevel":"error"},"inbounds":[{"port":9001,"listen":"127.0.0.1","protocol":"vless","settings":{"clients":[{"id":"$U"}],"decryption":"none"},"streamSettings":{"network":"httpupgrade","httpupgradeSettings":{"path":"/x"}}}],
"outbounds":[{"protocol":"blackhole","tag":"none"},{"protocol":"freedom","tag":"web","settings":{"redirect":"127.0.0.1:9102"}},{"protocol":"freedom","tag":"net"}],"routing":{"rules":[{"type":"field","ip":["93.184.215.14"],"outboundTag":"web"},{"type":"field","domain":["domain:gstatic.com","domain:google.com"],"outboundTag":"net"}]}}
J
"$XS" run -c srv.json > srv.log 2>&1 & P1=$!
python3 - <<'PY' & P2=$!
import socket, threading
s = socket.create_server(("127.0.0.1", 9102), backlog=300)
def one(c):
    try: c.recv(4096); c.sendall(b"HTTP/1.1 200 OK\r\nContent-Length: 20000\r\nConnection: close\r\n\r\n" + b"x" * 20000); c.close()
    except OSError: pass
while True: threading.Thread(target=one, args=(s.accept()[0],), daemon=True).start()
PY
trap 'kill $P1 $P2' EXIT
cat > ui.py <<'PY'
import re, sys, xml.etree.ElementTree as ET
try: root = ET.parse("ui.xml").getroot()
except Exception: sys.exit(1)
want = sys.argv[1].lower(); words = lambda n: [(n.get("text") or "").lower(), (n.get("content-desc") or "").lower()]
for fits in (lambda n: want in words(n), lambda n: any(want in w for w in words(n))):
    for n in root.iter("node"):
        if fits(n): x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds"))); print((x1 + x2) // 2, (y1 + y2) // 2); sys.exit(0)
sys.exit(1)
PY
dump(){ adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml > ui.xml 2>/dev/null; }
tap(){ local i xy; for i in 1 2 3 4 5 6 7 8; do dump; xy=$(python3 ui.py "$1") && { adb shell input tap $xy; sleep 1; return 0; }; [ -n "${SCROLL:-}" ] && adb shell input swipe 160 480 160 260 300; sleep 1; done; echo "  not on screen: $1"; return 1; }
open(){ s input keyevent KEYCODE_WAKEUP; s wm dismiss-keyguard; adb shell am start -W -n $PKG/com.v2ray.ang.ui.main.MainActivity >/dev/null 2>&1; sleep 3; }
up(){ local i; for i in $(seq 40); do s ip -o link | grep -q ' tun[0-9]' && break; sleep 1; done; sleep 12; }
adb root >/dev/null; sleep 4; adb wait-for-device; adb install -r "$APK" | tail -1
for g in com.google.android.gms com.android.vending com.google.android.googlequicksearchbox; do s pm disable-user --user 0 $g; done
adb shell appops set $PKG ACTIVATE_VPN allow; adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
echo "=== $(s dumpsys package $PKG | grep -m1 versionName | xargs) on Android $(s getprop ro.build.version.release)"
E=$(python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=''))" "vless://$U@10.0.2.2:9001?path=%2Fx&security=none&encryption=none&host=a.test&type=httpupgrade#lab")
adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$E&connect=1' $PKG" >/dev/null 2>&1; up
cat > snap.sh <<'S'
# every thread of the app (and of the two system processes that draw notifications): process thread-id name cpu-ticks wake-ups
for p in $(ps -A -o PID,NAME | grep -E "my.tim3.ray|system_server|com.android.systemui$" | sed "s/^ *//;s/ .*//"); do n=$(cat /proc/$p/cmdline | tr '\0' ' ' | sed 's/ .*//'); for t in /proc/$p/task/*; do set -- $(sed "s/.*) //" $t/stat); echo "$n ${t##*/} $(tr ' ' _ < $t/comm) $((${12} + ${13})) $(grep ^voluntary $t/status | tr -dc 0-9)"; done; done
S
adb push snap.sh /data/local/tmp/ >/dev/null
phase(){ # name, seconds, command run meanwhile
  adb shell sh /data/local/tmp/snap.sh | tr -d '\r' > a; if [ -n "${3:-}" ]; then eval "$3"; else sleep $2; fi; adb shell sh /data/local/tmp/snap.sh | tr -d '\r' > b
  python3 - "$1" $2 <<'PY'
import sys, collections
name, sec = sys.argv[1], float(sys.argv[2]); rd = lambda f: {tuple(l.split()[:3]): tuple(map(int, l.split()[3:5])) for l in open(f) if len(l.split()) == 5}
a, b = rd("a"), rd("b"); P = collections.defaultdict(lambda: [0, 0]); T = []
for k, (c, w) in b.items():
    c0, w0 = a.get(k, (0, 0)); P[k[0]][0] += c - c0; P[k[0]][1] += w - w0
    if k[0].startswith("my.tim3"): T.append((w - w0, c - c0, k[0].split(":")[-1], k[2]))
m = sec / 60; print(f"## {name}")
for p, (c, w) in sorted(P.items()): print(f"   {p:40s} CPU {c * 10 / m:7.0f} ms/min   wake-ups {w / m:7.0f}/min")
print("   busiest threads: " + ", ".join(f"{p}/{t} {w / m:.0f}/min" for w, c, p, t in sorted(T, reverse=True)[:6]))
PY
}
mem(){ echo "   memory, VPN process: $(s dumpsys meminfo $PKG:RunSoLibV2RayDaemon | grep -m1 'TOTAL PSS' | xargs)"; }
off(){ s input keyevent KEYCODE_HOME; s input keyevent KEYCODE_SLEEP; sleep 15; }
cat > web.sh <<'S'
i=0; while [ $i -lt 150 ]; do i=$((i + 1)); printf "GET / HTTP/1.1\r\nHost: shop$i.example.com\r\n\r\n" | nc -w 5 93.184.215.14 80 | wc -c; done | sort | uniq -c | sort -rn | head -2
S
adb push web.sh /data/local/tmp/ >/dev/null; web='adb shell "su 2000 sh /data/local/tmp/web.sh" | xargs echo "   answers (count bytes):"'
mem; off; phase "screen off, nothing going on" 240
s input keyevent KEYCODE_WAKEUP; s wm dismiss-keyguard; sleep 12; phase "screen on, app not open (own check every 3 min)" 240
open; sleep 5; phase "Home screen of TIM3Ray open" 60
for r in 1 2; do
  phase "150 web pages, Block ads on ($r)" 60 "$web"; mem
  open; tap "Block ads"; up; phase "150 web pages, Block ads off ($r)" 60 "$web"; mem
  open; tap "Block ads"; up
done
open; tap "More"; tap "Settings"; SCROLL=1 tap "Enable speed display"; sleep 2; s input keyevent KEYCODE_BACK; s input keyevent KEYCODE_BACK; open; tap "Stop service"; sleep 4; tap "Start service"; up; s input keyevent KEYCODE_HOME; sleep 5
echo "   notification: $(s dumpsys notification --noredact | grep -m1 -A25 "pkg=$PKG" | grep -m1 -i 'android.text=' | xargs)"
phase "speed display on, screen on, nothing going on" 120
phase "speed display on, 150 web pages" 60 "$web"
off; phase "speed display on, screen off" 120
echo "=== FEATURES DONE"
