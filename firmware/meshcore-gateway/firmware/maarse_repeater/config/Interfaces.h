// Device-facing interfaces of the configuration layer. The glue (Arduino/ESP32) implements these;
// the native tests use in-memory fakes. No Arduino includes anywhere in this directory.
#pragma once
#include <cstdint>
#include <string>

namespace maarse {
namespace cfg {

// Small flat file store (LittleFS/SPIFFS on the device).
class FileStore {
public:
  // Allows deletion through the interface.
  virtual ~FileStore() {}
  virtual bool read(const std::string& path, std::string& out) = 0;     // false if missing
  virtual bool write(const std::string& path, const std::string& data) = 0;  // create/truncate, flush
  virtual bool rename(const std::string& from, const std::string& to) = 0;   // must replace `to`
  virtual bool remove(const std::string& path) = 0;
};

// Adapter to the upstream repeater CLI (handleCommand with sender_timestamp 0). The configuration
// layer never reimplements upstream settings: it builds the same command lines a person would type on
// the serial console and judges the reply text.
class MeshPrefs {
public:
  // Allows deletion through the interface.
  virtual ~MeshPrefs() {}
  // Runs "set name Foo", "tempradio ...", "region save", "password x" ... Fills reply (<=160 bytes upstream).
  virtual bool cliExec(const std::string& line, std::string& reply) = 0;
  // Runs "get <key>" and returns the value with upstream's "> " prefix removed. False if not readable.
  virtual bool cliGet(const std::string& key, std::string& value) = 0;
};

// Things the HTTP front end needs from the device.
class DeviceHooks {
public:
  // Allows deletion through the interface.
  virtual ~DeviceHooks() {}
  virtual uint32_t nowMs() = 0;
  virtual std::string statusJson() = 0;      // JSON object: version, uptime, wifi, tunnel, mqtt, heap...
  virtual std::string defaultsJson() = 0;    // contents of the generated defaults.json
  virtual void requestReboot() = 0;          // schedule, do not reboot inside the call
};

}  // namespace cfg
}  // namespace maarse
