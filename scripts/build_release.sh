#!/usr/bin/env bash
# Builds the files for a GitHub release from a commit or tag: scripts/build_release.sh [ref]
# Works on a clean copy, so private_config.h and local changes never end up in a release.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REF="${1:-HEAD}"
WORK="$(mktemp -d)"
git clone -q "$ROOT" "$WORK/src"
git -C "$WORK/src" checkout -q --detach "$(git -C "$ROOT" rev-parse "$REF^{commit}")"
cd "$WORK/src"
scripts/test_firmware.sh
scripts/build_firmware.sh
scripts/build_android.sh

fw="$(sed -n 's/.*FIRMWARE_VERSION\[\] = "\(.*\)".*/\1/p' firmware/TWRMessenger/src/common/twr_config.h)"
app="$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' android-app/app/build.gradle.kts)"
image=firmware/build/image/TWRMessenger.ino
out="$ROOT/dist/v$fw"
mkdir -p "$out"
cp "$image.bin" "$out/hamlink-firmware-$fw-update.bin"
# The merged image is padded to 16 MB; everything after the program is empty.
head -c $((0x10000 + $(stat -c %s "$image.bin"))) "$image.merged.bin" > "$out/hamlink-firmware-$fw-full.bin"
cmp <(tail -c +$((0x10000 + 1)) "$out/hamlink-firmware-$fw-full.bin") "$image.bin"
cp android-app/app/build/outputs/apk/debug/app-debug.apk "$out/hamlink-app-$app.apk"
cd "$out"
if grep -laF "$HOME" -- *; then
    echo "error: the files above contain the path of this computer" >&2
    exit 1
fi
sha256sum hamlink-* > SHA256SUMS.txt
echo "Release files in $out:"
ls -l
