#pragma once
// KissHub: owns the serial link to a MeshCore `kiss_modem` (official firmware) and
// multiplexes it between any number of VirtualRadio instances (one per virtual node).
//
//   LoRa  <->  Heltec (kiss_modem)  <--USB/KISS-->  KissHub  <->  VirtualRadio(s)  <->  mesh::Mesh (official core)

#include <Dispatcher.h>
#include <cstdint>
#include <deque>
#include <functional>
#include <map>
#include <string>
#include <vector>
#include "LoRaParams.h"
#include "RadioUse.h"

// What the modem has told us about itself (answers to the questions pollModem asks).
struct ModemInfo {
  bool have_radio = false, have_power = false, have_noise = false, have_rssi = false, have_battery = false,
       have_temp = false, have_stats = false, have_version = false;
  uint32_t freq_hz = 0, bw_hz = 0;
  uint8_t sf = 0, cr = 0;
  int power_dbm = 0, noise_dbm = 0, rssi_dbm = 0, battery_mv = 0, temp_tenths = 0, version = 0;
  uint32_t stat_rx = 0, stat_tx = 0, stat_errors = 0;
  uint64_t updated_ms = 0;  // monotonic time of the last answer
};

class VirtualRadio;

// The one link to the radio modem (serial or TCP), shared by all virtual radios: framing, transmit queue, modem readings and control frames.
class KissHub {
public:
  bool open(const std::string& port, const LoRaParams& p);          // USB serial (COMx)
  bool openTcp(const std::string& host_port, const LoRaParams& p);  // WiFi gateway (host:port)
  bool isOpen() const;
  void close();

  // Change the radio settings while running: remember them and send them to the modem.
  void applyRadio(const LoRaParams& p);
  // Restart the modem (the connection drops and comes back, with the settings sent again).
  void rebootModem();
  // What the modem has said about itself, as the "modem" part of radio-stats.json.
  std::string modemJson(uint64_t now_ms) const;
  // Adds a virtual radio that receives every packet heard.
  void attach(VirtualRadio* r) { _radios.push_back(r); }
  // Name a virtual radio (the person it belongs to) for the radio-time statistics.
  void label(VirtualRadio* r, const std::string& who) { _labels[r] = who; }

  // called from VirtualRadio::startSendRaw
  void queueTx(VirtualRadio* from, uint32_t seq, const uint8_t* bytes, int len);

  // pump serial I/O; call often from the main loop
  void loop();

  uint32_t airtimeMillis(int len) const;  // pure LoRa time-on-air
  // Time on air as the modem really sends it: MeshCore uses a longer preamble at SF8 and below.
  uint32_t sentAirtimeMillis(int len) const;
  // The radio settings in use.
  const LoRaParams& params() const { return _p; }

  // Control frames (KISS command 0x0A, the hybrid gateway's configuration channel; see ConfigClient.h).
  // onControl gets the payload after the type byte; onLink(true/false) is called when the link to the
  // radio comes back after a loss (not for the first connection) or goes away.
  std::function<void(const uint8_t*, size_t)> onControl;
  std::function<void(bool)> onLink;
  // Sends a control frame (KISS command 0x0A) to the hybrid gateway.
  void sendControl(const std::vector<uint8_t>& payload) { writeFrame(0x0A, payload.data(), payload.size()); }

  bool verbose = false;
  uint32_t rx_count = 0, tx_count = 0, tx_fail = 0;
  ModemInfo modem;
  RadioUse use;  // time on air in the last hour, in total and per person

private:
  // One packet waiting to be transmitted, with the virtual radio that asked for it.
  struct TxItem { VirtualRadio* from; uint32_t seq; std::vector<uint8_t> data; };

  void* _h = nullptr;  // Win32 HANDLE (serial)
  bool _is_tcp = false;
  bool _was_connected = false;
  uintptr_t _sock = 0;  // SOCKET (tcp)
  std::string _tcp_host, _tcp_port;
  unsigned long _next_reconnect = 0;
  uint64_t _next_poll_ms = 0;
  void pollModem();
  bool tcpConnect();
  void tcpLost();
  void rawWrite(const uint8_t* d, size_t n);
  int rawRead(uint8_t* d, size_t n);
  void configureModem();
  LoRaParams _p;
  std::vector<VirtualRadio*> _radios;
  std::map<VirtualRadio*, std::string> _labels;
  uint32_t airtimeWithPreamble(int len, int preamble) const;
  std::deque<TxItem> _txq;
  bool _tx_in_flight = false;
  VirtualRadio* _tx_owner = nullptr;
  unsigned long _tx_deadline = 0;

  // deframer
  std::vector<uint8_t> _rx;
  bool _esc = false;

  void writeFrame(uint8_t type, const uint8_t* data, size_t len);
  void writeHw(uint8_t sub, const uint8_t* data = nullptr, size_t len = 0);
  void onFrame(const uint8_t* f, size_t len);
  void finishTx(bool ok);
  void startNextTx();
};
