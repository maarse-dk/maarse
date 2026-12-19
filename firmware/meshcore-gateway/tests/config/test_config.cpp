// Native tests for the configuration layer (registry, service, serial/HTTP front ends, radio trial).
#include <cstdio>
#include <fstream>
#include <map>
#include <set>
#include <sstream>
#include <string>
#include <vector>

#include "../../firmware/maarse_repeater/config/Frontends.h"
#include "../../firmware/maarse_repeater/config/JsonParse.h"

using namespace maarse::cfg;

static int g_checks = 0, g_fail = 0;
#define CHECK(c) do { g_checks++; if (!(c)) { g_fail++; printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); } } while (0)
#define CHECK_EQ(a, b) do { g_checks++; std::string _a = (a), _b = (b); if (_a != _b) { g_fail++; printf("FAIL %s:%d\n   got:  %s\n   want: %s\n", __FILE__, __LINE__, _a.c_str(), _b.c_str()); } } while (0)
#define CHECK_HAS(h, n) do { g_checks++; std::string _h = (h); if (_h.find(n) == std::string::npos) { g_fail++; printf("FAIL %s:%d  missing '%s' in %s\n", __FILE__, __LINE__, n, _h.c_str()); } } while (0)
#define CHECK_NOT(h, n) do { g_checks++; std::string _h = (h); if (_h.find(n) != std::string::npos) { g_fail++; printf("FAIL %s:%d  unexpected '%s' in %s\n", __FILE__, __LINE__, n, _h.c_str()); } } while (0)

struct MemFS : FileStore {
  std::map<std::string, std::string> f;
  bool failWrite = false, failRename = false;
  bool read(const std::string& p, std::string& o) override { auto i = f.find(p); if (i == f.end()) return false; o = i->second; return true; }
  bool write(const std::string& p, const std::string& d) override { if (failWrite) return false; f[p] = d; return true; }
  bool rename(const std::string& a, const std::string& b) override { if (failRename) return false; auto i = f.find(a); if (i == f.end()) return false; f[b] = i->second; f.erase(a); return true; }
  bool remove(const std::string& p) override { f.erase(p); return true; }
};

// Fake of the upstream CLI: just enough behaviour to test pass-through and rollback.
struct FakeMesh : MeshPrefs {
  std::map<std::string, std::string> v{{"name", "Old"}, {"radio", "869.618,62.5,8,8"}, {"tx", "14"}, {"repeat", "on"},
                                       {"lat", "0"}, {"lon", "0"}, {"dutycycle", "10"}, {"loop.detect", "off"}};
  std::set<std::string> reject;  // keys the repeater answers "Error" for
  std::vector<std::string> log;
  bool cliExec(const std::string& line, std::string& reply) override {
    log.push_back(line);
    if (line.compare(0, 4, "set ") == 0) {
      size_t sp = line.find(' ', 4);
      std::string k = line.substr(4, sp - 4), val = line.substr(sp + 1);
      if (reject.count(k)) { reply = "Error, rejected"; return true; }
      v[k] = val; reply = k == "radio" ? "OK - reboot to apply" : "OK";
      return true;
    }
    if (line.compare(0, 9, "password ") == 0) { v["password"] = line.substr(9); reply = "password now: x"; return true; }
    if (line.compare(0, 10, "tempradio ") == 0) { reply = "OK - temp params for " + line.substr(line.rfind(',') + 1) + " mins"; return true; }
    if (line.compare(0, 7, "region ") == 0) { reply = reject.count("region") ? "Err - bad region" : "OK"; return true; }
    reply = "Unknown command";
    return true;
  }
  bool cliGet(const std::string& k, std::string& out) override { auto i = v.find(k); if (i == v.end()) return false; out = i->second; return true; }
};

struct Hooks : DeviceHooks {
  uint32_t now = 1000; int reboots = 0;
  uint32_t nowMs() override { return now; }
  std::string statusJson() override { return "{\"version\":\"test\"}"; }
  std::string defaultsJson() override { return "{\"name\":\"da-standard\"}"; }
  void requestReboot() override { reboots++; }
};

struct Rig {
  MemFS fs; FakeMesh mesh; Hooks hooks;
  ConfigService cfg{fs, mesh};
  RadioTrial trial{cfg, mesh};
  SerialFront ser{cfg, trial};
  HttpApi http{cfg, trial, hooks};
  std::string line(const std::string& l) { std::string r; bool mine = ser.handle(l, hooks.now, r); return mine ? r : "<forwarded>"; }
};

static HttpRequest req(const char* m, const char* p, const std::string& body = "", const char* pin = nullptr) {
  HttpRequest r; r.method = m; r.path = p; r.body = body;
  if (pin) r.headers.push_back({"x-config-pin", pin});
  return r;
}

