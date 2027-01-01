#!/bin/bash
# End-to-end smoke test of the real APK on an Android emulator:
#   one-tap link (tim3ray://install-config?...&connect=1) -> app imports and connects -> VPN tunnel ->
#   VLESS without TLS -> server laid out like TIM3VPN port 80 -> web target.
# Catches what a desktop core test cannot: missing files in the APK, config the app generates, service start.
#
# usage: smoke-emulator.sh <apk> <server-xray>      (adb must already see a booted emulator)
set -u
APK=$(realpath "$1"); SERVER=$(realpath "$2")
LAB=$(dirname "$(realpath "$0")")/battery-lab
# the package of the APK given: the real app or "TIM3Ray Uji"
PKG=$("$(ls "$ANDROID_HOME"/build-tools/*/aapt2 | tail -1)" dump packagename "$APK"); echo "package: $PKG"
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
# every proxied connection is sent to the web target, except the app's connectivity probe hosts
# (www.gstatic.com, www.google.com generate_204), which go to the internet as on the real VPS: the
# watchdog and auto-switch decide by that probe. AdGuard's DNS address goes there too (DNS case).
cat > server.json <<J
{"log":{"loglevel":"info"},
 "inbounds":[
  {"listen":"0.0.0.0","port":$PA,"protocol":"vless","sniffing":{"enabled":true,"destOverride":["tls","http"],"routeOnly":true},
   "settings":{"clients":[{"id":"$U"}],"decryption":"none",
     "fallbacks":[{"path":"/xvlessntls","dest":"@t3s-ws","xver":2},{"path":"/xvless-hup","dest":"@t3s-hup","xver":2}]},
   "streamSettings":{"network":"tcp","security":"none"}},
  {"listen":"@t3s-ws","protocol":"vless","sniffing":{"enabled":true,"destOverride":["tls","http"],"routeOnly":true},"settings":{"clients":[{"id":"$U"}],"decryption":"none"},
   "streamSettings":{"network":"ws","security":"none","wsSettings":{"path":"/xvlessntls","acceptProxyProtocol":true}}},
  {"listen":"@t3s-hup","protocol":"vless","sniffing":{"enabled":true,"destOverride":["tls","http"],"routeOnly":true},"settings":{"clients":[{"id":"$U"}],"decryption":"none"},
   "streamSettings":{"network":"httpupgrade","security":"none","httpupgradeSettings":{"path":"/xvless-hup","acceptProxyProtocol":true}}}],
 "outbounds":[{"protocol":"freedom","settings":{"redirect":"127.0.0.1:$WEB"}},{"tag":"internet","protocol":"freedom"}],
 "routing":{"rules":[{"domain":["full:www.gstatic.com","full:www.google.com"],"outboundTag":"internet"},
   {"ip":["94.140.14.14"],"outboundTag":"internet"}]}}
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
# MUX=dns|full: the same checks with connections shared (see battery-lab/mux.sh), also after the app's data is cleared
if [ -n "${MUX:-}" ]; then
  . "$LAB/mux.sh"; mux_prepare || exit 1
  adb(){ command adb "$@"; local rc=$?; case "$*" in "shell pm clear $PKG"*) mux_apply;; esac; return $rc; }
fi

# taps the first on-screen element whose text or description contains $1
tap_text(){
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml > "$W/ui.xml" 2>/dev/null
  local xy; xy=$(python3 - "$W/ui.xml" "$1" <<'PY'
import sys, re, xml.etree.ElementTree as ET
try: root = ET.parse(sys.argv[1]).getroot()
except Exception: sys.exit(1)
want = sys.argv[2].lower()
for n in root.iter("node"):
    if want in (n.get("text") or "").lower() or want in (n.get("content-desc") or "").lower():
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
        print((x1 + x2) // 2, (y1 + y2) // 2); sys.exit(0)
sys.exit(1)
PY
) || return 1
  adb shell input tap $xy
}
tap_exact(){ # like tap_text, but the whole text (or content-desc) must equal $1
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml > "$W/ui.xml" 2>/dev/null
  local xy; xy=$(python3 - "$W/ui.xml" "$1" <<'PY'
import sys, re, xml.etree.ElementTree as ET
try: root = ET.parse(sys.argv[1]).getroot()
except Exception: sys.exit(1)
want = sys.argv[2]
for n in root.iter("node"):
    if (n.get("text") or "") == want or (n.get("content-desc") or "") == want:
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
        print((x1 + x2) // 2, (y1 + y2) // 2); sys.exit(0)
sys.exit(1)
PY
) || return 1
  adb shell input tap $xy
}
shot(){ adb exec-out screencap -p > "$OUT/$1.png" 2>/dev/null; }
screen_text(){ adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml 2>/dev/null | grep -o 'text="[^"]\+"' | sed 's/^text=//' | tr '\n' ' '; }

fail=0
# SMOKE_CASES=new runs only the 1.0.6 cases (for working on them); the default is everything
earlier(){ [ "${SMOKE_CASES:-all}" = new ] || "$@"; }
check(){ # label, then the test command
  local label=$1; shift
  if "$@"; then echo "OK   $label"; else echo "FAIL $label"; fail=1; fi
}
bar_says(){ # text, tries: the main screen shows it within tries x ~3 s
  local i; for i in $(seq 1 "$2"); do screen_text | grep -qF "$1" && return 0; sleep 1; done; return 1
}
run_case(){ # name query-string probe-path
  run_link "$1" "vless://$U@$ADDR:$PA?$2#smoke-$1" "$3"
}
run_link(){ # name link probe-path
  local name=$1 link=$2 probe=$3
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
  shot "connected-$name"
  adb logcat -d > "$OUT/logcat-$name.txt" 2>/dev/null
  if [ $up = yes ] && [ $got = yes ]; then
    printf 'OK   %-4s VPN up, request crossed the tunnel (reply to emulator: %s)\n' "$name" "${body:-none}"
    echo "  screen: $(screen_text)"
    # the bar must follow the service (a toast can cover the first look at a slow, just-installed app)
    check "$name: the main screen says Connected" bar_says '"Connected"' 10
  else
    fail=1
    printf 'FAIL %-4s VPN interface=%s  request reached target=%s\n' "$name" "$up" "$got"
    echo "  screen: $(screen_text)"
    echo "  crash report:"; grep -E " F DEBUG| F libc|AndroidRuntime| E Go +:| GoLog" "$OUT/logcat-$name.txt" | cut -c1-260 | head -45 | sed 's/^/    /'
    echo "  app log:"; grep -E "com.v2ray.ang| E $PKG|StartCore" "$OUT/logcat-$name.txt" | cut -c1-300 | tail -15 | sed 's/^/    /'
    return 1
  fi
}
earlier run_case ws  "path=%2Fxvlessntls&security=none&encryption=none&host=my.tim3.org&type=ws" /smoke-ws
earlier run_case hup "path=%2Fxvless-hup&security=none&encryption=none&host=my.tim3.org&type=httpupgrade" /smoke-hup

# ---- Hotspot mode + ad blocking, on the connection the httpupgrade case left running ----
hotspot_case(){
  adb root >/dev/null 2>&1; sleep 3; adb wait-for-device   # emulator only: lets the test open the screen directly
  adb shell am start -W -n $PKG/com.v2ray.ang.ui.HotspotActivity >/dev/null 2>&1; sleep 2
  shot hotspot-1-off
  tap_text "Share VPN with hotspot devices" || { echo "FAIL hotspot switch not found on screen: $(screen_text)"; fail=1; return; }
  local i up=no
  sleep 4
  for i in $(seq 1 20); do adb shell ip -o link 2>/dev/null | grep -qE "^[0-9]+: tun[0-9]+" && { up=yes; break; }; sleep 2; done
  # the tunnel seen above can still be the old one: wait until the restarted core listens for others
  for i in $(seq 1 30); do adb shell netstat -ltn 2>/dev/null | awk '$NF=="LISTEN"{print $4}' | grep -E ':10808$' | grep -qv '127\.0\.0\.1:' && break; sleep 1; done
  echo "  sharing was in effect $((4 + i)) s or less after the switch"
  sleep 3
  local text; text=$(screen_text); shot hotspot-2-on
  local port; port=$(echo "$text" | grep -o 'Port: [0-9]*' | head -1 | grep -o '[0-9]*')
  echo "  hotspot screen: $(echo "$text" | cut -c1-260)"
  [ $up = yes ] && [ -n "$port" ] || { echo "FAIL hotspot: VPN back up=$up, port on screen='${port}'"; fail=1; return; }
  hotspot_checks "$port" "" example.org
}
hotspot_checks(){ # proxy-port, label suffix, host name for the SOCKS check
  local port=$1 sfx=$2 socks_host=$3
  local info=$((port + 1))
  echo "  listening sockets: $(adb shell netstat -ltn 2>/dev/null | awk '$NF=="LISTEN"{print $4}' | grep -E ":($port|$info)$" | sort -u | tr '\n' ' ')"
  check "hotspot$sfx: proxy port $port listens on all interfaces, not only loopback" \
    sh -c "adb shell netstat -ltn 2>/dev/null | awk '\$NF==\"LISTEN\"{print \$4}' | grep -E ':$port\$' | grep -qvE '127\.0\.0\.1:$port'"
  adb forward tcp:20808 tcp:$port >/dev/null; adb forward tcp:20809 tcp:$info >/dev/null
  check "hotspot$sfx: setup page is served on port $info" \
    sh -c "curl -s -m 6 --noproxy '*' http://127.0.0.1:20809/ | grep -q '$port'"
  check "hotspot$sfx: proxy.pac points at the proxy port" \
    sh -c "curl -s -m 6 --noproxy '*' http://127.0.0.1:20809/proxy.pac | grep -q 'PROXY .*:$port'"
  check "hotspot$sfx: HTTP proxy carries a request through the VPN" \
    sh -c "curl -s -m 10 --noproxy '' -x http://127.0.0.1:20808 http://93.184.215.14/smoke-hotspot-http$sfx | grep -q TIM3-SMOKE-OK && grep -qx /smoke-hotspot-http$sfx web.log"
  check "hotspot$sfx: SOCKS5 proxy carries a request through the VPN ($socks_host)" \
    sh -c "curl -s -m 10 --noproxy '' --socks5-hostname 127.0.0.1:20808 http://$socks_host/smoke-hotspot-socks$sfx | grep -q TIM3-SMOKE-OK && grep -qx /smoke-hotspot-socks$sfx web.log"
  # ad blocking: the server would deliver ANY request to the target, so an ad domain reaching it means no blocking
  curl -s -m 10 --noproxy '' --socks5-hostname 127.0.0.1:20808 -o /dev/null http://doubleclick.net/smoke-ads$sfx || true
  curl -s -m 10 --noproxy '' -x http://127.0.0.1:20808 -o /dev/null http://googleadservices.com/smoke-ads2$sfx || true
  check "adblock$sfx: ad domains are stopped inside the app (doubleclick.net, googleadservices.com)" \
    sh -c "! grep -q '^/smoke-ads' web.log"
  adb forward --remove-all >/dev/null 2>&1
}
earlier hotspot_case

# ---- a config the core refuses must open the error dialog with the whole message and a Copy button ----
failure_case(){
  local link="vless://$U@$ADDR:$PA?type=tcp&security=none&encryption=none&flow=xtls-rprx-bogus#smoke-bad"
  local enc; enc=$(python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=''))" "$link")
  adb shell am force-stop $PKG; sleep 1
  adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$enc&connect=1' $PKG" >/dev/null 2>&1
  local i text=""
  for i in $(seq 1 10); do sleep 2; text=$(screen_text); echo "$text" | grep -q "Could not connect" && break; done
  shot failure-dialog
  adb shell cat /sdcard/ui.xml > "$W/ui.xml" 2>/dev/null; cp "$W/ui.xml" "$OUT/failure-dialog-ui.xml" 2>/dev/null
  echo "$text" > "$W/dialog.txt"
  echo "  dialog: $(cut -c1-420 "$W/dialog.txt")"
  check "start failure: dialog opens with Copy and Close" dialog_ok
  # the message body is not always exposed to uiautomator; report it when it is, the screenshot shows it either way
  echo "  message in UI tree: $(grep -o 'TIM3Ray [0-9][^"]\{0,300\}' "$W/ui.xml" | head -1 | cut -c1-300)"
  tap_text "Copy"; sleep 2
  check "start failure: Copy closes the dialog" dialog_gone
}
dialog_ok(){ grep -q 'Could not connect' "$W/dialog.txt" && grep -q '"Copy"' "$W/dialog.txt" && grep -q '"Close"' "$W/dialog.txt"; }
dialog_gone(){ ! screen_text | grep -q 'Could not connect'; }
earlier failure_case

