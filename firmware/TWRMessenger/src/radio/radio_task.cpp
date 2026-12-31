#include "radio_task.h"

#include <Arduino.h>
#include <LilyGo_TWR.h>
#include <atomic>
#include <driver/gpio.h>
#include <esp_timer.h>
#include <math.h>
#include <soc/gpio_reg.h>

#include "../common/afsk_modem.h"
#include "../common/ax25.h"
#include "../common/hdlc.h"
#include "../common/log.h"
#include "../messaging/message_router.h"
#include "../status/device_status.h"
#include "audio_io.h"
#include "sa868_driver.h"

namespace twrm {

namespace {

enum class JobKind : uint8_t { Frame, Tone, PinLoopback };
struct Job {
    JobKind kind;
    uint8_t len;
    uint16_t toneHz;
    uint16_t toneMs;
    uint16_t drive;  // pin loopback only; transmissions use s_drive
    uint8_t frame[AX25_MAX_FRAME];
};

QueueHandle_t s_jobs = nullptr;
std::atomic<bool> s_busy{false}, s_transmitting{false};
std::atomic<uint16_t> s_drive{DEFAULT_TX_AMP_PERMILLE};
bool s_txAllowed = false;
uint32_t s_freqHz = 0;

portMUX_TYPE s_statsLock = portMUX_INITIALIZER_UNLOCKED;
AudioStats s_stats = {};

uint16_t* volatile s_captureOut = nullptr;
volatile size_t s_captureWant = 0;
size_t s_captureHave = 0;
SemaphoreHandle_t s_captureDone = nullptr;
SemaphoreHandle_t s_loopbackDone = nullptr;

// Lead-in before PTT so the AC-coupled bias of the PDM pin has settled.
constexpr size_t BIAS_SETTLE_SAMPLES = AUDIO_TX_LATENCY_SAMPLES + AUDIO_SAMPLE_RATE * 25 / 1000;

bool playBits(const Job& job, uint16_t drive) {
    static hdlc::TxBitStream bits;
    AfskModulator mod;
    mod.reset(drive);
    if (!bits.begin(job.frame, job.len)) return false;
    int16_t pcm[10 * AfskModulator::SAMPLES_PER_SYMBOL];
    size_t n = 0;
    uint8_t bit;
    while (bits.nextBit(bit)) {
        mod.encodeSymbol(bit, pcm + n);
        n += AfskModulator::SAMPLES_PER_SYMBOL;
        if (n == sizeof(pcm) / sizeof(pcm[0])) {
            if (!audioTxWrite(pcm, n)) return false;
            n = 0;
        }
    }
    return n == 0 || audioTxWrite(pcm, n);
}

bool playTone(uint16_t hz, uint16_t ms, uint16_t drive) {
    const float step = 2.0f * (float)M_PI * hz / AUDIO_SAMPLE_RATE;
    const float amp = 32767.0f * drive / 1000.0f;
    float phase = 0;
    int16_t pcm[160];
    for (size_t left = (size_t)ms * AUDIO_SAMPLE_RATE / 1000; left > 0;) {
        const size_t n = left < 160 ? left : 160;
        for (size_t i = 0; i < n; i++) {
            pcm[i] = (int16_t)(amp * sinf(phase));
            phase += step;
            if (phase > 2.0f * (float)M_PI) phase -= 2.0f * (float)M_PI;
        }
        if (!audioTxWrite(pcm, n)) return false;
        left -= n;
    }
    return true;
}

// Runs one job with the receiver stopped. PTT is only touched for real
// transmissions and is released on every path out of here.
bool transmit(const Job& job) {
    const bool keyed = job.kind != JobKind::PinLoopback;
    if (keyed && !s_txAllowed) {
        logLine("RADIO: transmission refused (RF TX disabled)");
        return false;
    }
    if (keyed && !statusBatteryOkForTx()) {
        logLine("RADIO: transmission refused (battery missing or below %u mV)", (unsigned)MIN_TX_BATTERY_MV);
        return false;
    }
    audioRxStop();
    s_transmitting = true;
    bool ok = audioTxStart();
    if (ok) {
        ok = audioTxSilence(BIAS_SETTLE_SAMPLES);
        if (ok && keyed) sa868Key();
        ok = ok && audioTxSilence(AUDIO_SAMPLE_RATE * PTT_LEAD_MS / 1000);
        if (ok) {
            if (job.toneHz != 0) ok = playTone(job.toneHz, job.toneMs, keyed ? s_drive.load() : job.drive);
            else ok = playBits(job, keyed ? s_drive.load() : job.drive);
        }
        // Push the last symbol out of the DMA ring, then hold for the tail.
        ok = ok && audioTxSilence(AUDIO_TX_LATENCY_SAMPLES + AUDIO_SAMPLE_RATE * PTT_TAIL_MS / 1000);
        if (keyed) sa868Unkey();
        audioTxStop();
    }
    if (keyed) vTaskDelay(pdMS_TO_TICKS(RX_SETTLE_MS));
    s_transmitting = false;
    audioRxStart();
    return ok;
}

struct StatsWindow {
    double sum = 0, sq = 0;
    uint32_t n = 0;
    uint16_t lo = 0xFFFF, hi = 0;
    int64_t since = 0;
};

void radioTask(void*) {
    static AfskDemodulator dem;
    static hdlc::Deframer deframer;
    static Job job;
    StatsWindow w;
    uint32_t framesOk = 0, framesBad = 0;
    uint16_t samples[64];

    audioRxStart();
    w.since = esp_timer_get_time();
    for (;;) {
        if (xQueueReceive(s_jobs, &job, 0) == pdTRUE) {
            const bool ok = transmit(job);
            if (job.kind == JobKind::Frame) routerPostTxDone(ok);
            if (job.kind == JobKind::PinLoopback) xSemaphoreGive(s_loopbackDone);
            dem.reset();
            deframer.reset();
            s_busy = false;
            w = StatsWindow();
            w.since = esp_timer_get_time();
            continue;
        }
        const size_t n = audioRxRead(samples, 64, 20);
        for (size_t i = 0; i < n; i++) {
            const uint16_t v = samples[i];
            w.sum += v;
            w.sq += (double)v * v;
            if (v < w.lo) w.lo = v;
            if (v > w.hi) w.hi = v;
            uint8_t bit;
            if (dem.processSample((float)v, bit) && deframer.feed(bit)) {
                // Only the FCS matters here; addresses are checked by the router.
                if (routerPostRadioFrame(deframer.frame(), deframer.frameLen())) framesOk++;
                else framesBad++;
            }
            if (s_captureOut != nullptr) {
                s_captureOut[s_captureHave++] = v;
                if (s_captureHave == s_captureWant) {
                    s_captureOut = nullptr;
                    xSemaphoreGive(s_captureDone);
                }
            }
        }
        w.n += n;
        // The squelch sees a carrier within its lead-in, long before any data.
        s_busy = deframer.carrier() || sa868SquelchPinActive();

        const int64_t elapsed = esp_timer_get_time() - w.since;
        if (elapsed >= 1000000 && w.n > 0) {
            AudioStats s;
            s.mean = (float)(w.sum / w.n);
            s.rms = (float)sqrt(fmax(0.0, w.sq / w.n - (w.sum / w.n) * (w.sum / w.n)));
            s.min = w.lo;
            s.max = w.hi;
            s.sampleRate = (float)(w.n * 1e6 / elapsed);
            s.overflows = audioRxOverflows();
            s.framesOk = framesOk;
            s.framesBad = framesBad;
            portENTER_CRITICAL(&s_statsLock);
            s_stats = s;
            portEXIT_CRITICAL(&s_statsLock);
            w = StatsWindow();
            w.since = esp_timer_get_time();
        }
    }
}

// ---- pin loopback: average GPIO18 per sample period on the other core ----
struct PinProbe {
    const uint8_t* expect;
    size_t expectLen;
    volatile bool stop;
    volatile bool ok;
    float lo, hi;
    uint16_t* trace;  // optional recording of the pin duty, 0..65535
    size_t traceLen;
    size_t traceCap;
    volatile uint32_t windows, reads;
    SemaphoreHandle_t done;
};

void pinProbeTask(void* arg) {
    PinProbe& p = *(PinProbe*)arg;
    static AfskDemodulator dem;
    static hdlc::Deframer deframer;
    dem.reset();
    deframer.reset();
    const uint32_t period = (uint32_t)getCpuFrequencyMhz() * 1000000UL / AUDIO_SAMPLE_RATE;
    uint32_t edge = ESP.getCycleCount();
    uint32_t rng = 0x12345678;
    while (!p.stop) {
        edge += period;
        p.windows = p.windows + 1;
        uint32_t ones = 0, reads = 0;
        do {
            // Random spacing: regular reads would beat with the PDM bit clock and
            // show spikes that are not on the pin.
            rng ^= rng << 13;
            rng ^= rng >> 17;
            rng ^= rng << 5;
            const uint32_t t = ESP.getCycleCount();
            while (ESP.getCycleCount() - t < (rng & 63)) {
            }
            ones += (REG_READ(GPIO_IN_REG) >> ESP2SA868_MIC) & 1u;
            reads++;
        } while ((int32_t)(ESP.getCycleCount() - edge) < 0);
        p.reads = p.reads + reads;
        const float x = (float)ones / (float)reads;
        if (x < p.lo) p.lo = x;
        if (x > p.hi) p.hi = x;
        if (p.trace != nullptr && p.traceLen < p.traceCap) p.trace[p.traceLen++] = (uint16_t)(x * 65535.0f);
        uint8_t bit;
        if (dem.processSample(x, bit) && deframer.feed(bit) && deframer.frameLen() == p.expectLen &&
            memcmp(deframer.frame(), p.expect, p.expectLen) == 0) {
            p.ok = true;
        }
    }
    xSemaphoreGive(p.done);
    vTaskDelete(nullptr);
}

}  // namespace

bool radioTaskStart(const NodeConfig& cfg, bool txAllowed) {
    s_txAllowed = txAllowed;
    s_freqHz = cfg.rfFreqHz;
    radioSetDrive(cfg.txAmpPermille);
    s_jobs = xQueueCreate(2, sizeof(Job));
    s_captureDone = xSemaphoreCreateBinary();
    s_loopbackDone = xSemaphoreCreateBinary();
    if (!s_jobs || !s_captureDone || !s_loopbackDone || !audioInit()) return false;
    // Core 1, above everything else in the sketch; the BLE stack lives on core 0.
    return xTaskCreatePinnedToCore(radioTask, "radio", 6144, nullptr, 15, nullptr, 1) == pdPASS;
}

bool radioSendFrame(const uint8_t* frame, size_t len) {
    if (len == 0 || len > AX25_MAX_FRAME) return false;
    Job job = {};
    job.kind = JobKind::Frame;
    job.len = (uint8_t)len;
    memcpy(job.frame, frame, len);
    return xQueueSend(s_jobs, &job, 0) == pdTRUE;
}

bool radioSendTone(uint16_t hz, uint16_t ms) {
    if (!s_txAllowed || hz < 300 || hz > 3000 || ms == 0 || ms > 3000) return false;
    Job job = {};
    job.kind = JobKind::Tone;
    job.toneHz = hz;
    job.toneMs = ms;
    return xQueueSend(s_jobs, &job, 0) == pdTRUE;
}

bool radioChannelBusy() { return s_busy; }
bool radioTransmitting() { return s_transmitting; }
bool radioTxAllowed() { return s_txAllowed; }
uint16_t radioDrive() { return s_drive; }
uint32_t radioFrequencyHz() { return s_freqHz; }
void radioSetDrive(uint16_t permille) { s_drive = permille > 1000 ? 1000 : permille; }

AudioStats radioAudioStats() {
    portENTER_CRITICAL(&s_statsLock);
    const AudioStats s = s_stats;
    portEXIT_CRITICAL(&s_statsLock);
    return s;
}

size_t radioCapture(uint16_t* out, size_t count) {
    s_captureHave = 0;
    s_captureWant = count;
    s_captureOut = out;
    if (xSemaphoreTake(s_captureDone, pdMS_TO_TICKS(5000)) == pdTRUE) return count;
    s_captureOut = nullptr;
    return 0;
}

bool radioPinLoopback(char* report, size_t cap, uint16_t* trace, size_t* traceLen, uint16_t toneHz,
                      uint16_t drive) {
    Job job = {};
    job.kind = JobKind::PinLoopback;
    Ax25Address a;
    ax25ParseAddress("N0CALL", 6, 0, a);
    const char text[] = "TWR pin loopback 0123456789 abcdefghijklmnopqrstuvwxyz";
    job.len = (uint8_t)ax25EncodeUi(a, a, (const uint8_t*)text, sizeof(text) - 1, job.frame, sizeof(job.frame));

    job.toneHz = toneHz;
    job.toneMs = 500;
    job.drive = drive > 1000 ? 1000 : drive;

    // Cost of the demodulator per sample, for the CPU budget.
    static AfskDemodulator bench;
    uint8_t bit;
    const int64_t t0 = esp_timer_get_time();
    for (int i = 0; i < 1920; i++) bench.processSample((float)((i * 37) & 255), bit);
    const float usPerSample = (float)(esp_timer_get_time() - t0) / 1920.0f;

    PinProbe p = {job.frame, job.len, false, false, 1.0f, 0.0f, trace, 0, trace ? *traceLen : 0, 0, 0, xSemaphoreCreateBinary()};
    gpio_input_enable((gpio_num_t)ESP2SA868_MIC);
    if (xTaskCreatePinnedToCore(pinProbeTask, "probe", 4096, &p, 5, nullptr, 0) != pdPASS) return false;
    const int64_t start = esp_timer_get_time();
    xQueueSend(s_jobs, &job, portMAX_DELAY);
    xSemaphoreTake(s_loopbackDone, portMAX_DELAY);
    const float ms = (float)(esp_timer_get_time() - start) / 1000.0f;
    p.stop = true;
    xSemaphoreTake(p.done, portMAX_DELAY);
    vSemaphoreDelete(p.done);
    if (trace != nullptr) *traceLen = p.traceLen;
    snprintf(report, cap, "%s, pin duty %.2f..%.2f, burst %.0f ms, demodulator %.1f us/sample (budget 52.1), %lu reads/window",
             p.ok ? "frame decoded" : "NO FRAME", p.lo, p.hi, ms, usPerSample,
             (unsigned long)(p.reads / (p.windows ? p.windows : 1)));
    return p.ok;
}

}  // namespace twrm
