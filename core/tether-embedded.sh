#!/bin/bash
# End-to-end test of the BUILT-IN hotspot starter (no Shizuku app) with the real APK on an emulator.
#
# The only thing that differs from the Shizuku path is how the shell-uid helper is started and how it
# hands its binder back to the app: here the app would run libtim3starter.so over its own paired adb,
# and BootstrapMain hands the binder to TetherProvider. Emulators have no Wi-Fi and the harness cannot
# type Android's pairing code, so a TIM3Ray Uji build set with `debug.tim3.embedded=1` treats the
# built-in transport as paired and simply waits for that binder; this test launches the starter itself
# as the shell user (uid 2000, shell SELinux domain) -- exactly the process the app's own adb would
# spawn. Everything after the handover (test network, helper, Go engine, tethering) is the shared path.
#
# usage: tether-embedded.sh <apk> <server-xray> <static-busybox>
set -u
APK=$(realpath "$1"); SERVER=$(realpath "$2"); BUSYBOX=$(realpath "$3")
PKG=${SMOKE_PKG:-my.tim3.ray}
U=11111111-2222-4333-8444-555555555555
PA=18801; WEB=18809; DIRECT=18810
IF=eth5
OUT=${SMOKE_OUT:-$PWD/tether-embedded-out}; mkdir -p "$OUT"
W=$(mktemp -d); cd "$W"; : > web.log; : > direct.log

cat > web.py <<'PY'
import http.server, sys
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        open(sys.argv[2], "a").write(self.path + "\n")
        size = int(self.path.split("big=")[1]) if "big=" in self.path else 0
        self.send_response(200); self.send_header("Content-Length", str(size or 14)); self.end_headers()
        self.wfile.write(b"x" * size if size else b"TIM3-SMOKE-OK\n")
    def log_message(self, *a): pass
http.server.ThreadingHTTPServer(("0.0.0.0", int(sys.argv[1])), H).serve_forever()
PY
cat > udp.py <<'PY'
import socket
s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.bind(("0.0.0.0", 19998))
while True:
    d, a = s.recvfrom(2048); s.sendto(b"echo:" + d, a)
PY
python3 web.py $WEB web.log & PIDS=$!
python3 web.py $DIRECT direct.log & PIDS="$PIDS $!"
python3 udp.py & PIDS="$PIDS $!"
cat > server.json <<J
{"log":{"loglevel":"warning"},
 "inbounds":[{"listen":"0.0.0.0","port":$PA,"protocol":"vless","settings":{"clients":[{"id":"$U"}],"decryption":"none"},
   "sniffing":{"enabled":true,"destOverride":["http","tls"],"routeOnly":true},"streamSettings":{"network":"tcp","security":"none"}}],
 "outbounds":[{"tag":"web","protocol":"freedom","settings":{"redirect":"127.0.0.1:$WEB"}},
   {"tag":"udp","protocol":"freedom","settings":{"redirect":"127.0.0.1:19998"}},{"tag":"internet","protocol":"freedom"}],
 "routing":{"rules":[{"domain":["full:www.gstatic.com","full:www.google.com"],"outboundTag":"internet"},
   {"port":"53","outboundTag":"internet"},{"port":"443","outboundTag":"internet"},
   {"network":"udp","port":"9999","outboundTag":"udp"}]}}
J
"$SERVER" run -c server.json > server.log 2>&1 & PIDS="$PIDS $!"
cleanup(){ kill $PIDS 2>/dev/null; adb logcat -d > "$OUT/logcat.txt" 2>/dev/null; cp server.log web.log direct.log "$OUT"/ 2>/dev/null; }
trap cleanup EXIT

