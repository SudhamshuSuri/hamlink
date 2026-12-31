#include "ble_service.h"

#include <Arduino.h>
#include <NimBLEDevice.h>
#include <atomic>

#include "../common/log.h"
#include "../common/twr_config.h"
#include "../messaging/message_router.h"
#include "../status/device_status.h"
#include "ble_fragment.h"
#include "ble_protocol.h"

namespace twrm {

static NimBLECharacteristic* s_event = nullptr;
static NimBLECharacteristic* s_info = nullptr;
static std::atomic<uint16_t> s_conn{BLE_HS_CONN_HANDLE_NONE};
static std::atomic<uint16_t> s_mtu{BLE_DEFAULT_MTU};
static std::atomic<bool> s_subscribed{false};
static BleReassembler s_reassembler;  // NimBLE host task only

namespace {

struct ServerCallbacks : NimBLEServerCallbacks {
    void onConnect(NimBLEServer* server, NimBLEConnInfo& info) override {
        if (s_conn != BLE_HS_CONN_HANDLE_NONE) {  // one phone per node
            server->disconnect(info.getConnHandle());
            return;
        }
        s_conn = info.getConnHandle();
        s_mtu = BLE_DEFAULT_MTU;
        s_subscribed = false;
        s_reassembler.reset();
        statusSetBle(true);
        logLine("BLE: phone connected");
    }
    void onDisconnect(NimBLEServer*, NimBLEConnInfo& info, int reason) override {
        if (info.getConnHandle() != s_conn) return;
        s_conn = BLE_HS_CONN_HANDLE_NONE;
        s_subscribed = false;
        s_reassembler.reset();
        statusSetBle(false);
        logLine("BLE: phone disconnected (reason 0x%x)", reason);
    }
    void onMTUChange(uint16_t mtu, NimBLEConnInfo& info) override {
        if (info.getConnHandle() != s_conn) return;
        s_mtu = mtu;
        logLine("BLE: ATT MTU %u", mtu);
    }
};

struct CommandCallbacks : NimBLECharacteristicCallbacks {
    void onWrite(NimBLECharacteristic* c, NimBLEConnInfo& info) override {
        if (info.getConnHandle() != s_conn) return;
        const NimBLEAttValue v = c->getValue();
        switch (s_reassembler.feed(v.data(), v.size(), info.getMTU(), millis())) {
            case BleReassembler::Result::Complete:
                routerPostEnvelope(s_reassembler.data(), s_reassembler.size());
                break;
            case BleReassembler::Result::Error:
                routerPostFragmentError();
                break;
            case BleReassembler::Result::InProgress:
                break;
        }
    }
};

struct EventCallbacks : NimBLECharacteristicCallbacks {
    void onSubscribe(NimBLECharacteristic*, NimBLEConnInfo& info, uint16_t value) override {
        if (info.getConnHandle() != s_conn) return;
        s_subscribed = (value & 1) != 0;
        if (s_subscribed) routerPostSubscribed();
    }
};

struct StatusCallbacks : NimBLECharacteristicCallbacks {
    void onRead(NimBLECharacteristic* c, NimBLEConnInfo&) override {
        char json[BLE_MAX_ENVELOPE_BYTES + 1];
        const size_t n = buildLocalStatus(json, sizeof(json), statusSnapshot());
        c->setValue((const uint8_t*)json, n);
    }
};

ServerCallbacks s_serverCallbacks;
CommandCallbacks s_commandCallbacks;
EventCallbacks s_eventCallbacks;
StatusCallbacks s_statusCallbacks;

char s_name[16] = "";

}  // namespace

const char* bleName() { return s_name; }

bool bleInit() {
    if (!NimBLEDevice::init("TWR")) return false;
    const uint8_t* mac = NimBLEDevice::getAddress().getVal();  // little endian
    snprintf(s_name, sizeof(s_name), "TWR-%02X%02X", mac[1], mac[0]);
    NimBLEDevice::setDeviceName(s_name);
    NimBLEDevice::setMTU(BLE_PREFERRED_MTU);

    NimBLEServer* server = NimBLEDevice::createServer();
    server->setCallbacks(&s_serverCallbacks, false);
    server->advertiseOnDisconnect(true);
    NimBLEService* service = server->createService(BLE_SERVICE_UUID);
    NimBLECharacteristic* command = service->createCharacteristic(
        BLE_COMMAND_UUID, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR, BLE_PREFERRED_MTU);
    command->setCallbacks(&s_commandCallbacks);
    s_event = service->createCharacteristic(BLE_EVENT_UUID, NIMBLE_PROPERTY::NOTIFY, BLE_PREFERRED_MTU);
    s_event->setCallbacks(&s_eventCallbacks);
    NimBLECharacteristic* status =
        service->createCharacteristic(BLE_STATUS_UUID, NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::NOTIFY);
    status->setCallbacks(&s_statusCallbacks);
    s_info = service->createCharacteristic(BLE_INFO_UUID, NIMBLE_PROPERTY::READ);

    // The 128-bit UUID and the name do not fit into one advertisement.
    NimBLEAdvertisementData adv, scan;
    adv.setFlags(BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP);
    adv.addServiceUUID(BLE_SERVICE_UUID);
    scan.setName(s_name);
    NimBLEAdvertising* advertising = NimBLEDevice::getAdvertising();
    advertising->setAdvertisementData(adv);
    advertising->setScanResponseData(scan);
    return true;
}

void bleSetInfo(const char* json) { s_info->setValue((const uint8_t*)json, strlen(json)); }

bool bleStart() { return NimBLEDevice::getAdvertising()->start(); }

bool bleSubscribed() { return s_subscribed; }

bool bleSendEvent(const char* json, size_t len) {
    static uint16_t transferId = 0;
    static uint8_t fragment[BLE_PREFERRED_MTU];
    if (!s_subscribed || len == 0) return false;
    if (++transferId == 0) transferId = 1;
    const uint16_t mtu = s_mtu < BLE_PREFERRED_MTU ? s_mtu.load() : BLE_PREFERRED_MTU;
    const size_t count = bleFragmentCount(len, mtu);
    for (size_t i = 0; i < count; i++) {
        const size_t n =
            bleFragmentBuild((const uint8_t*)json, len, mtu, transferId, i, fragment, sizeof(fragment));
        // notify() fails while the controller buffers are full: wait, but not
        // longer than the receiver's reassembly timeout.
        int tries = 0;
        while (!s_event->notify(fragment, n, s_conn)) {
            if (!s_subscribed || ++tries > 200) return false;
            vTaskDelay(pdMS_TO_TICKS(10));
        }
    }
    return count > 0;
}

}  // namespace twrm
