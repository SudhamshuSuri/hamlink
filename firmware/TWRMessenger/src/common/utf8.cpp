#include "utf8.h"

#include <stdio.h>
#include <string.h>

namespace twrm {

bool isValidUtf8(const uint8_t* data, size_t len) {
    size_t i = 0;
    while (i < len) {
        uint8_t c = data[i];
        if (c < 0x80) {
            i++;
            continue;
        }
        size_t need = 0;
        if (c >= 0xC2 && c <= 0xDF) {
            need = 1;
        } else if (c >= 0xE0 && c <= 0xEF) {
            need = 2;
        } else if (c >= 0xF0 && c <= 0xF4) {
            need = 3;
        } else {
            return false;  // continuation byte, overlong C0/C1 or > F4
        }
        if (i + need >= len) {
            return false;  // truncated sequence
        }
        // Validate continuation bytes, including the restricted second byte
        // ranges that exclude overlong forms, surrogates and > U+10FFFF.
        uint8_t b1 = data[i + 1];
        if (need == 1) {
            if ((b1 & 0xC0) != 0x80) return false;
        } else if (need == 2) {
            if (c == 0xE0) {
                if (b1 < 0xA0 || b1 > 0xBF) return false;
            } else if (c == 0xED) {
                if (b1 < 0x80 || b1 > 0x9F) return false;
            } else {
                if ((b1 & 0xC0) != 0x80) return false;
            }
            if ((data[i + 2] & 0xC0) != 0x80) return false;
        } else {
            if (c == 0xF0) {
                if (b1 < 0x90 || b1 > 0xBF) return false;
            } else if (c == 0xF4) {
                if (b1 < 0x80 || b1 > 0x8F) return false;
            } else {
                if ((b1 & 0xC0) != 0x80) return false;
            }
            if ((data[i + 2] & 0xC0) != 0x80) return false;
            if ((data[i + 3] & 0xC0) != 0x80) return false;
        }
        i += need + 1;
    }
    return true;
}

bool isValidMessageText(const uint8_t* data, size_t len, size_t maxLen) {
    if (data == nullptr || len == 0 || len > maxLen) return false;
    for (size_t i = 0; i < len; i++) {
        uint8_t c = data[i];
        if (c == 0x00) return false;
        if (c < 0x20 && c != 0x0A && c != 0x09) return false;
    }
    return isValidUtf8(data, len);
}

size_t formatCallsign(char* out, size_t cap, const char* callsign, uint8_t ssid) {
    if (out == nullptr || cap == 0) return 0;
    if (callsign == nullptr) {
        out[0] = '\0';
        return 0;
    }
    int n;
    if (ssid == 0) {
        n = snprintf(out, cap, "%s", callsign);
    } else {
        n = snprintf(out, cap, "%s-%u", callsign, (unsigned)ssid);
    }
    if (n < 0 || (size_t)n >= cap) {
        out[0] = '\0';
        return 0;
    }
    return (size_t)n;
}

static char upperAscii(char c) {
    if (c >= 'a' && c <= 'z') return (char)(c - 'a' + 'A');
    return c;
}

bool callsignEquals(const char* a, const char* b) {
    if (a == nullptr || b == nullptr) return false;
    while (*a && *b) {
        if (upperAscii(*a) != upperAscii(*b)) return false;
        a++;
        b++;
    }
    return *a == '\0' && *b == '\0';
}

bool isCallsignChar(char c) {
    return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
}

}  // namespace twrm
