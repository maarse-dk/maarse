#pragma once
// Må:rse repeater overlay: config, status and CLI over the backbone tunnel (control subtypes 0x20..0x26).
// Wire format: docs/maybe/hybrid-repeater/config-over-tunnel.md. Plain C++ (no Arduino): the device glue
// supplies CtlEnv, the native tests a fake. onControl/pump/linkDown run on the NetTask thread; everything
// that touches settings or the mesh runs through CtlEnv::onMain on the main loop task.
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

#include "../config/Frontends.h"
#include "../net/CtlHandler.h"
#include "TrialChange.h"

namespace maarse {
namespace ctl {

namespace wire {
static const uint8_t SCHEMA = 0x20, GET = 0x21, SET = 0x22, STATUS = 0x23, CLI = 0x24, CONFIRM = 0x25, REVERT = 0x26;
static const uint8_t REPLY_BIT = 0x80, ERROR = 0xFF;
static const uint8_t E_LENGTH = 0x01, E_BAD_REQUEST = 0x02, E_UNSUPPORTED = 0x05, E_DENIED = 0x06, E_BUSY = 0x07, E_INTERNAL = 0x08;
static const size_t MAX_CHUNK = 380;        // reply data bytes per frame
static const size_t MAX_SET_DATA = 380;     // CFG_SET JSON
static const size_t MAX_CLI_LINE = 200;
// Console output is cut at this many bytes, then marked as truncated.
static const size_t MAX_CLI_OUT = 2000;
// A reply body is cut at this many bytes. The chunk sequence number is one byte and wraps after 256 chunks.
static const size_t MAX_REPLY = 96 * 1024;
static const size_t CHUNKS_PER_PASS = 4;
static const uint32_t REBOOT_DELAY_MS = 1000;
}  // namespace wire

// What the control service needs from the device; the glue implements it, the native tests fake it.
class CtlEnv {
public:
  // Virtual destructor for the interface.
  virtual ~CtlEnv() {}
  // Run fn on the main loop task and wait. False = the loop did not take it within timeoutMs (fn never runs).
  virtual bool onMain(const std::function<void()>& fn, uint32_t timeoutMs, bool writesFlash) = 0;
  virtual uint32_t nowMs() = 0;                       // main loop task or any task
  // The following run inside onMain:
  virtual std::string statusJson() = 0;               // the one status object (maarse.status, /api/status, STATUS)
  // Local console commands, tried before the Må:rse and repeater CLI; false when the line is not one.
  virtual bool extraCommand(const std::string& /*line*/, std::string& /*reply*/) { return false; }  // maarse.status, maarse.ota status, maarse.portal status
  virtual void meshCommand(const std::string& line, std::string& reply) = 0;  // upstream CLI (the_mesh.handleCommand)
  virtual std::vector<std::string> secretValues() = 0;  // current literal secrets, for masking
  virtual void applied() = 0;                         // settings changed: hot reload
  // Any task:
  virtual void requestReboot(uint32_t delayMs) = 0;   // schedule only
  virtual bool sendFrame(const uint8_t* payload, size_t len) = 0;  // NetTask thread: control frame to the server
};

// Totals of the control traffic, shown in STATUS.
struct CtlCounters {
  uint32_t in = 0, outChunks = 0, errors = 0, denied = 0, preempted = 0, sendFailed = 0;
};

// Answers the server's config, status and CLI frames (0x20..0x26).
class ControlService : public net::CtlHandler {
public:
  // The references must outlive the service.
  ControlService(CtlEnv& env, cfg::ConfigService& cfg, cfg::SerialFront& serial, TrialChange& trial)
      : env_(env), cfg_(cfg), serial_(serial), trial_(trial) {}

  bool onControl(const uint8_t* payload, size_t len) override;
  void pump() override;
  // The tunnel dropped: discard the reply being sent.
  void linkDown() override { pending_ = false; body_.clear(); }

  // The traffic counters.
  const CtlCounters& counters() const { return c_; }
  // JSON object for the "ctl" member of STATUS. Main loop task (reads the trial state).
  std::string countersJson(uint32_t nowMs) const;
  // True while chunks of a reply are still to be sent.
  bool replyPending() const { return pending_; }

private:
  // Outcome of one request: an error code with text, or the reply body.
  struct Out { bool err = false; uint8_t code = 0; std::string text; std::string body; };
  // Marks the request as failed.
  void fail(Out& o, uint8_t code, const std::string& text) { o.err = true; o.code = code; o.text = text; }
  void run(uint8_t sub, const uint8_t* d, size_t dl, Out& o);
  void doSet(const std::string& json, Out& o);
  void doCli(const std::string& line, Out& o);
  void doGet(const std::string& key, Out& o);
  void sendError(uint8_t sub, uint8_t rid, uint8_t code, const std::string& text);
  void startReply(uint8_t sub, uint8_t rid, std::string&& body);
  bool sendChunk();
  // True when server_may_set_radio is on.
  bool radioAllowed() { return cfg_.maarseValue("server_may_set_radio") == "on"; }

  CtlEnv& env_;
  cfg::ConfigService& cfg_;
  cfg::SerialFront& serial_;
  TrialChange& trial_;
  CtlCounters c_;
  bool pending_ = false;
  uint8_t rsub_ = 0, rid_ = 0, rseq_ = 0;
  size_t roff_ = 0;
  std::string body_;
  uint8_t frame_[4 + wire::MAX_CHUNK];
};

}  // namespace ctl
}  // namespace maarse
