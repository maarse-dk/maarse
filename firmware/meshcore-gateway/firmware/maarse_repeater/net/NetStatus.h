#pragma once
// Må:rse repeater overlay: network status shared between NetTask (writer) and the rest of the
// firmware (readers: display, serial/HTTP status, tunnel PING reply). Plain C++, no Arduino.
// Every field is written by NetTask only; readers get a snapshot copy, so single 32-bit
// accesses are enough (no lock) and a reader can at worst see counters from two adjacent ticks.

#include <stdint.h>

namespace maarse {
namespace net {

// State of the Wi-Fi connection.
enum class WifiState : uint8_t {
  Unconfigured = 0,  // no SSID: Wi-Fi is never started, the repeater works as before
  Connecting = 1,
  Online = 2,
  Backoff = 3,       // last attempt failed, waiting before the next one
};

// State of the server tunnel.
enum class TunnelState : uint8_t {
  Off = 0,        // no tunnel host/token configured
  WaitWifi = 1,
  Connecting = 2, // TLS + handshake running in the connect worker
  Up = 3,
  Backoff = 4,    // last attempt failed or the session ended, waiting
  Pairing = 5,    // a pairing code is being redeemed
};

// Why the last tunnel attempt failed.
enum class TunnelProblem : uint8_t {
  None = 0, Unreachable = 1, NoAnswer = 2, TokenRefused = 3, NoWorker = 4,
  CertificateRejected = 5, PairingRefused = 6, WrongServer = 7,
};

// Status figures written by the network task only; readers get copies.
struct NetStatus {
  WifiState wifi = WifiState::Unconfigured;
  TunnelState tunnel = TunnelState::Off;
  TunnelProblem problem = TunnelProblem::None;
  bool clockSynced = false;       // wall clock from SNTP (or a trusted source) is valid
  bool tlsDatesChecked = false;   // last TLS verification also checked certificate dates
  uint32_t uptimeS = 0;
  uint32_t wifiAttempts = 0;
  uint32_t tunnelAttempts = 0;
  uint32_t tunnelSessions = 0;
  uint32_t lastClockSyncS = 0;    // unix time when the clock was first synced, 0 = never
  uint32_t rxToServer = 0;        // RX tap frames sent to the tunnel
  uint32_t rxDroppedOffline = 0;  // RX tap frames discarded because the tunnel was not up
  uint32_t rxDroppedTap = 0;      // overwritten inside the tap ring (consumer too slow)
  uint32_t injectAccepted = 0;    // server DATA frames queued for transmission
  uint32_t injectBusy = 0;        // server DATA frames answered with TX_BUSY (inject ring full)
  uint32_t injectDropped = 0;     // oldest inject entries overwritten
  uint32_t txDoneSent = 0;
  uint32_t ctrlFrames = 0;
  uint32_t badFrames = 0;
  uint32_t ctrlOut = 0;           // control frames sent to the server (own replies and OTA frames)
  uint32_t ctrlErr = 0;           // 0xFF error control frames sent
  uint32_t framesIn = 0, framesOut = 0;  // KISS frames from/to the server in total
  uint32_t tunnelSinceS = 0;      // uptime second the current tunnel session began, 0 = not up
  uint32_t stackFreeMin = 0;      // NetTask stack high-water mark, bytes still free
};

}  // namespace net
}  // namespace maarse
