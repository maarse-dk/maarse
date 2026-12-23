// Native tests for the config/status/CLI control family (subtypes 0x20..0x26): chunking, masking, SET atomicity and
// policy, STATUS JSON, CLI capture and deny-list, and the trial / confirm / revert state machine incl. reboots.
#include <cstdio>
#include <map>
#include <set>
#include <string>
#include <vector>

#include "../../firmware/maarse_repeater/config/JsonParse.h"
#include "../../firmware/maarse_repeater/ctl/ControlService.h"
#include "../../firmware/maarse_repeater/ctl/CtlPolicy.h"
#include "../../firmware/maarse_repeater/net/KissShim.h"

using namespace maarse;
using namespace maarse::cfg;
using namespace maarse::ctl;
typedef std::vector<uint8_t> Bytes;

static int g_checks = 0, g_fail = 0;
#define CHECK(c) do { g_checks++; if (!(c)) { g_fail++; printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); } } while (0)
#define CHECK_EQ(a, b) do { g_checks++; std::string _a = (a), _b = (b); if (_a != _b) { g_fail++; printf("FAIL %s:%d\n   got:  %s\n   want: %s\n", __FILE__, __LINE__, _a.c_str(), _b.c_str()); } } while (0)
#define CHECK_HAS(h, n) do { g_checks++; std::string _h = (h); if (_h.find(n) == std::string::npos) { g_fail++; printf("FAIL %s:%d  missing '%s' in %.200s\n", __FILE__, __LINE__, n, _h.c_str()); } } while (0)
#define CHECK_NOT(h, n) do { g_checks++; std::string _h = (h); if (_h.find(n) != std::string::npos) { g_fail++; printf("FAIL %s:%d  found '%s' in %.200s\n", __FILE__, __LINE__, n, _h.c_str()); } } while (0)

struct MemFS : FileStore {
  std::map<std::string, std::string> f;
  bool failWrite = false;
  bool read(const std::string& p, std::string& o) override { auto i = f.find(p); if (i == f.end()) return false; o = i->second; return true; }
  bool write(const std::string& p, const std::string& d) override { if (failWrite) return false; f[p] = d; return true; }
  bool rename(const std::string& a, const std::string& b) override { auto i = f.find(a); if (i == f.end()) return false; f[b] = i->second; f.erase(a); return true; }
  bool remove(const std::string& p) override { f.erase(p); return true; }
};

struct FakeMesh : MeshPrefs {
  std::map<std::string, std::string> v{{"name", "Old"}, {"radio", "869.618,62.5,8,8"}, {"tx", "14"}, {"repeat", "on"}, {"lat", "0"}, {"lon", "0"}};
  std::vector<std::string> log;
  bool cliExec(const std::string& line, std::string& reply) override {
    log.push_back(line);
    if (line.compare(0, 4, "set ") == 0) { size_t sp = line.find(' ', 4); v[line.substr(4, sp - 4)] = line.substr(sp + 1); reply = "OK"; return true; }
    reply = "Unknown command";
    return true;
  }
  bool cliGet(const std::string& k, std::string& out) override { auto i = v.find(k); if (i == v.end()) return false; out = i->second; return true; }
};

struct Rig : CtlEnv {
  MemFS fs;
  FakeMesh mesh;
  ConfigService cfg{fs, mesh};
  RadioTrial rtrial{cfg, mesh};
  SerialFront serial{cfg, rtrial};
  TrialChange trial{cfg, fs};
  ControlService svc{*this, cfg, serial, trial};
  std::vector<Bytes> frames;
  uint32_t now = 1000, appliedCount = 0, rebootDelay = 0;
  bool mainBusy = false, reboots = false;
  int failSendAfter = -1;  // send fails once this many frames went out
  std::string secretInOutput;  // printed by `ver`
  std::vector<std::string> meshLines;

