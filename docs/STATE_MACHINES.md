# State machines

Code: `delivery_manager.cpp`. Timing values: `RADIO_PROTOCOL.md` section 3.3.

## Outgoing text to everybody

`QUEUED` → `TRANSMITTING` → `SENT`, or `FAILED` if transmission is off or impossible. No ACK, no retry.

## Outgoing text to one station

```mermaid
stateDiagram-v2
    [*] --> QUEUED: SEND_TEXT
    [*] --> FAILED: RF TX disabled
    QUEUED --> TRANSMITTING: slot free, channel quiet
    TRANSMITTING --> TRANSMITTING: no ACK in 3 s, attempts left
    TRANSMITTING --> AWAITING_PHONE: RADIO_ACK (RF_RECEIVED is reported on the way)
    TRANSMITTING --> DELIVERED: receipt arrives although the ACK was lost
    TRANSMITTING --> FAILED: 3 attempts without ACK, TX error, peer rejected
    AWAITING_PHONE --> DELIVERED: PHONE_DELIVERY_RECEIPT
```

`AWAITING_PHONE` has no timeout. After 5 s the next message may start; a late receipt still gives `DELIVERED`.

## Incoming text

To everybody: keep (newest 16) until the phone confirms, never answer by radio. To this station:

| Situation | Reaction |
| --- | --- |
| New message, room in the queue (8) | Store, ACK after 150 ms, pass to the phone or keep until one connects |
| Queue full | No ACK, the sender retries and finally fails |
| Duplicate, phone has not confirmed | ACK again |
| Duplicate, phone has confirmed | ACK and receipt again |
| Phone sends `PHONE_DELIVERY_RECEIPT` | Remove from the queue, send the receipt by radio |

## Status request

Phone → `STATUS_REQUEST` (same ACK and retry rules) → peer sends ACK, then `STATUS_RESPONSE` → `PEER_STATUS` to the
phone. Failures are reported as `FAILED` with the request ID. If the ACK arrives but the response is lost, the
node gives up silently and the app shows its own timeout after 20 s.

## Radio task

```mermaid
stateDiagram-v2
    RX --> TX: job queued and transmit gate open
    TX --> RX: silence, PTT, lead 250 ms, frame, drain, tail 25 ms, PTT off, settle 60 ms
```

The router does not hand over a frame while the demodulator reports an HDLC carrier.

## BLE link (node)

Advertising → connected → subscribed → after 300 ms `NODE_READY`, `LOCAL_STATUS`, replay of pending messages.
Any disconnect clears a half-received command and restarts advertising. Queued messages are kept.
