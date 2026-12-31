// HDLC framing for AX.25: flags, zero-bit insertion, LSB-first bit order,
// transmitter bit stream generator and receiver deframer.
// See docs/RADIO_PROTOCOL.md sections 2.3 and 3.
#pragma once

#include <stdint.h>
#include <stddef.h>

#include "twr_config.h"

namespace twrm {
namespace hdlc {

// Worst-case bit-stream length for a 128-byte frame:
// 32 preamble flags (256) + 128*8 bits with worst-case stuffing (1229) +
// closing flag (8) + 4 tail flags (32) = 1525 bits. 1600 leaves margin.
constexpr size_t TX_BIT_BUFFER_SIZE = 1600;

// Generates the complete transmit bit sequence for one frame:
//   TX_PREAMBLE_FLAGS flags, stuffed (frame bytes incl. FCS), closing flag,
//   TX_TAIL_FLAGS extra flags.
class TxBitStream {
  public:
    // frameLen must be 1..128. Returns false if invalid.
    bool begin(const uint8_t* frame, size_t frameLen);
    // Writes the next bit; returns false when the stream is exhausted.
    bool nextBit(uint8_t& bit);
    void reset();
    uint32_t totalBits() const { return len_; }
    uint32_t bitsRemaining() const { return len_ - pos_; }

  private:
    void emitFlag();
    void emitBit(uint8_t bit);
    uint8_t bits_[TX_BIT_BUFFER_SIZE] = {0};
    uint32_t len_ = 0;
    uint32_t pos_ = 0;
};

// One-shot helper returning the number of bits written (0 on error).
size_t encodeBits(const uint8_t* frame, size_t frameLen, uint8_t* outBits, size_t maxBits);

// Packs a bit array LSB-first into bytes (used by tests / docs vectors).
// Returns the number of bytes written, or 0 if capacity is insufficient.
size_t packBitsLsb(const uint8_t* bits, size_t nBits, uint8_t* outBytes, size_t capBytes);

// Receiver: converts an NRZI-decoded, NRZ bit stream into validated-length
// candidate frames (18..128 bytes, still including the 2-byte FCS; FCS is
// checked by the caller / AX.25 layer). Implements the state machine from
// docs/RADIO_PROTOCOL.md section 2.3.
class Deframer {
  public:
    static constexpr size_t MIN_FRAME = AX25_MIN_FRAME;
    static constexpr size_t MAX_FRAME = AX25_MAX_FRAME;

    Deframer() { reset(); }
    void reset();

    // Feeds one bit. Returns true when a frame of length MIN_FRAME..MAX_FRAME
    // has just been completed; its bytes are available from frame()/frameLen().
    bool feed(uint8_t bit);

    const uint8_t* frame() const { return frame_; }
    size_t frameLen() const { return frameLen_; }
    uint32_t errorCount() const { return errors_; }
    uint32_t frameCount() const { return frames_; }
    bool inFrame() const { return inFrame_; }
    // Data carrier detect: true once DCD_FLAGS back-to-back flags were seen and
    // until the bit stream stops looking like HDLC. Random noise practically
    // never produces that pattern, so it is safe to use as "channel busy".
    static constexpr uint8_t DCD_FLAGS = 4;
    bool carrier() const { return carrier_; }

  private:
    void commitBit(uint8_t bit);

    uint16_t ones_ = 0;
    bool inFrame_ = false;
    uint8_t acc_ = 0;
    uint8_t nb_ = 0;
    bool pendingZero_ = false;
    bool carrier_ = false;
    uint8_t flagRun_ = 0;
    uint8_t buf_[MAX_FRAME] = {0};
    size_t curLen_ = 0;
    uint8_t frame_[MAX_FRAME] = {0};
    size_t frameLen_ = 0;
    uint32_t errors_ = 0;
    uint32_t frames_ = 0;
};

}  // namespace hdlc
}  // namespace twrm
