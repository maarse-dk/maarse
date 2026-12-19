// Native tests: KissShim framing against byte vectors derived from
//   firmware/meshcore-gateway/src/examples/kiss_modem/KissModem.cpp (encodeFrame, onPacketReceived,
//   handleGetVersion, handleSetRadio, TX_DONE) and tools/meshcore-host/app/KissHub.cpp (writeFrame,
//   configureModem, onFrame, receive loop). Also Backoff and settings helpers.
#include <stdio.h>
#include <string.h>
#include <string>
#include <vector>

#include "../../firmware/maarse_repeater/net/Backoff.h"
#include "../../firmware/maarse_repeater/net/DateFloor.h"
#include "../../firmware/maarse_repeater/net/KissShim.h"
#include "../../firmware/maarse_repeater/net/NetSettings.h"

using namespace maarse::net;
typedef std::vector<uint8_t> Bytes;

static int g_checks = 0, g_fail = 0;
#define CHECK(c) do { g_checks++; if (!(c)) { g_fail++; printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); } } while (0)

struct FakeHost : ShimHost {
  int capacity = 8;
  std::vector<Bytes> injected;
  std::vector<std::string> logs;
  bool radioOk = false;
  uint32_t lastF = 0, lastBw = 0; uint8_t lastSf = 0, lastCr = 0, lastPwr = 0;
  bool injectPacket(const uint8_t* r, uint16_t n) override {
    if ((int)injected.size() >= capacity) return false;
    injected.emplace_back(r, r + n);
    return true;
  }
  bool applyRadio(uint32_t f, uint32_t b, uint8_t sf, uint8_t cr) override { lastF = f; lastBw = b; lastSf = sf; lastCr = cr; return radioOk; }
  bool applyTxPower(uint8_t p) override { lastPwr = p; return radioOk; }
  size_t controlStatus(uint8_t* out, size_t cap) override {
    size_t n = cap < 3 ? cap : 3;
    for (size_t i = 0; i < n; i++) out[i] = (uint8_t)(0xA0 + i);
    return n;
  }
  void log(const char* m) override { logs.push_back(m); }
};

struct CaptureSink : FrameSink {
  std::vector<Bytes> frames;
  bool fail = false;
  bool writeFrame(const uint8_t* d, size_t n) override {
    if (fail) return false;
    frames.emplace_back(d, d + n);
    return true;
  }
};

// Reference encoder: copy of KissHub::writeFrame / KissModem::encodeFrame behaviour.
static Bytes refFrame(uint8_t type, const Bytes& payload) {
  Bytes out{0xC0};
  auto put = [&](uint8_t b) {
    if (b == 0xC0) { out.push_back(0xDB); out.push_back(0xDC); }
    else if (b == 0xDB) { out.push_back(0xDB); out.push_back(0xDD); }
    else out.push_back(b);
  };
  put(type);
  for (uint8_t b : payload) put(b);
  out.push_back(0xC0);
  return out;
}
static Bytes hwFrame(uint8_t sub, const Bytes& d = {}) {
  Bytes p{sub};
  p.insert(p.end(), d.begin(), d.end());
  return refFrame(0x06, p);
}

// KissHub::loop receive parser, verbatim logic, returns decoded frames.
static std::vector<Bytes> kissHubParse(const Bytes& stream) {
  std::vector<Bytes> frames;
  Bytes rx; bool esc = false;
  for (uint8_t b : stream) {
    if (b == 0xC0) { if (!rx.empty()) frames.push_back(rx); rx.clear(); esc = false; }
    else if (esc) { rx.push_back(b == 0xDC ? 0xC0 : b == 0xDD ? 0xDB : b); esc = false; }
    else if (b == 0xDB) esc = true;
    else if (rx.size() < 600) rx.push_back(b);
  }
  return frames;
}

struct Rig {
  FakeHost host; CaptureSink sink; KissShim shim;
  Rig(RadioPolicy p = RadioPolicy::AckIgnore) : shim(host, sink, p) {}
  void feed(const Bytes& b) { shim.feed(b.data(), b.size()); }
};

