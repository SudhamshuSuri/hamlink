#pragma once

#include <stdint.h>

namespace twrm {

// Must be the very first call in setup(): keeps the transmitter unkeyed while
// everything else is still starting.
void boardForcePttOff();

// PMU, I2C, UARTs and audio routing through the LILYGO library. Returns false
// if the PMU does not answer (then nothing else on the board can be trusted).
bool boardInit();

// VHF modules are identified by the OLED address (0x3C) on Rev2.1.
bool boardIsVhf();
uint8_t boardOledAddress();

// PMU access; call from the Arduino loop task only (shared I2C bus).
bool boardBatteryPresent();
uint16_t boardBatteryMv();
void boardTick();

}  // namespace twrm
