#include "CtlPolicy.h"

#include <cctype>
#include <cstring>

#include "../config/JsonParse.h"
#include "../config/Registry.h"

namespace maarse {
namespace ctl {

namespace {

// Lower-case copy.
std::string lower(std::string s) {
  for (char& c : s) c = char(std::tolower((unsigned char)c));
  return s;
}

// True when s begins with p.
bool startsWith(const std::string& s, const char* p) { return s.compare(0, strlen(p), p) == 0; }

// Keys the server may never change.
const char* const kLocalOnly[] = {"config.pin", "tunnel.pair", "ota.allow_remote", "server_may_set_radio", "prv.key"};
// Keys that change the radio.
const char* const kRadioKeys[] = {"radio", "tx", "radio.rxgain", "radio.fem.rxgain", "freq", "bw", "sf", "cr", "extra.sf"};
// Secrets of the repeater's own CLI, treated as secret by name. password and guest.password are also marked secret in
// the registry; the others are not registry settings.
const char* const kUpstreamSecrets[] = {"password", "guest.password", "ro.password", "bridge.secret", "prv.key"};

// CLI lines that are refused outright. Matched as a case-insensitive PREFIX on purpose: the upstream parser
// compares commands such as "start ota" with memcmp, so "start otaX" reaches the same code. reboot is not in
// this list; classifyCli handles it on its own.
const char* const kDenyPrefix[] = {
    "erase", "format", "factory", "start ota", "ota", "poweroff", "shutdown", "clkreboot", "log erase",
    "get prv.key", "set prv.key", "prv.key",
};
// Radio commands (only with server_may_set_radio = on).
const char* const kRadioPrefix[] = {"tempradio", "maarse.radio.trial", "maarse.radio.confirm", "maarse.radio.revert"};

// True when k equals one of the n entries of the table.
bool tableHas(const char* const* t, size_t n, const std::string& k) {
  for (size_t i = 0; i < n; i++) if (k == t[i]) return true;
  return false;
}
// Number of elements of an array.
#define N(a) (sizeof(a) / sizeof((a)[0]))

// The canonical name of a setting key.
std::string canon(const std::string& key) { return cfg::Registry::canonicalKey(key); }

// Drops control characters and every kind of blank at both ends, as much as any of the parsers that run the line.
std::string trimmed(const std::string& s) {
  auto blank = [](char c) { return (unsigned char)c <= ' ' || std::isspace((unsigned char)c); };
  size_t a = 0, b = s.size();
  while (a < b && blank(s[a])) a++;
  while (b > a && blank(s[b - 1])) b--;
  return s.substr(a, b - a);
}

// The line as the parsers read it: trimmed and without "XX|" tags. MeshCore's handleCommand strips such a
// two-character tag before it runs a command, so the checks must look behind it. Every tag is removed, which is
// stricter than upstream (it removes one).
std::string consoleLine(const std::string& raw) {
  std::string s = trimmed(raw);
  while (s.size() >= 3 && s[2] == '|') s = trimmed(s.substr(3));
  return s;
}

// Splits at the first space or tab and trims the rest, like the Maarse console front end.
void splitWord(const std::string& s, std::string& w, std::string& rest) {
  size_t i = s.find_first_of(" \t");
  if (i == std::string::npos) { w = s; rest.clear(); return; }
  w = s.substr(0, i);
  rest = trimmed(s.substr(i + 1));
}

}  // namespace

// True for the keys in kLocalOnly.
bool isLocalOnlyKey(const std::string& k) { return tableHas(kLocalOnly, N(kLocalOnly), k); }
// True for the keys in kRadioKeys.
bool isRadioKey(const std::string& k) { return tableHas(kRadioKeys, N(kRadioKeys), k); }
// True for wifi.* and tunnel.* keys except tunnel.pair.
bool isTrialKey(const std::string& k) { return (startsWith(k, "wifi.") || startsWith(k, "tunnel.")) && k != "tunnel.pair"; }
// True for upstream secrets and registry settings marked secret.
bool isSecretKey(const std::string& k) {
  if (tableHas(kUpstreamSecrets, N(kUpstreamSecrets), k)) return true;
  const cfg::Setting* s = cfg::Registry::get().find(k);
  return s && s->secret;
}

// Refuses local-only keys, and radio keys unless radio changes are allowed; reason says why.
bool keyAllowed(const std::string& key, bool radioAllowed, std::string& reason) {
  const std::string k = canon(key);
  if (isLocalOnlyKey(k)) { reason = k + ": " + kDeniedText; return false; }
  if (isRadioKey(k) && !radioAllowed) { reason = k + ": " + kDeniedText + " (server_may_set_radio is off)"; return false; }
  return true;
}

// True up to kMaxUpstreamLine characters.
bool fitsUpstream(const std::string& line) { return line.size() <= kMaxUpstreamLine; }

// Run, Deny or Reboot for one line, read behind any "XX|" tag: the deny list and reboot by prefix, then radio commands, maarse.ota and
// maarse.portal (status only) and the keys of set, get and maarse.apply.
CliVerdict classifyCli(const std::string& raw, bool radioAllowed) {
  CliVerdict v;
  const std::string line = consoleLine(raw);
  const std::string low = lower(line);
  auto deny = [&](const std::string& why) { v.kind = CliVerdict::Deny; v.reason = why; return v; };

  for (size_t i = 0; i < N(kDenyPrefix); i++) if (startsWith(low, kDenyPrefix[i])) return deny(kDeniedText);
  if (startsWith(low, "reboot")) { v.kind = CliVerdict::Reboot; return v; }
  for (size_t i = 0; i < N(kRadioPrefix); i++)
    if (startsWith(low, kRadioPrefix[i]) && !radioAllowed) return deny(std::string(kDeniedText) + " (server_may_set_radio is off)");

  std::string cmd, args, key, val;
  splitWord(line, cmd, args);
  cmd = lower(cmd);
  // The local console matches these two by prefix ("maarse.ota-abort" runs abort), so anything that starts with
  // them must be exactly the command, alone or with "status".
  if (startsWith(low, "maarse.ota") || startsWith(low, "maarse.portal")) {
    const bool exact = cmd == "maarse.ota" || cmd == "maarse.portal";
    if (!exact || (!args.empty() && lower(args) != "status")) return deny(kDeniedText);
    return v;
  }
  if (cmd == "set" || cmd == "maarse.set") {
    splitWord(args, key, val);
    std::string why;
    if (!keyAllowed(key, radioAllowed, why)) return deny(why);
  }
  if (cmd == "get" || cmd == "maarse.get") {
    splitWord(args, key, val);
    if (canon(key) == "prv.key") return deny(kDeniedText);
  }
  if (cmd == "maarse.apply") {
    cfg::JVal root;
    std::string e;
    if (cfg::JsonParser::parse(args, root, &e) && root.t == cfg::JVal::Obj) {
      const cfg::JVal* o = &root;
      if (const cfg::JVal* s = root.get("settings")) if (s->t == cfg::JVal::Obj) o = s;
      for (auto& kv : o->obj) {
        std::string why;
        if (!keyAllowed(kv.first, radioAllowed, why)) return deny(why);
      }
    }  // not JSON: the console front end reports the parse error itself
  }
  return v;
}

// Blanks secrets in console output: the whole value for a get of a secret, otherwise every occurrence of the
// typed or stored secrets of 4 characters or more.
std::string maskReply(const std::string& line, const std::string& reply, const std::vector<std::string>& secrets) {
  std::string out = reply;
  std::string cmd, rest, key, val;
  splitWord(consoleLine(line), cmd, rest);
  const std::string lc = lower(cmd);
  std::string argValue;  // literal secret typed on the line, also blanked in the reply
  bool secretKey = false;
  if (lc == "get" || lc == "set" || lc == "maarse.get" || lc == "maarse.set") {
    splitWord(rest, key, val);
    secretKey = isSecretKey(canon(key));
    // Upstream "get" compares only the start of the name, so "get guest.passwordx" reads guest.password.
    if (lc == "get")
      for (size_t i = 0; i < N(kUpstreamSecrets); i++) secretKey = secretKey || startsWith(key, kUpstreamSecrets[i]);
    argValue = val;
  } else if (lc == "password") {
    secretKey = true;
    argValue = rest;
  }
  if (secretKey && (lc == "get" || lc == "maarse.get")) {
    // Whatever the value is, the reply keeps its prefix and prints the mask. Unset secrets print the mask too.
    if (out.compare(0, 2, "> ") == 0) return "> " + std::string(kMaskText);
    if (out.compare(0, 3, "OK ") == 0) return "OK " + std::string(kMaskText);
    return kMaskText;
  }
  if (secretKey && lc == "password") {
    // "password now: <value>" and similar
    const size_t colon = out.rfind(": ");
    if (colon != std::string::npos) out = out.substr(0, colon + 2) + kMaskText;
  }
  auto redact = [&](const std::string& s) {
    if (s.size() < 4) return;
    size_t p = 0;
    while ((p = out.find(s, p)) != std::string::npos) { out.replace(p, s.size(), kMaskText); p += strlen(kMaskText); }
  };
  if (secretKey) redact(argValue);
  for (const std::string& s : secrets) redact(s);
  return out;
}

}  // namespace ctl
}  // namespace maarse
