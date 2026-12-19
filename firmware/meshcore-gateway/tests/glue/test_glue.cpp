// Native tests for the pure logic of the device glue (glue/PortalLogic.h, glue/Telemetry.h) and the
// generated defaults header. The Arduino parts (Portal, ObserverGlue, Glue.cpp) need hardware.
#include <cstdio>
#include <fstream>
#include <map>
#include <sstream>
#include <string>
#include <vector>

#include "../../firmware/maarse_repeater/FlashGate.h"
#include "../../firmware/maarse_repeater/config/ConfigService.h"
#include "../../firmware/maarse_repeater/glue/DefaultsData.h"
#include "../../firmware/maarse_repeater/glue/PortalLogic.h"
#include "../../firmware/maarse_repeater/glue/Telemetry.h"

using namespace maarse::glue;
using namespace maarse;

static int g_checks = 0, g_fail = 0;
#define CHECK(c) do { g_checks++; if (!(c)) { g_fail++; printf("FAIL %s:%d  %s\n", __FILE__, __LINE__, #c); } } while (0)
#define CHECK_EQ(a, b) do { g_checks++; std::string _a = (a), _b = (b); if (_a != _b) { g_fail++; printf("FAIL %s:%d\n   got:  %s\n   want: %s\n", __FILE__, __LINE__, _a.c_str(), _b.c_str()); } } while (0)
#define CHECK_HAS(h, n) do { g_checks++; std::string _h = (h); if (_h.find(n) == std::string::npos) { g_fail++; printf("FAIL %s:%d  missing '%s' in %s\n", __FILE__, __LINE__, n, _h.c_str()); } } while (0)

struct MemFS : cfg::FileStore {
  std::map<std::string, std::string> f;
  bool read(const std::string& p, std::string& o) override { auto i = f.find(p); if (i == f.end()) return false; o = i->second; return true; }
  bool write(const std::string& p, const std::string& d) override { f[p] = d; return true; }
  bool rename(const std::string& a, const std::string& b) override { auto i = f.find(a); if (i == f.end()) return false; f[b] = i->second; f.erase(a); return true; }
  bool remove(const std::string& p) override { f.erase(p); return true; }
};
struct OkMesh : cfg::MeshPrefs {
  std::map<std::string, std::string> v;
  bool cliExec(const std::string& line, std::string& reply) override {
    if (line.compare(0, 9, "set name ") == 0) v["name"] = line.substr(9);
    reply = "OK";
    return true;
  }
  bool cliGet(const std::string& k, std::string& out) override { auto i = v.find(k); if (i == v.end()) return false; out = i->second; return true; }
};

static void test_setup_code() {
  SetupCode c;
  c.renew(123456789u);
  CHECK_EQ(c.code(), "456789");
  c.renew(7u);
  CHECK_EQ(c.code(), "000007");  // leading zeros kept: six digits are always shown
  CHECK(c.check("000007", 1) == SetupCode::Verdict::Ok);
  for (int i = 0; i < 4; i++) CHECK(c.check("111111", 555555u) == SetupCode::Verdict::Wrong);
  CHECK(c.check("000007", 1) == SetupCode::Verdict::Ok);                      // success resets the counter
  for (int i = 0; i < 4; i++) CHECK(c.check("", 555555u) == SetupCode::Verdict::Wrong);
  CHECK(c.check("12345", 555555u) == SetupCode::Verdict::Renewed);            // fifth failure replaces the code
  CHECK_EQ(c.code(), "555555");
  CHECK(c.check("000007", 1) == SetupCode::Verdict::Wrong);                   // the old code is dead
  CHECK(c.check("555555", 1) == SetupCode::Verdict::Ok);
  CHECK(c.check("5555550", 1) == SetupCode::Verdict::Wrong);                  // longer string with the right prefix
  SetupCode empty;
  CHECK(empty.check("", 1) == SetupCode::Verdict::Wrong);                     // no code issued yet: nothing matches
}

