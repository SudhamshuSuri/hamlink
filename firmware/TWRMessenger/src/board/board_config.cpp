#include "board_config.h"

#include <string.h>

#if __has_include("../../private_config.h")
#include "../../private_config.h"
#endif

namespace twrm {

NodeConfig loadNodeConfig() {
    NodeConfig c;
    strcpy(c.callsign, "NOCALL");
#if defined(TWR_CALLSIGN) && defined(TWR_SSID) && defined(TWR_RF_FREQ_HZ) && defined(TWR_RF_LOW_POWER) && \
    defined(TWR_RF_TX_ENABLE)
    static_assert(sizeof(TWR_CALLSIGN) <= 7, "callsigns are at most 6 characters; put the SSID in TWR_SSID");
    strcpy(c.callsign, TWR_CALLSIGN);
    c.ssid = TWR_SSID;
    c.rfFreqHz = TWR_RF_FREQ_HZ;
    c.rfLowPower = TWR_RF_LOW_POWER;
    c.rfTxEnable = TWR_RF_TX_ENABLE;
    c.complete = true;
#endif
#if defined(TWR_TX_AMP_PERMILLE)
    c.txAmpPermille = TWR_TX_AMP_PERMILLE;
#endif
#if defined(TWR_RADIO_VOLUME)
    c.radioVolume = TWR_RADIO_VOLUME;
#endif
    return c;
}

}  // namespace twrm
