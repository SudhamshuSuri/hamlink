#include "ax25.h"

#include <string.h>

#include "crc16.h"
#include "utf8.h"

namespace twrm {

static char upperChar(char c) {
    if (c >= 'a' && c <= 'z') return (char)(c - 'a' + 'A');
    return c;
}

bool ax25ParseAddress(const char* text, size_t textLen, uint8_t ssid, Ax25Address& out) {
    if (text == nullptr) return false;
    if (textLen == 0 || textLen > 6 || ssid > 15) return false;
    for (size_t i = 0; i < textLen; i++) {
        if (!isCallsignChar(text[i])) return false;
    }
    out = Ax25Address();
    for (size_t i = 0; i < textLen; i++) {
        out.call[i] = upperChar(text[i]);
    }
    out.call[textLen] = '\0';
    out.ssid = ssid;
    return true;
}

Ax25Address ax25Broadcast() {
    Ax25Address a;
    memcpy(a.call, "QST", 4);
    return a;
}

bool ax25IsBroadcast(const Ax25Address& a) { return ax25AddressEquals(a, ax25Broadcast()); }

bool isStationCallsign(const char* call) {
    const size_t n = strnlen(call, 7);
    if (n < 3 || n > 6) return false;
    bool hasLetter = false, hasDigit = false;
    for (size_t i = 0; i < n; i++) {
        if (!isCallsignChar(call[i])) return false;
        if (call[i] >= '0' && call[i] <= '9') hasDigit = true;
        else hasLetter = true;
    }
    return hasLetter && hasDigit;
}

bool ax25ParseStation(const char* text, size_t len, Ax25Address& out) {
    if (text == nullptr) return false;
    size_t callLen = 0;
    while (callLen < len && text[callLen] != '-') callLen++;
    unsigned ssid = 0;
    if (callLen < len) {
        const size_t digits = len - callLen - 1;
        if (digits < 1 || digits > 2) return false;
        for (size_t i = callLen + 1; i < len; i++) {
            if (text[i] < '0' || text[i] > '9') return false;
            ssid = ssid * 10 + (unsigned)(text[i] - '0');
        }
    }
    return ssid <= 15 && ax25ParseAddress(text, callLen, (uint8_t)ssid, out) && isStationCallsign(out.call);
}

bool ax25AddressEquals(const Ax25Address& a, const Ax25Address& b) {
    return a.ssid == b.ssid && callsignEquals(a.call, b.call);
}

// Encodes one 7-byte address field.
static void encodeAddress(const Ax25Address& addr, bool last, bool cBit, uint8_t* out) {
    for (size_t i = 0; i < 6; i++) {
        char c = addr.call[i];
        if (c == '\0') c = ' ';
        if (c >= 'a' && c <= 'z') c = (char)(c - 'a' + 'A');
        out[i] = (uint8_t)((uint8_t)c << 1);
    }
    uint8_t ssidByte = (uint8_t)(0x60 | ((addr.ssid & 0x0F) << 1) | (last ? 0x01 : 0x00));
    if (cBit) ssidByte |= 0x80;
    out[6] = ssidByte;
}

size_t ax25EncodeUi(const Ax25Address& dest, const Ax25Address& src,
                    const uint8_t* info, size_t infoLen, uint8_t* out, size_t outCap) {
    if (out == nullptr || info == nullptr) return 0;
    if (infoLen > AX25_MAX_INFO) return 0;
    const size_t bodyLen = 14 + 2 + infoLen;       // addresses + control + PID + info
    const size_t total = bodyLen + 2;              // + FCS
    if (total < AX25_MIN_FRAME || total > AX25_MAX_FRAME || outCap < total) return 0;

    // Validate address strings: 1..6 chars, alphanumeric.
    for (size_t addrIdx = 0; addrIdx < 2; addrIdx++) {
        const Ax25Address& a = addrIdx == 0 ? dest : src;
        size_t n = strnlen(a.call, 6);
        if (n == 0 || a.ssid > 15) return 0;
        for (size_t i = 0; i < n; i++) {
            if (!isCallsignChar(a.call[i])) return 0;
        }
    }

    encodeAddress(dest, false, true, out);        // destination: C = 1, extension = 0
    encodeAddress(src, true, false, out + 7);     // source: C = 0, extension = 1
    out[14] = AX25_CONTROL_UI;
    out[15] = AX25_PID_NO_L3;
    memcpy(out + 16, info, infoLen);
    const uint16_t fcs = crc16X25(out, bodyLen);
    out[bodyLen] = (uint8_t)(fcs & 0xFF);
    out[bodyLen + 1] = (uint8_t)(fcs >> 8);
    return total;
}

static bool decodeAddress(const uint8_t* in, Ax25Address& out, bool expectLast, bool expectC) {
    uint8_t ssidByte = in[6];
    // SSID byte layout is C R R SSID3..0 E: bit 7 = C bit, bits 6..5 = reserved
    // (sent as 11). Stations may use the reserved bits locally, so they are not
    // checked; the extension bit must match the address position.
    if ((ssidByte & 0x01) != (expectLast ? 0x01 : 0x00)) return false;
    bool cBit = (ssidByte & 0x80) != 0;
    if (cBit != expectC) return false;
    uint8_t ssid = (uint8_t)((ssidByte >> 1) & 0x0F);

    char tmp[7];
    for (size_t i = 0; i < 6; i++) {
        if (in[i] & 0x01) return false;  // address characters are shifted left one bit
        tmp[i] = (char)(in[i] >> 1);
    }
    // Trim trailing spaces.
    int n = 6;
    while (n > 0 && tmp[n - 1] == ' ') n--;
    if (n == 0) return false;
    out = Ax25Address();
    for (int i = 0; i < n; i++) {
        if (!isCallsignChar(tmp[i])) return false;
        out.call[i] = upperChar(tmp[i]);
    }
    out.call[n] = '\0';
    out.ssid = ssid;
    return true;
}

Ax25DecodeResult ax25DecodeUi(const uint8_t* frame, size_t len,
                              const Ax25Address& local, Ax25FrameInfo& out) {
    if (frame == nullptr) return Ax25DecodeResult::TooShort;
    if (len < AX25_MIN_FRAME) return Ax25DecodeResult::TooShort;
    if (len > AX25_MAX_FRAME) return Ax25DecodeResult::TooLong;

    const uint16_t fcs = (uint16_t)(frame[len - 2] | ((uint16_t)frame[len - 1] << 8));
    if (crc16X25(frame, len - 2) != fcs) return Ax25DecodeResult::BadFcs;

    Ax25Address dest, src;
    if (!decodeAddress(frame, dest, false, true)) return Ax25DecodeResult::BadFormat;
    if (!decodeAddress(frame + 7, src, true, false)) return Ax25DecodeResult::BadFormat;
    if (frame[14] != AX25_CONTROL_UI || frame[15] != AX25_PID_NO_L3) {
        return Ax25DecodeResult::BadFormat;
    }
    if (ax25AddressEquals(src, local)) return Ax25DecodeResult::OwnAddress;
    out.broadcast = ax25IsBroadcast(dest);
    if (!out.broadcast && !ax25AddressEquals(dest, local)) return Ax25DecodeResult::NotForMe;
    out.source = src;

    const size_t infoLen = len - 18;  // addresses 14 + control/pid 2 + FCS 2
    if (infoLen > AX25_MAX_INFO) return Ax25DecodeResult::BadFormat;
    out.infoLen = infoLen;
    if (infoLen > 0) memcpy(out.info, frame + 16, infoLen);
    return Ax25DecodeResult::Ok;
}

const char* ax25DecodeResultName(Ax25DecodeResult r) {
    switch (r) {
        case Ax25DecodeResult::Ok: return "OK";
        case Ax25DecodeResult::TooShort: return "TOO_SHORT";
        case Ax25DecodeResult::TooLong: return "TOO_LONG";
        case Ax25DecodeResult::BadFcs: return "BAD_FCS";
        case Ax25DecodeResult::BadFormat: return "BAD_FORMAT";
        case Ax25DecodeResult::NotForMe: return "NOT_FOR_ME";
        case Ax25DecodeResult::OwnAddress: return "OWN_ADDRESS";
    }
    return "UNKNOWN";
}

}  // namespace twrm
