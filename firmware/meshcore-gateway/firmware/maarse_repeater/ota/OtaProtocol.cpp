#include "OtaProtocol.h"

#include <string.h>

namespace maarse {
namespace ota {

// Writes a 32 bit number, low byte first.
static void put32(uint8_t* p, uint32_t v) { p[0] = v; p[1] = v >> 8; p[2] = v >> 16; p[3] = v >> 24; }
// Reads a 32 bit number, low byte first.
static uint32_t get32(const uint8_t* p) { return (uint32_t)p[0] | (uint32_t)p[1] << 8 | (uint32_t)p[2] << 16 | (uint32_t)p[3] << 24; }
static const char CONTEXT[] = "maarse/firmware/v1";  // 18 bytes without the NUL

// Parses a manifest and checks magic, format, flags and size; no signature check.
bool parseManifest(const uint8_t* b, size_t len, Manifest& m) {
  if (!b || len != MANIFEST_LEN || memcmp(b, "MOTA", 4) != 0 || b[4] != 1) return false;
  if ((b[5] & ~FLAGS_KNOWN) != 0) return false;
  m.flags = b[5];
  m.board = (uint16_t)(b[6] | b[7] << 8);
  m.version = get32(b + 8);
  m.size = get32(b + 12);
  memcpy(m.sha256, b + 16, 32);
  memcpy(m.signature, b + 48, 64);
  return m.size != 0;
}

// Builds the bytes the release signature covers.
size_t signedMessage(const uint8_t manifest[MANIFEST_LEN], uint8_t out[66]) {
  memcpy(out, CONTEXT, 18);
  memcpy(out + 18, manifest, SIGNED_LEN);
  return 18 + SIGNED_LEN;
}

// Writes an OFFER message.
size_t encodeOffer(uint8_t* buf, size_t cap, const uint8_t manifest[MANIFEST_LEN]) {
  if (cap < 1 + MANIFEST_LEN) return 0;
  buf[0] = SUB_OFFER;
  memcpy(buf + 1, manifest, MANIFEST_LEN);
  return 1 + MANIFEST_LEN;
}
// Writes a GET message.
size_t encodeGet(uint8_t* buf, size_t cap, uint32_t offset, uint16_t len) {
  if (cap < 7) return 0;
  buf[0] = SUB_GET; put32(buf + 1, offset); buf[5] = (uint8_t)len; buf[6] = (uint8_t)(len >> 8);
  return 7;
}
// Writes a CHUNK message.
size_t encodeChunk(uint8_t* buf, size_t cap, uint32_t offset, const uint8_t* data, size_t n) {
  if (cap < 5 + n || n > MSG_MAX_CHUNK) return 0;
  buf[0] = SUB_CHUNK; put32(buf + 1, offset);
  if (n) memcpy(buf + 5, data, n);
  return 5 + n;
}
// Writes a DONE message.
size_t encodeDone(uint8_t* buf, size_t cap, uint32_t version) {
  if (cap < 5) return 0;
  buf[0] = SUB_DONE; put32(buf + 1, version);
  return 5;
}
// Writes a STATUS message.
size_t encodeStatus(uint8_t* buf, size_t cap, const StatusMsg& s) {
  if (cap < STATUS_LEN) return 0;
  buf[0] = SUB_STATUS; buf[1] = s.state; buf[2] = s.lastError; buf[3] = s.pending; buf[4] = s.allow;
  put32(buf + 5, s.runningVersion); put32(buf + 9, s.offeredVersion);
  put32(buf + 13, s.offset); put32(buf + 17, s.size);
  buf[21] = (uint8_t)s.trialLeftS; buf[22] = (uint8_t)(s.trialLeftS >> 8);
  buf[23] = (uint8_t)s.board; buf[24] = (uint8_t)(s.board >> 8);
  buf[25] = s.rolledBack;
  return STATUS_LEN;
}
// Writes a KEEP message.
size_t encodeKeep(uint8_t* buf, size_t cap) {
  if (cap < 1) return 0;
  buf[0] = SUB_KEEP;
  return 1;
}
// Writes a REVERT message.
size_t encodeRevert(uint8_t* buf, size_t cap) {
  if (cap < 1) return 0;
  buf[0] = SUB_REVERT;
  return 1;
}
// Writes an empty STATUS query.
size_t encodeStatusQuery(uint8_t* buf, size_t cap) {
  if (cap < 1) return 0;
  buf[0] = SUB_STATUS;
  return 1;
}
// Writes an ERROR message with or without detail.
size_t encodeError(uint8_t* buf, size_t cap, uint8_t code, uint32_t detail, bool withDetail) {
  size_t n = withDetail ? 6 : 2;
  if (cap < n) return 0;
  buf[0] = SUB_ERROR; buf[1] = code;
  if (withDetail) put32(buf + 2, detail);
  return n;
}

// Reads a GET message.
bool decodeGet(const uint8_t* p, size_t len, uint32_t& offset, uint16_t& n) {
  if (len != 7 || p[0] != SUB_GET) return false;
  offset = get32(p + 1); n = (uint16_t)(p[5] | p[6] << 8);
  return true;
}
// Reads a CHUNK message.
bool decodeChunk(const uint8_t* p, size_t len, uint32_t& offset, const uint8_t*& data, size_t& n) {
  if (len < 5 || p[0] != SUB_CHUNK || len - 5 > MSG_MAX_CHUNK) return false;
  offset = get32(p + 1); data = p + 5; n = len - 5;
  return true;
}
// Reads a DONE message.
bool decodeDone(const uint8_t* p, size_t len, uint32_t& version) {
  if (len != 5 || p[0] != SUB_DONE) return false;
  version = get32(p + 1);
  return true;
}
// Reads a STATUS message, also the shorter first format.
bool decodeStatus(const uint8_t* p, size_t len, StatusMsg& s) {
  if (len < STATUS_LEN_MIN || p[0] != SUB_STATUS) return false;
  s.state = p[1]; s.lastError = p[2]; s.pending = p[3]; s.allow = p[4];
  s.runningVersion = get32(p + 5); s.offeredVersion = get32(p + 9);
  s.offset = get32(p + 13); s.size = get32(p + 17);
  s.trialLeftS = 0; s.board = 0; s.rolledBack = 0;
  if (len >= STATUS_LEN) {
    s.trialLeftS = (uint16_t)(p[21] | p[22] << 8); s.board = (uint16_t)(p[23] | p[24] << 8); s.rolledBack = p[25];
  }
  return true;
}
// Reads an ERROR message.
bool decodeError(const uint8_t* p, size_t len, uint8_t& code, uint32_t& detail, bool& hasDetail) {
  if ((len != 2 && len != 6) || p[0] != SUB_ERROR) return false;
  code = p[1]; hasDetail = len == 6; detail = hasDetail ? get32(p + 2) : 0;
  return true;
}

}  // namespace ota
}  // namespace maarse
