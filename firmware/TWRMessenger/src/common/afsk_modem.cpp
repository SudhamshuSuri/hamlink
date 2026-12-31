#include "afsk_modem.h"

#include <math.h>
#include <string.h>

namespace twrm {

// 32767 * sin(2*pi*i/256), i = 0..255.
const int16_t AfskModulator::SINE_LUT[256] = {
         0,    804,   1608,   2410,   3212,   4011,   4808,   5602,
      6393,   7179,   7962,   8739,   9512,  10278,  11039,  11793,
     12539,  13279,  14010,  14732,  15446,  16151,  16846,  17530,
     18204,  18868,  19519,  20159,  20787,  21403,  22005,  22594,
     23170,  23731,  24279,  24811,  25329,  25832,  26319,  26790,
     27245,  27683,  28105,  28510,  28898,  29268,  29621,  29956,
     30273,  30571,  30852,  31113,  31356,  31580,  31785,  31971,
     32137,  32285,  32412,  32521,  32609,  32678,  32728,  32757,
     32767,  32757,  32728,  32678,  32609,  32521,  32412,  32285,
     32137,  31971,  31785,  31580,  31356,  31113,  30852,  30571,
     30273,  29956,  29621,  29268,  28898,  28510,  28105,  27683,
     27245,  26790,  26319,  25832,  25329,  24811,  24279,  23731,
     23170,  22594,  22005,  21403,  20787,  20159,  19519,  18868,
     18204,  17530,  16846,  16151,  15446,  14732,  14010,  13279,
     12539,  11793,  11039,  10278,   9512,   8739,   7962,   7179,
      6393,   5602,   4808,   4011,   3212,   2410,   1608,    804,
         0,   -804,  -1608,  -2410,  -3212,  -4011,  -4808,  -5602,
     -6393,  -7179,  -7962,  -8739,  -9512, -10278, -11039, -11793,
    -12539, -13279, -14010, -14732, -15446, -16151, -16846, -17530,
    -18204, -18868, -19519, -20159, -20787, -21403, -22005, -22594,
    -23170, -23731, -24279, -24811, -25329, -25832, -26319, -26790,
    -27245, -27683, -28105, -28510, -28898, -29268, -29621, -29956,
    -30273, -30571, -30852, -31113, -31356, -31580, -31785, -31971,
    -32137, -32285, -32412, -32521, -32609, -32678, -32728, -32757,
    -32767, -32757, -32728, -32678, -32609, -32521, -32412, -32285,
    -32137, -31971, -31785, -31580, -31356, -31113, -30852, -30571,
    -30273, -29956, -29621, -29268, -28898, -28510, -28105, -27683,
    -27245, -26790, -26319, -25832, -25329, -24811, -24279, -23731,
    -23170, -22594, -22005, -21403, -20787, -20159, -19519, -18868,
    -18204, -17530, -16846, -16151, -15446, -14732, -14010, -13279,
    -12539, -11793, -11039, -10278,  -9512,  -8739,  -7962,  -7179,
     -6393,  -5602,  -4808,  -4011,  -3212,  -2410,  -1608,   -804,
};

AfskModulator::AfskModulator() {
    reset(DEFAULT_TX_AMP_PERMILLE);
}

void AfskModulator::reset(uint16_t amplitudePermille) {
    phase_ = 0;
    phaseInc_ = AFSK_MARK_PHASE_INC;  // transmitter starts on mark
    space_ = false;
    if (amplitudePermille > 1000) amplitudePermille = 1000;
    amplitude_ = (float)amplitudePermille / 1000.0f;
}

void AfskModulator::encodeSymbol(uint8_t dataBit, int16_t out[SAMPLES_PER_SYMBOL]) {
    if (dataBit == 0) {
        // NRZI: zero causes a tone transition.
        space_ = !space_;
        phaseInc_ = space_ ? AFSK_SPACE_PHASE_INC : AFSK_MARK_PHASE_INC;
    }
    for (size_t i = 0; i < SAMPLES_PER_SYMBOL; i++) {
        phase_ += phaseInc_;  // phase-continuous across tone switches
        float v = (float)SINE_LUT[phase_ >> 24] * amplitude_;
        out[i] = (int16_t)lrintf(v);
    }
}

// ---------------------------------------------------------------------------
// Demodulator
// ---------------------------------------------------------------------------
AfskDemodulator::AfskDemodulator() {
    const float hz[2] = {(float)AFSK_MARK_HZ, (float)AFSK_SPACE_HZ};
    for (int t = 0; t < 2; t++) {
        for (size_t k = 0; k < WINDOW; k++) {
            const float a = 6.28318530717958647692f * hz[t] * (float)k / (float)AUDIO_SAMPLE_RATE;
            refI_[t][k] = cosf(a);
            refQ_[t][k] = sinf(a);
        }
    }
    reset();
}

void AfskDemodulator::reset() {
    memset(buf_, 0, sizeof(buf_));
    pos_ = 0;
    peak_[0] = peak_[1] = 0.0f;
    last_ = 0.0f;
    prev_ = 0.0f;
    phase_ = 0.0f;
    prevMark_ = true;  // transmitter starts on mark
}

bool AfskDemodulator::processSample(float x, uint8_t& bitOut) {
    buf_[pos_] = x - last_;
    last_ = x;
    pos_ = (pos_ + 1) % WINDOW;
    float mean = 0.0f;
    for (float v : buf_) mean += v;
    mean /= (float)WINDOW;

    float level[2];
    for (int t = 0; t < 2; t++) {
        float i = 0.0f, q = 0.0f;
        for (size_t k = 0; k < WINDOW; k++) {
            const float v = buf_[(pos_ + k) % WINDOW] - mean;
            i += v * refI_[t][k];
            q += v * refQ_[t][k];
        }
        level[t] = sqrtf(i * i + q * q);
        peak_[t] *= PEAK_DECAY;
        if (level[t] > peak_[t]) peak_[t] = level[t];
    }
    // At half its peak a tone counts as undecided. The floor keeps an absent
    // tone from looking loud.
    const float floorLevel = 0.25f * fmaxf(peak_[0], peak_[1]) + 1e-6f;
    const float pm = fmaxf(peak_[0], floorLevel);
    const float ps = fmaxf(peak_[1], floorLevel);
    const float d = pm * (level[0] - 0.5f * pm) - ps * (level[1] - 0.5f * ps);

    constexpr float SYMBOL = (float)AFSK_SAMPLES_PER_SYMBOL;
    constexpr float HALF = 0.5f * SYMBOL;
    phase_ += 1.0f;
    if ((prev_ >= 0.0f) != (d >= 0.0f)) phase_ -= CLOCK_GAIN * (phase_ - d / (d - prev_));
    bool produced = false;
    if (phase_ >= HALF) {
        phase_ -= SYMBOL;
        const float late = phase_ + HALF;  // mid symbol falls between two samples
        const bool mark = d - late * (d - prev_) >= 0.0f;
        bitOut = mark == prevMark_ ? 1 : 0;
        prevMark_ = mark;
        produced = true;
    }
    prev_ = d;
    return produced;
}

}  // namespace twrm
