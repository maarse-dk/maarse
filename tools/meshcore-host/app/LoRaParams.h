#pragma once
#include <cstdint>

// Radio settings of the gateway modem. The defaults are the EU/DK narrow MeshCore preset.
struct LoRaParams {
  uint32_t freq_hz = 869618000;  // EU/DK narrow
  uint32_t bw_hz = 62500;
  uint8_t sf = 8;
  uint8_t cr = 8;
  uint8_t preamble = 16;
  int8_t tx_power = 22;
};
