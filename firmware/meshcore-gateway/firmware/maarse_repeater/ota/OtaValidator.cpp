#include "OtaValidator.h"
namespace maarse {
namespace ota {

Validator::Validator(const ValidatorConfig& cfg, ImageState& img, Clock& clock, Reporter& rep)
    : _cfg(cfg), _img(img), _clock(clock), _rep(rep) {}

void Validator::begin() {
  _bootMs = _clock.nowMs();
  _rolledBackAtBoot = _img.rolledBack();
  if (!_img.pendingVerify()) { _phase.store(NotPending); return; }
  _phase.store(Waiting);
  _rep.event("pending-verify", 0, 0);
  if (_img.lastReset() == ResetKind::Fault) rollback(1);  // pending image after a panic/watchdog/brownout
}

void Validator::rollback(uint8_t why) {
  uint8_t exp = Waiting;
  if (!_phase.compare_exchange_strong(exp, RolledBack)) return;  // kept or already rolled back
  _rep.event("rollback", why, 0);
  _img.rollbackAndReboot();  // does not return on the device
}

uint32_t Validator::secondsLeft() {
  if (!pending()) return 0;
  const uint32_t el = _clock.nowMs() - _bootMs;
  return el >= _cfg.trialMs ? 0 : (_cfg.trialMs - el + 999) / 1000;
}

void Validator::tick() {
  if (phase() != Waiting) return;
  const uint32_t el = _clock.nowMs() - _bootMs;
  if (!_initOk.load()) {
    if (el >= _cfg.initDeadlineMs) rollback(2);  // init never finished
    return;
  }
  if (el >= _cfg.trialMs) rollback(3);  // the host did not confirm in time
}

uint8_t Validator::keep() {
  uint8_t exp = Waiting;
  if (phase() != Waiting) return ERR_NO_TRIAL;
  if (!_initOk.load() || !_aliveSeen.load() || (uint32_t)(_clock.nowMs() - _lastAlive.load()) > _cfg.maxLoopGapMs) return ERR_NOT_READY;
  if (!_phase.compare_exchange_strong(exp, Keeping)) return ERR_NO_TRIAL;  // lost against a timeout
  if (!_img.markValid()) { _phase.store(Waiting); return ERR_FLASH; }      // try again
  _phase.store(Validated);
  _rep.event("validated", 0, 0);
  return 0;
}

bool Validator::revert() {
  if (phase() != Waiting) return false;
  rollback(4);
  return true;
}

}  // namespace ota
}  // namespace maarse
