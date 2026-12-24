#include "KissHub.h"
#include "VirtualRadio.h"
#include <Arduino.h>
#include "portable.h"
#include <chrono>
#include <cmath>
#include <cstdio>

// ---- sockets: Windows (winsock) and POSIX differ in a few small ways
#ifdef _WIN32
  #include <winsock2.h>
  #include <ws2tcpip.h>
  using NativeSocket = SOCKET;
  static const NativeSocket kNoSocket = INVALID_SOCKET;
  // Stores a socket as the handle KissHub keeps (Windows: the value itself).
  static uintptr_t toHandle(NativeSocket s) { return (uintptr_t)s; }
  // Gives the socket behind a handle (Windows).
  static NativeSocket toSocket(uintptr_t h) { return (NativeSocket)h; }
  // Closes a socket (Windows).
  static void closeNative(NativeSocket s) { closesocket(s); }
  // Makes a socket non-blocking; false on failure (Windows).
  static bool setNonBlocking(NativeSocket s) { u_long nb = 1; return ioctlsocket(s, FIONBIO, &nb) == 0; }
  // True when the last socket call only had nothing to do yet (Windows).
  static bool wouldBlock() { return WSAGetLastError() == WSAEWOULDBLOCK; }
  static const int kSendFlags = 0;
#else
  #include <arpa/inet.h>
  #include <netdb.h>
  #include <netinet/in.h>
  #include <netinet/tcp.h>
  #include <sys/socket.h>
  using NativeSocket = int;
  static const NativeSocket kNoSocket = -1;
  // KissHub uses 0 for "no socket", but 0 is a valid descriptor: keep it one higher.
  static uintptr_t toHandle(NativeSocket s) { return (uintptr_t)s + 1; }
  // Gives the descriptor behind a handle (POSIX).
  static NativeSocket toSocket(uintptr_t h) { return (NativeSocket)(h - 1); }
  // Closes a socket (POSIX).
  static void closeNative(NativeSocket s) { ::close(s); }
  // Makes a socket non-blocking; false on failure (POSIX).
  static bool setNonBlocking(NativeSocket s) {
    const int flags = fcntl(s, F_GETFL, 0);
    return flags >= 0 && fcntl(s, F_SETFL, flags | O_NONBLOCK) == 0;
  }
  // True when the last socket call may be tried again later (POSIX).
  static bool wouldBlock() { return errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR; }
  #ifdef MSG_NOSIGNAL
    static const int kSendFlags = MSG_NOSIGNAL;   // a closed socket must not kill the process
  #else
    static const int kSendFlags = 0;
  #endif
#endif

// KISS framing bytes, as the MeshCore KISS modem uses them.
static const uint8_t FEND = 0xC0, FESC = 0xDB, TFEND = 0xDC, TFESC = 0xDD;
static const uint8_t CMD_DATA = 0x00, CMD_TXDELAY = 0x01, CMD_PERSIST = 0x02, CMD_SLOT = 0x03, CMD_HW = 0x06;
static const uint8_t HW_SET_RADIO = 0x09, HW_SET_TX_POWER = 0x0A, HW_GET_VERSION = 0x11;
static const uint8_t HW_GET_RADIO = 0x0B, HW_GET_TX_POWER = 0x0C, HW_GET_CURRENT_RSSI = 0x0D, HW_GET_NOISE_FLOOR = 0x10,
                     HW_GET_STATS = 0x12, HW_GET_BATTERY = 0x13, HW_GET_MCU_TEMP = 0x14, HW_REBOOT = 0x18;
// Reply code of a modem subcommand: the command with bit 7 set.
static inline uint8_t hwResp(uint8_t cmd) { return cmd | 0x80; }  // HW_RESP(cmd) in the modem firmware
static const uint8_t HW_RESP_VERSION = 0x91, HW_RESP_OK = 0xF0, HW_RESP_ERROR = 0xF1,
                     HW_RESP_TX_DONE = 0xF8, HW_RESP_RX_META = 0xF9;
static const uint8_t HW_ERR_TX_BUSY = 0x07;

// Monotonic time in milliseconds, 64 bits (millis() is 32 bits on Windows and wraps after 49 days).
static uint64_t monoMs() {
  return (uint64_t)std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch()).count();
}

// extra time added on top of LoRa airtime to cover USB/WiFi latency + modem CSMA
static const uint32_t TX_OVERHEAD_MS = 600;

