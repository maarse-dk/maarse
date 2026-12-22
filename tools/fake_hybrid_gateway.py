#!/usr/bin/env python3
"""A fake hybrid gateway for testing the dashboard's gateway management without hardware.

It plays two parts, so a local maarse-server can be tried end to end:

  * the radio: the KISS control family 0x20..0x26 of docs/maybe/hybrid-repeater/config-over-tunnel.md
    (schema, get, set with trial, status, command line, confirm, revert) with a realistic schema, values,
    status and a small command line that answers like the repeater firmware, and
  * the radio worker: it reads the server's request files (gateway-<id>-rpc/req-*.txt) and writes the reply
    files and hybrid-<id>.json, exactly like tools/meshcore-host/app/ConfigRpc.h does.

With --kiss-only it is just the radio, speaking KISS through the server to a REAL meshcore-host worker (the local lab,
tools/run_local_gateway_lab.ps1 -FakeGateway). With --server it also connects to the server like a real gateway (TLS, token) and opens the worker socket, so the
server counts the gateway as connected.

    python tools/fake_hybrid_gateway.py --data maarse-server-data --id g1 --server localhost:4343 --worker 127.0.0.1:5057
    python tools/fake_hybrid_gateway.py --data maarse-server-data --id g1 --plain      # a plain radio modem

This is only a test double. What the real firmware does on hardware has not been checked with it.
"""
import argparse
import hashlib
import json
import os
import socket
import ssl
import sys
import threading
import time
from pathlib import Path

CHUNK = 380
SUB_OFFER, SUB_OGET, SUB_OCHUNK, SUB_ODONE, SUB_OSTATUS, SUB_OKEEP, SUB_OREVERT, SUB_OERROR = 0x10, 0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x1F
OTA_ERR = {"bad_manifest": 1, "bad_signature": 2, "wrong_board": 3, "not_newer": 4, "too_large": 5, "disabled": 6, "busy": 7,
           "trial": 16, "no_trial": 17,
           "hash_mismatch": 10, "server_abort": 13}
OTA_WINDOW = 1024
PAYLOAD_MAX = 400

SUB_SCHEMA, SUB_GET, SUB_SET, SUB_STATUS, SUB_CLI, SUB_CONFIRM, SUB_REVERT = 0x20, 0x21, 0x22, 0x23, 0x24, 0x25, 0x26
ERR_BAD_LENGTH, ERR_BAD_REQUEST, ERR_UNSUPPORTED, ERR_DENIED, ERR_BUSY = 1, 2, 5, 6, 7
LOCAL_ONLY = {"config.pin", "tunnel.pair", "ota.allow_remote", "server_may_set_radio", "prv.key"}
MASK = "********"


def entry(key, type_, group, label, default=None, **extra):
    item = {"key": key, "type": type_, "store": "meshcore" if group == "repeater" else "maarse", "default": default,
            "secret": False, "reboot": False, "writeOnly": False, "group": group, "label": label}
    item.update(extra)
    return item


