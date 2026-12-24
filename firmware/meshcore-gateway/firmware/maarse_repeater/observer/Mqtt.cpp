#include "Mqtt.h"

namespace maarse {
namespace obs {
namespace mqtt {

// Appends a 16 bit number, high byte first.
static void putU16(std::vector<uint8_t>& o, uint16_t v) { o.push_back(uint8_t(v >> 8)); o.push_back(uint8_t(v)); }
// Appends a length prefixed string.
static void putStr(std::vector<uint8_t>& o, const std::string& s) {
  putU16(o, uint16_t(s.size()));
  o.insert(o.end(), s.begin(), s.end());
}
// Appends the first byte and the remaining length.
static void putHeader(std::vector<uint8_t>& out, uint8_t b0, size_t remaining) {
  out.push_back(b0);
  do {
    uint8_t d = remaining % 128;
    remaining /= 128;
    if (remaining) d |= 0x80;
    out.push_back(d);
  } while (remaining);
}

// Builds a CONNECT packet with optional will, user name and password.
void encodeConnect(const ConnectOptions& c, std::vector<uint8_t>& out) {
  std::vector<uint8_t> b;
  putStr(b, "MQTT");
  b.push_back(4);
  uint8_t flags = 0;
  if (c.cleanSession) flags |= 0x02;
  if (c.hasWill) { flags |= 0x04; flags |= uint8_t((c.willQos & 3) << 3); if (c.willRetain) flags |= 0x20; }
  if (!c.password.empty()) flags |= 0x40;
  if (!c.username.empty()) flags |= 0x80;
  b.push_back(flags);
  putU16(b, c.keepAliveSecs);
  putStr(b, c.clientId);
  if (c.hasWill) { putStr(b, c.willTopic); putStr(b, c.willPayload); }
  if (!c.username.empty()) putStr(b, c.username);
  if (!c.password.empty()) putStr(b, c.password);
  putHeader(out, CONNECT << 4, b.size());
  out.insert(out.end(), b.begin(), b.end());
}

// Builds a PUBLISH packet.
void encodePublish(const std::string& topic, const std::string& payload, uint8_t qos, bool retain, bool dup, uint16_t id,
                   std::vector<uint8_t>& out) {
  std::vector<uint8_t> b;
  putStr(b, topic);
  if (qos > 0) putU16(b, id);
  b.insert(b.end(), payload.begin(), payload.end());
  uint8_t b0 = uint8_t(PUBLISH << 4) | uint8_t((qos & 3) << 1) | (retain ? 1 : 0) | (dup ? 8 : 0);
  putHeader(out, b0, b.size());
  out.insert(out.end(), b.begin(), b.end());
}
// Builds a PUBACK.
void encodePubAck(uint16_t id, std::vector<uint8_t>& out) { putHeader(out, PUBACK << 4, 2); putU16(out, id); }
// Builds a PINGREQ.
void encodePingReq(std::vector<uint8_t>& out) { putHeader(out, PINGREQ << 4, 0); }
// Builds a PINGRESP.
void encodePingResp(std::vector<uint8_t>& out) { putHeader(out, PINGRESP << 4, 0); }
// Builds a DISCONNECT.
void encodeDisconnect(std::vector<uint8_t>& out) { putHeader(out, DISCONNECT << 4, 0); }
// Builds a CONNACK with a return code.
void encodeConnAck(uint8_t rc, std::vector<uint8_t>& out) { putHeader(out, CONNACK << 4, 2); out.push_back(0); out.push_back(rc); }

// Takes the next whole packet out of the buffer; a bad or too large length sets the error state.
bool Decoder::next(Packet& p) {
  if (error_ || buf_.size() < 2) return false;
  size_t mult = 1, rem = 0, i = 1;
  for (;; i++) {
    if (i >= buf_.size()) return false;
    if (i > 4) { error_ = true; return false; }
    rem += size_t(buf_[i] & 0x7F) * mult;
    if (!(buf_[i] & 0x80)) { i++; break; }
    mult *= 128;
  }
  if (rem > maxBody_) { error_ = true; buf_.clear(); buf_.shrink_to_fit(); return false; }  // before any waiting/buffering
  if (buf_.size() < i + rem) return false;
  p.type = buf_[0] >> 4;
  p.flags = buf_[0] & 0x0F;
  p.body.assign(buf_.begin() + i, buf_.begin() + i + rem);
  buf_.erase(buf_.begin(), buf_.begin() + i + rem);
  return true;
}

// Reads a length prefixed string and advances the position.
static bool getStr(const std::vector<uint8_t>& b, size_t& pos, std::string& s) {
  if (pos + 2 > b.size()) return false;
  size_t n = (size_t(b[pos]) << 8) | b[pos + 1];
  pos += 2;
  if (pos + n > b.size()) return false;
  s.assign(reinterpret_cast<const char*>(&b[pos]), n);
  pos += n;
  return true;
}

// Parses a CONNECT packet.
bool parseConnect(const Packet& p, ConnectOptions& c) {
  if (p.type != CONNECT) return false;
  size_t pos = 0;
  std::string proto;
  if (!getStr(p.body, pos, proto) || proto != "MQTT" || pos + 4 > p.body.size()) return false;
  pos++;  // level
  uint8_t f = p.body[pos++];
  c.keepAliveSecs = uint16_t((p.body[pos] << 8) | p.body[pos + 1]);
  pos += 2;
  c.cleanSession = f & 2;
  if (!getStr(p.body, pos, c.clientId)) return false;
  c.hasWill = f & 4;
  if (c.hasWill) {
    c.willQos = (f >> 3) & 3;
    c.willRetain = f & 0x20;
    if (!getStr(p.body, pos, c.willTopic) || !getStr(p.body, pos, c.willPayload)) return false;
  }
  if ((f & 0x80) && !getStr(p.body, pos, c.username)) return false;
  if ((f & 0x40) && !getStr(p.body, pos, c.password)) return false;
  return true;
}

// Parses a PUBLISH packet.
bool parsePublish(const Packet& p, PublishInfo& o) {
  if (p.type != PUBLISH) return false;
  o.qos = (p.flags >> 1) & 3;
  o.retain = p.flags & 1;
  o.dup = p.flags & 8;
  size_t pos = 0;
  if (!getStr(p.body, pos, o.topic)) return false;
  if (o.qos > 0) {
    if (pos + 2 > p.body.size()) return false;
    o.packetId = uint16_t((p.body[pos] << 8) | p.body[pos + 1]);
    pos += 2;
  }
  o.payload.assign(reinterpret_cast<const char*>(p.body.data()) + pos, p.body.size() - pos);
  return true;
}

// Queues a CONNECT and flushes.
bool Client::sendConnect(const ConnectOptions& o) {
  if (tx_.size() - txOff_ > kTxCap) return false;
  encodeConnect(o, tx_);
  flush();
  return true;
}
// Queues a PUBLISH and flushes.
bool Client::sendPublish(const std::string& topic, const std::string& payload, uint8_t qos, bool retain, bool dup, uint16_t id) {
  if (tx_.size() - txOff_ > kTxCap) return false;
  encodePublish(topic, payload, qos, retain, dup, id, tx_);
  flush();
  return true;
}
// Queues a PINGREQ and flushes.
bool Client::sendPing() {
  if (tx_.size() - txOff_ > kTxCap) return false;
  encodePingReq(tx_);
  flush();
  return true;
}
// Queues a DISCONNECT and flushes.
void Client::sendDisconnect() { encodeDisconnect(tx_); flush(); }

// Writes as much queued data as the transport takes.
void Client::flush() {
  if (!t_) return;
  while (txOff_ < tx_.size()) {
    size_t n = t_->write(tx_.data() + txOff_, tx_.size() - txOff_);
    if (n == 0) break;
    txOff_ += n;
  }
  if (txOff_ == tx_.size()) { tx_.clear(); txOff_ = 0; }
}

// Flushes, reads what is waiting and returns the event of at most one packet; ignored packet types
// give None.
Client::Result Client::poll() {
  Result r;
  if (!t_) return r;
  flush();
  uint8_t buf[256];
  for (int i = 0; i < 8; i++) {  // bounded work per call
    size_t n = t_->read(buf, sizeof buf);
    if (!n) break;
    dec_.feed(buf, n);
  }
  Packet p;
  if (dec_.next(p)) {
    switch (p.type) {
      case CONNACK:
        if (p.body.size() < 2) { r.event = Event::Error; break; }
        r.event = Event::ConnAck;
        r.connackCode = p.body[1];
        break;
      case PUBACK:
        if (p.body.size() < 2) { r.event = Event::Error; break; }
        r.event = Event::PubAck;
        r.packetId = uint16_t((p.body[0] << 8) | p.body[1]);
        break;
      case PINGRESP: r.event = Event::PingResp; break;
      default: break;  // ignored
    }
  }
  if (dec_.error()) r.event = Event::Error;
  return r;
}

}  // namespace mqtt
}  // namespace obs
}  // namespace maarse
