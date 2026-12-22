// Native tests for the OTA update core: codec, receiver state machine, rollback validator.
// Real Ed25519 (MeshCore's lib) and a real SHA-256 (portable, below); fakes for flash, clock, tunnel.
#include <stdio.h>
#include <string.h>
#include <stdlib.h>
#include <algorithm>
#include <string>
#include <vector>

#include "OtaProtocol.h"
#include "OtaReceiver.h"
#include "OtaValidator.h"
extern "C" {
#include "ed_25519.h"
}

using namespace maarse::ota;

static int g_fail = 0, g_checks = 0;
#define CHECK(c) do { g_checks++; if (!(c)) { g_fail++; printf("  FAIL line %d  %s\n", __LINE__, #c); } } while (0)
static void section(const char* n) { printf("%s\n", n); }

// ---------- portable SHA-256 ----------
struct SoftSha : Sha256 {
  uint32_t h[8]; uint8_t buf[64]; size_t bl; uint64_t total;
  static uint32_t rr(uint32_t x, int n) { return (x >> n) | (x << (32 - n)); }
  void block(const uint8_t* p) {
    static const uint32_t K[64] = {
      0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
      0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
      0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
      0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2};
    uint32_t w[64];
    for (int i = 0; i < 16; i++) w[i] = (uint32_t)p[4*i] << 24 | (uint32_t)p[4*i+1] << 16 | (uint32_t)p[4*i+2] << 8 | p[4*i+3];
    for (int i = 16; i < 64; i++) {
      uint32_t s0 = rr(w[i-15],7) ^ rr(w[i-15],18) ^ (w[i-15] >> 3), s1 = rr(w[i-2],17) ^ rr(w[i-2],19) ^ (w[i-2] >> 10);
      w[i] = w[i-16] + s0 + w[i-7] + s1;
    }
    uint32_t a=h[0],b=h[1],c=h[2],d=h[3],e=h[4],f=h[5],g=h[6],hh=h[7];
    for (int i = 0; i < 64; i++) {
      uint32_t t1 = hh + (rr(e,6)^rr(e,11)^rr(e,25)) + ((e&f)^(~e&g)) + K[i] + w[i];
      uint32_t t2 = (rr(a,2)^rr(a,13)^rr(a,22)) + ((a&b)^(a&c)^(b&c));
      hh=g; g=f; f=e; e=d+t1; d=c; c=b; b=a; a=t1+t2;
    }
    h[0]+=a;h[1]+=b;h[2]+=c;h[3]+=d;h[4]+=e;h[5]+=f;h[6]+=g;h[7]+=hh;
  }
  void begin() override {
    static const uint32_t i0[8] = {0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19};
    memcpy(h, i0, sizeof h); bl = 0; total = 0;
  }
  void update(const uint8_t* d, size_t n) override {
    total += n;
    while (n) { size_t k = std::min<size_t>(64 - bl, n); memcpy(buf + bl, d, k); bl += k; d += k; n -= k; if (bl == 64) { block(buf); bl = 0; } }
  }
  void finish(uint8_t out[32]) override {
    uint64_t bits = total * 8; uint8_t pad = 0x80; update(&pad, 1); pad = 0;
    while (bl != 56) update(&pad, 1);
    uint8_t l[8]; for (int i = 0; i < 8; i++) l[i] = (uint8_t)(bits >> (56 - 8*i));
    update(l, 8);
    for (int i = 0; i < 8; i++) { out[4*i] = h[i] >> 24; out[4*i+1] = h[i] >> 16; out[4*i+2] = h[i] >> 8; out[4*i+3] = (uint8_t)h[i]; }
  }
};
static std::vector<uint8_t> sha(const std::vector<uint8_t>& d) {
  SoftSha s; s.begin(); s.update(d.data(), d.size()); std::vector<uint8_t> o(32); s.finish(o.data()); return o;
}
static std::string hex(const uint8_t* p, size_t n) { std::string s; char b[3]; for (size_t i = 0; i < n; i++) { snprintf(b, 3, "%02x", p[i]); s += b; } return s; }
static std::vector<uint8_t> unhex(const char* s) { std::vector<uint8_t> o; for (size_t i = 0; s[i]; i += 2) { unsigned v; sscanf(s + i, "%2x", &v); o.push_back((uint8_t)v); } return o; }

// ---------- fakes ----------
struct FakeClock : Clock { uint32_t t = 1000; uint32_t nowMs() override { return t; } };
struct RealVerifier : Ed25519Verifier {
  bool verify(const uint8_t sig[64], const uint8_t* m, size_t n, const uint8_t pub[32]) override { return ed25519_verify(sig, m, n, pub) == 1; }
};
struct Rep : Reporter {
  std::vector<std::string> log;
  void event(const char* w, uint32_t, uint32_t) override { log.push_back(w); }
};
// Flash: this object is the persistent state. Power loss = destroy the receiver, keep the flash.
struct FakeFlash : FlashWriter {
  uint32_t slot = 64 * 1024;
  std::vector<uint8_t> data;
  bool open = false, bootSet = false, endOk = true, writeFail = false;
  int begins = 0, aborts = 0, writes = 0;
  std::vector<std::string> calls;
  uint32_t slotSize() override { return slot; }
  bool begin(uint32_t) override { calls.push_back("begin"); begins++; data.clear(); open = true; bootSet = false; return true; }
  bool write(const uint8_t* d, size_t n) override { calls.push_back("write"); if (!open || writeFail) return false; writes++; data.insert(data.end(), d, d + n); return true; }
  bool end() override { calls.push_back("end"); open = false; return endOk; }
  bool setBootPartition() override { calls.push_back("setboot"); bootSet = true; return true; }
  bool revertBootPartition() override { calls.push_back("unboot"); bootSet = false; return true; }
  void abort() override { calls.push_back("abort"); aborts++; open = false; data.clear(); }
};
struct FakeHost : Host {
  std::vector<std::vector<uint8_t>> out;
  bool sendOk = true, quiet = true, window = true; int reboots = 0;
  bool send(const uint8_t* p, size_t n) override { if (!sendOk) return false; out.emplace_back(p, p + n); return true; }
  bool radioQuiet() override { return quiet; }
  bool flashWindowOpen() override { return window; }
  void reboot() override { reboots++; }
  int count(uint8_t sub) { int c = 0; for (auto& m : out) if (m[0] == sub) c++; return c; }
  bool lastGet(uint32_t& off, uint16_t& len) { for (size_t i = out.size(); i-- > 0;) if (out[i][0] == SUB_GET) return decodeGet(out[i].data(), out[i].size(), off, len); return false; }
  int lastError() { for (size_t i = out.size(); i-- > 0;) if (out[i][0] == SUB_ERROR) return out[i][1]; return -1; }
};

