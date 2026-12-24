#pragma once
// OtaSender: the server side of a firmware update of a hybrid gateway over the KISS control command 0x0A
// (OTA subtypes 0x10..0x1F, see docs/maybe/hybrid-repeater/ota-over-tunnel.md and OtaProtocol.h of the repeater
// firmware). It only builds and matches frames; the owner sends them (Send) and passes every received control
// payload with a subtype in 0x10..0x1F to feed(). Time is passed in (milliseconds, any monotonic clock).
//
// Flow (the radio pulls, so the radio sets the pace):
//   OFFER(manifest) -> radio verifies signature, board, version -> GET(offset, len) ... CHUNK(offset, data) ...
//   -> DONE(version) (image verified and staged) -> the radio restarts into it ON TEST (link drops, comes back)
//   -> STATUS shows the new version with pending=1 -> KEEP (or the radio goes back by itself, or REVERT).
// The server (gateway_firmware.rs) verified the signature already; the radio does it again.
//
// Limits: at most kChunksPerTick chunks leave per tick (the radio relay and the status polling share the link),
// after a lost tunnel the same OFFER is sent again and the radio continues from its own offset.
#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <functional>
#include <iterator>
#include <string>
#include <vector>

namespace otax {

// Subtypes of the firmware update messages inside the control command.
enum Sub : uint8_t {
  OFFER = 0x10, GET = 0x11, CHUNK = 0x12, DONE = 0x13, STATUS = 0x14,
  KEEP = 0x15, REVERT = 0x16,  // test window: keep the new firmware, or go back to the old one now
  FAULT = 0x1F
};
// Radio error codes (OtaProtocol.h ErrCode).
enum Err : uint8_t {
  E_BAD_MANIFEST = 1, E_BAD_SIGNATURE = 2, E_WRONG_BOARD = 3, E_NOT_NEWER = 4, E_TOO_LARGE = 5, E_DISABLED = 6, E_BUSY = 7,
  E_NOT_PAIRED = 8, E_BAD_CHUNK = 9, E_HASH_MISMATCH = 10, E_FLASH = 11, E_TIMEOUT = 12, E_SERVER_ABORT = 13, E_NO_KEY = 14,
  E_BAD_MESSAGE = 15, E_TRIAL = 16, E_NO_TRIAL = 17, E_NOT_READY = 18
};
static const size_t kManifestLen = 112;
static const size_t kMaxChunk = 400;
static const int kChunksPerTick = 3;
static const size_t kMaxImage = 4 * 1024 * 1024;

// Where an update job stands.
enum class State { IDLE, OFFERING, SENDING, INSTALLING, RESTARTING, TESTING, KEPT, WENT_BACK, FAILED, STOPPED };

// Name of a state as written in the status file.
inline const char* stateName(State s) {
  switch (s) {
    case State::IDLE: return "idle";
    case State::OFFERING: return "offering";
    case State::SENDING: return "sending";
    case State::INSTALLING: return "installing";
    case State::RESTARTING: return "restarting";
    case State::TESTING: return "testing";
    case State::KEPT: return "kept";
    case State::WENT_BACK: return "went_back";
    case State::FAILED: return "failed";
    case State::STOPPED: return "stopped";
  }
  return "idle";
}

// The plain failure code the server and the dashboard know for a radio error.
inline const char* codeFor(uint8_t radioError) {
  switch (radioError) {
    case E_BAD_SIGNATURE: return "bad_signature";
    case E_WRONG_BOARD: return "wrong_board";
    case E_NOT_NEWER: return "older";
    case E_BUSY: case E_TRIAL: return "busy";
    case E_DISABLED: case E_NOT_PAIRED: case E_NO_KEY: return "refused";
    case E_SERVER_ABORT: return "stopped";
    case E_TIMEOUT: return "link_lost";
    default: return "rejected_by_radio";
  }
}

// The radio's answer to an OTA status question.
struct RadioStatus {
  uint8_t state = 0, lastError = 0, pending = 0, allow = 0;
  uint32_t running = 0, offered = 0, offset = 0, size = 0;
  uint16_t trialLeftS = 0, board = 0;  // 26-byte status; 0 when the radio sends the short one
  uint8_t rolledBack = 0;
};

// Reads a little-endian 32 bit number.
inline uint32_t get32(const uint8_t* p) { return (uint32_t)p[0] | (uint32_t)p[1] << 8 | (uint32_t)p[2] << 16 | (uint32_t)p[3] << 24; }
// Writes a little-endian 32 bit number.
inline void put32(uint8_t* p, uint32_t v) { p[0] = v; p[1] = v >> 8; p[2] = v >> 16; p[3] = v >> 24; }

// Decodes a status reply of at least 21 bytes (26 with trial time, board and rollback flag); false for anything else.
inline bool decodeStatus(const uint8_t* p, size_t n, RadioStatus& s) {
  if (n < 21 || p[0] != STATUS) return false;
  s.state = p[1]; s.lastError = p[2]; s.pending = p[3]; s.allow = p[4];
  s.running = get32(p + 5); s.offered = get32(p + 9); s.offset = get32(p + 13); s.size = get32(p + 17);
  if (n >= 26) {
    s.trialLeftS = (uint16_t)(p[21] | p[22] << 8);
    s.board = (uint16_t)(p[23] | p[24] << 8);
    s.rolledBack = p[25];
  }
  return true;
}

// Sends one signed firmware image to the radio at the radio's pace and follows the test window; keeps the status file up to date. Not thread safe.
class Sender {
public:
  // Hands one control payload to the owner to put on the link.
  using Send = std::function<void(const std::vector<uint8_t>& payload)>;

