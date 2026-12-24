// Minimal MQTT 3.1.1 packet writer/reader and a non-blocking client over an abstract Transport.
// Supported: CONNECT (user/pass, will), PUBLISH QoS0/1 (+retain, dup), PUBACK, PINGREQ/PINGRESP, DISCONNECT.
// Inbound PUBLISH / SUBACK etc. are parsed and ignored (the observer never subscribes).
#pragma once
#include <cstdint>
#include <string>
#include <vector>
#include "Interfaces.h"

namespace maarse {
namespace obs {
namespace mqtt {

// MQTT packet type numbers.
enum PacketType : uint8_t {
  CONNECT = 1, CONNACK = 2, PUBLISH = 3, PUBACK = 4, SUBSCRIBE = 8, SUBACK = 9,
  PINGREQ = 12, PINGRESP = 13, DISCONNECT = 14
};

// The contents of a CONNECT packet.
struct ConnectOptions {
  std::string clientId, username, password;
  uint16_t keepAliveSecs = 55;
  bool cleanSession = true;
  bool hasWill = false;
  std::string willTopic, willPayload;
  uint8_t willQos = 1;
  bool willRetain = true;
};

void encodeConnect(const ConnectOptions&, std::vector<uint8_t>& out);
void encodePublish(const std::string& topic, const std::string& payload, uint8_t qos, bool retain, bool dup, uint16_t packetId,
                   std::vector<uint8_t>& out);
void encodePubAck(uint16_t packetId, std::vector<uint8_t>& out);
void encodePingReq(std::vector<uint8_t>& out);
void encodePingResp(std::vector<uint8_t>& out);
void encodeDisconnect(std::vector<uint8_t>& out);
void encodeConnAck(uint8_t returnCode, std::vector<uint8_t>& out);

// One received packet.
struct Packet {
  uint8_t type = 0;
  uint8_t flags = 0;
  std::vector<uint8_t> body;
};

// Incremental decoder: feed bytes, pop whole packets. Sets error() on a malformed length.
class Decoder {
public:
  // Largest packet body accepted. The client only ever receives CONNACK, PUBACK and PINGRESP (a few bytes);
  // a hostile broker must not be able to make the repeater buffer megabytes while it "waits" for a huge
  // packet (an allocation failure aborts the firmware, exceptions are off). Default = protocol maximum.
  void setMaxBody(size_t n) { maxBody_ = n; }
  // Appends received bytes unless the decoder has failed.
  void feed(const uint8_t* data, size_t len) { if (!error_) buf_.insert(buf_.end(), data, data + len); }  // after an error nothing is kept
  bool next(Packet& out);
  // True after a malformed length.
  bool error() const { return error_; }
private:
  std::vector<uint8_t> buf_;
  bool error_ = false;
  size_t maxBody_ = 268435455;
};

bool parseConnect(const Packet&, ConnectOptions& out);
// The parsed contents of a PUBLISH.
struct PublishInfo { std::string topic, payload; uint8_t qos = 0; bool retain = false, dup = false; uint16_t packetId = 0; };
bool parsePublish(const Packet&, PublishInfo& out);

// Non-blocking client state on top of a Transport. The owner calls poll() regularly.
class Client {
public:
  // Events a poll reports.
  enum class Event : uint8_t { None, ConnAck, PubAck, PingResp, Error };
  // One event with its return code or packet id.
  struct Result { Event event = Event::None; uint8_t connackCode = 0; uint16_t packetId = 0; };

  // Binds a transport and starts with empty buffers.
  void attach(Transport* t) { t_ = t; tx_.clear(); dec_ = Decoder(); dec_.setMaxBody(kMaxRxBody); }
  // Queue packets for sending; false if the TX buffer is over its cap (caller keeps the message).
  bool sendConnect(const ConnectOptions& o);
  bool sendPublish(const std::string& topic, const std::string& payload, uint8_t qos, bool retain, bool dup, uint16_t id);
  bool sendPing();
  void sendDisconnect();
  // Flush pending TX and parse RX; returns the next event (call until Event::None).
  Result poll();
  // Bytes in the send buffer.
  size_t pendingTx() const { return tx_.size(); }
  void flush();
  static constexpr size_t kMaxRxBody = 1024;  // a packet announcing more than this closes the connection
  static constexpr size_t kTxCap = 4096;  // CONNECT with a 400-byte JWT plus one publish fits easily
private:
  Transport* t_ = nullptr;
  std::vector<uint8_t> tx_;
  size_t txOff_ = 0;
  Decoder dec_;
};

}  // namespace mqtt
}  // namespace obs
}  // namespace maarse
