# HamLink setup guide

For licensed ham radio operators. You don't need to build anything: install one file on the phone, one on the board, and
enter your callsign. Do this for **each phone and board pair**. You need two pairs to exchange messages.

> [!WARNING]
> **Connect the antenna before you power the board.** Transmitting without one can damage the radio.
> The board transmits only after you have set your callsign and frequency and allowed transmission.

## What you need

- A LILYGO **T-TWR Rev2.1, VHF version**, with a VHF antenna and a charged battery (3.7 V or more).
  USB power alone is not enough to transmit
- A phone with Android 8 or newer and Bluetooth
- A computer with Chrome or Edge and a USB data cable, for installing the firmware
- A licence that covers digital messages on your chosen 2 m frequency, for the operator at each end

From the [releases page](https://github.com/SudhamshuSuri/hamlink/releases), download the newest:

| File | For |
| --- | --- |
| `hamlink-app-….apk` | The phone |
| `hamlink-firmware-…-full.bin` | A board that gets HamLink for the first time |
| `hamlink-firmware-…-update.bin` | A board that already runs HamLink. Keeps its settings |

## Step 1: Install the firmware on the board

This replaces whatever is on the board now. If you may want that back, save it first:
[how to back up](BUILD_AND_FLASH.md#backing-up-and-restoring-the-original-firmware).

1. Connect the antenna and the battery, then connect the board to the computer by USB.
2. Open <https://espressif.github.io/esptool-js/> in Chrome or Edge.
3. Under **Program**, click **Connect** and choose the board's USB port.
   No port in the list? Hold **BOOT**, tap **RESET**, release **BOOT**, and try again.
4. Set the **Flash Address** and choose the file:

   | File | Flash address |
   | --- | --- |
   | `…-full.bin` | `0x0` |
   | `…-update.bin` | `0x10000` |

   Don't mix these up: the board won't start with a file at the wrong address. If that happens, install the full file at
   `0x0`.
5. Click **Program** and wait until it has finished. Then press **RESET** on the board.

The display now shows `TWR MESSENGER`, a name such as `TWR-1A2B`, and `TX OFF`. Note the name: that is your board.

<details>
<summary>With the command line instead</summary>

```bash
pip install esptool
# Replace the port: /dev/ttyACM0 on Linux, COM3 or similar on Windows, /dev/cu.usbmodem… on a Mac
esptool --chip esp32s3 --port /dev/ttyACM0 write-flash 0x0 hamlink-firmware-VERSION-full.bin
```

</details>

## Step 2: Install the app on the phone

1. Copy the APK to the phone, or download it there, and tap it.
2. Android asks whether to allow installing from this source. Allow it for the app you opened the file with.
3. Open the app. It is called **TWR Messenger**.
4. Allow the permission it asks for: **Nearby devices** on Android 12 and newer, **Location** on older versions, where
   Android needs it to scan for Bluetooth devices.

## Step 3: Connect the phone to the board

1. Open the **Devices** tab and tap **Scan for T-TWR nodes**.
2. Tap the name shown on your board's display. The display changes to `BLE: CONNECTED`.

Don't pair the board in Android's Bluetooth settings. The app connects by itself.

## Step 4: Enter your station settings

Open the **Settings** tab:

| Setting | What to enter |
| --- | --- |
| **Your callsign** | Your own, 3 to 6 letters and digits |
| **SSID** | `0`. If you run several boards with one callsign, give each a different number |
| **Frequency in MHz** | One your licence and band plan allow for this, from 144 to 146 MHz in 12.5 kHz steps. **The same on every board** |
| **Audio level**, **RX volume** | Leave as they are |
| **Low power** | Leave on, at least for the first tests |
| **Allow transmission** | Switch on once the antenna is connected |

1. Tap **Save to T-TWR**.
2. The board shows `SAVE THIS SETUP?`. Check the values on its display.
3. Press the **PTT** button on the board within 60 seconds. The board saves and restarts, and the app reconnects.

The `TX OFF` on the display is now gone. The settings stay saved when you switch the board off.

**About the frequency:** we tested at 144.800 MHz. In many countries that is the APRS channel, so check your band plan
and use another one if needed. At 145.550 MHz our two test boards could not hear each other, and we don't know why. If
nothing arrives, trying another frequency is worthwhile. Keep out of 145.8–146 MHz, the satellite segment.

## Step 5: Send your first message

Set up the second phone and board the same way with a **different callsign or SSID**. Place the boards a few metres apart
for the first test, and listen on the frequency before you send.

1. On phone A, open **Chat**, choose **Everyone** and send a short text. It shows *Sent*, and it appears on phone B.
2. On phone B, tap the callsign above that message and reply. When the reply has reached phone A, phone B shows
   *Delivered*.

What the states of a direct message mean:

| State | Meaning |
| --- | --- |
| Queued | Waiting for the board or a free channel |
| Transmitting | On air now |
| Radio received | The other **board** has it |
| Waiting for receiving phone | The other board has no phone connected yet |
| Delivered | The other **phone** has it |
| Failed | No answer after three attempts |

Messages to Everyone end at *Sent*. Nobody confirms them, so now and then one is missed.

To see another station's battery voltage and firmware version, open **Info**, enter its callsign and tap
**Ask for its status**.

## If something doesn't work

| Problem | Try this |
| --- | --- |
| The board is not in the list | Check that it is on, Bluetooth is on, and the permission is granted. A board that is connected to another phone does not appear |
| The display shows `TX OFF` | Repeat step 4: callsign, frequency and **Allow transmission** are all needed |
| "Not saved: the button on the T-TWR was not pressed" | Save again and press PTT within 60 seconds |
| `RF_TX_ERROR` | Usually the battery: it must be connected and above 3.4 V. Charge it |
| `RF_TX_DISABLED` | Transmission is not allowed in the settings |
| Direct messages fail | Compare the frequency on both boards, check the callsign and SSID, charge both batteries, and move the boards a few metres apart |
| `CALLSIGN IN USE!` | Two boards have the same callsign and SSID. Change one |
| Bluetooth or USB drops out while sending | Use low power, and move the board away from the phone or computer |

## Good to know

- **Not private.** Messages are plain text, and anyone on the frequency can read them. Encryption is not offered.
- **Anyone near a free board can connect to it** and send under your callsign, because it has no Bluetooth pairing.
  Switch the board off when you're not using it.
- **History is not saved.** Closing the app clears the chat.
- **Up to 96 bytes per message:** about 96 English characters, fewer in other scripts or with emoji.
- This is a prototype. Range has not been measured, and high power was unreliable with the boards close together. See
  [known limitations](KNOWN_LIMITATIONS.md).

When you're finished, switch **Allow transmission** off or switch the board off, and complete your station log.
