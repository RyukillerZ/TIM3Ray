#!/bin/bash
# End-to-end test of the BUILT-IN hotspot (no Shizuku app) with the real APK on an emulator, the way a user
# does it: the real setup with Android's six-digit code typed in the notification, then the hotspot with
# Wi-Fi off, USB debugging that goes on and off with it, and everything that can go wrong in between.
#
# Differences from a phone, both named by `debug.tim3.*` properties that only this build reads: the
# emulator has no Wi-Fi hotspot, so an Ethernet one is shared with a network namespace as the device; and
# adbd keeps port 5555, through which this test talks to the emulator.
#
# TIM3Ray really turns USB debugging off, which cuts this test off too. guard.sh runs outside adbd, notes
# what Android looked like at that moment, and lets the test back in.
#
# usage: tether-embedded.sh <apk> <server-xray> <static-busybox>
set -u
adb(){ timeout 120 "$(type -P adb)" "$@"; }   # an emulator that went away must not hold the test for ever
APK=$(realpath "$1"); SERVER=$(realpath "$2"); BUSYBOX=$(realpath "$3")
PKG=${SMOKE_PKG:-my.tim3.ray}
U=11111111-2222-4333-8444-555555555555
PA=18801; WEB=18809; DIRECT=18810
IF=eth5
LAB=$(dirname "$(realpath "$0")")/battery-lab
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
LOGLEVEL=info
cat > server.json <<J
{"log":{"loglevel":"$LOGLEVEL"},
 "inbounds":[{"listen":"0.0.0.0","port":$PA,"protocol":"vless","settings":{"clients":[{"id":"$U"}],"decryption":"none"},
   "sniffing":{"enabled":true,"destOverride":["http","tls"],"routeOnly":true},"streamSettings":{"network":"tcp","security":"none"}}],
 "outbounds":[{"tag":"web","protocol":"freedom","settings":{"redirect":"127.0.0.1:$WEB"}},
   {"tag":"udp","protocol":"freedom","settings":{"redirect":"127.0.0.1:19998"}},{"tag":"internet","protocol":"freedom"},{"tag":"push","protocol":"freedom","settings":{"redirect":"127.0.0.1:9100"}}],
 "routing":{"rules":[{"port":"9100","outboundTag":"push"},{"domain":["full:www.gstatic.com","full:www.google.com"],"outboundTag":"internet"},
   {"port":"53","outboundTag":"internet"},{"port":"443","outboundTag":"internet"},
   {"network":"udp","port":"9999","outboundTag":"udp"}]}}
J
"$SERVER" run -c server.json > server.log 2>&1 & PIDS="$PIDS $!"
cleanup(){ kill $PIDS 2>/dev/null; timeout 60 adb logcat -d > "$OUT/logcat.txt" 2>/dev/null; cp server.log web.log direct.log "$OUT"/ 2>/dev/null; }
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
seen(){ dump; python3 ui.py "$1" >/dev/null; }
elsewhere(){ dump; grep -q "node" ui.xml && ! grep -q "package=\"$PKG\"" ui.xml; }   # Android's settings, whose words our own screen repeats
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
helper_pid(){ r "pidof tim3_hotspot; pidof $PKG:hotspot" 2>/dev/null | tr -d '\r' | awk '{print $1; exit}'; }
helper_up(){ [ -n "$(helper_pid)" ]; }
tun_up(){ adb shell ip -o link 2>/dev/null | grep -qE "^[0-9]+: tun[0-9]+"; }
testtun_up(){ adb shell ip -o link 2>/dev/null | grep -qE "^[0-9]+: testtun[0-9]+"; }
hotspot_ip(){ adb shell ip -o -4 addr show dev $IF 2>/dev/null | awk '{print $4}'; }
hotspot_on(){ [ -n "$(hotspot_ip)" ]; }
open_screen(){ r "am start -W --activity-clear-task -n $PKG/com.v2ray.ang.ui.TetherActivity" >/dev/null 2>&1; sleep 1; }

r(){ adb shell "su 0 sh -c $(printf '%q' "$*")"; }   # as root; adbd itself runs as the shell user, as on a phone
# After adbd was away: until the emulator answers again.
back(){ local i; for i in $(seq 1 "${1:-60}"); do timeout 10 adb reconnect offline >/dev/null 2>&1
  [ $((i % 8)) = 0 ] && { timeout 10 adb kill-server; timeout 20 adb start-server; } >/dev/null 2>&1   # Android 11: only a new start finds it again
  [ "$(timeout 5 adb shell echo hi 2>/dev/null | tr -d '\r')" = hi ] && { sleep 1; return 0; }; sleep 1; done; echo "  the emulator does not answer"; return 1; }
G=/data/local/tmp/guard.log
notes(){ r "cat $G 2>/dev/null" | tr -d '\r' | sed 's/^/    guard: /'; }
note_new(){ r ": > $G"; }
noted(){ r "cat $G" 2>/dev/null | grep -qE "$1"; }
debugging_off_noted(){ noted "adbd gone: usb=0 wireless=0 helper=none"; }
tap_later(){ dump; local xy; xy=$(python3 ui.py "$1") || return 1; r "echo $xy > /data/local/tmp/guard.tap"; }

# Android 11 names the switch after its state
wireless_switch(){ if [ "${SDK:-0}" = 30 ]; then tap "Off"; else tap "Use wireless debugging"; fi; }
off_clean(){ not hotspot_on && not helper_up && not testtun_up; }
choose_direct(){ tap "Shares the phone's own internet"; sleep 1; }
turn_on(){ tap "Turn on hotspot"; sleep 2; back 60; }
turn_off(){ tap "Turn off"; sleep 6; back 60; }

