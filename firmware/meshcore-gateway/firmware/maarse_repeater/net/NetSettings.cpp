#include "NetSettings.h"

#include <stdio.h>
#include <stdlib.h>

namespace maarse {
namespace net {

// True for an ASCII letter or digit.
static bool alnum(char c) { return (c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z'); }

// True for a DNS name with labels of 1 to 63 letters, digits and inner hyphens.
bool validDnsName(const char* host) {
  size_t n = strlen(host);
  if (n == 0 || n > 253) return false;
  size_t label = 0;
  char prev = '.';
  for (size_t i = 0; i < n; i++) {
    char c = host[i];
    if (c == '.') {
      if (!label || prev == '-') return false;
      label = 0;
    } else if ((!alnum(c) && c != '-') || (!label && c == '-') || ++label > 63) {
      return false;
    }
    prev = c;
  }
  return label && prev != '-';
}

// Wraps a base64 certificate body of 100 to 3000 characters as PEM.
bool pemFromBody(const char* body, char* out, size_t cap) {
  static const char head[] = "-----BEGIN CERTIFICATE-----\n";
  static const char tail[] = "-----END CERTIFICATE-----\n";
  size_t n = strlen(body);
  if (n < 100 || n > 3000) return false;
  for (size_t i = 0; i < n; i++) {
    char c = body[i];
    if (!alnum(c) && c != '+' && c != '/' && c != '=') return false;
  }
  size_t need = sizeof(head) - 1 + n + (n + 63) / 64 + sizeof(tail);
  if (need > cap) return false;
  size_t o = 0;
  memcpy(out, head, sizeof(head) - 1);
  o += sizeof(head) - 1;
  for (size_t i = 0; i < n; i += 64) {
    size_t k = n - i < 64 ? n - i : 64;
    memcpy(out + o, body + i, k);
    o += k;
    out[o++] = '\n';
  }
  memcpy(out + o, tail, sizeof(tail));  // includes the terminating NUL
  return true;
}

}  // namespace net
}  // namespace maarse
