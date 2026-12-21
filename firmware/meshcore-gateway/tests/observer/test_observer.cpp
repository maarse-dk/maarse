// Native tests for the observer publisher. No network: everything runs against an in-memory fake broker.
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <map>
#include <set>
#include "../../firmware/maarse_repeater/observer/Codec.h"
#include "../../firmware/maarse_repeater/observer/Json.h"
#include "../../firmware/maarse_repeater/observer/Jwt.h"
#include "../../firmware/maarse_repeater/observer/Messages.h"
#include "../../firmware/maarse_repeater/observer/Mqtt.h"
#include "../../firmware/maarse_repeater/observer/ObserverConfig.h"
#include "../../firmware/maarse_repeater/observer/Publisher.h"
#include "../../firmware/maarse_repeater/observer/Url.h"
#include "../../firmware/maarse_repeater/observer/WebSocket.h"
extern "C" {
#include "../../src/lib/ed25519/ed_25519.h"
}

using namespace maarse::obs;

static int g_fail = 0, g_checks = 0;
#define CHECK(c) do { g_checks++; if (!(c)) { g_fail++; printf("  FAIL %s:%d: %s\n", __FILE__, __LINE__, #c); } } while (0)
#define CHECK_EQ(a, b) do { g_checks++; std::string _a = (a), _b = (b); if (_a != _b) { g_fail++; printf("  FAIL %s:%d:\n    got:  %s\n    want: %s\n", __FILE__, __LINE__, _a.c_str(), _b.c_str()); } } while (0)

// ---------- fakes ----------
class TestSigner : public Signer {
public:
  TestSigner() { uint8_t seed[32]; for (int i = 0; i < 32; i++) seed[i] = uint8_t(i + 1); ed25519_create_keypair(pub, priv, seed); }
  const uint8_t* publicKey() const override { return pub; }
  void sign(uint8_t out[64], const uint8_t* m, size_t n) override { ed25519_sign(out, m, n, pub, priv); }
  bool verify(const uint8_t sig[64], const uint8_t* m, size_t n) override { return ed25519_verify(sig, m, n, pub) == 1; }
  uint8_t pub[32], priv[64];
};
struct FakeClock : ClockSource {
  bool sync = true; uint32_t secs = 1704110400;  // 2024-01-01T12:00:00Z
  bool synced() const override { return sync; }
  uint32_t unixSeconds() const override { return secs; }
  uint32_t microsOfSecond() const override { return 123456; }
};
struct Lcg : RandomSource { uint32_t s = 12345; uint32_t next32() override { s = s * 1664525u + 1013904223u; return s >> 3 ^ s; } };
struct ZeroRng : RandomSource { uint32_t next32() override { return 0; } };

// Stub for mesh::Packet: header bit0-1 route (0 TF,1 F,2 D,3 TD), bits2-5 payload type; byte1 path_len; then path, payload.
struct StubDecoder : PacketDecoder {
  int calls = 0;
  bool decode(const uint8_t* r, size_t n, PacketView& o) override {
    calls++;
    if (n < 2) return false;
    int route = r[0] & 3;
    o.payloadType = (r[0] >> 2) & 15;
    o.direct = route >= 2;
    o.route = o.direct ? 'D' : 'F';
    o.pathHashSize = (r[1] >> 6) + 1;
    o.pathHopCount = r[1] & 63;
    size_t pb = size_t(o.pathHashSize) * o.pathHopCount;
    if (2 + pb > n) return false;
    for (size_t i = 0; i < pb && i < sizeof o.path; i++) o.path[i] = r[2 + i];
    o.payloadLen = uint16_t(n - 2 - pb);
    for (int i = 0; i < 8; i++) o.hash[i] = uint8_t(0xA0 + i);
    if (o.payloadType == 4 && o.payloadLen >= 32) { o.hasAdvertKey = true; memcpy(o.advertKey, r + 2 + pb, 32); }
    return true;
  }
};

struct Link {
  std::vector<uint8_t> c2s, s2c;
  bool serverClosed = false, clientClosed = false;
  bool stallWrites = false;  // client writes accepted: 0 bytes
  std::string host; uint16_t port = 0; bool tls = false;
  LinkDiag fail; bool hasFail = false;  // what a real transport would report (TLS error, heap gate ...)
  bool hang = false;                    // connect never completes
};
class FakeStream : public Transport {
public:
  explicit FakeStream(std::shared_ptr<Link> l, bool* reachable) : l_(l), reach_(reachable) {}
  bool open(const char* h, uint16_t p, bool t) override { l_->host = h; l_->port = p; l_->tls = t; st_ = l_->hang ? LinkState::Connecting : *reach_ ? LinkState::Open : LinkState::Failed; return true; }
  bool failure(LinkDiag& o) override { if (!l_->hasFail) return false; o = l_->fail; return true; }
  FailStage progress() override { return FailStage::Tls; }
  LinkState state() override { return l_->serverClosed && l_->s2c.empty() ? LinkState::Closed : st_; }  // like a socket: unread data first
  size_t write(const uint8_t* d, size_t n) override { if (l_->stallWrites || st_ != LinkState::Open) return 0; l_->c2s.insert(l_->c2s.end(), d, d + n); return n; }
  size_t read(uint8_t* b, size_t cap) override { size_t n = std::min(cap, l_->s2c.size()); for (size_t i = 0; i < n; i++) b[i] = l_->s2c[i]; l_->s2c.erase(l_->s2c.begin(), l_->s2c.begin() + n); return n; }
  void close() override { l_->clientClosed = true; }
private:
  std::shared_ptr<Link> l_; bool* reach_; LinkState st_ = LinkState::Closed;
};

static std::string b64urlDecode(const std::string& s) {
  std::string out; uint32_t acc = 0; int bits = 0;
  for (char c : s) {
    int v = c >= 'A' && c <= 'Z' ? c - 'A' : c >= 'a' && c <= 'z' ? c - 'a' + 26 : c >= '0' && c <= '9' ? c - '0' + 52 : c == '-' ? 62 : 63;
    acc = (acc << 6) | v; bits += 6;
    if (bits >= 8) { bits -= 8; out += char((acc >> bits) & 0xFF); }
  }
  return out;
}

struct Published { std::string topic, payload; uint8_t qos; bool retain, dup; };
struct Session {
  std::shared_ptr<Link> link;
  bool ws = false, wsDone = false, connected = false;
  std::vector<uint8_t> raw, mqttBytes;
  mqtt::Decoder dec;
  mqtt::ConnectOptions connect;
  std::string upgradeRequest;
  bool sawUnmaskedClientFrame = false;
  uint32_t connectedAtMs = 0;
};

// Fake broker: accepts links, speaks WebSocket (when the client sends an HTTP upgrade) and MQTT 3.1.1.
class FakeBroker : public TransportFactory {
public:
  bool reachable = true;
  bool refuse = false;      // CONNACK code 5
  bool ack = true;          // send PUBACK
  bool pong = true;         // answer PINGREQ
  bool verifyJwt = true;
  std::string expectAudience;
  uint32_t nowMs = 0;
  std::vector<std::unique_ptr<Session>> sessions;
  std::vector<Published> published;
  std::vector<uint32_t> connectTimes;  // nowMs at each CONNECT
  std::vector<std::string> jwtErrors;
  std::vector<std::string> tokens;
  int pings = 0;
  bool stallNewLinks = false;
  int refuseCode = 5;                 // CONNACK code when refuse is set
  std::string upgradeStatus;          // e.g. "403 Forbidden": answer the WebSocket upgrade with this instead of 101
  bool silentClose = false;           // close right after CONNECT without a CONNACK
  bool newLinkHangs = false;          // connect never finishes
  LinkDiag newLinkFail; bool newLinkHasFail = false;

