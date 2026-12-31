// Bell 202 AFSK modulator and demodulator (1200 baud, mark 1200 Hz, space
// 2200 Hz, 19200 samples/s = 16 samples/symbol). Pure C++, host-testable.
// Algorithm reference: docs/RADIO_PROTOCOL.md section 3 and the tuned Python
// prototype recorded in docs/TEST_PLAN.md.
#pragma once

#include <stdint.h>
#include <stddef.h>

#include "twr_config.h"

namespace twrm {

// ---------------------------------------------------------------------------
// Modulator: phase-continuous FSK + NRZI, 16-bit PCM output.
// ---------------------------------------------------------------------------
class AfskModulator {
  public:
    static constexpr size_t SAMPLES_PER_SYMBOL = AFSK_SAMPLES_PER_SYMBOL;

    AfskModulator();

    // Resets phase (0), tone (mark) and amplitude (1/1000 of full scale).
    void reset(uint16_t amplitudePermille = DEFAULT_TX_AMP_PERMILLE);

    // NRZI-encodes one data bit (0 toggles mark/space, 1 keeps the tone) and
    // renders the 16 audio samples for that bit into `out`.
    void encodeSymbol(uint8_t dataBit, int16_t out[SAMPLES_PER_SYMBOL]);

    bool spaceTone() const { return space_; }

  private:
    static const int16_t SINE_LUT[256];
    uint32_t phase_ = 0;
    uint32_t phaseInc_ = AFSK_MARK_PHASE_INC;
    bool space_ = false;
    float amplitude_ = DEFAULT_TX_AMP_PERMILLE / 1000.0f;
};

// ---------------------------------------------------------------------------
// Demodulator: first difference (undoes the radio's de-emphasis) -> quadrature
// correlators for mark and space -> each tone
// judged against its own recent peak (radios pass the two tones at different
// levels) -> bit clock pulled gently towards the tone changes -> decision at mid
// symbol -> NRZI decode. Tuned on audio recorded from two T-TWR boards.
// ---------------------------------------------------------------------------
class AfskDemodulator {
  public:
    static constexpr size_t WINDOW = 20;  // samples, slightly longer than a symbol
    static constexpr float CLOCK_GAIN = 0.08f;    // share of the timing error corrected per tone change
    static constexpr float PEAK_DECAY = 0.9995f;  // per sample, about 100 ms

    AfskDemodulator();
    void reset();

    // Processes one audio sample (arbitrary scale and DC offset).
    // Returns true when a decoded NRZI bit has been produced in `bitOut`.
    bool processSample(float x, uint8_t& bitOut);

  private:
    float refI_[2][WINDOW];  // [0] = mark, [1] = space
    float refQ_[2][WINDOW];
    float buf_[WINDOW];
    size_t pos_ = 0;
    float last_ = 0.0f;  // previous input sample
    float peak_[2];
    float prev_ = 0.0f;   // last detector output, > 0 = mark
    float phase_ = 0.0f;  // samples since the symbol edge, half a symbol either way
    bool prevMark_ = true;
};

}  // namespace twrm
