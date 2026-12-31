// CRC-16/X.25 (AX.25 FCS): poly 0x1021 reflected (0x8408), init 0xFFFF,
// refin/refout true, xorout 0xFFFF. Check value CRC("123456789") = 0x906E.
#pragma once

#include <stdint.h>
#include <stddef.h>

namespace twrm {

constexpr uint16_t CRC16_X25_INIT = 0xFFFF;
constexpr uint16_t CRC16_X25_POLY_REFLECTED = 0x8408;

// Updates the raw (non-final) CRC register with one byte.
inline uint16_t crc16X25Update(uint16_t crc, uint8_t byte) {
    crc ^= (uint16_t)byte;
    for (uint8_t i = 0; i < 8; i++) {
        if (crc & 1) {
            crc = (uint16_t)((crc >> 1) ^ CRC16_X25_POLY_REFLECTED);
        } else {
            crc >>= 1;
        }
    }
    return crc;
}

// Applies the final XOR to the running register.
inline uint16_t crc16X25Final(uint16_t crc) {
    return (uint16_t)(crc ^ 0xFFFF);
}

// One-shot CRC-16/X.25 over a buffer.
inline uint16_t crc16X25(const uint8_t* data, size_t len) {
    uint16_t crc = CRC16_X25_INIT;
    for (size_t i = 0; i < len; i++) {
        crc = crc16X25Update(crc, data[i]);
    }
    return crc16X25Final(crc);
}

}  // namespace twrm
