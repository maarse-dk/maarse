// Standalone test of OtaSender (firmware update of a hybrid gateway over the tunnel) with a fake radio.
// Build: cl /std:c++17 /EHsc ota_test.cpp /I ..\app   or   g++ -std=c++17 -I ../app ota_test.cpp
#include "OtaSender.h"
#include <cstdio>
#include <cstdlib>
#include <deque>

static int failures = 0;
#define CHECK(cond)                                                      \
  do {                                                                   \
    if (!(cond)) { printf("FAIL line %d: %s\n", __LINE__, #cond); failures++; } \
  } while (0)

namespace fs = std::filesystem;
using namespace otax;

// A radio that pulls like OtaReceiver: offer -> GET windows of 1024 -> DONE; can refuse, drop and reboot.
struct FakeRadio {
  Sender* sender = nullptr;
  uint32_t running = 0x000300, previous = 0x000300, board = 5;
  uint8_t refuse = 0;        // answer OFFER with this error
  bool corrupt = false;      // a chunk arrives damaged: the hash check at the end fails
  bool pending = false, receiving = false, staged = false;
  uint32_t offset = 0, size = 0, version = 0;
  std::string image;
  std::deque<std::vector<uint8_t>> out;  // radio -> server
  int offers = 0, chunks = 0;

  void get() {
    const uint32_t len = std::min<uint32_t>(1024, size - offset);
    std::vector<uint8_t> f = {GET, 0, 0, 0, 0, (uint8_t)len, (uint8_t)(len >> 8)};
    put32(f.data() + 1, offset);
    out.push_back(f);
  }
  void status() {
    std::vector<uint8_t> f(26);
    f[21] = pending ? 200 : 0; f[23] = (uint8_t)board;
    f[0] = STATUS; f[1] = staged ? 2 : receiving ? 1 : 0; f[2] = 0; f[3] = pending; f[4] = 1;
    put32(&f[5], running); put32(&f[9], version); put32(&f[13], offset); put32(&f[17], size);
    out.push_back(f);
  }
  void onSend(const std::vector<uint8_t>& p) {
    if (p[0] == OFFER) {
      offers++;
      if (refuse) { out.push_back({FAULT, refuse}); return; }
      const uint8_t* m = p.data() + 1;
      const uint32_t v = get32(m + 8), sz = get32(m + 12);
      const uint16_t b = (uint16_t)(m[6] | m[7] << 8);
      if (receiving && v == version) { get(); return; }  // the same offer again: continue from our offset
      if (b != board) { out.push_back({FAULT, E_WRONG_BOARD}); return; }
      if (v <= running) { out.push_back({FAULT, E_NOT_NEWER}); return; }
      version = v; size = sz; offset = 0; receiving = true; image.clear();
      get();
    } else if (p[0] == CHUNK) {
      chunks++;
      const uint32_t at = get32(p.data() + 1);
      if (!receiving || at != offset) return;  // a repeat: ignore
      image.append((const char*)p.data() + 5, p.size() - 5);
      offset += (uint32_t)(p.size() - 5);
      if (offset >= size) {
        if (corrupt) { receiving = false; offset = 0; out.push_back({FAULT, E_HASH_MISMATCH}); return; }
        receiving = false; staged = true;
        std::vector<uint8_t> d(5); d[0] = DONE; put32(&d[1], version); out.push_back(d);
      } else if (offset % 1024 == 0 || (size - offset) < 1024) {
        if (offset % 1024 == 0) get();
      }
    } else if (p[0] == STATUS) status();
    else if (p[0] == KEEP) { pending = false; }
    else if (p[0] == REVERT) { reboot(false); }
    else if (p[0] == FAULT) { receiving = false; offset = 0; }
  }
  // The radio restarts: into the new image (on test) or back to the old one.
  void reboot(bool intoNew) {
    if (intoNew) { previous = running; running = version; pending = true; }
    else { running = previous; pending = false; }
    staged = false; receiving = false; offset = 0;
  }
};

struct Rig {
  fs::path dir;
  FakeRadio radio;
  uint64_t now = 1000, unixNow = 1700000000;
  std::unique_ptr<Sender> sender;
  bool link = true;
  Rig(const std::string& name, size_t imageSize = 5000, uint32_t manifestVersion = 0x000400, uint16_t board = 5) {
    dir = fs::temp_directory_path() / ("maarse-ota-test-" + name);
    fs::remove_all(dir); fs::create_directories(dir);
    std::string m(kManifestLen, '\0');
    memcpy(&m[0], "MOTA", 4); m[4] = 1; m[6] = (char)board; put32((uint8_t*)&m[8], manifestVersion); put32((uint8_t*)&m[12], (uint32_t)imageSize);
    std::string img(imageSize, 'x');
    for (size_t i = 0; i < img.size(); i++) img[i] = (char)(i * 7);
    std::ofstream(dir / "m.manifest", std::ios::binary) << m;
    std::ofstream(dir / "i.bin", std::ios::binary) << img;
    sender = std::make_unique<Sender>([this](const std::vector<uint8_t>& p) { if (link) radio.onSend(p); }, dir / "ota.json");
    radio.sender = sender.get();
  }
  Sender::StartResult start(uint32_t to = 0x000400) {
    return sender->start("j1", (dir / "m.manifest").string(), (dir / "i.bin").string(), to, 0x000300, link, now, unixNow);
  }
  // One loop turn: deliver what the radio said, tick.
  void step(int turns = 1) {
    for (int i = 0; i < turns; i++) {
      now += 20; if (now % 1000 < 20) unixNow++;
      while (!radio.out.empty()) { auto f = radio.out.front(); radio.out.pop_front(); if (link) sender->feed(f.data(), f.size(), now, unixNow); }
      sender->tick(now, unixNow);
    }
  }
  void until(State s, int max = 4000) { for (int i = 0; i < max && sender->state() != s; i++) step(); }
  void advance(uint64_t ms) { now += ms; unixNow += ms / 1000; }
  void drop() { link = false; sender->onLink(false, now, unixNow); radio.out.clear(); }
  void rise() { link = true; sender->onLink(true, now, unixNow); }
};

static std::string slurp(const fs::path& p) { std::ifstream in(p, std::ios::binary); return std::string((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>()); }

int main() {
  {  // The whole way: send, install, restart on test, keep.
    Rig r("ok");
    CHECK(r.start().ok);
    CHECK(!r.start().ok);  // one at a time
    r.until(State::INSTALLING);
    CHECK(r.sender->state() == State::INSTALLING);
    CHECK(r.radio.image.size() == 5000);
    CHECK(r.radio.chunks >= 13);  // 400-byte chunks
    r.drop(); r.radio.reboot(true); r.advance(3000); r.rise();
    r.until(State::TESTING);
    CHECK(r.sender->state() == State::TESTING);
    CHECK(slurp(r.dir / "ota.json").find("\"state\":\"testing\"") != std::string::npos);
    r.step(300);
    CHECK(slurp(r.dir / "ota.json").find("\"trialLeft\":200,\"board\":5") != std::string::npos);
    CHECK(r.sender->keep(r.now));
    r.until(State::KEPT);
    CHECK(r.sender->state() == State::KEPT);
    CHECK(slurp(r.dir / "ota.json").find("\"running\":1024") != std::string::npos);
  }
  {  // No keep: the radio goes back by itself.
    Rig r("back");
    r.start(); r.until(State::INSTALLING);
    r.drop(); r.radio.reboot(true); r.rise(); r.until(State::TESTING);
    r.drop(); r.radio.running = 0x000300; r.radio.pending = false; r.advance(5000); r.rise();
    r.until(State::WENT_BACK);
    CHECK(r.sender->state() == State::WENT_BACK);
  }
  {  // Go back on request.
    Rig r("revert");
    r.start(); r.until(State::INSTALLING);
    r.drop(); r.radio.reboot(true); r.rise(); r.until(State::TESTING);
    CHECK(r.sender->revert(r.now));
    r.drop(); r.rise(); r.until(State::WENT_BACK);
    CHECK(r.sender->state() == State::WENT_BACK);
  }
  {  // The radio refuses: wrong board, older, bad signature, busy, disabled.
    struct { uint8_t err; const char* code; } cases[] = {{E_WRONG_BOARD, "wrong_board"}, {E_NOT_NEWER, "older"}, {E_BAD_SIGNATURE, "bad_signature"},
                                                         {E_BUSY, "busy"}, {E_DISABLED, "refused"}, {E_HASH_MISMATCH, "rejected_by_radio"}};
    for (auto& c : cases) {
      Rig r("refuse");
      r.radio.refuse = c.err;
      r.start(); r.step(5);
      CHECK(r.sender->state() == State::FAILED);
      CHECK(r.sender->code() == c.code);
    }
  }
  {  // A damaged chunk: the radio's hash check fails at the end.
    Rig r("tamper");
    r.radio.corrupt = true;
    r.start(); r.step(600);
    CHECK(r.sender->state() == State::FAILED);
    CHECK(r.sender->code() == "rejected_by_radio");
    CHECK(slurp(r.dir / "ota.json").find("\"radioCode\":10") != std::string::npos);
  }
  {  // The tunnel drops in the middle: the same offer again, the radio continues from its own offset.
    Rig r("resume", 200000);
    r.start(); r.step(40);
    CHECK(r.sender->state() == State::SENDING);
    const uint32_t at = r.radio.offset;
    CHECK(at > 0 && at < 200000);
    r.drop(); r.step(3); r.advance(4000); r.rise();
    r.until(State::INSTALLING);
    CHECK(r.sender->state() == State::INSTALLING);
    CHECK(r.radio.image.size() == 200000);
    CHECK(r.radio.offers == 2);
  }
  {  // DONE is lost and the radio restarted: the second offer is answered "not newer"; the status tells the truth.
    Rig r("lostdone");
    r.start();
    r.until(State::SENDING);
    for (int i = 0; i < 4000 && !r.radio.staged; i++) r.step();
    r.radio.out.clear();  // DONE never arrives
    r.drop(); r.radio.reboot(true); r.rise();
    r.until(State::TESTING);
    CHECK(r.sender->state() == State::TESTING);
  }
  {  // Stop during the transfer; not possible once installing.
    Rig r("stop", 200000);
    r.start(); r.step(30);
    CHECK(r.sender->stop(r.now, r.unixNow));
    CHECK(r.sender->state() == State::STOPPED);
    CHECK(r.sender->code() == "stopped");
    CHECK(!r.radio.receiving);
    Rig q("nostop");
    q.start(); q.until(State::INSTALLING);
    CHECK(!q.sender->stop(q.now, q.unixNow));
  }
  {  // A radio that never answers the offer: link_lost after three tries. No link at the start: no_gateway.
    Rig r("silent");
    r.link = false;
    auto s = r.start();
    CHECK(!s.ok && s.reason == "no_gateway");
    r.link = true;
    r.radio.refuse = 0;
    r.sender->start("j2", (r.dir / "m.manifest").string(), (r.dir / "i.bin").string(), 0x400, 0x300, true, r.now, r.unixNow);
    r.radio.out.clear();
    r.link = false;  // frames vanish
    for (int i = 0; i < 1500; i++) { r.now += 20; r.sender->tick(r.now, r.unixNow); }
    r.link = true;
    CHECK(r.sender->state() == State::FAILED && r.sender->code() == "link_lost");
  }
  {  // Missing files and a wrong size are refused before anything is sent.
    Rig r("files");
    fs::remove(r.dir / "i.bin");
    auto s = r.start();
    CHECK(!s.ok && s.reason == "no_file");
    CHECK(r.radio.offers == 0);
  }
  {  // Never more than a few chunks per turn.
    Rig r("rate", 40000);
    r.start(); r.step(2);
    const int before = r.radio.chunks;
    r.step(1);
    CHECK(r.radio.chunks - before <= kChunksPerTick);
  }
  {  // The request files' calls and answers.
    Rig r("rpc");
    auto reply = handleRpc(*r.sender, "ota-start", "j9\n" + (r.dir / "m.manifest").string() + "\n" + (r.dir / "i.bin").string() + "\n1024\n768", true, r.now, r.unixNow);
    CHECK(reply == "{\"ok\":true}");
    CHECK(handleRpc(*r.sender, "ota-start", "j9", true, r.now, r.unixNow).find("bad_request") != std::string::npos);
    CHECK(handleRpc(*r.sender, "ota-start", "x\ny\nz\n1", true, r.now, r.unixNow).find("busy") != std::string::npos);
    CHECK(handleRpc(*r.sender, "ota-nothing", "", true, r.now, r.unixNow).find("bad_request") != std::string::npos);
  }
  printf(failures ? "%d FAILED\n" : "ota_test: all passed\n", failures);
  return failures ? 1 : 0;
}
