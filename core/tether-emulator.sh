#!/bin/bash
# End-to-end test of "Hotspot without setup" (Shizuku) with the real APK on an Android emulator.
#
# Emulators have no Wi-Fi hotspot, so the hotspot here is Android's Ethernet tethering over a veth pair:
# same Android tethering service, same test network, same helper and engine; only the last hop is a cable.
# The device on the hotspot is a network namespace of its own that gets its address by DHCP.
# The APK must be built with -PHOTSPOT_TEST=true, or the helper would ask for Wi-Fi.
#
# usage: tether-emulator.sh <apk> <server-xray> <shizuku-apk> <static-busybox>
set -u
KEEP=$(dirname "$(realpath "$0")")/tether-keep.sh
APK=$(realpath "$1"); SERVER=$(realpath "$2"); SHIZUKU=$(realpath "$3"); BUSYBOX=$(realpath "$4")
PKG=${SMOKE_PKG:-my.tim3.ray}
U=11111111-2222-4333-8444-555555555555
PA=18801; WEB=18809; DIRECT=18810
IF=eth5
OUT=${SMOKE_OUT:-$PWD/tether-out}; mkdir -p "$OUT"
W=$(mktemp -d); cd "$W"; : > web.log; : > direct.log

# Two targets: "web" is reached only through the VPN server, "direct" only past it.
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
words = lambda n: [(n.get("text") or "").lower(), (n.get("content-desc") or "").lower()]
for fits in (lambda n: want in words(n), lambda n: any(want in w for w in words(n))):  # exact first
    for n in root.iter("node"):
        if fits(n):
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
helper_log(){ adb logcat -d -s TIM3Hotspot 2>/dev/null | tail -"${1:-12}" | cut -c1-260 | sed 's/^/    /'; }
helper_pid(){ adb shell pidof "$PKG:hotspot" 2>/dev/null | tr -d '\r' | awk '{print $1}'; }
helper_up(){ [ -n "$(helper_pid)" ]; }
tun_up(){ adb shell ip -o link 2>/dev/null | grep -qE "^[0-9]+: tun[0-9]+"; }
testtun_up(){ adb shell ip -o link 2>/dev/null | grep -qE "^[0-9]+: testtun[0-9]+"; }
hotspot_ip(){ adb shell ip -o -4 addr show dev $IF 2>/dev/null | awk '{print $4}'; }
hotspot_on(){ [ -n "$(hotspot_ip)" ]; }
open_screen(){ adb shell am start -W --activity-clear-task -n $PKG/com.v2ray.ang.ui.TetherActivity >/dev/null 2>&1; sleep 1; }

vpn_on(){
  local link enc; link="vless://$U@10.0.2.2:$PA?type=tcp&security=none&encryption=none#tether"
  enc=$(python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=''))" "$link")
  adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$enc&connect=1' $PKG" >/dev/null 2>&1
  wait_for 40 tun_up && sleep 3
}
vpn_off(){ adb shell am broadcast -a $PKG.action.service -p $PKG --ei key 4 >/dev/null 2>&1; wait_for 20 not tun_up; }

