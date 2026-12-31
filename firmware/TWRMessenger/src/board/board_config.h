// Board pins used directly by the firmware and the operator configuration.
// Pin numbers come from LilyGo_TWR_Library/src/utilities.h (Rev2.1).
#pragma once

#include "../common/twr_config.h"

namespace twrm {

// Settings compiled in from private_config.h (if present). Settings saved from
// the app replace them, see settings.h.
NodeConfig loadNodeConfig();

}  // namespace twrm