  std::unique_ptr<Transport> createStream() override {
    auto s = std::make_unique<Session>();
    s->link = std::make_shared<Link>();
    s->link->stallWrites = stallNewLinks;
    s->link->hang = newLinkHangs; s->link->fail = newLinkFail; s->link->hasFail = newLinkHasFail;
    auto t = std::make_unique<FakeStream>(s->link, &reachable);
    sessions.push_back(std::move(s));
    return t;
  }

  void checkJwt(const mqtt::ConnectOptions& c) {
    size_t d1 = c.password.find('.'), d2 = c.password.rfind('.');
    if (d1 == std::string::npos || d1 == d2) { jwtErrors.push_back("token shape"); return; }
    std::string header = c.password.substr(0, d1), payloadB = c.password.substr(d1 + 1, d2 - d1 - 1), sigHex = c.password.substr(d2 + 1);
    std::string payload = b64urlDecode(payloadB);
    size_t k = payload.find("\"publicKey\":\"");
    std::string pubHex = payload.substr(k + 13, 64);
    uint8_t pub[32], sig[64];
    if (!fromHex(pubHex, pub, 32) || !fromHex(sigHex, sig, 64)) { jwtErrors.push_back("hex"); return; }
    for (char ch : sigHex) if (ch >= 'a' && ch <= 'f') jwtErrors.push_back("signature not uppercase");
    std::string signing = header + "." + payloadB;
    if (!ed25519_verify(sig, reinterpret_cast<const uint8_t*>(signing.data()), signing.size(), pub)) jwtErrors.push_back("bad signature");
    if (c.username != "v1_" + pubHex) jwtErrors.push_back("username");
    if (!expectAudience.empty() && payload.find("\"aud\":\"" + expectAudience + "\"") == std::string::npos) jwtErrors.push_back("audience");
    tokens.push_back(payload);
  }

  void sendMqtt(Session& s, const std::vector<uint8_t>& b) {
    if (s.ws) wsEncodeFrame(2, b.data(), b.size(), false, 0, s.link->s2c);
    else s.link->s2c.insert(s.link->s2c.end(), b.begin(), b.end());
  }

  void pump() {
    for (auto& sp : sessions) {
      Session& s = *sp;
      Link& l = *s.link;
      if (l.clientClosed || l.serverClosed) continue;
      s.raw.insert(s.raw.end(), l.c2s.begin(), l.c2s.end());
      l.c2s.clear();
      if (!s.wsDone && !s.ws && s.raw.size() >= 4 && std::memcmp(s.raw.data(), "GET ", 4) == 0) s.ws = true;
      if (s.ws && !s.wsDone) {
        std::string h(s.raw.begin(), s.raw.end());
        size_t e = h.find("\r\n\r\n");
        if (e == std::string::npos) continue;
        s.upgradeRequest = h.substr(0, e);
        size_t k = h.find("Sec-WebSocket-Key: ");
        std::string key = h.substr(k + 19, h.find("\r\n", k) - k - 19);
        std::string resp = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + wsAcceptFor(key) +
                           "\r\nSec-WebSocket-Protocol: mqtt\r\n\r\n";
        if (!upgradeStatus.empty()) resp = "HTTP/1.1 " + upgradeStatus + "\r\nServer: test\r\n\r\n";
        l.s2c.insert(l.s2c.end(), resp.begin(), resp.end());
        s.raw.erase(s.raw.begin(), s.raw.begin() + e + 4);
        s.wsDone = true;
      }
      if (s.ws) {
        WsFrame f;
        while (wsDecodeFrame(s.raw, f)) {
          if (!f.masked) s.sawUnmaskedClientFrame = true;
          if (f.opcode == 2) s.dec.feed(f.payload.data(), f.payload.size());
        }
      } else { s.dec.feed(s.raw.data(), s.raw.size()); s.raw.clear(); }
      mqtt::Packet p;
      while (s.dec.next(p)) {
        std::vector<uint8_t> out;
        if (p.type == mqtt::CONNECT) {
          mqtt::parseConnect(p, s.connect);
          connectTimes.push_back(nowMs);
          if (verifyJwt && !s.connect.password.empty()) checkJwt(s.connect);
          if (silentClose) { l.serverClosed = true; break; }
          if (refuse) { mqtt::encodeConnAck(uint8_t(refuseCode), out); sendMqtt(s, out); l.serverClosed = true; break; }
          s.connected = true; s.connectedAtMs = nowMs;
          mqtt::encodeConnAck(0, out); sendMqtt(s, out);
        } else if (p.type == mqtt::PUBLISH) {
          mqtt::PublishInfo pi; mqtt::parsePublish(p, pi);
          published.push_back({pi.topic, pi.payload, pi.qos, pi.retain, pi.dup});
          if (pi.qos == 1 && ack) { mqtt::encodePubAck(pi.packetId, out); sendMqtt(s, out); }
        } else if (p.type == mqtt::PINGREQ) {
          pings++;
          if (pong) { mqtt::encodePingResp(out); sendMqtt(s, out); }
        }
      }
    }
  }
  int connects() const { return int(connectTimes.size()); }
  const Published* find(const std::string& topic) const { for (auto& p : published) if (p.topic == topic) return &p; return nullptr; }
  int count(const std::string& topic) const { int n = 0; for (auto& p : published) if (p.topic == topic) n++; return n; }
};

struct Rig {
  TestSigner signer; FakeClock clock; Lcg rng; StubDecoder dec; FakeBroker broker; ObserverConfig cfg;
  std::unique_ptr<ObserverPublisher> pub; uint32_t t = 0;
  std::vector<std::string> logLines;
  static void logSink(void* c, const char* l) { static_cast<Rig*>(c)->logLines.push_back(l); }
  void build(QueueLimits lim = QueueLimits()) {
    PublisherDeps d; d.log = &Rig::logSink; d.logCtx = this; d.signer = &signer; d.clock = &clock; d.rng = &rng; d.factory = &broker; d.decoder = &dec;
    pub.reset(new ObserverPublisher(cfg, d, lim));
  }
  void run(uint32_t ms, uint32_t step = 100) {
    for (uint32_t e = t + ms; t < e; t += step) { broker.nowMs = t; pub->tick(t); broker.pump(); pub->tick(t); broker.pump(); }
  }
};

static const char* kMeshview = "wss://mqtt.meshview.dk:443/mqtt";
static void meshviewCfg(ObserverConfig& c, const std::string& ownerHex) {
  std::string e;
  CHECK(applyObserverSet(c, "mqtt.iata", "CPH", &e));
  CHECK(applyObserverSet(c, "mqtt1.preset", "custom", &e));
  CHECK(applyObserverSet(c, "mqtt1.server", kMeshview, &e));
  CHECK(applyObserverSet(c, "mqtt1.audience", "mqtt.meshview.dk", &e));
  CHECK(applyObserverSet(c, "mqtt1.topic", "meshcore/{iata}/{device}/{type}", &e));
  CHECK(applyObserverSet(c, "mqtt.owner", ownerHex, &e));
  c.origin = "Maarse-Test";
}
static std::string pubHex(Rig& r) { return toHexUpper(r.signer.publicKey(), 32); }

// ---------- tests ----------
static void test_codec() {
  puts("codec");
  uint8_t d[20];
  sha1(reinterpret_cast<const uint8_t*>("abc"), 3, d);
  CHECK_EQ(toHexLower(d, 20), "a9993e364706816aba3e25717850c26c9cd0d89d");
  CHECK_EQ(wsAcceptFor("dGhlIHNhbXBsZSBub25jZQ=="), "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=");  // RFC 6455 section 1.3
  CHECK_EQ(base64Encode(reinterpret_cast<const uint8_t*>("fo"), 2), "Zm8=");
  CHECK_EQ(base64UrlEncode(reinterpret_cast<const uint8_t*>("fo"), 2), "Zm8");
  const uint8_t x[] = {0xfb, 0xff};
  CHECK_EQ(base64UrlEncode(x, 2), "-_8");
  CHECK_EQ(std::string(kJwtHeaderB64), base64UrlEncode(reinterpret_cast<const uint8_t*>("{\"alg\":\"Ed25519\",\"typ\":\"JWT\"}"), 29));
}

