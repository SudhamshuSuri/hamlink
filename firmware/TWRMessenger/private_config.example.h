// Optional: the same settings can be entered in the app (Settings tab), which is
// the easier way with more than one board. To compile them in, copy this file to
// private_config.h (git-ignored) and fill in every value.
//
// Every board flashed with this file starts with the same callsign and SSID, so
// give each further board its own in the app before it transmits.
//
// Without a complete and valid private_config.h the firmware still runs (BLE,
// display, receiver) but RF transmission stays disabled.
#pragma once

// Callsign of this station, 3..6 letters/digits, SSID 0..15. Every station must
// be operated under valid amateur authorisation. No two boards may share both.
// #define TWR_CALLSIGN "..."
// #define TWR_SSID 0

// Simplex frequency in Hz that YOUR licence permits for this emission. It must
// be a multiple of 12500 and inside 144-146 MHz. There is deliberately no default.
// #define TWR_RF_FREQ_HZ 0UL

// 1 = SA868 low power, 0 = high power.
// #define TWR_RF_LOW_POWER 1

// Set to 1 only with the antenna and a charged battery connected.
// #define TWR_RF_TX_ENABLE 0

// Optional bench tuning. Drive level in 1/1000 of full scale (default 740).
// Almost no effect since firmware 0.3.2, which sends a square wave.
// #define TWR_TX_AMP_PERMILLE 740
// SA868 receive volume 1..8 (default 4; 8 clips the ADC input).
// #define TWR_RADIO_VOLUME 4