cat > ui.py <<'PY'
import re, sys, xml.etree.ElementTree as ET
try: root = ET.parse("ui.xml").getroot()
except Exception: sys.exit(1)
want = sys.argv[1].lower()
for n in root.iter("node"):
    if want in ((n.get("text") or "") + "\n" + (n.get("content-desc") or "")).lower():
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
        print((x1 + x2) // 2, (y1 + y2) // 2); sys.exit(0)
sys.exit(1)
PY
dump(){ adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml > ui.xml 2>/dev/null; }
screen(){ dump; grep -o 'text="[^"]\+"' ui.xml | sed 's/^text=//' | tr '\n' ' '; }
says(){ screen | grep -qF "$1"; }
tap(){ local i xy; for i in 1 2 3 4 5; do dump; xy=$(python3 ui.py "$1") && { adb shell input tap $xy; return 0; }; sleep 1; done
  echo "  not on screen: '$1': $(screen | cut -c1-300)"; return 1; }
shot(){ adb exec-out screencap -p > "$OUT/$1.png" 2>/dev/null; }
wait_for(){ local n=$1 i; shift; for i in $(seq 1 "$n"); do "$@" && return 0; sleep 1; done; return 1; }
fail=0
check(){ local label=$1; shift; if "$@"; then echo "OK   $label"; else echo "FAIL $label"; fail=1; echo "  screen: $(screen | cut -c1-400)"; fi; }
not(){ ! "$@"; }
helper_log(){ adb logcat -d -s TIM3Hotspot "$PKG" 2>/dev/null | tail -"${1:-12}" | cut -c1-260 | sed 's/^/    /'; }
system_pid(){ adb shell pidof system_server | tr -d '\r'; }
why(){ # what Android itself says when something died
  echo "  system_server: was ${SYS0:-?}, now $(system_pid)"
  adb logcat -d -b crash 2>/dev/null | grep -v "^---" | head -60 | cut -c1-230 | sed 's/^/    crash: /'
  adb logcat -d 2>/dev/null | grep -E "FATAL EXCEPTION IN SYSTEM|TetheringService|Tethering:|EthernetTether|am_kill|Killing .*my.tim3|has died|Force stopping|TestNetwork|DEBUG +:" | tail -40 | cut -c1-230 | sed 's/^/    sys: /'; }
helper_pid(){ adb shell "pidof tim3_hotspot; pidof $PKG:hotspot" 2>/dev/null | tr -d '\r' | awk '{print $1; exit}'; }
helper_up(){ [ -n "$(helper_pid)" ]; }
tun_up(){ adb shell ip -o link 2>/dev/null | grep -qE "^[0-9]+: tun[0-9]+"; }
testtun_up(){ adb shell ip -o link 2>/dev/null | grep -qE "^[0-9]+: testtun[0-9]+"; }
hotspot_ip(){ adb shell ip -o -4 addr show dev $IF 2>/dev/null | awk '{print $4}'; }
hotspot_on(){ [ -n "$(hotspot_ip)" ]; }
open_screen(){ adb shell am start -W --activity-clear-task -n $PKG/com.v2ray.ang.ui.TetherActivity >/dev/null 2>&1; sleep 1; }

# ---- the built-in starter: what the app's own paired adb would run, as uid 2000 in the shell domain ----
STARTER=; APKSRC=; VC=
find_starter(){
  STARTER=$(adb shell "ls /data/app/*/$PKG*/lib/x86_64/libtim3starter.so 2>/dev/null; find /data/app -name libtim3starter.so 2>/dev/null" | tr -d '\r' | grep -m1 .)
  APKSRC=$(adb shell pm path $PKG | grep base.apk | head -1 | sed 's/package://;s/\r//')
  VC=$(adb shell dumpsys package $PKG | grep -m1 versionCode | tr -d '\r' | sed 's/.*versionCode=//;s/ .*//')
}
start_helper(){ # run the starter; BootstrapMain hands its binder to TetherProvider -> EmbeddedHelper
  [ -n "$STARTER" ] || find_starter
  adb shell "su 2000 runcon u:r:shell:s0 sh -c '$STARTER --apk=$APKSRC --pkg=$PKG --v=$VC'" 2>&1 | tail -4 | sed 's/^/    starter: /'
}
choose_direct(){ adb shell input swipe 160 560 160 150 400; sleep 1; tap "Kongsi data telefon terus"; sleep 1; adb shell input swipe 160 150 160 600 400; sleep 1; }
turn_on(){ # the app waits for the binder (manual mode), so start the helper right after the tap
  tap "Turn on hotspot"; sleep 1; start_helper; }

vpn_on(){
  local link enc; link="vless://$U@10.0.2.2:$PA?type=tcp&security=none&encryption=none#tether"
  enc=$(python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=''))" "$link")
  adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$enc&connect=1' $PKG" >/dev/null 2>&1
  wait_for 40 tun_up && sleep 3
}
vpn_off(){ adb shell am broadcast -a $PKG.action.service -p $PKG --ei key 4 >/dev/null 2>&1; wait_for 20 not tun_up; }

