#pragma once
// Må:rse repeater overlay: firmware update glue (stage E2). Connects the Arduino-free OTA core
// (ota/OtaReceiver, ota/OtaValidator) to the device:
//   - tunnel control frames 0x10..0x1F -> OtaReceiver (NetTask thread, core 0); flash writes also run
//     there, so the mesh loop never waits for a download (only for the flash cache stall, see report).
//   - a new image runs ON TRIAL (OtaValidator): it is marked valid only when the host sends KEEP through the
//     tunnel (or `maarse.ota keep` on the console) within MAARSE_OTA_VALIDATE_MIN minutes (default 15) and init
//     finished with the main loop running. No KEEP, REVERT, any reset or a fault: back to the previous firmware.
//   - the release key comes from the generated OtaBuildConfig.h (see platformio_sources.py).

#include <stdint.h>
#include <string>

#include "../MaarseMesh.h"
#include "../net/NetTask.h"

namespace maarse {
namespace glue {

// After the mesh began, before NetTask::begin(): builds receiver + validator and hooks the tunnel.
void otaBegin(MaarseMesh& mesh, net::NetTask& nt);
// End of Glue::begin(): the repeater finished its init. false = the image must not become valid.
void otaInitDone(bool ok);
// NetTask thread, once per pass (tick hook): receiver timers, pending admin commands.
void otaNetTick(uint32_t nowMs);
// Main loop, first thing in every pass (cheap).
void otaLoop(uint32_t nowMs);
// The setting ota.allow_remote changed (off|paired|any). Any task.
void otaSetAllow(const std::string& value);
// Serial command "maarse.ota ..." (argument text after the command). Returns the reply.
std::string otaCommand(const std::string& arg);
// JSON object for maarse.status and /api/status: slot, version, pending verify, key kind, transfer.
std::string otaStatusJson();

}  // namespace glue
}  // namespace maarse