static void test_click_pattern() {
  ClickPattern p(5, 4000, 700);
  uint32_t t = 1000;
  bool done = false;
  for (int i = 0; i < 5; i++) {  // five 100 ms presses, 300 ms apart
    done = p.feed(true, t); CHECK(!done);
    t += 100;
    done = p.feed(false, t);
    if (i < 4) CHECK(!done);
    t += 300;
  }
  CHECK(done);
  // too slow: five clicks spread over more than 4 s
  ClickPattern q(5, 4000, 700);
  t = 0;
  int fired = 0;
  for (int i = 0; i < 5; i++) { q.feed(true, t); t += 100; fired += q.feed(false, t); t += 1200; }
  CHECK(fired == 0);
  // a long press (upstream power-off gesture) is never a click and clears the count
  ClickPattern r(3, 4000, 700);
  t = 0;
  r.feed(true, t); t += 100; r.feed(false, t); t += 100;
  r.feed(true, t); t += 100; r.feed(false, t); t += 100;
  r.feed(true, t); t += 1500; CHECK(!r.feed(false, t)); t += 100;  // long press: no trigger, resets
  r.feed(true, t); t += 100; CHECK(!r.feed(false, t)); t += 100;   // only one click after the reset
  // contact bounce (<20 ms) is ignored
  ClickPattern b(2, 4000, 700);
  t = 0;
  b.feed(true, t); t += 5; b.feed(false, t); t += 5;
  b.feed(true, t); t += 5; CHECK(!b.feed(false, t));
}

static void test_window() {
  PortalWindow w(1000, 5000);
  CHECK(!w.isOpen());
  w.open(100);
  CHECK(w.isOpen() && !w.expired(900));
  w.touch(900);
  CHECK(!w.expired(1800));
  CHECK(w.expired(1900) && !w.isOpen());  // idle for 1000 ms
  w.open(0);
  for (uint32_t t = 500; t < 4800; t += 500) { w.touch(t); CHECK(!w.expired(t)); }
  CHECK(w.expired(5000));                  // hard limit even with activity
  w.open(0xFFFFFF00u);                      // millis() wrap
  CHECK(!w.expired(0x00000010u));
}

static void test_html_and_url() {
  CHECK_EQ(htmlEscape("<a href=\"x\">&'"), "&lt;a href=&quot;x&quot;&gt;&amp;&#39;");
  CHECK_EQ(htmlEscape(std::string("a\x01" "b")), "ab");
  CHECK_EQ(urlHost("wss://mqtt.meshview.dk:443/mqtt"), "mqtt.meshview.dk");
  CHECK_EQ(urlHost("mqtt.example.org/x"), "mqtt.example.org");
  CHECK_EQ(urlHost("ws://[::1]"), "[");  // IPv6 literals are not supported by the form shortcut; the audience field exists for that
}

static std::map<std::string, std::string> form(std::initializer_list<std::pair<const std::string, std::string>> l) { return std::map<std::string, std::string>(l); }

static void test_portal_changes() {
  CHECK(portalChanges(form({})).empty());
  CHECK(portalChanges(form({{"ssid", " "}, {"password", "x"}, {"broker", ""}})).empty());  // blank = keep, password alone does nothing
  auto c = portalChanges(form({{"ssid", " Home "}, {"password", "pass word1"}, {"pairing", "MP1;h;1;s;p"}, {"name", "R1"}, {"iata", "cph"},
                               {"owner", "AB"}, {"broker", "wss://mqtt.meshview.dk:443/mqtt"}, {"pin", "4711"}}));
  std::map<std::string, std::string> m;
  for (auto& ch : c) m[ch.key] = ch.value;
  CHECK_EQ(m["wifi.ssid"], "Home");
  CHECK_EQ(m["wifi.pwd"], "pass word1");  // not trimmed
  CHECK_EQ(m["tunnel.pair"], "MP1;h;1;s;p");
  CHECK_EQ(m["mqtt1.preset"], "custom");
  CHECK_EQ(m["mqtt1.audience"], "mqtt.meshview.dk");
  CHECK_EQ(m["config.pin"], "4711");
  auto o = portalChanges(form({{"ssid", "Open"}, {"password", "ignored"}, {"open", "on"}}));
  CHECK(o.size() == 2 && o[1].key == "wifi.pwd" && o[1].value.empty());
  auto n = portalChanges(form({{"broker", "none"}}));
  CHECK(n.size() == 1 && n[0].key == "mqtt1.preset" && n[0].value == "none");
  auto a = portalChanges(form({{"broker", "wss://b.example:443/mqtt"}, {"audience", "custom.aud"}}));
  CHECK(a.size() == 3 && a[2].value == "custom.aud");
}

