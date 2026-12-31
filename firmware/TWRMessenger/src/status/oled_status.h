#pragma once

#include <stdint.h>

namespace twrm {
// Loop task only (shared I2C bus).
bool oledInit(uint8_t i2cAddress);
void oledUpdate();
// WS2812: red = transmitting, yellow = receiving a frame, green = phone
// connected, blue = waiting for a phone, magenta = error.
void ledUpdate();
}  // namespace twrm
