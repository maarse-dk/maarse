#pragma once
// Må:rse repeater overlay: what the backbone server may do over the tunnel (0.3.0). One place for the
// deny-list, the radio policy and the secret masking. Plain C++, no Arduino. See
// docs/maybe/hybrid-repeater/config-over-tunnel.md.
#include <string>
#include <vector>

namespace maarse {
namespace ctl {

constexpr const char* kDeniedText = "denied over the tunnel";
constexpr const char* kMaskText = "********";

// Settings the server may never change (local only). Table in CtlPolicy.cpp.
bool isLocalOnlyKey(const std::string& canonicalKey);
// Settings that change the radio: only with server_may_set_radio = on.
bool isRadioKey(const std::string& canonicalKey);
// Wi-Fi and tunnel keys: changes made over the tunnel can be applied "on trial".
bool isTrialKey(const std::string& canonicalKey);
// Secret = registry secret flag, or an upstream secret (password, guest.password, prv.key).
bool isSecretKey(const std::string& canonicalKey);

// Key policy for CFG_SET and CLI set. `key` may be an alias. False + reason when denied.
bool keyAllowed(const std::string& key, bool radioAllowed, std::string& reason);

// What to do with a CLI line.
struct CliVerdict {
  // Run it, refuse it, or schedule a reboot.
  enum Kind { Run, Deny, Reboot } kind = Run;
  std::string reason;  // for Deny
};
// Judges one CLI line (already trimmed). Deny-list table, radio commands, maarse.set/apply keys.
CliVerdict classifyCli(const std::string& line, bool radioAllowed);

// Masks secrets in text the console printed for `line`. `secretValues` = literal secrets currently set
// (values shorter than 4 characters are ignored so ordinary text is not blanked).
std::string maskReply(const std::string& line, const std::string& reply, const std::vector<std::string>& secretValues);


// Longest line that may reach the upstream CLI. It copies arguments into a 132 byte buffer without a length
// check ("sensor set ", "set radio ", "tempradio ") and prints unknown "get" keys into the 160 byte reply.
constexpr size_t kMaxUpstreamLine = 140;
// True when the line is short enough for the upstream CLI.
bool fitsUpstream(const std::string& line);

}  // namespace ctl
}  // namespace maarse
