#include "ConfigService.h"

#include <algorithm>
#include <cstdio>
#include <cstdlib>

#include "../observer/Json.h"
#include "JsonParse.h"

namespace maarse {
namespace cfg {

// True when a repeater CLI reply means success.
bool replyIsOk(const std::string& r) {
  return r.compare(0, 2, "OK") == 0 || r.compare(0, 3, "(OK") == 0 || r.compare(0, 12, "password now") == 0;
}

// Formats a number without decimals when it is whole, else with 6 significant digits.
static std::string fmtNum(double d) {
  char b[40];
  if (d == (double)(long long)d) snprintf(b, sizeof b, "%lld", (long long)d);
  else snprintf(b, sizeof b, "%.6g", d);
  return b;
}

// Typed JSON fragment for a canonical value.
static std::string typedJson(const Setting& s, const std::string& v) {
  std::string o;
  if (v.empty()) { obs::jsonEscapeInto(o, v); return o; }
  switch (s.type) {
    case Type::Bool: return v == "on" ? "true" : "false";
    case Type::Int: case Type::Float: return v;
    default: obs::jsonEscapeInto(o, v); return o;
  }
}

// Reads the settings file and keeps the valid Må:rse values that differ from the default. A missing
// file is fine.
bool ConfigService::load(std::string* err) {
  values_.clear();
  std::string data;
  if (!fs_.read(kConfigPath, data)) return true;
  JVal root;
  std::string perr;
  if (!JsonParser::parse(data, root, &perr) || root.t != JVal::Obj) { if (err) *err = "corrupt " + std::string(kConfigPath) + ": " + perr; return false; }
  const JVal* vals = root.get("values");
  if (!vals || vals->t != JVal::Obj) return true;
  const Registry& reg = Registry::get();
  for (auto& kv : vals->obj) {
    const Setting* s = reg.find(kv.first);
    std::string v, canon, e;
    // Unknown or no-longer-valid keys are dropped on load; they are not written back.
    if (!s || s->store != Store::Maarse || s->virt || !kv.second.scalar(v)) continue;
    if (validateValue(*s, v, canon, e) && canon != s->def) values_[s->key] = canon;
  }
  return true;
}

// The stored value of a Må:rse setting or its default; empty for an unknown key.
std::string ConfigService::maarseValue(const std::string& key) const {
  auto it = values_.find(key);
  if (it != values_.end()) return it->second;
  const Setting* s = Registry::get().find(key);
  return s ? s->def : std::string();
}

// Reads one setting, from the own store or the repeater CLI; secrets are masked unless unmasked.
bool ConfigService::getValue(const std::string& key, std::string& out, std::string* err, bool unmasked) {
  const Setting* s = Registry::get().find(key);
  if (!s) { if (err) *err = key + ": unknown key"; return false; }
  if (s->virt) { if (err) *err = s->key + ": write-only"; return false; }
  if (s->store == Store::Maarse) out = maarseValue(s->key);
  else if (!mesh_.cliGet(s->cliGetKey.empty() ? s->key : s->cliGetKey, out)) { if (err) *err = s->key + ": not readable"; return false; }
  if (s->secret && !unmasked && !out.empty()) out = kMask;
  return true;
}

// Validates a batch of changes and expands tunnel.pair into the tunnel settings; the last value for a
// key wins and a masked secret is left out.
bool ConfigService::expand(const std::vector<Change>& in, std::vector<Expanded>& out, std::string& err) const {
  const Registry& reg = Registry::get();
  std::map<std::string, size_t> pos;  // last write wins, keep first position
  auto put = [&](const Setting* s, const std::string& canon) {
    auto it = pos.find(s->key);
    if (it != pos.end()) out[it->second].canon = canon;
    else { pos[s->key] = out.size(); out.push_back({s, canon}); }
  };
  for (auto& c : in) {
    const Setting* s = reg.find(c.key);
    if (!s) { err = c.key + ": unknown key"; return false; }
    // Round trip of a dump: a masked secret means "unchanged".
    if (s->secret && c.value == kMask) continue;
    if (s->virt) {  // tunnel.pair expands to the four stored values and switches the tunnel on
      PairingCode pc;
      if (!parsePairingCode(c.value, pc, err)) { err = s->key + ": " + err; return false; }
      const char* keys[5] = {"tunnel.host", "tunnel.port", "tunnel.token", "tunnel.pin", "tunnel.enabled"};
      std::string vals[5] = {pc.host, pc.port, "pair-" + pc.secret + "-" + pc.pin, pc.pin, "on"};
      for (int i = 0; i < 5; i++) {
        const Setting* t = reg.find(keys[i]);
        std::string canon, e;
        if (!validateValue(*t, vals[i], canon, e)) { err = e; return false; }
        put(t, canon);
      }
      continue;
    }
    std::string canon, e;
    if (!validateValue(*s, c.value, canon, e)) { err = e; return false; }
    put(s, canon);
  }
  return true;
}

// Writes the Må:rse values as the settings file text, in registry order.
std::string ConfigService::serialize(const std::map<std::string, std::string>& m) {
  // Registry order keeps the file stable and diff-friendly.
  std::string vals;
  const Registry& reg = Registry::get();
  bool first = true;
  for (auto& s : reg.all()) {
    auto it = m.find(s.key);
    if (it == m.end()) continue;
    vals += first ? "" : ",";
    first = false;
    obs::jsonEscapeInto(vals, s.key);
    vals += ':';
    obs::jsonEscapeInto(vals, it->second);
  }
  return std::string("{\"version\":1,\"values\":{") + vals + "}}";
}

// Applies one setting.
Result ConfigService::set(const std::string& key, const std::string& value) {
  return apply({{key, value}});
}

// Applies changes as one batch: validates all, writes a temporary file, passes repeater keys to its
// CLI and renames the file into place. On a failure the changes are rolled back, except secrets and
// regions, which cannot be read back.
Result ConfigService::apply(const std::vector<Change>& changes) {
  Result r;
  std::vector<Expanded> ex;
  if (!expand(changes, ex, r.error)) return r;  // nothing touched

  // New Maarse-owned state.
  std::map<std::string, std::string> next = values_;
  std::vector<const Expanded*> mc;
  for (auto& e : ex) {
    if (e.s->reboot) r.needsReboot = true;
    if (e.s->store == Store::MeshCore) { mc.push_back(&e); continue; }
    if (e.canon == e.s->def) next.erase(e.s->key);
    else next[e.s->key] = e.canon;
  }
  bool maarseChanged = next != values_;

  // 1. write the temp file and read it back; failure here changes nothing at all
  std::string data;
  if (maarseChanged) {
    data = serialize(next);
    std::string back;
    if (!fs_.write(kConfigTmpPath, data) || !fs_.read(kConfigTmpPath, back) || back != data) {
      fs_.remove(kConfigTmpPath);
      r.error = "storage: cannot write " + std::string(kConfigTmpPath);
      return r;
    }
  }

  // 2. forward MeshCore keys through the upstream CLI, remembering old values for rollback
  struct Done { const Setting* s; std::string old; bool haveOld; };
  std::vector<Done> done;
  auto rollback = [&]() {
    for (auto it = done.rbegin(); it != done.rend(); ++it) {
      if (!it->haveOld) continue;  // secrets that cannot be read back stay changed (documented)
      std::string rep;
      if (it->s->key == "regions") continue;
      std::string line = it->s->cli;
      size_t p = line.find("{v}");
      line.replace(p, 3, it->old);
      mesh_.cliExec(line, rep);
    }
  };
  for (auto* e : mc) {
    std::string old, rep;
    bool have = e->s->key != "regions" && mesh_.cliGet(e->s->cliGetKey.empty() ? e->s->key : e->s->cliGetKey, old) && !old.empty() && !e->s->secret;
    if (have && old == e->canon) { r.applied++; continue; }  // unchanged: no upstream write (flash wear)
    done.push_back({e->s, old, have});
    bool ok = true;
    if (e->s->key == "regions") {
      size_t st = 0;
      const std::string& t = e->canon;
      for (size_t i = 0; i <= t.size() && ok; i++) {
        if (i == t.size() || t[i] == '\n') {
          std::string line = t.substr(st, i - st);
          st = i + 1;
          if (line.empty()) continue;
          if (line.compare(0, 7, "region ") != 0) { rep = "only 'region ...' lines allowed"; ok = false; break; }
          ok = mesh_.cliExec(line, rep) && replyIsOk(rep);
        }
      }
      if (ok) ok = mesh_.cliExec("region save", rep) && replyIsOk(rep);
    } else {
      std::string line = e->s->cli;
      line.replace(line.find("{v}"), 3, e->canon);
      ok = mesh_.cliExec(line, rep) && replyIsOk(rep);
    }
    if (!ok) {
      done.pop_back();
      rollback();
      if (maarseChanged) fs_.remove(kConfigTmpPath);
      r.error = e->s->key + ": " + (rep.empty() ? "rejected by the repeater" : rep);
      r.needsReboot = false;
      return r;
    }
    r.applied++;
  }

  // 3. commit
  if (maarseChanged) {
    if (!fs_.rename(kConfigTmpPath, kConfigPath)) {
      rollback();
      fs_.remove(kConfigTmpPath);
      r.error = "storage: cannot replace " + std::string(kConfigPath);
      r.needsReboot = false;
      return r;
    }
    values_ = next;
  }
  r.applied = int(ex.size());
  r.ok = true;
  return r;
}

// Applies a JSON object of settings, flat or under settings; null resets an own key and skips a
// repeater key.
Result ConfigService::applyJson(const std::string& body) {
  Result r;
  JVal root;
  std::string e;
  if (!JsonParser::parse(body, root, &e) || root.t != JVal::Obj) { r.error = "bad json: " + e; return r; }
  const JVal* o = &root;
  if (const JVal* s = root.get("settings")) { if (s->t != JVal::Obj) { r.error = "settings must be an object"; return r; } o = s; }
  std::vector<Change> ch;
  for (auto& kv : o->obj) {
    std::string v;
    if (kv.second.t == JVal::Null) {
      // null = "not readable" in a dump: skip for upstream keys, reset to default for ours
      const Setting* s = Registry::get().find(kv.first);
      if (s && s->store == Store::MeshCore) continue;
      v = "";
    }
    else if (!kv.second.scalar(v)) { r.error = kv.first + ": value must be a string, number or boolean"; return r; }
    ch.push_back({kv.first, v});
  }
  if (ch.empty()) { r.error = "no settings"; return r; }
  return apply(ch);
}

// All settings and their values as JSON, secrets masked; unreadable repeater values and regions are
// null.
std::string ConfigService::dumpJson() {
  std::string out;
  for (auto& s : Registry::get().all()) {
    if (s.virt) continue;
    std::string v;
    if (s.store == Store::Maarse) v = maarseValue(s.key);
    else if (s.key == "regions" || !mesh_.cliGet(s.cliGetKey.empty() ? s.key : s.cliGetKey, v)) { out += (out.empty() ? "" : ","); obs::jsonEscapeInto(out, s.key); out += ":null"; continue; }
    if (s.secret && !v.empty()) v = kMask;
    out += out.empty() ? "" : ",";
    obs::jsonEscapeInto(out, s.key);
    out += ':';
    out += typedJson(s, v);
  }
  return "{\"version\":1,\"settings\":{" + out + "}}";
}

// The description of every setting as JSON: type, store, default, limits and flags.
std::string ConfigService::schemaJson() const {
  static const char* const T[] = {"string", "int", "float", "bool", "enum", "hex", "radio", "text"};
  std::string arr;
  for (auto& s : Registry::get().all()) {
    obs::JsonObj o;
    o.str("key", s.key).str("type", T[int(s.type)]).str("store", s.store == Store::Maarse ? "maarse" : "meshcore");
    o.raw("default", s.def.empty() ? "null" : typedJson(s, s.def));
    if (s.type == Type::Int || s.type == Type::Float) { o.raw("min", fmtNum(s.min)).raw("max", fmtNum(s.max)); if (s.zeroOk) o.boolean("zeroOk", true); }
    if (s.maxLen) { o.num("minLen", s.minLen).num("maxLen", s.maxLen); }
    if (s.type == Type::Enum) {
      std::string e = "[";
      size_t st = 0;
      for (size_t i = 0; i <= s.enumVals.size(); i++)
        if (i == s.enumVals.size() || s.enumVals[i] == '|') { if (st) e += ','; obs::jsonEscapeInto(e, s.enumVals.substr(st, i - st)); st = i + 1; }
      o.raw("enum", e + "]");
    }
    o.boolean("secret", s.secret).boolean("reboot", s.reboot).boolean("writeOnly", s.virt);
    o.str("group", s.group).str("label", s.label);
    if (!s.help.empty()) o.str("help", s.help);
    if (!s.cli.empty()) o.str("cli", s.cli);
    arr += (arr.empty() ? "" : ",") + o.finish();
  }
  return "{\"version\":1,\"settings\":[" + arr + "]}";
}

// Builds the observer configuration from the stored mqtt settings.
obs::ObserverConfig ConfigService::observerConfig() const {
  obs::ObserverConfig c;
  std::string err;
  for (auto& s : Registry::get().all()) {
    if (s.store != Store::Maarse || s.key.compare(0, 4, "mqtt") != 0) continue;
    std::string v = maarseValue(s.key);
    if (v.empty() && s.key.find("server") == std::string::npos && s.def.empty()) continue;
    obs::applyObserverSet(c, s.key, v, &err);
  }
  return c;
}

// ---------------------------------------------------------------- radio trial

// Splits and validates a radio spec freq,bw,sf,cr with an optional tx power.
static bool splitRadio(const std::string& spec, std::string& radio, std::string& tx, std::string& err) {
  size_t commas = std::count(spec.begin(), spec.end(), ',');
  if (commas != 3 && commas != 4) { err = "expected freq,bw,sf,cr[,tx]"; return false; }
  size_t cut = spec.size();
  tx.clear();
  if (commas == 4) { cut = spec.rfind(','); tx = spec.substr(cut + 1); }
  radio = spec.substr(0, cut);
  const Registry& reg = Registry::get();
  std::string c, e;
  if (!validateValue(*reg.find("radio"), radio, c, e)) { err = e; return false; }
  radio = c;
  if (!tx.empty()) {
    if (!validateValue(*reg.find("tx"), tx, c, e)) { err = e; return false; }
    tx = c;
  }
  return true;
}

// Starts a trial radio setting with the repeater's tempradio for 30 to 3600 seconds, rounded up to
// minutes.
Result RadioTrial::start(const std::string& spec, uint32_t seconds, uint32_t nowMs) {
  Result r;
  if (state(nowMs) == State::Pending) { r.error = "radio: a trial is already running (confirm or revert it)"; return r; }
  if (seconds < 30 || seconds > 3600) { r.error = "radio: seconds must be 30..3600"; return r; }
  std::string radio, tx;
  if (!splitRadio(spec, radio, tx, r.error)) return r;
  std::string prev, rep;
  if (!mesh_.cliGet("radio", prev) || prev.empty()) { r.error = "radio: cannot read the saved radio settings, no trial started"; return r; }
  uint32_t mins = (seconds + 59) / 60;  // upstream counts whole minutes
  if (!mesh_.cliExec("tempradio " + radio + "," + std::to_string(mins), rep) || !replyIsOk(rep)) { r.error = "radio: " + rep; return r; }
  prevRadio_ = prev; trialRadio_ = radio; trialTx_ = tx;
  startedMs_ = nowMs; windowMs_ = mins * 60000u + 2000u;  // +2 s: upstream waits 2 s before applying
  st_ = State::Pending;
  r.ok = true;
  return r;
}

// Saves the trial values as the repeater's radio and tx settings. It does not check whether the trial
// window has already passed.
Result RadioTrial::confirm() {
  Result r;
  if (st_ != State::Pending) { r.error = "radio: no trial to confirm"; return r; }
  // Saving the trial values makes the upstream revert timer harmless: it restores the (now new) saved radio.
  Result a = cfg_.set("radio", trialRadio_);
  if (!a.ok) return a;
  if (!trialTx_.empty()) { a = cfg_.set("tx", trialTx_); if (!a.ok) return a; }
  st_ = State::Idle;
  r.ok = true;
  return r;
}

// Goes back to the saved radio settings by starting a one minute tempradio with them.
Result RadioTrial::revert() {
  Result r;
  if (st_ != State::Pending) { r.error = "radio: no trial to revert"; return r; }
  std::string rep;
  // Upstream has no "cancel": re-issue tempradio with the saved values, it applies after 2 s and the
  // final revert 1 minute later restores the saved values again.
  if (!mesh_.cliExec("tempradio " + prevRadio_ + ",1", rep) || !replyIsOk(rep)) { r.error = "radio: " + rep; return r; }
  st_ = State::Idle;
  r.ok = true;
  return r;
}

// Returns the trial state and drops to Idle when the window has passed.
RadioTrial::State RadioTrial::state(uint32_t nowMs) {
  if (st_ == State::Pending && uint32_t(nowMs - startedMs_) >= windowMs_) st_ = State::Idle;  // upstream reverted itself
  return st_;
}

// Seconds left of the trial, rounded up; 0 without one.
uint32_t RadioTrial::remainingSeconds(uint32_t nowMs) const {
  if (st_ != State::Pending) return 0;
  uint32_t el = nowMs - startedMs_;
  return el >= windowMs_ ? 0 : (windowMs_ - el + 999) / 1000;
}

// The trial state as JSON.
std::string RadioTrial::statusJson(uint32_t nowMs) {
  obs::JsonObj o;
  bool p = state(nowMs) == State::Pending;
  o.str("state", p ? "pending" : "idle");
  if (p) o.num("remaining_s", remainingSeconds(nowMs)).str("radio", trialRadio_).str("saved_radio", prevRadio_);
  return o.finish();
}

}  // namespace cfg
}  // namespace maarse
