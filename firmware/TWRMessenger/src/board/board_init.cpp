#include "board_init.h"

#include <LilyGo_TWR.h>

#include "../common/log.h"

namespace twrm {

void boardForcePttOff() {
    digitalWrite(SA868_PTT_PIN, HIGH);
    pinMode(SA868_PTT_PIN, OUTPUT);
    digitalWrite(SA868_PTT_PIN, HIGH);
}

// A reset in the middle of an I2C read can leave the OLED or PMU holding SDA
// low, and then nothing on the bus answers. Nine clocks let the chip finish its
// byte; the STOP condition returns the bus to idle.
static void freeI2cBus() {
    Wire.end();
    pinMode(I2C_SDA, INPUT_PULLUP);
    pinMode(I2C_SCL, OUTPUT_OPEN_DRAIN | PULLUP);
    const bool stuck = digitalRead(I2C_SDA) == LOW;
    for (int i = 0; i < 9; i++) {
        digitalWrite(I2C_SCL, LOW);
        delayMicroseconds(10);
        digitalWrite(I2C_SCL, HIGH);
        delayMicroseconds(10);
    }
    pinMode(I2C_SDA, OUTPUT_OPEN_DRAIN | PULLUP);
    digitalWrite(I2C_SDA, LOW);
    delayMicroseconds(10);
    digitalWrite(I2C_SDA, HIGH);
    delayMicroseconds(10);
    if (stuck) logLine("BOARD: I2C bus was stuck, SDA is now %s", digitalRead(I2C_SDA) ? "free" : "still low");
}

static bool beginWithRetry() {
    for (int attempt = 1; attempt <= 5; attempt++) {
        freeI2cBus();
        if (twr.begin(LILYGO_TWR_REV2_1)) return true;
        logLine("BOARD: PMU does not answer (attempt %d)", attempt);
        delay(100);
    }
    return false;
}

bool boardInit() {
    // The board revision is fixed by the project. LILYGO's auto-detection reads
    // the squelch pin, which is LOW on Rev2.1 whenever a signal is received.
    if (!beginWithRetry()) return false;
    Wire.setClock(400000);

    // Unused consumers off. The microphone rail (BLDO1) must stay on: it also
    // powers the analog switch in the ESP -> SA868 transmit audio path.
    twr.disableGPS();
    twr.disableSD();

    // GPIO18 -> SA868 MIC_IN.
    twr.routingMicrophoneChannel(TWRClass::TWR_MIC_TO_ESP);
    // The receiver runs with open squelch at full volume. Feed the speaker
    // amplifier from the (silent) ESP pin instead, or it would hiss constantly.
    pinMode(ESP32_PWM_TONE, OUTPUT);
    digitalWrite(ESP32_PWM_TONE, LOW);
    twr.routingSpeakerChannel(TWRClass::TWR_ESP_TO_SPK);
    return true;
}

bool boardIsVhf() { return twr.getBandDefinition() == SA8X8_VHF; }
uint8_t boardOledAddress() { return twr.getOLEDAddress(); }
bool boardBatteryPresent() { return twr.isBatteryConnect(); }
uint16_t boardBatteryMv() { return twr.getBattVoltage(); }
void boardTick() { twr.tick(); }

}  // namespace twrm
