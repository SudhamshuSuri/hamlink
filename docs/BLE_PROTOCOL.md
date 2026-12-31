# HamLink — BLE Protocol (Phone ↔ T-TWR Node)

Status: **Implemented contract** (firmware `src/ble/*`, Android `ble/*`, `protocol/*`). The node side was tested on a
real board with `scripts/ble_bench_test.py`; the Android side has unit tests and was run on one phone against that board.
The phone is the BLE Central (GATT client); the T-TWR is the Peripheral (GATT server).

## 1. GATT service

Service UUID: `7d2b0001-7a5e-4e6b-9f68-8c0d5a2b0000`

| Characteristic | UUID | Properties | Direction | Content |
| --- | --- | --- | --- | --- |
| `COMMAND` | `7d2b0002-7a5e-4e6b-9f68-8c0d5a2b0000` | WRITE, WRITE_WITH_RESPONSE | Phone → Node | Fragmented JSON envelopes (§3, §4) |
| `EVENT` | `7d2b0003-7a5e-4e6b-9f68-8c0d5a2b0000` | NOTIFY | Node → Phone | Fragmented JSON envelopes (§3, §4) |
| `STATUS` | `7d2b0004-7a5e-4e6b-9f68-8c0d5a2b0000` | READ, NOTIFY | Node → Phone | READ: current local status JSON, **unfragmented** (a GATT long read if needed). NOTIFY is declared but not used by the firmware; `LOCAL_STATUS` is pushed on `EVENT` |
| `INFO` | `7d2b0005-7a5e-4e6b-9f68-8c0d5a2b0000` | READ | Node → Phone | Static info JSON, unfragmented, ≤ 512 bytes |

* The node advertises the service UUID and a unique name `TWR-XXXX` (last two bytes of the Bluetooth
  MAC, uppercase hex; also on the display). The name is also exposed in the scan response. Advertising is connectable and
  undirected.
* Only one phone connection is required per node; the node accepts the first central and keeps advertising when idle.
* The phone subscribes to `EVENT` notifications (CCCD `0x2902` = `0x0001`) and requests an ATT MTU of 247
  (`requestMtu(247)`); it also subscribes to `STATUS` notifications if it wants push status updates. The protocol
  works with the default ATT MTU of 23 because every write/notification is fragmented.
* No bonding, pairing or authentication is used (out of scope).

## 2. Fragment format (all COMMAND writes and all EVENT/STATUS notifications)

Every GATT write value and every notification on `COMMAND`/`EVENT`/`STATUS` is **one fragment**:

| Offset | Size | Field | Notes |
| --- | --- | --- | --- |
| 0 | 2 | Magic | `0x54 0x57` (`"TW"`) |
| 2 | 1 | Protocol version | `0x01` |
| 3 | 2 | Transfer ID | uint16 big-endian; sender-generated, incremented per transfer (wraps; skip 0) |
| 5 | 1 | Fragment index | 0-based |
| 6 | 1 | Fragment count | 1..255; total fragments in this transfer |
| 7 | 2 | Total transfer length | uint16 big-endian, 1..512 (assembled envelope bytes) |
| 9 | n | Fragment payload | `n >= 1`; `9 + n <= ATT_MTU - 3` |

Header length is **9 bytes**. With the default ATT MTU 23 the write/notification payload is 20 bytes → 11 envelope
bytes per fragment. With MTU 247 a full 244-byte value carries 235 envelope bytes per fragment.

Rules (receiver):

1. Fragments of a transfer are sent strictly in index order 0, 1, …, count-1. Phone writes use
   **Write With Response** (`WRITE_TYPE_DEFAULT`) and the phone waits for `onCharacteristicWrite` before sending
   the next fragment.
2. A fragment with bad magic/version, `count == 0`, `index >= count`, `totalLength == 0`, `totalLength > 512`,
   `fragment payload == 0`, or `9 + n > (ATT_MTU - 3)` is malformed: the receiver discards any in-progress transfer
   and reports an error if it can (`ERROR FRAGMENT_ERROR` on EVENT, rate-limited).
3. Index 0 always starts a new reassembly (discarding an older incomplete one). All fragments must carry the same
   Transfer ID, fragment count and total length, and their payload lengths must sum exactly to `totalLength`
   (the receiver also rejects a transfer early if the running total exceeds `totalLength`).
