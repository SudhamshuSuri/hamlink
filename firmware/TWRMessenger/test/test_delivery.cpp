// Delivery state machine: complete nodes on a simulated half-duplex channel that
// all of them share. Frames pass through the real TWM1 and AX.25 codecs. This is
// a protocol simulation, not evidence of RF communication.
#include <map>
#include "check.h"
#include "../src/messaging/delivery_manager.h"
using namespace twrm;

static const char* const CALLS[] = {"VU2AAA", "VU2BBB", "VU2CCC", "VU2DDD", "VU2EEE"};

static Ax25Address station(int i) {
    Ax25Address a;
    CHECK(ax25ParseStation(CALLS[i], 6, a));
    return a;
}

struct Node : DeliveryListener {
    DeliveryManager dm;
    int index;
    Ax25Address self;
    bool phone = true;       // phone connected and confirming messages
    std::vector<std::string> states;   // "id:STATE[/detail]"
    std::map<uint64_t, int> texts;     // deliveries per message id
    std::map<uint64_t, std::string> from;  // "CALL" or "CALL>ALL" per message id
    std::vector<uint64_t> confirm;
    std::vector<uint64_t> peerStatus;
    int sent = 0;
    // transmission in progress
    bool tx = false;
    Twm1Frame frame;
    std::vector<uint8_t> raw;
    uint32_t txStart = 0, txEnd = 0;
    std::vector<bool> heardBy;

    explicit Node(int i) : dm(*this, 11u * (uint32_t)(i + 1)), index(i), self(station(i)) { dm.setTxEnabled(true); }
    void onMessageState(uint64_t i, MessageState s, const char* d) override {
        states.push_back(std::to_string(i) + ":" + messageStateName(s) + (d ? std::string("/") + d : ""));
    }
    void onIncomingText(const Ax25Address& f, bool all, uint64_t i, const uint8_t*, size_t) override {
        if (!phone) return;
        texts[i]++;
        from[i] = std::string(f.call) + (all ? ">ALL" : "");
        confirm.push_back(i);
    }
    void onPeerStatus(const Ax25Address& f, uint64_t i, const StatusInfo& s) override {
        CHECK(!strcmp(s.callsign, f.call) && !ax25AddressEquals(f, self));
        peerStatus.push_back(i);
    }
    void fillLocalStatus(StatusInfo& s) override {
        strcpy(s.callsign, self.call);
        strcpy(s.firmwareVersion, "0.1.0");
    }
    int count(const std::string& s) const { int n = 0; for (auto& x : states) n += x == s; return n; }
};

struct Sim {
    std::vector<Node*> nodes;
    Node &a, &b;
    uint32_t now = 0xFFFFF000u;  // start close to the millis() wrap-around
    std::vector<Twm1Type> dropAtoB, dropBtoA;  // node b / node a misses the next frame of this type
    bool cut = false;
    int collisions = 0;