  bool onMain(const std::function<void()>& fn, uint32_t, bool) override { if (mainBusy) return false; fn(); return true; }
  uint32_t nowMs() override { return now; }
  std::string statusJson() override {
    return "{\"name\":\"T\",\"uptime_s\":5,\"ctl\":" + svc.countersJson(now) + ",\"net\":{\"wifi\":\"online\"}}";
  }
  bool extraCommand(const std::string& l, std::string& r) override { if (l == "maarse.status") { r = statusJson(); return true; } return false; }
  void meshCommand(const std::string& line, std::string& reply) override {
    meshLines.push_back(line);
    if (line == "ver") reply = "MeshCore v1 " + secretInOutput;
    else if (line == "long") reply = std::string(5000, 'x');
    else if (line == "get radio") reply = "> 869.618,62.5,8,8";
    else if (line == "get password") reply = "> hunter2hunter2";
    else if (line == "get guest.password") reply = "> guestpw1234";
    else if (line.compare(0, 9, "password ") == 0) reply = "password now: " + line.substr(9);
    else { std::string r; mesh.cliExec(line, r); reply = r; }
  }
  std::vector<std::string> secretValues() override { return {cfg.maarseValue("wifi.pwd"), cfg.maarseValue("tunnel.token"), cfg.maarseValue("mqtt1.password")}; }
  void applied() override { appliedCount++; }
  void requestReboot(uint32_t d) override { reboots = true; rebootDelay = d; }
  bool sendFrame(const uint8_t* p, size_t n) override {
    if (failSendAfter >= 0 && (int)frames.size() >= failSendAfter) return false;
    frames.emplace_back(p, p + n);
    return true;
  }

  // Sends a request and reassembles the reply. Returns false for an error frame (code/text in err*).
  uint8_t errCode = 0; std::string errText, reply; size_t chunks = 0, firstBurst = 0; bool sawLast = false;
  bool req(uint8_t sub, uint8_t rid, const std::string& data) {
    frames.clear(); reply.clear(); errCode = 0; errText.clear(); chunks = 0; sawLast = false;
    Bytes p{sub, rid};
    p.insert(p.end(), data.begin(), data.end());
    svc.onControl(p.data(), p.size());
    firstBurst = frames.size();
    for (int i = 0; i < 400 && svc.replyPending(); i++) svc.pump();
    uint8_t seq = 0;
    for (Bytes& f : frames) {
      if (f.size() > 400) { CHECK(false); }
      if (f[0] == 0xFF) { errCode = f[3]; errText.assign((const char*)f.data() + 4, f.size() - 4); CHECK(f[1] == sub); CHECK(f[2] == rid); return false; }
      CHECK(f[0] == (sub | 0x80)); CHECK(f[1] == rid); CHECK(f[2] == seq++);
      CHECK(f.size() - 4 <= 380);
      CHECK(!sawLast);
      chunks++;
      reply.append((const char*)f.data() + 4, f.size() - 4);
      if (f[3] == 1) sawLast = true; else CHECK(f.size() - 4 == 380);
    }
    return sawLast;
  }
};

static bool parses(const std::string& s, JVal& root) { root = JVal(); std::string e; return JsonParser::parse(s, root, &e) && root.t == JVal::Obj; }

// ---------------------------------------------------------------------------------------------------------
static void test_schema_chunking() {
  Rig r;
  CHECK(r.req(0x20, 7, ""));
  CHECK(r.chunks > 3);                    // schema is far above one chunk
  printf("  schema %zu bytes in %zu chunks\n", r.reply.size(), r.chunks);
  CHECK(r.firstBurst == 1);               // only the first chunk goes out at once
  JVal root;
  CHECK(parses(r.reply, root));
  CHECK_EQ(r.reply, r.cfg.schemaJson());  // identical to GET /api/schema, reassembled byte for byte
  const JVal* st = root.get("settings");
  CHECK(st && st->t == JVal::Arr && st->arr.size() > 20);
  // pump moves at most 4 chunks per pass
  Bytes p{0x20, 9};
  r.frames.clear();
  r.svc.onControl(p.data(), p.size());
  size_t before = r.frames.size();
  r.svc.pump();
  CHECK(r.frames.size() == before + 4);
  // a new request preempts the unsent rest
  Bytes p2{0x23, 10};
  r.svc.onControl(p2.data(), p2.size());
  CHECK(r.svc.counters().preempted == 1);
  // the tunnel dropping drops the rest
  Bytes p3{0x20, 11};
  r.svc.onControl(p3.data(), p3.size());
  CHECK(r.svc.replyPending());
  r.svc.linkDown();
  CHECK(!r.svc.replyPending());
  // a failing socket aborts the reply and counts
  Rig r2;
  r2.failSendAfter = 2;
  Bytes q{0x20, 1};
  r2.svc.onControl(q.data(), q.size());
  for (int i = 0; i < 10; i++) r2.svc.pump();
  CHECK(!r2.svc.replyPending());
  CHECK(r2.svc.counters().sendFailed == 1);
}

