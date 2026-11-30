#!/bin/bash
# Verifies the patched TIM3Ray core's strx-httpupgrade client transport against a server
# that speaks STANDARD Xray httpupgrade (what TIM3VPN runs). Proves:
#   1) empty payload  -> behaves like standard httpupgrade (backward compatible)
#   2) payload+[split] -> fragmented custom request is still accepted by a standard server
#
# usage: test-strx.sh <client-xray (patched)> <server-xray (standard release)>
#   ADDR=<server address the client dials> (default my.tim3.org; must resolve to 127.0.0.1)
set -u
CLIENT=$(realpath "$1"); SERVER=$(realpath "$2")
ADDR=${ADDR:-my.tim3.org}
W=$(mktemp -d); cd "$W"
U=11111111-2222-4333-8444-555555555555
PS=18901; WEB=18909
mkdir www; echo TIM3-STRX-OK > www/index.html
python3 -m http.server $WEB --bind 127.0.0.1 --directory www >/dev/null 2>&1 & PIDS=$!
cleanup(){ kill $PIDS 2>/dev/null; rm -rf "$W"; }; trap cleanup EXIT

# Server: STANDARD xray, VLESS over httpupgrade (no TLS), path /xvless-hup
cat > server.json <<J
{"log":{"loglevel":"warning"},
 "inbounds":[
  {"tag":"hup","listen":"127.0.0.1","port":$PS,"protocol":"vless",
   "settings":{"clients":[{"id":"$U"}],"decryption":"none"},
   "streamSettings":{"network":"httpupgrade","security":"none",
     "httpupgradeSettings":{"path":"/xvless-hup"}}}],
 "outbounds":[{"protocol":"freedom"}]}
J
"$SERVER" run -c server.json > server.log 2>&1 & PIDS="$PIDS $!"
sleep 1.5

# Client: patched core, network "strx-httpupgrade" with strxSettings
client(){ # name socksport payload-json
cat > "c_$1.json" <<J
{"log":{"loglevel":"warning"},
 "inbounds":[{"tag":"socks","listen":"127.0.0.1","port":$2,"protocol":"socks","settings":{"auth":"noauth","udp":true}}],
 "outbounds":[{"tag":"proxy","protocol":"vless",
   "settings":{"vnext":[{"address":"$ADDR","port":$PS,"users":[{"id":"$U","encryption":"none"}]}]},
   "streamSettings":{"network":"strx-httpupgrade","security":"none",
     "strxSettings":{"path":"/xvless-hup","host":"$ADDR"$3}}}]}
J
}
client empty 18911 ''
# strx-style payload: headers (with Upgrade) in fragment 1, blank line after [split].
# The core expands [path]/[host]/[crlf], auto-injects Sec-WebSocket-* into the
# Upgrade fragment, and writes each [split] fragment as its own TCP segment.
client payload 18912 ',"payload":"GET [path] HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf][split][crlf]"'

fail=0
for n in empty payload; do
  sp=$(grep -o '"port":189[0-9]*,"protocol":"socks"' "c_$n.json" | grep -o '189[0-9]*')
  "$CLIENT" run -c "c_$n.json" > "c_$n.log" 2>&1 & cp=$!
  sleep 2
  body=$(curl -s -m 8 --noproxy '' --socks5-hostname 127.0.0.1:$sp http://127.0.0.1:$WEB/ || true)
  kill $cp 2>/dev/null; wait $cp 2>/dev/null
  if [ "$body" = "TIM3-STRX-OK" ]; then res=PASS; else res=FAIL; fail=1; tail -3 "c_$n.log"; fi
  printf '%-6s strx-httpupgrade  payload=%-9s address=%s\n' "$res" "$n" "$ADDR"
done
[ $fail = 0 ] && echo "STRX TEST: ALL PASS" || { echo "STRX TEST: FAILED"; tail -8 server.log; exit 1; }
