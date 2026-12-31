#!/usr/bin/env bash
# Runs the unit tests and builds the debug APK. Needs a JDK 17+ (JAVA_HOME) and
# the Android SDK (ANDROID_HOME or android-app/local.properties).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT/android-app"
sh ./gradlew testDebugUnitTest assembleDebug
echo "APK: $ROOT/android-app/app/build/outputs/apk/debug/app-debug.apk"
echo "Install with: adb -s <serial> install -r <apk>   (adb devices lists the phones)"
