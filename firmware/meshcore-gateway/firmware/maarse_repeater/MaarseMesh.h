#pragma once
// Må:rse repeater overlay: a MyMesh subclass that adds an RX tap and a TX inject path.
// Nothing upstream is modified; everything attaches through protected virtuals and public
// Dispatcher/Mesh methods. Network code (stage B+) only touches the two rings below.

#include "MyMesh.h"
#include "FlashGate.h"
#include "RingBuffers.h"

// The repeater with taps for received and sent frames and an inject queue for packets from the server;
// MeshCore itself is not changed.
class MaarseMesh : public MyMesh {
  maarse::RxTapRing _rx_tap;
  maarse::TxTapRing _tx_tap;
  maarse::InjectRing _inject;
  maarse::InjectReportRing _reports;
  uint32_t _inject_sent = 0;
  uint32_t _inject_bad = 0;
  uint32_t _inject_pool_wait = 0;
  uint32_t _tx_seen = 0;
  uint32_t _tx_fail = 0;
  // Stage B: results for packets injected from the tunnel; NetTask turns the deltas into TX_DONE.
  std::atomic<uint32_t> _txdone_ok{0};
  std::atomic<uint32_t> _txdone_fail{0};
  bool _have_pending = false;
  maarse::InjectEntry _pending;  // popped but not yet sent (queue deep or packet pool low)
  // G: radio activity seen by the loop (for flash scheduling) and inject limits.
  maarse::BusyTracker _busy;
  uint32_t _busy_poll = 0;
  uint32_t _deny_since = 0;  // 0 = injects are admitted; else when admission was first refused
  uint32_t _inject_expired = 0;
  static const uint32_t kTxReportDeadlineMs = 15000;  // no TX report by then: the packet was dropped before TX
  static const uint32_t kInjectWaitMs = 5000;     // admission refused this long: drop the oldest inject with a failure

  void drainInject();
  void refuseInject(uint32_t now);

protected:
  void logRxRaw(float snr, float rssi, const uint8_t raw[], int len) override;
  void logRx(mesh::Packet* pkt, int len, float score) override;
  void logTx(mesh::Packet* pkt, int len) override;
  void logTxFail(mesh::Packet* pkt, int len) override;

public:
  // Builds the repeater by passing the hardware objects to MyMesh.
  MaarseMesh(mesh::MainBoard& board, mesh::Radio& radio, mesh::MillisecondClock& ms, mesh::RNG& rng,
             mesh::RTCClock& rtc, mesh::MeshTables& tables)
      : MyMesh(board, radio, ms, rng, rtc, tables) {}

  // Hides MyMesh::loop (upstream declares it non-virtual); main.cpp calls it on a MaarseMesh.
  void loop();

  // Consumer side for the network task (stage B+): thread-safe, never blocks.
  maarse::RxTapRing& rxTap() { return _rx_tap; }
  // E1: frames that were transmitted (same entry type as the RX tap, snr/rssi = 0).
  maarse::TxTapRing& txTap() { return _tx_tap; }
  // E1: read-only figures for status/telemetry. Plain reads from another core: a value can be one
  // step stale, which is fine for statistics.
  int queueLen() { return _mgr->getOutboundTotal(); }
  // The repeater's error flags.
  uint16_t errFlags() const { return _err_flags; }
  // E2: true when nothing waits for transmission: the dispatcher queue and the inject ring are empty
  // and no injected packet is pending. Read from NetTask (core 0): a value one step stale is fine,
  // the update additionally requires several seconds of continuous quiet.
  bool radioQuiet() { return _mgr->getOutboundTotal() == 0 && _inject.size() == 0 && !_have_pending; }
  // G: true when flash may be erased or written now without costing received packets: nothing queued,
  // and the loop has seen no TX, RX or channel activity for `holdMs`. Safe from any task: it only reads
  // an atomic timestamp that the loop task updates (the radio itself is never touched from NetTask).
  bool flashWindowOpen(uint32_t nowMs, uint32_t holdMs = 250) { return radioQuiet() && _busy.quietFor(nowMs, holdMs); }
  // Producer side for the network task: queue a raw MeshCore packet for transmission.
  // Returns true if an older queued packet had to be dropped.
  bool injectRaw(const uint8_t* raw, int len);
  // Stage B: true when the inject ring has no free slot (the shim answers TX_BUSY instead of dropping).
  // Only the single producer (NetTask) may use this together with injectRaw().
  // G: also true while the TX queue is deep or the packet pool is low, so the server gets TX_BUSY at once
  // instead of an inject that would take pool slots away from received and forwarded traffic.
  bool injectFull() { return _inject.size() >= 8 || !maarse::injectAdmitted(_mgr->getOutboundTotal(), _mgr->getFreeCount()); }
  // Injected packets confirmed as sent.
  uint32_t txDoneOk() const { return _txdone_ok.load(); }
  // Injected packets reported as failed.
  uint32_t txDoneFail() const { return _txdone_fail.load(); }

  // Injected packets handed to the dispatcher.
  uint32_t injectSent() const { return _inject_sent; }
  // Injected frames refused for a bad length or content.
  uint32_t injectBad() const { return _inject_bad; }
  // Frames the full inject ring dropped.
  uint32_t injectDropped() const { return _inject.dropped(); }
  // Loop passes where injection waited for queue or pool room.
  uint32_t injectPoolWait() const { return _inject_pool_wait; }
  // Injected packets given up: never admitted or never reported.
  uint32_t injectExpired() const { return _inject_expired; }
  // Transmissions seen.
  uint32_t txSeen() const { return _tx_seen; }
  // Transmissions that failed.
  uint32_t txFailed() const { return _tx_fail; }
};