# ---- the device on the hotspot: a namespace with one end of the veth pair ----
NS=
cli(){ adb shell "/data/local/tmp/busybox nsenter --net=/proc/$NS/ns/net $*" 2>&1 | tr -d '\r'; }
plug(){
  adb shell "ip link del $IF 2>/dev/null; pkill -f 'sleep 99999'; true"
  adb shell "rm -f /data/local/tmp/ns.pid; unshare -n -- sh -c 'echo \$\$ > /data/local/tmp/ns.pid; exec sleep 99999' >/dev/null 2>&1 &"
  sleep 1; NS=$(adb shell cat /data/local/tmp/ns.pid | tr -d '\r')
  adb shell "ip link add $IF type veth peer name cli0 && ip link set cli0 netns $NS && ip link set $IF up"
  cli "ip link set lo up"; cli "ip link set cli0 up"
}
join(){ # DHCP, as a phone does when it joins
  cli "/data/local/tmp/busybox udhcpc -i cli0 -n -q -t 8 -T 2 -s /data/local/tmp/dhcp.sh" | tail -3 | sed 's/^/    dhcp: /'
  cli "ip -o -4 addr show dev cli0" | grep -q inet
}
get(){ cli "/data/local/tmp/busybox wget -q -T ${2:-10} -O - $1" | head -c 200; }
via_vpn(){ get "http://93.184.215.14/$1" >/dev/null; grep -qx "/$1" web.log; }
via_direct(){ get "http://10.0.2.2:$DIRECT/$1" 6 >/dev/null; grep -qx "/$1" direct.log; }
lookup(){ cli "/data/local/tmp/busybox nslookup example.org $(adb shell cat /data/local/tmp/dhcp-dns | tr -d '\r' | cut -d' ' -f1)"; }
leaks(){ # nothing of the device may get out by any road
  local n=$RANDOM; get "http://10.0.2.2:$DIRECT/leak$n" 4 >/dev/null; get "http://93.184.215.14/leak$n" 4 >/dev/null
  grep -q "leak$n" direct.log web.log; }

echo "emulator: Android $(adb shell getprop ro.build.version.release | tr -d '\r') API $(adb shell getprop ro.build.version.sdk | tr -d '\r') kernel $(adb shell uname -r | tr -d '\r')"
adb install -r "$APK" 2>&1 | tail -1
adb shell appops set $PKG ACTIVATE_VPN allow
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null
# Android 17 asks before an app may reach the local network, which is where the test's VPN server is
adb shell pm grant $PKG android.permission.ACCESS_LOCAL_NETWORK 2>/dev/null
adb install -r "$SHIZUKU" 2>&1 | tail -1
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

# Android runs its Ethernet service only on hardware that has Ethernet: say that this one does, then
# restart the framework so that it reads it.
adb root >/dev/null 2>&1; sleep 4; adb wait-for-device
F=$(adb shell "ls /vendor/etc/permissions/*core_hardware.xml /system/etc/permissions/*core_hardware.xml /vendor/etc/permissions/*.xml 2>/dev/null" | head -1 | tr -d '\r')
adb shell "sed 's#</permissions>#<feature name=\"android.hardware.ethernet\" /></permissions>#' $F > /data/local/tmp/features.xml; chcon \$(stat -c %C $F) /data/local/tmp/features.xml; chmod 644 /data/local/tmp/features.xml; mount -o bind /data/local/tmp/features.xml $F && grep -c hardware.ethernet $F"
adb shell "setprop sys.boot_completed 0; stop; sleep 2; start"
wait_for 180 sh -c "[ \"\$(adb shell getprop sys.boot_completed | tr -d '\r')\" = 1 ]"; sleep 10
adb shell input keyevent 82
adb shell appops set $PKG ACTIVATE_VPN allow   # the restart lost it on Android 14
echo "  ethernet feature: $(adb shell pm list features | grep -c hardware.ethernet); ethernet service: $(adb shell service check ethernet | tr -d '\r')"

# ---- Shizuku, as the shell user in the shell's own SELinux domain, as from adb. (Started straight from
# adb it runs as well, but ends when "adb root" restarts adb, and this test needs both.) ----
LIB=$(dirname "$(adb shell pm path moe.shizuku.privileged.api | head -1 | tr -d '\r' | sed 's/^package://')")/lib/x86_64/libshizuku.so
adb shell "su 2000 runcon u:r:shell:s0 sh -c $LIB" 2>&1 | tail -4 | sed 's/^/    /'
sleep 3
S=$(adb shell pidof shizuku_server | tr -d '\r')
echo "  shizuku: pid $S $(adb shell "grep -E '^(Uid|CapEff)' /proc/$S/status; cat /proc/$S/attr/current" | tr -d '\0' | tr -s '\t\r\n' ' ')"
adb shell setprop debug.tim3.tether.type 5
adb shell setenforce 1; echo "  SELinux: $(adb shell getenforce)"
echo "  before: $(adb shell ip -o -4 addr | awk '{print $2,$4}' | tr '\n' ';')"
adb shell dumpsys ethernet > "$OUT/ethernet-before.txt" 2>&1; head -30 "$OUT/ethernet-before.txt" | sed 's/^/    /'
plug; sleep 3
echo "  namespace pid: ${NS:-none}"
adb shell dumpsys ethernet > "$OUT/ethernet-after.txt" 2>&1