def build_schema():
    s = [
        entry("wifi.ssid", "string", "wifi", "Wi-Fi network name", None, minLen=0, maxLen=32),
        entry("wifi.pwd", "string", "wifi", "Wi-Fi password", None, minLen=8, maxLen=63, secret=True,
              help="8..63 characters, empty for an open network"),
        entry("wifi.hostname", "string", "wifi", "Host name", "maarse-repeater", maxLen=32, help="letters, digits and '-'"),
        entry("portal.autostart", "bool", "wifi", "Open the setup portal at boot while no Wi-Fi is configured", True),
        entry("tunnel.enabled", "bool", "tunnel", "Connect to the Må:rse server", False),
        entry("tunnel.host", "string", "tunnel", "Server host", None, maxLen=128),
        entry("tunnel.port", "int", "tunnel", "Server port", None, min=1, max=65535),
        entry("tunnel.token", "string", "tunnel", "Server token", None, maxLen=128, secret=True),
        entry("tunnel.pin", "hex", "tunnel", "Server certificate pin", None, maxLen=32,
              help="first 16 bytes of the certificate SHA-256, 32 hex characters"),
        entry("tunnel.pair", "string", "tunnel", "Pairing code", None, maxLen=120, secret=True, writeOnly=True,
              help="MP1;host;port;secret;pin - fills tunnel.host/port/token/pin and enables the tunnel"),
        entry("mqtt.enabled", "bool", "mqtt", "Publish to MQTT brokers", True),
        entry("mqtt.iata", "string", "mqtt", "IATA airport code", None, minLen=3, maxLen=4, help="3..4 letters, stored upper case"),
        entry("mqtt.owner", "hex", "mqtt", "Owner public key", None, maxLen=64, help="64 hex characters"),
        entry("mqtt.email", "string", "mqtt", "Contact e-mail", None, maxLen=64),
        entry("mqtt.origin", "string", "mqtt", "Origin name", None, maxLen=31),
        entry("mqtt.packets", "bool", "mqtt", "Publish packets", True),
        entry("mqtt.raw", "bool", "mqtt", "Publish raw packets", False),
        entry("mqtt.status", "bool", "mqtt", "Publish status", True),
        entry("mqtt.neighbors", "bool", "mqtt", "Publish neighbours", False),
        entry("mqtt.rx", "bool", "mqtt", "Publish received packets", True),
        entry("mqtt.tx", "enum", "mqtt", "Publish sent packets", "on", enum=["off", "advert", "on"],
              help="advert = only adverts this node sends itself (how an observer shows its position)"),
        entry("mqtt.status.interval", "int", "mqtt", "Status interval (s)", 300, min=10, max=86400),
    ]
    for n in range(1, 5):
        g = f"mqtt{n}"
        s += [
            entry(f"{g}.preset", "string", g, "Preset", "none", maxLen=32),
            entry(f"{g}.server", "string", g, "Server URL", None, maxLen=200, help="wss://host:443/mqtt, mqtts://, mqtt:// or ws://"),
            entry(f"{g}.port", "int", g, "Port", None, min=1, max=65535),
            entry(f"{g}.username", "string", g, "User name", None, maxLen=64),
            entry(f"{g}.password", "string", g, "Password", None, maxLen=128, secret=True),
            entry(f"{g}.audience", "string", g, "JWT audience", None, maxLen=128),
            entry(f"{g}.topic", "string", g, "Topic template", "meshcore/{iata}/{device}/{type}", maxLen=128),
            entry(f"{g}.token", "string", g, "Token", None, maxLen=128, secret=True),
            entry(f"{g}.iata", "string", g, "IATA override", None, maxLen=4),
            entry(f"{g}.retain", "bool", g, "Retain status", True),
            entry(f"{g}.keepalive", "int", g, "Keepalive (s)", 55, min=10, max=600),
            entry(f"{g}.filter", "int", g, "Packet type filter (bit mask)", 65535, min=0, max=65535),
        ]
    s += [
        entry("ntp.server", "string", "time", "NTP server", "pool.ntp.org", maxLen=64),
        entry("time.tz", "string", "time", "Time zone label", "UTC", maxLen=48),
        entry("display.timeout", "int", "display", "Screen timeout (s, 0 = always on)", 60, min=0, max=3600),
        entry("server_may_set_radio", "bool", "policy", "Server may change radio settings", False),
        entry("ota.allow_remote", "enum", "policy", "Remote firmware update", "paired", enum=["off", "paired", "any"],
              help="paired = only the server this radio is paired with"),
        entry("api.enabled", "bool", "policy", "Settings API on the LAN", True,
              help="off = no HTTP settings API at all; the API is never served on the setup Wi-Fi, and the PIN travels in clear text over HTTP"),
        entry("config.pin", "string", "policy", "Configuration PIN", None, minLen=4, maxLen=32, secret=True,
              help="4..32 characters; required for the HTTP API"),
        entry("name", "string", "repeater", "Repeater name", None, maxLen=31, help="no [ ] \\ : , ? *"),
        entry("radio", "radio", "repeater", "Radio (freq,bw,sf,cr)", None, reboot=True),
        entry("tx", "int", "repeater", "TX power (dBm)", None, min=-9, max=30),
        entry("repeat", "bool", "repeater", "Repeat packets", None),
        entry("advert.interval", "int", "repeater", "Local advert interval (min)", None, min=60, max=240, zeroOk=True),
        entry("flood.advert.interval", "int", "repeater", "Flood advert interval (h)", None, min=3, max=168, zeroOk=True),
        entry("flood.max.unscoped", "int", "repeater", "Max hops, unscoped flood", None, min=0, max=64),
        entry("rxdelay", "float", "repeater", "RX delay base", None, min=0, max=20),
        entry("txdelay", "float", "repeater", "TX delay factor (flood)", None, min=0, max=2),
        entry("loop.detect", "enum", "repeater", "Loop detection", None, enum=["off", "minimal", "moderate", "strict"]),
        entry("direct.txdelay", "float", "repeater", "TX delay factor (direct)", None, min=0, max=2),
        entry("path.hash.mode", "int", "repeater", "Path hash mode", None, min=0, max=2, help="0 = 1 byte, 1 = 2 bytes, 2 = 3 bytes"),
        entry("lat", "float", "repeater", "Latitude", None, min=-90, max=90),
        entry("lon", "float", "repeater", "Longitude", None, min=-180, max=180),
        entry("owner.info", "string", "repeater", "Owner info", None, maxLen=119),
        entry("password", "string", "repeater", "Admin password", None, minLen=1, maxLen=15, secret=True),
        entry("guest.password", "string", "repeater", "Guest password", None, maxLen=15, secret=True),
        entry("dutycycle", "float", "repeater", "Duty cycle (%)", None, min=1, max=100),
        entry("radio.rxgain", "bool", "repeater", "RX boosted gain", None),
        entry("radio.fem.rxgain", "bool", "repeater", "FEM RX gain", None),
        entry("agc.reset.interval", "int", "repeater", "AGC reset interval (s)", None, min=0, max=1020),
        entry("regions", "text", "repeater", "Regions (one upstream 'region ...' command per line)", None, maxLen=1200,
              help="e.g. region def dk eu; applied line by line, then 'region save'"),
    ]
    return {"version": 1, "settings": s}


