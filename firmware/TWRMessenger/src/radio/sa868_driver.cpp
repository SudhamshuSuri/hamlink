#include "sa868_driver.h"

#include <LilyGo_TWR.h>
#include <esp_timer.h>

#include "../common/log.h"

namespace twrm {

static esp_timer_handle_t s_watchdog = nullptr;

static void forceUnkey(void*) {
    digitalWrite(SA868_PTT_PIN, HIGH);
    logLine("RADIO: PTT watchdog released the transmitter");
}

bool sa868Init(const NodeConfig& cfg, bool vhf) {
    const esp_timer_create_args_t args = {forceUnkey, nullptr, ESP_TIMER_TASK, "ptt_wdt", false};
    if (esp_timer_create(&args, &s_watchdog) != ESP_OK) return false;

    radio.setPins(SA868_PTT_PIN, SA868_PD_PIN);
    if (!radio.begin(RadioSerial, vhf ? SA8X8_VHF : SA8X8_UHF)) {
        logLine("RADIO: SA868 does not answer AT+DMOCONNECT");
        return false;
    }
    // First AT+DMOSETGROUP field is TX power on this module (datasheet V1.3 and
    // schematic note): 0 = high, 1 = low. Squelch must not be 0: measured
    // on air, the module then drops 16 ms of audio at random. No CTCSS/DCS.
    if (cfg.complete && cfg.rfFreqHz >= RF_VHF_MIN_HZ && cfg.rfFreqHz <= RF_VHF_MAX_HZ) {
        if (!radio.setGroup(cfg.rfLowPower, cfg.rfFreqHz, cfg.rfFreqHz, E_CXCSS_NONE, RX_SQUELCH, E_CXCSS_NONE)) {
            logLine("RADIO: AT+DMOSETGROUP rejected");
            return false;
        }
    } else {
        radio.setSquelchLevel(RX_SQUELCH);
    }
    // All audio filters on. Without them the transmitted tones are so harsh that
    // the receiver's squelch closes in the middle of a packet (measured on air).
    if (!sa868SetFilter(true, true, true) || !sa868SetVolume(cfg.radioVolume)) {
        logLine("RADIO: filter/volume command rejected");
        return false;
    }
    // The frequency goes last, again: after the filter and volume commands the
    // receiver can stay deaf until the next AT+DMOSETGROUP or transmission.
    if (!sa868SetSquelch(RX_SQUELCH)) {
        logLine("RADIO: AT+DMOSETGROUP rejected");
        return false;
    }
    return true;
}

void sa868Key() {
    esp_timer_start_once(s_watchdog, (uint64_t)MAX_KEYED_MS * 1000);
    radio.transmit();
}

void sa868Unkey() {
    radio.receive();
    digitalWrite(SA868_PTT_PIN, HIGH);  // radio.receive() is a no-op if it believes it is receiving
    esp_timer_stop(s_watchdog);
}

bool sa868SetVolume(uint8_t volume) { return volume >= 1 && volume <= 8 && radio.setVolume(volume); }

bool sa868SetSquelch(uint8_t level) {
    if (level > 8) return false;
    radio.setSquelchLevel(level);
    return radio.getStetting().SQ == level;
}

bool sa868SetFilter(bool emphasis, bool highPass, bool lowPass) {
    return radio.setFilter(emphasis, highPass, lowPass);
}

int sa868Rssi() { return radio.getRSSI(); }

bool sa868SquelchPinActive() { return digitalRead(SA868_SQL) == LOW; }

}  // namespace twrm
