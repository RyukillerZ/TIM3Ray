#!/usr/bin/env bash
# Starts everything the SSH engine integration test needs on a GitHub Ubuntu runner:
# OpenSSH with password login (2299) and keyboard-interactive only (2298), dropbear (2297),
# badvpn-udpgw (7300) and the helper servers in servers.py. Test account: tim3test / Tim3-Pass-123.
set -euo pipefail
D=/tmp/ssh-test
HERE="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$D"

sudo apt-get update -qq
sudo apt-get install -y -qq openssh-server dropbear-bin cmake >/dev/null
sudo apt-get install -y -qq badvpn >/dev/null 2>&1 || true
if ! command -v badvpn-udpgw >/dev/null; then
  git clone -q --depth 1 https://github.com/ambrop72/badvpn.git /tmp/badvpn
  cmake -S /tmp/badvpn -B /tmp/badvpn/b -DCMAKE_POLICY_VERSION_MINIMUM=3.5 -DBUILD_NOTHING_BY_DEFAULT=1 -DBUILD_UDPGW=1 >/dev/null
  make -s -C /tmp/badvpn/b -j4 >/dev/null
  sudo cp /tmp/badvpn/b/udpgw/badvpn-udpgw /usr/local/bin/
fi

sudo useradd -m -s /bin/bash tim3test 2>/dev/null || true
echo 'tim3test:Tim3-Pass-123' | sudo chpasswd

for t in ed25519 rsa; do ssh-keygen -q -t $t -N "" -f "$D/hk_$t"; done

# Client keys for the key-login tests: each format the app says it takes. "stranger" is not authorised.
ssh-keygen -q -t ed25519 -N "" -C tim3 -f "$D/ck_ed25519"
ssh-keygen -q -t ed25519 -N "Key-Pass-1" -C tim3 -f "$D/ck_ed25519_pass"
ssh-keygen -q -t rsa -b 3072 -N "" -C tim3 -f "$D/ck_rsa"
ssh-keygen -q -t rsa -b 2048 -m PEM -N "" -C tim3 -f "$D/ck_rsa_pem"
ssh-keygen -q -t ecdsa -b 256 -N "" -C tim3 -f "$D/ck_ecdsa"
ssh-keygen -q -t ed25519 -N "" -C tim3 -f "$D/ck_stranger"
sudo mkdir -p /home/tim3test/.ssh
cat "$D"/ck_ed25519.pub "$D"/ck_ed25519_pass.pub "$D"/ck_rsa.pub "$D"/ck_rsa_pem.pub "$D"/ck_ecdsa.pub | sudo tee /home/tim3test/.ssh/authorized_keys >/dev/null
sudo chown -R tim3test:tim3test /home/tim3test/.ssh
sudo chmod 700 /home/tim3test/.ssh; sudo chmod 600 /home/tim3test/.ssh/authorized_keys
cat > "$D/sshd_pw.conf" <<EOF
Port 2299
ListenAddress 127.0.0.1
HostKey $D/hk_ed25519
HostKey $D/hk_rsa
PasswordAuthentication yes
KbdInteractiveAuthentication no
UsePAM yes
AllowTcpForwarding yes
PermitRootLogin no
PidFile $D/sshd_pw.pid
# DEBUG1 logs each forward ("target <host> port <n>"); the emulator smoke test prints them as evidence
LogLevel DEBUG1
EOF
sed -e 's/^Port 2299/Port 2298/' \
    -e 's/^PasswordAuthentication yes/PasswordAuthentication no/' \
    -e 's/^KbdInteractiveAuthentication no/KbdInteractiveAuthentication yes/' \
    -e "s#sshd_pw.pid#sshd_kbd.pid#" "$D/sshd_pw.conf" > "$D/sshd_kbd.conf"
sudo mkdir -p /run/sshd
sudo /usr/sbin/sshd -f "$D/sshd_pw.conf" -E "$D/sshd_pw.log"
sudo /usr/sbin/sshd -f "$D/sshd_kbd.conf" -E "$D/sshd_kbd.log"

dropbearkey -t ed25519 -f "$D/db_ed25519" >/dev/null
sudo dropbear -p 127.0.0.1:2297 -r "$D/db_ed25519" -P "$D/dropbear.pid" 2>"$D/dropbear.log"

nohup badvpn-udpgw --listen-addr 127.0.0.1:7300 --loglevel info > "$D/udpgw.log" 2>&1 &

openssl req -x509 -newkey rsa:2048 -nodes -keyout "$D/tls.key" -out "$D/tls.crt" -days 2 -subj /CN=tim3-test 2>/dev/null
nohup python3 "$HERE/servers.py" "$D" > "$D/servers.log" 2>&1 &

for p in 2299 2298 2297 7300 18080 18880 18443 18444; do
  for i in $(seq 1 50); do (exec 3<>/dev/tcp/127.0.0.1/$p) 2>/dev/null && break; sleep 0.2; done
  (exec 3<>/dev/tcp/127.0.0.1/$p) 2>/dev/null || { echo "port $p not listening"; exit 1; }
done
echo "dropbear: $(dropbear -V 2>&1 | head -1)"
echo "sshd: $(sshd -V 2>&1 | head -1)"
echo "all test servers listening"
