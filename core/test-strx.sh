#!/bin/bash
# Verifies the patched TIM3Ray core's strx payload handling against a server that
# speaks STANDARD Xray httpupgrade (what TIM3VPN runs). strx distributes nodes as
# plain type=httpupgrade with the payload carried in the `path` field, so this test
# drives the client with network=httpupgrade and a [crlf]/[split] payload path.
#
# usage: test-strx.sh <client-xray (patched)> <server-xray (standard release)>
#   ADDR=<server address the client dials> (default my.tim3.org; must resolve to 127.0.0.1)
set -u
CLIENT=$(realpath "$1"); SERVER=$(realpath "$2")
ADDR=${ADDR:-my.tim3.org}
CLIENT_WAIT=${CLIENT_WAIT:-2}   # seconds for the client to start listening (raise it under qemu)
W=$(mktemp -d); cd "$W"
U=11111111-2222-4333-8444-555555555555
PS=18901; WEB=18909
mkdir www; echo TIM3-STRX-OK > www/index.html
python3 -m http.server $WEB --bind 127.0.0.1 --directory www >/dev/null 2>&1 & PIDS=$!
cleanup(){ kill $PIDS 2>/dev/null; rm -rf "$W"; }; trap cleanup EXIT

# Server: STANDARD xray, VLESS over httpupgrade (no TLS), real path /xvless-hup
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

client(){ # name socksport pathjson
cat > "c_$1.json" <<J
{"log":{"loglevel":"warning"},
 "inbounds":[{"tag":"socks","listen":"127.0.0.1","port":$2,"protocol":"socks","settings":{"auth":"noauth","udp":true}}],
 "outbounds":[{"tag":"proxy","protocol":"vless",
   "settings":{"vnext":[{"address":"$ADDR","port":$PS,"users":[{"id":"$U","encryption":"none"}]}]},
   "streamSettings":{"network":"httpupgrade","security":"none",
     "httpupgradeSettings":{"host":"$ADDR","path":$3}}}]}
J
}
# normal path (no markers) -> standard httpupgrade, must keep working
client normal 18911 '"/xvless-hup"'
# payload template: placeholders + auto-injected Sec-WebSocket-*. A standard server
# needs Connection+Upgrade, so a payload meant for a standard server includes them.
# (The decoy + [split] multi-request behaviour that strx nodes use needs a keep-alive
# server that answers the decoy; it is covered deterministically by the Go unit test
# transport/internet/httpupgrade/dialer_strx_test.go, run in the "test strx core" CI
# step, since a standard Xray httpupgrade server cannot answer a decoy request.)
client payload 18912 '"GET /xvless-hup HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf][crlf]"'

fail=0
for n in normal payload; do
  sp=$(grep -o '"port":189[0-9]*,"protocol":"socks"' "c_$n.json" | grep -o '189[0-9]*')
  "$CLIENT" run -c "c_$n.json" > "c_$n.log" 2>&1 & cp=$!
  sleep "$CLIENT_WAIT"
  body=$(curl -s -m 8 --noproxy '' --socks5-hostname 127.0.0.1:$sp http://127.0.0.1:$WEB/ || true)
  kill $cp 2>/dev/null; wait $cp 2>/dev/null
  if [ "$body" = "TIM3-STRX-OK" ]; then res=PASS; else res=FAIL; fail=1; grep -iE "strx request|fail" "c_$n.log" | tail -4; fi
  printf '%-6s httpupgrade path-mode=%-11s address=%s\n' "$res" "$n" "$ADDR"
done
[ $fail = 0 ] && echo "STRX TEST: ALL PASS" || { echo "STRX TEST: FAILED"; tail -8 server.log; exit 1; }
