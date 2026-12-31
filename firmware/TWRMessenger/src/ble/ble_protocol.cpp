#include "ble_protocol.h"

#include <ArduinoJson.h>
#include <stdio.h>
#include <string.h>

#include "../common/utf8.h"

namespace twrm {

bool parseId(const char* text, uint64_t& out) {
    if (text == nullptr || strlen(text) != 16) return false;
    uint64_t v = 0;
    for (int i = 0; i < 16; i++) {
        const char c = text[i];
        if (c >= '0' && c <= '9') v = (v << 4) | (uint64_t)(c - '0');
        else if (c >= 'a' && c <= 'f') v = (v << 4) | (uint64_t)(c - 'a' + 10);
        else return false;
    }
    out = v;
    return v != 0;
}

void formatId(uint64_t id, char out[17]) {
    snprintf(out, 17, "%08lx%08lx", (unsigned long)(id >> 32), (unsigned long)(id & 0xFFFFFFFFUL));
}

static bool copyCallsign(JsonVariantConst v, char (&out)[7]) {
    if (!v.is<const char*>()) return false;
    const JsonString s = v.as<JsonString>();
    if (s.size() == 0 || s.size() >= sizeof(out) || strlen(s.c_str()) != s.size()) return false;
    memcpy(out, s.c_str(), s.size() + 1);
    return true;
}

// "ALL" on the phone side is the broadcast address on the radio side.
static constexpr char TO_EVERYBODY[] = "ALL";

static bool parseTo(JsonVariantConst v, bool everybodyAllowed, Ax25Address& out) {
    if (!v.is<const char*>()) return false;
    const JsonString s = v.as<JsonString>();
    if (s == TO_EVERYBODY) {
        out = ax25Broadcast();
        return everybodyAllowed;
    }
    return ax25ParseStation(s.c_str(), s.size(), out);
}

static bool parseConfig(const JsonDocument& doc, NodeConfig& c) {
    if (!copyCallsign(doc["callsign"], c.callsign)) return false;
    if (!doc["ssid"].is<uint8_t>() || !doc["freqHz"].is<uint32_t>() ||
        !doc["lowPower"].is<bool>() || !doc["txEnable"].is<bool>() || !doc["drive"].is<uint16_t>() ||
        !doc["volume"].is<uint8_t>()) {
        return false;
    }
    c.ssid = doc["ssid"];
    c.rfFreqHz = doc["freqHz"];
    c.rfLowPower = doc["lowPower"];
    c.rfTxEnable = doc["txEnable"];
    c.txAmpPermille = doc["drive"];
    c.radioVolume = doc["volume"];
    c.complete = true;
    return true;
}

CommandResult parsePhoneCommand(const uint8_t* json, size_t len, PhoneCommand& out) {
    out = PhoneCommand();
    if (json == nullptr || len == 0 || len > BLE_MAX_ENVELOPE_BYTES || !isValidUtf8(json, len)) {
        return CommandResult::InvalidMessage;
    }
    JsonDocument doc;
    if (deserializeJson(doc, (const char*)json, len, DeserializationOption::NestingLimit(3)) ||
        !doc.is<JsonObject>() || !doc["v"].is<int>() || doc["v"].as<int>() != BLE_PROTOCOL_VERSION ||
        !doc["type"].is<const char*>()) {
        return CommandResult::InvalidMessage;
    }
    const char* type = doc["type"];
    const char* idField = "messageId";
    if (strcmp(type, "SEND_TEXT") == 0) {
        out.type = CommandType::SendText;
    } else if (strcmp(type, "PHONE_DELIVERY_RECEIPT") == 0) {
        out.type = CommandType::PhoneDeliveryReceipt;
    } else if (strcmp(type, "REQUEST_PEER_STATUS") == 0) {
        out.type = CommandType::RequestPeerStatus;
        idField = "requestId";
    } else if (strcmp(type, "REQUEST_LOCAL_STATUS") == 0) {
        out.type = CommandType::RequestLocalStatus;
        return CommandResult::Ok;
    } else if (strcmp(type, "GET_CONFIG") == 0) {
        out.type = CommandType::GetConfig;
        return CommandResult::Ok;
    } else if (strcmp(type, "SET_CONFIG") == 0) {
        out.type = CommandType::SetConfig;
        return parseConfig(doc, out.config) ? CommandResult::Ok : CommandResult::InvalidMessage;
    } else {
        return CommandResult::InvalidCommand;
    }
    if (!doc[idField].is<const char*>() || !parseId(doc[idField], out.id)) return CommandResult::InvalidMessage;
    if (out.type != CommandType::PhoneDeliveryReceipt &&
        !parseTo(doc["to"], out.type == CommandType::SendText, out.to)) {
        return CommandResult::InvalidMessage;
    }
    if (out.type == CommandType::SendText) {
        if (!doc["text"].is<const char*>()) return CommandResult::InvalidMessage;
        const JsonString text = doc["text"].as<JsonString>();
        if (!isValidMessageText((const uint8_t*)text.c_str(), text.size(), MAX_TEXT_BYTES)) {
            return CommandResult::InvalidMessage;
        }
        out.textLen = (uint8_t)text.size();
        memcpy(out.text, text.c_str(), text.size());
    }
    return CommandResult::Ok;
}

static size_t finish(const JsonDocument& doc, char* out, size_t cap) {
    if (doc.overflowed()) return 0;
    const size_t need = measureJson(doc);
    if (need == 0 || need >= cap || need > BLE_MAX_ENVELOPE_BYTES) return 0;
    return serializeJson(doc, out, cap);
}

static void begin(JsonDocument& doc, const char* type) {
    doc["v"] = BLE_PROTOCOL_VERSION;
    doc["type"] = type;
}

static void putId(JsonDocument& doc, const char* key, uint64_t id) {
    char hex[17];
    formatId(id, hex);
    doc[key] = JsonString(hex, 16);  // JsonString copies; a `const char[]` would be stored by reference
}

static void putStation(JsonDocument& doc, const char* key, const Ax25Address& a) {
    if (ax25IsBroadcast(a)) {
        doc[key] = TO_EVERYBODY;
        return;
    }
    char text[MAX_CALLSIGN_WITH_SSID + 1];
    const size_t n = formatCallsign(text, sizeof(text), a.call, a.ssid);
    doc[key] = JsonString(text, n);
}

size_t buildNodeReady(char* out, size_t cap, const char* type, const char* callsign, uint8_t ssid, const char* bleName) {
    JsonDocument doc;
    begin(doc, type);
    doc["callsign"] = callsign;
    doc["ssid"] = ssid;
    doc["firmwareVersion"] = FIRMWARE_VERSION;
    doc["bleName"] = bleName;
    doc["protocolVersion"] = PROTOCOL_VERSION;
    return finish(doc, out, cap);
}

size_t buildMessageState(char* out, size_t cap, uint64_t id, MessageState state, const char* detail) {
    JsonDocument doc;
    begin(doc, "MESSAGE_STATE");
    putId(doc, "messageId", id);
    doc["state"] = messageStateName(state);
    if (detail != nullptr && detail[0] != '\0') doc["detail"] = detail;
    return finish(doc, out, cap);
}

size_t buildIncomingText(char* out, size_t cap, uint64_t id, const Ax25Address& from, const Ax25Address& to,
                         const uint8_t* text, size_t textLen) {
    JsonDocument doc;
    begin(doc, "INCOMING_TEXT");
    putId(doc, "messageId", id);
    putStation(doc, "from", from);
    putStation(doc, "to", to);
    doc["text"] = JsonString((const char*)text, textLen);
    return finish(doc, out, cap);
}

static void putStatus(JsonDocument& doc, const StatusInfo& s) {
    doc["callsign"] = s.callsign;
    doc["firmwareVersion"] = s.firmwareVersion;
    doc["radioState"] = radioStateName(s.radioState);
    if (s.hasBatteryPct) doc["batteryPercent"] = s.batteryPct;
    doc["uptimeSeconds"] = s.uptimeSeconds;
}

size_t buildLocalStatus(char* out, size_t cap, const LocalStatus& s) {
    JsonDocument doc;
    begin(doc, "LOCAL_STATUS");
    putStatus(doc, s.info);
    doc["bleState"] = s.bleConnected ? "CONNECTED" : "DISCONNECTED";
    if (s.info.batteryMv != 0) doc["batteryMv"] = s.info.batteryMv;
    else doc["batteryMv"] = nullptr;
    if (s.hasLastRx) doc["lastRxAgoSeconds"] = s.lastRxAgoSeconds;
    else doc["lastRxAgoSeconds"] = nullptr;
    return finish(doc, out, cap);
}

size_t buildPeerStatus(char* out, size_t cap, uint64_t requestId, const Ax25Address& from, const StatusInfo& s) {
    JsonDocument doc;
    begin(doc, "PEER_STATUS");
    putId(doc, "requestId", requestId);
    putStation(doc, "from", from);
    putStatus(doc, s);
    doc["batteryMv"] = s.batteryMv;
    return finish(doc, out, cap);
}

size_t buildConfig(char* out, size_t cap, const char* type, const NodeConfig& c, const char* source,
                   const char* txBlocked) {
    JsonDocument doc;
    begin(doc, type);
    doc["callsign"] = (const char*)c.callsign;
    doc["ssid"] = c.ssid;
    doc["freqHz"] = c.rfFreqHz;
    doc["lowPower"] = c.rfLowPower;
    doc["txEnable"] = c.rfTxEnable;
    doc["drive"] = c.txAmpPermille;
    doc["volume"] = c.radioVolume;
    if (source != nullptr) doc["source"] = source;
    if (txBlocked != nullptr) doc["txBlocked"] = txBlocked;
    return finish(doc, out, cap);
}

size_t buildConfigResult(char* out, size_t cap, const char* result, const char* detail) {
    JsonDocument doc;
    begin(doc, "CONFIG_RESULT");
    doc["result"] = result;
    if (detail != nullptr) doc["detail"] = detail;
    return finish(doc, out, cap);
}

size_t buildError(char* out, size_t cap, const char* code, const char* message) {
    JsonDocument doc;
    begin(doc, "ERROR");
    doc["code"] = code;
    doc["message"] = message;
    return finish(doc, out, cap);
}

}  // namespace twrm