def as_text(value):
    if isinstance(value, bool):
        return "on" if value else "off"
    return "" if value is None else str(value)


class FakeRadio:
    """The radio side of the control family: bytes in, frames out."""

    def __init__(self):
        self.schema = build_schema()
        self.by_key = {s["key"]: s for s in self.schema["settings"]}
        self.values = {s["key"]: s["default"] for s in self.schema["settings"]}
        self.values.update({
            "name": "Fake Hybrid Gateway", "radio": "869.618,62.5,8,8", "tx": 22, "repeat": True, "lat": 55.676, "lon": 12.568,
            "wifi.ssid": "FakeNet", "wifi.pwd": "fakepassword", "tunnel.enabled": True, "tunnel.host": "backbone.example.org",
            "tunnel.port": 4343, "tunnel.token": "x" * 40, "mqtt.iata": "CPH", "mqtt1.server": "wss://mqtt.meshview.dk:443/mqtt",
            "mqtt1.audience": "mqtt.meshview.dk", "password": "adminpass", "loop.detect": "moderate", "dutycycle": 10.0,
            "flood.advert.interval": 48, "advert.interval": 0, "rxdelay": 2.0, "txdelay": 1.0, "owner.info": "Test rooftop",
        })
        self.started = time.time()
        self.boots = 1
        self.reset_reason = "poweron"
        self.trial = None  # {"old": {...}, "until": t}
        self.reverted = 0
        self.confirmed = 0
        self.ctl_in = self.ctl_out = self.ctl_errors = self.ctl_denied = 0
        self.rx = 1200
        self.tx = 340
        self.lock = threading.Lock()
        self.ota = None
        self.drop_soon = False

    # ----- helpers
    def uptime(self):
        return int(time.time() - self.started)

    def ota_json(self):
        """The `ota` object of the real firmware's status (OtaGlue.cpp otaStatusJson)."""
        o = self.ota
        v = o.running if o else 0x000300
        return {"slot": "ota_0", "pending_verify": bool(o and o.pending), "version": f"{v >> 16}.{(v >> 8) & 255}.{v & 255}",
                "version_u32": v, "board_id": o.board if o else 5,
                "trial_left_s": max(0, int(o.test_until - time.time())) if o and o.pending else 0,
                "rolled_back": bool(o and o.rolled_back),
                "state": ["idle", "receiving", "staged", "restarting"][o.state if o else 0]}

    def tick(self):
        if self.ota and self.ota.tick():
            self.drop_soon = True
        with self.lock:
            self.rx += 3
            self.tx += 1
            if self.trial and time.time() > self.trial["until"]:
                self.values.update(self.trial["old"])
                self.trial = None
                self.reverted += 1

    def masked(self, key):
        v = self.values.get(key)
        if self.by_key[key]["secret"]:
            return MASK if v else ""
        return v

    def status(self):
        t = self.trial
        up = self.uptime()
        return {
            "name": self.values["name"], "role": "repeater", "id": "a1b2c3d4e5f6", "firmware": "v1.19.0", "build": "21 Dec 2026",
            "board": "Heltec V4", "uptime_s": up, "battery_mv": 4012, "noise_floor": -112, "queue": 0,
            "tx_air_s": 12 + self.tx // 40, "rx_air_s": 340 + self.rx // 30,
            "mac": "AA:BB:CC:DD:EE:FF", "reset_reason": self.reset_reason,
            "ota": self.ota_json(),
            "net": {"wifi": "connected", "tunnel": "up", "ssid": self.values["wifi.ssid"], "channel": 6, "rssi": -58,
                    "ip": "192.168.1.77", "wifi_attempts": 1, "tunnel_attempts": 1, "tunnel_sessions": 1,
                    "tunnel_reconnects": 0, "tunnel_since_s": 4, "tunnel_frames_in": self.rx, "tunnel_frames_out": self.tx,
                    "clock_unix": int(time.time())},
            "mqtt": {"active": True, "slots": ["connected", "off", "off", "off"], "published": 88 + self.tx, "dropped": 0, "failures": 0,
                     "queued": 0, "skipped_unsynced": 0,
                     "slot_detail": [{"state": "connected", "connects": 1, "failures": 0, "published": 88 + self.tx, "dropped": 0,
                                      "queued": 0, "last_publish_age_s": 6, "last_error": "", "last_error_code": "", "last_stage": "", "last_error_age_s": -1,
                                      "last_open_ms": 6400}] +
                                    [{"state": "off", "connects": 0, "failures": 0, "published": 0, "dropped": 0, "queued": 0,
                                      "last_publish_age_s": -1, "last_error": ""}] * 2 +
                                    [{"state": "retry", "connects": 2, "failures": 5, "published": 0, "dropped": 3, "queued": 1,
                                      "last_publish_age_s": -1, "last_error": "-0x7F00 SSL - Memory allocation failed; at server-cert; heap free 31k blk 24k min 9k",
                                      "last_error_code": "tls_-0x7F00", "last_stage": "tls", "last_error_age_s": 14, "last_open_ms": 0}]},
            "telemetry": {"uptime_s": up, "heap_free": 118000, "heap_min_free": 92000, "heap_max_alloc": 65000, "psram_free": 0,
                          "loop_stack_free": 780, "net_stack_free": 1460, "loop_max_gap_ms": 41, "rx_dropped_tap": 0, "tx_dropped_tap": 0,
                          "inject_dropped": 0, "observer_dropped": 0, "observer_published": 88 + self.tx, "ota_state": 2},
            "radio": {"freq": 869.618, "bw": 62.5, "sf": 8, "cr": 8, "tx": 22, "noise_floor": -112},
            "counters": {"tx_flood": self.tx, "tx_direct": 12, "rx_flood": self.rx, "rx_direct": 40},
            "ctl": {"in": self.ctl_in, "out_chunks": self.ctl_out, "errors": self.ctl_errors, "denied": self.ctl_denied, "preempted": 0,
                    "trial": {"pending": bool(t), "remaining_s": int(t["until"] - time.time()) if t else 0,
                              "reverted": self.reverted, "confirmed": self.confirmed}},
        }

    # ----- one value, validated like the registry does
    def validate(self, key, value):
        s = self.by_key.get(key)
        if not s:
            return None, f"{key}: unknown setting"
        if key in LOCAL_ONLY:
            return None, f"{key}: denied over the tunnel"
        if key in ("radio", "tx", "radio.rxgain") and not self.values.get("server_may_set_radio"):
            return None, f"{key}: denied over the tunnel (server_may_set_radio is off)"
        text = as_text(value)
        if text == "":
            return s["default"], None
        t = s["type"]
        if t in ("int", "float"):
            try:
                n = float(text)
            except ValueError:
                return None, f"{key}: not a number"
            if not (s.get("zeroOk") and n == 0) and not (s["min"] <= n <= s["max"]):
                return None, f"{key}: out of range ({s['min']}..{s['max']})"
            return (int(n) if t == "int" else n), None
        if t == "bool":
            if text.lower() not in ("on", "off", "true", "false", "1", "0"):
                return None, f"{key}: on or off"
            return text.lower() in ("on", "true", "1"), None
        if t == "enum":
            if text not in s["enum"]:
                return None, f"{key}: one of {'|'.join(s['enum'])}"
            return text, None
        if "maxLen" in s and len(text) > s["maxLen"]:
            return None, f"{key}: too long (max {s['maxLen']})"
        if len(text) < s.get("minLen", 0):
            return None, f"{key}: too short (min {s['minLen']})"
        return text, None

    def apply(self, changes, trial):
        with self.lock:
            checked = {}
            for key, value in changes.items():
                v, err = self.validate(key, value)
                if err:
                    return {"ok": False, "error": err}
                checked[key] = v
            if trial and any(k.startswith(("wifi.", "tunnel.")) for k in checked):
                old = {k: self.values.get(k) for k in checked if k.startswith(("wifi.", "tunnel."))}
                if self.trial:
                    old = {**old, **self.trial["old"]}
                self.trial = {"old": old, "until": time.time() + 60}
            self.values.update(checked)
            reboot = any(self.by_key[k]["reboot"] for k in checked)
            return {"ok": True, "needsReboot": reboot, "applied": list(checked), "trial": bool(self.trial)}

    # ----- the command line
    def cli(self, line):
        words = line.split()
        if not words:
            return "", None
        cmd = words[0].lower()
        deny = {"erase", "format", "factoryreset", "poweroff", "shutdown", "clkreboot", "ota"}
        if cmd in deny or line.startswith(("get prv.key", "set prv.key", "start ota", "log erase")):
            return None, (ERR_DENIED, "denied over the tunnel")
        if cmd == "ver":
            return "Fake MeshCore repeater v1.15.0 (Må:rse hybrid 0.3.0) 21 Dec 2026", None
        if cmd == "reboot":
            threading.Timer(1.0, self._reboot).start()
            return "OK - rebooting", None
        if cmd == "maarse.status":
            return json.dumps(self.status()), None
        if cmd in ("get", "maarse.get") and len(words) >= 2:
            key = words[1]
            if key == "radio":
                return "> " + str(self.values["radio"]), None
            if key in self.by_key:
                v = self.masked(key)
                return f"> {as_text(v)}", None
            return "ERROR: unknown config: " + key, None
        if cmd in ("set", "maarse.set") and len(words) >= 3:
            key, value = words[1], " ".join(words[2:])
            r = self.apply({key: value}, False)
            return ("OK" if r["ok"] else "ERROR: " + r["error"]), None
        if cmd == "password" and len(words) >= 2:
            r = self.apply({"password": words[1]}, False)
            return ("password now: " + MASK if r["ok"] else "ERROR: " + r["error"]), None
        if cmd == "neighbors":
            return "A1B2C3D4:12s:7.5\nD4C3B2A1:340s:-2.0", None
        if cmd == "stats-radio":
            return json.dumps({"noise_floor": -112, "last_rssi": -88, "last_snr": 6.5, "tx_air_secs": 12, "rx_air_secs": 340}), None
        return "Unknown command", None

    def _reboot(self):
        with self.lock:
            self.started = time.time()
            self.boots += 1
            self.reset_reason = "sw"

    # ----- frames
    def handle(self, payload):
        """One control payload in; the payloads to send back out."""
        self.ctl_in += 1
        if getattr(self, "plain", False):
            # a plain modem rejects the control subtype, so the worker marks the gateway "not a hybrid"
            return [self.error(payload[0] if payload else 0, payload[1] if len(payload) > 1 else 0, ERR_UNSUPPORTED, "unsupported subtype")]
        if payload and 0x10 <= payload[0] <= 0x1F and self.ota:
            return self.ota.handle(bytes(payload))
        if len(payload) < 2:
            return [self.error(payload[0] if payload else 0, 0, ERR_BAD_LENGTH, "bad length")]
        sub, rid, data = payload[0], payload[1], bytes(payload[2:])
        try:
            if sub == SUB_SCHEMA:
                body = json.dumps(self.schema, separators=(",", ":"))
            elif sub == SUB_GET:
                key = data.decode()
                if key:
                    if key not in self.by_key:
                        return [self.error(sub, rid, ERR_BAD_REQUEST, "unknown key")]
                    body = json.dumps({key: self.masked(key)})
                else:
                    body = json.dumps({k: self.masked(k) for k in self.values if not self.by_key[k]["writeOnly"]})
            elif sub == SUB_SET:
                request = json.loads(data.decode())
                trial = bool(request.pop("trial", False))
                body = json.dumps(self.apply(request, trial))
            elif sub == SUB_STATUS:
                body = json.dumps(self.status(), separators=(",", ":"))
            elif sub == SUB_CLI:
                text, err = self.cli(data.decode())
                if err:
                    self.ctl_denied += 1
                    return [self.error(sub, rid, err[0], err[1])]
                body = text
            elif sub == SUB_CONFIRM:
                pending = bool(self.trial)
                if pending:
                    self.trial = None
                    self.confirmed += 1
                body = json.dumps({"ok": True, "pending": pending, "confirmed": pending})
            elif sub == SUB_REVERT:
                reverted = bool(self.trial)
                if reverted:
                    self.values.update(self.trial["old"])
                    self.trial = None
                    self.reverted += 1
                body = json.dumps({"ok": True, "reverted": reverted})
            else:
                return [self.error(sub, rid, ERR_UNSUPPORTED, "unsupported")]
        except (ValueError, UnicodeDecodeError):
            return [self.error(sub, rid, ERR_BAD_REQUEST, "bad request")]
        raw = body.encode()
        pieces = [raw[i:i + CHUNK] for i in range(0, len(raw), CHUNK)] or [b""]
        frames = []
        for seq, piece in enumerate(pieces):
            frames.append(bytes([sub | 0x80, rid, seq & 0xFF, 1 if seq == len(pieces) - 1 else 0]) + piece)
        self.ctl_out += len(frames)
        return frames

    def error(self, sub, rid, code, text):
        self.ctl_errors += 1
        return bytes([0xFF, sub, rid, code]) + text.encode()[:60]


