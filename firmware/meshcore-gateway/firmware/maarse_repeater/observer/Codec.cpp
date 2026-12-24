#include "Codec.h"

namespace maarse {
namespace obs {

// Base64 with the given alphabet, optionally padded.
static std::string b64(const uint8_t* d, size_t n, const char* alpha, bool pad) {
  std::string s;
  s.reserve((n + 2) / 3 * 4);
  size_t i = 0;
  for (; i + 2 < n; i += 3) {
    uint32_t v = (uint32_t(d[i]) << 16) | (uint32_t(d[i + 1]) << 8) | d[i + 2];
    s += alpha[v >> 18]; s += alpha[(v >> 12) & 63]; s += alpha[(v >> 6) & 63]; s += alpha[v & 63];
  }
  if (i + 1 == n) {
    uint32_t v = uint32_t(d[i]) << 16;
    s += alpha[v >> 18]; s += alpha[(v >> 12) & 63];
    if (pad) s += "==";
  } else if (i + 2 == n) {
    uint32_t v = (uint32_t(d[i]) << 16) | (uint32_t(d[i + 1]) << 8);
    s += alpha[v >> 18]; s += alpha[(v >> 12) & 63]; s += alpha[(v >> 6) & 63];
    if (pad) s += '=';
  }
  return s;
}

// Standard padded base64.
std::string base64Encode(const uint8_t* d, size_t n) {
  return b64(d, n, "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/", true);
}
// URL-safe base64 without padding.
std::string base64UrlEncode(const uint8_t* d, size_t n) {
  return b64(d, n, "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_", false);
}

// Rotates a 32 bit word left.
static uint32_t rol(uint32_t v, int b) { return (v << b) | (v >> (32 - b)); }

// SHA-1 of a buffer, as the WebSocket handshake needs it.
void sha1(const uint8_t* data, size_t len, uint8_t out[20]) {
  uint32_t h[5] = {0x67452301u, 0xEFCDAB89u, 0x98BADCFEu, 0x10325476u, 0xC3D2E1F0u};
  std::string m(reinterpret_cast<const char*>(data), len);
  m += char(0x80);
  while (m.size() % 64 != 56) m += char(0);
  uint64_t bits = uint64_t(len) * 8;
  for (int i = 7; i >= 0; i--) m += char((bits >> (i * 8)) & 0xFF);
  for (size_t off = 0; off < m.size(); off += 64) {
    uint32_t w[80];
    for (int i = 0; i < 16; i++) {
      const uint8_t* p = reinterpret_cast<const uint8_t*>(m.data()) + off + i * 4;
      w[i] = (uint32_t(p[0]) << 24) | (uint32_t(p[1]) << 16) | (uint32_t(p[2]) << 8) | p[3];
    }
    for (int i = 16; i < 80; i++) w[i] = rol(w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16], 1);
    uint32_t a = h[0], b = h[1], c = h[2], d = h[3], e = h[4];
    for (int i = 0; i < 80; i++) {
      uint32_t f, k;
      if (i < 20) { f = (b & c) | (~b & d); k = 0x5A827999u; }
      else if (i < 40) { f = b ^ c ^ d; k = 0x6ED9EBA1u; }
      else if (i < 60) { f = (b & c) | (b & d) | (c & d); k = 0x8F1BBCDCu; }
      else { f = b ^ c ^ d; k = 0xCA62C1D6u; }
      uint32_t t = rol(a, 5) + f + e + k + w[i];
      e = d; d = c; c = rol(b, 30); b = a; a = t;
    }
    h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e;
  }
  for (int i = 0; i < 5; i++) {
    out[i * 4] = uint8_t(h[i] >> 24); out[i * 4 + 1] = uint8_t(h[i] >> 16);
    out[i * 4 + 2] = uint8_t(h[i] >> 8); out[i * 4 + 3] = uint8_t(h[i]);
  }
}

// Hex text with the given digits.
static std::string hex(const uint8_t* d, size_t n, const char* digits) {
  std::string s;
  s.reserve(n * 2);
  for (size_t i = 0; i < n; i++) { s += digits[d[i] >> 4]; s += digits[d[i] & 15]; }
  return s;
}
// Upper-case hex.
std::string toHexUpper(const uint8_t* d, size_t n) { return hex(d, n, "0123456789ABCDEF"); }
// Lower-case hex.
std::string toHexLower(const uint8_t* d, size_t n) { return hex(d, n, "0123456789abcdef"); }

// The value of a hex digit, -1 otherwise.
static int nib(char c) {
  if (c >= '0' && c <= '9') return c - '0';
  if (c >= 'a' && c <= 'f') return c - 'a' + 10;
  if (c >= 'A' && c <= 'F') return c - 'A' + 10;
  return -1;
}
// Decodes exactly outLen bytes of hex.
bool fromHex(const std::string& s, uint8_t* out, size_t outLen) {
  if (s.size() != outLen * 2) return false;
  for (size_t i = 0; i < outLen; i++) {
    int a = nib(s[i * 2]), b = nib(s[i * 2 + 1]);
    if (a < 0 || b < 0) return false;
    out[i] = uint8_t(a * 16 + b);
  }
  return true;
}

}  // namespace obs
}  // namespace maarse
