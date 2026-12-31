# Known limitations

**Not proven yet**
- Two boards exchange messages side by side at low power (`TEST_PLAN.md` 2.12). Range and deviation have not been measured.
- High power was unreliable with the boards close together, and disturbed USB and probably Bluetooth nearby.
- 145.550 MHz did not work between the two test boards, 144.800 MHz did. The reason is not known.
- Interoperability with other AX.25 equipment over the air is untested.
- Two real phones have not yet exchanged messages with the current firmware.

**By design**
- Everything is in RAM. A reboot of a node loses queued messages; closing the app loses the chat history.
- If a node and the app on its phone both restart and the sender repeats a message, it can appear twice.
- A node without a phone stores 8 messages addressed to it and then stops acknowledging new ones.
- A message to everyone is sent once. Nobody confirms or repeats it, so a station can miss it without anyone noticing.
- A node without a phone keeps the newest 16 messages to everyone and drops older ones.
- Every board needs its own callsign or SSID. A board that hears its own address shows `CALLSIGN IN USE!`.
- The app learns about stations only from their messages; there is no list of who is in range.
- 96 bytes per message, one message at a time on air. A typical message takes about 1.3 s plus the ACK.
- "Radio received" means the other node has the message. Only "Delivered" means the phone showed it.
- Anyone on the frequency can read the messages, and the callsign in a frame is not proof of who sent it.
- BLE has no pairing. Any phone in range can connect to a free node, read its settings and transmit under its callsign:
  switch nodes off when nobody supervises them. Changing settings needs a button press on the board.
- The channel-busy check uses packet signals and the squelch of the radio. It was not tested with voice. Listen before sending.
- A 16-bit checksum protects each frame; a corrupted frame passing it is unlikely but not impossible.

**Hardware**
- Transmission needs a battery of at least 3.4 V; USB power alone is refused.
- The battery percentage is not shown because the gauge is not calibrated. The voltage is.
- The speaker is muted.