. "$(dirname "$LAB")/tether-keep.sh"; K(){ r "kill -9 $1"; }; P(){ adb shell "$*"; }; settle(){ back 60; }
vpn_on(){
  local link enc; link="vless://$U@10.0.2.2:$PA?type=tcp&security=none&encryption=none#tether"
  enc=$(python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=''))" "$link")
  adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$enc&connect=1' $PKG" >/dev/null 2>&1
  wait_for 40 tun_up && sleep 3
}
# before Android 13 the app's receiver is closed to the shell user, but not to root
vpn_off(){ local b="am broadcast -a $PKG.action.service -p $PKG --ei key 4"
  if [ "${SDK:-33}" -lt 33 ]; then r "$b" >/dev/null 2>&1; else adb shell "$b" >/dev/null 2>&1; fi
  wait_for 20 not tun_up || { echo "FAIL the test could not turn the VPN off"; fail=1; }; }

# A choice further down the hotspot screen
reach(){ local i; for i in 1 2 3 4 5 6; do seen "$1" && break; adb shell input swipe 160 480 160 260 300; sleep 1; done; tap "$1"; sleep 1; }
developer(){ adb shell settings get global development_settings_enabled | tr -d '\r'; }
# What leaves the phone for a device whose own packets start with TTL $1 (Windows 128, phones 64). Plain
# Android tethering sends them on one lower; TIM3Ray opens the connection itself, so they start at 64.
ttl_sent(){ local i
  cli "sh -c 'echo $1 > /proc/sys/net/ipv4/ip_default_ttl'"
  for i in eth0 wlan0 $IF; do r "rm -f /data/local/tmp/ttl.$i; setsid timeout 12 tcpdump -i $i -c 30 -v -n dst host 10.0.2.2 and '(tcp port $DIRECT or udp port 9999)' >/data/local/tmp/ttl.$i 2>/dev/null &" >/dev/null 2>&1; done
  sleep 3; get "http://10.0.2.2:$DIRECT/ttl$1" 6 >/dev/null
  printf "echo tim3 | /system/bin/nc -u -q 1 -W 2 10.0.2.2 9999\n" > udp2.sh; adb push udp2.sh /data/local/tmp/udp2.sh >/dev/null; cli "/system/bin/sh /data/local/tmp/udp2.sh" >/dev/null
  sleep 10
  local own out; own=$(r "cat /data/local/tmp/ttl.$IF" | grep -oE "ttl [0-9]+" | sort | uniq -c | xargs); out=$(r "cat /data/local/tmp/ttl.eth0 /data/local/tmp/ttl.wlan0" | grep -oE "ttl [0-9]+" | sort | uniq -c | xargs)
  echo "  device sends [$own], the phone sends [$out]"
  cli "sh -c 'echo 64 > /proc/sys/net/ipv4/ip_default_ttl'"
  echo "$own" | grep -qE "^[0-9]+ ttl $1\$" && echo "$out" | grep -qE "^[0-9]+ ttl 64\$"; }

