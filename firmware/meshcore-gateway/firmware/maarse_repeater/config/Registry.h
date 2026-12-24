// ONE typed setting registry. Every setting the app, the serial console and the HTTP API can touch is
// described here exactly once: key, type, range, default, secret flag and where it lives.
//   Store::Maarse   -> /maarse.json, owned by this layer
//   Store::MeshCore -> upstream NodePrefs; this layer only validates and forwards the upstream CLI line
#pragma once
#include <string>
#include <vector>

namespace maarse {
namespace cfg {

// The value type of a setting.
enum class Type { Str, Int, Float, Bool, Enum, Hex, Radio, Text };
// Where a setting is stored: by Må:rse or by the repeater.
enum class Store { Maarse, MeshCore };

// Description of one setting: type, limits, default, flags and CLI line.
struct Setting {
  std::string key;
  Type type = Type::Str;
  Store store = Store::Maarse;
  std::string def;        // canonical default ("" = unset)
  double min = 0, max = 0;  // Int/Float range, Str/Hex/Text length in maxLen
  bool zeroOk = false;    // Int/Float: 0 is valid even if below min (e.g. "off")
  size_t minLen = 0, maxLen = 0;
  std::string enumVals;   // "a|b|c"
  bool secret = false;    // masked in dump/get, never exported
  bool reboot = false;    // change takes effect after reboot
  bool virt = false;      // write-only command setting (tunnel.pair), never stored
  std::string cli;        // MeshCore: set-command template, {v} = value
  std::string cliGetKey;  // MeshCore: key for "get <key>" (defaults to key)
  std::string group, label, help;
};

// The read-only list of all settings.
class Registry {
public:
  static const Registry& get();
  // All settings.
  const std::vector<Setting>& all() const { return list_; }
  // Resolves a key or an observer-firmware alias. Returns nullptr if unknown.
  const Setting* find(const std::string& key) const;
  // Canonical key for an alias ("wifi.password" -> "wifi.pwd"), or the input if it is not an alias.
  static std::string canonicalKey(const std::string& key);

private:
  Registry();
  std::vector<Setting> list_;
};

// Validates and canonicalises one value. Empty value means "unset" and is accepted for every
// setting except Bool/Enum with a non-empty default... (empty resets to default). Returns false + err.
bool validateValue(const Setting& s, const std::string& in, std::string& canon, std::string& err);

// Parses MP1;<host>;<port>;<secret>;<pin> (BACKBONE.md). Fills the four tunnel values.
struct PairingCode { std::string host, port, secret, pin; };
bool parsePairingCode(const std::string& code, PairingCode& out, std::string& err);

bool parseBoolText(const std::string& v, bool& out);

}  // namespace cfg
}  // namespace maarse
