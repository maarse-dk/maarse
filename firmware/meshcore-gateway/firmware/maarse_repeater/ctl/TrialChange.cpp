#include "TrialChange.h"

#include "../config/JsonParse.h"
#include "../observer/Json.h"
#include "CtlPolicy.h"

namespace maarse {
namespace ctl {

// Stores the previous values and the boot count through the .tmp file; false when writing or renaming fails.
bool TrialChange::persist() {
  std::string prev = "{";
  bool first = true;
  for (auto& kv : prev_) {
    if (!first) prev += ",";
    first = false;
    obs::jsonEscapeInto(prev, kv.first);
    prev += ":";
    obs::jsonEscapeInto(prev, kv.second);
  }
  prev += "}";
  const std::string body = obs::JsonObj().num("v", 1).num("boots", boots_).raw("prev", prev).finish();
  return fs_.write(kTrialTmpPath, body) && fs_.rename(kTrialTmpPath, kTrialPath);
}

// Ends the trial and removes its record; the applied settings stay.
void TrialChange::clear() {
  pending_ = false;
  prev_.clear();
  boots_ = 0;
  fs_.remove(kTrialPath);
  fs_.remove(kTrialTmpPath);
}

// Applies the previous values and ends the trial, also when that apply fails; counts as a revert.
bool TrialChange::restore() {
  std::vector<cfg::Change> ch;
  for (auto& kv : prev_) ch.push_back({kv.first, kv.second});
  const bool ok = ch.empty() || cfg_.apply(ch).ok;
  clear();  // also when the restore failed: never loop on a bad record
  reverted_++;
  return ok;
}

// Reads a stored trial: the first boot restarts the window, the second reverts. True only when it reverted.
bool TrialChange::onBoot(uint32_t nowMs) {
  std::string body;
  if (!fs_.read(kTrialPath, body)) return false;
  cfg::JVal root;
  if (!cfg::JsonParser::parse(body, root) || root.t != cfg::JVal::Obj) { clear(); return false; }
  prev_.clear();
  if (const cfg::JVal* p = root.get("prev")) {
    for (auto& kv : p->obj) { std::string v; if (kv.second.scalar(v) || kv.second.t == cfg::JVal::Null) prev_[kv.first] = v; }
  }
  boots_ = 0;
  if (const cfg::JVal* b = root.get("boots")) boots_ = (uint32_t)atoi(b->s.c_str());
  if (prev_.empty()) { clear(); return false; }
  boots_++;
  if (boots_ >= 2) { restore(); return true; }  // second boot without a confirm
  pending_ = true;
  deadline_ = nowMs + kWindowMs;
  persist();  // remember that one boot has passed
  return false;
}

// Applies the changes and, for Wi-Fi and tunnel keys, keeps their first previous values until confirmed.
// The record is stored before applying; if it cannot be stored nothing is applied.
cfg::Result TrialChange::start(const std::vector<cfg::Change>& changes, uint32_t nowMs) {
  std::map<std::string, std::string> before = prev_;  // a second trial keeps the first previous values
  bool added = false;
  for (const cfg::Change& c : changes) {
    const std::string k = cfg::Registry::canonicalKey(c.key);
    if (!isTrialKey(k) || prev_.count(k)) continue;
    prev_[k] = cfg_.maarseValue(k);
    added = true;
  }
  cfg::Result r;
  if (!added && !pending_) { return cfg_.apply(changes); }
  const bool wasPending = pending_;
  const uint32_t wasBoots = boots_;
  if (!persist()) {
    prev_ = before;
    r.error = "cannot store the trial record";
    return r;
  }
  r = cfg_.apply(changes);
  if (!r.ok) {
    prev_ = before;
    if (wasPending) { boots_ = wasBoots; persist(); }
    else clear();
    return r;
  }
  pending_ = true;
  boots_ = 0;
  deadline_ = nowMs + kWindowMs;
  persist();
  return r;
}

// Keeps the new values; false when no trial is pending.
bool TrialChange::confirm() {
  if (!pending_) return false;
  clear();
  confirmed_++;
  return true;
}

// Restores the previous values now; false when no trial is pending.
bool TrialChange::revert() {
  if (!pending_) return false;
  restore();
  return true;
}

// Restores the previous values once the deadline has passed (safe across millis wrap-around).
bool TrialChange::tick(uint32_t nowMs) {
  if (!pending_ || (int32_t)(nowMs - deadline_) < 0) return false;
  restore();
  return true;
}

// Seconds left of the window, rounded up; 0 when nothing is pending.
uint32_t TrialChange::remainingS(uint32_t nowMs) const {
  if (!pending_) return 0;
  const int32_t left = (int32_t)(deadline_ - nowMs);
  return left <= 0 ? 0 : (uint32_t)((left + 999) / 1000);
}

}  // namespace ctl
}  // namespace maarse
