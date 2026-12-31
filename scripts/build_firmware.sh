#!/usr/bin/env bash
# Builds the firmware. Every board gets the same image: scripts/build_firmware.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CORE_VERSION="3.3.13"
FQBN="esp32:esp32:esp32s3:USBMode=hwcdc,CDCOnBoot=cdc,CPUFreq=240,FlashMode=qio,FlashSize=16M,PartitionScheme=app3M_fat9M_16MB,PSRAM=opi,UploadSpeed=921600"

installed="$(arduino-cli core list | awk '$1 == "esp32:esp32" {print $2}')"
if [ "$installed" != "$CORE_VERSION" ]; then
    echo "error: esp32 core $CORE_VERSION required, found '${installed:-none}'." >&2
    echo "       arduino-cli core install esp32:esp32@$CORE_VERSION" >&2
    exit 1
fi
"$ROOT/scripts/fetch_deps.sh"
if [ -f "$ROOT/firmware/TWRMessenger/private_config.h" ]; then
    echo "note: boards flashed with this image start with the callsign in private_config.h."
    echo "      Give every further board its own callsign or SSID in the app."
fi
ARDUINO_DIRECTORIES_USER="$ROOT/third_party/arduino" arduino-cli compile \
    --fqbn "$FQBN" --warnings default \
    --library "$ROOT/third_party/LilyGo_TWR_Library" --library "$ROOT/third_party/XPowersLib" \
    --build-property "compiler.c.extra_flags=-ffile-prefix-map=$HOME=~" \
    --build-property "compiler.cpp.extra_flags=-ffile-prefix-map=$HOME=~" \
    --build-path "$ROOT/firmware/build/work" --output-dir "$ROOT/firmware/build/image" \
    "$ROOT/firmware/TWRMessenger"
echo "Image: $ROOT/firmware/build/image/TWRMessenger.ino.bin"
