# HamLink — Hardware Feasibility (T-TWR Rev2.1 VHF audio TX/RX paths)

**Verdict: GO — no hardware modification is required.** The stock T-TWR Rev2.1 design routes the SA868 demodulated
audio (`AF_OUT`) through an on-board AC-coupling / bias / clamp network (`AUDIO2ESP`) to **ESP32-S3 GPIO1**, and
routes **ESP32-S3 GPIO18** (`ESP2MIC`) through the microphone analog switch into the SA868 `MIC_IN`. Both paths are
documented in the official schematic and the LILYGO library, and are usable for 1200-baud Bell 202 AFSK.

> **Evidence status.** The design was derived from the official Rev2.1 schematic, the SA868 datasheet, the LILYGO
> source code and the wiki. On 2026-12-29 the receive path (SA868 audio on GPIO1) and the transmit output (PDM on
> GPIO18) were then confirmed by measurement on one Rev2.1 VHF board (§9). On 2026-12-31 two
> boards exchanged packets over the air (last section). The deviation has not been measured.

## 1. Sources inspected

| Source | What was used |
| --- | --- |
| `T-TWR-Plus_Rev2.1.pdf` (schematic Rev **V2.1**, 2024-04-17; sheet 3/7 `PCB_RADIO`, sheet 2/7 `PCB_PMU`, sheet 7/7 `PCB_PINS`) | Audio switch matrix, ADC offset circuit, power rails, pin map |
| LILYGO repo `Xinyuan-LilyGO/T-TWR` @ `080bf10217f70690d78ed982ae344a5e059f13fc` (2025-08-05) | `lib/LilyGo_TWR_Library/src/{utilities.h,TWRClass.cpp,sa868.cpp}`, `examples/SA868_ESPSendAudio_Example`, `examples/Factory/Factory.ino`, `examples/WAV_Player` |
| SA868 datasheet V1.3 (`datasheet/SA868 2W Embedded walkie talkie moduleV1.3.pdf`) | Pin functions, AT commands, squelch/volume/filter semantics |
| Official wiki `https://wiki.lilygo.cc/products/t-twr-series/t-twr/` (fetched 2026-12-29) | Pin map: "SA868 … AU → ESP32-S3 GPIO1"; "Microphone MIC → GPIO18"; Rev2.1 battery requirement |
| ESP32-S3 headers in Arduino-ESP32 core 3.3.13 (`soc/adc_channel.h`) | `ADC1_CHANNEL_0_GPIO_NUM = 1` |

## 2. Verified hardware architecture and pin map

Board: **LILYGO T-TWR Rev2.1 VHF** — ESP32-S3-WROOM-1-N16R8 (16 MB flash, 8 MB OPI PSRAM), SA868 VHF (134–174 MHz)
analogue FM transceiver, AXP2101 PMU, SH1106 128×64 OLED (I²C `0x3C` = VHF, `0x3D` = UHF), L76K GNSS, WS2812 RGB.

| Function | ESP32-S3 pin | Net / signal | Direction | Source |
| --- | --- | --- | --- | --- |
| SA868 UART TX (ESP → radio RXD) | GPIO39 | `RADIO_TX` | out | `utilities.h` (`SA868_TX_PIN`) |
| SA868 UART RX (radio TXD → ESP) | GPIO48 | `RADIO_RX` | in | `SA868_RX_PIN` |
| SA868 PTT (low = TX) | GPIO41 | `RADIO_PTT` | out | `SA868_PTT_PIN` |
| SA868 PD (high = active) | GPIO40 | `RADIO_PD` | out | `SA868_PD_PIN` |
| SA868 squelch / RX indicator (Rev2.1 only) | GPIO2 | `RADIO_SQL` (LOW = receiving) | in | `SA868_SQL` |
| **TX audio: ESP → SA868 MIC_IN** | **GPIO18** | `ESP2MIC` → switch U7 → `RADIO_MIC` | out (PWM/PDM) | `ESP2SA868_MIC`, schematic sheet 3 |
| **RX audio: SA868 AF_OUT → ESP** | **GPIO1** | `RADIO_AUDIO_OUT` → ADC offset circuit → `AUDIO2ESP` | in (ADC1 ch0) | schematic sheet 3, `SA8682ESP_AUDIO`, wiki pin map "AU" |
| Microphone switch select | GPIO17 | `MIC_CH_SEL` | out | `MIC_CTRL_PIN` |
| Onboard mic / mic-bias ADC (alternative path) | GPIO15 | `ESP2MIC_ADC` (valid only when `MIC_CH_SEL` = HIGH) | in | `ESP_MIC_ADC`, schematic sheet 3 |
| Speaker PWM/tone output (not used by modem) | GPIO45 | `ESP_PWM` → U11 → LM4871 | out | `ESP32_PWM_TONE` |
| OLED + PMU I²C | GPIO8 SDA / GPIO9 SCL | shared bus | — | `I2C_SDA/SCL` |
| PMU IRQ | GPIO4 | `PMU_IRQ` | in | `PMU_IRQ` |
| RGB LED | GPIO42 | WS2812 | out | `PIXELS_PIN` |