  // Keeps the send function and the path of the status file.
  Sender(Send send, std::filesystem::path statusFile) : _send(std::move(send)), _file(std::move(statusFile)) {}

  // Whether a job was started, with a short reason and a text when it was not.
  struct StartResult { bool ok = false; std::string reason, text; };

  // Starts a job. The files were checked by the server; sizes are checked again here.
  StartResult start(const std::string& job, const std::string& manifestPath, const std::string& imagePath, uint32_t toVersion,
                    uint32_t fromVersion, bool link, uint64_t now, uint64_t unixNow) {
    StartResult r;
    if (active()) { r.reason = "busy"; r.text = "An update is already running."; return r; }
    if (!link) { r.reason = "no_gateway"; r.text = "The radio is not connected."; return r; }
    const std::string manifest = readWhole(manifestPath);
    std::string image = readWhole(imagePath);
    if (manifest.size() != kManifestLen || manifest.compare(0, 4, "MOTA") != 0) { r.reason = "no_file"; r.text = "The manifest file is not there."; return r; }
    const uint32_t size = get32((const uint8_t*)manifest.data() + 12);
    if (image.empty() || image.size() != size) { r.reason = "no_file"; r.text = "The image file is not there."; return r; }
    if (image.size() > kMaxImage) { r.reason = "too_large"; r.text = "The image is too large."; return r; }
    _job = job; _manifest = manifest; _image = std::move(image);
    _to = toVersion; _from = fromVersion;
    _next = 0; _end = 0; _confirmed = 0; _code.clear(); _radioCode = 0; _running = 0; _pending = false;
    _restarted = false; _reverting = false; _trialLeft = 0; _board = 0; _rateAt = now; _rateBytes = 0; _rate = 0;
    _startedAt = now; _link = true; _offerTries = 0; _testStart = 0;
    setState(State::OFFERING, now, unixNow);
    sendOffer(now);
    return r = StartResult{true, "", ""};
  }

  // True from the offer until the new firmware is kept, has gone back, failed or was stopped.
  bool active() const {
    return _state == State::OFFERING || _state == State::SENDING || _state == State::INSTALLING || _state == State::RESTARTING || _state == State::TESTING;
  }
  // Current state of the job.
  State state() const { return _state; }
  // Failure code of the last job, empty when none.
  const std::string& code() const { return _code; }
  // Bytes of the image sent or confirmed by the radio.
  uint32_t sentBytes() const { return std::max(_next, _confirmed); }

  // A control payload with a subtype in 0x10..0x1F.
  void feed(const uint8_t* p, size_t n, uint64_t now, uint64_t unixNow) {
    if (n < 1) return;
    switch (p[0]) {
      case GET: onGet(p, n, now, unixNow); break;
      case DONE: if (n == 5 && (_state == State::SENDING || _state == State::OFFERING)) {
          _confirmed = (uint32_t)_image.size(); _next = _end = _confirmed;
          setState(State::INSTALLING, now, unixNow); _statusAt = 0;
        } break;
      case STATUS: { RadioStatus s; if (decodeStatus(p, n, s)) onStatus(s, now, unixNow); break; }
      case FAULT: if (n >= 2) onError(p[1], now, unixNow); break;
      default: break;
    }
  }

