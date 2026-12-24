#include "Publisher.h"
#include <cstring>
#include "Codec.h"
#include "Jwt.h"

namespace maarse {
namespace obs {

// The last rung (15 min) is the circuit breaker: a broker that keeps failing is tried a few times an hour.
static const uint32_t kBackoffSecs[] = {10, 30, 60, 120, 300, 900};
static const int kBackoffSteps = 6;
static const uint32_t kStaggerMs = 3000;
static const uint32_t kStableMs = 120000;       // backoff ladder resets only after this much uptime
// DNS + TCP (8 s) + TLS handshake (up to 45 s: P-384 chain verification in software at priority 0) + WebSocket upgrade.
// A handshake that finishes after the slot gave up is thrown away, so this must be longer than the transport's own limits.
static const uint32_t kOpenTimeoutMs = 60000;
static const uint32_t kConnackTimeoutMs = 15000;
static const uint32_t kPubackTimeoutMs = 15000;

// Run time state of one broker slot.
struct ObserverPublisher::Slot {
  int index = 0;
  SlotConfig cfg;
  BrokerUrl url;
  bool valid = false;
  SlotState state = SlotState::Disabled;
  std::unique_ptr<Transport> stream;
  std::unique_ptr<WsTransport> ws;
  Transport* top = nullptr;
  mqtt::Client client;
  std::deque<Msg> queue;
  size_t queueBytes = 0;
  uint32_t nextAttemptMs = 0, stateSinceMs = 0, connectedAtMs = 0, lastTxMs = 0, lastRxMs = 0, pingSentMs = 0;
  bool awaitingPing = false;
  int backoffIdx = 0;
  // QoS1 in flight (always the message at the front of "inflightMsg")
  bool inflight = false;
  uint16_t inflightId = 0, nextId = 1;
  uint32_t inflightSentMs = 0;
  int inflightTries = 0;
  Msg inflightMsg;
  // JWT cache
  std::string token;
  uint32_t tokenIat = 0;
  mqtt::ConnectOptions connectOpts;
  SlotStats st;
  SlotDiag diag;
  uint32_t lastLogMs = 0;
  bool logged = false;
};

// Sets up the slots from the settings.
ObserverPublisher::ObserverPublisher(const ObserverConfig& cfg, const PublisherDeps& deps, const QueueLimits& lim)
    : cfg_(cfg), d_(deps), lim_(lim) { setupSlots(); }
// Closes every open link.
ObserverPublisher::~ObserverPublisher() {
  for (auto& s : slots_) if (s->top) s->top->close();
}

// Rebuilds all slots, closing links and staggering the first connects.
void ObserverPublisher::setupSlots() {
  for (auto& s : slots_) if (s->top) s->top->close();
  slots_.clear();
  statusArmed_ = false;
  int stagger = 0;
  for (int i = 0; i < kMaxSlots; i++) {
    std::unique_ptr<Slot> s(new Slot());
    s->index = i;
    s->cfg = cfg_.slots[i];
    s->valid = cfg_.enabled && s->cfg.enabled() && parseBrokerUrl(s->cfg.server, s->url, s->cfg.port);
    if (s->valid) {
      s->state = SlotState::Backoff;
      s->nextAttemptMs = uint32_t(stagger++) * kStaggerMs;  // staggered first connects
    }
    slots_.push_back(std::move(s));
  }
}

// Takes new settings and rebuilds the slots.
void ObserverPublisher::reconfigure(const ObserverConfig& cfg) { cfg_ = cfg; setupSlots(); }

// The current wall clock time.
Stamp ObserverPublisher::now() const {
  Stamp t;
  t.unixSecs = d_.clock->unixSeconds();
  t.micros = d_.clock->microsOfSecond();
  return t;
}
// This observer's name and public key.
Origin ObserverPublisher::origin() const {
  Origin o;
  o.name = cfg_.origin;
  o.id = toHexUpper(d_.signer->publicKey(), 32);
  return o;
}
// The slot's own IATA code, else the common one.
std::string ObserverPublisher::iataFor(const Slot& s) const { return s.cfg.iata.empty() ? cfg_.iata : s.cfg.iata; }
// The topic of a slot for a message type.
std::string ObserverPublisher::slotTopic(int i, const char* type) const {
  const Slot& s = *slots_[i];
  return expandTopic(s.cfg.topic, iataFor(s), toHexUpper(d_.signer->publicKey(), 32), type, s.cfg.token);
}
// The state of a slot.
SlotState ObserverPublisher::slotState(int i) const { return slots_[i]->state; }
// The counters of a slot with its current queue size.
SlotStats ObserverPublisher::slotStats(int i) const {
  SlotStats r = slots_[i]->st;
  r.queued = slots_[i]->queue.size();
  r.queuedBytes = slots_[i]->queueBytes;
  return r;
}

// The last failure of a slot.
const SlotDiag& ObserverPublisher::slotDiag(int i) const { return slots_[i]->diag; }

// Stores a failure and may log it, at most one line per 2000 ms and slot.
void ObserverPublisher::noteDiag(Slot& s, uint32_t nowMs, const LinkDiag& why, bool log) {
  if (&why != &s.diag.d) s.diag.d = why;
  s.diag.atMs = nowMs;
  s.diag.has = true;
  // One line per failed attempt; the backoff ladder (>= 10 s) already spaces attempts, this is a second guard.
  if (log && d_.log && (!s.logged || nowMs - s.lastLogMs >= 2000)) {
    static char line[160];  // one NetTask thread: static keeps it off the small task stack
    snprintf(line, sizeof line, "[obs] slot %d failed at %s: %s", s.index + 1, failStageName(why.stage), why.detail);
    d_.log(d_.logCtx, line);
    s.logged = true;
    s.lastLogMs = nowMs;
  }
}

// Records a failure and takes the link down.
void ObserverPublisher::failWith(Slot& s, uint32_t nowMs, const LinkDiag& why, bool charge) {
  noteDiag(s, nowMs, why, charge);
  fail(s, nowMs, charge);
}

// The link of an Opening slot failed, closed or ran out of time: take the transport's own reason when it has one.
void ObserverPublisher::openingFailed(Slot& s, uint32_t nowMs, bool timedOut) {
  LinkDiag& w = s.diag.d;  // built in place: the NetTask stack is small
  if (!s.top->failure(w)) {
    FailStage at = s.top->progress();
    if (timedOut) w.setf(FailStage::Timeout, "timeout_open", "no connection after %u s, stuck at %s", unsigned((nowMs - s.stateSinceMs) / 1000), failStageName(at));
    else if (s.top->state() == LinkState::Closed) w.set(FailStage::Closed, "closed_open", "connection closed while opening");
    else w.setf(at, "link_failed", "%s connect failed", failStageName(at));
  }
  failWith(s, nowMs, w);
}

// The status message of this repeater.
std::string ObserverPublisher::buildStatus(bool online) {
  StatusInfo info;
  info.model = "Heltec V4";
  info.firmwareVersion = "maarse";
  info.clientVersion = "maarse-repeater";
  info.role = "repeater";
  if (d_.status) d_.status->fill(info);
  return buildStatusJson(origin(), now(), online, info);
}

// Queues a message, dropping the oldest ones at the limits.
void ObserverPublisher::enqueue(Slot& s, Msg m, bool front) {
  size_t sz = m.payload->size() + m.topic.size();
  while (!s.queue.empty() && (s.queue.size() >= lim_.maxMessages || s.queueBytes + sz > lim_.maxBytes)) {
    s.queueBytes -= s.queue.front().payload->size() + s.queue.front().topic.size();
    s.queue.pop_front();  // drop-oldest
    s.st.dropped++;
  }
  if (sz > lim_.maxBytes) { s.st.dropped++; return; }
  s.queueBytes += sz;
  if (front) s.queue.push_front(std::move(m)); else s.queue.push_back(std::move(m));
}

// Queues one message on every slot that wants it; data is not kept for slots that are down.
void ObserverPublisher::fanOut(const char* type, const std::string& json, uint8_t qos, bool retainIfAllowed, int payloadType,
                               bool onlyConnected) {
  auto payload = std::make_shared<const std::string>(json);
  for (int i = 0; i < kMaxSlots; i++) {
    Slot& s = *slots_[i];
    if (!s.valid) continue;
    if (payloadType >= 0 && !(s.cfg.packetFilter & (1u << (payloadType & 15)))) continue;
    // Live data is not buffered across an outage: only slots with a connection up or being set up take it.
    bool live = s.state == SlotState::Connected || s.state == SlotState::Handshake || s.state == SlotState::Opening;
    if (onlyConnected ? s.state != SlotState::Connected : !live) continue;
    Msg m;
    m.topic = slotTopic(i, type);
    m.payload = payload;
    m.qos = qos;
    m.retain = retainIfAllowed && s.cfg.retain;
    enqueue(s, std::move(m));
  }
}

// True when some slot is connected or connecting.
bool ObserverPublisher::anyLive() const {
  for (int i = 0; i < kMaxSlots; i++) {
    const Slot& s = *slots_[i];
    if (s.valid && (s.state == SlotState::Connected || s.state == SlotState::Handshake || s.state == SlotState::Opening)) return true;
  }
  return false;
}

// Publishes a received or sent frame to the packets and raw topics.
void ObserverPublisher::onPacket(bool isTx, const uint8_t* raw, size_t len, float snr, int rssi, float score) {
  if (!cfg_.enabled || (!cfg_.packets && !cfg_.raw)) return;
  if (isTx ? !cfg_.tx : !cfg_.rx) return;
  if (!d_.clock->synced()) { skippedUnsynced_++; return; }  // timestamps would be wrong: pause
  if (!anyLive()) return;  // G: no broker connection to feed: do not decode or build JSON (heap churn) for nothing
  PacketView pv;
  if (!d_.decoder->decode(raw, len, pv)) return;
  if (isTx && cfg_.txAdvertOnly) {  // mqtt.tx advert: own adverts only, not forwarded traffic
    if (!pv.hasAdvertKey || memcmp(pv.advertKey, d_.signer->publicKey(), 32) != 0) return;
  }
  Stamp t = now();
  Origin o = origin();
  if (cfg_.packets) fanOut("packets", buildPacketJson(o, t, isTx, raw, len, pv, snr, rssi, score), 0, false, pv.payloadType, false);
  if (cfg_.raw) fanOut("raw", buildRawJson(o, t, raw, len), 0, false, pv.payloadType, false);
}

// Publishes the neighbour list to connected brokers.
void ObserverPublisher::publishNeighbors(const std::vector<NeighborEntry>& n, const std::string& sc, const std::string& dsc) {
  if (!cfg_.enabled || !cfg_.neighbors) return;
  if (!d_.clock->synced()) { skippedUnsynced_++; return; }
  fanOut("neighbors", buildNeighborsJson(origin(), now(), sc, dsc, n, int(n.size())), 1, false, -1, true);
}

// Takes a slot down, clears its queue and sets the next attempt, with growing delay when the failure
// is charged.
void ObserverPublisher::fail(Slot& s, uint32_t nowMs, bool charge) {
  bool wasConnected = s.state == SlotState::Connected;
  bool stable = wasConnected && nowMs - s.connectedAtMs >= kStableMs;
  if (s.top) s.top->close();
  s.ws.reset(); s.stream.reset(); s.top = nullptr;
  s.inflight = false;
  s.awaitingPing = false;
  // Queued live data is stale after an outage.
  s.queue.clear(); s.queueBytes = 0;
  if (charge) {
    s.st.failures++;
    if (stable) s.backoffIdx = 0;
    uint32_t base = kBackoffSecs[s.backoffIdx < kBackoffSteps ? s.backoffIdx : kBackoffSteps - 1] * 1000u;
    uint32_t jitter = d_.rng ? d_.rng->next32() % (base / 5 + 1) : 0;
    s.nextAttemptMs = nowMs + base + jitter;
    if (s.backoffIdx < kBackoffSteps - 1) s.backoffIdx++;
  } else {
    s.nextAttemptMs = nowMs;
  }
  s.state = SlotState::Backoff;
  s.stateSinceMs = nowMs;
}

// Builds the CONNECT options, making a new login token when needed, and starts opening the link.
void ObserverPublisher::startConnect(Slot& s, uint32_t nowMs) {
  mqtt::ConnectOptions co;
  const std::string device = toHexUpper(d_.signer->publicKey(), 32);
  co.clientId = "maarse_" + device.substr(0, 16) + "_" + std::to_string(s.index + 1);
  co.keepAliveSecs = s.cfg.keepAliveSecs;
  switch (s.cfg.auth()) {
    case SlotAuth::Jwt: {
      uint32_t t = d_.clock->unixSeconds();
      if (t < 1700000000u) {  // 2023-11: a clock that was never set (1970) or reset would give a token the broker refuses
        LinkDiag& w = s.diag.d;  // built in place: the NetTask stack is small
        w.setf(FailStage::Clock, "clock_invalid", "system time %u is before 2023-11: clock not really synced", (unsigned)t);
        failWith(s, nowMs, w);
        return;
      }
      bool stale = s.token.empty() || t < s.tokenIat || t >= s.tokenIat + s.cfg.tokenLifetimeSecs / 2;
      if (stale) {
        JwtClaims c;
        c.audience = s.cfg.audience;
        c.issuedAt = t;
        c.lifetimeSecs = s.cfg.tokenLifetimeSecs;
        c.owner = cfg_.owner;
        c.email = cfg_.email;
        const char* why = nullptr;
        if (!createJwt(*d_.signer, c, s.token, &why)) {
          s.token.clear();
          LinkDiag& w = s.diag.d;  // built in place: the NetTask stack is small
          w.setf(FailStage::Jwt, "jwt_failed", "cannot make login token: %s", why ? why : "unknown");
          failWith(s, nowMs, w);
          return;
        }
        s.tokenIat = t;
      }
      co.username = mqttUsernameForKey(d_.signer->publicKey());
      co.password = s.token;
      break;
    }
    case SlotAuth::UserPass: co.username = s.cfg.username; co.password = s.cfg.password; break;
    case SlotAuth::None: break;
  }
  co.hasWill = true;
  co.willTopic = slotTopic(s.index, "status");
  co.willPayload = buildStatus(false);
  co.willQos = 1;
  co.willRetain = s.cfg.retain;

  s.stream = d_.factory->createStream();
  if (!s.stream) {
    LinkDiag& w = s.diag.d;  // built in place: the NetTask stack is small
    w.set(FailStage::Heap, "no_stream", "could not create the network stream (out of memory)");
    failWith(s, nowMs, w);
    return;
  }
  if (s.url.websocket()) {
    bool defPort = (s.url.scheme == Scheme::Wss && s.url.port == 443) || (s.url.scheme == Scheme::Ws && s.url.port == 80);
    std::string hostHdr = defPort ? s.url.host : s.url.host + ":" + std::to_string(s.url.port);
    s.ws.reset(new WsTransport(s.stream.get(), d_.rng, hostHdr, s.url.path));
    s.top = s.ws.get();
  } else {
    s.top = s.stream.get();
  }
  s.client.attach(s.top);
  if (!s.top->open(s.url.host.c_str(), s.url.port, s.url.tls())) {
    LinkDiag& w = s.diag.d;  // built in place: the NetTask stack is small
    if (!s.top->failure(w)) w.set(FailStage::Tcp, "open_refused", "network stream refused to start connecting");
    failWith(s, nowMs, w);
    return;
  }
  s.connectOpts = co;
  s.state = SlotState::Opening;
  s.stateSinceMs = nowMs;
}

// Sends queued messages, with one QoS 1 message in flight at a time.
void ObserverPublisher::trySend(Slot& s, uint32_t nowMs) {
  for (int sent = 0; sent < 8; sent++) {
    if (s.client.pendingTx() > mqtt::Client::kTxCap / 2) return;
    // First eligible message: QoS1 only when nothing is in flight, so QoS0 data is not blocked by a stalled ack.
    auto it = s.queue.begin();
    for (; it != s.queue.end(); ++it) if (it->qos == 0 || !s.inflight) break;
    if (it == s.queue.end()) return;
    Msg m = *it;
    s.queueBytes -= m.payload->size() + m.topic.size();
    s.queue.erase(it);
    uint16_t id = 0;
    if (m.qos > 0) {
      id = s.nextId++;
      if (s.nextId == 0) s.nextId = 1;
    }
    if (!s.client.sendPublish(m.topic, *m.payload, m.qos, m.retain, false, id)) { enqueue(s, m, true); return; }
    s.lastTxMs = nowMs;
    s.st.published++;
    if (m.qos > 0) {
      s.inflight = true; s.inflightId = id; s.inflightSentMs = nowMs; s.inflightTries = 1; s.inflightMsg = m;
    }
  }
}

// Advances one slot: waits for the clock, opens the link, does the MQTT handshake and keeps a
// connection alive with resend, ping and token renewal.
void ObserverPublisher::tickSlot(Slot& s, uint32_t nowMs) {
  if (!s.valid) return;
  const bool synced = d_.clock->synced();
  switch (s.state) {
    case SlotState::Disabled: return;
    case SlotState::WaitingClock:
    case SlotState::Backoff:
      if (!synced) {  // JWT and timestamps need real time
        if (s.state != SlotState::WaitingClock) {
          LinkDiag& w = s.diag.d;  // built in place: the NetTask stack is small
          w.set(FailStage::Clock, "clock_wait", "waiting for the clock to be set (NTP)");
          noteDiag(s, nowMs, w, false);
        }
        s.state = SlotState::WaitingClock;
        return;
      }
      s.state = SlotState::Backoff;
      if (int32_t(nowMs - s.nextAttemptMs) >= 0) startConnect(s, nowMs);
      return;
    case SlotState::Opening: {
      LinkState ls = s.top->state();
      if (ls == LinkState::Open) {
        if (!s.client.sendConnect(s.connectOpts)) {
          LinkDiag& w = s.diag.d;  // built in place: the NetTask stack is small
          w.set(FailStage::MqttConnect, "connect_not_sent", "could not queue the MQTT CONNECT packet (transmit buffer full)");
          failWith(s, nowMs, w);
          return;
        }
        s.diag.openMs = s.top->connectMs();
        s.state = SlotState::Handshake;
        s.stateSinceMs = nowMs;
      } else if (ls == LinkState::Failed || ls == LinkState::Closed) {
        openingFailed(s, nowMs, false);
      } else if (nowMs - s.stateSinceMs > kOpenTimeoutMs) {
        openingFailed(s, nowMs, true);
      }
      return;
    }
    case SlotState::Handshake: {
      s.client.flush();
      mqtt::Client::Result r = s.client.poll();
      if (r.event == mqtt::Client::Event::ConnAck) {
        if (r.connackCode != 0) {  // refused: fresh token next time
          s.token.clear();
          static const char* const kMeaning[] = {"accepted", "unacceptable protocol version", "client id rejected", "server unavailable",
                                                 "bad username or password (login token refused)", "not authorized"};
          char code[kDiagCodeLen];
          snprintf(code, sizeof code, "connack_%u", (unsigned)r.connackCode);
          LinkDiag& w = s.diag.d;  // built in place: the NetTask stack is small
          w.setf(FailStage::Connack, code, "CONNACK %u: %s%s", (unsigned)r.connackCode,
                 r.connackCode < 6 ? kMeaning[r.connackCode] : "unknown refusal code",
                 (r.connackCode >= 4 && s.cfg.auth() == SlotAuth::Jwt && cfg_.owner.empty()) ? "; mqtt.owner is empty" : "");
          failWith(s, nowMs, w);
          return;
        }
        s.state = SlotState::Connected;
        s.connectedAtMs = s.lastTxMs = s.lastRxMs = nowMs;
        s.st.connects++;
        Msg m;
        m.topic = slotTopic(s.index, "status");
        m.payload = std::make_shared<const std::string>(buildStatus(true));
        m.qos = 1;
        m.retain = s.cfg.retain;
        enqueue(s, std::move(m), true);
      } else if (r.event == mqtt::Client::Event::Error) {
        LinkDiag& w = s.diag.d;  // built in place: the NetTask stack is small
        w.set(FailStage::Connack, "bad_packet", "malformed or oversized MQTT packet instead of CONNACK");
        failWith(s, nowMs, w);
      } else if (s.top->state() != LinkState::Open) {
        LinkDiag& w = s.diag.d;  // built in place: the NetTask stack is small
        if (!s.top->failure(w)) w.set(FailStage::Closed, "closed_connect", "broker closed the connection after CONNECT, no CONNACK");
        failWith(s, nowMs, w);
      } else if (nowMs - s.stateSinceMs > kConnackTimeoutMs) {
        LinkDiag& w = s.diag.d;  // built in place: the NetTask stack is small
        w.setf(FailStage::Connack, "connack_timeout", "no CONNACK within %u s", unsigned(kConnackTimeoutMs / 1000));
        failWith(s, nowMs, w);
      }
      return;
    }
    case SlotState::Connected: {
      for (int i = 0; i < 4; i++) {
        mqtt::Client::Result r = s.client.poll();
        if (r.event == mqtt::Client::Event::None) break;
        s.lastRxMs = nowMs;
        if (r.event == mqtt::Client::Event::Error) {
          LinkDiag& w = s.diag.d;  // built in place: the NetTask stack is small
          w.set(FailStage::Closed, "bad_packet", "malformed or oversized MQTT packet from broker");
          failWith(s, nowMs, w);
          return;
        }
        if (r.event == mqtt::Client::Event::PingResp) s.awaitingPing = false;
        if (r.event == mqtt::Client::Event::PubAck && s.inflight && r.packetId == s.inflightId) { s.inflight = false; s.st.acked++; }
      }
      if (s.top->state() != LinkState::Open) {
        LinkDiag& w = s.diag.d;  // built in place: the NetTask stack is small
        if (!s.top->failure(w)) w.set(FailStage::Closed, "closed", "broker closed the connection");
        failWith(s, nowMs, w);
        return;
      }
      // JWT renewal at 50% of the lifetime: clean reconnect with a new token, no backoff charge.
      if (s.cfg.auth() == SlotAuth::Jwt && synced && d_.clock->unixSeconds() >= s.tokenIat + s.cfg.tokenLifetimeSecs / 2) {
        s.client.sendDisconnect();
        fail(s, nowMs, false);
        return;
      }
      if (s.inflight && nowMs - s.inflightSentMs >= kPubackTimeoutMs) {
        if (s.inflightTries >= 2) {
          LinkDiag& w = s.diag.d;  // built in place: the NetTask stack is small
          w.set(FailStage::Timeout, "puback_timeout", "no PUBACK after a resend");
          failWith(s, nowMs, w);
          return;
        }
        if (s.client.sendPublish(s.inflightMsg.topic, *s.inflightMsg.payload, s.inflightMsg.qos, s.inflightMsg.retain, true, s.inflightId)) {
          s.inflightTries++; s.inflightSentMs = nowMs; s.lastTxMs = nowMs; s.st.retransmits++;
        }
      }
      uint32_t kaMs = uint32_t(s.cfg.keepAliveSecs) * 1000u;
      if (s.awaitingPing && nowMs - s.pingSentMs > kaMs) {
        LinkDiag& w = s.diag.d;  // built in place: the NetTask stack is small
        w.setf(FailStage::Timeout, "ping_timeout", "no PINGRESP within the keepalive of %u s", unsigned(kaMs / 1000));
        failWith(s, nowMs, w);
        return;
      }
      if (!s.awaitingPing && nowMs - s.lastTxMs >= kaMs / 2 && s.client.sendPing()) {
        s.awaitingPing = true; s.pingSentMs = nowMs; s.lastTxMs = nowMs;
      }
      trySend(s, nowMs);
      s.client.flush();
      return;
    }
  }
}

// Advances every slot and publishes the periodic status.
void ObserverPublisher::tick(uint32_t nowMs) {
  if (!cfg_.enabled) return;
  for (auto& s : slots_) tickSlot(*s, nowMs);
  if (cfg_.status && d_.clock->synced()) {
    if (!statusArmed_) { statusArmed_ = true; nextStatusMs_ = nowMs + cfg_.statusIntervalMs; }
    else if (int32_t(nowMs - nextStatusMs_) >= 0) {
      nextStatusMs_ = nowMs + cfg_.statusIntervalMs;
      fanOut("status", buildStatus(true), 1, true, -1, true);
    }
  }
}

}  // namespace obs
}  // namespace maarse