static void test_registry() {
  const Registry& r = Registry::get();
  std::set<std::string> seen;
  int mc = 0, mk = 0;
  for (auto& s : r.all()) {
    CHECK(seen.insert(s.key).second);
    if (s.store == Store::MeshCore) { mc++; CHECK(!s.cli.empty() || s.key == "regions"); } else mk++;
    if (!s.def.empty()) { std::string c, e; CHECK(validateValue(s, s.def, c, e)); }
  }
  printf("  registry: %d maarse keys, %d meshcore keys\n", mk, mc);
  for (const char* k : {"wifi.ssid", "wifi.pwd", "wifi.hostname", "tunnel.enabled", "tunnel.host", "tunnel.port", "tunnel.token", "tunnel.pin",
                        "mqtt.iata", "mqtt.owner", "mqtt.email", "mqtt.rx", "mqtt.tx", "mqtt.raw", "mqtt.neighbors", "mqtt4.filter", "mqtt1.preset",
                        "mqtt1.server", "mqtt2.audience", "mqtt3.topic", "mqtt4.username", "mqtt1.password", "mqtt1.token", "mqtt1.iata",
                        "ntp.server", "time.tz", "display.timeout", "server_may_set_radio", "ota.allow_remote", "config.pin",
                        "name", "radio", "tx", "repeat", "advert.interval", "flood.advert.interval", "flood.max.unscoped", "rxdelay", "txdelay",
                        "direct.txdelay", "loop.detect", "path.hash.mode", "lat", "lon", "owner.info", "password", "guest.password", "dutycycle",
                        "radio.rxgain", "radio.fem.rxgain", "agc.reset.interval", "regions"})
    CHECK(r.find(k) != nullptr);
  CHECK(r.find("wifi.password") == r.find("wifi.pwd"));
  CHECK(r.find("nope") == nullptr);
}

static void test_validation() {
  Rig t;
  auto bad = [&](const char* k, const char* v, const char* part) {
    Result r = t.cfg.set(k, v);
    CHECK(!r.ok);
    CHECK_HAS(r.error, part);
  };
  bad("wifi.pwd", "short", "too short");
  bad("wifi.ssid", "0123456789012345678901234567890123", "too long");
  bad("wifi.hostname", "bad name", "letters, digits");
  bad("tunnel.port", "0", "range");
  bad("tunnel.port", "70000", "range");
  bad("tunnel.port", "12x", "whole number");
  bad("tunnel.pin", "abcd", "32 hex");
  bad("mqtt.iata", "A1B", "letters only");
  bad("mqtt.iata", "CP", "too short");
  bad("mqtt.owner", "zz", "64 hex");
  bad("mqtt1.server", "ftp://x", "bad server URL");
  bad("mqtt1.keepalive", "5", "range");
  bad("mqtt.rx", "maybe", "on|off");
  bad("ota.allow_remote", "always", "off|paired|any");
  bad("name", "bad[name]", "bad characters");
  bad("name", "", "value required");
  bad("radio", "869.6,62.5,8", "freq,bw,sf,cr");
  bad("radio", "99,62.5,8,8", "freq");
  bad("radio", "869.6,62.5,13,8", "sf");
  bad("flood.advert.interval", "2", "range");
  bad("advert.interval", "30", "range");
  bad("rxdelay", "21", "range");
  bad("txdelay", "2.5", "range");
  bad("path.hash.mode", "3", "range");
  bad("agc.reset.interval", "6", "multiple of 4");
  bad("lat", "91", "range");
  bad("password", "0123456789abcdefg", "too long");
  bad("tunnel.pair", "MP2;h;1;a;b", "MP1");
  bad("no.such.key", "1", "unknown key");
  CHECK(t.fs.f.empty());  // nothing was written by any failure
  CHECK(t.mesh.log.empty());
  // good ones, with canonicalisation
  CHECK(t.cfg.set("mqtt.iata", "cph").ok); CHECK_EQ(t.cfg.maarseValue("mqtt.iata"), "CPH");
  CHECK(t.cfg.set("mqtt.owner", std::string(64, 'a')).ok); CHECK_EQ(t.cfg.maarseValue("mqtt.owner"), std::string(64, 'A'));
  CHECK(t.cfg.set("mqtt1.filter", "0x10").ok); CHECK_EQ(t.cfg.maarseValue("mqtt1.filter"), "16");
  CHECK(t.cfg.set("mqtt.rx", "ON").ok); CHECK_EQ(t.cfg.maarseValue("mqtt.rx"), "on");
  CHECK(t.cfg.set("advert.interval", "0").ok);
}

