#!/usr/bin/env bash
# Real VPN servers for the emulator tests (app/src/androidTest): WireGuard,
# AmneziaWG 1/2/3.1 and OpenVPN (UDP, TCP, password login) on real network
# interfaces with NAT, plus the helper service in host.py. Needs root.
#
#   sudo e2e/servers.sh start <awg-testserver binary> <dir>
#   sudo e2e/servers.sh stop <dir>
#
# <dir>/update.apk, if it exists, is offered to the app as version 1.0.1.
#
# The emulator reaches this machine as 10.0.2.2. Client configs land in
# <dir>/configs, which host.py serves to the tests.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
CMD=${1:?start or stop}

if [ "$CMD" = stop ]; then
  DIR=${2:?dir}
  [ -f "$DIR/pids" ] && xargs -r kill <"$DIR/pids" 2>/dev/null || true
  rm -f "$DIR/pids"
  exit 0
fi

BIN=$(readlink -f "${2:?awg-testserver binary}")
DIR=$(mkdir -p "${3:?dir}" && cd "$3" && pwd)
HOST_IP=10.0.2.2
mkdir -p "$DIR/configs" "$DIR/logs" "$DIR/pki"
: >"$DIR/pids"
run() { # name command...
  local name=$1; shift
  setsid "$@" >"$DIR/logs/$name.log" 2>&1 </dev/null &
  echo $! >>"$DIR/pids"
}

sysctl -qw net.ipv4.ip_forward=1
WAN=$(ip route show default | awk '{print $5; exit}')
for net in 10.9.0.0/16 10.8.0.0/16; do
  iptables -t nat -C POSTROUTING -s $net -o "$WAN" -j MASQUERADE 2>/dev/null \
    || iptables -t nat -A POSTROUTING -s $net -o "$WAN" -j MASQUERADE
  iptables -C FORWARD -s $net -j ACCEPT 2>/dev/null || iptables -I FORWARD -s $net -j ACCEPT
  iptables -C FORWARD -d $net -j ACCEPT 2>/dev/null || iptables -I FORWARD -d $net -j ACCEPT
done
# "The internet" of the tests, answered by host.py with the address a request
# came from: a foreign one, an Iranian one (2.144.0.0/14) and a home network one.
for ip in 203.0.113.10 2.144.0.10 192.168.77.10; do ip addr replace $ip/32 dev lo; done

# ---- WireGuard / AmneziaWG
awg() { # preset index
  local name=$1 i=$2 fifo="$DIR/$1.in"
  rm -f "$fifo" && mkfifo "$fifo"
  # The server stops when its stdin closes: keep the pipe open.
  setsid sleep infinity >"$fifo" </dev/null 2>/dev/null &
  echo $! >>"$DIR/pids"
  setsid "$BIN" -preset "$name" -tun "e2e$i" -net "10.9.$i" -port "5182$i" -host $HOST_IP -dns 1.1.1.1 \
    <"$fifo" >"$DIR/logs/$name.out" 2>"$DIR/logs/$name.log" &
  echo $! >>"$DIR/pids"
  for _ in $(seq 50); do grep -q '^# ready' "$DIR/logs/$name.out" && break; sleep 0.1; done
  grep -v '^# ready' "$DIR/logs/$name.out" >"$DIR/configs/$name.conf"
  ip addr replace "10.9.$i.1/24" dev "e2e$i"
  ip link set "e2e$i" up mtu 1420
}
awg wg 1
awg awg1 2
awg awg2 3
awg awg3 4

# ---- OpenVPN
P="$DIR/pki"
if [ ! -f "$P/ca.crt" ]; then
  openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -subj "/CN=e2e ca" -keyout "$P/ca.key" -out "$P/ca.crt" 2>/dev/null
  for who in server client; do
    use=clientAuth; [ $who = server ] && use=serverAuth
    openssl req -newkey rsa:2048 -nodes -subj "/CN=$who" -keyout "$P/$who.key" -out "$P/$who.csr" 2>/dev/null
    openssl x509 -req -in "$P/$who.csr" -CA "$P/ca.crt" -CAkey "$P/ca.key" -CAcreateserial -days 3650 \
      -extfile <(printf 'keyUsage=digitalSignature,keyEncipherment\nextendedKeyUsage=%s\n' $use) -out "$P/$who.crt" 2>/dev/null
  done
  openvpn --genkey tls-crypt "$P/tc.key"
fi
cat >"$DIR/auth.sh" <<'A'
#!/bin/sh
[ "$(sed -n 1p "$1")" = reza ] && [ "$(sed -n 2p "$1")" = 'p@ss "word\1' ]
A
chmod 755 "$DIR/auth.sh"

ovpn() { # name proto port index [server options...]
  local name=$1 proto=$2 port=$3 i=$4; shift 4
  cat >"$DIR/$name.server" <<S
port $port
proto $proto
dev e2eo$i
dev-type tun
topology subnet
server 10.8.$i.0 255.255.255.0
ca $P/ca.crt
cert $P/server.crt
key $P/server.key
dh none
tls-crypt $P/tc.key
keepalive 3 12
push "redirect-gateway def1"
push "dhcp-option DNS 1.1.1.1"
duplicate-cn
verb 3
$(printf '%s\n' "$@")
S
  run "$name" openvpn --config "$DIR/$name.server"
  cat >"$DIR/configs/$name.ovpn" <<C
client
dev tun
proto ${proto%-server}
remote $HOST_IP $port
nobind
persist-key
persist-tun
remote-cert-tls server
$(case " $* " in *auth-user-pass-verify*) echo auth-user-pass;; esac)
<ca>
$(cat "$P/ca.crt")
</ca>
<cert>
$(cat "$P/client.crt")
</cert>
<key>
$(cat "$P/client.key")
</key>
<tls-crypt>
$(grep -v '^#' "$P/tc.key")
</tls-crypt>
C
}
ovpn ovpn-udp udp 51831 1
ovpn ovpn-tcp tcp-server 51832 2
ovpn ovpn-auth udp 51833 3 "script-security 2" "auth-user-pass-verify $DIR/auth.sh via-file" "auth-gen-token 3600"
# Like a MikroTik router: one old cipher, no negotiation of a better one.
ovpn ovpn-old tcp-server 51834 4 "data-ciphers AES-256-CBC" "auth SHA1"
sed -i '/^remote-cert-tls/a cipher AES-256-CBC\nauth SHA1' "$DIR/configs/ovpn-old.ovpn"

run host python3 "$HERE/host.py" "$DIR"
for _ in $(seq 50); do curl -fs --noproxy '*' "http://127.0.0.1:8099/ip" >/dev/null && break; sleep 0.1; done
chmod -R a+rX "$DIR"
echo "servers up: $(ls "$DIR/configs" | tr '\n' ' ')"
