#pragma once
// Må:rse repeater overlay: cfg::FileStore on the upstream filesystem. On ESP32 the upstream
// repeater uses SPIFFS (main.cpp: SPIFFS.begin(true), identity in /identity, prefs in /com_prefs...),
// so the Maarse files live next to them. SPIFFS is flat: the path "/maarse.json.tmp" is one file name.

#include <Arduino.h>
#include <FS.h>
#include <SPIFFS.h>

#include "../FlashGate.h"
#include "../config/Interfaces.h"

namespace maarse {
namespace glue {

// cfg::FileStore on the upstream SPIFFS filesystem.
class SpiffsStore : public cfg::FileStore {
public:
  // Reads a whole file.
  bool read(const std::string& path, std::string& out) override {
    if (!SPIFFS.exists(path.c_str())) return false;
    File f = SPIFFS.open(path.c_str(), "r");
    if (!f) return false;
    out.clear();
    out.reserve(f.size());
    uint8_t buf[256];
    int n;
    while ((n = f.read(buf, sizeof buf)) > 0) out.append((const char*)buf, n);
    f.close();
    return true;
  }
  // Writes a whole file and notes the flash activity.
  bool write(const std::string& path, const std::string& data) override {
    File f = SPIFFS.open(path.c_str(), "w");
    if (!f) return false;
    const size_t n = f.write((const uint8_t*)data.data(), data.size());
    f.flush();
    f.close();
    flashActivity().note(millis());
    return n == data.size();
  }
  // SPIFFS rename fails when the target exists, so the target is removed first. The new content was
  // already written and read back as <path>.tmp by ConfigService, so a power loss between remove and
  // rename leaves the intact tmp file; load() ignores it, the settings fall back to defaults and the
  // tmp file is picked up by recoverTmp().
  bool rename(const std::string& from, const std::string& to) override {
    if (SPIFFS.exists(to.c_str())) SPIFFS.remove(to.c_str());
    return SPIFFS.rename(from.c_str(), to.c_str());
  }
  // Removes a file; a missing one counts as done.
  bool remove(const std::string& path) override { return !SPIFFS.exists(path.c_str()) || SPIFFS.remove(path.c_str()); }

  // At boot: if /maarse.json is missing but /maarse.json.tmp exists (power loss during rename),
  // finish the rename.
  static void recoverTmp(const char* path, const char* tmp) {
    if (!SPIFFS.exists(path) && SPIFFS.exists(tmp)) SPIFFS.rename(tmp, path);
  }
};

}  // namespace glue
}  // namespace maarse