// ---------- test signer (same scheme as maarse-crypto/src/ota.rs) ----------
struct Signer {
  uint8_t pub[32], priv[64];
  explicit Signer(const char* text) {
    SoftSha s; s.begin(); s.update((const uint8_t*)text, strlen(text)); uint8_t seed[32]; s.finish(seed);
    ed25519_create_keypair(pub, priv, seed);
  }
  std::vector<uint8_t> manifest(uint16_t board, uint32_t version, const std::vector<uint8_t>& image, uint8_t flags = 0) const {
    std::vector<uint8_t> m(112, 0);
    memcpy(m.data(), "MOTA", 4); m[4] = 1; m[5] = flags; m[6] = (uint8_t)board; m[7] = (uint8_t)(board >> 8);
    for (int i = 0; i < 4; i++) { m[8 + i] = (uint8_t)(version >> (8 * i)); m[12 + i] = (uint8_t)(image.size() >> (8 * i)); }
    auto h = sha(image); memcpy(&m[16], h.data(), 32);
    uint8_t msg[66]; signedMessage(m.data(), msg);
    ed25519_sign(&m[48], msg, 66, pub, priv);
    return m;
  }
};
static const char* DEV_TEXT = "maarse/dev-release-key/NOT-FOR-RELEASES";

static std::vector<uint8_t> makeImage(size_t n) {
  std::vector<uint8_t> v(n);
  v[0] = 0xE9;
  for (size_t i = 1; i < n; i++) v[i] = (uint8_t)((i - 1) * 7 + 3);
  return v;
}

// ---------- harness ----------
struct Rig {
  FakeClock clk; FakeFlash* flash; bool ownFlash; SoftSha sha_; RealVerifier ver; Rep rep; FakeHost host; Signer sg;
  ReceiverConfig cfg; OtaReceiver* rx = nullptr;
  explicit Rig(FakeFlash* f = nullptr) : sg(DEV_TEXT) {
    ownFlash = !f; flash = f ? f : new FakeFlash();
    memcpy(cfg.pubkey, sg.pub, 32);
    cfg.board = BOARD_HELTEC_V4_HYBRID; cfg.runningVersion = 0x930;  // 0.9.48
    mk();
  }
  void mk() { delete rx; rx = new OtaReceiver(cfg, *flash, clk, sha_, ver, rep, host); rx->setAllowRemote(AllowRemote::Any); rx->onLinkUp(); }
  ~Rig() { delete rx; if (ownFlash) delete flash; }
  void offer(const std::vector<uint8_t>& m, bool paired = true) {
    uint8_t b[128]; size_t n = encodeOffer(b, sizeof b, m.data()); rx->onMessage(b, n, paired);
  }
  void chunk(uint32_t off, const uint8_t* d, size_t n) { uint8_t b[420]; size_t l = encodeChunk(b, sizeof b, off, d, n); rx->onMessage(b, l, true); }
  // Plays the server: sends the next chunk at the radio's offset until it stops receiving.
  int serve(const std::vector<uint8_t>& img, size_t chunkSz = 256, int maxChunks = 1000000) {
    int sent = 0;
    while (sent < maxChunks && rx->state() == OtaReceiver::Receiving) {
      uint32_t o = rx->offset();
      size_t n = std::min<size_t>(chunkSz, img.size() - o);
      chunk(o, img.data() + o, n); sent++;
    }
    return sent;
  }
};

static const char* GOLD_MANIFEST = "4d4f54410100030030090000e803000003ec25df4ded4aa4d120e1e0a2a22f52cd7e4d5157c07a3cbcbe7f570b8780ae0ea4a76721cd4d01810084b837cf8caf5a171f7f0805c62f9a9021e7e7850e5bc13369fcc2f41e9ff9b659813c28176875e7982c020d94641d1a35fbae341d03";
static const char* GOLD_PUB = "88e8a6bed1c0b11ce46a84bc78105ce7a5cba00802bf2cb3283e19a8108e8fc3";

static void test_codec() {
  section("codec");
  uint8_t b[600];
  auto m = unhex(GOLD_MANIFEST);
  Manifest mm; CHECK(parseManifest(m.data(), m.size(), mm));
  CHECK(mm.board == 3 && mm.version == 0x930 && mm.size == 1000 && mm.flags == 0);
  size_t n = encodeOffer(b, sizeof b, m.data()); CHECK(n == 113 && b[0] == 0x10 && memcmp(b + 1, m.data(), 112) == 0);
  uint32_t off; uint16_t len; n = encodeGet(b, sizeof b, 0x01020304, 513); CHECK(n == 7 && decodeGet(b, n, off, len) && off == 0x01020304 && len == 513);
  CHECK(b[1] == 4 && b[5] == 0x01 && b[6] == 0x02);  // little endian, 513 = 0x0201
  uint8_t d[5] = {1, 2, 3, 4, 5}; const uint8_t* dp; size_t dn;
  n = encodeChunk(b, sizeof b, 77, d, 5); CHECK(n == 10 && decodeChunk(b, n, off, dp, dn) && off == 77 && dn == 5 && !memcmp(dp, d, 5));
  CHECK(!decodeChunk(b, 4, off, dp, dn));
  uint8_t big[401] = {0}; CHECK(encodeChunk(b, sizeof b, 0, big, 401) == 0);
  uint32_t v; n = encodeDone(b, sizeof b, 0x930); CHECK(n == 5 && decodeDone(b, n, v) && v == 0x930);
  StatusMsg s = {1, 2, 1, 2, 10, 20, 30, 40}, s2; n = encodeStatus(b, sizeof b, s);
  s.trialLeftS = 900; s.board = 5; s.rolledBack = 1; n = encodeStatus(b, sizeof b, s);
  CHECK(n == 26 && decodeStatus(b, n, s2) && s2.trialLeftS == 900 && s2.board == 5 && s2.rolledBack == 1);
  CHECK(b[21] == 0x84 && b[22] == 0x03 && b[23] == 5 && b[24] == 0 && b[25] == 1);  // little endian
  CHECK(decodeStatus(b, 21, s2) && s2.trialLeftS == 0 && s2.board == 0);            // the first build's 21 bytes still decode
  CHECK(!decodeStatus(b, 20, s2));
  CHECK(encodeStatus(b, 25, s) == 0);
  CHECK(encodeKeep(b, sizeof b) == 1 && b[0] == 0x15 && encodeRevert(b, sizeof b) == 1 && b[0] == 0x16);
  n = encodeStatus(b, sizeof b, s);
  CHECK(n == 26 && decodeStatus(b, n, s2) && s2.state == 1 && s2.lastError == 2 && s2.pending == 1 && s2.allow == 2 && s2.runningVersion == 10 && s2.offeredVersion == 20 && s2.offset == 30 && s2.size == 40);
  uint8_t c; uint32_t dt; bool has;
  n = encodeError(b, sizeof b, ERR_FLASH, 9, true); CHECK(n == 6 && decodeError(b, n, c, dt, has) && c == ERR_FLASH && dt == 9 && has);
  n = encodeError(b, sizeof b, ERR_BUSY, 0, false); CHECK(n == 2 && decodeError(b, n, c, dt, has) && !has);
  CHECK(!decodeGet(b, 7, off, len));  // wrong subtype
  auto bad = m; bad[0] = 'X'; CHECK(!parseManifest(bad.data(), bad.size(), mm));
  bad = m; bad[4] = 2; CHECK(!parseManifest(bad.data(), bad.size(), mm));
  bad = m; bad[5] = 0x80; CHECK(!parseManifest(bad.data(), bad.size(), mm));  // unknown flag
  bad = m; bad[12] = bad[13] = bad[14] = bad[15] = 0; CHECK(!parseManifest(bad.data(), bad.size(), mm));
  CHECK(!parseManifest(m.data(), 111, mm));
}

