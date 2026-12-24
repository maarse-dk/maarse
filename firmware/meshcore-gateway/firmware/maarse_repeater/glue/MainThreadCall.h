#pragma once
// Må:rse repeater overlay: run a function on the main Arduino loop task from another task.
// The upstream CLI handler (CommonCLI/MyMesh prefs) and the ConfigService are single-threaded; every
// configuration call therefore executes on the loop task (core 1), including the ones that arrive
// over HTTP in the NetTask (core 0). The loop calls pump() once per pass.

#include <Arduino.h>
#include <esp_task_wdt.h>
#include <atomic>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>

#include "../FlashGate.h"

namespace maarse {
namespace glue {

// Queue of functions other tasks want run on the main loop task.
class MainThreadCall {
public:
  // The function type of a queued job.
  typedef std::function<void()> Fn;

  // Other task: queue `fn`, wait until the loop has run it. False when the loop did not pick it up
  // within timeoutMs (then the job is cancelled and never runs). `writesFlash` marks jobs that save
  // configuration: the loop runs those only in a quiet radio moment (see pump()).
  // Waiting is bounded by timeoutMs while the job is queued. Once the loop has started it the caller
  // must wait for the end (the job holds references into the caller's frame); that is bounded by the
  // job itself (one config save). The wait keeps the task watchdog fed, so callers on a watched task
  // are safe too; the HTTP task is not watched.
  bool run(Fn fn, uint32_t timeoutMs, bool writesFlash = false) {
    auto job = std::make_shared<Job>();
    job->fn = std::move(fn);
    job->flash = writesFlash;
    job->queuedAt = millis();
    push(job);
    const uint32_t started = millis();
    while (job->state.load() != kDone) {
      if (millis() - started > timeoutMs) {
        int expected = kQueued;
        if (job->state.compare_exchange_strong(expected, kCancelled)) return false;
        // Already running: it will finish shortly; keep waiting.
      }
      esp_task_wdt_reset();  // no-op for a task that is not subscribed
      vTaskDelay(pdMS_TO_TICKS(5));
    }
    return true;
  }
  // Any task: fire and forget.
  void post(Fn fn, bool writesFlash = false) {
    auto job = std::make_shared<Job>();
    job->fn = std::move(fn);
    job->flash = writesFlash;
    job->queuedAt = millis();
    push(job);
  }
  // Loop task. Runs at most `max` jobs. Jobs that write flash wait for `radioQuiet` (or their maximum
  // deferral) and are rate limited by the gate; the others run at once. A held job does not block the
  // jobs behind it.
  void pump(bool radioQuiet, int max = 4) {
    for (int i = 0; i < max; i++) {
      std::shared_ptr<Job> job;
      const uint32_t now = millis();
      {
        std::lock_guard<std::mutex> g(_m);
        for (auto it = _q.begin(); it != _q.end(); ++it) {
          if ((*it)->flash && !_gate.mayRun(now, (*it)->queuedAt, radioQuiet)) continue;
          job = *it;
          _q.erase(it);
          break;
        }
      }
      if (!job) return;
      int expected = kQueued;
      if (!job->state.compare_exchange_strong(expected, kRunning)) continue;  // cancelled
      job->fn();
      job->state.store(kDone);
      if (job->flash) _gate.noteRun(millis());
    }
  }

private:
  // States of a job.
  enum { kQueued = 0, kRunning = 1, kDone = 2, kCancelled = 3 };
  // A queued function with its state, flash flag and queue time.
  struct Job { Fn fn; std::atomic<int> state{kQueued}; bool flash = false; uint32_t queuedAt = 0; };
  // Adds a job under the lock; with 16 queued the oldest is discarded.
  void push(std::shared_ptr<Job> j) {
    std::lock_guard<std::mutex> g(_m);
    if (_q.size() >= 16) _q.pop_front();  // never grows without bound (a dropped job is a cancelled wait)
    _q.push_back(std::move(j));
  }
  std::mutex _m;
  maarse::FlashJobGate _gate;
  std::deque<std::shared_ptr<Job>> _q;
};

}  // namespace glue
}  // namespace maarse
