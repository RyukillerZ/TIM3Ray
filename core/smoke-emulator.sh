#!/bin/bash
# End-to-end smoke test of the real APK on an Android emulator:
#   one-tap link (tim3ray://install-config?...&connect=1) -> app imports and connects -> VPN tunnel ->
#   VLESS without TLS -> server laid out like TIM3VPN port 80 -> web target.
# Catches what a desktop core test cannot: missing files in the APK, config the app generates, service start.
#
# usage: smoke-emulator.sh <apk> <server-xray>      (adb must already see a booted emulator)
set -u
APK=$(realpath "$1"); SERVER=$(realpath "$2")
PKG=my.tim3.ray
U=11111111-2222-4333-8444-555555555555
PA=18801; WEB=18809
OUT=${SMOKE_OUT:-$PWD/smoke-out}; mkdir -p "$OUT"
W=$(mktemp -d); cd "$W"

# web target: answers every request and records it, so a hit proves traffic left through the tunnel
cat > web.py <<'PY'
import http.server, sys
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        open("web.log", "a").write(self.path + "\n")
        body = b"TIM3-SMOKE-OK\n"
        self.send_response(200); self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body)
    def log_message(self, *a): pass
http.server.HTTPServer(("127.0.0.1", int(sys.argv[1])), H).serve_forever()
PY
: > web.log
python3 web.py $WEB & PIDS=$!

# server: port-80 layout of TIM3VPN (VLESS TCP, path fallbacks to WS and HTTPUpgrade with PROXY v2);
# every proxied connection is sent to the web target, so the test needs no internet.
cat > server.json <<J
{"log":{"loglevel":"info"},
 "inbounds":[
  {"listen":"0.0.0.0","port":$PA,"protocol":"vless",
   "settings":{"clients":[{"id":"$U"}],"decryption":"none",
     "fallbacks":[{"path":"/xvlessntls","dest":"@t3s-ws","xver":2},{"path":"/xvless-hup","dest":"@t3s-hup","xver":2}]},
   "streamSettings":{"network":"tcp","security":"none"}},
  {"listen":"@t3s-ws","protocol":"vless","settings":{"clients":[{"id":"$U"}],"decryption":"none"},
   "streamSettings":{"network":"ws","security":"none","wsSettings":{"path":"/xvlessntls","acceptProxyProtocol":true}}},
  {"listen":"@t3s-hup","protocol":"vless","settings":{"clients":[{"id":"$U"}],"decryption":"none"},
   "streamSettings":{"network":"httpupgrade","security":"none","httpupgradeSettings":{"path":"/xvless-hup","acceptProxyProtocol":true}}}],
 "outbounds":[{"protocol":"freedom","settings":{"redirect":"127.0.0.1:$WEB"}}]}
J
"$SERVER" run -c server.json > server.log 2>&1 & PIDS="$PIDS $!"
cleanup(){ kill $PIDS 2>/dev/null; cp "$W"/server.log "$W"/web.log "$OUT"/ 2>/dev/null; }; trap cleanup EXIT
sleep 2

# The emulator reaches the runner at 10.0.2.2. A public DNS name for it makes the app see a "public" server,
# which is the case upstream Xray refuses; fall back to the bare IP if that name does not resolve.
ADDR=10.0.2.2
if [ "$(getent hosts 10.0.2.2.nip.io | awk '{print $1}')" = "10.0.2.2" ]; then ADDR=10.0.2.2.nip.io; fi
echo "server address used by the app: $ADDR"

echo "emulator: Android $(adb shell getprop ro.build.version.release | tr -d '\r') API $(adb shell getprop ro.build.version.sdk | tr -d '\r') ABIs $(adb shell getprop ro.product.cpu.abilist | tr -d '\r')"
adb install -r "$APK" 2>&1 | tail -1
adb shell pm path $PKG >/dev/null 2>&1 || { echo "SMOKE TEST: FAILED (APK did not install)"; exit 1; }
adb shell appops set $PKG ACTIVATE_VPN allow          # same as the user tapping OK on the VPN request
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null
adb shell dumpsys package $PKG | grep -m1 versionName

screen_text(){ adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml 2>/dev/null | grep -o 'text="[^"]\+"' | sed 's/^text=//' | tr '\n' ' '; }

fail=0
run_case(){ # name query-string probe-path
  local name=$1 query=$2 probe=$3
  local link="vless://$U@$ADDR:$PA?$query#smoke-$name"
  local enc; enc=$(python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=''))" "$link")
  adb shell am force-stop $PKG; sleep 1
  adb logcat -c
  adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$enc&connect=1' $PKG" >/dev/null 2>&1
  local up=no i
  for i in $(seq 1 30); do
    if adb shell ip -o link 2>/dev/null | grep -qE "^[0-9]+: tun[0-9]+"; then up=yes; break; fi
    # stop waiting once the app's VPN process has crashed
    adb logcat -d -b crash 2>/dev/null | grep -q "$PKG" && break
    sleep 2
  done
  local got=no body=""
  if [ $up = yes ]; then
    sleep 3
    for i in 1 2 3; do
      body=$(adb shell "printf 'GET $probe HTTP/1.0\r\n\r\n' | nc -w 8 93.184.215.14 80" 2>/dev/null | tr -d '\r' | tail -1)
      grep -qx "$probe" web.log && { got=yes; break; }
      sleep 3
    done
  fi
  adb exec-out screencap -p > "$OUT/screen-$name.png" 2>/dev/null
  adb logcat -d > "$OUT/logcat-$name.txt" 2>/dev/null
  if [ $up = yes ] && [ $got = yes ]; then
    printf 'OK   %-4s VPN up, request crossed the tunnel (reply to emulator: %s)\n' "$name" "${body:-none}"
    echo "  screen: $(screen_text)"
  else
    fail=1
    printf 'FAIL %-4s VPN interface=%s  request reached target=%s\n' "$name" "$up" "$got"
    echo "  screen: $(screen_text)"
    echo "  crash report:"; grep -E " F DEBUG| F libc|AndroidRuntime| E Go +:| GoLog" "$OUT/logcat-$name.txt" | cut -c1-260 | head -45 | sed 's/^/    /'
    echo "  app log:"; grep -E "com.v2ray.ang| E $PKG|StartCore" "$OUT/logcat-$name.txt" | cut -c1-300 | tail -15 | sed 's/^/    /'
  fi
}
run_case ws  "path=%2Fxvlessntls&security=none&encryption=none&host=my.tim3.org&type=ws" /smoke-ws
run_case hup "path=%2Fxvless-hup&security=none&encryption=none&host=my.tim3.org&type=httpupgrade" /smoke-hup
adb shell am force-stop $PKG
echo "server saw: $(grep -c ' accepted ' server.log) accepted connections; target saw: $(sort web.log | uniq -c | tr '\n' ' ')"
[ $fail = 0 ] && echo "SMOKE TEST: ALL PASS" || { echo "SMOKE TEST: FAILED"; tail -5 server.log; exit 1; }
