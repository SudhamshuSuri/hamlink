#include "hdlc.h"

#include <string.h>

namespace twrm {
namespace hdlc {

void TxBitStream::reset() {
    len_ = 0;
    pos_ = 0;
}

void TxBitStream::emitBit(uint8_t bit) {
    if (len_ < TX_BIT_BUFFER_SIZE) {
        bits_[len_++] = bit ? 1 : 0;
    }
}

void TxBitStream::emitFlag() {
    // 0x7E sent LSB first: 0 1 1 1 1 1 1 0
    for (uint8_t i = 0; i < 8; i++) {
        emitBit((uint8_t)((HDLC_FLAG >> i) & 0x01));
    }
}

bool TxBitStream::begin(const uint8_t* frame, size_t frameLen) {
    reset();
    if (frame == nullptr || frameLen == 0 || frameLen > AX25_MAX_FRAME) return false;

    for (uint8_t i = 0; i < TX_PREAMBLE_FLAGS; i++) emitFlag();

    // Frame body + FCS, LSB first, with zero-bit insertion after five 1s.
    uint8_t ones = 0;
    for (size_t b = 0; b < frameLen; b++) {
        uint8_t byte = frame[b];
        for (uint8_t i = 0; i < 8; i++) {
            uint8_t bit = (uint8_t)((byte >> i) & 0x01);
            emitBit(bit);
            if (bit) {
                ones++;
                if (ones == 5) {
                    emitBit(0);
                    ones = 0;
                }
            } else {
                ones = 0;
            }
        }
    }

    emitFlag();  // closing flag
    for (uint8_t i = 0; i < TX_TAIL_FLAGS; i++) emitFlag();
    return true;
}

bool TxBitStream::nextBit(uint8_t& bit) {
    if (pos_ >= len_) return false;
    bit = bits_[pos_++];
    return true;
}

size_t encodeBits(const uint8_t* frame, size_t frameLen, uint8_t* outBits, size_t maxBits) {
    if (outBits == nullptr) return 0;
    TxBitStream stream;
    if (!stream.begin(frame, frameLen)) return 0;
    if (stream.totalBits() > maxBits) return 0;
    for (uint32_t i = 0; i < stream.totalBits(); i++) {
        uint8_t bit = 0;
        stream.nextBit(bit);
        outBits[i] = bit;
    }
    return stream.totalBits();
}

size_t packBitsLsb(const uint8_t* bits, size_t nBits, uint8_t* outBytes, size_t capBytes) {
    if (bits == nullptr || outBytes == nullptr) return 0;
    const size_t need = (nBits + 7) / 8;
    if (need > capBytes) return 0;
    memset(outBytes, 0, need);
    for (size_t i = 0; i < nBits; i++) {
        if (bits[i]) outBytes[i / 8] |= (uint8_t)(1u << (i % 8));
    }
    return need;
}

void Deframer::reset() {
    ones_ = 0;
    inFrame_ = false;
    acc_ = 0;
    nb_ = 0;
    pendingZero_ = false;
    carrier_ = false;
    flagRun_ = 0;
    curLen_ = 0;
    frameLen_ = 0;
    errors_ = 0;
    frames_ = 0;
    memset(buf_, 0, sizeof(buf_));
    memset(frame_, 0, sizeof(frame_));
}

void Deframer::commitBit(uint8_t bit) {
    if (bit) acc_ |= (uint8_t)(1u << nb_);
    nb_++;
    if (nb_ == 8) {
        if (curLen_ < MAX_FRAME) {
            buf_[curLen_] = acc_;
        }
        // Saturate just above MAX_FRAME: anything larger is rejected at flag.
        if (curLen_ < MAX_FRAME + 1) curLen_++;
        if (curLen_ > MAX_FRAME) carrier_ = false;  // not a frame we could receive
        acc_ = 0;
        nb_ = 0;
    }
}

bool Deframer::feed(uint8_t bit) {
    if (bit) {
        if (ones_ < 1024) ones_++;
        if (ones_ == 7) {
            // Seven consecutive 1s abort the current frame (also the stuffing
            // pattern of an idle/abort sequence, not a flag).
            if (inFrame_ && (curLen_ > 0 || nb_ != 0)) errors_++;
            inFrame_ = false;
            pendingZero_ = false;
            carrier_ = false;
            flagRun_ = 0;
        }
        return false;
    }

    // bit == 0
    if (ones_ == 6) {
        // Flag: closing flag for the frame being received (if any) and opening
        // flag for the next one.
        bool produced = false;
        if (inFrame_ && nb_ == 0 && curLen_ == 0) {
            if (flagRun_ < DCD_FLAGS) flagRun_++;
            if (flagRun_ >= DCD_FLAGS) carrier_ = true;
        } else {
            flagRun_ = 0;
        }
        if (inFrame_) {
            if (nb_ != 0) {
                errors_++;
                carrier_ = false;
            } else if (curLen_ > 0) {
                if (curLen_ >= MIN_FRAME && curLen_ <= MAX_FRAME) {
                    memcpy(frame_, buf_, curLen_);
                    frameLen_ = curLen_;
                    frames_++;
                    produced = true;
                } else {
                    errors_++;
                    carrier_ = false;
                }
            }
        }
        inFrame_ = true;
        curLen_ = 0;
        acc_ = 0;
        nb_ = 0;
        pendingZero_ = false;
        ones_ = 0;
        return produced;
    }

    if (ones_ == 5) {
        // Stuffed zero: the preceding five ones plus the pending zero (if the
        // zero that started this run has not been committed yet) are data.
        if (inFrame_) {
            if (pendingZero_) commitBit(0);
            for (uint8_t i = 0; i < 5; i++) commitBit(1);
        }
        pendingZero_ = false;
        ones_ = 0;
        return false;
    }

    if (ones_ >= 7) {
        // Zero after an abort / idle run: not a flag, abort any frame.
        inFrame_ = false;
        pendingZero_ = false;
        ones_ = 0;
        return false;
    }

    // 0..4 ones followed by this zero: the earlier zero and these ones are
    // data; remember this zero until we know what follows it.
    if (inFrame_) {
        if (pendingZero_) commitBit(0);
        for (uint16_t i = 0; i < ones_; i++) commitBit(1);
    }
    pendingZero_ = true;
    ones_ = 0;
    return false;
}

}  // namespace hdlc
}  // namespace twrm
