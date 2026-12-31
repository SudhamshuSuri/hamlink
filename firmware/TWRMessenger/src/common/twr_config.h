// TWR Messenger — shared protocol constants, enums and configuration types.
// Pure C++ (no Arduino dependencies); included by firmware and host tests.
#pragma once

#include <stdint.h>
#include <stddef.h>

namespace twrm {

// ---------------------------------------------------------------------------
// Identity / versioning
// ---------------------------------------------------------------------------
constexpr char FIRMWARE_VERSION[] = "0.3.2";
constexpr uint8_t PROTOCOL_VERSION = 1;
constexpr uint8_t BLE_PROTOCOL_VERSION = 1;

// ---------------------------------------------------------------------------
// Physical layer: Bell 202 AFSK (see docs/RADIO_PROTOCOL.md section 3)
// ---------------------------------------------------------------------------
constexpr uint32_t AUDIO_SAMPLE_RATE = 19200;
constexpr uint16_t AFSK_SAMPLES_PER_SYMBOL = 16;
constexpr uint32_t AFSK_BAUD = AUDIO_SAMPLE_RATE / AFSK_SAMPLES_PER_SYMBOL;  // 1200
constexpr uint32_t AFSK_MARK_HZ = 1200;
constexpr uint32_t AFSK_SPACE_HZ = 2200;
// 32-bit fractional phase increments: inc = f * 2^32 / 19200.
constexpr uint32_t AFSK_MARK_PHASE_INC =
    (uint32_t)(((uint64_t)AFSK_MARK_HZ << 32) / AUDIO_SAMPLE_RATE);  // 268435456
constexpr uint32_t AFSK_SPACE_PHASE_INC =
    (uint32_t)(((uint64_t)AFSK_SPACE_HZ << 32) / AUDIO_SAMPLE_RATE);  // 492131669
constexpr uint8_t TX_PREAMBLE_FLAGS = 32;
constexpr uint8_t TX_TAIL_FLAGS = 4;
constexpr uint8_t HDLC_FLAG = 0x7E;

// Default TX amplitude in 1/1000 of PCM full scale (tunable on the bench).
// 740 is the level of ESP32APRS_T-TWR, which is known to work on this board
// (sigma-delta duty +-95 of +-128). The earlier default of 12 was calculated from
// the 10 mV in the SA868 datasheet; two boards never decoded each other with it.
// The deviation has not been measured yet.
constexpr uint16_t DEFAULT_TX_AMP_PERMILLE = 740;
constexpr uint16_t OLD_DEFAULT_TX_AMP_PERMILLE = 12;
// SA868 volume (1..8). Measured on a Rev2.1 board with open squelch: 8 drives
// the GPIO1 clamp into clipping (0..2031 counts), 4 stays at 134..1118.
constexpr uint8_t DEFAULT_RADIO_VOLUME = 4;

// ---------------------------------------------------------------------------
// Link layer: AX.25 UI + TWM1 (see docs/RADIO_PROTOCOL.md sections 2 and 5)
// ---------------------------------------------------------------------------
constexpr size_t AX25_MIN_FRAME = 18;   // dest 7 + src 7 + ctrl 1 + pid 1 + fcs 2
constexpr size_t AX25_MAX_FRAME = 128;
constexpr size_t AX25_ADDR_LEN = 7;
constexpr size_t AX25_MAX_INFO = AX25_MAX_FRAME - 18;  // 110
constexpr uint8_t AX25_CONTROL_UI = 0x03;
constexpr uint8_t AX25_PID_NO_L3 = 0xF0;

constexpr size_t TWM1_HEADER_LEN = 14;
constexpr size_t TWM1_MAX_PAYLOAD = 96;
constexpr size_t TWM1_MAX_FRAME = TWM1_HEADER_LEN + TWM1_MAX_PAYLOAD;  // 110

enum class Twm1Type : uint8_t {
    TextMessage = 0x01,
    RadioAck = 0x02,
    PhoneDeliveryReceipt = 0x03,
    StatusRequest = 0x04,
    StatusResponse = 0x05,
    ProtocolError = 0x06,
};

constexpr uint8_t TWM1_ACK_ACCEPTED = 0x00;

enum class ProtocolErrorCode : uint8_t {
    UnsupportedVersion = 1,
    UnknownType = 2,
    MalformedPayload = 3,
    Busy = 4,
    QueueFull = 5,
    NotForMe = 6,
    Internal = 7,
};

// Radio state codes (RADIO_PROTOCOL.md section 5.3).
enum class RadioState : uint8_t {
    Boot = 0,
    BoardInit = 1,
    RadioInit = 2,
    BleAdvertising = 3,
    RxIdle = 4,
    TxPending = 5,
    TxActive = 6,
    WaitingForAck = 7,
    RxFrame = 8,
    ProcessingFrame = 9,
    Error = 10,
};

inline const char* radioStateName(RadioState s) {
    switch (s) {
        case RadioState::Boot: return "BOOT";
        case RadioState::BoardInit: return "BOARD_INIT";
        case RadioState::RadioInit: return "RADIO_INIT";
        case RadioState::BleAdvertising: return "BLE_ADVERTISING";
        case RadioState::RxIdle: return "RX_IDLE";
        case RadioState::TxPending: return "TX_PENDING";
        case RadioState::TxActive: return "TX_ACTIVE";
        case RadioState::WaitingForAck: return "WAITING_FOR_ACK";
        case RadioState::RxFrame: return "RX_FRAME";
        case RadioState::ProcessingFrame: return "PROCESSING_FRAME";
        case RadioState::Error: return "ERROR";
    }
    return "ERROR";
}

inline const char* radioStateName(uint8_t code) {
    return radioStateName(code <= 10 ? (RadioState)code : RadioState::Error);
}

// Outgoing delivery states (RADIO_PROTOCOL.md section 6.1).
enum class MessageState : uint8_t {
    Queued = 0,
    Transmitting = 1,
    RfReceived = 2,
    AwaitingPhone = 3,
    Delivered = 4,
    Failed = 5,
    Sent = 6,  // message to everybody was transmitted; nobody confirms it
};

inline const char* messageStateName(MessageState s) {
    switch (s) {
        case MessageState::Queued: return "QUEUED";
        case MessageState::Transmitting: return "TRANSMITTING";
        case MessageState::RfReceived: return "RF_RECEIVED";
        case MessageState::AwaitingPhone: return "AWAITING_PHONE";
        case MessageState::Delivered: return "DELIVERED";
        case MessageState::Failed: return "FAILED";
        case MessageState::Sent: return "SENT";
    }
    return "FAILED";
}

// ---------------------------------------------------------------------------
// Timing contract (RADIO_PROTOCOL.md section 3.3)
// ---------------------------------------------------------------------------
constexpr uint32_t ACK_TIMEOUT_MS = 3000;
constexpr uint8_t MAX_TX_ATTEMPTS = 3;
constexpr uint32_t RETRY_BACKOFF_MIN_MS = 200;
constexpr uint32_t RETRY_BACKOFF_MAX_MS = 2000;
constexpr uint32_t TURNAROUND_MS = 150;
// After any traffic on the channel everybody but the station that owes an ACK
// waits ACCESS_WAIT_MS plus a random number of slots. The first part leaves room
// for the ACK to be heard; a slot is long enough to see another transmitter
// (58 ms from decision to PTT, then the receiver's squelch has to open).
constexpr uint32_t ACCESS_WAIT_MS = 500;
constexpr uint32_t ACCESS_SLOT_MS = 250;
constexpr uint32_t ACCESS_SLOTS = 8;
constexpr uint32_t AWAITING_PHONE_GRACE_MS = 5000;
constexpr uint32_t PTT_LEAD_MS = 250;  // bare carrier until the receiver's squelch is steadily open
constexpr uint8_t RX_SQUELCH = 4;  // 0 makes the SA868 mute its audio for 16 ms at random
constexpr uint32_t PTT_TAIL_MS = 25;
constexpr uint32_t RX_SETTLE_MS = 60;
constexpr uint32_t PROTOCOL_ERROR_MIN_INTERVAL_MS = 5000;
// Delay between an EVENT subscription and the first notification, so the phone
// has finished its own connection setup when NODE_READY arrives.
constexpr uint32_t BLE_SUBSCRIBE_SETTLE_MS = 300;

// ---------------------------------------------------------------------------
// Bounded memory limits (RADIO_PROTOCOL.md section 6.4, BLE_PROTOCOL.md)
// ---------------------------------------------------------------------------
constexpr size_t RX_DEDUPE_CAPACITY = 32;
constexpr size_t INCOMING_QUEUE_CAPACITY = 8;
constexpr size_t GROUP_QUEUE_CAPACITY = 16;
constexpr size_t OUTGOING_QUEUE_CAPACITY = 4;
constexpr size_t PENDING_OUTGOING_CAPACITY = 8;
constexpr size_t FORWARDED_RESPONSE_CAPACITY = 8;
constexpr size_t RECENT_TERMINAL_CAPACITY = 8;
constexpr size_t CONTROL_QUEUE_CAPACITY = 8;

constexpr size_t MAX_TEXT_BYTES = 96;
constexpr size_t MAX_DETAIL_BYTES = 64;
constexpr size_t MAX_CALLSIGN_WITH_SSID = 10;  // 6 + '-' + 2 = 9 max, 10 allowed by TLV
constexpr size_t MAX_FIRMWARE_VERSION = 16;

// ---------------------------------------------------------------------------
// BLE contract (BLE_PROTOCOL.md)
// ---------------------------------------------------------------------------
constexpr char BLE_SERVICE_UUID[] = "7d2b0001-7a5e-4e6b-9f68-8c0d5a2b0000";
constexpr char BLE_COMMAND_UUID[] = "7d2b0002-7a5e-4e6b-9f68-8c0d5a2b0000";
constexpr char BLE_EVENT_UUID[] = "7d2b0003-7a5e-4e6b-9f68-8c0d5a2b0000";
constexpr char BLE_STATUS_UUID[] = "7d2b0004-7a5e-4e6b-9f68-8c0d5a2b0000";
constexpr char BLE_INFO_UUID[] = "7d2b0005-7a5e-4e6b-9f68-8c0d5a2b0000";

constexpr size_t BLE_FRAGMENT_HEADER_LEN = 9;
constexpr size_t BLE_MAX_ENVELOPE_BYTES = 512;
constexpr uint32_t BLE_REASSEMBLY_TIMEOUT_MS = 3000;
constexpr uint16_t BLE_PREFERRED_MTU = 247;
constexpr uint16_t BLE_DEFAULT_MTU = 23;
constexpr uint8_t BLE_MAGIC_0 = 0x54;  // 'T'
constexpr uint8_t BLE_MAGIC_1 = 0x57;  // 'W'

// ---------------------------------------------------------------------------
// Configuration (private_config.h -> NodeConfig)
// ---------------------------------------------------------------------------
constexpr uint32_t RF_VHF_MIN_HZ = 134000000UL;
constexpr uint32_t RF_VHF_MAX_HZ = 174000000UL;
constexpr uint32_t RF_CHANNEL_STEP_HZ = 12500UL;
// Transmission is additionally refused outside the Indian 2 m amateur band, so
// a typo in private_config.h cannot key the transmitter on somebody else's
// channel. The operator's licence conditions still take precedence.
constexpr uint32_t RF_TX_BAND_MIN_HZ = 144000000UL;
constexpr uint32_t RF_TX_BAND_MAX_HZ = 146000000UL;

struct NodeConfig {
    // True only when every required private_config.h setting was present.
    bool complete = false;
    char callsign[7] = {0};      // callsign without SSID, 1..6 alphanumeric characters
    uint8_t ssid = 0;            // 0..15
    uint32_t rfFreqHz = 0;       // authorised VHF channel, 134..174 MHz, 12.5 kHz steps
    bool rfLowPower = true;      // explicit low-power flag from private config
    bool rfTxEnable = false;     // explicit RF transmit enable
    uint16_t txAmpPermille = DEFAULT_TX_AMP_PERMILLE;
    uint8_t radioVolume = DEFAULT_RADIO_VOLUME;
};

// On-chip ADC attenuation in dB: 12 (default) or 6 (HARDWARE_FEASIBILITY.md section 7).
#ifndef TWR_ADC_ATTEN_DB
#define TWR_ADC_ATTEN_DB 12
#endif

}  // namespace twrm