    explicit Sim(int n = 2) : nodes(make(n)), a(*nodes[0]), b(*nodes[1]) {}
    ~Sim() { for (Node* n : nodes) delete n; }
    static std::vector<Node*> make(int n) {
        std::vector<Node*> v;
        for (int i = 0; i < n; i++) v.push_back(new Node(i));
        return v;
    }
    // Silence and PTT lead, flags and frame, PTT tail.
    static uint32_t airtime(const Twm1Frame& f) { return 118 + (uint32_t)(296 + (32 + f.len) * 8 * 21 / 20) * 1000 / 1200 + 25; }
    static bool take(std::vector<Twm1Type>& v, Twm1Type t) {
        for (size_t i = 0; i < v.size(); i++) if (v[i] == t) { v.erase(v.begin() + (long)i); return true; }
        return false;
    }
    void receive(Node& n, const Node& sender) {
        Ax25FrameInfo info;
        const Ax25DecodeResult r = ax25DecodeUi(sender.raw.data(), sender.raw.size(), n.self, info);
        if (r != Ax25DecodeResult::Ok) {
            CHECK(r == Ax25DecodeResult::NotForMe);
            n.dm.onOverheard(now);
            return;
        }
        if ((&n == &b && &sender == &a && take(dropAtoB, sender.frame.type)) ||
            (&n == &a && &sender == &b && take(dropBtoA, sender.frame.type))) return;
        Twm1Frame f;
        CHECK(twm1Decode(info.info, info.infoLen, f) == Twm1Result::Ok);
        n.dm.onFrame(info.source, info.broadcast, f, now);
    }
    void step(Node& n) {
        if (n.tx && (int32_t)(now - n.txEnd) >= 0) {
            n.tx = false;
            n.dm.onTxDone(true, now);
            for (Node* o : nodes) if (o != &n && n.heardBy[(size_t)o->index] && !cut) receive(*o, n);
        }
        // Carrier detect needs about 120 ms of modulation after the silent lead.
        bool busy = false, others = false;
        for (Node* o : nodes) {
            if (o == &n || !o->tx) continue;
            others = true;
            busy |= !cut && (int32_t)(now - (o->txStart + 118 + 120)) >= 0;
        }
        if (n.tx) busy = false;
        n.dm.tick(now, busy);
        Ax25Address to;
        Twm1Frame f;
        if (!n.tx && n.dm.nextTx(now, busy, to, f)) {
            n.tx = true;
            n.sent++;
            n.frame = f;
            n.txStart = now;
            n.txEnd = now + airtime(f);
            uint8_t info[TWM1_MAX_FRAME];
            n.raw.assign(AX25_MAX_FRAME, 0);
            const size_t il = twm1Encode(f, info, sizeof(info));
            n.raw.resize(ax25EncodeUi(to, n.self, info, il, n.raw.data(), n.raw.size()));
            CHECK(il > 0 && !n.raw.empty());
            // Overlapping transmissions destroy each other for everybody.
            n.heardBy.assign(nodes.size(), !others);
            if (others) collisions++;
            for (Node* o : nodes) if (o != &n && o->tx) o->heardBy.assign(nodes.size(), false);
        }
        for (uint64_t i : n.confirm) n.dm.submitPhoneReceipt(i);
        n.confirm.clear();
    }
    void run(uint32_t ms) {
        for (uint32_t t = 0; t < ms; t += 10, now += 10) for (Node* n : nodes) step(*n);
    }
    SubmitResult send(Node& from, uint64_t id, const Ax25Address& to) {
        return from.dm.submitText(to, id, (const uint8_t*)"hi", 2);
    }
    SubmitResult send(Node& n, uint64_t id) { return send(n, id, &n == &a ? b.self : a.self); }
    SubmitResult sendAll(Node& n, uint64_t id) { return send(n, id, ax25Broadcast()); }
};