# ---- SSH (1.0.1): the user's own SSH account instead of VLESS. Needs the test servers that
# smoke.yml starts on the runner (core/ssh-engine-test/start-servers.sh plus the smoke extras):
# OpenSSH 2299 (tim3test), badvpn-udpgw 7301 run as tim3test, payload proxy 18880, TLS 18443 -> 18880,
# and owner-matched redirects so the SSH server's own connections to 93.184.215.14 :80/udp 9999 land on
# the web target / UDP echo here (the emulator's own traffic is not redirected, so a hit proves SSH). ----
SSH_USER=tim3test; SSH_PASS=Tim3-Pass-123; SSH_LOG=/tmp/ssh-test
ssh_link(){ # name, extra query (already encoded), password
  echo "ssh://$SSH_USER:${3:-$SSH_PASS}@$ADDR:2299?${2}#smoke-$1"
}
urlq(){ python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=''))" "$1"; }
ssh_ready(){ (exec 3<>/dev/tcp/127.0.0.1/2299) 2>/dev/null && (exec 3<>/dev/tcp/127.0.0.1/18443) 2>/dev/null; }
battery_gate(){ # label: no alarms and no wake locks of ours while connected
  local alarms locks
  alarms=$(adb shell dumpsys alarm | grep -cE "^ *(RTC|ELAPSED)[A-Z_]* #[0-9]+: Alarm\{[^}]*$PKG")
  locks=$(adb shell dumpsys power | grep -i 'Wake Locks' -A40 | grep -c "$PKG")
  echo "  battery ($1): alarms set by the app=$alarms, wake locks held=$locks"
  check "battery ($1): no alarms and no wake locks while connected" sh -c "[ $alarms = 0 ] && [ $locks = 0 ]"
}
ssh_cases(){
  if ! ssh_ready; then
    if [ "${SSH_SMOKE:-0}" = 1 ]; then echo "FAIL ssh: test servers are not running on the runner"; fail=1
    else echo "SKIP ssh: no SSH test servers (set up by smoke.yml)"; fi
    return
  fi
  # 1) plain SSH with udpgw; hotspot sharing is still switched on from the VLESS hotspot case
  if ! run_link ssh "$(ssh_link ssh "udpgw=7301")" /smoke-ssh; then
    echo "FAIL ssh: no SSH connection, so UDP, DNS, hotspot and battery over SSH were not checked"
  else
    # toybox nc: -q quits after stdin ends, -W is the idle timeout; the host-side timeout is a backstop
    local udp; udp=$(timeout 20 adb shell "(echo tim3-udp; sleep 3) | nc -u -q 4 -W 6 93.184.215.14 9999" 2>/dev/null | tr -d '\r' | head -1)
    echo "  udp reply over SSH: ${udp:-none}"
    check "ssh: UDP crosses the tunnel through udpgw (echo reply)" sh -c "[ '$udp' = 'echo:tim3-udp' ]"
    local dns; dns=$(timeout 20 adb shell ping -c 1 -W 3 example.org 2>&1 | tr -d '\r' | head -1)
    echo "  dns over SSH: $dns"
    check "ssh: names resolve while on SSH (remote DNS through the tunnel)" sh -c "echo '$dns' | grep -q '^PING example.org ('"
    echo "  sshd forwards seen: $(sudo grep -ho 'target [^ ]* port [0-9]*' $SSH_LOG/sshd_pw.log 2>/dev/null | sort | uniq -c | sort -rn | head -6 | tr -s ' ' | tr '\n' ';')"
    adb shell am start -W -n $PKG/com.v2ray.ang.ui.HotspotActivity >/dev/null 2>&1; sleep 3
    local text port; text=$(screen_text); shot hotspot-3-ssh
    port=$(echo "$text" | grep -o 'Port: [0-9]*' | head -1 | grep -o '[0-9]*')
    if [ -n "$port" ]; then
      hotspot_checks "$port" "-ssh" smoke-ssh.tim3.org
      echo "  sshd forwards to smoke-ssh.tim3.org: $(sudo grep -c 'target smoke-ssh.tim3.org port 80' $SSH_LOG/sshd_pw.log 2>/dev/null)"
    else echo "FAIL hotspot-ssh: no port on the hotspot screen: $(echo "$text" | cut -c1-260)"; fail=1
    fi
    battery_gate ssh
    ssh_lifecycle_case
  fi
  # 2) WebSocket payload through a "bug host" proxy with SSL/TLS + SNI first (the HTTP Injector setup)
  local pl; pl=$(urlq 'GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf][crlf]')
  local before; before=$(wc -l < "$SSH_LOG/proxy.log" 2>/dev/null || echo 0)
  run_link sshws "$(ssh_link sshws "payload=$pl&proxy=$ADDR:18443&tls=tls&sni=bug.example.com")" /smoke-sshws || true
  tail -n +$((before + 1)) "$SSH_LOG/proxy.log" > "$W/proxy-sshws.log" 2>/dev/null; cp "$W/proxy-sshws.log" "$OUT/" 2>/dev/null
  check "ssh-ws: TLS reached the bug host with SNI bug.example.com" grep -q '"name": "bug.example.com"' "$W/proxy-sshws.log"
  check "ssh-ws: the WebSocket payload was sent (Upgrade: websocket)" grep -qi 'upgrade: websocket' "$W/proxy-sshws.log"
  # 3) (1.0.2) UDPGW port with nothing behind it: names still resolve (DNS over TCP through SSH),
  #    and the user is told. 1.0.1 lost all DNS here, which broke YouTube, Shopee and anime apps.
  if run_link sshnoudp "$(ssh_link sshnoudp "udpgw=7399")" /smoke-sshnoudp; then
    local dns2; dns2=$(timeout 20 adb shell ping -c 1 -W 3 example.org 2>&1 | tr -d '\r' | head -1)
    echo "  dns over SSH without udpgw: $dns2"
    check "ssh no-udpgw: names resolve (DNS over TCP through SSH)" sh -c "echo '$dns2' | grep -q '^PING example.org ('"
    sleep 3; adb logcat -d > "$OUT/logcat-sshnoudp-notice.txt" 2>/dev/null
    check "ssh no-udpgw: the missing UDPGW is reported to the user" grep -q "no UDPGW on port 7399" "$OUT/logcat-sshnoudp-notice.txt"
  else
    echo "FAIL ssh no-udpgw: no SSH connection, DNS without udpgw not checked"
  fi
}
ssh_sessions(){ ss -Htn state established '( sport = :2299 )' 2>/dev/null | wc -l; }
tun_up(){ adb shell ip -o link 2>/dev/null | grep -qE "^[0-9]+: tun[0-9]+"; }
wait_until(){ # seconds, then the test command
  local n=$1 i; shift
  for i in $(seq 1 "$n"); do "$@" && return 0; sleep 1; done; return 1
}
# Service lifecycle on SSH (VPN mode): stop, start again, and stop while the login is in flight.
# The server side shows what the app left open: established SSH sessions on port 2299.
ssh_lifecycle_case(){
  adb shell am start -W -n $PKG/com.v2ray.ang.ui.main.MainActivity >/dev/null 2>&1; sleep 2
  echo "  ssh sessions before stop: $(ssh_sessions)"
  tap_text "Stop service" || { echo "FAIL ssh lifecycle: no Stop button: $(screen_text | cut -c1-200)"; fail=1; return; }
  check "ssh stop: the VPN goes down" wait_until 20 sh -c "! adb shell ip -o link 2>/dev/null | grep -qE '^[0-9]+: tun[0-9]+'"
  check "ssh stop: the SSH session to the server is closed" wait_until 15 sh -c "[ \$(ss -Htn state established '( sport = :2299 )' | wc -l) = 0 ]"
  sleep 2
  tap_text "Start service" || { echo "FAIL ssh lifecycle: no Start button: $(screen_text | cut -c1-200)"; fail=1; return; }
  local got=no i
  if wait_until 30 tun_up; then
    for i in 1 2 3 4; do
      sleep 3
      adb shell "printf 'GET /smoke-ssh-restart HTTP/1.0\r\n\r\n' | nc -w 8 93.184.215.14 80" >/dev/null 2>&1
      grep -qx /smoke-ssh-restart web.log && { got=yes; break; }
    done
  fi
  check "ssh start again: the request crosses the tunnel" sh -c "[ $got = yes ]"
  sleep 3
  echo "  ssh sessions after start again: $(ssh_sessions)"
  check "ssh start again: exactly one SSH session (no tunnel left from before)" sh -c "[ \$(ss -Htn state established '( sport = :2299 )' | wc -l) = 1 ]"
  tap_text "Stop service"; wait_until 20 sh -c "! adb shell ip -o link 2>/dev/null | grep -qE '^[0-9]+: tun[0-9]+'"
}
# Stop while the SSH login is still running. The main button shows Start until the login succeeds
# (a second Start is ignored as "start already in progress"), so stop the way the notification's
# Stop action does. The profile goes through the CONNECT proxy with [delay_split]s, so the login takes ~4 s.
ssh_stop_during_login_case(){
  local pl; pl=$(urlq 'CONNECT [host_port] HTTP/1.1[crlf][delay_split]Host: [host][crlf][delay_split]X-A: 1[crlf][delay_split]X-B: 2[crlf][delay_split][crlf]')
  # SSH host 127.0.0.1: the proxy on the runner opens the CONNECT target, i.e. its own sshd
  local enc; enc=$(urlq "ssh://$SSH_USER:$SSH_PASS@127.0.0.1:2299?payload=$pl&proxy=$ADDR:18880#smoke-sshslow")
  adb shell am force-stop $PKG; sleep 1
  adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$enc&connect=1' $PKG" >/dev/null 2>&1
  wait_until 15 tun_up
  # The notification's Stop action sends exactly this broadcast (key 4 = MSG_STATE_STOP). Sent directly,
  # because Android may show a new foreground-service notification only after a delay.
  adb shell am broadcast -a $PKG.action.service -p $PKG --ei key 4 >/dev/null 2>&1
  sleep 1; shot ssh-stop-during-login
  check "ssh stop during login: the VPN goes down" wait_until 20 sh -c "! adb shell ip -o link 2>/dev/null | grep -qE '^[0-9]+: tun[0-9]+'"
  check "ssh stop during login: nothing left open to the proxy or the SSH server" \
    wait_until 20 sh -c "[ \$(ss -Htn state established '( sport = :2299 or sport = :18880 )' | wc -l) = 0 ]"
  sleep 8
  check "ssh stop during login: still down after the login would have finished (no late start)" \
    sh -c "! adb shell ip -o link 2>/dev/null | grep -qE '^[0-9]+: tun[0-9]+' && [ \$(ss -Htn state established '( sport = :2299 or sport = :18880 )' | wc -l) = 0 ]"
}
ssh_failure_case(){
  ssh_ready || return
  local enc; enc=$(urlq "$(ssh_link sshbad "" wrong-password)")
  adb shell am force-stop $PKG; sleep 1
  adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$enc&connect=1' $PKG" >/dev/null 2>&1
  local i text=""
  for i in $(seq 1 25); do sleep 2; text=$(screen_text); echo "$text" | grep -q "Could not connect" && break; done
  shot failure-dialog-ssh
  echo "$text" > "$W/dialog.txt"
  echo "  dialog: $(cut -c1-420 "$W/dialog.txt")"
  check "ssh wrong password: error dialog opens with Copy and Close" dialog_ok
  local msg; msg=$(adb shell cat /sdcard/ui.xml 2>/dev/null | grep -o 'TIM3Ray [0-9][^"]\{0,300\}' | head -1 | cut -c1-300)
  echo "  message in UI tree: $msg"
  check "ssh wrong password: the message says the login was refused" sh -c "echo \"\$1\" | grep -q 'SSH login refused'" _ "$msg"
  check "ssh wrong password: the VPN is stopped (no tunnel left behind)" sh -c "! adb shell ip -o link 2>/dev/null | grep -qE '^[0-9]+: tun[0-9]+'"
  tap_text "Close"; sleep 2
  check "ssh wrong password: Close closes the dialog" dialog_gone
}
earlier ssh_cases
ssh_ready && earlier ssh_stop_during_login_case
earlier ssh_failure_case

