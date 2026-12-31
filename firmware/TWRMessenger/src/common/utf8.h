// UTF-8 and text validation helpers shared by TWM1 and BLE JSON validation.
#pragma once

#include <stdint.h>
#include <stddef.h>

namespace twrm {

// Strict UTF-8 validation: rejects overlong encodings, UTF-16 surrogates,
// code points above U+10FFFF, truncated sequences and stray continuation bytes.
bool isValidUtf8(const uint8_t* data, size_t len);

// Text message rule (RADIO_PROTOCOL.md 5.1 / BLE_PROTOCOL.md 3):
// 1..maxLen bytes, valid UTF-8, no NUL, no C0 control characters except
// '\n' (0x0A) and '\t' (0x09).
bool isValidMessageText(const uint8_t* data, size_t len, size_t maxLen);

// Formats "CALL" or "CALL-SSID" (SSID suffix only when ssid != 0).
// Returns the number of characters written (excluding NUL), or 0 if the
// output buffer is too small. Always NUL-terminates when capacity > 0.
size_t formatCallsign(char* out, size_t cap, const char* callsign, uint8_t ssid);

// Case-insensitive comparison of callsigns without SSID ("vu2abc" == "VU2ABC").
bool callsignEquals(const char* a, const char* b);

// Characters allowed in an AX.25 callsign field: A-Z and 0-9.
bool isCallsignChar(char c);

}  // namespace twrm
