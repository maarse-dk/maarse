#include "KissShim.h"

#include <string.h>

namespace maarse {
namespace net {

using namespace kiss;

// Builds FEND type <escaped a> <escaped b> FEND in _out and hands it to the sink.
bool KissShim::emit(uint8_t type, const uint8_t* a, size_t an, const uint8_t* b, size_t bn) {
  size_t n = 0;
  _out[n++] = FEND;
  auto put = [&](uint8_t v) {
    if (v == FEND) { _out[n++] = FESC; _out[n++] = TFEND; }
    else if (v == FESC) { _out[n++] = FESC; _out[n++] = TFESC; }
    else _out[n++] = v;
  };
  // Same bound as upstream encodeFrame: refuse what cannot fit (never happens for our sizes).
  if (2 * (1 + an + bn) + 2 > sizeof(_out)) { _c.outDropped++; return false; }
  put(type);
  for (size_t i = 0; i < an; i++) put(a[i]);
  for (size_t i = 0; i < bn; i++) put(b[i]);
  _out[n++] = FEND;
  if (!_sink.writeFrame(_out, n)) { _c.outDropped++; return false; }
  _c.framesOut++;
  return true;
}

// Sends a SETHARDWARE frame with a sub-command.
bool KissShim::hw(uint8_t sub, const uint8_t* data, size_t len) {
  return emit(CMD_SETHARDWARE, &sub, 1, data, len);
}

// Sends a received frame as DATA followed by its signal figures.
bool KissShim::sendRx(float snr, float rssi, const uint8_t* raw, uint16_t len) {
  if (len == 0 || len > MAX_PACKET) return false;
  if (!emit(CMD_DATA, raw, len)) return false;  // upstream sends RX_META only if DATA was queued
  // Identical to kiss_modem main.cpp: (int8_t)(snr * 4), (int8_t)rssi, truncation toward zero.
  // Clamped first because the float-to-int8 cast is undefined outside the range.
  float s4 = snr * 4.0f;
  if (s4 > 127.0f) s4 = 127.0f; else if (s4 < -128.0f) s4 = -128.0f;
  float r = rssi;
  if (r > 127.0f) r = 127.0f; else if (r < -128.0f) r = -128.0f;
  uint8_t meta[2] = {(uint8_t)(int8_t)s4, (uint8_t)(int8_t)r};
  hw(HW_RESP_RX_META, meta, 2);
  _c.rxOut++;
  return true;
}

// Sends a control frame of 1 to MAX_PACKET + 150 bytes.
bool KissShim::sendControl(const uint8_t* payload, size_t len) {
  if (len == 0 || len > MAX_PACKET + 150) return false;
  const bool ok = emit(CMD_MAARSE_CTRL, payload, len);
  if (ok) { _c.ctrlOut++; if (payload[0] == CTRL_ERROR) _c.ctrlErr++; }
  return ok;
}

// Reports whether an injected packet went on air.
bool KissShim::sendTxDone(bool ok) {
  uint8_t v = ok ? 0x01 : 0x00;  // KissHub: finishTx(d[0] == 0x01)
  bool r = hw(HW_RESP_TX_DONE, &v, 1);
  if (r) _c.txDoneOut++;
  return r;
}

// Decodes KISS framing byte by byte and processes each complete frame; an overlong frame is discarded
// up to the next FEND.
void KissShim::feed(const uint8_t* data, size_t len) {
  for (size_t i = 0; i < len; i++) {
    uint8_t b = data[i];
    if (b == FEND) {
      if (_active && _inLen > 0) processFrame();
      _inLen = 0;
      _esc = false;
      _active = true;
      continue;
    }
    if (!_active) continue;
    if (b == FESC) { _esc = true; continue; }
    if (_esc) {
      _esc = false;
      if (b == TFEND) b = FEND;
      else if (b == TFESC) b = FESC;
      else continue;  // invalid escape: byte skipped, like upstream
    }
    if (_inLen < MAX_FRAME) {
      _in[_inLen++] = b;
    } else {
      // Buffer full without FEND: reset and ignore input until the next FEND (upstream behaviour).
      _inLen = 0;
      _esc = false;
      _active = false;
      _c.overflow++;
    }
  }
}

// Acts on one frame of port 0: injects data, handles hardware and control commands and ignores timing
// commands.
void KissShim::processFrame() {
  _c.framesIn++;
  uint8_t t = _in[0];
  if (t == CMD_RETURN) return;
  uint8_t port = (t >> 4) & 0x0F;
  uint8_t cmd = t & 0x0F;
  if (port != 0) return;
  const uint8_t* d = _in + 1;
  size_t dl = _inLen - 1;
  switch (cmd) {
    case CMD_DATA:
      if (dl > 0 && dl <= MAX_PACKET) {
        if (_host.injectPacket(d, (uint16_t)dl)) _c.dataIn++;
        else { _c.dataBusy++; hwError(ERR_TX_BUSY); }
      } else {
        _c.badFrames++;  // upstream ignores empty/oversize DATA silently
      }
      break;
    case CMD_TXDELAY: case CMD_PERSIST: case CMD_SLOT: case CMD_TXTAIL: case CMD_FULLDUPLEX:
      break;  // CSMA timing belongs to the Dispatcher; accepted and ignored
    case CMD_SETHARDWARE:
      if (dl >= 1) handleHardware(d[0], d + 1, dl - 1);
      break;
    case CMD_MAARSE_CTRL:
      handleControl(d, dl);
      break;
    default:
      break;
  }
}

// The radio commands: by policy acknowledge and ignore, refuse or apply a setting change; answers the
// version query.
void KissShim::handleHardware(uint8_t sub, const uint8_t* d, size_t len) {
  switch (sub) {
    case HW_SET_RADIO:
      _c.radioCmds++;
      if (len < 10) { hwError(ERR_INVALID_LENGTH); return; }
      if (_policy == RadioPolicy::Error) { hwError(ERR_INVALID_PARAM); return; }
      if (_policy == RadioPolicy::Apply) {
        uint32_t f, bw;
        memcpy(&f, d, 4);
        memcpy(&bw, d + 4, 4);
        if (!_host.applyRadio(f, bw, d[8], d[9])) { hwError(ERR_NO_CALLBACK); return; }
      } else {
        _host.log("tunnel SET_RADIO ignored (repeater owns the radio)");
      }
      hw(HW_RESP_OK, 0, 0);
      break;
    case HW_SET_TX_POWER:
      _c.radioCmds++;
      if (len < 1) { hwError(ERR_INVALID_LENGTH); return; }
      if (_policy == RadioPolicy::Error) { hwError(ERR_INVALID_PARAM); return; }
      if (_policy == RadioPolicy::Apply) {
        if (!_host.applyTxPower(d[0])) { hwError(ERR_NO_CALLBACK); return; }
      } else {
        _host.log("tunnel SET_TX_POWER ignored (repeater owns the radio)");
      }
      hw(HW_RESP_OK, 0, 0);
      break;
    case HW_GET_VERSION: {
      uint8_t v[2] = {KISS_FW_VERSION, 0};
      hw(HW_RESP_VERSION, v, 2);
      break;
    }
    default:
      hwError(ERR_UNKNOWN_CMD);
      break;
  }
}

// Handles the Må:rse control command: ping with status, the config family and firmware update frames;
// anything else answers an error.
void KissShim::handleControl(const uint8_t* d, size_t len) {
  _c.ctrlIn++;
  if (len < 1) { _c.badFrames++; return; }
  uint8_t sub = d[0];
  if (sub == CTRL_PING) {
    if (len < 5) {
      uint8_t e[3] = {CTRL_ERROR, sub, CTRL_ERR_LENGTH};
      sendControl(e, 3);
      return;
    }
    uint8_t body[4 + 48];
    memcpy(body, d + 1, 4);  // echo the nonce
    size_t n = _host.controlStatus(body + 4, sizeof(body) - 4);
    uint8_t s = CTRL_STATUS;
    if (emit(CMD_MAARSE_CTRL, &s, 1, body, 4 + n)) _c.ctrlOut++;
    return;
  }
  if (sub >= CTRL_CTL_FIRST && sub <= CTRL_CTL_LAST) {
    if (sub <= CTRL_CTL_LAST_USED && _host.onCtlControl(d, len)) return;
    uint8_t e[4] = {CTRL_ERROR, sub, len >= 2 ? d[1] : (uint8_t)0, CTRL_ERR_UNSUPPORTED};
    sendControl(e, 4);
    return;
  }
  if (sub >= CTRL_OTA_FIRST && sub <= CTRL_OTA_LAST && _host.onOtaControl(d, len)) return;
  // Unknown subtype, or an OTA subtype nobody handles.
  uint8_t e[3] = {CTRL_ERROR, sub, CTRL_ERR_UNSUPPORTED};
  sendControl(e, 3);
}

}  // namespace net
}  // namespace maarse
