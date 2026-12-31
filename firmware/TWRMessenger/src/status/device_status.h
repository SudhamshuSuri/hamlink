// Shared, thread-safe view of the node state. Battery values are sampled by the
// loop task (I2C owner); everybody else reads the cached copy.
#pragma once

#include <stdint.h>

#include "../ble/ble_protocol.h"
#include "../common/twr_config.h"

namespace twrm {

// Below this the PMU may brown out when the SA868 draws its transmit current.
constexpr uint16_t MIN_TX_BATTERY_MV = 3400;

void statusInit(const NodeConfig& cfg);
void statusSetBattery(uint16_t millivolts);  // 0 = no battery detected
bool statusBatteryOkForTx();
void statusSetRadio(RadioState state);
RadioState statusRadio();
void statusSetBle(bool connected);
bool statusBle();
void statusMarkRx();                  // a valid frame for this station arrived
void statusSetLastEvent(const char* text);  // string literals only
const char* statusLastEvent();

const char* statusCallsign();         // CALL or CALL-SSID
LocalStatus statusSnapshot();

}  // namespace twrm
