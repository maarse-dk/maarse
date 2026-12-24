// Device-side adapter from upstream mesh::Packet to PacketView. Compiled only in the firmware build
// (needs the pinned MeshCore sources); the native tests use a stub decoder instead.
// UNVERIFIED: not compiled yet - stage D (device glue) must build it against MESHCORE_REVISION.
#pragma once
#ifdef MAARSE_HAVE_MESHCORE
#include <Packet.h>
#include "Messages.h"

namespace maarse {
namespace obs {

// PacketDecoder built on the upstream mesh packet.
class MeshPacketDecoder : public PacketDecoder {
public:
  // Decodes a raw frame into type, route, hash, path and advert key.
  bool decode(const uint8_t* raw, size_t len, PacketView& out) override {
    mesh::Packet p;
    if (len > 255 || !p.readFrom(raw, uint8_t(len))) return false;
    out.payloadType = p.getPayloadType();
    out.direct = p.isRouteDirect();
    out.route = out.direct ? 'D' : 'F';  // upstream publishes only F/D (getRouteTypeString(isRouteDirect()?1:0))
    out.payloadLen = p.payload_len;
    p.calculatePacketHash(out.hash);  // SHA256(type + payload [+ path_len for TRACE]) truncated to MAX_HASH_SIZE (8)
    out.pathHashSize = p.getPathHashSize();
    out.pathHopCount = p.getPathHashCount();
    uint8_t n = p.getPathByteLen() > sizeof out.path ? uint8_t(sizeof out.path) : p.getPathByteLen();
    for (uint8_t i = 0; i < n; i++) out.path[i] = p.path[i];
    if (out.payloadType == PAYLOAD_TYPE_ADVERT && p.payload_len >= 32) {
      out.hasAdvertKey = true;
      for (int i = 0; i < 32; i++) out.advertKey[i] = p.payload[i];
    }
    return true;
  }
};

}  // namespace obs
}  // namespace maarse
#endif
