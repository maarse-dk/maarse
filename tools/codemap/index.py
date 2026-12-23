"""The index: parser results, line ownership and hashes, cached per file."""
import hashlib
import re
from pathlib import Path

from .classify import Classifier, Components
from .common import CodemapError, read_json, read_text, short_hash, split_lines, tracked_files, write_atomic

VERSION = 1
BIG_GAP = 30  # a gap with this many non-blank lines is its own top-level piece

LANG_GROUP = {"rust": "rust", "kotlin": "kotlin", "js": "js", "html": "js",
              "cpp": "cpp", "python": "python", "other": "other"}


def load_parsers():
    try:
        from . import parsers
        parsers.parse, parsers.strip_comments, parsers.LANGS
    except (ImportError, AttributeError) as exc:
        raise CodemapError("the parsers are not available (tools/codemap/parsers): %s" % exc)
    return parsers


def parser_key(parsers):
    """Changes when the tool or a parser changes, so that the cache is rebuilt."""
    digest = hashlib.sha256(str(VERSION).encode())
    here = Path(__file__).resolve().parent
    files = [here / "index.py"]
    mod = getattr(parsers, "__file__", None)
    if mod:
        mod = Path(mod)
        files += sorted(f for f in mod.parent.rglob("*")
                        if f.suffix in (".py", ".js", ".rs", ".java", ".toml")) \
            if mod.name == "__init__.py" else [mod]
    for file in files:
        digest.update(file.read_bytes())
    return digest.hexdigest()