4. An out-of-order or duplicate index, or a mismatch of Transfer ID/count/length, discards the in-progress transfer.
5. Reassembly timeout: if a transfer is not completed within **3000 ms** of its first fragment, it is discarded.
   Only one inbound reassembly buffer per direction (bounded memory: 512 bytes + metadata).
6. After a disconnect, both sides discard any in-progress reassembly.
7. Envelopes are UTF-8 JSON, max **512 bytes** assembled. The receiver rejects envelopes that are not valid UTF-8,
   not a JSON object, exceed 512 bytes, or have `"v"` != 1.

The sender computes the fragment payload size as `min(ATT_MTU - 3 - 9, remaining)`. If the MTU is unknown, it uses
20-byte values (11 envelope bytes per fragment). A 512-byte envelope therefore needs at most 47 fragments.

## 3. JSON envelopes

All envelopes are UTF-8 JSON objects with `"v":1` and `"type":"<NAME>"`. Field names are case-sensitive. Unknown
fields must be ignored; missing or wrongly typed required fields make the envelope invalid. Lengths are enforced on
the **decoded** values:

* `messageId` / `requestId`: string of exactly 16 lowercase hex digits representing a uint64 (no `0x`, not all zero).
* `text`: JSON string, 1..96 bytes when UTF-8 encoded, valid UTF-8, no NUL, no C0 controls except `\n` and `\t`.
* `to` / `from`: a station, `CALL` or `CALL-SSID` (SSID 1..15; 3..6 capital letters and digits with at least one of
  each). `to` can also be `"ALL"`: every station on the frequency.
* Strings are length-checked in bytes (`callsign` ≤ 10, `firmwareVersion` ≤ 16, `detail` ≤ 64, `message` ≤ 64).

### 3.1 Phone → Node (`COMMAND` characteristic)

| Type | Fields | Meaning |
| --- | --- | --- |
| `SEND_TEXT` | `messageId`, `to`, `text` | Queue a text for one station or for `ALL`. `to` is required: a command without it is rejected, never sent to everybody. Phone generates a random non-zero 64-bit ID. |
| `PHONE_DELIVERY_RECEIPT` | `messageId` | The phone shows the message. The node forwards the receipt over RF, except for messages to `ALL`: there it only stops replaying the message. |
| `REQUEST_PEER_STATUS` | `requestId`, `to` | Ask one station (not `ALL`) for its status. The node sends TWM1 `STATUS_REQUEST` with Message ID = requestId. |
| `REQUEST_LOCAL_STATUS` | — | Ask the local node to send a `LOCAL_STATUS` event now. |
| `GET_CONFIG` | — | Ask for the node settings (§3.5). |
| `SET_CONFIG` | all settings fields of §3.5 | Propose new settings (§3.5). |

Examples:

```json
{"v":1,"type":"SEND_TEXT","messageId":"0123456789abcdef","to":"ALL","text":"Test message"}
{"v":1,"type":"SEND_TEXT","messageId":"0123456789abcdf0","to":"VU2XYZ-7","text":"Test message"}
{"v":1,"type":"PHONE_DELIVERY_RECEIPT","messageId":"0123456789abcdef"}
{"v":1,"type":"REQUEST_PEER_STATUS","requestId":"0011223344556677","to":"VU2XYZ"}
{"v":1,"type":"REQUEST_LOCAL_STATUS"}
```

Node responses to bad commands:

| Situation | Reply |
| --- | --- |
| Unknown `type` / not a command type | `ERROR` `INVALID_COMMAND` |
| Bad JSON, bad/missing field, oversized text, invalid ID, `to` missing, invalid or this station itself | `ERROR` `INVALID_MESSAGE` |
| Outgoing queue full (4) | `ERROR` `QUEUE_FULL` |
| Outgoing queue full for `REQUEST_PEER_STATUS` | `MESSAGE_STATE` `FAILED`, `detail:"QUEUE_FULL"`, `messageId` = requestId |
| Fragment-level violation | `ERROR` `FRAGMENT_ERROR` |

### 3.2 Node → Phone (`EVENT` characteristic notifications, fragmented; `STATUS` READ is unfragmented `LOCAL_STATUS`)