static void test_jwt() {
  puts("jwt");
  TestSigner s;
  JwtClaims c; c.audience = "mqtt.meshview.dk"; c.issuedAt = 1704110400; c.owner = "OWNERKEY"; c.email = "a@b.dk";
  std::string tok;
  CHECK(createJwt(s, c, tok));
  size_t d1 = tok.find('.'), d2 = tok.rfind('.');
  CHECK_EQ(tok.substr(0, d1), kJwtHeaderB64);
  std::string payload = b64urlDecode(tok.substr(d1 + 1, d2 - d1 - 1));
  CHECK_EQ(payload, "{\"publicKey\":\"" + toHexUpper(s.pub, 32) + "\",\"aud\":\"mqtt.meshview.dk\",\"iat\":1704110400,\"exp\":1704196800,"
                    "\"owner\":\"OWNERKEY\",\"email\":\"a@b.dk\"}");
  std::string sigHex = tok.substr(d2 + 1);
  CHECK(sigHex.size() == 128);
  for (char ch : sigHex) CHECK((ch >= '0' && ch <= '9') || (ch >= 'A' && ch <= 'F'));
  uint8_t sig[64];
  CHECK(fromHex(sigHex, sig, 64));
  std::string signing = tok.substr(0, d2);
  CHECK(ed25519_verify(sig, reinterpret_cast<const uint8_t*>(signing.data()), signing.size(), s.pub) == 1);
  signing[5] ^= 1;
  CHECK(ed25519_verify(sig, reinterpret_cast<const uint8_t*>(signing.data()), signing.size(), s.pub) == 0);
  CHECK_EQ(mqttUsernameForKey(s.pub), "v1_" + toHexUpper(s.pub, 32));
  // optional claims omitted when empty, no exp when lifetime 0
  JwtClaims c2; c2.audience = "x"; c2.issuedAt = 5; c2.lifetimeSecs = 0;
  CHECK(createJwt(s, c2, tok));
  d1 = tok.find('.'); d2 = tok.rfind('.');
  CHECK_EQ(b64urlDecode(tok.substr(d1 + 1, d2 - d1 - 1)), "{\"publicKey\":\"" + toHexUpper(s.pub, 32) + "\",\"aud\":\"x\",\"iat\":5}");
}

static void test_messages() {
  puts("messages");
  Origin o; o.name = "MeshCore-HOWL"; o.id = "A1B2";
  Stamp t; t.unixSecs = 1704110400; t.micros = 123456;
  CHECK_EQ(isoTimestamp(t), "2024-01-01T12:00:00.123456+00:00");
  CHECK_EQ(timeOfDay(t), "12:00:00");
  CHECK_EQ(dateDmy(t), "01/01/2024");
  Stamp leap; leap.unixSecs = 1709164800 + 86399;  // 2024-02-29 23:59:59
  CHECK_EQ(isoTimestamp(leap), "2024-02-29T23:59:59.000000+00:00");
  StubDecoder dec;
  // direct packet, type 4, 2 one-byte hops AA BB, payload 3 bytes
  const uint8_t raw[] = {uint8_t((4 << 2) | 2), 0x02, 0xAA, 0xBB, 1, 2, 3};
  PacketView pv; CHECK(dec.decode(raw, sizeof raw, pv));
  CHECK_EQ(buildPacketJson(o, t, false, raw, sizeof raw, pv, 12.5f, -65, 0.25f),
           "{\"timestamp\":\"2024-01-01T12:00:00.123456+00:00\",\"hash\":\"A0A1A2A3A4A5A6A7\",\"origin\":\"MeshCore-HOWL\",\"type\":\"PACKET\","
           "\"direction\":\"rx\",\"time\":\"12:00:00\",\"date\":\"01/01/2024\",\"len\":\"7\",\"packet_type\":\"4\",\"route\":\"D\",\"payload_len\":\"3\","
           "\"raw\":\"1202AABB010203\",\"origin_id\":\"A1B2\",\"SNR\":\"12.5\",\"RSSI\":\"-65\",\"score\":\"250\",\"path\":[\"aa\",\"bb\"]}");
  // tx packet: no SNR/RSSI/score, flood route has no path
  const uint8_t rawF[] = {uint8_t((5 << 2) | 1), 0x00, 9, 9};
  PacketView pf; CHECK(dec.decode(rawF, sizeof rawF, pf));
  std::string tx = buildPacketJson(o, t, true, rawF, sizeof rawF, pf, NAN, kRssiUnknown, NAN);
  CHECK_EQ(tx, "{\"timestamp\":\"2024-01-01T12:00:00.123456+00:00\",\"hash\":\"A0A1A2A3A4A5A6A7\",\"origin\":\"MeshCore-HOWL\",\"type\":\"PACKET\","
               "\"direction\":\"tx\",\"time\":\"12:00:00\",\"date\":\"01/01/2024\",\"len\":\"4\",\"packet_type\":\"5\",\"route\":\"F\",\"payload_len\":\"2\","
               "\"raw\":\"15000909\",\"origin_id\":\"A1B2\"}");
  // rx without measurements omits the fields
  std::string rx2 = buildPacketJson(o, t, false, rawF, sizeof rawF, pf, NAN, kRssiUnknown, NAN);
  CHECK(rx2.find("SNR") == std::string::npos && rx2.find("RSSI") == std::string::npos && rx2.find("score") == std::string::npos);
  CHECK_EQ(buildRawJson(o, t, raw, sizeof raw),
           "{\"origin\":\"MeshCore-HOWL\",\"origin_id\":\"A1B2\",\"timestamp\":\"2024-01-01T12:00:00.123456+00:00\",\"type\":\"RAW\",\"data\":\"1202AABB010203\"}");
  StatusInfo si; si.model = "Heltec V4"; si.firmwareVersion = "v1"; si.radio = "869.618,62.5,8,8"; si.clientVersion = "meshcore/v1"; si.repeat = "on"; si.role = "repeater";
  si.stats.batteryMv = 4100; si.stats.uptimeSecs = 3600; si.stats.noiseFloor = -110;
  CHECK_EQ(buildStatusJson(o, t, true, si),
           "{\"status\":\"online\",\"timestamp\":\"2024-01-01T12:00:00.123456+00:00\",\"origin\":\"MeshCore-HOWL\",\"origin_id\":\"A1B2\",\"model\":\"Heltec V4\","
           "\"firmware_version\":\"v1\",\"radio\":\"869.618,62.5,8,8\",\"client_version\":\"meshcore/v1\",\"repeat\":\"on\",\"role\":\"repeater\","
           "\"stats\":{\"battery_mv\":4100,\"uptime_secs\":3600,\"noise_floor\":-110}}");
  StatusInfo none; none.model = "m";
  CHECK(buildStatusJson(o, t, false, none).find("\"stats\"") == std::string::npos);
  std::vector<NeighborEntry> nb(2);
  nb[0].pubkeyHex = "AB"; nb[0].snr = 9.5f; nb[0].heardSecsAgo = 30; nb[0].scopes = "dk"; nb[0].status = "ok";
  nb[1].pubkeyHex = "CD"; nb[1].snr = -3; nb[1].heardKnown = false; nb[1].status = "ok";
  CHECK_EQ(buildNeighborsJson(o, t, "dk", "", nb, 2),
           "{\"timestamp\":\"2024-01-01T12:00:00.123456+00:00\",\"origin\":\"MeshCore-HOWL\",\"origin_id\":\"A1B2\",\"total_neighbors\":2,\"queried_neighbors\":2,\"truncated\":false,"
           "\"self\":{\"scopes\":\"dk\",\"default_scope\":\"\"},\"neighbors\":[{\"pubkey\":\"AB\",\"snr\":9.5,\"heard_secs_ago\":30,\"scopes\":\"dk\",\"status\":\"ok\"},"
           "{\"pubkey\":\"CD\",\"snr\":-3,\"heard_secs_ago\":null,\"scopes\":\"\",\"status\":\"ok\"}]}");
  CHECK_EQ(JsonObj().str("k", "a\"b\\c\n").finish(), "{\"k\":\"a\\\"b\\\\c\\n\"}");
}

