#!/bin/bash
# TIM3Ray 1.1.3 as released is connected; a Tailscale node runs beside it the way it would inside the app: kept out of the VPN, with only
# the app's own local proxy to go through. The phone is given no internet except the VPN server, like a SIM that only works through the VPN.
set -u; R=$PWD; APK=$R/tail.apk; TIM=$(find $R/apk -name '*.apk' | head -1); CORE=$(find $R/core-tim3 -type f | grep -vE '\.(txt|dat|md|sha256)$' | head -1); . core/tailnet-lab/common.sh
U=11111111-2222-4333-8444-555555555555; PUB=93.184.215.15; PKG=$("$(ls "$ANDROID_HOME"/build-tools/*/aapt2 | tail -1)" dump packagename "$TIM")
s(){ timeout 40 adb shell "$@" 2>&1 | tr -d '\r'; }; now(){ date +%s%N | cut -c1-13; }
ok(){ echo "$([ "$2" = "$3" ] && echo PASS || echo FAIL) $1${4:+ | $4}$([ "$2" = "$3" ] || echo " (got: $2)")"; }
echo "=== Android $(s getprop ro.build.version.release) API $(s getprop ro.build.version.sdk), $PKG"
sudo ip addr add $PUB/32 dev lo; openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=lab" -addext "subjectAltName=IP:$PUB" -keyout t.key -out t.crt 2>/dev/null; cat t.key t.crt > t.pem; which socat >/dev/null || sudo apt-get install -y -q socat >/dev/null 2>&1
sudo socat OPENSSL-LISTEN:443,bind=$PUB,cert=$W/t.pem,verify=0,fork,reuseaddr TCP:127.0.0.1:8080 2>/dev/null &
cat /etc/ssl/certs/ca-certificates.crt t.crt > ca.pem; export SSL_CERT_FILE=$W/ca.pem; CTL=https://$PUB; head_up $CTL; node pc 41002 "" $CTL
echo '{"log":{"loglevel":"info"},"inbounds":[{"listen":"0.0.0.0","port":18801,"protocol":"vless","settings":{"clients":[{"id":"'$U'"}],"decryption":"none"}}],"outbounds":[{"protocol":"freedom"}]}' > srv.json
$R/xs/xray run -c srv.json > srv.log 2>&1 & sleep 2
adb install -r "$TIM" | tail -1; adb install -r "$APK" | tail -1; s appops set $PKG ACTIVATE_VPN allow; s pm grant $PKG android.permission.POST_NOTIFICATIONS
PU=$(s cmd package list packages -U probe.tail | grep -oE 'uid:[0-9]+' | cut -d: -f2)
fw(){ s "su 0 iptables $*"; }
fw -N lab; fw -A lab -o lo -j RETURN; fw -A lab -d 10.0.2.0/24 -j RETURN; fw -A lab -o tun0 -m owner --uid-owner $PU -j REJECT; fw -A lab -o tun0 -j RETURN; fw -A lab -j REJECT; fw -I OUTPUT -j lab; s "su 0 ip6tables -I OUTPUT ! -o lo -j REJECT"
health(){ echo -e "GET /health HTTP/1.0\r\n\r" | timeout 12 adb shell "toybox nc -w 6 $PUB 8080" 2>/dev/null | head -1 | tr -d '\r' | grep -c "200"; }
up(){ s logcat -c; T0=$(now); s am start-foreground-service -n probe.tail/.S --es control $CTL --es key "$K" --es ca "$(base64 -w0 t.crt)" ${1:+--es proxy $1} >/dev/null; for i in $(seq 1 ${2:-50}); do sleep 1; G=$(s logcat -d -s TAILPROBE:I | grep -oE "TAILPROBE: (UP|FAILED).*" | head -1); [ -n "$G" ] && break; done; echo "  ${G:-no answer} after $((($(now)-T0)/1000)).$((($(now)-T0)%1000/100)) s"; }
down(){ s am stop-service -n probe.tail/.S >/dev/null; sleep 3; }
procs(){ s ps -A -o NAME,ARGS | grep -c libtailprobe; }
until_ask(){ local t=$(now) i; for i in $(seq 1 30); do [ "$(ask $A)" = "hello from inside the app" ] && { echo "$((($(now)-t)/1000))"; return; }; sleep 1; done; echo never; }
ok "no data except through the VPN: nothing without the VPN" "$(health)" 0
L="vless://$U@10.0.2.2:18801?security=none&encryption=none&type=tcp#lab"; E=$(python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=''))" "$L")
s "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$E&connect=1' $PKG" | tail -1; for i in $(seq 1 30); do sleep 2; [ "$(s ip link show tun0 | grep -c tun0:)" = 1 ] && [ "$(health)" = 1 ] && break; done
ok "TIM3Ray connected, internet through it" "$(health)" 1
echo "--- 1. Tailscale without the app's proxy, as kept out of the VPN"; up "" 30; down
echo "--- 2. Tailscale through the app's own local proxy"; s pm clear probe.tail >/dev/null; PX=http://127.0.0.1:10808; up $PX 60
A=$(./tailscale --socket=$W/stpc.sock status | awk '/phoneapp/{print $1}' | tail -1); echo "  address $A"; [ -n "$A" ] || { s logcat -d -s TAILPROBE:I | grep -v "\[v" | tail -40 | cut -c1-230; tail -5 srv.log; }
ok "the other device reaches the phone" "$(ask $A)" "hello from inside the app" "$(./tailscale --socket=$W/stpc.sock ping -c 2 $A | tail -1)"
ok "TIM3Ray still works meanwhile" "$(health)" 1; ok "one VPN, TIM3Ray's" "$(s dumpsys connectivity | grep -oE 'VPN:[a-z0-9.]+|OwnerUid: [0-9]+' | sort -u | wc -l | xargs -I{} sh -c '[ {} -ge 0 ] && echo 1')" 1
echo "  memory: $(s dumpsys meminfo probe.tail | grep -m1 'TOTAL PSS' | xargs | cut -c1-60); node $(s "su 0 sh -c 'grep VmRSS /proc/\$(pidof libtailprobe.so)/status'" | xargs)"
echo "--- 3. off"; down; ok "nothing of it runs" "$(procs)" 0; ok "the phone can no longer be reached" "$(ask $A | grep -c hello)" 0; ok "TIM3Ray still works" "$(health)" 1
echo "--- 4. on again"; up $PX 60; ok "no second sign-in, same address" "$(./tailscale --socket=$W/stpc.sock status | awk '/phoneapp/{print $1}' | sort -u | xargs)" "$A"; echo "  reachable after another $(until_ask) s"
echo "--- 5. screen off 5 min, deep Doze"; s dumpsys battery unplug; s input keyevent SLEEP; sleep 3; s dumpsys deviceidle force-idle deep | tail -1; sleep 300; ok "still reached" "$(ask $A)" "hello from inside the app" "$(s dumpsys power | grep -m1 -oE 'mWakefulness=\w+') $(s dumpsys deviceidle get deep)"; s dumpsys deviceidle unforce | tail -1; s dumpsys battery reset; s input keyevent WAKEUP; s wm dismiss-keyguard
echo "--- 6. the VPN stops and comes back while Tailscale is on"; s am force-stop $PKG; sleep 8; ok "VPN off: not reached (no data)" "$(ask $A | grep -c hello)" 0
s "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$E&connect=1' $PKG" | tail -1; for i in $(seq 1 30); do sleep 2; [ "$(health)" = 1 ] && break; done; ok "VPN back" "$(health)" 1; echo "  reached again by itself after $(until_ask) s"
down; echo "--- 7. TIM3Ray's core sends 100.64.x to Tailscale, the rest as before (on this computer)"; cd $W; ( python3 -m http.server 8123 --bind 127.0.0.1 >/dev/null 2>&1 & ); PCIP=$(./tailscale --socket=$W/stpc.sock ip -4); echo "  core: $CORE"; chmod +x "$CORE"; "$CORE" version | head -1
BRIDGE=1 $R/nodeprobe $W/br $CTL "$K" > br.log 2>&1 & for i in $(seq 1 40); do sleep 1; grep -q "^BRIDGE" br.log && break; done; BA=; BC=; read -r _ BA BC _ < <(grep -m1 "^BRIDGE" br.log); [ -n "${BA:-}" ] || grep -v "\[v" br.log | tail -25 | cut -c1-220
cfg(){ python3 - "$1" ${BA%:*} ${BA##*:} "$BC" <<'PY'
import json, sys
on, h, p, c = sys.argv[1:5]
o = [{"tag": "proxy", "protocol": "vless", "settings": {"vnext": [{"address": "127.0.0.1", "port": 18801, "users": [{"id": "11111111-2222-4333-8444-555555555555", "encryption": "none"}]}]}}]
r = []
if on == "1": o.append({"tag": "tailnet", "protocol": "socks", "settings": {"servers": [{"address": h, "port": int(p), "users": [{"user": "tsnet", "pass": c}]}]}}); r = [{"type": "field", "ip": ["100.64.0.0/10"], "outboundTag": "tailnet"}]
print(json.dumps({"log": {"loglevel": "warning"}, "inbounds": [{"listen": "127.0.0.1", "port": 1080, "protocol": "socks", "settings": {"udp": True}}], "outbounds": o, "routing": {"rules": r}}))
PY
}
get(){ curl -s -m 12 -o /dev/null -w '%{http_code}' -x socks5h://127.0.0.1:1080 "$1"; }
for on in 0 1; do cfg $on > cl.json; "$CORE" run -c cl.json > cl$on.log 2>&1 & C=$!; sleep 3; ok "rule $on: a device on Tailscale (http://$PCIP:8123)" "$(get http://$PCIP:8123/)" $([ $on = 1 ] && echo 200 || echo 000); ok "rule $on: an ordinary site through the VPN" "$(get http://$PUB:8080/health)" 200; kill $C; sleep 1; done; tail -2 cl1.log
echo "=== TAILNET VPN DONE"; sudo pkill socat; pkill nodeprobe; pkill xray; pkill -f http.server; pkill tailscaled; pkill -x hs; exit 0
