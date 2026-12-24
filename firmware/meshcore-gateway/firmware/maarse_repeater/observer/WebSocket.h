// RFC 6455 client framing as a Transport wrapper (subprotocol "mqtt"). Wraps another Transport
// (plain TCP or TLS) and presents the unwrapped MQTT byte stream. state() reports Connecting until the
// HTTP upgrade completed and Sec-WebSocket-Accept was verified.
#pragma once
#include <string>
#include <vector>
#include "Interfaces.h"

namespace maarse {
namespace obs {

// Pure framing helpers (also used by the fake broker in the tests).
void wsEncodeFrame(uint8_t opcode, const uint8_t* payload, size_t len, bool mask, uint32_t maskKey, std::vector<uint8_t>& out);
// One WebSocket frame.
struct WsFrame { uint8_t opcode = 0; bool fin = true; bool masked = false; std::vector<uint8_t> payload; };
// Returns true and removes the frame from buf when a whole frame is present. Unmasks if needed.
// A frame that announces more than maxPayload bytes is refused as soon as its header is complete: *tooBig
// is set (the caller closes the connection) and nothing is buffered for it.
bool wsDecodeFrame(std::vector<uint8_t>& buf, WsFrame& out, bool* tooBig = nullptr, size_t maxPayload = (1u << 20));
std::string wsAcceptFor(const std::string& key);

// MQTT byte stream carried over WebSocket.
class WsTransport : public Transport {
public:
  // inner and rng must outlive this object.
  WsTransport(Transport* inner, RandomSource* rng, std::string hostHeader, std::string path)
      : in_(inner), rng_(rng), host_(std::move(hostHeader)), path_(std::move(path)) {}

  bool open(const char* host, uint16_t port, bool tls) override;
  LinkState state() override;
  size_t write(const uint8_t* data, size_t len) override;
  size_t read(uint8_t* buf, size_t cap) override;
  void close() override;
  bool failure(LinkDiag& out) override;
  FailStage progress() override;
  // Connect time of the inner transport.
  uint32_t connectMs() override { return in_->connectMs(); }

  static constexpr size_t kTxCap = 8192;
  // The MQTT client reads CONNACK/PUBACK/PINGRESP only. Control frames are at most 125 bytes; one data
  // frame may carry a few bytes more. Anything larger is a broken or hostile endpoint.
  static constexpr size_t kMaxFramePayload = 4096;
  static constexpr size_t kMaxRxData = 16384;  // unread unwrapped data

private:
  void pump();
  void drainTx();
  void failWs(FailStage st, const char* code, const std::string& detail);
  Transport* in_;
  RandomSource* rng_;
  std::string host_, path_, key_;
  // Steps of the WebSocket connection.
  enum class Phase : uint8_t { Idle, TcpConnecting, Upgrading, Open, Failed, Closed } phase_ = Phase::Idle;
  std::vector<uint8_t> tx_;
  size_t txOff_ = 0;
  std::vector<uint8_t> rxRaw_;   // bytes from the inner transport
  std::vector<uint8_t> rxData_;  // unwrapped payload for the reader
  size_t rxOff_ = 0;
  LinkDiag diag_;  // why this layer failed (empty: ask the inner transport)
};

}  // namespace obs
}  // namespace maarse
