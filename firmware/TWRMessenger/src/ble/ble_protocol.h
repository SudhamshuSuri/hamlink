// JSON envelopes exchanged with the phone (docs/BLE_PROTOCOL.md section 3).
// Depends only on ArduinoJson, so it is host-tested as well.
#pragma once

#include <stdint.h>
#include <stddef.h>

#include "../common/ax25.h"
#include "../common/twm1.h"
#include "../common/twr_config.h"

namespace twrm {

enum class CommandType : uint8_t { SendText, PhoneDeliveryReceipt, RequestPeerStatus, RequestLocalStatus, GetConfig, SetConfig };

struct PhoneCommand {
    CommandType type = CommandType::RequestLocalStatus;
    uint64_t id = 0;  // messageId / requestId, 0 for RequestLocalStatus
    Ax25Address to;   // SendText: one station or ax25Broadcast(); RequestPeerStatus: one station
    uint8_t textLen = 0;
    uint8_t text[MAX_TEXT_BYTES] = {0};
    NodeConfig config;  // SetConfig only; well-formed, but see settingsProblem()
};

enum class CommandResult : uint8_t { Ok, InvalidCommand, InvalidMessage };

CommandResult parsePhoneCommand(const uint8_t* json, size_t len, PhoneCommand& out);

struct LocalStatus {
    StatusInfo info;
    bool bleConnected = false;
    bool hasLastRx = false;
    uint32_t lastRxAgoSeconds = 0;
};

// Every builder writes at most `cap` bytes (NUL-terminated) and returns the
// envelope length, or 0 if it does not fit.
size_t buildNodeReady(char* out, size_t cap, const char* type, const char* callsign, uint8_t ssid, const char* bleName);
size_t buildMessageState(char* out, size_t cap, uint64_t id, MessageState state, const char* detail);
size_t buildIncomingText(char* out, size_t cap, uint64_t id, const Ax25Address& from, const Ax25Address& to,
                         const uint8_t* text, size_t textLen);
size_t buildLocalStatus(char* out, size_t cap, const LocalStatus& s);
size_t buildPeerStatus(char* out, size_t cap, uint64_t requestId, const Ax25Address& from, const StatusInfo& s);
// `type` is "CONFIG" for the phone or "SET_CONFIG" for the copy kept in flash
// (then source and txBlocked are nullptr). txBlocked: why transmission is off.
size_t buildConfig(char* out, size_t cap, const char* type, const NodeConfig& c, const char* source,
                   const char* txBlocked);
size_t buildConfigResult(char* out, size_t cap, const char* result, const char* detail);
size_t buildError(char* out, size_t cap, const char* code, const char* message);

// 16 lowercase hex digits, not all zero.
bool parseId(const char* text, uint64_t& out);
void formatId(uint64_t id, char out[17]);

}  // namespace twrm
