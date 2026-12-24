#if defined(ESP_PLATFORM) || defined(ARDUINO_ARCH_ESP32)
#include "OtaEsp32.h"

#include <ed_25519.h>
#include "esp_system.h"
#include "esp_timer.h"
#include "mbedtls/version.h"

namespace maarse {
namespace ota {

// Milliseconds since start.
uint32_t EspClock::nowMs() { return (uint32_t)(esp_timer_get_time() / 1000); }

// Size of the next update slot, 0 if none.
uint32_t EspFlashWriter::slotSize() {
  const esp_partition_t* p = esp_ota_get_next_update_partition(nullptr);
  return p ? p->size : 0;
}
// Opens the next update slot for sequential writing.
bool EspFlashWriter::begin(uint32_t imageSize) {
  if (_open) abort();
  _part = esp_ota_get_next_update_partition(nullptr);
  if (!_part || imageSize > _part->size) return false;
  // Sequential-write mode: the sectors are erased one by one as the writes advance (a stall of one sector
  // erase at a time, scheduled by the receiver in quiet moments) instead of erasing the whole slot here.
  _open = esp_ota_begin(_part, OTA_WITH_SEQUENTIAL_WRITES, &_handle) == ESP_OK;
  return _open;
}
// Appends image data.
bool EspFlashWriter::write(const uint8_t* data, size_t n) { return _open && esp_ota_write(_handle, data, n) == ESP_OK; }
// Finishes the image and lets the system check it.
bool EspFlashWriter::end() {
  if (!_open) return false;
  _open = false;  // esp_ota_end releases the handle in all cases
  return esp_ota_end(_handle) == ESP_OK;  // also checks the image header and checksum
}
// Selects the written slot for the next start.
bool EspFlashWriter::setBootPartition() { return _part && esp_ota_set_boot_partition(_part) == ESP_OK; }
// Cancels a staged update: erases the image header and selects the running slot as confirmed.
bool EspFlashWriter::revertBootPartition() {
  const esp_partition_t* run = esp_ota_get_running_partition();
  if (!run) return false;
  // 1. Destroy the header of the cancelled image. esp_ota_set_boot_partition() leaves its otadata entry behind, and
  //    a later rollback must never start an image that was cancelled.
  if (_part && _part != run) (void)esp_partition_erase_range(_part, 0, 4096);
  if (esp_ota_set_boot_partition(run) != ESP_OK) return false;
  // 2. That call marks the running (already confirmed) image as NEW, which would put it on trial at the next
  //    restart. Mark it valid again. (Offers are refused during a trial, so it was confirmed before the update.)
  return esp_ota_mark_app_valid_cancel_rollback() == ESP_OK;
}
// Drops an open write.
void EspFlashWriter::abort() {
  if (_open) { esp_ota_abort(_handle); _open = false; }
}

#if MBEDTLS_VERSION_MAJOR >= 3
#define MB_SHA_STARTS(c) mbedtls_sha256_starts(c, 0)
#define MB_SHA_UPDATE(c, d, n) mbedtls_sha256_update(c, d, n)
#define MB_SHA_FINISH(c, o) mbedtls_sha256_finish(c, o)
#else
// SHA-256 start, older mbedTLS name.
#define MB_SHA_STARTS(c) mbedtls_sha256_starts_ret(c, 0)
// SHA-256 update, older mbedTLS name.
#define MB_SHA_UPDATE(c, d, n) mbedtls_sha256_update_ret(c, d, n)
// SHA-256 finish, older mbedTLS name.
#define MB_SHA_FINISH(c, o) mbedtls_sha256_finish_ret(c, o)
#endif
// Starts a new hash.
void EspSha256::begin() { mbedtls_sha256_free(&_ctx); mbedtls_sha256_init(&_ctx); (void)MB_SHA_STARTS(&_ctx); }
// Adds data to the hash.
void EspSha256::update(const uint8_t* d, size_t n) { (void)MB_SHA_UPDATE(&_ctx, d, n); }
// Writes the digest.
void EspSha256::finish(uint8_t out[32]) { (void)MB_SHA_FINISH(&_ctx, out); }

// Checks an Ed25519 signature.
bool EspEd25519::verify(const uint8_t sig[64], const uint8_t* msg, size_t n, const uint8_t pub[32]) {
  return ed25519_verify(sig, msg, n, pub) == 1;
}

// True when the running image is on trial.
bool EspImageState::pendingVerify() {
  esp_ota_img_states_t st;
  const esp_partition_t* run = esp_ota_get_running_partition();
  return run && esp_ota_get_state_partition(run, &st) == ESP_OK && st == ESP_OTA_IMG_PENDING_VERIFY;
}
// Confirms the running image.
bool EspImageState::markValid() { return esp_ota_mark_app_valid_cancel_rollback() == ESP_OK; }
// Marks the image bad and restarts into the previous one.
void EspImageState::rollbackAndReboot() {
  esp_ota_mark_app_invalid_rollback_and_reboot();  // does not return when a previous valid slot exists
  // No previous slot to go back to (or the call failed): a plain restart of a pending image is aborted by the
  // bootloader anyway, which then picks the other slot.
  esp_restart();
}
// True when an image has been marked invalid.
bool EspImageState::rolledBack() { return esp_ota_get_last_invalid_partition() != nullptr; }
// Classifies the last reset as fault, power on or normal.
ResetKind EspImageState::lastReset() {
  switch (esp_reset_reason()) {
    case ESP_RST_PANIC: case ESP_RST_INT_WDT: case ESP_RST_TASK_WDT: case ESP_RST_WDT: case ESP_RST_BROWNOUT:
      return ResetKind::Fault;
    case ESP_RST_POWERON: return ResetKind::PowerOn;
    default: return ResetKind::Normal;
  }
}

}  // namespace ota
}  // namespace maarse
#endif
