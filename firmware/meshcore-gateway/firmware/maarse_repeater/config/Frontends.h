// Front ends over one handler core: USB serial grammar and an HTTP-style router. Both are pure
// functions (line -> reply, request -> response); the device glue only moves bytes.
#pragma once
#include <string>
#include <utility>
#include <vector>

#include "ConfigService.h"

namespace maarse {
namespace cfg {

// Serial grammar (physical access = trusted, no PIN):
//   maarse.get <key> | maarse.set <key> <value> | maarse.dump | maarse.schema | maarse.apply <json>
//   maarse.radio.trial <f,bw,sf,cr[,tx]> <seconds> | maarse.radio.confirm | .revert | .status
//   set <key> <value> / get <key>   (observer-firmware aliases) for Maarse-owned keys only
// handle() returns false when the line is not ours: the caller forwards it to the upstream CLI.
class SerialFront {
public:
  // Keeps the configuration service and the radio trial.
  SerialFront(ConfigService& cfg, RadioTrial& trial) : cfg_(cfg), trial_(trial) {}
  bool handle(const std::string& line, uint32_t nowMs, std::string& reply);

private:
  ConfigService& cfg_;
  RadioTrial& trial_;
};

// One HTTP request as the router sees it.
struct HttpRequest {
  std::string method, path, body;
  std::string clientIp;       // peer address as text; the lock-out after wrong PINs is kept per client
  bool viaSetupAp = false;    // the request arrived on the open setup Wi-Fi (maarse-gate), not on the LAN
  std::vector<std::pair<std::string, std::string>> headers;
  std::string header(const std::string& name) const;  // case-insensitive
};
// One HTTP response: status, type and body.
struct HttpResponse {
  int status = 200;
  std::string contentType = "application/json";
  std::string body;
};

// Auth: header "X-Config-Pin: <pin>" or "Authorization: Bearer <pin>". Without a configured
// config.pin every protected route answers 403 (set the PIN over USB first). 5 wrong PINs lock the
// API for 60 s for THAT client address only (a neighbour cannot lock the owner out; up to 8 clients
// are tracked). /api/schema and /api/defaults are public.
// Exposure (stage G): the API is served on the LAN side only. Requests that arrive on the open setup
// Wi-Fi (viaSetupAp) are always refused with 403; the setup page there is the only thing it offers.
// `api.enabled off` switches the whole API off. The PIN travels in CLEAR TEXT over plain HTTP: anybody who
// can sniff the LAN can read it. Use it on a network you trust, or switch the API off.
class HttpApi {
public:
  // Keeps the configuration service, radio trial and device hooks.
  HttpApi(ConfigService& cfg, RadioTrial& trial, DeviceHooks& hooks) : cfg_(cfg), trial_(trial), hooks_(hooks) {}
  HttpResponse handle(const HttpRequest& req);
  static bool constantTimeEquals(const std::string& a, const std::string& b);

private:
  ConfigService& cfg_;
  RadioTrial& trial_;
  DeviceHooks& hooks_;
  // Wrong-PIN count and lock of one client address.
  struct Client {
    std::string ip;
    int failures = 0;
    uint32_t lockUntilMs = 0, lastMs = 0;
    bool locked = false;
  };
  Client& clientFor(const std::string& ip, uint32_t now);
  std::vector<Client> clients_;
  static const size_t kMaxClients = 8;
};

}  // namespace cfg
}  // namespace maarse