// The whole portal path against the real registry and service: form -> changes -> validated batch ->
// observer config the publisher would receive. This is the target broker of DECISION.md.
static void test_portal_to_config() {
  MemFS fs; OkMesh mesh;
  cfg::ConfigService svc(fs, mesh);
  auto c = portalChanges(form({{"ssid", "Home"}, {"password", "correct-horse"}, {"name", "Hilltop"}, {"iata", "cph"},
                               {"owner", "0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF"},
                               {"broker", "wss://mqtt.meshview.dk:443/mqtt"}, {"pin", "4711"}}));
  cfg::Result r = svc.apply(c);
  CHECK(r.ok);
  CHECK(!r.needsReboot);  // Wi-Fi/tunnel/MQTT reload at runtime
  CHECK_EQ(svc.maarseValue("wifi.ssid"), "Home");
  CHECK_EQ(mesh.v["name"], "Hilltop");
  obs::ObserverConfig oc = svc.observerConfig();
  CHECK_EQ(oc.slots[0].preset, "custom");
  CHECK(oc.slots[0].enabled());
  CHECK_EQ(oc.slots[0].server, "wss://mqtt.meshview.dk:443/mqtt");
  CHECK_EQ(oc.slots[0].audience, "mqtt.meshview.dk");
  CHECK_EQ(oc.iata, "CPH");
  CHECK(oc.slots[0].auth() == obs::SlotAuth::Jwt);
  // a bad field changes nothing (atomic)
  cfg::Result bad = svc.apply(portalChanges(form({{"ssid", "Other"}, {"iata", "1"}})));
  CHECK(!bad.ok);
  CHECK_EQ(svc.maarseValue("wifi.ssid"), "Home");
  // default: no broker configured, so the publisher is never created
  MemFS fs2; OkMesh mesh2;
  cfg::ConfigService blank(fs2, mesh2);
  obs::ObserverConfig none = blank.observerConfig();
  bool any = false;
  for (int i = 0; i < obs::kMaxSlots; i++) any = any || none.slots[i].enabled();
  CHECK(!any);
  CHECK_EQ(blank.maarseValue("portal.autostart"), "on");
}

static void test_telemetry() {
  Telemetry t;
  t.uptimeS = 61; t.heapFree = 150000; t.heapMinFree = 120000; t.heapMaxAlloc = 90000;
  t.loopStackFree = 2048; t.netStackFree = 4096; t.loopMaxGapMs = 35; t.loopMaxGapWindowMs = 12;
  t.rxDroppedTap = 3; t.observerDropped = 7;
  const std::string j = telemetryJson(t);
  CHECK_HAS(j, "\"heap_min_free\":120000");
  CHECK_HAS(j, "\"loop_stack_free\":2048");
  CHECK_HAS(j, "\"net_stack_free\":4096");
  CHECK_HAS(j, "\"loop_max_gap_ms\":35");
  CHECK_HAS(j, "\"rx_dropped_tap\":3");
  CHECK_HAS(j, "\"observer_dropped\":7");
  const std::string l = telemetryLine(t);
  CHECK_HAS(l, "heap=150000 min=120000 maxblk=90000 psram=0");
  CHECK_HAS(l, "gap=12ms/35ms");
  CHECK(l.size() < 260);

  LoopGapTracker g;
  g.tick(100); g.tick(110); g.tick(160); g.tick(165);
  CHECK(g.maxSinceBoot() == 50 && g.maxWindow() == 50);
  g.resetWindow();
  g.tick(170);
  CHECK(g.maxSinceBoot() == 50 && g.maxWindow() == 5);
  LoopGapTracker w;
  w.tick(0xFFFFFFF0u); w.tick(0x00000010u);  // wrap: gap is 32 ms, not 4 billion
  CHECK(w.maxSinceBoot() == 32);

  IntervalTimer it(60000);
  CHECK(!it.due(1000));       // first call arms
  CHECK(!it.due(60999));
  CHECK(it.due(61000));
  CHECK(!it.due(61001));
  CHECK(it.due(121000));
}

