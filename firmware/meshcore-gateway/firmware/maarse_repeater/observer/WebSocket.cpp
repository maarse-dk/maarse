#include "WebSocket.h"
#include "Codec.h"

namespace maarse {
namespace obs {

// Appends one WebSocket frame, masked when asked.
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

// Takes one whole frame from the buffer and unmasks it; a frame over the limit is refused from its
// header.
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

// The accept value the server must answer for a WebSocket key.
std::string wsAcceptFor(const std::string& key) {
  std::string s = key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
  uint8_t d[20];
  sha1(reinterpret_cast<const uint8_t*>(s.data()), s.size(), d);
  return base64Encode(d, 20);
}

// Resets the buffers, makes a new key and opens the inner transport.
bool WsTransport::open(const char* host, uint16_t port, bool tls) {
  diag_.clear();
  tx_.clear(); txOff_ = 0; rxRaw_.clear(); rxData_.clear(); rxOff_ = 0;
  uint8_t k[16];
  for (int i = 0; i < 16; i += 4) { uint32_t r = rng_->next32(); k[i] = uint8_t(r); k[i + 1] = uint8_t(r >> 8); k[i + 2] = uint8_t(r >> 16); k[i + 3] = uint8_t(r >> 24); }
  key_ = base64Encode(k, 16);
  phase_ = Phase::TcpConnecting;
  return in_->open(host, port, tls);
}

// Marks the layer failed, keeping the first reason.
void WsTransport::failWs(FailStage st, const char* code, const std::string& detail) {
  phase_ = Phase::Failed;
  if (diag_.stage == FailStage::None) diag_.set(st, code, detail.c_str());
}

// This layer's reason, else the inner transport's.
bool WsTransport::failure(LinkDiag& out) {
  if (diag_.stage != FailStage::None) { out = diag_; return true; }
  return in_->failure(out);
}

// What a connecting link is doing.
FailStage WsTransport::progress() { return phase_ == Phase::Upgrading ? FailStage::WsUpgrade : in_->progress(); }

// Writes queued bytes to the inner transport.
void WsTransport::drainTx() {
  while (txOff_ < tx_.size()) {
    size_t n = in_->write(tx_.data() + txOff_, tx_.size() - txOff_);
    if (!n) break;
    txOff_ += n;
  }
  if (txOff_ == tx_.size()) { tx_.clear(); txOff_ = 0; }
}

// Drives the link: sends the upgrade request, checks the answer, then unpacks frames, answering ping
// and close; closes on oversized data.
void WsTransport::pump() {
  if (phase_ == Phase::Idle || phase_ == Phase::Failed || phase_ == Phase::Closed) return;
  LinkState s = in_->state();
  if (s == LinkState::Failed) { phase_ = Phase::Failed; return; }
  if (s == LinkState::Closed) {
    if (phase_ == Phase::Upgrading) diag_.set(FailStage::WsUpgrade, "ws_closed", "server closed the connection before answering the WebSocket upgrade");
    phase_ = Phase::Closed;
    return;
  }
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
    if (end == std::string::npos) { if (h.size() > 2048) failWs(FailStage::WsUpgrade, "ws_header_big", "upgrade answer has no end of header within 2 KB"); return; }
    // First line of the answer, e.g. "HTTP/1.1 403 Forbidden" (kept short: the status holds 95 characters)
    std::string status = h.substr(0, h.find("\r\n"));
    if (status.size() > 60) status.resize(60);
    for (auto& c : status) if (c < 0x20 || c > 0x7E) c = '?';
    bool ok = h.compare(0, 9, "HTTP/1.1 ") == 0 && h.compare(9, 3, "101") == 0;
    if (!ok) {
      char code[kDiagCodeLen] = "ws_http";
      if (h.compare(0, 9, "HTTP/1.1 ") == 0 && h.size() >= 12) snprintf(code, sizeof code, "ws_http_%.3s", h.c_str() + 9);
      failWs(FailStage::WsUpgrade, code, "upgrade refused: " + status);
      return;
    }
    std::string lower = h.substr(0, end);
    for (auto& c : lower) if (c >= 'A' && c <= 'Z') c = char(c + 32);
    if (lower.find("sec-websocket-protocol: mqtt") == std::string::npos) {  // not an MQTT endpoint: fail now, not at the CONNACK timeout
      failWs(FailStage::WsUpgrade, "ws_no_mqtt", "101 without Sec-WebSocket-Protocol: mqtt (not an MQTT endpoint)");
      return;
    }
    std::string want = "sec-websocket-accept: ";
    size_t at = lower.find(want);
    if (at == std::string::npos) { failWs(FailStage::WsUpgrade, "ws_no_accept", "101 without Sec-WebSocket-Accept"); return; }
    size_t e = h.find("\r\n", at);
    std::string got = h.substr(at + want.size(), (e == std::string::npos ? end : e) - at - want.size());
    if (got != wsAcceptFor(key_)) { failWs(FailStage::WsUpgrade, "ws_bad_accept", "Sec-WebSocket-Accept does not match our key"); return; }
    rxRaw_.erase(rxRaw_.begin(), rxRaw_.begin() + end + 4);
    phase_ = Phase::Open;
  }
  WsFrame f;
  bool tooBig = false;
  while (phase_ == Phase::Open && wsDecodeFrame(rxRaw_, f, &tooBig, kMaxFramePayload)) {
    if (f.masked) { failWs(FailStage::Closed, "ws_masked", "server sent a masked WebSocket frame"); return; }  // servers must not mask
    switch (f.opcode) {
      case 0: case 1: case 2: rxData_.insert(rxData_.end(), f.payload.begin(), f.payload.end()); break;
      case 9: wsEncodeFrame(10, f.payload.data(), f.payload.size(), true, rng_->next32(), tx_); break;
      case 8:
        if (diag_.stage == FailStage::None) {
          unsigned cc = f.payload.size() >= 2 ? (unsigned(f.payload[0]) << 8) | f.payload[1] : 0;
          char code[kDiagCodeLen];
          snprintf(code, sizeof code, "ws_close_%u", cc);
          diag_.setf(FailStage::Closed, code, "server closed the WebSocket (close code %u)", cc);
        }
        wsEncodeFrame(8, f.payload.data(), f.payload.size() >= 2 ? 2 : 0, true, rng_->next32(), tx_); drainTx(); phase_ = Phase::Closed; break;
      default: break;
    }
  }
  if (phase_ == Phase::Open && (tooBig || rxRaw_.size() > kMaxFramePayload + 16 || rxData_.size() - rxOff_ > kMaxRxData)) {
    failWs(FailStage::Closed, "ws_flood", "oversized or too many WebSocket frames from broker");  // close instead of buffering without limit
    rxRaw_.clear(); rxRaw_.shrink_to_fit();
  }
  drainTx();
}

// Pumps the link and maps the phase to a link state.
LinkState WsTransport::state() {
  pump();
  switch (phase_) {
    case Phase::Idle: case Phase::Closed: return LinkState::Closed;
    case Phase::TcpConnecting: case Phase::Upgrading: return LinkState::Connecting;
    case Phase::Open: return LinkState::Open;
    default: return LinkState::Failed;
  }
}

// Sends data as one binary frame.
size_t WsTransport::write(const uint8_t* d, size_t len) {
  pump();
  if (phase_ != Phase::Open || len == 0) return 0;
  if (tx_.size() - txOff_ > kTxCap) return 0;
  wsEncodeFrame(2, d, len, true, rng_->next32(), tx_);
  drainTx();
  return len;
}

// Hands out unwrapped bytes.
size_t WsTransport::read(uint8_t* buf, size_t cap) {
  pump();
  size_t avail = rxData_.size() - rxOff_;
  size_t n = avail < cap ? avail : cap;
  for (size_t i = 0; i < n; i++) buf[i] = rxData_[rxOff_ + i];
  rxOff_ += n;
  if (rxOff_ == rxData_.size()) { rxData_.clear(); rxOff_ = 0; }
  return n;
}

// Sends a close frame when open and closes the inner transport.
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
