// AX.25 UI frame codec (no digipeaters).
// See docs/RADIO_PROTOCOL.md section 2.
#pragma once

#include <stdint.h>
#include <stddef.h>

#include "twr_config.h"

namespace twrm {

struct Ax25Address {
    char call[7] = {0};  // 1..6 uppercase alphanumeric characters, NUL-terminated
    uint8_t ssid = 0;    // 0..15
};

struct Ax25FrameInfo {
    Ax25Address source;
    bool broadcast = false;  // addressed to everybody instead of to this station
    uint8_t info[AX25_MAX_INFO] = {0};
    size_t infoLen = 0;
};

enum class Ax25DecodeResult : uint8_t {
    Ok = 0,
    TooShort,
    TooLong,
    BadFcs,
    BadFormat,      // bad extension bits / reserved bits / control / PID
    NotForMe,       // addressed to another station
    OwnAddress,     // another station transmits with our callsign and SSID
};

// Parses and validates a callsign (1..6 alphanumeric characters, uppercased)
// and SSID (0..15). `text` may be NUL-terminated or exactly `textLen` long.
bool ax25ParseAddress(const char* text, size_t textLen, uint8_t ssid, Ax25Address& out);

// Destination of messages to everybody: QST is the customary amateur radio
// address for "all stations". It can never be a station's own callsign.
Ax25Address ax25Broadcast();
bool ax25IsBroadcast(const Ax25Address& a);

// True for something that can be a station: 3..6 characters with at least one
// letter and one digit. Rejects placeholders such as "NOCALL".
bool isStationCallsign(const char* call);

// "VU2ABC" or "VU2ABC-7", as shown to the user.
bool ax25ParseStation(const char* text, size_t len, Ax25Address& out);

// Encodes a full UI command frame including the 2-byte FCS (low byte first).
// dest C-bit = 1, source C-bit = 0, control = 0x03, PID = 0xF0.
// Returns total frame length (16 + infoLen + 2), or 0 on error/capacity shortfall.
size_t ax25EncodeUi(const Ax25Address& dest, const Ax25Address& src,
                    const uint8_t* info, size_t infoLen, uint8_t* out, size_t outCap);

// Validates an incoming frame: length 18..128, FCS, address extension/C bits,
// UI control, PID 0xF0, destination == local station or everybody. On success
// the source address and the information field are copied into `out`.
Ax25DecodeResult ax25DecodeUi(const uint8_t* frame, size_t len,
                              const Ax25Address& local, Ax25FrameInfo& out);

const char* ax25DecodeResultName(Ax25DecodeResult r);

// Compares two addresses (callsign case-insensitive + SSID).
bool ax25AddressEquals(const Ax25Address& a, const Ax25Address& b);

}  // namespace twrm
