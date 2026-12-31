#include "settings.h"

#include <Arduino.h>
#include <LilyGo_TWR.h>
#include <Preferences.h>

#include "../ble/ble_protocol.h"
#include "../common/config_check.h"
#include "../common/log.h"
#include "../messaging/message_router.h"
#include "../radio/radio_task.h"
#include "board_config.h"

namespace twrm {

static constexpr char NVS_NAMESPACE[] = "twrm";
static constexpr char NVS_KEY[] = "config";
static constexpr uint32_t APPROVAL_TIMEOUT_MS = 60000;
static constexpr uint32_t BUTTON_HOLD_MS = 60;
static constexpr uint32_t RESTART_DELAY_MS = 1000;  // lets the phone receive SAVED
static constexpr uint8_t BUTTONS[] = {BUTTON_PTT_PIN, BUTTON_DOWN_PIN};  // side PTT button, BOOT button

static const char* s_source = "NONE";
static portMUX_TYPE s_lock = portMUX_INITIALIZER_UNLOCKED;
static NodeConfig s_pending;
static bool s_isPending = false;
static uint32_t s_pendingSince = 0;
static uint32_t s_restartAt = 0;  // loop task only, 0 = no restart planned

// The stored form is a SET_CONFIG envelope, so it goes through the same parser
// and checks as a command from the phone.
static bool readSaved(NodeConfig& out) {
    Preferences prefs;
    if (!prefs.begin(NVS_NAMESPACE, true)) return false;  // nothing saved yet
    char json[BLE_MAX_ENVELOPE_BYTES + 1];
    const size_t n = prefs.isKey(NVS_KEY) ? prefs.getBytes(NVS_KEY, json, sizeof(json)) : 0;
    prefs.end();
    if (n == 0) return false;
    PhoneCommand c;
    if (parsePhoneCommand((const uint8_t*)json, n, c) != CommandResult::Ok || c.type != CommandType::SetConfig ||
        settingsProblem(c.config) != nullptr) {
        logLine("CONFIG: saved settings are invalid and ignored");
        return false;
    }
    out = c.config;
    if (out.txAmpPermille == OLD_DEFAULT_TX_AMP_PERMILLE) {
        logLine("CONFIG: transmit audio level raised from the old default %u to %u",
                (unsigned)OLD_DEFAULT_TX_AMP_PERMILLE, (unsigned)DEFAULT_TX_AMP_PERMILLE);
        out.txAmpPermille = DEFAULT_TX_AMP_PERMILLE;
    }
    return true;
}

static bool writeSaved(const NodeConfig& cfg) {
    char json[BLE_MAX_ENVELOPE_BYTES + 1];
    const size_t n = buildConfig(json, sizeof(json), "SET_CONFIG", cfg, nullptr, nullptr);
    Preferences prefs;
    if (n == 0 || !prefs.begin(NVS_NAMESPACE, false)) return false;
    const bool ok = prefs.putBytes(NVS_KEY, json, n) == n;
    prefs.end();
    return ok;
}

NodeConfig settingsLoad() {
    for (uint8_t pin : BUTTONS) pinMode(pin, INPUT_PULLUP);
    NodeConfig cfg;
    if (readSaved(cfg)) {
        s_source = "APP";
        return cfg;
    }
    cfg = loadNodeConfig();
    s_source = cfg.complete ? "BUILD" : "NONE";
    return cfg;
}

const char* settingsSource() { return s_source; }

bool settingsPropose(const NodeConfig& cfg) {
    portENTER_CRITICAL(&s_lock);
    const bool accepted = !s_isPending;
    if (accepted) {
        s_pending = cfg;
        s_pendingSince = millis();
        s_isPending = true;
    }
    portEXIT_CRITICAL(&s_lock);
    return accepted;
}

bool settingsPending(NodeConfig& out) {
    portENTER_CRITICAL(&s_lock);
    const bool pending = s_isPending;
    if (pending) out = s_pending;
    portEXIT_CRITICAL(&s_lock);
    return pending;
}

static void clearPending() {
    portENTER_CRITICAL(&s_lock);
    s_isPending = false;
    portEXIT_CRITICAL(&s_lock);
}

// A press counts only if the button was seen released after the proposal was
// shown, so a stuck or miswired button never approves anything.
static bool approved(bool pending, uint32_t now) {
    static bool released[sizeof(BUTTONS)] = {};
    static uint32_t pressedAt[sizeof(BUTTONS)] = {};
    for (size_t i = 0; i < sizeof(BUTTONS); i++) {
        if (!pending || digitalRead(BUTTONS[i]) == HIGH) {
            released[i] = pending;
            pressedAt[i] = now;
        } else if (released[i] && now - pressedAt[i] >= BUTTON_HOLD_MS) {
            released[i] = false;
            return true;
        }
    }
    return false;
}

void settingsTick() {
    const uint32_t now = millis();
    if (s_restartAt != 0) {
        // Never restart with the transmitter keyed.
        if ((int32_t)(now - s_restartAt) >= 0 && !radioTransmitting()) ESP.restart();
        return;
    }
    NodeConfig cfg;
    const bool pending = settingsPending(cfg);
    if (approved(pending, now)) {
        const bool ok = writeSaved(cfg);
        routerPostConfigResult(ok ? "SAVED" : "STORAGE_ERROR");
        if (ok) s_restartAt = (now + RESTART_DELAY_MS) | 1u;
        else clearPending();
    } else if (pending && now - s_pendingSince >= APPROVAL_TIMEOUT_MS) {
        clearPending();
        routerPostConfigResult("TIMEOUT");
    }
}

bool settingsForget() {
    Preferences prefs;
    if (!prefs.begin(NVS_NAMESPACE, false)) return false;
    const bool ok = prefs.isKey(NVS_KEY) && prefs.remove(NVS_KEY);
    prefs.end();
    if (ok) s_restartAt = (millis() + RESTART_DELAY_MS) | 1u;
    return ok;
}

}  // namespace twrm
