#!/usr/bin/env python3
"""BLE bench test: this computer plays the phone against one real node.

Needs `pip install bleak` (tested with the version recorded in docs/TEST_PLAN.md)
and a node whose RF TX is DISABLED: every text sent here must come back as
FAILED / RF_TX_DISABLED. The test asks the node for its settings first and stops
before sending any text if it could transmit. It proves the BLE link and the node logic, not the radio link.
"""
import asyncio
import json
import os
import struct
import sys
import time

from bleak import BleakClient, BleakScanner

U = "7d2b000%d-7a5e-4e6b-9f68-8c0d5a2b0000"
SERVICE, COMMAND, EVENT, STATUS, INFO = (U % i for i in range(1, 6))
passed = failed = 0


def check(ok, what, extra=""):
    global passed, failed
    passed, failed = passed + bool(ok), failed + (not ok)
    print(("PASS " if ok else "FAIL ") + what + (f"  {extra}" if extra != "" else ""), flush=True)


class Phone:
    def __init__(self, device):
        self.client = BleakClient(device)
        self.events, self.parts, self.bad, self.tid = [], [], [], 0

    def on_notify(self, _, data):
        data = bytes(data)
        magic, ver, tid, idx, cnt, total = struct.unpack(">2sBHBBH", data[:9])
        if magic != b"TW" or ver != 1 or idx != (0 if idx == 0 else len(self.parts)) or len(data) < 10:
            self.bad.append(data.hex())
            return
        if idx == 0:
            self.parts = []
        self.parts.append(data[9:])
        if idx == cnt - 1:
            raw = b"".join(self.parts)
            if len(raw) != total:
                self.bad.append(data.hex())
            self.events.append((time.monotonic(), json.loads(raw)))

    async def start(self):
        await self.client.connect()
        self.t0 = time.monotonic()
        await self.client.start_notify(EVENT, self.on_notify)

    async def stop(self):
        await self.client.disconnect()

    def fragments(self, raw, size):
        self.tid = self.tid % 65535 + 1
        chunks = [raw[i:i + size] for i in range(0, len(raw), size)]
        return [struct.pack(">2sBHBBH", b"TW", 1, self.tid, i, len(chunks), len(raw)) + c for i, c in enumerate(chunks)]

    async def send(self, obj, size=11):
        raw = obj if isinstance(obj, bytes) else json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode()
        for f in self.fragments(raw, size):
            await self.client.write_gatt_char(COMMAND, f, response=True)

    async def wait(self, pred, timeout=4.0):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            for _, e in self.events:
                if pred(e):
                    return e
            await asyncio.sleep(0.02)
        return None

    async def error(self, code):
        e = await self.wait(lambda e: e["type"] == "ERROR" and e["code"] == code)
        self.events = [x for x in self.events if x[1]["type"] != "ERROR"]
        return e


def new_id():
    return os.urandom(8).hex()