  // Follows the link: a loss during install counts as the restart, and a link that is back gets a new offer or status question.
  void onLink(bool up, uint64_t now, uint64_t unixNow) {
    _link = up;
    if (!active()) return;
    if (!up) {
      if (_state == State::INSTALLING || _state == State::TESTING) { _restarted = true; setState(State::RESTARTING, now, unixNow); }
      else if (_state == State::SENDING || _state == State::OFFERING) { _end = _next; }  // wait for the link
      write(unixNow);
      return;
    }
    // Link (back) up.
    if (_state == State::OFFERING || _state == State::SENDING) { _offerTries = 0; sendOffer(now); }  // resume: the radio asks from its offset
    else { _statusAt = 0; }                                                                            // ask what it runs now
  }

  // Sends due chunks, repeats unanswered offers, asks for status, times out after 10 minutes of installing or restarting, and writes progress.
  void tick(uint64_t now, uint64_t unixNow) {
    if (!active()) return;
    // The radio's pulls: a few chunks per tick.
    if (_state == State::SENDING && _link && _next < _end) {
      for (int i = 0; i < kChunksPerTick && _next < _end; i++) sendChunk(now);
      _lastProgress = now;
    }
    if (_state == State::OFFERING && _link && now >= _offerAt + 6000) {
      if (++_offerTries >= 3) return fail("link_lost", 0, now, unixNow);
      sendOffer(now);
    }
    if (_state == State::SENDING && _link && _next >= _end && now > _lastProgress + 30000) {
      // The radio stopped asking: offer again, it continues from its own offset.
      if (++_offerTries >= 4) return fail("link_lost", 0, now, unixNow);
      sendOffer(now); _lastProgress = now;
    }
    if (_link && (_state == State::INSTALLING || _state == State::RESTARTING || _state == State::TESTING) && now >= _statusAt) {
      _statusAt = now + (_state == State::TESTING ? 4000 : 2500);
      query();
    }
    if ((_state == State::INSTALLING || _state == State::RESTARTING) && now > _stateAt + 10 * 60 * 1000) fail("link_lost", 0, now, unixNow);
    // Progress file: about once a second while something happens.
    if (now >= _rateAt + 1000) {
      const uint32_t sent = sentBytes();
      _rate = (uint32_t)((uint64_t)(sent - _rateBytes) * 1000 / std::max<uint64_t>(1, now - _rateAt));
      _rateBytes = sent; _rateAt = now;
      write(unixNow);
    }
    if (_dirty) write(unixNow);
  }

  // Test window: keep the new firmware / go back to the old one.
  bool keep(uint64_t now) {
    if (!_link) return false;
    _statusAt = 0;
    sendBare(KEEP);
    return true;
  }
  // Asks the radio to go back to the old firmware; false when the link is down.
  bool revert(uint64_t now) {
    if (!_link) return false;
    _reverting = true; _statusAt = 0;
    sendBare(REVERT);
    return true;
  }
  // Only while the image is still being sent.
  bool stop(uint64_t now, uint64_t unixNow) {
    if (_state != State::OFFERING && _state != State::SENDING) return false;
    if (_link) { std::vector<uint8_t> f = {FAULT, E_SERVER_ABORT}; _send(f); }
    _code = "stopped";
    setState(State::STOPPED, now, unixNow);
    write(unixNow);
    return true;
  }

  // The job's progress as JSON for the server (job and code are not escaped).
  std::string json(uint64_t unixNow) const {
    char b[640];
    snprintf(b, sizeof(b),
             "{\"updated\":%llu,\"job\":\"%s\",\"state\":\"%s\",\"code\":\"%s\",\"radioCode\":%u,\"sent\":%u,\"total\":%u,\"rate\":%u,"
             "\"from\":%u,\"to\":%u,\"running\":%u,\"pending\":%s,\"link\":%s,\"testStart\":%llu,\"trialLeft\":%u,\"board\":%u}",
             (unsigned long long)unixNow, _job.c_str(), stateName(_state), _code.c_str(), (unsigned)_radioCode, (unsigned)sentBytes(),
             (unsigned)_image.size(), (unsigned)_rate, (unsigned)_from, (unsigned)_to, (unsigned)_running, _pending ? "true" : "false",
             _link ? "true" : "false", (unsigned long long)_testStart, (unsigned)_trialLeft, (unsigned)_board);
    return b;
  }

