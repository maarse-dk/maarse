#pragma once
// Må:rse repeater overlay: transport half of the backbone tunnel (TLS socket, certificate check,
// "MAARSE-KISS/1 <token>" handshake, pairing). Framing lives in KissShim; there is no Stream,
// Serial or KissModem coupling here. Adapted from firmware/kiss_modem_wifi/BackboneStream.h.
//
// Differences from the old BackboneStream:
//  * No wait for SNTP before connecting: a LAN-only server (no internet, so no NTP) works.
//    Certificate DATES are only checked when the clock is synced (see verifyAuthority()).
//  * The CA is verified by us after the handshake (setInsecure + mbedtls_x509_crt_verify against
//    the pinned authority), because WiFiClientSecure::setCACert always enforces the dates.
//  * The connect worker is pinned to core 0 and gets a larger stack (x509 parsing).

#include <Arduino.h>
#include <WiFiClientSecure.h>
#include <atomic>
#include <memory>

#include "NetSettings.h"
#include "NetStatus.h"

namespace maarse {
namespace net {

// The TLS link to the server with its connect or pairing worker.
class TunnelLink {
public:
  // What a poll of the link reports.
  enum class Result : uint8_t { None, Connected, Failed, Paired };

  // `settings` must stay valid and unchanged while busy().
  void begin(const NetSettings* settings) { _s = settings; }
  // Starts the connect (or pairing) worker. False when a worker is already running.
  bool start(bool checkDates);
  // True while a connect worker runs.
  bool busy() const { return _working.load(); }
  // Call from NetTask. Returns Connected once, Failed once, Paired once.
  Result poll();

  // True while the session is connected.
  bool up() const { return (bool)_client && _client->connected(); }
  int read(uint8_t* buf, size_t cap);  // 0 when nothing is waiting
  bool write(const uint8_t* data, size_t len);
  void close();

  // Why the last attempt failed.
  TunnelProblem problem() const { return (TunnelProblem)_problem.load(); }
  // True when the certificate dates of the session were checked.
  bool tlsDatesChecked() const { return _datesChecked; }
  // Re-checks the certificate dates of the live session once the clock became valid (the session was
  // opened with an unsynced clock). False = expired or not yet valid: drop the connection.
  bool revalidateDates();
  // The token received in pairing.
  const char* pairedToken() const { return _newToken; }
  // The authority certificate body received in pairing.
  const char* pairedAuthority() const { return _newAuthority; }

private:
  const NetSettings* _s = nullptr;
  std::unique_ptr<WiFiClientSecure> _client;
  WiFiClientSecure* _ready = nullptr;
  std::atomic<bool> _working{false};
  std::atomic<bool> _finished{false};
  std::atomic<bool> _paired{false};
  std::atomic<uint8_t> _problem{0};
  bool _checkDates = false;
  bool _datesChecked = false;
  char _newToken[129] = {0};
  char _newAuthority[3101] = {0};

  static void worker(void* self);
  std::unique_ptr<WiFiClientSecure> connectSession();
  void pair();
};

// Verifies the peer chain of an established TLS connection against `caPem`: chain to the
// authority, signature, CA constraints and host name are ALWAYS required. Validity dates are
// checked only when `checkDates` is true. Returns true when the peer is accepted.
bool verifyAuthority(WiFiClientSecure& client, const char* caPem, const char* host, bool checkDates);

}  // namespace net
}  // namespace maarse