static void test_url_topic() {
  puts("url/topic");
  BrokerUrl u;
  CHECK(parseBrokerUrl(kMeshview, u));
  CHECK(u.scheme == Scheme::Wss && u.host == "mqtt.meshview.dk" && u.port == 443 && u.path == "/mqtt" && u.tls() && u.websocket());
  CHECK(parseBrokerUrl("wss://mqtt.chimesh.org:443", u)); CHECK(u.path == "/" && u.port == 443);
  CHECK(parseBrokerUrl("wss://mqtt.bsmesh.de:8885", u)); CHECK(u.port == 8885 && u.websocket());
  CHECK(parseBrokerUrl("mqtts://meshrank.net:8883", u)); CHECK(u.scheme == Scheme::Mqtts && u.tls() && !u.websocket());
  CHECK(parseBrokerUrl("mqtt://192.168.1.5", u)); CHECK(u.port == 1883 && !u.tls());
  CHECK(parseBrokerUrl("ws://192.168.1.50:9001/mqtt", u)); CHECK(u.websocket() && !u.tls() && u.port == 9001);
  CHECK(parseBrokerUrl("broker.example.com", u, 1883)); CHECK(u.scheme == Scheme::Mqtt && u.port == 1883);
  CHECK(parseBrokerUrl("broker.example.com", u, 8883)); CHECK(u.scheme == Scheme::Mqtts);
  CHECK(!parseBrokerUrl("http://x", u)); CHECK(!parseBrokerUrl("wss://", u)); CHECK(!parseBrokerUrl("wss://h:99999", u)); CHECK(!parseBrokerUrl("wss://h:abc", u));
  CHECK_EQ(expandTopic("meshcore/{iata}/{device}/{type}", "CPH", "AB", "status"), "meshcore/CPH/AB/status");
  CHECK_EQ(expandTopic("x/{token}/{nope}/{type}", "I", "D", "raw", "T"), "x/T/{nope}/raw");
  ObserverConfig c; std::string e;
  CHECK(!applyObserverSet(c, "mqtt1.server", "gopher://x", &e));
  CHECK(!applyObserverSet(c, "mqtt9.server", "wss://x", &e));
  CHECK(!applyObserverSet(c, "mqtt.packets", "maybe", &e));
  CHECK(applyObserverSet(c, "mqtt2.filter", "0x0010", &e)); CHECK(c.slots[1].packetFilter == 16);
}

static void test_mqtt() {
  puts("mqtt");
  mqtt::ConnectOptions c; c.clientId = "cid"; c.username = "v1_X"; c.password = std::string(300, 'p'); c.keepAliveSecs = 55;
  c.hasWill = true; c.willTopic = "meshcore/CPH/X/status"; c.willPayload = "{\"status\":\"offline\"}";
  std::vector<uint8_t> b; mqtt::encodeConnect(c, b);
  CHECK(b[0] == 0x10);
  mqtt::Decoder d;
  d.feed(b.data(), 7); mqtt::Packet p; CHECK(!d.next(p));  // partial
  d.feed(b.data() + 7, b.size() - 7); CHECK(d.next(p));
  mqtt::ConnectOptions r; CHECK(mqtt::parseConnect(p, r));
  CHECK(r.clientId == "cid" && r.username == "v1_X" && r.password == c.password && r.keepAliveSecs == 55 && r.hasWill && r.willRetain &&
        r.willQos == 1 && r.willTopic == c.willTopic && r.willPayload == c.willPayload && r.cleanSession);
  // publish qos0 / qos1 / retain / dup, large (2-byte remaining length)
  std::string big(500, 'x');
  b.clear(); mqtt::encodePublish("t/a", big, 0, false, false, 0, b);
  CHECK(b[0] == 0x30);
  mqtt::encodePublish("t/b", "hi", 1, true, true, 7, b);
  mqtt::encodePubAck(7, b); mqtt::encodePingReq(b); mqtt::encodePingResp(b); mqtt::encodeDisconnect(b);
  mqtt::Decoder d2; d2.feed(b.data(), b.size());
  mqtt::PublishInfo pi;
  CHECK(d2.next(p) && mqtt::parsePublish(p, pi) && pi.topic == "t/a" && pi.payload == big && pi.qos == 0 && !pi.retain);
  CHECK(d2.next(p) && mqtt::parsePublish(p, pi) && pi.topic == "t/b" && pi.payload == "hi" && pi.qos == 1 && pi.retain && pi.dup && pi.packetId == 7);
  CHECK(d2.next(p) && p.type == mqtt::PUBACK && p.body.size() == 2 && p.body[1] == 7);
  CHECK(d2.next(p) && p.type == mqtt::PINGREQ);
  CHECK(d2.next(p) && p.type == mqtt::PINGRESP);
  CHECK(d2.next(p) && p.type == mqtt::DISCONNECT);
  CHECK(!d2.next(p) && !d2.error());
  const uint8_t bad[] = {0x30, 0xFF, 0xFF, 0xFF, 0xFF, 0x01};
  mqtt::Decoder d3; d3.feed(bad, sizeof bad); CHECK(!d3.next(p) && d3.error());
}

static void test_websocket() {
  puts("websocket");
  // RFC 6455 5.7: masked "Hello" text frame (we use the same masking for binary)
  std::vector<uint8_t> f; const uint8_t hello[] = {'H', 'e', 'l', 'l', 'o'};
  wsEncodeFrame(1, hello, 5, true, 0x37fa213d, f);
  const uint8_t want[] = {0x81, 0x85, 0x37, 0xfa, 0x21, 0x3d, 0x7f, 0x9f, 0x4d, 0x51, 0x58};
  CHECK(f.size() == sizeof want && std::memcmp(f.data(), want, sizeof want) == 0);
  WsFrame fr; CHECK(wsDecodeFrame(f, fr) && fr.masked && fr.opcode == 1 && fr.payload.size() == 5 && std::memcmp(fr.payload.data(), "Hello", 5) == 0 && f.empty());
  for (size_t n : {size_t(125), size_t(126), size_t(300), size_t(65535), size_t(65536), size_t(70000)}) {
    std::vector<uint8_t> pl(n); for (size_t i = 0; i < n; i++) pl[i] = uint8_t(i * 7);
    std::vector<uint8_t> w; wsEncodeFrame(2, pl.data(), n, true, 0xDEADBEEF, w);
    size_t hdr = n < 126 ? 2 : n < 65536 ? 4 : 10;
    CHECK(w.size() == hdr + 4 + n); CHECK((w[1] & 0x80) != 0);
    bool differs = false; for (size_t i = 0; i < n && i < 16; i++) if (w[hdr + 4 + i] != pl[i]) differs = true;
    CHECK(differs);  // payload really is masked
    WsFrame g; CHECK(wsDecodeFrame(w, g) && g.payload == pl);
  }
  std::vector<uint8_t> part = {0x82, 0x7E, 0x01}; CHECK(!wsDecodeFrame(part, fr));
}

