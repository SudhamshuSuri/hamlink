# HamLink — Radio Protocol (TWM1 over AX.25 UI / Bell 202 AFSK)

Status: **Implemented contract** (firmware + Android both build against this document).
Everything in this file is normative for the MVP unless marked *informative*.

## 1. Stack

| Layer | Choice |
| --- | --- |
| Modulation | Bell 202 AFSK, audio FSK, phase-continuous |
| Symbol rate | 1200 baud |
| Mark (bit 1) | 1200 Hz |
| Space (bit 0) | 2200 Hz |
| Audio sample rate | 19200 Hz (16 samples / symbol) |
| Physical framing | HDLC flags, bit stuffing, NRZI |
| Link framing | AX.25 UI frames, no digipeaters, addressed to one station or to everybody (`QST`) |
| Error detection | AX.25 FCS = CRC-16/X.25 |
| Application protocol | TWM1 (binary header + payload) |
| Reliability | To everybody: none, sent once. To one station: stop-and-wait `RADIO_ACK`, bounded retries (3 attempts) + end-to-end `PHONE_DELIVERY_RECEIPT` |
| Duplex | Half-duplex simplex, one shared VHF channel (TX = RX frequency) |

The SA868 UART is used **only** for radio configuration (`AT+...`). Application data never goes through the UART.

## 2. AX.25 UI frame

```
+----------+----------+---------+-----+----------+-----+----------+
| Flag 7E  | Dest 7B  | Src 7B  | 03  |    F0    | ... | FCS 2B   | Flag 7E |
+----------+----------+---------+-----+----------+-----+----------+
                                                    Info: TWM1 frame (14..110 bytes)
```

* Source address = callsign/SSID of the sending board. Destination address = callsign/SSID of one station, or `QST-0`,
  the customary amateur packet address for all stations.
* No digipeater addresses. Command frame: destination C-bit = 1, source C-bit = 0.
* Control = `0x03` (UI), PID = `0xF0` (no layer 3).
* Info field = one complete TWM1 frame (section 5), max 110 bytes.
* Complete frame body without flags: 14 + 1 + 1 + N + 2 bytes, where N = 14..110. Maximum 128 bytes.

### 2.1 Address encoding

For each of the six characters of the callsign: uppercase ASCII, left-justified, space padded (`0x20`), shifted left one bit (`c << 1`). The seventh byte is:

```
bit 7 6 5 4 3 2 1 0
    C 1 1 s s s s E
```

* bit 7 = C bit (1 for destination, 0 for source in a command frame)
* bits 6..5 = `11` (reserved, set by the sender; the receiver ignores them)
* bits 4..1 = SSID (0..15)
* bit 0 = extension bit: 0 for destination, 1 for source (last address)

### 2.2 FCS (CRC-16/X.25)

* Polynomial `0x1021` reflected → `0x8408`, init `0xFFFF`, refin/refout = true, xorout `0xFFFF`.
* Check value: `CRC("123456789") = 0x906E`.
* Calculated over the frame body **only** (destination .. info). Transmitted low byte first, high byte second.

### 2.3 HDLC, bit stuffing, NRZI, flags

* Bytes are sent **LSB first**.
* Flag = `0x7E`. Preamble = 32 flag bytes; closing flag after the FCS; tail = 4 additional flag bytes.
* Bit stuffing is applied to the frame body + FCS (everything between the opening and closing flag): after five contiguous `1` bits insert one `0` bit. Flags are never stuffed.
* NRZI: a `0` bit causes a tone transition (mark↔space); a `1` bit keeps the current tone. The transmitter starts on mark.
* Receiver hunts for `0x7E` flags in the NRZI-decoded bit stream, removes a `0` after five `1`s, aborts a frame on seven `1`s, validates length (address+control+PID+info+FCS, 18..128 bytes) and FCS.

### 2.4 Verified test vector (independent Python reference, `test/` uses the same values)

Callsigns: dest `VU2XYZ-0`, source `VU2ABC-0`. TWM1 `TEXT_MESSAGE`, message ID `0x0123456789ABCDEF`, text `Hello from Node A`.

