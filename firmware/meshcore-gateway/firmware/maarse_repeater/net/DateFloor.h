#pragma once
// Må:rse repeater overlay: floor date for the tunnel certificate check while no clock is available.
// A LAN-only server means no SNTP, so the real date is unknown; but a certificate that had already expired
// when this firmware was built is certainly expired. Pure functions, unit-tested on the host.

#include <stdint.h>
#include <string.h>

namespace maarse {
namespace net {

// A calendar date.
struct Ymd { int y = 0, m = 0, d = 0; };

// True when date a is earlier than b.
inline bool ymdBefore(const Ymd& a, const Ymd& b) {
  if (a.y != b.y) return a.y < b.y;
  if (a.m != b.m) return a.m < b.m;
  return a.d < b.d;
}

// Parses the compiler's __DATE__ ("Dec 19 2026", the day is space padded: "Dec  9 2026").
inline bool parseCDate(const char* s, Ymd& out) {
  static const char* const mon[12] = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};
  if (!s || strlen(s) < 11) return false;
  int m = -1;
  for (int i = 0; i < 12; i++) if (strncmp(s, mon[i], 3) == 0) m = i + 1;
  if (m < 0) return false;
  int d = 0, y = 0;
  const char* p = s + 4;
  while (*p == ' ') p++;
  while (*p >= '0' && *p <= '9') d = d * 10 + (*p++ - '0');
  while (*p == ' ') p++;
  while (*p >= '0' && *p <= '9') y = y * 10 + (*p++ - '0');
  if (d < 1 || d > 31 || y < 2000) return false;
  out.y = y; out.m = m; out.d = d;
  return true;
}

// True when a certificate whose notAfter is `validTo` had already expired at the build date `floor`.
inline bool expiredBeforeFloor(const Ymd& validTo, const Ymd& floor) { return ymdBefore(validTo, floor); }

}  // namespace net
}  // namespace maarse
