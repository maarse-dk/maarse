"""The lookup commands: show, find, impact, flow, file."""
import re

from .common import CodemapError, cut
from .graph import simple_name
from .index import key, label
from .register import Register, description, status


def lookup(index, name):
    """Pieces for `path::qualname`, `qualname`, `module::name` or a plain name."""
    want, _, ordinal = name.partition("#")
    pool = [p for p in index.pieces if p["kind"] not in ("top", "file")]
    for test in (
            lambda p: label(p) == want,
            lambda p: p["qualname"] == want,
            lambda p: "::" in want and label(p).endswith("/" + want),
            lambda p: "::" in want and _module_name(p) == want,
            lambda p: p["name"] == want,
            lambda p: "." in want and p["qualname"].replace("::", ".") == want):
        found = [p for p in pool if test(p)]
        if found:
            break
    else:
        raise CodemapError("nothing is called %s; try: find %s" % (name, name))
    if ordinal:
        found = [p for p in found if str(p["ordinal"]) == ordinal]
    return found


def _module_name(piece):
    stem = piece["path"].rsplit("/", 1)[-1].rsplit(".", 1)[0]
    return "%s::%s" % (stem, piece["qualname"])


def one(index, name):
    found = lookup(index, name)
    if len(found) > 1:
        lines = ["%s#%d  line %d" % (label(p), p["ordinal"], p["sig"]) for p in found]
        raise CodemapError("%s is ambiguous:\n%s" % (name, "\n".join(cut(lines, 20))))
    return found[0]


def doc_comment(index, piece):
    """The text of the comment directly above the signature."""
    out = []
    for line in index.text(piece["path"])[piece["start"] - 1:piece["sig"] - 1]:
        match = re.match(r"\s*(?:///?!?|/\*\*?|\*/|\*|#(?!\[))\s?(.*)", line)
        if match:
            out.append(match.group(1).replace("*/", "").strip())
    if index.files[piece["path"]]["lang"] == "python":
        body = "\n".join(index.text(piece["path"])[piece["sig"] - 1:piece["end"]])
        match = re.search(r':\s*\n\s*[rbu]*("""|\'\'\')(.*?)\1', body, re.S)
        if match:
            out += [l.strip() for l in match.group(2).strip().splitlines()]
    return " ".join(x for x in out if x)


def signature(index, piece):
    out = []
    for line in index.text(piece["path"])[piece["sig"] - 1:min(piece["end"], piece["sig"] + 7)]:
        cut_at = re.search(r"\s*\{\s*(//.*)?$", line)
        if cut_at:
            out.append(line[:cut_at.start()])
            break
        out.append(line.rstrip())
        if line.rstrip().endswith((";", ":", "=>")):
            break
    return [l for l in out if l.strip()]


def _wrap(head, text, width=68, limit=6):
    words, lines, current = text.split(), [], ""
    for word in words:
        if current and len(current) + len(word) + 1 > width:
            lines.append(current)
            current = word
        else:
            current = (current + " " + word).strip()
    lines.append(current)
    return ["%-7s%s" % (head if i == 0 else "", l) for i, l in enumerate(cut(lines, limit))]


def show(index, graph, name, blind=False):
    """`blind`: without what was recorded or written about it, for the second reader."""
    found = lookup(index, name)
    if len(found) > 3:
        lines = ["%s#%d  line %d" % (label(p), p["ordinal"], p["sig"]) for p in found]
        return ["%d pieces are called %s:" % (len(found), name)] + cut(lines, 20)
    out = []
    for piece in found:
        if out:
            out.append("")
        out += _show_one(index, graph, piece, blind)
    return out


def _code_only(index, piece):
    """The numbered code of a piece without its comments, so that the second reader
    can look up called code without seeing what was written about it."""
    from .batches import comment_lines
    lines = index.lines_of(piece)
    hidden = comment_lines([t for _, t in lines], index.files[piece["path"]]["lang"])
    shown = ["%5d| %s" % (n, t) for i, (n, t) in enumerate(lines) if i not in hidden and t.strip()]
    return ["CODE"] + cut(shown, 120)


def _show_one(index, graph, piece, blind=False):
    k = key(piece)
    record = description(index.root, piece) or {}
    row = Register(index.root).rows.get(k)
    number = "#%d" % piece["ordinal"] if piece["ordinal"] > 1 else ""
    out = ["%-38s lines %d-%d   hash %s" % (label(piece) + number, piece["start"], piece["end"], piece["hash"])]
    out += signature(index, piece)
    if blind:
        record = {}
        out += _code_only(index, piece)
    else:
        out += _wrap("WHAT", record.get("what") or doc_comment(index, piece) or "not described yet")
        why = row["why_source"] if row else ""
        out += _wrap("WHY", "Source: %s" % why if why else "not recorded yet")
    fails = (record.get("exits") or {}).get("errors")
    if fails:
        out += _wrap("FAILS", "; ".join(fails))
    if piece["cfg"]:
        out += _wrap("ONLY", piece["cfg"])
    if piece["entry"]:
        out += _wrap("ENTRY", piece["entry"])

    calls, unsure = [], {}
    for callee, (how, line) in sorted(graph.edges.get(k, {}).items(), key=lambda i: i[1][1]):
        target = index.by_key[callee]
        if how == "unknown":
            unsure.setdefault(simple_name(target), []).append(target)
        else:
            calls.append("%s  %s:%d  [%s]" % (target["qualname"], target["path"], target["sig"], how))
    calls += ["%s  %s  [unknown]" % (n, "one of %d functions with that name" % len(t) if len(t) > 1 else
                                     "may be %s:%d" % (t[0]["path"], t[0]["sig"])) for n, t in sorted(unsure.items())]
    calls += ["%s  [local]" % n for n in sorted({n for n, _ in graph.local.get(k, [])})]
    calls += ["%s  [outside]" % n for n in sorted({n for n, _ in graph.outside.get(k, [])})]
    out += _list("CALLS", cut(calls, 15))
    callers, tests, possible = [], [], 0
    for caller, (how, line) in sorted(graph.callers.get(k, {}).items()):
        source = index.by_key[caller]
        if source["test"]:
            tests.append("%s  %s:%d%s" % (source["qualname"], source["path"], source["sig"],
                                          "  [unknown]" if how == "unknown" else ""))
        elif how == "unknown":
            possible += 1
        else:
            callers.append("%s  %s:%d  [%s]" % (source["qualname"], source["path"], line, how))
    callers = cut(callers, 12)
    if possible:
        callers.append("%d more may call it (the name is ambiguous)" % possible)
    out += _list("CALLED BY", callers)
    out += _list("TESTED BY", cut(tests, 8))
    spec = _spec(index, piece)
    if spec:
        out += _list("SPEC", spec)
    out += _wrap("STATUS", "%s     unknown calls: %d" % (status(row, piece), graph.unknown.get(k, 0)))
    return out