class Index:
    """All tracked files with their class; code files also with their pieces.

    A piece is a dict: path, kind, name, qualname, ordinal, start, sig, end, test,
    entry, cfg, calls, owned (line ranges), nlines, hash, code_hash, comp.
    """

    def __init__(self, root, parsers=None, cache=True):
        self.root = Path(root).resolve()
        self.parsers = parsers or load_parsers()
        self.classifier = Classifier.load(self.root)
        self.components = Components.load(self.root)
        self.files = {}  # path -> {"class", "lang", "nlines", "pieces", "errors", "source"}
        self._texts = {}
        self._contexts = {}
        self._build(cache)
        self.pieces = [p for f in self.files.values() for p in f["pieces"]]
        self.by_path = {path: f["pieces"] for path, f in self.files.items()}
        self.by_key = {key(p): p for p in self.pieces}

    def text(self, path):
        if path not in self._texts:
            self._texts[path] = split_lines(read_text(self.root, path))
        return self._texts[path]

    def lines_of(self, piece):
        """[(number, text)] for the lines the piece owns."""
        text = self.text(piece["path"])
        return [(n, text[n - 1]) for a, b in piece["owned"] for n in range(a, b + 1)]

    def lang(self, path):
        suffix = Path(path).suffix.lower()
        return self.parsers.LANGS.get(suffix, "other")

    def _build(self, use_cache):
        cache_file = self.root / "target/codemap/index.json"
        stamp = parser_key(self.parsers)
        old = read_json(cache_file, {}) if use_cache else {}
        old_files = old.get("files", {}) if old.get("key") == stamp else {}
        todo, new_cache = [], {}
        for path in tracked_files(self.root):
            row = self.classifier.row(path)
            entry = {"class": row["class"] if row else None, "source": row["source"] if row else "",
                     "lang": self.lang(path), "nlines": 0, "pieces": [], "errors": []}
            if not (self.root / path).is_file():
                continue
            self.files[path] = entry
            if entry["class"] != "code":
                continue
            data = (self.root / path).read_bytes()
            entry["sha"] = hashlib.sha256(data).hexdigest()
            hit = old_files.get(path)
            if hit and hit["sha"] == entry["sha"]:
                entry.update(nlines=hit["nlines"], pieces=hit["pieces"], errors=hit["errors"])
                new_cache[path] = hit
            else:
                todo.append(path)
        # A parser only knows the names in the files it is given (values used as functions), so one
        # changed file means parsing its whole language again. Otherwise the answer would depend
        # on the cache, and a developer machine could disagree with CI.
        group = {"html": "js"}
        dirty = {group.get(lang, lang) for lang in
                 [self.files[p]["lang"] for p in todo] +
                 [self.lang(p) for p in old_files if p not in self.files]} - {"other"}
        todo += [p for p in new_cache if group.get(self.files[p]["lang"], self.files[p]["lang"]) in dirty]
        parsed = [p for p in todo if self.files[p]["lang"] != "other"]
        results = self.parsers.parse(str(self.root), parsed) if parsed else {}
        for path in todo:
            entry = self.files[path]
            self._file_pieces(path, entry, results.get(path), path in parsed)
            new_cache[path] = {"sha": entry["sha"], "nlines": entry["nlines"], "pieces": entry["pieces"],
                               "errors": entry["errors"]}
        for path, entry in self.files.items():
            comp = self.components.of(path)
            for piece in entry["pieces"]:
                piece["comp"] = comp
        self.parsed_now = len(todo)
        if use_cache and (todo or set(new_cache) != set(old_files)):
            import json
            write_atomic(cache_file, json.dumps({"key": stamp, "files": new_cache}))

    def _file_pieces(self, path, entry, result, wanted):
        text = self.text(path)
        n = len(text)
        entry["nlines"] = n
        errors = []
        if wanted and result is None:
            errors.append("the parser gave no result")
        result = result or {"pieces": [], "errors": []}
        errors += list(result.get("errors", []))
        pieces, module_calls, module_test = [], [], _test_path(path)
        for raw in result.get("pieces", []):
            if raw.get("kind") == "module" and raw.get("name") == "<top>":
                module_calls += raw.get("calls") or []
                module_test = module_test or bool(raw.get("test"))
                continue
            piece = {"path": path, "kind": raw["kind"], "name": raw["name"],
                     "qualname": raw.get("qualname") or raw["name"], "start": raw["start"],
                     "sig": raw.get("sig") or raw["start"], "end": raw["end"],
                     "test": bool(raw.get("test")), "entry": raw.get("entry"),
                     "cfg": raw.get("cfg"), "calls": raw.get("calls") or []}
            if not (1 <= piece["start"] <= piece["sig"] <= piece["end"] <= n):
                errors.append("bad line range %s-%s (sig %s) for %s, file has %d lines"
                              % (piece["start"], piece["end"], piece["sig"], piece["qualname"], n))
                continue
            pieces.append(piece)
        pieces.sort(key=lambda p: (p["start"], -p["end"]))
        errors += _overlaps(pieces)

        # The innermost (smallest) piece gets each line.
        owner = [None] * (n + 1)
        for i in sorted(range(len(pieces)), key=lambda i: (-(pieces[i]["end"] - pieces[i]["start"]), -i)):
            for line in range(pieces[i]["start"], pieces[i]["end"] + 1):
                owner[line] = i
        for i, piece in enumerate(pieces):
            piece["owned"] = _ranges([line for line in range(piece["start"], piece["end"] + 1) if owner[line] == i])

        free = _ranges([line for line in range(1, n + 1) if owner[line] is None])
        if entry["lang"] == "other":
            tops = [("file", "<file>", free)] if free else []
        else:
            small, tops = [], []
            for a, b in free:
                if sum(1 for line in range(a, b + 1) if text[line - 1].strip()) >= BIG_GAP:
                    tops.append(("top", "<top>", [[a, b]]))
                else:
                    small.append([a, b])
            if small:
                tops.append(("top", "<top>", small))
            tops.sort(key=lambda t: t[2][0][0])
        for kind, name, owned in tops:
            pieces.append({"path": path, "kind": kind, "name": name, "qualname": name,
                           "start": owned[0][0], "sig": owned[0][0], "end": owned[-1][1],
                           "test": module_test, "entry": None, "cfg": None, "calls": [], "owned": owned})
        _place_module_calls(path, pieces, module_calls, module_test)

        seen = {}
        for piece in sorted(pieces, key=lambda p: (p["start"], p["end"])):
            seen[piece["qualname"]] = seen.get(piece["qualname"], 0) + 1
            piece["ordinal"] = seen[piece["qualname"]]
        for piece in pieces:
            own = "\n".join(text[line - 1] for a, b in piece["owned"] for line in range(a, b + 1))
            piece["nlines"] = sum(b - a + 1 for a, b in piece["owned"])
            piece["hash"] = short_hash(own)
            piece["code_hash"] = self._code_hash(path, piece, own)
            piece["blank"] = not own.strip()
        total = sum(p["nlines"] for p in pieces)
        if total != n:
            errors.append("%d of %d lines have an owner" % (total, n))
        pieces.sort(key=lambda p: (p["start"], p["end"]))
        entry["pieces"], entry["errors"] = pieces, errors

    def _code_hash(self, path, piece, own):
        """Without comments, layout and the piece's own name, so that renames are recognised."""
        lang = self.files[path]["lang"]
        if lang == "html":
            own = " ".join(self.parsers.strip_comments(virtual, "\n".join(chunk))
                           for virtual, chunk in self._html_chunks(path, piece))
        elif lang != "other":
            own = self.parsers.strip_comments(path, own)
        if piece["kind"] not in ("top", "file", "anon"):
            simple = re.split(r"::|\.", piece["name"])[-1]
            if re.fullmatch(r"\w+", simple):
                own = re.sub(r"\b%s\b" % simple, "_", own)
        return short_hash(own)

    def _html_chunks(self, path, piece):
        """A piece of an HTML file cut into runs of script, style and markup lines."""
        context = self._contexts.get(path)
        if context is None:
            context, inside = [], None
            for line in self.text(path):
                opened = None if inside else re.search(r"<(script|style)\b[^>]*>", line, re.I)
                if opened:
                    context.append("x.html")
                    if not re.search(r"</%s\s*>" % opened[1], line[opened.end():], re.I):
                        inside = opened[1].lower()
                elif inside and re.search(r"</%s\s*>" % inside, line, re.I):
                    context.append("x.html")
                    inside = None
                else:
                    context.append({"script": "x.js", "style": "x.css", None: "x.html"}[inside])
            self._contexts[path] = context
        chunks = []
        for a, b in piece["owned"]:
            for n in range(a, b + 1):
                if not chunks or chunks[-1][0] != context[n - 1]:
                    chunks.append((context[n - 1], []))
                chunks[-1][1].append(self.text(path)[n - 1])
        return chunks


