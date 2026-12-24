#pragma once
// ConfigRpc: the worker's side of managing a hybrid gateway from the backbone dashboard.
//
//  * The server leaves a request in  <data>/gateway-<id>-rpc/req-<name>.txt  (see below); the worker
//    answers in  rep-<name>.json  (written atomically). Files, like the other worker files, because they
//    survive a restart of either side and need no extra port. The worker removes a request when it takes
//    it and removes answers nobody collected after a minute.
//  * Every 10 s (every minute for a plain modem) the worker asks the radio for STATUS and writes
//    <data>/hybrid-<id>.json; after a (re)connect it also caches the schema in gateway-<id>-schema.json.
//  * A setting applied "on trial" (Wi-Fi, tunnel) reverts on the radio after 60 s unless confirmed; the
//    worker confirms by itself when the radio is back on the link with the new settings.
//
// Request file: line 1 = operation (schema get set status cli confirm revert), line 2 = flags
// (space separated: "trial", "auto"), the rest = the data (a key, a JSON object or one command line).
#include "ConfigClient.h"
#include <functional>
#include <algorithm>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <map>
#include <set>
#include <sstream>
#include <string>

namespace cfg {

// Escapes a text for use inside a JSON string (bytes above 0x7F are copied as they are).
inline std::string jsonEscape(const std::string& s) {
  std::string out;
  out.reserve(s.size() + 8);
  for (unsigned char c : s) {
    switch (c) {
      case '"': out += "\\\""; break;
      case '\\': out += "\\\\"; break;
      case '\n': out += "\\n"; break;
      case '\r': out += "\\r"; break;
      case '\t': out += "\\t"; break;
      default:
        if (c < 0x20) { char b[8]; snprintf(b, sizeof(b), "\\u%04x", c); out += b; }
        else out += (char)c;
    }
  }
  return out;
}

// True when the text is one balanced JSON object or array (a light check, enough to embed it verbatim).
inline bool looksLikeJson(const std::string& s) {
  size_t a = 0, b = s.size();
  while (a < b && (s[a] == ' ' || s[a] == '\n' || s[a] == '\r' || s[a] == '\t')) a++;
  while (b > a && (s[b - 1] == ' ' || s[b - 1] == '\n' || s[b - 1] == '\r' || s[b - 1] == '\t' || s[b - 1] == '\0')) b--;
  if (b - a < 2 || (s[a] != '{' && s[a] != '[')) return false;
  int depth = 0; bool inString = false, escape = false;
  for (size_t i = a; i < b; i++) {
    char c = s[i];
    if (inString) {
      if (escape) escape = false; else if (c == '\\') escape = true; else if (c == '"') inString = false;
      continue;
    }
    if (c == '"') inString = true;
    else if (c == '{' || c == '[') depth++;
    else if (c == '}' || c == ']') { depth--; if (depth < 0) return false; if (depth == 0 && i != b - 1) return false; }
  }
  return depth == 0 && !inString && (s[b - 1] == '}' || s[b - 1] == ']');
}

// Removes surrounding white space and trailing NUL bytes.
inline std::string trimJson(const std::string& s) {
  size_t a = 0, b = s.size();
  while (a < b && (s[a] == ' ' || s[a] == '\n' || s[a] == '\r' || s[a] == '\t')) a++;
  while (b > a && (s[b - 1] == ' ' || s[b - 1] == '\n' || s[b - 1] == '\r' || s[b - 1] == '\t' || s[b - 1] == '\0')) b--;
  return s.substr(a, b - a);
}

// Runs the dashboard's request files against the gateway and keeps its status file; not thread safe.
class Manager {
public:
  // Whether the radio is hybrid gateway firmware: not known yet, yes, or a plain modem.
  enum Hybrid { UNKNOWN, YES, NO };

  // Works in <folder>, with request files in gateway-<gateway>-rpc.
  Manager(Client& client, std::filesystem::path folder, std::string gateway)
      : _c(client), _folder(std::move(folder)), _gateway(std::move(gateway)) {
    _rpc = _folder / ("gateway-" + _gateway + "-rpc");
  }

