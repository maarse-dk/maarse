#pragma once
// Må:rse repeater overlay: KISS compatibility shim for the backbone tunnel.
//
// Speaks exactly the KISS dialect that tools/meshcore-host/app/KissHub.cpp uses (it is the
// MeshCore KISS modem dialect of firmware/meshcore-gateway/src/examples/kiss_modem), implemented
// on top of the repeater instead of a bare radio:
//   server -> radio : DATA (inject), TXDELAY/PERSIST/SLOT (accepted, ignored), SETHARDWARE
//                     SET_RADIO 0x09, SET_TX_POWER 0x0A, GET_VERSION 0x11, and the Må:rse
//                     control command (type 0x0A, see below).
//   radio -> server : DATA + RX_META (0xF9), OK 0xF0, ERROR 0xF1, TX_DONE 0xF8, VERSION 0x91.
// Anything else in SETHARDWARE answers ERROR/UNKNOWN_CMD like the upstream modem.
//
// Plain C++ without Arduino or MeshCore headers so it is unit-tested natively
// (tests/net/test_kiss_shim.cpp). All buffers are members: no stack or heap use per call.
//
// Control frames (reserved for later OTA, see docs/maybe/hybrid-repeater/DECISION.md):
//   KISS type byte 0x0A (port 0, command 0x0A), payload = subtype byte + data.
//   NOT 0xA0: KissHub reads `type = byte & 0x0F` and ignores the port nibble, so a 0xA0 frame
//   would be parsed as DATA (command 0) by the existing host. Command 0x0A is ignored by KissHub
//   (it only acts on 0x00 and 0x06) and by the upstream KissModem (default branch).
//   Subtypes server -> radio: 0x01 PING(nonce u32 LE). 0x10..0x1F firmware update (OFFER, GET,
//   CHUNK, DONE, STATUS, ERROR; see ota/OtaProtocol.h): handed to ShimHost::onOtaControl, answered
//   with 0xFF ERROR only when the host does not take them.
//   0.3.0: 0x20..0x26 config/status/CLI family (ShimHost::onCtlControl), error frame for those:
//   0xFF, subtype, req_id, code, text.
//   Subtypes radio -> server: 0x81 STATUS (answer to PING), 0xFF ERROR {offending subtype, code}.

#include <stddef.h>
#include <stdint.h>

