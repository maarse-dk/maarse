"""The call graph and the dead-code analysis."""
import re
from collections import defaultdict
from pathlib import Path

from .common import WORD, read_json, read_text, read_tsv, split_lines, write_atomic
from .index import LANG_GROUP, key, label

LINK_COLUMNS = ("from", "to", "label", "line", "note")
DEAD_COLUMNS = ("path", "qualname", "verdict", "reason")
CALLABLE = ("function", "macro")
# Method names that the standard libraries also use: a name match alone says nothing.
COMMON = frozenset("""add all any apply as_ref clear clone close collect contains count default drop
    eq extend fill filter find finish first flush fmt from get hash insert into is_empty iter join key
    last len load lock map max min new next open parse pop push put read recv remove replace reset run
    send set sort split start stop take to_string update value wait write forEach then slice splice
    toString addEventListener trim""".split())


def simple_name(piece):
    return re.split(r"::|\.", piece["name"])[-1].rstrip("!")


class Graph:
    """edges[caller key] = {callee key: (label, line)}; outside[caller key] = [(name, line)];
    local[caller key] = [(name, line)]: calls of a local closure or function value, which is no piece."""

    def __init__(self, index, exact=True):
        self.index = index
        self.edges = defaultdict(dict)
        self.callers = defaultdict(dict)
        self.outside = defaultdict(list)
        self.local = defaultdict(list)
        self.unknown = defaultdict(int)
        self.link_errors = []
        self.names = defaultdict(list)  # (language group, name) -> callable pieces
        for piece in index.pieces:
            if piece["kind"] in CALLABLE:
                self.names[(self.group(piece["path"]), simple_name(piece))].append(piece)
                parts = re.split(r"::|\.", piece["qualname"])
                if simple_name(piece) == "constructor" and len(parts) > 1:  # `new Name(..)` calls it
                    self.names[(self.group(piece["path"]), parts[-2])].append(piece)
        if exact:  # not for dead code: a machine without rust-analyzer must get the same answer
            self._exact()
        for piece in index.pieces:
            for call in piece["calls"]:
                self._resolve(piece, call)
        self._jni_wasm()
        self._links()

    def group(self, path):
        return LANG_GROUP[self.index.files[path]["lang"]]

    def add(self, caller, callee, how, line):
        a, b = key(caller), key(callee)
        rank = {"exact": 0, "link": 1, "said": 2, "name": 3, "unknown": 4}
        old = self.edges[a].get(b)
        if old is None or rank[how] < rank[old[0]]:
            self.edges[a][b] = (how, line)
            self.callers[b][a] = (how, line)

    def candidates(self, piece, call):
        """(all candidates, the narrowed ones, whether the source says which class is meant)."""
        name = call["name"].rstrip("!")
        group = self.group(piece["path"])
        found = self.names.get((group, name), [])
        if not piece["test"]:  # production code does not call test code
            found = [c for c in found if not c["test"]]
        if group == "rust" and call.get("kind") in ("free", "method"):
            method = call["kind"] == "method"  # `x.f()` needs a method, `f()` cannot be one
            found = [c for c in found if _is_method(c) == method]
        qual = call.get("qual") or ""
        parts = [p for p in re.split(r"::|\.", qual)[:-1] if p]
        if parts in (["this"], ["self"]) and call.get("kind") in ("method", "ref"):
            own = self._own_class(piece, found, group)
            return found, own or found, bool(own)
        if call.get("kind") == "method":
            named = self._named_class(piece, found, parts)
            return found, named or found, bool(named)
        if not parts:  # a plain name: the own class (where the language allows it), else the same file
            if group in ("kotlin", "cpp") and call.get("kind") == "free" and not call.get("recv"):
                own = self._own_class(piece, found, group, outer=True)
                if own:
                    return found, own, True
            return found, [c for c in found if c["path"] == piece["path"]] or found, False
        last = parts[-1]
        if last in ("Self", "self", "crate", "super"):
            narrow = [c for c in found if c["path"] == piece["path"]]
        else:
            narrow = [c for c in found
                      if last in re.split(r"::|\.", c["qualname"])[:-1] or Path(c["path"]).stem == last]
        return found, narrow or found, False

    def _own_class(self, piece, found, group, outer=False):
        """The candidates declared in the class or impl of the caller. With `outer`, the
        enclosing scopes are tried too, as a plain name is looked up from the inside out."""
        scope = _parts(piece)[:-1]
        while scope:
            same = [c for c in found if _parts(c)[:-1] == scope]
            here = [c for c in same if c["path"] == piece["path"]]
            if here:
                return here
            # Another file: only where one class is spread over files (C++ header and
            # source, Rust impl blocks of one crate).
            if group == "cpp":
                folder = piece["path"].rpartition("/")[0]
                same = [c for c in same if c["path"].rpartition("/")[0] == folder]
            elif group == "rust":
                crate = piece["path"].partition("/src/")[0]
                same = [c for c in same if c["path"].partition("/src/")[0] == crate]
            else:
                same = []
            if same:
                return same
            if not outer:
                break
            scope = scope[:-1]
        return []

    def _named_class(self, piece, found, qualifier):
        """`Name.method()`: the candidates of the class or object the qualifier names."""
        if not qualifier or not qualifier[-1][:1].isupper():  # most likely a variable
            return []
        same = [c for c in found if _parts(c)[:-1][-1:] == qualifier[-1:]]
        return [c for c in same if c["path"] == piece["path"]] or same

    def _resolve(self, piece, call):
        line = call.get("line") or piece["sig"]
        if call.get("kind") == "local":
            self.local[key(piece)].append((call["name"], line))
            self.unknown[key(piece)] += 1
            return
        found, narrow, explicit = self.candidates(piece, call)
        if not found:
            self.outside[key(piece)].append((call.get("qual") or call["name"], line))
            return
        name = call["name"].rstrip("!")
        if any(how == "exact" and at == line and simple_name(self.index.by_key[c]) == name
               for c, (how, at) in self.edges[key(piece)].items()):
            return  # the compiler already says which one
        sure = len(narrow) == 1 and (explicit or not (call.get("kind") == "method" and name in COMMON)) \
            and self._visible(narrow[0], piece)
        if not sure:
            self.unknown[key(piece)] += 1
        for callee in found:  # generous: an ambiguous name reaches every candidate
            self.add(piece, callee, "name" if sure and callee is narrow[0] else "unknown", line)

    def _visible(self, target, caller):
        """A JavaScript function declared inside another one is only seen from inside it."""
        if self.group(target["path"]) != "js":
            return True
        outer = [p for p in self.index.by_path[target["path"]]
                 if p["kind"] == "function" and p is not target
                 and p["start"] <= target["start"] and target["end"] <= p["end"]]
        return all(caller["path"] == p["path"] and p["start"] <= caller["start"] and caller["end"] <= p["end"]
                   for p in outer[-1:])

    def _piece_at(self, path, line):
        for piece in self.index.by_path.get(path, []):
            if any(a <= line <= b for a, b in piece["owned"]):
                return piece
        return None

    def _exact(self):
        cached = read_json(self.index.root / "target/codemap/exact.json", {})
        files = self.index.files
        fresh = {p for p, sha in cached.get("files", {}).items() if files.get(p, {}).get("sha") == sha}
        for edge in cached.get("edges", []):
            if edge["from_path"] not in fresh or edge["to_path"] not in fresh:
                continue
            caller = self._piece_at(edge["from_path"], edge["from_line"])
            callee = self._piece_at(edge["to_path"], edge["to_line"])
            if caller and callee and caller is not callee and callee["kind"] in CALLABLE:
                self.add(caller, callee, "exact", edge["from_line"])

    def _jni_wasm(self):
        """Java_pkg_Class_method in Rust/C is what the Kotlin external method calls.
        A string or property in JavaScript with the name of a wasm export calls it."""
        exports = defaultdict(list)
        for piece in self.index.pieces:
            if piece["kind"] not in CALLABLE:
                continue
            name = simple_name(piece)
            if name.startswith("Java_"):
                parts = name.replace("_1", "\0").split("_")
                if len(parts) >= 3:
                    cls, method = parts[-2].replace("\0", "_"), parts[-1].replace("\0", "_")
                    for other in self.names.get(("kotlin", method), []):
                        if cls in other["qualname"].split(".") + re.split(r"::|\.", other["qualname"]) \
                                or Path(other["path"]).stem == cls:
                            self.add(other, piece, "link", other["sig"])
            elif piece.get("entry") in ("wasm", "ffi"):
                exports[name].append(piece)
        if not exports:
            return
        for piece in self.index.pieces:
            if self.group(piece["path"]) != "js":
                continue
            for call in piece["calls"]:
                for target in exports.get(call["name"], []):
                    self.add(piece, target, "link", call.get("line") or piece["sig"])

    def resolve_ref(self, ref):
        """`path::qualname` or `path::qualname#ordinal` -> pieces."""
        path, _, qual = ref.partition("::")
        qual, _, ordinal = qual.partition("#")
        return [p for p in self.index.by_path.get(path, [])
                if p["qualname"] == qual and (not ordinal or p["ordinal"] == int(ordinal))]

    def _links(self):
        for row in read_tsv(self.index.root / "docs/code/links.tsv", LINK_COLUMNS):
            how = row["label"] or "link"
            sources, targets = self.resolve_ref(row["from"]), self.resolve_ref(row["to"])
            if how not in ("link", "said") or not sources or not targets:
                self.link_errors.append("links.tsv: %s -> %s: unknown label or name" % (row["from"], row["to"]))
                continue
            line = int(row["line"]) if row["line"].isdigit() else sources[0]["sig"]
            if how == "said":
                text = self.index.text(sources[0]["path"])
                name = simple_name(targets[0])
                if not (0 < line <= len(text) and name in text[line - 1]):
                    self.link_errors.append("links.tsv: line %d of %s no longer holds %s"
                                            % (line, sources[0]["path"], name))
                    continue
            for source in sources:
                for target in targets:
                    self.add(source, target, how, line)

    # -- dead code ---------------------------------------------------------

    def _reach(self, roots, blocked=()):
        seen = set(roots)
        todo = list(seen)
        while todo:
            for callee in self.edges.get(todo.pop(), {}):
                if callee not in seen and callee not in blocked:
                    seen.add(callee)
                    todo.append(callee)
        return seen

    def _enclosed(self, piece):
        """Is it inside a function? The calls of a top-level closure are not in any other piece."""
        return any(p["kind"] == "function" and p["start"] <= piece["start"] and piece["end"] <= p["end"]
                   for p in self.index.by_path[piece["path"]])

    def dead(self):
        """[(piece, verdict)] for unreached functions: dead, maybe or test-only."""
        pieces = self.index.pieces
        roots = [key(p) for p in pieces
                 if not p["test"] and (p["entry"] or p["kind"] not in ("function", "macro", "anon")
                                       or (p["kind"] == "anon" and not self._enclosed(p)))]
        live = self._reach(roots)
        tested = self._reach([key(p) for p in pieces if p["test"]])
        unreached = [p for p in pieces
                     if p["kind"] in CALLABLE and not p["test"] and key(p) not in live]
        out = [(p, "test-only") for p in unreached if key(p) in tested]
        rest = [p for p in unreached if key(p) not in tested]
        if rest:
            uses = self._uses({n for p in rest
                               for n in [simple_name(p)] + re.split(r"::|\.", p["qualname"])[-2:]})
            signatures = {(p["path"], p["sig"], simple_name(p)) for p in pieces if p["kind"] in CALLABLE}

            def used(piece, ignored):
                name = _used_name(piece)
                return any(line not in ignored[path] and (path, line, name) not in signatures
                           for path, line in uses.get(name, ()))

            # Not a use: a definition of the name itself, or text inside a dead function.
            # A function that turns out to be "maybe" may run, so what it names counts again.
            gone = {key(p): p for p in rest}
            while True:
                ignored = defaultdict(set)
                for piece in gone.values():
                    ignored[piece["path"]].update(range(piece["start"], piece["end"] + 1))
                alive = [k for k, p in gone.items() if used(p, ignored)]
                if not alive:
                    break
                for k in alive:
                    del gone[k]
            out += [(p, "dead" if key(p) in gone else "maybe") for p in rest]
        return sorted(out, key=lambda item: (item[0]["path"], item[0]["start"]))

    def _uses(self, names):
        """Where each name occurs in code, HTML and workflow files."""
        uses = defaultdict(set)
        for path, entry in self.index.files.items():
            wanted = entry["class"] == "code" or path.startswith(".github/workflows/") \
                or (path.endswith(".html") and entry["class"] not in ("third-party", "copy"))
            if not wanted:
                continue
            text = self.index.text(path) if entry["class"] == "code" \
                else split_lines(read_text(self.index.root, path))
            for number, line in enumerate(text, 1):
                for word in WORD.findall(line):
                    if word in names:
                        uses[word].add((path, number))
        return uses