static void test_get_masking() {
  Rig r;
  CHECK(r.cfg.set("wifi.ssid", "HomeNet").ok);
  CHECK(r.cfg.set("wifi.pwd", "supersecret1").ok);
  CHECK(r.cfg.set("tunnel.token", "TOKEN-ABCDEF-123").ok);
  CHECK(r.cfg.set("mqtt1.password", "mqttpass123").ok);
  CHECK(r.req(0x21, 1, ""));
  JVal root;
  CHECK(parses(r.reply, root));
  CHECK_NOT(r.reply, "supersecret1");
  CHECK_NOT(r.reply, "TOKEN-ABCDEF-123");
  CHECK_NOT(r.reply, "mqttpass123");
  CHECK_HAS(r.reply, "HomeNet");
  CHECK(r.req(0x21, 2, "wifi.pwd"));
  CHECK_EQ(r.reply, "{\"wifi.pwd\":\"********\"}");
  CHECK(r.req(0x21, 3, "wifi.ssid"));
  CHECK_EQ(r.reply, "{\"wifi.ssid\":\"HomeNet\"}");
  CHECK(r.req(0x21, 4, "config.pin"));  // unset secret prints empty, never a value
  CHECK_NOT(r.reply, "4711");
  CHECK(!r.req(0x21, 5, "no.such.key"));
  CHECK(r.errCode == 0x02);
  CHECK(r.req(0x21, 6, "radio"));  // upstream key through the fake mesh
  CHECK_HAS(r.reply, "869.618");
}

static void test_set_paths() {
  Rig r;
  CHECK(r.req(0x22, 1, "{\"wifi.ssid\":\"Net\",\"mqtt.iata\":\"AAL\"}"));
  JVal root;
  CHECK(parses(r.reply, root));
  CHECK(root.get("ok")->b);
  CHECK_EQ(root.get("error")->s, "");
  CHECK(root.get("applied")->arr.size() == 2);
  CHECK(!root.get("trial")->b);
  CHECK_EQ(r.cfg.maarseValue("wifi.ssid"), "Net");
  CHECK(r.appliedCount >= 1);
  // atomic: one bad value changes nothing
  CHECK(r.req(0x22, 2, "{\"wifi.ssid\":\"Other\",\"wifi.pwd\":\"short\"}"));
  CHECK(parses(r.reply, root) && !root.get("ok")->b);
  CHECK_HAS(root.get("error")->s, "wifi.pwd");
  CHECK_EQ(r.cfg.maarseValue("wifi.ssid"), "Net");
  // error paths: bad JSON, empty object, unknown key, nested value, no data, too long
  CHECK(r.req(0x22, 3, "{not json"));
  CHECK(parses(r.reply, root) && !root.get("ok")->b);
  CHECK(r.req(0x22, 4, "{}"));
  CHECK(parses(r.reply, root) && !root.get("ok")->b);
  CHECK(r.req(0x22, 5, "{\"nope.key\":1}"));
  CHECK(parses(r.reply, root) && !root.get("ok")->b);
  CHECK(r.req(0x22, 6, "{\"wifi.ssid\":{\"a\":1}}"));
  CHECK(parses(r.reply, root) && !root.get("ok")->b);
  CHECK(!r.req(0x22, 7, ""));
  CHECK(r.errCode == 0x01);
  CHECK(!r.req(0x22, 8, std::string(381, 'x')));
  CHECK(r.errCode == 0x01);
  // reboot flag and secrets set but never returned
  CHECK(r.req(0x22, 9, "{\"wifi.pwd\":\"abcdefgh12\"}"));
  CHECK_NOT(r.reply, "abcdefgh12");
  CHECK_EQ(r.cfg.maarseValue("wifi.pwd"), "abcdefgh12");
  // main loop busy
  r.mainBusy = true;
  CHECK(!r.req(0x22, 10, "{\"wifi.ssid\":\"Busy\"}"));
  CHECK(r.errCode == 0x07);
  r.mainBusy = false;
  CHECK_EQ(r.cfg.maarseValue("wifi.ssid"), "Net");
}

static void test_policy() {
  Rig r;
  JVal root;
  // local-only keys
  const char* local[] = {"config.pin", "tunnel.pair", "ota.allow_remote", "server_may_set_radio"};
  for (const char* k : local) {
    std::string body = std::string("{\"") + k + "\":\"1234\",\"wifi.ssid\":\"X\"}";
    CHECK(r.req(0x22, 1, body));
    CHECK(parses(r.reply, root) && !root.get("ok")->b);
    CHECK_HAS(root.get("error")->s, "denied over the tunnel");
    CHECK_EQ(r.cfg.maarseValue("wifi.ssid"), "");  // atomic: the good key did not land either
  }
  CHECK_EQ(r.cfg.maarseValue("config.pin"), "");
  // radio keys follow server_may_set_radio
  CHECK(r.req(0x22, 2, "{\"tx\":10}"));
  CHECK(parses(r.reply, root) && !root.get("ok")->b);
  CHECK_HAS(root.get("error")->s, "server_may_set_radio");
  CHECK(r.req(0x22, 3, "{\"radio\":\"869.5,62.5,8,8\"}"));
  CHECK(parses(r.reply, root) && !root.get("ok")->b);
  CHECK(r.cfg.set("server_may_set_radio", "on").ok);  // local owner action
  CHECK(r.req(0x22, 4, "{\"tx\":10}"));
  CHECK(parses(r.reply, root) && root.get("ok")->b);
  CHECK(r.svc.counters().denied >= 6);
  // policy functions directly
  std::string why;
  CHECK(!keyAllowed("wifi.password", false, why) == false);  // alias of wifi.pwd is allowed
  CHECK(!keyAllowed("prv.key", true, why));
  CHECK(keyAllowed("wifi.ssid", false, why));
}

