// Base64 / base64url / SHA-1 / hex helpers (no dependencies).
#pragma once
#include <cstddef>
#include <cstdint>
#include <string>

namespace maarse {
namespace obs {

std::string base64Encode(const uint8_t* data, size_t len);     // standard, padded
std::string base64UrlEncode(const uint8_t* data, size_t len);  // URL alphabet, no padding
void sha1(const uint8_t* data, size_t len, uint8_t out[20]);
std::string toHexUpper(const uint8_t* data, size_t len);
std::string toHexLower(const uint8_t* data, size_t len);
bool fromHex(const std::string& hex, uint8_t* out, size_t outLen);

}  // namespace obs
}  // namespace maarse
