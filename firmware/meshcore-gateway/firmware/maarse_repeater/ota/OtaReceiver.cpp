#include "OtaReceiver.h"

#include <string.h>

namespace maarse {
namespace ota {

OtaReceiver::OtaReceiver(const ReceiverConfig& cfg, FlashWriter& flash, Clock& clock, Sha256& sha,
                         Ed25519Verifier& verifier, Reporter& reporter, Host& host)
    : _cfg(cfg), _flash(flash), _clock(clock), _sha(sha), _ver(verifier), _rep(reporter), _host(host) {
  memset(_manBytes, 0, sizeof _manBytes);
  memset(&_man, 0, sizeof _man);
}

void OtaReceiver::sendError(ErrCode e, uint32_t detail, bool withDetail) {
  uint8_t b[8];
  size_t n = encodeError(b, sizeof b, e, detail, withDetail);
  if (n) _host.send(b, n);  // best effort: the server learns from STATUS if this is dropped
}

void OtaReceiver::reject(ErrCode e) {  // the offer was refused; any running session is untouched
  _lastError = e;
  _rep.event("offer-rejected", e, 0);
  sendError(e, 0, false);
}

void OtaReceiver::fail(ErrCode e, bool tellServer, uint32_t detail, bool withDetail) {
  if (_state == Receiving) _flash.abort();
  _state = Idle;
  _lastError = e;
  _needGet = false;
  _rep.event("failed", e, _written);
  if (tellServer) sendError(e, detail, withDetail);
}

void OtaReceiver::sendStatus() {
  StatusMsg s;
  s.state = _state; s.lastError = _lastError; s.pending = _pendingVerify; s.allow = (uint8_t)_allow;
  s.runningVersion = _cfg.runningVersion; s.offeredVersion = _state == Idle ? 0 : _man.version;
  s.offset = _written; s.size = _state == Idle ? 0 : _man.size;
  uint8_t b[24];
  size_t n = encodeStatus(b, sizeof b, s);
  if (n) _host.send(b, n);
}

void OtaReceiver::onLinkUp() {
  _link = true;
  _lastActivity = _clock.nowMs();
  if (_state == Receiving) { _needGet = true; _retries = 0; }  // resume where we stopped
}
void OtaReceiver::onLinkDown() {
  _link = false;
  _lastActivity = _clock.nowMs();
}

void OtaReceiver::onMessage(const uint8_t* p, size_t len, bool fromPaired) {
  if (!p || len < 1) return;
  switch (p[0]) {
    case SUB_OFFER: onOffer(p, len, fromPaired); break;
    case SUB_CHUNK:
      // Chunks of a session are only accepted from the paired/allowed sender: the offer was checked
      // already; a chunk cannot start anything and is hash-checked at the end.
      onChunk(p, len);
      break;
    case SUB_STATUS: if (len == 1) sendStatus(); break;
    case SUB_ERROR: {
      uint8_t code; uint32_t d; bool has;
      if (decodeError(p, len, code, d, has) && _state == Receiving) fail(ERR_SERVER_ABORT, false);
      break;
    }
    default: sendError(ERR_BAD_MESSAGE, p[0], true); break;
  }
}

void OtaReceiver::onOffer(const uint8_t* p, size_t len, bool fromPaired) {
  if (_allow == AllowRemote::Off) { reject(ERR_DISABLED); return; }
  if (_allow == AllowRemote::Paired && !fromPaired) { reject(ERR_NOT_PAIRED); return; }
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
  if (_state != Idle) { reject(ERR_BUSY); return; }
  Manifest m;
  if (!parseManifest(mb, len - 1, m)) { reject(ERR_BAD_MANIFEST); return; }
  if (m.board != _cfg.board) { reject(ERR_WRONG_BOARD); return; }
  uint8_t msg[66];
  size_t ml = signedMessage(mb, msg);
  if (!_ver.verify(m.signature, msg, ml, _cfg.pubkey)) { reject(ERR_BAD_SIGNATURE); return; }
  if (m.size > _flash.slotSize()) { reject(ERR_TOO_LARGE); return; }
  bool downgradeOk = (m.flags & FLAG_DOWNGRADE) != 0;
  if (m.version <= _cfg.runningVersion && !downgradeOk) { reject(ERR_NOT_NEWER); return; }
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

void OtaReceiver::onChunk(const uint8_t* p, size_t len) {
  if (_state != Receiving) return;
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

bool OtaReceiver::applyNow() {
  if (_state != Staged) return false;
  _applyRequested = true;
  return true;
}

bool OtaReceiver::abort() {
  if (_state == Receiving) { fail(ERR_SERVER_ABORT, false); return true; }
  return false;
}

void OtaReceiver::doReboot() {
  _state = Rebooting;
  _rep.event("reboot", _man.version, 0);
  _host.reboot();
}

void OtaReceiver::tick() {
  uint32_t now = _clock.nowMs();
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