static void test_pairing() {
  PairingCode pc; std::string e;
  std::string secret(20, 'A'), pin(32, 'B');
  CHECK(parsePairingCode("MP1;backbone.example.dk;8443;" + secret + ";" + pin, pc, e));
  CHECK_EQ(pc.host, "backbone.example.dk"); CHECK_EQ(pc.port, "8443");
  CHECK_EQ(pc.secret, std::string(20, 'a')); CHECK_EQ(pc.pin, std::string(32, 'b'));
  CHECK(!parsePairingCode("MP1;h;8443;" + secret, pc, e));
  CHECK(!parsePairingCode("MP1;;8443;" + secret + ";" + pin, pc, e));
  CHECK(!parsePairingCode("MP1;h;0;" + secret + ";" + pin, pc, e));
  CHECK(!parsePairingCode("MP1;h;1;" + std::string(19, 'a') + ";" + pin, pc, e));
  CHECK(!parsePairingCode("MP1;h;1;" + secret + ";" + std::string(31, 'a'), pc, e));
  CHECK(!parsePairingCode("MP1;" + std::string(130, 'h') + ";1;" + secret + ";" + pin, pc, e));
  Rig t;
  CHECK_EQ(t.line("maarse.set tunnel.pair MP1;backbone.example.dk;8443;" + secret + ";" + pin), "OK");  // E1: Wi-Fi and tunnel reload without a reboot
  CHECK_EQ(t.cfg.maarseValue("tunnel.host"), "backbone.example.dk");
  CHECK_EQ(t.cfg.maarseValue("tunnel.port"), "8443");
  CHECK_EQ(t.cfg.maarseValue("tunnel.token"), "pair-" + std::string(20, 'a') + "-" + std::string(32, 'b'));
  CHECK_EQ(t.cfg.maarseValue("tunnel.enabled"), "on");
  CHECK_NOT(t.cfg.dumpJson(), "tunnel.pair");
  CHECK_NOT(t.fs.f["/maarse.json"], "tunnel.pair");
}

static void test_dump_and_masking() {
  Rig t;
  CHECK(t.cfg.set("wifi.pwd", "supersecret1").ok);
  CHECK(t.cfg.set("tunnel.token", "tok-123").ok);
  CHECK(t.cfg.set("mqtt1.password", "mqttpw").ok);
  CHECK(t.cfg.set("config.pin", "4711").ok);
  CHECK(t.cfg.set("wifi.ssid", "Home \"Net\"").ok);
  t.mesh.v["password"] = "adminpw"; t.mesh.v["guest.password"] = "hello";
  std::string d = t.cfg.dumpJson();
  CHECK_NOT(d, "supersecret1"); CHECK_NOT(d, "tok-123"); CHECK_NOT(d, "mqttpw"); CHECK_NOT(d, "4711"); CHECK_NOT(d, "adminpw"); CHECK_NOT(d, "\"hello\"");
  CHECK_HAS(d, "\"wifi.pwd\":\"********\"");
  CHECK_HAS(d, "\"wifi.ssid\":\"Home \\\"Net\\\"\"");
  CHECK_HAS(d, "\"tunnel.enabled\":false");
  CHECK_HAS(d, "\"mqtt1.keepalive\":55");
  CHECK_HAS(d, "\"tx\":14");
  CHECK_HAS(d, "\"repeat\":true");
  CHECK_HAS(d, "\"radio\":\"869.618,62.5,8,8\"");
  CHECK_HAS(d, "\"regions\":null");
  CHECK_HAS(d, "\"mqtt1.topic\":\"meshcore/{iata}/{device}/{type}\"");
  JVal root; CHECK(JsonParser::parse(d, root));
  // get masks too, empty secret stays empty
  CHECK_EQ(t.line("maarse.get wifi.pwd"), "OK ********");
  CHECK_EQ(t.line("maarse.get mqtt2.password"), "OK ");
  CHECK_EQ(t.line("maarse.get name"), "OK Old");
  // The stored file holds the secret (device needs it) but is not exposed by any front end.
  CHECK_HAS(t.fs.f["/maarse.json"], "supersecret1");
  // Round trip: applying the masked dump back changes nothing.
  std::string before = t.fs.f["/maarse.json"];
  Result r = t.cfg.applyJson(t.cfg.dumpJson());
  // meshcore secrets are masked in the dump and skipped; null regions -> invalid? it must not corrupt:
  printf("  round trip of dump: ok=%d %s\n", r.ok, r.error.c_str());
  CHECK_EQ(t.fs.f["/maarse.json"], before);
  CHECK_EQ(t.cfg.maarseValue("wifi.pwd"), "supersecret1");
  // unmasked read for the device glue
  std::string v; CHECK(t.cfg.getValue("wifi.pwd", v, nullptr, true)); CHECK_EQ(v, "supersecret1");
}