NS=
cli(){ r "/data/local/tmp/busybox nsenter --net=/proc/$NS/ns/net $*" 2>&1 | tr -d '\r'; }
plug(){ # the holder leaves adbd's group, or it would end with adbd
  r "ip link del $IF 2>/dev/null; pkill -f 'sleep 99999'; rm -f /data/local/tmp/ns.pid; true"
  r "setsid unshare -n sh -c 'for g in /acct /dev/cg2_bpf /sys/fs/cgroup; do echo \$\$ > \$g/cgroup.procs; done; echo \$\$ > /data/local/tmp/ns.pid; exec sleep 99999' >/dev/null 2>&1 &"
  sleep 1; NS=$(r "cat /data/local/tmp/ns.pid" | tr -d '\r')
  r "ip link add $IF type veth peer name cli0 && ip link set cli0 netns $NS && ip link set $IF up"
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

if [ -z "${SECURE:-}" ]; then
adb root >/dev/null 2>&1; sleep 4; adb wait-for-device
F=$(adb shell "ls /vendor/etc/permissions/*core_hardware.xml /system/etc/permissions/*core_hardware.xml /vendor/etc/permissions/*.xml 2>/dev/null" | head -1 | tr -d '\r')
adb shell "sed 's#</permissions>#<feature name=\"android.hardware.ethernet\" /></permissions>#' $F > /data/local/tmp/features.xml; chcon \$(stat -c %C $F) /data/local/tmp/features.xml; chmod 644 /data/local/tmp/features.xml; mount -o bind /data/local/tmp/features.xml $F && grep -c hardware.ethernet $F"
OLD=; [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" -lt 33 ] && OLD=1
# Older emulators have their mobile data on eth0, and Android would share that as the "Ethernet hotspot":
# under another name while Android starts it is not taken for one.
[ -n "$OLD" ] && UPLINK=$(adb shell ip -o -4 addr show dev eth0 | awk '{print $4}')
adb shell "setprop sys.boot_completed 0; stop; sleep 2; ${OLD:+ip link set eth0 down; ip link set eth0 name rad0;} start"
wait_for 180 sh -c "[ \"\$(adb shell getprop sys.boot_completed | tr -d '\r')\" = 1 ]"; sleep 10
if [ -n "$OLD" ]; then
  adb shell "ip link set rad0 name eth0; ip link set eth0 up; ${UPLINK:+ip addr add $UPLINK dev eth0;} svc data disable; sleep 3; svc data enable"; sleep 6
  echo "  mobile data back on: $(adb shell ip -o -4 addr show dev eth0 | awk '{print $4}'), $(adb shell dumpsys connectivity | grep -c 'MOBILE.*CONNECTED')"
fi
adb shell input keyevent 82
adb shell appops set $PKG ACTIVATE_VPN allow
adb shell setprop debug.tim3.tether.type 5     # an Ethernet hotspot
fi
adb shell setprop debug.tim3.adb.port 5555     # the port this test comes in by
# Android 11's emulator never opens an adb port, and loses this test's own way in when asked to. Port 0 is refused
# without that, so TIM3Ray goes on as on a phone without the port: over Wi-Fi, each time.
NOPORT=; [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 30 ] && { NOPORT=1; adb shell setprop debug.tim3.adb.port 0; echo "  no adb port on this emulator: the hotspot is started over Wi-Fi"; }
if [ -z "${SECURE:-}" ]; then
adb shell setenforce 1; echo "  SELinux: $(adb shell getenforce)"
cat > guard.sh <<'SH'
#!/system/bin/sh
for g in /acct /dev/cg2_bpf /sys/fs/cgroup; do echo $$ > $g/cgroup.procs; done 2>/dev/null   # Android 11 has the first two
T=/data/local/tmp; L=$T/guard.log
k(){ echo "guard: $*" > /dev/kmsg; }   # readable while adb is away
k "up in $(cat /proc/$$/cgroup | tr '\n' ' ')"; n=0
while :; do
  sleep 1
  pidof adbd >/dev/null && { n=0; continue; }
  k "adbd is away, usb=$(settings get global adb_enabled) svc=$(getprop init.svc.adbd) port=$(getprop service.adb.tcp.port) usbconfig=$(getprop sys.usb.config)"
  usb=$(settings get global adb_enabled)
  [ "$usb" = 0 ] || continue          # only a restart of adbd
  echo "adbd gone: usb=$usb wireless=$(settings get global adb_wifi_enabled) helper=$(pidof tim3_hotspot || echo none) hotspot=[$(ip -o -4 addr show dev eth5 2>/dev/null | awk '{print $4}')]" >> $L
  # what a user does next, while debugging is off: tap a button of the app
  if [ -f $T/guard.tap ]; then sleep 2; input tap $(cat $T/guard.tap); rm -f $T/guard.tap; echo "tapped" >> $L; cat $T/guard.next > $T/guard.wait 2>/dev/null || echo 60 > $T/guard.wait; rm -f $T/guard.next; fi
  wait=3; [ -f $T/guard.wait ] && wait=$(cat $T/guard.wait); rm -f $T/guard.wait
  n=0; while [ $n -lt $wait ] && ! pidof adbd >/dev/null; do sleep 1; n=$((n+1)); done
  if [ $n -lt $wait ]; then echo "adbd back by the app after $n s" >> $L
  else settings put global adb_enabled 1; echo "adbd back by the test" >> $L; sleep 3; k "turned on: adbd=$(pidof adbd) svc=$(getprop init.svc.adbd) port=$(getprop service.adb.tcp.port) usbconfig=$(getprop sys.usb.config)"; fi
done
SH
adb push guard.sh /data/local/tmp/guard.sh >/dev/null
adb unroot >/dev/null 2>&1; sleep 4; back 60
echo "  adbd runs as: $(adb shell id -u | tr -d '\r'); root through su: $(r id -u | tr -d '\r')"
r "setsid sh /data/local/tmp/guard.sh >/dev/null 2>&1 &"
plug; sleep 2; echo "  namespace pid: ${NS:-none}"
else echo "  a phone's kind of Android: $(adb shell getprop ro.build.type), adb keys checked: $(adb shell getprop ro.adb.secure), root: none"; adb shell input keyevent 82; fi

if [ -n "$NOPORT" ]; then
  # Android 11's emulator does not find its adbd again once that was ended. From here on `adb` is a root shell
  # over the emulator's network instead, so the phone's own adbd is TIM3Ray's alone.
  adb emu redir add tcp:17777:7777 | tail -1; adb shell "su 0 sh -c 'setsid /data/local/tmp/busybox nc -ll -p 7777 -e /system/bin/sh </dev/null >/dev/null 2>&1 &'"; sleep 2
  mkdir -p "$W/bin"; cat > "$W/bin/adb" <<SH
#!/bin/bash
go(){ timeout 100 $BUSYBOX nc 127.0.0.1 17777; }
c=\$1; shift
case "\$c" in
  shell|exec-out) printf '%s\\n' "\$*" | go;;
  logcat) printf 'logcat %s\\n' "\$*" | go;;
  push) { echo "base64 -d > \$2 <<'EOF'"; base64 "\$1"; echo EOF; } | go; echo pushed;;
  *) true;;
esac
SH
  chmod +x "$W/bin/adb"; export PATH="$W/bin:$PATH"; hash -r
  echo "  control without adb: $(adb shell id)"; adb shell id | grep -q uid=0 || { echo "EMBEDDED TEST: FAILED (no control line)"; exit 1; }
  adb shell "for g in /acct /dev/cg2_bpf; do echo \$PPID > \$g/cgroup.procs; done"
fi

# ---- 1. the setup, as a user does it ----
adb shell svc wifi enable; wait_for 40 sh -c "adb shell cmd wifi status | grep -q 'connected to'"; adb shell cmd wifi status | head -2 | sed 's/^/  /'
adb shell am start -W -n $PKG/com.v2ray.ang.ui.main.MainActivity >/dev/null 2>&1; sleep 6; adb shell input keyevent HOME; sleep 1
if [ -z "${SECURE:-}" ]; then note_new; open_screen; else
  adb shell input keyevent WAKEUP; adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 3
  tap "Hotspot"; sleep 2   # its tile on Home opens the Hotspot tab while it is not set up