static void test_status() {
  Rig r;
  CHECK(r.req(0x23, 1, ""));
  JVal root;
  CHECK(parses(r.reply, root));
  const JVal* ctl = root.get("ctl");
  CHECK(ctl && ctl->get("in") && ctl->get("trial") && ctl->get("trial")->get("pending"));
  CHECK_EQ(root.get("name")->s, "T");
  // counters grow with requests
  CHECK(r.req(0x23, 2, ""));
  CHECK(parses(r.reply, root));
  CHECK(atoi(root.get("ctl")->get("in")->s.c_str()) == 2);
  CHECK(r.svc.counters().outChunks >= 2);
}

static void test_cli() {
  Rig r;
  CHECK(r.cfg.set("wifi.pwd", "supersecret1").ok);
  CHECK(r.cfg.set("tunnel.token", "TOKEN-ABCDEF-123").ok);
  r.secretInOutput = "leak supersecret1 and TOKEN-ABCDEF-123";
  JVal root;
  CHECK(r.req(0x24, 1, "ver"));
  CHECK_NOT(r.reply, "supersecret1");
  CHECK_NOT(r.reply, "TOKEN-ABCDEF-123");
  CHECK_HAS(r.reply, "********");
  CHECK(r.req(0x24, 2, "get radio"));
  CHECK_EQ(r.reply, "> 869.618,62.5,8,8");
  CHECK(r.req(0x24, 3, "maarse.get wifi.pwd"));
  CHECK_EQ(r.reply, "OK ********");
  CHECK(r.req(0x24, 4, "maarse.get wifi.ssid"));
  CHECK_EQ(r.reply, "OK ");
  CHECK(r.req(0x24, 5, "get password"));
  CHECK_EQ(r.reply, "> ********");
  CHECK(r.req(0x24, 6, "get guest.password"));
  CHECK_EQ(r.reply, "> ********");
  CHECK(r.req(0x24, 7, "password newpass99"));
  CHECK_NOT(r.reply, "newpass99");
  CHECK_HAS(r.reply, "********");
  CHECK(r.req(0x24, 8, "set wifi.ssid ViaCli"));
  CHECK_HAS(r.reply, "OK");
  CHECK_EQ(r.cfg.maarseValue("wifi.ssid"), "ViaCli");
  CHECK(r.req(0x24, 9, "maarse.dump"));
  CHECK_NOT(r.reply, "supersecret1");
  CHECK(r.req(0x24, 10, "set mqtt1.server wss://x.example/mqtt"));  // goes through the config front end
  CHECK_EQ(r.cfg.maarseValue("mqtt1.server"), "wss://x.example/mqtt");
  CHECK(r.req(0x24, 11, "set name Foo"));  // upstream CLI
  CHECK(r.mesh.v["name"] == "Foo");
  CHECK(r.req(0x24, 12, "maarse.status"));
  CHECK(parses(r.reply, root));
  // output cap
  CHECK(r.req(0x24, 13, "long"));
  CHECK(r.reply.size() <= 2000 + 20);
  CHECK_HAS(r.reply, "(truncated)");
  CHECK(r.chunks == 6);  // 2015 bytes -> 6 chunks of 380
  // reboot: reply first, delayed reboot
  CHECK(r.req(0x24, 14, "reboot"));
  CHECK_EQ(r.reply, "OK - rebooting");
  CHECK(r.reboots && r.rebootDelay == 1000);
  // input checks
  CHECK(!r.req(0x24, 15, ""));
  CHECK(r.errCode == 0x01);
  CHECK(!r.req(0x24, 16, std::string(201, 'a')));
  CHECK(r.errCode == 0x01);
  CHECK(!r.req(0x24, 17, std::string("ver \xFF\xFE")));
  CHECK(r.errCode == 0x02);
}

