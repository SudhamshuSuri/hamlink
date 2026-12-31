#!/usr/bin/env bash
# Builds and runs the firmware unit tests on this computer (g++ only, no board).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
"$ROOT/scripts/fetch_deps.sh" >/dev/null
FW="$ROOT/firmware/TWRMessenger"
OUT="$ROOT/firmware/build/host"
mkdir -p "$OUT"
g++ -std=c++17 -O2 -Wall -Wextra -Wno-maybe-uninitialized -fsanitize=address,undefined -fno-sanitize-recover=undefined \
    -isystem "$ROOT/third_party/arduino/libraries/ArduinoJson/src" \
    "$FW"/test/*.cpp "$FW"/src/common/*.cpp "$FW"/src/messaging/delivery_manager.cpp \
    "$FW"/src/ble/ble_fragment.cpp "$FW"/src/ble/ble_protocol.cpp \
    -o "$OUT/twr_tests"
"$OUT/twr_tests"