static void test_aliases_and_target_broker() {
  Rig t;
  // The exact block from DECISION.md (target broker), as pasted by the user.
  const char* script[] = {
      "set wifi.ssid MyHome", "set wifi.pwd correct-horse", "set mqtt.iata cph", "set mqtt1.preset custom",
      "set mqtt1.server wss://mqtt.meshview.dk:443/mqtt", "set mqtt1.audience mqtt.meshview.dk",
      "set mqtt1.topic meshcore/{iata}/{device}/{type}",
      "set mqtt.owner 0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF"};
  for (auto* l : script) CHECK_EQ(t.line(l), "OK");
  CHECK_EQ(t.line("set wifi.password other-pass1"), "OK");  // alias
  CHECK_EQ(t.cfg.maarseValue("wifi.pwd"), "other-pass1");
  CHECK(t.mesh.log.empty());  // none of it reached the upstream CLI
  maarse::obs::ObserverConfig oc = t.cfg.observerConfig();
  CHECK_EQ(oc.iata, "CPH");
  CHECK_EQ(oc.owner, "0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF");
  CHECK_EQ(oc.slots[0].preset, "custom");
  CHECK_EQ(oc.slots[0].server, "wss://mqtt.meshview.dk:443/mqtt");
  CHECK_EQ(oc.slots[0].audience, "mqtt.meshview.dk");
  CHECK_EQ(oc.slots[0].topic, "meshcore/{iata}/{device}/{type}");
  CHECK(oc.slots[0].enabled());
  CHECK(!oc.slots[1].enabled());
  CHECK(oc.enabled && oc.packets && oc.status && oc.rx && oc.tx && !oc.txAdvertOnly && !oc.raw);
  // MeshCore-owned names are NOT ours on the aliased `set`: forwarded to the upstream CLI.
  CHECK_EQ(t.line("set name Foo"), "<forwarded>");
  CHECK_EQ(t.line("set radio 869.618,62.5,8,8"), "<forwarded>");
  CHECK_EQ(t.line("reboot"), "<forwarded>");
  CHECK_EQ(t.line("get name"), "<forwarded>");
  CHECK_EQ(t.line("get wifi.ssid"), "OK MyHome");
  // The explicit grammar reaches MeshCore keys through the adapter.
  CHECK_EQ(t.line("maarse.set name Foo Bar"), "OK");
  CHECK_EQ(t.mesh.log.back(), "set name Foo Bar");
  CHECK_EQ(t.line("maarse.set password pw123456"), "OK");
  CHECK_EQ(t.mesh.log.back(), "password pw123456");
  CHECK_EQ(t.line("maarse.set radio 869.618,62.5,8,8"), "OK - reboot to apply");
  CHECK_EQ(t.line("maarse.set tx 99"), "ERR tx: range -9..30");
  CHECK_EQ(t.line("maarse.bogus"), "ERR unknown command");
  CHECK_EQ(t.line("maarse.set mqtt1.keepalive 1"), "ERR mqtt1.keepalive: range 10..600");
  CHECK_EQ(t.line("maarse.set regions region def dk eu\nbogus"), "ERR regions: only 'region ...' lines allowed");
}

