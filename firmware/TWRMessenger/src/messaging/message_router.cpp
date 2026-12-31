#include "message_router.h"

#include <Arduino.h>
#include <esp_random.h>

#include "../ble/ble_protocol.h"
#include "../ble/ble_service.h"
#include "../board/settings.h"
#include "../common/ax25.h"
#include "../common/config_check.h"
#include "../common/crc16.h"
#include "../common/log.h"
#include "../common/twm1.h"
#include "../common/utf8.h"
#include "../radio/radio_task.h"
#include "../status/device_status.h"
#include "delivery_manager.h"

namespace twrm {

namespace {

enum class EventKind : uint8_t { Envelope, FragmentError, Subscribed, RadioFrame, TxDone, TestMessage, ConfigResult };
struct Event {
    EventKind kind;
    bool ok;
    const char* literal;  // ConfigResult
    uint16_t len;
    uint32_t at;
    uint8_t data[BLE_MAX_ENVELOPE_BYTES];
};

constexpr size_t EVENT_QUEUE_LENGTH = 12;
constexpr uint32_t STATUS_MIN_INTERVAL_MS = 1000;
constexpr uint32_t STATUS_REFRESH_MS = 10000;  // BLE only, never over RF
constexpr uint32_t FRAGMENT_ERROR_INTERVAL_MS = 1000;

QueueHandle_t s_queue = nullptr;
Ax25Address s_local;
bool s_radioOk = false;
NodeConfig s_cfg;
const char* s_txBlocked = nullptr;
char s_json[BLE_MAX_ENVELOPE_BYTES + 1];

// The phone gets nothing before NODE_READY; replay() covers what it missed.
bool s_phoneReady = false;
bool s_readyPending = false;
uint32_t s_readyAt = 0;

void post(const Event& e, const char* what) {
    if (s_queue == nullptr || xQueueSend(s_queue, &e, 0) != pdTRUE) logLine("ROUTER: queue full, dropped %s", what);
}

void send(size_t len) {
    if (s_phoneReady && len > 0 && !bleSendEvent(s_json, len)) logLine("BLE: event not delivered");
}

struct Listener : DeliveryListener {
    void onMessageState(uint64_t id, MessageState state, const char* detail) override {
        char hex[17];
        formatId(id, hex);
        logLine("MSG %s %s%s%s", hex, messageStateName(state), detail ? " " : "", detail ? detail : "");
        switch (state) {
            case MessageState::Transmitting: statusSetLastEvent("MSG TX"); break;
            case MessageState::Delivered: statusSetLastEvent("DELIVERED"); break;
            case MessageState::Sent: statusSetLastEvent("SENT TO ALL"); break;
            case MessageState::Failed: statusSetLastEvent("TX FAILED"); break;
            default: break;
        }
        send(buildMessageState(s_json, sizeof(s_json), id, state, detail));
    }
    void onIncomingText(const Ax25Address& from, bool toEverybody, uint64_t id, const uint8_t* text,
                        size_t len) override {
        statusSetLastEvent(toEverybody ? "MSG RX (ALL)" : "MSG RX");
        const Ax25Address to = toEverybody ? ax25Broadcast() : s_local;
        send(buildIncomingText(s_json, sizeof(s_json), id, from, to, text, len));
    }
    void onPeerStatus(const Ax25Address& from, uint64_t id, const StatusInfo& status) override {
        statusSetLastEvent("STATUS RX");
        send(buildPeerStatus(s_json, sizeof(s_json), id, from, status));
    }
    void fillLocalStatus(StatusInfo& out) override {
        out = statusSnapshot().info;
        // Tell the other station the node's resting state, not "busy answering you".
        out.radioState = s_radioOk ? RadioState::RxIdle : RadioState::Error;
    }
};

Listener s_listener;
DeliveryManager* s_dm = nullptr;

void sendError(const char* code, const char* message) {
    logLine("BLE: -> ERROR %s", code);
    send(buildError(s_json, sizeof(s_json), code, message));
}

void sendLocalStatus() { send(buildLocalStatus(s_json, sizeof(s_json), statusSnapshot())); }

void handleSubmit(SubmitResult r) {
    if (r == SubmitResult::QueueFull) sendError("QUEUE_FULL", "Outgoing queue full");
    if (r == SubmitResult::Invalid) sendError("INVALID_MESSAGE", "Message rejected");
}

void sendConfigResult(const char* result, const char* detail = nullptr) {
    logLine("CONFIG: %s%s%s", result, detail ? ", " : "", detail ? detail : "");
    send(buildConfigResult(s_json, sizeof(s_json), result, detail));
}

void handleSetConfig(const NodeConfig& proposed) {
    const char* problem = settingsProblem(proposed);
    if (problem != nullptr) sendConfigResult("INVALID", problem);
    else if (settingsPropose(proposed)) sendConfigResult("PRESS_BUTTON");
    else sendConfigResult("BUSY", "Another change is waiting for the button");
}

void announceReady() {
    s_readyPending = false;
    s_phoneReady = true;
    logLine("BLE: phone ready");
    const LocalStatus s = statusSnapshot();
    send(buildNodeReady(s_json, sizeof(s_json), "NODE_READY", s.info.callsign, s_local.ssid, bleName()));
    sendLocalStatus();
    s_dm->replay();
}

void handleEnvelope(const Event& e) {
    // A phone that sends commands has finished its setup. Without this, answers
    // to commands sent within the settle time would be lost.
    if (s_readyPending && bleSubscribed()) announceReady();
    PhoneCommand c;
    switch (parsePhoneCommand(e.data, e.len, c)) {
        case CommandResult::InvalidCommand: sendError("INVALID_COMMAND", "Unknown command"); return;
        case CommandResult::InvalidMessage: sendError("INVALID_MESSAGE", "Malformed command"); return;
        case CommandResult::Ok: break;
    }
    const bool addressed = c.type == CommandType::SendText || c.type == CommandType::RequestPeerStatus;
    if (addressed && ax25AddressEquals(c.to, s_local)) {
        sendError("INVALID_MESSAGE", "That is this station");
        return;
    }
    switch (c.type) {
        case CommandType::SendText: handleSubmit(s_dm->submitText(c.to, c.id, c.text, c.textLen)); break;
        case CommandType::PhoneDeliveryReceipt: s_dm->submitPhoneReceipt(c.id); break;
        case CommandType::RequestPeerStatus: s_dm->submitStatusRequest(c.to, c.id); break;
        case CommandType::RequestLocalStatus: sendLocalStatus(); break;
        case CommandType::GetConfig:
            send(buildConfig(s_json, sizeof(s_json), "CONFIG", s_cfg, settingsSource(), s_txBlocked));
            break;
        case CommandType::SetConfig: handleSetConfig(c.config); break;
    }
}

const char* twm1TypeName(Twm1Type t) {
    switch (t) {
        case Twm1Type::TextMessage: return "TEXT_MESSAGE";
        case Twm1Type::RadioAck: return "RADIO_ACK";
        case Twm1Type::PhoneDeliveryReceipt: return "PHONE_DELIVERY_RECEIPT";
        case Twm1Type::StatusRequest: return "STATUS_REQUEST";
        case Twm1Type::StatusResponse: return "STATUS_RESPONSE";
        case Twm1Type::ProtocolError: return "PROTOCOL_ERROR";
    }
    return "?";
}

void handleRadioFrame(const Event& e) {
    Ax25FrameInfo info;
    const Ax25DecodeResult ax = ax25DecodeUi(e.data, e.len, s_local, info);
    if (ax != Ax25DecodeResult::Ok) {
        logLine("RF RX: %u bytes, FCS ok, ignored: %s", e.len, ax25DecodeResultName(ax));
        // Two boards with one address confuse everybody: tell the operator.
        if (ax == Ax25DecodeResult::OwnAddress) statusSetLastEvent("CALLSIGN IN USE!");
        s_dm->onOverheard(e.at);
        return;
    }
    Twm1Frame f;
    const Twm1Result r = twm1Decode(info.info, info.infoLen, f);
    char hex[17], from[MAX_CALLSIGN_WITH_SSID + 1];
    formatId(f.id, hex);
    formatCallsign(from, sizeof(from), info.source.call, info.source.ssid);
    const char* to = info.broadcast ? "all" : "us";
    if (r != Twm1Result::Ok) {
        logLine("RF RX: %u bytes, FCS ok, %s to %s, id %s, bad TWM1: %s", e.len, from, to, hex, twm1ResultName(r));
        if (info.broadcast) s_dm->onOverheard(e.at);
        else s_dm->onUndecodable(info.source, r, f.id, e.at);
        return;
    }
    logLine("RF RX: %u bytes, FCS ok, %s to %s, %s id %s", e.len, from, to, twm1TypeName(f.type), hex);
    statusMarkRx();
    s_dm->onFrame(info.source, info.broadcast, f, e.at);
}

void startTransmission(const Ax25Address& to, const Twm1Frame& f) {
    uint8_t info[TWM1_MAX_FRAME];
    uint8_t frame[AX25_MAX_FRAME];
    const size_t infoLen = twm1Encode(f, info, sizeof(info));
    const size_t len = infoLen ? ax25EncodeUi(to, s_local, info, infoLen, frame, sizeof(frame)) : 0;
    char hex[17], dest[MAX_CALLSIGN_WITH_SSID + 1];
    formatId(f.id, hex);
    formatCallsign(dest, sizeof(dest), to.call, to.ssid);
    logLine("RF TX: %u bytes to %s, %s id %s", (unsigned)len, dest, twm1TypeName(f.type), hex);
    if (len == 0 || !radioSendFrame(frame, len)) s_dm->onTxDone(false, millis());
}

RadioState currentRadioState() {
    if (!s_radioOk) return RadioState::Error;
    if (radioTransmitting()) return RadioState::TxActive;
    if (radioChannelBusy()) return RadioState::RxFrame;
    if (s_dm->waitingForAck()) return RadioState::WaitingForAck;
    if (s_dm->txPending()) return RadioState::TxPending;
    return RadioState::RxIdle;
}

void updateStatus(uint32_t now) {
    static RadioState sentState = RadioState::Boot;
    static uint16_t sentMv = 0;
    static uint32_t sentAt = 0;
    const RadioState state = currentRadioState();
    statusSetRadio(state);
    if (!s_phoneReady) return;
    const uint16_t mv = statusSnapshot().info.batteryMv;
    const bool changed = state != sentState || abs((int)mv - (int)sentMv) >= 20;
    const uint32_t age = now - sentAt;
    if (age < STATUS_MIN_INTERVAL_MS || (!changed && age < STATUS_REFRESH_MS)) return;
    sentState = state;
    sentMv = mv;
    sentAt = now;
    sendLocalStatus();
}

void routerTask(void*) {
    static Event e;
    uint32_t fragmentErrorAt = 0;
    bool fragmentErrorSent = false;
    for (;;) {
        if (xQueueReceive(s_queue, &e, pdMS_TO_TICKS(20)) == pdTRUE) {
            switch (e.kind) {
                case EventKind::Envelope: handleEnvelope(e); break;
                case EventKind::FragmentError:
                    if (!fragmentErrorSent || e.at - fragmentErrorAt >= FRAGMENT_ERROR_INTERVAL_MS) {
                        fragmentErrorSent = true;
                        fragmentErrorAt = e.at;
                        sendError("FRAGMENT_ERROR", "Malformed BLE fragment");
                    }
                    break;
                case EventKind::Subscribed:
                    s_phoneReady = false;
                    s_readyPending = true;
                    s_readyAt = e.at + BLE_SUBSCRIBE_SETTLE_MS;
                    break;
                case EventKind::RadioFrame: handleRadioFrame(e); break;
                case EventKind::TxDone: s_dm->onTxDone(e.ok, e.at); break;
                case EventKind::ConfigResult: sendConfigResult(e.literal); break;
                case EventKind::TestMessage: {
                    const uint64_t id = ((uint64_t)esp_random() << 32) | esp_random() | 1u;
                    handleSubmit(s_dm->submitText(ax25Broadcast(), id, e.data, e.len));
                    break;
                }
            }
        }
        const uint32_t now = millis();
        if (!bleSubscribed()) {
            s_phoneReady = false;
        } else if (s_readyPending && (int32_t)(now - s_readyAt) >= 0) {
            announceReady();
        }
        const bool busy = radioChannelBusy();
        s_dm->tick(now, busy);
        Ax25Address to;
        Twm1Frame f;
        if (s_dm->nextTx(now, busy, to, f)) startTransmission(to, f);
        updateStatus(now);
    }
}

}  // namespace

bool routerStart(const NodeConfig& cfg, bool radioOk, const char* txBlocked) {
    s_cfg = cfg;
    s_txBlocked = txBlocked;
    s_radioOk = radioOk;
    if (!ax25ParseAddress(cfg.callsign, strlen(cfg.callsign), cfg.ssid, s_local)) return false;
    static DeliveryManager dm(s_listener, esp_random());
    dm.setTxEnabled(radioTxAllowed());
    s_dm = &dm;
    s_queue = xQueueCreate(EVENT_QUEUE_LENGTH, sizeof(Event));
    if (s_queue == nullptr) return false;
    return xTaskCreatePinnedToCore(routerTask, "router", 10240, nullptr, 5, nullptr, 1) == pdPASS;
}

void routerPostEnvelope(const uint8_t* json, size_t len) {
    static Event e;  // NimBLE host task only
    if (len > sizeof(e.data)) return;
    e.kind = EventKind::Envelope;
    e.at = millis();
    e.len = (uint16_t)len;
    memcpy(e.data, json, len);
    post(e, "phone command");
}

void routerPostFragmentError() {
    static Event e;  // NimBLE host task only
    e.kind = EventKind::FragmentError;
    e.at = millis();
    post(e, "fragment error");
}

void routerPostSubscribed() {
    static Event e;  // NimBLE host task only
    e.kind = EventKind::Subscribed;
    e.at = millis();
    post(e, "subscription");
}

bool routerPostRadioFrame(const uint8_t* frame, size_t len) {
    static Event e;  // radio task only
    if (len < 3 || len > AX25_MAX_FRAME) return false;
    const uint16_t fcs = (uint16_t)(frame[len - 2] | (frame[len - 1] << 8));
    if (crc16X25(frame, len - 2) != fcs) return false;
    e.kind = EventKind::RadioFrame;
    e.at = millis();
    e.len = (uint16_t)len;
    memcpy(e.data, frame, len);
    post(e, "radio frame");
    return true;
}

void routerPostTxDone(bool ok) {
    static Event e;  // radio task only
    e.kind = EventKind::TxDone;
    e.ok = ok;
    e.at = millis();
    // Losing this event would stall the delivery state machine: wait for room.
    if (xQueueSend(s_queue, &e, pdMS_TO_TICKS(1000)) != pdTRUE) logLine("ROUTER: lost TxDone");
}

void routerPostConfigResult(const char* result) {
    static Event e;  // loop task only
    e.kind = EventKind::ConfigResult;
    e.at = millis();
    e.literal = result;
    post(e, "config result");
}

void routerPostTestMessage(const char* text) {
    static Event e;  // loop task only
    e.kind = EventKind::TestMessage;
    e.at = millis();
    e.len = (uint16_t)strnlen(text, MAX_TEXT_BYTES);
    memcpy(e.data, text, e.len);
    post(e, "test message");
}

}  // namespace twrm
