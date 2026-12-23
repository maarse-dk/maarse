"""Command line."""
import argparse
import contextlib
import os
import sys
import time
from pathlib import Path

from . import batches, check, commands
from .common import CodemapError, write_tsv
from .graph import DEAD_COLUMNS, Graph, dead_rows, scan_exact
from .index import Index, label
from .register import Register, sync


def build_parser():
    ap = argparse.ArgumentParser(prog="codemap", description="Code index, review register and checks.")
    ap.add_argument("--root", default=str(Path(__file__).resolve().parents[2]), help="repository to work on")
    sub = ap.add_subparsers(dest="command", required=True)

    def add(name, text):
        return sub.add_parser(name, help=text)

    add("scan", "build the index and update the register").add_argument(
        "--exact", action="store_true", help="also collect exact Rust references (slow)")
    p = add("show", "one function: what, calls, callers")
    p.add_argument("name")
    p.add_argument("--blind", action="store_true", help="without WHAT, WHY and FAILS (second reader)")
    add("find", "functions that have to do with some words").add_argument("words", nargs="+")
    add("impact", "what can break if it changes").add_argument("name")
    p = add("flow", "how to get from one function to another")
    p.add_argument("source")
    p.add_argument("target")
    add("file", "what is in a file").add_argument("path")
    p = add("next", "hand out a batch")
    p.add_argument("--component")
    p.add_argument("--role", choices=("read", "check"))
    p.add_argument("--max-bytes", type=int, default=45000)
    p.add_argument("--select", help="file with path or path::qualname lines")
    p.add_argument("--release", nargs="?", const="", metavar="BATCH", help="put batches back")
    add("record", "save the result of a batch").add_argument("file")
    add("check", "run the gate").add_argument(
        "--branch", action="store_true", help="only warn about unchecked pieces in finished components")
    p = add("dead", "unreachable functions")
    p.add_argument("--all", action="store_true", help="print every row")
    p.add_argument("--write", action="store_true", help="create the starting list docs/code/dead.tsv")
    add("verify-comments", "is the change since a revision comments only").add_argument("--base", required=True)
    add("stats", "counts per class, component and phase")
    return ap


@contextlib.contextmanager
def lock(root):
    """One writer at a time: two agents share the register and the handed-out list."""
    file = Path(root) / "target/codemap/lock"
    file.parent.mkdir(parents=True, exist_ok=True)
    for _ in range(600):
        try:
            os.close(os.open(file, os.O_CREAT | os.O_EXCL | os.O_WRONLY))
            break
        except (FileExistsError, PermissionError):
            time.sleep(0.5)
    else:
        raise CodemapError("another codemap command holds %s; delete it if none is running" % file)
    try:
        yield
    finally:
        file.unlink()


def main(argv=None):
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    args = build_parser().parse_args(argv)
    try:
        writes = args.command in ("scan", "next", "record")
        with lock(args.root) if writes else contextlib.nullcontext():
            code, lines = run(args, Index(args.root))
    except CodemapError as exc:
        print("codemap: %s" % exc, file=sys.stderr)
        return 1
    print("\n".join(lines))
    return code


def run(args, index):
    cmd = args.command
    if cmd == "scan":
        out = ["files: %d, pieces: %d, parsed now: %d" % (len(index.files), len(index.pieces), index.parsed_now)]
        counts = sync(index, Register(index.root))
        out.append("register: " + ", ".join("%s %d" % item for item in counts.items()))
        errors = sum(len(e["errors"]) for e in index.files.values())
        unclassified = sum(1 for e in index.files.values() if not e["class"])
        out.append("parse errors: %d, unclassified files: %d" % (errors, unclassified))
        if args.exact:
            out.append(scan_exact(index))
        return 0, out
    if cmd == "show":
        return 0, commands.show(index, Graph(index), args.name, args.blind)
    if cmd == "find":
        return 0, commands.find(index, args.words)
    if cmd == "impact":
        return 0, commands.impact(index, Graph(index), args.name)
    if cmd == "flow":
        return 0, commands.flow(index, Graph(index), args.source, args.target)
    if cmd == "file":
        return 0, commands.file_listing(index, args.path)
    if cmd == "next":
        if args.release is not None:
            return 0, [batches.release(index, args.release or None)]
        if not args.component or not args.role:
            raise CodemapError("next needs --component and --role")
        return 0, [batches.next_batch(index, args.component, args.role, args.max_bytes, args.select)]
    if cmd == "record":
        return 0, [batches.record(index, args.file)]
    if cmd == "check":
        fail, warn = check.check(index, args.branch)
        out = ["warning: " + w for w in warn[:30]] + fail[:60]
        if len(warn) > 30:
            out.append("... and %d more warnings" % (len(warn) - 30))
        if len(fail) > 60:
            out.append("... and %d more" % (len(fail) - 60))
        out.append("check %s: %d failures, %d warnings" % ("FAILED" if fail else "passed", len(fail), len(warn)))
        return (1 if fail else 0), out
    if cmd == "dead":
        results = Graph(index, exact=False).dead()
        out = []
        for verdict in ("dead", "maybe", "test-only"):
            found = [p for p, v in results if v == verdict]
            lines = ["  %s:%d" % (label(p), p["sig"]) for p in found]
            out.append("%s: %d" % (verdict, len(found)))
            out += lines if args.all or len(lines) <= 30 else lines[:30] + ["  ... and %d more" % (len(lines) - 30)]
        if args.write:
            file = index.root / "docs/code/dead.tsv"
            if file.exists():
                raise CodemapError("docs/code/dead.tsv exists; the list only shrinks, edit it by hand")
            write_tsv(file, DEAD_COLUMNS, dead_rows(results))
            out.append("written: %s" % file)
        return 0, out
    if cmd == "verify-comments":
        out = check.verify_comments(index, args.base)
        return (1 if out else 0), out or ["comments only"]
    if cmd == "stats":
        return 0, check.stats(index)
    raise CodemapError("unknown command %s" % cmd)