def _place_module_calls(path, pieces, calls, test):
    """Calls made at top level go to the top-level piece that owns the line."""
    tops = [p for p in pieces if p["kind"] in ("top", "file")]
    if calls and not tops:  # no free line: keep the calls in a piece without lines
        tops = [{"path": path, "kind": "top", "name": "<top>", "qualname": "<top>", "start": 1, "sig": 1,
                 "end": 1, "test": test, "entry": None, "cfg": None, "calls": [], "owned": []}]
        pieces += tops
    for call in calls:
        line = call.get("line") or 0
        home = next((p for p in tops if any(a <= line <= b for a, b in p["owned"])), tops[0])
        home["calls"].append(call)


def key(piece):
    return (piece["path"], piece["qualname"], int(piece["ordinal"]))


def label(piece):
    return "%s::%s" % (piece["path"], piece["qualname"])


def _test_path(path):
    return bool(re.search(r"(^|/)(tests?|androidTest)/|_test\.[a-z]+$|(^|/)test_[^/]+$", path))


def _ranges(lines):
    out = []
    for line in lines:
        if out and out[-1][1] == line - 1:
            out[-1][1] = line
        else:
            out.append([line, line])
    return out


def _overlaps(pieces):
    """Pieces must be nested or apart; they may share one boundary line."""
    errors, stack = [], []
    for piece in pieces:
        while stack and stack[-1]["end"] < piece["start"]:
            stack.pop()
        if stack and piece["end"] > stack[-1]["end"]:
            if stack[-1]["end"] - piece["start"] >= 1:
                errors.append("pieces overlap: %s %d-%d and %s %d-%d" % (
                    stack[-1]["qualname"], stack[-1]["start"], stack[-1]["end"],
                    piece["qualname"], piece["start"], piece["end"]))
            stack.pop()
        stack.append(piece)
    return errors