static void test_atomic_batch() {
  Rig t;
  CHECK(t.cfg.set("wifi.ssid", "Keep").ok);
  std::string file = t.fs.f["/maarse.json"];
  size_t logged = t.mesh.log.size();
  // 1. one invalid key: nothing at all is applied, no upstream call, file unchanged
  Result r = t.cfg.apply({{"wifi.ssid", "New"}, {"name", "NewName"}, {"mqtt.iata", "XX"}, {"tx", "10"}});
  CHECK(!r.ok); CHECK_HAS(r.error, "mqtt.iata");
  CHECK_EQ(t.cfg.maarseValue("wifi.ssid"), "Keep");
  CHECK_EQ(t.fs.f["/maarse.json"], file);
  CHECK(t.mesh.log.size() == logged);
  CHECK(t.fs.f.count("/maarse.json.tmp") == 0);
  // 2. valid for us but the repeater rejects the third key: earlier upstream keys are restored
  t.mesh.reject.insert("lat");
  r = t.cfg.apply({{"wifi.ssid", "New"}, {"name", "NewName"}, {"tx", "10"}, {"lat", "55.5"}, {"lon", "12.5"}});
  CHECK(!r.ok); CHECK_HAS(r.error, "lat: Error, rejected");
  CHECK_EQ(t.mesh.v["name"], "Old"); CHECK_EQ(t.mesh.v["tx"], "14");
  CHECK_EQ(t.cfg.maarseValue("wifi.ssid"), "Keep");
  CHECK_EQ(t.fs.f["/maarse.json"], file);
  CHECK(t.fs.f.count("/maarse.json.tmp") == 0);
  CHECK(!r.needsReboot);
  t.mesh.reject.clear();
  // 3. temp file cannot be written: nothing touched
  t.fs.failWrite = true; logged = t.mesh.log.size();
  r = t.cfg.apply({{"wifi.ssid", "New"}, {"name", "NewName"}});
  CHECK(!r.ok); CHECK_HAS(r.error, "storage");
  CHECK(t.mesh.log.size() == logged); CHECK_EQ(t.mesh.v["name"], "Old");
  t.fs.failWrite = false;
  // 4. rename fails after the upstream writes: upstream is rolled back
  t.fs.failRename = true;
  r = t.cfg.apply({{"wifi.ssid", "New"}, {"name", "NewName"}});
  CHECK(!r.ok); CHECK_HAS(r.error, "storage");
  CHECK_EQ(t.mesh.v["name"], "Old"); CHECK_EQ(t.cfg.maarseValue("wifi.ssid"), "Keep");
  CHECK(t.fs.f.count("/maarse.json.tmp") == 0);
  t.fs.failRename = false;
  // 5. good batch, written once through temp + rename
  r = t.cfg.apply({{"wifi.ssid", "New"}, {"name", "NewName"}, {"tx", "10"}, {"mqtt.iata", "bll"}});
  CHECK(r.ok); CHECK(!r.needsReboot); CHECK(r.applied == 4);  // E1: only "radio" still needs a reboot
  CHECK_EQ(t.mesh.v["name"], "NewName"); CHECK_EQ(t.cfg.maarseValue("wifi.ssid"), "New");
  CHECK(t.fs.f.count("/maarse.json.tmp") == 0);
  // 6. persisted: a fresh service sees the values
  ConfigService again(t.fs, t.mesh);
  CHECK(again.load());
  CHECK_EQ(again.maarseValue("wifi.ssid"), "New"); CHECK_EQ(again.maarseValue("mqtt.iata"), "BLL");
  // 7. JSON apply with typed values and the settings wrapper
  r = t.cfg.applyJson("{\"settings\":{\"mqtt.raw\":true,\"mqtt1.keepalive\":60,\"display.timeout\":0,\"lat\":55.123,\"mqtt1.token\":null}}");
  CHECK(r.ok); CHECK_EQ(t.cfg.maarseValue("mqtt.raw"), "on"); CHECK_EQ(t.cfg.maarseValue("mqtt1.keepalive"), "60");
  CHECK_EQ(t.mesh.log.back(), "set lat 55.123");
  CHECK(!t.cfg.applyJson("{\"wifi.ssid\":{\"a\":1}}").ok);
  CHECK(!t.cfg.applyJson("[1]").ok);
  CHECK(!t.cfg.applyJson("{}").ok);
  CHECK(!t.cfg.applyJson("{\"wifi.ssid\":\"x\",").ok);
  // 8. regions: lines then save; a rejected line fails the whole key
  r = t.cfg.apply({{"regions", "region def dk eu\nregion allowf dk"}});
  CHECK(r.ok); CHECK_EQ(t.mesh.log.back(), "region save");
  t.mesh.reject.insert("region");
  CHECK(!t.cfg.apply({{"regions", "region def dk eu"}}).ok);
  // 9. corrupt file is reported, defaults used
  MemFS fs2; FakeMesh m2; fs2.f["/maarse.json"] = "{broken";
  ConfigService c2(fs2, m2); std::string err;
  CHECK(!c2.load(&err)); CHECK_HAS(err, "corrupt"); CHECK_EQ(c2.maarseValue("wifi.hostname"), "maarse-repeater");
}

