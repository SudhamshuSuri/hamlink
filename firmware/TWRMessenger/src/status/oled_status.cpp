#include "oled_status.h"

#include <LilyGo_TWR.h>
#include <U8g2lib.h>

#include "../ble/ble_service.h"
#include "../board/settings.h"
#include "../radio/radio_task.h"
#include "device_status.h"

namespace twrm {

static U8G2_SH1106_128X64_NONAME_F_HW_I2C s_oled(U8G2_R0, U8X8_PIN_NONE);
static bool s_ready = false;

bool oledInit(uint8_t address) {
    if (address != 0x3C && address != 0x3D) return false;
    s_oled.setI2CAddress(address << 1);
    s_oled.setBusClock(400000);
    s_ready = s_oled.begin();
    s_oled.setFont(u8g2_font_6x10_tf);
    return s_ready;
}

static void drawLines(const char (*line)[32]) {
    s_oled.clearBuffer();
    for (int i = 0; i < 6; i++) s_oled.drawStr(0, 9 + i * 10 + (i > 0 ? 2 : 0), line[i]);
    s_oled.drawHLine(0, 11, 128);
    s_oled.sendBuffer();
}

void oledUpdate() {
    if (!s_ready) return;
    const LocalStatus s = statusSnapshot();
    char line[6][32];
    NodeConfig p;
    if (settingsPending(p)) {
        // The person at the board must see what the button press will approve.
        snprintf(line[0], 32, "SAVE THIS SETUP?");
        snprintf(line[1], 32, "%s-%u", p.callsign, p.ssid);
        snprintf(line[2], 32, "AUDIO %u  VOL %u", p.txAmpPermille, p.radioVolume);
        snprintf(line[3], 32, "%lu.%04lu MHz %s", (unsigned long)(p.rfFreqHz / 1000000),
                 (unsigned long)(p.rfFreqHz % 1000000 / 100), p.rfLowPower ? "LOW" : "HIGH");
        snprintf(line[4], 32, "TRANSMIT: %s", p.rfTxEnable ? "ON" : "OFF");
        snprintf(line[5], 32, "YES: PRESS PTT");
        drawLines(line);
        return;
    }
    snprintf(line[0], 32, "TWR MESSENGER");
    // The BLE name tells several boards apart in the app's device list.
    snprintf(line[1], 32, "%s  %s", s.info.callsign, bleName());
    snprintf(line[2], 32, "BLE: %s", s.bleConnected ? "CONNECTED" : "ADVERTISING");
    snprintf(line[3], 32, "RADIO: %s", radioStateName(s.info.radioState));
    for (char* p = line[3]; *p; p++) if (*p == '_') *p = ' ';
    if (s.info.batteryMv != 0) {
        snprintf(line[4], 32, "BAT: %u.%02uV%s", s.info.batteryMv / 1000, s.info.batteryMv % 1000 / 10,
                 radioTxAllowed() ? "" : "  TX OFF");
    } else {
        snprintf(line[4], 32, "BAT: NONE%s", radioTxAllowed() ? "" : "  TX OFF");
    }
    snprintf(line[5], 32, "LAST: %s", statusLastEvent());
    drawLines(line);
}

void ledUpdate() {
    static uint32_t shown = 0xFFFFFFFF;
    uint32_t rgb;
    switch (statusRadio()) {
        case RadioState::Error: rgb = 0x140014; break;
        case RadioState::TxActive: rgb = 0x200000; break;
        case RadioState::RxFrame: rgb = 0x141000; break;
        default: rgb = statusBle() ? 0x000C00 : 0x00000C; break;
    }
    if (rgb == shown) return;
    shown = rgb;
    rgbLedWrite(PIXELS_PIN, (rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF);
}

}  // namespace twrm
