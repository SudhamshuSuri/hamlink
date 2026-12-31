// Router task: the only place that touches the DeliveryManager and sends BLE
// events. Everything else posts into its bounded queue.
#pragma once

#include <stddef.h>
#include <stdint.h>

#include "../common/twr_config.h"

namespace twrm {

// `txBlocked` is nullptr if transmission is allowed, else the reason (a literal).
bool routerStart(const NodeConfig& cfg, bool radioOk, const char* txBlocked);

// From the BLE host task.
void routerPostEnvelope(const uint8_t* json, size_t len);
void routerPostFragmentError();
void routerPostSubscribed();

// From the radio task. Returns true if the FCS is valid.
bool routerPostRadioFrame(const uint8_t* frame, size_t len);
void routerPostTxDone(bool ok);

// From the loop task: outcome of a settings change (a CONFIG_RESULT literal).
void routerPostConfigResult(const char* result);

// From the serial console: queues a text to everybody, exactly like a phone would.
void routerPostTestMessage(const char* text);

}  // namespace twrm
