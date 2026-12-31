// Delivery state machine. Messages to one station: stop-and-wait ACKs, bounded
// retries, duplicate suppression, delivery receipts and status requests.
// Messages to everybody: sent once, never acknowledged. Also decides when this
// station may use the shared channel
// (docs/RADIO_PROTOCOL.md section 6, docs/STATE_MACHINES.md).
//
// Pure C++ without clocks, tasks or I/O: the owner passes in the time and
// received frames and pulls frames to transmit. Not thread-safe; the firmware
// calls it from the router task only.
#pragma once

#include <stdint.h>

#include "../common/ax25.h"
#include "../common/twm1.h"
#include "../common/twr_config.h"
#include "message_queue.h"

namespace twrm {

class DeliveryListener {
  public:
    virtual ~DeliveryListener() {}
    virtual void onMessageState(uint64_t id, MessageState state, const char* detail) = 0;
    virtual void onIncomingText(const Ax25Address& from, bool toEverybody, uint64_t id, const uint8_t* text,
                                size_t len) = 0;
    virtual void onPeerStatus(const Ax25Address& from, uint64_t requestId, const StatusInfo& status) = 0;
    // Asked for live data whenever another station requests our status.
    virtual void fillLocalStatus(StatusInfo& out) = 0;
};

enum class SubmitResult : uint8_t { Accepted, AlreadyKnown, QueueFull, TxDisabled, Invalid };

class DeliveryManager {
  public:
    DeliveryManager(DeliveryListener& listener, uint32_t randomSeed) : listener_(listener), rng_(randomSeed | 1u) {}

    void setTxEnabled(bool enabled) { txEnabled_ = enabled; }

    // Phone commands. `to` is one station or ax25Broadcast().
    SubmitResult submitText(const Ax25Address& to, uint64_t id, const uint8_t* text, size_t len);
    SubmitResult submitStatusRequest(const Ax25Address& to, uint64_t id);
    SubmitResult submitPhoneReceipt(uint64_t id);
    // Re-announces everything the phone may have missed (after it subscribes).
    void replay();

    // Radio side. `now` for onFrame is the time the frame ended.
    void onFrame(const Ax25Address& from, bool toEverybody, const Twm1Frame& frame, uint32_t now);
    // A frame for this station whose content is not understood.
    void onUndecodable(const Ax25Address& from, Twm1Result why, uint64_t id, uint32_t now);
    // Any frame that is not for this station: keep quiet, somebody may owe an ACK.
    void onOverheard(uint32_t now);
    // Returns true and fills `out` if a frame should be transmitted now. The
    // owner must report the end of that transmission with onTxDone().
    bool nextTx(uint32_t now, bool channelBusy, Ax25Address& to, Twm1Frame& out);
    void onTxDone(bool ok, uint32_t now);
    void tick(uint32_t now, bool channelBusy);

    bool waitingForAck() const { return phase_ == Phase::WaitAck; }
    bool txPending() const { return phase_ == Phase::Ready || !queue_.empty() || !control_.empty(); }
    size_t pendingIncoming() const { return incoming_.size() + group_.size(); }

  private:
    enum class Phase : uint8_t { Idle, Ready, OnAir, WaitAck, AwaitPhone, AwaitStatus };
    struct Packet {
        Ax25Address to;
        Twm1Frame frame;
    };
    struct Key {
        Ax25Address station;
        uint64_t id = 0;
        bool is(const Ax25Address& s, uint64_t i) const { return id == i && ax25AddressEquals(station, s); }
    };
    struct Text {
        Key key;
        uint8_t len = 0;
        uint8_t data[MAX_TEXT_BYTES] = {0};
    };
    struct Outgoing {
        Packet packet;
        uint8_t attempts = 0;
    };
    struct Terminal {
        uint64_t id = 0;
        MessageState state = MessageState::Failed;
        const char* detail = nullptr;  // string literals only
    };

    static bool reached(uint32_t now, uint32_t deadline) { return (int32_t)(now - deadline) >= 0; }
    uint32_t random(uint32_t lo, uint32_t hi);
    bool activeText() const { return phase_ != Phase::Idle && active_.packet.frame.type == Twm1Type::TextMessage; }
    bool activeIs(const Ax25Address& station, uint64_t id) const {
        return phase_ != Phase::Idle && active_.packet.frame.id == id && ax25AddressEquals(active_.packet.to, station);
    }
    bool isOutstanding(uint64_t id) const;
    SubmitResult enqueue(const Packet& p);
    bool queueControl(const Ax25Address& to, Twm1Type type, uint64_t id, const uint8_t* payload = nullptr,
                      size_t len = 0);
    void yieldChannel(uint32_t now);
    void finishText(uint64_t id, MessageState state, const char* detail);
    void failActive(const char* detail);
    MessageState activeState() const;
    void handleText(const Ax25Address& from, bool toEverybody, const Twm1Frame& f);
    void handleAck(const Ax25Address& from, const Twm1Frame& f, uint32_t now);
    void handleReceipt(const Ax25Address& from, const Twm1Frame& f);
    void handleStatusResponse(const Ax25Address& from, const Twm1Frame& f);

    DeliveryListener& listener_;
    uint32_t rng_;
    bool txEnabled_ = false;

    BoundedQueue<Packet, CONTROL_QUEUE_CAPACITY> control_;
    BoundedQueue<Packet, OUTGOING_QUEUE_CAPACITY> queue_;
    Outgoing active_;
    Phase phase_ = Phase::Idle;
    uint32_t deadline_ = 0;
    bool txBusy_ = false;
    bool txIsControl_ = false;
    // Two waiting times: quiet_ holds back everything, yield_ everything but ACKs.
    bool quiet_ = false;
    uint32_t quietUntil_ = 0;
    bool yield_ = false;
    uint32_t yieldUntil_ = 0;
    bool channelWasBusy_ = false;

    BoundedQueue<Key, PENDING_OUTGOING_CAPACITY> late_;  // texts still awaiting a phone receipt
    BoundedQueue<Terminal, RECENT_TERMINAL_CAPACITY> terminal_;
    BoundedQueue<Text, INCOMING_QUEUE_CAPACITY> incoming_;  // to this station, not yet confirmed by the phone
    BoundedQueue<Text, GROUP_QUEUE_CAPACITY> group_;        // to everybody, not yet confirmed by the phone
    BoundedQueue<Key, RX_DEDUPE_CAPACITY> seen_;            // text messages
    BoundedQueue<Key, FORWARDED_RESPONSE_CAPACITY> forwarded_;
    bool protocolErrorSent_ = false;
    uint32_t protocolErrorAt_ = 0;
};

}  // namespace twrm
