// BLE fragmentation and JSON envelopes.
#include "check.h"
#include "../src/ble/ble_fragment.h"
#include "../src/ble/ble_protocol.h"
#include "../src/common/config_check.h"
using namespace twrm;
using R = BleReassembler::Result;

static std::vector<std::vector<uint8_t>> split(const std::string& e, uint16_t mtu, uint16_t id) {
    std::vector<std::vector<uint8_t>> v;
    for (size_t i = 0; i < bleFragmentCount(e.size(), mtu); i++) {
        std::vector<uint8_t> f(mtu);
        f.resize(bleFragmentBuild((const uint8_t*)e.data(), e.size(), mtu, id, i, f.data(), f.size()));
        CHECK(!f.empty() && f.size() <= (size_t)mtu - 3);
        v.push_back(f);
    }
    return v;
}

static CommandResult parse(const std::string& s, PhoneCommand& c) {
    return parsePhoneCommand((const uint8_t*)s.data(), s.size(), c);
}

void test_ble() {
    BleReassembler r;
    for (uint16_t mtu : {23, 24, 100, 185, 247, 517}) {
        for (size_t len : {1, 10, 11, 12, 235, 236, 511, 512}) {
            std::string e(len, 'x');
            for (size_t i = 0; i < len; i++) e[i] = (char)(' ' + i % 90);
            auto f = split(e, mtu, 7);
            for (size_t i = 0; i < f.size(); i++) {
                const R got = r.feed(f[i].data(), f[i].size(), mtu, 100);
                CHECK(got == (i + 1 == f.size() ? R::Complete : R::InProgress));
            }
            CHECK(r.size() == len && !memcmp(r.data(), e.data(), len));
        }
    }
    CHECK(bleFragmentCount(513, 247) == 0 && bleFragmentCount(0, 247) == 0 && bleFragmentCount(5, 12) == 0);
    auto f = split(std::string(40, 'a'), 23, 9);
    CHECK(f.size() == 4);
    auto feed = [&](size_t i, uint32_t t = 0) { return r.feed(f[i].data(), f[i].size(), 23, t); };
    // Missing, duplicated and late fragments; restart with index 0.
    CHECK(feed(0) == R::InProgress && feed(2) == R::Error && feed(3) == R::Error);
    CHECK(feed(0) == R::InProgress && feed(1) == R::InProgress && feed(1) == R::Error);
    CHECK(feed(0, 0) == R::InProgress && feed(1, 3001) == R::Error);
    CHECK(feed(0) == R::InProgress && feed(0) == R::InProgress && feed(1) == R::InProgress);
    r.reset();  // disconnect during a transfer
    CHECK(feed(2) == R::Error);
    for (size_t i = 0; i < 9; i++) {  // header corruption
        auto bad = f[1];
        bad[i] ^= 0x55;
        feed(0);
        CHECK(r.feed(bad.data(), bad.size(), 23, 0) == R::Error);
    }
    CHECK(r.feed(f[0].data(), 9, 23, 0) == R::Error);
    CHECK(r.feed(f[0].data(), f[0].size(), 22, 0) == R::Error);

    PhoneCommand c;
    CHECK(parse(R"({"v":1,"type":"SEND_TEXT","messageId":"0123456789abcdef","to":"VU2XYZ-7","text":"Test \"q\" न"})", c) == CommandResult::Ok);
    CHECK(c.type == CommandType::SendText && c.id == 0x0123456789ABCDEFULL && c.textLen == 12);
    CHECK(!strcmp(c.to.call, "VU2XYZ") && c.to.ssid == 7);
    CHECK(parse(R"({"v":1,"type":"SEND_TEXT","messageId":"0123456789abcdef","to":"ALL","text":"x"})", c) == CommandResult::Ok &&
          ax25IsBroadcast(c.to));
    CHECK(parse(R"({"v":1,"type":"REQUEST_PEER_STATUS","requestId":"00000000000000ff","to":"VU2XYZ"})", c) == CommandResult::Ok && c.id == 255);
    CHECK(parse(R"({"v":1,"type":"PHONE_DELIVERY_RECEIPT","messageId":"ffffffffffffffff","x":[1]})", c) == CommandResult::Ok);
    CHECK(parse(R"({"v":1,"type":"REQUEST_LOCAL_STATUS"})", c) == CommandResult::Ok);
    CHECK(parse(R"({"v":1,"type":"INCOMING_TEXT"})", c) == CommandResult::InvalidCommand);
    const std::string id = R"("messageId":"0123456789abcdef","to":"ALL")";
    // Without a valid addressee nothing is sent, least of all to everybody.
    for (const char* to : {"", R"("to":"",)", R"("to":"all",)", R"("to":"QST",)", R"("to":"NOCALL",)", R"("to":"VU2XYZ-16",)", R"("to":5,)"}) {
        CHECK(parse(std::string(R"({"v":1,"type":"SEND_TEXT","messageId":"0123456789abcdef",)") + to + R"("text":"x"})", c) ==
              CommandResult::InvalidMessage);
    }
    CHECK(parse(R"({"v":1,"type":"REQUEST_PEER_STATUS","requestId":"00000000000000ff","to":"ALL"})", c) == CommandResult::InvalidMessage);
    for (const std::string& bad : std::vector<std::string>{
             "", "[]", "{", "null", R"({"type":"REQUEST_LOCAL_STATUS"})", R"({"v":2,"type":"REQUEST_LOCAL_STATUS"})",
             R"({"v":"1","type":"REQUEST_LOCAL_STATUS"})", R"({"v":1,"type":5})",
             R"({"v":1,"type":"SEND_TEXT","to":"ALL","text":"x"})",
             R"({"v":1,"type":"SEND_TEXT","messageId":"0000000000000000","to":"ALL","text":"x"})",
             R"({"v":1,"type":"SEND_TEXT","messageId":"0123456789ABCDEF","to":"ALL","text":"x"})",
             R"({"v":1,"type":"SEND_TEXT","messageId":81985529216486895,"to":"ALL","text":"x"})",
             R"({"v":1,"type":"SEND_TEXT",)" + id + R"(,"text":""})", R"({"v":1,"type":"SEND_TEXT",)" + id + R"(,"text":7})",
             R"({"v":1,"type":"SEND_TEXT",)" + id + R"(,"text":"a\u0000b"})",
             R"({"v":1,"type":"SEND_TEXT",)" + id + R"(,"text":")" + std::string(97, 'x') + "\"}",
             R"({"v":1,"type":"SEND_TEXT",)" + id + ",\"text\":\"\xFF\"}", std::string(513, ' ')}) {
        CHECK(parse(bad, c) == CommandResult::InvalidMessage);
    }

    char out[BLE_MAX_ENVELOPE_BYTES + 1];
    buildMessageState(out, sizeof(out), 0xAB, MessageState::Failed, "NO_RADIO_ACK");
    CHECK(!strcmp(out, R"({"v":1,"type":"MESSAGE_STATE","messageId":"00000000000000ab","state":"FAILED","detail":"NO_RADIO_ACK"})"));
    buildNodeReady(out, sizeof(out), "NODE_READY", "VU2ABC", 0, "TWR-1A2B");
    CHECK(!strcmp(out, R"({"v":1,"type":"NODE_READY","callsign":"VU2ABC","ssid":0,"firmwareVersion":"0.3.2","bleName":"TWR-1A2B","protocolVersion":1})"));
    // NODE_READY must fit one notification at MTU 247.
    CHECK(bleFragmentCount(strlen(out), 247) == 1);
    LocalStatus s;
    strcpy(s.info.callsign, "VU2ABC");
    strcpy(s.info.firmwareVersion, "0.1.0");
    CHECK(buildLocalStatus(out, sizeof(out), s) > 0 && strstr(out, "\"batteryMv\":null") && strstr(out, "\"lastRxAgoSeconds\":null"));
    s.info.batteryMv = 3900;
    CHECK(buildLocalStatus(out, sizeof(out), s) > 0 && strstr(out, "\"batteryMv\":3900") && !strstr(out, "batteryPercent"));
    // Worst case: every byte needs a JSON escape and it still fits.
    Ax25Address c15;
    ax25ParseStation("VU2ABC-15", 9, c15);
    buildIncomingText(out, sizeof(out), 1, c15, ax25Broadcast(), (const uint8_t*)"hi", 2);
    CHECK(!strcmp(out, R"({"v":1,"type":"INCOMING_TEXT","messageId":"0000000000000001","from":"VU2ABC-15","to":"ALL","text":"hi"})"));
    buildPeerStatus(out, sizeof(out), 2, c15, s.info);
    CHECK(strstr(out, R"("requestId":"0000000000000002","from":"VU2ABC-15","callsign":"VU2ABC")"));
    const std::string esc(96, '\n');
    CHECK(buildIncomingText(out, sizeof(out), 1, c15, c15, (const uint8_t*)esc.data(), 96) > 0);

    // ---- settings ----
    CHECK(parse(R"({"v":1,"type":"GET_CONFIG"})", c) == CommandResult::Ok && c.type == CommandType::GetConfig);
    const std::string good =
        R"({"v":1,"type":"SET_CONFIG","callsign":"VU2ABC","ssid":1,"freqHz":144900000,"lowPower":true,"txEnable":false,"drive":12,"volume":4})";
    CHECK(parse(good, c) == CommandResult::Ok && c.type == CommandType::SetConfig);
    CHECK(!strcmp(c.config.callsign, "VU2ABC") && c.config.ssid == 1 &&
          c.config.rfFreqHz == 144900000 && c.config.rfLowPower &&
          !c.config.rfTxEnable && c.config.txAmpPermille == 12 && c.config.radioVolume == 4 && c.config.complete);
    CHECK(settingsProblem(c.config) == nullptr);      // valid settings with the transmitter off ...
    CHECK(rfTxBlockReason(c.config) != nullptr);      // ... still block transmission
    // The copy kept in flash is exactly what the parser accepts.
    CHECK(buildConfig(out, sizeof(out), "SET_CONFIG", c.config, nullptr, nullptr) > 0 && good == out);
    CHECK(buildConfig(out, sizeof(out), "CONFIG", c.config, "BUILD", "transmit switch is off") > 0 &&
          strstr(out, R"("source":"BUILD","txBlocked":"transmit switch is off")"));
    buildConfigResult(out, sizeof(out), "INVALID", "callsign invalid");
    CHECK(!strcmp(out, R"({"v":1,"type":"CONFIG_RESULT","result":"INVALID","detail":"callsign invalid"})"));

    auto with = [&](const char* from, const char* to) {
        std::string t = good;
        const size_t at = t.find(from);
        CHECK(at != std::string::npos);
        return t.replace(at, strlen(from), to);
    };
    for (auto& bad : {with(R"("callsign":"VU2ABC",)", ""), with(R"("VU2ABC")", R"("VU2ABCD")"),
                      with(R"("VU2ABC")", R"("")"), with(R"("VU2ABC")", R"("VU\u0000A")"), with(R"("ssid":1)", R"("ssid":-1)"),
                      with(R"("ssid":1)", R"("ssid":256)"), with("144900000", "\"144900000\""), with("144900000", "144.9"),
                      with(R"("txEnable":false)", R"("txEnable":0)"), with(R"("txEnable":false,)", ""),
                      with(R"("drive":12)", R"("drive":70000)")}) {
        CHECK(parse(bad, c) == CommandResult::InvalidMessage);
    }
    // Well-formed but not acceptable.
    for (auto& bad : {with(R"("VU2ABC")", R"("NOCALL")"), with(R"("VU2ABC")", R"("VU 2A")"), with(R"("ssid":1)", R"("ssid":16)"),
                      with("144900000", "150000000"), with("144900000", "144901000"), with("144900000", "0"),
                      with(R"("drive":12)", R"("drive":1001)"), with(R"("drive":12)", R"("drive":0)"),
                      with(R"("volume":4)", R"("volume":9)")}) {
        CHECK(parse(bad, c) == CommandResult::Ok && settingsProblem(c.config) != nullptr);
    }
    // Settings saved by firmware 0.2.0 (with node letter and peer) still load.
    CHECK(parse(with(R"("ssid":1)", R"("nodeId":"A","ssid":1,"peerCallsign":"VU2XYZ","peerSsid":0)"), c) == CommandResult::Ok &&
          settingsProblem(c.config) == nullptr);
}
