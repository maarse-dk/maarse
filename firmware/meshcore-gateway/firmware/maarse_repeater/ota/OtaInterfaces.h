#pragma once
// Interfaces between the Arduino-free OTA core and the device (OtaEsp32.*) or the test fakes.
#include <stddef.h>
#include <stdint.h>

namespace maarse {
namespace ota {

class Clock {
public:
  virtual ~Clock() {}
  virtual uint32_t nowMs() = 0;  // wraps after 49 days; the core only uses differences
};

// Writes the new image into the INACTIVE slot, strictly sequentially.
class FlashWriter {
public:
  virtual ~FlashWriter() {}
  virtual uint32_t slotSize() = 0;          // largest image that fits
  virtual bool begin(uint32_t imageSize) = 0;
  virtual bool write(const uint8_t* data, size_t n) = 0;
  virtual bool end() = 0;                   // finalise; the platform validates the image header
  virtual bool setBootPartition() = 0;      // only called after the SHA-256 matched (signature checked at the offer)
  virtual void abort() = 0;                 // drop a half-written image; the running slot is untouched
};

class Sha256 {
public:
  virtual ~Sha256() {}
  virtual void begin() = 0;
  virtual void update(const uint8_t* data, size_t n) = 0;
  virtual void finish(uint8_t out[32]) = 0;
};

class Ed25519Verifier {
public:
  virtual ~Ed25519Verifier() {}
  virtual bool verify(const uint8_t sig[64], const uint8_t* msg, size_t n, const uint8_t pub[32]) = 0;
};

// Events for logs / display / the admin console.
class Reporter {
public:
  virtual ~Reporter() {}
  virtual void event(const char* what, uint32_t a, uint32_t b) = 0;
};

// What the update needs from the repeater and the tunnel.
class Host {
public:
  virtual ~Host() {}
  // Send a control payload (subtype byte first) through the tunnel. False = no room, retry later.
  virtual bool send(const uint8_t* payload, size_t len) = 0;
  // True when nothing is queued for transmission (inject/TX queues empty, no packet in the air).
  virtual bool radioQuiet() = 0;
  virtual void reboot() = 0;
  // G: true when a flash write may happen now without costing radio packets (the radio loop sees no
  // TX/RX/channel activity and nothing is queued). The receiver only asks the server for more data when
  // this is true; a flash erase or program stalls both cores (cache off), so it is moved to quiet moments.
  virtual bool flashWindowOpen() = 0;
};

// State of the running image, for the rollback validator.
enum class ResetKind : uint8_t { Normal, PowerOn, Fault };  // Fault = panic, watchdog, brownout
class ImageState {
public:
  virtual ~ImageState() {}
  virtual bool pendingVerify() = 0;      // booted from a freshly installed, not yet confirmed image
  virtual bool markValid() = 0;          // esp_ota_mark_app_valid_cancel_rollback
  virtual void rollbackAndReboot() = 0;  // esp_ota_mark_app_invalid_rollback_and_reboot
  virtual ResetKind lastReset() = 0;
};

}  // namespace ota
}  // namespace maarse