```
TWM1 info (31 bytes):
545701010123456789abcdef001148656c6c6f2066726f6d204e6f64652041

AX.25 frame incl. FCS (49 bytes, FCS = EF 00):
acaa64b0b2b4e0acaa648284866103f0545701010123456789abcdef001148656c6c6f2066726f6d204e6f64652041ef00

HDLC bit-stuffed body: 393 bits; LSB-first packed (50 bytes):
acaa64b0b2b4e0acaa648284866103f0545701010123456789abcdd7012290cad8d8de40cce4deda409cdec8ca4082de0100
```

`RADIO_ACK` example (type 0x02, ID `0x1122334455667788`, payload `00`), 33 bytes, FCS `61 8E`:

```
acaa64828486e0acaa64b0b2b46103f0545701021122334455667788000100618e
```

> Interoperability note: this is the standard AX.25 UI subset (no digipeaters, no modulo-8 I/S frames). It has been checked
> with audio files in both directions against Dire Wolf 1.7 (`docs/TEST_PLAN.md` section 1.3), **not** over the air.
> That covers this UI subset only; do not claim general AX.25 interoperability.

## 3. AFSK physical layer

### 3.1 Transmit

1. Start the I2S output with silence (lets the AC coupling settle), then `radio.transmit()` (SA868 PTT
   low) and `PTT_LEAD_MS = 250 ms` more silence.
2. Send `TX_PREAMBLE_FLAGS = 32` flags (≈ 0.27 s incl. stuffing) — TXDELAY / receiver AGC & bit sync.
3. Send stuffed frame body + closing flag + `TX_TAIL_FLAGS = 4` flags.
4. Send silence until the DMA ring has drained plus `PTT_TAIL_MS = 25 ms`, then `radio.receive()`, stop the audio
   output and wait `RX_SETTLE_MS = 60 ms`. A hardware timer releases PTT after 4 s if the task ever hangs.

Phase-continuous synthesis at 19200 Hz: phase accumulator (32-bit, fractional), increment = `f * 2^32 / 19200`
(mark: `268435456`, space: `492131669`), sine lookup table (256 entries), 16-bit PCM. Tone switches happen on
symbol boundaries without resetting the phase accumulator. The PCM is then sent as a square wave: 32 output bits per
sample, with each edge placed at the interpolated zero crossing. `TWR_TX_AMP_PERMILLE` therefore has almost no effect.

### 3.2 Receive

* Sample rate 19200 Hz, 16 samples per symbol.
* First difference (removes the DC bias and undoes the de-emphasis of the radio) → quadrature correlators at 1200 Hz
  and 2200 Hz over a sliding 20-sample window → each tone is normalised to its own slowly decaying peak → the soft
  value is the difference.
* Bit clock: each tone transition pulls the symbol phase by 8 % of the error. The bit is decided in the middle of the
  symbol, interpolated between samples.
* HDLC deframer on NRZI-decoded bits → FCS check → AX.25 address check (destination must be the local callsign/SSID
  or `QST`) → TWM1 parse. A source equal to the local address means that two boards share a callsign: the frame is
  ignored and the display shows `CALLSIGN IN USE!`.
* A receive attempt is only accepted after a valid flag + complete frame + valid FCS. Squelch/`SQL` pin activity is
  **not** proof of reception.

### 3.3 Timing contract

| Constant | Value | Meaning |
| --- | --- | --- |
| `ACK_TIMEOUT_MS` | 3000 | Wait for `RADIO_ACK` after our transmission ends |
| `MAX_TX_ATTEMPTS` | 3 | Total transmissions of a reliable frame (1 initial + 2 retries) |
| `RETRY_BACKOFF_MIN_MS` / `MAX_MS` | 200 / 2000 | Random wait before a retry |
| `TURNAROUND_MS` | 150 | Receiver wait after frame end before keying its own transmitter (ACK/response) |
| `ACCESS_WAIT_MS` + n × `ACCESS_SLOT_MS` | 500 + (0..7) × 250 | Wait after any traffic before sending anything but an ACK (section 6.5) |
| `AWAITING_PHONE_GRACE_MS` | 5000 | Time Node A waits for a phone receipt before the next queued outgoing message may start; late receipts are still honoured |
| `PTT_LEAD_MS` / `PTT_TAIL_MS` / `RX_SETTLE_MS` | 250 / 25 / 60 | SA868 keying and settling |

Frame airtime at 1200 baud (approx.): `RADIO_ACK` 0.55 s, typical 20-char text 1.25 s, maximum 96-byte text 1.65 s.

## 4. SA868 configuration (AT commands via the LILYGO library)

