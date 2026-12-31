// TWM1 application frame codec (docs/RADIO_PROTOCOL.md section 5). Pure C++.
#pragma once

#include <stdint.h>
#include <stddef.h>

#include "twr_config.h"

namespace twrm {

struct Twm1Frame {
    Twm1Type type = Twm1Type::TextMessage;
    uint64_t id = 0;
    uint8_t len = 0;
    uint8_t payload[TWM1_MAX_PAYLOAD] = {0};
};

enum class Twm1Result : uint8_t {
    Ok = 0,
    BadMagic,
    BadVersion,
    BadLength,
    BadId,
    UnknownType,
    BadPayload,
};

const char* twm1ResultName(Twm1Result r);

// Serialises a frame. Returns the byte count or 0 if the frame is invalid or
// does not fit.
size_t twm1Encode(const Twm1Frame& f, uint8_t* out, size_t cap);

// Parses and fully validates a frame (including type-specific payload rules).
// `out.id` is also filled in for UnknownType and BadPayload.
Twm1Result twm1Decode(const uint8_t* data, size_t len, Twm1Frame& out);

// Node status carried by STATUS_RESPONSE (section 5.2) and shown locally.
struct StatusInfo {
    char callsign[MAX_CALLSIGN_WITH_SSID + 1] = {0};
    uint16_t batteryMv = 0;  // 0 = no battery measurement
    bool hasBatteryPct = false;
    uint8_t batteryPct = 0;
    uint32_t uptimeSeconds = 0;
    char firmwareVersion[MAX_FIRMWARE_VERSION + 1] = {0};
    RadioState radioState = RadioState::Boot;
};

// TLV list; returns the payload length or 0 on error.
size_t statusEncode(const StatusInfo& s, uint8_t* out, size_t cap);
bool statusDecode(const uint8_t* data, size_t len, StatusInfo& out);

}  // namespace twrm
