#pragma once
// ESP32 adapters for the OTA core (only compiled with ESP-IDF / Arduino-ESP32).
#if defined(ESP_PLATFORM) || defined(ARDUINO_ARCH_ESP32)
#include "OtaInterfaces.h"

#include "esp_ota_ops.h"
#include "mbedtls/sha256.h"

namespace maarse {
namespace ota {

// Clock on the ESP timer.
class EspClock : public Clock {
public:
  uint32_t nowMs() override;
};

// esp_ota_begin(..., OTA_WITH_SEQUENTIAL_WRITES): sectors are erased as the writes advance, so
// begin() does not stall for seconds erasing the whole slot.
class EspFlashWriter : public FlashWriter {
public:
  uint32_t slotSize() override;
  bool begin(uint32_t imageSize) override;
  bool write(const uint8_t* data, size_t n) override;
  bool end() override;
  bool setBootPartition() override;
  bool revertBootPartition() override;  // unbootable staged image + boot the running slot again, confirmed
  void abort() override;
private:
  const esp_partition_t* _part = nullptr;
  esp_ota_handle_t _handle = 0;
  bool _open = false;
};

// SHA-256 on mbedTLS.
class EspSha256 : public Sha256 {
public:
  // Prepares the context.
  EspSha256() { mbedtls_sha256_init(&_ctx); }
  // Frees the context.
  ~EspSha256() { mbedtls_sha256_free(&_ctx); }
  void begin() override;
  void update(const uint8_t* data, size_t n) override;
  void finish(uint8_t out[32]) override;
private:
  mbedtls_sha256_context _ctx;
};

// Uses the Ed25519 implementation MeshCore already carries (src/lib/ed25519).
class EspEd25519 : public Ed25519Verifier {
public:
  bool verify(const uint8_t sig[64], const uint8_t* msg, size_t n, const uint8_t pub[32]) override;
};

// Image state from the ESP32 OTA calls.
class EspImageState : public ImageState {
public:
  bool pendingVerify() override;
  bool markValid() override;  // esp_ota_mark_app_valid_cancel_rollback()
  void rollbackAndReboot() override;
  ResetKind lastReset() override;
  bool rolledBack() override;  // esp_ota_get_last_invalid_partition() != null
};

}  // namespace ota
}  // namespace maarse
#endif