# ---- auto-switch (1.0.4: the config selected on the main screen plus backups, tried in order) ----
# A) main = SSH with a wrong password, backups = 1. a VLESS on a closed port, 2. the working VLESS
#    (the order is changed and changed back on screen first): connecting passes the main config and
#    backup 1 and ends on backup 2 with no error dialog; hotspot and battery on it; Stop puts the main
#    config back as the selection.
# B) main = a VLESS on a port nothing listens on yet, same backups: it starts on a backup; then the
#    port opens (a forwarder to the server) and, with the screen on, the app tests the main config
#    outside the tunnel and goes back to it (two passed tests, ~6 min).
# C) main = the wrong-password SSH, one backup = the closed port: the start-error dialog says none worked.
as_name(){ echo "smoke-as$1"; }
PR=18811   # the main config's port in B, opened during the test
cat > fwd.py <<'PY'
import asyncio, sys
listen, target = int(sys.argv[1]), int(sys.argv[2])
async def pipe(r, w):
    try:
        while (b := await r.read(65536)):
            w.write(b); await w.drain()
    except Exception: pass
    finally: w.close()
async def handle(r, w):
    open("fwd.log", "a").write("conn\n")
    try: tr, tw = await asyncio.open_connection("127.0.0.1", target)
    except Exception: w.close(); return
    await asyncio.gather(pipe(r, tw), pipe(tr, w))
async def main():
    server = await asyncio.start_server(handle, "0.0.0.0", listen)
    async with server: await server.serve_forever()