static void test_http() {
  Rig t;
  CHECK_EQ(std::to_string(t.http.handle(req("GET", "/api/config")).status), "403");  // no PIN configured
  CHECK_EQ(std::to_string(t.http.handle(req("GET", "/api/schema")).status), "200");  // public
  CHECK_EQ(t.http.handle(req("GET", "/api/defaults")).body, "{\"name\":\"da-standard\"}");
  CHECK(t.cfg.set("config.pin", "4711").ok);
  CHECK_EQ(std::to_string(t.http.handle(req("GET", "/api/config")).status), "401");
  CHECK_EQ(std::to_string(t.http.handle(req("GET", "/api/config", "", "0000")).status), "401");
  CHECK_EQ(std::to_string(t.http.handle(req("GET", "/api/config", "", "471")).status), "401");
  HttpResponse ok = t.http.handle(req("GET", "/api/config", "", "4711"));
  CHECK_EQ(std::to_string(ok.status), "200"); CHECK_NOT(ok.body, "4711"); CHECK_HAS(ok.body, "\"config.pin\":\"********\"");
  HttpRequest b = req("GET", "/api/config?x=1"); b.headers.push_back({"Authorization", "Bearer 4711"});
  CHECK_EQ(std::to_string(t.http.handle(b).status), "200");
  HttpResponse put = t.http.handle(req("PUT", "/api/config", "{\"wifi.ssid\":\"Net\",\"name\":\"R1\"}", "4711"));
  CHECK_EQ(put.status == 200 ? put.body : "bad", "{\"ok\":true,\"needs_reboot\":false,\"applied\":2}");
  HttpResponse badput = t.http.handle(req("PUT", "/api/config", "{\"wifi.ssid\":\"Net2\",\"tunnel.port\":0}", "4711"));
  CHECK_EQ(std::to_string(badput.status), "400"); CHECK_HAS(badput.body, "tunnel.port");
  CHECK_EQ(t.cfg.maarseValue("wifi.ssid"), "Net");
  CHECK_EQ(std::to_string(t.http.handle(req("DELETE", "/api/config", "", "4711")).status), "405");
  CHECK_EQ(std::to_string(t.http.handle(req("GET", "/api/nothing", "", "4711")).status), "404");
  CHECK_EQ(std::to_string(t.http.handle(req("PUT", "/api/config", std::string(9000, 'x'), "4711")).status), "413");
  HttpResponse st = t.http.handle(req("GET", "/api/status", "", "4711"));
  CHECK_EQ(st.body, "{\"device\":{\"version\":\"test\"},\"radio_trial\":{\"state\":\"idle\"}}");
  CHECK_EQ(std::to_string(t.http.handle(req("POST", "/api/reboot", "", "4711")).status), "202"); CHECK(t.hooks.reboots == 1);
  CHECK_EQ(std::to_string(t.http.handle(req("GET", "/api/reboot", "", "4711")).status), "405"); CHECK(t.hooks.reboots == 1);
  // lock-out after 5 wrong PINs, even the right one is refused until the lock expires
  for (int i = 0; i < 5; i++) t.http.handle(req("GET", "/api/config", "", "bad"));
  CHECK_EQ(std::to_string(t.http.handle(req("GET", "/api/config", "", "4711")).status), "429");
  t.hooks.now += 61000;
  CHECK_EQ(std::to_string(t.http.handle(req("GET", "/api/config", "", "4711")).status), "200");
  CHECK(HttpApi::constantTimeEquals("abc", "abc")); CHECK(!HttpApi::constantTimeEquals("abc", "abd"));
  CHECK(!HttpApi::constantTimeEquals("abc", "abcd")); CHECK(!HttpApi::constantTimeEquals("", "a")); CHECK(HttpApi::constantTimeEquals("", ""));
  // radio trial via HTTP
  HttpResponse tr = t.http.handle(req("POST", "/api/radio/trial", "{\"radio\":\"868.0,125,7,5\",\"seconds\":120}", "4711"));
  CHECK_EQ(std::to_string(tr.status), "200"); CHECK_EQ(t.mesh.log.back(), "tempradio 868.0,125,7,5,2");
  CHECK_HAS(t.http.handle(req("GET", "/api/radio/trial", "", "4711")).body, "\"state\":\"pending\"");
  CHECK_EQ(std::to_string(t.http.handle(req("POST", "/api/radio/confirm", "", "4711")).status), "200");
  CHECK_EQ(t.mesh.v["radio"], "868.0,125,7,5");
  CHECK_EQ(std::to_string(t.http.handle(req("POST", "/api/radio/revert", "", "4711")).status), "400");  // nothing pending
}

static void test_schema_golden() {
  Rig t;
  std::string s = t.cfg.schemaJson();
  JVal root; CHECK(JsonParser::parse(s, root));
  CHECK_HAS(s, "{\"key\":\"wifi.pwd\",\"type\":\"string\",\"store\":\"maarse\",\"default\":null,\"minLen\":8,\"maxLen\":63,\"secret\":true,\"reboot\":false,\"writeOnly\":false,\"group\":\"wifi\",\"label\":\"Wi-Fi password\",\"help\":\"8..63 characters, empty for an open network\"}");
  CHECK_HAS(s, "{\"key\":\"mqtt1.keepalive\",\"type\":\"int\",\"store\":\"maarse\",\"default\":55,\"min\":10,\"max\":600,");
  CHECK_HAS(s, "\"enum\":[\"off\",\"paired\",\"any\"]");
  CHECK_HAS(s, "{\"key\":\"tx\",\"type\":\"int\",\"store\":\"meshcore\",\"default\":null,\"min\":-9,\"max\":30,\"secret\":false,\"reboot\":false,\"writeOnly\":false,\"group\":\"repeater\",\"label\":\"TX power (dBm)\",\"cli\":\"set tx {v}\"}");
  CHECK_HAS(s, "\"key\":\"tunnel.pair\"");
  CHECK_HAS(s, "\"writeOnly\":true");
  CHECK(s.size() > 5000);
}

