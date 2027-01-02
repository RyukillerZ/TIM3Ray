# A private Tailscale network for the tests: headscale here, Tailscale's public relays, as real users have. URL = how nodes reach it.
W=$PWD/lab; mkdir -p "$W/hsd"; cd "$W" || exit 1
curl -fsSL "https://pkgs.tailscale.com/stable/$(curl -fsSL 'https://pkgs.tailscale.com/stable/?mode=json' | python3 -c 'import json,sys;print(json.load(sys.stdin)["Tarballs"]["amd64"])')" | tar xz --strip-components=1; echo "tailscale $(./tailscale version | head -1)"
V=$(curl -fsSI https://github.com/juanfont/headscale/releases/latest | tr -d '\r' | sed -n 's|^location:.*/tag/v||Ip'); curl -fsSL -o hs "https://github.com/juanfont/headscale/releases/download/v$V/headscale_${V}_linux_amd64"; chmod +x hs; echo "headscale $V"
head_up(){
cat > hs.yaml <<Y
server_url: $1
listen_addr: 0.0.0.0:8080
metrics_listen_addr: 127.0.0.1:9090
noise: {private_key_path: $W/hsd/noise.key}
prefixes: {v4: 100.64.0.0/10, v6: "fd7a:115c:a1e0::/48"}
derp: {server: {enabled: false}, urls: ["https://controlplane.tailscale.com/derpmap/default"], auto_update_enabled: false}
database: {type: sqlite, sqlite: {path: $W/hsd/db.sqlite}}
unix_socket: $W/hsd/s.sock
policy: {mode: file, path: ""}
dns: {magic_dns: false, override_local_dns: false, base_domain: t.example}
Y
./hs -c hs.yaml serve > hs.log 2>&1 & sleep 8; ./hs -c hs.yaml users create u 2>&1 | tail -1; K=$(./hs -c hs.yaml preauthkeys create -u 1 --reusable -e 24h 2>&1 | grep -oE '[A-Za-z0-9_-]{40,}' | tail -1)
[ -n "$K" ] || { ./hs -c hs.yaml preauthkeys create -u 1 --reusable -e 24h 2>&1 | tail -3; tail -20 hs.log; exit 1; }; }
node(){ $3 ./tailscaled --tun=userspace-networking --statedir=$W/st$1 --state=$W/st$1/s --socket=$W/st$1.sock --port=$2 > ts$1.log 2>&1 & sleep 3; $3 ./tailscale --socket=$W/st$1.sock up --login-server=$4 --authkey="$K" --hostname=$1 --timeout=60s; }
ask(){ timeout 15 ./tailscale --socket=$W/stpc.sock nc $1 8123 < <(echo -e "GET / HTTP/1.0\r\n\r"; sleep 5) 2>&1 | head -1; }
