#include "ObserverGlue.h"

#include <WiFiClient.h>
#include <WiFi.h>
#include <WiFiClientSecure.h>
#include <mbedtls/error.h>
#include <mbedtls/ssl.h>
#include <mbedtls/x509_crt.h>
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

// What one connect worker is given and what it reports back.
struct ConnectJob {
  std::string host;
  uint16_t port = 0;
  bool tls = false;
  std::unique_ptr<WiFiClient> client;
  std::atomic<int> state{0};          // 0 working, 1 connected, 2 failed
  std::atomic<bool> abandoned{false}; // the transport was closed before the worker finished
  std::atomic<int> phase{1};          // 1 dns, 2 tcp (plain) / tls (secure); read for timeout messages
  std::atomic<uint32_t> ms{0};        // how long DNS + TCP + TLS took
  obs::LinkDiag diag;                 // why it failed (written before state is set to 2)
};

constexpr unsigned kHandshakeSecs = 45;

// WiFiClientSecure that keeps what the library throws away on failure: stop() runs inside connect() after the
// handshake failed and before the mbedTLS context is freed, so the certificate verification flags and the handshake
// step can still be read there.
class DiagSecure : public WiFiClientSecure {
public:
  uint32_t verifyFlags = 0xFFFFFFFFu;
  int hsState = -1;
  bool captured = false;
  unsigned freeHeap = 0, maxBlock = 0, minHeap = 0;
  // Saves the certificate verify flags, handshake step and heap figures of a failed handshake before
  // stopping.
  void stop() override {
    if (!captured && _lastError != 0 && sslclient) {
      captured = true;
      verifyFlags = mbedtls_ssl_get_verify_result(&sslclient->ssl_ctx);
      hsState = (int)sslclient->ssl_ctx.state;
      freeHeap = (unsigned)ESP.getFreeHeap();
      maxBlock = (unsigned)ESP.getMaxAllocHeap();
      minHeap = (unsigned)ESP.getMinFreeHeap();
    }
    WiFiClientSecure::stop();
  }
  // The last TLS library error.
  int lastErr() const { return _lastError; }
};

// Name of a TLS handshake step.
const char* hsStateName(int s) {
  switch (s) {
    case MBEDTLS_SSL_HELLO_REQUEST: return "start";
    case MBEDTLS_SSL_CLIENT_HELLO: return "client-hello";
    case MBEDTLS_SSL_SERVER_HELLO: return "server-hello";
    case MBEDTLS_SSL_SERVER_CERTIFICATE: return "server-cert";
    case MBEDTLS_SSL_SERVER_KEY_EXCHANGE: return "server-key";
    case MBEDTLS_SSL_CERTIFICATE_REQUEST: return "cert-request";
    case MBEDTLS_SSL_SERVER_HELLO_DONE: return "hello-done";
    case MBEDTLS_SSL_CLIENT_CERTIFICATE: return "client-cert";
    case MBEDTLS_SSL_CLIENT_KEY_EXCHANGE: return "client-key";
    case MBEDTLS_SSL_CERTIFICATE_VERIFY: return "cert-verify";
    case MBEDTLS_SSL_CLIENT_CHANGE_CIPHER_SPEC: return "client-ccs";
    case MBEDTLS_SSL_CLIENT_FINISHED: return "client-finished";
    case MBEDTLS_SSL_SERVER_CHANGE_CIPHER_SPEC: return "server-ccs";
    case MBEDTLS_SSL_SERVER_FINISHED: return "server-finished";
    default: return "?";
  }
}

// Static scratch: only one connect worker runs at a time (g_connecting), and this keeps the 10 KB worker stack free.
char g_errText[64];
char g_verifyText[192];

