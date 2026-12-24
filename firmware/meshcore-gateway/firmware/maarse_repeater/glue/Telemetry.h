#pragma once
// Må:rse repeater overlay: runtime telemetry for the first hardware test. Plain C++ (no Arduino):
// the device glue fills the struct, this header formats it (JSON for maarse.status and /api/status,
// one short log line every 60 s) and tracks the longest gap between two main-loop passes.

#include <stdint.h>
#include <stdio.h>
#include <string>

#include "../observer/Json.h"

namespace maarse {
namespace glue {

// Runtime figures reported in the status and the telemetry line.
struct Telemetry {
  uint32_t uptimeS = 0;
  // heap (internal RAM)
  uint32_t heapFree = 0, heapMinFree = 0, heapMaxAlloc = 0;
  uint32_t psramFree = 0;          // external RAM, 0 when absent
  // stack high-water marks: bytes that were never used (smaller = closer to overflow)
  uint32_t loopStackFree = 0, netStackFree = 0;
  // main-loop scheduling: longest time between two loop() passes
  uint32_t loopMaxGapMs = 0;       // since boot
  uint32_t loopMaxGapWindowMs = 0; // since the previous report
  // dropped / lost counters
  uint32_t rxDroppedTap = 0;       // RX tap ring overwrites (NetTask too slow)
  uint32_t txDroppedTap = 0;       // TX tap ring overwrites
  uint32_t injectDropped = 0, injectBad = 0, injectPoolWait = 0;
  uint32_t rxDroppedOffline = 0;
  uint32_t observerDropped = 0;    // MQTT messages dropped (queues full)
  uint32_t observerPublished = 0;
  // state
  uint8_t otaState = 255;          // esp_ota_img_states_t of the running slot; 254 = undefined, 255 = not available
};

// The telemetry figures as JSON.
inline std::string telemetryJson(const Telemetry& t) {
  return obs::JsonObj()
      .num("uptime_s", t.uptimeS)
      .num("heap_free", t.heapFree).num("heap_min_free", t.heapMinFree).num("heap_max_alloc", t.heapMaxAlloc).num("psram_free", t.psramFree)
      .num("loop_stack_free", t.loopStackFree).num("net_stack_free", t.netStackFree)
      .num("loop_max_gap_ms", t.loopMaxGapMs).num("loop_max_gap_window_ms", t.loopMaxGapWindowMs)
      .num("rx_dropped_tap", t.rxDroppedTap).num("tx_dropped_tap", t.txDroppedTap)
      .num("inject_dropped", t.injectDropped).num("inject_bad", t.injectBad).num("inject_pool_wait", t.injectPoolWait)
      .num("rx_dropped_offline", t.rxDroppedOffline)
      .num("observer_dropped", t.observerDropped).num("observer_published", t.observerPublished)
      .num("ota_state", t.otaState)
      .finish();
}

// One short telemetry log line, cut to fit a 288 byte buffer.
inline std::string telemetryLine(const Telemetry& t) {
  char b[288];
  snprintf(b, sizeof b,
           "[tele] up=%lus heap=%lu min=%lu maxblk=%lu psram=%lu stk loop=%lu net=%lu gap=%lums/%lums drop rx=%lu tx=%lu inj=%lu obs=%lu",
           (unsigned long)t.uptimeS, (unsigned long)t.heapFree, (unsigned long)t.heapMinFree,
           (unsigned long)t.heapMaxAlloc, (unsigned long)t.psramFree, (unsigned long)t.loopStackFree, (unsigned long)t.netStackFree,
           (unsigned long)t.loopMaxGapWindowMs, (unsigned long)t.loopMaxGapMs, (unsigned long)t.rxDroppedTap,
           (unsigned long)t.txDroppedTap, (unsigned long)t.injectDropped, (unsigned long)t.observerDropped);
  return b;
}

// Longest time between two calls to tick() (call once per main-loop pass).
class LoopGapTracker {
public:
  // Records the gap since the last call.
  void tick(uint32_t nowMs) {
    if (started_) {
      uint32_t gap = nowMs - last_;
      if (gap > maxAll_) maxAll_ = gap;
      if (gap > maxWindow_) maxWindow_ = gap;
    }
    started_ = true;
    last_ = nowMs;
  }
  // Longest gap since boot.
  uint32_t maxSinceBoot() const { return maxAll_; }
  // Longest gap since the window was reset.
  uint32_t maxWindow() const { return maxWindow_; }
  // Starts a new measuring window.
  void resetWindow() { maxWindow_ = 0; }

private:
  bool started_ = false;
  uint32_t last_ = 0, maxAll_ = 0, maxWindow_ = 0;
};

// Fires once per interval (millis wrap safe).
class IntervalTimer {
public:
  // Sets the interval in milliseconds.
  explicit IntervalTimer(uint32_t everyMs) : every_(everyMs) {}
  // True once per interval; the first call only starts the timer.
  bool due(uint32_t nowMs) {
    if (!armed_) { armed_ = true; next_ = nowMs + every_; return false; }
    if ((int32_t)(nowMs - next_) < 0) return false;
    next_ = nowMs + every_;
    return true;
  }

private:
  uint32_t every_, next_ = 0;
  bool armed_ = false;
};

}  // namespace glue
}  // namespace maarse
