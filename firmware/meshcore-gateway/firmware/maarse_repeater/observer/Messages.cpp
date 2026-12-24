#include "Messages.h"
#include <cstdio>
#include "Codec.h"
#include "Json.h"

namespace maarse {
namespace obs {

// Turns days since 1970 into year, month and day.
// days since 1970-01-01 -> civil date (Howard Hinnant)
static void civil(int64_t z, int& y, unsigned& m, unsigned& d) {
  z += 719468;
  int64_t era = (z >= 0 ? z : z - 146096) / 146097;
  unsigned doe = unsigned(z - era * 146097);
  unsigned yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
  y = int(yoe) + int(era) * 400;
  unsigned doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
  unsigned mp = (5 * doy + 2) / 153;
  d = doy - (153 * mp + 2) / 5 + 1;
  m = mp < 10 ? mp + 3 : mp - 9;
  if (m <= 2) y++;
}

// UTC time as ISO text with microseconds.
std::string isoTimestamp(const Stamp& t) {
  int y; unsigned mo, d;
  civil(t.unixSecs / 86400, y, mo, d);
  unsigned s = t.unixSecs % 86400;
  char b[48];
  snprintf(b, sizeof b, "%04d-%02u-%02uT%02u:%02u:%02u.%06u+00:00", y, mo, d, s / 3600, s / 60 % 60, s % 60,
           t.micros > 999999 ? 999999u : t.micros);
  return b;
}
// Time of day as hh:mm:ss.
std::string timeOfDay(const Stamp& t) {
  unsigned s = t.unixSecs % 86400;
  char b[16];
  snprintf(b, sizeof b, "%02u:%02u:%02u", s / 3600, s / 60 % 60, s % 60);
  return b;
}
// Date as dd/mm/yyyy.
std::string dateDmy(const Stamp& t) {
  int y; unsigned mo, d;
  civil(t.unixSecs / 86400, y, mo, d);
  char b[16];
  snprintf(b, sizeof b, "%02u/%02u/%04d", d, mo, y);
  return b;
}

// A number as text.
static std::string istr(int v) { return std::to_string(v); }

// The status message; statistics below their minimum are left out.
std::string buildStatusJson(const Origin& o, const Stamp& t, bool online, const StatusInfo& i) {
  JsonObj j;
  j.str("status", online ? "online" : "offline").str("timestamp", isoTimestamp(t)).str("origin", o.name).str("origin_id", o.id);
  j.str("model", i.model).str("firmware_version", i.firmwareVersion).str("radio", i.radio).str("client_version", i.clientVersion);
  if (!i.repeat.empty()) j.str("repeat", i.repeat);
  if (!i.role.empty()) j.str("role", i.role);
  const StatusStats& s = i.stats;
  JsonObj st;
  bool any = false;
  auto add = [&](const char* k, int v, int minOk) { if (v >= minOk) { st.inum(k, v); any = true; } };
  add("battery_mv", s.batteryMv, 0); add("uptime_secs", s.uptimeSecs, 0); add("packets_sent", s.packetsSent, 0);
  add("packets_received", s.packetsReceived, 0); add("errors", s.errors, 0); add("queue_len", s.queueLen, 0);
  if (s.noiseFloor > -999) { st.inum("noise_floor", s.noiseFloor); any = true; }
  add("tx_air_secs", s.txAirSecs, 0); add("rx_air_secs", s.rxAirSecs, 0); add("recv_errors", s.recvErrors, 0);
  add("internal_heap", s.internalHeap, 0);
  if (any) j.raw("stats", st.finish());
  return j.finish();
}

// The packet message; signal figures for received frames and the path for direct routes.
std::string buildPacketJson(const Origin& o, const Stamp& t, bool isTx, const uint8_t* raw, size_t rawLen, const PacketView& p,
                            float snr, int rssi, float score) {
  JsonObj j;
  j.str("timestamp", isoTimestamp(t)).str("hash", toHexUpper(p.hash, 8)).str("origin", o.name).str("type", "PACKET");
  j.str("direction", isTx ? "tx" : "rx").str("time", timeOfDay(t)).str("date", dateDmy(t));
  j.str("len", istr(int(rawLen))).str("packet_type", istr(p.payloadType)).str("route", std::string(1, p.route));
  j.str("payload_len", istr(p.payloadLen)).str("raw", toHexUpper(raw, rawLen)).str("origin_id", o.id);
  if (!isTx) {
    char b[16];
    if (!std::isnan(snr)) { snprintf(b, sizeof b, "%.1f", snr); j.str("SNR", b); }
    if (rssi != kRssiUnknown) j.str("RSSI", istr(rssi));
    if (!std::isnan(score)) j.str("score", istr(int(score * 1000)));
  }
  if (p.direct && p.pathHopCount > 0 && p.pathHashSize > 0) {
    std::string arr = "[";
    for (int h = 0; h < p.pathHopCount; h++) {
      std::string hop;
      for (int b = 0; b < p.pathHashSize && b < 4; b++) {
        size_t idx = size_t(h) * p.pathHashSize + b;
        if (idx >= sizeof p.path) break;
        hop += toHexLower(&p.path[idx], 1);
      }
      if (h) arr += ',';
      jsonEscapeInto(arr, hop);
    }
    j.raw("path", arr + "]");
  }
  return j.finish();
}

// The raw frame message.
std::string buildRawJson(const Origin& o, const Stamp& t, const uint8_t* raw, size_t rawLen) {
  JsonObj j;
  j.str("origin", o.name).str("origin_id", o.id).str("timestamp", isoTimestamp(t)).str("type", "RAW").str("data", toHexUpper(raw, rawLen));
  return j.finish();
}

// The neighbours message with this node's scopes.
std::string buildNeighborsJson(const Origin& o, const Stamp& t, const std::string& selfScopes, const std::string& selfDefault,
                               const std::vector<NeighborEntry>& n, int total, int queried, bool truncated) {
  JsonObj j;
  j.str("timestamp", isoTimestamp(t)).str("origin", o.name).str("origin_id", o.id);
  if (total >= 0) {
    j.inum("total_neighbors", total).inum("queried_neighbors", queried >= 0 ? queried : total).boolean("truncated", truncated);
  }
  JsonObj self;
  self.str("scopes", selfScopes).str("default_scope", selfDefault);
  j.raw("self", self.finish());
  std::string arr = "[";
  for (size_t k = 0; k < n.size(); k++) {
    JsonObj e;
    char b[24];
    snprintf(b, sizeof b, "%g", double(n[k].snr));
    e.str("pubkey", n[k].pubkeyHex).raw("snr", b);
    if (n[k].heardKnown) e.num("heard_secs_ago", n[k].heardSecsAgo); else e.null("heard_secs_ago");
    e.str("scopes", n[k].scopes).str("status", n[k].status);
    if (k) arr += ',';
    arr += e.finish();
  }
  j.raw("neighbors", arr + "]");
  return j.finish();
}

}  // namespace obs
}  // namespace maarse
