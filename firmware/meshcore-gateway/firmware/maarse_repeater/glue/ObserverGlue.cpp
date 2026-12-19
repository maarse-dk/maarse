#include "ObserverGlue.h"

#include <WiFiClient.h>
#include <WiFiClientSecure.h>
#include <esp_random.h>
#include <sys/time.h>
#include <time.h>

#include "../observer/MeshPacketDecoder.h"
#include "Glue.h"
#include "target.h"

namespace maarse {
namespace glue {

extern const uint8_t kCaBundle[];
extern const size_t kCaBundleSize;

// -------------------------------------------------------------------------------- transport

namespace {

std::atomic<bool> g_connecting{false};  // one broker connect (TLS handshake) at a time

struct ConnectJob {
  std::string host;
  uint16_t port = 0;
  bool tls = false;
  std::unique_ptr<WiFiClient> client;
  std::atomic<int> state{0};          // 0 working, 1 connected, 2 failed
  std::atomic<bool> abandoned{false}; // the transport was closed before the worker finished
};

void connectWorker(void* arg) {
  std::shared_ptr<ConnectJob> job = *static_cast<std::shared_ptr<ConnectJob>*>(arg);
  delete static_cast<std::shared_ptr<ConnectJob>*>(arg);
  std::unique_ptr<WiFiClient> c;
  bool ok = false;
  if (job->tls) {
    WiFiClientSecure* s = new (std::nothrow) WiFiClientSecure();
    if (s) {
      s->setCACertBundle(kCaBundle);  // Mozilla roots + host name check; the clock is synced before any connect
      s->setHandshakeTimeout(45);  // seconds: software P-384 verification at priority 0 can take 10+ s
      c.reset(s);
      ok = s->connect(job->host.c_str(), job->port, 8000) != 0;
    }
  } else {
    WiFiClient* p = new (std::nothrow) WiFiClient();
    if (p) {
      c.reset(p);
      ok = p->connect(job->host.c_str(), job->port, 8000) != 0;
    }
  }
  if (job->abandoned.load() || !ok) {
    if (c) c->stop();
    c.reset();
  }
  job->client = std::move(c);
  job->state.store(ok && !job->abandoned.load() ? 1 : 2);
  Serial.printf("[obs] connect worker stack free (min) %u B\n", (unsigned)(uxTaskGetStackHighWaterMark(nullptr) * sizeof(StackType_t)));
  g_connecting.store(false);
  vTaskDelete(nullptr);
}

// Non-blocking Transport over WiFiClient / WiFiClientSecure. The connect (DNS, TCP, TLS) runs in a
// short-lived task; read/write are called from the NetTask thread afterwards.
class WifiTransport : public obs::Transport {
public:
  ~WifiTransport() override { close(); }

  bool open(const char* host, uint16_t port, bool tls) override {
    close();
    _job = std::make_shared<ConnectJob>();
    _job->host = host;
    _job->port = port;
    _job->tls = tls;
    _started = false;
    _failed = false;
    _closed = false;
    tryStart();
    return true;
  }

  obs::LinkState state() override {
    if (_closed) return obs::LinkState::Closed;
    if (_failed) return obs::LinkState::Failed;
    if (!_job) return obs::LinkState::Closed;
    if (!_started) { tryStart(); return _failed ? obs::LinkState::Failed : obs::LinkState::Connecting; }
    if (!_client) {
      const int st = _job->state.load();
      if (st == 0) return obs::LinkState::Connecting;
      if (st == 2 || !_job->client) { _failed = true; return obs::LinkState::Failed; }
      _client = std::move(_job->client);  // worker finished (state is set after client)
    }
    if (!_client->connected() && _client->available() <= 0) { _closed = true; return obs::LinkState::Closed; }
    return obs::LinkState::Open;
  }

  size_t write(const uint8_t* data, size_t len) override {
    if (!_client || len == 0) return 0;
    const size_t n = _client->write(data, len);
    return n;
  }