The SA868 UART is **configuration only** (`AT+DMOCONNECT`, `AT+DMOSETGROUP`, `AT+DMOSETVOLUME`, `AT+SETFILTER`,
`AT+RSSI?`) at 9600 8N1; it is not used for application data.

## 3. TX audio path (verified in stock hardware and in LILYGO's example)

```
ESP32-S3 GPIO18 (ESP2MIC)
   └─ C41 10 nF to AGND  +  R30 1.5 kΩ   → RC low-pass, fc ≈ 10.6 kHz
        └─ C40 1 µF (AC coupling)
             └─ U7 RS2257XC6 analog switch, pin 1 (NO) → pin 5 (COM)   [U7 pin 3 (NC) = onboard mic chain]
                  └─ RADIO_MIC → SA868 pin 18 (MIC_IN)
```

* `twr.routingMicrophoneChannel(TWRClass::TWR_MIC_TO_ESP)` drives `MIC_CH_SEL` (GPIO17) **HIGH**, which selects
  U7's NO input (ESP audio into the radio) and, on the receive side of the mux (U9), routes the on-board microphone to
  the ESP ADC pin (GPIO15). This is exactly what `SA868_ESPSendAudio_Example` does before `radio.transmit()`.
  `TWR_MIC_TO_RADIO` (LOW) selects the on-board microphone into the SA868 for voice.
* Despite the macro name (`ESP2SA868_MIC`) and enum name (`TWR_MIC_TO_ESP`), the path above is the ESP → radio
  audio injection path; it is the one used by the official "send audio" example.
* The switches U7/U9 are powered from `Voice_VCC` (PMU BLDO1, the microphone supply), so that rail must stay on although
  the microphone is unused.
* `TWRClass::begin()` leaves the switch in `TWR_MIC_TO_RADIO`; the modem must explicitly call
  `twr.routingMicrophoneChannel(TWRClass::TWR_MIC_TO_ESP)` once at start-up (kept for the whole session).
* The ESPSendAudio example drives GPIO18 with LEDC square waves (`ledcAttachPin` + `ledcWriteNote`). The ESP32-S3 has
  **no DAC**, so the modem uses either PWM/PDM at a high carrier and relies on the R30/C41/C40 network plus the SA868
  input, or the ESP-IDF I²S PDM TX peripheral on GPIO18 (chosen implementation, see §7).

**Signal level.** The SA868 datasheet V1.3 specifies about 10 mV at `MIC_IN` for 1.5/2.5 kHz deviation. The first default,
12/1000 of full scale (14 mV RMS at the pin), was calculated from that, and on 2026-12-30 two boards decoded nothing from
each other with it. ESP32APRS_T-TWR (commit `605d0f3`), which works on the same boards according to the operator, uses a
sigma-delta duty of ±95 of ±128, i.e. about 740/1000. That is the default since firmware 0.3.1 (since 0.3.2 the pin carries a square wave, so the level has almost no effect). The level is therefore the
prime suspect, but the fix is **not yet verified on air** and the deviation is not measured. Too high a level over-deviates
and splatters. Adjust it with the setting "Audio level" or the console command `drive`.

## 4. RX audio path (the critical question) — stock, no modification

Sheet 3/7 of `T-TWR-Plus_Rev2.1.pdf` ("Radio Module", "ADC Offset circuit", "Analog Switch"):