static void test_golden() {
  section("golden vector from maarse-sign (Rust, dev key) verified by the C++ Ed25519");
  Signer dev(DEV_TEXT);
  CHECK(hex(dev.pub, 32) == GOLD_PUB);  // same key derivation
  auto m = unhex(GOLD_MANIFEST);
  uint8_t msg[66]; signedMessage(m.data(), msg);
  RealVerifier v; CHECK(v.verify(&m[48], msg, 66, dev.pub));
  auto img = makeImage(1000);
  CHECK(dev.manifest(3, 0x930, img) == m);  // our signer reproduces the Rust signature byte for byte
  Rig r; r.cfg.board = 3; r.cfg.runningVersion = 0x92f; r.mk();
  r.offer(m);
  CHECK(r.rx->state() == OtaReceiver::Receiving);
  r.serve(img);
  CHECK(r.rx->state() == OtaReceiver::Staged && r.flash->data == img && r.flash->bootSet);
}

static void test_happy_and_order() {
  section("happy path: verify before set-boot, quiet moment before reboot");
  Rig r; auto img = makeImage(5000);
  r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img));
  CHECK(r.rx->state() == OtaReceiver::Receiving && r.host.count(SUB_GET) == 1);
  uint32_t off; uint16_t len; CHECK(r.host.lastGet(off, len) && off == 0 && len == 1024);
  r.serve(img);
  CHECK(r.rx->state() == OtaReceiver::Staged);
  CHECK(r.flash->data == img);
  CHECK(r.flash->calls.front() == "begin" && r.flash->calls.back() == "setboot");
  CHECK(r.flash->calls[r.flash->calls.size() - 2] == "end");
  CHECK(r.host.count(SUB_DONE) == 1);
  r.host.quiet = false; r.clk.t += 60000; r.rx->tick(); CHECK(r.host.reboots == 0);  // radio busy: never
  r.host.quiet = true; r.rx->tick(); CHECK(r.host.reboots == 0);                    // quiet, not held yet
  r.clk.t += 2000; r.rx->tick(); CHECK(r.host.reboots == 0);
  r.host.quiet = false; r.rx->tick(); r.host.quiet = true; r.rx->tick(); r.clk.t += 4000; r.rx->tick(); CHECK(r.host.reboots == 0);  // activity restarted the hold
  r.clk.t += 2000; r.rx->tick(); CHECK(r.host.reboots == 1 && r.rx->state() == OtaReceiver::Rebooting);
  Rig q; uint8_t b[4]; size_t n = encodeStatusQuery(b, sizeof b); q.rx->onMessage(b, n, true);
  StatusMsg s; CHECK(q.host.count(SUB_STATUS) == 1 && decodeStatus(q.host.out[0].data(), q.host.out[0].size(), s) && s.runningVersion == 0x930 && s.allow == 2);
}

static void test_admin_and_noauto() {
  section("admin apply, autoReboot off");
  Rig r; r.cfg.autoReboot = false; r.mk(); auto img = makeImage(600);
  r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img)); r.serve(img);
  CHECK(r.rx->state() == OtaReceiver::Staged);
  r.clk.t += 600000; r.rx->tick(); CHECK(r.host.reboots == 0);
  CHECK(r.rx->applyNow()); r.rx->tick(); CHECK(r.host.reboots == 1);
  Rig e; CHECK(!e.rx->applyNow());
}

static void expectReject(Rig& r, const std::vector<uint8_t>& m, ErrCode e, bool paired = true) {
  int beforeBegins = r.flash->begins;
  r.offer(m, paired);
  CHECK(r.host.lastError() == (int)e);
  CHECK(r.rx->lastError() == e);
  CHECK(r.flash->begins == beforeBegins);  // flash never touched
  CHECK(!r.flash->bootSet);
}

static void test_rejections() {
  section("offer validation");
  auto img = makeImage(2000);
  { Rig r; auto m = r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img); m[60] ^= 1; expectReject(r, m, ERR_BAD_SIGNATURE); CHECK(r.rx->state() == OtaReceiver::Idle); }
  { Rig r; auto m = r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img); m[20] ^= 1; expectReject(r, m, ERR_BAD_SIGNATURE); }  // tampered sha
  { Rig r; auto m = r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img); m[9] ^= 1; expectReject(r, m, ERR_BAD_SIGNATURE); }   // tampered version
  { Rig r; auto m = r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img); m[12] ^= 1; expectReject(r, m, ERR_BAD_SIGNATURE); }  // tampered size
  { Rig r; auto m = r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img); m[5] = FLAG_DOWNGRADE; expectReject(r, m, ERR_BAD_MANIFEST); }  // flag added afterwards: refused before any crypto
  { Rig r; expectReject(r, r.sg.manifest(3, 0x931, img), ERR_WRONG_BOARD); }  // a Må:rse heltec-v4 image is not the hybrid
  { Rig r; expectReject(r, r.sg.manifest(BOARD_HELTEC_V4_HYBRID_TFT, 0x931, img), ERR_WRONG_BOARD); }
  { Rig r; Signer other("some other key"); expectReject(r, other.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img), ERR_BAD_SIGNATURE); }
  { Rig r; expectReject(r, r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x930, img), ERR_NOT_NEWER); }  // equal
  { Rig r; expectReject(r, r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x92f, img), ERR_NOT_NEWER); }  // older
  { Rig r; expectReject(r, r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x92f, img, FLAG_DOWNGRADE), ERR_BAD_MANIFEST); }  // even a SIGNED downgrade flag: never over the tunnel
  { Rig r; expectReject(r, r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img, 0x80), ERR_BAD_MANIFEST); }
  { Rig r; auto big = makeImage(70000); expectReject(r, r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, big), ERR_TOO_LARGE); }
  { Rig r; auto m = r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img); m[5] = 0x40; expectReject(r, m, ERR_BAD_MANIFEST); }
  { Rig r; auto m = r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img); m[0] = 'X'; expectReject(r, m, ERR_BAD_MANIFEST); }
  { Rig r; uint8_t b[10] = {SUB_OFFER, 1, 2, 3}; r.rx->onMessage(b, 4, true); CHECK(r.host.lastError() == ERR_BAD_MANIFEST); CHECK(r.rx->state() == OtaReceiver::Idle); }
  { Rig r; memset(r.cfg.pubkey, 0, 32); r.mk(); expectReject(r, r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img), ERR_NO_KEY); }
  { Rig r; uint8_t b[2] = {0x1E, 0}; r.rx->onMessage(b, 2, true); CHECK(r.host.lastError() == ERR_BAD_MESSAGE); }
}