# ---- 1. first use: Shizuku's permission, asked and given on screen ----
adb shell am start -W -n $PKG/com.v2ray.ang.ui.HotspotActivity >/dev/null 2>&1; sleep 2; shot 1-hotspot-mode
tap "Hotspot without setup"; sleep 3; says "Set up (once)" || { tap "Hotspot without setup"; sleep 3; }; shot 1-first
check "Hotspot mode leads to the new screen, which offers the built-in setup" says "Set up (once)"
down(){ local i; for i in 1 2 3; do adb shell input swipe 160 560 160 120 300; sleep 0.6; done; }   # to the end of the screen
choose_shizuku(){ down; tap "Use Shizuku instead"; sleep 1; down
  tap "Shizuku app"; sleep 1; open_screen; }
choose_shizuku
check "the screen asks for Shizuku's permission" says "Allow TIM3Ray in Shizuku"
tap "Allow TIM3Ray in Shizuku"; sleep 3; shot 1-permission; echo "  dialog: $(screen | cut -c1-300)"
tap "Allow all the time" || tap "Allow"
sleep 2; open_screen
check "after Allow, the hint is gone" not says "Allow TIM3Ray in Shizuku"

# ---- 2. Full VPN ----
check "the VPN connects" vpn_on
shell_get(){ adb shell "su 2000 /data/local/tmp/busybox wget -q -T 6 -O /dev/null http://93.184.215.14/$1"; }
shell_get control >/dev/null 2>&1; check "the VPN itself works, before any hotspot" grep -qx /control web.log
open_screen
tap "Turn on hotspot"
check "Full VPN: the hotspot comes on" wait_for 60 says "Full VPN ·"
shot 2-vpn-on; helper_log 20
echo "  hotspot address: $(hotspot_ip); helper: pid $(helper_pid) uid $(adb shell stat -c %u /proc/$(helper_pid) 2>/dev/null | tr -d '\r')"
adb shell dumpsys tethering > "$OUT/tethering-vpn.txt" 2>&1; grep -iE "upstream|current" "$OUT/tethering-vpn.txt" | head -8 | sed 's/^/    /'
check "a device joins and gets an address" join
check "the screen counts it" wait_for 15 says "1 device"
check "Full VPN: the device's request goes through the VPN" wait_for 3 via_vpn vpn1
echo "  dns for the device: $(adb shell cat /data/local/tmp/dhcp-dns | tr -d '\r'); $(lookup | tr '\n' ' ')"
check "Full VPN: names resolve" sh -c "[ $(lookup | sed -n '/^Name/,$p' | grep -c '^Address') -ge 1 ]"
U1=$(cli "/system/bin/sh -c '(echo tim3; sleep 2) | /system/bin/nc -u -q 3 -W 5 93.184.215.14 9999'" | head -1)
check "Full VPN: UDP goes there and back ($U1)" [ "$U1" = "echo:tim3" ]
shot 2-vpn-device
[ $fail = 0 ] || { echo "HOTSPOT TEST: FAILED (stopped after the basic part)"; helper_log 40; adb shell dumpsys tethering | head -60; exit 1; }

