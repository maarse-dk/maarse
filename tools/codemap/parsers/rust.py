"""Rust, through the syn helper in parsers/rust_helper."""

import json
import os

from . import common

MANIFEST = os.path.join(common.HERE, "rust_helper", "Cargo.toml")


def build():
    """Builds the helper (a no-op when it is current). Returns (binary, error)."""
    target = common.work_dir("cargo")
    args = ["cargo", "build", "--release", "--quiet", "--manifest-path", MANIFEST]
    env = dict(os.environ, CARGO_TARGET_DIR=target)
    env.pop("RUSTFLAGS", None)
    try:
        done = common.run(args + ["--offline"], env=env)
        if done.returncode:
            done = common.run(args, env=env)     # fresh machine: fetch syn once
    except OSError as e:
        return None, f"cargo not found: {e}"
    if done.returncode:
        return None, "the Rust helper did not build: " + done.stderr.strip()[-2000:]
    name = "codemap-rust-parser" + (".exe" if os.name == "nt" else "")
    return os.path.join(target, "release", name), None


def parse(root, files):
    binary, error = build()
    if not error:
        done = common.run([binary], input=json.dumps({"root": os.path.abspath(root), "files": files}))
        if done.returncode == 0:
            return json.loads(done.stdout)
        error = "the Rust helper failed: " + done.stderr.strip()[-2000:]
    return {f: {"pieces": [], "errors": [error]} for f in files}