static void test_allow_remote() {
  section("ota.allow_remote");
  auto img = makeImage(700);
  { Rig r; r.rx->setAllowRemote(AllowRemote::Off); expectReject(r, r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img), ERR_DISABLED); }
  { Rig r; r.rx->setAllowRemote(AllowRemote::Paired); expectReject(r, r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img), ERR_NOT_PAIRED, false);
    r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img), true); CHECK(r.rx->state() == OtaReceiver::Receiving); }
  { Rig r; r.rx->setAllowRemote(AllowRemote::Any); r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img), false); CHECK(r.rx->state() == OtaReceiver::Receiving); }
  { Rig r; r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img)); r.rx->setAllowRemote(AllowRemote::Off);
    r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x932, img)); CHECK(r.host.lastError() == ERR_DISABLED); }
}

static void test_busy() {
  section("already updating / staged");
  auto img = makeImage(700);
  Rig r; r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img)); int begins = r.flash->begins;
  r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x932, img)); CHECK(r.host.lastError() == ERR_BUSY && r.flash->begins == begins && r.rx->state() == OtaReceiver::Receiving);
  r.serve(img); CHECK(r.rx->state() == OtaReceiver::Staged);
  r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x933, img)); CHECK(r.host.lastError() == ERR_BUSY && r.flash->begins == begins);
}

static void test_hash_mismatch() {
  section("signed manifest, wrong image bytes: never set as boot partition");
  auto img = makeImage(3000);
  Rig r; r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img));
  auto evil = img; evil[1500] ^= 0xFF;
  r.serve(evil);
  CHECK(r.rx->state() == OtaReceiver::Idle && r.rx->lastError() == ERR_HASH_MISMATCH);
  CHECK(!r.flash->bootSet && r.host.lastError() == ERR_HASH_MISMATCH);
  for (auto& c : r.flash->calls) CHECK(c != "setboot");
  r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img)); r.serve(img);  // a fresh offer works again
  CHECK(r.rx->state() == OtaReceiver::Staged && r.flash->bootSet);
  Rig q; q.flash->endOk = false; q.offer(q.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img)); q.serve(img);  // platform image check fails
  CHECK(q.rx->state() == OtaReceiver::Idle && q.rx->lastError() == ERR_FLASH && !q.flash->bootSet);
  Rig w; w.flash->writeFail = true; w.offer(w.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img)); w.serve(img);
  CHECK(w.rx->state() == OtaReceiver::Idle && w.rx->lastError() == ERR_FLASH && w.flash->aborts == 1);
}

static void test_chunk_errors() {
  section("duplicate, wrong offset, lost chunk, overrun");
  auto img = makeImage(2000);
  Rig r; r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img));
  r.chunk(0, img.data(), 256); CHECK(r.rx->offset() == 256);
  r.chunk(0, img.data(), 256); CHECK(r.rx->offset() == 256 && r.rx->duplicates() == 1 && r.flash->data.size() == 256);  // duplicate ignored
  r.chunk(100, img.data() + 100, 256); CHECK(r.rx->offset() == 256 && r.flash->data.size() == 256);  // overlap ignored
  int gets = r.host.count(SUB_GET);
  r.clk.t += 600;
  r.chunk(512, img.data() + 512, 256);  // gap
  CHECK(r.rx->offset() == 256 && r.host.count(SUB_GET) == gets + 1);
  uint32_t off; uint16_t len; CHECK(r.host.lastGet(off, len) && off == 256);  // asked again from the hole
  r.chunk(768, img.data() + 768, 256); CHECK(r.host.count(SUB_GET) == gets + 1);  // rate limited
  r.clk.t += 600; r.chunk(768, img.data() + 768, 256); CHECK(r.host.count(SUB_GET) == gets + 2);
  r.serve(img); CHECK(r.rx->state() == OtaReceiver::Staged && r.flash->data == img);
  Rig o; o.offer(o.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img));
  for (uint32_t p = 0; p < 1900; p += 100) o.chunk(p, img.data() + p, 100);
  CHECK(o.rx->offset() == 1900);
  std::vector<uint8_t> extra(200, 1); o.chunk(1900, extra.data(), 200);  // runs past the end
  CHECK(o.rx->state() == OtaReceiver::Idle && o.rx->lastError() == ERR_BAD_CHUNK && o.flash->aborts == 1);
  Rig n; n.chunk(0, img.data(), 100); CHECK(n.flash->writes == 0 && n.host.out.empty());  // no session
  Rig a; a.offer(a.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img)); uint8_t b[4]; size_t l = encodeError(b, sizeof b, ERR_SERVER_ABORT, 0, false); a.rx->onMessage(b, l, true);
  CHECK(a.rx->state() == OtaReceiver::Idle && a.flash->aborts == 1);
}

static void test_resume() {
  section("interrupted transfer: reconnect resume, timeout, stall");
  auto img = makeImage(4000);
  Rig r; auto m = r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img);
  r.offer(m);
  r.chunk(0, img.data(), 256); r.chunk(256, img.data() + 256, 256);
  r.rx->onLinkDown();
  int gets = r.host.count(SUB_GET);
  r.clk.t += 20000; r.rx->tick(); CHECK(r.host.count(SUB_GET) == gets);  // nothing sent while down
  r.rx->onLinkUp(); r.rx->tick();
  uint32_t off; uint16_t len; CHECK(r.host.count(SUB_GET) == gets + 1 && r.host.lastGet(off, len) && off == 512);  // continues at 512
  CHECK(r.flash->begins == 1);
  r.offer(m); r.rx->tick(); CHECK(r.flash->begins == 1 && r.host.lastGet(off, len) && off == 512);  // same offer again: resume, not restart
  r.serve(img); CHECK(r.rx->state() == OtaReceiver::Staged && r.flash->data == img);

  Rig t; t.offer(t.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img));  // no answer from the server
  int g0 = t.host.count(SUB_GET);
  for (int i = 0; i < 3; i++) { t.clk.t += 11000; t.rx->tick(); }
  CHECK(t.host.count(SUB_GET) == g0 + 3);
  for (int i = 0; i < 10; i++) { t.clk.t += 11000; t.rx->tick(); }
  CHECK(t.rx->state() == OtaReceiver::Idle && t.rx->lastError() == ERR_TIMEOUT && t.host.lastError() == ERR_TIMEOUT && t.flash->aborts == 1);

  Rig s; s.host.sendOk = false; s.offer(s.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img));  // tunnel queue full
  CHECK(s.host.out.empty() && s.rx->state() == OtaReceiver::Receiving);
  s.host.sendOk = true; s.rx->tick(); CHECK(s.host.count(SUB_GET) == 1);

  Rig d; d.offer(d.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img)); d.rx->onLinkDown();  // long outage
  d.clk.t += 29UL * 60 * 1000; d.rx->tick(); CHECK(d.rx->state() == OtaReceiver::Receiving);
  d.clk.t += 2UL * 60 * 1000; d.rx->tick(); CHECK(d.rx->state() == OtaReceiver::Idle && d.flash->aborts == 1);

  Rig u; u.rx->onLinkDown(); u.offer(u.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img)); CHECK(u.host.out.empty());
  u.rx->onLinkUp(); u.rx->tick(); CHECK(u.host.count(SUB_GET) == 1);
}

static void test_window_flow() {
  section("flow control: next GET only after the window is consumed");
  auto img = makeImage(5000);
  Rig r; r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img));
  for (int i = 0; i < 3; i++) r.chunk(i * 256, img.data() + i * 256, 256);
  CHECK(r.host.count(SUB_GET) == 1);
  r.chunk(768, img.data() + 768, 256);
  CHECK(r.host.count(SUB_GET) == 2);
  uint32_t off; uint16_t len; CHECK(r.host.lastGet(off, len) && off == 1024 && len == 1024);
}

