#pragma once
// Interfaces between the Arduino-free OTA core and the device (OtaEsp32.*) or the test fakes.
#include <stddef.h>
#include <stdint.h>

namespace maarse {
namespace ota {

// Millisecond clock.
class Clock {
public:
  // Allows deletion through the interface.
  virtual ~Clock() {}
  virtual uint32_t nowMs() = 0;  // wraps after 49 days; the core only uses differences
};

// Writes the new image into the INACTIVE slot, strictly sequentially.
class FlashWriter {
public:
  // Allows deletion through the interface.
  virtual ~FlashWriter() {}
  virtual uint32_t slotSize() = 0;          // largest image that fits
  virtual bool begin(uint32_t imageSize) = 0;
  virtual bool write(const uint8_t* data, size_t n) = 0;
  virtual bool end() = 0;                   // finalise; the platform validates the image header
  virtual bool setBootPartition() = 0;      // only called after the SHA-256 matched (signature checked at the offer)
  virtual void abort() = 0;                 // drop a half-written image; the running slot is untouched
  // Undo setBootPartition() before the restart (the update was cancelled): boot the running slot again.
  virtual bool revertBootPartition() = 0;
};

// A running SHA-256.
class Sha256 {
public:
  // Allows deletion through the interface.
  virtual ~Sha256() {}
  virtual void begin() = 0;
  virtual void update(const uint8_t* data, size_t n) = 0;
  virtual void finish(uint8_t out[32]) = 0;
};

// Ed25519 signature check.
class Ed25519Verifier {
public:
  // Allows deletion through the interface.
  virtual ~Ed25519Verifier() {}
  virtual bool verify(const uint8_t sig[64], const uint8_t* msg, size_t n, const uint8_t pub[32]) = 0;
};

// Events for logs / display / the admin console.
class Reporter {
public:
  // Allows deletion through the interface.
  virtual ~Reporter() {}
  virtual void event(const char* what, uint32_t a, uint32_t b) = 0;
};

// What the update needs from the repeater and the tunnel.
class Host {
public:
  // Allows deletion through the interface.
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
// State of the running image and rollback.
class ImageState {
public:
  // Allows deletion through the interface.
  virtual ~ImageState() {}
  virtual bool pendingVerify() = 0;      // booted from a freshly installed, not yet confirmed image
  virtual bool markValid() = 0;          // esp_ota_mark_app_valid_cancel_rollback
  virtual void rollbackAndReboot() = 0;  // esp_ota_mark_app_invalid_rollback_and_reboot
  virtual ResetKind lastReset() = 0;
  virtual bool rolledBack() = 0;         // the bootloader fell back to this image after a failed trial
};

// What the receiver needs from the boot validation (implemented by Validator). The tunnel commands KEEP and
// REVERT end the trial of a freshly installed image; with no answer the trial ends by itself with a rollback.
class TrialControl {
public:
  // Allows deletion through the interface.
  virtual ~TrialControl() {}
  virtual bool onTrial() = 0;                 // the running image has not been confirmed yet
  virtual uint32_t secondsLeft() = 0;         // until the trial ends with a rollback (0 = no trial)
  virtual bool rolledBack() = 0;              // the previous update was rolled back to this image
  // 0 = confirmed; else an ErrCode value (ERR_NO_TRIAL, ERR_NOT_READY, ERR_FLASH).
  virtual uint8_t keep() = 0;
  // Roll back to the previous firmware now (restarts; returns only if that failed). False = no trial.
  virtual bool revert() = 0;
};

}  // namespace ota
}  // namespace maarse
