// Host-side test for RingBuffers.h. Build and run with test/run_tests.py (needs g++/clang).
#include "../RingBuffers.h"
#include <cstdio>
#include <thread>

static int failures = 0;
#define CHECK(c) do { if (!(c)) { printf("FAIL line %d: %s\n", __LINE__, #c); failures++; } } while (0)

static maarse::InjectEntry mk(uint8_t v) {
  maarse::InjectEntry e; e.len = 4; memset(e.raw, v, sizeof e.raw); return e;
}

int main() {
  { // basic order and drop-oldest
    maarse::InjectRing r;
    maarse::InjectEntry o;
    CHECK(!r.pop(o));
    for (int i = 0; i < 8; i++) CHECK(!r.push(mk(i)));
    CHECK(r.size() == 8);
    CHECK(r.push(mk(8)));           // drops 0
    CHECK(r.push(mk(9)));           // drops 1
    CHECK(r.dropped() == 2);
    for (int i = 2; i <= 9; i++) { CHECK(r.pop(o)); CHECK(o.raw[0] == i); }
    CHECK(!r.pop(o));
  }
  { // rx tap with 16 entries and counters
    maarse::RxTapRing r;
    maarse::RxTapEntry e; memset(&e, 0, sizeof e);
    for (int i = 0; i < 40; i++) { e.len = 1; e.raw[0] = i; e.snr = i; r.push(e); }
    CHECK(r.size() == 16);
    CHECK(r.dropped() == 24);
    CHECK(r.pushed() == 40);
    maarse::RxTapEntry o;
    CHECK(r.pop(o)); CHECK(o.raw[0] == 24); CHECK(o.snr == 24.0f);
    CHECK(r.popped() == 1);
  }
  { // echo ring: pending -> sent, suppression window, expiry
    maarse::EchoHashRing h;
    uint8_t a[8] = {1,2,3,4,5,6,7,8};
    uint64_t k = maarse::EchoHashRing::fold(a);
    CHECK(h.empty());
    CHECK(!h.seenRecently(k, 0, 1000));
    h.add(k, 100);
    CHECK(h.pending() == 1);
    CHECK(h.seenRecently(k, 500, 10000));      // heard back while pending: suppressed
    CHECK(h.sent(k, 600));                       // TX done: TX_DONE(ok) is due, entry stays for suppression
    CHECK(!h.sent(k, 601));                      // only once
    CHECK(h.pending() == 0);
    CHECK(h.seenRecently(k, 5000, 10000));      // relayed copy 4 s later: still suppressed
    CHECK(!h.seenRecently(k, 20000, 10000));    // stale hash expires by age
    // two injects with the same hash give two TX_DONE, not one TX_DONE and a stale entry
    h.add(k, 1000); h.add(k, 1001);
    CHECK(h.sent(k, 1100)); CHECK(h.sent(k, 1101)); CHECK(!h.sent(k, 1102));
    // dropped before TX: never reported, so it expires and yields a failure count
    maarse::EchoHashRing d;
    d.add(11, 0); d.add(12, 3000);
    CHECK(d.expirePending(4000, 5000) == 0);
    CHECK(d.expirePending(5500, 5000) == 1);     // only the first is past the deadline
    CHECK(d.pending() == 1);
    CHECK(d.expirePending(9000, 5000) == 1);
    CHECK(d.pending() == 0);
    CHECK(!d.failed(11));
    d.add(13, 0);
    CHECK(d.failed(13)); CHECK(!d.failed(13));
    // the ring wraps: the oldest entries are overwritten
    maarse::EchoHashRing w;
    for (uint64_t i = 1; i <= 40; i++) w.add(i, 0);
    CHECK(!w.seenRecently(1, 1, 1000)); CHECK(w.seenRecently(40, 1, 1000));
  }
  { // producer faster than consumer: entries stay intact and in order
    maarse::InjectRing r;
    const int total = 200000;
    std::thread prod([&] {
      for (int i = 0; i < total; i++) {
        maarse::InjectEntry e; e.len = 4;
        uint32_t v = i; memcpy(e.raw, &v, 4);
        memset(e.raw + 4, (uint8_t)i, 200);   // payload pattern to detect torn copies
        r.push(e);
      }
    });
    int last = -1; int got = 0;
    for (;;) {
      maarse::InjectEntry o;
      if (r.pop(o)) {
        uint32_t v; memcpy(&v, o.raw, 4);
        CHECK((int)v > last); last = v; got++;
        for (int k = 4; k < 204; k++) if (o.raw[k] != (uint8_t)v) { CHECK(false); break; }
      } else if (last == total - 1) break;
      else if (r.pushed() == (uint32_t)total && r.size() == 0) break;
    }
    prod.join();
    CHECK((uint32_t)got + r.dropped() == (uint32_t)total);
  }
  printf(failures ? "FAILED (%d)\n" : "ALL OK\n", failures);
  return failures ? 1 : 0;
}