// Turns a failed TLS connect into a diagnosis: handshake timeout, TCP failure, rejected certificate or
// a library error.
void describeTlsFailure(ConnectJob& job, DiagSecure& s, uint32_t elapsedMs) {
  const int err = s.lastErr();
  const unsigned mag = (unsigned)(err < 0 ? -err : err);
  char code[obs::kDiagCodeLen];
  if (err == -1) {
    // start_ssl_client returns plain -1 for TCP connect problems and for the handshake timeout.
    if (elapsedMs >= (kHandshakeSecs - 2) * 1000u) {
      job.diag.setf(obs::FailStage::Tls, "tls_timeout", "TLS handshake timed out after %u s (slow P-384 chain or CPU starved)",
                    (unsigned)(elapsedMs / 1000));
    } else {
      job.diag.setf(obs::FailStage::Tcp, "tcp_failed", "TCP connect to %.40s:%u failed or timed out after %u ms", job.host.c_str(),
                    (unsigned)job.port, (unsigned)elapsedMs);
    }
    return;
  }
  snprintf(code, sizeof code, "tls_-0x%04X", mag);
  g_errText[0] = 0;
  mbedtls_strerror(err, g_errText, sizeof g_errText);
  if (s.verifyFlags != 0 && s.verifyFlags != 0xFFFFFFFFu) {
    g_verifyText[0] = 0;
    mbedtls_x509_crt_verify_info(g_verifyText, sizeof g_verifyText, "", s.verifyFlags);
    char* nl = strchr(g_verifyText, '\n');
    if (nl) *nl = 0;
    job.diag.setf(obs::FailStage::Tls, code, "cert rejected (flags 0x%02X): %.50s; at %s", (unsigned)s.verifyFlags, g_verifyText,
                  hsStateName(s.hsState));
  } else {
    job.diag.setf(obs::FailStage::Tls, code, "-0x%04X %.40s; at %s; heap free %uk blk %uk min %uk", mag, g_errText, hsStateName(s.hsState),
                  s.freeHeap / 1024, s.maxBlock / 1024, s.minHeap / 1024);
  }
}

