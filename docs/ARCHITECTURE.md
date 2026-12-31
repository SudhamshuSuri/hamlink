# Architecture

## Firmware

Every board runs the same image. Settings saved from the app win; without them the values compiled in from `private_config.h` apply. The console command `forget` deletes the saved ones.

| Directory (`firmware/TWRMessenger/src`) | Responsibility |
| --- | --- |
| `common/` | Constants, CRC, UTF-8, AX.25, HDLC, AFSK modem, TWM1 codec, configuration check. No hardware access |
| `messaging/delivery_manager` | Messages to everybody and to one station, retries, ACKs, duplicates, receipts, status requests, waiting times on the shared channel. No clock, tasks or I/O |
| `messaging/message_router` | Router task: connects BLE, delivery manager and radio |
| `ble/` | Fragmentation and JSON (pure), NimBLE GATT server |
| `radio/` | SA868 commands and PTT, ADC input and I2S output, radio task |
| `board/` | Power, audio routing, I2C recovery, settings storage and their approval by button |
| `status/`, `diag/` | Battery/OLED/LED, serial console |

The pure parts are compiled and tested on the computer (`scripts/test_firmware.sh`).

### Tasks

| Task | Core / priority | Owns | Gets work from |
| --- | --- | --- | --- |
| `radio` | 1 / 15 | ADC, I2S, PTT, demodulator | Job queue (2) |
| `router` | 1 / 5 | Delivery manager, BLE notifications | Event queue (12), 20 ms tick |
| NimBLE host | 0 | Inbound BLE reassembly | BLE stack |
| `loop` | 1 / 1 | I2C (PMU, OLED), LED, console | Polling |

All queues are bounded. If the event queue is full the event is dropped and logged; for a radio frame the sender
retries. The one exception is the "transmission finished" event, which waits for room because losing it would stall
the state machine. Audio timing comes from DMA only, never from delays.

### Safety of the transmitter

* `rfTxBlockReason()` is the single gate: complete configuration, valid callsign, 144–146 MHz on a
  12.5 kHz step, transmit switch set. The module must also be VHF and have accepted its configuration.
* Settings sent by a phone need a button press on the board, which shows them first.
* The radio task checks the gate and the battery (at least 3.4 V) again before every transmission.
* PTT is set to receive as the first action in `setup()`. A timer releases it after 4 s whatever happens.

## Android app

`ble/` (scanner, GATT client, fragment codec) → `data/` / `protocol/` (envelopes) → ViewModel → Compose UI. Messages
live in memory only. There is one chat with everybody and one per station, each with its own draft. The app requests Bluetooth permissions, on Android 8–11 also location because scanning needs it.

## Versions

| Component | Version |
| --- | --- |
| Arduino CLI / ESP32 core | 1.5.1 / 3.3.13 (checked by the build script) |
| NimBLE-Arduino, ArduinoJson, U8g2 | 2.6.1, 7.4.3, 2.36.19 (pinned, project-local) |
| LilyGo_TWR_Library, XPowersLib | vendored (T-TWR repo commit `080bf102`), 0.2.1 |
| Android Gradle Plugin, Gradle, Kotlin | 9.5.3, 9.6.0, 2.2.10 |
| Compose BOM | 2026.09.00 |
| minSdk / compileSdk / targetSdk | 26 / 37 / 37 |
