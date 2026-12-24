#pragma once
// Må:rse repeater overlay: setup portal and LAN configuration API. Runs inside the NetTask thread
// (core 0), driven by the NetTask tick hook.
//
// Portal: Wi-Fi access point "maarse-gate" (open, 192.168.4.1), captive DNS, one page for Wi-Fi,
// pairing code, MQTT basics and the API PIN, protected by a six-digit setup code shown on the display
// (and on serial). It opens (a) at boot when no Wi-Fi is configured (portal.autostart), (b) after five
// quick clicks on the user button, (c) with `maarse.portal open` on USB serial. It closes after 10
// idle minutes (30 at most).
// LAN: whenever Wi-Fi is online, port 80 serves /api/* (HttpApi, PIN protected); nothing else. The API is
// never served on the setup Wi-Fi (403), and `api.enabled off` switches it off entirely. The PIN is sent in
// clear text over plain HTTP: use it only on a network you trust.
//
// Threads (stage G): the NetTask tick opens/closes the portal and starts/stops the web server; the web
// server itself (WebServer::handleClient and the handlers) runs in its own task "maarse-http" on core 0.
// A client that opens port 80 and then stalls can therefore block only that task, never the tunnel, the
// MQTT publisher or the firmware update, and the task watchdog on NetTask is not at risk. The two tasks
// share one mutex; NetTask only try-locks it, so it never waits for a slow client.

#include <Arduino.h>
#include <DNSServer.h>
#include <WebServer.h>
#include <WiFi.h>
#include <atomic>
#include <freertos/FreeRTOS.h>
#include <freertos/semphr.h>
#include <freertos/task.h>

#include "../net/NetTask.h"
#include "PortalLogic.h"

namespace maarse {
namespace glue {

// The setup access point and the web server of the repeater.
class Portal {
public:
  static Portal& instance();
  void begin(net::NetTask& net, bool openAtBoot);
  void tick(uint32_t nowMs);          // NetTask thread
  // Asks the network task to open the portal.
  void requestOpen() { _reqOpen.store(true); }    // any task
  // Asks the network task to close the portal.
  void requestClose() { _reqClose.store(true); }  // any task
  // True while the setup access point is open.
  bool active() const { return _active.load(); }
  // The setup code shown while the portal is open.
  const char* code() const { return _codeText; }  // 6 digits, valid while active()

private:
  Portal() = default;
  void open(uint32_t nowMs, const char* why);
  void close(const char* why);
  void routes();
  bool fromPortal();
  void save();
  void api();
  void scan();
  void networks();
  static void httpTaskMain(void* self);
  void httpLoop();
  bool startHttpTask();

  net::NetTask* _net = nullptr;
  WebServer _http{80};
  DNSServer _dns;
  SetupCode _code;
  PortalWindow _win;
  ClickPattern _clicks;
  std::atomic<bool> _active{false}, _reqOpen{false}, _reqClose{false};
  std::atomic<bool> _serverOn{false};
  bool _bootOpen = false, _routesDone = false;
  SemaphoreHandle_t _httpLock = nullptr;  // held by the HTTP task while it serves, try-locked by NetTask for begin/stop
  TaskHandle_t _httpTask = nullptr;
  char _codeText[8] = {0};
  uint32_t _lastPost = 0;
  bool _posted = false;
};

}  // namespace glue
}  // namespace maarse