static void test_rx_vectors() {
  Rig r;
  Bytes pkt{0x01, 0x02, 0xC0, 0xDB, 0xFF};
  CHECK(r.shim.sendRx(-7.5f, -95.0f, pkt.data(), (uint16_t)pkt.size()));
  CHECK(r.sink.frames.size() == 2);
  CHECK(r.sink.frames[0] == refFrame(0x00, pkt));
  // snr -7.5*4 = -30 = 0xE2, rssi -95 = 0xA1
  CHECK(r.sink.frames[1] == (Bytes{0xC0, 0x06, 0xF9, 0xE2, 0xA1, 0xC0}));
  // snr 9.75 -> 39 (0x27), rssi -0.9 -> truncates to 0
  r.sink.frames.clear();
  r.shim.sendRx(9.75f, -0.9f, pkt.data(), 5);
  CHECK(r.sink.frames[1] == (Bytes{0xC0, 0x06, 0xF9, 0x27, 0x00, 0xC0}));
  // fractional snr truncates toward zero like the (int8_t)(snr*4) cast upstream: -1.3*4=-5.2 -> -5
  r.sink.frames.clear();
  r.shim.sendRx(-1.3f, -120.9f, pkt.data(), 5);
  CHECK(r.sink.frames[1] == (Bytes{0xC0, 0x06, 0xF9, 0xFB, 0x88, 0xC0}));  // -5, -120
  // out-of-range clamps instead of UB
  r.sink.frames.clear();
  r.shim.sendRx(100.0f, 300.0f, pkt.data(), 5);
  CHECK(r.sink.frames[1] == (Bytes{0xC0, 0x06, 0xF9, 0x7F, 0x7F, 0xC0}));
  // empty and oversize packets are refused
  r.sink.frames.clear();
  CHECK(!r.shim.sendRx(0, 0, pkt.data(), 0));
  Bytes big(256, 1);
  CHECK(!r.shim.sendRx(0, 0, big.data(), 256));
  CHECK(r.sink.frames.empty());
  // a 255-byte packet of 0xC0 doubles in size and still fits
  Bytes worst(255, 0xC0);
  CHECK(r.shim.sendRx(1, 1, worst.data(), 255));
  CHECK(r.sink.frames[0].size() == 2 + 1 + 255 * 2);
  // KissHub decodes it back
  auto dec = kissHubParse(r.sink.frames[0]);
  CHECK(dec.size() == 1 && dec[0].size() == 256 && (dec[0][0] & 0x0F) == 0 && dec[0][1] == 0xC0);
}

static void test_txdone_version_ok() {
  Rig r;
  r.shim.sendTxDone(true);
  r.shim.sendTxDone(false);
  CHECK(r.sink.frames[0] == (Bytes{0xC0, 0x06, 0xF8, 0x01, 0xC0}));
  CHECK(r.sink.frames[1] == (Bytes{0xC0, 0x06, 0xF8, 0x00, 0xC0}));
  r.sink.frames.clear();
  r.feed(hwFrame(0x11));  // GET_VERSION exactly as KissHub::writeHw sends it
  CHECK(r.sink.frames.size() == 1 && r.sink.frames[0] == (Bytes{0xC0, 0x06, 0x91, 0x01, 0x00, 0xC0}));
  auto dec = kissHubParse(r.sink.frames[0]);
  CHECK(dec.size() == 1 && (dec[0][0] & 0x0F) == 6 && dec[0][1] == 0x91 && dec[0][2] == 1);
}

static void test_kisshub_config_sequence() {
  Rig r;
  // KissHub::configureModem, bytes as written by writeFrame/writeHw.
  Bytes rp(10);
  uint32_t f = 869525000, bw = 62500;
  memcpy(&rp[0], &f, 4); memcpy(&rp[4], &bw, 4); rp[8] = 8; rp[9] = 5;
  r.feed(hwFrame(0x09, rp));
  r.feed(hwFrame(0x0A, Bytes{22}));
  r.feed(refFrame(0x01, Bytes{1}));
  r.feed(refFrame(0x02, Bytes{255}));
  r.feed(refFrame(0x03, Bytes{5}));
  r.feed(hwFrame(0x11));
  CHECK(r.sink.frames.size() == 3);  // OK, OK, VERSION
  CHECK(r.sink.frames[0] == (Bytes{0xC0, 0x06, 0xF0, 0xC0}));
  CHECK(r.sink.frames[1] == (Bytes{0xC0, 0x06, 0xF0, 0xC0}));
  CHECK(r.sink.frames[2][2] == 0x91);
  CHECK(r.host.injected.empty());
  CHECK(r.host.logs.size() == 2);          // both radio commands logged, none applied
  CHECK(r.host.lastF == 0);                 // applyRadio never called under AckIgnore
  CHECK(r.shim.counters().radioCmds == 2);
}

