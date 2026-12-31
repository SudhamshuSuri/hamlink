// Validation of the operator configuration. Pure C++, host-tested.
#pragma once

#include "twr_config.h"

namespace twrm {

// Returns nullptr if the configuration allows RF transmission, otherwise a
// short reason. Any non-null result keeps the transmitter disabled.
const char* rfTxBlockReason(const NodeConfig& c);

// Checks settings proposed by the phone. Returns nullptr if they may be stored.
// Independent of the transmit switch, which may be off.
constexpr uint16_t MAX_SETTINGS_TX_AMP_PERMILLE = 1000;
const char* settingsProblem(const NodeConfig& c);

}  // namespace twrm