// Full chain for the user's target broker config, with a fake broker (no real connection).
static void test_meshview_golden() {
  puts("meshview golden");
  Rig r; meshviewCfg(r.cfg, pubHex(r)); r.build();
  const std::string dev = pubHex(r);
  CHECK_EQ(r.pub->slotTopic(0, "packets"), "meshcore/CPH/" + dev + "/packets");
  r.broker.expectAudience = "mqtt.meshview.dk";
  r.run(1000);
  CHECK(r.broker.connects() == 1);
  CHECK(r.pub->slotState(0) == SlotState::Connected);
  CHECK(r.pub->slotState(1) == SlotState::Disabled);
  Session& s = *r.broker.sessions[0];
  CHECK(s.link->host == "mqtt.meshview.dk" && s.link->port == 443 && s.link->tls);
  CHECK(s.ws && s.wsDone);
  CHECK(s.upgradeRequest.find("GET /mqtt HTTP/1.1\r\nHost: mqtt.meshview.dk\r\n") == 0);
  CHECK(s.upgradeRequest.find("Sec-WebSocket-Protocol: mqtt") != std::string::npos);
  CHECK(s.upgradeRequest.find("Sec-WebSocket-Version: 13") != std::string::npos);
  CHECK(!s.sawUnmaskedClientFrame);
  CHECK(r.broker.jwtErrors.empty());
  CHECK_EQ(s.connect.username, "v1_" + dev);
  CHECK(s.connect.hasWill && s.connect.willRetain && s.connect.willQos == 1);
  CHECK_EQ(s.connect.willTopic, "meshcore/CPH/" + dev + "/status");
  CHECK(s.connect.willPayload.find("\"status\":\"offline\"") != std::string::npos);
  CHECK(s.connect.keepAliveSecs == 55);
  CHECK(r.broker.tokens.size() == 1);
  CHECK_EQ(r.broker.tokens[0], "{\"publicKey\":\"" + dev + "\",\"aud\":\"mqtt.meshview.dk\",\"iat\":1704110400,\"exp\":1704196800,\"owner\":\"" + dev + "\"}");
  const Published* st = r.broker.find("meshcore/CPH/" + dev + "/status");
  CHECK(st && st->qos == 1 && st->retain && st->payload.find("\"status\":\"online\"") == 1);
  // an rx packet
  const uint8_t raw[] = {uint8_t((4 << 2) | 2), 0x01, 0xAA, 1, 2, 3};
  r.pub->onPacket(false, raw, sizeof raw, 7.25f, -90, 0.5f);
  r.run(500);
  const Published* pk = r.broker.find("meshcore/CPH/" + dev + "/packets");
  CHECK(pk && pk->qos == 0 && !pk->retain);
  if (pk) CHECK_EQ(pk->payload,
    "{\"timestamp\":\"2024-01-01T12:00:00.123456+00:00\",\"hash\":\"A0A1A2A3A4A5A6A7\",\"origin\":\"Maarse-Test\",\"type\":\"PACKET\",\"direction\":\"rx\","
    "\"time\":\"12:00:00\",\"date\":\"01/01/2024\",\"len\":\"6\",\"packet_type\":\"4\",\"route\":\"D\",\"payload_len\":\"3\",\"raw\":\"1201AA010203\","
    "\"origin_id\":\"" + dev + "\",\"SNR\":\"7.2\",\"RSSI\":\"-90\",\"score\":\"500\",\"path\":[\"aa\"]}");
  CHECK(r.broker.find("meshcore/CPH/" + dev + "/raw") == nullptr);  // raw off by default
  CHECK(r.broker.find("meshcore/CPH/" + dev + "/neighbors") == nullptr);
  // tx is off by default, then on
  r.pub->onPacket(true, raw, sizeof raw, NAN, kRssiUnknown, NAN); r.run(300);
  CHECK(r.broker.count("meshcore/CPH/" + dev + "/packets") == 1);
}

// mqtt.tx advert: only adverts this node sent itself are published, not forwarded traffic.
static void test_tx_advert_only() {
  puts("mqtt.tx advert");
  Rig r; meshviewCfg(r.cfg, pubHex(r));
  { std::string e; CHECK(applyObserverSet(r.cfg, "mqtt.tx", "advert", &e)); CHECK(r.cfg.tx && r.cfg.txAdvertOnly); }
  r.build(); r.run(1000);
  const std::string dev = pubHex(r);
  uint8_t own[2 + 40] = {uint8_t((4 << 2) | 1), 0x00};   // flood advert, no path, payload = own key + 8 more bytes
  memcpy(own + 2, r.signer.publicKey(), 32);
  uint8_t other[sizeof own]; memcpy(other, own, sizeof own); other[2] ^= 0xFF;   // someone else's advert we forward
  const uint8_t text[] = {uint8_t((2 << 2) | 1), 0x00, 1, 2, 3, 4};            // a forwarded non-advert
  r.pub->onPacket(true, other, sizeof other, NAN, kRssiUnknown, NAN); r.run(300);
  r.pub->onPacket(true, text, sizeof text, NAN, kRssiUnknown, NAN); r.run(300);
  CHECK(r.broker.count("meshcore/CPH/" + dev + "/packets") == 0);
  r.pub->onPacket(true, own, sizeof own, NAN, kRssiUnknown, NAN); r.run(300);
  CHECK(r.broker.count("meshcore/CPH/" + dev + "/packets") == 1);
  { std::string e; CHECK(applyObserverSet(r.cfg, "mqtt.tx", "on", &e)); CHECK(r.cfg.tx && !r.cfg.txAdvertOnly); }
  { std::string e; CHECK(applyObserverSet(r.cfg, "mqtt.tx", "off", &e)); CHECK(!r.cfg.tx && !r.cfg.txAdvertOnly); }
  { std::string e; CHECK(!applyObserverSet(r.cfg, "mqtt.tx", "maybe", &e)); }
}

static void test_slot_backoff_stagger() {
  puts("backoff/stagger");
  Rig r; meshviewCfg(r.cfg, "00");
  r.cfg.slots[1] = r.cfg.slots[0]; r.cfg.slots[2] = r.cfg.slots[0];
  r.rng.s = 1; r.build();
  r.broker.refuse = true; r.broker.verifyJwt = false;
  r.run(2000, 50);
  CHECK(r.broker.connects() == 1);  // slot 0 at 0 ms; slot 1 waits for its 3 s stagger
  r.run(2000, 50);
  CHECK(r.broker.connects() == 2);
  r.run(2100, 50);
  CHECK(r.broker.connects() == 3);  // slot 2 at 6 s
  CHECK(r.broker.connectTimes[1] >= 3000 && r.broker.connectTimes[2] >= 6000);
  // ladder for slot 0: gaps between its attempts
  r.run(400000, 100);
  std::vector<uint32_t> ts = r.broker.connectTimes;
  // collect slot-0 attempts: every session's client id ends with _1
  std::vector<uint32_t> s0;
  for (size_t i = 0; i < r.broker.sessions.size() && i < ts.size(); i++) if (r.broker.sessions[i]->connect.clientId.back() == '1') s0.push_back(ts[i]);
  CHECK(s0.size() >= 5);
  uint32_t lo[] = {10000, 30000, 60000, 120000}, hi[] = {12100, 36100, 72100, 144100};
  for (size_t i = 0; i + 1 < s0.size() && i < 4; i++) { uint32_t g = s0[i + 1] - s0[i]; CHECK(g >= lo[i] && g <= hi[i]); if (g < lo[i] || g > hi[i]) printf("    gap %zu = %u\n", i, g); }
  CHECK(r.pub->slotStats(0).failures >= 5);
  // stable connection resets the ladder; a short one does not
  Rig q; meshviewCfg(q.cfg, "00"); q.build(); q.broker.verifyJwt = false;
  q.run(1000);
  CHECK(q.pub->slotState(0) == SlotState::Connected);
  q.run(130000, 500);
  q.broker.sessions[0]->link->serverClosed = true;
  uint32_t dropAt = q.t; size_t before = q.broker.connectTimes.size();
  q.run(15000, 100);
  CHECK(q.broker.connectTimes.size() == before + 1 && q.broker.connectTimes.back() - dropAt <= 12500);  // 10 s rung again
  q.run(2000, 100);
  q.broker.sessions.back()->link->serverClosed = true;  // dropped after only ~2 s: rung advances
  dropAt = q.t; before = q.broker.connectTimes.size();
  q.run(15000, 100);
  CHECK(q.broker.connectTimes.size() == before);  // not back within 15 s: now on the 30 s rung
  q.run(30000, 100);
  CHECK(q.broker.connectTimes.size() == before + 1);
}

