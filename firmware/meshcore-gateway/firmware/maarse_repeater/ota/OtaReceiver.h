#pragma once
// Pull-based firmware update receiver. Driven by tick() and onMessage() from the network task
// (core 0); it never blocks, never touches the radio loop and never opens a connection itself.
// The server offers, the radio pulls chunks, verifies, stages, and reboots in a quiet moment.
#include "OtaInterfaces.h"
#include "OtaProtocol.h"

namespace maarse {
namespace ota {

enum class AllowRemote : uint8_t { Off = 0, Paired = 1, Any = 2 };  // setting ota.allow_remote

struct ReceiverConfig {
  uint16_t board = BOARD_HELTEC_V4_HYBRID;
  uint32_t runningVersion = 0;
  uint8_t pubkey[32] = {0};           // release key; all zero = remote update impossible
  uint32_t windowBytes = 1024;        // bytes requested per GET (flow control)
  uint32_t requestTimeoutMs = 10000;  // no progress after a GET -> ask again
  uint8_t maxRetries = 6;             // consecutive timeouts while the link is up -> give up
  uint32_t stallAbortMs = 30UL * 60 * 1000;  // link down this long mid-transfer -> drop the session
  uint32_t quietHoldMs = 5000;        // radio must be quiet this long before an automatic reboot
  uint32_t windowPauseMs = 0;         // G: minimum pause between the end of one window and the next GET (yield to the mesh)
  uint32_t gateAbortMs = 10UL * 60 * 1000;   // G: flash window closed this long without a single GET -> give up (ERR_TIMEOUT)
  bool autoReboot = true;             // false = only applyNow() (admin command) reboots
};

class OtaReceiver {
public:
  enum State : uint8_t { Idle = 0, Receiving = 1, Staged = 2, Rebooting = 3 };

  OtaReceiver(const ReceiverConfig& cfg, FlashWriter& flash, Clock& clock, Sha256& sha,
              Ed25519Verifier& verifier, Reporter& reporter, Host& host);

  void setAllowRemote(AllowRemote a) { _allow = a; }
  void setPending(bool p) { _pendingVerify = p; }  // for STATUS only

  // Tunnel connection state (resume after reconnect).
  void onLinkUp();
  void onLinkDown();

  // payload = subtype byte + data, as delivered by KissShim::handleControl (subtypes 0x10..0x1F).
  // fromPaired = the frame came from the server this radio is paired with.
  void onMessage(const uint8_t* payload, size_t len, bool fromPaired);

  void tick();

  // Admin command: reboot into the staged image now. False if nothing is staged.
  bool applyNow();
  // Admin command: drop a running or staged-but-not-rebooted session (staged image stays only if
  // already set as boot partition; see report). Returns true if a session was dropped.
  bool abort();

  State state() const { return _state; }
  ErrCode lastError() const { return _lastError; }
  uint32_t offset() const { return _written; }
  uint32_t size() const { return _man.size; }
  uint32_t duplicates() const { return _dups; }
  uint32_t gateWaits() const { return _gateWaits; }  // ticks in which a GET was held back because the radio was busy

private:
  void fail(ErrCode e, bool tellServer, uint32_t detail = 0, bool withDetail = false);
  void reject(ErrCode e);
  void sendError(ErrCode e, uint32_t detail, bool withDetail);
  void sendStatus();
  void onOffer(const uint8_t* p, size_t len, bool fromPaired);
  void onChunk(const uint8_t* p, size_t len);
  void trySendGet();
  void finish();
  void doReboot();

  ReceiverConfig _cfg;
  FlashWriter& _flash; Clock& _clock; Sha256& _sha; Ed25519Verifier& _ver; Reporter& _rep; Host& _host;
  AllowRemote _allow = AllowRemote::Paired;
  bool _pendingVerify = false;
  State _state = Idle;
  ErrCode _lastError = ERR_NONE;
  bool _link = false;
  uint8_t _manBytes[MANIFEST_LEN];
  Manifest _man;
  uint32_t _written = 0, _requestEnd = 0;
  bool _needGet = false;
  uint32_t _lastActivity = 0, _lastGet = 0, _lastReGet = 0, _quietSince = 0;
  uint8_t _retries = 0;
  bool _quietTracking = false, _applyRequested = false, _doneSent = false;
  uint32_t _dups = 0;
  uint32_t _lastWriteMs = 0, _gateSince = 0, _gateWaits = 0;
  bool _wrote = false;
};

}  // namespace ota
}  // namespace maarse