static void test_flash_gate() {
  section("G: GETs wait for a quiet radio, pause between windows, give up after a long closed window");
  auto img = makeImage(5000);
  {  // radio busy at the offer: no GET until the flash window opens
    Rig r; r.host.window = false;
    r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img));
    CHECK(r.rx->state() == OtaReceiver::Receiving && r.host.count(SUB_GET) == 0);
    for (int i = 0; i < 50; i++) { r.clk.t += 100; r.rx->tick(); }
    CHECK(r.host.count(SUB_GET) == 0 && r.rx->gateWaits() >= 50);
    CHECK(r.rx->state() == OtaReceiver::Receiving);              // waiting is not an error, no retry counted
    r.host.window = true; r.rx->tick();
    CHECK(r.host.count(SUB_GET) == 1);
    uint32_t off; uint16_t len; CHECK(r.host.lastGet(off, len) && off == 0 && len == 1024);
  }
  {  // the window closes between two windows of data: the second GET is held back, then sent
    Rig r;
    r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img));
    for (int i = 0; i < 3; i++) r.chunk(i * 256, img.data() + i * 256, 256);
    r.host.window = false;
    r.chunk(768, img.data() + 768, 256);                          // window consumed, next GET wanted
    CHECK(r.host.count(SUB_GET) == 1);
    r.host.window = true; r.rx->tick();
    CHECK(r.host.count(SUB_GET) == 2);
  }
  {  // windowPauseMs: no GET sooner than the pause after the last write
    Rig r; r.cfg.windowPauseMs = 60; r.mk();
    r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img));
    for (int i = 0; i < 4; i++) r.chunk(i * 256, img.data() + i * 256, 256);
    CHECK(r.host.count(SUB_GET) == 1);
    r.clk.t += 30; r.rx->tick(); CHECK(r.host.count(SUB_GET) == 1);
    r.clk.t += 40; r.rx->tick(); CHECK(r.host.count(SUB_GET) == 2);
  }
  {  // closed for the whole abort time: the session ends with a timeout the server can see
    Rig r; r.cfg.gateAbortMs = 10000; r.mk(); r.host.window = false;
    r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img));
    r.clk.t += 1; r.rx->tick();
    r.clk.t += 11000; r.rx->tick();
    CHECK(r.rx->state() == OtaReceiver::Idle && r.host.lastError() == ERR_TIMEOUT);
  }
}

static void test_power_loss() {
  section("power loss at every chunk: boot partition only set after verification");
  auto img = makeImage(3000);
  Rig probe;
  auto man = probe.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img);
  int total = 0;
  { Rig r; r.offer(man); total = r.serve(img); }
  CHECK(total > 5);
  for (int k = 0; k <= total; k++) {
    FakeFlash* f = new FakeFlash();
    {
      Rig r(f); r.offer(man);
      if (k) r.serve(img, 256, k);  // power fails after k chunks
      if (k < total) CHECK(!f->bootSet);
    }  // receiver gone = reboot; the flash stays
    Rig r2(f); r2.offer(man);  // after reboot a new offer starts from zero
    CHECK(r2.rx->state() == OtaReceiver::Receiving && r2.rx->offset() == 0);
    r2.serve(img);
    CHECK(r2.rx->state() == OtaReceiver::Staged && f->data == img && f->bootSet);
    r2.flash = nullptr;
    delete f;
  }
}

struct FakeImg : ImageState {
  bool pending = true, validOk = true, wasRolledBack = false; ResetKind rk = ResetKind::Normal;
  int marked = 0, rolled = 0;
  bool pendingVerify() override { return pending; }
  bool markValid() override { if (validOk) { marked++; pending = false; } return validOk; }
  void rollbackAndReboot() override { rolled++; }
  ResetKind lastReset() override { return rk; }
  bool rolledBack() override { return wasRolledBack; }
};

// A radio that has just booted a new image on trial: validator + receiver (running version 0.9.49 = 0x931).
struct TrialRig {
  Rig r; FakeImg img; Validator* v; ValidatorConfig vc;
  explicit TrialRig(bool init = true, bool loop = true) {
    r.cfg.runningVersion = 0x931; r.mk();
    v = new Validator(vc, img, r.clk, r.rep); v->begin();
    r.rx->setTrial(v);
    if (init) v->markInitOk();
    if (loop) v->loopAlive();
    r.rx->onLinkUp(); r.rx->tick();
  }
  ~TrialRig() { delete v; }
  void send(uint8_t sub, bool paired = true) { uint8_t b[1] = {sub}; r.rx->onMessage(b, 1, paired); }
  bool lastStatus(StatusMsg& s) { for (size_t i = r.host.out.size(); i-- > 0;) if (r.host.out[i][0] == SUB_STATUS) return decodeStatus(r.host.out[i].data(), r.host.out[i].size(), s); return false; }
  void run(uint32_t ms) { for (uint32_t t = 0; t < ms; t += 1000) { r.clk.t += 1000; v->loopAlive(); v->tick(); r.rx->tick(); } }
};