// Opens the path .\<port> as a serial port at 115200 baud and sends the radio settings; false when the open fails
// (the later setup calls are not checked) and always outside Windows.
bool KissHub::open(const std::string& port, const LoRaParams& p) {
  _p = p;
#ifdef _WIN32
  std::string path = "\.\\" + port;
  HANDLE h = CreateFileA(path.c_str(), GENERIC_READ | GENERIC_WRITE, 0, nullptr, OPEN_EXISTING, 0, nullptr);
  if (h == INVALID_HANDLE_VALUE) {
    fprintf(stderr, "Cannot open %s (error %lu)\n", port.c_str(), GetLastError());
    return false;
  }
  DCB dcb = {}; dcb.DCBlength = sizeof(dcb);
  GetCommState(h, &dcb);
  dcb.BaudRate = 115200; dcb.ByteSize = 8; dcb.Parity = NOPARITY; dcb.StopBits = ONESTOPBIT;
  dcb.fBinary = TRUE; dcb.fOutxCtsFlow = FALSE; dcb.fOutxDsrFlow = FALSE;
  dcb.fDtrControl = DTR_CONTROL_ENABLE; dcb.fRtsControl = RTS_CONTROL_ENABLE;
  dcb.fOutX = FALSE; dcb.fInX = FALSE;
  SetCommState(h, &dcb);
  COMMTIMEOUTS to = {};
  to.ReadIntervalTimeout = MAXDWORD;  // non-blocking reads
  to.WriteTotalTimeoutConstant = 500;
  SetCommTimeouts(h, &to);
  PurgeComm(h, PURGE_RXCLEAR | PURGE_TXCLEAR);
  _h = h;
  configureModem();
  return true;
#else
  fprintf(stderr, "Serial ports (%s) are only supported on Windows; use --tcp\n", port.c_str());
  return false;
#endif
}

// ---- TCP transport (firmware/kiss_modem_wifi, or the backbone server's radio worker socket)
// Connects to a modem at host:port (port 5055 when none is given); false when the first connection fails.
bool KissHub::openTcp(const std::string& host_port, const LoRaParams& p) {
  _p = p;
  size_t c = host_port.rfind(':');
  _tcp_host = c == std::string::npos ? host_port : host_port.substr(0, c);
  _tcp_port = c == std::string::npos ? "5055" : host_port.substr(c + 1);
#ifdef _WIN32
  WSADATA wsa; WSAStartup(MAKEWORD(2, 2), &wsa);
#endif
  _is_tcp = true;
  if (!tcpConnect()) { fprintf(stderr, "Cannot connect to %s:%s\n", _tcp_host.c_str(), _tcp_port.c_str()); return false; }
  return true;
}

// Makes one IPv4 connection (blocking), sends the settings and reports a restored link through onLink (not the first connection).
bool KissHub::tcpConnect() {
  addrinfo hints = {}, *res = nullptr;
  hints.ai_family = AF_INET; hints.ai_socktype = SOCK_STREAM;
  if (getaddrinfo(_tcp_host.c_str(), _tcp_port.c_str(), &hints, &res) != 0 || !res) return false;
  NativeSocket s = socket(res->ai_family, res->ai_socktype, res->ai_protocol);
  bool ok = s != kNoSocket && connect(s, res->ai_addr, (int)res->ai_addrlen) == 0;
  freeaddrinfo(res);
  if (!ok) { if (s != kNoSocket) closeNative(s); return false; }
  int nd = 1; setsockopt(s, IPPROTO_TCP, TCP_NODELAY, (const char*)&nd, sizeof(nd));
  setNonBlocking(s);
  _sock = toHandle(s);
  _rx.clear(); _esc = false;
  printf("[kiss] connected to %s:%s\n", _tcp_host.c_str(), _tcp_port.c_str());
  configureModem();
  if (onLink && _was_connected) onLink(true);
  _was_connected = true;
  return true;
}

// Drops the connection: reconnect in 3 s, onLink(false), and the packet in flight counts as failed.
void KissHub::tcpLost() {
  if (_sock) { closeNative(toSocket(_sock)); _sock = 0; }
  printf("[kiss] connection to gateway lost, reconnecting...\n");
  _next_reconnect = millis() + 3000;
  if (onLink) onLink(false);
  if (_tx_in_flight) finishTx(false);
}

// True while a serial port or TCP connection is open.
bool KissHub::isOpen() const { return _is_tcp ? _sock != 0 : _h != nullptr; }

