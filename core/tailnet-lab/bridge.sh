#!/bin/bash
# TIM3Ray's own core sends 100.64.x (devices on the Tailscale network) to the local Tailscale node, everything else to the VPN as before.
set -u; R=$PWD; CORE=$(find $R/core-tim3 -type f | grep -vE '\.(txt|dat|md|sha256)$' | head -1); . core/tailnet-lab/common.sh
U=11111111-2222-4333-8444-555555555555; PUB=93.184.215.15; sudo ip addr add $PUB/32 dev lo
ok(){ echo "$([ "$2" = "$3" ] && echo PASS || echo FAIL) $1${4:+ | $4}$([ "$2" = "$3" ] || echo " (got: $2)")"; }
openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=lab" -addext "subjectAltName=IP:$PUB" -keyout t.key -out t.crt 2>/dev/null; cat t.key t.crt > t.pem; which socat >/dev/null || sudo apt-get install -y -q socat >/dev/null 2>&1
sudo socat OPENSSL-LISTEN:443,bind=$PUB,cert=$W/t.pem,verify=0,fork,reuseaddr TCP:127.0.0.1:8080 2>/dev/null &
cat /etc/ssl/certs/ca-certificates.crt t.crt > ca.pem; export SSL_CERT_FILE=$W/ca.pem; CTL=https://$PUB; head_up $CTL; node pc 41002 "" $CTL
echo '{"log":{"loglevel":"info"},"inbounds":[{"listen":"0.0.0.0","port":18801,"protocol":"vless","settings":{"clients":[{"id":"'$U'"}],"decryption":"none"}}],"outbounds":[{"protocol":"freedom"}]}' > srv.json
$R/xs/xray run -c srv.json > srv.log 2>&1 & sleep 2
cd $W; ( python3 -m http.server 8123 --bind 127.0.0.1 >/dev/null 2>&1 & ); PCIP=$(./tailscale --socket=$W/stpc.sock ip -4); echo "  core: $CORE"; chmod +x "$CORE"; "$CORE" version | head -1
sudo env BRIDGE=1 SSL_CERT_FILE=$SSL_CERT_FILE HOME=/root $R/nodeprobe $W/br $CTL "$K" > br.log 2>&1 & for i in $(seq 1 40); do sleep 1; grep -aq "^BRIDGE" br.log && break; done; BA=; BC=; read -r _ BA BC _ < <(grep -am1 "^BRIDGE" br.log); [ -n "${BA:-}" ] || grep -av "\[v" br.log | tail -25 | cut -c1-220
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
echo "=== BRIDGE DONE"; sudo pkill socat; sudo pkill nodeprobe; pkill xray; pkill -f http.server; pkill tailscaled; pkill -x hs; exit 0