static void test_cli_denylist() {
  Rig r;
  const char* denied[] = {"erase", "ERASE", "erase now", "format", "factory", "factoryreset", "start ota", "start otaX", "poweroff", "shutdown",
                          "clkreboot", "log erase", "get prv.key", "set prv.key 00", "maarse.ota apply", "maarse.ota allow any", "maarse.ota abort",
                          "maarse.portal open", "set config.pin 1234", "maarse.set config.pin 1234", "maarse.set ota.allow_remote any",
                          "maarse.apply {\"config.pin\":\"1234\"}", "maarse.apply {\"settings\":{\"tunnel.pair\":\"x\"}}",
                          "tempradio 869,62.5,8,8,1,5", "set tx 5", "set radio 869,62.5,8,8", "maarse.radio.trial 869,62.5,8,8 60", "set freq 869", "  erase"};
  for (const char* c : denied) {
    r.meshLines.clear();
    CHECK(!r.req(0x24, 1, c));
    if (r.errCode != 0x06) printf("   not denied: %s\n", c);
    CHECK(r.errCode == 0x06);
    CHECK_HAS(r.errText, "denied over the tunnel");
    CHECK(r.meshLines.empty());  // never reached the mesh CLI
  }
  const char* allowed[] = {"ver", "get radio", "maarse.ota status", "maarse.portal status", "set name Z", "neighbors", "log start"};
  for (const char* c : allowed) { CHECK(r.req(0x24, 2, c)); }
  // with server_may_set_radio the radio commands pass
  CHECK(r.cfg.set("server_may_set_radio", "on").ok);
  CHECK(r.req(0x24, 3, "tempradio 869,62.5,8,8,1,5"));
  CHECK(r.req(0x24, 4, "set tx 5"));
  CHECK(!r.req(0x24, 5, "get prv.key"));  // still denied
  CHECK(r.errCode == 0x06);
  // classify directly
  CHECK(classifyCli("reboot", false).kind == CliVerdict::Reboot);
  CHECK(classifyCli("ver", false).kind == CliVerdict::Run);
  CHECK(classifyCli("erase", true).kind == CliVerdict::Deny);
}

// Lines that the executing parsers read differently from a plain look: a "XX|" tag (upstream CLI strips it), extra
// blanks (the Maarse front end trims them) and text glued to maarse.ota (the local console matches it by prefix).
static void test_cli_denylist_disguised() {
  const char* denied[] = {"01|erase", "  ab|erase", "01|start ota", "01|poweroff", "01|set prv.key 00", "01|get prv.key",
                          "01|set tx 22", "01|tempradio 869,62.5,8,8,1,5", "01|02|erase",
                          "set  config.pin 9999", "set \t config.pin 9999", "set \vconfig.pin 9999",
                          "maarse.set  server_may_set_radio on", "set  tunnel.pair x", "set  ota.allow_remote any",
                          "01|set config.pin 1", "maarse.apply \v{\"config.pin\":\"1\"}",
                          "maarse.ota-abort", "maarse.otaXapply", "maarse.ota_keep", "maarse.portal-open"};
  for (const char* c : denied) {
    const CliVerdict v = classifyCli(c, false);
    if (v.kind != CliVerdict::Deny) printf("   not denied: %s\n", c);
    CHECK(v.kind == CliVerdict::Deny);
  }
  const char* allowed[] = {"01|ver", "01|get radio", "set  name Z", "maarse.ota", "maarse.ota status", "maarse.portal  status"};
  for (const char* c : allowed) CHECK(classifyCli(c, false).kind == CliVerdict::Run);
  CHECK(classifyCli("01|reboot", false).kind == CliVerdict::Reboot);
  // a tagged command does not get a secret past the mask
  CHECK_NOT(maskReply("01|password newpass99", "01|password now: newpass99", {}), "newpass99");
  CHECK_NOT(maskReply("01|get guest.password", "01|> hunter22", {}), "hunter22");
  // upstream matches these names by their start, so a longer name reads the same secret
  CHECK_NOT(maskReply("get guest.passwordx", "> hunter22", {}), "hunter22");
  CHECK_NOT(maskReply("get ro.password.", "> hunter22", {}), "hunter22");
  CHECK_NOT(maskReply("get bridge.secretx", "> hunter22", {}), "hunter22");
  // upstream has fixed buffers: longer lines must not reach it
  CHECK(fitsUpstream(std::string(kMaxUpstreamLine, 'a')));
  CHECK(!fitsUpstream(std::string(kMaxUpstreamLine + 1, 'a')));
}

