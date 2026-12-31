#include "ble_fragment.h"

#include <string.h>

namespace twrm {

static constexpr size_t ATT_HEADER = 3;

size_t bleFragmentCapacity(uint16_t mtu) {
    if (mtu <= ATT_HEADER + BLE_FRAGMENT_HEADER_LEN) return 0;
    return mtu - ATT_HEADER - BLE_FRAGMENT_HEADER_LEN;
}

size_t bleFragmentCount(size_t envelopeLen, uint16_t mtu) {
    const size_t cap = bleFragmentCapacity(mtu);
    if (cap == 0 || envelopeLen == 0 || envelopeLen > BLE_MAX_ENVELOPE_BYTES) return 0;
    const size_t n = (envelopeLen + cap - 1) / cap;
    return n <= 255 ? n : 0;
}

size_t bleFragmentBuild(const uint8_t* envelope, size_t envelopeLen, uint16_t mtu, uint16_t transferId,
                        size_t index, uint8_t* out, size_t outCap) {
    const size_t count = bleFragmentCount(envelopeLen, mtu);
    if (envelope == nullptr || out == nullptr || index >= count) return 0;
    const size_t cap = bleFragmentCapacity(mtu);
    const size_t offset = index * cap;
    const size_t n = envelopeLen - offset < cap ? envelopeLen - offset : cap;
    if (BLE_FRAGMENT_HEADER_LEN + n > outCap) return 0;
    out[0] = BLE_MAGIC_0;
    out[1] = BLE_MAGIC_1;
    out[2] = BLE_PROTOCOL_VERSION;
    out[3] = (uint8_t)(transferId >> 8);
    out[4] = (uint8_t)transferId;
    out[5] = (uint8_t)index;
    out[6] = (uint8_t)count;
    out[7] = (uint8_t)(envelopeLen >> 8);
    out[8] = (uint8_t)envelopeLen;
    memcpy(out + BLE_FRAGMENT_HEADER_LEN, envelope + offset, n);
    return BLE_FRAGMENT_HEADER_LEN + n;
}

void BleReassembler::reset() {
    active_ = false;
    received_ = 0;
    nextIndex_ = 0;
}

BleReassembler::Result BleReassembler::fail() {
    reset();
    return Result::Error;
}

BleReassembler::Result BleReassembler::feed(const uint8_t* v, size_t len, uint16_t mtu, uint32_t nowMs) {
    if (v == nullptr || len <= BLE_FRAGMENT_HEADER_LEN || len + ATT_HEADER > mtu) return fail();
    if (v[0] != BLE_MAGIC_0 || v[1] != BLE_MAGIC_1 || v[2] != BLE_PROTOCOL_VERSION) return fail();
    const uint16_t transferId = (uint16_t)((v[3] << 8) | v[4]);
    const uint8_t index = v[5];
    const uint8_t count = v[6];
    const size_t total = ((size_t)v[7] << 8) | v[8];
    const size_t n = len - BLE_FRAGMENT_HEADER_LEN;
    if (count == 0 || index >= count || total == 0 || total > BLE_MAX_ENVELOPE_BYTES) return fail();

    if (index == 0) {
        active_ = true;
        transferId_ = transferId;
        count_ = count;
        total_ = total;
        received_ = 0;
        nextIndex_ = 0;
        startedMs_ = nowMs;
    } else if (!active_ || transferId != transferId_ || count != count_ || total != total_ ||
               index != nextIndex_ || nowMs - startedMs_ > BLE_REASSEMBLY_TIMEOUT_MS) {
        return fail();
    }
    if (received_ + n > total_) return fail();
    memcpy(buf_ + received_, v + BLE_FRAGMENT_HEADER_LEN, n);
    received_ += n;
    nextIndex_++;
    if (nextIndex_ < count_) return Result::InProgress;
    if (received_ != total_) return fail();
    active_ = false;
    return Result::Complete;
}

}  // namespace twrm
