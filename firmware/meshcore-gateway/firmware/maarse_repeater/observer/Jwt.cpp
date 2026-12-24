#include "Jwt.h"
#include "Codec.h"
#include "Json.h"

namespace maarse {
namespace obs {

const char kJwtHeaderB64[] = "eyJhbGciOiJFZDI1NTE5IiwidHlwIjoiSldUIn0";

// Builds header.payload.signature signed by the repeater identity, with the signature in hex, and
// checks it.
bool createJwt(Signer& signer, const JwtClaims& c, std::string& out, const char** why) {
  JsonObj o;
  o.str("publicKey", toHexUpper(signer.publicKey(), 32));
  o.str("aud", c.audience);
  o.num("iat", c.issuedAt);
  if (c.lifetimeSecs > 0) o.num("exp", uint64_t(c.issuedAt) + c.lifetimeSecs);
  if (!c.owner.empty()) o.str("owner", c.owner);
  if (!c.client.empty()) o.str("client", c.client);
  if (!c.email.empty()) o.str("email", c.email);
  std::string json = o.finish();
  if (json.size() > 381) { if (why) *why = "payload too large (> 381 bytes: shorten owner, email or audience)"; return false; }
  std::string signing = std::string(kJwtHeaderB64) + "." + base64UrlEncode(reinterpret_cast<const uint8_t*>(json.data()), json.size());
  uint8_t sig[64];
  signer.sign(sig, reinterpret_cast<const uint8_t*>(signing.data()), signing.size());
  if (!signer.verify(sig, reinterpret_cast<const uint8_t*>(signing.data()), signing.size())) {
    if (why) *why = "signer self-check failed";
    return false;
  }
  out = signing + "." + toHexUpper(sig, 64);
  return true;
}

// The MQTT user name: v1_ and the public key in hex.
std::string mqttUsernameForKey(const uint8_t pub[32]) { return "v1_" + toHexUpper(pub, 32); }

}  // namespace obs
}  // namespace maarse
