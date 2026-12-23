"""Shared helpers: git, TSV files, hashing, paths."""
import hashlib
import json
import os
import re
import subprocess
from pathlib import Path

CLASSES = ("code", "third-party", "generated", "copy", "data", "documentation")
WORD = re.compile(r"[A-Za-z_][A-Za-z0-9_]*")


class CodemapError(Exception):
    pass


def git(root, *args, check=True, binary=False):
    proc = subprocess.run(["git", "-C", str(root), "-c", "core.quotepath=off", *args],
                          capture_output=True)
    if check and proc.returncode != 0:
        raise CodemapError("git %s: %s" % (" ".join(args), proc.stderr.decode("utf-8", "replace").strip()))
    if binary:
        return proc.stdout if proc.returncode == 0 else None
    return proc.stdout.decode("utf-8", "replace") if proc.returncode == 0 else None


def tracked_files(root):
    return [f for f in git(root, "ls-files", "-z").split("\0") if f]


def read_text(root, path):
    """File text with line endings normalised to LF."""
    data = (Path(root) / path).read_bytes()
    return data.decode("utf-8-sig", "replace").replace("\r\n", "\n").replace("\r", "\n")


def split_lines(text):
    """Lines without terminators; a final newline does not start a new line."""
    if not text:
        return []
    lines = text.split("\n")
    if lines[-1] == "":
        lines.pop()
    return lines


def short_hash(text):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()[:12]


def glob_regex(pattern):
    """`**` matches across directories, `*` and `?` stay inside one."""
    out, i = [], 0
    while i < len(pattern):
        if pattern.startswith("**/", i):
            out.append("(?:.*/)?")
            i += 3
        elif pattern.startswith("**", i):
            out.append(".*")
            i += 2
        elif pattern[i] == "*":
            out.append("[^/]*")
            i += 1
        elif pattern[i] == "?":
            out.append("[^/]")
            i += 1
        else:
            out.append(re.escape(pattern[i]))
            i += 1
    return re.compile("".join(out) + r"\Z")


def _esc(value):
    return str(value).replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")


def _unesc(value):
    return re.sub(r"\\([\\tn])", lambda m: {"t": "\t", "n": "\n", "\\": "\\"}[m.group(1)], value)


def read_tsv(file, columns):
    """Rows as dicts. Lines starting with # and the header line are skipped."""
    file = Path(file)
    if not file.exists():
        return []
    rows = []
    header = "\t".join(columns)
    for line in split_lines(file.read_text(encoding="utf-8-sig").replace("\r\n", "\n")):
        if not line.strip() or line.startswith("#") or line.rstrip() == header:
            continue
        cells = [_unesc(c) for c in line.split("\t")]
        cells += [""] * (len(columns) - len(cells))
        rows.append(dict(zip(columns, cells)))
    return rows


def write_tsv(file, columns, rows, comment=""):
    file = Path(file)
    file.parent.mkdir(parents=True, exist_ok=True)
    out = ["# " + c for c in comment.splitlines()]
    out.append("\t".join(columns))
    for row in rows:
        out.append("\t".join(_esc(row.get(c, "")) for c in columns).rstrip("\t"))
    write_atomic(file, "\n".join(out) + "\n")


def write_atomic(file, text):
    file = Path(file)
    file.parent.mkdir(parents=True, exist_ok=True)
    tmp = file.with_name(file.name + ".tmp")
    tmp.write_bytes(text.encode("utf-8"))
    os.replace(tmp, file)


def read_json(file, default):
    try:
        return json.loads(Path(file).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return default


def cut(lines, limit):
    if len(lines) <= limit:
        return lines
    return lines[:limit] + ["... and %d more" % (len(lines) - limit)]
