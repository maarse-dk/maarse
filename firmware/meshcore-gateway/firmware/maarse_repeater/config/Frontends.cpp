#include "Frontends.h"

#include <cctype>
#include <cstdlib>

#include "../observer/Json.h"
#include "JsonParse.h"

namespace maarse {
namespace cfg {

// Removes leading and trailing white space.
static std::string trim(const std::string& s) {
  size_t a = 0, b = s.size();
  while (a < b && std::isspace((unsigned char)s[a])) a++;
  while (b > a && std::isspace((unsigned char)s[b - 1])) b--;
  return s.substr(a, b - a);
}

// The OK reply for a result, noting a needed reboot.
static std::string okText(const Result& r) { return r.needsReboot ? "OK - reboot to apply" : "OK"; }

// Splits "word rest of line".
static void head(const std::string& s, std::string& w, std::string& rest) {
  size_t i = s.find_first_of(" \t");
  if (i == std::string::npos) { w = s; rest.clear(); return; }
  w = s.substr(0, i);
  rest = trim(s.substr(i + 1));
}

// Handles one console line: Må:rse settings get and set, dump, schema, apply and the radio trial.
// Plain get and set of keys it does not own are left to the repeater.
bool SerialFront::handle(const std::string& raw, uint32_t nowMs, std::string& reply) {
  std::string line = trim(raw), cmd, rest;
  head(line, cmd, rest);
  const Registry& reg = Registry::get();

  if (cmd == "maarse.get" || cmd == "get") {
    const Setting* s = reg.find(rest);
    if (cmd == "get" && (!s || s->store != Store::Maarse)) return false;
    std::string v, err;
    reply = cfg_.getValue(rest, v, &err) ? "OK " + v : "ERR " + err;
    return true;
  }
  if (cmd == "maarse.set" || cmd == "set") {
    std::string key, val;
    head(rest, key, val);
    const Setting* s = reg.find(key);
    if (cmd == "set" && (!s || s->store != Store::Maarse)) return false;  // upstream owns the rest
    Result r = cfg_.set(key, val);
    reply = r.ok ? okText(r) : "ERR " + r.error;
    return true;
  }
  if (cmd == "maarse.dump") { reply = cfg_.dumpJson(); return true; }
  if (cmd == "maarse.schema") { reply = cfg_.schemaJson(); return true; }
  if (cmd == "maarse.apply") {
    Result r = cfg_.applyJson(rest);
    reply = r.ok ? okText(r) : "ERR " + r.error;
    return true;
  }
  if (cmd == "maarse.radio.trial") {
    std::string spec, secs;
    head(rest, spec, secs);
    char* e = nullptr;
    unsigned long n = secs.empty() ? 0 : strtoul(secs.c_str(), &e, 10);
    if (secs.empty() || (e && *e)) { reply = "ERR usage: maarse.radio.trial <f,bw,sf,cr[,tx]> <seconds>"; return true; }
    Result r = trial_.start(spec, (uint32_t)n, nowMs);
    reply = r.ok ? "OK - trial started, confirm within " + secs + " s or it reverts" : "ERR " + r.error;
    return true;
  }
  if (cmd == "maarse.radio.confirm") { Result r = trial_.confirm(); reply = r.ok ? "OK" : "ERR " + r.error; return true; }
  if (cmd == "maarse.radio.revert") { Result r = trial_.revert(); reply = r.ok ? "OK" : "ERR " + r.error; return true; }
  if (cmd == "maarse.radio.status") { reply = trial_.statusJson(nowMs); return true; }
  if (cmd.compare(0, 7, "maarse.") == 0) { reply = "ERR unknown command"; return true; }
  return false;
}

// Value of a request header, matched without regard to case; empty when absent.
std::string HttpRequest::header(const std::string& name) const {
  auto low = [](std::string s) { for (char& c : s) c = char(std::tolower((unsigned char)c)); return s; };
  std::string n = low(name);
  for (auto& h : headers) if (low(h.first) == n) return h.second;
  return "";
}

// Compares two strings in time that does not depend on where they differ.
bool HttpApi::constantTimeEquals(const std::string& a, const std::string& b) {
  size_t n = a.size() > b.size() ? a.size() : b.size();
  unsigned diff = unsigned(a.size() ^ b.size());
  for (size_t i = 0; i < n; i++) {
    unsigned char x = i < a.size() ? (unsigned char)a[i] : 0, y = i < b.size() ? (unsigned char)b[i] : 0;
    diff |= x ^ y;
  }
  return diff == 0;
}

// A JSON error response with the given status.
static HttpResponse jerr(int status, const std::string& msg) {
  HttpResponse r;
  r.status = status;
  r.body = obs::JsonObj().boolean("ok", false).str("error", msg).finish();
  return r;
}
// The response for a settings result: 400 with the error, else ok with needs_reboot and applied.
static HttpResponse jres(const Result& r) {
  if (!r.ok) return jerr(400, r.error);
  HttpResponse o;
  o.body = obs::JsonObj().boolean("ok", true).boolean("needs_reboot", r.needsReboot).num("applied", r.applied).finish();
  return o;
}

// The wrong-PIN record of one client address, found or made. The table holds kMaxClients; when full,
// the first record that is not locked is replaced, and only if all are locked the one unused longest.
HttpApi::Client& HttpApi::clientFor(const std::string& ip, uint32_t now) {
  for (Client& c : clients_) if (c.ip == ip) { c.lastMs = now; return c; }
  if (clients_.size() < kMaxClients) { clients_.push_back(Client()); }
  else {
    size_t pick = 0;
    for (size_t i = 0; i < clients_.size(); i++) {
      if (!clients_[i].locked) { pick = i; break; }  // never evict a locked client while an unlocked one exists
      if (uint32_t(now - clients_[i].lastMs) > uint32_t(now - clients_[pick].lastMs)) pick = i;
    }
    clients_[pick] = Client();
    Client& c = clients_[pick];
    c.ip = ip; c.lastMs = now;
    return c;
  }
  Client& c = clients_.back();
  c.ip = ip; c.lastMs = now;
  return c;
}

// Serves one HTTP settings request. Refuses the setup Wi-Fi and a switched off API, gives schema and
// defaults without a PIN, and for everything else requires config.pin, locking a client for 60000 ms
// after 5 wrong ones.
HttpResponse HttpApi::handle(const HttpRequest& req) {
  std::string path = req.path.substr(0, req.path.find('?'));
  if (req.body.size() > 8192) return jerr(413, "body too large");
  // Exposure rules come first, before anything (also the public schema) is revealed.
  if (req.viaSetupAp) return jerr(403, "the settings API is not available on the setup Wi-Fi; use the setup page or your own network");
  if (cfg_.maarseValue("api.enabled") == "off") return jerr(403, "the settings API is switched off (api.enabled)");

  if (path == "/api/schema" || path == "/api/defaults") {
    if (req.method != "GET") return jerr(405, "method not allowed");
    HttpResponse r;
    r.body = path == "/api/schema" ? cfg_.schemaJson() : hooks_.defaultsJson();
    return r;
  }
  static const char* const kRoutes[] = {"/api/config", "/api/status", "/api/reboot", "/api/radio/trial", "/api/radio/confirm", "/api/radio/revert"};
  bool known = false;
  for (auto* k : kRoutes) known = known || path == k;
  if (!known) return jerr(404, "not found");

  // ---- authentication
  uint32_t now = hooks_.nowMs();
  Client& cl = clientFor(req.clientIp, now);
  if (cl.locked && uint32_t(now - cl.lockUntilMs) < 0x80000000u) {  // now >= lockUntil
    cl.locked = false; cl.failures = 0;
  }
  if (cl.locked) return jerr(429, "too many wrong PINs, try again later");
  std::string pin = cfg_.maarseValue("config.pin");
  if (pin.empty()) return jerr(403, "config.pin is not set: set it over USB first (maarse.set config.pin <pin>)");
  std::string given = req.header("X-Config-Pin");
  if (given.empty()) {
    std::string a = req.header("Authorization");
    if (a.compare(0, 7, "Bearer ") == 0) given = a.substr(7);
  }
  if (!constantTimeEquals(given, pin)) {
    if (++cl.failures >= 5) { cl.locked = true; cl.lockUntilMs = now + 60000u; }
    return jerr(401, "wrong or missing PIN");
  }
  cl.failures = 0;

  // ---- routes
  if (path == "/api/config") {
    if (req.method == "GET") { HttpResponse r; r.body = cfg_.dumpJson(); return r; }
    if (req.method == "PUT") return jres(cfg_.applyJson(req.body));
    return jerr(405, "method not allowed");
  }
  if (path == "/api/status") {
    if (req.method != "GET") return jerr(405, "method not allowed");
    HttpResponse r;
    r.body = obs::JsonObj().raw("device", hooks_.statusJson()).raw("radio_trial", trial_.statusJson(now)).finish();
    return r;
  }
  if (path == "/api/reboot") {
    if (req.method != "POST") return jerr(405, "method not allowed");
    hooks_.requestReboot();
    HttpResponse r;
    r.status = 202;
    r.body = "{\"ok\":true}";
    return r;
  }
  if (path == "/api/radio/trial") {
    if (req.method == "GET") { HttpResponse r; r.body = trial_.statusJson(now); return r; }
    if (req.method != "POST") return jerr(405, "method not allowed");
    JVal b;
    if (!JsonParser::parse(req.body, b) || b.t != JVal::Obj) return jerr(400, "bad json");
    const JVal* rad = b.get("radio");
    const JVal* sec = b.get("seconds");
    std::string rs, ss;
    if (!rad || !rad->scalar(rs) || !sec || !sec->scalar(ss)) return jerr(400, "need radio and seconds");
    char* e;
    unsigned long n = strtoul(ss.c_str(), &e, 10);
    if (*e) return jerr(400, "seconds must be a whole number");
    return jres(trial_.start(rs, (uint32_t)n, now));
  }
  if (req.method != "POST") return jerr(405, "method not allowed");
  return jres(path == "/api/radio/confirm" ? trial_.confirm() : trial_.revert());
}

}  // namespace cfg
}  // namespace maarse