NS=
cli(){ adb shell "/data/local/tmp/busybox nsenter --net=/proc/$NS/ns/net $*" 2>&1 | tr -d '\r'; }
plug(){
  adb shell "ip link del $IF 2>/dev/null; pkill -f 'sleep 99999'; true"
  adb shell "rm -f /data/local/tmp/ns.pid; unshare -n -- sh -c 'echo \$\$ > /data/local/tmp/ns.pid; exec sleep 99999' >/dev/null 2>&1 &"
  sleep 1; NS=$(adb shell cat /data/local/tmp/ns.pid | tr -d '\r')
  adb shell "ip link add $IF type veth peer name cli0 && ip link set cli0 netns $NS && ip link set $IF up"
  cli "ip link set lo up"; cli "ip link set cli0 up"
}
join(){ cli "/data/local/tmp/busybox udhcpc -i cli0 -n -q -t 8 -T 2 -s /data/local/tmp/dhcp.sh" | tail -3 | sed 's/^/    dhcp: /'
  cli "ip -o -4 addr show dev cli0" | grep -q inet; }
get(){ cli "/data/local/tmp/busybox wget -q -T ${2:-10} -O - $1" | head -c 200; }
via_vpn(){ get "http://93.184.215.14/$1" >/dev/null; grep -qx "/$1" web.log; }
via_direct(){ get "http://10.0.2.2:$DIRECT/$1" 6 >/dev/null; grep -qx "/$1" direct.log; }
leaks(){ local n=$RANDOM; get "http://10.0.2.2:$DIRECT/leak$n" 4 >/dev/null; get "http://93.184.215.14/leak$n" 4 >/dev/null
  grep -q "leak$n" direct.log web.log; }

echo "emulator: Android $(adb shell getprop ro.build.version.release | tr -d '\r') API $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
adb install -r "$APK" 2>&1 | tail -1
adb shell appops set $PKG ACTIVATE_VPN allow
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null
adb shell pm grant $PKG android.permission.ACCESS_LOCAL_NETWORK 2>/dev/null
adb push "$BUSYBOX" /data/local/tmp/busybox >/dev/null; adb shell chmod 755 /data/local/tmp/busybox
cat > dhcp.sh <<'SH'
#!/system/bin/sh
B=/data/local/tmp/busybox
case "$1" in bound|renew)
  $B ifconfig $interface $ip netmask $subnet up
  $B route add default gw $router dev $interface 2>/dev/null
  echo "$ip via $router dns $dns"; echo "$dns" > /data/local/tmp/dhcp-dns;;
esac
SH
adb push dhcp.sh /data/local/tmp/dhcp.sh >/dev/null; adb shell chmod 755 /data/local/tmp/dhcp.sh