| Type | Fields | When |
| --- | --- | --- |
| `NODE_READY` | `callsign` (with `-SSID` only if SSID != 0), `ssid`, `firmwareVersion`, `bleName`, `protocolVersion` (1) | On connect and after the phone subscribes to `EVENT` |
| `MESSAGE_STATE` | `messageId`, `state` (one of §3.3), `detail` (optional string, e.g. `"NO_RADIO_ACK"`) | Outgoing message progress on the phone that sent it |
| `INCOMING_TEXT` | `messageId`, `from`, `to` (`ALL` or this station), `text` | A message was received; replayed for every still-unacknowledged queued message after (re)connect |
| `LOCAL_STATUS` | `callsign`, `firmwareVersion`, `bleState` ("CONNECTED"/"DISCONNECTED"), `radioState` (§5.3 of RADIO_PROTOCOL), `batteryMv` (int or null), `batteryPercent` (int 0..100, omitted if unavailable), `uptimeSeconds`, `lastRxAgoSeconds` (int or null), `firmwareVersion` | After subscribe, on `REQUEST_LOCAL_STATUS`, and when local status changes materially while subscribed (rate-limited ≥ 1 s) |
| `PEER_STATUS` | `requestId`, `from`, `callsign`, `batteryMv`, `batteryPercent` (optional), `uptimeSeconds`, `firmwareVersion`, `radioState` | `STATUS_RESPONSE` received over RF (or from cache) |
| `ERROR` | `code`, `message` | User-facing errors; codes: `INVALID_COMMAND`, `INVALID_MESSAGE`, `QUEUE_FULL`, `BUSY`, `FRAGMENT_ERROR`, `INTERNAL_ERROR`, `PEER_NO_ACK` (reserved) |

The node waits 300 ms after the `EVENT` CCCD write before it sends anything, so that the phone has finished its setup. A command from the phone ends this wait early.

Sequence on subscription/connection (after `EVENT` CCCD is written): `NODE_READY`, `LOCAL_STATUS`, then every queued
`INCOMING_TEXT` (in arrival order) that Phone B has not acknowledged, then the latest `MESSAGE_STATE` for each
unfinished outgoing message and for up to 8 recently finished ones (the phone may have missed `DELIVERED`). This is how the phone restores state after a reconnect. The phone must ignore
`INCOMING_TEXT` whose `messageId` it already shows (no duplicate bubbles; it may resend the receipt if it has not
yet done so during this app session).

Examples:

```json
{"v":1,"type":"NODE_READY","callsign":"VU2ABC","ssid":0,"firmwareVersion":"0.1.0","bleName":"TWR-1A2B","protocolVersion":1}
{"v":1,"type":"MESSAGE_STATE","messageId":"0123456789abcdef","state":"QUEUED"}
{"v":1,"type":"MESSAGE_STATE","messageId":"0123456789abcdef","state":"TRANSMITTING"}
{"v":1,"type":"INCOMING_TEXT","messageId":"0123456789abcdef","from":"VU2ABC","to":"ALL","text":"Test message"}
{"v":1,"type":"LOCAL_STATUS","callsign":"VU2ABC","firmwareVersion":"0.1.0","bleState":"CONNECTED","radioState":"RX_IDLE","batteryMv":3900,"uptimeSeconds":120,"lastRxAgoSeconds":42}
{"v":1,"type":"PEER_STATUS","requestId":"0011223344556677","from":"VU2XYZ","callsign":"VU2XYZ","batteryMv":3850,"uptimeSeconds":300,"firmwareVersion":"0.1.0","radioState":"RX_IDLE"}
{"v":1,"type":"ERROR","code":"QUEUE_FULL","message":"Outgoing queue full"}
```

### 3.3 `MESSAGE_STATE` values

`QUEUED`, `TRANSMITTING`, `RF_RECEIVED`, `AWAITING_PHONE`, `DELIVERED`, `FAILED`, `SENT` — exactly as defined in
`RADIO_PROTOCOL.md` §6.1. Android maps them to UI labels: Queued, Transmitting, Radio received, Waiting for receiving
phone, Delivered, Failed, Sent.

