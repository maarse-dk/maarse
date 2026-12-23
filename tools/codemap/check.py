"""`check`, `stats` and `verify-comments`."""
import re
from collections import Counter

from .batches import comment_lines
from .common import git, read_text, split_lines
from .graph import Graph, check_dead
from .index import key, label
from .register import Register, required, status

RELIES = re.compile(r"<!--\s*relies:(.*?)-->", re.S)


def check(index, branch=False):
    """(failures, warnings)."""
    fail, warn = [], []
    for path, entry in index.files.items():
        if entry["class"] is None:
            fail.append("unclassified file: %s" % path)
        for error in entry["errors"]:
            fail.append("parse: %s: %s" % (path, error))
        if entry["class"] == "code" and sum(p["nlines"] for p in entry["pieces"]) != entry["nlines"]:
            fail.append("line without an owner: %s" % path)
        if entry["class"] == "copy":
            source = index.root / entry["source"]
            if not source.is_file():
                fail.append("copy source missing: %s -> %s" % (path, entry["source"]))
            elif source.read_bytes() != (index.root / path).read_bytes():
                fail.append("copy differs: %s is not %s" % (path, entry["source"]))

    register = Register(index.root)
    components = index.components
    for piece in index.pieces:
        comp = piece["comp"]
        if comp and components.state(comp) != "pending" and required(index, piece) and key(piece) not in register.rows:
            fail.append("not in the register: %s (run scan)" % label(piece))
    for k, row in sorted(register.rows.items()):
        comp = register.where[k]
        state = components.state(comp)
        if state == "pending":
            continue
        piece = index.by_key.get(k)
        if not piece:
            fail.append("register row for a piece that is gone: %s::%s (run scan)" % k[:2])
            continue
        if state != "finished":
            continue
        now = status(row, piece)
        good = now == "checked" or (piece["test"] and now == "read")
        if not good:
            (warn if branch else fail).append("%s in finished component %s: %s" % (now, comp, label(piece)))
    if components.rows:
        for path, entry in index.files.items():
            if entry["class"] == "code" and components.of(path) is None:
                fail.append("code file without a component: %s" % path)

    fail += _pages(index)
    graph = Graph(index, exact=False)
    fail += graph.link_errors
    results = graph.dead()
    dead = check_dead(index, results)
    if dead is None:
        count = sum(1 for _, v in results if v == "dead")
        warn.append("docs/code/dead.tsv does not exist yet; %d dead functions are not checked" % count)
    else:
        fail += dead
    return fail, warn


def _pages(index):
    fail = []
    for comp in index.components.by_name:
        page = index.root / "docs/code" / (comp + ".md")
        if not page.is_file():
            continue
        for block in RELIES.findall(page.read_text(encoding="utf-8")):
            for item in filter(None, (i.strip() for i in block.split(","))):
                ref, _, digest = item.rpartition("@")
                path, _, qual = ref.partition("::")
                found = [p for p in index.by_path.get(path, []) if p["qualname"] == qual]
                if not found:
                    fail.append("%s.md: broken name %s" % (comp, item))
                elif digest not in [p["hash"] for p in found]:
                    fail.append("%s.md: %s changed (now %s)" % (comp, ref, found[0]["hash"]))
    return fail


def stats(index):
    register = Register(index.root)
    out = ["tracked files: %d" % len(index.files)]
    classes = Counter(e["class"] or "unclassified" for e in index.files.values())
    out += ["  %-14s %5d" % item for item in sorted(classes.items())]

    def row(name, files, pieces, tested=True):
        functions = [p for p in pieces if p["kind"] == "function"]
        states = Counter(status(register.rows.get(key(p)), p) for p in pieces if required(index, p))
        return "%-16s %6d %8d %9d %6d %7d %7d %6d" % (
            name, len(files), sum(index.files[f]["nlines"] for f in files), len(functions),
            sum(1 for p in functions if p["test"]), states["read"], states["checked"], states["stale"])

    head = "%-16s %6s %8s %9s %6s %7s %7s %6s" % (
        "", "files", "lines", "functions", "tests", "read", "checked", "stale")
    code = {p: e for p, e in index.files.items() if e["class"] == "code"}
    phases = {}
    out += ["", head]
    for comp in index.components.rows:
        files = [p for p in code if index.components.of(p) == comp["name"]]
        phases.setdefault(comp["phase"], []).extend(files)
        out.append(row(comp["name"], files, [p for f in files for p in code[f]["pieces"]]))
    out += ["", head]
    for phase, files in sorted(phases.items()):
        out.append(row("phase " + phase, files, [p for f in files for p in code[f]["pieces"]]))
    out.append(row("all code", list(code), index.pieces))
    kinds = Counter(p["kind"] for p in index.pieces)
    out += ["", "pieces: " + ", ".join("%s %d" % item for item in sorted(kinds.items()))]
    out.append("parse errors: %d in %d files" % (
        sum(len(e["errors"]) for e in index.files.values()),
        sum(1 for e in index.files.values() if e["errors"])))
    return out


def verify_comments(index, base):
    """Files whose change since `base` is more than comments and layout."""
    if git(index.root, "rev-parse", "--verify", base + "^{commit}", check=False) is None:
        return ["unknown revision: %s" % base]
    changed = [f for f in git(index.root, "diff", "--name-only", "--no-renames", "-z", base, "--").split("\0") if f]
    out = []
    for path in changed:
        row = index.classifier.row(path)
        cls = row["class"] if row else None
        if cls == "documentation" or path.startswith("docs/code/"):
            continue
        old = git(index.root, "show", "%s:%s" % (base, path), check=False, binary=True)
        here = index.root / path
        if old is None or not here.is_file():
            out.append("added or deleted: %s" % path)
            continue
        if cls == "copy":
            continue  # `check` compares it with its source
        if cls != "code":
            out.append("not a code file: %s" % path)
            continue
        before = old.decode("utf-8-sig", "replace").replace("\r\n", "\n")
        after = read_text(index.root, path)
        if _bare(index, path, before) != _bare(index, path, after):
            out.append("code changed: %s" % path)
    return out


def _bare(index, path, text):
    if index.lang(path) != "other":
        return index.parsers.strip_comments(path, text)
    lines = split_lines(text)
    hidden = comment_lines(lines, "other")
    return "\n".join(l.rstrip() for i, l in enumerate(lines)
                     if l.strip() and (i not in hidden or l.startswith("#!")))