adb root >/dev/null 2>&1; sleep 4; adb wait-for-device
F=$(adb shell "ls /vendor/etc/permissions/*core_hardware.xml /system/etc/permissions/*core_hardware.xml /vendor/etc/permissions/*.xml 2>/dev/null" | head -1 | tr -d '\r')
adb shell "sed 's#</permissions>#<feature name=\"android.hardware.ethernet\" /></permissions>#' $F > /data/local/tmp/features.xml; chcon \$(stat -c %C $F) /data/local/tmp/features.xml; chmod 644 /data/local/tmp/features.xml; mount -o bind /data/local/tmp/features.xml $F && grep -c hardware.ethernet $F"
adb shell "setprop sys.boot_completed 0; stop; sleep 2; start"
wait_for 180 sh -c "[ \"\$(adb shell getprop sys.boot_completed | tr -d '\r')\" = 1 ]"; sleep 10
adb shell input keyevent 82
adb shell appops set $PKG ACTIVATE_VPN allow
adb shell setprop debug.tim3.tether.type 5       # test-network datapath, as the emulator needs
adb shell setprop debug.tim3.embedded 1          # built-in transport, manual (test) handover
adb shell setenforce 1; echo "  SELinux: $(adb shell getenforce)"
find_starter; echo "  starter: ${STARTER:-NOT FOUND}; apk: $APKSRC; versionCode: $VC"
check "the built-in starter is packaged in the APK" [ -n "$STARTER" ]
plug; sleep 3; echo "  namespace pid: ${NS:-none}"

# ---- 1. the handover itself: tap Turn on, run the starter, the helper must appear and VPN hotspot come up ----
adb shell am start -W -n $PKG/com.v2ray.ang.ui.main.MainActivity >/dev/null 2>&1; sleep 6; adb shell input keyevent HOME; sleep 1
check "the VPN connects" vpn_on
shell_get(){ adb shell "su 2000 /data/local/tmp/busybox wget -q -T 6 -O /dev/null http://93.184.215.14/$1"; }
shell_get control >/dev/null 2>&1; grep -qx /control web.log && echo "  (shell traffic routes via the VPN)" || echo "  (note: shell-uid routing check skipped; the device-through-VPN check below is the real proof)"
open_screen
SYS0=$(system_pid)
check "the screen shows the built-in transport paired and ready" says "Turn on hotspot"
turn_on
check "built-in starter: the helper process appears" wait_for 40 helper_up
echo "  helper: pid $(helper_pid) uid $(adb shell stat -c %u /proc/$(helper_pid) 2>/dev/null | tr -d '\r')"
check "Full VPN: the hotspot comes on via the built-in starter" wait_for 60 says "Full VPN ·"
shot 1-vpn-on; helper_log 20
check "a device joins and gets an address" join
check "the screen counts it" wait_for 15 says "1 device"
check "Full VPN: the device's request goes through the VPN" wait_for 3 via_vpn vpn1
U1=$(cli "/system/bin/sh -c '(echo tim3; sleep 2) | /system/bin/nc -u -q 3 -W 5 93.184.215.14 9999'" | head -1)
check "Full VPN: UDP goes there and back ($U1)" [ "$U1" = "echo:tim3" ]
[ $fail = 0 ] || { echo "EMBEDDED TEST: FAILED (stopped after the handover part)"; helper_log 60; why; adb shell dumpsys tethering | head -40; exit 1; }

# ---- 2. the VPN drops: no leak, then recovery ----
vpn_off; open_screen
check "VPN off: the screen says it is waiting" wait_for 10 says "Waiting for the VPN"
check "VPN off: nothing of the device gets out" not leaks
check "VPN off: the hotspot itself stays on" hotspot_on
vpn_on
check "VPN back: the device works again" wait_for 5 via_vpn vpn2

