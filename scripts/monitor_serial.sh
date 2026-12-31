#!/usr/bin/env bash
# Opens the serial console of one node: scripts/monitor_serial.sh <port>  (type "help")
set -euo pipefail
arduino-cli board list
if [ -z "${1:-}" ]; then
    echo "usage: $0 <port>"
    exit 2
fi
exec arduino-cli monitor --port "$1" --config baudrate=115200