static void test_queue_overflow() {
  puts("queue overflow");
  Rig r; meshviewCfg(r.cfg, "00"); r.cfg.statusIntervalMs = 3600000;
  QueueLimits lim; lim.maxMessages = 8; lim.maxBytes = 1 << 20;
  r.build(lim); r.broker.verifyJwt = false;
  r.run(1000);
  CHECK(r.pub->slotState(0) == SlotState::Connected);
  r.broker.sessions[0]->link->stallWrites = true;  // TCP send buffer full: nothing leaves the device
  uint8_t raw[] = {uint8_t((4 << 2) | 1), 0x00, 0, 0};
  for (int i = 0; i < 200; i++) { raw[2] = uint8_t(i); r.pub->onPacket(false, raw, sizeof raw, 1.0f, -50, 0.5f); if (i % 10 == 0) r.run(100); }
  SlotStats st = r.pub->slotStats(0);
  CHECK(st.queued <= 8);
  CHECK(st.dropped > 100);
  CHECK(r.pub->slotState(0) == SlotState::Connected);  // never blocked or disconnected by the backlog
  r.broker.sessions[0]->link->stallWrites = false;
  r.run(2000);
  // the newest packets survive (drop-oldest); packet 199's raw hex "1500C7 00"
  bool newest = false, oldest = false;
  for (auto& p : r.broker.published) {
    if (p.payload.find("\"raw\":\"1100C700\"") != std::string::npos) newest = true;
    if (p.payload.find("\"raw\":\"11006400\"") != std::string::npos) oldest = true;
  }
  CHECK(newest); CHECK(!oldest);  // packet 100 was dropped; the first few sit in the TCP-side buffer, not the queue
  // byte limit
  Rig b; meshviewCfg(b.cfg, "00"); QueueLimits lb; lb.maxMessages = 1000; lb.maxBytes = 3000; b.build(lb); b.broker.verifyJwt = false;
  b.run(1000); b.broker.sessions[0]->link->stallWrites = true;
  for (int i = 0; i < 50; i++) { raw[2] = uint8_t(i); b.pub->onPacket(false, raw, sizeof raw, 1.0f, -50, 0.5f); b.run(100); }
  CHECK(b.pub->slotStats(0).queuedBytes <= 3000 && b.pub->slotStats(0).dropped > 0);
}

static void test_clock_unsynced() {
  puts("unsynced clock");
  Rig r; meshviewCfg(r.cfg, "00"); r.clock.sync = false; r.build(); r.broker.verifyJwt = false;
  r.run(5000);
  CHECK(r.broker.connects() == 0 && r.broker.sessions.empty());
  CHECK(r.pub->slotState(0) == SlotState::WaitingClock);
  uint8_t raw[] = {uint8_t((4 << 2) | 1), 0x00, 1, 2};
  r.pub->onPacket(false, raw, sizeof raw, 1, -50, 0.5f);
  CHECK(r.pub->skippedUnsynced() == 1);
  r.clock.sync = true; r.run(1000);
  CHECK(r.broker.connects() == 1 && r.pub->slotState(0) == SlotState::Connected);
  CHECK(r.broker.find("meshcore/CPH/" + pubHex(r) + "/packets") == nullptr);  // the unsynced packet is gone, not replayed
}

static void test_jwt_renewal_and_acks() {
  puts("renewal/acks/keepalive");
  Rig r; meshviewCfg(r.cfg, "00"); r.cfg.statusIntervalMs = 3600000; r.build(); r.broker.verifyJwt = true;
  r.run(1000);
  CHECK(r.broker.connects() == 1);
  r.run(40000, 200);  // keepalive 55 s: ping at ~27 s
  CHECK(r.broker.pings >= 1);
  CHECK(r.pub->slotState(0) == SlotState::Connected);
  r.clock.secs += 43199;  // just before 50% of the 24 h lifetime is not yet reached
  r.run(1000);
  CHECK(r.broker.connects() == 1);
  r.clock.secs += 2;  // 50% reached
  r.run(1500);
  CHECK(r.broker.connects() == 2 && r.pub->slotState(0) == SlotState::Connected);
  CHECK(r.broker.jwtErrors.empty());
  CHECK(r.broker.tokens.size() == 2 && r.broker.tokens[0] != r.broker.tokens[1]);
  CHECK(r.broker.tokens[1].find("\"iat\":" + std::to_string(r.clock.secs)) != std::string::npos);
  CHECK(r.pub->slotStats(0).failures == 0);  // renewal is not a failure
  // no PINGRESP -> disconnect after the keepalive period
  r.broker.pong = false;
  int c0 = r.broker.connects();
  r.run(100000, 200);
  CHECK(r.pub->slotStats(0).failures >= 1 && r.broker.connects() >= c0);
  // missing PUBACK -> one retransmit with DUP, then reconnect
  Rig a; meshviewCfg(a.cfg, "00"); a.cfg.statusIntervalMs = 3600000; a.build(); a.broker.verifyJwt = false; a.broker.ack = false; a.broker.pong = true;
  a.run(1000);
  int onl = a.broker.count("meshcore/CPH/" + pubHex(a) + "/status");
  CHECK(onl == 1);
  a.run(16000, 200);
  CHECK(a.broker.count("meshcore/CPH/" + pubHex(a) + "/status") == 2 && a.broker.published.back().dup);
  CHECK(a.pub->slotStats(0).retransmits == 1);
  a.run(16000, 200);
  CHECK(a.pub->slotStats(0).failures == 1);
}

static void test_ws_failures() {
  puts("ws failures");
  Rig r; meshviewCfg(r.cfg, "00"); r.build(); r.broker.verifyJwt = false; r.broker.reachable = false;
  r.run(3000);
  CHECK(r.pub->slotState(0) == SlotState::Backoff && r.pub->slotStats(0).failures >= 1);
  r.broker.reachable = true; r.run(15000);
  CHECK(r.pub->slotState(0) == SlotState::Connected);
  // plain mqtt:// slot with user/pass talks raw MQTT (no HTTP upgrade)
  Rig p; std::string e;
  applyObserverSet(p.cfg, "mqtt.iata", "CPH", &e); applyObserverSet(p.cfg, "mqtt1.preset", "custom", &e);
  applyObserverSet(p.cfg, "mqtt1.server", "mqtt://192.168.1.5:1883", &e); applyObserverSet(p.cfg, "mqtt1.username", "u", &e); applyObserverSet(p.cfg, "mqtt1.password", "pw", &e);
  p.build(); p.broker.verifyJwt = false; p.run(1000);
  CHECK(p.pub->slotState(0) == SlotState::Connected);
  Session& s = *p.broker.sessions[0];
  CHECK(!s.ws && !s.link->tls && s.link->port == 1883 && s.connect.username == "u" && s.connect.password == "pw");
}