static void test_group() {
    {  // One transmission reaches everybody. No ACK, no receipt, no retry.
        Sim s(5);
        CHECK(s.sendAll(s.a, 1) == SubmitResult::Accepted);
        s.run(20000);
        CHECK((s.a.states == std::vector<std::string>{"1:QUEUED", "1:TRANSMITTING", "1:SENT"}));
        CHECK(s.a.sent == 1 && s.a.texts.empty());
        for (int i = 1; i < 5; i++) CHECK(s.nodes[i]->sent == 0 && s.nodes[i]->texts[1] == 1 && s.nodes[i]->from[1] == "VU2AAA>ALL");
    }
    {  // Nobody in range: the sender cannot know and says only SENT.
        Sim s;
        s.cut = true;
        s.sendAll(s.a, 1);
        s.run(20000);
        CHECK(s.a.sent == 1 && s.a.states.back() == "1:SENT");
    }
    {  // Messages to one station stay out of the other apps.
        Sim s(4);
        s.send(s.a, 1, s.nodes[2]->self);
        s.run(8000);
        CHECK(s.a.states.back() == "1:DELIVERED" && s.nodes[2]->from[1] == "VU2AAA");
        CHECK(s.b.texts.empty() && s.nodes[3]->texts.empty() && s.b.sent == 0 && s.nodes[3]->sent == 0);
    }
    {  // Without a phone the newest 16 are kept, and they do not use up the
       // room for direct messages.
        Sim s;
        s.b.phone = false;
        for (uint64_t i = 1; i <= 20; i++) { s.sendAll(s.a, i); s.run(8000); }
        CHECK(s.b.dm.pendingIncoming() == 16);
        s.send(s.a, 100);
        s.run(3000);
        CHECK(s.a.count("100:AWAITING_PHONE") == 1);
        s.b.phone = true;
        s.b.dm.replay();
        s.run(8000);
        for (uint64_t i = 1; i <= 20; i++) CHECK(s.b.texts[i] == (i > 4 ? 1 : 0));
        CHECK(s.a.states.back() == "100:DELIVERED" && s.b.dm.pendingIncoming() == 0);
        s.b.dm.replay();
        s.run(100);
        CHECK(s.b.texts[20] == 1);
    }
    {  // Status of everybody at once is refused, and requests or ACKs that
       // arrive on the group address are ignored.
        Sim s;
        CHECK(s.a.dm.submitStatusRequest(ax25Broadcast(), 5) == SubmitResult::Invalid);
        Twm1Frame f;
        f.type = Twm1Type::StatusRequest;
        f.id = 9;
        s.b.dm.onFrame(s.a.self, true, f, s.now);
        s.run(5000);
        CHECK(s.b.sent == 0);
    }
    {  // ACKs, receipts and errors count only from the station addressed.
        Sim s(3);
        s.cut = true;
        s.send(s.a, 1);
        s.run(1200);
        Twm1Frame f;
        f.id = 1;
        f.type = Twm1Type::ProtocolError;
        f.len = 1;
        f.payload[0] = 2;
        s.a.dm.onFrame(s.nodes[2]->self, false, f, s.now);
        f.type = Twm1Type::RadioAck;
        f.payload[0] = 0;
        s.a.dm.onFrame(s.nodes[2]->self, false, f, s.now);
        f.type = Twm1Type::PhoneDeliveryReceipt;
        f.len = 0;
        s.a.dm.onFrame(s.nodes[2]->self, false, f, s.now);
        s.run(30000);
        CHECK(s.a.states.back() == "1:FAILED/NO_RADIO_ACK" && s.a.sent == 3);
    }
    {  // The same id from two stations is two messages.
        Sim s(3);
        s.send(s.a, 7, s.nodes[2]->self);
        s.run(8000);
        s.send(s.b, 7, s.nodes[2]->self);
        s.run(8000);
        CHECK(s.nodes[2]->texts[7] == 2 && s.b.states.back() == "7:DELIVERED");
    }
    {  // A busy channel: a third station that has something to say never
       // tramples on the ACK of the exchange it overhears.
        for (int offset = 0; offset < 1600; offset += 50) {
            Sim s(3);
            s.send(s.a, 1);
            s.run(300);  // everybody hears the carrier
            s.run((uint32_t)offset);
            s.sendAll(*s.nodes[2], 2);
            s.run(12000);
            CHECK(s.collisions == 0 && s.a.sent == 1 && s.a.states.back() == "1:DELIVERED");
            CHECK(s.a.texts[2] == 1 && s.b.texts[2] == 1);
        }
    }
    {  // Five stations chat to everybody and to each other for a long time.
        Sim s(5);
        uint32_t x = 4242;
        auto rnd = [&](uint32_t n) { x ^= x << 13; x ^= x >> 17; x ^= x << 5; return x % n; };
        uint64_t id = 0;
        int direct = 0, delivered = 0, failed = 0, unconfirmed = 0, wrong = 0, group = 0, heard = 0;
        std::vector<std::pair<int, int>> log(1, {0, 0});  // per id: sender, addressee (-1 = all)
        for (int i = 0; i < 400; i++) {
            const int from = (int)rnd(5), to = rnd(2) ? -1 : (from + 1 + (int)rnd(4)) % 5;
            if (s.send(*s.nodes[(size_t)from], ++id, to < 0 ? ax25Broadcast() : station(to)) != SubmitResult::Accepted) id--;
            else log.push_back({from, to});
            s.run(1000 + rnd(14000));
        }
        s.run(60000);
        for (uint64_t i = 1; i <= id; i++) {
            const int from = log[i].first, to = log[i].second;
            const std::string n = std::to_string(i);
            for (int k = 0; k < 5; k++) {
                const int got = s.nodes[(size_t)k]->texts[i];
                if (k == from || (to >= 0 && k != to)) wrong += got != 0;
                else wrong += got > 1;
                if (to < 0 && k != from) heard += got;
            }
            if (to < 0) { group++; wrong += s.nodes[(size_t)from]->count(n + ":SENT") != 1; continue; }
            direct++;
            const bool d = s.nodes[(size_t)from]->count(n + ":DELIVERED") == 1;
            delivered += d;
            failed += s.nodes[(size_t)from]->count(n + ":FAILED/NO_RADIO_ACK");
            // Received, but the receipt (sent once) was lost: must not claim more.
            const bool u = !d && s.nodes[(size_t)from]->count(n + ":AWAITING_PHONE") == 1;
            unconfirmed += u;
            wrong += (d || u) && s.nodes[(size_t)to]->texts[i] != 1;
        }
        printf("  5 stations: %d direct, %d delivered, %d received but unconfirmed, %d failed; %d to all, %.1f %% of copies heard; %d collisions\n", direct,
               delivered, unconfirmed, failed, group, 100.0 * heard / (group * 4), s.collisions);
        CHECK(wrong == 0 && delivered + unconfirmed + failed == direct && delivered >= direct * 95 / 100 && heard >= group * 4 * 90 / 100);
    }
}

