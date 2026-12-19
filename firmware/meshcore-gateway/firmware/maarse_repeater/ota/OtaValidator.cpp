#include "OtaValidator.h"

namespace maarse {
namespace ota {

Validator::Validator(const ValidatorConfig& cfg, ImageState& img, Clock& clock, Reporter& rep)
    : _cfg(cfg), _img(img), _clock(clock), _rep(rep) {}

void Validator::begin() {
  _bootMs = _clock.nowMs();
  if (!_img.pendingVerify()) { _phase = NotPending; return; }
  _phase = Waiting;
  _rep.event("pending-verify", 0, 0);
  if (_img.lastReset() == ResetKind::Fault) {
    _phase = RolledBack;
    _rep.event("rollback", 1, 0);
    _img.rollbackAndReboot();
  }
}

void Validator::markInitOk() { _initOk = true; }

void Validator::loopAlive() {
  uint32_t now = _clock.nowMs();
  if (_phase != Waiting || !_initOk) return;
  if (!_aliveStarted || now - _lastAlive > _cfg.maxLoopGapMs) {
    _aliveStarted = true;
    _aliveSince = now;
  }
  _lastAlive = now;
}

void Validator::tick() {
  if (_phase != Waiting) return;
  uint32_t now = _clock.nowMs();
  if (!_initOk) {
    if (now - _bootMs >= _cfg.initDeadlineMs) {
      _phase = RolledBack;
      _rep.event("rollback", 2, 0);
      _img.rollbackAndReboot();
    }
    return;
  }
  if (!_aliveStarted) return;
  if (now - _lastAlive > _cfg.maxLoopGapMs) { _aliveStarted = false; return; }  // loop stalled: start over
  if (now - _aliveSince >= _cfg.validateAfterMs) {
    if (_img.markValid()) {
      _phase = Validated;
      _rep.event("validated", 0, 0);
    }  // else retry next tick
  }
}

}  // namespace ota
}  // namespace maarse
