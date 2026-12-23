"""Shared helpers of the parsers."""

import os
import re
import subprocess

HERE = os.path.dirname(os.path.abspath(__file__))
TOOL_DIR = os.path.dirname(HERE)                      # tools/codemap
REPO = os.path.dirname(os.path.dirname(TOOL_DIR))     # the repository of the tool


def work_dir(*parts):
    """target/codemap/... of the repository the tool lives in (not in git)."""
    path = os.path.join(REPO, "target", "codemap", *parts)
    os.makedirs(path, exist_ok=True)
    return path


def read(root, path):
    with open(os.path.join(root, path), encoding="utf-8-sig", errors="replace") as f:
        return f.read().replace("\r\n", "\n").replace("\r", "\n")


def line_count(text):
    return max(1, text.count("\n") + (0 if text.endswith("\n") or not text else 1))


def run(args, **kw):
    """Runs a helper program; output as text."""
    return subprocess.run(args, capture_output=True, text=True, encoding="utf-8",
                          errors="replace", **kw)


def call(name, line, kind="free", qual=None):
    return {"name": name, "qual": qual, "line": line, "kind": kind}


def piece(kind, name, qualname, start, sig, end, test=False, entry=None, cfg=None, calls=None):
    return {"kind": kind, "name": name, "qualname": qualname, "start": start, "sig": sig,
            "end": end, "test": test, "entry": entry, "cfg": cfg,
            "calls": [] if calls is None else calls}


def top_piece(lines, test=False):
    return piece("module", "<top>", "<top>", 1, 1, lines, test=test)


TEST_PATH = re.compile(
    r"(^|/)(tests?|androidTest|benches)/|(^|/)test_[^/]*$|_test\.[a-z]+$|Test\.kt$|_spec\.[a-z]+$")


def is_test_path(path):
    return bool(TEST_PATH.search(path))