```
SA868 pin 3 AF_OUT ── RADIO_AUDIO_OUT
   ├─ R24 10 kΩ → AGND                                   (load / DC drain for AF_OUT)
   └─ C34 100 nF ── node X ── R23 10 kΩ ── BIAS rail
                       │
                       ├─ R25 10 kΩ → AGND
                       ├─ D3 1N4148WT  (anode X, cathode BIAS rail)
                       ├─ D4 1N4148WT  (anode AGND, cathode X)
                       └─ AUDIO2ESP → ESP32-S3 GPIO1

BIAS rail = EXT_VDD ── R22 47 kΩ ──┬── C32 100 µF → AGND
                                    └── C33 100 nF → AGND
```

* **This circuit is populated and permanently connected**; it is not behind the microphone/speaker muxes, so
  `MIC_CH_SEL` does not affect it. The wiki pin table lists SA868 "AU" → GPIO1 and the library defines
  `SA8682ESP_AUDIO (1)`. (The library sets GPIO1 to `OPEN_DRAIN` only in `sleep()`, which the modem never calls.)
* `EXT_VDD` is switched from `RF_VCC` (≈ VBAT through ferrite FB1) by P-channel MOSFET Q1, which is turned on by
  `RADIO_PD` (GPIO40 high) via Q2/R68/R67 (sheet 2/7). So the bias exists only while the radio is powered up.
