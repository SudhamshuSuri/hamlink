#include "config_check.h"

#include "ax25.h"

namespace twrm {

const char* rfTxBlockReason(const NodeConfig& c) {
    if (!c.complete) return "station settings missing";
    if (!isStationCallsign(c.callsign) || c.ssid > 15) return "callsign invalid";
    if (c.rfFreqHz < RF_VHF_MIN_HZ || c.rfFreqHz > RF_VHF_MAX_HZ) return "frequency outside SA868 VHF range";
    if (c.rfFreqHz < RF_TX_BAND_MIN_HZ || c.rfFreqHz > RF_TX_BAND_MAX_HZ) return "frequency outside 144-146 MHz";
    if (c.rfFreqHz % RF_CHANNEL_STEP_HZ != 0) return "frequency not on a 12.5 kHz step";
    if (!c.rfTxEnable) return "transmit switch is off";
    return nullptr;
}

const char* settingsProblem(const NodeConfig& c) {
    if (c.txAmpPermille < 1 || c.txAmpPermille > MAX_SETTINGS_TX_AMP_PERMILLE) return "audio level must be 1-1000";
    if (c.radioVolume < 1 || c.radioVolume > 8) return "receive volume must be 1-8";
    NodeConfig withTx = c;  // settings must be valid even while the transmitter is locked
    withTx.rfTxEnable = true;
    return rfTxBlockReason(withTx);
}

}  // namespace twrm