// ---------- stage G: hostile broker limits, no work without a connection ----------
// Scripted inner transport for WsTransport / mqtt::Client tests.
struct ScriptedTransport : Transport {
  std::vector<uint8_t> in, out; LinkState st = LinkState::Open; bool closed = false;
  bool open(const char*, uint16_t, bool) override { return true; }
  LinkState state() override { return st; }
  size_t write(const uint8_t* d, size_t n) override { out.insert(out.end(), d, d + n); return n; }
  size_t read(uint8_t* b, size_t cap) override { size_t n = std::min(cap, in.size()); for (size_t i = 0; i < n; i++) b[i] = in[i]; in.erase(in.begin(), in.begin() + n); return n; }
  void close() override { closed = true; }
};
static std::string wsKeyFrom(const std::vector<uint8_t>& req) {
  std::string r(req.begin(), req.end()); size_t a = r.find("Sec-WebSocket-Key: "); if (a == std::string::npos) return "";
  a += 19; return r.substr(a, r.find("\r\n", a) - a);
}
static void feedStr(ScriptedTransport& t, const std::string& s) { t.in.insert(t.in.end(), s.begin(), s.end()); }

static void test_hostile_limits() {
  puts("hostile broker limits");
  // MQTT decoder: a packet announcing 200000 bytes is refused from its header, nothing is buffered afterwards
  { mqtt::Decoder d; d.setMaxBody(1024); mqtt::Packet p;
    const uint8_t hdr[] = {0x30, 0xC0, 0x9A, 0x0C};  // remaining length 200000
    d.feed(hdr, sizeof hdr); CHECK(!d.next(p) && d.error());
    std::vector<uint8_t> junk(5000, 7); d.feed(junk.data(), junk.size()); CHECK(!d.next(p) && d.error());
    mqtt::Decoder e; e.setMaxBody(1024); std::vector<uint8_t> ok; mqtt::encodePublish("t", std::string(900, 'a'), 0, false, false, 0, ok);
    e.feed(ok.data(), ok.size()); CHECK(e.next(p) && !e.error());  // within the cap still works
    mqtt::Decoder f; f.setMaxBody(1024); ok.clear(); mqtt::encodePublish("t", std::string(1100, 'a'), 0, false, false, 0, ok);
    f.feed(ok.data(), ok.size()); CHECK(!f.next(p) && f.error());
  }
  // MQTT client: huge announced length gives Event::Error at once
  { ScriptedTransport t; mqtt::Client c; c.attach(&t);
    const uint8_t hdr[] = {0x20, 0xFF, 0xFF, 0xFF, 0x7F};  // CONNACK announcing 268 MB
    t.in.assign(hdr, hdr + sizeof hdr);
    CHECK(c.poll().event == mqtt::Client::Event::Error);
    ScriptedTransport u; mqtt::Client g; g.attach(&u); std::vector<uint8_t> ack; mqtt::encodeConnAck(0, ack); u.in = ack;
    mqtt::Client::Result r = g.poll(); CHECK(r.event == mqtt::Client::Event::ConnAck && r.connackCode == 0);
  }
  // WebSocket frame header: over the cap is refused without waiting for the payload
  { std::vector<uint8_t> b = {0x82, 127, 0, 0, 0, 0, 0, 1, 0, 0};  // 65536 bytes announced, none present
    WsFrame f; bool big = false; CHECK(!wsDecodeFrame(b, f, &big, 4096) && big);
    std::vector<uint8_t> c = {0x82, 126, 0x10, 0x01};  // 4097
    big = false; CHECK(!wsDecodeFrame(c, f, &big, 4096) && big);
    std::vector<uint8_t> d = {0x82, 126, 0x10, 0x00};  // 4096: ok but incomplete
    big = false; CHECK(!wsDecodeFrame(d, f, &big, 4096) && !big);
  }
  // WsTransport: handshake needs the mqtt subprotocol; an oversized frame fails the transport
  auto upgrade = [](ScriptedTransport& t, WsTransport& w, bool proto) {
    w.open("h", 443, true); (void)w.state();
    std::string k = wsKeyFrom(t.out);
    std::string resp = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + wsAcceptFor(k) + "\r\n" +
                       (proto ? "Sec-WebSocket-Protocol: mqtt\r\n" : "") + "\r\n";
    feedStr(t, resp);
  };
  { ScriptedTransport t; Lcg r; WsTransport w(&t, &r, "h", "/mqtt"); upgrade(t, w, true);
    CHECK(w.state() == LinkState::Open);
    t.in.insert(t.in.end(), {0x82, 127, 0, 0, 0, 0, 0, 0x10, 0, 0});  // 1 MiB announced
    CHECK(w.state() == LinkState::Failed);
  }
  { ScriptedTransport t; Lcg r; WsTransport w(&t, &r, "h", "/mqtt"); upgrade(t, w, false);
    CHECK(w.state() == LinkState::Failed);  // 101 without the mqtt subprotocol: not an MQTT endpoint
  }
  { ScriptedTransport t; Lcg r; WsTransport w(&t, &r, "h", "/mqtt"); upgrade(t, w, true);
    CHECK(w.state() == LinkState::Open);
    std::vector<uint8_t> small; const uint8_t a[] = {0x20, 0x02, 0, 0}; wsEncodeFrame(2, a, 4, false, 0, small);
    t.in.insert(t.in.end(), small.begin(), small.end());
    uint8_t buf[8]; CHECK(w.read(buf, 8) == 4 && w.state() == LinkState::Open);  // a normal frame is untouched
  }
}

static void test_no_work_without_connection() {
  puts("no packet work without a live broker");
  Rig r; meshviewCfg(r.cfg, "00"); r.build(); r.broker.verifyJwt = false; r.broker.reachable = false;
  r.run(3000);
  CHECK(r.pub->slotState(0) == SlotState::Backoff && !r.pub->anyLive());
  const uint8_t raw[] = {0x04, 0x00, 1, 2, 3};
  r.dec.calls = 0;
  for (int i = 0; i < 20; i++) r.pub->onPacket(false, raw, sizeof raw, 5.0f, -90, 1.0f);
  CHECK(r.dec.calls == 0);  // nothing decoded, no JSON built
  r.broker.reachable = true; r.run(15000);
  CHECK(r.pub->slotState(0) == SlotState::Connected && r.pub->anyLive());
  r.pub->onPacket(false, raw, sizeof raw, 5.0f, -90, 1.0f);
  CHECK(r.dec.calls == 1);
}

// ---------- every failure explains itself (stage, code, detail, one log line) ----------
static const SlotDiag& diagOf(Rig& r) { return r.pub->slotDiag(0); }
static bool has(const char* hay, const char* needle) { return std::strstr(hay, needle) != nullptr; }

