# Sourced by tether-embedded.sh (BATTERY=1) with the hotspot on, Full VPN, one device joined, Wi-Fi off:
# what the phone pays for the device: CPU of the helper, the VPN and the app, and packets on mobile data.
python3 - <<'PY' & PIDS="$PIDS $!"
import socket, threading
s = socket.create_server(("0.0.0.0", 9100), backlog=300); keep = []; n = 0
while True: keep.append(s.accept()[0]); n += 1; open("pushed", "w").write(str(n))
PY
cat > hold2.sh <<'S'
# $1 connections to $2:9100 that only stay open, as messengers keep them; one that is cut is opened again
B=/data/local/tmp/busybox; F=/data/local/tmp/hold.fifo; rm -f $F; $B mkfifo $F; sleep 99998 > $F &
i=0; while [ $i -lt $1 ]; do i=$((i + 1)); ( sleep $((i * 3)); while :; do $B nc $2 9100 < $F >/dev/null 2>&1; sleep 2; done ) & done; wait
S
adb push hold2.sh /data/local/tmp/hold2.sh >/dev/null
hold(){ r "setsid /data/local/tmp/busybox nsenter --net=/proc/$NS/ns/net sh /data/local/tmp/hold2.sh $1 $2 >/dev/null 2>&1 &"; sleep 50; }
release(){ r "pkill -f hold2.sh; pkill -f 'nc .* 9100'; pkill -f 'sleep 99998'; true"; sleep 4; }
ticks(){ r "cat /proc/$1/stat" 2>/dev/null | sed 's/.*) //' | awk '{print $12+$13}'; }
cost(){ # name, seconds or a command, tcpdump filter
  adb shell input keyevent HOME; adb shell input keyevent SLEEP; sleep 12
  local h m d a b t0 t1; h=$(helper_pid); m=$(adb shell pidof $PKG | tr -d '\r'); d=$(r "ps -A -o PID,NAME | grep $PKG | grep -v hotspot" | awk -v m="$m" '$1!=m{print $1}' | head -1)
  r "rm -f /data/local/tmp/cost.cap; setsid tcpdump -i eth0 -n -tt -U -w /data/local/tmp/cost.cap '$3' >/dev/null 2>&1 &"; sleep 2
  a="$(ticks $h) $(ticks $d) $(ticks $m)"; [ $(echo $a | wc -w) = 3 ] || echo "  a process is missing: helper $h, VPN $d, app $m"; t0=$(adb shell date +%s.%N | tr -d '\r')
  case "$2" in [0-9]*) sleep $2;; *) $2;; esac
  t1=$(adb shell date +%s.%N | tr -d '\r'); b="$(ticks $h) $(ticks $d) $(ticks $m)"; r "pkill tcpdump"; sleep 1
  r "tcpdump -n -tt -r /data/local/tmp/cost.cap 2>/dev/null" > cap.txt
  python3 - "$1" $t0 $t1 $a $b <<'PY'
import sys
v = sys.argv[2:]; t0, t1 = float(v[0]), float(v[1]); a, b = list(map(int, v[2:5])), list(map(int, v[5:8])); m = (t1 - t0) / 60
T = [x for x in (float(l.split()[0]) for l in open("cap.txt") if l[:1].isdigit()) if t0 <= x <= t1]; aw = e = bu = last = 0
for x in T: bu += x - last > 10; last = x; aw += max(0, min(x + 10, t1) - max(x, e)); e = max(e, x + 10)
print(f"COST {sys.argv[1]:42s} {m:4.1f} min: packets {len(T):5d} ({len(T)/m:5.0f}/min)  radio {100*aw/(t1-t0):4.0f}%  CPU ms/min: helper {(b[0]-a[0])*10/m:4.0f}, VPN {(b[1]-a[1])*10/m:4.0f}, app {(b[2]-a[2])*10/m:4.0f}")
PY
  adb shell input keyevent WAKEUP; adb shell wm dismiss-keyguard; sleep 1; }
pages(){ cli "sh -c 'i=0; while [ \$i -lt 60 ]; do i=\$((i+1)); /data/local/tmp/busybox wget -q -T 8 -O /dev/null http://$PAGE/?big=20000; done'"; }
V="tcp port $PA"
cost "Full VPN, device idle" 120 "$V"
hold 12 93.184.215.14; O=$(cat pushed 2>/dev/null); cost "Full VPN, device with 12 silent connections" 420 "$V"; echo "  connections: ${O:-0} at the start, $(cat pushed) at the end"; release
PAGE=93.184.215.14; cost "Full VPN, device opens 60 pages" pages "$V"
adb shell input keyevent HOME; sleep 2; check "Full VPN still carries the device" via_vpn battery-end
open_screen; turn_off; wait_for 30 off_clean; open_screen; choose_direct; turn_on; wait_for 60 says "Direct ·"; join >/dev/null
check "Direct: carries the device" wait_for 5 via_direct battery-direct
D="host 10.0.2.2 and (port 9100 or port $DIRECT)"
hold 12 10.0.2.2; cost "Direct, device with 12 silent connections" 420 "$D"; release
PAGE=10.0.2.2:$DIRECT; cost "Direct, device opens 60 pages" pages "$D"
check "no crash" sh -c "[ $(adb logcat -d -b crash | grep -c "$PKG") = 0 ]"
[ $fail = 0 ] && echo "HOTSPOT BATTERY: DONE" || echo "HOTSPOT BATTERY: FAILED"
