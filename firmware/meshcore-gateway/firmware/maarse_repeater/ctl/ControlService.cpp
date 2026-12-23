#include "ControlService.h"

#include <cstring>

#include "../config/JsonParse.h"
#include "../observer/Json.h"
#include "CtlPolicy.h"

namespace maarse {
namespace ctl {

using namespace wire;

namespace {
// Cuts bytes up to and including the space character from both ends.
std::string trimLine(const std::string& s) {
  size_t a = 0, b = s.size();
  while (a < b && (unsigned char)s[a] <= ' ') a++;
  while (b > a && (unsigned char)s[b - 1] <= ' ') b--;
  return s.substr(a, b - a);
}
// Checks lead and continuation bytes only; overlong forms and surrogates pass.
bool validUtf8(const std::string& s) {
  for (size_t i = 0; i < s.size();) {
    unsigned char c = (unsigned char)s[i];
    size_t n = c < 0x80 ? 1 : (c >> 5) == 6 ? 2 : (c >> 4) == 14 ? 3 : (c >> 3) == 30 ? 4 : 0;
    if (!n || i + n > s.size()) return false;
    for (size_t k = 1; k < n; k++) if (((unsigned char)s[i + k] & 0xC0) != 0x80) return false;
    i += n;
  }
  return true;
}
// JSON array of the canonical key names of the changes.
std::string keyList(const std::vector<cfg::Change>& ch) {
  std::string a = "[";
  for (size_t i = 0; i < ch.size(); i++) { if (i) a += ","; obs::jsonEscapeInto(a, cfg::Registry::canonicalKey(ch[i].key)); }
  return a + "]";
}
}  // namespace

// Handles one control frame (subtype, request id, data) and answers with a reply or an error frame.
// Reads p[0] without a check, so len must be at least 1. Always returns true.
bool ControlService::onControl(const uint8_t* p, size_t len) {
  c_.in++;
  const uint8_t sub = p[0];
  if (len < 2) { sendError(sub, 0, E_LENGTH, "no request id"); return true; }
  const uint8_t rid = p[1];
  const uint8_t* d = p + 2;
  const size_t dl = len - 2;
  Out o;
  run(sub, d, dl, o);
  if (o.err) {
    if (o.code == E_DENIED) c_.denied++;
    sendError(sub, rid, o.code, o.text);
  } else {
    startReply(sub, rid, std::move(o.body));
  }
  return true;
}

// Carries out one subtype. Work on settings or the mesh waits for the main loop (3000 ms, 9000 ms when it
// writes); E_BUSY when the loop does not take it.
void ControlService::run(uint8_t sub, const uint8_t* d, size_t dl, Out& o) {
  bool ran = true;
  switch (sub) {
    case SCHEMA:
      ran = env_.onMain([&] { o.body = cfg_.schemaJson(); }, 3000, false);
      break;
    case GET: {
      const std::string key = trimLine(std::string((const char*)d, dl));
      if (key.size() > 80) { fail(o, E_LENGTH, "key too long"); return; }
      ran = env_.onMain([&] { doGet(key, o); }, 3000, false);
      break;
    }
    case SET:
      if (dl == 0 || dl > MAX_SET_DATA) { fail(o, E_LENGTH, "json 1..380 bytes"); return; }
      {
        const std::string json((const char*)d, dl);
        ran = env_.onMain([&] { doSet(json, o); }, 9000, true);
      }
      break;
    case STATUS:
      ran = env_.onMain([&] { o.body = env_.statusJson(); }, 3000, false);
      break;
    case CLI: {
      if (dl == 0 || dl > MAX_CLI_LINE) { fail(o, E_LENGTH, "line 1..200 bytes"); return; }
      const std::string line((const char*)d, dl);
      if (!validUtf8(line)) { fail(o, E_BAD_REQUEST, "not UTF-8"); return; }
      const CliVerdict v = classifyCli(trimLine(line), radioAllowed());
      if (v.kind == CliVerdict::Deny) { fail(o, E_DENIED, v.reason); return; }
      if (v.kind == CliVerdict::Reboot) {
        o.body = "OK - rebooting";
        env_.requestReboot(REBOOT_DELAY_MS);
        return;
      }
      ran = env_.onMain([&] { doCli(trimLine(line), o); }, 9000, true);
      break;
    }
    case CONFIRM: case REVERT: {
      ran = env_.onMain([&] {
        const bool was = trial_.pending();
        bool done;
        if (sub == CONFIRM) done = trial_.confirm();
        else { done = trial_.revert(); if (done) env_.applied(); }
        obs::JsonObj j;
        j.boolean("ok", true);
        if (sub == CONFIRM) j.boolean("pending", was && !done).boolean("confirmed", done);
        else j.boolean("reverted", done);
        o.body = j.finish();
      }, 9000, true);
      break;
    }
    default:
      fail(o, E_UNSUPPORTED, "unsupported");
      return;
  }
  if (!ran) fail(o, E_BUSY, "main loop busy, retry");
}

// One key as a JSON object, or the whole dump for an empty key. Fails for unknown and write-only keys.
void ControlService::doGet(const std::string& key, Out& o) {
  if (key.empty()) {
    o.body = cfg_.dumpJson();
    return;
  }
  const cfg::Setting* s = cfg::Registry::get().find(key);
  if (!s || s->virt) { fail(o, E_BAD_REQUEST, "unknown key"); return; }
  std::string v, err;
  if (!cfg_.getValue(key, v, &err)) { fail(o, E_BAD_REQUEST, err); return; }
  // Typed like the dump: numbers and booleans stay JSON scalars where the registry says so.
  o.body = obs::JsonObj().str(s->key.c_str(), v).finish();
}

// Applies a CFG_SET object, on trial when asked and a Wi-Fi or tunnel key is in it. One denied key refuses
// the whole request; errors go in the reply JSON, not in an error frame.
void ControlService::doSet(const std::string& json, Out& o) {
  cfg::JVal root;
  std::string e;
  obs::JsonObj j;
  auto reply = [&](bool ok, const std::string& err, bool reboot, const std::string& applied, bool trial) {
    obs::JsonObj r;
    r.boolean("ok", ok).str("error", err).boolean("needsReboot", reboot).raw("applied", applied).boolean("trial", trial);
    if (trial) r.num("trialSeconds", TrialChange::kWindowMs / 1000);
    o.body = r.finish();
  };
  if (!cfg::JsonParser::parse(json, root, &e) || root.t != cfg::JVal::Obj) { reply(false, "bad json: " + e, false, "[]", false); return; }
  bool wantTrial = false;
  std::vector<cfg::Change> ch;
  for (auto& kv : root.obj) {
    if (kv.first == "trial") { wantTrial = kv.second.t == cfg::JVal::Bool && kv.second.b; continue; }
    std::string v;
    if (kv.second.t == cfg::JVal::Null) {
      const cfg::Setting* s = cfg::Registry::get().find(kv.first);
      if (s && s->store == cfg::Store::MeshCore) continue;
      v = "";
    } else if (!kv.second.scalar(v)) {
      reply(false, kv.first + ": value must be a string, number or boolean", false, "[]", false);
      return;
    }
    ch.push_back({kv.first, v});
  }
  if (ch.empty()) { reply(false, "no settings", false, "[]", false); return; }
  const bool radio = radioAllowed();
  for (const cfg::Change& c : ch) {
    std::string why;
    if (!keyAllowed(c.key, radio, why)) { c_.denied++; reply(false, why, false, "[]", false); return; }
  }
  bool anyTrialKey = false;
  for (const cfg::Change& c : ch) if (isTrialKey(cfg::Registry::canonicalKey(c.key))) anyTrialKey = true;
  const bool trial = wantTrial && anyTrialKey;
  const cfg::Result r = trial ? trial_.start(ch, env_.nowMs()) : cfg_.apply(ch);
  if (!r.ok) { reply(false, r.error, false, "[]", false); return; }
  env_.applied();
  reply(true, "", r.needsReboot, keyList(ch), trial);
}

// Runs one console line (local commands, then Må:rse commands, then the repeater's own CLI) and returns the
// masked output, cut at MAX_CLI_OUT.
void ControlService::doCli(const std::string& line, Out& o) {
  std::string text;
  const uint32_t now = env_.nowMs();
  if (!env_.extraCommand(line, text) && !serial_.handle(line, now, text)) {
    env_.meshCommand(line, text);
  }
  env_.applied();  // cheap when nothing changed (signature compare)
  text = maskReply(line, text, env_.secretValues());
  if (text.size() > MAX_CLI_OUT) { text.resize(MAX_CLI_OUT); text += "\n...(truncated)"; }
  o.body = text;
}

// Sends an error frame; the text is cut at 60 bytes.
void ControlService::sendError(uint8_t sub, uint8_t rid, uint8_t code, const std::string& text) {
  uint8_t f[4 + 60];
  f[0] = ERROR; f[1] = sub; f[2] = rid; f[3] = code;
  size_t n = text.size() > 60 ? 60 : text.size();
  memcpy(f + 4, text.data(), n);
  c_.errors++;
  if (!env_.sendFrame(f, 4 + n)) c_.sendFailed++;
}

// Makes body the pending reply, cut at MAX_REPLY, dropping any reply still being sent, and sends the first chunk.
void ControlService::startReply(uint8_t sub, uint8_t rid, std::string&& body) {
  if (pending_) c_.preempted++;
  if (body.size() > MAX_REPLY) body.resize(MAX_REPLY);
  body_ = std::move(body);
  rsub_ = sub | REPLY_BIT;
  rid_ = rid;
  rseq_ = 0;
  roff_ = 0;
  pending_ = true;
  sendChunk();  // the first chunk leaves at once (a settings change may drop the tunnel right after)
}

// Sends the next chunk of the pending reply. A send failure drops the whole reply and returns false.
bool ControlService::sendChunk() {
  size_t n = body_.size() - roff_;
  if (n > MAX_CHUNK) n = MAX_CHUNK;
  const bool last = roff_ + n >= body_.size();
  frame_[0] = rsub_; frame_[1] = rid_; frame_[2] = rseq_; frame_[3] = last ? 1 : 0;
  memcpy(frame_ + 4, body_.data() + roff_, n);
  if (!env_.sendFrame(frame_, 4 + n)) {
    c_.sendFailed++;
    pending_ = false;
    body_.clear();
    return false;
  }
  c_.outChunks++;
  roff_ += n;
  rseq_++;
  if (last) { pending_ = false; std::string().swap(body_); }
  return true;
}

// Sends up to CHUNKS_PER_PASS more chunks of the pending reply.
void ControlService::pump() {
  for (size_t i = 0; pending_ && i < CHUNKS_PER_PASS; i++) if (!sendChunk()) break;
}

// Counters and trial state as one JSON object.
std::string ControlService::countersJson(uint32_t nowMs) const {
  obs::JsonObj t;
  t.boolean("pending", trial_.pending()).num("remaining_s", trial_.remainingS(nowMs))
      .num("reverted", trial_.revertedCount()).num("confirmed", trial_.confirmedCount());
  return obs::JsonObj().num("in", c_.in).num("out_chunks", c_.outChunks).num("errors", c_.errors)
      .num("denied", c_.denied).num("preempted", c_.preempted).num("send_failed", c_.sendFailed)
      .raw("trial", t.finish()).finish();
}

}  // namespace ctl
}  // namespace maarse
