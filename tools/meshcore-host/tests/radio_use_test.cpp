// Standalone test of RadioUse (rolling hour, per person, kinds, JSON).
// Build: cl /std:c++17 /EHsc radio_use_test.cpp /I ..\app   or   g++ -std=c++17 -I ../app radio_use_test.cpp
#include "RadioUse.h"
#include <cstdio>
#include <cstdlib>
#include <string>

static int failures = 0;
#define CHECK(cond)                                                      \
  do {                                                                   \
    if (!(cond)) { printf("FAIL line %d: %s\n", __LINE__, #cond); failures++; } \
  } while (0)

// MeshCore header byte for a payload type with flood routing (route type 1).
static uint8_t header(uint8_t payload_type) { return (uint8_t)((payload_type << 2) | 1); }

int main() {
  // Packet kinds
  CHECK(RadioUse::kindOf(header(0x02)) == RadioUse::MESSAGE);
  CHECK(RadioUse::kindOf(header(0x05)) == RadioUse::MESSAGE);
  CHECK(RadioUse::kindOf(header(0x04)) == RadioUse::ADVERT);
  CHECK(RadioUse::kindOf(header(0x03)) == RadioUse::ACK);
  CHECK(RadioUse::kindOf(header(0x06)) == RadioUse::OTHER);  // group data is not a chat message
  CHECK(RadioUse::kindOf(header(0x0F)) == RadioUse::OTHER);

  RadioUse use;
  const uint64_t t0 = 1000000;
  // Two people: Anna sends two messages and an advert, Bo one message; one failed send.
  use.sent(t0, "aaaa1111", 1800, header(0x05), true);
  use.sent(t0 + 1000, "aaaa1111", 1800, header(0x02), true);
  use.sent(t0 + 2000, "aaaa1111", 900, header(0x04), true);
  use.sent(t0 + 3000, "bbbb2222", 1800, header(0x05), true);
  use.sent(t0 + 4000, "bbbb2222", 1800, header(0x05), false);
  CHECK(use.windowAirMs(t0 + 5000) == 6300);

  std::string json = use.toJson(t0 + 5000, 1700000000, 42);
  CHECK(json.find("\"airMs\":6300") != std::string::npos);
  CHECK(json.find("\"packets\":4") != std::string::npos);
  CHECK(json.find("\"messages\":3") != std::string::npos);
  CHECK(json.find("\"adverts\":1") != std::string::npos);
  CHECK(json.find("\"failed\":1") != std::string::npos);
  CHECK(json.find("\"heard\":42") != std::string::npos);
  CHECK(json.find("\"person\":\"aaaa1111\",\"airMs\":4500") != std::string::npos);
  CHECK(json.find("\"person\":\"bbbb2222\",\"airMs\":1800") != std::string::npos);
  // 6300 ms of 3 600 000 ms = 0.175 %
  CHECK(json.find("\"percent\":0.175") != std::string::npos);
  CHECK(json.find("\"observedSeconds\":5") != std::string::npos);

  // After an hour the old records are gone, the lifetime counters stay.
  json = use.toJson(t0 + RadioUse::WINDOW_MS + 10000, 1700003610, 42);
  CHECK(json.find("\"total\":{\"airMs\":0") != std::string::npos);
  CHECK(json.find("\"lifetime\":{\"airMs\":6300") != std::string::npos);
  CHECK(json.find("\"people\":[]") != std::string::npos);
  CHECK(json.find("\"observedSeconds\":3600") != std::string::npos);

  // A name with unsafe characters cannot break the JSON.
  RadioUse odd;
  odd.sent(5, "a\"b\\c", 100, header(0x05), true);
  CHECK(odd.toJson(10, 1, 0).find("\"person\":\"abc\"") != std::string::npos);

  // Extra members (the modem's own numbers) are added at the end, and the result stays one object.
  RadioUse more;
  json = more.toJson(0, 1, 0, 10.0, "\"modem\":{\"connected\":true}");
  CHECK(json.find("\"people\":[],\"modem\":{\"connected\":true}}") != std::string::npos);

  // Empty before anything is sent.
  RadioUse none;
  json = none.toJson(0, 1, 0);
  CHECK(json.find("\"observedSeconds\":0") != std::string::npos);
  CHECK(json.find("\"people\":[]") != std::string::npos);

  if (failures == 0) printf("radio_use_test: all checks passed\n");
  return failures == 0 ? 0 : 1;
}
