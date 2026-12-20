// Standalone test of the radio settings file parser.
// Build: cl /std:c++17 /EHsc radio_settings_test.cpp /I ..\app   or   g++ -std=c++17 -I ../app radio_settings_test.cpp
#include "RadioSettings.h"
#include <cstdio>

static int failures = 0;
#define CHECK(cond)                                                      \
  do {                                                                   \
    if (!(cond)) { printf("FAIL line %d: %s\n", __LINE__, #cond); failures++; } \
  } while (0)

int main() {
  LoRaParams p;  // defaults: 869.618 MHz, 62.5 kHz, SF8, CR 4/8, 22 dBm
  CHECK(radiosettings::valid(p));

  CHECK(radiosettings::parse("freq_mhz=869.525\nbw_khz=125\nsf=9\ncr=5\npower_dbm=14\n", p));
  CHECK(p.freq_hz == 869525000 && p.bw_hz == 125000 && p.sf == 9 && p.cr == 5 && p.tx_power == 14);

  // Keys that are missing keep their value, comments and Windows line ends are fine.
  CHECK(radiosettings::parse("# gateway radio\r\nsf=10\r\n", p));
  CHECK(p.sf == 10 && p.freq_hz == 869525000);

  // Fractional bandwidths used by LoRa.
  CHECK(radiosettings::parse("bw_khz=62.5\n", p) && p.bw_hz == 62500);
  CHECK(radiosettings::parse("bw_khz=31.25\n", p) && p.bw_hz == 31250);
  CHECK(radiosettings::parse("bw_khz=7.8\n", p) && p.bw_hz == 7800);

  // Anything outside the limits is refused and changes nothing.
  LoRaParams before = p;
  CHECK(!radiosettings::parse("sf=13\n", p));
  CHECK(!radiosettings::parse("sf=4\n", p));
  CHECK(!radiosettings::parse("cr=9\n", p));
  CHECK(!radiosettings::parse("bw_khz=100\n", p));
  CHECK(!radiosettings::parse("freq_mhz=100\n", p));
  CHECK(!radiosettings::parse("freq_mhz=1000\n", p));
  CHECK(!radiosettings::parse("power_dbm=23\n", p));
  CHECK(!radiosettings::parse("power_dbm=-5\n", p));
  CHECK(!radiosettings::parse("sf=9\nbogus=1\n", p));
  CHECK(!radiosettings::parse("sf\n", p));
  CHECK(!radiosettings::parse("sf=abc\n", p));
  CHECK(!radiosettings::parse("sf=\n", p));
  CHECK(radiosettings::same(p, before));

  // A half-valid file does not apply its valid half.
  CHECK(!radiosettings::parse("sf=7\nbw_khz=100\n", p));
  CHECK(p.sf == before.sf);

  if (failures == 0) printf("radio_settings_test: all checks passed\n");
  return failures == 0 ? 0 : 1;
}
