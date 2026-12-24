#pragma once
// RadioUse: how much LoRa time the gateway radio has used, in total and per person, over a
// rolling hour. No dependencies besides the standard library, so it can be tested on its own
// (tools/meshcore-host/tests/radio_use_test.cpp).
//
// The MeshCore modem has no counter for time on air (its "airtime" command only estimates one
// packet), so the worker adds up the estimate for every packet it has sent. The legal limit in
// the EU 869.4-869.65 MHz band is 10 % per device and hour, which is what the dashboard shows.

#include <cstdint>
#include <cstdio>
#include <deque>
#include <map>
#include <string>

// Time on air of the gateway radio over a rolling hour, in total, per kind of packet and per person.
class RadioUse {
public:
  static constexpr uint64_t WINDOW_MS = 3600ull * 1000ull;

  // MeshCore payload types (Packet.h) grouped for the dashboard.
  enum Kind : uint8_t { OTHER = 0, MESSAGE = 1, ADVERT = 2, ACK = 3 };

  // First byte of a MeshCore packet: route type in bits 0-1, payload type in bits 2-5.
  static Kind kindOf(uint8_t header) {
    switch ((header >> 2) & 0x0F) {
      case 0x02:  // TXT_MSG: direct text message
      case 0x05:  // GRP_TXT: channel text message
        return MESSAGE;
      case 0x04:  // ADVERT
        return ADVERT;
      case 0x03:  // ACK
        return ACK;
      default:
        return OTHER;
    }
  }

  // One transmission is over. `now_ms` is a monotonic clock, `who` the person (empty when the
  // sender is unknown), `air_ms` the time on air. A failed transmission (modem busy or timed
  // out) did not use air time and is only counted.
  void sent(uint64_t now_ms, const std::string& who, uint32_t air_ms, uint8_t header, bool ok) {
    if (!_started) { _started = true; _first_ms = now_ms; }
    if (!ok) {
      _life_failed++;
      return;
    }
    _records.push_back({now_ms, air_ms, clean(who), kindOf(header)});
    _life_air_ms += air_ms;
    _life_packets++;
    prune(now_ms);
  }

  // The JSON the backbone reads (radio-stats.json). `unix_s` is wall-clock time, `rx` the
  // number of packets heard since the worker started.
  // `extra` is more JSON members (like "modem":{...}) added at the end of the object.
  std::string toJson(uint64_t now_ms, uint64_t unix_s, uint32_t rx, double limit_percent = 10.0,
                     const std::string& extra = std::string()) {
    prune(now_ms);
    struct Sum { uint64_t air_ms = 0; uint32_t packets = 0, messages = 0, adverts = 0, acks = 0, other = 0; };
    Sum total;
    std::map<std::string, Sum> people;
    for (const Record& r : _records) {
      Sum& one = people[r.who];
      for (Sum* s : {&total, &one}) {
        s->air_ms += r.air_ms;
        s->packets++;
        if (r.kind == MESSAGE) s->messages++;
        else if (r.kind == ADVERT) s->adverts++;
        else if (r.kind == ACK) s->acks++;
        else s->other++;
      }
    }
    const uint64_t observed_ms = _started ? (now_ms - _first_ms < WINDOW_MS ? now_ms - _first_ms : WINDOW_MS) : 0;
    char text[512];
    std::string out;
    snprintf(text, sizeof(text),
             "{\"updated\":%llu,\"windowSeconds\":%llu,\"observedSeconds\":%llu,\"limitPercent\":%.1f,"
             "\"total\":{\"airMs\":%llu,\"percent\":%.3f,\"packets\":%u,\"messages\":%u,\"adverts\":%u,\"acks\":%u,\"other\":%u},"
             "\"lifetime\":{\"airMs\":%llu,\"packets\":%u,\"failed\":%u,\"heard\":%u},\"people\":[",
             (unsigned long long)unix_s, (unsigned long long)(WINDOW_MS / 1000), (unsigned long long)(observed_ms / 1000),
             limit_percent, (unsigned long long)total.air_ms, percent(total.air_ms), total.packets, total.messages,
             total.adverts, total.acks, total.other,
             (unsigned long long)_life_air_ms, _life_packets, _life_failed, rx);
    out += text;
    bool first = true;
    for (const auto& [who, sum] : people) {
      if (who.empty()) continue;
      snprintf(text, sizeof(text),
               "%s{\"person\":\"%s\",\"airMs\":%llu,\"percent\":%.3f,\"packets\":%u,\"messages\":%u}",
               first ? "" : ",", who.c_str(), (unsigned long long)sum.air_ms, percent(sum.air_ms), sum.packets,
               sum.messages);
      out += text;
      first = false;
    }
    out += "]";
    if (!extra.empty()) out += "," + extra;
    out += "}\n";
    return out;
  }

  // Time on air in the last hour, in milliseconds (all people together).
  uint64_t windowAirMs(uint64_t now_ms) {
    prune(now_ms);
    uint64_t sum = 0;
    for (const Record& r : _records) sum += r.air_ms;
    return sum;
  }

private:
  // One sent packet in the window.
  struct Record { uint64_t at; uint32_t air_ms; std::string who; Kind kind; };

  std::deque<Record> _records;
  uint64_t _life_air_ms = 0;
  uint32_t _life_packets = 0, _life_failed = 0;
  bool _started = false;
  uint64_t _first_ms = 0;

  // Share of the one hour window in percent.
  static double percent(uint64_t air_ms) { return 100.0 * (double)air_ms / (double)WINDOW_MS; }

  // Drops records older than one hour.
  void prune(uint64_t now_ms) {
    while (!_records.empty() && now_ms - _records.front().at >= WINDOW_MS) _records.pop_front();
  }

  // The name ends up inside JSON text: keep letters, digits, dash and underscore.
  static std::string clean(const std::string& who) {
    std::string out;
    for (char c : who)
      if ((c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '-' || c == '_') out += c;
    return out;
  }
};
