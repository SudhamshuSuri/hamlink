// The radio task owns the half-duplex channel: it either feeds received audio
// through the demodulator or transmits exactly one queued job.
#pragma once

#include <stddef.h>
#include <stdint.h>

#include "../common/twr_config.h"

namespace twrm {

// `txAllowed` is the only way to enable PTT; see rfTxBlockReason().
bool radioTaskStart(const NodeConfig& cfg, bool txAllowed);

// Queues one AX.25 frame (including FCS). The result arrives as a TxDone event.
bool radioSendFrame(const uint8_t* frame, size_t len);

bool radioChannelBusy();   // squelch open or HDLC carrier present
bool radioTransmitting();
bool radioTxAllowed();

// ------------------------------------------------------------- diagnostics
struct AudioStats {
    float mean, rms;       // ADC counts; rms is AC only
    uint16_t min, max;
    float sampleRate;      // measured against esp_timer
    uint32_t overflows;
    uint32_t framesOk, framesBad;
};
AudioStats radioAudioStats();                        // last full second of reception
size_t radioCapture(uint16_t* out, size_t count);    // blocks, raw ADC samples
bool radioSendTone(uint16_t hz, uint16_t ms);        // bench deviation check; needs txAllowed
void radioSetDrive(uint16_t permille);
uint16_t radioDrive();
uint32_t radioFrequencyHz();
// Plays a frame on GPIO18 without PTT, samples the pin and decodes it again.
// Proves modulator, DMA timing, PDM output and demodulator; no RF involved.
// `trace` optionally records the pin duty per sample period (0..65535);
// `toneHz` plays a pure tone instead of a frame.
bool radioPinLoopback(char* report, size_t cap, uint16_t* trace = nullptr, size_t* traceLen = nullptr,
                      uint16_t toneHz = 0, uint16_t drive = 500);

}  // namespace twrm
