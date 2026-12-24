#pragma once
// Må:rse repeater overlay: pure scheduling rules that keep flash work and injected traffic away from
// the mesh loop (stage G). Header-only, no Arduino/MeshCore dependencies, unit-tested on the host.
//
// Why: on the ESP32-S3 every SPI flash erase or program disables the instruction cache of BOTH cores, so
// the radio loop and non-IRAM interrupt handlers stall for its duration, whichever task started it.
// The stall cannot be removed, only moved to moments when the radio has nothing to do.

#include <atomic>
#include <stdint.h>

namespace maarse {

// Samples "the radio was busy" from the loop task; any task may ask whether it has been quiet for a while.
// Busy = something queued for TX, an injected packet pending, or the radio is in the middle of a receive.
class BusyTracker {
  std::atomic<uint32_t> _lastBusy{0};
  std::atomic<bool> _seen{false};

public:
  // Notes the time when the radio is busy.
  void sample(bool busy, uint32_t nowMs) {
    if (busy) {
      _lastBusy.store(nowMs);
      _seen.store(true);
    }
  }
  // True when the radio was never busy or not for holdMs.
  bool quietFor(uint32_t nowMs, uint32_t holdMs) const {
    return !_seen.load() || (uint32_t)(nowMs - _lastBusy.load()) >= holdMs;
  }
};

// Admission rule for packets injected by the server. The inject path takes packets from the same
// pool the dispatcher needs for received and forwarded traffic, so it must leave room: at most
// `outboundCap` packets waiting for TX, and at least `reserve` free pool slots (a quarter of 32).
constexpr int kInjectOutboundCap = 6;
// Free packet pool slots that injected packets must leave for radio traffic.
constexpr int kPoolReserve = 8;
// True when another packet may be injected: at most outboundCap waiting and more than reserve free
// slots.
inline bool injectAdmitted(int outboundTotal, int freeSlots, int outboundCap = kInjectOutboundCap,
                           int reserve = kPoolReserve) {
  return outboundTotal <= outboundCap && freeSlots > reserve;
}

// Decides when a job that writes flash (config save) may run on the loop task.
//  - runs when the radio has been quiet for `quietHoldMs`,
//  - or when the job has waited `maxDeferMs` (a config save must not wait forever),
//  - never closer than `minGapMs` to the previous flash job (rate limit: one erase/GC burst at a time).
// Jobs that do not touch flash are not subject to this.
struct FlashJobGate {
  uint32_t quietHoldMs = 250;
  uint32_t maxDeferMs = 3000;
  uint32_t minGapMs = 1000;
  uint32_t lastRunMs = 0;
  bool ranBefore = false;

  // True when a flash job may run now: not within minGapMs of the last one, and the radio quiet or the
  // job waited maxDeferMs.
  bool mayRun(uint32_t nowMs, uint32_t queuedAtMs, bool radioQuietNow) const {
    if (ranBefore && (uint32_t)(nowMs - lastRunMs) < minGapMs) return false;
    if (radioQuietNow) return true;
    return (uint32_t)(nowMs - queuedAtMs) >= maxDeferMs;
  }
  // Records that a flash job ran.
  void noteRun(uint32_t nowMs) { lastRunMs = nowMs; ranBefore = true; }
};

// Remembers when flash was last written so HTTP serving can stay out of the way.
class FlashActivity {
  std::atomic<uint32_t> _last{0};
  std::atomic<bool> _any{false};

public:
  // Records a flash write.
  void note(uint32_t nowMs) { _last.store(nowMs); _any.store(true); }
  // True when flash was written less than withinMs ago.
  bool recent(uint32_t nowMs, uint32_t withinMs) const {
    return _any.load() && (uint32_t)(nowMs - _last.load()) < withinMs;
  }
};

// The one shared instance: OTA chunk writes and config saves note here, the HTTP task reads it.
inline FlashActivity& flashActivity() {
  static FlashActivity a;
  return a;
}

}  // namespace maarse