// Writes bytes to the modem; on TCP it waits up to 2 s for room and then drops the connection.
void KissHub::rawWrite(const uint8_t* d, size_t n) {
  if (_is_tcp) {
    if (!_sock) return;
    size_t off = 0; unsigned long t0 = millis();
    while (off < n) {
      int r = (int)send(toSocket(_sock), (const char*)d + off, (int)(n - off), kSendFlags);
      if (r > 0) { off += r; continue; }
      if (wouldBlock() && millis() - t0 < 2000) { portable::sleepMs(1); continue; }
      tcpLost(); return;
    }
  } else {
#ifdef _WIN32
    DWORD w = 0;
    WriteFile((HANDLE)_h, d, (DWORD)n, &w, nullptr);
#endif
  }
}

// Reads what has arrived without blocking; a closed or broken TCP connection is dropped.
int KissHub::rawRead(uint8_t* d, size_t n) {
  if (_is_tcp) {
    if (!_sock) return 0;
    int r = (int)recv(toSocket(_sock), (char*)d, (int)n, 0);
    if (r > 0) return r;
    if (r == 0 || !wouldBlock()) tcpLost();
    return 0;
  }
#ifdef _WIN32
  DWORD got = 0;
  if (!ReadFile((HANDLE)_h, d, (DWORD)n, &got, nullptr)) return 0;
  return (int)got;
#else
  return 0;
#endif
}

// Sends radio settings, power and KISS timing to the modem and forgets the old readings.
void KissHub::configureModem() {
  // radio params, power, and minimal KISS delays (the MeshCore Dispatcher already
  // does its own TX scheduling; the modem still does CSMA/LBT)
  uint8_t rp[10];
  memcpy(&rp[0], &_p.freq_hz, 4); memcpy(&rp[4], &_p.bw_hz, 4); rp[8] = _p.sf; rp[9] = _p.cr;
  writeHw(HW_SET_RADIO, rp, sizeof(rp));
  uint8_t pw = (uint8_t)_p.tx_power;
  writeHw(HW_SET_TX_POWER, &pw, 1);
  modem = ModemInfo();   // the answers below are the new ones
  _next_poll_ms = 0;     // ask for the rest at once
  uint8_t v;
  v = 1;   writeFrame(CMD_TXDELAY, &v, 1);   // 10 ms
  v = 255; writeFrame(CMD_PERSIST, &v, 1);   // transmit as soon as channel is clear
  v = 5;   writeFrame(CMD_SLOT, &v, 1);      // 50 ms
  writeHw(HW_GET_VERSION);
}

// Closes the port or socket.
void KissHub::close() {
#ifdef _WIN32
  if (_h) { CloseHandle((HANDLE)_h); _h = nullptr; }
#endif
  if (_sock) { closeNative(toSocket(_sock)); _sock = 0; }
}

// Sends one KISS frame with byte stuffing.
void KissHub::writeFrame(uint8_t type, const uint8_t* data, size_t len) {
  std::vector<uint8_t> out; out.reserve(len * 2 + 3);
  out.push_back(FEND); out.push_back(type);
  for (size_t i = 0; i < len; i++) {
    uint8_t b = data[i];
    if (b == FEND) { out.push_back(FESC); out.push_back(TFEND); }
    else if (b == FESC) { out.push_back(FESC); out.push_back(TFESC); }
    else out.push_back(b);
  }
  out.push_back(FEND);
  rawWrite(out.data(), out.size());
}

// Sends a modem subcommand (KISS command 0x06).
void KissHub::writeHw(uint8_t sub, const uint8_t* data, size_t len) {
  std::vector<uint8_t> buf; buf.push_back(sub);
  if (len) buf.insert(buf.end(), data, data + len);
  writeFrame(CMD_HW, buf.data(), buf.size());
}

// Time on air (ms) with the preamble of the settings.
uint32_t KissHub::airtimeMillis(int len) const { return airtimeWithPreamble(len, _p.preamble); }

// Time on air (ms) with the preamble the modem really uses for the spreading factor.
uint32_t KissHub::sentAirtimeMillis(int len) const {
  // RadioLibWrapper::preambleLengthForSF: 32 symbols at SF8 and below, 16 above
  return airtimeWithPreamble(len, _p.sf <= 8 ? 32 : 16);
}

