#pragma once
// Må:rse repeater overlay: device glue. Wires the Arduino-free libraries (config/, net/, observer/)
// into the upstream repeater firmware. main.cpp calls only these functions.

#include <Arduino.h>

#include "../MaarseMesh.h"

#ifdef DISPLAY_CLASS
#include <helpers/ui/DisplayDriver.h>
#endif

namespace maarse {
namespace glue {

// First thing in setup(): if this boot is the trial of a freshly installed image, arms a timer that restarts the
// radio (the bootloader then boots the previous firmware) even if setup() or loop() hangs. See OtaGlue.cpp.
void armTrialBackstop();

// After MaarseMesh::begin(): loads /maarse.json, starts NetTask (core 0) with the setup portal, the
// settings API and the MQTT observer. Without Wi-Fi settings the board stays a plain repeater.
void begin(MaarseMesh& mesh);

// Serial console hook. Returns true when the line was ours (maarse.* and observer-style
// "set/get <maarse key>") and the reply was printed; false = pass it to the upstream CLI.
bool serialLine(const char* line);

// First thing in every loop() pass: runs queued configuration jobs, deferred reboot, telemetry.
void loopTick();

// Battery voltage in mV, read by the main loop every 30 s (the ADC read toggles a pin and waits 10 ms,
// so only one task may do it). Safe from any task; 0 until the first loop pass.
uint32_t cachedBatteryMv();

#ifdef DISPLAY_CLASS
// While the setup portal is open the display shows the Wi-Fi name and the setup code instead of the
// upstream screen. Returns true when it drew (the caller then skips the upstream UI this pass).
bool drawSetupScreen(DisplayDriver& display);
#endif

}  // namespace glue
}  // namespace maarse