static void test_validator() {
  section("trial of a new image: nothing but the host (or a timeout) decides");
  { FakeClock c; FakeImg img; Rep rep; Validator v(ValidatorConfig(), img, c, rep);
    v.begin(); CHECK(v.phase() == Validator::Waiting && v.pending() && v.onTrial());
    v.markInitOk();
    for (uint32_t t = 0; t < 600000; t += 1000) { c.t += 1000; v.loopAlive(); v.tick(); }
    CHECK(img.marked == 0 && v.pending() && img.rolled == 0);  // a healthy loop does NOT validate by itself
    CHECK(v.secondsLeft() == 300);                              // 15 min window, 10 min used
    CHECK(v.keep() == 0 && img.marked == 1 && v.phase() == Validator::Validated && !v.pending());
    CHECK(v.keep() == ERR_NO_TRIAL && img.marked == 1);
    c.t += 3600000; v.loopAlive(); v.tick(); CHECK(img.rolled == 0 && img.marked == 1); }
  { FakeClock c; FakeImg img; Rep rep; Validator v(ValidatorConfig(), img, c, rep);  // no KEEP: rollback exactly at 15 minutes
    v.begin(); v.markInitOk();
    for (uint32_t t = 0; t < 899000; t += 1000) { c.t += 1000; v.loopAlive(); v.tick(); }
    CHECK(img.rolled == 0 && v.secondsLeft() == 1);
    c.t += 1000; v.loopAlive(); v.tick(); CHECK(img.rolled == 1 && v.phase() == Validator::RolledBack && img.marked == 0);
    CHECK(v.keep() == ERR_NO_TRIAL && img.marked == 0);  // too late
    v.tick(); CHECK(img.rolled == 1); }                    // only once
  { FakeClock c; FakeImg img; img.pending = false; Rep rep; Validator v(ValidatorConfig(), img, c, rep);  // USB-flashed or already kept
    v.begin(); v.markInitOk(); c.t += 3600000; v.loopAlive(); v.tick();
    CHECK(img.marked == 0 && img.rolled == 0 && v.phase() == Validator::NotPending && !v.revert() && v.keep() == ERR_NO_TRIAL && v.secondsLeft() == 0); }
  { FakeClock c; FakeImg img; Rep rep; Validator v(ValidatorConfig(), img, c, rep);  // init never finishes
    v.begin(); c.t += 60000; v.tick(); CHECK(img.rolled == 0);
    CHECK(v.keep() == ERR_NOT_READY && img.marked == 0);
    c.t += 31000; v.tick(); CHECK(img.rolled == 1 && v.phase() == Validator::RolledBack && img.marked == 0); }
  { FakeClock c; FakeImg img; Rep rep; Validator v(ValidatorConfig(), img, c, rep);  // init ok but the loop never runs / stalls
    v.begin(); v.markInitOk(); c.t += 5000;
    CHECK(v.keep() == ERR_NOT_READY && img.marked == 0);
    v.loopAlive(); CHECK(v.keep() == 0 && img.marked == 1); }
  { FakeClock c; FakeImg img; Rep rep; Validator v(ValidatorConfig(), img, c, rep);
    v.begin(); v.markInitOk(); v.loopAlive(); c.t += 11000;  // loop silent for 11 s (> 10 s)
    CHECK(v.keep() == ERR_NOT_READY && img.marked == 0); }
  { FakeClock c; FakeImg img; img.rk = ResetKind::Fault; Rep rep; Validator v(ValidatorConfig(), img, c, rep);  // pending boot after panic/watchdog/brownout
    v.begin(); CHECK(img.rolled == 1 && v.phase() == Validator::RolledBack);
    v.markInitOk(); c.t += 600000; v.loopAlive(); v.tick(); CHECK(img.marked == 0 && v.keep() == ERR_NO_TRIAL); }
  { FakeClock c; FakeImg img; img.pending = false; img.rk = ResetKind::Fault; Rep rep; Validator v(ValidatorConfig(), img, c, rep);
    v.begin(); CHECK(img.rolled == 0); }  // a fault in a confirmed image is not a rollback case
  { FakeClock c; FakeImg img; img.validOk = false; Rep rep; Validator v(ValidatorConfig(), img, c, rep);  // flash mark fails: stays on trial, can be retried
    v.begin(); v.markInitOk(); v.loopAlive();
    CHECK(v.keep() == ERR_FLASH && v.pending() && img.marked == 0);
    img.validOk = true; CHECK(v.keep() == 0 && img.marked == 1); }
  { FakeClock c; FakeImg img; Rep rep; Validator v(ValidatorConfig(), img, c, rep);  // REVERT
    v.begin(); v.markInitOk(); v.loopAlive(); CHECK(v.revert() && img.rolled == 1 && v.phase() == Validator::RolledBack);
    CHECK(!v.revert() && img.rolled == 1 && v.keep() == ERR_NO_TRIAL); }
  { FakeClock c; FakeImg img; img.wasRolledBack = true; img.pending = false; Rep rep; Validator v(ValidatorConfig(), img, c, rep);
    v.begin(); CHECK(v.rolledBack() && !v.onTrial()); }
  { FakeClock c; FakeImg img; Rep rep; ValidatorConfig vc; vc.trialMs = 60000; Validator v(vc, img, c, rep);  // the window is a setting
    v.begin(); v.markInitOk(); c.t += 59000; v.tick(); CHECK(img.rolled == 0); c.t += 1000; v.tick(); CHECK(img.rolled == 1); }
}

static void test_trial_flow() {
  section("trial flow through the tunnel: announce, KEEP, REVERT, timeout, offers refused during the trial");
  auto img = makeImage(900);
  { // update ends in a restart; the new image comes up on trial and announces itself when the tunnel is up
    Rig up; up.offer(up.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img)); up.serve(img);
    CHECK(up.rx->state() == OtaReceiver::Staged);
    TrialRig t;
    StatusMsg s; CHECK(t.lastStatus(s) && s.pending == 1 && s.trialLeftS == 900 && s.board == BOARD_HELTEC_V4_HYBRID && s.runningVersion == 0x931 && s.rolledBack == 0);
    t.run(60000); t.send(SUB_STATUS);
    CHECK(t.lastStatus(s) && s.trialLeftS == 840);
    t.send(SUB_KEEP);
    CHECK(t.img.marked == 1 && t.lastStatus(s) && s.pending == 0 && s.trialLeftS == 0 && t.r.host.lastError() == -1);
    t.send(SUB_KEEP); CHECK(t.r.host.lastError() == ERR_NO_TRIAL && t.img.marked == 1);
    t.run(3600000); CHECK(t.img.rolled == 0 && t.img.marked == 1);
    t.send(SUB_REVERT); CHECK(t.r.host.lastError() == ERR_NO_TRIAL && t.img.rolled == 0);
    t.r.offer(t.r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x932, img)); CHECK(t.r.rx->state() == OtaReceiver::Receiving);  // next update is welcome
  }
  { TrialRig t; t.r.host.out.clear();  // an offer while the new image is still on trial
    t.r.offer(t.r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x932, img)); CHECK(t.r.host.lastError() == ERR_TRIAL && t.r.rx->state() == OtaReceiver::Idle && t.r.flash->begins == 0); }
  { TrialRig t;  // REVERT: answered first, rollback a moment later, never twice
    t.run(5000); t.r.host.out.clear(); t.send(SUB_REVERT);
    StatusMsg s; CHECK(t.lastStatus(s) && s.state == OtaReceiver::Reverting && t.img.rolled == 0);
    t.r.clk.t += 2000; t.r.rx->tick(); CHECK(t.img.rolled == 0);
    t.r.clk.t += 1500; t.r.rx->tick(); CHECK(t.img.rolled == 1 && t.v->phase() == Validator::RolledBack);
    t.send(SUB_KEEP); CHECK(t.img.marked == 0);  // a rolled-back image can no longer be kept
    t.r.offer(t.r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x932, img)); CHECK(t.r.host.lastError() == ERR_BUSY || t.r.host.lastError() == ERR_TRIAL); }
  { TrialRig t;  // KEEP after an accepted REVERT (in the delay before the restart) is refused
    t.send(SUB_REVERT); t.send(SUB_KEEP);
    CHECK(t.r.host.lastError() == ERR_NO_TRIAL && t.img.marked == 0);
    CHECK(t.r.rx->keepNow() == ERR_NO_TRIAL && t.img.marked == 0);
    t.r.clk.t += 3500; t.r.rx->tick(); CHECK(t.img.rolled == 1); }
  { TrialRig t;  // nobody says KEEP: the radio goes back by itself, also with the tunnel up
    t.run(14 * 60 * 1000); CHECK(t.img.rolled == 0 && t.img.marked == 0);
    t.run(61 * 1000); CHECK(t.img.rolled == 1 && t.img.marked == 0); }
  { TrialRig t(false, false);  // KEEP before the repeater is up
    t.send(SUB_KEEP); CHECK(t.r.host.lastError() == ERR_NOT_READY && t.img.marked == 0);
    t.v->markInitOk(); t.v->loopAlive(); t.send(SUB_KEEP); CHECK(t.img.marked == 1); }
  { TrialRig t;  // the tunnel was down while the radio booted: announcement comes with the link
    t.r.rx->onLinkDown(); t.r.host.out.clear(); t.r.rx->tick(); CHECK(t.r.host.out.empty());
    t.r.clk.t += 100; t.r.rx->onLinkUp(); t.r.rx->tick(); StatusMsg s; CHECK(t.r.host.count(SUB_STATUS) == 1 && t.lastStatus(s) && s.pending == 1);
    t.send(SUB_KEEP); CHECK(t.img.marked == 1); }
  { TrialRig t; t.img.wasRolledBack = true; t.img.pending = false; delete t.v; t.v = new Validator(t.vc, t.img, t.r.clk, t.r.rep); t.v->begin();  // old image after a rollback
    t.r.rx->setTrial(t.v); t.r.host.out.clear(); t.r.rx->onLinkUp(); t.r.rx->tick();
    StatusMsg s; CHECK(t.lastStatus(s) && s.rolledBack == 1 && s.pending == 0);
    t.r.host.out.clear(); t.r.rx->onLinkUp(); t.r.rx->tick(); CHECK(t.r.host.count(SUB_STATUS) == 0); }  // said once
  { TrialRig t; uint8_t b[2] = {SUB_KEEP, 0}; t.r.rx->onMessage(b, 2, true); CHECK(t.r.host.lastError() == ERR_BAD_MESSAGE && t.img.marked == 0);
    b[0] = SUB_REVERT; t.r.rx->onMessage(b, 2, true); CHECK(t.r.host.lastError() == ERR_BAD_MESSAGE && t.v->phase() == Validator::Waiting); }
  { Rig r; uint8_t b[1] = {SUB_KEEP}; r.rx->onMessage(b, 1, true); CHECK(r.host.lastError() == ERR_NO_TRIAL);  // no trial support wired
    CHECK(r.rx->keepNow() == ERR_NO_TRIAL && !r.rx->revertNow()); }
  { TrialRig t; CHECK(t.r.rx->keepNow() == 0 && t.img.marked == 1); }               // local admin command
  { TrialRig t; CHECK(t.r.rx->revertNow()); t.r.clk.t += 3000; t.r.rx->tick(); CHECK(t.img.rolled == 1); }
}

