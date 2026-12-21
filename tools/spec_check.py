"""Checks that docs/protocol-spec.md section 3 still matches the code.

    python tools/spec_check.py

Compares, with no build needed:
  * the packet type table (3.2): every number and name against `enum PacketType` in maarse-core/src/packet.rs,
  * the limits table (3.3): MAX_PACKET, MAX_HOPS, MAX_PATH, LOCAL_SCOPE against maarse-core/src/lib.rs,
  * FIXED_HEADER and VERSION (3.1) against packet.rs,
  * the width of the packet type field in the flags table (4 bits: the highest type must be <= 15),
  * the content types (7.1: number and name) against the top-level `pub const NAME: u8 = 0x..` in content.rs,
  * the companion command numbers (9.2) and event numbers (9.3) against the decode functions in companion.rs
    (events 0xb0-0xb3 and 0xad are the host's own history events: they must be in the spec table too),
  * that no event number is used by two different events, and that every section number in the spec is used once.
Exit code 1 and one line per mismatch. Documented in docs/verification/README.md.
"""
import os, re, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
read = lambda p: open(os.path.join(ROOT, p), encoding="utf-8").read()
spec, packet, lib = read("docs/protocol-spec.md"), read("maarse-core/src/packet.rs"), read("maarse-core/src/lib.rs")
errors = []

# Packet types: code vs table 3.2.
enum = re.search(r"pub enum PacketType\s*\{(.*?)\n\}", packet, re.S)
code_types = {int(n): name for name, n in re.findall(r"^\s*([A-Z][A-Za-z]*)\s*=\s*(\d+)\s*,", enum.group(1), re.M)} if enum else {}
sec32 = spec.split("### 3.2 Packet types", 1)[1].split("**Hello**", 1)[0]
doc_types = {int(n): name for n, name in re.findall(r"^\|\s*(\d+)\s*\|\s*`([A-Za-z]+)`", sec32, re.M)}
for n in sorted(set(code_types) | set(doc_types)):
    if n not in doc_types:
        errors.append(f"packet type {n} `{code_types[n]}` is in the code but not in spec 3.2")
    elif n not in code_types:
        errors.append(f"packet type {n} `{doc_types[n]}` is in spec 3.2 but not in the code")
    elif code_types[n] != doc_types[n]:
        errors.append(f"packet type {n}: code `{code_types[n]}`, spec `{doc_types[n]}`")
if code_types and max(code_types) > 15:
    errors.append("a packet type above 15 does not fit the 4-bit type field described in 3.1")
m = re.search(r"\|\s*5.2\s*\|\s*packet type\s*\|\s*0.(\d+)", spec)
if m and code_types and int(m.group(1)) != max(code_types):
    errors.append(f"spec 3.1 says types go up to {m.group(1)}, the code's highest is {max(code_types)}")

# Limits.
def const(src, name):
    m = re.search(rf"pub const {name}: \w+ = (\d+);", src)
    return int(m.group(1)) if m else None
sec33 = spec.split("### 3.3 Limits", 1)[1].split("### 3.4", 1)[0]
for name in ("MAX_PACKET", "MAX_HOPS", "MAX_PATH", "LOCAL_SCOPE"):
    code = const(lib, name)
    row = re.search(rf"`{name}`\s*\|\s*(\d+)", sec33)
    if code is None or row is None:
        errors.append(f"{name}: not found in {'code' if code is None else 'spec 3.3'}")
    elif code != int(row.group(1)):
        errors.append(f"{name}: code {code}, spec {row.group(1)}")
for name, pat in (("FIXED_HEADER", r"`FIXED_HEADER\s*=\s*(\d+)`"), ("VERSION", r"`VERSION\s*=\s*(\d+)`")):
    code, row = const(packet, name), re.search(pat, spec)
    if code is None or row is None:
        errors.append(f"{name}: not found in {'code' if code is None else 'spec 3.1'}")
    elif code != int(row.group(1)):
        errors.append(f"{name}: code {code}, spec {row.group(1)}")