async def main():
    print("scanning for the TWR Messenger service ...")
    found = await BleakScanner.discover(timeout=8, return_adv=True, service_uuids=[SERVICE])
    nodes = [(d, a) for d, a in found.values() if SERVICE in a.service_uuids]
    check(nodes, "node advertises the service UUID")
    if not nodes:
        return
    if len(nodes) > 1:
        print("more than one node in range; switch the others off")
        return
    device, adv = nodes[0]
    check((adv.local_name or "").startswith("TWR-"), "advertised name", f"{adv.local_name} RSSI {adv.rssi}")

    p = Phone(device)
    await p.start()
    ready = await p.wait(lambda e: e["type"] == "NODE_READY")
    check(ready, "NODE_READY after subscribing", ready)
    check(p.events and p.events[0][1]["type"] == "NODE_READY", "NODE_READY is the first event",
          f"{(p.events[0][0] - p.t0) * 1000:.0f} ms after connect" if p.events else "")
    local = await p.wait(lambda e: e["type"] == "LOCAL_STATUS")
    check(local and local["bleState"] == "CONNECTED", "LOCAL_STATUS follows", local)

    info = json.loads(bytes(await p.client.read_gatt_char(INFO)))
    check(info["type"] == "INFO" and info["bleName"] == adv.local_name, "INFO read", info)
    status = json.loads(bytes(await p.client.read_gatt_char(STATUS)))
    check(status["type"] == "LOCAL_STATUS" and status["radioState"] != "ERROR", "STATUS read")

    n = len(p.events)
    await p.send({"v": 1, "type": "REQUEST_LOCAL_STATUS"})
    await asyncio.sleep(0.5)
    check(any(e["type"] == "LOCAL_STATUS" for _, e in p.events[n:]), "REQUEST_LOCAL_STATUS in 11-byte fragments (MTU 23 size)")

    await p.send({"v": 1, "type": "NOPE"})
    check(await p.error("INVALID_COMMAND"), "unknown command -> INVALID_COMMAND")
    await p.send(b"not json at all")
    check(await p.error("INVALID_MESSAGE"), "bad JSON -> INVALID_MESSAGE")
    await p.send({"v": 1, "type": "SEND_TEXT", "messageId": new_id(), "to": "ALL", "text": "x" * 97}, 200)
    check(await p.error("INVALID_MESSAGE"), "97-byte text -> INVALID_MESSAGE")
    await p.client.write_gatt_char(COMMAND, b"garbage", response=True)
    check(await p.error("FRAGMENT_ERROR"), "garbage write -> FRAGMENT_ERROR")
    frags = p.fragments(b'{"v":1,"type":"REQUEST_LOCAL_STATUS"}', 11)
    await asyncio.sleep(1.1)
    await p.client.write_gatt_char(COMMAND, frags[0], response=True)
    await p.client.write_gatt_char(COMMAND, frags[2], response=True)
    check(await p.error("FRAGMENT_ERROR"), "missing fragment -> FRAGMENT_ERROR")

    await p.send({"v": 1, "type": "GET_CONFIG"})
    config = await p.wait(lambda e: e["type"] == "CONFIG")
    check(config, "GET_CONFIG answered")
    if not config or "txBlocked" not in config:
        print("this node may be able to transmit; stopping here, no text was sent")
        await p.stop()
        return
    await p.send({"v": 1, "type": "SEND_TEXT", "messageId": "0000000000000001", "to": "ALL", "text": "TWR bench probe"})
    probe = await p.wait(lambda e: e.get("messageId") == "0000000000000001" and e["state"] in ("FAILED", "TRANSMITTING"))
    blocked = probe and probe["state"] == "FAILED" and probe.get("detail") == "RF_TX_DISABLED"
    check(blocked, "SEND_TEXT with RF TX disabled -> FAILED RF_TX_DISABLED", probe)
    if not blocked:
        print("this node may be able to transmit; stopping here")
        await p.stop()
        return
    text = "ünïcode ✓ नमस्ते " * 2
    for size in (11, 200):
        mid = new_id()
        await p.send({"v": 1, "type": "SEND_TEXT", "messageId": mid, "to": "VU2XYZ", "text": text}, size)
        check(await p.wait(lambda e: e.get("messageId") == mid and e["state"] == "FAILED"),
              f"{len(text.encode())}-byte UTF-8 text in {size}-byte fragments")
    rid = new_id()
    await p.send({"v": 1, "type": "REQUEST_PEER_STATUS", "requestId": rid, "to": "VU2XYZ"})
    check(await p.wait(lambda e: e.get("messageId") == rid and e["state"] == "FAILED"), "REQUEST_PEER_STATUS fails cleanly")

    ids = [new_id() for _ in range(20)]
    t = time.monotonic()
    for i, mid in enumerate(ids):
        await p.send({"v": 1, "type": "SEND_TEXT", "messageId": mid, "to": "ALL", "text": f"burst {i}"}, 200)
    got = [await p.wait(lambda e, m=mid: e.get("messageId") == m and e["state"] == "FAILED") for mid in ids]
    check(all(got), "burst of 20 texts all answered", f"{time.monotonic() - t:.1f} s")
    check(not p.bad, "no malformed notification", p.bad)

    # Reconnects, one of them in the middle of a transfer.
    for i in range(5):
        if i == 2:
            await p.client.write_gatt_char(COMMAND, p.fragments(b"x" * 100, 11)[0], response=True)
        await p.stop()
        await asyncio.sleep(1.0)
        device = await BleakScanner.find_device_by_filter(lambda d, a: SERVICE in a.service_uuids, timeout=10)
        if device is None:
            check(False, f"reconnect {i + 1}: node advertises again")
            return
        p = Phone(device)
        await p.start()
        ok = await p.wait(lambda e: e["type"] == "NODE_READY")
        await p.send({"v": 1, "type": "REQUEST_LOCAL_STATUS"})
        await asyncio.sleep(0.3)
        replay = [e for _, e in p.events if e["type"] == "MESSAGE_STATE"]
        check(ok and not any(e["type"] == "ERROR" for _, e in p.events), f"reconnect {i + 1}",
              f"{len(replay)} message states replayed")
    await p.stop()


asyncio.run(main())
print(f"\n{passed} passed, {failed} failed")
sys.exit(1 if failed or not passed else 0)