| Parameter | Value | Reason |
| --- | --- | --- |
| TX frequency = RX frequency | Setting of the operator | Simplex; must be the authorised channel. No default. |
| TX power | `TWR_RF_LOW_POWER` (true → low power) | Low power is recommended by LILYGO (less heat/current); configure explicitly |
| RX / TX CTCSS-DCS | `0000` (none) | Do not obscure or gate the data channel |
| Squelch `SQ` | `4` | With 0 the module mutes its audio for 16 ms at random. The squelch pin also marks the channel as busy |
| Volume | `4` (`TWR_RADIO_VOLUME`) | Measured: 8 drives the ADC input into its clamp on open-squelch noise |
| Filters | all ON (`AT+SETFILTER=0,0,0`) | With flat audio the squelch of the receiver closed in the middle of packets |

`radio.setGroup()` / `radio.setFilter()` / `radio.setVolume()` are called explicitly after `radio.begin()`; failures
are reported on serial and force radio state `ERROR` (RF TX is then refused).

## 5. TWM1 application frame

Fixed 14-byte big-endian header, followed by `length` payload bytes:

| Offset | Size | Field | Notes |
| --- | --- | --- | --- |
| 0 | 2 | Magic | ASCII `"TW"` = `0x54 0x57` |
| 2 | 1 | Version | `0x01` |
| 3 | 1 | Type | see below |
| 4 | 8 | Message ID | uint64 big-endian; random, non-zero; preserved across retries and reused by ACK/receipt/response |
| 12 | 2 | Payload length `N` | uint16 big-endian, `0..96` |
| 14 | N | Payload | type-specific |

* `TWM1_HEADER_LEN = 14`, `TWM1_MAX_PAYLOAD = 96`, `TWM1_MAX_FRAME = 110`.
* Any frame with bad magic/version, `N > 96`, `14 + N != AX.25 info length`, unknown type, or invalid payload is rejected.

### 5.1 Types

| Code | Name | Payload | Reliable (needs `RADIO_ACK`)? |
| --- | --- | --- | --- |
| `0x01` | `TEXT_MESSAGE` | UTF-8 text, 1..96 bytes, valid UTF-8, no NUL, no C0 controls except `\n` (0x0A) and tab (0x09) | YES |
| `0x02` | `RADIO_ACK` | 1 byte result code; `0x00` = ACCEPTED (only defined value) | no |
| `0x03` | `PHONE_DELIVERY_RECEIPT` | empty (0 bytes); header Message ID = delivered message | no |
| `0x04` | `STATUS_REQUEST` | empty; header Message ID = request ID chosen by Phone A | YES |
| `0x05` | `STATUS_RESPONSE` | TLV list (§5.2); header Message ID = request ID being answered | no |
| `0x06` | `PROTOCOL_ERROR` | byte 0 = error code, bytes 1.. = optional UTF-8 detail (0..64) | no |

`RADIO_ACK`, `PHONE_DELIVERY_RECEIPT` and `STATUS_RESPONSE` always carry the **same Message ID** as the frame they
answer, so pending tables can be correlated with a single 64-bit key. Receivers never ACK an ACK.

Error codes for `PROTOCOL_ERROR`: `1 UNSUPPORTED_VERSION`, `2 UNKNOWN_TYPE`, `3 MALFORMED_PAYLOAD`, `4 BUSY`,
`5 QUEUE_FULL`, `6 NOT_FOR_ME`, `7 INTERNAL`. Sending `PROTOCOL_ERROR` over RF is best-effort and rate-limited
(at most one per 5 s); receivers must ignore unknown error codes.

### 5.2 `STATUS_RESPONSE` payload — TLV list

`type (1 byte) | length (1 byte) | value (length bytes)`, concatenated, max 96 bytes total.

| TLV | Name | Length | Encoding | Required |
| --- | --- | --- | --- | --- |
| `0x01` | reserved | | was the node letter of the two-station version; ignored | no |
| `0x02` | `CALLSIGN` | 1..10 | UTF-8/ASCII callsign (`VU2ABC`, optional `-SSID` already included in string) | yes |
| `0x03` | `BATTERY_MV` | 2 | uint16 BE, millivolts (AXP2101 `getBattVoltage()`) | yes |
| `0x04` | `BATTERY_PCT` | 1 | uint8 0..100; **omitted** unless a defensible measurement exists | no |
| `0x05` | `UPTIME_S` | 4 | uint32 BE, seconds since boot | yes |
| `0x06` | `FIRMWARE_VERSION` | 1..16 | UTF-8 string | yes |
| `0x07` | `RADIO_STATE` | 1 | radio state code (§5.3) | yes |
| `0x08` | `RSSI` | 1 | reserved; only if SA868 `AT+RSSI?` is verified; **omitted** in the MVP | no |

