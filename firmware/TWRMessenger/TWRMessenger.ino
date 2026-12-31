// TWR Messenger node firmware for the LILYGO T-TWR Rev2.1 (VHF).
// Phone <-BLE-> this node <-AX.25 / Bell 202 over SA868 FM-> other nodes <-BLE-> phones.
// Every board runs the same firmware; callsign and frequency are settings.
// See docs/ARCHITECTURE.md. Build with scripts/build_firmware.sh.
#include "src/ble/ble_protocol.h"
#include "src/ble/ble_service.h"
#include "src/board/board_config.h"
#include "src/board/board_init.h"
#include "src/board/settings.h"
#include "src/common/config_check.h"
#include "src/common/log.h"
#include "src/diag/console.h"
#include "src/messaging/message_router.h"
#include "src/radio/radio_task.h"
#include "src/radio/sa868_driver.h"
#include "src/status/device_status.h"
#include "src/status/oled_status.h"

using namespace twrm;

static void sampleBattery() { statusSetBattery(boardBatteryPresent() ? boardBatteryMv() : 0); }

static void halt(const char* why) {
    statusSetRadio(RadioState::Error);
    statusSetLastEvent(why);
    for (;;) {
        logLine("FATAL: %s", why);
        oledUpdate();
        delay(2000);
    }
}

void setup() {
    boardForcePttOff();
    Serial.begin(115200);
    Serial.setTxTimeoutMs(5);

    const NodeConfig cfg = settingsLoad();
    statusInit(cfg);
    statusSetRadio(RadioState::BoardInit);
    if (!boardInit()) halt("PMU OFFLINE");
    sampleBattery();
    if (!oledInit(boardOledAddress())) logLine("BOARD: OLED not found");
    oledUpdate();

    statusSetRadio(RadioState::RadioInit);
    oledUpdate();
    const bool vhf = boardIsVhf();
    const bool radioOk = sa868Init(cfg, vhf);
    const char* blocked = rfTxBlockReason(cfg);
    if (blocked == nullptr && !vhf) blocked = "module is not VHF";
    if (blocked == nullptr && !radioOk) blocked = "SA868 not configured";
    if (!radioTaskStart(cfg, blocked == nullptr)) halt("AUDIO INIT");

    char json[BLE_MAX_ENVELOPE_BYTES + 1];
    if (!bleInit()) halt("BLE INIT");
    buildNodeReady(json, sizeof(json), "INFO", statusCallsign(), cfg.ssid, bleName());
    bleSetInfo(json);
    if (!routerStart(cfg, radioOk, blocked)) halt("ROUTER INIT");
    if (!bleStart()) halt("BLE ADVERTISE");
    statusSetLastEvent("READY");

    logLine("TWR Messenger %s %s, BLE name %s", FIRMWARE_VERSION, statusCallsign(), bleName());
    logLine("SA868 %s (%s), RF TX %s%s", radioOk ? "online" : "ERROR", vhf ? "VHF" : "UHF",
            blocked ? "DISABLED: " : "enabled", blocked ? blocked : "");
    logLine("Settings from: %s", settingsSource());
}

void loop() {
    static uint32_t batteryAt = 0, screenAt = 0;
    const uint32_t now = millis();
    boardTick();
    consolePoll();
    settingsTick();
    ledUpdate();
    if (now - batteryAt >= 5000) {
        batteryAt = now;
        sampleBattery();
    }
    if (now - screenAt >= 500) {
        screenAt = now;
        oledUpdate();
    }
    delay(10);
}
