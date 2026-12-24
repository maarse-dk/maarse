// Observer publisher settings. Key names follow the agessaman observer CLI so the app and the
// repeater CLI can share one vocabulary: mqtt.iata, mqtt.owner, mqtt.email, mqtt.packets, mqtt.raw,
// mqtt.status, mqtt.neighbors, mqtt.rx, mqtt.tx, mqttN.preset|server|port|username|password|audience|
// topic|iata|token|retain|keepalive|filter   (N = 1..4).
#pragma once
#include <cstdint>
#include <string>

namespace maarse {
namespace obs {

constexpr int kMaxSlots = 4;
constexpr const char* kDefaultTopicTemplate = "meshcore/{iata}/{device}/{type}";

// How a slot logs in.
enum class SlotAuth : uint8_t { None, UserPass, Jwt };

// Settings of one broker slot.
struct SlotConfig {
  std::string preset = "none";  // "none" disables the slot; "custom" uses server/audience/topic below
  std::string server;           // wss://host:443/mqtt, mqtts://..., mqtt://..., ws://...
  uint16_t port = 0;            // only used when server has no scheme/port
  std::string username, password, audience, token;
  std::string topic = kDefaultTopicTemplate;
  std::string iata;             // per-slot override, empty = mqtt.iata
  uint16_t keepAliveSecs = 55;
  bool retain = true;           // retain status messages
  uint32_t tokenLifetimeSecs = 86400;
  uint32_t packetFilter = 0xFFFF;  // bit n = MeshCore payload type n

  // True when the slot has a preset and a server.
  bool enabled() const { return preset != "none" && !server.empty(); }
  // Token login when an audience is set, otherwise user name and password.
  SlotAuth auth() const {
    if (!audience.empty()) return SlotAuth::Jwt;
    if (!username.empty()) return SlotAuth::UserPass;
    return SlotAuth::None;
  }
};

// All observer settings.
struct ObserverConfig {
  bool enabled = true;
  std::string iata, owner, email;
  std::string origin;  // device name shown as "origin"
  bool packets = true, raw = false, status = true, neighbors = false;
  bool rx = true, tx = false;
  bool txAdvertOnly = false;  // with tx: publish only adverts this node sent itself (mqtt.tx advert)
  uint32_t statusIntervalMs = 300000;
  SlotConfig slots[kMaxSlots];
};

// Applies one CLI-style "set <key> <value>". Returns false and fills err for unknown key/bad value.
bool applyObserverSet(ObserverConfig& cfg, const std::string& key, const std::string& value, std::string* err = nullptr);

}  // namespace obs
}  // namespace maarse
