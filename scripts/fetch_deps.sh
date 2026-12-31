#!/usr/bin/env bash
# Installs the pinned Arduino libraries into third_party/arduino (never into the
# global ~/Arduino folder). LilyGo_TWR_Library and XPowersLib are vendored.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
export ARDUINO_DIRECTORIES_USER="$ROOT/third_party/arduino"
LIBS=("ArduinoJson@7.4.3" "NimBLE-Arduino@2.6.1" "U8g2@2.36.19")
for spec in "${LIBS[@]}"; do
    name="${spec%@*}"; version="${spec#*@}"
    if ! grep -qx "version=$version" "$ARDUINO_DIRECTORIES_USER/libraries/$name/library.properties" 2>/dev/null; then
        arduino-cli lib install --no-deps "$spec"
    fi
done
echo "Dependencies ready in $ARDUINO_DIRECTORIES_USER"
