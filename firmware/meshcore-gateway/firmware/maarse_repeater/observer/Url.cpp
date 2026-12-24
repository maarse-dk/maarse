#include "Url.h"
#include <cstdlib>

namespace maarse {
namespace obs {

// Splits a broker URL into scheme, host, port and path, with default ports per scheme.
bool parseBrokerUrl(const std::string& url, BrokerUrl& o, uint16_t defaultPort) {
  std::string rest = url;
  size_t sp = rest.find("://");
  bool haveScheme = sp != std::string::npos;
  if (haveScheme) {
    std::string s = rest.substr(0, sp);
    rest = rest.substr(sp + 3);
    if (s == "mqtt") o.scheme = Scheme::Mqtt;
    else if (s == "mqtts") o.scheme = Scheme::Mqtts;
    else if (s == "ws") o.scheme = Scheme::Ws;
    else if (s == "wss") o.scheme = Scheme::Wss;
    else return false;
  } else {
    o.scheme = defaultPort == 8883 ? Scheme::Mqtts : Scheme::Mqtt;
  }
  size_t slash = rest.find('/');
  std::string hostport = slash == std::string::npos ? rest : rest.substr(0, slash);
  o.path = slash == std::string::npos ? "/" : rest.substr(slash);
  uint16_t def = 0;
  switch (o.scheme) {
    case Scheme::Mqtt: def = 1883; break;
    case Scheme::Mqtts: def = 8883; break;
    case Scheme::Ws: def = 80; break;
    case Scheme::Wss: def = 443; break;
  }
  if (!haveScheme && defaultPort != 0) def = defaultPort;
  size_t colon = hostport.rfind(':');
  if (colon != std::string::npos) {
    std::string p = hostport.substr(colon + 1);
    if (p.empty() || p.size() > 5) return false;
    for (char c : p) if (c < '0' || c > '9') return false;
    long v = std::strtol(p.c_str(), nullptr, 10);
    if (v < 1 || v > 65535) return false;
    o.port = uint16_t(v);
    o.host = hostport.substr(0, colon);
  } else {
    o.port = def;
    o.host = hostport;
  }
  return !o.host.empty();
}

// Fills the placeholders of a topic pattern; unknown ones stay.
std::string expandTopic(const std::string& t, const std::string& iata, const std::string& device,
                        const std::string& type, const std::string& token) {
  std::string out;
  for (size_t i = 0; i < t.size();) {
    if (t[i] == '{') {
      size_t e = t.find('}', i);
      if (e != std::string::npos) {
        std::string k = t.substr(i + 1, e - i - 1);
        const std::string* v = k == "iata" ? &iata : k == "device" ? &device : k == "type" ? &type : k == "token" ? &token : nullptr;
        if (v) { out += *v; i = e + 1; continue; }
      }
    }
    out += t[i++];
  }
  return out;
}

}  // namespace obs
}  // namespace maarse