asyncio.run(main())
PY
as_screen(){ adb shell am force-stop $PKG; sleep 1; adb shell am start -W -n $PKG/com.v2ray.ang.ui.settings.AutoSwitchActivity >/dev/null 2>&1; sleep 3; }
as_select_main(){ # selects config $1 on the main screen (VPN off); looks in the Default group when groups exist
  adb shell am force-stop $PKG; sleep 1
  adb shell am start -W -n $PKG/com.v2ray.ang.ui.main.MainActivity >/dev/null 2>&1; sleep 3
  tap_exact "Config" || echo "  (no Config tab: $(screen_text | cut -c1-200))"; sleep 2
  tap_text "$1" || { tap_exact "Default" && sleep 2 && tap_text "$1"; } || echo "  (could not select $1)"; sleep 1
  tap_exact "Home"; sleep 1
}
as_add_backups(){ # on the auto-switch screen: add these configs as backups, in this order
  tap_exact "Add backups" || echo "  (no Add backups button: $(screen_text | cut -c1-200))"; sleep 2
  local n; for n in "$@"; do tap_text "$n" || echo "  (could not tick $n)"; sleep 1; done
  tap_exact "Add" || echo "  (no Add button in the dialog)"; sleep 2
}
as_stop(){
  adb shell am broadcast -a $PKG.action.service -p $PKG --ei key 4 >/dev/null 2>&1
  wait_until 20 sh -c "! adb shell ip -o link 2>/dev/null | grep -qE '^[0-9]+: tun[0-9]+'"
}
as_request(){ # path: one request through the VPN; true when the web target saw it
  adb shell "printf 'GET $1 HTTP/1.0\r\n\r\n' | nc -w 6 93.184.215.14 80" >/dev/null 2>&1
  grep -qx "$1" web.log
}
as_wait_traffic(){ # path, tries: the request crosses within tries x 3 s
  local i; for i in $(seq 1 "$2"); do sleep 3; tun_up || continue; as_request "$1" && return 0; done; return 1
}
core_starts(){ adb logcat -d 2>/dev/null | grep -c 'Starting core successfully'; }
auto_switch_case(){
  if ! ssh_ready; then echo "SKIP auto-switch: needs the SSH test servers"; return; fi
  adb shell am force-stop $PKG
  adb shell pm clear $PKG >/dev/null 2>&1
  adb shell appops set $PKG ACTIVATE_VPN allow; adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null
  local q="path=%2Fxvlessntls&security=none&encryption=none&host=my.tim3.org&type=ws"
  local links; links=$(printf '%s\n%s\n%s\n%s' \
    "ssh://$SSH_USER:wrong-password@$ADDR:2299#$(as_name 1-badssh)" \
    "vless://$U@$ADDR:1?$q#$(as_name 2-closed)" \
    "vless://$U@$ADDR:$PA?$q#$(as_name 3-good)" \
    "vless://$U@$ADDR:$PR?$q#$(as_name 4-later)")
  adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$(urlq "$links")' $PKG" >/dev/null 2>&1
  sleep 4

  # A) set up: main config on the main screen, backup and the switch on the auto-switch screen
  as_select_main "$(as_name 1-badssh)"
  as_screen; shot autoswitch-1-empty
  as_add_backups "$(as_name 2-closed)" "$(as_name 3-good)"
  tap_text "When the main config carries no traffic" || echo "  (could not switch auto-switch on: $(screen_text | cut -c1-200))"; sleep 2
  shot autoswitch-2-set
  # reorder: backup 2 up (now first), check after reopening, then back down
  tap_text "Move $(as_name 3-good) up" || echo "  (no move-up button)"; sleep 2
  as_screen
  local text; text=$(screen_text)
  check "auto-switch: moving a backup up is kept after reopening" sh -c "echo \"\$1\" | grep -q '\"1. $(as_name 3-good)\".*\"2. $(as_name 2-closed)\"'" _ "$text"
  tap_text "Move $(as_name 3-good) down" || echo "  (no move-down button)"; sleep 2
  as_screen
  text=$(screen_text); shot autoswitch-3-reopened
  echo "  auto-switch screen: $(echo "$text" | cut -c1-400)"
  check "auto-switch: main config is the one selected on the main screen" sh -c "echo \"\$1\" | grep -q '\"Main config\" \"$(as_name 1-badssh)\"'" _ "$text"
  check "auto-switch: two backups in the user's order after reopening" sh -c "echo \"\$1\" | grep -q '\"1. $(as_name 2-closed)\".*\"2. $(as_name 3-good)\"'" _ "$text"
  # screen_text above dumped this screen to /sdcard/ui.xml; the only checkable control on it is the switch
  check "auto-switch: switch still on after reopening" sh -c "adb shell cat /sdcard/ui.xml | grep -q 'checked=\"true\"'"

  as_select_main "$(as_name 1-badssh)"
  adb logcat -c
  local t0; t0=$(date +%s)
  tap_text "Start service" || echo "  (no Start button: $(screen_text | cut -c1-200))"
  local got=no; as_wait_traffic /smoke-autoswitch 20 && got=yes
  local took=$(( $(date +%s) - t0 ))
  text=$(screen_text); shot autoswitch-4-connected
  adb logcat -d > "$OUT/logcat-autoswitch.txt" 2>/dev/null
  echo "  auto-switch: traffic flowed after ${took}s; screen: $(echo "$text" | cut -c1-200)"
  check "auto-switch: from a wrong-password SSH main config it reaches the working backup" sh -c "[ $got = yes ]"
  # release builds log errors only, so the switches are counted as core starts (one per config tried)
  echo "  auto-switch: core starts: $(grep -c 'Starting core successfully' "$OUT/logcat-autoswitch.txt")"
  check "auto-switch: it went main -> backup 1 (closed) -> backup 2" sh -c "[ \$(grep -c 'Starting core successfully' '$OUT/logcat-autoswitch.txt') -ge 3 ]"
  check "auto-switch: the SSH login failure did not open the error dialog" sh -c "! echo \"\$1\" | grep -q 'Could not connect'" _ "$text"

  # hotspot sharing on the backup (sharing was cleared with the app data). Turning it on restarts the
  # VPN; the restart must carry on with the backup in use, not start again from the main config.
  local cs_before; cs_before=$(core_starts)
  adb shell am start -W -n $PKG/com.v2ray.ang.ui.HotspotActivity >/dev/null 2>&1; sleep 2
  tap_text "Share VPN with hotspot devices" || echo "  (no hotspot switch)"
  sleep 4; wait_until 40 tun_up; sleep 5
  text=$(screen_text); shot autoswitch-5-hotspot
  local port; port=$(echo "$text" | grep -o 'Port: [0-9]*' | head -1 | grep -o '[0-9]*')
  if [ -n "$port" ]; then hotspot_checks "$port" "-switch" example.org
  else echo "FAIL hotspot-switch: no port on the hotspot screen: $(echo "$text" | cut -c1-200)"; fail=1; fi
  local cs_after; cs_after=$(core_starts)
  echo "  auto-switch: core starts across the hotspot restart: $((cs_after - cs_before))"
  check "auto-switch: a restart on a backup keeps that backup (one core start, no switching)" sh -c "[ $((cs_after - cs_before)) -eq 1 ]"
  battery_gate auto-switch

  # Stop while on the backup: the main config is the selection again
  as_stop || echo "  auto-switch: VPN still up after Stop"
  as_screen; text=$(screen_text); shot autoswitch-6-after-stop
  echo "  auto-switch screen after Stop: $(echo "$text" | cut -c1-200)"
  check "auto-switch: after Stop the main config is selected again (not the backup)" sh -c "echo \"\$1\" | grep -q '\"Main config\" \"$(as_name 1-badssh)\"'" _ "$text"

  # B) going back to the main config once it works; the screen stays on, as checks need it
  adb shell svc power stayon true; adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard 2>/dev/null
  : > fwd.log
  as_select_main "$(as_name 4-later)"
  adb logcat -c
  tap_text "Start service" || echo "  (no Start button: $(screen_text | cut -c1-200))"
  got=no; as_wait_traffic /smoke-sb-backup 20 && got=yes
  local before; before=$(core_starts)
  check "switch-back: with the main config down it starts on the backup" sh -c "[ $got = yes ] && [ $before -ge 2 ]"
  python3 fwd.py $PR $PA & local FWD=$!
  echo "  switch-back: main config's port opened $(date +%T); core starts so far: $before"
  local t1 back=no i; t1=$(date +%s)
  for i in $(seq 1 60); do
    sleep 10
    [ "$(core_starts)" -gt "$before" ] && { back=yes; break; }
  done
  local waited=$(( $(date +%s) - t1 )); sleep 5
  local tests; tests=$(grep -c conn fwd.log)
  echo "  switch-back: back=$back after ${waited}s; connections to the main config's port so far: $tests (tests outside the tunnel + the reload)"
  adb logcat -d > "$OUT/logcat-switchback.txt" 2>/dev/null
  check "switch-back: the app went back to the main config once it worked" sh -c "[ $back = yes ]"
  check "switch-back: not before two tests and about 6 min with the screen on" sh -c "[ $waited -ge 240 ] && [ $tests -ge 2 ]"
  local n; n=$(grep -c conn fwd.log)
  got=no; as_request /smoke-switchback && got=yes
  sleep 1
  echo "  switch-back: request crossed=$got, new connections through the main config's port=$(( $(grep -c conn fwd.log) - n ))"
  # with everything shared (MUX=full) the request needs no connection of its own: one that is open must be there
  local held=0; case "${MUX:-}" in full|saver) true;; *) false;; esac && { held=$(ss -Htn state established "( sport = :$PR )" | wc -l); echo "  switch-back: shared connections open through the main config's port=$held"; }
  check "switch-back: traffic now goes through the main config" sh -c "[ $got = yes ] && { [ \$(grep -c conn fwd.log) -gt $n ] || [ $held -gt 0 ]; }"
  shot autoswitch-7-back-on-main
  battery_gate switch-back
  as_stop
  kill $FWD 2>/dev/null
  adb shell svc power stayon false

  # C) none works: remove the working backup (one backup left, the closed port), main = the wrong-password SSH
  as_select_main "$(as_name 1-badssh)"
  as_screen
  local removed=no
  for i in 1 2 3; do tap_text "Remove $(as_name 3-good) from the backups" && { removed=yes; break; }; sleep 2; done
  sleep 2; text=$(screen_text); shot autoswitch-8-one-backup
  echo "  auto-switch backups after remove ($removed): $(echo "$text" | cut -c1-300)"
  check "auto-switch: one backup left (the closed port) after removing the working one" sh -c "[ $removed = yes ] && echo \"\$1\" | grep -q '\"1. $(as_name 2-closed)\"' && ! echo \"\$1\" | grep -q '$(as_name 3-good)'" _ "$text"
  as_select_main "$(as_name 1-badssh)"
  tap_text "Start service"
  text=""
  for i in $(seq 1 25); do sleep 3; text=$(screen_text); echo "$text" | grep -q "None of your configs" && break; done
  shot autoswitch-9-all-failed
  echo "$text" > "$W/dialog.txt"
  echo "  dialog: $(cut -c1-300 "$W/dialog.txt")"
  check "auto-switch none worked: the error dialog says so" grep -q "None of your configs (main or backups) carried traffic" "$W/dialog.txt"
  check "auto-switch none worked: the VPN is stopped" wait_until 20 sh -c "! adb shell ip -o link 2>/dev/null | grep -qE '^[0-9]+: tun[0-9]+'"
  tap_text "Close"; sleep 1
}
earlier auto_switch_case