void test_delivery() {
    test_group();
    {  // Happy path, exact order of the states shown to the user.
        Sim s;
        CHECK(s.send(s.a, 1) == SubmitResult::Accepted);
        s.run(6000);
        CHECK((s.a.states == std::vector<std::string>{"1:QUEUED", "1:TRANSMITTING", "1:RF_RECEIVED", "1:AWAITING_PHONE", "1:DELIVERED"}));
        CHECK(s.b.texts[1] == 1 && s.a.sent == 1 && s.b.sent == 2);
    }
    {  // Nobody answers: three attempts, then FAILED, then silence.
        Sim s;
        s.cut = true;
        s.send(s.a, 1);
        s.run(60000);
        CHECK(s.a.sent == 3 && s.a.count("1:TRANSMITTING") == 3 && s.a.states.back() == "1:FAILED/NO_RADIO_ACK");
        CHECK(!s.a.dm.txPending());
    }
    {  // Lost ACK: retransmission is acknowledged again but delivered once.
        Sim s;
        s.b.phone = false;
        s.dropBtoA = {Twm1Type::RadioAck};
        s.send(s.a, 1);
        s.run(10000);
        CHECK(s.a.sent == 2 && s.a.count("1:AWAITING_PHONE") == 1 && s.b.dm.pendingIncoming() == 1);
        s.b.phone = true;  // phone B comes back: message is replayed, then DELIVERED
        s.b.dm.replay();
        s.run(5000);
        CHECK(s.b.texts[1] == 1 && s.a.states.back() == "1:DELIVERED" && s.b.dm.pendingIncoming() == 0);
    }
    {  // ACK and receipt both lost: the duplicate triggers both again.
        Sim s;
        s.dropBtoA = {Twm1Type::RadioAck, Twm1Type::PhoneDeliveryReceipt};
        s.send(s.a, 1);
        s.run(15000);
        CHECK(s.b.texts[1] == 1 && s.a.states.back() == "1:DELIVERED");
    }
    {  // Receipt heard without the ACK counts as delivery.
        Sim s;
        s.dropBtoA = {Twm1Type::RadioAck};
        s.send(s.a, 1);
        s.run(3000);
        CHECK(s.a.states.back() == "1:DELIVERED" && s.a.sent == 1);
    }
    {  // Receipt after the grace period, with another message in between.
        Sim s;
        s.b.phone = false;
        s.send(s.a, 1);
        s.run(20000);
        s.send(s.a, 2);
        s.run(5000);
        CHECK(s.a.count("2:AWAITING_PHONE") == 1);
        s.b.phone = true;
        s.b.dm.replay();
        s.run(10000);
        CHECK(s.a.count("1:DELIVERED") == 1 && s.a.count("2:DELIVERED") == 1);
        CHECK(s.b.texts[1] == 1 && s.b.texts[2] == 1);
    }
    {  // Bounded queues.
        Sim s;
        for (uint64_t i = 1; i <= 4; i++) CHECK(s.send(s.a, i) == SubmitResult::Accepted);
        CHECK(s.send(s.a, 5) == SubmitResult::QueueFull);
        CHECK(s.send(s.a, 3) == SubmitResult::AlreadyKnown);
        s.run(40000);
        for (uint64_t i = 1; i <= 4; i++) CHECK(s.b.texts[i] == 1 && s.a.count(std::to_string(i) + ":DELIVERED") == 1);
    }
    {  // Receiver full with no phone: ninth message is refused, not lost silently.
        Sim s;
        s.b.phone = false;
        for (uint64_t i = 1; i <= 9; i++) { s.send(s.a, i); s.run(25000); }
        CHECK(s.b.dm.pendingIncoming() == 8 && s.a.count("9:FAILED/NO_RADIO_ACK") == 1);
        s.b.phone = true;
        s.b.dm.replay();
        s.run(30000);
        for (uint64_t i = 1; i <= 8; i++) CHECK(s.b.texts[i] == 1 && s.a.count(std::to_string(i) + ":DELIVERED") == 1);
    }
    {  // Status request, including a lost ACK and response.
        Sim s;
        CHECK(s.a.dm.submitStatusRequest(s.b.self, 77) == SubmitResult::Accepted);
        s.run(6000);
        CHECK(s.a.peerStatus == std::vector<uint64_t>{77} && s.a.states.empty());
        s.dropBtoA = {Twm1Type::RadioAck, Twm1Type::StatusResponse};
        s.a.dm.submitStatusRequest(s.b.self, 78);
        s.run(12000);
        CHECK((s.a.peerStatus == std::vector<uint64_t>{77, 78}));
    }
    {  // Both sides start at the same moment: collision, then recovery.
        Sim s;
        s.send(s.a, 1);
        s.send(s.b, 2);
        s.run(40000);
        CHECK(s.a.states.back() == "1:DELIVERED" && s.b.states.back() == "2:DELIVERED");
        CHECK(s.b.texts[1] == 1 && s.a.texts[2] == 1);
    }
    {  // Terminal states missed while the phone was away are replayed.
        Sim s;
        s.send(s.a, 1);
        s.run(6000);
        s.a.states.clear();
        s.a.dm.replay();
        CHECK(s.a.states == std::vector<std::string>{"1:DELIVERED"});
    }
    {  // TX disabled: nothing is ever transmitted and the phone is told why.
        Sim s;
        s.a.dm.setTxEnabled(false);
        CHECK(s.send(s.a, 1) == SubmitResult::TxDisabled);
        CHECK(s.a.dm.submitStatusRequest(s.b.self, 2) == SubmitResult::TxDisabled);
        s.send(s.b, 3);
        s.run(30000);
        CHECK(s.a.sent == 0 && s.a.states[0] == "1:FAILED/RF_TX_DISABLED" && s.a.texts[3] == 1);
    }
    {  // Protocol errors are rate limited and end a hopeless exchange.
        Sim s;
        s.cut = true;
        s.send(s.a, 5);
        s.run(1500);
        Twm1Frame e;
        e.type = Twm1Type::ProtocolError;
        e.id = 5;
        e.len = 1;
        e.payload[0] = 2;
        s.a.dm.onFrame(s.b.self, false, e, s.now);
        CHECK(s.a.states.back() == "5:FAILED/PEER_REJECTED");
        for (int i = 0; i < 10; i++) s.b.dm.onUndecodable(s.a.self, Twm1Result::UnknownType, 100 + (uint64_t)i, s.now);
        s.run(4000);
        CHECK(s.b.sent == 1);
    }
    {  // Lossy channel soak: 30 % of frames vanish, 200 messages in both directions.
        Sim s;
        uint32_t x = 99;
        int delivered = 0, failed = 0, dup = 0, falseDelivered = 0;
        for (uint64_t i = 1; i <= 200; i++) {
            Node& n = i % 2 ? s.a : s.b;
            Node& p = i % 2 ? s.b : s.a;
            for (int t = 1; t <= 3; t++) {
                x ^= x << 13; x ^= x >> 17; x ^= x << 5;
                if (x % 100 < 30) (i % 2 ? s.dropAtoB : s.dropBtoA).push_back(Twm1Type::TextMessage);
                x ^= x << 13; x ^= x >> 17; x ^= x << 5;
                if (x % 100 < 30) (i % 2 ? s.dropBtoA : s.dropAtoB).push_back(Twm1Type::RadioAck);
            }
            s.send(n, i);
            s.run(35000);
            s.dropAtoB.clear();
            s.dropBtoA.clear();
            const bool d = n.count(std::to_string(i) + ":DELIVERED") == 1;
            delivered += d;
            failed += n.count(std::to_string(i) + ":FAILED/NO_RADIO_ACK");
            dup += p.texts[i] > 1;
            falseDelivered += d && p.texts[i] != 1;
        }
        printf("  soak: %d delivered, %d reported failed, %d duplicates\n", delivered, failed, dup);
        CHECK(delivered + failed == 200 && dup == 0 && falseDelivered == 0 && delivered > 170);
    }
}