// LoRa time on air (ms) by the SX126x formula for a given preamble length.
uint32_t KissHub::airtimeWithPreamble(int len, int preamble) const {
  // Semtech SX126x time-on-air formula (explicit header, CRC on)
  double tsym = std::pow(2.0, _p.sf) / (double)_p.bw_hz * 1000.0;
  int de = tsym > 16.0 ? 1 : 0;
  double tpre = (preamble + 4.25) * tsym;
  double num = 8.0 * len - 4.0 * _p.sf + 28 + 16;
  double nsym = 8 + std::max(std::ceil(num / (4.0 * (_p.sf - 2 * de))) * _p.cr, 0.0);
  return (uint32_t)(tpre + nsym * tsym + 0.5);
}

// Queues a packet of a virtual radio and sends it when the modem is free.
void KissHub::queueTx(VirtualRadio* from, uint32_t seq, const uint8_t* bytes, int len) {
  _txq.push_back({from, seq, std::vector<uint8_t>(bytes, bytes + len)});
  startNextTx();
}

// Sends the next queued packet and sets its deadline, unless one is in flight or the link is down.
void KissHub::startNextTx() {
  if (_tx_in_flight || _txq.empty() || !isOpen()) return;
  TxItem& it = _txq.front();
  writeFrame(CMD_DATA, it.data.data(), it.data.size());
  _tx_in_flight = true;
  _tx_owner = it.from;
  _tx_deadline = millis() + airtimeMillis((int)it.data.size()) * 2 + 3000;
  if (verbose) printf("[kiss] TX %zu bytes\n", it.data.size());
}

// Ends the packet in flight: counts it, records its time on air, tells the sender, hands it to the other virtual radios when sent, and starts the next.
void KissHub::finishTx(bool ok) {
  if (!_tx_in_flight) return;
  TxItem it = std::move(_txq.front());
  _txq.pop_front();
  _tx_in_flight = false;
  if (ok) tx_count++; else tx_fail++;
  {
    // radio-time statistics: a monotonic 64-bit clock, because millis() is 32 bits on Windows
    const uint64_t now = monoMs();
    const auto who = _labels.find(it.from);
    use.sent(now, who == _labels.end() ? std::string() : who->second, sentAirtimeMillis((int)it.data.size()),
             it.data.empty() ? 0 : it.data[0], ok);
  }
  if (it.from) it.from->txFinished(it.seq);
  // local loopback: the other virtual nodes "hear" this transmission, just like
  // nodes sitting next to each other on real radios would
  if (ok) {
    for (auto* r : _radios)
      if (r != it.from) r->deliver(it.data.data(), it.data.size(), millis(), true, 12.0f, -40.0f);
  }
  startNextTx();
}

// Handles one frame from the modem: control frames, received packets and modem answers. A busy modem gets the packet again at once.
void KissHub::onFrame(const uint8_t* f, size_t len) {
  if (len < 1) return;
  uint8_t type = f[0] & 0x0F;
  if (type == 0x0A) { if (onControl) onControl(f + 1, len - 1); return; }
  if (type == CMD_DATA) {
    rx_count++;
    if (verbose) printf("[kiss] RX %zu bytes\n", len - 1);
    for (auto* r : _radios) r->deliver(f + 1, len - 1, millis(), false, 0, 0);
  } else if (type == CMD_HW && len >= 2) {
    uint8_t sub = f[1];
    const uint8_t* d = f + 2; size_t dl = len - 2;
    if (sub == HW_RESP_RX_META && dl >= 2) {
      float snr = ((int8_t)d[0]) / 4.0f, rssi = (int8_t)d[1];
      for (auto* r : _radios) r->setMetaForLast(snr, rssi);
    } else if (sub == HW_RESP_TX_DONE && dl >= 1) {
      finishTx(d[0] == 0x01);
    } else if (sub == HW_RESP_ERROR && dl >= 1) {
      if (d[0] == HW_ERR_TX_BUSY && _tx_in_flight) {
        // modem was still busy: resend the same frame shortly
        _tx_in_flight = false;
        _tx_deadline = 0;
      }
      if (verbose) printf("[kiss] modem error 0x%02X\n", d[0]);
    } else if (sub == HW_RESP_VERSION && dl >= 1) {
      if (!modem.have_version)
        printf("[kiss] modem firmware v%d connected (%.3f MHz, BW %.1f kHz, SF%d, CR4/%d)\n",
               d[0], _p.freq_hz / 1e6, _p.bw_hz / 1e3, _p.sf, _p.cr);
      modem.version = d[0]; modem.have_version = true; modem.updated_ms = monoMs();
    } else if (sub == hwResp(HW_GET_RADIO) && dl >= 10) {
      memcpy(&modem.freq_hz, d, 4); memcpy(&modem.bw_hz, d + 4, 4);
      modem.sf = d[8]; modem.cr = d[9]; modem.have_radio = true; modem.updated_ms = monoMs();
    } else if (sub == hwResp(HW_GET_TX_POWER) && dl >= 1) {
      modem.power_dbm = (int8_t)d[0]; modem.have_power = true; modem.updated_ms = monoMs();
    } else if (sub == hwResp(HW_GET_NOISE_FLOOR) && dl >= 2) {
      int16_t v; memcpy(&v, d, 2); modem.noise_dbm = v; modem.have_noise = true; modem.updated_ms = monoMs();
    } else if (sub == hwResp(HW_GET_CURRENT_RSSI) && dl >= 1) {
      modem.rssi_dbm = (int8_t)d[0]; modem.have_rssi = true; modem.updated_ms = monoMs();
    } else if (sub == hwResp(HW_GET_BATTERY) && dl >= 2) {
      uint16_t v; memcpy(&v, d, 2); modem.battery_mv = v; modem.have_battery = true; modem.updated_ms = monoMs();
    } else if (sub == hwResp(HW_GET_MCU_TEMP) && dl >= 2) {
      int16_t v; memcpy(&v, d, 2); modem.temp_tenths = v; modem.have_temp = true; modem.updated_ms = monoMs();
    } else if (sub == hwResp(HW_GET_STATS) && dl >= 12) {
      memcpy(&modem.stat_rx, d, 4); memcpy(&modem.stat_tx, d + 4, 4); memcpy(&modem.stat_errors, d + 8, 4);
      modem.have_stats = true; modem.updated_ms = monoMs();
    } else if (sub == HW_RESP_OK) {
      // ack of a SetXXX
    }
  }
}

