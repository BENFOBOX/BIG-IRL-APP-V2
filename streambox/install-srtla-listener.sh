#!/usr/bin/env bash
# Always-on SRTLA ingest: IPv6 UDP 10012 -> srtla_rec -> SRT listener -> the
# session recorder, which records only between app Start and Stop (or idle timeout).
# Needs the bigirl-srtla-receiver:experiment image and the RIST session recorder.
set -euo pipefail

if [[ "${EUID}" -ne 0 ]]; then
    echo "Run this script with sudo." >&2
    exit 1
fi

readonly LISTEN_HOST="${1:?Usage: $0 <public IPv6 address of this Nano>}"
readonly SOURCE_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly IMAGE="bigirl-srtla-receiver:experiment"

docker image inspect "${IMAGE}" >/dev/null
install -m 0755 "${SOURCE_DIR}/srtla-ipv6-test-bridge.py" /usr/local/bin/bigirl-srtla-bridge.py

write_unit() {
    cat > "/etc/systemd/system/$1.service" <<EOF
[Unit]
Description=$2
After=network-online.target docker.service
Wants=network-online.target

[Service]
$3
Restart=always
RestartSec=2

[Install]
WantedBy=multi-user.target
EOF
}

write_unit bigirl-srtla-rec "BIG IRL SRTLA receiver (loopback)" \
"ExecStartPre=-/usr/bin/docker rm -f bigirl-srtla-rec
ExecStart=/usr/bin/docker run --rm --name bigirl-srtla-rec --network host ${IMAGE} --srtla_port 10013 --srt_hostname 127.0.0.1 --srt_port 19003
ExecStop=/usr/bin/docker stop bigirl-srtla-rec"

write_unit bigirl-srtla-bridge "BIG IRL SRTLA IPv6 bridge" \
"ExecStart=/usr/bin/python3 /usr/local/bin/bigirl-srtla-bridge.py --listen-host ${LISTEN_HOST} --listen-port 10012 --target-port 10013
User=nobody
NoNewPrivileges=true"

write_unit bigirl-srtla-srt "BIG IRL SRTLA SRT listener" \
"ExecStart=/usr/local/bin/srt-live-transmit -a:yes srt://127.0.0.1:19003?mode=listener&latency=2000 udp://127.0.0.1:11002
User=nobody
NoNewPrivileges=true"

systemctl daemon-reload
for service in bigirl-srtla-rec bigirl-srtla-bridge bigirl-srtla-srt; do
    systemctl enable "${service}.service"
    systemctl restart "${service}.service"
done
