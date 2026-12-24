#pragma once
// Reconnect delay ladder with jitter, used for Wi-Fi and for the tunnel. Pure logic.

#include <stdint.h>

namespace maarse {
namespace net {

// Delay that doubles after each failure up to a maximum.
class Backoff {
  uint8_t _step = 0;
  uint32_t _lo, _hi;

public:
  // Sets the shortest and longest delay in milliseconds.
  // Delay grows 1x, 2x, 4x ... of `minMs` up to `maxMs`.
  Backoff(uint32_t minMs, uint32_t maxMs) : _lo(minMs), _hi(maxMs) {}
  // Starts again at the shortest delay.
  void reset() { _step = 0; }
  // The number of doublings so far.
  uint8_t step() const { return _step; }
  // Returns the delay for the failure that just happened; `rnd` adds up to 20 % jitter.
  uint32_t next(uint32_t rnd) {
    uint64_t d = (uint64_t)_lo << (_step < 16 ? _step : 16);
    if (d > _hi) d = _hi;
    else if (_step < 255) _step++;
    uint32_t base = (uint32_t)d;
    return base + (base / 5 ? rnd % (base / 5 + 1) : 0);
  }
};

}  // namespace net
}  // namespace maarse