static void test_masking_unit() {
  std::vector<std::string> sec{"abcd1234", "xy"};  // "xy" too short to be used
  CHECK_EQ(maskReply("ver", "A abcd1234 B abcd1234 xy", sec), "A ******** B ******** xy");
  CHECK_EQ(maskReply("get wifi.pwd", "> anything", {}), "> ********");
  CHECK_EQ(maskReply("get mqtt2.password", "> x", {}), "> ********");
  CHECK_EQ(maskReply("get mqtt2.token", "OK secret", {}), "OK ********");
  CHECK_EQ(maskReply("get name", "> Foo", sec), "> Foo");
  CHECK_EQ(maskReply("set wifi.pwd longsecret99", "OK longsecret99 saved", {}), "OK ******** saved");
  CHECK(isSecretKey("tunnel.token") && isSecretKey("guest.password") && !isSecretKey("wifi.ssid"));
}

// ---------------------------------------------------------------------------------------------------------
struct Boot {  // one "power cycle" over the same flash
  ConfigService cfg;
  TrialChange trial;
  Boot(MemFS& fs, FakeMesh& m) : cfg(fs, m), trial(cfg, fs) { cfg.load(); }
};

static void test_trial_state_machine() {
  MemFS fs;
  FakeMesh mesh;
  Boot a(fs, mesh);
  CHECK(a.cfg.set("wifi.ssid", "Old").ok);
  CHECK(a.cfg.set("wifi.pwd", "oldpassword1").ok);
  CHECK(a.cfg.set("tunnel.host", "old.example").ok);
  // start a trial: new values live, record in flash with the OLD values
  Result r = a.trial.start({{"wifi.ssid", "New"}, {"wifi.pwd", "newpassword1"}, {"mqtt.iata", "AAL"}}, 10000);
  CHECK(r.ok);
  CHECK(a.trial.pending());
  CHECK_EQ(a.cfg.maarseValue("wifi.ssid"), "New");
  CHECK(fs.f.count(kTrialPath) == 1);
  CHECK_HAS(fs.f[kTrialPath], "oldpassword1");
  CHECK_NOT(fs.f[kTrialPath], "mqtt.iata");  // only wifi/tunnel keys are reverted
  CHECK(a.trial.remainingS(10000) == 60);
  CHECK(a.trial.remainingS(40000) == 30);
  CHECK(!a.trial.tick(69999));
  CHECK_EQ(a.cfg.maarseValue("wifi.ssid"), "New");
  // timeout: reverted by itself, the other key stays
  CHECK(a.trial.tick(70000));
  CHECK(!a.trial.pending());
  CHECK_EQ(a.cfg.maarseValue("wifi.ssid"), "Old");
  CHECK_EQ(a.cfg.maarseValue("wifi.pwd"), "oldpassword1");
  CHECK_EQ(a.cfg.maarseValue("mqtt.iata"), "AAL");
  CHECK(fs.f.count(kTrialPath) == 0);
  CHECK(a.trial.revertedCount() == 1);
  CHECK(!a.trial.tick(200000));
  // confirm makes it permanent
  CHECK(a.trial.start({{"wifi.ssid", "Keep"}}, 1000).ok);
  CHECK(a.trial.confirm());
  CHECK(!a.trial.confirm());
  CHECK(!a.trial.tick(500000));
  CHECK_EQ(a.cfg.maarseValue("wifi.ssid"), "Keep");
  CHECK(fs.f.count(kTrialPath) == 0);
  // explicit revert
  CHECK(a.trial.start({{"wifi.ssid", "Tmp"}}, 1000).ok);
  CHECK(a.trial.revert());
  CHECK_EQ(a.cfg.maarseValue("wifi.ssid"), "Keep");
  CHECK(!a.trial.revert());
  // second trial keeps the FIRST previous values
  CHECK(a.trial.start({{"wifi.ssid", "T1"}}, 1000).ok);
  CHECK(a.trial.start({{"wifi.ssid", "T2"}, {"tunnel.host", "t2.example"}}, 5000).ok);
  CHECK(a.trial.remainingS(5000) == 60);
  CHECK(a.trial.revert());
  CHECK_EQ(a.cfg.maarseValue("wifi.ssid"), "Keep");
  CHECK_EQ(a.cfg.maarseValue("tunnel.host"), "old.example");
  // failed apply: nothing changes, no record
  Result bad = a.trial.start({{"wifi.ssid", "Z"}, {"wifi.pwd", "short"}}, 1000);
  CHECK(!bad.ok);
  CHECK(!a.trial.pending());
  CHECK(fs.f.count(kTrialPath) == 0);
  CHECK_EQ(a.cfg.maarseValue("wifi.ssid"), "Keep");
  // flash write failure: refused, nothing applied
  fs.failWrite = true;
  Result nf = a.trial.start({{"wifi.ssid", "Z"}}, 1000);
  CHECK(!nf.ok);
  CHECK_HAS(nf.error, "trial record");
  fs.failWrite = false;
  CHECK_EQ(a.cfg.maarseValue("wifi.ssid"), "Keep");
}

