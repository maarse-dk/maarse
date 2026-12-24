#include "ObserverConfig.h"
#include <cstdlib>
#include "Url.h"

namespace maarse {
namespace obs {

// Reads on, off, true, false, 1 or 0.
static bool parseBool(const std::string& v, bool& o) {
  if (v == "on" || v == "1" || v == "true") { o = true; return true; }
  if (v == "off" || v == "0" || v == "false") { o = false; return true; }
  return false;
}
// Reads a whole number up to a maximum.
static bool parseUint(const std::string& v, uint32_t maxV, uint32_t& o, int base = 10) {
  if (v.empty()) return false;
  char* e = nullptr;
  unsigned long x = std::strtoul(v.c_str(), &e, base);
  if (*e || x > maxV) return false;
  o = uint32_t(x);
  return true;
}

// Applies one set key to the observer settings.
bool applyObserverSet(ObserverConfig& c, const std::string& key, const std::string& val, std::string* err) {
  auto fail = [&](const char* m) { if (err) *err = m; return false; };
  bool b;
  uint32_t u;
  if (key == "mqtt.iata") { c.iata = val; return true; }
  if (key == "mqtt.owner") { c.owner = val; return true; }
  if (key == "mqtt.email") { c.email = val; return true; }
  if (key == "mqtt.origin") { c.origin = val; return true; }
  if (key == "mqtt.enabled" || key == "mqtt.packets" || key == "mqtt.raw" || key == "mqtt.status" ||
      key == "mqtt.neighbors" || key == "mqtt.rx") {
    if (!parseBool(val, b)) return fail("expected on|off");
    bool& t = key == "mqtt.enabled" ? c.enabled : key == "mqtt.packets" ? c.packets : key == "mqtt.raw" ? c.raw
            : key == "mqtt.status" ? c.status : key == "mqtt.neighbors" ? c.neighbors : key == "mqtt.rx" ? c.rx : c.rx;
    t = b;
    return true;
  }
  if (key == "mqtt.tx") {
    if (val == "advert") { c.tx = true; c.txAdvertOnly = true; return true; }
    if (!parseBool(val, b)) return fail("expected off|advert|on");
    c.tx = b;
    c.txAdvertOnly = false;
    return true;
  }
  if (key == "mqtt.status.interval") {
    if (!parseUint(val, 86400, u) || u < 10) return fail("seconds 10..86400");
    c.statusIntervalMs = u * 1000;
    return true;
  }
  if (key.size() > 6 && key.compare(0, 4, "mqtt") == 0 && key[4] >= '1' && key[4] <= '0' + kMaxSlots && key[5] == '.') {
    SlotConfig& s = c.slots[key[4] - '1'];
    std::string f = key.substr(6);
    if (f == "preset") { s.preset = val.empty() ? "none" : val; return true; }
    if (f == "server") {
      if (!val.empty()) { BrokerUrl u2; if (!parseBrokerUrl(val, u2, s.port)) return fail("bad server URL"); }
      s.server = val;
      return true;
    }
    if (f == "port") { if (!parseUint(val, 65535, u) || !u) return fail("port 1..65535"); s.port = uint16_t(u); return true; }
    if (f == "username") { s.username = val; return true; }
    if (f == "password") { s.password = val; return true; }
    if (f == "audience") { s.audience = val; return true; }
    if (f == "token") { s.token = val; return true; }
    if (f == "topic") { s.topic = val.empty() ? kDefaultTopicTemplate : val; return true; }
    if (f == "iata") { s.iata = val; return true; }
    if (f == "retain") { if (!parseBool(val, b)) return fail("expected on|off"); s.retain = b; return true; }
    if (f == "keepalive") { if (!parseUint(val, 600, u) || u < 10) return fail("seconds 10..600"); s.keepAliveSecs = uint16_t(u); return true; }
    if (f == "filter") { if (!parseUint(val, 0xFFFF, u, 0)) return fail("0..65535 (0x.. allowed)"); s.packetFilter = u; return true; }
  }
  return fail("unknown key");
}

}  // namespace obs
}  // namespace maarse
