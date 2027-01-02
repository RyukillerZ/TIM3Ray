#!/bin/bash
# What an idle Tailscale client sends and receives: the phone's node in its own network namespace, counted on its link.
# Control server: headscale on this machine; relays: Tailscale's public ones, as real users have.
set -u; MIN=${MIN:-20}
. core/tailnet-lab/common.sh
ip netns add ph; ip link add v0 type veth peer name p0 netns ph; ip addr add 10.77.0.1/24 dev v0; ip link set v0 up; ip -n ph addr add 10.77.0.2/24 dev p0; ip -n ph link set p0 up; ip -n ph link set lo up; ip -n ph route add default via 10.77.0.1
sysctl -qw net.ipv4.ip_forward=1; iptables -I FORWARD -j ACCEPT; iptables -t nat -A POSTROUTING -s 10.77.0.0/24 -j MASQUERADE; mkdir -p /etc/netns/ph; echo "nameserver 8.8.8.8" > /etc/netns/ph/resolv.conf
head_up http://10.77.0.1:8080
node phone 41001 "ip netns exec ph env ${NOLOG:+TS_NO_LOGS_NO_SUPPORT=true}" http://10.77.0.1:8080; node pc 41002 "" http://10.77.0.1:8080; A=$(./tailscale --socket=$W/stphone.sock ip -4); echo "phone is $A"
ip netns exec ph python3 -m http.server 8123 --bind 127.0.0.1 >/dev/null 2>&1 &
sleep 5; ./tailscale --socket=$W/stpc.sock ping -c 3 $A | tail -2
echo "from the other device to a server on the phone (127.0.0.1:8123): $(ask $A)"
count(){ # name, minutes
  sleep 60; local c0 c1; c0=$(ps -o cputimes= -C tailscaled | head -1); timeout $(($2*60)) ip netns exec ph tcpdump -i p0 -n -tt -l 2>/dev/null > cap.txt; c1=$(ps -o cputimes= -C tailscaled | head -1)
  python3 - "$1" $2 <<'PY'
import sys, collections
m = int(sys.argv[2]); L = [l.split() for l in open("cap.txt") if " IP" in l]
def host(l): return next((w for w in (l[2], l[4].rstrip(":")) if not w.startswith("10.77.0.2.")), "?")
def show(name, T):
    if not T: print(f"IDLE {name:58s} no packets"); return
    end = T[0] + m * 60; aw = e = b = last = 0
    for x in T: b += x - last > 10; last = x; aw += max(0, min(x + 10, end) - max(x, e)); e = max(e, x + 10)
    print(f"IDLE {name:58s} packets {len(T)/m:5.1f}/min, separate wake-ups {b/m:.1f}/min, radio {100*aw/(m*60):.0f}%")
show(sys.argv[1] + " | everything", [float(l[0]) for l in L])
show(sys.argv[1] + " | without our own test control server", [float(l[0]) for l in L if ":8080" not in " ".join(l) and ".8080" not in " ".join(l[2:5])])
for h, n in collections.Counter(map(host, L)).most_common(5):
    T = [float(l[0]) for l in L if host(l) == h]; show(sys.argv[1] + " | only " + h, T); g = sorted(y - x for x, y in zip(T, T[1:]) if y - x > 2); print("      usual gap", round(g[len(g)//2], 1) if g else "-", "s")
PY
}
count "nothing used" $MIN
[ -n "${NOLOG:-}" ] && { pkill tailscaled; pkill hs; exit 0; }
( while :; do ask $A >/dev/null; sleep 300; done ) >/dev/null 2>&1 & BG=$!; count "the other device keeps asking every 5 min" 10
echo "after all that, from the other device: $(ask $A)"; grep -iE "derp.*connected|home is now" tsphone.log | tail -2 | cut -c1-160
kill $BG; pkill tailscaled; pkill hs; exit 0