def _parts(piece):
    return re.split(r"::|\.", piece["qualname"])


def _is_method(piece):
    return any(re.search(r"[A-Z<]", part) for part in piece["qualname"].split("::")[:-1])


def _used_name(piece):
    """The name a caller would write: the class name for a constructor."""
    name = simple_name(piece)
    parts = re.split(r"::|\.", piece["qualname"])
    return parts[-2] if name == "constructor" and len(parts) > 1 else name


def dead_rows(results):
    reasons = {"dead": "unreachable and the name is used nowhere else",
               "maybe": "unreachable, but the name occurs elsewhere",
               "test-only": "reached only from tests"}
    rows = {}
    for piece, verdict in results:
        rows.setdefault((piece["path"], piece["qualname"]),
                        {"path": piece["path"], "qualname": piece["qualname"],
                         "verdict": verdict, "reason": reasons[verdict]})
    return list(rows.values())


def check_dead(index, results):
    """Failures against docs/code/dead.tsv, or None when there is no list yet."""
    file = index.root / "docs/code/dead.tsv"
    if not file.exists():
        return None
    listed = {(r["path"], r["qualname"]): r for r in read_tsv(file, DEAD_COLUMNS)}
    dead = {(p["path"], p["qualname"]) for p, v in results if v == "dead"}
    existing = {(p["path"], p["qualname"]) for p in index.pieces}
    out = ["new dead code: %s::%s" % k for k in sorted(dead - set(listed))]
    for k, row in sorted(listed.items()):
        if row["verdict"] == "keep":
            if k not in existing:
                out.append("dead.tsv: kept piece no longer exists: %s::%s" % k)
            elif not row["reason"]:
                out.append("dead.tsv: keep without a reason: %s::%s" % k)
        elif row["verdict"] == "dead" and k not in dead:
            out.append("dead.tsv: no longer dead, remove the row: %s::%s" % k)
    return out


def scan_exact(index):
    """Run rust_exact and keep the edges with the hashes of the files they belong to."""
    import importlib
    import json
    try:
        rust_exact = importlib.import_module(index.parsers.__name__ + ".rust_exact")
    except ImportError as exc:
        return "exact references not available: %s" % exc
    edges = rust_exact.edges(str(index.root))
    used = {e["from_path"] for e in edges} | {e["to_path"] for e in edges}
    files = {p: index.files[p]["sha"] for p in used if p in index.files and "sha" in index.files[p]}
    write_atomic(index.root / "target/codemap/exact.json", json.dumps({"files": files, "edges": edges}))
    return "exact references: %d" % len(edges)
