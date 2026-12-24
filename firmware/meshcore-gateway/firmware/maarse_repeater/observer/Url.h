// Broker URL parsing and topic templates.
//
// Transport by scheme (see stage-c-report.md for the preset table):
//   mqtt://  plain TCP MQTT (default port 1883)      - LAN brokers only
//   mqtts:// MQTT over TLS (default port 8883)
//   ws://    MQTT over WebSocket, no TLS (port 80)   - LAN brokers
//   wss://   MQTT over WebSocket over TLS (port 443) - most public observer brokers
#pragma once
#include <cstdint>
#include <string>

namespace maarse {
namespace obs {

// The broker URL schemes.
enum class Scheme : uint8_t { Mqtt, Mqtts, Ws, Wss };

// A parsed broker URL.
struct BrokerUrl {
  Scheme scheme = Scheme::Mqtt;
  std::string host;
  uint16_t port = 1883;
  std::string path = "/";  // WebSocket request path (ws/wss only)
  // True for mqtts and wss.
  bool tls() const { return scheme == Scheme::Mqtts || scheme == Scheme::Wss; }
  // True for ws and wss.
  bool websocket() const { return scheme == Scheme::Ws || scheme == Scheme::Wss; }
};

// Accepts "scheme://host[:port][/path]". Without a scheme, "host" is mqtt:// (mqtts:// when
// defaultPort == 8883). Returns false on empty host, bad port or unknown scheme.
bool parseBrokerUrl(const std::string& url, BrokerUrl& out, uint16_t defaultPort = 0);

// Replaces {iata}, {device}, {type}, {token}; unknown placeholders are left as they are.
std::string expandTopic(const std::string& tmpl, const std::string& iata, const std::string& device,
                        const std::string& type, const std::string& token = std::string());

}  // namespace obs
}  // namespace maarse