static void test_trial_gate() {
  section("ota.allow_remote gates KEEP and REVERT too");
  { TrialRig t; t.r.rx->setAllowRemote(AllowRemote::Off);
    t.send(SUB_KEEP); CHECK(t.r.host.lastError() == ERR_DISABLED && t.img.marked == 0 && t.v->pending());
    t.send(SUB_REVERT); CHECK(t.r.host.lastError() == ERR_DISABLED && t.v->pending() && t.r.rx->state() == OtaReceiver::Idle);
    t.run(16 * 60 * 1000); CHECK(t.img.rolled == 1 && t.img.marked == 0); }  // not confirmed: back to the old firmware
  { TrialRig t; t.r.rx->setAllowRemote(AllowRemote::Paired);
    t.send(SUB_KEEP, false); CHECK(t.r.host.lastError() == ERR_NOT_PAIRED && t.img.marked == 0);
    t.send(SUB_REVERT, false); CHECK(t.r.host.lastError() == ERR_NOT_PAIRED && t.r.rx->state() == OtaReceiver::Idle);
    t.send(SUB_KEEP, true); CHECK(t.img.marked == 1); }
  { TrialRig t; t.r.rx->setAllowRemote(AllowRemote::Off); CHECK(t.r.rx->keepNow() == 0 && t.img.marked == 1); }  // the local console is not remote
}

static void test_unstage() {
  section("allow_remote switched off, or admin abort, after the transfer started");
  auto img = makeImage(3000);
  { Rig r; r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img)); r.chunk(0, img.data(), 256);
    r.rx->setAllowRemote(AllowRemote::Off); r.rx->tick();
    CHECK(r.rx->state() == OtaReceiver::Idle && r.rx->lastError() == ERR_DISABLED && r.flash->aborts == 1 && !r.flash->bootSet && r.host.lastError() == ERR_DISABLED); }
  { Rig r; r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img)); r.chunk(0, img.data(), 256);
    r.rx->setAllowRemote(AllowRemote::Off); r.chunk(256, img.data() + 256, 256);  // a chunk arrives before the next tick
    CHECK(r.rx->state() == OtaReceiver::Idle && r.flash->writes == 1 && !r.flash->bootSet); }
  { Rig r; r.rx->setAllowRemote(AllowRemote::Paired); r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img), true);
    CHECK(r.rx->state() == OtaReceiver::Receiving);
    uint8_t b[420]; size_t l = encodeChunk(b, sizeof b, 0, img.data(), 256); r.rx->onMessage(b, l, false);  // chunk from someone else
    CHECK(r.rx->state() == OtaReceiver::Idle && r.flash->writes == 0 && r.host.lastError() == ERR_NOT_PAIRED); }
  { Rig r; r.cfg.autoReboot = false; r.mk(); r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img)); r.serve(img);
    CHECK(r.rx->state() == OtaReceiver::Staged && r.flash->bootSet);
    r.rx->setAllowRemote(AllowRemote::Off); r.rx->tick();
    CHECK(r.rx->state() == OtaReceiver::Idle && !r.flash->bootSet && r.host.reboots == 0 && r.rx->lastError() == ERR_DISABLED);
    r.clk.t += 600000; r.rx->tick(); CHECK(r.host.reboots == 0); }
  { Rig r; r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img)); r.serve(img);  // admin abort while staged
    CHECK(r.rx->abort() && r.rx->state() == OtaReceiver::Idle && !r.flash->bootSet);
    r.host.quiet = true; r.clk.t += 600000; r.rx->tick(); CHECK(r.host.reboots == 0);
    r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img)); CHECK(r.rx->state() == OtaReceiver::Receiving); }
  { Rig r; r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img)); CHECK(r.rx->abort() && r.flash->aborts == 1 && !r.rx->abort()); }
  { Rig r; r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img));  // chunk limits: past the end of the image, and bigger than the frame limit
    uint8_t b[600]; uint8_t big[401] = {0};
    CHECK(encodeChunk(b, sizeof b, 0, big, 401) == 0);                      // encoder refuses > 400
    memset(b, 0, sizeof b); b[0] = SUB_CHUNK; r.rx->onMessage(b, 5 + 401, true); CHECK(r.rx->offset() == 0 && r.flash->writes == 0);  // decoder drops it
    r.serve(std::vector<uint8_t>(img.begin(), img.end()), 400, 7); CHECK(r.rx->offset() == 2800);
    uint8_t tail[400]; memset(tail, 1, sizeof tail); size_t l = encodeChunk(b, sizeof b, 2800, tail, 400);  // 2800 + 400 > 3000
    r.rx->onMessage(b, l, true); CHECK(r.rx->state() == OtaReceiver::Idle && r.rx->lastError() == ERR_BAD_CHUNK && !r.flash->bootSet); }
  { Rig r; r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img)); uint8_t d[1] = {7}; r.chunk(0xFFFFFFF0u, d, 1); CHECK(r.rx->offset() == 0 && r.flash->writes == 0 && r.rx->state() == OtaReceiver::Receiving); }  // absurd offset: ignored, GET again
}

