"""Self-test of a Må:rse radio over USB, and optionally over LoRa against a second radio.

Usage:
  python tools/radio_selftest.py COM29 --board heltec-v3
  python tools/radio_selftest.py COM29 COM27 --board heltec-v3      (adds the over-the-air checks)

The first port is the radio under test; the optional second port is any other
Må:rse radio in node mode, used as the far end. Exit code 0 = all checks passed.
Needs pyserial. The things only a person can see (display, button, LED) are
printed as a checklist at the end.
"""
import argparse
import struct
import sys
import time

import serial

BOARDS = {1: "xiao-nrf52840", 2: "wismesh-tag", 3: "heltec-v4", 4: "xiao-esp32s3", 7: "heltec-v3", 8: "heltec-t114"}
K_UPTIME, K_RX_OK, K_RX_ERR, K_TX_OK, K_TX_ERR = 1, 30, 31, 32, 33
K_RSSI, K_SNR, K_FREQ, K_SF, K_BATT, K_STACK = 34, 35, 45, 46, 49, 87

results = []
T0 = time.time()


def check(name, ok, extra=""):
    results.append((name, ok))
    print(f"[{time.time() - T0:6.1f} s] {'OK  ' if ok else 'FAIL'} {name} {extra}", flush=True)
    return ok


class Radio:
    def __init__(self, port):
        self.port = port
        self.s = serial.Serial()
        self.s.port, self.s.baudrate, self.s.timeout = port, 115200, 0.05
        self.s.dtr, self.s.rts = True, False  # both together would reset an ESP32-S3
        self.s.open()
        self.buf = b""
        self.frames = []
        self.addr = None

    def send(self, kind, body=b""):
        self.s.write(struct.pack("<HB", len(body) + 1, kind) + body)

    def pump(self, secs):
        end = time.time() + secs
        new = []
        while time.time() < end:
            self.buf += self.s.read(512)
            while len(self.buf) >= 2:
                n = struct.unpack_from("<H", self.buf)[0]
                if n == 0 or n > 302:
                    self.buf = self.buf[1:]
                    continue
                if len(self.buf) < 2 + n:
                    break
                f, self.buf = self.buf[2:2 + n], self.buf[2 + n:]
                new.append(f)
        self.frames += new
        return new

    def ask(self, kind, want, body=b"", secs=3.0, tries=3):
        for _ in range(tries):
            self.send(kind, body)
            end = time.time() + secs
            while time.time() < end:
                for f in self.pump(0.2):
                    if f[0] == want:
                        return f
        return None

    def stats(self):
        self.send(0x09)
        values = {}
        for f in self.pump(2.0):
            if f[0] == 0x91:
                b = f[1:]
                for i in range(0, len(b) - 4, 5):
                    k, v = struct.unpack_from("<Bi", b, i)
                    values[k] = v
        return values


def pump_all(radios, secs, keep_alive=True):
    """Pumps every radio; a host that is silent for a minute counts as gone, so poll."""
    end = time.time() + secs
    seen = {r.port: [] for r in radios}
    last = 0.0
    while time.time() < end:
        if keep_alive and time.time() - last > 15:
            last = time.time()
            for r in radios:
                r.send(0x01)
        for r in radios:
            seen[r.port] += r.pump(0.15)
    return seen


