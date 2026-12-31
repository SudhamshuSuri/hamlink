#include "delivery_manager.h"

#include <string.h>

#include "../common/utf8.h"

namespace twrm {

uint32_t DeliveryManager::random(uint32_t lo, uint32_t hi) {
    // xorshift32: only used to desynchronise retries.
    rng_ ^= rng_ << 13;
    rng_ ^= rng_ >> 17;
    rng_ ^= rng_ << 5;
    return lo + rng_ % (hi - lo + 1);
}

bool DeliveryManager::isOutstanding(uint64_t id) const {
    if (phase_ != Phase::Idle && active_.packet.frame.id == id) return true;
    for (size_t i = 0; i < queue_.size(); i++) {
        if (queue_[i].frame.id == id) return true;
    }
    for (size_t i = 0; i < late_.size(); i++) {
        if (late_[i].id == id) return true;
    }
    return false;
}

SubmitResult DeliveryManager::enqueue(const Packet& p) {
    if (p.frame.id == 0) return SubmitResult::Invalid;
    if (!txEnabled_) return SubmitResult::TxDisabled;
    if (isOutstanding(p.frame.id)) return SubmitResult::AlreadyKnown;
    return queue_.push(p) ? SubmitResult::Accepted : SubmitResult::QueueFull;
}

SubmitResult DeliveryManager::submitText(const Ax25Address& to, uint64_t id, const uint8_t* text, size_t len) {
    if (!isValidMessageText(text, len, MAX_TEXT_BYTES)) return SubmitResult::Invalid;
    Packet p;
    p.to = to;
    p.frame.type = Twm1Type::TextMessage;
    p.frame.id = id;
    p.frame.len = (uint8_t)len;
    memcpy(p.frame.payload, text, len);
    const SubmitResult r = enqueue(p);
    if (r == SubmitResult::Accepted) listener_.onMessageState(id, MessageState::Queued, nullptr);
    if (r == SubmitResult::TxDisabled) finishText(id, MessageState::Failed, "RF_TX_DISABLED");
    return r;
}

SubmitResult DeliveryManager::submitStatusRequest(const Ax25Address& to, uint64_t id) {
    if (ax25IsBroadcast(to)) return SubmitResult::Invalid;  // everybody would answer at once
    Packet p;
    p.to = to;
    p.frame.type = Twm1Type::StatusRequest;
    p.frame.id = id;
    const SubmitResult r = enqueue(p);
    if (r == SubmitResult::TxDisabled) listener_.onMessageState(id, MessageState::Failed, "RF_TX_DISABLED");
    if (r == SubmitResult::QueueFull) listener_.onMessageState(id, MessageState::Failed, "QUEUE_FULL");
    return r;
}

SubmitResult DeliveryManager::submitPhoneReceipt(uint64_t id) {
    for (size_t i = 0; i < group_.size(); i++) {
        if (group_[i].key.id != id) continue;
        group_.removeAt(i);  // stays between node and phone, nothing is sent by radio
        return SubmitResult::Accepted;
    }
    for (size_t i = 0; i < incoming_.size(); i++) {
        if (incoming_[i].key.id != id) continue;
        // Keep the message pending if the receipt cannot be queued: it is
        // replayed on the next subscription and the phone confirms it again.
        if (!queueControl(incoming_[i].key.station, Twm1Type::PhoneDeliveryReceipt, id)) return SubmitResult::QueueFull;
        incoming_.removeAt(i);
        return SubmitResult::Accepted;
    }
    return SubmitResult::AlreadyKnown;
}

MessageState DeliveryManager::activeState() const {
    switch (phase_) {
        case Phase::AwaitPhone: return MessageState::AwaitingPhone;
        case Phase::Ready: return active_.attempts == 0 ? MessageState::Queued : MessageState::Transmitting;
        default: return MessageState::Transmitting;
    }
}

void DeliveryManager::replay() {
    for (size_t i = 0; i < group_.size(); i++) {
        listener_.onIncomingText(group_[i].key.station, true, group_[i].key.id, group_[i].data, group_[i].len);
    }
    for (size_t i = 0; i < incoming_.size(); i++) {
        listener_.onIncomingText(incoming_[i].key.station, false, incoming_[i].key.id, incoming_[i].data,
                                 incoming_[i].len);
    }
    for (size_t i = 0; i < terminal_.size(); i++) {
        listener_.onMessageState(terminal_[i].id, terminal_[i].state, terminal_[i].detail);
    }
    for (size_t i = 0; i < late_.size(); i++) {
        listener_.onMessageState(late_[i].id, MessageState::AwaitingPhone, nullptr);
    }
    if (activeText()) listener_.onMessageState(active_.packet.frame.id, activeState(), nullptr);
    for (size_t i = 0; i < queue_.size(); i++) {
        if (queue_[i].frame.type == Twm1Type::TextMessage) {
            listener_.onMessageState(queue_[i].frame.id, MessageState::Queued, nullptr);
        }
    }
}

bool DeliveryManager::queueControl(const Ax25Address& to, Twm1Type type, uint64_t id, const uint8_t* payload,
                                   size_t len) {
    if (!txEnabled_) return false;
    for (size_t i = 0; i < control_.size(); i++) {
        const Packet& c = control_[i];
        if (c.frame.type == type && c.frame.id == id && ax25AddressEquals(c.to, to)) return true;
    }
    Packet p;
    p.to = to;
    p.frame.type = type;
    p.frame.id = id;
    p.frame.len = (uint8_t)len;
    if (len > 0) memcpy(p.frame.payload, payload, len);
    return control_.push(p);
}

void DeliveryManager::yieldChannel(uint32_t now) {
    yield_ = true;
    yieldUntil_ = now + ACCESS_WAIT_MS + ACCESS_SLOT_MS * random(0, ACCESS_SLOTS - 1);
}

void DeliveryManager::finishText(uint64_t id, MessageState state, const char* detail) {
    Terminal t;
    t.id = id;
    t.state = state;
    t.detail = detail;
    terminal_.pushEvict(t);
    listener_.onMessageState(id, state, detail);
}

void DeliveryManager::failActive(const char* detail) {
    const uint64_t id = active_.packet.frame.id;
    const bool text = activeText();
    phase_ = Phase::Idle;
    if (text) finishText(id, MessageState::Failed, detail);
    else listener_.onMessageState(id, MessageState::Failed, detail);
}

// ---------------------------------------------------------------------------
// Reception
// ---------------------------------------------------------------------------
void DeliveryManager::onFrame(const Ax25Address& from, bool toEverybody, const Twm1Frame& f, uint32_t now) {
    quiet_ = true;
    quietUntil_ = now + TURNAROUND_MS;
    yieldChannel(now);
    if (toEverybody) {
        // Answers or requests to everybody would make all stations transmit at once.
        if (f.type == Twm1Type::TextMessage) handleText(from, true, f);
        return;
    }
    switch (f.type) {
        case Twm1Type::TextMessage:
            handleText(from, false, f);
            break;
        case Twm1Type::RadioAck:
            handleAck(from, f, now);
            break;
        case Twm1Type::PhoneDeliveryReceipt:
            handleReceipt(from, f);
            break;
        case Twm1Type::StatusRequest: {
            // A repeated request means the other station heard neither the ACK
            // nor the response, so both are sent again.
            StatusInfo s;
            listener_.fillLocalStatus(s);
            uint8_t tlv[TWM1_MAX_PAYLOAD];
            const size_t n = statusEncode(s, tlv, sizeof(tlv));
            const uint8_t accepted = TWM1_ACK_ACCEPTED;
            if (n > 0 && queueControl(from, Twm1Type::RadioAck, f.id, &accepted, 1)) {
                queueControl(from, Twm1Type::StatusResponse, f.id, tlv, n);
            }
            break;
        }
        case Twm1Type::StatusResponse:
            handleStatusResponse(from, f);
            break;
        case Twm1Type::ProtocolError:
            // Only errors that make a retry pointless end the exchange.
            if (activeIs(from, f.id) && f.payload[0] >= 1 && f.payload[0] <= 3) failActive("PEER_REJECTED");
            break;
    }
}

void DeliveryManager::onOverheard(uint32_t now) {
    quiet_ = true;
    quietUntil_ = now + ACCESS_WAIT_MS;
    yieldChannel(now);
}

void DeliveryManager::handleText(const Ax25Address& from, bool toEverybody, const Twm1Frame& f) {
    const uint8_t accepted = TWM1_ACK_ACCEPTED;
    for (size_t i = 0; i < seen_.size(); i++) {
        if (!seen_[i].is(from, f.id)) continue;
        if (toEverybody) return;
        // Duplicate: acknowledge again, never deliver twice. If the phone has
        // confirmed it already, the receipt may have been lost with the ACK.
        queueControl(from, Twm1Type::RadioAck, f.id, &accepted, 1);
        bool pending = false;
        for (size_t k = 0; k < incoming_.size(); k++) pending |= incoming_[k].key.is(from, f.id);
        if (!pending) queueControl(from, Twm1Type::PhoneDeliveryReceipt, f.id);
        return;
    }
    if (!toEverybody) {
        // Back-pressure: without room for the message or its ACK stay silent and
        // let the sender retry.
        if (incoming_.full()) return;
        if (txEnabled_ && !queueControl(from, Twm1Type::RadioAck, f.id, &accepted, 1)) return;
    }
    Text t;
    t.key.station = from;
    t.key.id = f.id;
    t.len = f.len;
    memcpy(t.data, f.payload, f.len);
    seen_.pushEvict(t.key);
    // Nobody repeats a message to everybody, so the newest ones are kept. They
    // have their own queue and never take room from messages to this station.
    if (toEverybody) group_.pushEvict(t);
    else incoming_.push(t);
    listener_.onIncomingText(from, toEverybody, f.id, t.data, t.len);
}

void DeliveryManager::handleAck(const Ax25Address& from, const Twm1Frame& f, uint32_t now) {
    if (!activeIs(from, f.id)) return;
    // Ready with attempts > 0 is the retry back-off: a slow ACK still counts.
    if (phase_ != Phase::WaitAck && !(phase_ == Phase::Ready && active_.attempts > 0)) return;
    deadline_ = now + AWAITING_PHONE_GRACE_MS;
    if (activeText()) {
        phase_ = Phase::AwaitPhone;
        listener_.onMessageState(f.id, MessageState::RfReceived, nullptr);
        listener_.onMessageState(f.id, MessageState::AwaitingPhone, nullptr);
    } else {
        phase_ = Phase::AwaitStatus;
    }
}

void DeliveryManager::handleReceipt(const Ax25Address& from, const Twm1Frame& f) {
    // A receipt also proves radio reception, so it is accepted before the ACK.
    if (activeText() && active_.attempts > 0 && activeIs(from, f.id)) {
        phase_ = Phase::Idle;
        finishText(f.id, MessageState::Delivered, nullptr);
        return;
    }
    for (size_t i = 0; i < late_.size(); i++) {
        if (!late_[i].is(from, f.id)) continue;
        late_.removeAt(i);
        finishText(f.id, MessageState::Delivered, nullptr);
        return;
    }
}

void DeliveryManager::handleStatusResponse(const Ax25Address& from, const Twm1Frame& f) {
    if (activeIs(from, f.id) && active_.packet.frame.type == Twm1Type::StatusRequest) phase_ = Phase::Idle;
    for (size_t i = 0; i < forwarded_.size(); i++) {
        if (forwarded_[i].is(from, f.id)) return;
    }
    StatusInfo s;
    if (!statusDecode(f.payload, f.len, s)) return;
    Key k;
    k.station = from;
    k.id = f.id;
    forwarded_.pushEvict(k);
    listener_.onPeerStatus(from, f.id, s);
}

void DeliveryManager::onUndecodable(const Ax25Address& from, Twm1Result why, uint64_t id, uint32_t now) {
    quiet_ = true;
    quietUntil_ = now + TURNAROUND_MS;
    yieldChannel(now);
    uint8_t code;
    switch (why) {
        case Twm1Result::BadVersion: code = (uint8_t)ProtocolErrorCode::UnsupportedVersion; break;
        case Twm1Result::UnknownType: code = (uint8_t)ProtocolErrorCode::UnknownType; break;
        case Twm1Result::BadPayload: code = (uint8_t)ProtocolErrorCode::MalformedPayload; break;
        default: return;
    }
    if (id == 0) return;  // nothing the sender could correlate
    if (protocolErrorSent_ && !reached(now, protocolErrorAt_ + PROTOCOL_ERROR_MIN_INTERVAL_MS)) return;
    if (queueControl(from, Twm1Type::ProtocolError, id, &code, 1)) {
        protocolErrorSent_ = true;
        protocolErrorAt_ = now;
    }
}

// ---------------------------------------------------------------------------
// Transmission
// ---------------------------------------------------------------------------
bool DeliveryManager::nextTx(uint32_t now, bool channelBusy, Ax25Address& to, Twm1Frame& out) {
    if (txBusy_ || !txEnabled_ || channelBusy) return false;
    if (quiet_) {
        if (!reached(now, quietUntil_)) return false;
        quiet_ = false;
    }
    if (yield_ && reached(now, yieldUntil_)) yield_ = false;
    for (size_t i = 0; i < control_.size(); i++) {
        if (yield_ && control_[i].frame.type != Twm1Type::RadioAck) continue;
        to = control_[i].to;
        out = control_[i].frame;
        control_.removeAt(i);
        txBusy_ = true;
        txIsControl_ = true;
        return true;
    }
    if (yield_) return false;
    if (phase_ == Phase::Idle && !queue_.empty()) {
        active_.packet = queue_[0];
        active_.attempts = 0;
        queue_.removeAt(0);
        phase_ = Phase::Ready;
        deadline_ = now;
    }
    if (phase_ != Phase::Ready || !reached(now, deadline_)) return false;
    to = active_.packet.to;
    out = active_.packet.frame;
    active_.attempts++;
    phase_ = Phase::OnAir;
    txBusy_ = true;
    txIsControl_ = false;
    if (activeText()) listener_.onMessageState(out.id, MessageState::Transmitting, nullptr);
    return true;
}

void DeliveryManager::onTxDone(bool ok, uint32_t now) {
    if (!txBusy_) return;
    txBusy_ = false;
    if (txIsControl_) {
        // The peer could not answer while we were transmitting.
        if (phase_ == Phase::WaitAck) deadline_ = now + ACK_TIMEOUT_MS;
        return;
    }
    if (!ok) {
        failActive("RF_TX_ERROR");
        return;
    }
    // Give the addressee time to answer and other stations a turn.
    yieldChannel(now);
    if (ax25IsBroadcast(active_.packet.to)) {
        phase_ = Phase::Idle;
        finishText(active_.packet.frame.id, MessageState::Sent, nullptr);
        return;
    }
    phase_ = Phase::WaitAck;
    deadline_ = now + ACK_TIMEOUT_MS;
}

void DeliveryManager::tick(uint32_t now, bool channelBusy) {
    if (txBusy_) return;
    if (channelWasBusy_ && !channelBusy) yieldChannel(now);
    channelWasBusy_ = channelBusy;
    if (phase_ == Phase::WaitAck) {
        // Never give up while a frame (possibly the ACK) is still arriving.
        if (channelBusy || !reached(now, deadline_)) return;
        if (active_.attempts >= MAX_TX_ATTEMPTS) {
            failActive("NO_RADIO_ACK");
            return;
        }
        phase_ = Phase::Ready;
        deadline_ = now + random(RETRY_BACKOFF_MIN_MS, RETRY_BACKOFF_MAX_MS);
    } else if (phase_ == Phase::AwaitPhone && reached(now, deadline_)) {
        // Free the slot for the next message; a late receipt is still honoured.
        Key k;
        k.station = active_.packet.to;
        k.id = active_.packet.frame.id;
        late_.pushEvict(k);
        phase_ = Phase::Idle;
    } else if (phase_ == Phase::AwaitStatus && reached(now, deadline_)) {
        phase_ = Phase::Idle;
    }
}

}  // namespace twrm