* **DC bias calculation** (DC paths only; C32/C33 hold the BIAS rail, C34 blocks AF_OUT's own DC):
  `BIAS = EXT_VDD × (R23+R25)/(R22+R23+R25) = EXT_VDD × 20/67 ≈ 0.2985 × VBAT`,
  `V(X) = BIAS × R25/(R23+R25) = 0.1493 × VBAT`.
  At VBAT = 4.1 V → BIAS ≈ 1.22 V, **X ≈ 0.61 V**; at 3.6 V → **0.54 V**; at 3.3 V → **0.49 V**.
  Quiescent divider current ≈ VBAT/67 kΩ ≈ 61 µA (matches the schematic note "Power Supply Current 67 uA").
* **Clamps:** D4 conducts if X tries to go below −0.7 V; D3 conducts if X rises above BIAS + 0.7 V (≈ 1.9 V at
  4.1 V battery). The ADC input is therefore bounded inside the ESP32-S3 range for normal audio levels, and the bias
  tracks the battery voltage (not a fixed 1.65 V mid-rail). Positive headroom above the bias is what limits the
  usable AF_OUT amplitude; negative headroom is larger.
* **ADC channel:** GPIO1 is `ADC1_CHANNEL_0` on ESP32-S3 (confirmed in `soc/adc_channel.h` of Arduino-ESP32 3.3.13:
  `ADC1_CHANNEL_0_GPIO_NUM 1`). The schematic pin table labels IO1 as "ADC1_CH1" — that label is off by one (GPIO2
  is ADC1 channel 1) and is a documentation typo, not a different pin. GPIO1 is also an RTC/ADC1 pin, so it is not
  affected by Wi-Fi/ADC2 restrictions.
* **AF_OUT level**: the datasheet gives about 700 mV (200 Ω source). Measured open-squelch noise fills the usable range
  at volume 8 and clips at the clamp; volume 4 stays clear of it (§9), so 4 is the default. If the swing is too small at 12 dB attenuation, switch the sampling
  attenuation to 6 dB (0–1.25 V range, ~2.5× better resolution; bias 0.5–0.6 V still leaves ~0.65 V headroom).

### 4.1 Why the on-board microphone path is NOT the receive path

`ESP_MIC_ADC` (GPIO15) receives the **on-board microphone** through U6/U9 only when `MIC_CH_SEL` = HIGH. It never
carries `AF_OUT`. `RADIO_AUDIO_OUT` goes separately to GPIO1. (The wiki's "Battery Measurement: GPIO15" line is also
misleading; battery voltage is measured by the AXP2101 PMU over I²C, which is what the firmware uses.)

## 5. SA868 control behaviour relevant to the modem

| Item | Behaviour / decision |
| --- | --- |
| PTT | SA868 pin 5: LOW = transmit, HIGH = receive. Library: `radio.transmit()` / `radio.receive()`. |
| Audio ON | Outputs LOW to enable the external speaker amplifier during reception; not needed for AF_OUT sampling (the speaker path is unused by the modem). |
| AF_OUT | Always available from the SA868's own audio amplifier; squelch/volume affect it. |
| Squelch | `AT+DMOSETGROUP=…,SQ,…` with `SQ=4`. Measured on air: `SQ=0` (monitor mode) mutes the audio for 16 ms at random and damages packets. The input of the speaker amplifier is switched to the silent GPIO45. |
| Volume | `AT+DMOSETVOLUME=1..8`; modem sets 4 (8 clips, §9). |
| Filters | `AT+SETFILTER=pre/de-emph,highpass,lowpass` where **0 = filter ON, 1 = OFF**. LILYGO's `setFilter(a,b,c)` inverts its arguments before sending. The modem switches all three ON (last section). |
| Squelch pin | `SA868_SQL` (GPIO2): LOW when a signal is received (Rev2.1 only, pull-up + interrupt). Marks the channel as busy; not trusted as a packet detector. |
| RSSI | `AT+RSSI?` → `RSSI:XXX`. Not wired into the MVP UI until verified; the status TLV is reserved. |
| Battery voltage | AXP2101 via XPowersLib (`twr.getBattVoltage()`), not an ESP ADC. No fabricated battery percentage unless the PMU provides a defensible value. |
| TX = RX frequency | Simplex direct mode. Frequency comes only from the operator (app settings, else `private_config.h`); no default frequency is compiled in. |
| Idle RX | `radio.receive()` after every transmission and at boot. |

## 6. Power, antenna and RF safety constraints

* Rev2.1 **requires a charged 18650/21700 battery** for RF operation; USB alone is insufficient for the SA868 and the
  PMU may shut down. RF_VCC is fed directly from VBAT in Rev2.1 for lower noise.
* Connect the correct VHF antenna **before** powering the board. Never transmit without an antenna.
* Use low power (`TWR_RF_LOW_POWER = true`) unless explicitly configured otherwise; high power heats the module and
  draws large current.
* Frequency, callsign, power and `TWR_RF_TX_ENABLE` must all be set, in the app or in `private_config.h` (saved app settings win); otherwise the firmware
  keeps RF transmission disabled. Only transmit on the operator's authorised VHF channel, with plain-language
  technical test messages and proper station identification (see README/regulatory section).

## 7. Sampling and drive strategy (chosen implementation)

### RX — ESP-IDF ADC continuous (DMA) on ADC1 channel 0 (GPIO1)

* `adc_continuous_new_handle()` + `adc_continuous_config()`: single unit ADC1, channel 0, 12-bit, 12 dB attenuation
  (default; 6 dB is a compile-time option), **sample rate 19200 Hz** (16 samples per 1200-baud symbol).
* DMA frame size 256 bytes (64 samples of `adc_digi_output_data_t`, type 2); the radio task drains the driver in a
  loop (20 ms of audio per 64-sample read is not practical — frames are read continuously, 64 samples ≈ 3.33 ms).
* Raw 12-bit values are converted to float, DC-tracked (the ~0.5–0.6 V hardware bias becomes a slowly varying offset
  around code ~650–800 at 12 dB), then go through the quadrature correlator + DPLL demodulator (`afsk_modem.cpp`).
* No busy-loop `analogRead()`. Demodulation runs in the dedicated radio task, independent of BLE.
* Expected raw codes at 12 dB attenuation (0–≈3.1 V full scale, 12-bit): bias code ≈ 650–810 depending on battery
  voltage; an AF_OUT swing of ±0.3 V moves the code by roughly ±400 counts. Verify on the bench.

### TX — I²S PDM TX DMA on GPIO18 (used until firmware 0.3.1)

Since 0.3.2 the output is a square wave from I²S in standard mode, see the last section.

* The ESP32-S3 has no DAC. The modem synthesises 19200 Hz 16-bit PCM (phase-continuous Bell 202) and streams it
  through the ESP-IDF `i2s_pdm_tx` channel with GPIO18 as data output (the same peripheral family used by LILYGO's
  `WAV_Player` example on GPIO45), relying on the on-board R30 1.5 kΩ / C41 10 nF / C40 1 µF network as the
  reconstruction filter. DMA-driven, no per-sample ISR, no blocking delay loops.
* The PDM up-sampling ratio must be 960:480. The IDF default for this rate (960:192) produced spurious tones as strong as
  the signal on the real pin, and no frame could be decoded.
* Software amplitude scaling (`TWR_TX_AMP_PERMILLE`) sets the deviation. Unimplemented fallback if PDM proves unsuitable on air:
  LEDC PWM at 78.125 kHz carrier with a hardware-timer update; the waveform generator is shared.
* The symbol clock is derived from the PDM sample clock (TX) and the ADC continuous clock (RX), so BLE activity does
  not perturb the audio timing.

### Turnaround

Half-duplex timing (`PTT_LEAD_MS 250`, `PTT_TAIL_MS 25`, `RX_SETTLE_MS 60`, `TURNAROUND_MS 150`) is defined in
`RADIO_PROTOCOL.md` §3.3. `radio.transmit()` is asserted before the preamble starts and `radio.receive()` after the
tail + 25 ms; the receiver does not key its ACK until 150 ms after the frame's closing flag.

## 8. Fallback if the GPIO1 route were absent (not needed for Rev2.1; documented for completeness)

Because the stock route exists, **no board modification is proposed or required**. If a particular board were found
to have an unpopulated `AUDIO2ESP` network, the minimal reversible modification would be: a 10 kΩ / 10 nF series
network plus a 10 kΩ/10 kΩ divider from `EXT_VDD` to bias a free ADC1 pin (e.g. GPIO14/GPIO16 on the expansion
header) at ≈ VBAT/4, tap `AF_OUT` through a 100 nF capacitor, add 1N4148 clamps to AGND/bias, and lift the series
resistor to disconnect the original net. This requires explicit human approval and is out of scope for the MVP.

## 9. Bench results (2026-12-29, one Rev2.1 VHF board, no transmission)

| Check | Result |
| --- | --- |
| Boot, PMU | PMU answers; battery 3.63–3.65 V |
| SA868 UART | Module answers; monitor mode, filter and volume commands accepted; VHF identified by the OLED address |
| ADC sample rate | 19231.7 Hz (+0.17 %, within the demodulator's tolerance), no overflows |
| GPIO1 bias | mean 625 counts, squelch closed: 1.8 counts RMS noise. Matches the 0.149 × VBAT calculation |
| GPIO1 with open squelch | FM noise appears and follows the volume: RMS 100 / 217 / 592 counts at volume 1 / 4 / 8. **This proves that AF_OUT reaches GPIO1.** Volume 8 clips (0..2031), volume 4 does not (134..1118) |
| Demodulator load | 1.9 µs per sample of a 52.1 µs budget |
| GPIO18 PDM output | Clean 1200 and 2200 Hz tones, spurious about 1 % of the signal; level linear from 500/1000 down to 12/1000 (0.0120 measured, noise floor 0.0009) |
| Software loopback through GPIO18 | Frame modulated by the radio task, sampled at the pin by the other core, decoded: 6 of 6 |

Still open: deviation, range, and battery behaviour while transmitting. See `TEST_PLAN.md` section 3.

## 10. Known limitations and risks

* The real deviation has not been measured.
* The `EXT_VDD` bias tracks VBAT; at a full 4.2 V battery the positive headroom above the ~0.63 V bias is ≈ 2.5 V at
  the ADC pin, so no clipping is expected for normal AF_OUT levels, but over-voltage protection relies on D3/D4 and
  the ESP32-S3 input structure. Do not raise AF_OUT volume beyond 8 or inject external signals into the node.
* `SA868_SQL` reads "active" all the time with `SQ=0`; with `SQ=4` it is usable.
* SA868 filters/volume may need empirical tuning for best 1200/2200 Hz eye opening; the interface is a flat audio
  path (no modem tones generated by the radio itself, no HDLC/AX.25 support in the SA868).
* The radio's RF emission is analogue FM voice; the operator must hold a valid amateur licence and operate only on
  the authorised channel with plain-language technical messages.

## On-air findings, 2026-12-31 (firmware 0.3.2, two boards side by side)

These replace any earlier statement in this file about PDM output, flat audio filters and open squelch.

* **Frequency:** at 145.550 MHz the boards hardly hear each other (RSSI 56, same as idle), also with a different firmware.
  At 144.800 MHz the RSSI is 102-113. The reason is not known.
* **Audio level:** 12/1000 and 40/1000 never decoded.
* **Audio filters** (`AT+SETFILTER=0,0,0`, all on): with flat audio the receiver's squelch closes for about 200 ms in the
  middle of packets. The demodulator undoes the de-emphasis with a first difference.
* **Transmit waveform:** a plain square wave from I2S (1/32 sample edges). With PDM about a third of the packets from one
  board were damaged; with the square wave none of 20 sent.
* **High power:** at close range it disturbs USB and Bluetooth. One board lost most packets at high power with its
  battery at 3.67 V; the battery is the suspected cause, not proven.