  // Firmware update requests ("ota-start", "ota-keep", "ota-revert", "ota-stop"): the answer is a complete reply JSON.
  using OtaHandler = std::function<std::string(const std::string& op, const std::string& data, bool link, uint64_t now, uint64_t unixNow)>;
  // Sets who answers the "ota-" requests.
  void setOtaHandler(OtaHandler handler) { _ota = std::move(handler); }

  // What is known about the radio's firmware.
  Hybrid hybrid() const { return _hybrid; }
  // True while a setting is applied on trial and not yet confirmed or reverted.
  bool trialActive() const { return _trial.active; }

  // The radio link is up: polls the status at once, fetches the schema again and writes the status file.
  void onConnected(uint64_t now, uint64_t unixNow) {
    _link = true; _connects++; _nextPoll = now; _schemaPending = true; _failures = 0;
    writeStatus(unixNow);
  }
  // The radio link is gone: fails every pending request and writes the status file.
  void onLost(uint64_t now, uint64_t unixNow) {
    _link = false;
    _c.linkLost(now);
    writeStatus(unixNow);
  }

  // Call often (every loop turn is fine). modemAlive = the radio modem has answered its own questions.
  void tick(uint64_t now, uint64_t unixNow, bool modemAlive) {
    _lastNow = now;
    _c.tick(now);
    if (_trial.active && unixNow > _trial.startedAt + 100) { _trial.active = false; writeStatus(unixNow); }
    if (now >= _nextScan) { _nextScan = now + 150; scan(now, unixNow); }
    if (_link && !_c.busy() && now >= _nextPoll) poll(now, unixNow, modemAlive);
  }

  // Exposed for the tests.
  std::filesystem::path rpcFolder() const { return _rpc; }
  // Path of the status file hybrid-<gateway>.json.
  std::filesystem::path statusFile() const { return _folder / ("hybrid-" + _gateway + ".json"); }
  // Path of the cached settings schema of this gateway.
  std::filesystem::path schemaFile() const { return _folder / ("gateway-" + _gateway + "-schema.json"); }

private:
  // A setting on trial: when it began, the connect count then, and whether the worker confirms it.
  struct Trial { bool active = false; uint64_t startedAt = 0; uint32_t connectsAtStart = 0; bool autoConfirm = false; };

