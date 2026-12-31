#include "audio_io.h"

#include <Arduino.h>
#include <LilyGo_TWR.h>
#include <driver/i2s_std.h>
#include <esp_adc/adc_continuous.h>

#include "../common/log.h"
#include "../common/twr_config.h"

namespace twrm {

static constexpr size_t RX_FRAME_BYTES = 64 * SOC_ADC_DIGI_RESULT_BYTES;  // 3.3 ms
static constexpr size_t RX_POOL_BYTES = 32 * RX_FRAME_BYTES;              // 107 ms
#if TWR_ADC_ATTEN_DB == 6
static constexpr adc_atten_t RX_ATTEN = ADC_ATTEN_DB_6;
#else
static constexpr adc_atten_t RX_ATTEN = ADC_ATTEN_DB_12;
#endif

static adc_continuous_handle_t s_adc = nullptr;
static i2s_chan_handle_t s_i2s = nullptr;
static volatile uint32_t s_overflows = 0;

static bool IRAM_ATTR onPoolOverflow(adc_continuous_handle_t, const adc_continuous_evt_data_t*, void*) {
    s_overflows = s_overflows + 1;
    return false;
}

static bool check(esp_err_t err, const char* what) {
    if (err != ESP_OK) logLine("AUDIO: %s failed: %s", what, esp_err_to_name(err));
    return err == ESP_OK;
}

static bool adcInit() {
    adc_unit_t unit;
    adc_channel_t channel;
    if (!check(adc_continuous_io_to_channel(SA8682ESP_AUDIO, &unit, &channel), "ADC pin lookup")) return false;
    if (unit != ADC_UNIT_1) return false;

    adc_continuous_handle_cfg_t handleCfg = {};
    handleCfg.max_store_buf_size = RX_POOL_BYTES;
    handleCfg.conv_frame_size = RX_FRAME_BYTES;
    if (!check(adc_continuous_new_handle(&handleCfg, &s_adc), "adc_continuous_new_handle")) return false;

    adc_digi_pattern_config_t pattern = {};
    pattern.atten = RX_ATTEN;
    pattern.channel = channel;
    pattern.unit = unit;
    pattern.bit_width = ADC_BITWIDTH_12;
    adc_continuous_config_t cfg = {};
    cfg.pattern_num = 1;
    cfg.adc_pattern = &pattern;
    cfg.sample_freq_hz = AUDIO_SAMPLE_RATE;
    cfg.conv_mode = ADC_CONV_SINGLE_UNIT_1;
    cfg.format = ADC_DIGI_OUTPUT_FORMAT_TYPE2;
    if (!check(adc_continuous_config(s_adc, &cfg), "adc_continuous_config")) return false;

    adc_continuous_evt_cbs_t cbs = {};
    cbs.on_pool_ovf = onPoolOverflow;
    return check(adc_continuous_register_event_callbacks(s_adc, &cbs, nullptr), "ADC callbacks");
}

// The pin carries a plain square wave: one I2S bit is 1/32 audio sample, so tone
// edges are placed to 1.6 us and timed by DMA. PDM was tried first; its shaped
// noise got into the SA868 microphone input and damaged packets on air.
static bool toneOutInit() {
    i2s_chan_config_t chan = I2S_CHANNEL_DEFAULT_CONFIG(I2S_NUM_0, I2S_ROLE_MASTER);
    chan.dma_desc_num = AUDIO_TX_DMA_DESC;
    chan.dma_frame_num = AUDIO_TX_DMA_FRAMES;
    chan.auto_clear = true;
    if (!check(i2s_new_channel(&chan, &s_i2s, nullptr), "i2s_new_channel")) return false;
    i2s_std_config_t cfg = {
        .clk_cfg = I2S_STD_CLK_DEFAULT_CONFIG(AUDIO_SAMPLE_RATE),
        .slot_cfg = I2S_STD_MSB_SLOT_DEFAULT_CONFIG(I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_STEREO),
        .gpio_cfg = {},
    };
    cfg.gpio_cfg.mclk = GPIO_NUM_NC;
    cfg.gpio_cfg.bclk = GPIO_NUM_NC;
    cfg.gpio_cfg.ws = GPIO_NUM_NC;
    cfg.gpio_cfg.din = GPIO_NUM_NC;
    cfg.gpio_cfg.dout = (gpio_num_t)ESP2SA868_MIC;
    return check(i2s_channel_init_std_mode(s_i2s, &cfg), "I2S TX init");
}

bool audioInit() { return adcInit() && toneOutInit(); }

bool audioRxStart() {
    adc_continuous_flush_pool(s_adc);
    return check(adc_continuous_start(s_adc), "ADC start");
}

void audioRxStop() { adc_continuous_stop(s_adc); }

size_t audioRxRead(uint16_t* out, size_t max, uint32_t timeoutMs) {
    static uint8_t raw[RX_FRAME_BYTES];
    uint32_t got = 0;
    uint32_t want = max * SOC_ADC_DIGI_RESULT_BYTES;
    if (want > sizeof(raw)) want = sizeof(raw);
    if (adc_continuous_read(s_adc, raw, want, &got, timeoutMs) != ESP_OK) return 0;
    size_t n = 0;
    for (uint32_t i = 0; i + SOC_ADC_DIGI_RESULT_BYTES <= got; i += SOC_ADC_DIGI_RESULT_BYTES) {
        out[n++] = (uint16_t)((const adc_digi_output_data_t*)(raw + i))->type2.data;
    }
    return n;
}

uint32_t audioRxOverflows() { return s_overflows; }

bool audioTxStart() { return check(i2s_channel_enable(s_i2s), "I2S enable"); }

bool audioTxWrite(const int16_t* samples, size_t count) {
    static int32_t last = 0;
    uint16_t out[2 * 64];  // left and right slot = 32 consecutive bits, MSB first
    while (count > 0) {
        const size_t n = count < 64 ? count : 64;
        for (size_t i = 0; i < n; i++) {
            const int32_t step = samples[i] - last;
            uint32_t bits = 0;
            for (int32_t k = 1; k <= 32; k++) bits = (bits << 1) | (last * 32 + step * k > 0 ? 1u : 0u);
            last = samples[i];
            out[2 * i] = (uint16_t)(bits >> 16);
            out[2 * i + 1] = (uint16_t)bits;
        }
        size_t written = 0;
        const size_t bytes = n * 2 * sizeof(uint16_t);
        if (!check(i2s_channel_write(s_i2s, out, bytes, &written, 200), "I2S write") || written != bytes) return false;
        samples += n;
        count -= n;
    }
    return true;
}

bool audioTxSilence(size_t samples) {
    static const int16_t zero[64] = {0};
    while (samples > 0) {
        const size_t n = samples < 64 ? samples : 64;
        if (!audioTxWrite(zero, n)) return false;
        samples -= n;
    }
    return true;
}

void audioTxStop() { i2s_channel_disable(s_i2s); }

}  // namespace twrm
