// GATT server (docs/BLE_PROTOCOL.md section 1) on NimBLE-Arduino. Received
// envelopes and link events are posted to the router; only the router task sends.
#pragma once

#include <stddef.h>

namespace twrm {

bool bleInit();
const char* bleName();                    // advertised name, TWR-XXXX; empty before bleInit()
void bleSetInfo(const char* json);        // static INFO characteristic
bool bleStart();

bool bleSubscribed();
// Sends one envelope as fragmented notifications on EVENT.
bool bleSendEvent(const char* json, size_t len);

}  // namespace twrm
