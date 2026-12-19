#pragma once
// Fixed-size drop-oldest ring buffers and the echo-suppression hash ring used by the
// Må:rse repeater overlay. Header-only and free of Arduino/MeshCore dependencies so the
// same code is unit-tested on the host (test/test_rings.cpp).
//
// Concurrency model: one producer thread and one consumer thread. The producer never
// blocks: when the ring is full it drops the oldest entry (advancing the tail with a CAS).
// The consumer copies an entry and then claims it with a CAS on the tail; if the producer
// dropped that entry meanwhile the CAS fails and the consumer retries with the next one,
// so a torn copy is never returned. (Formally the copy races with a producer that overwrites the slot
// at that moment: the value is discarded by the failed CAS and never used, the same pattern as a seqlock.
// The acquire/release pairs on head and tail order the accesses on Xtensa and x86.)

#include <atomic>
#include <stdint.h>
#include <string.h>

namespace maarse {

static const int RING_MAX_FRAME = 255;

struct RxTapEntry {
  float snr;
  float rssi;
  uint16_t len;
  uint8_t raw[RING_MAX_FRAME];
};  // about 264 bytes

struct InjectEntry {
  uint16_t len;
  uint8_t raw[RING_MAX_FRAME];
};

template <typename T, uint32_t N>
class DropOldestRing {
  static_assert((N & (N - 1)) == 0, "N must be a power of two");
  T _slots[N];
  std::atomic<uint32_t> _head{0};  // next write position (producer only)
  std::atomic<uint32_t> _tail{0};  // next read position (consumer, or producer when dropping)
  std::atomic<uint32_t> _dropped{0};
  std::atomic<uint32_t> _pushed{0};
  std::atomic<uint32_t> _popped{0};

public:
  // Producer side. Never blocks. Returns true if an old entry had to be dropped.
  bool push(const T& item) {
    bool dropped = false;
    uint32_t head = _head.load(std::memory_order_relaxed);
    uint32_t tail = _tail.load(std::memory_order_acquire);
    while (head - tail >= N) {
      if (_tail.compare_exchange_weak(tail, tail + 1, std::memory_order_acq_rel)) {
        _dropped.fetch_add(1, std::memory_order_relaxed);
        dropped = true;
        tail++;
      }
    }
    _slots[head & (N - 1)] = item;
    _head.store(head + 1, std::memory_order_release);
    _pushed.fetch_add(1, std::memory_order_relaxed);
    return dropped;
  }

  // Consumer side. Returns false when empty.
  bool pop(T& out) {
    for (;;) {
      uint32_t tail = _tail.load(std::memory_order_acquire);
      uint32_t head = _head.load(std::memory_order_acquire);
      if (tail == head) return false;
      out = _slots[tail & (N - 1)];
      if (_tail.compare_exchange_strong(tail, tail + 1, std::memory_order_acq_rel)) {
        _popped.fetch_add(1, std::memory_order_relaxed);
        return true;
      }
      // The producer dropped this entry while we copied it; try the next one.
    }
  }

  uint32_t size() const { return _head.load() - _tail.load(); }
  uint32_t dropped() const { return _dropped.load(); }
  uint32_t pushed() const { return _pushed.load(); }
  uint32_t popped() const { return _popped.load(); }
};

typedef DropOldestRing<RxTapEntry, 16> RxTapRing;
typedef DropOldestRing<InjectEntry, 8> InjectRing;
// E1: frames that went on air (observer "tx" packets); snr/rssi are unused (0).
typedef DropOldestRing<RxTapEntry, 8> TxTapRing;

// Remembers packets that were injected from the network. Two jobs, both in the mesh loop thread:
//  1. TX_DONE accounting: an entry is Pending from inject until the dispatcher reports the transmit
//     (sent() / failed()). A Pending entry that never gets a report (the dispatcher dropped the packet
//     before TX) is expired by expirePending() so the server receives a failure instead of waiting.
//  2. Echo suppression: for `ttl` after the inject (Pending or Sent) a frame heard back with the same
//     hash (another repeater relayed it) is not forwarded to the server again (seenRecently()).
// Entries expire by age: an old entry never suppresses anything.
class EchoHashRing {
  static const int N = 16;
  enum : uint8_t { Free = 0, Pending = 1, Sent = 2 };
  struct E { uint64_t h; uint32_t t; uint8_t st; };
  E _e[N];
  uint8_t _next = 0;

public:
  EchoHashRing() { for (int i = 0; i < N; i++) _e[i] = E{0, 0, Free}; }
  static uint64_t fold(const uint8_t* hash8) {
    uint64_t v;
    memcpy(&v, hash8, 8);
    return v;
  }
  void add(uint64_t h, uint32_t nowMs = 0) {
    _e[_next] = E{h, nowMs, Pending};
    _next = (_next + 1) % N;
  }
  // The dispatcher transmitted the packet: Pending -> Sent (kept for suppression). True if it was pending.
  bool sent(uint64_t h, uint32_t nowMs = 0) {
    for (int i = 0; i < N; i++) {
      if (_e[i].st == Pending && _e[i].h == h) { _e[i].st = Sent; _e[i].t = nowMs; return true; }
    }
    return false;
  }
  // The transmit failed: forget the entry. True if it was pending.
  bool failed(uint64_t h) {
    for (int i = 0; i < N; i++) {
      if (_e[i].st == Pending && _e[i].h == h) { _e[i].st = Free; return true; }
    }
    return false;
  }
  bool seenRecently(uint64_t h, uint32_t nowMs, uint32_t ttlMs) const {
    for (int i = 0; i < N; i++) {
      if (_e[i].st != Free && _e[i].h == h && (uint32_t)(nowMs - _e[i].t) < ttlMs) return true;
    }
    return false;
  }
  // Removes Pending entries older than deadlineMs and returns how many (each one needs a failure report).
  int expirePending(uint32_t nowMs, uint32_t deadlineMs) {
    int n = 0;
    for (int i = 0; i < N; i++) {
      if (_e[i].st == Pending && (uint32_t)(nowMs - _e[i].t) >= deadlineMs) { _e[i].st = Free; n++; }
    }
    return n;
  }
  int pending() const {
    int n = 0;
    for (int i = 0; i < N; i++) if (_e[i].st == Pending) n++;
    return n;
  }
  bool empty() const {
    for (int i = 0; i < N; i++) if (_e[i].st != Free) return false;
    return true;
  }
};

}  // namespace maarse
