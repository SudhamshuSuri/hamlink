#include "twm1.h"

#include <string.h>

#include "utf8.h"

namespace twrm {

const char* twm1ResultName(Twm1Result r) {
    switch (r) {
        case Twm1Result::Ok: return "OK";
        case Twm1Result::BadMagic: return "BAD_MAGIC";
        case Twm1Result::BadVersion: return "BAD_VERSION";
        case Twm1Result::BadLength: return "BAD_LENGTH";
        case Twm1Result::BadId: return "BAD_ID";
        case Twm1Result::UnknownType: return "UNKNOWN_TYPE";
        case Twm1Result::BadPayload: return "BAD_PAYLOAD";
    }
    return "UNKNOWN";
}

static Twm1Result checkPayload(const Twm1Frame& f) {
    bool ok = false;
    switch (f.type) {
        case Twm1Type::TextMessage:
            ok = isValidMessageText(f.payload, f.len, MAX_TEXT_BYTES);
            break;
        case Twm1Type::RadioAck:
            ok = f.len == 1 && f.payload[0] == TWM1_ACK_ACCEPTED;
            break;
        case Twm1Type::PhoneDeliveryReceipt:
        case Twm1Type::StatusRequest:
            ok = f.len == 0;
            break;
        case Twm1Type::StatusResponse: {
            StatusInfo s;
            ok = statusDecode(f.payload, f.len, s);
            break;
        }
        case Twm1Type::ProtocolError:
            ok = f.len >= 1 && (size_t)(f.len - 1) <= MAX_DETAIL_BYTES &&
                 isValidUtf8(f.payload + 1, (size_t)(f.len - 1));
            break;
        default:
            return Twm1Result::UnknownType;
    }
    return ok ? Twm1Result::Ok : Twm1Result::BadPayload;
}

size_t twm1Encode(const Twm1Frame& f, uint8_t* out, size_t cap) {
    const size_t total = TWM1_HEADER_LEN + f.len;
    if (out == nullptr || f.len > TWM1_MAX_PAYLOAD || total > cap || f.id == 0) return 0;
    if (checkPayload(f) != Twm1Result::Ok) return 0;
    out[0] = 'T';
    out[1] = 'W';
    out[2] = PROTOCOL_VERSION;
    out[3] = (uint8_t)f.type;
    for (int i = 0; i < 8; i++) out[4 + i] = (uint8_t)(f.id >> (56 - 8 * i));
    out[12] = 0;
    out[13] = f.len;
    memcpy(out + TWM1_HEADER_LEN, f.payload, f.len);
    return total;
}

Twm1Result twm1Decode(const uint8_t* data, size_t len, Twm1Frame& out) {
    out = Twm1Frame();
    if (data == nullptr || len < TWM1_HEADER_LEN) return Twm1Result::BadLength;
    if (data[0] != 'T' || data[1] != 'W') return Twm1Result::BadMagic;
    if (data[2] != PROTOCOL_VERSION) return Twm1Result::BadVersion;
    const size_t n = ((size_t)data[12] << 8) | data[13];
    if (n > TWM1_MAX_PAYLOAD || TWM1_HEADER_LEN + n != len) return Twm1Result::BadLength;
    for (int i = 0; i < 8; i++) out.id = (out.id << 8) | data[4 + i];
    if (out.id == 0) return Twm1Result::BadId;
    out.type = (Twm1Type)data[3];
    out.len = (uint8_t)n;
    memcpy(out.payload, data + TWM1_HEADER_LEN, n);
    return checkPayload(out);
}

// ---------------------------------------------------------------------------
// STATUS_RESPONSE TLVs
// ---------------------------------------------------------------------------
namespace {

enum Tlv : uint8_t {
    // 1 was the node letter of the two-station version
    TLV_CALLSIGN = 2,
    TLV_BATTERY_MV = 3,
    TLV_BATTERY_PCT = 4,
    TLV_UPTIME_S = 5,
    TLV_FIRMWARE = 6,
    TLV_RADIO_STATE = 7,
};

struct Writer {
    uint8_t* out;
    size_t cap;
    size_t len = 0;
    bool ok = true;
    void put(uint8_t type, const void* value, size_t n) {
        if (!ok || n > 255 || len + 2 + n > cap) {
            ok = false;
            return;
        }
        out[len++] = type;
        out[len++] = (uint8_t)n;
        memcpy(out + len, value, n);
        len += n;
    }
};

bool copyString(const uint8_t* v, size_t n, char* dst, size_t maxLen) {
    if (n == 0 || n > maxLen || !isValidMessageText(v, n, maxLen)) return false;
    memcpy(dst, v, n);
    dst[n] = '\0';
    return true;
}

}  // namespace

size_t statusEncode(const StatusInfo& s, uint8_t* out, size_t cap) {
    if (out == nullptr) return 0;
    const size_t callLen = strnlen(s.callsign, sizeof(s.callsign));
    const size_t fwLen = strnlen(s.firmwareVersion, sizeof(s.firmwareVersion));
    if (callLen == 0 || callLen > MAX_CALLSIGN_WITH_SSID || fwLen == 0 || fwLen > MAX_FIRMWARE_VERSION) return 0;
    Writer w{out, cap < TWM1_MAX_PAYLOAD ? cap : TWM1_MAX_PAYLOAD};
    const uint8_t mv[2] = {(uint8_t)(s.batteryMv >> 8), (uint8_t)s.batteryMv};
    const uint8_t up[4] = {(uint8_t)(s.uptimeSeconds >> 24), (uint8_t)(s.uptimeSeconds >> 16),
                           (uint8_t)(s.uptimeSeconds >> 8), (uint8_t)s.uptimeSeconds};
    const uint8_t state = (uint8_t)s.radioState;
    w.put(TLV_CALLSIGN, s.callsign, callLen);
    w.put(TLV_BATTERY_MV, mv, 2);
    if (s.hasBatteryPct) w.put(TLV_BATTERY_PCT, &s.batteryPct, 1);
    w.put(TLV_UPTIME_S, up, 4);
    w.put(TLV_FIRMWARE, s.firmwareVersion, fwLen);
    w.put(TLV_RADIO_STATE, &state, 1);
    return w.ok ? w.len : 0;
}

bool statusDecode(const uint8_t* data, size_t len, StatusInfo& out) {
    if (data == nullptr) return false;
    out = StatusInfo();
    uint32_t seen = 0;
    size_t i = 0;
    while (i < len) {
        if (len - i < 2) return false;
        const uint8_t type = data[i];
        const size_t n = data[i + 1];
        const uint8_t* v = data + i + 2;
        if (n > len - i - 2) return false;
        i += 2 + n;
        if (type == 0 || type > TLV_RADIO_STATE) continue;  // unknown: ignored
        if (seen & (1u << type)) continue;                  // first occurrence wins
        seen |= 1u << type;
        switch (type) {
            case TLV_CALLSIGN:
                if (!copyString(v, n, out.callsign, MAX_CALLSIGN_WITH_SSID)) return false;
                break;
            case TLV_BATTERY_MV:
                if (n != 2) return false;
                out.batteryMv = (uint16_t)((v[0] << 8) | v[1]);
                break;
            case TLV_BATTERY_PCT:
                if (n != 1 || v[0] > 100) return false;
                out.hasBatteryPct = true;
                out.batteryPct = v[0];
                break;
            case TLV_UPTIME_S:
                if (n != 4) return false;
                out.uptimeSeconds =
                    ((uint32_t)v[0] << 24) | ((uint32_t)v[1] << 16) | ((uint32_t)v[2] << 8) | v[3];
                break;
            case TLV_FIRMWARE:
                if (!copyString(v, n, out.firmwareVersion, MAX_FIRMWARE_VERSION)) return false;
                break;
            case TLV_RADIO_STATE:
                if (n != 1 || v[0] > (uint8_t)RadioState::Error) return false;
                out.radioState = (RadioState)v[0];
                break;
        }
    }
    const uint32_t required = (1u << TLV_CALLSIGN) | (1u << TLV_BATTERY_MV) | (1u << TLV_UPTIME_S) |
                              (1u << TLV_FIRMWARE) | (1u << TLV_RADIO_STATE);
    return (seen & required) == required;
}

}  // namespace twrm
