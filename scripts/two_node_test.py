#!/usr/bin/env python3
"""End-to-end test: this computer plays the phones of two real nodes.

THIS TRANSMITS. Both nodes need an antenna, a charged battery, different
callsigns, the same authorized frequency and RF TX switched on.

    python3 two_node_test.py --transmit [rounds]

Each round sends one message to everybody and one direct message each way and
checks every step up to DELIVERED. Needs `pip install bleak`.
"""
import asyncio
import json
import os
import struct
import sys
import time

from bleak import BleakClient, BleakScanner

SERVICE, COMMAND, EVENT = ("7d2b000%d-7a5e-4e6b-9f68-8c0d5a2b0000" % i for i in (1, 2, 3))
t0 = time.monotonic()
results = {}


def log(*a):
    print(f"{time.monotonic() - t0:7.2f}", *a, flush=True)


def count(name, ok, extra=""):
    good, total = results.get(name, (0, 0))
    results[name] = (good + bool(ok), total + 1)
    log("PASS" if ok else "FAIL", name, extra)


class Phone:
    def __init__(self, device):
        self.client, self.parts, self.events, self.tid, self.call = BleakClient(device), [], [], 0, "?"

    def on_notify(self, _, data):
        data = bytes(data)
        _, _, _, idx, cnt, total = struct.unpack(">2sBHBBH", data[:9])
        if idx == 0:
            self.parts = []
        self.parts.append(data[9:])
        if idx != cnt - 1:
            return
        raw = b"".join(self.parts)
        if len(raw) != total:
            log(self.call, "broken notification")
            return
        e = json.loads(raw)
        self.events.append(e)
        if e["type"] == "NODE_READY":
            self.call = e["callsign"]
        if e["type"] == "INCOMING_TEXT":  # the app shows it and answers with a receipt
            asyncio.get_running_loop().create_task(
                self.send({"v": 1, "type": "PHONE_DELIVERY_RECEIPT", "messageId": e["messageId"]}))

    async def start(self):
        await self.client.connect()
        await self.client.start_notify(EVENT, self.on_notify)
        await self.wait(lambda e: e["type"] == "NODE_READY", 5)

    async def send(self, obj):
        raw = json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode()
        self.tid = self.tid % 65535 + 1
        size = max(11, self.client.mtu_size - 12)
        parts = [raw[i:i + size] for i in range(0, len(raw), size)]
        for i, c in enumerate(parts):
            await self.client.write_gatt_char(
                COMMAND, struct.pack(">2sBHBBH", b"TW", 1, self.tid, i, len(parts), len(raw)) + c, response=True)

    async def wait(self, pred, timeout):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            for e in self.events:
                if pred(e):
                    return e
            await asyncio.sleep(0.02)
        return None


async def text(a, b, to, body):
    mid = os.urandom(8).hex()
    kind = "everybody" if to == "ALL" else "direct"
    start = time.monotonic()
    await a.send({"v": 1, "type": "SEND_TEXT", "messageId": mid, "to": to, "text": body})
    final = {"FAILED", "SENT"} if to == "ALL" else {"FAILED", "DELIVERED"}
    end = await a.wait(lambda e: e["type"] == "MESSAGE_STATE" and e["messageId"] == mid and e["state"] in final, 40)
    got = await b.wait(lambda e: e["type"] == "INCOMING_TEXT" and e["messageId"] == mid, 3)
    states = [e["state"] + (":" + e["detail"] if e.get("detail") else "")
              for e in a.events if e.get("messageId") == mid and e["type"] == "MESSAGE_STATE"]
    ok = got and got["text"] == body and got["from"] == a.call and end and end["state"] != "FAILED"
    count(f"{kind} {a.call} -> {b.call}", ok, f"{time.monotonic() - start:.1f} s {' > '.join(states)}"
          + ("" if got else "  (never arrived on the other phone)"))
    await asyncio.sleep(1.5)


async def main(rounds):
    found = await BleakScanner.discover(timeout=8, return_adv=True, service_uuids=[SERVICE])
    nodes = [d for d, a in found.values() if SERVICE in a.service_uuids]
    if len(nodes) != 2:
        sys.exit(f"need exactly 2 nodes, found {[d.name for d in nodes]}")
    phones = [Phone(d) for d in nodes]
    configs = []
    for p in phones:
        await p.start()
        await p.send({"v": 1, "type": "GET_CONFIG"})
        c = await p.wait(lambda e: e["type"] == "CONFIG", 4)
        log(p.client.name if hasattr(p.client, "name") else "", c)
        configs.append(c)
    a, b = phones
    if not all(configs) or any("txBlocked" in c for c in configs) or configs[0]["freqHz"] != configs[1]["freqHz"] \
            or a.call == b.call:
        sys.exit("both nodes need TX enabled, the same frequency and different callsigns")
    for i in range(1, rounds + 1):
        for x, y in ((a, b), (b, a)):
            await text(x, y, "ALL", f"Hello world {i} from {x.call}")
            await text(x, y, y.call, f"Hello {y.call}, direct test {i} ✓")
    for x, y in ((a, b), (b, a)):
        rid = os.urandom(8).hex()
        await x.send({"v": 1, "type": "REQUEST_PEER_STATUS", "requestId": rid, "to": y.call})
        s = await x.wait(lambda e: e["type"] == "PEER_STATUS" and e["requestId"] == rid, 20)
        count(f"peer status {x.call} asks {y.call}", s, s)
        await asyncio.sleep(1.5)
    for p in phones:
        await p.client.disconnect()
    print()
    for name, (good, total) in results.items():
        print(f"{name}: {good}/{total}")
    sys.exit(0 if all(g == t for g, t in results.values()) else 1)


if "--transmit" not in sys.argv:
    sys.exit(__doc__)
numbers = [int(x) for x in sys.argv[1:] if x.isdigit()]
asyncio.run(main(numbers[0] if numbers else 3))
