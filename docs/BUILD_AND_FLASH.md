# Build and flash

Tested on Linux with the versions in `ARCHITECTURE.md`. Run everything from the project root.

## Firmware

1. Tools: `arduino-cli`, `g++`, `python3`, and the board core: `arduino-cli core install esp32:esp32@3.3.13`.
2. Serial access (once, then log out and in): `sudo usermod -aG uucp $USER` on Arch, group `dialout` on Debian/Ubuntu.
3. Tests on the computer: `scripts/test_firmware.sh`
4. Station details can be entered in the app (Settings tab, then press PTT on the board). To compile them in instead:
   `cp firmware/TWRMessenger/private_config.example.h firmware/TWRMessenger/private_config.h` and fill in every value.
   It is git-ignored. Every board flashed with it starts with the same callsign: give each further board its own callsign
   or SSID in the app before it transmits. Leave `TWR_RF_TX_ENABLE` at 0 until the RF tests. Settings saved from the app take
   precedence over this file.
5. Flash. All boards get the same image. Without a port the script only lists what is connected:
   `scripts/flash.sh /dev/ttyACM0`
6. Console: `scripts/monitor_serial.sh /dev/ttyACM0`, then `help`. At boot the board prints its callsign, the BLE name and
   whether transmission is enabled, or why not.

`scripts/build_firmware.sh` builds without flashing; the result is `firmware/build/image/TWRMessenger.ino.bin`. Libraries are fetched into `third_party/arduino` and never
taken from the global Arduino folder.

If a board is not detected: hold BOOT, tap RESET, release BOOT, flash again.

### Backing up and restoring the original firmware

Before the first flash you can save the complete flash memory (16 MB). `firmware/backups/` is git-ignored:

```
esptool --chip esp32s3 --port /dev/ttyACM0 read-flash 0x0 0x1000000 firmware/backups/original.bin
esptool --chip esp32s3 --port /dev/ttyACM0 write-flash 0x0 firmware/backups/original.bin
```

`esptool` is in `~/.arduino15/packages/esp32/tools/esptool_py/`. If reading stops halfway, add `--no-stub`. Restoring has
not been tried.

## Android app

Needs JDK 17 or newer and the Android SDK (platform 37):

```
export JAVA_HOME=/path/to/android-studio/jbr
export ANDROID_HOME=$HOME/Android/Sdk
scripts/build_android.sh
adb -s <serial> install -r android-app/app/build/outputs/apk/debug/app-debug.apk
```
