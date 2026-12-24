// JSON builders for the observer topics status / packets / raw / neighbors.
// Format source: agessaman/MeshCore observer-firmware-dev MQTTPayloadBuilder.cpp and
// MQTT_IMPLEMENTATION.md "JSON Message Formats". Numeric fields are JSON strings, timestamps are UTC
// with "+00:00", raw/hash are uppercase hex, path hops are lowercase hex.
#pragma once
#include <cmath>
#include <cstdint>
#include <string>
#include <vector>

namespace maarse {
namespace obs {

constexpr int kRssiUnknown = -32768;  // INT16_MIN, same sentinel as upstream

// Result of decoding a raw LoRa frame. The device adapter fills it from mesh::Packet
// (readFrom, getPayloadType, isRouteDirect, getPathHashCount/Size, calculatePacketHash).
struct PacketView {
  uint8_t payloadType = 0;
  char route = 'F';  // F flood, D direct, T transport-direct, U unknown
  uint16_t payloadLen = 0;
  uint8_t hash[8] = {0};
  uint8_t path[64] = {0};
  uint8_t pathHopCount = 0;
  uint8_t pathHashSize = 0;
  bool direct = false;  // path is only published for direct routes
  bool hasAdvertKey = false;  // ADVERT payload: the first 32 payload bytes are the advertising node's public key
  uint8_t advertKey[32] = {0};
};

// Decodes raw frames for publishing.
class PacketDecoder {
public:
  // Allows deletion through the interface.
  virtual ~PacketDecoder() {}
  virtual bool decode(const uint8_t* raw, size_t len, PacketView& out) = 0;
};

// A wall clock instant.
struct Stamp {  // wall-clock instant
  uint32_t unixSecs = 0;
  uint32_t micros = 0;
};
std::string isoTimestamp(const Stamp& t);  // 2024-01-01T12:00:00.000000+00:00
std::string timeOfDay(const Stamp& t);     // 12:00:00
std::string dateDmy(const Stamp& t);       // 01/01/2024

// Name and id of this observer.
struct Origin {
  std::string name;    // "origin"
  std::string id;      // "origin_id": public key, uppercase hex
};

// Figures of the status message; values below the minimum mean not known.
struct StatusStats {
  int batteryMv = -1, uptimeSecs = -1, packetsSent = -1, packetsReceived = -1, errors = -1, queueLen = -1;
  int noiseFloor = -999, txAirSecs = -1, rxAirSecs = -1, recvErrors = -1, internalHeap = -1;
};
// The identity fields of the status message.
struct StatusInfo {
  std::string model, firmwareVersion, radio, clientVersion;
  std::string repeat;  // "on"/"off", empty = omitted
  std::string role;    // "repeater", empty = omitted
  StatusStats stats;
};

std::string buildStatusJson(const Origin&, const Stamp&, bool online, const StatusInfo&);
std::string buildPacketJson(const Origin&, const Stamp&, bool isTx, const uint8_t* raw, size_t rawLen, const PacketView&,
                            float snr, int rssi, float score);
std::string buildRawJson(const Origin&, const Stamp&, const uint8_t* raw, size_t rawLen);

// One neighbour in the neighbours message.
struct NeighborEntry {
  std::string pubkeyHex;
  float snr = 0;
  bool heardKnown = true;
  uint32_t heardSecsAgo = 0;
  std::string scopes, status;
};
std::string buildNeighborsJson(const Origin&, const Stamp&, const std::string& selfScopes, const std::string& selfDefaultScope,
                               const std::vector<NeighborEntry>&, int totalNeighbors = -1, int queried = -1,
                               bool truncated = false);

}  // namespace obs
}  // namespace maarse
