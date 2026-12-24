#pragma once
// Radio settings the backbone's dashboard saves for the gateway radio (gateway-radio.txt in the
// worker's data folder): one `key=value` per line. No dependencies besides the standard library,
// so the parser can be tested on its own (tests/radio_settings_test.cpp).
//
//   freq_mhz=869.618    bw_khz=62.5    sf=8    cr=8 (the 8 in 4/8)    power_dbm=22
//
// The limits are what the SX1262 radio and the KISS modem can do. They are not a legal check.

#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <sstream>
#include <string>
#include "LoRaParams.h"

namespace radiosettings {

// True for a bandwidth (Hz) the radio offers.
inline bool validBandwidthHz(uint32_t bw_hz) {
  static const uint32_t allowed[] = {7800, 10400, 15600, 20800, 31250, 41700, 62500, 125000, 250000, 500000};
  for (uint32_t a : allowed) if (a == bw_hz) return true;
  return false;
}

// 150-960 MHz is the range of the SX1262; the modem takes the power as an unsigned byte, so 0-22 dBm.
inline bool valid(const LoRaParams& p) {
  return p.freq_hz >= 150000000u && p.freq_hz <= 960000000u && validBandwidthHz(p.bw_hz) && p.sf >= 5 && p.sf <= 12 &&
         p.cr >= 5 && p.cr <= 8 && p.tx_power >= 0 && p.tx_power <= 22;
}

// Reads the file text on top of `out` (keys that are missing keep their value). Returns false and
// leaves `out` untouched when a line is not understood or the result is outside the limits.
inline bool parse(const std::string& text, LoRaParams& out) {
  LoRaParams p = out;
  std::istringstream lines(text);
  std::string line;
  while (std::getline(lines, line)) {
    while (!line.empty() && (line.back() == '\r' || line.back() == ' ')) line.pop_back();
    if (line.empty() || line[0] == '#') continue;
    const size_t eq = line.find('=');
    if (eq == std::string::npos) return false;
    const std::string key = line.substr(0, eq), value = line.substr(eq + 1);
    char* end = nullptr;
    const double number = std::strtod(value.c_str(), &end);
    if (value.empty() || end == value.c_str() || *end != '\0') return false;
    if (key == "freq_mhz") p.freq_hz = (uint32_t)std::llround(number * 1e6);
    else if (key == "bw_khz") p.bw_hz = (uint32_t)std::llround(number * 1e3);
    else if (key == "sf") p.sf = (uint8_t)number;
    else if (key == "cr") p.cr = (uint8_t)number;
    else if (key == "power_dbm") p.tx_power = (int8_t)number;
    else return false;
  }
  if (!valid(p)) return false;
  out = p;
  return true;
}

// True when two settings have the same frequency, bandwidth, spreading factor, coding rate and power (preamble not compared).
inline bool same(const LoRaParams& a, const LoRaParams& b) {
  return a.freq_hz == b.freq_hz && a.bw_hz == b.bw_hz && a.sf == b.sf && a.cr == b.cr && a.tx_power == b.tx_power;
}

}  // namespace radiosettings
