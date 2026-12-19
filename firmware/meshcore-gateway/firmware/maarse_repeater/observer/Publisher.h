// Broker slot state machine + publisher. Never blocks: all work happens in tick(nowMs), which the NetTask
// calls every few ms. Mesh-side callers (onPacket) only build JSON and push to bounded queues.
#pragma once
#include <deque>
#include <memory>
#include <string>
#include <vector>
#include "Interfaces.h"
#include "Messages.h"
#include "Mqtt.h"
#include "ObserverConfig.h"
#include "Url.h"
#include "WebSocket.h"

namespace maarse {
namespace obs {

// Creates the raw byte stream (TCP, or TCP+TLS when open(..., tls=true) is called). One per connect attempt.
class TransportFactory {
public:
  virtual ~TransportFactory() {}
  virtual std::unique_ptr<Transport> createStream() = 0;
};

// Supplies the dynamic parts of the status message.
class StatusSource {
public:
  virtual ~StatusSource() {}
  virtual void fill(StatusInfo& out) = 0;
};

struct QueueLimits { size_t maxMessages = 32; size_t maxBytes = 24 * 1024; };

enum class SlotState : uint8_t { Disabled, WaitingClock, Backoff, Opening, Handshake, Connected };

struct SlotStats {
  uint32_t connects = 0, failures = 0, published = 0, dropped = 0, acked = 0, retransmits = 0;
  size_t queued = 0, queuedBytes = 0;
};

struct PublisherDeps {
  Signer* signer = nullptr;
  ClockSource* clock = nullptr;
  RandomSource* rng = nullptr;
  TransportFactory* factory = nullptr;
  PacketDecoder* decoder = nullptr;
  StatusSource* status = nullptr;  // optional
};

class ObserverPublisher {
public:
  ObserverPublisher(const ObserverConfig& cfg, const PublisherDeps& deps, const QueueLimits& lim = QueueLimits());
  ~ObserverPublisher();

  void reconfigure(const ObserverConfig& cfg);  // drops all connections and queues
  void tick(uint32_t nowMs);

  // Mesh side (cheap, non-blocking). raw is the on-air frame; snr/rssi/score only used for rx.
  void onPacket(bool isTx, const uint8_t* raw, size_t len, float snr, int rssi, float score);
  void publishNeighbors(const std::vector<NeighborEntry>&, const std::string& selfScopes = std::string(),
                        const std::string& selfDefaultScope = std::string());

  SlotState slotState(int i) const;
  SlotStats slotStats(int i) const;
  std::string slotTopic(int i, const char* type) const;  // for diagnostics / tests
  uint32_t skippedUnsynced() const { return skippedUnsynced_; }
  // True when at least one slot has a connection up or being set up (the only slots that take live data).
  bool anyLive() const;

private:
  struct Msg {
    std::string topic;
    std::shared_ptr<const std::string> payload;
    uint8_t qos;
    bool retain;
  };
  struct Slot;
  void setupSlots();
  void tickSlot(Slot&, uint32_t nowMs);
  void startConnect(Slot&, uint32_t nowMs);
  void fail(Slot&, uint32_t nowMs, bool charge = true);
  void enqueue(Slot&, Msg m, bool front = false);
  void fanOut(const char* type, const std::string& json, uint8_t qos, bool retainIfAllowed, int payloadType, bool onlyConnected);
  void trySend(Slot&, uint32_t nowMs);
  Stamp now() const;
  Origin origin() const;
  std::string buildStatus(bool online);
  std::string iataFor(const Slot&) const;

  ObserverConfig cfg_;
  PublisherDeps d_;
  QueueLimits lim_;
  std::vector<std::unique_ptr<Slot>> slots_;
  uint32_t nextStatusMs_ = 0;
  bool statusArmed_ = false;
  uint32_t skippedUnsynced_ = 0;
};

}  // namespace obs
}  // namespace maarse
