// CRC, AX.25, HDLC, TWM1, UTF-8 and configuration validation.
#include "check.h"
#include "../src/common/ax25.h"
#include "../src/common/config_check.h"
#include "../src/common/crc16.h"
#include "../src/common/hdlc.h"
#include "../src/common/twm1.h"
#include "../src/common/utf8.h"
using namespace twrm;

static const char* TEXT_INFO = "545701010123456789abcdef001148656c6c6f2066726f6d204e6f64652041";
static const char* TEXT_FRAME =
    "acaa64b0b2b4e0acaa648284866103f0545701010123456789abcdef001148656c6c6f2066726f6d204e6f64652041ef00";

static Ax25Address addr(const char* c, uint8_t ssid = 0) {
    Ax25Address a;
    CHECK(ax25ParseAddress(c, strlen(c), ssid, a));
    return a;
}

static std::vector<std::vector<uint8_t>> deframe(const std::vector<uint8_t>& bits) {
    hdlc::Deframer d;
    std::vector<std::vector<uint8_t>> frames;
    for (uint8_t b : bits) if (d.feed(b)) frames.emplace_back(d.frame(), d.frame() + d.frameLen());
    return frames;
}

void test_codec() {
    CHECK(crc16X25((const uint8_t*)"123456789", 9) == 0x906E);

    // Documented vector: TWM1 -> AX.25 -> HDLC (RADIO_PROTOCOL.md 2.4).
    Twm1Frame f;
    f.id = 0x0123456789ABCDEFULL;
    f.len = 17;
    memcpy(f.payload, "Hello from Node A", 17);
    uint8_t info[TWM1_MAX_FRAME];
    const size_t n = twm1Encode(f, info, sizeof(info));
    CHECK(hex(info, n) == TEXT_INFO);
    uint8_t frame[AX25_MAX_FRAME];
    const Ax25Address a = addr("VU2ABC"), b = addr("vu2xyz");
    const size_t fl = ax25EncodeUi(b, a, info, n, frame, sizeof(frame));
    CHECK(hex(frame, fl) == TEXT_FRAME);
    std::vector<uint8_t> bits(hdlc::TX_BIT_BUFFER_SIZE);
    bits.resize(hdlc::encodeBits(frame, fl, bits.data(), bits.size()));
    CHECK(bits.size() == 32 * 8 + 393 + 8 + 4 * 8);
    uint8_t packed[64];
    const size_t pn = hdlc::packBitsLsb(bits.data() + 256, 393, packed, sizeof(packed));
    CHECK(hex(packed, pn) ==
          "acaa64b0b2b4e0acaa648284866103f0545701010123456789abcdd7012290cad8d8de40cce4deda409cdec8ca4082de0100");
    auto frames = deframe(bits);
    CHECK(frames.size() == 1 && hex(frames[0].data(), frames[0].size()) == TEXT_FRAME);

    // The receiver at B accepts it; everybody else and corrupted copies do not.
    Ax25FrameInfo out;
    CHECK(ax25DecodeUi(frame, fl, b, out) == Ax25DecodeResult::Ok);
    CHECK(!out.broadcast && ax25AddressEquals(out.source, a));
    CHECK(hex(out.info, out.infoLen) == TEXT_INFO);
    CHECK(ax25DecodeUi(frame, fl, a, out) == Ax25DecodeResult::OwnAddress);
    CHECK(ax25DecodeUi(frame, fl, addr("VU2XYZ", 1), out) == Ax25DecodeResult::NotForMe);
    CHECK(ax25DecodeUi(frame, 17, b, out) == Ax25DecodeResult::TooShort);
    for (size_t i = 0; i < fl * 8; i++) {
        uint8_t bad[AX25_MAX_FRAME];
        memcpy(bad, frame, fl);
        bad[i / 8] ^= (uint8_t)(1 << (i % 8));
        CHECK(ax25DecodeUi(bad, fl, b, out) == Ax25DecodeResult::BadFcs);
    }
    // SSIDs survive the round trip.
    const size_t sl = ax25EncodeUi(addr("VU2XYZ", 15), addr("VU2ABC", 7), info, n, frame, sizeof(frame));
    CHECK(ax25DecodeUi(frame, sl, addr("VU2XYZ", 15), out) == Ax25DecodeResult::Ok && out.source.ssid == 7);
    // Everybody accepts a message to QST, except a station with the sender's address.
    const size_t ql = ax25EncodeUi(ax25Broadcast(), a, info, n, frame, sizeof(frame));
    CHECK(hex(frame, 7) == "a2a6a8404040e0");
    CHECK(ax25DecodeUi(frame, ql, b, out) == Ax25DecodeResult::Ok && out.broadcast && ax25AddressEquals(out.source, a));
    CHECK(ax25DecodeUi(frame, ql, addr("VU3AAA", 9), out) == Ax25DecodeResult::Ok && out.broadcast);
    CHECK(ax25DecodeUi(frame, ql, a, out) == Ax25DecodeResult::OwnAddress);
    ax25EncodeUi(b, a, info, n, frame, sizeof(frame));
    // Stations as typed by the user.
    Ax25Address st;
    auto station = [&](const char* t) { return ax25ParseStation(t, strlen(t), st); };
    CHECK(station("VU2ABC") && st.ssid == 0 && station("VU2ABC-15") && st.ssid == 15 && !strcmp(st.call, "VU2ABC"));
    for (const char* t : {"", "QST", "ALL", "NOCALL", "V2", "VU2ABCD", "VU2ABC-", "VU2ABC-16", "VU2ABC-1x", "VU2ABC-001", "-1", "VU 2A"}) {
        CHECK(!station(t));
    }
    Ax25Address bad;
    CHECK(!ax25ParseAddress("TOOLONG", 7, 0, bad) && !ax25ParseAddress("VU2-A", 5, 0, bad) &&
          !ax25ParseAddress("", 0, 0, bad) && !ax25ParseAddress("VU2ABC", 6, 16, bad));

    // Worst-case stuffing, every length, back-to-back frames.
    for (size_t len = 18; len <= AX25_MAX_FRAME; len++) {
        std::vector<uint8_t> ff(len, 0xFF), raw(hdlc::TX_BIT_BUFFER_SIZE);
        raw.resize(hdlc::encodeBits(ff.data(), len, raw.data(), raw.size()));
        std::vector<uint8_t> twice = raw;
        twice.insert(twice.end(), raw.begin(), raw.end());
        auto got = deframe(twice);
        CHECK(got.size() == 2 && got[0] == ff && got[1] == ff);
    }
    // Abort, short and oversized frames are dropped, carrier detect follows.
    {
        hdlc::Deframer d;
        for (size_t i = 0; i < 256; i++) d.feed(bits[i]);
        CHECK(d.carrier());
        for (int i = 0; i < 7; i++) d.feed(1);
        CHECK(!d.carrier() && !d.inFrame());
        uint32_t x = 1, busy = 0, produced = 0;
        for (int i = 0; i < 1200 * 600; i++) {  // ten minutes of random bits
            x ^= x << 13; x ^= x >> 17; x ^= x << 5;
            if (d.feed((x >> 7) & 1)) {
                produced++;
                CHECK(ax25DecodeUi(d.frame(), d.frameLen(), b, out) != Ax25DecodeResult::Ok);
            }
            busy += d.carrier();
        }
        printf("  10 min of random bits: %u candidate frames, carrier asserted for %u bits\n", produced, busy);
        CHECK(busy < 1200);
    }

    // TWM1 validation.
    Twm1Frame g;
    CHECK(twm1Decode(info, n, g) == Twm1Result::Ok && g.id == f.id && g.len == 17);
    uint8_t m[TWM1_MAX_FRAME + 1];
    auto mutate = [&](size_t i, uint8_t v) { memcpy(m, info, n); m[i] = v; return twm1Decode(m, n, g); };
    CHECK(mutate(0, 'X') == Twm1Result::BadMagic);
    CHECK(mutate(2, 2) == Twm1Result::BadVersion);
    CHECK(mutate(3, 0x42) == Twm1Result::UnknownType && g.id == f.id);
    CHECK(mutate(13, 16) == Twm1Result::BadLength);
    CHECK(mutate(20, 0x00) == Twm1Result::BadPayload);
    CHECK(mutate(20, 0xFF) == Twm1Result::BadPayload);
    CHECK(twm1Decode(info, 13, g) == Twm1Result::BadLength);
    memcpy(m, info, n);
    memset(m + 4, 0, 8);
    CHECK(twm1Decode(m, n, g) == Twm1Result::BadId);
    Twm1Frame ack;
    ack.type = Twm1Type::RadioAck;
    ack.id = 0x1122334455667788ULL;
    ack.len = 1;
    const size_t an = twm1Encode(ack, m, sizeof(m));
    const size_t al = ax25EncodeUi(addr("VU2ABC"), addr("VU2XYZ"), m, an, frame, sizeof(frame));
    CHECK(hex(frame, al) == "acaa64828486e0acaa64b0b2b46103f0545701021122334455667788000100618e");

    // Status TLVs.
    StatusInfo s, t;
    strcpy(s.callsign, "VU2XYZ-15");
    s.batteryMv = 3987;
    s.uptimeSeconds = 0x01020304;
    strcpy(s.firmwareVersion, "0.1.0");
    s.radioState = RadioState::RxIdle;
    uint8_t tlv[96];
    size_t tl = statusEncode(s, tlv, sizeof(tlv));
    CHECK(tl > 0 && statusDecode(tlv, tl, t));
    CHECK(!strcmp(t.callsign, "VU2XYZ-15") && t.batteryMv == 3987 && !t.hasBatteryPct &&
          t.uptimeSeconds == 0x01020304 && t.radioState == RadioState::RxIdle);
    for (size_t i = 0; i < tl; i++) CHECK(!statusDecode(tlv, i, t));
    tlv[tl] = 0x7F; tlv[tl + 1] = 0;  // unknown empty TLV is ignored
    CHECK(statusDecode(tlv, tl + 2, t));

    // Text rules.
    auto text = [](const char* c, size_t l) { return isValidMessageText((const uint8_t*)c, l, 96); };
    CHECK(text("a\n\tb", 4) && text("\xE0\xA4\xA8", 3) && text("\xF0\x9F\x93\xA1", 4));
    CHECK(!text("", 0) && !text("\x01", 1) && !text("\xC0\x80", 2) && !text("\xED\xA0\x80", 3) && !text("\xF0\x9F\x93", 3));
    CHECK(text(std::string(96, 'x').c_str(), 96) && !text(std::string(97, 'x').c_str(), 97));

    // Transmission stays blocked until the configuration is complete and sane.
    NodeConfig c;
    CHECK(rfTxBlockReason(c) != nullptr);
    c.complete = true;
    strcpy(c.callsign, "VU2ABC");
    c.rfFreqHz = 145000000;
    CHECK(rfTxBlockReason(c) != nullptr);  // enable flag still off
    c.rfTxEnable = true;
    CHECK(rfTxBlockReason(c) == nullptr);
    auto with = [&](uint32_t hz) { NodeConfig d = c; d.rfFreqHz = hz; return rfTxBlockReason(d); };
    CHECK(with(0) && with(143987500) && with(146012500) && with(156800000) && with(145001000) && !with(145012500));
    NodeConfig d = c;
    d.ssid = 16;
    CHECK(rfTxBlockReason(d) != nullptr);
    d.ssid = 15;
    CHECK(rfTxBlockReason(d) == nullptr);
    strcpy(d.callsign, "NOCALL");
    CHECK(rfTxBlockReason(d) != nullptr);
}
