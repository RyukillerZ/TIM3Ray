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
within 10 loads || { adb shell "su 2000 sh -x /data/local/tmp/page.sh 2"; exit 1; }
cat > many.sh <<'S'
# 400 pages, 8 at a time; the sending side stays open ($1 s) as in a real app. Prints how many came.
n=0; while [ $n -lt 50 ]; do n=$((n + 1)); for k in 1 2 3 4 5 6 7 8; do ( (printf "GET / HTTP/1.1\r\nHost: shop.example.com\r\n\r\n"; sleep $1) | nc -w 8 93.184.215.14 80 | wc -c ) & done; wait; done | grep -c 20061
S
adb push many.sh /data/local/tmp/ >/dev/null; many(){ adb shell "su 2000 sh /data/local/tmp/many.sh $1" | tr -dc 0-9; }
for round in 1 2; do
  echo "RESULT Battery saver off: sending side kept open $(many 4)/400, closed after 0.3 s $(many 0.3)/400"
  press "Battery saver"; sleep 1; press "Turn on"; sleep 8; within 30 up; sleep 5
  echo "RESULT Battery saver on:  sending side kept open $(many 4)/400, closed after 0.3 s $(many 0.3)/400"
  press "Battery saver"; sleep 8; within 30 up; sleep 5
done
