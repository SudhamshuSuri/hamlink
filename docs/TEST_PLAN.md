# Test plan and results

## 1. On the computer (1.1, 1.2 and 1.4 repeated on 2026-12-30 with firmware 0.3.0 and app 1.2)

| # | Test | Result |
| --- | --- | --- |
| 1.1 | `scripts/test_firmware.sh` | 9005 checks, 0 failures (address/undefined-behaviour sanitizers on) |
| 1.2 | `scripts/build_android.sh` | 98 unit tests, 0 failures; debug APK built |
| 1.3 | Modem against Dire Wolf 1.7, audio files | Its `atest` decoded 50 of 50 of our frames. We decoded 4 of 4 clean `gen_packets` frames and 42 of 100 in its increasing-noise set, where `atest` itself decoded 47 |
| 1.4 | Firmware build | OK, 22 % flash |

1.1 includes two simulations. Two nodes with 30 % frame loss: 197 of 200 delivered, 3 reported as failed, no duplicate.
Five stations on one busy channel, 400 messages: of 217 direct ones 212 were delivered and 5 received but unconfirmed
(the receipt was lost); of the 183 to everyone, 98.9 % of the copies arrived. No duplicate and no false "Delivered". It
assumes that all stations hear each other. This is a simulation of the delivery logic, **not** radio communication.

To repeat 1.3: build `test/tools/wav_tool.cpp` with `src/common/*.cpp`, then `wav_tool encode ours.wav 50` and
`atest -B 1200 ours.wav`; `gen_packets -r 19200 -n 100 -a 50 -o dw.wav` and `wav_tool decode dw.wav`.

## 2. One board, no transmission (2026-12-29)

| # | Test | Result |
| --- | --- | --- |
| 2.1 | Boot, PMU, SA868 commands, receive audio, sample rate, PDM output, pin loopback | Passed, values in `HARDWARE_FEASIBILITY.md` section 9 |
| 2.2 | `scripts/ble_bench_test.py`, this computer as the phone (bleak 3.1.0) | 24 of 24: discovery, `NODE_READY`, INFO/STATUS, fragments of 11 and 200 bytes, bad input, UTF-8, burst of 20, five reconnects |
| 2.3 | Transmission without `private_config.h` | Refused, message reported as `FAILED` / `RF_TX_DISABLED` |
| 2.4 | OLED | 2026-12-30: operator read the connection and TX FAILED lines on the display. RGB LED **not checked** |
| 2.5 | App on a phone (Android 15) with node A, 2026-12-30 | Passed: connect at MTU 247, text up to 96 bytes and peer status request both end as `RF_TX_DISABLED`, node data shown, automatic reconnect after a board reset. Receiving a message in the app is **not tested** |
| 2.6 | Settings tab, firmware 0.2.0, app 1.1, 2026-12-30 | Reading, input checks, proposal and 60 s timeout passed. Saving: the operator did it; after the update to 0.3.0 the board loaded the saved settings (`Settings from: APP`) |
| 2.7 | 12 resets in a row | 12 clean starts. Earlier one start had failed because the PMU did not answer; I2C bus recovery and retries were added |
| 2.8 | Firmware 0.3.0 and app 1.2, 2026-12-30 | Passed: start, loopback, connect, chat selector, own callsign refused, separate drafts, info and settings screens. Message to everyone queued by the console was refused by the radio task because the battery was below 3.4 V and shown as `RF_TX_ERROR`. Sending from the app: see 2.10 |
| 2.9 | `scripts/ble_bench_test.py` with firmware 0.3.0 | **Not run** (needs transmission switched off); 2.2 is from 0.1.0 |
| 2.10 | Operator sent messages to everyone from the app, 2026-12-30 | First refused below 3.4 V (`RF_TX_ERROR`). At 3.41 V at least three were transmitted (0.7–0.8 s each) and reported `SENT`. No receiver was listening: signal and reception are **not proven**. Frequency to be added from the station log |
| 2.11 | Two boards, firmware 0.3.0, audio level 12/1000, 2026-12-30 | **Failed**: both transmitted, neither decoded a frame (0 good frames on both). Level raised to 740/1000 in 0.3.1; see 2.12 |
| 2.12 | Two boards, firmware 0.3.2, 144.800 MHz, low power, side by side, 2026-12-31: `scripts/two_node_test.py --transmit 5`, a computer plays both phones over BLE | **Passed 22/22** (10 to everybody, 10 direct up to DELIVERED, 2 status requests). The run before it: 22 of 26, all losses from node A, whose battery was low. Not yet repeated at a distance |
| 2.13 | Two phones with the Android app, one board each, by 2026-12-31 | **Passed**, reported by the operator. Message counts, versions, power and distance were not recorded |

## 3. RF tests between two boards

2.12 covers 3.5 and 3.6, and 2.12 and 2.13 cover part of 3.7. The other tests have not been recorded.

Needs two boards with antennas and charged batteries, and the conditions in `README.md`. Do them in this order, on low
power, a few metres apart at most. Write date, frequency, power and result into the station log and this table.

| # | Test | Pass if | Result |
| --- | --- | --- | --- |
| 3.1 | Transmission off on both, different callsigns, same frequency; console `status` and `loop` | Loopback PASS on both | |
| 3.2 | Enable transmit on both. On A: `tone 1200 3000`, on B: `dump 4096` during the tone | Clean 1200 Hz sine, no flat tops | |
| 3.3 | Same with 2200 Hz | Similar level to 1200 Hz | |
| 3.4 | Adjust `drive` on A until the received tone is clearly above the noise but still below the peak of open-squelch noise; check deviation with a meter or SDR if you have one (2.5 kHz at most in a 12.5 kHz channel) | Put the value into `TWR_TX_AMP_PERMILLE` | Obsolete: since 0.3.2 the level has almost no effect. Deviation not measured |
| 3.5 | On A: `test` (goes to everyone) | B logs `RF RX: … FCS ok, <callsign of A> to all, TEXT_MESSAGE`; B does not answer; A logs `SENT` | |
| 3.6 | 3.5 from B to A | Same | |
| 3.7 | Phones connected to both nodes, 20 messages to the other callsign each way, then 20 to everyone | Count delivered, retries, failures | |
| 3.8 | Switch B off, send from A to B's callsign | Three attempts, then `FAILED NO_RADIO_ACK` | |
| 3.9 | Third board, if available: message to everyone, and direct messages between two while the third sends | Both others get it; no ACK destroyed | |
| 3.10 | Demo | `DEMO_CHECKLIST.md` | |

Tones carry no callsign: identify your station as your licence requires, for example with `test`.

Without a phone a node stores 8 messages addressed to it and then stops acknowledging new ones, by design. Reset the node or connect a
phone before you take a missing ACK for a radio problem.

An open squelch or a moving level is no reception. Only a decoded frame with valid FCS counts.