static void test_radio_policies() {
  Bytes rp(10, 0);
  {
    Rig r(RadioPolicy::Error);
    r.feed(hwFrame(0x09, rp));
    r.feed(hwFrame(0x0A, Bytes{14}));
    CHECK(r.sink.frames[0] == (Bytes{0xC0, 0x06, 0xF1, 0x02, 0xC0}));
    CHECK(r.sink.frames[1] == (Bytes{0xC0, 0x06, 0xF1, 0x02, 0xC0}));
  }
  {
    Rig r(RadioPolicy::Apply);
    r.host.radioOk = false;
    r.feed(hwFrame(0x0A, Bytes{14}));
    CHECK(r.sink.frames[0] == (Bytes{0xC0, 0x06, 0xF1, 0x03, 0xC0}));  // NO_CALLBACK
    r.host.radioOk = true;
    r.sink.frames.clear();
    uint32_t f = 868000000; memcpy(&rp[0], &f, 4); rp[8] = 10;
    r.feed(hwFrame(0x09, rp));
    CHECK(r.sink.frames[0] == (Bytes{0xC0, 0x06, 0xF0, 0xC0}) && r.host.lastF == 868000000 && r.host.lastSf == 10);
  }
  {
    Rig r;  // length errors even when ignoring, like upstream
    r.feed(hwFrame(0x09, Bytes{1, 2, 3}));
    r.feed(hwFrame(0x0A));
    CHECK(r.sink.frames[0] == (Bytes{0xC0, 0x06, 0xF1, 0x01, 0xC0}));
    CHECK(r.sink.frames[1] == (Bytes{0xC0, 0x06, 0xF1, 0x01, 0xC0}));
    r.sink.frames.clear();
    r.feed(hwFrame(0x2F));  // unknown hardware command
    CHECK(r.sink.frames[0] == (Bytes{0xC0, 0x06, 0xF1, 0x05, 0xC0}));
  }
}

static void test_data_inject_and_busy() {
  Rig r;
  Bytes pkt{0x11, 0xC0, 0x22, 0xDB, 0x33};
  r.feed(refFrame(0x00, pkt));
  CHECK(r.host.injected.size() == 1 && r.host.injected[0] == pkt);
  r.host.capacity = 1;
  r.feed(refFrame(0x00, pkt));
  CHECK(r.host.injected.size() == 1);
  CHECK(r.sink.frames.size() == 1 && r.sink.frames[0] == (Bytes{0xC0, 0x06, 0xF1, 0x07, 0xC0}));
  // KissHub reads TX_BUSY as ERROR with data[0] == 7
  auto dec = kissHubParse(r.sink.frames[0]);
  CHECK(dec[0][1] == 0xF1 && dec[0][2] == 0x07);
  // empty and oversize DATA are ignored without a reply
  r.sink.frames.clear();
  r.host.capacity = 8;
  r.feed(Bytes{0xC0, 0x00, 0xC0});
  r.feed(refFrame(0x00, Bytes(256, 9)));
  CHECK(r.sink.frames.empty() && r.host.injected.size() == 1);
  // max size packet accepted
  r.feed(refFrame(0x00, Bytes(255, 7)));
  CHECK(r.host.injected.size() == 2 && r.host.injected[1].size() == 255);
}