The node emits, for an outgoing text: `QUEUED` → `TRANSMITTING` → (per retry) `TRANSMITTING` →
`RF_RECEIVED` → `AWAITING_PHONE` → `DELIVERED` (or `FAILED` with a `detail` from
`RADIO_PROTOCOL.md` §6.1, e.g. `NO_RADIO_ACK` after 3 attempts).
A text to `ALL` goes `QUEUED` → `TRANSMITTING` → `SENT` (or `FAILED`). `SENT` only means that it was transmitted.
For an outgoing `REQUEST_PEER_STATUS` the node only reports the result: `PEER_STATUS`, or `MESSAGE_STATE` `FAILED`
with the request ID as `messageId`.

### 3.4 `STATUS` READ and `INFO` READ payloads (unfragmented, ≤ 512 bytes)

`STATUS` READ returns exactly one `LOCAL_STATUS` envelope (same fields as §3.2) as raw UTF-8 JSON.

`INFO` READ returns:

```json
{"v":1,"type":"INFO","callsign":"VU2ABC","ssid":0,"firmwareVersion":"0.1.0","bleName":"TWR-1A2B","protocolVersion":1}
```

### 3.5 Node settings (firmware 0.2.0 and later)

`GET_CONFIG` is answered with `CONFIG`:

```json
{"v":1,"type":"CONFIG","callsign":"VU2ABC","ssid":0,"freqHz":144900000,"lowPower":true,"txEnable":false,"drive":12,"volume":4,"source":"APP","txBlocked":"transmit switch is off"}
```

`source`: `APP` (saved from the app), `BUILD` (`private_config.h`), `NONE` (placeholders). `txBlocked` is missing if the
node may transmit. `SET_CONFIG` has the same fields without `source` and `txBlocked`; all are required.

The BLE link has no pairing, so `SET_CONFIG` alone changes nothing. The node shows the proposal on its display and saves it
only if somebody presses its PTT or BOOT button within 60 s. Then it restarts. Progress comes as
`{"v":1,"type":"CONFIG_RESULT","result":"…","detail":"…"}`:

| `result` | Meaning |
| --- | --- |
| `PRESS_BUTTON` | Proposal is valid and on the display |
| `SAVED` | Stored, restart in 1 s |
| `TIMEOUT` | Button not pressed, nothing changed |
| `INVALID` | Rejected, `detail` says why. Same rules as for transmitting (`ARCHITECTURE.md`), plus `drive` 1–1000, `volume` 1–8 |
| `BUSY` | Another proposal is waiting for the button |
| `STORAGE_ERROR` | Could not be written |

## 4. Example fragmentation (default ATT MTU 23)

Envelope (37 bytes): `{"v":1,"type":"REQUEST_LOCAL_STATUS"}`

* `count = ceil(37 / 11) = 4`, `totalLength = 37`, `transferId = 0x0007`.
* Fragment 0 value (20 bytes): `54 57 01 00 07 00 04 00 25` + first 11 envelope bytes (`{"v":1,"typ`).
* Fragment 3 value: header with index `03` + last 4 envelope bytes (`US"}`).
* The envelope is reassembled only after fragment 3; a gap or timeout discards all four fragments.

## 5. Phone behaviour summary

| Event | Phone action |
| --- | --- |
| Scan | Filter by service UUID `7d2b0001-…` and/or name prefix `TWR-`; show name, MAC, RSSI. |
| Connect | `connectGatt`, discover services, enable `EVENT` (and optionally `STATUS`) notifications, `requestMtu(247)`. |
| `NODE_READY` | Update connected node info and header. |
| `INCOMING_TEXT` | Add a bubble (dedupe by `messageId`) to the chat "Everyone" if `to` is `ALL`, else to the chat with `from`; then send `PHONE_DELIVERY_RECEIPT` for it. |
| `MESSAGE_STATE` | Update matching outgoing bubble status; ignore unknown IDs (keep a placeholder only if the ID is ours). |
| `LOCAL_STATUS` / STATUS read | Update local node card. |
| `PEER_STATUS` | Update remote node card with receipt time; match `requestId` if a request is pending. |
| `ERROR` | Show a user-facing message (snackbar / inline error), never crash. |
| Disconnect | Mark connection lost, keep history, show disconnected state, disable Send, auto-reconnect on next scan/connect. |

Android requests `BLUETOOTH_SCAN` and `BLUETOOTH_CONNECT` on API 31+; on API 26–30 it requests `ACCESS_FINE_LOCATION`
for scanning and checks `BLUETOOTH`/`BLUETOOTH_ADMIN`. No other permissions are requested.