  // Writes the status file for the server (atomically).
  void write(uint64_t unixNow) {
    _dirty = false;
    if (_file.empty()) return;
    auto tmp = _file; tmp += ".new";
    {
      std::ofstream out(tmp, std::ios::binary);
      out << json(unixNow);
      if (!out) { std::error_code e; std::filesystem::remove(tmp, e); return; }
    }
    std::error_code e;
    std::filesystem::rename(tmp, _file, e);
    if (e) std::filesystem::remove(tmp, e);
  }

private:
  // Reads a whole file given as a UTF-8 path; an unreadable file gives an empty text.
  static std::string readWhole(const std::string& path) {
    std::ifstream in(std::filesystem::u8path(path), std::ios::binary);  // the server writes UTF-8 paths
    return std::string((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
  }

  // Changes state, notes when testing began and writes the status file.
  void setState(State s, uint64_t now, uint64_t unixNow) {
    _state = s; _stateAt = now; _dirty = true;
    if (s == State::TESTING && _testStart == 0) _testStart = unixNow;
    write(unixNow);
  }

  // Ends the job as failed with a plain code and the radio's error number.
  void fail(const char* code, uint8_t radioCode, uint64_t now, uint64_t unixNow) {
    _code = code; _radioCode = radioCode;
    setState(State::FAILED, now, unixNow);
  }

  // Sends the offer (the signed manifest) and restarts the offer timer.
  void sendOffer(uint64_t now) {
    std::vector<uint8_t> f; f.reserve(1 + kManifestLen);
    f.push_back(OFFER);
    f.insert(f.end(), _manifest.begin(), _manifest.end());
    _send(f);
    _offerAt = now; _lastProgress = now;
  }
  // Sends a message that is only its subtype.
  void sendBare(uint8_t sub) { std::vector<uint8_t> f = {sub}; _send(f); }
  // Asks the radio for its update status.
  void query() { sendBare(STATUS); }

  // Sends the next chunk of the requested range, at most 400 bytes.
  void sendChunk(uint64_t) {
    const size_t n = std::min<size_t>(kMaxChunk, _end - _next);
    std::vector<uint8_t> f(5 + n);
    f[0] = CHUNK; put32(f.data() + 1, _next);
    memcpy(f.data() + 5, _image.data() + _next, n);
    _send(f);
    _next += (uint32_t)n;
  }

  // Takes the radio's request for a range of the image: everything before the offset counts as received.
  void onGet(const uint8_t* p, size_t n, uint64_t now, uint64_t unixNow) {
    if (n != 7 || (_state != State::OFFERING && _state != State::SENDING)) return;
    const uint32_t offset = get32(p + 1);
    const uint32_t len = (uint32_t)(p[5] | p[6] << 8);
    if (offset > _image.size()) return;
    _confirmed = offset;       // the radio has everything before this
    _next = offset;            // (re)start there: a repeated GET after a lost chunk simply sends the range again
    _end = (uint32_t)std::min<uint64_t>((uint64_t)offset + len, _image.size());
    _offerTries = 0; _lastProgress = now;
    if (_state == State::OFFERING) setState(State::SENDING, now, unixNow);
  }

  // Takes an error from the radio: "not newer" after data was sent means it already restarted, anything else fails the job (ignored during the test).
  void onError(uint8_t code, uint64_t now, uint64_t unixNow) {
    if (!active()) return;
    if (_state == State::TESTING) return;  // an old error: the test is judged by STATUS
    if (code == E_NOT_NEWER && _confirmed > 0 && (_state == State::SENDING || _state == State::OFFERING)) {
      // The radio already runs the new version: DONE got lost and the radio restarted. Ask what it runs.
      _restarted = true; _statusAt = 0; setState(State::RESTARTING, now, unixNow);
      return;
    }
    fail(codeFor(code), code, now, unixNow);
  }

  // Judges the radio's status after the image was sent: the new version running means testing or kept, the old one after a restart or revert means it went back.
  void onStatus(const RadioStatus& s, uint64_t now, uint64_t unixNow) {
    _running = s.running; _pending = s.pending != 0; _trialLeft = s.trialLeftS; _board = s.board; _dirty = true;
    if (!active()) return;
    if (_state == State::OFFERING || _state == State::SENDING) return;
    if (s.running == _to) {
      if (_state != State::TESTING && _state != State::KEPT) { setState(State::TESTING, now, unixNow); }
      if (s.pending == 0 && _state == State::TESTING) {
        setState(State::KEPT, now, unixNow);  // made permanent (by us, or the radio's own check)
      }
    } else {
      // Not the new firmware: the old one again. Staged/rebooting (state 2/3) means the restart has not happened yet.
      if (s.state == 2 || s.state == 3) return;
      if (_state == State::TESTING || _reverting || _restarted || s.rolledBack) setState(State::WENT_BACK, now, unixNow);
    }
  }

  Send _send;
  std::filesystem::path _file;
  State _state = State::IDLE;
  std::string _job, _manifest, _image, _code;
  uint32_t _from = 0, _to = 0, _running = 0, _next = 0, _end = 0, _confirmed = 0, _rate = 0, _rateBytes = 0;
  uint8_t _radioCode = 0;
  uint16_t _trialLeft = 0, _board = 0;
  bool _pending = false, _link = false, _restarted = false, _reverting = false, _dirty = false;
  int _offerTries = 0;
  uint64_t _offerAt = 0, _lastProgress = 0, _stateAt = 0, _rateAt = 0, _statusAt = 0, _startedAt = 0, _testStart = 0;
};

// The request files of the server (ConfigRpc.h: ops "ota-start", "ota-keep", "ota-revert", "ota-stop") as calls on a Sender.
// Returns the complete reply JSON. "ota-start" data: job id, manifest path, image path, new version, old version (one per line).
// Makes a text safe inside a JSON string (quotes and backslashes escaped, control characters become spaces).
inline std::string jsonText(const std::string& s) {
  std::string out;
  for (unsigned char c : s) { if (c == '"' || c == '\\') { out += '\\'; out += (char)c; } else if (c < 0x20) out += ' '; else out += (char)c; }
  return out;
}
// Builds the reply JSON of an update request (reason is not escaped).
inline std::string rpcReply(bool ok, const std::string& reason, const std::string& text) {
  if (ok) return "{\"ok\":true}";
  return "{\"ok\":false,\"reason\":\"" + reason + "\",\"error\":\"" + jsonText(text) + "\"}";
}
// Runs one "ota-" request from the server on the sender and returns the reply JSON.
inline std::string handleRpc(Sender& sender, const std::string& op, const std::string& data, bool link, uint64_t now, uint64_t unixNow) {
  if (op == "ota-start") {
    std::vector<std::string> lines; size_t at = 0;
    while (at <= data.size()) { size_t n = data.find('\n', at); if (n == std::string::npos) n = data.size(); lines.push_back(data.substr(at, n - at)); at = n + 1; }
    if (lines.size() < 4) return rpcReply(false, "bad_request", "The update request is incomplete.");
    const unsigned long to = strtoul(lines[3].c_str(), nullptr, 10);
    auto r = sender.start(lines[0], lines[1], lines[2], (uint32_t)to, lines.size() > 4 ? (uint32_t)strtoul(lines[4].c_str(), nullptr, 10) : 0, link, now, unixNow);
    return rpcReply(r.ok, r.reason, r.text);
  }
  if (op == "ota-keep") return sender.keep(now) ? rpcReply(true, "", "") : rpcReply(false, "no_gateway", "The radio is not connected.");
  if (op == "ota-revert") return sender.revert(now) ? rpcReply(true, "", "") : rpcReply(false, "no_gateway", "The radio is not connected.");
  if (op == "ota-stop") return sender.stop(now, unixNow) ? rpcReply(true, "", "") : rpcReply(false, "busy", "The image is already sent; it cannot be stopped now.");
  return rpcReply(false, "bad_request", "Unknown operation.");
}

}  // namespace otax