Unknown TLV types are ignored; duplicate TLVs: first occurrence wins. Unknown/absent required TLVs make the frame
malformed (dropped, no ACK). TLVs must exactly fill the payload (no trailing bytes).

### 5.3 Radio state codes

| Code | Name | Code | Name |
| --- | --- | --- | --- |
| 0 | `BOOT` | 6 | `TX_ACTIVE` |
| 1 | `BOARD_INIT` | 7 | `WAITING_FOR_ACK` |
| 2 | `RADIO_INIT` | 8 | `RX_FRAME` |
| 3 | `BLE_ADVERTISING` | 9 | `PROCESSING_FRAME` |
| 4 | `RX_IDLE` | 10 | `ERROR` |
| 5 | `TX_PENDING` | | |

The same names are used verbatim in BLE JSON (`radioState`) and the OLED.

## 6. Messaging semantics

### 6.0 Messages to everybody

`TEXT_MESSAGE` with destination `QST`. It is transmitted once. Receivers show it but send neither `RADIO_ACK` nor
`PHONE_DELIVERY_RECEIPT`, because all of them would answer at the same moment. The states are `QUEUED` →
`TRANSMITTING` → `SENT`; `SENT` says nothing about reception. All other frame types are ignored if they are addressed to
`QST`. A receiver without a phone keeps the newest 16 of these messages, separate from the queue for direct ones.

The rest of this section is about messages to **one** station. ACKs, receipts, responses and errors count only if
they come from the station that was addressed.

### 6.1 States (BLE `MESSAGE_STATE`, per outgoing message on Phone A)

```
QUEUED -> TRANSMITTING -> RF_RECEIVED -> AWAITING_PHONE -> DELIVERED
              \-> (timeout x3) FAILED
```

* `QUEUED`: accepted from the phone, waiting for the half-duplex TX slot.
* `TRANSMITTING`: a TX attempt is on air (emitted again for each retry).
* `RF_RECEIVED`: a valid `RADIO_ACK` with matching Message ID arrived from the peer **node**.
* `AWAITING_PHONE`: peer node ACKed; waiting for `PHONE_DELIVERY_RECEIPT` originating from Phone B.
* `DELIVERED`: valid `PHONE_DELIVERY_RECEIPT` with matching Message ID arrived from the peer node.
* `FAILED`: final. `detail` is one of `NO_RADIO_ACK` (3 transmissions without ACK), `RF_TX_DISABLED` (no valid
  settings or transmission switched off), `RF_TX_ERROR` (the transmitter could not be used, e.g. battery missing or low),
  `PEER_REJECTED` (the peer answered `PROTOCOL_ERROR`).

A message is never marked `DELIVERED` because Node A finished transmitting.

### 6.2 Text message to phone delivery (Phone A → Phone B)

1. Phone A writes `SEND_TEXT` to Node A. Node A validates, assigns it to the outgoing queue, emits `QUEUED`
   (then `TRANSMITTING` when its turn comes).
2. Node A transmits the AX.25/TWM1 `TEXT_MESSAGE`, keys down, switches to RX (`WAITING_FOR_ACK`), starts `ACK_TIMEOUT_MS`.
3. Node B receives the frame, validates AX.25/FCS/TWM1. If the Message ID is new it appends the message to its
   bounded incoming queue (8 entries; if full it does **not** ACK — back-pressure). If it is a known duplicate it
   re-ACKs without delivering it again; if Phone B has already confirmed it, the receipt is sent again too, because
   the first one may have been lost.
4. Node B waits `TURNAROUND_MS`, transmits `RADIO_ACK` (result `0x00`, same Message ID).
5. Node B emits `INCOMING_TEXT` to Phone B immediately (if Phone B is connected and subscribed); otherwise the
   message stays queued and is emitted when Phone B subscribes. Node B keeps queued incoming messages until
   Phone B acknowledges them with `PHONE_DELIVERY_RECEIPT` (bounded, RAM-only).