// One turn of the link: reconnect, read and unframe, poll the modem, time out a transmit. Unescaped bytes past 600 in a
// frame are dropped; escaped bytes are not limited.
void KissHub::loop() {
  if (_is_tcp && !_sock) {
    if ((long)(millis() - _next_reconnect) > 0) {
      if (!tcpConnect()) _next_reconnect = millis() + 3000;
    }
    return;
  }
  if (!isOpen()) return;
  uint8_t buf[512];
  int n = 0;
  while ((n = rawRead(buf, sizeof(buf))) > 0) {
    for (int i = 0; i < n; i++) {
      uint8_t b = buf[i];
      if (b == FEND) {
        if (!_rx.empty()) onFrame(_rx.data(), _rx.size());
        _rx.clear(); _esc = false;
      } else if (_esc) {
        _rx.push_back(b == TFEND ? FEND : b == TFESC ? FESC : b); _esc = false;
      } else if (b == FESC) {
        _esc = true;
      } else if (_rx.size() < 600) {
        _rx.push_back(b);
      }
    }
  }
  pollModem();
  if (!_tx_in_flight && !_txq.empty()) startNextTx();
  if (_tx_in_flight && (long)(millis() - _tx_deadline) > 0) {
    if (verbose) printf("[kiss] TX timeout (no TxDone)\n");
    finishTx(false);
  }
}

// ------------------------------------------------------------------ modem information and settings

// Ask the modem about itself every ten seconds. The answers arrive in onFrame.
void KissHub::pollModem() {
  if (!isOpen()) return;
  const uint64_t now = monoMs();
  if (now < _next_poll_ms) return;
  _next_poll_ms = now + 10000;
  for (uint8_t cmd : {HW_GET_VERSION, HW_GET_RADIO, HW_GET_TX_POWER, HW_GET_NOISE_FLOOR, HW_GET_CURRENT_RSSI,
                      HW_GET_BATTERY, HW_GET_MCU_TEMP, HW_GET_STATS})
    writeHw(cmd);
}

// Takes new radio settings and sends them if the link is up.
void KissHub::applyRadio(const LoRaParams& p) {
  _p = p;
  if (!isOpen()) return;  // configureModem sends them when the connection is back
  uint8_t rp[10];
  memcpy(&rp[0], &_p.freq_hz, 4); memcpy(&rp[4], &_p.bw_hz, 4); rp[8] = _p.sf; rp[9] = _p.cr;
  writeHw(HW_SET_RADIO, rp, sizeof(rp));
  uint8_t pw = (uint8_t)_p.tx_power;
  writeHw(HW_SET_TX_POWER, &pw, 1);
  _next_poll_ms = 0;  // read the settings back soon, so the dashboard shows what the modem really has
}

// Tells the modem to restart.
void KissHub::rebootModem() {
  if (isOpen()) writeHw(HW_REBOOT);
}

