#include "console.h"

#include <Arduino.h>

#include "../board/settings.h"
#include "../common/log.h"
#include "../messaging/message_router.h"
#include "../radio/radio_task.h"
#include "../radio/sa868_driver.h"
#include "../status/device_status.h"

namespace twrm {

static void printHelp() {
    Serial.println(
        "status              node, battery and radio state\r\n"
        "adc                 receive audio statistics (GPIO1), last second\r\n"
        "rssi                received signal strength (raw SA868 value)\r\n"
        "dump <n>            print n raw ADC samples (max 24000 = 1.25 s)\r\n"
        "loop [1 [hz [drive]]] modem self-test through GPIO18, no RF; 1 = print the waveform,\r\n"
        "                    hz = tone instead of a frame, drive in 1/1000 (default 500)\r\n"
        "vol <1-8> | sq <0-8> | filt <emph> <hp> <lp>   SA868 settings (0/1)\r\n"
        "drive <1-1000>      transmit audio level in 1/1000 of full scale\r\n"
        "forget              delete settings saved from the app and restart\r\n"
        "RF, needs valid settings with transmit switched on:\r\n"
        "test                send one technical test message to everybody\r\n"
        "tone <hz> <ms>      key the transmitter with a tone (max 3000 ms)");
}

static void printSamples(const uint16_t* buf, size_t n) {
    Serial.setTxTimeoutMs(1000);  // bulk output: wait for the terminal
    Serial.printf("DUMP %u\r\n", (unsigned)n);
    for (size_t i = 0; i < n; i++) Serial.printf("%u%s", buf[i], i % 16 == 15 ? "\r\n" : " ");
    Serial.println("\r\nEND");
    Serial.setTxTimeoutMs(5);
}

static void run(char* line) {
    char* cmd = strtok(line, " ");
    if (cmd == nullptr) return;
    int arg[3] = {-1, -1, -1};
    for (int& a : arg) {
        const char* t = strtok(nullptr, " ");
        if (t == nullptr) break;
        a = atoi(t);
    }
    if (!strcmp(cmd, "help")) {
        printHelp();
    } else if (!strcmp(cmd, "status")) {
        const LocalStatus s = statusSnapshot();
        logLine("STATUS %s battery %u mV up %lu s radio %s ble %s tx %s %lu.%04lu MHz drive %u heap %lu", s.info.callsign,
                s.info.batteryMv, (unsigned long)s.info.uptimeSeconds, radioStateName(s.info.radioState), s.bleConnected ? "connected" : "advertising",
                radioTxAllowed() ? "ENABLED" : "disabled", (unsigned long)(radioFrequencyHz() / 1000000),
                (unsigned long)(radioFrequencyHz() % 1000000 / 100), (unsigned)radioDrive(), (unsigned long)ESP.getFreeHeap());
    } else if (!strcmp(cmd, "adc")) {
        const AudioStats s = radioAudioStats();
        logLine("ADC mean %.1f rms %.1f min %u max %u rate %.1f Hz overflows %lu frames ok %lu bad %lu squelch pin %s",
                s.mean, s.rms, s.min, s.max, s.sampleRate, (unsigned long)s.overflows, (unsigned long)s.framesOk,
                (unsigned long)s.framesBad, sa868SquelchPinActive() ? "active" : "idle");
    } else if (!strcmp(cmd, "dump")) {
        const size_t want = (size_t)constrain(arg[0], 1, 24000);
        uint16_t* buf = (uint16_t*)malloc(want * sizeof(uint16_t));
        if (buf == nullptr) logLine("dump: not enough memory");
        else printSamples(buf, radioCapture(buf, want));
        free(buf);
    } else if (!strcmp(cmd, "loop")) {
        char report[160] = "not started";
        size_t n = 20000;
        uint16_t* trace = arg[0] == 1 ? (uint16_t*)malloc(n * sizeof(uint16_t)) : nullptr;
        const bool ok = radioPinLoopback(report, sizeof(report), trace, &n, arg[1] > 0 ? (uint16_t)arg[1] : 0,
                                         arg[2] > 0 ? (uint16_t)arg[2] : 500);
        logLine("LOOPBACK %s: %s", ok ? "PASS" : "FAIL", report);
        if (trace != nullptr) printSamples(trace, n);
        free(trace);
    } else if (!strcmp(cmd, "rssi")) {
        logLine("RSSI %d", sa868Rssi());
    } else if (!strcmp(cmd, "vol")) {
        logLine("volume %d: %s", arg[0], arg[0] > 0 && sa868SetVolume((uint8_t)arg[0]) ? "ok" : "rejected");
    } else if (!strcmp(cmd, "sq")) {
        logLine("squelch %d: %s", arg[0], arg[0] >= 0 && sa868SetSquelch((uint8_t)arg[0]) ? "ok" : "rejected");
    } else if (!strcmp(cmd, "filt")) {
        logLine("filter %d %d %d: %s", arg[0], arg[1], arg[2],
                arg[2] >= 0 && sa868SetFilter(arg[0] > 0, arg[1] > 0, arg[2] > 0) ? "ok" : "rejected");
    } else if (!strcmp(cmd, "drive")) {
        if (arg[0] >= 1 && arg[0] <= 1000) radioSetDrive((uint16_t)arg[0]);
        logLine("drive %d/1000", arg[0]);
    } else if (!strcmp(cmd, "forget")) {
        logLine("saved settings: %s", settingsForget() ? "deleted, restarting" : "nothing deleted");
    } else if (!strcmp(cmd, "test")) {
        char text[48];
        snprintf(text, sizeof(text), "TWR link test from %s", statusCallsign());
        routerPostTestMessage(text);
    } else if (!strcmp(cmd, "tone")) {
        const bool ok = arg[0] > 0 && arg[1] > 0 && radioSendTone((uint16_t)arg[0], (uint16_t)arg[1]);
        logLine("tone %d Hz %d ms: %s", arg[0], arg[1], ok ? "sending" : "refused");
    } else {
        logLine("unknown command '%s', try help", cmd);
    }
}

void consolePoll() {
    static char line[64];
    static size_t len = 0;
    while (Serial.available() > 0) {
        const char c = (char)Serial.read();
        if (c == '\r' || c == '\n') {
            line[len] = '\0';
            if (len > 0) run(line);
            len = 0;
        } else if (len < sizeof(line) - 1) {
            line[len++] = c;
        }
    }
}

}  // namespace twrm