static void test_trial_reboot() {
  // power cycle after the change, confirmed in the first boot
  {
    MemFS fs; FakeMesh mesh;
    { Boot a(fs, mesh); CHECK(a.cfg.set("wifi.ssid", "Old").ok); CHECK(a.trial.start({{"wifi.ssid", "New"}}, 1000).ok); }
    Boot b(fs, mesh);
    CHECK(!b.trial.onBoot(500));          // first boot: window restarts, nothing reverted
    CHECK(b.trial.pending());
    CHECK(b.trial.remainingS(500) == 60);
    CHECK_EQ(b.cfg.maarseValue("wifi.ssid"), "New");
    CHECK(b.trial.confirm());
    CHECK(fs.f.count(kTrialPath) == 0);
    Boot c(fs, mesh);
    CHECK(!c.trial.onBoot(500));
    CHECK_EQ(c.cfg.maarseValue("wifi.ssid"), "New");
  }
  // first boot, no confirm in 60 s: reverts without a further reboot
  {
    MemFS fs; FakeMesh mesh;
    { Boot a(fs, mesh); CHECK(a.cfg.set("wifi.ssid", "Old").ok); CHECK(a.trial.start({{"wifi.ssid", "New"}}, 1000).ok); }
    Boot b(fs, mesh);
    CHECK(!b.trial.onBoot(100));
    CHECK(!b.trial.tick(60099));
    CHECK(b.trial.tick(60100));
    CHECK_EQ(b.cfg.maarseValue("wifi.ssid"), "Old");
    Boot c(fs, mesh);
    CHECK_EQ(c.cfg.maarseValue("wifi.ssid"), "Old");
    CHECK(!c.trial.onBoot(100));
  }
  // second boot without confirm: reverted at once, persistently
  {
    MemFS fs; FakeMesh mesh;
    { Boot a(fs, mesh); CHECK(a.cfg.set("wifi.ssid", "Old").ok); CHECK(a.cfg.set("tunnel.host", "h.old").ok);
      CHECK(a.trial.start({{"wifi.ssid", "New"}, {"tunnel.host", "h.new"}}, 1000).ok); }
    { Boot b(fs, mesh); CHECK(!b.trial.onBoot(100)); CHECK_EQ(b.cfg.maarseValue("wifi.ssid"), "New"); }  // power cut before confirm
    Boot c(fs, mesh);
    CHECK(c.trial.onBoot(100));            // second boot: revert
    CHECK_EQ(c.cfg.maarseValue("wifi.ssid"), "Old");
    CHECK_EQ(c.cfg.maarseValue("tunnel.host"), "h.old");
    CHECK(!c.trial.pending());
    CHECK(fs.f.count(kTrialPath) == 0);
    Boot d(fs, mesh);
    CHECK_EQ(d.cfg.maarseValue("wifi.ssid"), "Old");  // survives the next boot
  }
  // corrupt record is dropped, not applied
  {
    MemFS fs; FakeMesh mesh;
    fs.f[kTrialPath] = "{garbage";
    Boot a(fs, mesh);
    CHECK(!a.trial.onBoot(1));
    CHECK(fs.f.count(kTrialPath) == 0);
  }
}

static void test_trial_over_wire() {
  Rig r;
  JVal root;
  CHECK(r.cfg.set("wifi.ssid", "Old").ok);
  CHECK(r.req(0x22, 1, "{\"trial\":true,\"wifi.ssid\":\"New\"}"));
  CHECK(parses(r.reply, root) && root.get("ok")->b && root.get("trial")->b);
  CHECK(atoi(root.get("trialSeconds")->s.c_str()) == 60);
  CHECK_NOT(r.reply, "\"trial\":\"");
  CHECK_EQ(r.cfg.maarseValue("wifi.ssid"), "New");
  // status shows the pending trial
  CHECK(r.req(0x23, 2, ""));
  CHECK(parses(r.reply, root));
  CHECK(root.get("ctl")->get("trial")->get("pending")->b);
  CHECK(r.req(0x25, 3, ""));
  CHECK(parses(r.reply, root) && root.get("ok")->b && root.get("confirmed")->b && !root.get("pending")->b);
  CHECK(r.req(0x25, 4, ""));
  CHECK(parses(r.reply, root) && !root.get("confirmed")->b);
  // revert on request
  CHECK(r.req(0x22, 5, "{\"trial\":true,\"wifi.ssid\":\"Bad\"}"));
  CHECK_EQ(r.cfg.maarseValue("wifi.ssid"), "Bad");
  r.appliedCount = 0;
  CHECK(r.req(0x26, 6, ""));
  CHECK(parses(r.reply, root) && root.get("reverted")->b);
  CHECK_EQ(r.cfg.maarseValue("wifi.ssid"), "New");
  CHECK(r.appliedCount == 1);
  // trial flag without a wifi/tunnel key: plain apply, trial:false
  CHECK(r.req(0x22, 7, "{\"trial\":true,\"mqtt.iata\":\"CPH\"}"));
  CHECK(parses(r.reply, root) && root.get("ok")->b && !root.get("trial")->b);
  CHECK(!r.trial.pending());
}