def start(r):
    r.pump(0.5)
    r.send(0x0F, struct.pack("<I", int(time.time())))
    info = r.ask(0x01, 0x81)
    r.addr = info[1:17] if info else None
    return info


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("port")
    ap.add_argument("peer", nargs="?")
    ap.add_argument("--board", default=None, help="expected board name, e.g. heltec-v3")
    args = ap.parse_args()

    dut = Radio(args.port)
    peer = Radio(args.peer) if args.peer else None

    print(f"== {args.port}: identity ==")
    info = start(dut)
    if not check("answers over USB (Info frame)", info is not None):
        print("RESULT: FAIL (no answer from the radio)")
        return 1
    board_frame = dut.ask(0x1B, 0x9B)
    board = BOARDS.get(struct.unpack_from("<H", board_frame, 1)[0], "unknown") if board_frame else "no answer"
    if args.board:
        check(f"board is {args.board}", board == args.board, f"(reports {board})")
    else:
        print(f"      board reports {board}")
    radio = dut.ask(0x0B, 0x92)
    freq_khz = 0
    if radio:
        f, bw, sf, cr, power = struct.unpack_from("<IIBBb", radio, 1)
        freq_khz = f // 1000
        print(f"      radio {f / 1e6:.3f} MHz, BW {bw / 1000:g} kHz, SF{sf}, CR4/{cr}, {power} dBm")
        check("radio settings are plausible", 400_000 <= freq_khz <= 930_000 and 5 <= sf <= 12 and -9 <= power <= 22)
    else:
        check("radio settings are plausible", False, "(no answer)")

    print("== health ==")
    s1 = dut.stats()
    time.sleep(4)
    s2 = dut.stats()
    check("uptime advances", K_UPTIME in s1 and s2.get(K_UPTIME, 0) > s1[K_UPTIME], f"({s1.get(K_UPTIME)} -> {s2.get(K_UPTIME)} s)")
    if K_STACK in s2:  # only the ESP32 boards report it
        check("stack spare above 8 KB", s2[K_STACK] > 8192, f"({s2[K_STACK]} bytes)")
    else:
        print("      stack spare not reported by this board (skipped)")
    check("no radio TX errors at rest", s2.get(K_TX_ERR, 0) == 0, f"(tx_err={s2.get(K_TX_ERR)})")
    batt = s2.get(K_BATT)
    print(f"      battery {batt} mV" + (" (no battery connected, or USB only)" if batt is not None and batt < 2500 else ""))

    print("== radio transmits ==")
    before = dut.stats()
    dut.send(0x05)  # announce
    pump_all([dut] + ([peer] if peer else []), 8)
    after = dut.stats()
    check("announce went out (radio_tx_ok rose)", after.get(K_TX_OK, 0) > before.get(K_TX_OK, 0), f"({before.get(K_TX_OK)} -> {after.get(K_TX_OK)})")
    check("no TX errors after announce", after.get(K_TX_ERR, 0) == before.get(K_TX_ERR, 0))

    if peer:
        print(f"== over the air: {args.port} <-> {args.peer} ==")
        start(peer)
        check("far end answers over USB", peer.addr is not None)
        pr = peer.ask(0x0B, 0x92)
        if pr and radio:
            pf, _, psf, _, _ = struct.unpack_from("<IIBBb", pr, 1)
            check("both radios use the same frequency and SF", pf // 1000 == freq_khz and psf == sf, f"({pf // 1000} kHz SF{psf})")
        for r in (dut, peer):
            r.send(0x05)
            pump_all([dut, peer], 6)
        for src, dst, req in ((dut, peer, 11), (peer, dut, 12)):
            if not (src.addr and dst.addr):
                continue
            txt = f"selftest {src.port} {time.strftime('%H:%M:%S')}".encode()
            ok = acked = False
            for attempt in range(3):  # the first message may need a path search
                src.send(0x02, struct.pack("<H", req) + dst.addr + txt)
                seen = pump_all([dut, peer], 25)
                ok = any(t[0] == 0x83 and txt in t[1:] for t in seen[dst.port])
                acked = any(t[0] == 0x85 for t in seen[src.port])
                if ok and acked:
                    break
            check(f"message {src.port} -> {dst.port} received", ok)
            check(f"message {src.port} -> {dst.port} acknowledged", acked)
        st = dut.stats()
        print(f"      last RSSI {st.get(K_RSSI)} dBm, SNR {st.get(K_SNR)} dB, rx_ok {st.get(K_RX_OK)}, rx_err {st.get(K_RX_ERR)}")
        check("heard the far end (radio_rx_ok > 0)", st.get(K_RX_OK, 0) > 0)

    failed = [n for n, ok in results if not ok]
    print()
    print("By eye (a program cannot see these):")
    print("  [ ] boot screen says the right board name, then the pages show")
    print("  [ ] the button (PRG) steps through the display pages")
    print("  [ ] the LED blinks when the radio sends or hears")
    print(f"RESULT: {'OK' if not failed else 'FAIL: ' + ', '.join(failed)}")
    return 0 if not failed else 1


if __name__ == "__main__":
    sys.exit(main())
