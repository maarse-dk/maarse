#pragma once
// ConfigClient: requests to the hybrid gateway firmware over the KISS control command 0x0A
// (schema, settings, status, command line, confirm, revert). It only builds and matches frames;
// the owner sends them (Send) and passes every received 0x0A payload to feed(). Time is passed in
// (milliseconds, any monotonic clock), so a test can drive it with a fake radio.
//
// Request payload : subtype, req_id, data...
// Reply payload   : (subtype | 0x80), req_id, seq, last, chunk...      (chunk <= 380 bytes)
// Error payload   : 0xFF, subtype, req_id, code, text...
// See docs/maybe/hybrid-repeater/config-over-tunnel.md and docs/protocol-spec.md. Codes: 1 bad length,
// 2 bad request, 5 unsupported subtype, 6 denied, 7 busy (retried here), 8 internal error.
#include <cstdint>
#include <deque>
#include <functional>
#include <string>
#include <utility>
#include <vector>

namespace cfg {

// Request subtypes of the gateway control command; a reply carries the subtype with bit 7 set.
enum Sub : uint8_t { SCHEMA = 0x20, GET = 0x21, SET = 0x22, STATUS = 0x23, CLI = 0x24, CONFIRM = 0x25, REVERT = 0x26 };
static const uint8_t kErrorMarker = 0xFF;
static const uint8_t kErrUnsupported = 0x05;  // the firmware does not know the subtype
static const uint8_t kErrDenied = 0x06;       // policy or deny list
static const uint8_t kErrBusy = 0x07;         // the radio main loop was busy: sent again while attempts remain
static const size_t kMaxReply = 64 * 1024;

// Outcome of one request: the reply body, or why it failed (error code, no answer, link lost, unsupported).
struct Result {
  bool ok = false;
  bool timeout = false;
  bool linkLost = false;
  bool unsupported = false;
  int code = 0;
  std::string text;  // the reply body, or the error text
};

// Sends requests to the gateway one at a time and matches the reply pieces to them; not thread safe.
class Client {
public:
  // Hands one request payload to the owner to put on the link.
  using Send = std::function<void(const std::vector<uint8_t>& payload)>;
  // Called once with the outcome of a request.
  using Done = std::function<void(const Result&)>;

  // Keeps the function that puts a payload on the link.
  explicit Client(Send send) : _send(std::move(send)) {}

  // Queues a request. Only one is on the link at a time, in the order they were queued.
  void request(uint8_t sub, const std::string& data, Done done, uint64_t now, uint32_t timeoutMs = 4000, int attempts = 2) {
    Pending p;
    p.sub = sub; p.data = data; p.done = std::move(done); p.timeoutMs = timeoutMs; p.attempts = attempts < 1 ? 1 : attempts;
    _queue.push_back(std::move(p));
    start(now);
  }

  // True while a request is on the link or waiting.
  bool busy() const { return _active || !_queue.empty(); }
  // Number of requests waiting, the one on the link included.
  size_t queued() const { return _queue.size() + (_active ? 1 : 0); }

  // A control payload from the radio (the bytes after the KISS type byte).
  void feed(const uint8_t* b, size_t n, uint64_t now) {
    if (!_active || n < 3) return;
    if (b[0] == kErrorMarker) {
      if (n < 4 || b[1] != _cur.sub || b[2] != _reqId) return;
      if (b[3] == kErrBusy && _attemptNo < _cur.attempts) { send(now); return; }
      Result r; r.code = b[3]; r.unsupported = b[3] == kErrUnsupported;
      r.text.assign((const char*)b + 4, n - 4);
      finish(r, now);
      return;
    }
    if (n < 4 || b[0] != (uint8_t)(_cur.sub | 0x80) || b[1] != _reqId) return;
    const uint8_t seq = b[2], last = b[3];
    if (seq != _expect) return;  // a repeat or a gap: the retry asks again
    _body.append((const char*)b + 4, n - 4);
    _expect++;
    if (_body.size() > kMaxReply) {
      Result r; r.code = -1; r.text = "The reply is too long.";
      finish(r, now);
    } else if (last) {
      Result r; r.ok = true; r.text = std::move(_body);
      finish(r, now);
    } else {
      _deadline = now + _cur.timeoutMs;  // more is coming: the time limit counts from the last piece
    }
  }

  // Time limits and retries.
  void tick(uint64_t now) {
    if (_active && now >= _deadline) {
      if (_attemptNo < _cur.attempts) {
        send(now);
      } else {
        Result r; r.timeout = true; r.text = "The gateway did not answer.";
        finish(r, now);
      }
    }
    start(now);
  }

  // The link to the radio went away: every request fails now.
  void linkLost(uint64_t now) {
    std::deque<Pending> all;
    all.swap(_queue);
    if (_active) {
      Pending cur = std::move(_cur);
      _active = false;
      all.push_front(std::move(cur));
    }
    for (auto& p : all) {
      Result r; r.linkLost = true; r.text = "The connection to the gateway was lost.";
      if (p.done) p.done(r);
    }
  }

private:
  // One queued request with its time limit (ms) and number of attempts.
  struct Pending {
    uint8_t sub = 0; std::string data; Done done; uint32_t timeoutMs = 4000; int attempts = 1;
  };

  // Takes the next queued request and sends it, if none is on the link.
  void start(uint64_t now) {
    if (_active || _queue.empty()) return;
    _cur = std::move(_queue.front());
    _queue.pop_front();
    _active = true;
    _attemptNo = 0;
    send(now);
  }

  // Sends the current request under a new request id (never 0), drops any partial reply and restarts the time limit.
  void send(uint64_t now) {
    _attemptNo++;
    _reqId = (uint8_t)(_reqId + 1);
    if (_reqId == 0) _reqId = 1;
    _expect = 0;
    _body.clear();
    _deadline = now + _cur.timeoutMs;
    std::vector<uint8_t> payload;
    payload.push_back(_cur.sub);
    payload.push_back(_reqId);
    payload.insert(payload.end(), _cur.data.begin(), _cur.data.end());
    _send(payload);
  }

  // Ends the current request, calls its callback and starts the next one.
  void finish(const Result& r, uint64_t now) {
    Done done = std::move(_cur.done);
    _active = false;
    _body.clear();
    if (done) done(r);
    start(now);
  }

  Send _send;
  std::deque<Pending> _queue;
  Pending _cur;
  bool _active = false;
  int _attemptNo = 0;
  uint8_t _reqId = 0, _expect = 0;
  uint64_t _deadline = 0;
  std::string _body;
};

}  // namespace cfg