static void test_fragmented_input() {
  Bytes pkt{0x11, 0xC0, 0x22, 0xDB, 0x33};
  Bytes stream = refFrame(0x00, pkt);
  Bytes more = hwFrame(0x11);
  stream.insert(stream.end(), more.begin(), more.end());
  stream.insert(stream.end(), more.begin(), more.end());
  Rig whole; whole.feed(stream);
  Rig bytewise;
  for (uint8_t b : stream) bytewise.shim.feed(&b, 1);
  Rig chunks;
  for (size_t i = 0; i < stream.size(); i += 3) chunks.shim.feed(stream.data() + i, stream.size() - i < 3 ? stream.size() - i : 3);
  for (Rig* r : {&bytewise, &chunks}) {
    CHECK(r->host.injected == whole.host.injected);
    CHECK(r->sink.frames == whole.sink.frames);
  }
  CHECK(whole.host.injected.size() == 1 && whole.sink.frames.size() == 2);
  // split exactly inside an escape pair
  Rig esc;
  Bytes f = refFrame(0x00, Bytes{0xC0});  // C0 00 DB DC C0
  esc.shim.feed(f.data(), 3);
  CHECK(esc.host.injected.empty());
  esc.shim.feed(f.data() + 3, f.size() - 3);
  CHECK(esc.host.injected.size() == 1 && esc.host.injected[0] == Bytes{0xC0});
}

static void test_robustness() {
  Rig r;
  // leading garbage before the first FEND is ignored
  r.feed(Bytes{1, 2, 3, 4});
  CHECK(r.host.injected.empty());
  // invalid escape byte is skipped, frame continues (upstream behaviour)
  r.feed(Bytes{0xC0, 0x00, 0x41, 0xDB, 0x99, 0x42, 0xC0});
  CHECK(r.host.injected.size() == 1 && r.host.injected[0] == (Bytes{0x41, 0x42}));
  // frame with a port nibble and CMD_RETURN are ignored
  r.feed(Bytes{0xC0, 0x10, 0x55, 0xC0});
  r.feed(Bytes{0xC0, 0xFF, 0xC0});
  r.feed(Bytes{0xC0, 0xA0, 0x01, 0x02, 0xC0});  // the control type we did NOT choose: port 10
  CHECK(r.host.injected.size() == 1 && r.sink.frames.empty());
  // overflow without FEND: resets, ignores the rest, recovers at the next FEND
  Bytes junk{0xC0, 0x00};
  junk.insert(junk.end(), 600, 0x55);
  r.feed(junk);
  CHECK(r.shim.counters().overflow == 1);
  r.feed(refFrame(0x00, Bytes{0x77}));
  CHECK(r.host.injected.size() == 2 && r.host.injected[1] == Bytes{0x77});
  // reset() drops a half frame
  r.feed(Bytes{0xC0, 0x00, 0x01});
  r.shim.reset();
  r.feed(Bytes{0x02, 0xC0});
  CHECK(r.host.injected.size() == 2);
}

static void test_flood() {
  Rig r;
  r.host.capacity = 8;
  Bytes one = refFrame(0x00, Bytes(100, 0x5A));
  Bytes flood;
  const int N = 20000;
  for (int i = 0; i < N; i++) flood.insert(flood.end(), one.begin(), one.end());
  r.feed(flood);
  CHECK(r.host.injected.size() == 8);
  CHECK(r.shim.counters().dataBusy == (uint32_t)(N - 8));
  CHECK(r.sink.frames.size() == (size_t)(N - 8));
  CHECK(r.shim.counters().dataIn == 8);
  // still alive: a version request is answered after the flood
  r.sink.frames.clear();
  r.feed(hwFrame(0x11));
  CHECK(r.sink.frames.size() == 1 && r.sink.frames[0][2] == 0x91);
  // flood of unknown hardware commands: one ERROR each, no state leak
  Rig u;
  Bytes bad = hwFrame(0x7E, Bytes{1, 2, 3});
  for (int i = 0; i < 5000; i++) u.feed(bad);
  CHECK(u.sink.frames.size() == 5000);
  // a dead sink counts drops and never loops forever
  Rig d; d.sink.fail = true;
  for (int i = 0; i < 100; i++) d.feed(bad);
  CHECK(d.shim.counters().outDropped == 100);
}

