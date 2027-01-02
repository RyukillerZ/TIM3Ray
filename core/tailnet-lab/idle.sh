#!/bin/bash
# What an idle Tailscale client sends and receives: the phone's node in its own network namespace, counted on its link.
# Control server: headscale on this machine; relays: Tailscale's public ones, as real users have.
set -u; MIN=${MIN:-20}
curl -fsSL "$(curl -fsSL https://pkgs.tailscale.com/stable/?mode=json | python3 -c 'import json,sys;print("https://pkgs.tailscale.com/stable/"+json.load(sys.stdin)["Tarballs"]["amd64"])')" | tar xz --strip-components=1; ./tailscale version | head -1
V=$(gh api repos/juanfont/headscale/releases/latest -q .tag_name | tr -d v); curl -fsSL -o hs "https://github.com/juanfont/headscale/releases/download/v$V/headscale_${V}_linux_amd64"; chmod +x hs; echo "headscale $V"
ip netns add ph; ip link add v0 type veth peer name p0 netns ph; ip addr add 10.77.0.1/24 dev v0; ip link set v0 up; ip -n ph addr add 10.77.0.2/24 dev p0; ip -n ph link set p0 up; ip -n ph link set lo up; ip -n ph route add default via 10.77.0.1
sysctl -qw net.ipv4.ip_forward=1; iptables -I FORWARD -j ACCEPT; iptables -t nat -A POSTROUTING -s 10.77.0.0/24 -j MASQUERADE; mkdir -p /etc/netns/ph hsd; echo "nameserver 8.8.8.8" > /etc/netns/ph/resolv.conf
cat > hs.yaml <<Y
server_url: http://10.77.0.1:8080
listen_addr: 0.0.0.0:8080
metrics_listen_addr: 127.0.0.1:9090
noise: {private_key_path: $PWD/hsd/noise.key}
prefixes: {v4: 100.64.0.0/10, v6: fd7a:115c:a1e0::/48}
derp: {server: {enabled: false}, urls: ["https://controlplane.tailscale.com/derpmap/default"], auto_update_enabled: false}
database: {type: sqlite, sqlite: {path: $PWD/hsd/db.sqlite}}
unix_socket: $PWD/hsd/s.sock
dns: {magic_dns: false, override_local_dns: false, base_domain: t.example}
Y
./hs -c hs.yaml serve > hs.log 2>&1 & sleep 6; ./hs -c hs.yaml users create u >/dev/null 2>&1; K=$(./hs -c hs.yaml preauthkeys create -u 1 --reusable -e 24h 2>/dev/null | grep -oE '[A-Za-z0-9_-]{40,}' | tail -1); [ -n "$K" ] || { tail -20 hs.log; exit 1; }
node(){ $3 ./tailscaled --tun=userspace-networking --statedir=$PWD/st$1 --state=$PWD/st$1/s --socket=$PWD/st$1.sock --port=$2 > ts$1.log 2>&1 & sleep 3; $3 ./tailscale --socket=$PWD/st$1.sock up --login-server=http://10.77.0.1:8080 --authkey="$K" --hostname=$1 --timeout=60s; }
node phone 41001 "ip netns exec ph"; node pc 41002 ""; A=$(./tailscale --socket=$PWD/stphone.sock ip -4); echo "phone is $A"
ip netns exec ph python3 -m http.server 8123 --bind 127.0.0.1 >/dev/null 2>&1 &
sleep 5; ./tailscale --socket=$PWD/stpc.sock ping -c 3 $A | tail -2
ask(){ echo -e "GET / HTTP/1.0\r\n\r\n" | timeout 10 ./tailscale --socket=$PWD/stpc.sock nc $A 8123 | head -1; }
echo "from the other device to a server on the phone (127.0.0.1:8123): $(ask)"
count(){ # name, minutes
  sleep 60; local c0 c1; c0=$(ps -o cputimes= -C tailscaled | head -1); timeout $(($2*60)) ip netns exec ph tcpdump -i p0 -n -tt -l 2>/dev/null > cap.txt; c1=$(ps -o cputimes= -C tailscaled | head -1)
  python3 - "$1" $2 <<'PY'
import sys, collections
m = int(sys.argv[2]); L = [l.split() for l in open("cap.txt") if " IP" in l]; T = [float(l[0]) for l in L]; t0 = T[0] if T else 0; aw = e = b = last = 0; end = t0 + m * 60
for x in T: b += x - last > 10; last = x; aw += max(0, min(x + 10, end) - max(x, e)); e = max(e, x + 10)
print(f"IDLE {sys.argv[1]:44s} packets {len(T)} ({len(T)/m:.1f}/min), wake-ups {b} ({b/m:.1f}/min), radio {100*aw/(m*60):.0f}%")
kind = collections.Counter((next((w for w in l[2:5] if not w.startswith("10.77.0.2") and w not in (">", "IP")), "?")).rstrip(":") for l in L); print("   ", kind.most_common(6))
PY
}
count "nothing used" $MIN
( while :; do echo; sleep 300; done | ./tailscale --socket=$PWD/stpc.sock nc $A 8123 >/dev/null 2>&1 ) & count "the other device keeps asking every 5 min" 10
echo "after all that, from the other device: $(ask)"; grep -iE "derp.*connected|home is now" tsphone.log | tail -2 | cut -c1-160
pkill tailscaled; pkill hs; exit 0
