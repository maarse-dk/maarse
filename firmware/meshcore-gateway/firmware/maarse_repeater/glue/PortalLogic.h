#pragma once
// Må:rse repeater overlay: pure logic of the setup portal (no Arduino): setup code with a failure
// limit, the "five quick clicks" gesture that opens the portal, the open window, HTML escaping and
// the mapping from the portal form to configuration changes. Tested natively (tests/glue).

#include <stdint.h>
#include <stdio.h>
#include <map>
#include <string>
#include <vector>

#include "../config/ConfigService.h"

namespace maarse {
namespace glue {

// Six-digit code shown on the display. Five wrong tries replace it with a new one.
class SetupCode {
public:
  // Outcome of a setup code check.
  enum class Verdict { Ok, Wrong, Renewed };
  // Makes a new six digit code from a random number and clears the failures.
  void renew(uint32_t random) {
    char b[8];
    snprintf(b, sizeof b, "%06lu", (unsigned long)(random % 1000000u));
    code_ = b;
    failures_ = 0;
  }
  // The current code.
  const std::string& code() const { return code_; }
  // Checks a given code; the fifth wrong one replaces it.
  // `freshRandom` is only used when the code has to be replaced.
  Verdict check(const std::string& given, uint32_t freshRandom) {
    if (!code_.empty() && given.size() == code_.size() && constantEq(given, code_)) { failures_ = 0; return Verdict::Ok; }
    if (++failures_ >= 5) { renew(freshRandom); return Verdict::Renewed; }
    return Verdict::Wrong;
  }

private:
  // Compares two strings without stopping at the first difference.
  static bool constantEq(const std::string& a, const std::string& b) {
    unsigned d = 0;
    for (size_t i = 0; i < a.size() && i < b.size(); i++) d |= (unsigned char)a[i] ^ (unsigned char)b[i];
    return d == 0 && a.size() == b.size();
  }
  std::string code_;
  int failures_ = 0;
};

// Opens the portal after `clicks` short presses within `windowMs`. A press of `maxPressMs` or longer is
// not a click (the upstream long press powers the board off, so a long press must never count).
class ClickPattern {
public:
  // Sets the number of clicks, the window and the longest press that still counts.
  ClickPattern(int clicks = 5, uint32_t windowMs = 4000, uint32_t maxPressMs = 700)
      : clicks_(clicks), windowMs_(windowMs), maxPressMs_(maxPressMs) {}
  // Counts short presses of at least 20 ms; true once when enough came within the window. A long press
  // starts over.
  // Call every pass with the raw (debounced by the caller or not) button level. True once when the gesture completes.
  bool feed(bool pressed, uint32_t nowMs) {
    if (pressed && !down_) { down_ = true; downAt_ = nowMs; }
    else if (!pressed && down_) {
      down_ = false;
      if (nowMs - downAt_ >= 20 && nowMs - downAt_ < maxPressMs_) {
        if (count_ == 0 || nowMs - first_ > windowMs_) { count_ = 0; first_ = nowMs; }
        if (++count_ >= clicks_) { count_ = 0; return true; }
      } else if (nowMs - downAt_ >= maxPressMs_) {
        count_ = 0;
      }
    }
    return false;
  }

private:
  int clicks_;
  uint32_t windowMs_, maxPressMs_;
  bool down_ = false;
  uint32_t downAt_ = 0, first_ = 0;
  int count_ = 0;
};

// How long the portal stays open: it closes `idleMs` after the last activity and never later than `maxMs`
// after it opened.
class PortalWindow {
public:
  // Sets the idle and longest open times in milliseconds.
  PortalWindow(uint32_t idleMs = 10 * 60000u, uint32_t maxMs = 30 * 60000u) : idle_(idleMs), max_(maxMs) {}
  // Opens the window.
  void open(uint32_t nowMs) { open_ = true; opened_ = nowMs; activity_ = nowMs; }
  // Notes activity, which extends the idle time.
  void touch(uint32_t nowMs) { activity_ = nowMs; }
  // Closes the window.
  void close() { open_ = false; }
  // True while the window is open.
  bool isOpen() const { return open_; }
  // Returns true when the window just expired (and closes it).
  bool expired(uint32_t nowMs) {
    if (!open_) return false;
    if (nowMs - activity_ >= idle_ || nowMs - opened_ >= max_) { open_ = false; return true; }
    return false;
  }

private:
  uint32_t idle_, max_, opened_ = 0, activity_ = 0;
  bool open_ = false;
};

// Escapes HTML special characters and drops control characters below 0x20.
inline std::string htmlEscape(const std::string& in) {
  std::string o;
  for (unsigned char c : in) {
    switch (c) {
      case '&': o += "&amp;"; break;
      case '<': o += "&lt;"; break;
      case '>': o += "&gt;"; break;
      case '"': o += "&quot;"; break;
      case '\'': o += "&#39;"; break;
      default: if (c >= 0x20) o += char(c);
    }
  }
  return o;
}

// Removes leading and trailing spaces and control characters.
inline std::string trimCopy(const std::string& s) {
  size_t a = 0, b = s.size();
  while (a < b && (unsigned char)s[a] <= ' ') a++;
  while (b > a && (unsigned char)s[b - 1] <= ' ') b--;
  return s.substr(a, b - a);
}

// Host part of a broker URL ("wss://mqtt.example.org:443/mqtt" -> "mqtt.example.org").
inline std::string urlHost(const std::string& url) {
  size_t a = url.find("://");
  a = a == std::string::npos ? 0 : a + 3;
  size_t b = url.find_first_of(":/", a);
  return url.substr(a, b == std::string::npos ? std::string::npos : b - a);
}

// Portal form -> configuration changes. Empty fields mean "keep what is stored", so a half filled
// form never wipes a setting. Validation (ranges, formats) stays in the config layer.
//   ssid, password, open=on (open network: clears the password), pairing (MP1;...), name,
//   iata, owner, broker (URL, or "none"), audience, pin (API PIN)
inline std::vector<cfg::Change> portalChanges(const std::map<std::string, std::string>& form) {
  std::vector<cfg::Change> c;
  auto get = [&](const char* k) {
    auto it = form.find(k);
    return it == form.end() ? std::string() : trimCopy(it->second);
  };
  if (!get("ssid").empty()) {
    c.push_back({"wifi.ssid", get("ssid")});
    auto pw = form.find("password");
    if (get("open") == "on") c.push_back({"wifi.pwd", ""});
    else if (pw != form.end() && !pw->second.empty()) c.push_back({"wifi.pwd", pw->second});  // not trimmed: spaces may be part of a password
  }
  if (!get("pairing").empty()) c.push_back({"tunnel.pair", get("pairing")});
  if (!get("name").empty()) c.push_back({"name", get("name")});
  if (!get("iata").empty()) c.push_back({"mqtt.iata", get("iata")});
  if (!get("owner").empty()) c.push_back({"mqtt.owner", get("owner")});
  const std::string broker = get("broker");
  if (broker == "none") {
    c.push_back({"mqtt1.preset", "none"});
  } else if (!broker.empty()) {
    c.push_back({"mqtt1.preset", "custom"});
    c.push_back({"mqtt1.server", broker});
    const std::string aud = get("audience");
    c.push_back({"mqtt1.audience", aud.empty() ? urlHost(broker) : aud});
  }
  if (!get("pin").empty()) c.push_back({"config.pin", get("pin")});
  return c;
}

}  // namespace glue
}  // namespace maarse