# ---- 3. idle battery cost (the top goal) ----
ticks(){ adb shell cat /proc/$1/stat 2>/dev/null | sed 's/.*) //' | awk '{print $12+$13}'; }
idle_cost(){
  local h m; h=$(helper_pid); m=$(adb shell pidof $PKG | tr -d '\r')
  adb shell input keyevent HOME; adb shell input keyevent SLEEP; sleep 15
  local a1 a2 c1 c2; a1=$(ticks $h); c1=$(ticks $m); sleep 60; a2=$(ticks $h); c2=$(ticks $m)
  IDLE_CPU=$(( (a2-a1)*10 )); IDLE_APP=$(( (c2-c1)*10 ))
  local locks alarms; locks=$(adb shell dumpsys power | sed -n '/Wake Locks/,/Suspend Blockers/p' | grep -ciE "$PKG|uid=2000"); alarms=$(adb shell dumpsys alarm | grep -cE "^ *(RTC|ELAPSED)[A-Z_]* #[0-9]+: Alarm\{[^}]*$PKG")
  IDLE_HELD=$((locks+alarms))
  echo "  idle 60 s: helper CPU ${IDLE_CPU} ms, app CPU ${IDLE_APP} ms, wake locks=$locks alarms=$alarms, helper mem $(adb shell dumpsys meminfo $h | awk '/TOTAL PSS/{print int($3/1024)}') MB"
  adb shell input keyevent WAKEUP; adb shell wm dismiss-keyguard; sleep 2
}
idle_cost
check "idle: the helper uses at most 100 ms CPU a minute" [ "${IDLE_CPU:-999}" -le 100 ]
check "idle: the app uses at most 200 ms CPU a minute" [ "${IDLE_APP:-999}" -le 200 ]
check "idle: no wake locks, no alarms" [ "${IDLE_HELD:-9}" = 0 ]

# ---- 4. throughput ----
speed(){ local h t0 t1 c0 c1 n; h=$(helper_pid); c0=$(ticks $h); t0=$(date +%s%N)
  n=$(cli "sh -c '/data/local/tmp/busybox wget -q -T 60 -O - \"$2?big=41943040\" | wc -c'" | tail -1); t1=$(date +%s%N); c1=$(ticks $h)
  echo "  speed ($1): $n bytes in $(( (t1-t0)/1000000 )) ms, helper CPU $(( (c1-c0)*10 )) ms"; [ "$n" = 41943040 ]; }
check "Full VPN: a 40 MB download arrives whole" speed "Full VPN" http://93.184.215.14/

# ---- 5. off is clean ----
off_clean(){ not hotspot_on && not helper_up && not testtun_up; }
open_screen; tap "Turn off"
check "off: hotspot, helper and test network are gone" wait_for 30 off_clean
check "off: the VPN is untouched" tun_up
check "off: no service left" not sh -c "adb shell dumpsys activity services $PKG | grep -q TetherService"

# ---- 6. Direct, and a fresh starter run brings the helper back after off ----
choose_direct; turn_on
check "Direct: the hotspot comes on via a fresh starter run" wait_for 60 says "Direct ·"
check "Direct: a device joins" join
check "Direct: its traffic goes past the VPN" wait_for 3 via_direct direct1
get "http://93.184.215.14/direct-not-vpn" 5 >/dev/null
check "Direct: nothing of it goes through the VPN" not grep -q direct-not-vpn web.log
vpn_off
check "Direct: goes on when the VPN is off" via_direct direct2
tap "Turn off"; wait_for 30 off_clean

# ---- 7. helper killed: the hotspot ends; a new starter run restarts it ----
vpn_on; open_screen; choose_direct; turn_on; wait_for 60 says "Direct ·"; join
adb shell kill -9 "$(helper_pid)"
check "helper killed: the hotspot is turned off" wait_for 40 not hotspot_on
sleep 2; check "helper killed: nothing left running" wait_for 20 off_clean
turn_on
check "and it starts again with a fresh starter run" wait_for 60 says "Direct ·"
tap "Turn off"; wait_for 30 off_clean

check "Android itself never restarted" [ "$SYS0" = "$(system_pid)" ]
echo "  crashes: $(adb logcat -d -b crash | grep -c "$PKG")"
check "no crash" sh -c "[ $(adb logcat -d -b crash | grep -c "$PKG") = 0 ]"
shot 7-end
[ $fail = 0 ] && echo "EMBEDDED TEST: PASSED" || { echo "EMBEDDED TEST: FAILED"; helper_log 60; why; }
exit $fail
