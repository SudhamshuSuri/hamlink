// Deterministic audio: DMA-paced ADC capture on GPIO1 (SA868 AF_OUT) and
// square wave output on GPIO18 (SA868 MIC_IN). Owned by the radio task.
#pragma once

#include <stddef.h>
#include <stdint.h>

namespace twrm {

bool audioInit();

bool audioRxStart();
void audioRxStop();
// Reads up to `max` raw 12-bit samples; returns 0 on timeout.
size_t audioRxRead(uint16_t* out, size_t max, uint32_t timeoutMs);
uint32_t audioRxOverflows();

// Transmit side. audioTxWrite blocks until the samples are queued in the DMA
// ring; AUDIO_TX_LATENCY_SAMPLES further samples push them out of the pin.
constexpr size_t AUDIO_TX_DMA_DESC = 4;
constexpr size_t AUDIO_TX_DMA_FRAMES = 160;
constexpr size_t AUDIO_TX_LATENCY_SAMPLES = AUDIO_TX_DMA_DESC * AUDIO_TX_DMA_FRAMES;  // 33 ms
bool audioTxStart();
bool audioTxWrite(const int16_t* samples, size_t count);
bool audioTxSilence(size_t samples);
void audioTxStop();

}  // namespace twrm
