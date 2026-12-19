#!/usr/bin/env python3
"""Generate defaults.json (the 'Danish standard' preset) from docs/maybe/hybrid-repeater/meshguide-defaults.md.

Only plain "set <key> <value>" lines are taken. Lines with placeholders (<...>), per-neighbour tables
and per-site values (lat, lon, name, passwords) are left out on purpose. Usage:
  python gen_defaults.py [meshguide-defaults.md] [defaults.json]
"""
import json, re, sys, pathlib

here = pathlib.Path(__file__).resolve().parent
src = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else here.parents[5] / "docs/maybe/hybrid-repeater/meshguide-defaults.md"
dst = pathlib.Path(sys.argv[2]) if len(sys.argv) > 2 else here.parent / "defaults.json"

settings, notes = {}, []
for line in src.read_text(encoding="utf-8").splitlines():
    m = re.match(r"^set (\S+) ([^\s<#/][^\s#]*)\s*(#.*)?$", line)
    if not m:
        continue
    key, val, comment = m.group(1), m.group(2), (m.group(3) or "").lstrip("# ").strip()
    if key == "radio":
        key = "radio"
    settings[key] = val
    if "CONFLICT" in comment:
        notes.append(f"{key}: {comment}")

doc = {
    "name": "da-standard",
    "title": "Danish standard repeater settings",
    "source": "https://meshguide.dk/#/repeater/usb (scratch note meshguide-defaults.md)",
    "settings": settings,
    # Not in the source: do not invent them. The user must choose.
    "unset": {
        "tx": "TX power not found on the meshguide page; left unset on purpose.",
        "repeat": "repeat on/off recommendation not found; a repeater normally keeps it on.",
        "name": "name convention not found (max 31 bytes, no [ ] \\ : , ? *).",
        "password": "admin password: choose your own (max 15 characters).",
        "lat": "per site", "lon": "per site", "owner.info": "contact / antenna / power / install",
        "regions": "fw >= 1.16: eu(parent *), europe(parent *), dk(parent eu), default region dk, plus dk-<city> / dkNNNN layers; not imported yet",
    },
    "delay_by_neighbours": [
        {"neighbours": "0", "rxdelay": 2, "txdelay": 1.0, "direct.txdelay": 0.4},
        {"neighbours": "3", "rxdelay": 3, "txdelay": 1.2, "direct.txdelay": 0.6},
        {"neighbours": "12+", "rxdelay": 8, "txdelay": 2.0, "direct.txdelay": 0.9},
    ],
    "note": "Neighbour = SNR > 0 heard in the last 7 days. Rows between the three listed were not captured. "
            "UNRESOLVED: flood.advert.interval is 48 on the defaults page but lib/checks.js accepts 60..85; "
            "upstream firmware accepts 0 or 3..168 hours. 48 is kept until the user decides. " + " | ".join(notes),
}
dst.write_text(json.dumps(doc, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
print("wrote", dst, "with", len(settings), "settings")