static void test_trial() {
  Rig t;
  uint32_t now = 10000;
  Result r = t.trial.start("868.0,125,7,5", 10, now); CHECK(!r.ok); CHECK_HAS(r.error, "30..3600");
  r = t.trial.start("99,125,7,5", 60, now); CHECK(!r.ok);
  r = t.trial.start("868.0,125,7", 60, now); CHECK(!r.ok);
  r = t.trial.start("868.0,125,7,5,99", 60, now); CHECK(!r.ok); CHECK_HAS(r.error, "tx");
  CHECK(t.mesh.log.empty());
  r = t.trial.start("868.0,125,7,5,10", 90, now); CHECK(r.ok);
  CHECK_EQ(t.mesh.log.back(), "tempradio 868.0,125,7,5,2");  // 90 s -> 2 whole minutes
  CHECK(t.trial.state(now) == RadioTrial::State::Pending);
  CHECK(t.trial.remainingSeconds(now) == 122);
  CHECK(!t.trial.start("867.0,125,7,5", 60, now + 1).ok);  // already running
  CHECK_EQ(t.mesh.v["radio"], "869.618,62.5,8,8");        // nothing persisted yet
  // revert early: upstream has no cancel -> re-issue the saved values
  r = t.trial.revert(); CHECK(r.ok); CHECK_EQ(t.mesh.log.back(), "tempradio 869.618,62.5,8,8,1");
  CHECK(t.trial.state(now) == RadioTrial::State::Idle);
  CHECK(!t.trial.confirm().ok);
  // confirm persists radio and tx
  CHECK(t.trial.start("868.0,125,7,5,10", 60, now).ok);
  CHECK(t.trial.confirm().ok);
  CHECK_EQ(t.mesh.v["radio"], "868.0,125,7,5"); CHECK_EQ(t.mesh.v["tx"], "10");
  CHECK(t.trial.state(now) == RadioTrial::State::Idle);
  // no confirmation: after the window it is idle again (upstream reverted by itself)
  CHECK(t.trial.start("867.0,125,7,5", 60, now).ok);
  CHECK(t.trial.state(now + 61000) == RadioTrial::State::Pending);
  CHECK(t.trial.state(now + 62001) == RadioTrial::State::Idle);
  CHECK_EQ(t.mesh.v["radio"], "868.0,125,7,5");
  // unreadable saved radio: refuse, never start a trial that cannot be undone
  t.mesh.v.erase("radio");
  r = t.trial.start("867.0,125,7,5", 60, now + 100000); CHECK(!r.ok); CHECK_HAS(r.error, "cannot read");
  // upstream refuses: no trial state
  t.mesh.v["radio"] = "868.0,125,7,5";
  // serial grammar
  CHECK_HAS(t.line("maarse.radio.trial 867.0,125,7,5 120"), "OK - trial started");
  CHECK_HAS(t.line("maarse.radio.status"), "\"state\":\"pending\"");
  CHECK_EQ(t.line("maarse.radio.revert"), "OK");
  CHECK_EQ(t.line("maarse.radio.trial 867.0,125,7,5"), "ERR usage: maarse.radio.trial <f,bw,sf,cr[,tx]> <seconds>");
  CHECK_EQ(t.line("maarse.radio.confirm"), "ERR radio: no trial to confirm");
}

static void test_defaults_file() {
  std::ifstream f("..\\..\\firmware\\maarse_repeater\\config\\defaults.json");
  CHECK(f.good());
  std::stringstream ss; ss << f.rdbuf();
  JVal root; std::string e;
  CHECK(JsonParser::parse(ss.str(), root, &e));
  const JVal* st = root.get("settings");
  CHECK(st && st->t == JVal::Obj);
  CHECK(root.get("note") != nullptr);
  CHECK(st->get("tx") == nullptr);  // TX power must stay unset
  CHECK(st->get("flood.advert.interval") != nullptr);
  CHECK_HAS(root.get("note")->s, "UNRESOLVED");
  const Registry& reg = Registry::get();
  Rig t;
  std::vector<Change> ch;
  for (auto& kv : st->obj) {
    const Setting* s = reg.find(kv.first);
    CHECK(s != nullptr);
    std::string c, er;
    if (s) { bool ok = validateValue(*s, kv.second.s, c, er); CHECK(ok); if (!ok) printf("   %s\n", er.c_str()); }
    ch.push_back({kv.first, kv.second.s});
  }
  Result r = t.cfg.apply(ch);
  CHECK(r.ok);
  CHECK_EQ(t.mesh.v["dutycycle"], "10"); CHECK_EQ(t.mesh.v["radio"], "869.618,62.5,8,8");
  printf("  defaults.json: %d settings applied through the service\n", (int)ch.size());
}

