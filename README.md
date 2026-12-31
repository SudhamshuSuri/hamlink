# HamLink

**Off-grid text messaging between Android phones over VHF ham radio, using LILYGO T-TWR boards.**

HamLink sends short text messages with no internet, SIM or mobile network. Each phone connects over Bluetooth to a
LILYGO T-TWR Rev2.1, a small ESP32-S3 board with a VHF radio built in. The boards talk to each other in AX.25 packets,
the format used by ham packet radio.

```mermaid
flowchart LR
    A["Phone A<br/>Android app"] <-->|Bluetooth LE| B["T-TWR board"]
    B <-->|"VHF radio<br/>1200 baud AFSK, AX.25"| C["T-TWR board"]
    C <-->|Bluetooth LE| D["Phone B<br/>Android app"]
```

> [!IMPORTANT]
> For licensed amateur radio operators only. Messages are sent in plain text and anyone on the frequency can read them.
> Transmission is off until you set your callsign and frequency.

## Features

- **Message everyone:** one transmission reaches every board listening on the frequency. It is sent once, unconfirmed.
- **Message one callsign:** the other board acknowledges, with up to three attempts. The app shows each step:
  Queued, Transmitting, Radio received, Waiting for receiving phone, Delivered or Failed.
- **Station status:** ask another board for its battery voltage, uptime and firmware version over the radio.
- **Setup from the app:** callsign, frequency and power, confirmed with a button press on the board.
- **Software modem:** Bell 202 modulation, demodulation and AX.25 framing run on the ESP32-S3. No extra hardware.

## Status

Working prototype. Last tested on 2026-12-31 with firmware 0.3.2.

| What | State |
| --- | --- |
| Two boards over the air, side by side, low power | 22 of 22 checks passed, with a computer acting as both phones. The run before it passed 22 of 26 |
| Android app with one board | Connects, sends, shows status and settings |
| Android app on two phones, end to end | Not tested yet with the current firmware |
| Range | Not measured |
| High power | Unreliable with the boards close together |
| Other packet radio equipment | Audio files checked against Dire Wolf, not tested over the air |

Details are in the [test plan](docs/TEST_PLAN.md) and the [known limitations](docs/KNOWN_LIMITATIONS.md).

## What you need

- Two LILYGO T-TWR Rev2.1 boards, **VHF version**, each with an antenna and a charged battery
- Two Android phones, Android 8 or newer
- An amateur radio licence that covers this use, for the operator at each end

## Get started

**[Setup guide](docs/SETUP.md)**: install the ready-made app and firmware, enter your callsign, and send your first
message. No programming needed. The files are on the
[releases page](https://github.com/SudhamshuSuri/hamlink/releases).

## Build it yourself

```bash
# Firmware: without a port, the script only lists the connected boards
scripts/flash.sh /dev/ttyACM0

# Android app
export JAVA_HOME=/path/to/jdk ANDROID_HOME=$HOME/Android/Sdk
scripts/build_android.sh
adb install -r android-app/app/build/outputs/apk/debug/app-debug.apk

# Files for a release, built from a clean copy without your private settings
scripts/build_release.sh
```

You need `arduino-cli` with the esp32 core 3.3.13, JDK 17 or newer, and the Android SDK. Details:
[Build and flash](docs/BUILD_AND_FLASH.md).

## Before you transmit

- Check that your licence allows the frequency, power and type of emission. The radio module can tune 134–174 MHz; that
  is not permission to transmit there. The firmware accepts 144–146 MHz only.
- **Connect the antenna before powering the board.** The radio needs the battery; USB power alone is refused.
- Listen first. The board detects other packet signals, but don't rely on it to notice voice.
- Send technical test messages, started by an operator, and keep your station log.

There is no encryption, automatic beaconing or frequency scanning, by design.

## Project layout

| Path | Content |
| --- | --- |
| `firmware/TWRMessenger/` | Arduino firmware, the same for every board. `test/` runs on the computer |
| `android-app/` | Android app in Kotlin and Jetpack Compose |
| `scripts/` | Build, flash, monitor and test |
| `docs/` | Protocols, design, test results |
| `third_party/` | LILYGO and XPowers libraries |

The project was first called TWR Messenger, and the app and source folders still use that name.

## Tests

```bash
scripts/test_firmware.sh     # firmware logic and modem, no board needed
scripts/build_android.sh     # app unit tests and APK
scripts/two_node_test.py     # two real boards. This transmits: read the notes in the file first
```

## Documentation

- [Setup guide](docs/SETUP.md) and [two-phone demo](docs/DEMO_CHECKLIST.md)
- [Architecture](docs/ARCHITECTURE.md)
- [Radio protocol](docs/RADIO_PROTOCOL.md) and [Bluetooth protocol](docs/BLE_PROTOCOL.md)
- [State machines](docs/STATE_MACHINES.md)
- [Hardware findings](docs/HARDWARE_FEASIBILITY.md)
- [Progress](docs/PLAN.md) and [to do](docs/TODO.md)

## Licence

[MIT](LICENSE). The libraries in `third_party/` keep their own licences, also MIT. The
ready-made firmware also contains the Arduino core for ESP32 (LGPL 2.1), NimBLE-Arduino (Apache 2.0), ArduinoJson (MIT)
and U8g2 (BSD).