static void test_failure_reasons() {
  puts("failure reasons");
  // TLS error from the transport (mbedTLS text) is passed through unchanged, with a serial line
  { Rig r; meshviewCfg(r.cfg, "00"); r.build(); r.broker.newLinkHasFail = true; r.broker.reachable = false;
    r.broker.newLinkFail.set(FailStage::Tls, "tls_-0x2700", "-0x2700 X509 - Certificate verification failed; hs=SERVER_CERTIFICATE");
    r.run(3000);
    const SlotDiag& d = diagOf(r);
    CHECK(d.has && d.d.stage == FailStage::Tls && std::string(d.d.code) == "tls_-0x2700" && has(d.d.detail, "X509"));
    CHECK_EQ(failStageName(d.d.stage), "tls");
    CHECK(r.logLines.size() == 1 && has(r.logLines[0].c_str(), "[obs] slot 1 failed at tls: -0x2700 X509")); }
  // heap gate numbers
  { Rig r; meshviewCfg(r.cfg, "00"); r.build(); r.broker.newLinkHasFail = true; r.broker.reachable = false;
    r.broker.newLinkFail.setf(FailStage::Heap, "heap_gate", "largest free block %u B < %u B needed (free %u B)", 41000u, 57344u, 60000u);
    r.run(3000);
    CHECK(diagOf(r).d.stage == FailStage::Heap && has(diagOf(r).d.detail, "41000 B < 57344 B")); }
  // DNS and TCP stages from the transport
  { Rig r; meshviewCfg(r.cfg, "00"); r.build(); r.broker.newLinkHasFail = true; r.broker.reachable = false;
    r.broker.newLinkFail.set(FailStage::Dns, "dns", "no address for mqtt.meshview.dk");
    r.run(3000);
    CHECK(diagOf(r).d.stage == FailStage::Dns && std::string(diagOf(r).d.code) == "dns");
    Rig q; meshviewCfg(q.cfg, "00"); q.build(); q.broker.reachable = false;  // transport says nothing: generic link failure at tcp
    q.run(3000);
    CHECK(diagOf(q).d.stage != FailStage::None && std::string(diagOf(q).d.code) == "link_failed" && has(diagOf(q).d.detail, "connect failed")); }
  // handshake that never finishes: timeout names the phase, and the 20 s old limit is gone
  { Rig r; meshviewCfg(r.cfg, "00"); r.build(); r.broker.newLinkHangs = true;
    r.run(40000);
    CHECK(r.pub->slotState(0) == SlotState::Opening && r.pub->slotStats(0).failures == 0);  // 40 s of TLS work is allowed
    r.run(30000);
    const SlotDiag& d = diagOf(r);
    CHECK(d.d.stage == FailStage::Timeout && std::string(d.d.code) == "timeout_open" && has(d.d.detail, "stuck at tls")); }
  // WebSocket upgrade refused: status line in the detail, code carries the HTTP status
  { Rig r; meshviewCfg(r.cfg, "00"); r.build(); r.broker.verifyJwt = false; r.broker.upgradeStatus = "403 Forbidden";
    r.run(3000);
    const SlotDiag& d = diagOf(r);
    CHECK(d.d.stage == FailStage::WsUpgrade && std::string(d.d.code) == "ws_http_403" && has(d.d.detail, "HTTP/1.1 403 Forbidden"));
    CHECK(r.pub->slotStats(0).failures >= 1); }
  // CONNACK refusals with their meaning
  { Rig r; meshviewCfg(r.cfg, "00"); r.build(); r.broker.verifyJwt = false; r.broker.refuse = true; r.broker.refuseCode = 4;
    r.run(3000);
    const SlotDiag& d = diagOf(r);
    CHECK(d.d.stage == FailStage::Connack && std::string(d.d.code) == "connack_4" && has(d.d.detail, "bad username or password"));
    ObserverConfig c2; std::string e; applyObserverSet(c2, "mqtt.iata", "CPH", &e); applyObserverSet(c2, "mqtt1.preset", "custom", &e);
    applyObserverSet(c2, "mqtt1.server", kMeshview, &e); applyObserverSet(c2, "mqtt1.audience", "mqtt.meshview.dk", &e);
    Rig q; q.cfg = c2; q.build(); q.broker.verifyJwt = false; q.broker.refuse = true; q.broker.refuseCode = 5; q.run(3000);
    CHECK(std::string(diagOf(q).d.code) == "connack_5" && has(diagOf(q).d.detail, "not authorized") && has(diagOf(q).d.detail, "mqtt.owner is empty")); }
  // all five CONNACK codes
  for (int code = 1; code <= 5; code++) {
    Rig r; meshviewCfg(r.cfg, "00"); r.build(); r.broker.verifyJwt = false; r.broker.refuse = true; r.broker.refuseCode = code; r.run(3000);
    CHECK_EQ(diagOf(r).d.code, "connack_" + std::to_string(code));
  }
  // broker closes after CONNECT without answering
  { Rig r; meshviewCfg(r.cfg, "00"); r.build(); r.broker.verifyJwt = false; r.broker.silentClose = true; r.run(3000);
    CHECK(diagOf(r).d.stage == FailStage::Closed && std::string(diagOf(r).d.code) == "closed_connect"); }
  // no CONNACK at all: connack timeout
  { Rig r; meshviewCfg(r.cfg, "00"); r.build(); r.broker.verifyJwt = false; r.broker.stallNewLinks = true; r.run(70000);
    CHECK(diagOf(r).d.stage == FailStage::Timeout && has(diagOf(r).d.detail, "stuck at ws-upgrade")); }
  // JWT: clock far in the past, and a payload that is too large
  { Rig r; meshviewCfg(r.cfg, "00"); r.clock.secs = 5000; r.build(); r.broker.verifyJwt = false; r.run(3000);
    CHECK(diagOf(r).d.stage == FailStage::Clock && std::string(diagOf(r).d.code) == "clock_invalid"); }
  { Rig r; meshviewCfg(r.cfg, std::string(400, 'A')); r.build(); r.broker.verifyJwt = false; r.run(3000);
    CHECK(diagOf(r).d.stage == FailStage::Jwt && has(diagOf(r).d.detail, "payload too large")); }
  // clock not synced: waiting, no failure counted
  { Rig r; meshviewCfg(r.cfg, "00"); r.clock.sync = false; r.build(); r.run(3000);
    CHECK(r.pub->slotState(0) == SlotState::WaitingClock && diagOf(r).d.stage == FailStage::Clock && r.pub->slotStats(0).failures == 0 && r.logLines.empty()); }
  // a failure while connected (PINGRESP missing) is explained too
  { Rig r; meshviewCfg(r.cfg, "00"); r.build(); r.broker.verifyJwt = false; r.run(1000); r.broker.pong = false; r.run(100000, 200);
    CHECK(diagOf(r).d.stage == FailStage::Timeout && std::string(diagOf(r).d.code) == "ping_timeout"); }
  // bounded strings: a hostile status line cannot overflow the buffers
  { Rig r; meshviewCfg(r.cfg, "00"); r.build(); r.broker.verifyJwt = false; r.broker.upgradeStatus = std::string(300, 'x'); r.run(3000);
    CHECK(std::strlen(diagOf(r).d.detail) < kDiagDetailLen && std::strlen(diagOf(r).d.code) < kDiagCodeLen); }
  // WebSocket layer alone: missing subprotocol, close frame code
  { ScriptedTransport t; Lcg r; WsTransport w(&t, &r, "h", "/mqtt"); w.open("h", 443, true); (void)w.state();
    std::string k = wsKeyFrom(t.out);
    feedStr(t, "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + wsAcceptFor(k) + "\r\n\r\n");
    CHECK(w.state() == LinkState::Failed);
    LinkDiag d; CHECK(w.failure(d) && d.stage == FailStage::WsUpgrade && std::string(d.code) == "ws_no_mqtt"); }
  { ScriptedTransport t; Lcg r; WsTransport w(&t, &r, "h", "/mqtt"); w.open("h", 443, true); (void)w.state();
    std::string k = wsKeyFrom(t.out);
    feedStr(t, "HTTP/1.1 101 x\r\nSec-WebSocket-Protocol: mqtt\r\nSec-WebSocket-Accept: " + wsAcceptFor(k) + "\r\n\r\n");
    CHECK(w.state() == LinkState::Open);
    const uint8_t cl[] = {0x03, 0xF0};  // 1008
    std::vector<uint8_t> f; wsEncodeFrame(8, cl, 2, false, 0, f); t.in.insert(t.in.end(), f.begin(), f.end());
    CHECK(w.state() == LinkState::Closed);
    LinkDiag d; CHECK(w.failure(d) && d.stage == FailStage::Closed && std::string(d.code) == "ws_close_1008"); }
}

int main() {
  test_codec(); test_jwt(); test_messages(); test_url_topic(); test_mqtt(); test_websocket();
  test_meshview_golden(); test_tx_advert_only(); test_slot_backoff_stagger(); test_queue_overflow(); test_clock_unsynced();
  test_jwt_renewal_and_acks(); test_ws_failures(); test_hostile_limits(); test_no_work_without_connection(); test_failure_reasons();
  printf("\n%d checks, %d failed\n", g_checks, g_fail);
  puts(g_fail ? "RESULT: FAIL" : "RESULT: PASS");
  return g_fail ? 1 : 0;
}
