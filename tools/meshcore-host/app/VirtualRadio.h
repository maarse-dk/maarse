#pragma once
// A mesh::Radio implementation backed by KissHub instead of a physical LoRa chip.
#include <Dispatcher.h>
#include <deque>
#include <vector>
#include "KissHub.h"

// The radio MeshCore sees for one virtual node; packets go through the shared KissHub.
class VirtualRadio : public mesh::Radio {
  friend class KissHub;
  KissHub& _hub;
  // One heard packet waiting for MeshCore, with its signal readings and arrival time.
  struct RxItem { std::vector<uint8_t> data; float snr, rssi; bool has_meta; unsigned long at; };
  std::deque<RxItem> _rxq;
  bool _sending = false, _send_done = false;
  uint32_t _seq = 0;
  float _last_snr = 0, _last_rssi = 0;

  // called by hub
  void deliver(const uint8_t* data, size_t len, unsigned long now, bool has_meta, float snr, float rssi);
  void setMetaForLast(float snr, float rssi);
  // Marks the latest transmission as done.
  void txFinished(uint32_t seq) { if (seq == _seq) _send_done = true; }

public:
  // A virtual radio on the given hub.
  explicit VirtualRadio(KissHub& hub) : _hub(hub) {}

  int recvRaw(uint8_t* bytes, int sz) override;
  uint32_t getEstAirtimeFor(int len_bytes) override;
  float packetScore(float snr, int packet_len) override;
  bool startSendRaw(const uint8_t* bytes, int len) override;
  // True when the latest transmission is done.
  bool isSendComplete() override { return _send_done; }
  // Clears the sending state.
  void onSendFinished() override { _sending = false; _send_done = false; }
  // True when nothing is being sent.
  bool isInRecvMode() const override { return !_sending; }
  // RSSI of the last packet handed to MeshCore.
  float getLastRSSI() const override { return _last_rssi; }
  // SNR of the last packet handed to MeshCore.
  float getLastSNR() const override { return _last_snr; }
};
