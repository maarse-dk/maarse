#include "Portal.h"

#include <esp_random.h>

#include "GlueInternal.h"

#ifndef USER_BTN_PRESSED
#define USER_BTN_PRESSED LOW
#endif

namespace maarse {
namespace glue {

namespace {
constexpr char kSsid[] = "maarse-gate";
const IPAddress kApIp(192, 168, 4, 1);

const char kPage[] PROGMEM = R"HTML(<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1"><title>Må:rse repeater setup</title>
<style>body{font:16px system-ui;max-width:34em;margin:2em auto;padding:0 1em;color:#17241e}label{display:block;margin:.8em 0}input,select{font:inherit;box-sizing:border-box;width:100%;padding:.5em}button{font:inherit;padding:.5em .8em;margin:.4em 0}summary{cursor:pointer}small{display:block;margin:.4em 0}#result{font-weight:600}</style></head><body>
<h1>Må:rse repeater</h1><p id="result" role="status"></p>
<form id="f">
<label>Repeater name <input name="name" maxlength="31" autocomplete="off"></label>
<h2>Wi-Fi</h2>
<label>Nearby networks <select id="networks"><option value="">Scanning...</option></select></label>
<button id="scan" type="button">Scan again</button>
<label>Network name (SSID) <input id="ssid" name="ssid" maxlength="32" autocomplete="off"></label>
<label>Wi-Fi password <input name="password" type="password" maxlength="63" autocomplete="off"></label>
<label><input name="open" type="checkbox" value="on" style="width:auto"> Open network (no password)</label>
<small>Use a 2.4 GHz network. Leave a field empty to keep what is stored.</small>
<h2>Må:rse server</h2>
<label>Pairing code <input name="pairing" maxlength="120" autocomplete="off" spellcheck="false" placeholder="MP1;host;port;secret;pin"></label>
<small>From the server dashboard (Connections, Pair a radio). It works once, for ten minutes.</small>
<h2>MQTT observer</h2>
<small>Off until you enter a broker. Needs Wi-Fi and the internet.</small>
<label>Broker URL <input name="broker" maxlength="200" autocomplete="off" placeholder="wss://mqtt.example.org:443/mqtt (or none)"></label>
<label>Audience (default: broker host name) <input name="audience" maxlength="128" autocomplete="off"></label>
<label>IATA airport code <input name="iata" maxlength="4" autocomplete="off"></label>
<label>Owner public key (64 hex characters) <input name="owner" maxlength="64" autocomplete="off" spellcheck="false"></label>
<h2>Settings API</h2>
<label>API PIN (4 to 32 characters) <input name="pin" type="password" maxlength="32" autocomplete="off"></label>
<small>Needed by the app and the web API on your own network (never on this setup Wi-Fi). Without a PIN the API stays locked. The PIN is sent as plain text over HTTP, so anyone who can listen on that network can read it.</small>
<label>Setup code from the repeater display <input name="code" required inputmode="numeric" pattern="[0-9]{6}" maxlength="6" autocomplete="off"></label>
<button>Save</button></form>
<script>
const list=document.getElementById('networks'),ssid=document.getElementById('ssid'),res=document.getElementById('result');let timer;
async function networks(){clearTimeout(timer);try{const r=await fetch('/networks',{cache:'no-store'});if(r.status===202){timer=setTimeout(networks,750);return}
if(!r.ok)throw Error();list.innerHTML=await r.text()}catch{list.textContent='';list.add(new Option('Scan unavailable. Enter the name manually.',''))}}
list.onchange=()=>{if(list.value)ssid.value=list.value};
document.getElementById('scan').onclick=async()=>{list.textContent='';list.add(new Option('Scanning...',''));try{await fetch('/scan',{method:'POST'})}finally{networks()}};
document.getElementById('f').onsubmit=async e=>{e.preventDefault();res.textContent='Saving...';
try{const r=await fetch('/save',{method:'POST',body:new URLSearchParams(new FormData(e.target))});res.textContent=await r.text()}catch{res.textContent='Could not reach the repeater.'}};
networks();
</script></body></html>)HTML";

// Appends HTML-escaped text to a String.
void appendHtml(String& out, const String& in) { out += htmlEscape(in.c_str()).c_str(); }
}  // namespace

// The single portal.
Portal& Portal::instance() {
  static Portal p;
  return p;
}

// Keeps the network task and whether to open the portal on the first tick.
void Portal::begin(net::NetTask& net, bool openAtBoot) {
  _net = &net;
  _bootOpen = openAtBoot;
}

// Registers the page, scan, save and fallback handlers; the fallback serves /api/ and the captive
// redirect.
void Portal::routes() {
  _routesDone = true;
  _http.on("/", HTTP_GET, [this] {
    if (!fromPortal()) return;
    _http.sendHeader("Cache-Control", "no-store");
    _http.send_P(200, "text/html; charset=utf-8", kPage);
  });
  _http.on("/networks", HTTP_GET, [this] { if (fromPortal()) networks(); });
  _http.on("/scan", HTTP_POST, [this] {
    if (!fromPortal()) return;
    scan();
    _http.send(202, "text/plain", "Scanning");
  });
  _http.on("/save", HTTP_POST, [this] { if (fromPortal()) save(); });
  _http.onNotFound([this] {
    if (_http.uri().startsWith("/api/")) { api(); return; }
    if (_active.load() && _http.client().localIP() == kApIp) {  // captive portal redirect
      _http.sendHeader("Location", "http://192.168.4.1/");
      _http.send(302, "text/plain", "Repeater setup");
      return;
    }
    _http.send(404, "text/plain", "Not found");
  });
  static const char* hdrs[] = {"Origin", "X-Config-Pin", "Authorization"};
  _http.collectHeaders(hdrs, 3);
}

// True for a request on the setup access point while it is open; otherwise answers 403.
bool Portal::fromPortal() {
  if (_active.load() && _http.client().localIP() == kApIp) return true;
  _http.send(403, "text/plain", "Setup is only available on the repeater Wi-Fi (maarse-gate) while it is open.");
  return false;
}

// Starts an asynchronous Wi-Fi scan unless one is running.
void Portal::scan() {
  if (WiFi.scanComplete() == WIFI_SCAN_RUNNING) return;
  WiFi.scanDelete();
  WiFi.scanNetworks(true, false);
}

// Serves the scan result as escaped HTML options, up to 24 networks; 202 while scanning.
void Portal::networks() {
  const int count = WiFi.scanComplete();
  _http.sendHeader("Cache-Control", "no-store");
  if (count == WIFI_SCAN_RUNNING) { _http.send(202, "text/plain", "Scanning"); return; }
  String options = F("<option value=\"\">Choose a network or enter its name</option>");
  for (int i = 0; i < count && i < 24; ++i) {
    const String name = WiFi.SSID(i);
    if (name.isEmpty()) continue;
    bool seen = false;
    for (int j = 0; j < i; ++j) if (WiFi.SSID(j) == name) { seen = true; break; }
    if (seen) continue;
    options += F("<option value=\"");
    appendHtml(options, name);
    options += F("\">");
    appendHtml(options, name);
    options += F(" (");
    options += WiFi.RSSI(i);
    options += F(" dBm)");
    if (WiFi.encryptionType(i) != WIFI_AUTH_OPEN) options += F(" - secured");
    options += F("</option>");
  }
  _http.send(200, "text/html; charset=utf-8", options);
}

// Handles the setup form: checks origin, rate and setup code, then applies the filled fields as one
// batch.
void Portal::save() {
  const String origin = _http.header("Origin");
  const uint32_t now = millis();
  if (!origin.isEmpty() && origin != "http://192.168.4.1") {
    _http.send(403, "text/plain", "Open http://192.168.4.1/ to configure the repeater.");
    return;
  }
  if (_posted && now - _lastPost < 350) { _http.send(429, "text/plain", "Wait a moment and try again."); return; }
  _posted = true;
  _lastPost = now;
  switch (_code.check(_http.arg("code").c_str(), esp_random())) {
    case SetupCode::Verdict::Renewed:
      strlcpy(_codeText, _code.code().c_str(), sizeof _codeText);
      Serial.printf("[setup] Too many wrong codes; new setup code %s\n", _codeText);
      _http.send(403, "text/plain", "Too many wrong codes. Read the new setup code from the repeater display.");
      return;
    case SetupCode::Verdict::Wrong:
      _http.send(403, "text/plain", "Incorrect setup code. Press the button to wake the display.");
      return;
    case SetupCode::Verdict::Ok: break;
  }
  std::map<std::string, std::string> form;
  static const char* const kFields[] = {"name", "ssid", "password", "open", "pairing", "broker", "audience", "iata", "owner", "pin"};
  for (const char* f : kFields) if (_http.hasArg(f)) form[f] = _http.arg(f).c_str();
  const std::vector<cfg::Change> changes = portalChanges(form);
  if (changes.empty()) { _http.send(200, "text/plain", "Nothing to save: every field was empty."); return; }
  _win.touch(now);
  const ApplyOutcome r = applyChanges(changes);
  if (r.ok) {
    _http.send(200, "text/plain", "Saved. The repeater applies the settings now; this page can stay open.");
  } else {
    _http.send(400, "text/plain", String("Not saved: ") + r.message.c_str());
  }
}

// Turns a web server request into an HttpRequest and sends the answer of the settings API.
void Portal::api() {
  cfg::HttpRequest rq;
  switch (_http.method()) {
    case HTTP_GET: rq.method = "GET"; break;
    case HTTP_POST: rq.method = "POST"; break;
    case HTTP_PUT: rq.method = "PUT"; break;
    case HTTP_DELETE: rq.method = "DELETE"; break;
    default: rq.method = "OTHER"; break;
  }
  rq.path = _http.uri().c_str();
  rq.clientIp = _http.client().remoteIP().toString().c_str();
  rq.viaSetupAp = _http.client().localIP() == kApIp;  // arrived on the open setup Wi-Fi: HttpApi refuses it
  if (_http.hasArg("plain")) rq.body = _http.arg("plain").c_str();
  for (const char* h : {"X-Config-Pin", "Authorization"}) {
    if (_http.hasHeader(h)) rq.headers.push_back({h, _http.header(h).c_str()});
  }
  const cfg::HttpResponse resp = handleHttp(rq);
  _http.sendHeader("Cache-Control", "no-store");
  _http.send(resp.status, resp.contentType.c_str(), resp.body.c_str());
}

// Opens the setup access point with a new code and captive DNS, or only extends an open one.
void Portal::open(uint32_t nowMs, const char* why) {
  if (_active.load()) { _win.touch(nowMs); return; }
  if (!_routesDone) routes();
  const wifi_mode_t m = WiFi.getMode();
  WiFi.mode((m & WIFI_STA) ? WIFI_AP_STA : WIFI_AP);
  WiFi.softAPConfig(kApIp, kApIp, IPAddress(255, 255, 255, 0));
  if (!WiFi.softAP(kSsid, nullptr, 1, false, 4)) {
    Serial.println("[setup] could not start the access point");
    return;
  }
  _code.renew(esp_random());
  strlcpy(_codeText, _code.code().c_str(), sizeof _codeText);
  _dns.start(53, "*", kApIp);
  _win.open(nowMs);
  _net->setApActive(true);
  _active.store(true);
  scan();
  Serial.printf("[setup] (%s) join Wi-Fi %s, open http://192.168.4.1/, setup code %s\n", why, kSsid, _codeText);
}

// Closes the setup access point and clears the code.
void Portal::close(const char* why) {
  if (!_active.load()) return;
  _active.store(false);
  _win.close();
  _dns.stop();
  WiFi.softAPdisconnect(true);
  const wifi_mode_t m = WiFi.getMode();
  WiFi.mode((m & WIFI_STA) ? WIFI_STA : WIFI_OFF);
  _net->setApActive(false);
  _codeText[0] = 0;
  Serial.printf("[setup] closed (%s)\n", why);
}

// Creates the web server task and its mutex once.
bool Portal::startHttpTask() {
  if (_httpTask) return true;
  if (!_httpLock) _httpLock = xSemaphoreCreateMutex();
  if (!_httpLock) return false;
  return xTaskCreatePinnedToCore(httpTaskMain, "maarse-http", 8192, this, 1, &_httpTask, 0) == pdPASS;
}

// Entry of the web server task.
void Portal::httpTaskMain(void* self) { static_cast<Portal*>(self)->httpLoop(); }

// Not subscribed to the task watchdog on purpose: a stalled client may keep this task busy for a while
// (socket timeouts), and nothing else depends on it.
void Portal::httpLoop() {
  for (;;) {
    if (_serverOn.load() && xSemaphoreTake(_httpLock, 0) == pdTRUE) {
      // Right after a flash burst (OTA chunk, config save) skip serving for a moment: never parse a request
      // and erase flash in the same instant.
      if (_serverOn.load() && !flashActivity().recent(millis(), 80)) _http.handleClient();
      xSemaphoreGive(_httpLock);
    }
    vTaskDelay(pdMS_TO_TICKS(_active.load() ? 5 : 15));
  }
}

// Network task tick: opens and closes the portal on requests, button clicks and timeout, starts or
// stops the web server and serves DNS.
void Portal::tick(uint32_t now) {
  if (_bootOpen) { _bootOpen = false; open(now, "boot, no Wi-Fi configured"); }
  if (_reqOpen.exchange(false)) open(now, "requested");
  if (_reqClose.exchange(false)) close("requested");
#ifdef PIN_USER_BTN
  if (!_active.load() && _clicks.feed(digitalRead(PIN_USER_BTN) == USER_BTN_PRESSED, now)) open(now, "five button clicks");
#endif
  if (_active.load() && _win.expired(now)) close("idle");

  const bool want = _active.load() || _net->wifiOnline();
  if (want != _serverOn.load()) {
    if (!_routesDone) routes();  // only while the server is off: the HTTP task is idle then
    if (want && !startHttpTask()) {
      // no task, no server: retry on the next pass
    } else if (_httpLock && xSemaphoreTake(_httpLock, 0) == pdTRUE) {  // never wait for a slow client
      if (want) { _http.begin(); _serverOn.store(true); }
      else { _serverOn.store(false); _http.stop(); }
      xSemaphoreGive(_httpLock);
    }
  }
  if (_active.load()) _dns.processNextRequest();
}

}  // namespace glue
}  // namespace maarse
