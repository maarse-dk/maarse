#include "NetTask.h"

#include <WiFi.h>
#include <esp_random.h>
#include <esp_sntp.h>
#include <esp_task_wdt.h>
#include <memory>
#include <new>
#include <time.h>

namespace maarse {
namespace net {

static const uint32_t kClockValid = 1700000000;  // anything later than Nov 2023 counts as a real time
static const uint32_t kWifiConnectTimeoutMs = 20000;
static const uint32_t kStableSessionMs = 30000;  // a session shorter than this does not reset the backoff

// The single network task object.
NetTask& NetTask::instance() {
  static NetTask t;
  return t;
}

// Takes the first settings and creates the task on core 0.
bool NetTask::begin(MaarseMesh& mesh, const NetSettings* initial) {
  if (_mesh) return false;
  _mesh = &mesh;
  _lock = xSemaphoreCreateMutex();
  if (initial) _s = *initial;
  else _s.clear();  // no settings yet: Wi-Fi stays off, the board is a plain repeater
  _link.begin(&_s);
  _shim.setPolicy((RadioPolicy)(_s.radioPolicy <= 2 ? _s.radioPolicy : 0));
  _txOkSeen = mesh.txDoneOk();
  _txFailSeen = mesh.txDoneFail();
  BaseType_t ok = xTaskCreatePinnedToCore(taskMain, "maarse-net", MAARSE_NET_STACK_BYTES, this, 1, nullptr, 0);
  return ok == pdPASS;
}

// Hands new settings to the task, which applies them on a later pass.
void NetTask::applySettings(const NetSettings& s) {
  if (!_lock) return;
  xSemaphoreTake(_lock, portMAX_DELAY);
  _pending = s;
  _hasPending.store(true);
  xSemaphoreGive(_lock);
}

// A copy of the status, read without a lock.
NetStatus NetTask::status() const { return _st; }

// Entry of the network task.
void NetTask::taskMain(void* self) { static_cast<NetTask*>(self)->run(); }

// The task loop: settings, Wi-Fi, clock, tunnel, data and the tick hook, feeding the watchdog between
// them.
void NetTask::run() {
  esp_task_wdt_add(nullptr);  // no-op error if the TWDT is not initialised
  for (;;) {
    esp_task_wdt_reset();
    const uint32_t now = millis();
    applyPending();
    wifiTick(now);
    clockTick();
    tunnelTick(now);
    esp_task_wdt_reset();  // G: feed between the stages; each of them is bounded well below the 5 s limit
    pump();
    esp_task_wdt_reset();
    if (_tick) _tick(now, _tickCtx);  // portal DNS, MQTT publisher, OTA receiver (the web server has its own task)
    esp_task_wdt_reset();
    _st.uptimeS = now / 1000;
    _st.stackFreeMin = uxTaskGetStackHighWaterMark(nullptr) * sizeof(StackType_t);
    vTaskDelay(_tunnelUp.load() ? 1 + pdMS_TO_TICKS(3) : pdMS_TO_TICKS(40));  // at least one tick
  }
}

// Applies waiting settings unless a TLS worker is running: ends the session and resets the retries.
void NetTask::applyPending() {
  if (!_hasPending.load() || _link.busy()) return;  // never change settings under the TLS worker
  xSemaphoreTake(_lock, portMAX_DELAY);
  _s = _pending;
  _hasPending.store(false);
  xSemaphoreGive(_lock);
  const uint32_t now = millis();
  if (_tunnelUp.load()) endSession(now, "settings changed");
  _shim.setPolicy((RadioPolicy)(_s.radioPolicy <= 2 ? _s.radioPolicy : 0));
  _pairingGaveUp = false;
  _tunnelNextAt = now;
  _tunnelBackoff.reset();
  _wifiBackoff.reset();
  _wifiNextAt = now;
  if (_wifiInited) {  // new credentials: restart the join
    WiFi.disconnect(false, false);
    _wifiOnline.store(false);
    _st.wifi = WifiState::Backoff;
  }
}

// ---------------------------------------------------------------------------------- Wi-Fi

// Starts a Wi-Fi join, keeping the access point when the portal is open.
void NetTask::startWifi(uint32_t now) {
  if (!_wifiInited) {
    WiFi.persistent(false);
    WiFi.setAutoReconnect(false);
    _wifiInited = true;
  }
  WiFi.mode(_apActive.load() ? WIFI_AP_STA : WIFI_STA);
  WiFi.setHostname(_s.hostName());
  WiFi.setSleep(false);
  WiFi.disconnect(false, false);
  WiFi.begin(_s.ssid, _s.password[0] ? _s.password : nullptr);
  _wifiStarted = now;
  _st.wifi = WifiState::Connecting;
  _st.wifiAttempts++;
}

// Runs the Wi-Fi state machine: join, detect loss and retry with a growing delay.
void NetTask::wifiTick(uint32_t now) {
  if (!_s.wifiConfigured()) {
    if (_wifiInited && _st.wifi != WifiState::Unconfigured) {
      WiFi.disconnect(false, false);
      WiFi.mode(_apActive.load() ? WIFI_AP : WIFI_OFF);
    }
    _st.wifi = WifiState::Unconfigured;
    _wifiOnline.store(false);
    return;
  }
  const bool linked = WiFi.status() == WL_CONNECTED && WiFi.localIP() != IPAddress(0, 0, 0, 0);
  switch (_st.wifi) {
    case WifiState::Unconfigured:
      startWifi(now);
      break;
    case WifiState::Connecting:
      if (linked) {
        _st.wifi = WifiState::Online;
        _wifiOnline.store(true);
        _wifiBackoff.reset();
        Serial.printf("[net] Wi-Fi up, IP %s\n", WiFi.localIP().toString().c_str());
      } else if (now - _wifiStarted > kWifiConnectTimeoutMs) {
        WiFi.disconnect(false, false);
        _wifiNextAt = now + _wifiBackoff.next(esp_random());
        _st.wifi = WifiState::Backoff;
      }
      break;
    case WifiState::Online:
      if (!linked) {
        _wifiOnline.store(false);
        Serial.println("[net] Wi-Fi lost");
        _wifiNextAt = now + 1000;  // first retry is quick
        _st.wifi = WifiState::Backoff;
      }
      break;
    case WifiState::Backoff:
      if ((int32_t)(now - _wifiNextAt) >= 0) startWifi(now);
      break;
  }
}

// Starts SNTP once online and marks the clock valid after a completed exchange.
void NetTask::clockTick() {
  if (_wifiOnline.load() && !_sntpStarted) {
    configTime(0, 0, _s.ntpServer());
    _sntpStarted = true;
  }
  if (!_clockSynced.load()) {
    time_t t = time(nullptr);
    // The repeater firmware sets its own start-up time, so "time() looks recent" is not proof of a
    // real clock. Only a completed SNTP exchange counts (found on the first hardware boot, 2026-12-19:
    // clock_synced was true with Wi-Fi off and the date 2026-03-01).
    if (_sntpStarted && sntp_get_sync_status() == SNTP_SYNC_STATUS_COMPLETED && t >= (time_t)kClockValid) {
      _clockSynced.store(true);
      _revalidate = true;  // a tunnel opened without dates gets its certificate dates checked now
      _st.lastClockSyncS = (uint32_t)t;
      Serial.println("[net] clock synced");
    }
  }
  _st.clockSynced = _clockSynced.load();
}

// ---------------------------------------------------------------------------------- tunnel

// Closes the tunnel and schedules the next attempt.
void NetTask::endSession(uint32_t now, const char* why) {
  Serial.printf("[net] tunnel session ended: %s\n", why);
  _link.close();
  setTunnelUp(false);
  _revalidate = false;
  const bool stable = now - _sessionStarted >= kStableSessionMs;
  if (stable) _tunnelBackoff.reset();
  _tunnelNextAt = now + _tunnelBackoff.next(esp_random());
  _st.tunnel = TunnelState::Backoff;
}

// Runs the tunnel state machine: checks certificate dates once the clock is valid, takes over finished
// connects and pairings and starts new attempts.
void NetTask::tunnelTick(uint32_t now) {
  if (!_s.tunnelConfigured() || _pairingGaveUp) {
    if (_tunnelUp.load()) { _link.close(); setTunnelUp(false); }
    _st.tunnel = _pairingGaveUp ? TunnelState::Backoff : TunnelState::Off;
    return;
  }
  if (!_wifiOnline.load()) {
    if (_tunnelUp.load()) endSession(now, "Wi-Fi down");
    if (!_link.busy() && _st.tunnel != TunnelState::Connecting && _st.tunnel != TunnelState::Pairing)
      _st.tunnel = TunnelState::WaitWifi;
    // A worker that is already running finishes by itself (its sockets fail fast).
  }

  if (_revalidate && _tunnelUp.load()) {
    _revalidate = false;
    if (!_link.tlsDatesChecked()) {
      if (_link.revalidateDates()) { _st.tlsDatesChecked = true; Serial.println("[net] tunnel certificate dates checked after clock sync"); }
      else { endSession(now, "certificate dates invalid after clock sync"); return; }
    }
  }
  const TunnelLink::Result r = _link.poll();
  if (r == TunnelLink::Result::Connected) {
    _shim.reset();
    _txOkSeen = _mesh->txDoneOk();
    _txFailSeen = _mesh->txDoneFail();
    _sessionStarted = now;
    setTunnelUp(true);
    _st.tunnel = TunnelState::Up;
    _st.problem = TunnelProblem::None;
    _st.tlsDatesChecked = _link.tlsDatesChecked();
    _st.tunnelSessions++;
    Serial.printf("[net] tunnel up (certificate dates %s)\n", _st.tlsDatesChecked ? "checked" : "NOT checked: clock unsynced");
    return;
  }
  if (r == TunnelLink::Result::Failed) {
    _st.problem = _link.problem();
    if (_s.pairing() && (_st.problem == TunnelProblem::PairingRefused || _st.problem == TunnelProblem::WrongServer)) {
      _pairingGaveUp = true;  // a refused code cannot work later; wait for new settings
      return;
    }
    _tunnelNextAt = now + _tunnelBackoff.next(esp_random());
    _st.tunnel = TunnelState::Backoff;
    return;
  }
  if (r == TunnelLink::Result::Paired) {
    // G: the 3.3 KB buffer lives on the heap and only for this branch (it used to sit on every pass's stack).
    std::unique_ptr<char[]> pem(new (std::nothrow) char[3300]);
    if (pem && pemFromBody(_link.pairedAuthority(), pem.get(), 3300) && strlen(_link.pairedToken()) < sizeof(_s.token) &&
        strlen(pem.get()) < sizeof(_s.ca)) {
      strcpy(_s.token, _link.pairedToken());
      strcpy(_s.ca, pem.get());
      if (_paired) _paired(_s.token, _s.ca, _pairedCtx);  // config layer persists it
      Serial.println("[net] pairing complete");
      _tunnelNextAt = now;
      _tunnelBackoff.reset();
      _st.tunnel = TunnelState::Backoff;
    } else {
      _pairingGaveUp = true;
    }
    return;
  }

  if (_tunnelUp.load()) {
    if (!_link.up()) endSession(now, "connection closed");
    return;
  }
  if (_wifiOnline.load() && !_link.busy() && (int32_t)(now - _tunnelNextAt) >= 0) {
    // No wait for SNTP: dates are checked only when the clock is already valid.
    if (_link.start(_clockSynced.load())) {
      _st.tunnel = _s.pairing() ? TunnelState::Pairing : TunnelState::Connecting;
      _st.tunnelAttempts++;
    } else {
      _tunnelNextAt = now + 5000;
    }
  }
}

// ---------------------------------------------------------------------------------- data

// Moves data: received and sent frames to the observer and server, server bytes into the shim (at most
// 1024 per pass), control replies and TX_DONE.
void NetTask::pump() {
  // 1. RX tap: always drained, so the ring never stays full while the tunnel is down.
  RxTapEntry e;
  for (int n = 0; n < 16 && _mesh->rxTap().pop(e); n++) {
    if (_obs) _obs(e, _obsCtx);
    if (_tunnelUp.load()) {
      if (_shim.sendRx(e.snr, e.rssi, e.raw, e.len)) _st.rxToServer++;
    } else {
      _st.rxDroppedOffline++;
    }
  }
  if (_txObs) {  // E1: packets that went on air, for the observer
    for (int n = 0; n < 8 && _mesh->txTap().pop(e); n++) _txObs(e, _txObsCtx);
  } else {
    for (int n = 0; n < 8 && _mesh->txTap().pop(e); n++) {}
  }
  _st.rxDroppedTap = _mesh->rxTap().dropped();
  _st.injectDropped = _mesh->injectDropped();
  if (!_tunnelUp.load()) return;

  // 2. Server -> radio: bounded per pass so a flood cannot starve everything else.
  int budget = 1024;
  while (budget > 0) {
    int n = _link.read(_rd, budget < (int)sizeof(_rd) ? budget : sizeof(_rd));
    if (n <= 0) break;
    _shim.feed(_rd, n);
    budget -= n;
  }
  const ShimCounters& c = _shim.counters();
  _st.injectBusy = c.dataBusy;
  _st.ctrlFrames = c.ctrlIn;
  _st.ctrlOut = c.ctrlOut;
  _st.ctrlErr = c.ctrlErr;
  _st.framesIn = c.framesIn;
  _st.framesOut = c.framesOut;
  _st.tunnelSinceS = _tunnelUp.load() ? _sessionStarted / 1000 : 0;
  if (_ctl && _tunnelUp.load()) _ctl->pump();
  _st.badFrames = c.badFrames;

  // 3. TX_DONE for injected packets that went on air (or failed).
  uint32_t ok = _mesh->txDoneOk(), fail = _mesh->txDoneFail();
  while (_txOkSeen != ok && _tunnelUp.load()) { _txOkSeen++; _shim.sendTxDone(true); _st.txDoneSent++; }
  while (_txFailSeen != fail && _tunnelUp.load()) { _txFailSeen++; _shim.sendTxDone(false); _st.txDoneSent++; }
}

// ---------------------------------------------------------------------------------- shim callbacks

// Records the tunnel state and tells the control and update handlers.
void NetTask::setTunnelUp(bool up) {
  _tunnelUp.store(up);
  if (!up && _ctl) _ctl->linkDown();
  if (_otaLink) _otaLink(up, _otaCtx);
}

// Sends a control frame when the tunnel is up.
bool NetTask::sendControl(const uint8_t* payload, size_t len) {
  return _tunnelUp.load() && _shim.sendControl(payload, len);
}

// Passes an update frame to the update hook.
bool NetTask::onOtaControl(const uint8_t* payload, size_t len) {
  if (!_otaMsg) return false;
  return _otaMsg(payload, len, _otaCtx);
}

// Passes a control frame to the control handler.
bool NetTask::onCtlControl(const uint8_t* payload, size_t len) {
  return _ctl && _ctl->onControl(payload, len);
}

// Queues a server packet for transmission.
bool NetTask::injectPacket(const uint8_t* raw, uint16_t len) {
  if (_mesh->injectFull()) return false;
  _mesh->injectRaw(raw, len);
  _st.injectAccepted++;
  return true;
}

// Writes the 24 byte status reply: states, clock flags and five counters.
size_t NetTask::controlStatus(uint8_t* out, size_t cap) {
  if (cap < 24) return 0;
  out[0] = 1;  // status layout version
  out[1] = (uint8_t)_st.wifi;
  out[2] = (uint8_t)_st.tunnel;
  out[3] = (_st.clockSynced ? 1 : 0) | (_st.tlsDatesChecked ? 2 : 0);
  const uint32_t v[5] = {(uint32_t)(millis() / 1000), _st.rxToServer, _st.rxDroppedOffline, _st.injectAccepted, _st.injectBusy};
  memcpy(out + 4, v, sizeof(v));  // little endian on ESP32
  return 24;
}

// Prints a network message.
void NetTask::log(const char* msg) { Serial.printf("[net] %s\n", msg); }

// Writes a KISS frame to the tunnel.
bool NetTask::writeFrame(const uint8_t* data, size_t len) { return _link.write(data, len); }

}  // namespace net
}  // namespace maarse
