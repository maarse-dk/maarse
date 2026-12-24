#pragma once
// Må:rse repeater overlay: the network task. One FreeRTOS task pinned to core 0, started after
// the mesh begin() so the repeater is already forwarding. It owns Wi-Fi, SNTP and the tunnel and
// touches the mesh only through the stage-A rings. The mesh loop never calls into this class
// (except the optional status snapshot, which is a copy).

#include <Arduino.h>
#include <atomic>
#include <freertos/FreeRTOS.h>
#include <freertos/semphr.h>

#include "Backoff.h"
#include "CtlHandler.h"
#include "KissShim.h"
#include "MaarseMesh.h"
#include "NetSettings.h"
#include "NetStatus.h"
#include "TunnelLink.h"

#ifndef MAARSE_NET_STACK_BYTES
#define MAARSE_NET_STACK_BYTES 12288  // E1: portal web server + MQTT/JSON + Ed25519 sign run in this task
#endif

namespace maarse {
namespace net {

// The task that owns Wi-Fi, clock and tunnel and reaches the mesh only through its ring buffers.
class NetTask : public ShimHost, public FrameSink {
public:
  // Callback for a received or sent frame.
  typedef void (*RxObserver)(const RxTapEntry& e, void* ctx);
  // Callback for a finished pairing.
  typedef void (*PairedCallback)(const char* token, const char* authorityPem, void* ctx);

  static NetTask& instance();

  // Creates the task. Call after MaarseMesh::begin(). `initial` may be null (then Wi-Fi and the
  // tunnel stay off until applySettings() is called). Returns false if the task could not be created.
  bool begin(MaarseMesh& mesh, const NetSettings* initial = nullptr);

  // Thread-safe. NetTask re-applies Wi-Fi and the tunnel on its next pass.
  void applySettings(const NetSettings& s);
  // Hooks for the config layer / observer publisher. Called from the NetTask thread.
  void setRxObserver(RxObserver cb, void* ctx) { _obs = cb; _obsCtx = ctx; }
  // Sets the callback for a finished pairing.
  void setPairedCallback(PairedCallback cb, void* ctx) { _paired = cb; _pairedCtx = ctx; }
  // E1: TX tap consumer (packets that went on air) and a per-pass hook for glue that must run in
  // the NetTask thread (setup portal web server, MQTT publisher tick). Set both before begin().
  void setTxObserver(RxObserver cb, void* ctx) { _txObs = cb; _txObsCtx = ctx; }
  // Callback run once per task pass.
  typedef void (*TickHook)(uint32_t nowMs, void* ctx);
  // Sets the per pass callback.
  void setTickHook(TickHook cb, void* ctx) { _tick = cb; _tickCtx = ctx; }
  // E1: the setup portal owns the soft-AP; Wi-Fi (re)starts must then keep AP+STA mode.
  void setApActive(bool on) { _apActive.store(on); }
  // True while the setup access point is up.
  bool apActive() const { return _apActive.load(); }

  // E2: firmware update receiver. msg gets every control frame with subtype 0x10..0x1F (NetTask thread,
  // the tunnel is the authenticated server connection), link is told when the tunnel goes up or down.
  typedef bool (*OtaMsgHook)(const uint8_t* payload, size_t len, void* ctx);
  // Callback told when the tunnel goes up or down.
  typedef void (*LinkHook)(bool up, void* ctx);
  // Sets the update frame and link callbacks.
  void setOtaHooks(OtaMsgHook msg, LinkHook link, void* ctx) { _otaMsg = msg; _otaLink = link; _otaCtx = ctx; }
  // 0.3.0: config/status/CLI control family (subtypes 0x20..0x26); handler runs in the NetTask thread. Set before begin().
  void setCtlHandler(CtlHandler* h) { _ctl = h; }
  // Control frame to the server (NetTask thread only). False = tunnel down or the socket refused it.
  bool sendControl(const uint8_t* payload, size_t len);

  NetStatus status() const;           // copy, safe from any task
  // True once the clock was synced.
  bool clockSynced() const { return _clockSynced.load(); }
  // True while Wi-Fi is connected.
  bool wifiOnline() const { return _wifiOnline.load(); }
  // True while the tunnel is up.
  bool tunnelUp() const { return _tunnelUp.load(); }

  // ShimHost
  bool injectPacket(const uint8_t* raw, uint16_t len) override;
  size_t controlStatus(uint8_t* out, size_t cap) override;
  bool onOtaControl(const uint8_t* payload, size_t len) override;
  bool onCtlControl(const uint8_t* payload, size_t len) override;
  void log(const char* msg) override;
  // FrameSink
  bool writeFrame(const uint8_t* data, size_t len) override;

private:
  // Sets up the shim and the retry delays of Wi-Fi and the tunnel.
  NetTask() : _shim(*this, *this), _wifiBackoff(3000, 60000), _tunnelBackoff(5000, 120000) {}
  static void taskMain(void* self);
  void run();
  void applyPending();
  void wifiTick(uint32_t now);
  void clockTick();
  void tunnelTick(uint32_t now);
  void pump();
  void startWifi(uint32_t now);
  void endSession(uint32_t now, const char* why);
  void setTunnelUp(bool up);

  MaarseMesh* _mesh = nullptr;
  SemaphoreHandle_t _lock = nullptr;
  NetSettings _s, _pending;
  std::atomic<bool> _hasPending{false};
  TunnelLink _link;
  KissShim _shim;
  RxObserver _obs = nullptr; void* _obsCtx = nullptr;
  RxObserver _txObs = nullptr; void* _txObsCtx = nullptr;
  TickHook _tick = nullptr; void* _tickCtx = nullptr;
  std::atomic<bool> _apActive{false};
  CtlHandler* _ctl = nullptr;
  PairedCallback _paired = nullptr; void* _pairedCtx = nullptr;
  OtaMsgHook _otaMsg = nullptr; LinkHook _otaLink = nullptr; void* _otaCtx = nullptr;

  // Wi-Fi
  Backoff _wifiBackoff;
  uint32_t _wifiStarted = 0, _wifiNextAt = 0;
  bool _wifiInited = false, _sntpStarted = false;
  std::atomic<bool> _wifiOnline{false}, _clockSynced{false}, _tunnelUp{false};
  // Tunnel
  Backoff _tunnelBackoff;
  uint32_t _tunnelNextAt = 0, _sessionStarted = 0;
  bool _pairingGaveUp = false;
  bool _revalidate = false;  // clock just became valid: check the dates of a tunnel opened without them
  uint32_t _txOkSeen = 0, _txFailSeen = 0, _tapDroppedSeen = 0, _injDroppedBase = 0;

  mutable NetStatus _st;  // written by NetTask; copied by status()
  uint8_t _rd[256];
};

}  // namespace net
}  // namespace maarse