  size_t read(uint8_t* buf, size_t cap) override {
    if (!_client) return 0;
    int avail = _client->available();
    if (avail <= 0) return 0;
    if ((size_t)avail < cap) cap = (size_t)avail;
    int n = _client->read(buf, cap);
    return n > 0 ? (size_t)n : 0;
  }

  void close() override {
    if (_job && !_client) _job->abandoned.store(true);  // worker (if any) cleans up after itself
    if (_client) { _client->stop(); _client.reset(); }
    _job.reset();
    _closed = true;
  }

private:
  void tryStart() {
    const uint32_t need = _job->tls ? kMinHeapForTls : kMinHeapForPlain;
    if (ESP.getMaxAllocHeap() < need) {  // heap gate: refuse instead of risking the repeater
      Serial.printf("[obs] connect to %s skipped: largest free block %u B < %u B\n", _job->host.c_str(),
                    (unsigned)ESP.getMaxAllocHeap(), (unsigned)need);
      _failed = true;
      return;
    }
    bool expected = false;
    if (!g_connecting.compare_exchange_strong(expected, true)) return;  // another broker is connecting; try again later
    auto* arg = new std::shared_ptr<ConnectJob>(_job);
    // Priority 0 (same as the IDLE task, tskIDLE_PRIORITY): a TLS handshake verifies the broker's certificate
    // chain with software ECC (P-384 for Google Trust Services roots) and can use the CPU for many seconds
    // without yielding. At priority 1 it starved IDLE0 and the 5 s task watchdog rebooted the board in a loop
    // (first hardware test, 2026-12-19). At priority 0 the scheduler round-robins it with IDLE0.
    if (xTaskCreatePinnedToCore(connectWorker, "obs-conn", 10240, arg, 0, nullptr, 0) != pdPASS) {
      delete arg;
      g_connecting.store(false);
      _failed = true;
      return;
    }
    _started = true;
  }

