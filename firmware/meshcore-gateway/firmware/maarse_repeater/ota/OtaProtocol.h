#pragma once
// Må:rse repeater overlay: firmware update (OTA) control messages carried in the backbone tunnel.
//
// Transport: KISS control command 0x0A (net/KissShim.h, kiss::CMD_MAARSE_CTRL). KissShim::handleControl
// receives the payload "subtype byte + data" (d[0] = subtype, 0x10..0x1F is the OTA range); the
// stage E glue passes exactly that payload to OtaReceiver::onMessage and sends replies with
// emit(CMD_MAARSE_CTRL, ...) through Host::send. Plain C++ (no Arduino, no ESP-IDF): unit-tested natively.
//
// The signed manifest is EXACTLY the one maarse-crypto/src/ota.rs produces for every Må:rse board
// (112 bytes, "MOTA", Ed25519 over "maarse/firmware/v1" | bytes 0..48), so the release workflow
// and `maarse-sign` need no new signature scheme. Only two things are new, see stage-f-report.md:
// board IDs for the hybrid repeater images and flags bit 0 (signed downgrade).
#include <stddef.h>
#include <stdint.h>

namespace maarse {
namespace ota {

// Tunnel control subtypes (reserved range 0x10..0x1F in net/KissShim.h).
static const uint8_t SUB_OFFER = 0x10;   // server -> radio: manifest[112]
static const uint8_t SUB_GET = 0x11;     // radio -> server: offset u32, len u16
static const uint8_t SUB_CHUNK = 0x12;   // server -> radio: offset u32, data[]
static const uint8_t SUB_DONE = 0x13;    // radio -> server: version u32 (image verified and staged)
static const uint8_t SUB_STATUS = 0x14;  // server -> radio: empty = query; radio -> server: StatusMsg
static const uint8_t SUB_ERROR = 0x1F;   // both ways: code u8 [, detail u32]

enum ErrCode : uint8_t {
  ERR_NONE = 0,
  ERR_BAD_MANIFEST = 1,
  ERR_BAD_SIGNATURE = 2,
  ERR_WRONG_BOARD = 3,
  ERR_NOT_NEWER = 4,
  ERR_TOO_LARGE = 5,
  ERR_DISABLED = 6,     // ota.allow_remote = off
  ERR_BUSY = 7,         // already updating or an image is staged
  ERR_NOT_PAIRED = 8,   // ota.allow_remote = paired and the sender is not the paired server
  ERR_BAD_CHUNK = 9,    // chunk runs past the end of the image
  ERR_HASH_MISMATCH = 10,
  ERR_FLASH = 11,
  ERR_TIMEOUT = 12,
  ERR_SERVER_ABORT = 13,
  ERR_NO_KEY = 14,      // no release key built in: remote update is impossible
  ERR_BAD_MESSAGE = 15,
};

// Board IDs. 1..4 are the Må:rse firmware boards of maarse-crypto/src/ota.rs (never valid here).
static const uint16_t BOARD_HELTEC_V4_HYBRID = 5;      // heltec_v4_maarse_repeater (OLED)
static const uint16_t BOARD_HELTEC_V4_HYBRID_TFT = 6;  // heltec_v4_tft_maarse_repeater

static const size_t MANIFEST_LEN = 112;
static const size_t SIGNED_LEN = 48;
static const uint8_t FLAG_DOWNGRADE = 0x01;  // inside the signed part: this image may replace a newer one
static const uint8_t FLAGS_KNOWN = FLAG_DOWNGRADE;
static const size_t MSG_MAX_CHUNK = 400;     // data bytes per CHUNK (KISS frame limit is 512)

struct Manifest {
  uint8_t flags;
  uint16_t board;
  uint32_t version;  // major << 16 | minor << 8 | patch
  uint32_t size;
  uint8_t sha256[32];
  uint8_t signature[64];
};

// Parses and structurally checks 112 bytes (magic, format 1, size > 0, known flags). No crypto.
bool parseManifest(const uint8_t* b, size_t len, Manifest& out);
// The message the Ed25519 signature covers: "maarse/firmware/v1" | manifest[0..48). Returns 66.
size_t signedMessage(const uint8_t manifest[MANIFEST_LEN], uint8_t out[66]);

struct StatusMsg {
  uint8_t state;     // OtaReceiver::State
  uint8_t lastError; // ErrCode
  uint8_t pending;   // 1 = the running image is still pending verify
  uint8_t allow;     // 0 off, 1 paired, 2 any
  uint32_t runningVersion;
  uint32_t offeredVersion;
  uint32_t offset;   // bytes received so far
  uint32_t size;
};

// Encoders write the full payload (subtype byte first) and return its length, 0 if cap too small.
size_t encodeOffer(uint8_t* buf, size_t cap, const uint8_t manifest[MANIFEST_LEN]);
size_t encodeGet(uint8_t* buf, size_t cap, uint32_t offset, uint16_t len);
size_t encodeChunk(uint8_t* buf, size_t cap, uint32_t offset, const uint8_t* data, size_t n);
size_t encodeDone(uint8_t* buf, size_t cap, uint32_t version);
size_t encodeStatus(uint8_t* buf, size_t cap, const StatusMsg& s);
size_t encodeStatusQuery(uint8_t* buf, size_t cap);
size_t encodeError(uint8_t* buf, size_t cap, uint8_t code, uint32_t detail, bool withDetail);

// Decoders take the full payload (subtype byte first). False = wrong subtype or length.
bool decodeGet(const uint8_t* p, size_t len, uint32_t& offset, uint16_t& n);
bool decodeChunk(const uint8_t* p, size_t len, uint32_t& offset, const uint8_t*& data, size_t& n);
bool decodeDone(const uint8_t* p, size_t len, uint32_t& version);
bool decodeStatus(const uint8_t* p, size_t len, StatusMsg& s);
bool decodeError(const uint8_t* p, size_t len, uint8_t& code, uint32_t& detail, bool& hasDetail);

}  // namespace ota
}  // namespace maarse