// Stage G: exposure of the HTTP API.
static HttpRequest reqFrom(const char* ip, const char* m, const char* p, const char* pin, bool ap = false) {
  HttpRequest r = req(m, p, "", pin); r.clientIp = ip; r.viaSetupAp = ap; return r;
}
static void test_api_exposure() {
  Rig t;
  CHECK(t.cfg.set("config.pin", "4711").ok);
  // never on the open setup Wi-Fi: not even with the right PIN, not even the public schema
  CHECK_EQ(std::to_string(t.http.handle(reqFrom("192.168.4.2", "GET", "/api/config", "4711", true)).status), "403");
  CHECK_EQ(std::to_string(t.http.handle(reqFrom("192.168.4.2", "GET", "/api/schema", nullptr, true)).status), "403");
  CHECK_EQ(std::to_string(t.http.handle(reqFrom("192.168.1.10", "GET", "/api/config", "4711")).status), "200");
  // lock-out is per client: a neighbour guessing cannot lock the owner out
  for (int i = 0; i < 5; i++) t.http.handle(reqFrom("192.168.1.66", "GET", "/api/config", "bad"));
  CHECK_EQ(std::to_string(t.http.handle(reqFrom("192.168.1.66", "GET", "/api/config", "4711")).status), "429");
  CHECK_EQ(std::to_string(t.http.handle(reqFrom("192.168.1.10", "GET", "/api/config", "4711")).status), "200");
  t.hooks.now += 61000;
  CHECK_EQ(std::to_string(t.http.handle(reqFrom("192.168.1.66", "GET", "/api/config", "4711")).status), "200");
  // the table is bounded (8 clients): many different addresses never grow it, and a locked client stays locked
  for (int i = 0; i < 5; i++) t.http.handle(reqFrom("10.0.0.99", "GET", "/api/config", "bad"));
  for (int i = 0; i < 40; i++) { std::string ip = "10.1.0." + std::to_string(i); t.http.handle(reqFrom(ip.c_str(), "GET", "/api/config", "bad")); }
  CHECK_EQ(std::to_string(t.http.handle(reqFrom("10.0.0.99", "GET", "/api/config", "4711")).status), "429");
  // switch the API off entirely
  CHECK(t.cfg.set("api.enabled", "off").ok);
  CHECK_EQ(std::to_string(t.http.handle(reqFrom("192.168.1.10", "GET", "/api/config", "4711")).status), "403");
  CHECK_EQ(std::to_string(t.http.handle(reqFrom("192.168.1.10", "GET", "/api/schema", nullptr)).status), "403");
  CHECK(t.cfg.set("api.enabled", "on").ok);
  CHECK_EQ(std::to_string(t.http.handle(reqFrom("192.168.1.10", "GET", "/api/config", "4711")).status), "200");
  CHECK_EQ(t.cfg.maarseValue("api.enabled"), "on");  // default: on (LAN only)
  // portal "open network" path: an empty Wi-Fi password is valid (minLen 8 only applies to a non-empty value)
  CHECK(t.cfg.set("wifi.pwd", "").ok);
  CHECK(!t.cfg.set("wifi.pwd", "short").ok);
}

int main() {
  struct { const char* n; void (*f)(); } tests[] = {
      {"registry", test_registry}, {"validation", test_validation}, {"pairing", test_pairing},
      {"dump_and_masking", test_dump_and_masking}, {"aliases_and_target_broker", test_aliases_and_target_broker},
      {"atomic_batch", test_atomic_batch}, {"http", test_http}, {"api_exposure", test_api_exposure}, {"schema_golden", test_schema_golden},
      {"trial", test_trial}, {"defaults_file", test_defaults_file}};
  for (auto& t : tests) { int before = g_fail; printf("[%s]\n", t.n); t.f(); printf("  %s\n", g_fail == before ? "ok" : "FAILED"); }
  printf("%d checks, %d failed\n", g_checks, g_fail);
  return g_fail ? 1 : 0;
}
