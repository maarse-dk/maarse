#include "OtaReceiver.h"

#include <string.h>

namespace maarse {
namespace ota {

// Keeps the dependencies and clears the manifest.
OtaReceiver::OtaReceiver(const ReceiverConfig& cfg, FlashWriter& flash, Clock& clock, Sha256& sha,
                         Ed25519Verifier& verifier, Reporter& reporter, Host& host)
    : _cfg(cfg), _flash(flash), _clock(clock), _sha(sha), _ver(verifier), _rep(reporter), _host(host) {
  memset(_manBytes, 0, sizeof _manBytes);
  memset(&_man, 0, sizeof _man);
}

// Sends an error to the server.
void OtaReceiver::sendError(ErrCode e, uint32_t detail, bool withDetail) {
  uint8_t b[8];
  size_t n = encodeError(b, sizeof b, e, detail, withDetail);
  if (n) _host.send(b, n);  // best effort: the server learns from STATUS if this is dropped
}

// Records and reports a refused offer or command.
void OtaReceiver::reject(ErrCode e) {  // the offer was refused; any running session is untouched
  _lastError = e;
  _rep.event("offer-rejected", e, 0);
  sendError(e, 0, false);
}

// Ends the update with an error and drops a half written image.
void OtaReceiver::fail(ErrCode e, bool tellServer, uint32_t detail, bool withDetail) {
  if (_state == Receiving) _flash.abort();
  _state = Idle;
  _lastError = e;
  _needGet = false;
  _rep.event("failed", e, _written);
  if (tellServer) sendError(e, detail, withDetail);
}

// Sends the status of the receiver and of a trial.
bool OtaReceiver::sendStatus() {
  StatusMsg s;
  const bool trial = _trial && _trial->onTrial();
  s.state = _state; s.lastError = _lastError; s.pending = trial; s.allow = (uint8_t)_allow;
  s.runningVersion = _cfg.runningVersion; s.offeredVersion = _state == Idle ? 0 : _man.version;
  s.offset = _written; s.size = _state == Idle ? 0 : _man.size;
  s.trialLeftS = trial ? (uint16_t)(_trial->secondsLeft() > 0xFFFF ? 0xFFFF : _trial->secondsLeft()) : 0;
  s.board = _cfg.board; s.rolledBack = _trial && _trial->rolledBack();
  uint8_t b[32];
  size_t n = encodeStatus(b, sizeof b, s);
  return n && _host.send(b, n);
}

// The same gate for every command that changes anything (OFFER, CHUNK, KEEP, REVERT).
bool OtaReceiver::allowed(bool fromPaired, ErrCode& why) const {
  if (_allow == AllowRemote::Off) { why = ERR_DISABLED; return false; }
  if (_allow == AllowRemote::Paired && !fromPaired) { why = ERR_NOT_PAIRED; return false; }
  return true;
}

// Notes the link, plans the announcement of a trial or rollback and resumes a download.
void OtaReceiver::onLinkUp() {
  _link = true;
  _lastActivity = _clock.nowMs();
  // Tell the server about a trial in progress, or once about a rollback, without being asked.
  if (_trial && (_trial->onTrial() || (_trial->rolledBack() && !_rolledBackShown))) _announce = true;
  if (_state == Receiving) { _needGet = true; _retries = 0; }  // resume where we stopped
}
// Notes that the link is gone.
void OtaReceiver::onLinkDown() {
  _link = false;
  _lastActivity = _clock.nowMs();
}

// Dispatches one control message from the server.
void OtaReceiver::onMessage(const uint8_t* p, size_t len, bool fromPaired) {
  if (!p || len < 1) return;
  switch (p[0]) {
    case SUB_OFFER: onOffer(p, len, fromPaired); break;
    case SUB_CHUNK: onChunk(p, len, fromPaired); break;
    case SUB_STATUS: if (len == 1) sendStatus(); break;
    case SUB_KEEP: if (len == 1) onKeep(fromPaired); else sendError(ERR_BAD_MESSAGE, p[0], true); break;
    case SUB_REVERT: if (len == 1) onRevert(fromPaired); else sendError(ERR_BAD_MESSAGE, p[0], true); break;
    case SUB_ERROR: {
      uint8_t code; uint32_t d; bool has;
      if (decodeError(p, len, code, d, has) && _state == Receiving) fail(ERR_SERVER_ABORT, false);
      break;
    }
    default: sendError(ERR_BAD_MESSAGE, p[0], true); break;
  }
}

// Checks an offer (permission, key, signature, board, size, newer version) and starts the download.
void OtaReceiver::onOffer(const uint8_t* p, size_t len, bool fromPaired) {
  ErrCode why;
  if (!allowed(fromPaired, why)) { reject(why); return; }
  bool zeroKey = true;
  for (int i = 0; i < 32; i++) if (_cfg.pubkey[i]) zeroKey = false;
  if (zeroKey) { reject(ERR_NO_KEY); return; }
  if (len != 1 + MANIFEST_LEN) { reject(ERR_BAD_MANIFEST); return; }
  const uint8_t* mb = p + 1;
  if (_state == Receiving && memcmp(mb, _manBytes, MANIFEST_LEN) == 0) {
    // The same offer again (server reconnected): continue, do not restart.
    _needGet = true; _retries = 0; _lastActivity = _clock.nowMs();
    return;
  }
  if (_trial && _trial->onTrial()) { reject(ERR_TRIAL); return; }  // keep or revert the last update first
  if (_state != Idle) { reject(ERR_BUSY); return; }
  Manifest m;
  if (!parseManifest(mb, len - 1, m)) { reject(ERR_BAD_MANIFEST); return; }
  if (m.board != _cfg.board) { reject(ERR_WRONG_BOARD); return; }
  uint8_t msg[66];
  size_t ml = signedMessage(mb, msg);
  if (!_ver.verify(m.signature, msg, ml, _cfg.pubkey)) { reject(ERR_BAD_SIGNATURE); return; }
  if (m.size > _flash.slotSize()) { reject(ERR_TOO_LARGE); return; }
  if (m.version <= _cfg.runningVersion) { reject(ERR_NOT_NEWER); return; }  // never the same or an older version
  if (!_flash.begin(m.size)) { reject(ERR_FLASH); return; }
  _sha.begin();
  memcpy(_manBytes, mb, MANIFEST_LEN);
  _man = m;
  _written = 0; _requestEnd = 0; _retries = 0; _doneSent = false; _applyRequested = false;
  _quietTracking = false; _dups = 0;
  _wrote = false; _gateSince = 0;
  _state = Receiving; _lastError = ERR_NONE;
  _lastActivity = _clock.nowMs();
  _needGet = true;
  _rep.event("accepted", m.version, m.size);
  trySendGet();
}

// Asks for the next window of data when the pause is over and the flash window is open; gives up when
// it stays closed too long.
void OtaReceiver::trySendGet() {
  if (_state != Receiving || !_link || !_needGet) return;
  const uint32_t now = _clock.nowMs();
  // G: pace the download and keep flash writes out of radio activity. The GET is only sent in a quiet
  // moment and after a short pause, so the chunks (and their sector erases) arrive then.
  if (_wrote && (uint32_t)(now - _lastWriteMs) < _cfg.windowPauseMs) return;
  if (!_host.flashWindowOpen()) {
    _gateWaits++;
    if (_gateSince == 0) _gateSince = now ? now : 1;
    else if ((uint32_t)(now - _gateSince) >= _cfg.gateAbortMs) fail(ERR_TIMEOUT, true);
    return;
  }
  _gateSince = 0;
  uint32_t left = _man.size - _written;
  uint32_t n = left < _cfg.windowBytes ? left : _cfg.windowBytes;
  if (n > 0xFFFF) n = 0xFFFF;
  uint8_t b[8];
  size_t l = encodeGet(b, sizeof b, _written, (uint16_t)n);
  if (_host.send(b, l)) {
    _needGet = false;
    _requestEnd = _written + n;
    _lastGet = _clock.nowMs();
  }
}

// Writes the next chunk in order, asks again after a gap and finishes at the last byte.
void OtaReceiver::onChunk(const uint8_t* p, size_t len, bool fromPaired) {
  if (_state != Receiving) return;
  ErrCode why;
  if (!allowed(fromPaired, why)) { fail(why, true); return; }  // switched off (or not the server) during the transfer
  uint32_t off; const uint8_t* d; size_t n;
  if (!decodeChunk(p, len, off, d, n) || n == 0) return;
  uint32_t now = _clock.nowMs();
  if (off < _written) { _dups++; return; }  // duplicate or overlap: already have it
  if (off > _written) {
    // A gap: a chunk got lost. Ask again from where we are (at most twice a second).
    if (now - _lastReGet >= 500) { _lastReGet = now; _needGet = true; trySendGet(); }
    return;
  }
  if ((uint64_t)_written + n > _man.size) { fail(ERR_BAD_CHUNK, true); return; }
  if (!_flash.write(d, n)) { fail(ERR_FLASH, true); return; }
  _sha.update(d, n);
  _written += (uint32_t)n;
  _wrote = true;
  _lastWriteMs = now;
  _lastActivity = now;
  _retries = 0;
  if (_written == _man.size) { finish(); return; }
  if (_written >= _requestEnd) { _needGet = true; trySendGet(); }
}

// Checks the hash, closes the image, selects it for boot and reports DONE.
void OtaReceiver::finish() {
  uint8_t h[32];
  _sha.finish(h);
  if (memcmp(h, _man.sha256, 32) != 0) { fail(ERR_HASH_MISMATCH, true); return; }
  if (!_flash.end()) { fail(ERR_FLASH, true); return; }
  // Verified: only now may the bootloader be pointed at the new slot.
  if (!_flash.setBootPartition()) { fail(ERR_FLASH, true); return; }
  _state = Staged;
  _quietTracking = false;
  _rep.event("staged", _man.version, _man.size);
  uint8_t b[8];
  size_t n = encodeDone(b, sizeof b, _man.version);
  _doneSent = _host.send(b, n);
}

// Asks for the restart of a staged image.
bool OtaReceiver::applyNow() {
  if (_state != Staged) return false;
  _applyRequested = true;
  return true;
}

// Cancels a download or a staged image.
bool OtaReceiver::abort() {
  if (_state == Receiving) { fail(ERR_SERVER_ABORT, false); return true; }
  if (_state == Staged) { cancelStaged(ERR_SERVER_ABORT); return true; }
  return false;
}

// A verified image was already set as boot partition but the radio has not restarted: take it back.
void OtaReceiver::cancelStaged(ErrCode why) {
  _flash.revertBootPartition();
  _state = Idle;
  _lastError = why;
  _applyRequested = false;
  _rep.event("unstaged", why, 0);
  sendError(why, 0, false);
}

// Confirms the image on trial.
uint8_t OtaReceiver::keepNow() {
  if (!_trial || _state == Reverting) return ERR_NO_TRIAL;  // a REVERT already answered wins
  const uint8_t r = _trial->keep();
  if (r == 0) { _lastError = ERR_NONE; _rep.event("kept", 0, 0); }
  return r;
}

// Plans the rollback after a short delay.
bool OtaReceiver::revertNow() {
  if (!_trial || !_trial->onTrial() || _state == Reverting) return false;
  _state = Reverting;
  _revertAt = _clock.nowMs() + _cfg.revertDelayMs;
  _rep.event("revert", 0, 0);
  return true;
}

// Handles KEEP from the server.
void OtaReceiver::onKeep(bool fromPaired) {
  ErrCode why;
  if (!allowed(fromPaired, why)) { reject(why); return; }
  const uint8_t r = keepNow();
  if (r) { reject((ErrCode)r); return; }
  sendStatus();
}

// Handles REVERT from the server.
void OtaReceiver::onRevert(bool fromPaired) {
  ErrCode why;
  if (!allowed(fromPaired, why)) { reject(why); return; }
  if (!revertNow()) { reject(ERR_NO_TRIAL); return; }
  sendStatus();
}

// Restarts into the staged image.
void OtaReceiver::doReboot() {
  _state = Rebooting;
  _rep.event("reboot", _man.version, 0);
  _host.reboot();
}

// Drives announcements, rollback, timeouts, resends and the restart of a staged image when the radio
// is quiet.
void OtaReceiver::tick() {
  uint32_t now = _clock.nowMs();
  if (_announce && _link && sendStatus()) {
    _announce = false;
    if (_trial && _trial->rolledBack()) _rolledBackShown = true;
  }
  if (_state == Reverting) {
    if ((int32_t)(now - _revertAt) >= 0) {
      _revertAt = now + 60000;  // only reached again if the rollback could not start
      if (!_trial->revert()) { _state = Idle; fail(ERR_FLASH, true); }
    }
    return;
  }
  if (_state == Receiving || _state == Staged) {
    if (_allow == AllowRemote::Off) {  // switched off locally: nothing in flight survives
      if (_state == Receiving) fail(ERR_DISABLED, true); else cancelStaged(ERR_DISABLED);
      return;
    }
  }
  if (_state == Receiving) {
    if (_link) {
      if (_needGet) trySendGet();
      else if (now - _lastGet >= _cfg.requestTimeoutMs && now - _lastActivity >= _cfg.requestTimeoutMs) {
        if (++_retries > _cfg.maxRetries) { fail(ERR_TIMEOUT, true); return; }
        _needGet = true;
        trySendGet();
      }
    } else if (now - _lastActivity >= _cfg.stallAbortMs) {
      fail(ERR_TIMEOUT, false);
    }
  } else if (_state == Staged) {
    if (!_doneSent && _link) {
      uint8_t b[8];
      _doneSent = _host.send(b, encodeDone(b, sizeof b, _man.version));
    }
    if (_applyRequested) { doReboot(); return; }
    if (!_cfg.autoReboot) return;
    if (_host.radioQuiet()) {
      if (!_quietTracking) { _quietTracking = true; _quietSince = now; }
      if (now - _quietSince >= _cfg.quietHoldMs && (_doneSent || !_link)) doReboot();
    } else {
      _quietTracking = false;
    }
  }
}

}  // namespace ota
}  // namespace maarse
