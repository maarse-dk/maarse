#pragma once
// Må:rse repeater overlay: what NetTask needs from the config/status/CLI control family (0.3.0).
// Implemented by ctl/ControlService; plain C++ so the native tests can use fakes.
#include <stddef.h>
#include <stdint.h>

namespace maarse {
namespace net {

// Handler of control frames received through the tunnel.
class CtlHandler {
public:
  // Allows deletion through the interface.
  virtual ~CtlHandler() {}
  // NetTask thread: a control frame with subtype 0x20..0x26. payload = subtype + req_id + data. True = handled.
  virtual bool onControl(const uint8_t* payload, size_t len) = 0;
  // NetTask thread, once per pass while the tunnel is up: sends the next chunks of a long reply.
  virtual void pump() = 0;
  // NetTask thread: the tunnel went down; drop any unsent reply.
  virtual void linkDown() = 0;
};

}  // namespace net
}  // namespace maarse