// FreeRTOS task for one broker connect: DNS, then TCP or TLS with the built-in certificate bundle. It
// reports through the job, drops the client when abandoned and deletes itself.
void connectWorker(void* arg) {
  std::shared_ptr<ConnectJob> job = *static_cast<std::shared_ptr<ConnectJob>*>(arg);
  delete static_cast<std::shared_ptr<ConnectJob>*>(arg);
  std::unique_ptr<WiFiClient> c;
  bool ok = false;
  const uint32_t t0 = millis();
  IPAddress ip;
  if (!WiFi.hostByName(job->host.c_str(), ip)) {
    job->diag.setf(obs::FailStage::Dns, "dns", "no address found for %.60s (DNS)", job->host.c_str());
  } else {
    job->phase.store(2);
    if (job->tls) {
      DiagSecure* s = new (std::nothrow) DiagSecure();
      if (s) {
        s->setCACertBundle(kCaBundle);  // Mozilla roots + host name check; the clock is synced before any connect
        s->setHandshakeTimeout(kHandshakeSecs);  // software P-384 verification at priority 0 can take 10+ s
        c.reset(s);
        // connect(IP, port, host, ...) so the host name is still used for SNI and the certificate name check
        ok = s->connect(ip, job->port, job->host.c_str(), (const char*)nullptr, (const char*)nullptr, (const char*)nullptr) != 0;
        if (!ok) describeTlsFailure(*job, *s, millis() - t0);
      } else {
        job->diag.setf(obs::FailStage::Heap, "no_tls_obj", "out of memory creating the TLS client (free %u B, block %u B)",
                       (unsigned)ESP.getFreeHeap(), (unsigned)ESP.getMaxAllocHeap());
      }
    } else {
      WiFiClient* p = new (std::nothrow) WiFiClient();
      if (p) {
        c.reset(p);
        ok = p->connect(ip, job->port, 8000) != 0;
        if (!ok) job->diag.setf(obs::FailStage::Tcp, "tcp_failed", "TCP connect to %.40s:%u failed or timed out", job->host.c_str(), (unsigned)job->port);
      } else {
        job->diag.setf(obs::FailStage::Heap, "no_tcp_obj", "out of memory creating the TCP client (free %u B)", (unsigned)ESP.getFreeHeap());
      }
    }
  }
  job->ms.store(millis() - t0);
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
  // Closes the connection.
  ~WifiTransport() override { close(); }

  // Starts a new connection attempt, closing the old one.
  bool open(const char* host, uint16_t port, bool tls) override {
    close();
    _job = std::make_shared<ConnectJob>();
    _job->host = host;
    _job->port = port;
    _job->tls = tls;
    _started = false;
    _failed = false;
    _closed = false;
    _diag.clear();
    _connectMs = 0;
    tryStart();
    return true;
  }

  // The link state; takes over the client once the worker has connected.
  obs::LinkState state() override {
    if (_closed) return obs::LinkState::Closed;
    if (_failed) return obs::LinkState::Failed;
    if (!_job) return obs::LinkState::Closed;
    if (!_started) { tryStart(); return _failed ? obs::LinkState::Failed : obs::LinkState::Connecting; }
    if (!_client) {
      const int st = _job->state.load();
      if (st == 0) return obs::LinkState::Connecting;
      if (st == 2 || !_job->client) {
        _failed = true;
        _diag = _job->diag;
        if (_diag.stage == obs::FailStage::None) _diag.set(obs::FailStage::Tcp, "connect_failed", "connect failed (no reason recorded)");
        return obs::LinkState::Failed;
      }
      _connectMs = _job->ms.load();
      _client = std::move(_job->client);  // worker finished (state is set after client)
    }
    if (!_client->connected() && _client->available() <= 0) { _closed = true; return obs::LinkState::Closed; }
    return obs::LinkState::Open;
  }

  // Writes to the open connection.
  size_t write(const uint8_t* data, size_t len) override {
    if (!_client || len == 0) return 0;
    const size_t n = _client->write(data, len);
    return n;
  }

  // Reads what is waiting, at most cap bytes.
  size_t read(uint8_t* buf, size_t cap) override {
    if (!_client) return 0;
    int avail = _client->available();
    if (avail <= 0) return 0;
    if ((size_t)avail < cap) cap = (size_t)avail;
    int n = _client->read(buf, cap);
    return n > 0 ? (size_t)n : 0;
  }

  // Copies the diagnosis of the last failure.
  bool failure(obs::LinkDiag& out) override {
    if (_diag.stage == obs::FailStage::None) return false;
    out = _diag;
    return true;
  }
  // The stage a pending connect is in.
  obs::FailStage progress() override {
    if (_job && _started && _job->phase.load() == 1) return obs::FailStage::Dns;
    return (_job && _job->tls) ? obs::FailStage::Tls : obs::FailStage::Tcp;
  }
  // How long the last connect took, in milliseconds.
  uint32_t connectMs() override { return _connectMs; }

  // Closes the connection; a running worker is told to clean up.
  void close() override {
    if (_job && !_client) _job->abandoned.store(true);  // worker (if any) cleans up after itself
    if (_client) { _client->stop(); _client.reset(); }
    _job.reset();
    _closed = true;
  }

private:
  // Starts the connect worker when there is heap for it and no other connect is running; otherwise it
  // is tried again later or fails.
  void tryStart() {
    const uint32_t need = _job->tls ? kMinHeapForTls : kMinHeapForPlain;
    if (ESP.getMaxAllocHeap() < need) {  // heap gate: refuse instead of risking the repeater
      _diag.setf(obs::FailStage::Heap, "heap_gate", "largest free block %u B < %u B needed (free %u B)", (unsigned)ESP.getMaxAllocHeap(),
                 (unsigned)need, (unsigned)ESP.getFreeHeap());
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
      _diag.setf(obs::FailStage::Heap, "task_failed", "cannot start the connect task (free %u B, block %u B)", (unsigned)ESP.getFreeHeap(),
                 (unsigned)ESP.getMaxAllocHeap());
      _failed = true;
      return;
    }
    _started = true;
  }

  std::shared_ptr<ConnectJob> _job;
  std::unique_ptr<WiFiClient> _client;
  bool _started = false, _failed = false, _closed = true;
  obs::LinkDiag _diag;
  uint32_t _connectMs = 0;
};

}  // namespace

// Makes a new Wi-Fi transport for a broker.
std::unique_ptr<obs::Transport> ObserverGlue::createStream() { return std::unique_ptr<obs::Transport>(new WifiTransport()); }

// -------------------------------------------------------------------------------- identity, clock, random

// Signs with the node's identity key.
void ObserverGlue::sign(uint8_t out[64], const uint8_t* msg, size_t len) { _mesh->self_id.sign(out, msg, (int)len); }