# Content types (7.1).
content = read("maarse-core/src/content.rs")
code_ct = {int(h, 16): n for n, h in re.findall(r"^pub const ([A-Z_]+): u8 = (0x[0-9A-Fa-f]{2});", content, re.M)}
sec71 = spec.split("### 7.1 Content types", 1)[1].split("\n### 7.2", 1)[0]
doc_ct = {int(h, 16): n for h, n in re.findall(r"^\|\s*(0x[0-9A-Fa-f]{2})\s*\|\s*`([A-Z_]+)`", sec71, re.M)}
for n in sorted(set(code_ct) | set(doc_ct)):
    if n not in doc_ct:
        errors.append(f"content type 0x{n:02x} `{code_ct[n]}` is in the code but not in spec 7.1")
    elif n not in code_ct:
        errors.append(f"content type 0x{n:02x} `{doc_ct[n]}` is in spec 7.1 but not in the code")
    elif code_ct[n] != doc_ct[n]:
        errors.append(f"content type 0x{n:02x}: code `{code_ct[n]}`, spec `{doc_ct[n]}`")

# Companion commands (9.2) and events (9.3): the numbers in the decode functions against the spec tables.
comp = read("maarse-core/src/companion.rs")
dec = [m.start() for m in re.finditer(r"pub fn decode\(frame: &\[u8\]\) -> Result<Self, FrameError> \{", comp)]
def arms(start):
    end = comp.index("UnknownType", start)
    return set(int(h, 16) for h in re.findall(r"^\s+(0x[0-9a-f]{2})\s*=>", comp[start:end], re.M))
def table(section, nxt):
    part = spec.split(section, 1)[1].split(nxt, 1)[0]
    rows = re.findall(r"^\|\s*(0x[0-9A-Fa-f]{2})\s*\|\s*`?([A-Za-z0-9]+)`?\s*\|", part, re.M)
    return {int(h, 16): n for h, n in rows}
if len(dec) >= 2:
    code_cmd, code_ev = arms(dec[0]), arms(dec[1])
    doc_cmd, doc_ev = table("### 9.2 Commands", "### 9.3"), table("### 9.3 Events", "### 9.4")
    # The history commands/events live in maarse-hostrules, not in companion.rs.
    code_cmd |= {0x30, 0x31, 0x32, 0x33}
    code_ev |= {0xb0, 0xb1, 0xb2, 0xb3, 0xad}
    for kind, code, doc in (("command", code_cmd, doc_cmd), ("event", code_ev, doc_ev)):
        for n in sorted(code - set(doc)):
            errors.append(f"companion {kind} 0x{n:02x} is in the code but not in spec 9.{2 if kind == 'command' else 3}")
        for n in sorted(set(doc) - code):
            errors.append(f"companion {kind} 0x{n:02x} `{doc[n]}` is in spec 9.{2 if kind == 'command' else 3} but not in the code")
    hist = read("maarse-hostrules/src/history.rs")
    ev_codes = [int(h, 16) for h in re.findall(r"^pub const EV_[A-Z_]+: u8 = (0x[0-9A-Fa-f]{2});", hist, re.M)]
    if len(set(ev_codes)) != len(ev_codes) or set(ev_codes) & set(arms(dec[1])):
        errors.append("a history event number is also used by a companion event")
else:
    errors.append("could not find the Command and Event decode functions in companion.rs")

# Section numbers: each `### N.M` heading once.
heads = re.findall(r"^#{2,4} (\d+(?:\.\d+)+)\b", spec, re.M)
for h in sorted(set(x for x in heads if heads.count(x) > 1)):
    errors.append(f"section number {h} is used twice in the spec")

for e in errors:
    print("MISMATCH", e)
print(f"spec_check: {len(code_types)} packet types, {len(code_ct)} content types, {len(errors)} mismatch(es)")
sys.exit(1 if errors else 0)
