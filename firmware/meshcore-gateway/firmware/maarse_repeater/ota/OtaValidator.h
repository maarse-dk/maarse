#pragma once
// Rollback validation for a freshly installed image. Needs no internet and no tunnel.
//
// The ESP-IDF bootloader boots a new image as "pending verify". If the device resets before
// markValid() the bootloader returns to the previous slot, so any reset in the window rolls back.
// This class decides when the image has earned markValid():
//   - the repeater finished its init (markInitOk()),
//   - the main loop has been running continuously for validateAfterMs (loopAlive() each iteration),
//   - the boot was not caused by a fault (panic/watchdog/brownout).
// If init does not finish within initDeadlineMs, or the pending boot followed a fault, it rolls back.
#include "OtaInterfaces.h"

namespace maarse {
namespace ota {

struct ValidatorConfig {
  uint32_t validateAfterMs = 3UL * 60 * 1000;  // default 3 minutes
  uint32_t maxLoopGapMs = 10000;               // a longer pause between loopAlive() calls restarts the count
  uint32_t initDeadlineMs = 90000;             // init not OK by then -> rollback
};

class Validator {
public:
  enum Phase : uint8_t { NotPending = 0, Waiting = 1, Validated = 2, RolledBack = 3 };

  Validator(const ValidatorConfig& cfg, ImageState& img, Clock& clock, Reporter& rep);

  // Call once at boot (before the loop). Detects pending-verify and a faulty reset.
  void begin();
  // Call when radio, filesystem and mesh init completed successfully.
  void markInitOk();
  // Call every pass of the repeater main loop (cheap).
  void loopAlive();
  // Call from the loop (or any periodic place); marks valid or rolls back.
  void tick();

  Phase phase() const { return _phase; }
  bool pending() const { return _phase == Waiting; }

private:
  ValidatorConfig _cfg;
  ImageState& _img; Clock& _clock; Reporter& _rep;
  Phase _phase = NotPending;
  bool _initOk = false;
  uint32_t _bootMs = 0, _aliveSince = 0, _lastAlive = 0;
  bool _aliveStarted = false;
};

}  // namespace ota
}  // namespace maarse
