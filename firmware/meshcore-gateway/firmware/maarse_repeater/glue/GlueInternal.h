#pragma once
// Må:rse repeater overlay: calls between the glue parts (config core <-> setup portal). Both functions
// are safe to call from any task: the work is marshalled to the main loop task.

#include <string>
#include <vector>

#include "../FlashGate.h"
#include "../config/ConfigService.h"
#include "../config/Frontends.h"

namespace maarse {
namespace glue {

// Result of applying settings: ok and a message.
struct ApplyOutcome {
  bool ok = false;
  std::string message;  // "OK" or "<key>: <reason>"
};

// Applies a batch atomically (validation, /maarse.json, upstream CLI) and hot-reloads Wi-Fi, tunnel and MQTT.
ApplyOutcome applyChanges(const std::vector<cfg::Change>& changes);
// The HttpApi of the config layer (PIN auth lives there). 503 when the main loop is too busy.
cfg::HttpResponse handleHttp(const cfg::HttpRequest& req);

}  // namespace glue
}  // namespace maarse
