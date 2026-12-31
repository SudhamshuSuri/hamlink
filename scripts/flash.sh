#!/usr/bin/env bash
# Builds the firmware and flashes one board: scripts/flash.sh <port>
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
port="${1:-${PORT:-}}"
echo "Serial ports found:"
arduino-cli board list
if [ -z "$port" ]; then
    echo
    echo "No port given, nothing was flashed. Run: scripts/flash.sh /dev/ttyACMx"
    exit 2
fi
if [ ! -r "$port" ] || [ ! -w "$port" ]; then
    echo "error: no access to $port. On Arch: sudo usermod -aG uucp \$USER, then log in again" >&2
    echo "       (Debian/Ubuntu: group dialout)." >&2
    exit 1
fi
# 303a:1001 is the ESP32-S3 USB serial/JTAG port of the T-TWR.
if ! arduino-cli board list --json | python3 -c '
import json, sys
ports = json.load(sys.stdin).get("detected_ports", [])
p = [x["port"] for x in ports if x["port"]["address"] == sys.argv[1]]
sys.exit(0 if p and p[0].get("properties", {}).get("vid", "").lower() == "0x303a" else 1)' "$port"; then
    echo "error: $port is not an ESP32-S3 USB port, not flashing." >&2
    exit 1
fi
"$ROOT/scripts/build_firmware.sh"
echo "== flashing $port"
arduino-cli upload --fqbn "esp32:esp32:esp32s3:USBMode=hwcdc,CDCOnBoot=cdc,CPUFreq=240,FlashMode=qio,FlashSize=16M,PartitionScheme=app3M_fat9M_16MB,PSRAM=opi,UploadSpeed=921600" \
    --port "$port" --input-dir "$ROOT/firmware/build/image"
echo "Done. The display shows the callsign and the BLE name (TWR-XXXX) of this board."