# ---- 3. the VPN drops: the device must get nothing at all, then work again ----
vpn_off
open_screen
check "VPN off: the screen says it is waiting" wait_for 10 says "Waiting for the VPN"
shot 3-waiting
check "VPN off: nothing of the device gets out" not leaks
check "VPN off: the hotspot itself stays on" hotspot_on
vpn_on
check "VPN back: the device works again by itself" wait_for 5 via_vpn vpn2
open_screen; check "VPN back: the screen says so" wait_for 10 says "Full VPN ·"

# ---- 4. idle with a device connected: what it costs ----
ticks(){ adb shell cat /proc/$1/stat 2>/dev/null | sed 's/.*) //' | awk '{print $12+$13}'; }   # ended threads included
threads(){ adb shell "for t in /proc/$1/task/*; do echo \$(cat \$t/comm | tr ' ' '_') \$(grep ctxt \$t/status | tr -dc '0-9\n'); done" 2>/dev/null | tr -d '\r' | awk '{print $1, $2+$3}'; }
busiest(){ sort before.txt | awk 'NR==FNR{a[$1]+=$2;next}{b[$1]+=$2} END{for(k in b) if (b[k]-a[k]>0) print b[k]-a[k], k}' - <(sort after.txt) | sort -rn | head -8 | tr '\n' ';'; }
idle_cost(){ # label
  local h m d; h=$(helper_pid); m=$(adb shell pidof $PKG | tr -d '\r'); d=$(adb shell pidof $PKG:daemon | tr -d '\r')
  adb shell input keyevent HOME; adb shell input keyevent SLEEP; sleep 15
  local a1 a2 c1 c2; a1=$(ticks $h); threads $h > before.txt; c1=$(ticks $m); sleep 60
  a2=$(ticks $h); threads $h > after.txt; c2=$(ticks $m)
  echo "  idle 60 s ($1): helper CPU $(( (a2-a1)*10 )) ms, wake-ups by thread: $(busiest); app CPU $(( (c2-c1)*10 )) ms; helper memory $(adb shell dumpsys meminfo $h | awk '/TOTAL PSS/{print int($3/1024)}') MB"
  IDLE_CPU=$(( (a2-a1)*10 )); IDLE_APP=$(( (c2-c1)*10 ))
  adb shell "timeout 12 strace -f -tt -p $h" > "$OUT/strace-idle.txt" 2>&1
  echo "  12 s of system calls, idle: $(grep -E '^\[pid|^[0-9]+ ' "$OUT/strace-idle.txt" | grep -oE '[a-z_0-9]+\(' | sort | uniq -c | sort -rn | head -8 | tr -s ' ' | tr '\n' ';')"
  tail -25 "$OUT/strace-idle.txt" | cut -c1-170 | sed 's/^/    /'
  local locks alarms; locks=$(adb shell dumpsys power | sed -n '/Wake Locks/,/Suspend Blockers/p' | grep -ciE "$PKG|uid=2000"); alarms=$(adb shell dumpsys alarm | grep -cE "^ *(RTC|ELAPSED)[A-Z_]* #[0-9]+: Alarm\{[^}]*$PKG")
  echo "  wake locks=$locks alarms=$alarms"; IDLE_HELD=$((locks+alarms))
  adb shell input keyevent WAKEUP; adb shell wm dismiss-keyguard; sleep 2
}
idle_cost "Full VPN, one quiet device"
check "idle: the helper uses at most 100 ms CPU a minute" [ "$IDLE_CPU" -le 100 ]
check "idle: the app uses at most 200 ms CPU a minute" [ "$IDLE_APP" -le 200 ]
check "idle: no wake locks, no alarms" [ "$IDLE_HELD" = 0 ]
speed(){ # label url: 40 MB
  local h t0 t1 c0 c1 n; h=$(helper_pid); c0=$(ticks $h); t0=$(date +%s%N)
  n=$(cli "sh -c '/data/local/tmp/busybox wget -q -T 60 -O - \"$2?big=41943040\" | wc -c'" | tail -1); t1=$(date +%s%N); c1=$(ticks $h)
  echo "  speed ($1): $n bytes in $(( (t1-t0)/1000000 )) ms, helper CPU $(( (c1-c0)*10 )) ms"
  [ "$n" = 41943040 ]
}
check "Full VPN: a 40 MB download arrives whole" speed "Full VPN" http://93.184.215.14/

