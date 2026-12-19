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
static const uint32_t kOpenTimeoutMs = 20000;   // TCP/TLS/WebSocket
static const uint32_t kConnackTimeoutMs = 15000;
static const uint32_t kPubackTimeoutMs = 15000;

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
};

ObserverPublisher::ObserverPublisher(const ObserverConfig& cfg, const PublisherDeps& deps, const QueueLimits& lim)
    : cfg_(cfg), d_(deps), lim_(lim) { setupSlots(); }
ObserverPublisher::~ObserverPublisher() {
  for (auto& s : slots_) if (s->top) s->top->close();
}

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

void ObserverPublisher::reconfigure(const ObserverConfig& cfg) { cfg_ = cfg; setupSlots(); }

Stamp ObserverPublisher::now() const {
  Stamp t;
  t.unixSecs = d_.clock->unixSeconds();
  t.micros = d_.clock->microsOfSecond();
  return t;
}
Origin ObserverPublisher::origin() const {
  Origin o;
  o.name = cfg_.origin;
  o.id = toHexUpper(d_.signer->publicKey(), 32);
  return o;
}
std::string ObserverPublisher::iataFor(const Slot& s) const { return s.cfg.iata.empty() ? cfg_.iata : s.cfg.iata; }
std::string ObserverPublisher::slotTopic(int i, const char* type) const {
  const Slot& s = *slots_[i];
  return expandTopic(s.cfg.topic, iataFor(s), toHexUpper(d_.signer->publicKey(), 32), type, s.cfg.token);
}
SlotState ObserverPublisher::slotState(int i) const { return slots_[i]->state; }
SlotStats ObserverPublisher::slotStats(int i) const {
  SlotStats r = slots_[i]->st;
  r.queued = slots_[i]->queue.size();
  r.queuedBytes = slots_[i]->queueBytes;
  return r;
}

std::string ObserverPublisher::buildStatus(bool online) {
  StatusInfo info;
  info.model = "Heltec V4";
  info.firmwareVersion = "maarse";
  info.clientVersion = "maarse-repeater";
  info.role = "repeater";
  if (d_.status) d_.status->fill(info);
  return buildStatusJson(origin(), now(), online, info);
}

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

bool ObserverPublisher::anyLive() const {
  for (int i = 0; i < kMaxSlots; i++) {
    const Slot& s = *slots_[i];
    if (s.valid && (s.state == SlotState::Connected || s.state == SlotState::Handshake || s.state == SlotState::Opening)) return true;
  }
  return false;
}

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

void ObserverPublisher::publishNeighbors(const std::vector<NeighborEntry>& n, const std::string& sc, const std::string& dsc) {
  if (!cfg_.enabled || !cfg_.neighbors) return;
  if (!d_.clock->synced()) { skippedUnsynced_++; return; }
  fanOut("neighbors", buildNeighborsJson(origin(), now(), sc, dsc, n, int(n.size())), 1, false, -1, true);
}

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

