// SA868 configuration (UART AT commands) and PTT. The UART never carries
// application data.
#pragma once

#include <stdint.h>

#include "../common/twr_config.h"

namespace twrm {

// Powers up and configures the module. With an incomplete configuration the
// module keeps the library's stored receive frequency and is only opened up for
// receive diagnostics. Returns false if the module does not accept a command.
bool sa868Init(const NodeConfig& cfg, bool vhf);

// PTT. Keying arms a hardware timer that releases PTT after MAX_KEYED_MS even
// if the calling task hangs.
constexpr uint32_t MAX_KEYED_MS = 4000;
void sa868Key();
void sa868Unkey();

// Bench commands (loop task only).
bool sa868SetVolume(uint8_t volume);
bool sa868SetSquelch(uint8_t level);
bool sa868SetFilter(bool emphasis, bool highPass, bool lowPass);
int sa868Rssi();  // raw AT+RSSI? value, 0 = no answer
bool sa868SquelchPinActive();

}  // namespace twrm