namespace maarse {
namespace net {

namespace kiss {
static const uint8_t FEND = 0xC0, FESC = 0xDB, TFEND = 0xDC, TFESC = 0xDD;
static const uint8_t CMD_DATA = 0x00, CMD_TXDELAY = 0x01, CMD_PERSIST = 0x02, CMD_SLOT = 0x03,
                     CMD_TXTAIL = 0x04, CMD_FULLDUPLEX = 0x05, CMD_SETHARDWARE = 0x06,
                     CMD_MAARSE_CTRL = 0x0A, CMD_RETURN = 0xFF;
static const uint8_t HW_SET_RADIO = 0x09, HW_SET_TX_POWER = 0x0A, HW_GET_VERSION = 0x11;
static const uint8_t HW_RESP_VERSION = 0x91, HW_RESP_OK = 0xF0, HW_RESP_ERROR = 0xF1,
                     HW_RESP_TX_DONE = 0xF8, HW_RESP_RX_META = 0xF9;
static const uint8_t ERR_INVALID_LENGTH = 0x01, ERR_INVALID_PARAM = 0x02, ERR_NO_CALLBACK = 0x03,
                     ERR_UNKNOWN_CMD = 0x05, ERR_TX_BUSY = 0x07;
static const uint8_t CTRL_PING = 0x01, CTRL_STATUS = 0x81, CTRL_ERROR = 0xFF;
// Reserved OTA subtypes (not implemented): OFFER 0x10, GET 0x11, CHUNK 0x12, DONE 0x13, ERROR 0x1F.
static const uint8_t CTRL_OTA_FIRST = 0x10, CTRL_OTA_LAST = 0x1F;
static const uint8_t CTRL_ERR_UNSUPPORTED = 0x05, CTRL_ERR_LENGTH = 0x01;
// 0.3.0 config/status/terminal family: request subtype, reply = subtype | 0x80.
static const uint8_t CTRL_CFG_SCHEMA = 0x20, CTRL_CFG_GET = 0x21, CTRL_CFG_SET = 0x22, CTRL_STATUS_REQ = 0x23,
                     CTRL_CLI = 0x24, CTRL_CFG_CONFIRM = 0x25, CTRL_CFG_REVERT = 0x26;
static const uint8_t CTRL_CTL_FIRST = 0x20, CTRL_CTL_LAST = 0x2F, CTRL_CTL_LAST_USED = 0x26;
static const size_t MAX_FRAME = 512;        // KISS_MAX_FRAME_SIZE
static const size_t MAX_PACKET = 255;       // KISS_MAX_PACKET_SIZE
static const uint8_t KISS_FW_VERSION = 1;  // KISS_KISS_FW_VERSION
}  // namespace kiss

// What the shim needs from the repeater. Implemented by NetTask (device) or a fake (tests).
class ShimHost {
public:
  // Allows deletion through the interface.
  virtual ~ShimHost() {}
  // Queue a raw MeshCore packet (1..255 bytes) for transmission. False = inject ring full
  // (the shim answers ERROR/TX_BUSY and KissHub resends the same frame).
  virtual bool injectPacket(const uint8_t* raw, uint16_t len) = 0;
  // Only called when RadioPolicy::Apply is set. Return false when the change was not made.
  virtual bool applyRadio(uint32_t /*freqHz*/, uint32_t /*bwHz*/, uint8_t /*sf*/, uint8_t /*cr*/) { return false; }
  // Applies a transmit power; by default it is refused.
  virtual bool applyTxPower(uint8_t /*dbm*/) { return false; }
  // Fills the STATUS control payload after the 4-byte nonce; returns bytes written (<= cap).
  virtual size_t controlStatus(uint8_t* out, size_t cap) = 0;
  // E2: a control frame with an OTA subtype (0x10..0x1F). payload = subtype byte + data.
  // Return true when the update receiver took it (it answers through KissShim::sendControl);
  // false (default) keeps the old reply ERROR/UNSUPPORTED.
  virtual bool onOtaControl(const uint8_t* /*payload*/, size_t /*len*/) { return false; }
  // 0.3.0: a control frame of the config/status/terminal family (subtypes 0x20..0x26, see
  // docs/maybe/hybrid-repeater/config-over-tunnel.md). payload = subtype byte + req_id + data. Return true when the
  // handler took it (it answers through KissShim::sendControl); false keeps the reply ERROR/UNSUPPORTED.
  virtual bool onCtlControl(const uint8_t* /*payload*/, size_t /*len*/) { return false; }
  // Logs a message; does nothing by default.
  virtual void log(const char* /*msg*/) {}
};

// Where finished frames go (the tunnel socket). One call per complete frame; false = lost.
class FrameSink {
public:
  // Allows deletion through the interface.
  virtual ~FrameSink() {}
  virtual bool writeFrame(const uint8_t* data, size_t len) = 0;
};

// What a server radio command does.
enum class RadioPolicy : uint8_t {
  AckIgnore,  // default: answer OK, do not touch the radio, log (the repeater owns the radio)
  Error,      // answer ERROR/INVALID_PARAM (honest; KissHub only logs it)
  Apply,      // forward to ShimHost::applyRadio/applyTxPower (server_may_set_radio = 1)
};

// Frame counters of the shim.
struct ShimCounters {
  uint32_t framesIn = 0, framesOut = 0, dataIn = 0, dataBusy = 0, rxOut = 0, txDoneOut = 0;
  uint32_t radioCmds = 0, ctrlIn = 0, badFrames = 0, outDropped = 0, overflow = 0;
  uint32_t ctrlOut = 0, ctrlErr = 0;  // control frames sent / 0xFF error frames sent (answers to our own requests)
};

// Speaks the KISS modem dialect towards the server on top of the repeater, using member buffers only.
class KissShim {
  ShimHost& _host;
  FrameSink& _sink;
  RadioPolicy _policy;
  uint8_t _in[kiss::MAX_FRAME];
  size_t _inLen = 0;
  bool _esc = false, _active = false;
  // Worst case: FEND + type + 2*(1 + 255 + 2) + FEND; status/version frames are far smaller.
  uint8_t _out[2 * (kiss::MAX_FRAME + 2) + 3];
  ShimCounters _c;

  bool emit(uint8_t type, const uint8_t* a, size_t an, const uint8_t* b = 0, size_t bn = 0);
  bool hw(uint8_t sub, const uint8_t* data, size_t len);
  // Sends a hardware error response.
  void hwError(uint8_t code) { hw(kiss::HW_RESP_ERROR, &code, 1); }
  void processFrame();
  void handleHardware(uint8_t sub, const uint8_t* d, size_t len);
  void handleControl(const uint8_t* d, size_t len);

public:
  // Keeps the host, sink and radio policy.
  KissShim(ShimHost& host, FrameSink& sink, RadioPolicy policy = RadioPolicy::AckIgnore)
      : _host(host), _sink(sink), _policy(policy) {}
  // Changes the radio policy.
  void setPolicy(RadioPolicy p) { _policy = p; }
  // New session: drop any half-parsed frame (a new connection clears the KISS session).
  void reset() { _inLen = 0; _esc = false; _active = false; }
  // Feed bytes from the tunnel. May call the host and the sink.
  void feed(const uint8_t* data, size_t len);
  // Radio -> server: DATA frame followed by RX_META, like KissModem::onPacketReceived.
  bool sendRx(float snr, float rssi, const uint8_t* raw, uint16_t len);
  // E2: radio -> server control frame (type 0x0A), payload = subtype byte + data (<= 400 bytes).
  bool sendControl(const uint8_t* payload, size_t len);
  // After an injected packet went on air (ok) or failed.
  bool sendTxDone(bool ok);
  // The frame counters.
  const ShimCounters& counters() const { return _c; }
};

}  // namespace net
}  // namespace maarse