static void test_versions() {
  section("version numbers: 0.3.1 -> 0.3.2, patch 255, future jumps");
  auto img = makeImage(500);
  const uint32_t v030 = 0x000300, v031 = 0x000301, v032 = 0x000302, v03ff = 0x0003FF, v040 = 0x000400, v100 = 0x010000;
  CHECK(v030 == 768 && v031 == 769 && v040 == 1024);
  struct Case { uint32_t running, offered; bool ok; };
  const Case cases[] = {{v030, v031, true}, {v031, v032, true}, {v032, v031, false}, {v032, v032, false}, {v03ff, v040, true}, {v040, v03ff, false},
                        {v040, v100, true}, {v100, v040, false}, {0x000933, v040, false}, {v031, 0x000FFF, true}};
  for (const Case& c : cases) {
    Rig r; r.cfg.runningVersion = c.running; r.mk(); r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, c.offered, img));
    CHECK((r.rx->state() == OtaReceiver::Receiving) == c.ok);
    if (!c.ok) CHECK(r.host.lastError() == ERR_NOT_NEWER);
  }
  { Rig r; r.cfg.runningVersion = v031; r.mk(); r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID_TFT, v032, img)); CHECK(r.host.lastError() == ERR_WRONG_BOARD); }  // OLED radio, TFT image
  { Rig r; r.cfg.board = BOARD_HELTEC_V4_HYBRID_TFT; r.cfg.runningVersion = v031; r.mk(); r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID_TFT, v032, img)); CHECK(r.rx->state() == OtaReceiver::Receiving); }
}

static void test_tunnel_drop() {
  section("tunnel drops during the transfer, and during the trial");
  auto img = makeImage(2000);
  { Rig r; r.offer(r.sg.manifest(BOARD_HELTEC_V4_HYBRID, 0x931, img));
    r.chunk(0, img.data(), 400); r.chunk(400, img.data() + 400, 400); r.rx->onLinkDown(); r.clk.t += 5000; r.rx->tick();
    CHECK(r.rx->state() == OtaReceiver::Receiving && r.rx->offset() == 800);  // kept, nothing lost
    r.rx->onLinkUp(); r.rx->tick(); uint32_t off; uint16_t len; CHECK(r.host.lastGet(off, len) && off == 800);
    r.serve(img, 400); CHECK(r.rx->state() == OtaReceiver::Staged && r.flash->data == img); }
  { TrialRig t; t.r.rx->onLinkDown(); t.run(10 * 60 * 1000);  // tunnel down for 10 of the 15 minutes
    t.r.rx->onLinkUp(); t.r.rx->tick(); StatusMsg s; CHECK(t.lastStatus(s) && s.pending == 1 && s.trialLeftS == 300);
    t.send(SUB_KEEP); CHECK(t.img.marked == 1); }
  { TrialRig t; t.r.rx->onLinkDown(); t.run(16 * 60 * 1000); CHECK(t.img.rolled == 1 && t.img.marked == 0); }  // never reconnected
}

// Release dry run: real files made by maarse-sign (throwaway key) through the receiver.
//   test_ota --vector <pubkey hex> <image.bin> <good.manifest> <wrongboard.manifest> <older.manifest> <wrongkey.manifest>
// The radio runs version 0.4.0 on board 5 (heltec-v4-hybrid).
static std::vector<uint8_t> readFile(const char* p) {
  std::vector<uint8_t> v; FILE* f = fopen(p, "rb"); if (!f) { printf("cannot read %s\n", p); exit(2); }
  uint8_t b[4096]; size_t n; while ((n = fread(b, 1, sizeof b, f)) > 0) v.insert(v.end(), b, b + n); fclose(f); return v;
}
static int vectorMode(char** a) {
  auto pub = unhex(a[0]); auto img = readFile(a[1]);
  auto good = readFile(a[2]), wrongBoard = readFile(a[3]), older = readFile(a[4]), wrongKey = readFile(a[5]);
  auto mk = [&](Rig& r) { memcpy(r.cfg.pubkey, pub.data(), 32); r.cfg.board = BOARD_HELTEC_V4_HYBRID; r.cfg.runningVersion = 0x000400; r.flash->slot = 4 * 1024 * 1024; r.mk(); };
  section("dry run with files from maarse-sign (throwaway key)");
  CHECK(img.size() > 100000 && img[0] == 0xE9);
  { Rig r; mk(r); r.offer(good); CHECK(r.rx->state() == OtaReceiver::Receiving); r.serve(img, 400);
    CHECK(r.rx->state() == OtaReceiver::Staged && r.flash->data == img && r.flash->bootSet && r.host.count(SUB_DONE) == 1);
    printf("  good: staged %zu bytes in %d GETs\n", img.size(), r.host.count(SUB_GET)); }
  for (size_t at : {size_t(0), img.size() / 2, img.size() - 1}) {  // one flipped bit anywhere in the image
    Rig r; mk(r); r.offer(good); auto bad = img; bad[at] ^= 0x01; r.serve(bad, 400);
    CHECK(r.rx->state() == OtaReceiver::Idle && r.rx->lastError() == ERR_HASH_MISMATCH && !r.flash->bootSet);
    for (auto& c : r.flash->calls) CHECK(c != "setboot");
  }
  { Rig r; mk(r); auto m = good; m[20] ^= 1; r.offer(m); CHECK(r.host.lastError() == ERR_BAD_SIGNATURE && r.flash->begins == 0); }  // manifest tampered
  { Rig r; mk(r); r.offer(wrongBoard); CHECK(r.host.lastError() == ERR_WRONG_BOARD && r.flash->begins == 0); }
  { Rig r; mk(r); r.offer(older); CHECK(r.host.lastError() == ERR_NOT_NEWER && r.flash->begins == 0); }
  { Rig r; mk(r); r.offer(wrongKey); CHECK(r.host.lastError() == ERR_BAD_SIGNATURE && r.flash->begins == 0); }
  { Rig r; mk(r); r.cfg.runningVersion = 0x000401; r.mk(); r.offer(good); CHECK(r.host.lastError() == ERR_NOT_NEWER); }  // already on 0.4.1
  printf("\n%d checks, %d failed\n%s\n", g_checks, g_fail, g_fail ? "FAILED" : "ALL OK");
  return g_fail ? 1 : 0;
}

int main(int argc, char** argv) {
  if (argc == 8 && !strcmp(argv[1], "--vector")) return vectorMode(argv + 2);
  test_codec();
  test_golden();
  test_happy_and_order();
  test_admin_and_noauto();
  test_rejections();
  test_allow_remote();
  test_busy();
  test_hash_mismatch();
  test_chunk_errors();
  test_resume();
  test_window_flow();
  test_flash_gate();
  test_power_loss();
  test_validator();
  test_trial_flow();
  test_trial_gate();
  test_unstage();
  test_versions();
  test_tunnel_drop();
  printf("\n%d checks, %d failed\n%s\n", g_checks, g_fail, g_fail ? "FAILED" : "ALL OK");
  return g_fail ? 1 : 0;
}