# ---- 5. off ----
off_clean(){ not hotspot_on && not helper_up && not testtun_up; }
open_screen; tap "Turn off"
check "off: hotspot, helper and test network are gone" wait_for 30 off_clean
check "off: the screen offers to turn it on" wait_for 5 says "Turn on hotspot"
check "off: the VPN is untouched" tun_up
notes(){ adb shell dumpsys notification --noredact | grep -oE "NotificationRecord\(.*pkg=$PKG .*id=2[23] " | grep -oE "id=2[23]" | sort -u | tr '\n' ' '; }
check "off: no hotspot notification left" [ -z "$(notes)" ]
check "off: no service left" not sh -c "adb shell dumpsys activity services $PKG | grep -q TetherService"

# ---- 6. Direct, while the VPN is on ----
tap "Direct"; sleep 1; tap "Turn on hotspot"
check "Direct: the hotspot comes on" wait_for 60 says "Direct ·"
helper_log 8
check "Direct: a device joins" join
check "Direct: its traffic goes past the VPN" wait_for 3 via_direct direct1
get "http://93.184.215.14/direct-not-vpn" 5 >/dev/null
check "Direct: nothing of it goes through the VPN" not grep -q direct-not-vpn web.log
check "Direct: a 40 MB download arrives whole" speed Direct http://10.0.2.2:$DIRECT/
shot 6-direct
vpn_off
via_direct direct2 || { echo "  the first request after the VPN went off got lost:"; helper_log 15; }
check "Direct: goes on when the VPN is off" wait_for 3 via_direct direct3

# ---- 7. endings that nobody asked for ----
adb shell kill -9 "$(helper_pid)"
check "helper killed: the hotspot is turned off" wait_for 40 not hotspot_on
open_screen; check "helper killed: the screen says why" wait_for 10 says "its helper stopped"
sleep 2; check "helper killed: nothing left running" wait_for 20 off_clean
check "helper killed: a notification says so ($(notes))" [ "$(notes)" = "id=23 " ]
tap "Turn on hotspot"; check "and it starts again" wait_for 60 says "Direct ·"
check "started again: only the running notification ($(notes))" [ "$(notes)" = "id=22 " ]
adb shell am force-stop $PKG
check "app killed: the helper turns everything off" wait_for 40 off_clean
open_screen; . "$KEEP"; K(){ adb shell kill -9 "$1"; }; P(){ adb shell "su 2000 sh -c '$*'"; }; settle(){ :; }
turn_on(){ tap "Turn on hotspot"; sleep 2; }; turn_off(){ tap "Turn off"; sleep 2; }
keep_checks
pick_stay; open_screen; turn_on; wait_for 60 says "Direct ·"; sleep 115; adb shell ip link del $IF
check "Keep on, but the phone turned it off: the screen points to the phone's timer" wait_for 30 says "turn off the phone's own hotspot timer too"
check "and a notification does too ($(notes))" [ "$(notes)" = "id=23 " ]; check "and the screen leads there" says "Open hotspot settings"; shot 7k-phone
plug; pick_off10
adb shell setprop debug.tim3.tether.idle 20000
open_screen; tap "Turn on hotspot"; wait_for 60 says "Direct ·"
check "no device: it turns itself off" wait_for 45 off_clean
check "no device: the screen says why" wait_for 5 says "no device was connected"
adb shell setprop debug.tim3.tether.idle 600000
tap "Turn on hotspot"; wait_for 60 says "Direct ·"
adb shell ip link del $IF
check "hotspot turned off outside the app: sharing ends" wait_for 30 not helper_up
check "hotspot turned off outside the app: the screen says why" wait_for 5 says "hotspot was turned off"
shot 7-end

