// AFSK modulator/demodulator over a simulated audio channel.
#include <math.h>
#include <random>
#include "check.h"
#include "../src/common/afsk_modem.h"
#include "../src/common/ax25.h"
#include "../src/common/hdlc.h"
using namespace twrm;

static std::vector<uint8_t> makeFrame(std::mt19937& rng, size_t infoLen) {
    Ax25Address a, b;
    ax25ParseAddress("VU2ABC", 6, 0, a);
    ax25ParseAddress("VU2XYZ", 6, 0, b);
    std::vector<uint8_t> info(infoLen);
    for (auto& x : info) x = (uint8_t)rng();
    std::vector<uint8_t> f(AX25_MAX_FRAME);
    f.resize(ax25EncodeUi(b, a, info.data(), infoLen, f.data(), f.size()));
    return f;
}

std::vector<float> modulate(const std::vector<uint8_t>& frame, uint16_t permille) {
    static hdlc::TxBitStream tx;
    AfskModulator mod;
    mod.reset(permille);
    CHECK(tx.begin(frame.data(), frame.size()));
    std::vector<float> pcm;
    uint8_t bit;
    int16_t s[16];
    while (tx.nextBit(bit)) {
        mod.encodeSymbol(bit, s);
        for (int16_t v : s) pcm.push_back(v / 32768.0f);
    }
    return pcm;
}

struct Channel {
    float noise = 0;      // RMS relative to a full-scale signal RMS of 0.7071
    float dc = 0;
    float twistDb = 0;    // 2200 Hz relative to 1200 Hz (first-order tilt)
    double rate = 1.0;    // receiver/transmitter sample clock ratio
    bool adc12 = false;   // quantise like the ESP32 ADC with a small signal
};

static std::vector<float> channel(const std::vector<float>& in, const Channel& c, std::mt19937& rng) {
    std::normal_distribution<float> gauss(0, 1);
    std::vector<float> x(2000, 0.0f);
    x.insert(x.end(), in.begin(), in.end());
    x.insert(x.end(), 400, 0.0f);
    if (c.twistDb != 0) {
        // y = x + k * dx/dt style tilt, solved for the wanted gain ratio.
        auto gain = [](float k, float f) {
            const float w = 6.2831853f * f / 19200;
            const float re = 1 + k * (1 - cosf(w)), im = k * sinf(w);
            return sqrtf(re * re + im * im);
        };
        float best = 0, err = 1e9;
        for (float k = -0.95f; k < 40; k += 0.01f) {
            const float e = fabsf(20 * log10f(gain(k, 2200) / gain(k, 1200)) - c.twistDb);
            if (e < err) { err = e; best = k; }
        }
        float prev = 0;
        const float norm = 1 / gain(best, 1700);
        for (auto& v : x) { const float o = v + best * (v - prev); prev = v; v = o * norm; }
    }
    std::vector<float> y;
    for (double t = 0; t + 1 < x.size(); t += c.rate) {
        const size_t i = (size_t)t;
        const float fr = (float)(t - i);
        float v = x[i] * (1 - fr) + x[i + 1] * fr + c.noise * 0.7071f * gauss(rng) + c.dc;
        if (c.adc12) v = roundf(700 + v * 60);  // about 120 counts peak to peak
        y.push_back(v);
    }
    return y;
}

int decodeCount(const std::vector<float>& audio, const std::vector<uint8_t>* expect) {
    AfskDemodulator dem;
    hdlc::Deframer def;
    Ax25Address a, b;
    ax25ParseAddress("VU2ABC", 6, 0, a);
    ax25ParseAddress("VU2XYZ", 6, 0, b);
    int ok = 0;
    uint8_t bit;
    Ax25FrameInfo out;
    for (float v : audio) {
        if (!dem.processSample(v, bit) || !def.feed(bit)) continue;
        if (ax25DecodeUi(def.frame(), def.frameLen(), b, out) != Ax25DecodeResult::Ok) continue;
        if (expect == nullptr || (def.frameLen() == expect->size() && !memcmp(def.frame(), expect->data(), expect->size()))) ok++;
    }
    return ok;
}

static double successRate(const Channel& c, int runs = 100) {
    std::mt19937 rng(12345);
    int ok = 0;
    for (int i = 0; i < runs; i++) {
        const auto f = makeFrame(rng, 14 + (size_t)i % 97);
        ok += decodeCount(channel(modulate(f, 1000), c, rng), &f) == 1;
    }
    return (double)ok / runs;
}

void test_modem() {
    // Tone frequencies: count zero crossings of pure mark and pure space.
    for (int space = 0; space < 2; space++) {
        AfskModulator m;
        m.reset(1000);
        int16_t s[16];
        if (space) m.encodeSymbol(0, s);
        int crossings = 0;
        int16_t prev = s[15];
        if (!space) prev = -1;
        for (int i = 0; i < 1200; i++) {
            m.encodeSymbol(1, s);
            for (int16_t v : s) { crossings += (v >= 0) != (prev >= 0); prev = v; }
        }
        const int hz = space ? 2200 : 1200;
        CHECK(abs(crossings - 2 * hz) <= 2);
    }
    // The default drive level must not clip.
    {
        std::mt19937 rng(1);
        float peak = 0;
        for (float v : modulate(makeFrame(rng, 20), DEFAULT_TX_AMP_PERMILLE)) peak = fmaxf(peak, fabsf(v));
        CHECK(peak > 0.70f && peak < 0.95f);
    }

    struct Case { const char* name; Channel c; double min; };
    std::vector<Case> cases;
    auto add = [&](const char* n, float noise, float dc, float tw, double rate, bool adc, double min) {
        Channel c; c.noise = noise; c.dc = dc; c.twistDb = tw; c.rate = rate; c.adc12 = adc;
        cases.push_back({n, c, min});
    };
    add("clean", 0, 0, 0, 1, false, 1.0);
    add("DC bias 0.6", 0, 0.6f, 0, 1, false, 1.0);
    add("SNR 20 dB", 0.1f, 0, 0, 1, false, 1.0);
    add("SNR 12 dB", 0.25f, 0, 0, 1, false, 0.98);
    add("SNR 9 dB", 0.355f, 0, 0, 1, false, 0.90);
    add("clock +0.5 %", 0.1f, 0, 0, 1.005, false, 1.0);
    add("clock -0.5 %", 0.1f, 0, 0, 0.995, false, 1.0);
    add("twist +6 dB (pre-emphasis)", 0.1f, 0, 6, 1, false, 1.0);
    add("twist -6 dB (de-emphasis)", 0.1f, 0, -6, 1, false, 0.98);
    add("12-bit ADC, weak, 20 dB, +0.2 %", 0.1f, 0, 0, 1.002, true, 1.0);
    for (auto& k : cases) {
        const double r = successRate(k.c);
        printf("  %-34s %5.1f %% frames decoded\n", k.name, r * 100);
        CHECK(r >= k.min);
    }
    // One minute of noise must not yield a valid frame.
    std::mt19937 rng(7);
    std::normal_distribution<float> g(0, 1);
    std::vector<float> n(19200 * 60);
    for (auto& v : n) v = g(rng);
    CHECK(decodeCount(n, nullptr) == 0);
}
