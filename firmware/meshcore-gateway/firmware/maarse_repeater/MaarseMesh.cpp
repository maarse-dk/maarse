#include "MaarseMesh.h"

// Every frame the radio hears goes into the tap that feeds the server and the observer.
void MaarseMesh::logRxRaw(float snr, float rssi, const uint8_t raw[], int len) {
  MyMesh::logRxRaw(snr, rssi, raw, len);
  _busy.sample(true, millis());
  if (len <= 0 || len > maarse::RING_MAX_FRAME) return;
  // Copies of injected packets that a neighbour relays are passed on too: the server counts them to
  // show which repeaters passed its own message on.
  maarse::RxTapEntry e;
  e.snr = snr;
  e.rssi = rssi;
  e.len = (uint16_t)len;
  memcpy(e.raw, raw, len);
  _rx_tap.push(e);  // drop-oldest, never blocks the radio loop
}

// Only calls the repeater's own logRx.
void MaarseMesh::logRx(mesh::Packet* pkt, int len, float score) {
  MyMesh::logRx(pkt, len, score);
}

// After a transmission: counts it, copies the frame to the observer tap and counts TX_DONE for an
// injected packet.
void MaarseMesh::logTx(mesh::Packet* pkt, int len) {
  MyMesh::logTx(pkt, len);
  _tx_seen++;
  {  // E1: copy of the transmitted frame for the observer (drop-oldest ring, never blocks)
    maarse::RxTapEntry e;
    e.snr = 0;
    e.rssi = 0;
    uint8_t n = pkt->writeTo(e.raw);
    if (n > 0) {
      e.len = n;
      _tx_tap.push(e);
    }
  }
  // Packets injected from the network are recognised by hash; NetTask reports TX_DONE for them.
  uint8_t h[MAX_HASH_SIZE];
  pkt->calculatePacketHash(h);
  if (_reports.sent(maarse::InjectReportRing::fold(h), millis())) _txdone_ok++;
}

// A failed transmission: counts it and reports failure for an injected packet.
void MaarseMesh::logTxFail(mesh::Packet* pkt, int len) {
  MyMesh::logTxFail(pkt, len);
  _tx_fail++;
  uint8_t h[MAX_HASH_SIZE];
  pkt->calculatePacketHash(h);
  if (_reports.failed(maarse::InjectReportRing::fold(h))) _txdone_fail++;
}

// Queues a frame from the server for injection; drainInject sends it from the loop. Returns true only
// when an older queued frame had to be dropped; false otherwise, also for a bad length, which is
// counted.
bool MaarseMesh::injectRaw(const uint8_t* raw, int len) {
  if (len <= 0 || len > maarse::RING_MAX_FRAME) {
    _inject_bad++;
    return false;
  }
  maarse::InjectEntry e;
  e.len = (uint16_t)len;
  memcpy(e.raw, raw, len);
  return _inject.push(e);
}

// Admission refused (queue deep or pool low): keep the entry and retry; after kInjectWaitMs drop the
// oldest one and report a failure so the server does not wait for a TX_DONE that cannot come.
void MaarseMesh::refuseInject(uint32_t now) {
  _inject_pool_wait++;
  if (_deny_since == 0) { _deny_since = now ? now : 1; return; }
  if ((uint32_t)(now - _deny_since) < kInjectWaitMs) return;
  if (_have_pending) _have_pending = false;
  else _inject.pop(_pending);
  _txdone_fail++;
  _inject_expired++;
  _deny_since = now ? now : 1;
}

// Sends at most two queued server packets per loop pass when the pool has room, with the priorities of
// the node's own traffic, and expires injected packets that never got a transmit report.
void MaarseMesh::drainInject() {
  const uint32_t now = millis();
  // Injected packets the dispatcher dropped before TX never produce logTx/logTxFail: expire them and
  // tell the server (TX_DONE failure) instead of leaving it waiting.
  const int expired = _reports.expirePending(now, kTxReportDeadlineMs);
  if (expired > 0) { _txdone_fail += expired; _inject_expired += expired; }

  // At most a few packets per loop pass so the radio loop stays responsive. Injects only take pool
  // slots when the TX queue is short and a quarter of the pool stays free for received/forwarded traffic.
  for (int n = 0; n < 2; n++) {
    if (!_have_pending && _inject.size() == 0) { _deny_since = 0; return; }
    if (!maarse::injectAdmitted(_mgr->getOutboundTotal(), _mgr->getFreeCount())) { refuseInject(now); return; }
    _deny_since = 0;
    if (!_have_pending) {
      if (!_inject.pop(_pending)) return;
      _have_pending = true;
    }
    mesh::Packet* pkt = obtainNewPacket();
    if (pkt == NULL) { refuseInject(now); return; }  // pool exhausted by relayed traffic; keep the entry, retry next pass
    if (!pkt->readFrom(_pending.raw, (uint8_t)_pending.len)) {
      releasePacket(pkt);
      _inject_bad++;
      _txdone_fail++;  // the server is waiting for a TX_DONE for this frame
      _have_pending = false;
      continue;
    }
    _have_pending = false;

    uint8_t h[MAX_HASH_SIZE];
    pkt->calculatePacketHash(h);
    _reports.add(maarse::InjectReportRing::fold(h), now);
    getTables()->markSeen(pkt);  // do not relay our own packet if it is heard back

    // Same priorities Mesh::sendFlood / sendDirect use for a node's own traffic:
    // lower number = sent first. Relayed floods get priority = hop count (>= 1) plus a delay.
    uint8_t pri;
    if (pkt->isRouteDirect()) {
      pri = (pkt->getPayloadType() == PAYLOAD_TYPE_PATH) ? 1 : 0;
    } else if (pkt->getPayloadType() == PAYLOAD_TYPE_PATH) {
      pri = 2;
    } else if (pkt->getPayloadType() == PAYLOAD_TYPE_ADVERT) {
      pri = 3;
    } else {
      pri = 1;
    }
    sendPacket(pkt, pri, 0);  // bypasses allowPacketForward: this is our own traffic
    _inject_sent++;
  }
}

// The repeater loop plus injection and, every 20 ms, a sample of whether the radio is busy.
void MaarseMesh::loop() {
  MyMesh::loop();
  drainInject();
  const uint32_t now = millis();
  if ((uint32_t)(now - _busy_poll) >= 20) {  // one cheap radio status read per 20 ms for the flash scheduler
    _busy_poll = now;
    _busy.sample(_mgr->getOutboundTotal() > 0 || _inject.size() > 0 || _have_pending || _radio->isReceiving(), now);
  }
}