fi
check "a new install offers the setup" says "Set up (once)"
shot 0-setup
dump; BUTTON=$(python3 ui.py "Set up (once)")
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
top(){ adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity" | tr -d '\r'; }
if [ "$SDK" -lt 37 ]; then adb shell settings put global development_settings_enabled 0   # as on a new phone
else adb shell settings put global development_settings_enabled 1; echo "  the user has Developer options on; Android 17 hides that from apps"; fi
tap "Set up (once)"; sleep 3; seen "Allow TIM3Ray to send you notifications" && { echo "  Android asks about notifications: Allow"; tap "Allow"; sleep 2; }
wait_for 15 elsewhere; sleep 2
dev_on(){ [ "$(adb shell settings get global development_settings_enabled | tr -d '\r')" = 1 ]; }
if [ "$SDK" -ge 37 ]; then check "Developer options on: Set up opens them, not About phone" sh -c "echo '$(top)' | grep -q Development"
else # Developer options as a user turns them on
  # its clock never rests, so uiautomator cannot read this screen: Build number is the last line
  for i in 1 2 3 4 5 6 7 8; do adb shell input swipe 160 560 160 120 200; sleep 0.5; done; sleep 1; shot 1-about
  for i in 1 2 3 4 5 6 7 8; do adb shell input tap 100 580; sleep 0.3; done; sleep 1
  check "TIM3Ray leads to About phone, where Developer options are turned on" dev_on
  adb shell input keyevent BACK; sleep 1; shot 1-first; check "the way to About phone stays on the screen" says "Open About phone"; seen "Set up (once)" || { adb shell input keyevent BACK; sleep 1; }
  tap "Set up (once)"; wait_for 15 elsewhere; sleep 2
fi
shot 1-settings; CODE=
# Android 17.2 asks once more, on any network
confirm(){ sleep 1; seen "Allow wireless debugging?" && { tap "OK"; sleep 2; }; true; }
code_dialog(){ # Wireless debugging on, then Android's pairing dialog
  wait_for 10 elsewhere || return 1
  python3 ui.py "Pair device with pairing code" >/dev/null || { local k
    for k in $(seq 1 25); do seen "Wireless debugging" && break; adb shell input swipe 160 520 160 200 400; sleep 1; done
    adb shell input swipe 160 420 160 340 300; sleep 1; tap "Wireless debugging"; sleep 2; }
  local t; for t in 1 2 3; do   # a slow emulator shows Android's question late, and the switch goes back
    dump; python3 ui.py "Pair device with pairing code" >/dev/null && break
    wireless_switch || tap "wireless debugging"; confirm; dump
    python3 ui.py "Always allow on this network" >/dev/null && tap "Always allow on this network"
    dump; python3 ui.py "Allow" >/dev/null && { X=$(python3 - <<'PY'
import re, xml.etree.ElementTree as ET
for n in ET.parse("ui.xml").getroot().iter("node"):
    if n.get("text") == "Allow":
        a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds"))); print((a + c) // 2, (b + d) // 2); break
PY
); [ -n "$X" ] && adb shell input tap $X; sleep 2; }
    sleep $((t * 2))
  done
  local i; for i in 1 2 3; do seen "Pair device with pairing code" && break; adb shell input swipe 160 520 160 220 400; sleep 1; done
  tap "Pair device with pairing code" || return 1; sleep 2; dump
  CODE=$(grep -oE 'text="[0-9]{6}"' ui.xml | head -1 | tr -dc 0-9); [ ${#CODE} = 6 ]
}
check "Android's pairing dialog shows a code" code_dialog || true
[ -n "$CODE" ] || { echo "EMBEDDED TEST: FAILED (no pairing dialog)"; shot 2-dialog; exit 1; }
shot 2-dialog
type_code(){ adb shell cmd statusbar expand-notifications; sleep 2
  # below another notification ours is folded, as for any user
  seen "Enter code" || { XY=$(python3 - <<'PY'
import re, xml.etree.ElementTree as ET
mid = lambda n: [(a + b) // 2 for a, b in zip(*[iter([int(v) for v in re.findall(r"\d+", n.get("bounds"))][i] for i in (0, 2, 1, 3))] * 2)]
nodes = list(ET.parse("ui.xml").getroot().iter("node"))
ours = [mid(n) for n in nodes if (n.get("text") or "").startswith("TIM3Ray hotspot setup")]
folds = [mid(n) for n in nodes if (n.get("content-desc") or "") == "Expand"]
if ours and folds: print(*min(folds, key=lambda f: abs(f[1] - ours[0][1])))
PY
); echo "  unfolding the notification at ${XY:-?}"; [ -n "$XY" ] && adb shell input tap $XY; sleep 1; }
  tap "Enter code" || return 1; sleep 1
  adb shell input text "$1"; sleep 1; shot "$2"; adb shell "input keyevent 66; cmd statusbar collapse"; sleep 1; }
wrong_told(){ adb shell dumpsys notification --noredact 2>/dev/null | grep -q "That code did not work"; }
notified(){ adb shell dumpsys notification --noredact 2>/dev/null | grep -q "Type the six digits"; }
check "the notification asks for the code" wait_for 20 notified
FIRST=$CODE; type_code 000000 3-wrong
check "a wrong code is told, and the setup goes on" wait_for 20 wrong_told
read_code(){ dump; local c; c=$(grep -oE 'text="[0-9]{6}"' ui.xml | head -1 | tr -dc 0-9); [ ${#c} = 6 ] && CODE=$c; }
if read_code; then echo "  Android's dialog is still open, with the code $([ "$CODE" = "$FIRST" ] && echo unchanged || echo changed)"
else tap "OK"; sleep 2; check "a new dialog shows a new code" code_dialog; wait_for 20 notified; fi
type_code "$CODE" 4-code

# ---- on a phone's kind of Android: no root, and adbd checks keys. The test only has the screen's glass left. ----
if [ -n "${SECURE:-}" ]; then
  gone(){ ! timeout 6 adb shell echo hi >/dev/null 2>&1; }
  glass(){ adb emu event mouse $1 $2 0 1 >/dev/null; sleep 0.2; adb emu event mouse $1 $2 0 0 >/dev/null; }
  key_back(){ glass 28 52; sleep 2; }   # the arrow at the top of Android's settings
  photo(){ adb emu screenrecord screenshot "$OUT/$1.png" >/dev/null 2>&1; }
  left_on(){ timeout 10 adb shell dumpsys notification --noredact 2>/dev/null | grep -q "USB debugging stays on until then"; }
  for k in $(seq 1 60); do gone && break; left_on && break; sleep 1; done
  timeout 6 adb logcat -d 2>/dev/null | grep -E "could not set|paired, prepared" | tail -5 | cut -c1-240 | sed 's/^/    app: /'
  if left_on; then
    echo "INFO this Android lets no app turn USB debugging on"
    adb shell cmd statusbar collapse; for k in 1 2 3 4; do seen "Turn on hotspot" && break; adb shell input keyevent BACK; sleep 2; done
    check "refused by Android: the screen offers to keep USB debugging on" says "Keep USB debugging on"; shot 5-refused
    dump; BUTTON=$(python3 ui.py "Turn on hotspot"); tap "Turn on hotspot"
    ran(){ adb shell ps -A -o USER,NAME 2>/dev/null | grep -q "shell *tim3_hotspot" || adb logcat -d -s TIM3Hotspot | grep -q "handover to .* accepted=true"; }
    check "refused by Android: right after the setup one tap starts the helper" wait_for 40 ran
    adb logcat -d -s TIM3Hotspot | tail -8 | cut -c1-240 | sed 's/^/    /'
    check "no crash" [ "$(adb logcat -d -b crash | grep -c "$PKG")" = 0 ]
    [ $fail = 0 ] && echo "EMBEDDED TEST: PASSED (no root, keys checked, Android refuses)" || echo "EMBEDDED TEST: FAILED"; exit $fail
  fi
  check "after the setup debugging is off: adb itself is gone" wait_for 60 gone; sleep 5; gone && echo "  still gone 5 s later"
  photo 5-off; sleep 20; key_back;   # the notification on top has to go first
  photo 5-back1; key_back; photo 5-back2   # Wireless debugging, Developer options, TIM3Ray
  T0=$(date +%s); glass $BUTTON; sleep 3; photo 6-tapped
  check "one tap on the hotspot: TIM3Ray turns USB debugging on by itself" back 90
  echo "  back after $(( $(date +%s) - T0 )) s; usb=$(adb shell settings get global adb_enabled) wireless=$(adb shell settings get global adb_wifi_enabled) port=$(adb shell getprop service.adb.tcp.port)"
  helper_seen(){ adb shell ps -A -o USER,NAME 2>/dev/null | grep -q "shell *tim3_hotspot" || adb logcat -d -s TIM3Hotspot | grep -q "handover to .* accepted=true"; }
  check "its key is accepted by adbd and the helper runs as the shell user" wait_for 40 helper_seen
  adb logcat -d -s TIM3Hotspot | tail -15 | cut -c1-240 | sed 's/^/    /'; screen | cut -c1-300; echo; shot 7-end
  check "no crash" [ "$(adb logcat -d -b crash | grep -c "$PKG")" = 0 ]
  [ $fail = 0 ] && echo "EMBEDDED TEST: PASSED (no root, keys checked)" || echo "EMBEDDED TEST: FAILED"; exit $fail
fi
sleep 10; back 60; adb shell cmd statusbar collapse   # adbd went before the test could close it
paired(){ adb shell dumpsys package $PKG | grep -q "WRITE_SECURE_SETTINGS: granted=true"; }
check "the right code: TIM3Ray may switch debugging" wait_for 40 paired
wait_for 40 debugging_off_noted; notes
check "after the setup USB and wireless debugging are off (a bank app would run)" debugging_off_noted
[ $fail = 0 ] || { echo "EMBEDDED TEST: FAILED (stopped after the setup)"; shot 4-end; adb logcat -d | grep -E "tim3-embedded|hiddenapi.*tim3|AdbDebugging|adbd +: |NoSuch|Exception" | grep -v PackageConfig | tail -40 | cut -c1-240 | sed 's/^/    /'; exit 1; }
[ -n "$NOPORT" ] || check "adbd keeps a port for later" [ "$(adb shell getprop service.adb.tcp.port | tr -d '\r')" = 5555 ]
adb logcat -d | grep -E "GoLog|v2ray.ang" | grep -iE "tim3-embedded|starter" | tail -8 | cut -c1-240 | sed 's/^/    app: /'

# only now: both would change what the setup meets
if [ -n "${MUX:-}" ]; then . "$LAB/mux.sh"; mux_prepare || exit 1; fi
if [ -n "${BATTERY:-}" ]; then for g in com.google.android.gms com.android.vending com.google.android.googlequicksearchbox; do adb shell pm disable-user --user 0 $g >/dev/null 2>&1; done; fi

# ---- 2. the hotspot, now without any Wi-Fi ----
[ -n "$NOPORT" ] || adb shell svc wifi disable; sleep 3
check "the VPN connects" vpn_on
open_screen
SYS0=$(system_pid)
check "the screen is ready to turn on" says "Turn on hotspot"; [ $fail = 0 ] || { echo "EMBEDDED TEST: FAILED (screen)"; shot 5-ready; exit 1; }
shot 5-ready
T0=$(date +%s); turn_on
check "$([ -n "$NOPORT" ] && echo "on Wi-Fi" || echo "Wi-Fi off"): the helper process appears" wait_for 40 helper_up
echo "  helper: pid $(helper_pid) uid $(r "stat -c %u /proc/$(helper_pid)" 2>/dev/null | tr -d '\r')"
check "Full VPN: the hotspot comes on" wait_for 60 says "Full VPN ·"
echo "  on after $(( $(date +%s) - T0 )) s"
shot 6-vpn-on; helper_log 20
check "a device joins and gets an address" join
check "the screen counts it" wait_for 15 says "1 device"
check "Full VPN: the device's request goes through the VPN" wait_for 3 via_vpn vpn1
udp(){ printf "(echo tim3; sleep 2) | /system/bin/nc -u -q 3 -W 5 93.184.215.14 9999\n" > udp.sh; adb push udp.sh /data/local/tmp/udp.sh >/dev/null; cli "/system/bin/sh /data/local/tmp/udp.sh" | head -1; }
U1=$(udp); check "Full VPN: UDP goes there and back ($U1)" [ "$U1" = "echo:tim3" ]
[ $fail = 0 ] || { echo "EMBEDDED TEST: FAILED (stopped after the first part)"; notes; helper_log 60; why; adb shell dumpsys tethering | head -40; exit 1; }

# ---- 3. the VPN drops: no leak, then recovery ----
vpn_off; open_screen
check "VPN off: the screen says it is waiting" wait_for 10 says "Waiting for the VPN"
check "VPN off: nothing of the device gets out" not leaks
check "VPN off: the hotspot itself stays on" hotspot_on
vpn_on
check "VPN back: the device works again" wait_for 5 via_vpn vpn2

# Battery saver changed while a device is joined: the VPN comes back, and the hotspot with it
go_home(){ r "am start -W -n $PKG/com.v2ray.ang.ui.main.MainActivity" >/dev/null 2>&1; sleep 3; seen "Block ads" || { tap "Home"; sleep 1; }; }
shared(){ grep -c "common/mux: received request" server.log; }
if [ -z "${MUX:-}${BATTERY:-}" ] && { go_home; seen "Battery saver"; }; then
  # a web request, not all traffic: VLESS has always carried UDP such as the test's echo the shared way (XUDP)
  N=$(shared); via_vpn saver0; check "Battery saver off: a request has its own connection" [ "$(shared)" = "$N" ]
  tap "Battery saver"; sleep 1; tap "Turn on"; sleep 6; wait_for 40 tun_up; sleep 3
  check "Battery saver turned on: the hotspot stays on" hotspot_on
  check "Battery saver on: the device works again" wait_for 8 via_vpn saver1
  check "Battery saver on: its request went over a shared connection" [ "$(shared)" -gt 0 ]
  US=$(udp); check "Battery saver on: UDP goes there and back ($US)" [ "$US" = "echo:tim3" ]
  go_home; tap "Battery saver"; sleep 6; wait_for 40 tun_up; sleep 3
  check "Battery saver turned off: the device works again" wait_for 8 via_vpn saver2
  check "Battery saver off: the hotspot stayed on" hotspot_on
  N=$(shared); via_vpn saver3; check "Battery saver off: nothing is shared any more" [ "$(shared)" = "$N" ]
  open_screen
fi
[ -n "${MUX:-}" ] && check "the device's connections are shared too (mux $MUX)" grep -q "common/mux: received request" server.log
if [ -n "${BATTERY:-}" ]; then . "$LAB/hotspot.sh"; exit $fail; fi

# ---- 4. idle battery cost (the top goal) ----
ticks(){ r "cat /proc/$1/stat" 2>/dev/null | sed 's/.*) //' | awk '{print $12+$13}'; }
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

# ---- 5. throughput ----
speed(){ local h t0 t1 c0 c1 n; h=$(helper_pid); c0=$(ticks $h); t0=$(date +%s%N)
  n=$(cli "sh -c '/data/local/tmp/busybox wget -q -T 60 -O - \"$2?big=41943040\" | wc -c'" | tail -1); t1=$(date +%s%N); c1=$(ticks $h)
  echo "  speed ($1): $n bytes in $(( (t1-t0)/1000000 )) ms, helper CPU $(( (c1-c0)*10 )) ms"; [ "$n" = 41943040 ]; }
check "Full VPN: a 40 MB download arrives whole" speed "Full VPN" http://93.184.215.14/

if [ -n "$NOPORT" ]; then # without the parts about the port
  turned_off(){ tap "Turn off"; wait_for 40 off_clean || left; }
  left(){ echo "  left: hotspot=[$(hotspot_ip)] helper=[$(helper_pid)] $(adb shell ip -o link | grep -oE 'testtun[0-9]+.*state [A-Z]+' | tr '\n' ' ')"; adb shell "dumpsys tethering | grep -E 'eth5|Tethered|state' | head -12; dumpsys connectivity | grep -c testtun; for p in /proc/[0-9]*; do ls -l \$p/fd 2>/dev/null | grep -q '/dev/tun' && echo tun held by \$(cat \$p/cmdline | tr '\\0' ' '); done" | sed 's/^/    /'; return 1; }
  open_screen; note_new; check "off: hotspot, helper and test network are gone" turned_off
  check "off: USB debugging went off, after the helper had left" wait_for 20 debugging_off_noted
  check "off: the VPN is untouched" tun_up
  open_screen; turn_on; check "on again" wait_for 60 says "Full VPN ·"; join >/dev/null; check "and it carries the device" wait_for 5 via_vpn vpn3
  open_screen; turned_off; choose_direct; turn_on
  check "Direct: the hotspot comes on" wait_for 60 says "Direct ·"
  check "Direct: a device joins" join
  check "Direct: its traffic goes past the VPN" wait_for 5 via_direct direct1
  check "Direct: nothing of it goes through the VPN" not grep -q direct1 web.log
  check "Direct: a computer's traffic (TTL 128) leaves with the phone's TTL 64" ttl_sent 128
  check "Direct: another phone's traffic (TTL 64) leaves with 64, not 63" ttl_sent 64
  vpn_off; check "Direct: goes on when the VPN is off" wait_for 5 via_direct direct2
  open_screen; turned_off; keep_checks; turn_on; wait_for 60 says "Direct ·"
  r "kill -9 $(helper_pid)"; check "helper killed: the hotspot is turned off" wait_for 60 not hotspot_on; wait_for 30 off_clean
  open_screen; turn_on; check "and it starts again" wait_for 60 says "Direct ·"
  note_new; adb shell am force-stop $PKG; check "app killed: the hotspot and the helper are gone" wait_for 40 off_clean || left
  check "app killed: debugging went off too" wait_for 20 debugging_off_noted
  check "Android itself never restarted" [ "$SYS0" = "$(system_pid)" ]
  check "no crash" sh -c "[ $(adb logcat -d -b crash | grep -c "$PKG") = 0 ]"
  helper_log 60 | grep -E "sharing|ended|try"
  [ $fail = 0 ] && echo "EMBEDDED TEST: PASSED (Android 11's part)" || { echo "EMBEDDED TEST: FAILED"; helper_log 60; }; exit $fail
fi

# ---- 6. off is clean, and debugging goes with it; on again brings it back ----
open_screen; note_new; turn_off
check "off: hotspot, helper and test network are gone" wait_for 30 off_clean
check "off: USB debugging went off, after the helper had left" debugging_off_noted
check "off: the VPN is untouched" tun_up
check "off: no service left" not sh -c "adb shell dumpsys activity services $PKG | grep -q TetherService"
sleep 1; shot 7-off
tap_later "Turn on hotspot"; note_new
# debugging is on again for this test only: turn it off from outside, then the guard taps the button
r "setsid sh -c 'sleep 2; settings put global adb_enabled 0' >/dev/null 2>&1 &"; sleep 12; back 90
check "debugging off, one tap: TIM3Ray turns it on by itself" noted "back by the app"
check "and the hotspot comes on" wait_for 60 says "Full VPN ·"
notes

# ---- 7. debugging turned off by hand while the hotspot is on: no hotspot without the VPN ----
join; note_new; r "echo 45 > /data/local/tmp/guard.wait"
T0=$(date +%s); r "setsid sh -c 'sleep 2; settings put global adb_enabled 0' >/dev/null 2>&1 &"; sleep 8; back 90
check "debugging turned off by hand: the hotspot is turned off" wait_for 40 not hotspot_on
echo "  off after about $(( $(date +%s) - T0 )) s"; sleep 6; back 30; notes
check "and nothing is left running" wait_for 20 off_clean
check "the screen says why" says "Hotspot turned off"

# ---- 8. Direct ----
choose_direct; turn_on
check "Direct: the hotspot comes on" wait_for 60 says "Direct ·"
check "Direct: a device joins" join
check "Direct: its traffic goes past the VPN" wait_for 3 via_direct direct1
get "http://93.184.215.14/direct-not-vpn" 5 >/dev/null
check "Direct: nothing of it goes through the VPN" not grep -q direct-not-vpn web.log
check "Direct: a computer's traffic (TTL 128) leaves with the phone's TTL 64" ttl_sent 128
check "Direct: another phone's traffic (TTL 64) leaves with 64, not 63" ttl_sent 64
vpn_off
check "Direct: goes on when the VPN is off" wait_for 3 via_direct direct2

# ---- 8b. an Android that lets no app turn USB debugging on: the user does, the rest stays automatic ----
open_screen; note_new; turn_off; wait_for 30 off_clean
check "off, as it comes: Developer options stay on" [ "$(developer)" = 1 ]
# the other choice: Developer options go off too, at once and with every hotspot
open_screen; reach "USB debugging and Developer options"; shot 8a-both
check "both chosen: Developer options are off at once" wait_for 5 sh -c '[ "$(adb shell settings get global development_settings_enabled | tr -d "\r")" = 0 ]'
open_screen; turn_on; check "both: the hotspot still starts with one tap" wait_for 60 says "Direct ·"
join >/dev/null; check "both: its traffic flows" wait_for 5 via_direct both1
open_screen; note_new; turn_off; wait_for 30 off_clean
check "both: USB debugging went off with it" wait_for 10 debugging_off_noted
check "both: and Developer options are off" [ "$(developer)" = 0 ]
adb shell setprop debug.tim3.adb.refused 1
open_screen; tap_later "Turn on hotspot"; note_new; r "echo 25 > /data/local/tmp/guard.next"
r "setsid sh -c 'sleep 2; settings put global adb_enabled 0' >/dev/null 2>&1 &"; sleep 12; back 90; sleep 4   # the guard is the user's hand here
check "refused: TIM3Ray says that USB debugging is the user's to turn on" says "Android wants you to turn on USB debugging yourself"
check "refused: and offers to keep it on" says "Keep USB debugging on"; shot 8b-refused
tap "Turn on USB debugging"; sleep 3
check "refused: one tap opens Developer options" sh -c "echo '$(top)' | grep -q Development"
adb shell input keyevent BACK; sleep 6; back 60
check "refused: back from there, the hotspot starts by itself" wait_for 60 says "Direct ·"
note_new; turn_off
check "refused: off still turns USB debugging off (by the shell user)" debugging_off_noted; notes
open_screen; tap "Keep USB debugging on"; sleep 1; turn_on
check "kept: one tap, the hotspot is on" wait_for 60 says "Direct ·"
note_new; turn_off; check "kept: off is clean" wait_for 30 off_clean
sleep 3; check "kept: USB debugging stays on" [ "$(adb shell settings get global adb_enabled | tr -d '\r')$(r "cat $G" | wc -c)" = 10 ]
adb shell setprop debug.tim3.adb.refused 0
open_screen; turn_on; wait_for 60 says "Direct ·"; note_new; turn_off; wait_for 30 off_clean
open_screen; reach "USB debugging only"
check "USB debugging only chosen again: Developer options are back on at once" wait_for 5 sh -c '[ "$(adb shell settings get global development_settings_enabled | tr -d "\r")" = 1 ]'
open_screen; turn_on; check "allowed again: the hotspot is on" wait_for 60 says "Direct ·"

# ---- 8c. the same from the Home screen: its Hotspot tile is one tap on, one tap off ----
home(){ r "am start -W -n $PKG/com.v2ray.ang.ui.main.MainActivity" >/dev/null 2>&1; sleep 3; seen "Block ads" || { tap "Home"; sleep 1; }; }
home; shot 8c-home-on; note_new
tap "Hotspot"; sleep 6; back 60
check "Home tile: one tap turns the hotspot off" wait_for 30 off_clean
check "Home tile: USB debugging went off with it" wait_for 10 debugging_off_noted; notes
home; check "Home tile: still on Home" seen "Block ads"; shot 8c-home-off
tap_later "Hotspot"; note_new   # debugging is on again for this test only: off from outside, then the tile
r "setsid sh -c 'sleep 2; settings put global adb_enabled 0' >/dev/null 2>&1 &"; sleep 12; back 90
check "Home tile: with debugging off, one tap turns it on by itself" noted "back by the app"
check "Home tile: and the hotspot comes on" wait_for 60 hotspot_on; notes
check "Home tile: a device joins" join; check "Home tile: its traffic flows" wait_for 3 via_direct direct3
shot 8c-home-on-again; open_screen; check "Home tile: the Hotspot screen says the same" wait_for 10 says "Direct ·"

# ---- 8d. without devices: off after ten minutes, or kept on ----
open_screen; turn_off; wait_for 30 off_clean; keep_checks
open_screen; turn_on; wait_for 60 says "Direct ·"

# ---- 9. the helper dies, then the app ----
r "kill -9 $(helper_pid)"; sleep 5; back 60
check "helper killed: the hotspot is turned off" wait_for 40 not hotspot_on
sleep 5; back 30; check "helper killed: nothing left running" wait_for 20 off_clean
turn_on
check "and it starts again" wait_for 60 says "Direct ·"
note_new; adb shell am force-stop $PKG; sleep 6; back 60
check "app killed: the hotspot and the helper are gone" wait_for 40 off_clean
check "app killed: debugging went off too" wait_for 10 debugging_off_noted
notes

# ---- 10. after a restart of the phone (Android's counter moved on, so the port counts as gone) ----
BOOT=$(adb shell settings get global boot_count | tr -d '\r')
open_screen; turn_on; wait_for 60 says "Direct ·"; note_new
r "settings put global boot_count $((BOOT + 1))"
adb shell am force-stop $PKG; sleep 6; back 60
[ -n "$NOPORT" ] && { adb shell svc wifi disable; sleep 3; }
r "am broadcast -a android.intent.action.BOOT_COMPLETED -n $PKG/com.v2ray.ang.receiver.BootReceiver" >/dev/null 2>&1; sleep 4; back 30
open_screen; tap "Turn on hotspot"; sleep 25; back 60
check "restarted, no Wi-Fi: the screen asks for Wi-Fi" wait_for 20 says "Join a Wi-Fi"
shot 8-restart
adb shell svc wifi enable; wait_for 40 sh -c "adb shell cmd wifi status | grep -q 'connected to'"; sleep 3
tap "Turn on hotspot"; sleep 8; back 60
if wait_for 30 says "Direct ·"; then echo "OK   restarted, on Wi-Fi: one tap is enough (Android $(adb shell getprop ro.build.version.sdk | tr -d '\r'))"
else echo "INFO restarted, on Wi-Fi: Android wants Wireless debugging turned on by hand"; screen | cut -c1-300; echo
  code_free(){ tap "Open Wireless debugging"; sleep 3; tap "Wireless debugging"; sleep 2; dump; python3 ui.py "Pair device with pairing code" >/dev/null || { wireless_switch; confirm; sleep 2; }; }
  code_free; for k in 1 2 3 4; do seen "Hotspot without setup" && break; adb shell input keyevent BACK; sleep 2; done; sleep 6; back 60
  check "restarted, Wireless debugging on: back in TIM3Ray the hotspot comes on by itself" wait_for 60 says "Direct ·"; fi
turn_off; wait_for 30 off_clean

check "Android itself never restarted" [ "$SYS0" = "$(system_pid)" ]
echo "  crashes: $(adb logcat -d -b crash | grep -c "$PKG")"
check "no crash" sh -c "[ $(adb logcat -d -b crash | grep -c "$PKG") = 0 ]"
shot 7-end
[ $fail = 0 ] && echo "EMBEDDED TEST: PASSED" || { echo "EMBEDDED TEST: FAILED"; helper_log 60; why; }
exit $fail