// Checks a signature of the node's identity key.
bool ObserverGlue::verify(const uint8_t sig[64], const uint8_t* msg, size_t len) {
  return _mesh->self_id.verify(sig, msg, (int)len);
}

// Unix time in seconds.
uint32_t ObserverGlue::unixSeconds() const {
  struct timeval tv;
  gettimeofday(&tv, nullptr);
  return (uint32_t)tv.tv_sec;
}

// Microseconds within the current second.
uint32_t ObserverGlue::microsOfSecond() const {
  struct timeval tv;
  gettimeofday(&tv, nullptr);
  return (uint32_t)tv.tv_usec;
}

// A hardware random number.
uint32_t ObserverGlue::next32() { return esp_random(); }

// -------------------------------------------------------------------------------- status message

// Fills the status message: device, radio settings and counters.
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

// The single observer glue.
ObserverGlue& ObserverGlue::instance() {
  static ObserverGlue g;
  return g;
}

// True when MQTT is on and at least one broker slot is enabled.
bool anySlotEnabled(const obs::ObserverConfig& c) {
  if (!c.enabled) return false;
  for (int i = 0; i < obs::kMaxSlots; i++) if (c.slots[i].enabled()) return true;
  return false;
}

// Keeps mesh and network task, registers the frame observers and applies the first configuration.
void ObserverGlue::begin(MaarseMesh& mesh, net::NetTask& net, const obs::ObserverConfig& initial) {
  _mesh = &mesh;
  _net = &net;
  _decoder.reset(new obs::MeshPacketDecoder());
  net.setRxObserver(&ObserverGlue::onRx, this);
  net.setTxObserver(&ObserverGlue::onTx, this);
  requestReconfigure(initial);
}

// Stores a new configuration for the network task to apply; safe from any task.
void ObserverGlue::requestReconfigure(const obs::ObserverConfig& c) {
  std::lock_guard<std::mutex> g(_lock);
  _pending = c;
  _hasPending.store(true);
}

// Drops the publisher and all connections and builds a new one when a broker is configured.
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
    for (int i = 0; i < obs::kMaxSlots; i++) _diag[i] = obs::SlotDiag();
    return;
  }
  obs::PublisherDeps d;
  d.signer = this;
  d.clock = this;
  d.rng = this;
  d.factory = this;
  d.decoder = _decoder.get();
  d.status = this;
  d.log = &ObserverGlue::logLine;
  obs::QueueLimits lim;
  lim.maxMessages = 24;          // E1: smaller than the library default (32 / 24 KB) to bound heap
  lim.maxBytes = 16 * 1024;
  _pub.reset(new obs::ObserverPublisher(c, d, lim));
  Serial.println("[obs] publisher configured");
}

// Prints a publisher log line.
void ObserverGlue::logLine(void*, const char* line) { Serial.println(line); }

// Passes a received frame to the publisher.
void ObserverGlue::onRx(const RxTapEntry& e, void* self) {
  auto* g = static_cast<ObserverGlue*>(self);
  if (g->_pub) g->_pub->onPacket(false, e.raw, e.len, e.snr, (int)e.rssi, 0.0f);
}

// Passes a sent frame to the publisher.
void ObserverGlue::onTx(const RxTapEntry& e, void* self) {
  auto* g = static_cast<ObserverGlue*>(self);
  if (g->_pub) g->_pub->onPacket(true, e.raw, e.len, 0.0f, obs::kRssiUnknown, 0.0f);
}

// Applies a waiting configuration, runs the publisher and refreshes the snapshot once a second.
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
      if (st.published != _prevPublished[i]) { _prevPublished[i] = st.published; _lastPublishS[i] = nowMs / 1000 ? nowMs / 1000 : 1; }
      _diag[i] = _pub->slotDiag(i);
      s.slotConnects[i] = st.connects; s.slotFailures[i] = st.failures; s.slotPublished[i] = st.published;
      s.slotDropped[i] = st.dropped; s.slotQueued[i] = (uint32_t)st.queued; s.slotLastPublishS[i] = _lastPublishS[i];
    }
    s.skippedUnsynced = _pub->skippedUnsynced();
    _snap = s;
  }
}

// A copy of the last snapshot; it is read without a lock.
ObserverSnapshot ObserverGlue::snapshot() const { return _snap; }

}  // namespace glue
}  // namespace maarse
