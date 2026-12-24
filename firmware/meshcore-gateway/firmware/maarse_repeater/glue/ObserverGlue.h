#pragma once
// Må:rse repeater overlay: device glue of the MQTT observer publisher (stage C library).
// Everything here runs in the NetTask thread (core 0): the tick hook, the RX/TX tap observers and
// the publisher itself. Other tasks only call requestReconfigure() and snapshot().

#include <Arduino.h>
#include <atomic>
#include <memory>
#include <mutex>

#include "../MaarseMesh.h"
#include "../net/NetTask.h"
#include "../observer/Publisher.h"

namespace maarse {
namespace glue {

// Heap needed to even try a TLS connect (mbedTLS needs two 16 KB record buffers plus the handshake).
constexpr uint32_t kMinHeapForTls = 56 * 1024;
// Largest free block needed for a plain broker connection.
constexpr uint32_t kMinHeapForPlain = 12 * 1024;

// Observer figures for status and telemetry.
struct ObserverSnapshot {
  bool active = false;          // a publisher exists (at least one broker slot is configured)
  uint8_t slotState[obs::kMaxSlots] = {0, 0, 0, 0};  // obs::SlotState
  uint32_t published = 0, dropped = 0, failures = 0, queued = 0, skippedUnsynced = 0;
  // per slot (0.3.0 STATUS): counters and the uptime second of the last publish (0 = never)
  uint32_t slotConnects[obs::kMaxSlots] = {0, 0, 0, 0}, slotFailures[obs::kMaxSlots] = {0, 0, 0, 0};
  uint32_t slotPublished[obs::kMaxSlots] = {0, 0, 0, 0}, slotDropped[obs::kMaxSlots] = {0, 0, 0, 0};
  uint32_t slotQueued[obs::kMaxSlots] = {0, 0, 0, 0}, slotLastPublishS[obs::kMaxSlots] = {0, 0, 0, 0};
};

// Connects the publisher library to the device: keys, clock, random numbers, transports and status.
class ObserverGlue : public obs::Signer,
                     public obs::ClockSource,
                     public obs::RandomSource,
                     public obs::TransportFactory,
                     public obs::StatusSource {
public:
  static ObserverGlue& instance();

  // Registers the tap observers on `net` and applies `initial`. Call before NetTask::begin().
  void begin(MaarseMesh& mesh, net::NetTask& net, const obs::ObserverConfig& initial);
  // Any task. The NetTask thread applies it on its next pass (drops all broker connections).
  void requestReconfigure(const obs::ObserverConfig& c);
  // NetTask thread, once per pass.
  void tick(uint32_t nowMs);
  ObserverSnapshot snapshot() const;
  // Last failure of a broker slot (stage, code, detail), refreshed once a second by tick(). Never null for i < kMaxSlots.
  const obs::SlotDiag& slotDiag(int i) const { return _diag[i]; }

  // The node's public key.
  // obs::Signer
  const uint8_t* publicKey() const override { return _mesh->self_id.pub_key; }
  void sign(uint8_t out[64], const uint8_t* msg, size_t len) override;
  bool verify(const uint8_t sig[64], const uint8_t* msg, size_t len) override;
  // True when the clock is set from NTP.
  // obs::ClockSource
  bool synced() const override { return _net->clockSynced(); }
  uint32_t unixSeconds() const override;
  uint32_t microsOfSecond() const override;
  // obs::RandomSource
  uint32_t next32() override;
  // obs::TransportFactory
  std::unique_ptr<obs::Transport> createStream() override;
  // obs::StatusSource
  void fill(obs::StatusInfo& out) override;

private:
  ObserverGlue() = default;
  static void logLine(void* ctx, const char* line);
  static void onRx(const RxTapEntry& e, void* self);
  static void onTx(const RxTapEntry& e, void* self);
  void applyPending();

  MaarseMesh* _mesh = nullptr;
  net::NetTask* _net = nullptr;
  std::unique_ptr<obs::PacketDecoder> _decoder;
  std::unique_ptr<obs::ObserverPublisher> _pub;
  std::mutex _lock;
  obs::ObserverConfig _pending;
  std::atomic<bool> _hasPending{false};
  // snapshot, written by the NetTask thread
  mutable ObserverSnapshot _snap;
  obs::SlotDiag _diag[obs::kMaxSlots];
  uint32_t _lastSnapMs = 0;
  uint32_t _prevPublished[obs::kMaxSlots] = {0, 0, 0, 0}, _lastPublishS[obs::kMaxSlots] = {0, 0, 0, 0};
};

bool anySlotEnabled(const obs::ObserverConfig& c);

}  // namespace glue
}  // namespace maarse