def _list(head, items):
    if not items:
        return ["%-11s-" % head]
    return ["%-11s%s" % (head if i == 0 else "", item) for i, item in enumerate(items)]


def _spec(index, piece):
    name = re.split(r"::|\.", piece["name"])[-1]
    out = []
    if len(name) < 6:
        return out
    pattern = re.compile(r"\b%s\b" % re.escape(name))
    for path in index.files:
        if path.startswith("docs/") and path.endswith("spec.md"):
            out += ["%s, line %d" % (path, n) for n, l in enumerate(index.text(path), 1) if pattern.search(l)]
    return out[:3]


def find(index, words):
    words = [w.lower() for w in words]
    scored = []
    for piece in index.pieces:
        if piece["kind"] in ("top", "file", "anon"):
            continue
        record = description(index.root, piece) or {}
        fields = ((piece["qualname"].lower(), 4), (piece["path"].lower(), 2),
                  ((record.get("what", "") + " " + doc_comment(index, piece)).lower(), 1))
        hits = [max([weight for text, weight in fields if word in text] or [0]) for word in words]
        if any(hits):
            # Pieces with more of the words come first; a question rarely has all its words in one function.
            scored.append((-sum(1 for h in hits if h), -sum(hits), piece["test"], label(piece), piece["sig"],
                           record.get("what") or doc_comment(index, piece)))
    scored.sort()
    lines = ["%s:%d  %s" % (name, sig, text[:70]) for _, _, _, name, sig, text in scored]
    return cut(lines, 20) or ["nothing found"]


def impact(index, graph, name):
    """Goes up through callers that are certain enough; ambiguous ones are only counted."""
    start = one(index, name)
    seen, level, out, depth, possible = {key(start)}, [key(start)], [], 0, set()
    while level:
        depth += 1
        following = []
        for k in level:
            for caller, (how, line) in sorted(graph.callers.get(k, {}).items()):
                if caller in seen:
                    continue
                if how == "unknown":
                    possible.add(caller)
                    continue
                seen.add(caller)
                following.append(caller)
                piece = index.by_key[caller]
                out.append("%d  %s:%d  [%s]%s" % (depth, label(piece), line, how, "  test" if piece["test"] else ""))
        level = following
    head = ["%s: %d callers in %d files" % (label(start), len(seen) - 1, len({k[0] for k in seen}))]
    if possible - seen:
        head.append("%d more may call one of them (ambiguous name, not followed)" % len(possible - seen))
    return head + cut(out, 40)


def flow(index, graph, source, target):
    """The shortest path; ambiguous calls are used only when there is no other way."""
    starts = [key(p) for p in lookup(index, source)]
    ends = {key(p) for p in lookup(index, target)}
    for allow_unknown in (False, True):
        came = {k: None for k in starts}
        todo = list(starts)
        for k in todo:
            if k in ends:
                path = []
                while k:
                    path.append(k)
                    k = came[k][0] if came[k] else None
                out = []
                for step in reversed(path):
                    piece = index.by_key[step]
                    how = "  [%s, called at line %d]" % (came[step][1], came[step][2]) if came[step] else ""
                    out.append("%s:%d%s" % (label(piece), piece["sig"], how))
                return out
            for callee, (how, line) in sorted(graph.edges.get(k, {}).items()):
                if callee not in came and (allow_unknown or how != "unknown"):
                    came[callee] = (k, how, line)
                    todo.append(callee)
    return ["no path from %s to %s" % (source, target)]


def file_listing(index, path):
    path = path.replace("\\", "/")
    matches = [path] if path in index.files else [p for p in index.files if p.endswith("/" + path)]
    if len(matches) != 1:
        raise CodemapError("%s: %s" % (path, "not tracked" if not matches else "ambiguous: " + ", ".join(matches[:8])))
    path = matches[0]
    entry = index.files[path]
    register = Register(index.root)
    out = ["%s  %s  %d lines  %d pieces" % (path, entry["class"], entry["nlines"], len(entry["pieces"]))]
    for piece in entry["pieces"]:
        first = signature(index, piece)[:1] if piece["kind"] not in ("top", "file") else []
        out.append("%5d-%-5d %-8s %-7s %s  %s" % (
            piece["start"], piece["end"], piece["kind"], status(register.rows.get(key(piece)), piece),
            piece["qualname"], (first[0].strip()[:70] if first else "")))
    return out