  std::shared_ptr<ConnectJob> _job;
  std::unique_ptr<WiFiClient> _client;
  bool _started = false, _failed = false, _closed = true;
};

}  // namespace

std::unique_ptr<obs::Transport> ObserverGlue::createStream() { return std::unique_ptr<obs::Transport>(new WifiTransport()); }

// -------------------------------------------------------------------------------- identity, clock, random

void ObserverGlue::sign(uint8_t out[64], const uint8_t* msg, size_t len) { _mesh->self_id.sign(out, msg, (int)len); }

bool ObserverGlue::verify(const uint8_t sig[64], const uint8_t* msg, size_t len) {
  return _mesh->self_id.verify(sig, msg, (int)len);
}

uint32_t ObserverGlue::unixSeconds() const {
  struct timeval tv;
  gettimeofday(&tv, nullptr);
  return (uint32_t)tv.tv_sec;
}

uint32_t ObserverGlue::microsOfSecond() const {
  struct timeval tv;
  gettimeofday(&tv, nullptr);
  return (uint32_t)tv.tv_usec;
}

uint32_t ObserverGlue::next32() { return esp_random(); }

// -------------------------------------------------------------------------------- status message

void ObserverGlue::fill(obs::StatusInfo& out) {
  NodePrefs* p = _mesh->getNodePrefs();
  out.model = board.getManufacturerName();
  out.firmwareVersion = FIRMWARE_VERSION;
  out.clientVersion = std::string("maarse-hybrid/") + FIRMWARE_VERSION;
  char r[48];
  snprintf(r, sizeof r, "%.3f,%.1f,%d,%d", p->freq, p->bw, (int)p->sf, (int)p->cr);
  out.radio = r;
  out.repeat = p->disable_fwd ? "off" : "on";
  out.role = "repeater";
  obs::StatusStats& s = out.stats;
  s.batteryMv = (int)cachedBatteryMv();  // cached by the loop task (G)
  s.uptimeSecs = (int)(millis() / 1000);
  s.packetsSent = (int)radio_driver.getPacketsSent();
  s.packetsReceived = (int)radio_driver.getPacketsRecv();
  s.errors = _mesh->errFlags();
  s.queueLen = _mesh->queueLen();
  s.noiseFloor = (int16_t)radio_driver.getNoiseFloor();
  s.txAirSecs = (int)(_mesh->getTotalAirTime() / 1000);
  s.rxAirSecs = (int)(_mesh->getReceiveAirTime() / 1000);
  s.recvErrors = (int)radio_driver.getPacketsRecvErrors();
  s.internalHeap = (int)ESP.getFreeHeap();
}

// -------------------------------------------------------------------------------- lifecycle

ObserverGlue& ObserverGlue::instance() {
  static ObserverGlue g;
  return g;
}

bool anySlotEnabled(const obs::ObserverConfig& c) {
  if (!c.enabled) return false;
  for (int i = 0; i < obs::kMaxSlots; i++) if (c.slots[i].enabled()) return true;
  return false;
}

void ObserverGlue::begin(MaarseMesh& mesh, net::NetTask& net, const obs::ObserverConfig& initial) {
  _mesh = &mesh;
  _net = &net;
  _decoder.reset(new obs::MeshPacketDecoder());
  net.setRxObserver(&ObserverGlue::onRx, this);
  net.setTxObserver(&ObserverGlue::onTx, this);
  requestReconfigure(initial);
}

void ObserverGlue::requestReconfigure(const obs::ObserverConfig& c) {
  std::lock_guard<std::mutex> g(_lock);
  _pending = c;
  _hasPending.store(true);
}

void ObserverGlue::applyPending() {
  obs::ObserverConfig c;
  {
    std::lock_guard<std::mutex> g(_lock);
    c = _pending;
    _hasPending.store(false);
  }
  _pub.reset();  // closes every broker connection
  if (!anySlotEnabled(c)) {  // default: no uplink, no publisher, no heap
    _snap = ObserverSnapshot();
    return;
  }
  obs::PublisherDeps d;
  d.signer = this;
  d.clock = this;
  d.rng = this;
  d.factory = this;
  d.decoder = _decoder.get();
  d.status = this;
  obs::QueueLimits lim;
  lim.maxMessages = 24;          // E1: smaller than the library default (32 / 24 KB) to bound heap
  lim.maxBytes = 16 * 1024;
  _pub.reset(new obs::ObserverPublisher(c, d, lim));
  Serial.println("[obs] publisher configured");
}

void ObserverGlue::onRx(const RxTapEntry& e, void* self) {
  auto* g = static_cast<ObserverGlue*>(self);
  if (g->_pub) g->_pub->onPacket(false, e.raw, e.len, e.snr, (int)e.rssi, 0.0f);
}

void ObserverGlue::onTx(const RxTapEntry& e, void* self) {
  auto* g = static_cast<ObserverGlue*>(self);
  if (g->_pub) g->_pub->onPacket(true, e.raw, e.len, 0.0f, obs::kRssiUnknown, 0.0f);
}

void ObserverGlue::tick(uint32_t nowMs) {
  if (_hasPending.load()) applyPending();
  if (!_pub) return;
  _pub->tick(nowMs);
  if (nowMs - _lastSnapMs >= 1000) {
    _lastSnapMs = nowMs;
    ObserverSnapshot s;
    s.active = true;
    for (int i = 0; i < obs::kMaxSlots; i++) {
      s.slotState[i] = (uint8_t)_pub->slotState(i);
      const obs::SlotStats st = _pub->slotStats(i);
      s.published += st.published;
      s.dropped += st.dropped;
      s.failures += st.failures;
      s.queued += (uint32_t)st.queued;
    }
    s.skippedUnsynced = _pub->skippedUnsynced();
    _snap = s;
  }
}

ObserverSnapshot ObserverGlue::snapshot() const { return _snap; }

}  // namespace glue
}  // namespace maarse