  // Reads a whole file; an unreadable file gives an empty text.
  static std::string readWhole(const std::filesystem::path& p) {
    std::ifstream in(p, std::ios::binary);
    return std::string((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
  }
  // Writes the text to a .new file and renames it over the target; errors are ignored and the old file stays.
  static void writeAtomic(const std::filesystem::path& target, const std::string& text) {
    auto tmp = target; tmp += ".new";
    {
      std::ofstream out(tmp, std::ios::binary);
      out << text;
      if (!out) { std::error_code e; std::filesystem::remove(tmp, e); return; }
    }
    std::error_code e;
    std::filesystem::rename(tmp, target, e);
    if (e) std::filesystem::remove(tmp, e);
  }

  // Asks the radio for STATUS and sets the next poll: 4000 ms while unknown, 10000 ms for a hybrid gateway, 60000 ms for a plain modem.
  void poll(uint64_t now, uint64_t unixNow, bool modemAlive) {
    _nextPoll = now + (_hybrid == NO ? 60000 : (_hybrid == UNKNOWN ? 4000 : 10000));
    _c.request(STATUS, "", [this, unixNow, modemAlive](const Result& r) {
      onStatus(r, unixNow, modemAlive);
    }, now, 3000, 1);
  }

  // Takes in a STATUS answer (schema fetch and trial confirm follow) and writes the status file; an unsupported answer, or three failures from a live modem not yet seen as hybrid, mark it as plain.
  void onStatus(const Result& r, uint64_t unixNow, bool modemAlive) {
    if (r.ok) {
      _failures = 0;
      _hybrid = YES;
      _lastError.clear();
      if (looksLikeJson(r.text)) { _status = trimJson(r.text); _statusAt = unixNow; }
      else _lastError = "The status reply was not JSON.";
      if (_schemaPending) fetchSchema(_lastNow);
      maybeConfirm(unixNow);
    } else if (r.unsupported) {
      _hybrid = NO; _status.clear(); _lastError = "Not a hybrid gateway.";
    } else if (!r.linkLost) {
      _failures++;
      _lastError = r.text;
      if (_failures >= 3 && modemAlive && _hybrid != YES) { _hybrid = NO; _lastError = "Not a hybrid gateway (no answer)."; }
    }
    writeStatus(unixNow);
  }

  // Fetches the settings schema and caches it in the schema file when the reply looks like JSON.
  void fetchSchema(uint64_t) {
    _schemaPending = false;
    _c.request(SCHEMA, "", [this](const Result& r) {
      if (r.ok && looksLikeJson(r.text)) writeAtomic(schemaFile(), trimJson(r.text));
    }, _lastNow, 6000, 2);
  }

  // The radio is back on the link with the new settings (a reconnect after the change), or it never dropped the
  // link and has answered for 20 s: either way the new settings work, so make them permanent.
  void maybeConfirm(uint64_t unixNow) {
    if (!_trial.active || !_trial.autoConfirm) return;
    if (_connects <= _trial.connectsAtStart && unixNow < _trial.startedAt + 20) return;
    _trial.autoConfirm = false;  // once
    _c.request(CONFIRM, "", [this](const Result& r) {
      if (r.ok) _trial.active = false;
      else _trial.autoConfirm = true;  // try again at the next status
    }, _lastNow, 4000, 2);
  }

  // Writes link, firmware kind, trial state, last error and the latest STATUS reply to the status file.
  void writeStatus(uint64_t unixNow) {
    std::ostringstream o;
    o << "{\"updated\":" << unixNow << ",\"hybrid\":\"" << (_hybrid == YES ? "yes" : _hybrid == NO ? "no" : "unknown")
      << "\",\"linkUp\":" << (_link ? "true" : "false") << ",\"connects\":" << _connects
      << ",\"statusAt\":" << _statusAt << ",\"error\":\"" << jsonEscape(_lastError) << "\"";
    o << ",\"trial\":{\"active\":" << (_trial.active ? "true" : "false") << ",\"startedAt\":" << _trial.startedAt
      << ",\"deadlineAt\":" << (_trial.startedAt + 60) << "}";
    if (!_status.empty()) o << ",\"status\":" << _status;
    o << "}";
    std::error_code e;
    std::filesystem::create_directories(_folder, e);
    writeAtomic(statusFile(), o.str());
  }

  // Builds a failed reply as JSON, with one extra boolean field when flag is given.
  static std::string replyError(const std::string& text, const char* flag = nullptr) {
    std::string s = "{\"ok\":false,\"error\":\"" + jsonEscape(text) + "\"";
    if (flag) s += std::string(",\"") + flag + "\":true";
    return s + "}";
  }

  // Takes the request files in name order and runs them; removes answers and drops requests older than 60 s.
  void scan(uint64_t now, uint64_t unixNow) {
    std::error_code e;
    if (!std::filesystem::is_directory(_rpc, e)) { std::filesystem::create_directories(_rpc, e); return; }
    std::vector<std::filesystem::path> requests;
    for (auto& entry : std::filesystem::directory_iterator(_rpc, e)) {
      const auto name = entry.path().filename().string();
      if (name.rfind("req-", 0) == 0 && entry.path().extension() == ".txt") requests.push_back(entry.path());
      else if (name.rfind("rep-", 0) == 0) {
        auto age = std::filesystem::file_time_type::clock::now() - entry.last_write_time(e);
        if (!e && age > std::chrono::seconds(60)) std::filesystem::remove(entry.path(), e);
      }
    }
    std::sort(requests.begin(), requests.end());
    for (auto& path : requests) {
      auto age = std::filesystem::file_time_type::clock::now() - std::filesystem::last_write_time(path, e);
      std::string text = readWhole(path);
      std::filesystem::remove(path, e);
      if (!e && age > std::chrono::seconds(60)) continue;  // nobody is waiting any more
      std::string stem = path.stem().string().substr(4);
      handle(stem, text, now, unixNow);
    }
  }

  // Writes the reply file rep-<stem>.json.
  void answer(const std::string& stem, const std::string& json) {
    writeAtomic(_rpc / ("rep-" + stem + ".json"), json);
  }

  // Parses one request file (operation, flags, data), refuses what cannot run and queues the rest to the radio; the reply file is written when the radio answers. A trial SET that loses the link counts as applied.
  void handle(const std::string& stem, const std::string& text, uint64_t now, uint64_t unixNow) {
    _lastNow = now;
    const auto n1 = text.find('\n');
    const std::string op = text.substr(0, n1);
    std::string flags, data;
    if (n1 != std::string::npos) {
      const auto n2 = text.find('\n', n1 + 1);
      flags = text.substr(n1 + 1, n2 == std::string::npos ? std::string::npos : n2 - n1 - 1);
      if (n2 != std::string::npos) data = text.substr(n2 + 1);
    }
    while (!data.empty() && (data.back() == '\n' || data.back() == '\r')) data.pop_back();
    const bool trial = (" " + flags + " ").find(" trial ") != std::string::npos;
    const bool autoConfirm = (" " + flags + " ").find(" auto ") != std::string::npos;

    if (op.rfind("ota-", 0) == 0) {
      if (!_ota) return answer(stem, replyError("The worker cannot update firmware.", "unsupported"));
      return answer(stem, _ota(op, data, _link, now, unixNow));
    }
    uint8_t sub = 0; uint32_t timeout = 4000; int attempts = 2;
    if (op == "schema") { sub = SCHEMA; timeout = 6000; }
    else if (op == "get") sub = GET;
    else if (op == "set") sub = SET;
    else if (op == "status") sub = STATUS;
    else if (op == "cli") { sub = CLI; timeout = 8000; attempts = 1; }
    else if (op == "confirm") sub = CONFIRM;
    else if (op == "revert") sub = REVERT;
    else return answer(stem, replyError("Unknown operation."));
    if (!_link) return answer(stem, replyError("The radio is not connected.", "notConnected"));
    if (_hybrid == NO) return answer(stem, replyError("This gateway is a plain radio modem.", "unsupported"));
    if (_c.queued() > 8) return answer(stem, replyError("The gateway is busy. Try again in a moment."));
    if (sub == CLI && data.size() > 200) return answer(stem, replyError("The command is too long."));
    if (sub == SET && trial) attempts = 1;

    _c.request(sub, data, [this, stem, sub, trial, autoConfirm, unixNow](const Result& r) {
      std::string json;
      if (r.ok) {
        const std::string body = trimJson(r.text);
        if (sub != CLI && looksLikeJson(body)) json = "{\"ok\":true,\"data\":" + body + "}";
        else json = "{\"ok\":true,\"text\":\"" + jsonEscape(r.text) + "\"}";
        if (sub == SET && trial && (body.find("\"ok\":true") != std::string::npos || body.find("\"ok\": true") != std::string::npos))
          startTrial(unixNow, autoConfirm);
        if (sub == CONFIRM || sub == REVERT) { _trial.active = false; writeStatus(unixNow); }
      } else if (sub == SET && trial && (r.linkLost || r.timeout)) {
        // Expected: the radio changed its Wi-Fi or tunnel and the link dropped before it could answer.
        startTrial(unixNow, autoConfirm);
        json = "{\"ok\":true,\"linkDropped\":true,\"data\":{\"ok\":true,\"applied\":[],\"trial\":true}}";
      } else {
        json = replyError(r.text.empty() ? "The gateway reported an error." : r.text);
        json.pop_back();
        json += ",\"code\":" + std::to_string(r.code) + (r.timeout ? ",\"timeout\":true" : "") +
                (r.linkLost ? ",\"linkLost\":true" : "") + (r.unsupported ? ",\"unsupported\":true" : "") + "}";
      }
      answer(stem, json);
    }, now, timeout, attempts);
  }

  // Records that a setting is on trial and writes the status file.
  void startTrial(uint64_t unixNow, bool autoConfirm) {
    _trial.active = true; _trial.startedAt = unixNow; _trial.connectsAtStart = _connects; _trial.autoConfirm = autoConfirm;
    writeStatus(unixNow);
  }

  Client& _c;
  std::filesystem::path _folder, _rpc;
  std::string _gateway, _status, _lastError;
  OtaHandler _ota;
  Hybrid _hybrid = UNKNOWN;
  bool _link = false, _schemaPending = false;
  uint32_t _connects = 0;
  int _failures = 0;
  uint64_t _nextPoll = 0, _nextScan = 0, _statusAt = 0, _lastNow = 0;
  Trial _trial;
};

}  // namespace cfg
