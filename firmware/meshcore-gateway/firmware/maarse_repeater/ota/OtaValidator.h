#pragma once
// Trial of a freshly installed image (same rule as the Må:rse firmware: maarse-firmware ota.rs, TRIAL_SECS).
// Needs no internet. The tunnel (host) is only used to CONFIRM.
//
// The ESP-IDF bootloader boots a new image as "pending verify". If the device resets for ANY reason before
// the image is marked valid (crash, watchdog, brownout, power cut, plain restart) the bootloader returns to the
// previous slot. On top of that this class:
//   - rolls back at once when the pending boot followed a fault reset,
//   - rolls back when the repeater did not finish its init within initDeadlineMs,
//   - rolls back when the host has not confirmed (KEEP) within trialMs of the boot,
//   - rolls back on the host's REVERT,
//   - marks the image valid ONLY on KEEP, and only when init finished and the main loop is running.
// A healthy-looking loop is NOT enough: the host must have seen the radio work (MQTT, telemetry) and say KEEP.
//
// Thread model: begin(), markInitOk(), loopAlive(), tick() run in the main loop; keep(), revert() and the
// queries may be called from the network task. The phase is atomic.
#include <atomic>
#include "OtaInterfaces.h"
#include "OtaProtocol.h"
namespace maarse {
namespace ota {

// Time limits of the trial.
struct ValidatorConfig {
  uint32_t trialMs = 15UL * 60 * 1000;  // host must confirm within this time after the boot (default 15 minutes)
  uint32_t maxLoopGapMs = 10000;        // KEEP needs a main loop that ran within this time
  uint32_t initDeadlineMs = 90000;      // init not OK by then -> rollback
};

// Keeps a new image on trial until it is confirmed.
class Validator : public TrialControl {
public:
  // Steps of the trial.
  enum Phase : uint8_t { NotPending = 0, Waiting = 1, Validated = 2, RolledBack = 3, Keeping = 4 };
  Validator(const ValidatorConfig& cfg, ImageState& img, Clock& clock, Reporter& rep);
  // Call once at boot (before the loop). Detects pending-verify and a faulty reset.
  void begin();
  // Call when radio, filesystem and mesh init completed successfully.
  void markInitOk() { _initOk.store(true); }
  // Call every pass of the repeater main loop (cheap).
  void loopAlive() { _lastAlive.store(_clock.nowMs()); _aliveSeen.store(true); }
  // Call from the loop about once a second: ends the trial by timeout.
  void tick();
  // The current step.
  Phase phase() const { return (Phase)_phase.load(); }
  // True while the trial is open.
  bool pending() const { Phase p = phase(); return p == Waiting || p == Keeping; }
  // TrialControl name for pending().
  // TrialControl
  bool onTrial() override { return pending(); }
  uint32_t secondsLeft() override;
  // True when a rollback had happened before this start.
  bool rolledBack() override { return _rolledBackAtBoot; }
  uint8_t keep() override;
  bool revert() override;
private:
  void rollback(uint8_t why);
  ValidatorConfig _cfg;
  ImageState& _img; Clock& _clock; Reporter& _rep;
  std::atomic<uint8_t> _phase{NotPending};
  std::atomic<bool> _initOk{false}, _aliveSeen{false};
  std::atomic<uint32_t> _lastAlive{0};
  uint32_t _bootMs = 0;
  bool _rolledBackAtBoot = false;
};

}  // namespace ota
}  // namespace maarse