# ---- groups (1.0.5): create, rename, move a config, a backup from another group, delete ----
# Uses the configs auto_switch_case imported (all in the Default group) and its auto-switch settings
# (main = the wrong-password SSH, one backup = the closed port).
long_press_text(){ # like tap_text, but holds the press
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml > "$W/ui.xml" 2>/dev/null
  local xy; xy=$(python3 - "$W/ui.xml" "$1" <<'PY'
import sys, re, xml.etree.ElementTree as ET
try: root = ET.parse(sys.argv[1]).getroot()
except Exception: sys.exit(1)
want = sys.argv[2]
for n in root.iter("node"):
    if (n.get("text") or "") == want or (n.get("content-desc") or "") == want:
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
        print((x1 + x2) // 2, (y1 + y2) // 2); sys.exit(0)
sys.exit(1)
PY
) || return 1
  adb shell input swipe $xy $xy 900
}
open_configs(){ adb shell am force-stop $PKG; sleep 1; adb shell am start -W -n $PKG/com.v2ray.ang.ui.main.MainActivity >/dev/null 2>&1; sleep 3; tap_exact "Config"; sleep 2; }
swipe_up(){ # scrolls the screen content up by about half a screen
  local wh; wh=$(adb shell wm size 2>/dev/null | grep -o '[0-9]*x[0-9]*' | tail -1)
  local w=${wh%x*} h=${wh#*x}; [ -n "$w" ] && [ -n "$h" ] || { w=1080; h=1920; }
  adb shell input swipe $((w / 2)) $((h * 3 / 4)) $((w / 2)) $((h / 4)) 300; sleep 1
}
scroll_tap_exact(){ # tap_exact, scrolling down to find it (a dump holds only what is on screen)
  local i; for i in 1 2 3 4; do tap_exact "$1" && return 0; swipe_up; done; return 1
}
scrolled_text(){ # the screen text after scrolling to the end
  swipe_up; swipe_up; screen_text
}
groups_case(){
  if ! ssh_ready; then echo "SKIP groups: needs the SSH test servers (configs from the auto-switch case)"; return; fi
  local good; good=$(as_name 3-good)
  # main config = the wrong-password SSH (the hotspot case selected the working one)
  as_select_main "$(as_name 1-badssh)"
  tap_exact "Config"; sleep 2
  # create a group from the top-bar menu (the group row is hidden while only one group exists)
  tap_exact "More options" || echo "  (no More options button)"; sleep 1
  tap_text "New group" || echo "  (no New group item)"; sleep 2
  tap_text "Group name" || true; sleep 1
  adb shell input text "SmokeA"; sleep 1
  tap_exact "Create" || echo "  (no Create button)"; sleep 3
  local text; text=$(screen_text); shot groups-1-created
  echo "  groups: after create: $(echo "$text" | cut -c1-200)"
  check "groups: a new group shows as a tab beside Default" sh -c "echo \"\$1\" | grep -q '\"SmokeA\"' && echo \"\$1\" | grep -q '\"Default\"'" _ "$text"

  # rename it from the tab's long-press options
  long_press_text "SmokeA" || echo "  (could not long-press the tab)"; sleep 2
  tap_text "Rename group" || echo "  (no Rename item: $(screen_text | cut -c1-200))"; sleep 2
  tap_exact "SmokeA" || true; sleep 1
  adb shell input keyevent KEYCODE_MOVE_END
  for i in $(seq 1 10); do adb shell input keyevent KEYCODE_DEL; done
  adb shell input text "SmokeB"; sleep 1
  tap_exact "OK" || echo "  (no OK button)"; sleep 3
  text=$(screen_text); shot groups-2-renamed
  check "groups: renamed from the tab's long-press menu" sh -c "echo \"\$1\" | grep -q '\"SmokeB\"' && ! echo \"\$1\" | grep -q '\"SmokeA\"'" _ "$text"

  # move the working config into it, from its options button
  tap_exact "Default" || echo "  (no Default tab)"; sleep 2
  tap_exact "Options for $good" || echo "  (no options button on the $good row)"; sleep 2
  tap_text "Move to group" || echo "  (no Move to group item: $(screen_text | cut -c1-200))"; sleep 2
  text=$(screen_text)
  echo "  groups: move dialog: $(echo "$text" | cut -c1-200)"
  local moved_dialog=no
  echo "$text" | grep -q "\"Move $good to\" \"SmokeB\"" && moved_dialog=yes
  check "groups: the move dialog names the config and offers the new group" sh -c "[ $moved_dialog = yes ]"
  [ $moved_dialog = yes ] && { tap_exact "SmokeB" || echo "  (could not pick SmokeB)"; }
  sleep 3
  text=$(screen_text); shot groups-3-moved
  check "groups: the moved config left the Default group" sh -c "[ $moved_dialog = yes ] && echo \"\$1\" | grep -q '\"$(as_name 1-badssh)\"' && ! echo \"\$1\" | grep -q '\"$good\"'" _ "$text"
  open_configs
  tap_exact "SmokeB" || echo "  (no SmokeB tab after reopening)"; sleep 2
  text=$(screen_text); shot groups-4-reopened
  check "groups: after reopening the app the config is in the new group" sh -c "echo \"\$1\" | grep -q '\"$good\"'" _ "$text"

  # auto-switch: a backup from another group, shown under its group's name
  as_screen
  scroll_tap_exact "Add backups" || echo "  (no Add backups button)"; sleep 2
  text=$(screen_text); shot groups-5-pick
  echo "  groups: add-backups dialog: $(echo "$text" | cut -c1-300)"
  check "groups: the add-backups dialog lists configs under their group" sh -c "echo \"\$1\" | grep -q '\"SmokeB\" \"$good\"'" _ "$text"
  tap_text "$good" || echo "  (could not tick $good)"; sleep 1
  tap_exact "Add" || echo "  (no Add button)"; sleep 2
  as_screen; text=$(scrolled_text); shot groups-6-backups
  check "groups: the backup shows its group's name" sh -c "echo \"\$1\" | grep -q '\"2. $good\" \"VLESS · SmokeB\"'" _ "$text"
  as_select_main "$(as_name 1-badssh)"
  tap_text "Start service" || echo "  (no Start button)"
  local got=no; as_wait_traffic /smoke-group-backup 20 && got=yes
  check "groups: auto-switch reaches a backup kept in another group" sh -c "[ $got = yes ]"
  as_stop

  # delete the group: the confirmation says it holds an auto-switch backup
  open_configs
  long_press_text "SmokeB" || echo "  (could not long-press SmokeB)"; sleep 2
  tap_text "Delete group" || echo "  (no Delete item)"; sleep 3
  text=$(screen_text); shot groups-7-delete
  echo "  groups: delete dialog: $(echo "$text" | cut -c1-300)"
  check "groups: deleting warns that the group holds an auto-switch backup" sh -c "echo \"\$1\" | grep -q 'auto-switch backup'" _ "$text"
  tap_exact "Delete" || echo "  (no Delete button)"; sleep 3
  text=$(screen_text); shot groups-8-deleted
  check "groups: the group and its config are gone" sh -c "! echo \"\$1\" | grep -q '\"SmokeB\"' && ! echo \"\$1\" | grep -q '\"$good\"'" _ "$text"
  as_screen; text=$(scrolled_text)
  check "groups: auto-switch reports the deleted backup as no longer saved" sh -c "echo \"\$1\" | grep -q 'no longer saved'" _ "$text"
}

# ---- hotspot address notice (1.0.5): needs a Wi-Fi hotspot, which emulator images may not offer ----
hotspot_address_case(){
  # VPN on with hotspot sharing on (auto_switch_case left sharing switched on), on the working config
  as_select_main "$(as_name 3-good)"
  tap_text "Start service" || echo "  (no Start button)"
  wait_until 40 tun_up || echo "  (VPN did not come up)"
  local ap; ap=$(adb shell cmd wifi start-softap smoke-ap open 2>&1 | head -1)
  sleep 8
  local addr; addr=$(adb shell ip -o -4 addr 2>/dev/null | awk '$2 ~ /^(ap|swlan|softap|wlan[1-9])/ {print $4}' | head -1)
  if [ -z "$addr" ]; then
    echo "SKIP hotspot-address: this emulator started no Wi-Fi hotspot ($ap)"
    adb shell cmd wifi stop-softap >/dev/null 2>&1
    as_stop
    return
  fi
  echo "  hotspot-address: hotspot up at $addr"
  check "hotspot-address: the first address is remembered without a notice" \
    sh -c "[ \$(adb shell dumpsys notification --noredact 2>/dev/null | grep -c 'Hotspot address changed') -eq 0 ]"
  adb shell cmd wifi stop-softap >/dev/null 2>&1; sleep 5
  adb shell cmd wifi start-softap smoke-ap open >/dev/null 2>&1; sleep 10
  local addr2; addr2=$(adb shell ip -o -4 addr 2>/dev/null | awk '$2 ~ /^(ap|swlan|softap|wlan[1-9])/ {print $4}' | head -1)
  local n; n=$(adb shell dumpsys notification --noredact 2>/dev/null | grep -c 'Hotspot address changed')
  echo "  hotspot-address: after restarting the hotspot: $addr2; notices: $n"
  if [ "$addr2" = "$addr" ]; then
    check "hotspot-address: same address again, no notice" sh -c "[ $n -eq 0 ]"
  else
    check "hotspot-address: a new address posts the notice" sh -c "[ $n -ge 1 ]"
  fi
  adb shell cmd wifi stop-softap >/dev/null 2>&1
  as_stop
}
earlier hotspot_address_case
earlier groups_case

# ---- 1.0.6: connect button and ring, traffic notification, DNS choice, website routes, SSH keys ----
frames(){ # frames the app's screen drew since the last reset (main process only)
  adb shell dumpsys gfxinfo $PKG 2>/dev/null | tr -d '\r' | awk -v p="[$PKG]" 'index($0,"** Graphics info for pid"){on=index($0,p)>0} on&&/Total frames rendered/{print $NF; exit}'
}
frames_reset(){ adb shell dumpsys gfxinfo $PKG reset >/dev/null 2>&1; }
fresh_app(){
  adb shell am force-stop $PKG; adb shell pm clear $PKG >/dev/null 2>&1
  adb shell appops set $PKG ACTIVATE_VPN allow; adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null
}
animations(){ local k; for k in window_animation_scale transition_animation_scale animator_duration_scale; do adb shell settings put global $k "$1"; done; }
open_link(){ # link, connect=0|1
  adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$(urlq "$1")&connect=${2:-1}' $PKG" >/dev/null 2>&1
}
WSQ="path=%2Fxvlessntls&security=none&encryption=none&host=my.tim3.org&type=ws"
slow_ssh_link(){ # a login that takes ~14 s (longer than the "Starting service" toast): CONNECT with [delay_split]s
  local pl i more=""; for i in 1 2 3 4 5 6 7 8 9 10 11 12; do more="${more}X-$i: 1[crlf][delay_split]"; done
  pl=$(urlq "CONNECT [host_port] HTTP/1.1[crlf][delay_split]Host: [host][crlf]$more[crlf]")
  echo "ssh://$SSH_USER:$SSH_PASS@127.0.0.1:2299?payload=$pl&proxy=$ADDR:18880#$1"
}

connect_button_case(){
  ssh_ready || { echo "SKIP connect button: needs the SSH test servers"; return; }
  fresh_app
  open_link "$(slow_ssh_link smoke-ring)" 0; sleep 3
  as_select_main smoke-ring
  # animations are off here (as with "Remove animations"), so the screen can be read while connecting
  tap_text "Start service" || echo "  (no Start button)"
  local text; check "button: says Connecting while the login runs" bar_says "Connecting…" 4
  shot button-1-connecting
  check "button: Connected once the login is done" bar_says '"Connected"' 12
  shot button-2-connected
  tap_text "Stop service"; check "button: Not connected after Stop" bar_says "Not connected" 10
  # cancel: the button is Stop while connecting
  sleep 1; tap_text "Start service"; bar_says "Connecting…" 4
  tap_text "Stop service" || echo "  (no Stop button while connecting)"
  check "button: pressing it while connecting cancels" bar_says "Not connected" 5
  sleep 15
  check "button: a cancelled start stays off (no late connect)" sh -c "! adb shell ip -o link 2>/dev/null | grep -qE '^[0-9]+: tun[0-9]+'"
  # the VPN process killed from outside while the app is in the background: the screen must not keep saying Connected
  tap_text "Start service"; wait_until 20 bar_says '"Connected"' 1
  adb shell input keyevent KEYCODE_HOME; sleep 1
  vpn_pid(){ adb shell ps -A -o PID,ARGS 2>/dev/null | tr -d '\r' | awk -v n="$PKG:daemon" 'index($2,n)==1{print $1; exit}'; }
  local dp; dp=$(vpn_pid)
  [ -n "$dp" ] && adb shell kill -9 $dp; adb shell am stopservice -n $PKG/com.v2ray.ang.service.CoreVpnService >/dev/null 2>&1; sleep 1
  local dp2; dp2=$(vpn_pid)
  adb shell am start -W -n $PKG/com.v2ray.ang.ui.main.MainActivity >/dev/null 2>&1; sleep 3
  text=$(screen_text)
  echo "  VPN process killed (pid ${dp:-none}, now ${dp2:-none}); screen: $(echo "$text" | cut -c1-160)"
  if tun_up; then check "button: Android restarted the VPN and the screen follows" bar_says '"Connected"' 15
  else check "button: after the VPN process dies the screen stops saying Connected" sh -c "! echo \"\$1\" | grep -qF '\"Connected\"'" _ "$text"; fi
  as_stop; sleep 1

  # battery: neither waiting for a connection nor having one keeps the screen drawing
  animations 1
  adb shell am force-stop $PKG; adb shell am start -W -n $PKG/com.v2ray.ang.ui.main.MainActivity >/dev/null 2>&1; sleep 4
  tap_text "Start service"; sleep 6; frames_reset; sleep 3   # the touch and the "Starting service" message are over
  local spin; spin=$(frames); shot button-3-connecting
  wait_until 30 tun_up; bar_says '"Connected"' 12; sleep 8   # login and the success toast are over
  shot button-4-still
  frames_reset; sleep 15
  local still; still=$(frames)
  echo "  frames drawn: ${spin:-?} in 3 s while connecting, ${still:-?} in 15 s while connected"
  check "battery: nothing keeps moving while connecting (3 s)" sh -c "[ \"${spin:-99}\" -le 5 ]"
  check "battery: the connected main screen draws nothing (15 s)" sh -c "[ \"${still:-99}\" -le 2 ]"
  tap_text "Stop service"; sleep 3
  animations 0
  as_stop
}

# A config that starts but carries nothing must not be called connected, and says so again once it works.
no_internet_case(){
  fresh_app
  local seen="" i text=""
  # 1) the server refuses this user
  open_link "vless://99999999-2222-4333-8444-555555555555@$ADDR:$PA?$WSQ#smoke-dead"
  wait_until 30 tun_up
  for i in $(seq 1 14); do text=$(screen_text); echo "$text" | grep -qF '"Connected"' && seen=yes; echo "$text" | grep -qF '"No internet"' && break; done
  shot no-internet
  check "a config that does not work: Home says No internet" sh -c "echo \"\$1\" | grep -qF 'No internet'" _ "$text"
  check "a config that does not work: Home never said Connected" [ -z "$seen" ]
  check "a config that does not work: the VPN is still up, to stop it or test again" sh -c "echo \"\$1\" | grep -qF 'Check again'" _ "$text"
  as_stop
  # 2) a server that is away and comes back: nobody taps anything
  open_link "vless://$U@$ADDR:18877?type=tcp&security=none&encryption=none#smoke-away"
  wait_until 30 tun_up; check "server away: Home says No internet" bar_says '"No internet"' 14
  python3 - 18877 $PA <<'PY' & local fwd=$!
import socket, sys, threading
s = socket.create_server(("0.0.0.0", int(sys.argv[1])), backlog=50)
def pipe(a, b):
    try:
        while d := a.recv(65536): b.sendall(d)
    except OSError: pass
    for x in (a, b):
        try: x.shutdown(2)
        except OSError: pass
while True:
    c, _ = s.accept(); o = socket.create_connection(("127.0.0.1", int(sys.argv[2])))
    for x in ((c, o), (o, c)): threading.Thread(target=pipe, args=x, daemon=True).start()
PY
  local t0; t0=$(date +%s)
  check "server back: Home says Connected by itself" bar_says '"Connected"' 45
  echo "  back after about $(( $(date +%s) - t0 )) s"; shot no-internet-back
  # 3) and it goes away while connected: the next test says so, by a tap or by the app's own check
  kill $fwd; sleep 1; tap_text " ms" || tap_exact "Check ping"
  check "server gone while connected: a ping says No internet" bar_says '"No internet"' 14
  as_stop
}

notif(){ # one extra of the VPN notification (id 1), as Android holds it
  adb shell dumpsys notification --noredact 2>/dev/null | tr -d '\r' | awk -v p="pkg=$PKG " '/NotificationRecord\(/{on=index($0,p)>0 && /id=1 /} on' | grep -m1 -A2 "$1=" | tr '\n' ' '
}
notification_case(){
  fresh_app
  open_link "vless://$U@$ADDR:$PA?$WSQ#smoke-notif" 0; sleep 3
  # Settings leave the speed to Battery saver while it is on, so choose the speed first
  [ "${MUX:-}" = saver ] && { as_select_main smoke-notif; tap_text "Battery saver"; sleep 2; }
  adb shell am start -W -n $PKG/com.v2ray.ang.ui.settings.SettingsActivity >/dev/null 2>&1; sleep 2
  tap_text "Enable speed display" || echo "  (no speed switch)"; sleep 1
  as_select_main smoke-notif
  [ "${MUX:-}" = saver ] && { tap_text "Battery saver"; sleep 2
    check "Battery saver says that it hides the speed shown now" sh -c "echo \"\$1\" | grep -q 'speed in the notification is hidden'" _ "$(screen_text)"; tap_text "Turn on"; sleep 2; }
  adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard 2>/dev/null; adb shell svc power stayon true
  tap_text "Start service"; wait_until 20 tun_up; sleep 5; local i big=""
  if [ "${MUX:-}" = saver ]; then   # Battery saver hides it, and gives the user's own choice back when it goes off
    for i in 1 2 3 4 5; do as_request /smoke-notif-saver-$i; done; big=$(notif android.bigText); echo "  notification with Battery saver: $big"
    check "notification: no speed while Battery saver is on, though switched on in Settings" sh -c "! echo \"\$1\" | grep -q '/s'" _ "$big"
    tap_text "Battery saver"; sleep 4; wait_until 20 tun_up; sleep 5
  fi
  local i; for i in 1 2 3 4 5 6; do as_request /smoke-notif-$i; sleep 1; done & local traffic=$!
  local busy=no big=""
  for i in $(seq 1 12); do big=$(notif android.bigText); echo "$big" | grep -q '/s · ↑' && { busy=yes; break; }; sleep 1; done
  wait $traffic   # not a bare wait: the test servers are background jobs too
  echo "  notification: title $(notif android.title | cut -c1-80)"
  echo "  notification: $big"
  echo "  notification: $(notif android.showChronometer | cut -c1-60)"
  check "notification: shows down and up speed" sh -c "[ $busy = yes ]"
  check "notification: shows what this session used" sh -c "echo \"\$1\" | grep -q 'Used ↓'" _ "$(notif android.bigText)"
  check "notification: connection time is drawn by Android (chronometer)" sh -c "echo \"\$1\" | grep -q 'showChronometer=Boolean (true)'" _ "$(notif android.showChronometer)"
  adb shell cmd statusbar expand-notifications >/dev/null 2>&1; sleep 2; shot notification-1; adb shell cmd statusbar collapse >/dev/null 2>&1
  # Android itself sends a few bytes now and then (DNS), so a quiet moment is looked for, not assumed
  sleep 10; for i in $(seq 1 20); do big=$(notif android.bigText); echo "$big" | grep -q 'no traffic right now' && break; sleep 2; done
  echo "  notification when quiet: $big"
  check "notification: says there is no traffic when quiet" sh -c "echo \"\$1\" | grep -q 'no traffic right now'" _ "$big"
  battery_gate notification
  # screen off: the speed line goes away and nothing is updated, even with traffic and after a network change
  adb shell svc power stayon false; adb shell input keyevent KEYCODE_SLEEP; sleep 4
  local off1 off2 off3 cs; off1=$(notif android.bigText); echo "  notification, screen off: $off1"
  check "battery: with the screen off the speed is not shown" sh -c "echo \"\$1\" | grep -q 'Used ↓' && ! echo \"\$1\" | grep -q '/s'" _ "$off1"
  for i in 1 2 3 4; do as_request /smoke-notif-off-$i; sleep 2; done
  off2=$(notif android.bigText)
  check "battery: with the screen off traffic does not update it" sh -c "[ \"\$1\" = \"\$2\" ]" _ "$off1" "$off2"
  cs=$(core_starts); adb shell svc wifi disable; sleep 12
  if [ "$(core_starts)" -gt "$cs" ]; then
    for i in 1 2 3 4; do as_request /smoke-notif-net-$i; sleep 2; done
    off3=$(notif android.bigText); echo "  notification, screen off after a network change: $off3"
    check "battery: a network change with the screen off does not restart the updates" sh -c "! echo \"\$1\" | grep -q '/s'" _ "$off3"
  else echo "SKIP notification after a network change: no core reload seen on this emulator"; fi
  adb shell svc wifi enable; adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard 2>/dev/null; sleep 8
  for i in 1 2 3; do as_request /smoke-notif-on-$i; sleep 1; done
  big=$(notif android.bigText); echo "  notification, screen on again: $big"
  check "notification: comes back with the screen, session total kept" sh -c "echo \"\$1\" | grep -q 'Used ↓'" _ "$big"
  as_stop
  check "notification: gone after Stop" sh -c "sleep 3; ! adb shell dumpsys notification --noredact | tr -d '\r' | grep 'NotificationRecord(' | grep -q 'pkg=$PKG .*id=1 '"
}

host_request(){ # host, path: a plain HTTP request through the VPN with this Host; prints the reply's last line
  adb shell "printf 'GET $2 HTTP/1.0\r\nHost: $1\r\n\r\n' | nc -w 8 93.184.215.14 80" 2>/dev/null | tr -d '\r'
}
add_site_rule(){ # site, target label
  wait_until 5 tap_text "Choose a route for a website" || { echo "  (no website route entry: $(screen_text | cut -c1-160))"; return 1; }; sleep 2
  tap_exact "Website" || true; sleep 1; adb shell input text "$1"; sleep 1
  adb shell input keyevent KEYCODE_BACK; sleep 1   # closes the keyboard
  tap_exact "$2" || echo "  (no $2 choice)"; sleep 1
}
rules_dns_case(){
  fresh_app
  open_link "vless://$U@$ADDR:$PA?$WSQ#smoke-rules" 0; sleep 3
  adb shell am start -W -n $PKG/com.v2ray.ang.ui.routing.RoutingSettingActivity >/dev/null 2>&1; sleep 2
  add_site_rule "notasite" "Block"; tap_exact "Save"; sleep 1
  check "website route: a wrong entry is explained, not saved" sh -c "echo \"\$1\" | grep -q 'Not a website: notasite'" _ "$(screen_text)"
  shot rules-1-wrong; tap_exact "Cancel"; sleep 1
  add_site_rule "https://www.smoke-block.tim3.org/page" "Block"; shot rules-2-dialog; tap_exact "Save"; sleep 2
  add_site_rule "example.org" "Direct"; tap_exact "Save"; sleep 2
  adb shell am force-stop $PKG; adb shell am start -W -n $PKG/com.v2ray.ang.ui.routing.RoutingSettingActivity >/dev/null 2>&1; sleep 2
  local text; text=$(screen_text); shot rules-3-saved
  echo "  routing screen: $(echo "$text" | cut -c1-420)"
  check "website route: both are saved after reopening" sh -c "echo \"\$1\" | grep -q 'smoke-block.tim3.org → Block' && echo \"\$1\" | grep -q 'example.org → Direct'" _ "$text"
  # DNS choice
  adb shell am start -W -n $PKG/com.v2ray.ang.ui.settings.SettingsActivity >/dev/null 2>&1; sleep 2
  scroll_tap_exact "DNS" || echo "  (no DNS entry)"; sleep 2; shot dns-1-choices
  tap_text "AdGuard (blocks ads)" || echo "  (no AdGuard choice)"; sleep 2
  text=$(screen_text); shot dns-2-chosen
  check "dns: the choice is shown" sh -c "echo \"\$1\" | grep -q '\"DNS\" \"AdGuard (blocks ads)\"'" _ "$text"
  as_select_main smoke-rules
  tap_text "Start service"; wait_until 20 tun_up; sleep 4
  local ok blocked direct
  ok=$(host_request smoke-free.tim3.org /smoke-rule-free | tail -1)
  blocked=$(host_request smoke-block.tim3.org /smoke-rule-block | tail -1)
  local sub; sub=$(host_request m.smoke-block.tim3.org /smoke-rule-block-sub | tail -1)
  direct=$(host_request example.org / | grep -o '<title>[^<]*' | head -1)
  echo "  no rule: ${ok:-none}; Block: ${blocked:-none}; Block, subdomain: ${sub:-none}; Direct: ${direct:-none}"
  check "website route: a site without a rule goes through the VPN" grep -qx /smoke-rule-free web.log
  check "website route: a blocked site and its subdomain reach nothing" sh -c "! grep -q '^/smoke-rule-block' web.log"
  check "website route: a Direct site skips the VPN (the real site answers)" sh -c "echo '$direct' | grep -qi 'Example Domain'"
  local d1 d2; d1=$(timeout 20 adb shell ping -c 1 -W 3 example.org 2>&1 | tr -d '\r' | head -1); d2=$(timeout 20 adb shell ping -c 1 -W 3 doubleclick.net 2>&1 | tr -d '\r' | head -1)
  echo "  dns with AdGuard: $d1 | $d2"
  check "dns: names resolve with the chosen DNS" sh -c "echo '$d1' | grep -q '^PING example.org ('"
  # AdGuard answers 0.0.0.0 for ad names; ping prints that as 127.0.0.1. No other DNS server is reachable in this test.
  check "dns: the chosen DNS is really used (AdGuard gives ad names no address)" sh -c "echo '$d2' | grep -qE '\((0\.0\.0\.0|127\.0\.0\.1)\)|unknown host|No address'"
  battery_gate rules
  as_stop
}

ssh_key_case(){
  ssh_ready || { echo "SKIP ssh keys: needs the SSH test servers"; return; }
  [ -r $SSH_LOG/ck_ed25519 ] || { echo "FAIL ssh keys: no client keys on the runner"; fail=1; return; }
  local pin k n; pin=$(ssh-keygen -lf $SSH_LOG/hk_ed25519.pub | awk '{print $2}')
  for n in ed25519 rsa ecdsa; do
    k=$(urlq "$(cat $SSH_LOG/ck_$n)")
    run_link "key$n" "ssh://$SSH_USER:@$ADDR:2299?key=$k&hostkey=$(urlq "$pin")#smoke-key$n" "/smoke-key$n" || true
  done
  k=$(urlq "$(cat $SSH_LOG/ck_ed25519_pass)")
  run_link keypass "ssh://$SSH_USER:@$ADDR:2299?key=$k&keypass=Key-Pass-1#smoke-keypass" /smoke-keypass || true
  battery_gate ssh-key
  # another server key than the pinned one: refused, and the message says which key was seen
  adb shell am force-stop $PKG; sleep 1
  open_link "ssh://$SSH_USER:$SSH_PASS@$ADDR:2299?hostkey=$(urlq "SHA256:$(printf x | openssl dgst -sha256 -binary | base64 | tr -d =)")#smoke-badpin"
  local i text=""; for i in $(seq 1 25); do sleep 2; text=$(screen_text); echo "$text" | grep -q "Could not connect" && break; done
  shot ssh-pin-refused
  local msg; msg=$(adb shell cat /sdcard/ui.xml 2>/dev/null | grep -o 'TIM3Ray [0-9][^"]\{0,400\}' | head -1)
  echo "  message: $msg"
  check "ssh pinned key: a different server is refused, with the key it sent" sh -c "echo \"\$1\" | grep -q 'not the one saved in this config' && echo \"\$1\" | grep -qF '$pin'" _ "$msg"
  check "ssh pinned key: the VPN is stopped" sh -c "! adb shell ip -o link 2>/dev/null | grep -qE '^[0-9]+: tun[0-9]+'"
  tap_text "Close"; sleep 1
  bar=$(screen_text); shot button-5-failed
  check "button: says it could not connect after a failure" sh -c "echo \"\$1\" | grep -q 'Connection failed'" _ "$bar"
}
adb root >/dev/null 2>&1; sleep 3; adb wait-for-device
connect_button_case
no_internet_case
notification_case
rules_dns_case
ssh_key_case

# ---- promo flow with the LIVE promo (the runner has internet; the test tunnel cannot carry HTTPS, so the
# app falls back to direct after the tunnel attempt): nothing may pop before connecting, it must pop after,
# and on a reconnect it must pop again only for frequency "every". Skipped when no promo is live. ----
promo_case(){
  local info; info=$(curl -s -m 15 https://api.tim3.org/promo.json | python3 -c '
import json,re,sys
try: p=json.load(sys.stdin)
except Exception: p={}
if not p.get("active"): print("none"); sys.exit()
words=sorted(re.findall(r"[A-Za-z0-9]{4,}", (p.get("title") or "")+" "+(p.get("text") or "")), key=len, reverse=True)
print((words[0] if words else "-"), p.get("frequency") or "every", int(p.get("skip_after") or 0), int(p.get("gap_minutes") or 0), 1 if p.get("image") else 0)')
  if [ "$info" = none ] || [ -z "$info" ]; then echo "SKIP promo: no live promo right now"; return; fi
  local word freq skip gap img; read -r word freq skip gap img <<< "$info"
  [ "$word" = "-" ] && { echo "SKIP promo: live promo has no text to find on screen"; return; }
  echo "  live promo: frequency=$freq gap_minutes=$gap skip_after=$skip image=$img, looking for \"$word\" on screen"
  # fresh app data, so "once"/"daily" have not been used up by the earlier cases
  adb shell pm clear $PKG >/dev/null 2>&1
  adb shell appops set $PKG ACTIVATE_VPN allow; adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null
  adb shell am start -W -n $PKG/com.v2ray.ang.ui.main.MainActivity >/dev/null 2>&1
  sleep 15; shot promo-1-before-connect
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml > "$W/ui.xml"
  local tab_xy; tab_xy=$(python3 - "$W/ui.xml" <<'PY'
import sys, re, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[1]).getroot().iter("node"):
    if n.get("text") == "Config":
        a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds"))); print((a + c) // 2, (b + d) // 2); break
PY
)
  check "promo: nothing pops before connecting (internet available, VPN off)" sh -c "! (adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml) | grep -qF '$word'"
  local link="vless://$U@$ADDR:$PA?path=%2Fxvlessntls&security=none&encryption=none&host=my.tim3.org&type=ws#smoke-promo"
  local enc; enc=$(python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=''))" "$link")
  promo_seen(){ local i; for i in $(seq 1 $1); do sleep 2; screen_text | grep -qF "$word" && return 0; done; return 1; }
  adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$enc&connect=1' $PKG" >/dev/null 2>&1
  check "promo: pops after connecting" promo_seen 30
  shot promo-2-after-connect
  # it has to be closed before the app can be used: nothing behind it can be reached
  check "promo: the screen behind it is out of reach" sh -c "! (adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml) | grep -qE 'Stop service|text="Connected"'"
  [ -n "$tab_xy" ] && adb shell input tap $tab_xy; sleep 1
  local cdir=/data/data/$PKG/cache/tim3-promo cached=""
  if [ "$img" = 1 ]; then
    cached=$(adb shell "stat -c '%n %s %Y' $cdir/*.img 2>/dev/null" | tr -d '\r')
    echo "  picture cache: ${cached:-none}"
    echo "  adb shell user: $(adb shell id -un 2>&1 | tr -d '\r')"
    echo "  app cache folder: $(adb shell "ls -la /data/data/$PKG/cache /data/data/$PKG/cache/tim3-promo" 2>&1 | tr -d '\r' | tr '\n' ' ' | cut -c1-700)"
    echo "  app log: $(adb logcat -d 2>/dev/null | grep -E 'my\.tim3\.ray' | grep -iE 'promo|URL|bytes|image' | tail -8 | tr '\n' ' ' | cut -c1-1500)"
    local iurl; iurl=$(curl -s -m 15 https://api.tim3.org/promo.json | python3 -c 'import json,sys; print(json.load(sys.stdin).get("image") or "")')
    echo "  live picture: $(curl -sI -m 20 "$iurl" | tr -d '\r' | grep -iE '^(HTTP|content-length|content-type)' | tr '\n' ' ')"
    check "promo: picture saved once in the app cache (one file)" sh -c "[ \$(adb shell 'ls $cdir 2>/dev/null' | tr -d '\r' | grep -c '\.img\$') = 1 ]"
  fi
  sleep $((skip + 2)); tap_text "Close"; sleep 2
  check "promo: a tap beside it did not reach the app (still on Home)" bar_says '"Connected"' 4
  check "promo: Close closes it" sh -c "! (adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml) | grep -qF '$word'"
  # reconnect inside the same screen session (one-tap link again = restart on the selected server)
  adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$enc&connect=1' $PKG" >/dev/null 2>&1
  if [ "$freq" = every ] && [ "$gap" -gt 0 ]; then
    check "promo: stays away on reconnect within its ${gap}-minute gap" sh -c "sleep 30; ! (adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml) | grep -qF '$word'"
  elif [ "$freq" = every ]; then
    check "promo: pops again on reconnect (frequency every, no gap)" promo_seen 30
    if [ -n "$cached" ]; then
      check "promo: second showing reused the cached picture (not downloaded again)" sh -c "[ \"\$(adb shell \"stat -c '%n %s %Y' $cdir/*.img 2>/dev/null\" | tr -d '\r')\" = '$cached' ]"
    fi
  else
    check "promo: stays away on reconnect (frequency $freq)" sh -c "sleep 30; ! (adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml) | grep -qF '$word'"
  fi
  shot promo-3-reconnect
}
earlier promo_case

# ---- battery: what the app has scheduled with the system while connected (evidence, not a gate).
# Expected: WorkManager's daily stats job only; no repeating alarms of ours; no wake lock held. ----
battery_report(){
  local uid; uid=$(adb shell cmd package list packages -U $PKG | tr -d '\r' | grep -m1 -oE 'uid:[0-9]+' | cut -d: -f2)
  echo "  battery: app uid=${uid:-unknown}"
  echo "  battery: app jobs scheduled: $(adb shell dumpsys jobscheduler | tr -d '\r' | grep -E "^ *JOB #.* $PKG/" | sed -E 's/.* ([^ ]+\/[^ }]+).*/\1/' | sort | uniq -c | tr -s ' ' | tr '\n' ';')"
  echo "  battery: alarms set by the app: $(adb shell dumpsys alarm | grep -cE "^ *(RTC|ELAPSED)[A-Z_]* #[0-9]+: Alarm\{[^}]*$PKG")"
  echo "  battery: wake locks held now: $(adb shell dumpsys power | grep -i 'Wake Locks' -A40 | grep -c "$PKG")"
}
earlier battery_report

# ---- screenshots of the main screens, for a look at the UI ----
adb shell am force-stop $PKG; adb shell am start -W -n $PKG/com.v2ray.ang.ui.main.MainActivity >/dev/null 2>&1; sleep 3; shot main
adb shell am start -W -n $PKG/com.v2ray.ang.ui.settings.SettingsActivity >/dev/null 2>&1; sleep 2; shot settings
adb shell am start -W -n $PKG/com.v2ray.ang.ui.AboutActivity >/dev/null 2>&1; sleep 2; shot about

adb shell am force-stop $PKG
[ -n "${MUX:-}" ] && { echo "  requests inside a shared connection: $(grep -c "common/mux: received request" server.log)"; check "the connections were really shared (mux $MUX)" grep -q "common/mux: received request" server.log; }
echo "server saw: $(grep -c ' accepted ' server.log) accepted connections; target saw: $(sort web.log | uniq -c | tr '\n' ' ')"
[ $fail = 0 ] && echo "SMOKE TEST: ALL PASS" || { echo "SMOKE TEST: FAILED"; tail -5 server.log; exit 1; }
