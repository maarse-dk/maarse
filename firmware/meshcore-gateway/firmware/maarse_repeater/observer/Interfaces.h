// Må:rse repeater - MQTT observer publisher: abstract interfaces.
// Plain C++17, no Arduino headers. The device glue implements these; native tests use fakes.
#pragma once
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>

namespace maarse {
namespace obs {

// Signs with the repeater identity. Device side: wraps mesh::LocalIdentity::sign / pub_key.
class Signer {
public:
  // Allows deletion through the interface.
  virtual ~Signer() {}
  virtual const uint8_t* publicKey() const = 0;  // 32 bytes
  virtual void sign(uint8_t out[64], const uint8_t* msg, size_t len) = 0;
  // Optional self-check after signing (upstream verifies every token). Default: accept.
  virtual bool verify(const uint8_t /*sig*/[64], const uint8_t* /*msg*/, size_t /*len*/) { return true; }
};

// Wall clock. Publishing and JWT creation pause while !synced().
class ClockSource {
public:
  // Allows deletion through the interface.
  virtual ~ClockSource() {}
  virtual bool synced() const = 0;
  virtual uint32_t unixSeconds() const = 0;
  // Microseconds within the current second, 0 by default.
  virtual uint32_t microsOfSecond() const { return 0; }
};

// Source of random numbers.
class RandomSource {
public:
  // Allows deletion through the interface.
  virtual ~RandomSource() {}
  virtual uint32_t next32() = 0;
};

// Where a broker connection attempt went wrong. Names (failStageName) are the strings shown in the status.
enum class FailStage : uint8_t { None, Dns, Tcp, Tls, WsUpgrade, MqttConnect, Connack, Jwt, Clock, Heap, Timeout, Closed };
// The status name of a failure stage, empty for none.
inline const char* failStageName(FailStage s) {
  switch (s) {
    case FailStage::Dns: return "dns";
    case FailStage::Tcp: return "tcp";
    case FailStage::Tls: return "tls";
    case FailStage::WsUpgrade: return "ws-upgrade";
    case FailStage::MqttConnect: return "mqtt-connect";
    case FailStage::Connack: return "connack";
    case FailStage::Jwt: return "jwt";
    case FailStage::Clock: return "clock";
    case FailStage::Heap: return "heap";
    case FailStage::Timeout: return "timeout";
    case FailStage::Closed: return "closed";
    default: return "";
  }
}

// One failure reason in fixed buffers (no heap): stage, short machine code, human detail (<= 95 characters).
constexpr size_t kDiagCodeLen = 24, kDiagDetailLen = 96;
// One failure reason in fixed buffers.
struct LinkDiag {
  FailStage stage = FailStage::None;
  char code[kDiagCodeLen] = {0};
  char detail[kDiagDetailLen] = {0};
  // Removes the failure.
  void clear() { stage = FailStage::None; code[0] = 0; detail[0] = 0; }
  // Records a failure, cutting code and detail to the buffers.
  void set(FailStage s, const char* c, const char* d) {
    stage = s;
    snprintf(code, sizeof code, "%s", c ? c : "");
    snprintf(detail, sizeof detail, "%s", d ? d : "");
  }
  // Records a failure with a printf style detail.
  // printf-style detail
  template <typename... A>
  void setf(FailStage s, const char* c, const char* fmt, A... a) {
    stage = s;
    snprintf(code, sizeof code, "%s", c ? c : "");
    snprintf(detail, sizeof detail, fmt, a...);
  }
};

// State of a byte link.
enum class LinkState : uint8_t { Closed, Connecting, Open, Failed };

// Non-blocking byte pipe. On the device this wraps WiFiClient / WiFiClientSecure
// (tls=true; certificate checks are the glue's job). Every method must return at once.
class Transport {
public:
  // Allows deletion through the interface.
  virtual ~Transport() {}
  virtual bool open(const char* host, uint16_t port, bool tls) = 0;  // starts connecting
  virtual LinkState state() = 0;
  virtual size_t write(const uint8_t* data, size_t len) = 0;  // may accept fewer bytes
  virtual size_t read(uint8_t* buf, size_t cap) = 0;          // 0 when nothing is waiting
  virtual void close() = 0;
  // Why the link is Failed/Closed, when the transport knows (TLS error text, HTTP status line, heap numbers).
  // Returns false when it has nothing more specific than "failed".
  virtual bool failure(LinkDiag& /*out*/) { return false; }
  // What a Connecting link is busy with right now (Dns, Tcp, Tls or WsUpgrade); used to name a timeout.
  virtual FailStage progress() { return FailStage::Tcp; }
  // Milliseconds the last connect (DNS + TCP + TLS) took, 0 when unknown.
  virtual uint32_t connectMs() { return 0; }
};

}  // namespace obs
}  // namespace maarse
