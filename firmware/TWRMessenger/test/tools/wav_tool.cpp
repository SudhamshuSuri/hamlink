// Interoperability helper: writes / reads 19200 Hz mono 16-bit WAV files with
// the firmware's own modem so that they can be checked against another TNC.
//   wav_tool encode out.wav <count>
//   wav_tool decode in.wav
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <vector>

#include "../../src/common/afsk_modem.h"
#include "../../src/common/ax25.h"
#include "../../src/common/crc16.h"
#include "../../src/common/hdlc.h"
#include "../../src/common/twm1.h"

using namespace twrm;

static void put32(FILE* f, uint32_t v) { for (int i = 0; i < 4; i++) fputc((v >> (8 * i)) & 0xFF, f); }
static void put16(FILE* f, uint16_t v) { fputc(v & 0xFF, f); fputc(v >> 8, f); }

static int encode(const char* path, int count) {
    std::vector<int16_t> pcm(4800, 0);
    Ax25Address a, b;
    ax25ParseAddress("N0CALL", 6, 1, a);
    ax25ParseAddress("N0CALL", 6, 2, b);
    for (int k = 0; k < count; k++) {
        Twm1Frame t;
        t.type = Twm1Type::TextMessage;
        t.id = 0x0123456789ABCD00ull + (unsigned)k;
        t.len = (uint8_t)snprintf((char*)t.payload, sizeof(t.payload), "Interop frame %d ~~~~ %.*s", k, k % 60,
                                  "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789");
        uint8_t info[TWM1_MAX_FRAME], frame[AX25_MAX_FRAME];
        const size_t n = twm1Encode(t, info, sizeof(info));
        const size_t len = ax25EncodeUi(b, a, info, n, frame, sizeof(frame));
        static hdlc::TxBitStream bits;
        if (n == 0 || len == 0 || !bits.begin(frame, len)) return 1;
        AfskModulator mod;
        mod.reset(500);
        uint8_t bit;
        int16_t s[AfskModulator::SAMPLES_PER_SYMBOL];
        while (bits.nextBit(bit)) {
            mod.encodeSymbol(bit, s);
            pcm.insert(pcm.end(), s, s + AfskModulator::SAMPLES_PER_SYMBOL);
        }
        pcm.insert(pcm.end(), 4800, 0);
    }
    FILE* f = fopen(path, "wb");
    if (!f) return 1;
    const uint32_t bytes = (uint32_t)pcm.size() * 2;
    fwrite("RIFF", 1, 4, f); put32(f, 36 + bytes); fwrite("WAVEfmt ", 1, 8, f); put32(f, 16);
    put16(f, 1); put16(f, 1); put32(f, 19200); put32(f, 38400); put16(f, 2); put16(f, 16);
    fwrite("data", 1, 4, f); put32(f, bytes); fwrite(pcm.data(), 2, pcm.size(), f);
    fclose(f);
    printf("wrote %d frames\n", count);
    return 0;
}

static int decode(const char* path) {
    FILE* f = fopen(path, "rb");
    if (!f) return 1;
    uint8_t h[44];
    if (fread(h, 1, 44, f) != 44 || memcmp(h, "RIFF", 4) || h[22] != 1 || (h[24] | h[25] << 8) != 19200 || h[34] != 16) {
        fprintf(stderr, "need a 19200 Hz mono 16-bit WAV with a plain header\n");
        fclose(f);
        return 1;
    }
    static AfskDemodulator dem;
    static hdlc::Deframer deframer;
    int ok = 0, bad = 0;
    int16_t s;
    while (fread(&s, 2, 1, f) == 1) {
        uint8_t bit;
        if (!dem.processSample((float)s, bit) || !deframer.feed(bit)) continue;
        const uint8_t* p = deframer.frame();
        const size_t n = deframer.frameLen();
        if (n > 18 && crc16X25(p, n - 2) == (p[n - 2] | p[n - 1] << 8)) {
            if (ok < 3) printf("  %zu bytes: %.*s\n", n, (int)(n - 18), (const char*)p + 16);
            ok++;
        } else {
            bad++;
        }
    }
    fclose(f);
    printf("%d frames with valid FCS, %d without\n", ok, bad);
    return 0;
}

int main(int argc, char** argv) {
    if (argc == 4 && !strcmp(argv[1], "encode")) return encode(argv[2], atoi(argv[3]));
    if (argc == 3 && !strcmp(argv[1], "decode")) return decode(argv[2]);
    fprintf(stderr, "usage: wav_tool encode out.wav <count> | decode in.wav\n");
    return 2;
}
