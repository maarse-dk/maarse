// Standalone test of ConfigClient and ConfigRpc with a fake radio.
// Build: cl /std:c++17 /EHsc config_test.cpp /I ..\app   or   g++ -std=c++17 -I ../app config_test.cpp
#include "ConfigRpc.h"
#include <cstdio>
#include <cstdlib>
#include <deque>

static int failures = 0;
#define CHECK(cond)                                                      \
  do {                                                                   \
    if (!(cond)) { printf("FAIL line %d: %s\n", __LINE__, #cond); failures++; } \
  } while (0)

// A radio that answers control requests: chunked, dropped, refused or not at all.
struct FakeRadio {
  cfg::Client* client = nullptr;
  size_t chunk = 10;
  int dropReplies = 0;
  bool silent = false, unsupported = false;
  std::map<uint8_t, std::string> reply;
  std::vector<std::vector<uint8_t>> sent;
  std::deque<std::vector<uint8_t>> out;

  void onSend(const std::vector<uint8_t>& p) {
    sent.push_back(p);
    if (silent) return;
    if (dropReplies > 0) { dropReplies--; return; }
    const uint8_t sub = p[0], id = p[1];
    if (unsupported) { out.push_back({0xFF, sub, id, cfg::kErrUnsupported, 'n', 'o'}); return; }
    std::string body = reply.count(sub) ? reply[sub] : "{}";
    if (sub == cfg::CLI) body = "echo: " + std::string(p.begin() + 2, p.end());
    size_t seq = 0;
    for (size_t at = 0; at < body.size() || seq == 0; at += chunk, seq++) {
      std::string part = body.substr(at, chunk);
      const bool last = at + chunk >= body.size();
      std::vector<uint8_t> f = {(uint8_t)(sub | 0x80), id, (uint8_t)seq, (uint8_t)(last ? 1 : 0)};
      f.insert(f.end(), part.begin(), part.end());
      out.push_back(f);
      if (last) break;
    }
  }
  void pump(uint64_t now) {
    while (!out.empty()) { auto f = out.front(); out.pop_front(); client->feed(f.data(), f.size(), now); }
  }
};

static void clientTests() {
  FakeRadio radio;
  cfg::Client client([&](const std::vector<uint8_t>& p) { radio.onSend(p); });
  radio.client = &client;
  uint64_t now = 1000;

  // A long reply in many chunks is put together.
  radio.reply[cfg::SCHEMA] = std::string(95, 'x');
  cfg::Result r; bool done = false;
  client.request(cfg::SCHEMA, "", [&](const cfg::Result& x) { r = x; done = true; }, now);
  radio.pump(now);
  CHECK(done && r.ok && r.text == std::string(95, 'x'));
  CHECK(radio.sent.size() == 1 && radio.sent[0][0] == cfg::SCHEMA);

  // A lost reply is asked for again, with a new request number.
  radio.sent.clear(); radio.dropReplies = 1; radio.reply[cfg::STATUS] = "{\"a\":1}"; done = false;
  client.request(cfg::STATUS, "", [&](const cfg::Result& x) { r = x; done = true; }, now, 1000, 2);
  radio.pump(now);
  CHECK(!done);
  now += 1001; client.tick(now); radio.pump(now);
  CHECK(done && r.ok && r.text == "{\"a\":1}");
  CHECK(radio.sent.size() == 2 && radio.sent[0][1] != radio.sent[1][1]);

  // No answer at all: a timeout after the last try.
  radio.sent.clear(); radio.silent = true; done = false;
  client.request(cfg::GET, "wifi.ssid", [&](const cfg::Result& x) { r = x; done = true; }, now, 500, 2);
  now += 501; client.tick(now);
  CHECK(!done && radio.sent.size() == 2);
  now += 501; client.tick(now);
  CHECK(done && r.timeout && !r.ok);
  CHECK(std::string(radio.sent[0].begin() + 2, radio.sent[0].end()) == "wifi.ssid");
  radio.silent = false;

  // An error reply and an "unknown subtype" reply.
  radio.unsupported = true; done = false;
  client.request(cfg::STATUS, "", [&](const cfg::Result& x) { r = x; done = true; }, now);
  radio.pump(now);
  CHECK(done && !r.ok && r.unsupported && r.text == "no");
  radio.unsupported = false;

  // "Busy" is asked again at once; "denied" is an answer.
  radio.sent.clear(); done = false;
  client.request(cfg::STATUS, "", [&](const cfg::Result& x) { r = x; done = true; }, now, 1000, 2);
  const uint8_t busyId = radio.sent[0][1];
  uint8_t busy[] = {0xFF, cfg::STATUS, busyId, cfg::kErrBusy, 'b'};
  radio.out.clear();
  client.feed(busy, sizeof(busy), now);
  CHECK(radio.sent.size() == 2 && !done);
  radio.pump(now);
  CHECK(done && r.ok);
  done = false;
  client.request(cfg::CLI, "erase", [&](const cfg::Result& x) { r = x; done = true; }, now, 1000, 1);
  uint8_t denied[] = {0xFF, cfg::CLI, radio.sent.back()[1], cfg::kErrDenied, 'n', 'o'};
  radio.out.clear();
  client.feed(denied, sizeof(denied), now);
  CHECK(done && !r.ok && r.code == cfg::kErrDenied && !r.unsupported && r.text == "no");

  // Replies for another request number, or out of order, are ignored.
  radio.sent.clear(); radio.silent = true; done = false;
  client.request(cfg::CLI, "ver", [&](const cfg::Result& x) { r = x; done = true; }, now, 5000, 1);
  const uint8_t id = radio.sent[0][1];
  uint8_t wrongId[] = {0xA4, (uint8_t)(id + 1), 0, 1, 'x'};
  client.feed(wrongId, sizeof(wrongId), now);
  uint8_t gap[] = {0xA4, id, 1, 1, 'x'};
  client.feed(gap, sizeof(gap), now);
  CHECK(!done);
  uint8_t first[] = {0xA4, id, 0, 0, 'a', 'b'};
  client.feed(first, sizeof(first), now);
  client.feed(first, sizeof(first), now);  // a repeat
  uint8_t second[] = {0xA4, id, 1, 1, 'c'};
  client.feed(second, sizeof(second), now);
  CHECK(done && r.ok && r.text == "abc");
  radio.silent = false;

  // Requests wait their turn; losing the link fails all of them.
  radio.silent = true; int failed = 0;
  for (int i = 0; i < 3; i++)
    client.request(cfg::CLI, "x", [&](const cfg::Result& x) { if (x.linkLost) failed++; }, now, 5000, 1);
  CHECK(client.queued() == 3);
  client.linkLost(now);
  CHECK(failed == 3 && !client.busy());
}

static std::string readFile(const std::filesystem::path& p) {
  std::ifstream in(p, std::ios::binary);
  return std::string((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
}
static void writeFile(const std::filesystem::path& p, const std::string& t) { std::ofstream(p, std::ios::binary) << t; }
static bool has(const std::string& s, const std::string& part) { return s.find(part) != std::string::npos; }

static void managerTests() {
  namespace fs = std::filesystem;
  const fs::path dir = fs::temp_directory_path() / ("maarse-cfg-test-" + std::to_string(std::rand()));
  fs::remove_all(dir); fs::create_directories(dir);
  FakeRadio radio;
  cfg::Client client([&](const std::vector<uint8_t>& p) { radio.onSend(p); });
  radio.client = &client;
  cfg::Manager manager(client, dir, "g3");
  radio.reply[cfg::STATUS] = "{\"uptime\":42,\"heap\":1000}";
  radio.reply[cfg::SCHEMA] = "{\"settings\":[{\"key\":\"wifi.ssid\"}]}";
  radio.reply[cfg::GET] = "{\"wifi.ssid\":\"home\"}";
  radio.reply[cfg::SET] = "{\"ok\":true,\"needsReboot\":false,\"applied\":[\"wifi.ssid\"]}";
  uint64_t now = 0, unixNow = 1700000000;
  auto run = [&](int ms) {
    for (int i = 0; i < ms / 100; i++) { now += 100; manager.tick(now, unixNow + now / 1000, true); radio.pump(now); }
  };

  manager.onConnected(now, unixNow);
  run(500);
  const std::string status = readFile(manager.statusFile());
  CHECK(has(status, "\"hybrid\":\"yes\"") && has(status, "\"uptime\":42") && has(status, "\"linkUp\":true"));
  CHECK(has(readFile(manager.schemaFile()), "wifi.ssid"));

  // A request from the server is answered in a reply file.
  auto ask = [&](const std::string& name, const std::string& text) {
    writeFile(manager.rpcFolder() / ("req-" + name + ".txt"), text);
    run(600);
    return readFile(manager.rpcFolder() / ("rep-" + name + ".json"));
  };
  CHECK(has(ask("a1", "get\n\n"), "{\"ok\":true,\"data\":{\"wifi.ssid\":\"home\"}}"));
  const std::string cli = ask("a2", "cli\n\nget \"radio\"\\x");
  CHECK(has(cli, "\"text\":\"echo: get \\\"radio\\\"\\\\x\""));
  CHECK(has(ask("a3", "bogus\n\n"), "\"ok\":false"));
  CHECK(!fs::exists(manager.rpcFolder() / "req-a1.txt"));

  // A setting on trial: the link drops, comes back, and the worker confirms by itself.
  radio.sent.clear();
  radio.silent = true;
  writeFile(manager.rpcFolder() / "req-t1.txt", "set\ntrial auto\n{\"wifi.ssid\":\"new\"}");
  run(300);
  manager.onLost(now, unixNow + now / 1000);
  radio.silent = false; radio.out.clear();
  run(200);
  CHECK(has(readFile(manager.rpcFolder() / "rep-t1.json"), "\"linkDropped\":true"));
  CHECK(manager.trialActive());
  manager.onConnected(now, unixNow + now / 1000);
  radio.sent.clear();
  run(1000);
  bool confirmed = false;
  for (auto& p : radio.sent) if (p[0] == cfg::CONFIRM) confirmed = true;
  CHECK(confirmed && !manager.trialActive());

  // A trial change where the link never drops: confirmed after 20 s of answers.
  writeFile(manager.rpcFolder() / "req-t2.txt", "set\ntrial auto\n{\"wifi.ssid\":\"again\"}");
  run(500);
  CHECK(manager.trialActive());
  radio.sent.clear();
  unixNow += 25;
  run(12000);
  confirmed = false;
  for (auto& p : radio.sent) if (p[0] == cfg::CONFIRM) confirmed = true;
  CHECK(confirmed && !manager.trialActive());

  // A plain modem never answers: after three tries the gateway counts as "not hybrid".
  cfg::Client client2([&](const std::vector<uint8_t>&) {});
  cfg::Manager plain(client2, dir, "g4");
  uint64_t t2 = 0;
  plain.onConnected(t2, unixNow);
  for (int i = 0; i < 400; i++) { t2 += 100; plain.tick(t2, unixNow + t2 / 1000, true); }
  CHECK(plain.hybrid() == cfg::Manager::NO);
  CHECK(has(readFile(plain.statusFile()), "\"hybrid\":\"no\""));
  writeFile(plain.rpcFolder() / "req-p1.txt", "cli\n\nver");
  for (int i = 0; i < 20; i++) { t2 += 100; plain.tick(t2, unixNow + t2 / 1000, true); }
  CHECK(has(readFile(plain.rpcFolder() / "rep-p1.json"), "\"unsupported\":true"));

  // No link: an answer at once.
  cfg::Client client3([&](const std::vector<uint8_t>&) {});
  cfg::Manager down(client3, dir, "g5");
  uint64_t t3 = 1000;
  down.tick(t3, unixNow, true); t3 += 200;
  writeFile(down.rpcFolder() / "req-d1.txt", "get\n\n");
  down.tick(t3, unixNow, true);
  CHECK(has(readFile(down.rpcFolder() / "rep-d1.json"), "\"notConnected\":true"));

  CHECK(cfg::looksLikeJson("{\"a\":\"}\"}") && !cfg::looksLikeJson("{\"a\":") && !cfg::looksLikeJson("text") && !cfg::looksLikeJson("{}{}"));
  fs::remove_all(dir);
}

int main() {
  clientTests();
  managerTests();
  if (failures) { printf("%d check(s) failed\n", failures); return 1; }
  puts("config_test: all checks passed");
  return 0;
}