// The modem readings as the "modem" member of radio-stats.json.
std::string KissHub::modemJson(uint64_t now_ms) const {
  std::string out = "\"modem\":{\"connected\":";
  out += isOpen() ? "true" : "false";
  char t[96];
  if (modem.updated_ms) {
    snprintf(t, sizeof(t), ",\"ageSeconds\":%llu", (unsigned long long)((now_ms - modem.updated_ms) / 1000));
    out += t;
  }
  if (modem.have_version) { snprintf(t, sizeof(t), ",\"version\":%d", modem.version); out += t; }
  if (modem.have_radio) {
    snprintf(t, sizeof(t), ",\"freqMHz\":%.3f,\"bwKHz\":%.2f,\"sf\":%u,\"cr\":%u", modem.freq_hz / 1e6, modem.bw_hz / 1e3,
             (unsigned)modem.sf, (unsigned)modem.cr);
    out += t;
  }
  if (modem.have_power) { snprintf(t, sizeof(t), ",\"powerDbm\":%d", modem.power_dbm); out += t; }
  if (modem.have_noise) { snprintf(t, sizeof(t), ",\"noiseFloorDbm\":%d", modem.noise_dbm); out += t; }
  if (modem.have_rssi) { snprintf(t, sizeof(t), ",\"rssiDbm\":%d", modem.rssi_dbm); out += t; }
  if (modem.have_battery) { snprintf(t, sizeof(t), ",\"batteryMv\":%d", modem.battery_mv); out += t; }
  if (modem.have_temp) { snprintf(t, sizeof(t), ",\"mcuTempC\":%.1f", modem.temp_tenths / 10.0); out += t; }
  if (modem.have_stats) {
    snprintf(t, sizeof(t), ",\"rx\":%u,\"tx\":%u,\"rxErrors\":%u", modem.stat_rx, modem.stat_tx, modem.stat_errors);
    out += t;
  }
  out += "}";
  return out;
}

// ------------------------------------------------------------------ VirtualRadio

// Queues a heard packet for this virtual node; the queue is cut to about 32.
void VirtualRadio::deliver(const uint8_t* data, size_t len, unsigned long now, bool has_meta, float snr, float rssi) {
  if (_rxq.size() > 32) _rxq.pop_front();
  _rxq.push_back({std::vector<uint8_t>(data, data + len), snr, rssi, has_meta, now});
}

// Gives the signal readings to the newest packet that has none yet.
void VirtualRadio::setMetaForLast(float snr, float rssi) {
  for (auto it = _rxq.rbegin(); it != _rxq.rend(); ++it) {
    if (!it->has_meta) { it->snr = snr; it->rssi = rssi; it->has_meta = true; return; }
  }
}

// Hands the oldest packet to MeshCore, waiting up to 100 ms for its signal readings; 0 when there is none.
int VirtualRadio::recvRaw(uint8_t* bytes, int sz) {
  if (_rxq.empty()) return 0;
  RxItem& it = _rxq.front();
  // RxMeta follows its data frame; wait briefly for it so SNR-based logic works
  if (!it.has_meta && (millis() - it.at) < 100) return 0;
  int n = (int)std::min<size_t>(it.data.size(), (size_t)sz);
  memcpy(bytes, it.data.data(), n);
  _last_snr = it.snr; _last_rssi = it.rssi;
  _rxq.pop_front();
  return n;
}

// Airtime estimate for MeshCore, with 600 ms added for the link to the modem.
uint32_t VirtualRadio::getEstAirtimeFor(int len_bytes) {
  return _hub.airtimeMillis(len_bytes) + TX_OVERHEAD_MS;
}

// Signal quality score of a packet from its SNR and length, as RadioLibWrapper computes it.
float VirtualRadio::packetScore(float snr, int packet_len) {
  // same as RadioLibWrapper::packetScoreInt()
  static const float snr_threshold[] = {-7.5f, -10, -12.5f, -15, -17.5f, -20};
  int sf = _hub.params().sf;
  if (sf < 7) return 0.0f;
  if (snr < snr_threshold[sf - 7]) return 0.0f;
  float s = (snr - snr_threshold[sf - 7]) / 10.0f;
  float c = 1 - (packet_len / 256.0f);
  return std::max(0.0f, std::min(1.0f, s * c));
}

// Queues a transmission on the shared modem.
bool VirtualRadio::startSendRaw(const uint8_t* bytes, int len) {
  _sending = true; _send_done = false;
  _hub.queueTx(this, ++_seq, bytes, len);
  return true;
}
