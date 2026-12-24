// Observer-format JWT (agessaman/MeshCore observer-firmware-dev JWTHelper.cpp):
//  header  {"alg":"Ed25519","typ":"JWT"} (fixed base64url string)
//  payload {"publicKey":"<UPPER HEX>","aud":..,"iat":..,"exp":..,"owner":..,"client":..,"email":..}
//          (key order as upstream; exp only when lifetime > 0; owner/client/email only when non-empty)
//  token   header.payload.<signature as UPPERCASE hex, 128 chars>   (not base64url)
//  MQTT username "v1_<PUBLIC KEY UPPER HEX>", password = token.
#pragma once
#include <string>
#include "Interfaces.h"

namespace maarse {
namespace obs {

// The claims of the token.
struct JwtClaims {
  std::string audience;
  uint32_t issuedAt = 0;
  uint32_t lifetimeSecs = 86400;  // 0 = no exp claim
  std::string owner, client, email;
};

extern const char kJwtHeaderB64[];

// Returns false when the signer's self-check fails or the payload is too large (> 381 JSON bytes, as upstream).
bool createJwt(Signer& signer, const JwtClaims& claims, std::string& tokenOut, const char** why = nullptr);
std::string mqttUsernameForKey(const uint8_t pub[32]);  // "v1_" + UPPER HEX

}  // namespace obs
}  // namespace maarse
