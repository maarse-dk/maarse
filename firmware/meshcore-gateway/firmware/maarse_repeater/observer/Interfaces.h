// Må:rse repeater - MQTT observer publisher: abstract interfaces.
// Plain C++17, no Arduino headers. The device glue implements these; native tests use fakes.
#pragma once
#include <cstddef>
#include <cstdint>

namespace maarse {
namespace obs {

// Signs with the repeater identity. Device side: wraps mesh::LocalIdentity::sign / pub_key.
class Signer {
public:
  virtual ~Signer() {}
  virtual const uint8_t* publicKey() const = 0;  // 32 bytes
  virtual void sign(uint8_t out[64], const uint8_t* msg, size_t len) = 0;
  // Optional self-check after signing (upstream verifies every token). Default: accept.
  virtual bool verify(const uint8_t /*sig*/[64], const uint8_t* /*msg*/, size_t /*len*/) { return true; }
};

// Wall clock. Publishing and JWT creation pause while !synced().
class ClockSource {
public:
  virtual ~ClockSource() {}
  virtual bool synced() const = 0;
  virtual uint32_t unixSeconds() const = 0;
  virtual uint32_t microsOfSecond() const { return 0; }
};

class RandomSource {
public:
  virtual ~RandomSource() {}
  virtual uint32_t next32() = 0;
};

enum class LinkState : uint8_t { Closed, Connecting, Open, Failed };

// Non-blocking byte pipe. On the device this wraps WiFiClient / WiFiClientSecure
// (tls=true; certificate checks are the glue's job). Every method must return at once.
class Transport {
public:
  virtual ~Transport() {}
  virtual bool open(const char* host, uint16_t port, bool tls) = 0;  // starts connecting
  virtual LinkState state() = 0;
  virtual size_t write(const uint8_t* data, size_t len) = 0;  // may accept fewer bytes
  virtual size_t read(uint8_t* buf, size_t cap) = 0;          // 0 when nothing is waiting
  virtual void close() = 0;
};

}  // namespace obs
}  // namespace maarse
