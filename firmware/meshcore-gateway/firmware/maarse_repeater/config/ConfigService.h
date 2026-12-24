// Configuration service: validation, /maarse.json persistence, upstream pass-through, atomic batches,
// JSON dump/schema and the "trial radio change with automatic revert" contract.
#pragma once
#include <cstdint>
#include <map>
#include <string>
#include <utility>
#include <vector>

#include "../observer/ObserverConfig.h"
#include "Interfaces.h"
#include "Registry.h"

namespace maarse {
namespace cfg {

constexpr const char* kConfigPath = "/maarse.json";
constexpr const char* kConfigTmpPath = "/maarse.json.tmp";
constexpr const char* kMask = "********";

// One requested change: key and value.
struct Change { std::string key, value; };

// Outcome of a change: ok, the error, whether a reboot is needed and how many were applied.
struct Result {
  bool ok = false;
  std::string error;     // "<key>: <reason>" on failure
  bool needsReboot = false;
  int applied = 0;
};

// Reads and writes all settings, own ones in /maarse.json and the repeater's through its CLI.
class ConfigService {
public:
  // Keeps the file store and the repeater access.
  ConfigService(FileStore& fs, MeshPrefs& mesh) : fs_(fs), mesh_(mesh) {}

  // Reads /maarse.json. A missing file means defaults. A corrupt file is reported and ignored
  // (defaults are used; the bad file is kept untouched until the next successful write).
  bool load(std::string* err = nullptr);

  // Effective value (stored or default) of a Maarse-owned key, or the live upstream value for a
  // MeshCore key. Secrets are masked unless unmasked is true (device glue only).
  bool getValue(const std::string& key, std::string& out, std::string* err = nullptr, bool unmasked = false);

  Result set(const std::string& key, const std::string& value);
  // Atomic: validates everything first; one bad key changes nothing.
  Result apply(const std::vector<Change>& changes);
  // Body is {"key":value,...} or {"settings":{...}}. Values may be strings, numbers or booleans.
  Result applyJson(const std::string& body);

  std::string dumpJson();    // secrets masked
  std::string schemaJson() const;

  // Stored values as the observer publisher wants them.
  obs::ObserverConfig observerConfig() const;
  // Device glue reads unmasked Maarse-owned values (wifi.pwd, tunnel.token...) with this.
  std::string maarseValue(const std::string& key) const;

private:
  // A validated change: the setting and its canonical value.
  struct Expanded { const Setting* s; std::string canon; };
  bool expand(const std::vector<Change>& in, std::vector<Expanded>& out, std::string& err) const;
  static std::string serialize(const std::map<std::string, std::string>& m);

  FileStore& fs_;
  MeshPrefs& mesh_;
  std::map<std::string, std::string> values_;  // explicit Maarse-owned values (non-default)
};

// "Trial radio change with automatic revert" on top of upstream tempradio (see stage-d-report.md).
class RadioTrial {
public:
  // Whether a radio trial is running.
  enum class State { Idle, Pending };
  // Keeps the configuration service and the repeater access.
  RadioTrial(ConfigService& cfg, MeshPrefs& mesh) : cfg_(cfg), mesh_(mesh) {}

  // spec = "f,bw,sf,cr" or "f,bw,sf,cr,tx"; seconds 30..3600 (upstream counts whole minutes: rounded up).
  Result start(const std::string& spec, uint32_t seconds, uint32_t nowMs);
  Result confirm();                  // persist the trial values (set radio [+ set tx])
  Result revert();                   // go back to the saved radio now
  State state(uint32_t nowMs);       // drops to Idle when the window has passed
  uint32_t remainingSeconds(uint32_t nowMs) const;
  std::string statusJson(uint32_t nowMs);

private:
  ConfigService& cfg_;
  MeshPrefs& mesh_;
  State st_ = State::Idle;
  std::string trialRadio_, prevRadio_, trialTx_;
  uint32_t startedMs_ = 0, windowMs_ = 0;
};

bool replyIsOk(const std::string& reply);

}  // namespace cfg
}  // namespace maarse
