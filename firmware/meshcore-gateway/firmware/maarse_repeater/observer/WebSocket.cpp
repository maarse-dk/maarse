#include "WebSocket.h"
#include "Codec.h"

namespace maarse {
namespace obs {

void wsEncodeFrame(uint8_t opcode, const uint8_t* p, size_t len, bool mask, uint32_t key, std::vector<uint8_t>& out) {
  out.push_back(0x80 | (opcode & 0x0F));
  uint8_t m = mask ? 0x80 : 0;
  if (len < 126) out.push_back(m | uint8_t(len));
  else if (len < 65536) { out.push_back(m | 126); out.push_back(uint8_t(len >> 8)); out.push_back(uint8_t(len)); }
  else {
    out.push_back(m | 127);
    for (int i = 7; i >= 0; i--) out.push_back(uint8_t((uint64_t(len) >> (i * 8)) & 0xFF));
  }
  uint8_t k[4] = {uint8_t(key >> 24), uint8_t(key >> 16), uint8_t(key >> 8), uint8_t(key)};
  if (mask) out.insert(out.end(), k, k + 4);
  for (size_t i = 0; i < len; i++) out.push_back(mask ? uint8_t(p[i] ^ k[i & 3]) : p[i]);
}

bool wsDecodeFrame(std::vector<uint8_t>& b, WsFrame& f, bool* tooBig, size_t maxPayload) {
  if (b.size() < 2) return false;
  f.fin = b[0] & 0x80;
  f.opcode = b[0] & 0x0F;
  f.masked = b[1] & 0x80;
  uint64_t len = b[1] & 0x7F;
  size_t pos = 2;
  if (len == 126) { if (b.size() < 4) return false; len = (uint64_t(b[2]) << 8) | b[3]; pos = 4; }
  else if (len == 127) {
    if (b.size() < 10) return false;
    len = 0;
    for (int i = 0; i < 8; i++) len = (len << 8) | b[2 + i];
    pos = 10;
  }
  uint8_t k[4] = {0, 0, 0, 0};
  if (f.masked) { if (b.size() < pos + 4) return false; for (int i = 0; i < 4; i++) k[i] = b[pos + i]; pos += 4; }
  if (len > maxPayload) {  // decided from the header alone: never wait for or buffer an oversized frame
    if (tooBig) *tooBig = true;
    return false;
  }
  if (b.size() < pos + len) return false;
  f.payload.assign(b.begin() + pos, b.begin() + pos + size_t(len));
  if (f.masked) for (size_t i = 0; i < f.payload.size(); i++) f.payload[i] ^= k[i & 3];
  b.erase(b.begin(), b.begin() + pos + size_t(len));
  return true;
}

std::string wsAcceptFor(const std::string& key) {
  std::string s = key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
  uint8_t d[20];
  sha1(reinterpret_cast<const uint8_t*>(s.data()), s.size(), d);
  return base64Encode(d, 20);
}

bool WsTransport::open(const char* host, uint16_t port, bool tls) {
  tx_.clear(); txOff_ = 0; rxRaw_.clear(); rxData_.clear(); rxOff_ = 0;
  uint8_t k[16];
  for (int i = 0; i < 16; i += 4) { uint32_t r = rng_->next32(); k[i] = uint8_t(r); k[i + 1] = uint8_t(r >> 8); k[i + 2] = uint8_t(r >> 16); k[i + 3] = uint8_t(r >> 24); }
  key_ = base64Encode(k, 16);
  phase_ = Phase::TcpConnecting;
  return in_->open(host, port, tls);
}

void WsTransport::drainTx() {
  while (txOff_ < tx_.size()) {
    size_t n = in_->write(tx_.data() + txOff_, tx_.size() - txOff_);
    if (!n) break;
    txOff_ += n;
  }
  if (txOff_ == tx_.size()) { tx_.clear(); txOff_ = 0; }
}

void WsTransport::pump() {
  if (phase_ == Phase::Idle || phase_ == Phase::Failed || phase_ == Phase::Closed) return;
  LinkState s = in_->state();
  if (s == LinkState::Failed) { phase_ = Phase::Failed; return; }
  if (s == LinkState::Closed) { phase_ = Phase::Closed; return; }
  if (phase_ == Phase::TcpConnecting && s == LinkState::Open) {
    std::string req = "GET " + path_ + " HTTP/1.1\r\nHost: " + host_ + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: " +
                      key_ + "\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Protocol: mqtt\r\n\r\n";
    tx_.assign(req.begin(), req.end());
    txOff_ = 0;
    phase_ = Phase::Upgrading;
  }
  if (phase_ == Phase::TcpConnecting) return;
  drainTx();
  uint8_t buf[256];
  for (int i = 0; i < 8; i++) {
    size_t n = in_->read(buf, sizeof buf);
    if (!n) break;
    rxRaw_.insert(rxRaw_.end(), buf, buf + n);
  }
  if (phase_ == Phase::Upgrading) {
    std::string h(rxRaw_.begin(), rxRaw_.end());
    size_t end = h.find("\r\n\r\n");
    if (end == std::string::npos) { if (h.size() > 2048) phase_ = Phase::Failed; return; }
    bool ok = h.compare(0, 9, "HTTP/1.1 ") == 0 && h.compare(9, 3, "101") == 0;
    std::string lower = h.substr(0, end);
    for (auto& c : lower) if (c >= 'A' && c <= 'Z') c = char(c + 32);
    if (lower.find("sec-websocket-protocol: mqtt") == std::string::npos) ok = false;  // not an MQTT endpoint: fail now, not at the CONNACK timeout
    std::string want = "sec-websocket-accept: ";
    size_t at = lower.find(want);
    if (ok && at != std::string::npos) {
      size_t e = h.find("\r\n", at);
      std::string got = h.substr(at + want.size(), (e == std::string::npos ? end : e) - at - want.size());
      ok = got == wsAcceptFor(key_);
    } else ok = false;
    if (!ok) { phase_ = Phase::Failed; return; }
    rxRaw_.erase(rxRaw_.begin(), rxRaw_.begin() + end + 4);
    phase_ = Phase::Open;
  }
  WsFrame f;
  bool tooBig = false;
  while (phase_ == Phase::Open && wsDecodeFrame(rxRaw_, f, &tooBig, kMaxFramePayload)) {
    if (f.masked) { phase_ = Phase::Failed; return; }  // servers must not mask
    switch (f.opcode) {
      case 0: case 1: case 2: rxData_.insert(rxData_.end(), f.payload.begin(), f.payload.end()); break;
      case 9: wsEncodeFrame(10, f.payload.data(), f.payload.size(), true, rng_->next32(), tx_); break;
      case 8: wsEncodeFrame(8, f.payload.data(), f.payload.size() >= 2 ? 2 : 0, true, rng_->next32(), tx_); drainTx(); phase_ = Phase::Closed; break;
      default: break;
    }
  }
  if (phase_ == Phase::Open && (tooBig || rxRaw_.size() > kMaxFramePayload + 16 || rxData_.size() - rxOff_ > kMaxRxData)) {
    phase_ = Phase::Failed;  // hostile or broken broker: close instead of buffering without limit
    rxRaw_.clear(); rxRaw_.shrink_to_fit();
  }
  drainTx();
}

LinkState WsTransport::state() {
  pump();
  switch (phase_) {
    case Phase::Idle: case Phase::Closed: return LinkState::Closed;
    case Phase::TcpConnecting: case Phase::Upgrading: return LinkState::Connecting;
    case Phase::Open: return LinkState::Open;
    default: return LinkState::Failed;
  }
}

size_t WsTransport::write(const uint8_t* d, size_t len) {
  pump();
  if (phase_ != Phase::Open || len == 0) return 0;
  if (tx_.size() - txOff_ > kTxCap) return 0;
  wsEncodeFrame(2, d, len, true, rng_->next32(), tx_);
  drainTx();
  return len;
}

size_t WsTransport::read(uint8_t* buf, size_t cap) {
  pump();
  size_t avail = rxData_.size() - rxOff_;
  size_t n = avail < cap ? avail : cap;
  for (size_t i = 0; i < n; i++) buf[i] = rxData_[rxOff_ + i];
  rxOff_ += n;
  if (rxOff_ == rxData_.size()) { rxData_.clear(); rxOff_ = 0; }
  return n;
}

void WsTransport::close() {
  if (phase_ == Phase::Open) {
    wsEncodeFrame(8, nullptr, 0, true, rng_->next32(), tx_);
    drainTx();
  }
  in_->close();
  phase_ = Phase::Closed;
}

}  // namespace obs
}  // namespace maarse
