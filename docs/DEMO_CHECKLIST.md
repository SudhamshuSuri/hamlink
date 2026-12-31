# Two-phone demo

Do this only after the boards have exchanged messages (`TEST_PLAN.md` 2.12 or 3.5 and 3.6).

## Before

- [ ] Licence conditions checked for frequency, power, emission; authorised operator at each end
- [ ] Antenna on both boards **before** power, batteries above 3.7 V
- [ ] Displays show two different callsigns (A and B below) and no `TX OFF`; both boards on the same frequency
- [ ] App installed on both phones, Bluetooth on, permissions granted
- [ ] Channel is free (listen first)

## Run

1. Phone A: scan, connect to the `TWR-XXXX` on the display of board A. Phone B: the same with board B. Both displays show `BLE: CONNECTED`.
2. Phone A writes to Everyone. Expect Queued → Transmitting → Sent on A, and the message under Everyone on B.
3. Phone B taps the callsign above that message and answers in the direct chat. Expect Queued → Transmitting → Radio received → Waiting for receiving
   phone → Delivered on B.
4. Phone A asks for the status of B's callsign (Info). Battery, uptime and firmware of B appear.
5. Disconnect phone B, send from A to B's callsign. A stays at "Waiting for receiving phone". Reconnect B: the message appears and A
   changes to Delivered.
6. Switch board B off, send from A to B's callsign. After three attempts A shows Failed.

## After

- [ ] Switch "Allow transmission" off in both apps, or switch both boards off
- [ ] Station log completed
