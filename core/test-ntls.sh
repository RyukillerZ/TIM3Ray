#!/bin/bash
# Tests the TIM3Ray Xray core against a server laid out like TIM3VPN's non-TLS instances:
#   port A: VLESS TCP with path fallbacks -> WS (/xvlessntls) and HTTPUpgrade (/xvless-hup), PROXY protocol v2
#   port B: VLESS XHTTP (/xvless-xhttp-ntls)
# All without TLS and with encryption=none, reached through a public-looking address.
#
# usage: test-ntls.sh <client-xray> <server-xray> [control-xray]
#   ADDR=<server address the client dials> (default my.tim3.org; must resolve to 127.0.0.1)
#   control-xray: an unpatched upstream binary that must REFUSE the same client config
set -u
CLIENT=$(realpath "$1"); SERVER=$(realpath "$2"); CONTROL=${3:+$(realpath "$3")}
ADDR=${ADDR:-my.tim3.org}
W=$(mktemp -d); cd "$W"
U=11111111-2222-4333-8444-555555555555
PA=18801; PB=18802; WEB=18809
mkdir www; echo TIM3-NTLS-OK > www/index.html
python3 -m http.server $WEB --bind 127.0.0.1 --directory www >/dev/null 2>&1 & PIDS=$!
cleanup(){ kill $PIDS 2>/dev/null; rm -rf "$W"; }; trap cleanup EXIT

cat > server.json <<J
{"log":{"loglevel":"info"},
 "inbounds":[
  {"tag":"xray-nontls","listen":"127.0.0.1","port":$PA,"protocol":"vless",
   "settings":{"clients":[{"id":"$U"}],"decryption":"none",
     "fallbacks":[{"path":"/xvlessntls","dest":"@t3-ws","xver":2},{"path":"/xvless-hup","dest":"@t3-hup","xver":2}]},
   "streamSettings":{"network":"tcp","security":"none"}},
  {"tag":"ws","listen":"@t3-ws","protocol":"vless","settings":{"clients":[{"id":"$U"}],"decryption":"none"},
   "streamSettings":{"network":"ws","security":"none","wsSettings":{"path":"/xvlessntls","acceptProxyProtocol":true}}},
  {"tag":"hup","listen":"@t3-hup","protocol":"vless","settings":{"clients":[{"id":"$U"}],"decryption":"none"},
   "streamSettings":{"network":"httpupgrade","security":"none","httpupgradeSettings":{"path":"/xvless-hup","acceptProxyProtocol":true}}},
  {"tag":"xhttp","listen":"127.0.0.1","port":$PB,"protocol":"vless","settings":{"clients":[{"id":"$U"}],"decryption":"none"},
   "streamSettings":{"network":"xhttp","security":"none","xhttpSettings":{"path":"/xvless-xhttp-ntls","mode":"auto"}}}],
 "outbounds":[{"protocol":"freedom"}]}
J
"$SERVER" run -c server.json > server.log 2>&1 & PIDS="$PIDS $!"
sleep 1.5

# Client configs use the same flat outbound shape TIM3Ray generates (address/port/id/encryption).
client(){ # name port stream socksport
cat > "c_$1.json" <<J
{"log":{"loglevel":"warning"},
 "inbounds":[{"tag":"socks","listen":"127.0.0.1","port":$4,"protocol":"socks","settings":{"auth":"noauth","udp":true}}],
 "outbounds":[{"tag":"proxy","protocol":"vless",
   "settings":{"address":"$ADDR","port":$2,"id":"$U","encryption":"none","level":8},
   "streamSettings":$3}]}
J
}
client tcp   $PA '{"network":"tcp","security":"none"}' 18811
client ws    $PA '{"network":"ws","security":"none","wsSettings":{"path":"/xvlessntls","host":"my.tim3.org"}}' 18812
client hup   $PA '{"network":"httpupgrade","security":"none","httpupgradeSettings":{"path":"/xvless-hup","host":"my.tim3.org"}}' 18813
client xhttp $PB '{"network":"xhttp","security":"none","xhttpSettings":{"path":"/xvless-xhttp-ntls","host":"my.tim3.org","mode":"auto"}}' 18814

fail=0
for n in tcp ws hup xhttp; do
  sp=$(grep -o '"port":188[0-9]*,"protocol":"socks"' "c_$n.json" | grep -o '188[0-9]*')
  if [ -n "$CONTROL" ]; then
    if "$CONTROL" run -test -c "c_$n.json" 2>&1 | grep -q "prohibited"; then ctl="upstream refuses"; else ctl="UPSTREAM DID NOT REFUSE"; fail=1; fi
  else ctl="no control"; fi
  seen=$(grep -c " accepted " server.log)
  "$CLIENT" run -c "c_$n.json" > "c_$n.log" 2>&1 & cp=$!
  sleep 2
  # --noproxy '': NO_PROXY must not let curl skip the tunnel for a local target
  body=$(curl -s -m 8 --noproxy '' --socks5-hostname 127.0.0.1:$sp http://127.0.0.1:$WEB/ || true)
  kill $cp 2>/dev/null; wait $cp 2>/dev/null
  if [ "$body" = "TIM3-NTLS-OK" ] && [ "$(grep -c " accepted " server.log)" -gt "$seen" ]; then res=OK; else res=FAIL; fail=1; grep -iE "prohibited|failed" "c_$n.log" | tail -2; fi
  printf '%-4s vless/%-6s no TLS, encryption=none, address=%s  (%s)\n' "$res" "$n" "$ADDR" "$ctl"
done
[ $fail = 0 ] && echo "NTLS TEST: ALL PASS" || { echo "NTLS TEST: FAILED"; tail -5 server.log; exit 1; }