class FakeOta:
    """The receiver side of the firmware update over the tunnel (docs/maybe/hybrid-repeater/ota-over-tunnel.md):
    offer, pulls of 1024 bytes, hash check, staging, restart ON TEST, keep or go back. The radio checks the
    signature, the board and the version itself, like the real firmware."""

    def __init__(self, pubkey_hex, board, version, test_secs, reboot_delay, drop_at, tamper):
        self.key = bytes.fromhex(pubkey_hex) if pubkey_hex else None
        self.board = board
        self.running = version
        self.previous = version
        self.test_secs = test_secs
        self.reboot_delay = reboot_delay
        self.drop_at = drop_at          # drop the tunnel once after this many bytes
        self.tamper = tamper            # damage one byte of the image once
        self.state = 0                  # 0 idle, 1 receiving, 2 staged, 3 rebooting
        self.pending = False
        self.test_until = 0.0
        self.reboot_at = 0.0
        self.reboot_into = None         # "new" or "old"
        self.last_error = 0
        self.manifest = b""
        self.size = 0
        self.version = 0
        self.sha = b""
        self.image = bytearray()
        self.window_end = 0
        self.dropped_once = False
        self.tampered_once = False
        self.drop_link = False
        self.log = []
        self.rolled_back = False

    def err(self, name):
        self.last_error = OTA_ERR[name]
        self.log.append(name)
        return [bytes([SUB_OERROR, OTA_ERR[name]])]

    def get_frame(self):
        length = min(OTA_WINDOW, self.size - len(self.image))
        self.window_end = len(self.image) + length
        return bytes([SUB_OGET]) + len(self.image).to_bytes(4, "little") + length.to_bytes(2, "little")

    def status_frame(self):
        return (bytes([SUB_OSTATUS, self.state, self.last_error, 1 if self.pending else 0, 2]) + self.running.to_bytes(4, "little") +
                (self.version if self.state else 0).to_bytes(4, "little") + len(self.image).to_bytes(4, "little") + self.size.to_bytes(4, "little") +
                (max(0, int(self.test_until - time.time())) if self.pending else 0).to_bytes(2, "little") +
                self.board.to_bytes(2, "little") + bytes([1 if self.rolled_back else 0]))

    def verify(self, manifest):
        from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PublicKey
        from cryptography.exceptions import InvalidSignature
        if self.key is None:
            return False
        try:
            Ed25519PublicKey.from_public_bytes(self.key).verify(manifest[48:112], b"maarse/firmware/v1" + manifest[:48])
            return True
        except InvalidSignature:
            return False

    def handle(self, p):
        sub = p[0]
        if sub == SUB_OFFER:
            m = bytes(p[1:])
            if len(m) != 112 or m[:4] != b"MOTA" or m[4] != 1 or m[5] != 0:
                return self.err("bad_manifest")
            if self.state == 1 and m == self.manifest:
                return [self.get_frame()]       # the same offer again: continue from our own offset
            if self.state != 0:
                return self.err("busy")
            if self.pending:
                return self.err("trial")
            if not self.verify(m):
                return self.err("bad_signature")
            board, version, size = int.from_bytes(m[6:8], "little"), int.from_bytes(m[8:12], "little"), int.from_bytes(m[12:16], "little")
            if board != self.board:
                return self.err("wrong_board")
            if version <= self.running:
                return self.err("not_newer")
            if size > 0x1F0000:
                return self.err("too_large")
            self.manifest, self.version, self.size, self.sha = m, version, size, m[16:48]
            self.image = bytearray()
            self.state = 1
            self.last_error = 0
            return [self.get_frame()]
        if sub == SUB_OCHUNK and len(p) >= 5:
            offset = int.from_bytes(p[1:5], "little")
            if self.state != 1 or offset != len(self.image):
                return []
            data = bytearray(p[5:])
            if self.tamper and not self.tampered_once and len(self.image) + len(data) > self.size // 2:
                data[0] ^= 0xFF
                self.tampered_once = True
            self.image += data
            if self.drop_at and not self.dropped_once and len(self.image) >= self.drop_at:
                self.dropped_once = True
                self.drop_link = True               # the tunnel dies mid-transfer
                return []
            if len(self.image) >= self.size:
                if hashlib.sha256(bytes(self.image)).digest() != self.sha:
                    self.state = 0
                    self.image = bytearray()
                    return self.err("hash_mismatch")
                self.state = 2
                self.reboot_at = time.time() + self.reboot_delay
                self.reboot_into = "new"
                return [bytes([SUB_ODONE]) + self.version.to_bytes(4, "little")]
            if len(self.image) >= self.window_end:
                return [self.get_frame()]
            return []
        if sub == SUB_OSTATUS and len(p) == 1:
            return [self.status_frame()]
        if sub == SUB_OKEEP:
            if self.pending:
                self.pending = False
                self.log.append("kept")
            return [self.status_frame()]
        if sub == SUB_OREVERT:
            if self.pending:
                self.reboot_at = time.time() + 0.5
                self.reboot_into = "old"
            return []
        if sub == SUB_OERROR and self.state == 1:
            self.state = 0
            self.image = bytearray()
            return []
        return [bytes([SUB_OERROR, 15])]

    def tick(self):
        """Time passes: the restart after staging, and the end of the test window. True when the tunnel dropped."""
        now = time.time()
        if self.reboot_into and now >= self.reboot_at:
            if self.reboot_into == "new":
                self.previous, self.running, self.pending = self.running, self.version, True
                self.rolled_back = False
                self.test_until = now + self.test_secs
                self.log.append("booted_new")
            else:
                self.running, self.pending = self.previous, False
                self.rolled_back = True
                self.log.append("went_back")
            self.state, self.image, self.reboot_into = 0, bytearray(), None
            self.drop_link = True
        if self.pending and now >= self.test_until:
            self.reboot_into, self.reboot_at = "old", now
        return self.drop_link


