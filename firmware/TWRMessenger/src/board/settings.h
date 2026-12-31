// Node settings that survive a restart. Changes proposed over BLE only take
// effect after somebody presses a button on the board, because the BLE link has
// no pairing.
#pragma once

#include "../common/twr_config.h"

namespace twrm {

// Saved settings if there are valid ones, else private_config.h. Call once in setup().
NodeConfig settingsLoad();
// "APP" (saved), "BUILD" (private_config.h) or "NONE".
const char* settingsSource();

// Router task. Returns false while another proposal waits for the button.
bool settingsPropose(const NodeConfig& cfg);

// Loop task.
bool settingsPending(NodeConfig& out);
void settingsTick();  // button, timeout, saving, restart
bool settingsForget();

}  // namespace twrm