# ---- 8. on and off again and again: every start must end up on our route, or not at all ----
plug; sleep 2; good=0; adb logcat -c
for i in $(seq 1 20); do
  open_screen; tap "Turn on hotspot" >/dev/null; wait_for 60 says "Direct ·" && good=$((good+1)); tap "Turn off" >/dev/null; wait_for 30 off_clean || echo "  round $i: not clean"
done
echo "  starts: $good of 20; second tries needed: $(adb logcat -d -s TIM3Hotspot | grep -c ' try [0-9]'); networks (number, ms, in time): $(adb logcat -d -s TIM3Hotspot | grep -oE 'number .*' | sed 's/number //; s/ in / /; s/ ms, in time=/ /' | tr '\r\n' ' ;')"
check "20 starts in a row all work" [ $good = 20 ]
open_screen; tap "Turn on hotspot"; tap "Turn off"
check "turned off while turning on: everything is off" wait_for 40 off_clean

# ---- 9. VPN for chosen apps only: a full-VPN hotspot still works ----
adb shell pm clear $PKG >/dev/null; adb shell appops set $PKG ACTIVATE_VPN allow; adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
adb shell pm grant $PKG android.permission.ACCESS_LOCAL_NETWORK 2>/dev/null
adb shell am start -W -n $PKG/com.v2ray.ang.ui.main.MainActivity >/dev/null 2>&1
wait_for 30 adb shell ls /data/data/$PKG/app_assets/geoip-only-cn-private.dat >/dev/null 2>&1; sleep 3   # the app unpacks its lists on first start
adb shell am start -W --activity-clear-task -n $PKG/com.v2ray.ang.ui.perappproxy.PerAppProxyActivity >/dev/null 2>&1; sleep 6
tap "Enable per-app" >/dev/null; python3 - > sw.txt <<'PY'
import re, xml.etree.ElementTree as ET
for n in ET.parse("ui.xml").getroot().iter("node"):
    if n.get("checkable") == "true":
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds"))); print((x1 + x2) // 2, (y1 + y2) // 2)
PY
adb shell input tap $(sed -n 1p sw.txt) </dev/null; sleep 1; adb shell input tap $(sed -n 3p sw.txt) </dev/null; sleep 1; shot 9-per-app
vpn_on
shell_get outside >/dev/null 2>&1
check "chosen apps only: the VPN is up" tun_up
check "chosen apps only: the shell is outside the VPN at first (so this case tests something)" not grep -q /outside web.log
open_screen; choose_shizuku; tap "Turn on hotspot"
check "chosen apps only: Full VPN comes on" wait_for 60 says "Full VPN ·"
join
check "chosen apps only: the device goes through the VPN" wait_for 4 via_vpn vpn9
tap "Turn off"; wait_for 30 off_clean

# ---- 10. Shizuku itself stops while the hotspot is on ----
open_screen; tap "Direct"; sleep 1; tap "Turn on hotspot"; wait_for 60 says "Direct ·"; join
adb shell 'kill -9 $(pidof shizuku_server)'; sleep 4
echo "  after Shizuku stopped: helper $(helper_up && echo running || echo gone), hotspot $(hotspot_on && echo on || echo off), screen: $(screen | cut -c1-200)"
check "Shizuku stopped: the hotspot goes off with it, nothing is left" wait_for 60 off_clean
check "Shizuku stopped: the screen says the helper stopped" wait_for 20 says "its helper stopped"
echo "  crashes: $(adb logcat -d -b crash | grep -c "$PKG")"
check "no crash" sh -c "[ $(adb logcat -d -b crash | grep -c "$PKG") = 0 ]"
[ $fail = 0 ] && echo "HOTSPOT TEST: PASSED" || { echo "HOTSPOT TEST: FAILED"; helper_log 60; }
exit $fail
