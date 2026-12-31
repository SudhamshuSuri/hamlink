// BLE fragment codec (docs/BLE_PROTOCOL.md section 2). Pure C++, host-tested.
#pragma once

#include <stdint.h>
#include <stddef.h>

#include "../common/twr_config.h"

namespace twrm {

// Largest fragment payload for an ATT MTU (0 if the MTU is unusable).
size_t bleFragmentCapacity(uint16_t mtu);

// Number of fragments needed for an envelope, or 0 if it cannot be sent.
size_t bleFragmentCount(size_t envelopeLen, uint16_t mtu);

// Writes fragment `index` of the transfer into `out` (at least mtu - 3 bytes).
// Returns the fragment length or 0 on error.
size_t bleFragmentBuild(const uint8_t* envelope, size_t envelopeLen, uint16_t mtu, uint16_t transferId,
                        size_t index, uint8_t* out, size_t outCap);

class BleReassembler {
  public:
    enum class Result : uint8_t { InProgress, Complete, Error };

    void reset();
    // Feeds one received GATT value. On Complete, data()/size() hold the envelope
    // until the next feed() or reset().
    Result feed(const uint8_t* value, size_t len, uint16_t mtu, uint32_t nowMs);
    const uint8_t* data() const { return buf_; }
    size_t size() const { return total_; }

  private:
    Result fail();
    uint8_t buf_[BLE_MAX_ENVELOPE_BYTES] = {0};
    bool active_ = false;
    uint16_t transferId_ = 0;
    uint8_t count_ = 0;
    uint8_t nextIndex_ = 0;
    size_t total_ = 0;
    size_t received_ = 0;
    uint32_t startedMs_ = 0;
};

}  // namespace twrm
