#!/bin/bash
# What TIM3Ray itself costs with the screen off: CPU time, wake-ups of its threads and packets to the server,
# first with nothing going on, then with app connections that only stay open (as push services keep them).
# usage: phone.sh <apk> <server-xray>   MINUTES=11 CONNS=10
set -u; APK=$1; XS=$(realpath "$2"); PKG=my.tim3.ray; M=${MINUTES:-11}; N=${CONNS:-10}; U=11111111-2222-3333-4444-555555555555
s(){ timeout 60 adb shell "$@" 2>/dev/null | tr -d '\r'; }
cat > srv.json <<J
{"log":{"loglevel":"error"},"inbounds":[{"port":9001,"listen":"127.0.0.1","protocol":"vless","settings":{"clients":[{"id":"$U"}],"decryption":"none"},"streamSettings":{"network":"httpupgrade","httpupgradeSettings":{"path":"/x"}}}],
"outbounds":[{"protocol":"blackhole","tag":"none"},{"protocol":"freedom","tag":"push","settings":{"redirect":"127.0.0.1:9100"}}],"routing":{"rules":[{"type":"field","ip":["93.184.215.14"],"outboundTag":"push"}]}}
J
"$XS" run -c srv.json > srv.log 2>&1 & P1=$!
python3 - <<'PY' & P2=$!
import socket, threading, time
s = socket.create_server(("127.0.0.1", 9100), backlog=200); n = 0
def one(c):
    try: c.settimeout(None); c.recv(100)
    except OSError: pass
keep = []
while True:
    c, _ = s.accept(); keep.append(c); n += 1; open("opened", "w").write(str(n))
PY
trap 'kill $P1 $P2 ${P3:-}' EXIT
adb root >/dev/null; sleep 4; adb wait-for-device; adb install -r "$APK" | tail -1
# Google's own services keep retrying through the refused route and would hide the app's own traffic
for g in com.google.android.gms com.android.vending com.google.android.googlequicksearchbox; do s pm disable-user --user 0 $g; done
adb shell appops set $PKG ACTIVATE_VPN allow; adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
echo "=== $(s dumpsys package $PKG | grep -m1 versionName | xargs) on Android $(s getprop ro.build.version.release)"
# KA=<seconds|-1>: the same connection as a hand-written config, with that keepalive; empty = as the app makes it
if [ -z "${KA:-}" ]; then L="vless://$U@10.0.2.2:9001?path=%2Fx&security=none&encryption=none&host=a.test&type=httpupgrade#lab"
else L='{"remarks":"lab","log":{"loglevel":"warning"},"stats":{},"policy":{"levels":{"8":{"handshake":4,"connIdle":300,"uplinkOnly":1,"downlinkOnly":1}},"system":{"statsOutboundUplink":true,"statsOutboundDownlink":true}},"inbounds":[{"tag":"socks","port":10808,"listen":"127.0.0.1","protocol":"socks","settings":{"auth":"noauth","udp":true,"userLevel":8},"sniffing":{"enabled":true,"destOverride":["http","tls"]}}],"outbounds":[{"tag":"proxy","protocol":"vless","settings":{"vnext":[{"address":"10.0.2.2","port":9001,"users":[{"id":"'$U'","encryption":"none","level":8}]}]},"streamSettings":{"network":"httpupgrade","httpupgradeSettings":{"path":"/x","host":"a.test"},"sockopt":{"tcpKeepAliveIdle":'$KA',"tcpKeepAliveInterval":'$KA'}}}],"routing":{"rules":[]}}'; fi
E=$(python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=''))" "$L")
echo "=== keepalive: ${KA:-as the app makes it}"
adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$E&connect=1' $PKG" >/dev/null 2>&1
for i in $(seq 40); do s ip -o link | grep -q ' tun[0-9]' && break; sleep 2; done; s ip -o link | grep -q ' tun[0-9]' || { echo "VPN did not come up"; exit 1; }
sleep 10; s input keyevent KEYCODE_HOME; s input keyevent KEYCODE_SLEEP; sleep 20
echo "screen: $(s dumpsys power | grep -m1 mWakefulness=)"
# Counted inside the phone: the emulator answers keepalives itself, so they never reach this machine.
adb shell "tcpdump -i any -n -l -tt tcp port 9001" > pk 2> pk.err & P3=$!
sleep 3; kill -0 $P3 2>/dev/null || { echo "no packet capture: $(head -3 pk.err)"; exit 1; }
cost(){ # the app's processes: cpu ticks, voluntary switches (= wake-ups) of all threads
  adb shell 'c=0; w=0; for p in $(ps -A -o PID,NAME | grep my.tim3.ray | sed "s/^ *//;s/ .*//"); do set -- $(sed "s/.*) //" /proc/$p/stat); c=$((c + ${12} + ${13})); for t in /proc/$p/task/*/status; do v=$(grep ^voluntary $t | tr -dc 0-9); w=$((w + ${v:-0})); done; done; echo $c $w' | tr -d '\r'; }
phase(){ # name, minutes
  local a b t0; t0=$(adb shell date +%s | tr -d '\r'); a=$(cost); sleep $(($2 * 60)); b=$(cost)
  python3 - "$1" $2 $t0 $a $b <<'PY'
import sys
n, m, t0, c0, w0, c1, w1 = sys.argv[1], *map(float, sys.argv[2:]); T = [t for t in (float(l.split()[0]) for l in open("pk", errors="ignore") if l[:1].isdigit() and l.count(" ") > 2) if t0 < t <= t0 + m * 60]
b = last = aw = e = 0
for x in T:
    b += x - last > 10; last = x; aw += x + 10 - max(x, e); e = max(e, x + 10)
print(f"{n:34s} {m:g} min: CPU {(c1-c0)*10/m:6.0f} ms/min, thread wake-ups {(w1-w0)/m:6.0f}/min, packets {len(T)/m:6.1f}/min, radio bursts {b/m:4.1f}/min, radio awake {100*aw/m/60:4.0f}%")
PY
}
echo "processes: $(s "ps -A -o PID,NAME | grep my.tim3.ray" | xargs), counters: $(cost)"
phase "nothing going on" 4
echo "packets by size (first phase):"; grep -oE "Flags [^,]*,|length [0-9]+" pk | paste - - | sort | uniq -c | sort -rn | head -6; tail -6 pk | cut -c1-170
O0=$(cat opened 2>/dev/null || echo 0)
adb push core/battery-lab/hold.sh /data/local/tmp/ >/dev/null; adb shell "su 2000 sh /data/local/tmp/hold.sh $N >/dev/null 2>&1 &" & sleep 50
O1=$(cat opened 2>/dev/null || echo 0)
phase "$N open, silent app connections" $M
echo "connections opened: $((O1 - O0)) at the start, $(( $(cat opened) - O1 )) again during the $M min"
echo "packets by size (last phase):"; tail -400 pk | grep -oE "Flags [^,]*,|length [0-9]+" | paste - - | sort | uniq -c | sort -rn | head -8
echo "sample:"; tail -14 pk | cut -c1-170
echo "=== BATTERY LAB DONE"
