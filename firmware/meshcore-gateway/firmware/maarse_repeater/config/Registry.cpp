#include "Registry.h"

#include <cctype>
#include <cstdio>
#include <cstdlib>

#include "../observer/ObserverConfig.h"

namespace maarse {
namespace cfg {

namespace {

// A setting with key, type, store, default, group and label.
Setting mk(const char* key, Type t, Store st, const char* def, const char* group, const char* label) {
  Setting s;
  s.key = key; s.type = t; s.store = st; s.def = def; s.group = group; s.label = label;
  return s;
}

// A Må:rse text setting with a longest length, optionally secret.
Setting str(const char* key, size_t maxLen, const char* def, const char* group, const char* label, bool secret = false) {
  Setting s = mk(key, Type::Str, Store::Maarse, def, group, label);
  s.maxLen = maxLen; s.secret = secret;
  return s;
}
// A Må:rse whole number setting with a range.
Setting num(const char* key, double lo, double hi, const char* def, const char* group, const char* label) {
  Setting s = mk(key, Type::Int, Store::Maarse, def, group, label);
  s.min = lo; s.max = hi;
  return s;
}
// A Må:rse on/off setting.
Setting flag(const char* key, const char* def, const char* group, const char* label) {
  return mk(key, Type::Bool, Store::Maarse, def, group, label);
}
// MeshCore-owned: only described here, written through the upstream CLI.
Setting mc(const char* key, Type t, const char* cli, const char* label) {
  Setting s = mk(key, t, Store::MeshCore, "", "repeater", label);
  s.cli = cli;
  return s;
}

}  // namespace

// Reads on, off, true, false, 1, 0, yes or no in any case.
bool parseBoolText(const std::string& in, bool& out) {
  std::string v;
  for (char c : in) v += char(std::tolower((unsigned char)c));
  if (v == "on" || v == "true" || v == "1" || v == "yes") { out = true; return true; }
  if (v == "off" || v == "false" || v == "0" || v == "no") { out = false; return true; }
  return false;
}

// Parses the whole text as a number; NaN is refused.
static bool parseNumber(const std::string& v, double& out) {
  if (v.empty()) return false;
  char* e = nullptr;
  out = strtod(v.c_str(), &e);
  return e && *e == 0 && out == out;
}

// Formats a limit as a whole number or with 6 significant digits.
static std::string fmtNum(double d, bool isInt) {
  char b[40];
  if (isInt) snprintf(b, sizeof b, "%lld", (long long)d);
  else snprintf(b, sizeof b, "%.6g", d);
  return b;
}

// True for exactly n hex digits.
static bool isHexN(const std::string& v, size_t n) {
  if (v.size() != n) return false;
  for (char c : v) if (!std::isxdigit((unsigned char)c)) return false;
  return true;
}

// Builds the list of every setting: Wi-Fi, tunnel, MQTT with its broker slots, policy and the
// repeater's own settings.
Registry::Registry() {
  list_.reserve(105);  // E1: exact-ish capacity, vector doubling would leave ~30% of 30 KB unused
  auto add = [&](Setting s) { list_.push_back(std::move(s)); };

  // ---- Wi-Fi
  { Setting s = str("wifi.ssid", 32, "", "wifi", "Wi-Fi network name"); add(s); }
  { Setting s = str("wifi.pwd", 63, "", "wifi", "Wi-Fi password", true); s.minLen = 8; s.help = "8..63 characters, empty for an open network"; add(s); }
  { Setting s = str("wifi.hostname", 32, "maarse-repeater", "wifi", "Host name"); s.help = "letters, digits and '-'"; add(s); }

  // ---- Server tunnel
  { Setting s = flag("tunnel.enabled", "off", "tunnel", "Connect to the Må:rse server"); add(s); }
  { Setting s = str("tunnel.host", 128, "", "tunnel", "Server host"); add(s); }
  { Setting s = num("tunnel.port", 1, 65535, "", "tunnel", "Server port"); add(s); }
  { Setting s = str("tunnel.token", 128, "", "tunnel", "Server token", true); add(s); }
  { Setting s = mk("tunnel.pin", Type::Hex, Store::Maarse, "", "tunnel", "Server certificate pin"); s.maxLen = 32; s.help = "first 16 bytes of the certificate SHA-256, 32 hex characters"; add(s); }
  { Setting s = str("tunnel.pair", 120, "", "tunnel", "Pairing code", true); s.virt = true; s.help = "MP1;host;port;secret;pin - fills tunnel.host/port/token/pin and enables the tunnel"; add(s); }

  // ---- MQTT global
  add(flag("mqtt.enabled", "on", "mqtt", "Publish to MQTT brokers"));
  { Setting s = str("mqtt.iata", 4, "", "mqtt", "IATA airport code"); s.minLen = 3; s.help = "3..4 letters, stored upper case"; add(s); }
  { Setting s = mk("mqtt.owner", Type::Hex, Store::Maarse, "", "mqtt", "Owner public key"); s.maxLen = 64; s.help = "64 hex characters"; add(s); }
  add(str("mqtt.email", 64, "", "mqtt", "Contact e-mail"));
  add(str("mqtt.origin", 31, "", "mqtt", "Origin name"));
  add(flag("mqtt.packets", "on", "mqtt", "Publish packets"));
  add(flag("mqtt.raw", "off", "mqtt", "Publish raw packets"));
  add(flag("mqtt.status", "on", "mqtt", "Publish status"));
  add(flag("mqtt.neighbors", "off", "mqtt", "Publish neighbours"));
  add(flag("mqtt.rx", "on", "mqtt", "Publish received packets"));
  { Setting s = mk("mqtt.tx", Type::Enum, Store::Maarse, "on", "mqtt", "Publish sent packets"); s.enumVals = "off|advert|on"; s.help = "advert = only adverts this node sends itself (how an observer shows its position)"; add(s); }
  add(num("mqtt.status.interval", 10, 86400, "300", "mqtt", "Status interval (s)"));

  // ---- MQTT brokers 1..4
  for (int n = 1; n <= obs::kMaxSlots; n++) {
    std::string p = "mqtt" + std::to_string(n) + ".";
    std::string g = "mqtt" + std::to_string(n);
    auto k = [&](const char* f) { return p + f; };
    { Setting s = str(k("preset").c_str(), 32, "none", g.c_str(), "Preset"); add(s); }
    { Setting s = str(k("server").c_str(), 200, "", g.c_str(), "Server URL"); s.help = "wss://host:443/mqtt, mqtts://, mqtt:// or ws://"; add(s); }
    add(num(k("port").c_str(), 1, 65535, "", g.c_str(), "Port"));
    add(str(k("username").c_str(), 64, "", g.c_str(), "User name"));
    add(str(k("password").c_str(), 128, "", g.c_str(), "Password", true));
    add(str(k("audience").c_str(), 128, "", g.c_str(), "JWT audience"));
    add(str(k("topic").c_str(), 128, obs::kDefaultTopicTemplate, g.c_str(), "Topic template"));
    add(str(k("token").c_str(), 128, "", g.c_str(), "Token", true));
    add(str(k("iata").c_str(), 4, "", g.c_str(), "IATA override"));
    add(flag(k("retain").c_str(), "on", g.c_str(), "Retain status"));
    add(num(k("keepalive").c_str(), 10, 600, "55", g.c_str(), "Keepalive (s)"));
    add(num(k("filter").c_str(), 0, 65535, "65535", g.c_str(), "Packet type filter (bit mask)"));
  }

  // ---- time, display, policy
  add(flag("portal.autostart", "on", "wifi", "Open the setup portal at boot while no Wi-Fi is configured"));
  add(str("ntp.server", 64, "pool.ntp.org", "time", "NTP server"));
  add(str("time.tz", 48, "UTC", "time", "Time zone label"));
  add(num("display.timeout", 0, 3600, "60", "display", "Screen timeout (s, 0 = always on)"));
  add(flag("server_may_set_radio", "off", "policy", "Server may change radio settings"));
  { Setting s = mk("ota.allow_remote", Type::Enum, Store::Maarse, "paired", "policy", "Remote firmware update"); s.enumVals = "off|paired|any"; s.help = "paired = only the server this radio is paired with"; add(s); }
  { Setting s = flag("api.enabled", "on", "policy", "Settings API on the LAN"); s.help = "off = no HTTP settings API at all; the API is never served on the setup Wi-Fi, and the PIN travels in clear text over HTTP"; add(s); }
  { Setting s = str("config.pin", 32, "", "policy", "Configuration PIN", true); s.minLen = 4; s.help = "4..32 characters; required for the HTTP API"; add(s); }

  // ---- MeshCore repeater settings (upstream CLI names)
  { Setting s = mc("name", Type::Str, "set name {v}", "Repeater name"); s.maxLen = 31; s.help = "no [ ] \\ : , ? *"; add(s); }
  { Setting s = mc("radio", Type::Radio, "set radio {v}", "Radio (freq,bw,sf,cr)"); s.reboot = true; add(s); }
  { Setting s = mc("tx", Type::Int, "set tx {v}", "TX power (dBm)"); s.min = -9; s.max = 30; add(s); }
  add(mc("repeat", Type::Bool, "set repeat {v}", "Repeat packets"));
  { Setting s = mc("advert.interval", Type::Int, "set advert.interval {v}", "Local advert interval (min)"); s.min = 60; s.max = 240; s.zeroOk = true; add(s); }
  { Setting s = mc("flood.advert.interval", Type::Int, "set flood.advert.interval {v}", "Flood advert interval (h)"); s.min = 3; s.max = 168; s.zeroOk = true; add(s); }
  { Setting s = mc("flood.max.unscoped", Type::Int, "set flood.max.unscoped {v}", "Max hops, unscoped flood"); s.min = 0; s.max = 64; add(s); }
  { Setting s = mc("rxdelay", Type::Float, "set rxdelay {v}", "RX delay base"); s.min = 0; s.max = 20; add(s); }
  { Setting s = mc("txdelay", Type::Float, "set txdelay {v}", "TX delay factor (flood)"); s.min = 0; s.max = 2; add(s); }
  { Setting s = mc("direct.txdelay", Type::Float, "set direct.txdelay {v}", "TX delay factor (direct)"); s.min = 0; s.max = 2; add(s); }
  { Setting s = mc("loop.detect", Type::Enum, "set loop.detect {v}", "Loop detection"); s.enumVals = "off|minimal|moderate|strict"; add(s); }
  { Setting s = mc("path.hash.mode", Type::Int, "set path.hash.mode {v}", "Path hash mode"); s.min = 0; s.max = 2; s.help = "0 = 1 byte, 1 = 2 bytes, 2 = 3 bytes"; add(s); }
  { Setting s = mc("lat", Type::Float, "set lat {v}", "Latitude"); s.min = -90; s.max = 90; add(s); }
  { Setting s = mc("lon", Type::Float, "set lon {v}", "Longitude"); s.min = -180; s.max = 180; add(s); }
  { Setting s = mc("owner.info", Type::Str, "set owner.info {v}", "Owner info"); s.maxLen = 119; add(s); }
  { Setting s = mc("password", Type::Str, "password {v}", "Admin password"); s.maxLen = 15; s.minLen = 1; s.secret = true; s.cliGetKey = "password"; add(s); }
  { Setting s = mc("guest.password", Type::Str, "set guest.password {v}", "Guest password"); s.maxLen = 15; s.secret = true; add(s); }
  { Setting s = mc("dutycycle", Type::Float, "set dutycycle {v}", "Duty cycle (%)"); s.min = 1; s.max = 100; add(s); }
  add(mc("radio.rxgain", Type::Bool, "set radio.rxgain {v}", "RX boosted gain"));
  add(mc("radio.fem.rxgain", Type::Bool, "set radio.fem.rxgain {v}", "FEM RX gain"));
  { Setting s = mc("agc.reset.interval", Type::Int, "set agc.reset.interval {v}", "AGC reset interval (s)"); s.min = 0; s.max = 1020; add(s); }
  { Setting s = mc("regions", Type::Text, "", "Regions (one upstream 'region ...' command per line)"); s.maxLen = 1200; s.help = "e.g. region def dk eu; applied line by line, then 'region save'"; add(s); }
  list_.shrink_to_fit();
}

// The single registry instance.
const Registry& Registry::get() {
  static Registry r;
  return r;
}

// Turns an alias key into its canonical key.
std::string Registry::canonicalKey(const std::string& key) {
  static const char* const kAlias[][2] = {
      {"wifi.password", "wifi.pwd"}, {"wifi.pass", "wifi.pwd"}, {"hostname", "wifi.hostname"},
      {"mqtt.packets.enabled", "mqtt.packets"}, {"tunnel.secret", "tunnel.token"},
  };
  for (auto& a : kAlias) if (key == a[0]) return a[1];
  return key;
}

// Looks up a setting by key or alias.
const Setting* Registry::find(const std::string& key) const {
  std::string k = canonicalKey(key);
  for (auto& s : list_) if (s.key == k) return &s;
  return nullptr;
}

// Checks one value against its setting and gives the canonical text. Control characters are refused
// (newline is allowed in Text), an empty value means the default except for repeater settings, and
// mqtt values must also pass the observer parser.
bool validateValue(const Setting& s, const std::string& in, std::string& canon, std::string& err) {
  auto fail = [&](const std::string& m) { err = s.key + ": " + m; return false; };
  canon.clear();
  if (in.empty()) {
    // Empty resets to the default. A MeshCore setting has no default of its own: refuse so a blank
    // field never silently sends "set name " to the repeater.
    if (s.store == Store::MeshCore) return fail("value required");
    canon = s.def;
    return true;
  }
  for (char c : in) if ((unsigned char)c < 0x20 && !(s.type == Type::Text && c == '\n')) return fail("control character");
  switch (s.type) {
    case Type::Str: {
      if (in.size() > s.maxLen) return fail("too long (max " + std::to_string(s.maxLen) + ")");
      if (in.size() < s.minLen) return fail("too short (min " + std::to_string(s.minLen) + ")");
      canon = in;
      if (s.key == "name") {
        if (in.find_first_of("[]\\:,?*") != std::string::npos) return fail("bad characters");
      } else if (s.key == "wifi.hostname") {
        for (char c : in) if (!(std::isalnum((unsigned char)c) || c == '-')) return fail("letters, digits and '-' only");
      } else if (s.key == "mqtt.iata" || (s.key.size() > 5 && s.key.compare(s.key.size() - 5, 5, ".iata") == 0)) {
        for (char& c : canon) { if (!std::isalpha((unsigned char)c)) return fail("letters only"); c = char(std::toupper((unsigned char)c)); }
        if (canon.size() < 3) return fail("3..4 letters");
      } else if (s.key == "mqtt.email") {
        if (in.find('@') == std::string::npos) return fail("not an e-mail address");
      } else if (s.key == "wifi.ssid" || s.key == "tunnel.host") {
        if (in.find_first_of(";\"\\") != std::string::npos && s.key == "tunnel.host") return fail("bad characters");
      }
      break;
    }
    case Type::Text:
      if (in.size() > s.maxLen) return fail("too long");
      canon = in;
      break;
    case Type::Int: {
      double d;
      std::string v = in;
      if ((s.key.size() > 7 && s.key.compare(s.key.size() - 7, 7, ".filter") == 0) && v.size() > 2 && v[0] == '0' && (v[1] == 'x' || v[1] == 'X')) {
        char* e; unsigned long u = strtoul(v.c_str(), &e, 16);
        if (*e) return fail("not a number");
        v = std::to_string(u);
      }
      if (!parseNumber(v, d) || d != (double)(long long)d) return fail("not a whole number");
      if (!(s.zeroOk && d == 0) && (d < s.min || d > s.max)) return fail("range " + fmtNum(s.min, true) + ".." + fmtNum(s.max, true) + (s.zeroOk ? " or 0" : ""));
      if (s.key == "agc.reset.interval" && (long long)d % 4) return fail("multiple of 4");
      if (s.key == "flood.advert.interval" && d > 0 && d < 3) return fail("range 3..168 or 0");
      canon = fmtNum(d, true);
      break;
    }
    case Type::Float: {
      double d;
      if (!parseNumber(in, d)) return fail("not a number");
      if (!(s.zeroOk && d == 0) && (d < s.min || d > s.max)) return fail("range " + fmtNum(s.min, false) + ".." + fmtNum(s.max, false));
      canon = in;  // keep the user's text, e.g. "0.40"
      break;
    }
    case Type::Bool: {
      bool b;
      if (!parseBoolText(in, b)) return fail("expected on|off");
      canon = b ? "on" : "off";
      break;
    }
    case Type::Enum: {
      std::string opts = "|" + s.enumVals + "|";
      std::string v;
      for (char c : in) v += char(std::tolower((unsigned char)c));
      if (opts.find("|" + v + "|") == std::string::npos) return fail("expected " + s.enumVals);
      canon = v;
      break;
    }
    case Type::Hex: {
      if (!isHexN(in, s.maxLen)) return fail("expected " + std::to_string(s.maxLen) + " hex characters");
      canon = in;
      for (char& c : canon) c = char(s.key == "tunnel.pin" ? std::tolower((unsigned char)c) : std::toupper((unsigned char)c));
      break;
    }
    case Type::Radio: {
      // f,bw,sf,cr  -- the same limits as upstream "set radio"
      std::string parts[4];
      int n = 0;
      size_t st = 0;
      for (size_t i = 0; i <= in.size(); i++) {
        if (i == in.size() || in[i] == ',') { if (n >= 4) return fail("expected freq,bw,sf,cr"); parts[n++] = in.substr(st, i - st); st = i + 1; }
      }
      if (n != 4) return fail("expected freq,bw,sf,cr");
      double f, bw, sf, cr;
      if (!parseNumber(parts[0], f) || !parseNumber(parts[1], bw) || !parseNumber(parts[2], sf) || !parseNumber(parts[3], cr)) return fail("not numbers");
      if (f < 150 || f > 2500) return fail("freq 150..2500 MHz");
      if (bw < 7 || bw > 500) return fail("bw 7..500 kHz");
      if (sf < 5 || sf > 12 || sf != (int)sf) return fail("sf 5..12");
      if (cr < 5 || cr > 8 || cr != (int)cr) return fail("cr 5..8");
      canon = parts[0] + "," + parts[1] + "," + parts[2] + "," + parts[3];
      break;
    }
  }
  // Maarse-owned MQTT keys must also be accepted by the observer parser (single source of truth for
  // URL syntax etc.), so a stored value can never fail later in the publisher.
  if (s.store == Store::Maarse && s.key.compare(0, 4, "mqtt") == 0) {
    obs::ObserverConfig scratch;
    std::string oerr;
    if (!obs::applyObserverSet(scratch, s.key, canon.empty() ? s.def : canon, &oerr)) return fail(oerr);
  }
  return true;
}

// Splits and checks a pairing code MP1;host;port;secret;pin and lower-cases secret and pin.
bool parsePairingCode(const std::string& code, PairingCode& out, std::string& err) {
  if (code.size() > 120) { err = "pairing code too long"; return false; }
  std::vector<std::string> p;
  size_t st = 0;
  for (size_t i = 0; i <= code.size(); i++)
    if (i == code.size() || code[i] == ';') { p.push_back(code.substr(st, i - st)); st = i + 1; }
  if (p.size() != 5 || p[0] != "MP1") { err = "pairing code must be MP1;host;port;secret;pin"; return false; }
  if (p[1].empty() || p[1].size() > 128) { err = "bad host"; return false; }
  char* e;
  long port = p[2].empty() ? 0 : strtol(p[2].c_str(), &e, 10);
  if (p[2].empty() || *e || port < 1 || port > 65535) { err = "bad port"; return false; }
  if (!isHexN(p[3], 20)) { err = "secret must be 20 hex characters"; return false; }
  if (!isHexN(p[4], 32)) { err = "pin must be 32 hex characters"; return false; }
  out.host = p[1]; out.port = p[2];
  out.secret = p[3]; out.pin = p[4];
  for (char& c : out.pin) c = char(std::tolower((unsigned char)c));
  for (char& c : out.secret) c = char(std::tolower((unsigned char)c));
  return true;
}

}  // namespace cfg
}  // namespace maarse
