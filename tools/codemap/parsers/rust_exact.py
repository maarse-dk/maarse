"""Exact Rust call edges from `rust-analyzer scip`.

edges(root) covers the workspace and the firmware crates that load on this
machine. Cargo runs started here use target/codemap/cargo of the given root.
A function edge is (line of the use) -> (line of the definition's name).
"""

import os
import shutil
import sys
import tempfile

from . import common


def _say(message):
    print("rust_exact: " + message, file=sys.stderr)


# ---- the parts of the SCIP protobuf that are needed ----

def _varint(data, i):
    value = shift = 0
    while True:
        byte = data[i]
        i += 1
        value |= (byte & 0x7F) << shift
        if not byte & 0x80:
            return value, i
        shift += 7


def _fields(data):
    """(field number, value) pairs; value is an int or a memoryview."""
    i, end = 0, len(data)
    while i < end:
        key, i = _varint(data, i)
        wire = key & 7
        if wire == 0:
            value, i = _varint(data, i)
        elif wire == 2:
            size, i = _varint(data, i)
            value, i = data[i:i + size], i + size
        elif wire == 5:
            value, i = data[i:i + 4], i + 4
        elif wire == 1:
            value, i = data[i:i + 8], i + 8
        else:
            raise ValueError(f"unknown protobuf wire type {wire}")
        yield key >> 3, value


def _occurrence(data):
    line, symbol, roles = None, "", 0
    for number, value in _fields(data):
        if number == 1:              # range: packed [line, column, ...]
            line = value if isinstance(value, int) else _varint(value, 0)[0]
        elif number == 2:
            symbol = bytes(value).decode("utf-8", "replace")
        elif number == 3:
            roles = value
    return line, symbol, roles


def _documents(data):
    for number, value in _fields(data):
        if number != 2:
            continue
        path, occurrences = "", []
        for n, v in _fields(value):
            if n == 1:
                path = bytes(v).decode("utf-8", "replace").replace("\\", "/")
            elif n == 2:
                occurrences.append(_occurrence(v))
        yield path, occurrences


def index_edges(data, prefix=""):
    """Edges of one SCIP index. prefix is the folder of the crate in the repository."""
    definitions, uses = {}, []
    for path, occurrences in _documents(memoryview(data)):
        if path.startswith("../") or os.path.isabs(path):
            continue
        path = prefix + path
        for line, symbol, roles in occurrences:
            # functions and methods end in "()."; locals start with "local "
            if line is None or not symbol.endswith(")."):
                continue
            if roles & 1:
                definitions.setdefault(symbol, set()).add((path, line + 1))
            else:
                uses.append((path, line + 1, symbol))
    out = set()
    for path, line, symbol in uses:
        targets = definitions.get(symbol, ())
        if len(targets) == 1:     # several definitions under one symbol are not exact
            to_path, to_line = next(iter(targets))
            out.add((path, line, to_path, to_line))
    return out


def _scip(root, folder, target):
    """Runs rust-analyzer on one crate or workspace; returns the index bytes or None."""
    with tempfile.TemporaryDirectory() as tmp:
        output = os.path.join(tmp, "index.scip")
        env = dict(os.environ, CARGO_TARGET_DIR=target)
        # run inside the folder so that its .cargo/config and rust-toolchain apply
        done = common.run(["rust-analyzer", "scip", ".", "--output", output,
                           "--exclude-vendored-libraries"],
                          cwd=os.path.join(root, folder), env=env)
        if done.returncode or not os.path.exists(output):
            _say(f"{folder or 'workspace'}: skipped, rust-analyzer failed: "
                 f"{done.stderr.strip()[-600:]}")
            return None
        with open(output, "rb") as f:
            return f.read()


def _firmware_crates(root):
    """Folders below firmware/ with a Cargo.toml of their own."""
    base = os.path.join(root, "firmware")
    out = []
    for folder, dirs, files in os.walk(base):
        dirs[:] = [d for d in dirs if d not in ("target", "vendor", ".pio", "node_modules")]
        if "Cargo.toml" in files:
            out.append(os.path.relpath(folder, root).replace("\\", "/"))
            dirs[:] = []
    return sorted(out)


def edges(root):
    """[{"from_path","from_line","to_path","to_line"}]; [] with a message when
    rust-analyzer is missing. Set CODEMAP_FIRMWARE=0 to leave the firmware out."""
    if not shutil.which("rust-analyzer"):
        _say("rust-analyzer is not installed, no exact references")
        return []
    root = os.path.abspath(root)
    target = os.path.join(root, "target", "codemap", "cargo")
    folders = [""] if os.path.exists(os.path.join(root, "Cargo.toml")) else []
    if os.environ.get("CODEMAP_FIRMWARE", "1") != "0":
        folders += _firmware_crates(root)
    found = set()
    for folder in folders:
        free = shutil.disk_usage(root).free / 1e9
        if free < 8:
            _say(f"{folder or 'workspace'}: skipped, only {free:.0f} GB free")
            continue
        data = _scip(root, folder, target)
        if data is None:
            continue
        new = index_edges(data, folder + "/" if folder else "")
        _say(f"{folder or 'workspace'}: {len(new)} references")
        found |= new
    keys = ("from_path", "from_line", "to_path", "to_line")
    return [dict(zip(keys, edge)) for edge in sorted(found)]