void ObserverPublisher::startConnect(Slot& s, uint32_t nowMs) {
  mqtt::ConnectOptions co;
  const std::string device = toHexUpper(d_.signer->publicKey(), 32);
  co.clientId = "maarse_" + device.substr(0, 16) + "_" + std::to_string(s.index + 1);
  co.keepAliveSecs = s.cfg.keepAliveSecs;
  switch (s.cfg.auth()) {
    case SlotAuth::Jwt: {
      uint32_t t = d_.clock->unixSeconds();
      bool stale = s.token.empty() || t < s.tokenIat || t >= s.tokenIat + s.cfg.tokenLifetimeSecs / 2;
      if (stale) {
        JwtClaims c;
        c.audience = s.cfg.audience;
        c.issuedAt = t;
        c.lifetimeSecs = s.cfg.tokenLifetimeSecs;
        c.owner = cfg_.owner;
        c.email = cfg_.email;
        if (!createJwt(*d_.signer, c, s.token)) { s.token.clear(); fail(s, nowMs); return; }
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
  if (!s.stream) { fail(s, nowMs); return; }
  if (s.url.websocket()) {
    bool defPort = (s.url.scheme == Scheme::Wss && s.url.port == 443) || (s.url.scheme == Scheme::Ws && s.url.port == 80);
    std::string hostHdr = defPort ? s.url.host : s.url.host + ":" + std::to_string(s.url.port);
    s.ws.reset(new WsTransport(s.stream.get(), d_.rng, hostHdr, s.url.path));
    s.top = s.ws.get();
  } else {
    s.top = s.stream.get();
  }
  s.client.attach(s.top);
  if (!s.top->open(s.url.host.c_str(), s.url.port, s.url.tls())) { fail(s, nowMs); return; }
  s.connectOpts = co;
  s.state = SlotState::Opening;
  s.stateSinceMs = nowMs;
}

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

void ObserverPublisher::tickSlot(Slot& s, uint32_t nowMs) {
  if (!s.valid) return;
  const bool synced = d_.clock->synced();
  switch (s.state) {
    case SlotState::Disabled: return;
    case SlotState::WaitingClock:
    case SlotState::Backoff:
      if (!synced) { s.state = SlotState::WaitingClock; return; }  // JWT and timestamps need real time
      s.state = SlotState::Backoff;
      if (int32_t(nowMs - s.nextAttemptMs) >= 0) startConnect(s, nowMs);
      return;
    case SlotState::Opening: {
      LinkState ls = s.top->state();
      if (ls == LinkState::Open) {
        if (!s.client.sendConnect(s.connectOpts)) { fail(s, nowMs); return; }
        s.state = SlotState::Handshake;
        s.stateSinceMs = nowMs;
      } else if (ls == LinkState::Failed || ls == LinkState::Closed || nowMs - s.stateSinceMs > kOpenTimeoutMs) {
        fail(s, nowMs);
      }
      return;
    }
    case SlotState::Handshake: {
      s.client.flush();
      mqtt::Client::Result r = s.client.poll();
      if (r.event == mqtt::Client::Event::ConnAck) {
        if (r.connackCode != 0) { s.token.clear(); fail(s, nowMs); return; }  // refused: fresh token next time
        s.state = SlotState::Connected;
        s.connectedAtMs = s.lastTxMs = s.lastRxMs = nowMs;
        s.st.connects++;
        Msg m;
        m.topic = slotTopic(s.index, "status");
        m.payload = std::make_shared<const std::string>(buildStatus(true));
        m.qos = 1;
        m.retain = s.cfg.retain;
        enqueue(s, std::move(m), true);
      } else if (r.event == mqtt::Client::Event::Error || s.top->state() != LinkState::Open ||
                 nowMs - s.stateSinceMs > kConnackTimeoutMs) {
        fail(s, nowMs);
      }
      return;
    }
    case SlotState::Connected: {
      for (int i = 0; i < 4; i++) {
        mqtt::Client::Result r = s.client.poll();
        if (r.event == mqtt::Client::Event::None) break;
        s.lastRxMs = nowMs;
        if (r.event == mqtt::Client::Event::Error) { fail(s, nowMs); return; }
        if (r.event == mqtt::Client::Event::PingResp) s.awaitingPing = false;
        if (r.event == mqtt::Client::Event::PubAck && s.inflight && r.packetId == s.inflightId) { s.inflight = false; s.st.acked++; }
      }
      if (s.top->state() != LinkState::Open) { fail(s, nowMs); return; }
      // JWT renewal at 50% of the lifetime: clean reconnect with a new token, no backoff charge.
      if (s.cfg.auth() == SlotAuth::Jwt && synced && d_.clock->unixSeconds() >= s.tokenIat + s.cfg.tokenLifetimeSecs / 2) {
        s.client.sendDisconnect();
        fail(s, nowMs, false);
        return;
      }
      if (s.inflight && nowMs - s.inflightSentMs >= kPubackTimeoutMs) {
        if (s.inflightTries >= 2) { fail(s, nowMs); return; }
        if (s.client.sendPublish(s.inflightMsg.topic, *s.inflightMsg.payload, s.inflightMsg.qos, s.inflightMsg.retain, true, s.inflightId)) {
          s.inflightTries++; s.inflightSentMs = nowMs; s.lastTxMs = nowMs; s.st.retransmits++;
        }
      }
      uint32_t kaMs = uint32_t(s.cfg.keepAliveSecs) * 1000u;
      if (s.awaitingPing && nowMs - s.pingSentMs > kaMs) { fail(s, nowMs); return; }
      if (!s.awaitingPing && nowMs - s.lastTxMs >= kaMs / 2 && s.client.sendPing()) {
        s.awaitingPing = true; s.pingSentMs = nowMs; s.lastTxMs = nowMs;
      }
      trySend(s, nowMs);
      s.client.flush();
      return;
    }
  }
}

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