// KISS level: the frames arrive through KissShim, errors for unknown / short requests, counters.
struct ShimRig : net::ShimHost, net::FrameSink {
  Rig* rig;
  std::vector<Bytes> out;
  bool injectPacket(const uint8_t*, uint16_t) override { return true; }
  size_t controlStatus(uint8_t*, size_t) override { return 0; }
  bool onCtlControl(const uint8_t* p, size_t n) override { return rig->svc.onControl(p, n); }
  bool writeFrame(const uint8_t* d, size_t n) override { out.emplace_back(d, d + n); return true; }
};
static Bytes kissFrame(const Bytes& payload) {
  Bytes f{0xC0, 0x0A};
  for (uint8_t b : payload) { if (b == 0xC0) { f.push_back(0xDB); f.push_back(0xDC); } else if (b == 0xDB) { f.push_back(0xDB); f.push_back(0xDD); } else f.push_back(b); }
  f.push_back(0xC0);
  return f;
}
static void test_kiss_integration() {
  Rig rig;
  ShimRig h;
  h.rig = &rig;
  net::KissShim shim(h, h);
  rig.frames.clear();
  Bytes f = kissFrame({0x27, 5});        // reserved subtype -> 0xFF, sub, req_id, 0x05
  shim.feed(f.data(), f.size());
  CHECK(h.out.size() == 1 && h.out[0] == (Bytes{0xC0, 0x0A, 0xFF, 0x27, 0x05, 0x05, 0xC0}));
  h.out.clear();
  f = kissFrame({0x20});                  // no req_id -> error length, req_id 0
  shim.feed(f.data(), f.size());
  CHECK(h.out.empty());                   // the service replies through its own sink (rig.frames)
  CHECK(rig.frames.size() == 1 && rig.frames[0][0] == 0xFF && rig.frames[0][2] == 0 && rig.frames[0][3] == 0x01);
  // without a handler the frame is refused with 0x05 + req_id
  struct NoCtl : net::ShimHost { bool injectPacket(const uint8_t*, uint16_t) override { return true; } size_t controlStatus(uint8_t*, size_t) override { return 0; } } none;
  net::KissShim s2(none, h);
  f = kissFrame({0x23, 9});
  s2.feed(f.data(), f.size());
  CHECK(h.out.size() == 1 && h.out[0] == (Bytes{0xC0, 0x0A, 0xFF, 0x23, 0x09, 0x05, 0xC0}));
  CHECK(s2.counters().ctrlErr == 1 && s2.counters().ctrlOut == 1 && s2.counters().ctrlIn == 1);
  // old frames keep their format
  h.out.clear();
  f = kissFrame({0x30});
  s2.feed(f.data(), f.size());
  CHECK(h.out.size() == 1 && h.out[0] == (Bytes{0xC0, 0x0A, 0xFF, 0x30, 0x05, 0xC0}));
}

int main() {
  struct { const char* n; void (*f)(); } tests[] = {
      {"schema_chunking", test_schema_chunking}, {"get_masking", test_get_masking}, {"set_paths", test_set_paths},
      {"policy", test_policy}, {"status", test_status}, {"cli", test_cli}, {"cli_denylist", test_cli_denylist}, {"cli_disguised", test_cli_denylist_disguised},
      {"masking_unit", test_masking_unit}, {"trial_state_machine", test_trial_state_machine},
      {"trial_reboot", test_trial_reboot}, {"trial_over_wire", test_trial_over_wire}, {"kiss_integration", test_kiss_integration}};
  for (auto& t : tests) { int before = g_fail; printf("[%s]\n", t.n); t.f(); printf("  %s\n", g_fail == before ? "ok" : "FAILED"); }
  printf("%d checks, %d failed\n", g_checks, g_fail);
  return g_fail ? 1 : 0;
}
