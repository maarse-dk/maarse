#pragma once
// Må:rse repeater overlay: Wi-Fi + tunnel settings consumed by NetTask. Plain C++ (no Arduino).
// Persistence and the user interface (serial CLI, HTTP, tunnel) belong to the config layer; it
// fills this struct and calls NetTask::applySettings().

#include <stddef.h>
#include <stdint.h>
#include <string.h>

namespace maarse {
namespace net {

// Wi-Fi, time server and tunnel settings the network task works from.
struct NetSettings {
  char ssid[33];
  char password[65];
  char ntp[64];       // empty = "pool.ntp.org"
  char hostname[33];  // DHCP host name, empty = "maarse-repeater"
  // Tunnel to the backbone server.
  char host[254];
  uint16_t port;
  char token[129];    // "pair-<secret 20 hex>-<pin 32 hex>" while a pairing code is waiting
  char ca[4097];      // PEM of the server authority; empty while pairing
  uint8_t radioPolicy;  // 0 = answer OK and ignore SET_RADIO/SET_TX_POWER (default), 1 = ERROR, 2 = apply

  // Starts with cleared settings.
  NetSettings() { clear(); }
  // Zeroes everything and sets the tunnel port to 5056.
  void clear() { memset(this, 0, sizeof(*this)); port = 5056; }
  // True when a network name is set.
  bool wifiConfigured() const { return ssid[0] != 0; }
  // True when the token is a waiting pairing secret.
  bool pairing() const { return strncmp(token, "pair-", 5) == 0; }
  // True when host, port, token and either an authority certificate or a pairing code are set.
  bool tunnelConfigured() const { return host[0] && port && token[0] && (ca[0] || pairing()); }
  // The time server, pool.ntp.org when none is set.
  const char* ntpServer() const { return ntp[0] ? ntp : "pool.ntp.org"; }
  // The DHCP host name, maarse-repeater when none is set.
  const char* hostName() const { return hostname[0] ? hostname : "maarse-repeater"; }
};

// The pairing code "MP1;host;port;secret;pin" is parsed by the config layer (cfg::parsePairingCode,
// the tunnel.pair setting); it stores host, port and token "pair-<secret>-<pin>" and NetTask reads them.

// Wraps a base64 certificate body in PEM armor with 64-column lines. False when the body is not
// plain base64 or `out` is too small.
bool pemFromBody(const char* body, char* out, size_t cap);

// DNS host name syntax check (labels 1..63, letters, digits, hyphen).
bool validDnsName(const char* host);

}  // namespace net
}  // namespace maarse