class Worker:
    """The worker's file protocol (ConfigRpc.h), with the radio behind it."""

    def __init__(self, data, gid, radio, plain, status_every):
        self.folder = Path(data) / "meshcore-nodes"
        self.id = gid
        self.radio = radio
        self.plain = plain
        self.every = status_every
        self.rpc = self.folder / f"gateway-{gid}-rpc"
        self.rpc.mkdir(parents=True, exist_ok=True)
        self.trial_started = 0
        self.auto = False
        self.next_status = 0
        self.req_id = 0
        self.connects = 1

    def atomic(self, path, text):
        tmp = Path(str(path) + ".new")
        tmp.write_text(text, encoding="utf-8")
        os.replace(tmp, path)

    def call(self, sub, data=b""):
        """One request through the framing, like ConfigClient: returns (ok, text, code)."""
        self.req_id = self.req_id % 255 + 1
        frames = self.radio.handle(bytes([sub, self.req_id]) + data)
        body = b""
        for f in frames:
            if f[0] == 0xFF:
                return False, f[4:].decode(), f[3]
            assert f[0] == (sub | 0x80) and f[1] == self.req_id
            body += f[4:]
        return True, body.decode(), 0

    def write_status(self):
        if self.plain:
            doc = {"updated": int(time.time()), "hybrid": "no", "linkUp": True, "connects": 1, "statusAt": 0, "error": "Not a hybrid gateway."}
        else:
            ok, text, _ = self.call(SUB_STATUS)
            t = self.radio.trial
            doc = {"updated": int(time.time()), "hybrid": "yes", "linkUp": True, "connects": self.connects, "statusAt": int(time.time()),
                   "error": "", "trial": {"active": bool(t), "startedAt": self.trial_started, "deadlineAt": self.trial_started + 60},
                   "status": json.loads(text)}
        self.atomic(self.folder / f"hybrid-{self.id}.json", json.dumps(doc))

    def write_schema(self):
        if not self.plain:
            ok, text, _ = self.call(SUB_SCHEMA)
            self.atomic(self.folder / f"gateway-{self.id}-schema.json", text)

    def reply(self, stem, doc):
        self.atomic(self.rpc / f"rep-{stem}.json", json.dumps(doc))

    def handle(self, stem, text):
        op, _, rest = text.partition("\n")
        flags, _, data = rest.partition("\n")
        data = data.rstrip("\r\n")
        if self.plain:
            return self.reply(stem, {"ok": False, "error": "This gateway is a plain radio modem.", "unsupported": True})
        subs = {"schema": SUB_SCHEMA, "get": SUB_GET, "set": SUB_SET, "status": SUB_STATUS, "cli": SUB_CLI,
                "confirm": SUB_CONFIRM, "revert": SUB_REVERT}
        if op not in subs:
            return self.reply(stem, {"ok": False, "error": "Unknown operation."})
        if op == "cli" and len(data.encode()) > 200:
            return self.reply(stem, {"ok": False, "error": "The command is too long."})
        ok, body, code = self.call(subs[op], data.encode())
        if not ok:
            return self.reply(stem, {"ok": False, "error": body, "code": code, "unsupported": code == ERR_UNSUPPORTED})
        if op == "cli":
            return self.reply(stem, {"ok": True, "text": body})
        try:
            parsed = json.loads(body)
        except ValueError:
            return self.reply(stem, {"ok": True, "text": body})
        if op == "set" and "trial" in flags.split() and parsed.get("ok") and parsed.get("trial"):
            self.trial_started = int(time.time())
            self.auto = "auto" in flags.split()
            self.reconnect_at = time.time() + 4  # the radio drops the tunnel and comes back on the new settings
        if op in ("confirm", "revert"):
            self.trial_started = 0
        self.reply(stem, {"ok": True, "data": parsed})

    def run(self):
        self.write_schema()
        while True:
            now = time.time()
            for path in sorted(self.rpc.glob("req-*.txt")):
                try:
                    text = path.read_text(encoding="utf-8")
                    path.unlink()
                except OSError:
                    continue
                self.handle(path.stem[4:], text)
            self.radio.tick()
            if getattr(self, "reconnect_at", 0) and now >= self.reconnect_at:
                self.reconnect_at = 0
                self.connects += 1
                if self.auto and self.radio.trial:
                    self.call(SUB_CONFIRM)  # what the worker does when the radio is back
                    self.trial_started = 0
            if now >= self.next_status:
                self.next_status = now + self.every
                self.write_status()
            time.sleep(0.1)


