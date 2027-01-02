#!/bin/bash
# The released app under stress: quick taps, an hour of use, and random input. usage: soak.sh <apk> <server-xray>
set -u; APK=$1; XS=$(realpath "$2"); PKG=my.tim3.ray; U=11111111-2222-3333-4444-555555555555; MAIN=$PKG/com.v2ray.ang.ui.main.MainActivity; bad=0
cat > srv.json <<J
{"log":{"loglevel":"error"},"inbounds":[{"port":9001,"listen":"127.0.0.1","protocol":"vless","settings":{"clients":[{"id":"$U"}],"decryption":"none"},"streamSettings":{"network":"httpupgrade","httpupgradeSettings":{"path":"/x"}}}],
"outbounds":[{"protocol":"freedom","settings":{"redirect":"127.0.0.1:9102"}},{"protocol":"freedom","tag":"net"}],"routing":{"rules":[{"type":"field","port":"53","outboundTag":"net"}]}}
J
"$XS" run -c srv.json > srv.log 2>&1 & P1=$!
python3 - <<'PY' & P2=$!
import socket, threading
s = socket.create_server(("127.0.0.1", 9102), backlog=300)
def one(c):
    try: c.recv(4096); c.sendall(b"HTTP/1.1 204 No Content\r\nContent-Length: 0\r\n\r\n" if False else b"HTTP/1.1 200 OK\r\nContent-Length: 20000\r\nConnection: close\r\n\r\n" + b"x" * 20000); c.close()
    except OSError: pass
while True: threading.Thread(target=one, args=(s.accept()[0],), daemon=True).start()
PY
trap 'kill $P1 $P2' EXIT
ok(){ if "${@:2}"; then echo "OK   $1"; else echo "FAIL $1"; bad=1; fi; }
adb root >/dev/null; sleep 4; adb wait-for-device; adb install -r "$APK" | tail -1; adb shell appops set $PKG ACTIVATE_VPN allow; adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
adb shell settings put secure immersive_mode_confirmations confirmed
E=$(python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=''))" "vless://$U@10.0.2.2:9001?path=%2Fx&security=none&encryption=none&host=a.test&type=httpupgrade#lab")
adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$E&connect=1' $PKG" >/dev/null 2>&1
up(){ adb shell ip -o link | grep -q ' tun[0-9]'; }; within(){ local i; for i in $(seq $1); do "${@:2}" && return 0; sleep 1; done; return 1; }
xy(){ adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml | python3 -c "
import re,sys,xml.etree.ElementTree as E
for n in E.fromstring(sys.stdin.read()).iter('node'):
    if sys.argv[1] in (n.get('text'),n.get('content-desc')): a,b,c,d=map(int,re.findall(r'\d+',n.get('bounds'))); print((a+c)//2,(b+d)//2); break" "$1"; }
press(){ local p; p=$(xy "$1"); [ -n "$p" ] && adb shell input tap $p; }
cat > page.sh <<'S'
(printf "GET / HTTP/1.1\r\nHost: shop.example.com\r\n\r\n"; sleep ${1:-1}) | nc -w 6 93.184.215.14 80 | wc -c
S
adb push page.sh /data/local/tmp/ >/dev/null
page(){ adb shell "su 2000 sh /data/local/tmp/page.sh ${1:-1}" | tr -dc 0-9; }; got=0
loads(){ [ "$(page)" -gt 19000 ] 2>/dev/null; }
state(){ local d; d=$(adb shell pidof "$PKG:daemon" | tr -d '\r'); [ -n "$d" ] || d=$(adb shell "ps -A -o PID,NAME" | grep "$PKG:" | awk '{print $1}' | head -1)
  echo "  $1: VPN process memory $(adb shell dumpsys meminfo $d | awk '/TOTAL PSS/{print int($3/1024)}') MB, open files $(adb shell ls /proc/$d/fd | wc -l), threads $(adb shell ls /proc/$d/task | wc -l); server connections $(ss -Htn state established '( sport = :9001 )' | wc -l)"; }
within 60 up; sleep 6
echo "  one page by hand: $(adb shell 'su 2000 sh /data/local/tmp/page.sh 1' 2>&1 | tr -d '\r' | head -3)"; adb shell "ls -la /data/local/tmp/page.sh; cat /data/local/tmp/page.sh; su 2000 id; ip route get 93.184.215.14 uid 2000" | head; curl -s -m 5 -o /dev/null -w "  the web server itself: %{http_code} %{size_download}\n" http://127.0.0.1:9102/; tail -5 srv.log
[ -n "$(page)" ] && [ "$(page)" -gt 19000 ] || { adb shell "su 2000 sh -x /data/local/tmp/page.sh 2"; exit 1; }
ok "connected" loads; state "start"
press "Battery saver"; sleep 1; press "Turn on"; sleep 8; within 30 up; ok "Battery saver on: works" loads; state "Battery saver on"
B=$(xy "Battery saver")
for i in $(seq 15); do adb shell input tap $B; sleep 0.4; adb shell input keyevent BACK; sleep 0.6; adb shell am start -n $MAIN >/dev/null 2>&1; sleep 0.5; done   # off/dialog/closed again, quickly
sleep 12; within 30 up; ok "15 quick taps on Battery saver: still connected and working" within 5 loads
press "Battery saver"; sleep 1; press "Turn on" ; sleep 8
for r in 1 2 3 4; do for i in $(seq 80); do [ "$(page 0.3)" -gt 19000 ] && got=$((got + 1)); done; adb shell input keyevent SLEEP; sleep 240; adb shell input keyevent WAKEUP; adb shell wm dismiss-keyguard; state "after $((r*80)) pages, $((r*6)) min"; done
ok "after half an hour: works" within 5 loads; ok "pages that came: $got of 320" [ $got -ge 318 ]
for i in 1 2 3; do adb shell svc wifi disable; sleep 4; adb shell svc wifi enable; sleep 12; done; ok "Wi-Fi off and on three times: works" within 20 loads; state "after network changes"
adb logcat -c; adb logcat -c -b crash; adb shell am start -n $MAIN >/dev/null 2>&1
adb shell monkey -p $PKG -s 11 --throttle 120 --pct-syskeys 0 --ignore-security-exceptions -v 6000 2>&1 | grep -E "Events injected|CRASH|NOT RESPONDING|Monkey finished|aborted|^// [A-Z].*(Exception|Error)" | head -20
echo "  crashes: $(adb logcat -d -b crash | grep -c "Process: $PKG"), ANR: $(adb logcat -d | grep -c "ANR in $PKG")"; adb logcat -d -b crash | grep -A12 "Process: $PKG" | head -40
ok "6000 random taps: no crash" [ "$(adb logcat -d -b crash | grep -c "Process: $PKG")" = 0 ]
[ $bad = 0 ] && echo "AUDIT: PASSED" || echo "AUDIT: FAILED"
