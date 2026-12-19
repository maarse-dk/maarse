#include "Glue.h"

#include <WiFi.h>
#include <esp_ota_ops.h>
#include <stdarg.h>

#include "../config/ConfigService.h"
#include "../config/Frontends.h"
#include "../net/NetTask.h"
#include "DefaultsData.h"
#include "GlueInternal.h"
#include "MainThreadCall.h"
#include "ObserverGlue.h"
#include "OtaGlue.h"
#include "Portal.h"
#include "SpiffsStore.h"
#include "Telemetry.h"
#include "target.h"

namespace maarse {
namespace glue {

namespace {

constexpr const char* kCaPath = "/maarse_ca.pem";   // authority certificate handed out at pairing
constexpr uint32_t kTelemetryEveryMs = 60000;

// ------------------------------------------------------------------ MeshPrefs: the upstream CLI
class MeshCli : public cfg::MeshPrefs {
public:
  explicit MeshCli(MaarseMesh& m) : _m(m) {}
  bool cliExec(const std::string& line, std::string& reply) override {
    char cmd[200];
    if (line.size() >= sizeof cmd) return false;
    memcpy(cmd, line.c_str(), line.size() + 1);
    char r[160];
    r[0] = 0;
    _m.handleCommand(0, cmd, r);  // sender_timestamp 0 = local console, same as the serial CLI
    reply = r;
    return true;
  }
  bool cliGet(const std::string& key, std::string& value) override {
    std::string rep;
    if (!cliExec("get " + key, rep) || rep.compare(0, 2, "> ") != 0) return false;
    value = rep.substr(2);
    if (!value.empty() && value.back() == '%') value.pop_back();  // "get dutycycle" prints "10%"
    return true;
  }

private:
  MaarseMesh& _m;
};

class Hooks;

struct Ctx {
  MaarseMesh& mesh;
  SpiffsStore store;
  MeshCli meshCli;
  cfg::ConfigService config;
  cfg::RadioTrial trial;
  cfg::SerialFront serial;
  MainThreadCall main;
  LoopGapTracker gap;
  IntervalTimer teleTimer{kTelemetryEveryMs};
  uint32_t netSig = 0, obsSig = 0;
  std::string originName;
  uint32_t rebootAt = 0;
  bool rebootPending = false;
  uint32_t screenAt = 0;
  uint32_t lastBoot = 0;
  uint32_t battAt = 0, battMv = 0;
  Hooks* hooks = nullptr;
  cfg::HttpApi* api = nullptr;
  explicit Ctx(MaarseMesh& m)
      : mesh(m), meshCli(m), config(store, meshCli), trial(config, meshCli), serial(config, trial) {}
};

Ctx* g = nullptr;
net::NetSettings g_net;  // BSS (4.4 KB): built on demand, never on a task stack

uint32_t fnv(uint32_t h, const std::string& s) {
  for (unsigned char c : s) { h ^= c; h *= 16777619u; }
  h ^= 0xff; h *= 16777619u;
  return h;
}

bool startsWith(const std::string& s, const char* p) { return s.compare(0, strlen(p), p) == 0; }

// Signature of the settings one consumer reads. A change in it is what triggers a hot reload.
uint32_t signature(bool network) {
  uint32_t h = 2166136261u;
  for (const cfg::Setting& s : cfg::Registry::get().all()) {
    if (s.store != cfg::Store::Maarse || s.virt) continue;
    const bool isNet = startsWith(s.key, "wifi.") || startsWith(s.key, "tunnel.") || startsWith(s.key, "ntp.") ||
                       s.key == "server_may_set_radio";
    const bool isObs = startsWith(s.key, "mqtt");
    if (network ? !isNet : !isObs) continue;
    h = fnv(h, s.key);
    h = fnv(h, g->config.maarseValue(s.key));
  }
  if (network) {
    std::string pem;
    if (g->store.read(kCaPath, pem)) h = fnv(h, pem);
  } else {
    h = fnv(h, g->mesh.getNodePrefs()->node_name);
  }
  return h;
}

void buildNetSettings(net::NetSettings& s) {
  cfg::ConfigService& c = g->config;
  s.clear();
  auto put = [](char* dst, size_t cap, const std::string& v) { strlcpy(dst, v.c_str(), cap); };
  put(s.ssid, sizeof s.ssid, c.maarseValue("wifi.ssid"));
  put(s.password, sizeof s.password, c.maarseValue("wifi.pwd"));
  put(s.hostname, sizeof s.hostname, c.maarseValue("wifi.hostname"));
  put(s.ntp, sizeof s.ntp, c.maarseValue("ntp.server"));
  if (c.maarseValue("tunnel.enabled") == "on") {
    put(s.host, sizeof s.host, c.maarseValue("tunnel.host"));
    const std::string port = c.maarseValue("tunnel.port");
    if (!port.empty()) s.port = (uint16_t)atoi(port.c_str());
    put(s.token, sizeof s.token, c.maarseValue("tunnel.token"));
    if (!s.pairing()) {
      std::string pem;
      if (g->store.read(kCaPath, pem) && pem.size() < sizeof s.ca) put(s.ca, sizeof s.ca, pem);
    }
  }
  // 0 = answer OK and ignore SET_RADIO/SET_TX_POWER from the server (default). "on" selects Apply, which
  // the device does not implement yet (NetTask answers ERROR/NO_CALLBACK): no radio change by the server.
  s.radioPolicy = c.maarseValue("server_may_set_radio") == "on" ? 2 : 0;
}

obs::ObserverConfig buildObserverConfig() {
  obs::ObserverConfig oc = g->config.observerConfig();
  if (oc.origin.empty()) oc.origin = g->mesh.getNodePrefs()->node_name;
  return oc;
}

// Hot reload: applies what changed since the last call. Main loop task only.
void reloadIfChanged() {
  const uint32_t ns = signature(true);
  if (ns != g->netSig) {
    g->netSig = ns;
    buildNetSettings(g_net);
    net::NetTask::instance().applySettings(g_net);
    Serial.println("[glue] network settings reloaded");
  }
  const uint32_t os = signature(false);
  if (os != g->obsSig) {
    g->obsSig = os;
    ObserverGlue::instance().requestReconfigure(buildObserverConfig());
    Serial.println("[glue] MQTT settings reloaded");
  }
  otaSetAllow(g->config.maarseValue("ota.allow_remote"));  // cheap: picked up by NetTask on its next pass
}

// ------------------------------------------------------------------ telemetry and status

Telemetry collect() {
  Telemetry t;
  t.uptimeS = millis() / 1000;
  t.heapFree = ESP.getFreeHeap();
  t.heapMinFree = ESP.getMinFreeHeap();
  t.heapMaxAlloc = ESP.getMaxAllocHeap();
  t.psramFree = ESP.getFreePsram();
  t.loopStackFree = uxTaskGetStackHighWaterMark(nullptr);  // main loop task (all callers run there)
  const net::NetStatus ns = net::NetTask::instance().status();
  t.netStackFree = ns.stackFreeMin;
  t.loopMaxGapMs = g->gap.maxSinceBoot();
  t.loopMaxGapWindowMs = g->gap.maxWindow();
  t.rxDroppedTap = g->mesh.rxTap().dropped();
  t.txDroppedTap = g->mesh.txTap().dropped();
  t.injectDropped = g->mesh.injectDropped();
  t.injectBad = g->mesh.injectBad();
  t.injectPoolWait = g->mesh.injectPoolWait();
  t.rxDroppedOffline = ns.rxDroppedOffline;
  const ObserverSnapshot os = ObserverGlue::instance().snapshot();
  t.observerDropped = os.dropped;
  t.observerPublished = os.published;
  esp_ota_img_states_t st;
  const esp_partition_t* run = esp_ota_get_running_partition();
  if (run && esp_ota_get_state_partition(run, &st) == ESP_OK) t.otaState = st == ESP_OTA_IMG_UNDEFINED ? 254 : (uint8_t)st;
  else t.otaState = 255;  // not available (no otadata state for this slot)
  return t;
}

const char* wifiText(net::WifiState s) {
  switch (s) {
    case net::WifiState::Unconfigured: return "off";
    case net::WifiState::Connecting: return "connecting";
    case net::WifiState::Online: return "online";
    default: return "retry";
  }
}
const char* tunnelText(net::TunnelState s) {
  switch (s) {
    case net::TunnelState::Off: return "off";
    case net::TunnelState::WaitWifi: return "wait-wifi";
    case net::TunnelState::Connecting: return "connecting";
    case net::TunnelState::Up: return "up";
    case net::TunnelState::Backoff: return "retry";
    default: return "pairing";
  }
}
const char* slotText(uint8_t s) {
  static const char* const n[] = {"off", "wait-clock", "retry", "opening", "handshake", "connected"};
  return s < 6 ? n[s] : "?";
}

// Cached by loopTick() (loop task only touches the ADC); any task may read it.
uint32_t batteryMv() { return g ? g->battMv : 0; }

std::string statusJson() {
  const net::NetStatus ns = net::NetTask::instance().status();
  const ObserverSnapshot os = ObserverGlue::instance().snapshot();
  NodePrefs* p = g->mesh.getNodePrefs();
  char id[PUB_KEY_SIZE * 2 + 1];
  for (int i = 0; i < PUB_KEY_SIZE; i++) snprintf(id + 2 * i, 3, "%02X", g->mesh.self_id.pub_key[i]);

  obs::JsonObj jn;
  jn.str("wifi", wifiText(ns.wifi));
  if (ns.wifi == net::WifiState::Online) jn.str("ip", WiFi.localIP().toString().c_str()).inum("rssi", WiFi.RSSI());
  jn.str("tunnel", tunnelText(ns.tunnel)).num("tunnel_problem", (uint8_t)ns.problem)
      .boolean("clock_synced", ns.clockSynced).boolean("tls_dates_checked", ns.tlsDatesChecked)
      .num("rx_to_server", ns.rxToServer).num("inject_accepted", ns.injectAccepted).num("inject_busy", ns.injectBusy)
      .boolean("portal_open", Portal::instance().active());

  std::string slots = "[";
  for (int i = 0; i < obs::kMaxSlots; i++) { if (i) slots += ","; slots += std::string("\"") + slotText(os.slotState[i]) + "\""; }
  slots += "]";
  obs::JsonObj mq;
  mq.boolean("active", os.active).raw("slots", slots).num("published", os.published).num("dropped", os.dropped)
      .num("failures", os.failures).num("queued", os.queued).num("skipped_unsynced", os.skippedUnsynced);

  return obs::JsonObj()
      .str("name", p->node_name).str("role", "repeater").str("id", id)
      .str("firmware", FIRMWARE_VERSION).str("build", FIRMWARE_BUILD_DATE).str("board", board.getManufacturerName())
      .num("uptime_s", millis() / 1000).num("battery_mv", batteryMv())
      .inum("noise_floor", radio_driver.getNoiseFloor()).num("queue", g->mesh.queueLen())
      .num("tx_air_s", g->mesh.getTotalAirTime() / 1000).num("rx_air_s", g->mesh.getReceiveAirTime() / 1000)
      .raw("ota", otaStatusJson())
      .raw("net", jn.finish()).raw("mqtt", mq.finish())
      .raw("telemetry", telemetryJson(collect()))
      .finish();
}

class Hooks : public cfg::DeviceHooks {
public:
  uint32_t nowMs() override { return millis(); }
  std::string statusJson() override { return glue::statusJson(); }
  std::string defaultsJson() override { return kDefaultsJson; }
  void requestReboot() override {
    g->rebootPending = true;
    g->rebootAt = millis() + 800;  // let the HTTP reply leave first
  }
};

// ------------------------------------------------------------------ pairing result (NetTask -> main loop)

void onPaired(const char* token, const char* pem, void*) {
  const std::string t = token, p = pem;
  g->main.post([t, p] {
    if (!g->store.write(kCaPath, p)) { Serial.println("[glue] could not store the server authority certificate"); return; }
    const cfg::Result r = g->config.set("tunnel.token", t);
    if (!r.ok) Serial.printf("[glue] pairing result not stored: %s\n", r.error.c_str());
    else Serial.println("[glue] pairing stored");
    reloadIfChanged();
  }, /*writesFlash=*/true);
}

void netTick(uint32_t now, void*) {
  Portal::instance().tick(now);
  ObserverGlue::instance().tick(now);
  otaNetTick(now);
}

void printReply(const std::string& r) {
  Serial.print("  -> ");
  Serial.println(r.c_str());
}

}  // namespace

// ------------------------------------------------------------------ public API

uint32_t cachedBatteryMv() { return batteryMv(); }

ApplyOutcome applyChanges(const std::vector<cfg::Change>& changes) {
  ApplyOutcome out;
  if (!g) { out.message = "not ready"; return out; }
  const bool ran = g->main.run([&] {
    const cfg::Result r = g->config.apply(changes);
    out.ok = r.ok;
    out.message = r.ok ? "OK" : r.error;
    reloadIfChanged();
  }, 9000, /*writesFlash=*/true);  // held until the radio is quiet (at most about 3 s), see FlashJobGate
  if (!ran) out.message = "repeater busy, try again";
  return out;
}

cfg::HttpResponse handleHttp(const cfg::HttpRequest& req) {
  cfg::HttpResponse resp;
  if (!g) { resp.status = 503; resp.body = "{\"ok\":false,\"error\":\"not ready\"}"; return resp; }
  // Only requests that can write flash are held for a quiet radio; reads (status, schema, dump) run at once.
  const bool writes = req.method != "GET";
  const bool ran = g->main.run([&] {
    resp = g->api->handle(req);
    reloadIfChanged();
  }, writes ? 9000 : 3000, writes);
  if (!ran) { resp.status = 503; resp.body = "{\"ok\":false,\"error\":\"repeater busy, try again\"}"; }
  return resp;
}

void begin(MaarseMesh& mesh) {
  g = new Ctx(mesh);
  g->hooks = new Hooks();
  g->api = new cfg::HttpApi(g->config, g->trial, *g->hooks);
  SpiffsStore::recoverTmp(cfg::kConfigPath, cfg::kConfigTmpPath);
  std::string err;
  if (!g->config.load(&err)) Serial.printf("[glue] %s (defaults are used)\n", err.c_str());

  net::NetTask& nt = net::NetTask::instance();
  buildNetSettings(g_net);
  g->netSig = signature(true);
  g->obsSig = signature(false);
  ObserverGlue::instance().begin(mesh, nt, buildObserverConfig());
  nt.setPairedCallback(&onPaired, nullptr);
  nt.setTickHook(&netTick, nullptr);
  const bool openPortal = !g_net.wifiConfigured() && g->config.maarseValue("portal.autostart") == "on";
  Portal::instance().begin(nt, openPortal);
  otaBegin(mesh, nt);
  otaSetAllow(g->config.maarseValue("ota.allow_remote"));
  const bool netOk = nt.begin(mesh, &g_net);
  if (!netOk) Serial.println("[glue] could not start the network task");
  otaInitDone(netOk);  // radio + filesystem + mesh began (setup would have halted otherwise) and the net task runs
  Serial.printf("[glue] ready: wifi %s, tunnel %s, mqtt %s\n", g_net.wifiConfigured() ? "configured" : "off",
                g_net.tunnelConfigured() ? "configured" : "off", anySlotEnabled(g->config.observerConfig()) ? "configured" : "off");
}

bool serialLine(const char* line) {
  if (!g) return false;
  std::string l = line;
  while (!l.empty() && (unsigned char)l.back() <= ' ') l.pop_back();
  size_t a = 0;
  while (a < l.size() && (unsigned char)l[a] <= ' ') a++;
  l = l.substr(a);
  if (l.empty()) return false;

  if (l == "maarse.status") { printReply(statusJson()); return true; }
  if (l.compare(0, 10, "maarse.ota") == 0) {
    std::string arg = l.substr(10);
    while (!arg.empty() && arg[0] == ' ') arg.erase(0, 1);
    if (arg.compare(0, 5, "allow") == 0) {
      std::string v = arg.substr(5);
      while (!v.empty() && v[0] == ' ') v.erase(0, 1);
      if (v == "on") v = "paired";  // on = only the server this radio is paired with
      if (v != "off" && v != "paired" && v != "any") { printReply("usage: maarse.ota allow on|off|paired|any"); return true; }
      const cfg::Result r = g->config.set("ota.allow_remote", v);
      printReply(r.ok ? "OK - remote update " + v : r.error);
      reloadIfChanged();
    } else {
      printReply(otaCommand(arg));
    }
    return true;
  }
  if (l.compare(0, 13, "maarse.portal") == 0) {
    std::string arg = l.substr(13);
    while (!arg.empty() && arg[0] == ' ') arg.erase(0, 1);
    if (arg == "open") { Portal::instance().requestOpen(); printReply("OK - portal opening, code is shown on the display and here"); }
    else if (arg == "close") { Portal::instance().requestClose(); printReply("OK"); }
    else printReply(Portal::instance().active() ? std::string("open, code ") + Portal::instance().code() : "closed");
    return true;
  }
  std::string reply;
  if (!g->serial.handle(l, millis(), reply)) return false;
  printReply(reply);
  reloadIfChanged();
  return true;
}

void loopTick() {
  if (!g) return;
  const uint32_t now = millis();
  g->gap.tick(now);
  g->main.pump(g->mesh.flashWindowOpen(now, 250));
  if (now - g->battAt >= 30000 || g->battAt == 0) {  // the only reader of the battery ADC (it toggles a pin and waits 10 ms)
    g->battAt = now ? now : 1;
    g->battMv = board.getBattMilliVolts();
  }
  if (g->rebootPending && (int32_t)(now - g->rebootAt) >= 0) {
    Serial.println("[glue] rebooting");
    Serial.flush();
    ESP.restart();
  }
  otaLoop(now);
  if (g->teleTimer.due(now)) {
    const std::string line = telemetryLine(collect());
    // G: a USB host that stopped reading must not hold the loop for the HWCDC write timeout (about 100 ms).
    if (Serial.availableForWrite() >= (int)line.size() + 2) Serial.println(line.c_str());
    g->gap.resetWindow();
  }
}

#ifdef DISPLAY_CLASS
bool drawSetupScreen(DisplayDriver& d) {
  Portal& p = Portal::instance();
  if (!p.active()) return false;
  const uint32_t now = millis();
  if (g && now - g->screenAt < 500 && d.isOn()) return true;
  if (g) g->screenAt = now;
  if (!d.isOn()) d.turnOn();
  d.startFrame();
  d.setTextSize(1);
  d.setColor(UIColor::primary_txt);
  d.setCursor(0, 0);
  d.print("Maarse repeater setup");
  d.setCursor(0, 14);
  d.print("Wi-Fi: maarse-gate");
  d.setCursor(0, 24);
  d.print("http://192.168.4.1");
  d.setCursor(0, 38);
  char b[24];
  snprintf(b, sizeof b, "Code: %s", p.code());
  d.print(b);
  d.endFrame();
  return true;
}
#endif

}  // namespace glue
}  // namespace maarse