FEND, FESC, TFEND, TFESC = 0xC0, 0xDB, 0xDC, 0xDD


def kiss_encode(kind, payload):
    out = bytearray([FEND, kind])
    for b in payload:
        out += bytes([FESC, TFEND]) if b == FEND else bytes([FESC, TFESC]) if b == FESC else bytes([b])
    out.append(FEND)
    return bytes(out)


def kiss_serve(tls, radio):
    """Answer the control frames (KISS command 0x0A) the real radio worker sends through the server."""
    frame, escaped = bytearray(), False
    tls.settimeout(0.3)
    if radio.ota:
        radio.ota.drop_link = False
    while True:
        if radio.ota:
            radio.tick()
            if radio.ota.drop_link:
                radio.ota.drop_link = False
                print("tunnel dropped (simulated restart or drop)", flush=True)
                tls.close()
                return
        try:
            chunk = tls.recv(4096)
        except socket.timeout:
            continue
        if not chunk:
            return
        for b in chunk:
            if b == FEND:
                if frame and (frame[0] & 0x0F) == 0x0A:
                    for reply in radio.handle(bytes(frame[1:])):
                        tls.sendall(kiss_encode(0x0A, reply))
                frame, escaped = bytearray(), False
            elif escaped:
                frame.append(FEND if b == TFEND else FESC if b == TFESC else b)
                escaped = False
            elif b == FESC:
                escaped = True
            else:
                frame.append(b)