static void test_defaults_header_matches_json() {
  std::ifstream f("..\\..\\firmware\\maarse_repeater\\config\\defaults.json", std::ios::binary);
  std::stringstream ss;
  ss << f.rdbuf();
  std::string json = ss.str();
  while (!json.empty() && (json.back() == '\n' || json.back() == '\r')) json.pop_back();
  std::string embedded = kDefaultsJson;
  std::string a, b;
  for (char c : json) if (c != '\r') a += c;
  for (char c : embedded) if (c != '\r') b += c;
  CHECK(!a.empty());
  CHECK(a == b);  // regenerate with glue/tools/gen_defaults_header.py
}

// Stage G: scheduling rules that keep flash work and injected traffic away from the mesh loop.
static void test_flash_gate() {
  BusyTracker b;  // quiet = no TX/RX/channel activity for the hold time
  CHECK(b.quietFor(100, 250));  // nothing ever seen
  b.sample(false, 100); CHECK(b.quietFor(100, 250));
  b.sample(true, 1000);
  CHECK(!b.quietFor(1100, 250)); CHECK(!b.quietFor(1249, 250)); CHECK(b.quietFor(1250, 250));
  b.sample(true, 1200); CHECK(!b.quietFor(1250, 250));
  b.sample(true, 0xFFFFFF00u);
  CHECK(!b.quietFor(0xFFFFFFF0u, 250)); CHECK(b.quietFor(0x00000040u, 250));  // millis() wraps after 49 days

  // injects leave a quarter of the 32-slot pool to received and forwarded traffic and a short TX queue
  CHECK(injectAdmitted(0, 32)); CHECK(injectAdmitted(6, 20)); CHECK(!injectAdmitted(7, 20));
  CHECK(injectAdmitted(0, 9)); CHECK(!injectAdmitted(0, 8)); CHECK(!injectAdmitted(0, 0));
  CHECK(kPoolReserve * 4 == 32);

  FlashJobGate g;  // config saves: quiet radio, or after the maximum wait; one at a time
  CHECK(g.mayRun(5000, 5000, true));            // quiet: now
  CHECK(!g.mayRun(5000, 5000, false));          // busy: wait
  CHECK(!g.mayRun(7999, 5000, false));          // still within the deferral
  CHECK(g.mayRun(8000, 5000, false));           // deferred long enough: run anyway
  g.noteRun(8000);
  CHECK(!g.mayRun(8500, 8400, true));           // rate limit: not twice within a second
  CHECK(g.mayRun(9000, 8400, true));
  CHECK(!g.mayRun(8999, 1000, false));          // the rate limit also holds for an overdue job

  FlashActivity a;
  CHECK(!a.recent(100, 80));
  a.note(1000); CHECK(a.recent(1050, 80)); CHECK(!a.recent(1080, 80));
}

int main() {
  test_setup_code();
  test_click_pattern();
  test_window();
  test_html_and_url();
  test_portal_changes();
  test_portal_to_config();
  test_telemetry();
  test_defaults_header_matches_json();
  test_flash_gate();
  printf("%d checks, %d failed\n", g_checks, g_fail);
  return g_fail ? 1 : 0;
}
