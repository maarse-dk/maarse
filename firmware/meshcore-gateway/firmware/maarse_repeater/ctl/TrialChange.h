#pragma once
// Må:rse repeater overlay: "apply on trial" for Wi-Fi and tunnel changes that arrive over the tunnel (0.3.0).
// The previous values are kept in RAM and in flash (/maarse_trial.json); unless the server confirms within
// kWindowMs the radio puts them back itself. The record survives the reboot that applies a change: the first
// boot restarts the window, a second boot without confirm reverts at once.
// Main loop task only (it calls ConfigService). Plain C++, no Arduino.
#include <cstdint>
#include <map>
#include <string>
#include <vector>

#include "../config/ConfigService.h"

namespace maarse {
namespace ctl {

constexpr const char* kTrialPath = "/maarse_trial.json";
constexpr const char* kTrialTmpPath = "/maarse_trial.json.tmp";

// Trial of Wi-Fi and tunnel changes: previous values are kept until confirmed, else restored.
class TrialChange {
public:
  static constexpr uint32_t kWindowMs = 60000;
  // cfg and fs must outlive the object.
  TrialChange(cfg::ConfigService& cfg, cfg::FileStore& fs) : cfg_(cfg), fs_(fs) {}

  // At boot after ConfigService::load(). Returns true when it reverted (settings changed).
  bool onBoot(uint32_t nowMs);
  // Captures the previous values of the wifi/tunnel keys in `changes`, stores the record, applies the batch.
  // A failed apply leaves no record. The other keys of the batch are applied normally and never reverted.
  cfg::Result start(const std::vector<cfg::Change>& changes, uint32_t nowMs);
  bool confirm();               // true when a trial was pending
  bool revert();                // true when a trial was pending (previous values restored)
  bool tick(uint32_t nowMs);    // true when the window passed and the settings were reverted
  // True while a trial waits for confirm.
  bool pending() const { return pending_; }
  uint32_t remainingS(uint32_t nowMs) const;
  // Trials undone since boot.
  uint32_t revertedCount() const { return reverted_; }
  // Trials confirmed since boot.
  uint32_t confirmedCount() const { return confirmed_; }

private:
  bool persist();
  void clear();
  bool restore();

  cfg::ConfigService& cfg_;
  cfg::FileStore& fs_;
  bool pending_ = false;
  uint32_t deadline_ = 0, boots_ = 0, reverted_ = 0, confirmed_ = 0;
  std::map<std::string, std::string> prev_;
};

}  // namespace ctl
}  // namespace maarse