def connect_like_a_gateway(args, radio=None):
    """Hello to the server over TLS and a socket for the server's worker listener, so the gateway counts as connected."""
    data = Path(args.data)
    token = Path(args.token_file or data / ("meshcore-gateway-token.txt" if args.id == "g1" else f"meshcore-gateways/{args.id}/token.txt")).read_text().strip()
    ca = args.ca or str(data / "meshcore-gateway-ca.pem")
    host, port = args.server.rsplit(":", 1)
    whost, wport = args.worker.rsplit(":", 1)
    while True:
        try:
            worker = None if radio else socket.create_connection((whost, int(wport)), timeout=5)
            context = ssl.create_default_context(cafile=ca)
            context.verify_flags &= ~ssl.VERIFY_X509_STRICT  # the server's own authority has no key identifier extension
            raw = socket.create_connection((host, int(port)), timeout=5)
            tls = context.wrap_socket(raw, server_hostname=host)
            tls.sendall(b"MAARSE-KISS/1 " + token.encode() + b"\n")
            answer = tls.recv(16)
            if not answer.startswith(b"OK"):
                print("server refused:", answer, file=sys.stderr)
                tls.close()
                time.sleep(3)
                continue
            print("connected to the server as", args.id, flush=True)
            tls.settimeout(None)
            if radio:
                kiss_serve(tls, radio)
            else:
                while tls.recv(4096):
                    pass
        except (OSError, ssl.SSLError) as error:
            print("connect failed:", error, file=sys.stderr, flush=True)
        time.sleep(3)


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--data", required=True, help="the server's data folder")
    p.add_argument("--id", default="g1")
    p.add_argument("--plain", action="store_true", help="behave like a plain radio modem (no hybrid firmware)")
    p.add_argument("--server", help="host:port of the server's gateway listener (TLS)")
    p.add_argument("--kiss-only", action="store_true",
                   help="only be the radio: answer the control frames of a real meshcore-host worker through the server (needs --server)")
    p.add_argument("--worker", default="127.0.0.1:5057", help="host:port of the server's worker listener")
    p.add_argument("--ca")
    p.add_argument("--token-file")
    p.add_argument("--ota-key", help="hex public key the radio accepts for firmware updates (the throwaway test key)")
    p.add_argument("--ota-board", type=int, default=5, help="board id of this radio (5 heltec-v4-hybrid, 6 heltec-v4-hybrid-tft)")
    p.add_argument("--ota-version", default="0.3.0", help="the firmware version this radio runs")
    p.add_argument("--ota-test-secs", type=float, default=60, help="how long the radio tests a new firmware before it goes back")
    p.add_argument("--ota-reboot-delay", type=float, default=2, help="seconds from a staged image to the restart")
    p.add_argument("--ota-drop-at", type=int, default=0, help="drop the tunnel once when this many bytes are received")
    p.add_argument("--ota-tamper", action="store_true", help="damage one received byte once (the hash check must catch it)")
    p.add_argument("--status-every", type=float, default=3.0, help="seconds between status updates (the worker uses 10)")
    args = p.parse_args()
    radio = FakeRadio()
    radio.plain = args.plain
    if args.ota_key:
        major, minor, patch = (int(x) for x in args.ota_version.split("."))
        radio.ota = FakeOta(args.ota_key, args.ota_board, major << 16 | minor << 8 | patch, args.ota_test_secs, args.ota_reboot_delay,
                            args.ota_drop_at, args.ota_tamper)
    if args.kiss_only:
        if not args.server:
            p.error("--kiss-only needs --server")
        threading.Thread(target=connect_like_a_gateway, args=(args, radio), daemon=True).start()
        while True:
            time.sleep(0.5)
            radio.tick()
    if args.server:
        threading.Thread(target=connect_like_a_gateway, args=(args,), daemon=True).start()
    Worker(args.data, args.id, radio, args.plain, args.status_every).run()


if __name__ == "__main__":
    main()
