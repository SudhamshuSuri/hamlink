#include "device_status.h"

#include <Arduino.h>
#include <atomic>
#include <esp_timer.h>

#include "../common/utf8.h"

namespace twrm {

static char s_callsign[MAX_CALLSIGN_WITH_SSID + 1];
static std::atomic<uint16_t> s_batteryMv{0};
static std::atomic<RadioState> s_radio{RadioState::Boot};
static std::atomic<bool> s_ble{false};
static std::atomic<uint32_t> s_lastRx{0};  // uptime seconds + 1, 0 = never
static std::atomic<const char*> s_last{"BOOT"};

static uint32_t uptime() { return (uint32_t)(esp_timer_get_time() / 1000000); }

void statusInit(const NodeConfig& cfg) {
    formatCallsign(s_callsign, sizeof(s_callsign), cfg.callsign, cfg.ssid);
}

void statusSetBattery(uint16_t mv) { s_batteryMv = mv; }
bool statusBatteryOkForTx() { return s_batteryMv >= MIN_TX_BATTERY_MV; }
void statusSetRadio(RadioState state) { s_radio = state; }
RadioState statusRadio() { return s_radio; }
void statusSetBle(bool connected) { s_ble = connected; }
bool statusBle() { return s_ble; }
void statusMarkRx() { s_lastRx = uptime() + 1; }
void statusSetLastEvent(const char* text) { s_last = text; }
const char* statusLastEvent() { return s_last; }
const char* statusCallsign() { return s_callsign; }

LocalStatus statusSnapshot() {
    LocalStatus s;
    strcpy(s.info.callsign, s_callsign);
    s.info.batteryMv = s_batteryMv;
    // No percentage: the PMU gauge is not calibrated for the user's cell.
    s.info.uptimeSeconds = uptime();
    strcpy(s.info.firmwareVersion, FIRMWARE_VERSION);
    s.info.radioState = s_radio;
    s.bleConnected = s_ble;
    const uint32_t last = s_lastRx;
    s.hasLastRx = last != 0;
    s.lastRxAgoSeconds = last != 0 ? s.info.uptimeSeconds + 1 - last : 0;
    return s;
}

}  // namespace twrm