static void test_control() {
  Rig r;
  // PING nonce 0x04030201 -> STATUS: type 0x0A, 0x81, nonce, host status bytes
  r.feed(refFrame(0x0A, Bytes{0x01, 1, 2, 3, 4}));
  CHECK(r.sink.frames.size() == 1);
  CHECK(r.sink.frames[0] == (Bytes{0xC0, 0x0A, 0x81, 1, 2, 3, 4, 0xA0, 0xA1, 0xA2, 0xC0}));
  // KissHub ignores command 0x0A (it only acts on 0x00 and 0x06)
  auto dec = kissHubParse(r.sink.frames[0]);
  CHECK((dec[0][0] & 0x0F) == 0x0A);
  // short PING
  r.sink.frames.clear();
  r.feed(refFrame(0x0A, Bytes{0x01, 1}));
  CHECK(r.sink.frames[0] == (Bytes{0xC0, 0x0A, 0xFF, 0x01, 0x01, 0xC0}));
  // reserved OTA subtypes and unknown ones: unsupported
  for (uint8_t sub : {0x10, 0x11, 0x12, 0x13, 0x1F, 0x55}) {
    r.sink.frames.clear();
    r.feed(refFrame(0x0A, Bytes{sub, 9, 9}));
    CHECK(r.sink.frames.size() == 1 && r.sink.frames[0] == (Bytes{0xC0, 0x0A, 0xFF, sub, 0x05, 0xC0}));
  }
  // empty control frame: counted, no reply
  r.sink.frames.clear();
  r.feed(Bytes{0xC0, 0x0A, 0xC0});
  CHECK(r.sink.frames.empty());
  CHECK(r.shim.counters().ctrlIn >= 8);
}

// E2: OTA subtypes go to the host; replies leave through sendControl as type 0x0A frames.
struct OtaHost : FakeHost {
  std::vector<Bytes> seen;
  bool take = true;
  bool onOtaControl(const uint8_t* p, size_t n) override {
    seen.emplace_back(p, p + n);
    return take;
  }
};
struct OtaRig {
  OtaHost host;
  CaptureSink sink;
  KissShim shim;
  OtaRig() : shim(host, sink) {}
  void feed(const Bytes& b) { shim.feed(b.data(), b.size()); }
};
static void test_ota_dispatch() {
  OtaRig r;
  // offer-like frame (subtype 0x10 plus a payload with bytes that need KISS escaping)
  Bytes offer{0x10, 0xC0, 0xDB, 1, 2, 3};
  r.feed(refFrame(0x0A, offer));
  CHECK(r.host.seen.size() == 1 && r.host.seen[0] == offer);
  CHECK(r.sink.frames.empty());  // taken: no automatic ERROR reply
  for (uint8_t sub : {0x11, 0x12, 0x13, 0x14, 0x1F}) r.feed(refFrame(0x0A, Bytes{sub, 7}));
  CHECK(r.host.seen.size() == 6);
  // PING and unknown subtypes never reach the OTA hook
  r.feed(refFrame(0x0A, Bytes{0x01, 1, 2, 3, 4}));
  r.feed(refFrame(0x0A, Bytes{0x55, 1}));
  CHECK(r.host.seen.size() == 6);
  // a host that does not take it: old behaviour (ERROR / unsupported)
  r.host.take = false;
  r.sink.frames.clear();
  r.feed(refFrame(0x0A, Bytes{0x10, 1}));
  CHECK(r.sink.frames.size() == 1 && r.sink.frames[0] == (Bytes{0xC0, 0x0A, 0xFF, 0x10, 0x05, 0xC0}));
  // sendControl: a CHUNK-sized payload, escaped like every frame; refused when empty or too long
  r.sink.frames.clear();
  Bytes chunk(405, 0xC0);
  chunk[0] = 0x12;
  CHECK(r.shim.sendControl(chunk.data(), chunk.size()));
  CHECK(r.sink.frames.size() == 1 && r.sink.frames[0] == refFrame(0x0A, chunk));
  CHECK(!r.shim.sendControl(chunk.data(), 0));
  CHECK(!r.shim.sendControl(chunk.data(), 406));
  r.sink.fail = true;
  CHECK(!r.shim.sendControl(chunk.data(), 5));  // socket refused it
}