6. Phone B displays the message right away and writes `PHONE_DELIVERY_RECEIPT` for the Message ID.
   Node B removes it from the pending-for-phone queue and transmits TWM1 `PHONE_DELIVERY_RECEIPT` over RF
   (best effort; if the node is currently transmitting, it is sent after that TX completes).
7. Node A receives the `PHONE_DELIVERY_RECEIPT`, matches it to its pending outgoing entry, emits
   `MESSAGE_STATE ... DELIVERED` to Phone A and marks the entry terminal.
   If Phone B's receipt never arrives, Phone A stays in `AWAITING_PHONE`; after `AWAITING_PHONE_GRACE_MS`
   Node A may start the next queued outgoing message, but a late receipt with the same Message ID still
   produces `DELIVERED`. A receipt that arrives although every `RADIO_ACK` was lost also counts as `DELIVERED`.

Retries: while waiting for `RADIO_ACK`, on timeout Node A re-enqueues the **identical** frame (same Message ID)
with backoff after attempts 1 and 2; after attempt 3 times out it emits `FAILED` (`NO_RADIO_ACK`). Node B suppresses
duplicates by Message ID, so retransmissions never duplicate the message on Phone B. Stop-and-wait: only one
reliable frame (TEXT_MESSAGE or STATUS_REQUEST) is outstanding on the air per node.

### 6.3 Remote status request/response

1. Phone A writes `REQUEST_PEER_STATUS` (`requestId`). Node A emits nothing to Phone A yet; it queues TWM1
   `STATUS_REQUEST` with Message ID = requestId (16 hex digits, zero-padded) and sends it like a text message
   (same retries, `RADIO_ACK` handling).
2. Node B validates and sends `RADIO_ACK` (again for a duplicate request, whose answer may have been lost), then transmits TWM1 `STATUS_RESPONSE`
   (Message ID = requestId) built from live data (`device_status`), after the ACK transmission has finished.
3. Node A receives `STATUS_RESPONSE`, parses the TLVs, emits BLE `PEER_STATUS` (echoing `requestId`) to Phone A.
   Unknown request IDs are still forwarded to the phone (the phone ignores unknown IDs); duplicates of a response
   are forwarded only once per requestId (bounded cache).
4. No ACK is sent for `STATUS_RESPONSE`. Both nodes return to RX after transmitting. Status is strictly on-demand —
   there is no periodic beacon.

### 6.4 Bounded memory & duplicate suppression

| Structure | Bound | Behaviour when full |
| --- | --- | --- |
| RX duplicate cache for texts `(source, Message ID)` | 32 entries (ring) | oldest evicted |
| Incoming queue for phone (need phone receipt) | 8 messages | new TEXT_MESSAGE not ACKed (sender retries later) |
| Messages to everybody not yet confirmed by the phone | 16 messages | oldest dropped |
| Outgoing queue from phone | 4 messages | new `SEND_TEXT` rejected with BLE `ERROR QUEUE_FULL` |
| Texts that were ACKed and still wait for a phone receipt | 8 entries | oldest evicted (a later receipt for it is ignored) |
| Finished messages kept for replay to a reconnecting phone | 8 entries | oldest evicted |
| Recently completed request IDs (status responses) | 8 entries | oldest evicted |

All state is in RAM. A reboot loses queues, pending receipts and the duplicate cache; Phone B's pending incoming
messages survive only until the node reboots. Documented in `KNOWN_LIMITATIONS.md`.

### 6.5 Sharing the channel

More than two stations use the frequency, so each one has to leave room for answers to somebody else:

* Nobody transmits while the demodulator sees a packet carrier.
* The station that owes a `RADIO_ACK` sends it `TURNAROUND_MS` after the frame.
* Everything else waits `ACCESS_WAIT_MS` after the last traffic, so that such an ACK is heard first, plus a random number
  of slots, so that several waiting stations do not start together. On a quiet channel there is no wait.
* A station that hears a frame for somebody else also holds back its own ACKs for `ACCESS_WAIT_MS`.

Collisions are still possible: two stations can start within the same quarter second, or not hear each other at all.
Direct messages recover by retrying, messages to everybody do not.

## 7. Out of scope

No digipeaters, no connected-mode AX.25 (I/S frames, windowing), no fragmentation at the AX.25 layer, no encryption,
no collision detection, no periodic beacons. The transmitter does wait while the demodulator sees another station's
HDLC flags or frame (data carrier detect); it does not sense voice or other modulation.