static void test_backoff() {
  Backoff b(5000, 120000);
  uint32_t prev = 0;
  for (int i = 0; i < 12; i++) {
    uint32_t d = b.next(0);
    CHECK(d >= prev);
    CHECK(d <= 120000);
    prev = d;
  }
  CHECK(prev == 120000);
  b.reset();
  CHECK(b.next(0) == 5000);
  CHECK(b.next(0) == 10000);
  Backoff j(1000, 1000);
  for (uint32_t r = 0; r < 5000; r += 37) { uint32_t d = j.next(r); CHECK(d >= 1000 && d <= 1200); }
}

static void test_settings() {
  NetSettings s;
  CHECK(!s.wifiConfigured() && !s.tunnelConfigured());
  CHECK(strcmp(s.ntpServer(), "pool.ntp.org") == 0);
  const char* secret = "0123456789abcdef0123";
  const char* pin = "00112233445566778899aabbccddeeff";
  std::string code = std::string("MP1;Backbone.Example.org;5056;") + secret + ";" + pin;
  // The pairing code itself is parsed by cfg::parsePairingCode (tests/config); here only its result.
  strcpy(s.host, "backbone.example.org"); s.port = 5056;
  snprintf(s.token, sizeof(s.token), "pair-%s-%s", secret, pin);
  CHECK(s.pairing() && s.tunnelConfigured());
  CHECK(strcmp(s.hostName(), "maarse-repeater") == 0);
  CHECK(strcmp(s.token, (std::string("pair-") + secret + "-" + pin).c_str()) == 0);
  CHECK(validDnsName("a-b.c1.example") && !validDnsName("-a.b") && !validDnsName("a..b") && !validDnsName(""));
  std::string body(130, 'A');
  char pem[512];
  CHECK(pemFromBody(body.c_str(), pem, sizeof(pem)));
  CHECK(strncmp(pem, "-----BEGIN CERTIFICATE-----\n", 28) == 0);
  CHECK(strstr(pem, "-----END CERTIFICATE-----\n") != nullptr);
  CHECK(!pemFromBody(body.c_str(), pem, 100));
  CHECK(!pemFromBody("short", pem, sizeof(pem)));
  std::string badc(130, 'A'); badc[5] = '!';
  CHECK(!pemFromBody(badc.c_str(), pem, sizeof(pem)));
}

// Stage G: floor date for the tunnel certificate while the clock is unsynced.
static void test_date_floor() {
  Ymd f;
  CHECK(parseCDate("Dec 19 2026", f) && f.y == 2026 && f.m == 12 && f.d == 19);
  CHECK(parseCDate("Jan  9 2027", f) && f.y == 2027 && f.m == 1 && f.d == 9);   // __DATE__ pads the day with a space
  CHECK(parseCDate("Feb 28 2030", f) && f.m == 2);
  CHECK(!parseCDate("", f)); CHECK(!parseCDate("Xyz 19 2026", f)); CHECK(!parseCDate("Dec 99 2026", f)); CHECK(!parseCDate("Dec 19 1999", f));
  Ymd floor; parseCDate("Dec 19 2026", floor);
  Ymd past{2026, 12, 18}, same{2026, 12, 19}, later{2027, 1, 1}, old{2020, 5, 1}, monthBefore{2026, 11, 30};
  CHECK(expiredBeforeFloor(past, floor)); CHECK(expiredBeforeFloor(old, floor)); CHECK(expiredBeforeFloor(monthBefore, floor));
  CHECK(!expiredBeforeFloor(same, floor)); CHECK(!expiredBeforeFloor(later, floor));
}

int main() {
  test_rx_vectors();
  test_txdone_version_ok();
  test_kisshub_config_sequence();
  test_radio_policies();
  test_data_inject_and_busy();
  test_fragmented_input();
  test_robustness();
  test_flood();
  test_control();
  test_ota_dispatch();
  test_backoff();
  test_settings();
  test_date_floor();
  printf("%d checks, %d failed\n", g_checks, g_fail);
  if (g_fail == 0) printf("ALL OK\n");
  return g_fail ? 1 : 0;
}
