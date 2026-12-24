"""`next` hands out work and `record` accepts it."""
import difflib
import json
import random
import re
from fnmatch import fnmatchcase
from pathlib import Path

from .commands import doc_comment
from .common import CodemapError, WORD, git, read_json, write_atomic
from .graph import COMMON, Graph, simple_name
from .index import key, label
from .register import Register, description, save_description, status

RANGE_LIMIT = 25
TEST_SAMPLE = 10  # one test in this many goes to the second reader
PLANTED_SHARE = 0.05
PASS_SHARE = 0.9
WHY = re.compile(r"(comment|decision|spec|user|not needed|unknown|commit:[0-9a-f]{7,40})\Z")


def _claims_file(index):
    return index.root / "target/codemap/claims.json"


def load_claims(index):
    return read_json(_claims_file(index), {"counter": 0, "batches": {}})


def _save_claims(index, claims):
    write_atomic(_claims_file(index), json.dumps(claims, indent=1))


def release(index, batch=None):
    claims = load_claims(index)
    ids = [batch] if batch else list(claims["batches"])
    missing = [i for i in ids if i not in claims["batches"]]
    if missing:
        raise CodemapError("no such batch: %s" % ", ".join(missing))
    for i in ids:
        del claims["batches"][i]
    _save_claims(index, claims)
    return "released: %s" % (", ".join(ids) or "nothing")


def _selection(index, file):
    """Lines: path, path::qualname, or either with * wildcards."""
    patterns = [l.strip() for l in Path(file).read_text(encoding="utf-8-sig").splitlines()
                if l.strip() and not l.startswith("#")]
    chosen, used = [], set()
    for piece in index.pieces:
        for pattern in patterns:
            text = label(piece) if "::" in pattern else piece["path"]
            if fnmatchcase(text, pattern):
                chosen.append(piece)
                used.add(pattern)
                break
    unused = [p for p in patterns if p not in used]
    if unused:
        raise CodemapError("select: nothing matches %s" % ", ".join(unused))
    return chosen


def _wants(piece, row, role):
    if piece["blank"] and piece["kind"] in ("top", "file"):
        return False
    if role == "read":
        if not row or row["status"] == "listed":
            return True
        return row["hash"] != piece["hash"]  # stale: the code or only its comment changed
    if not row or row["status"] != "read" or row["hash"] != piece["hash"]:
        return False
    return not piece["test"] or int(piece["hash"], 16) % TEST_SAMPLE == 0


def next_batch(index, component, role, max_bytes=45000, select=None):
    if component not in index.components.by_name:
        raise CodemapError("unknown component %s (see docs/code/components.tsv)" % component)
    register = Register(index.root)
    claims = load_claims(index)
    locked = {p for b in claims["batches"].values() for p in b["paths"]}
    pool = _selection(index, select) if select else [p for p in index.pieces if p["comp"] == component]
    wanted = [p for p in pool if p["path"] not in locked and _wants(p, register.rows.get(key(p)), role)]
    if role == "check":
        wanted = [p for p in wanted if description(index.root, p)]
    wanted.sort(key=lambda p: (p["path"], p["start"]))
    if not wanted:
        return "nothing to %s in %s%s" % (role, component, " (other files are handed out)" if locked else "")

    claims["counter"] += 1
    batch = "%s-%d" % (role[0], claims["counter"])
    graph = Graph(index)
    blocks, chosen, size = [], [], 0
    for piece in wanted:
        block = "#%d  %s" % (len(chosen) + 1, _block(index, graph, piece, role))
        previous = register.rows.get(key(piece), {}).get("note")
        if role == "read" and previous:
            block += "\nEARLIER CHECK FAILED  " + previous
        length = len(block.encode("utf-8"))
        if chosen and size + length > max_bytes:
            break
        blocks.append(block)
        chosen.append(piece)
        size += length
    entry = {"component": component, "role": role, "paths": sorted({p["path"] for p in chosen}),
             "pieces": [list(key(p)) for p in chosen],
             # The text as handed out, so that comments may be added before `record`.
             "handed": [{"key": list(key(p)), "hash": p["hash"], "code_hash": p["code_hash"],
                         "lines": index.lines_of(p)}
                        for p in chosen]}
    if role == "check":
        entry["statements"] = _statements(index, batch, chosen)
        for i, piece in enumerate(chosen):
            own = [s for s in entry["statements"] if s["piece"] == i]
            blocks[i] += "\nSTATEMENTS\n" + "\n".join("  %s. %s" % (s["id"], s["text"]) for s in own)
    claims["batches"][batch] = entry
    _save_claims(index, claims)
    head = ["BATCH %s  component %s  role %s  %d of %d pieces" % (batch, component, role, len(chosen), len(wanted))]
    if role == "check":
        head.append('Answer every statement. JSON for `record`: {"role":"check","batch":"%s","by":"<you>",'
                    '"verdicts":[{"id":"S1","verdict":"true|false|not shown","line":1}]}' % batch)
    else:
        head.append('JSON for `record`: {"role":"read","batch":"%s","by":"<you>","rows":[{"n":1,"hash":"..",'
                    '"why_source":"..","ranges":[[from,to,text]],"exits":{"returns":[],"errors":[],"state":[]},'
                    '"what":"only for tests, top-level code and pieces without a comment"}]}' % batch)
    return "\n".join(head) + "\n\n" + "\n\n".join(blocks)


NOISE = COMMON | {"ok", "expect", "map", "len", "new", "from", "into", "build"}


def _block(index, graph, piece, role):
    lines = index.lines_of(piece)
    if role == "check":
        hidden = comment_lines([t for _, t in lines], index.files[piece["path"]]["lang"])
        lines = [pair for i, pair in enumerate(lines) if i not in hidden]
    out = ["== %s  ordinal %d  %s  hash %s  lines %d-%d%s" % (
        label(piece), piece["ordinal"], piece["kind"], piece["hash"], piece["start"], piece["end"],
        "  test" if piece["test"] else "")]
    out += ["%5d| %s" % pair for pair in lines]
    found = sorted(graph.edges.get(key(piece), {}).items())
    unsure = sorted({index.by_key[c]["name"] for c, (how, _) in found if how == "unknown"})
    for callee, (how, _) in found:
        if how == "unknown":
            continue
        target = index.by_key[callee]
        name = simple_name(target)
        if how == "name" and name in NOISE:  # most often a method of the language, not ours
            continue
        # A checker must not see any comment: a called piece may be judged in the same batch.
        said = "" if role == "check" else doc_comment(index, target)[:100]
        out.append("CALLS %s  %s:%d  %s" % (name, target["path"], target["sig"], said))
    if unsure:
        out.append("CALLS ambiguous name: " + ", ".join(unsure))
    local = sorted({name for name, _ in graph.local.get(key(piece), [])})
    if local:
        out.append("CALLS local closure: " + ", ".join(local))
    outside = sorted({name for name, _ in graph.outside.get(key(piece), [])})
    if outside:
        out.append("CALLS outside: " + ", ".join(outside))
    return "\n".join(out)


def without_comments(lines, lang):
    """The lines that are not only a comment: a comment must not vouch for itself."""
    hidden = comment_lines(lines, lang)
    return [t for i, t in enumerate(lines) if i not in hidden]


def comment_lines(lines, lang):
    """Indexes of lines that hold only comments (or a docstring)."""
    hidden, closer = set(), None
    for i, line in enumerate(lines):
        text = line.strip()
        if closer:
            end = text.find(closer)
            if end < 0:
                hidden.add(i)
            else:
                if not text[end + len(closer):].strip():
                    hidden.add(i)
                closer = None
            continue
        pairs = [('"""', '"""'), ("'''", "'''")] if lang == "python" else [("/*", "*/"), ("<!--", "-->")]
        singles = ("#",) if lang in ("python", "other") else ("//",)
        if text.startswith(singles) and not text.startswith("#["):
            hidden.add(i)
            continue
        for opener, close in pairs:
            if text.startswith(opener):
                end = text.find(close, len(opener))
                if end < 0:
                    hidden.add(i)
                    closer = close
                elif not text[end + len(close):].strip():
                    hidden.add(i)
                break
    return hidden


# -- statements and planted mistakes -----------------------------------------

def _claims_of(piece, record, lines=(), shown=None):
    """`lines` are the owned lines of the piece today, to translate the recorded ranges."""
    out = [s.strip() for s in re.split(r"(?<=[.!?])\s+", record.get("what", "")) if s.strip()]
    ranges = (record.get("ranges") or []) if piece["kind"] == "function" else []
    # Comments added since move the lines. Without the lines of that day, no numbers are given.
    then = record.get("lines")
    moved = _moved(ranges, then, lines) if then else [None] * len(ranges)
    for item, now in zip(ranges, moved):
        # A range over nothing the checker can see (only comments or blank lines) claims nothing.
        if then and now and shown is not None and not any(now[0] <= n <= now[1] for n in shown):
            continue
        out.append("Lines %d-%d: %s" % tuple(now) if then and now else "One part of the body: %s" % item[2])
    exits = record.get("exits") or {}
    for field, lead in (("returns", "It returns"), ("errors", "It can fail with"), ("state", "It changes")):
        out += ["%s: %s" % (lead, item) for item in exits.get(field) or []]
    if record.get("why_source") == "not needed":
        out.append("It is a plain helper, so no reason needs to be recorded for it.")
    return out


# Pairs that turn a true statement into a false one that still reads well. Not "and"/"or":
# a swapped one often stays true ("a wrong code and a damaged file").
SWAPS = [("at least", "more than"), ("at most", "less than"), ("before", "after"), ("first", "last"),
         ("oldest", "newest"), ("older", "newer"), ("longer", "shorter"), ("larger", "smaller"),
         ("sender", "recipient"), ("sent", "received"), ("true", "false"), ("Ok", "an error"),
         ("every", "only the first"), ("when", "unless"), ("if", "unless"),
         ("adds", "removes"), ("sets", "clears"), ("accepts", "refuses"), ("keeps", "drops")]


def _mutate(text, rng):
    """A false version that is close to the true one, or None: a number off by a
    little, or one word turned around."""
    head, sep, body = text.partition(": ") if text.startswith("Lines ") else ("", "", text)
    changes = []
    for m in re.finditer(r"(?<![\w.-])\d+(?![\w.])", body):
        n = int(m.group())
        changes.append(body[:m.start()] + str(n + 1 if n < 8 else n * 2) + body[m.end():])
    for pair in SWAPS:
        for old, new in (pair, pair[::-1]):
            for m in re.finditer(r"(?<![\w_`.])%s(?![\w_`(])" % re.escape(old), body):
                changes.append(body[:m.start()] + new + body[m.end():])
    if not changes:
        m = re.search(r"\b(is|are|does|can|was) (?!not\b|never\b)", body)
        if m:
            changes.append(body[:m.end()] + "not " + body[m.end():])
    return head + sep + rng.choice(changes) if changes else None


def _similar(text, others):
    """The statement of another piece that reads most like this one."""
    words = set(WORD.findall(text.lower()))

    def overlap(other):
        theirs = set(WORD.findall(other.lower()))
        return len(words & theirs) / max(1, len(words | theirs))

    return max(others, key=overlap, default=None)


def _short(piece):
    """The bare name of a piece: `Socket::write` and `Stream::write` are both `write`,
    `impl Query` and `Query` both `Query`."""
    return piece["qualname"].split("::")[-1].split()[-1]


def _says_the_same(text, claims):
    """True when `text` shares half its words or more with one of `claims`: moved
    onto that piece it would likely be true, and a true statement is no planted mistake."""
    words = set(WORD.findall(text.lower()))
    return any(len(words & theirs) / max(1, len(words | theirs)) >= 0.5
               for theirs in (set(WORD.findall(c.lower())) for c in claims))


def _statements(index, batch, pieces):
    rng = random.Random(batch + "".join(p["hash"] for p in pieces))
    def shown(piece):
        lines = index.lines_of(piece)
        hidden = comment_lines([t for _, t in lines], index.files[piece["path"]]["lang"])
        return {n for i, (n, t) in enumerate(lines) if i not in hidden and t.strip()}

    per_piece = [_claims_of(p, description(index.root, p), index.lines_of(p), shown(p)) for p in pieces]
    items = [[(text, False) for text in claims] for claims in per_piece]
    total = sum(len(c) for c in per_piece)
    want = max(1, round(total * PLANTED_SHARE)) if total else 0
    sources = [(i, t) for i, claims in enumerate(per_piece) for t in claims]
    rng.shuffle(sources)
    planted = 0
    # Small changes first. A statement moved from another piece is the last resort:
    # it is often true of this piece too, and then nobody can "find" it.
    for move in (False, True):
        for i, text in sources:
            if planted >= want:
                break
            if not move:
                false = _mutate(text, rng)
            else:
                moved = [t for j, t in sources if j != i and not t.startswith(("Lines ", "It is a plain"))
                         and _short(pieces[j]) != _short(pieces[i]) and not _says_the_same(t, per_piece[i])]
                false = _similar(text, moved)
            if not false or any(false == t for t, _ in items[i]):
                continue
            items[i].insert(rng.randrange(len(items[i]) + 1), (false, True))
            planted += 1
    out = []
    for i, claims in enumerate(items):
        for text, false in claims:
            out.append({"id": "S%d" % (len(out) + 1), "piece": i, "text": text, "planted": false})
    return out


# -- record ------------------------------------------------------------------

def record(index, file):
    try:
        data = json.loads(Path(file).read_text(encoding="utf-8-sig"))
    except (OSError, ValueError) as exc:
        raise CodemapError("cannot read %s: %s" % (file, exc))
    if not isinstance(data, dict) or data.get("role") not in ("read", "check"):
        raise CodemapError('the record needs "role": "read" or "check"')
    if not data.get("by"):
        raise CodemapError('the record needs "by"')
    claims = load_claims(index)
    batch = claims["batches"].get(data.get("batch"))
    if data.get("batch") and not batch:
        raise CodemapError("no such batch: %s" % data["batch"])
    if batch and batch["role"] != data["role"]:
        raise CodemapError("batch %s is a %s batch" % (data["batch"], batch["role"]))
    component = batch["component"] if batch else data.get("component")
    if component and component not in index.components.by_name:
        raise CodemapError("unknown component %s" % component)
    if component and index.components.state(component) == "pending":
        raise CodemapError("component %s is pending; set it to started in docs/code/components.tsv" % component)
    if data["role"] == "read":
        return _record_read(index, claims, batch, component, data)
    if not batch:
        raise CodemapError('a check record needs "batch"')
    return _record_check(index, claims, batch, data)


class _Names:
    def __init__(self, index):
        self.index, self._all = index, None

    def all(self):
        if self._all is None:
            self._all = set()
            for path, entry in self.index.files.items():
                if entry["class"] == "code":
                    text = self.index.text(path)
                    self._all.update(WORD.findall("\n".join(without_comments(text, entry["lang"]))))
                    self._all.update(WORD.findall(path))
        return self._all


def _source_text(index, row):
    why = row.get("why_source", "")
    if why.startswith("commit:"):
        text = git(index.root, "log", "-1", "--format=%B", why[7:], "--", check=False)
        if text is None:
            raise CodemapError("unknown commit %s" % why[7:])
        return text
    ref = row.get("source_ref")
    if ref:
        if ref not in index.files:
            raise CodemapError("source_ref %s is not a tracked file" % ref)
        return "\n".join(index.text(ref))
    return ""


def _numbers(text):
    found = set(re.findall(r"\d+", text.replace("_", "")))
    for literal in re.findall(r"\b0[xX][0-9a-fA-F_]+|\b0b[01_]+", text):
        found.add(str(int(literal.replace("_", ""), 0)))
    return found


def _moved(ranges, old, new):
    """Ranges given in the line numbers of `old` ([(number, text)]), in the line numbers of
    `new`. None for a range of which no line is left."""
    match = difflib.SequenceMatcher(None, [t for _, t in old], [t for _, t in new], autojunk=False)
    where = {old[i + k][0]: new[j + k][0] for i, j, size in match.get_matching_blocks() for k in range(size)}
    out = []
    for item in ranges:
        inside = [where[n] for n in where if len(item) == 3 and isinstance(item[0], int)
                  and isinstance(item[1], int) and item[0] <= n <= item[1]]
        out.append([min(inside), max(inside), item[2]] if inside else None)
    return out


def validate_row(index, names, piece, row, handed=()):
    errors = []
    for field in ("what", "why_source", "exits"):
        if not row.get(field):
            errors.append("%s is missing" % field)
    if errors:
        return errors
    if not WHY.match(row["why_source"]):
        return ["why_source %r is not allowed" % row["why_source"]]
    exits = row["exits"]
    if not isinstance(exits, dict) or any(not isinstance(exits.get(k), list) for k in ("returns", "errors", "state")):
        return ["exits needs the lists returns, errors and state"]
    source = _source_text(index, row)
    code = "\n".join(t for _, t in index.lines_of(piece))
    ranges = row.get("ranges") or []
    covered = set()
    for item in ranges:
        if (len(item) != 3 or not isinstance(item[0], int) or not isinstance(item[1], int)
                or not piece["start"] <= item[0] <= item[1] <= piece["end"] or not str(item[2]).strip()):
            return ["bad range %r for lines %d-%d" % (item, piece["start"], piece["end"])]
        covered.update(range(item[0], item[1] + 1))
    # Only functions: the methods of a block and the tests of a module are pieces of their own.
    if piece["kind"] == "function" and piece["nlines"] > RANGE_LIMIT:
        gaps = [n for n, t in index.lines_of(piece) if n >= piece["sig"] and t.strip() and n not in covered]
        if gaps:
            errors.append("%s %d lines out, first is line %d" % (
                "ranges leave" if ranges else "no ranges (needed over %d lines): that leaves" % RANGE_LIMIT,
                len(gaps), gaps[0]))
    if re.search(r"\b(return|throw|raise)\b|\?;", index.parsers.strip_comments(piece["path"], code)) \
            and not (exits["returns"] or exits["errors"]):
        errors.append("the code has exits but none are listed")
    texts = [row["what"]] + [str(r[2]) for r in ranges] + [str(x) for k in ("returns", "errors", "state")
                                                           for x in exits[k]]
    lang = index.files[piece["path"]]["lang"]
    # The code of the whole file (constants), the text as handed out (older comments) and the source.
    known_numbers = (_numbers("\n".join(without_comments(index.text(piece["path"]), lang)))
                     | _numbers("\n".join(t for _, t in handed)) | _numbers(source))
    source_words = set(WORD.findall(source)) | set(WORD.findall(piece["qualname"]))
    for text in texts:
        plain = re.sub(r"\b[Ll]ines? \d+( ?(-|to|and) ?\d+)?", "", text)
        plain = re.sub(r"\b[A-Z]{2,}-?\d+\b", "", plain)  # names of standards: SHA-256, UTF-8
        for number in re.findall(r"(?<![\w.])(\d[\d_]*)", plain):
            if number.replace("_", "") not in known_numbers:
                errors.append("number %s is neither in the code nor in the source" % number)
        quoted = re.findall(r"`([^`]+)`", text)
        compound = re.findall(r"\b\w*(?:[a-z0-9]_[a-z0-9]|[A-Z0-9]_[A-Z0-9]|::)\w*(?:::\w+)*", text)
        for token in quoted + compound:
            for word in WORD.findall(token):
                if word not in source_words and word not in names.all():
                    errors.append("name %s does not exist" % word)
    return sorted(set(errors))


def _record_read(index, claims, batch, component, data):
    register = Register(index.root)
    names, accepted, errors = _Names(index), [], []
    allowed = {tuple(k) for k in batch["pieces"]} if batch else None
    handed = batch.get("handed", []) if batch else []
    for row in data.get("rows") or []:
        row = dict(row)
        n = row.get("n")
        if isinstance(n, int) and 0 < n <= len(handed):
            k = tuple(handed[n - 1]["key"])
        else:
            k = (row.get("path"), row.get("qualname"), row.get("ordinal", 1))
        row["path"] = k[0]
        given = next((h for h in handed if tuple(h["key"]) == k), None)
        name = "%s::%s#%s" % k
        piece = index.by_key.get(k)
        if not piece:
            errors.append("%s: no such piece" % name)
        elif allowed is not None and k not in allowed:
            errors.append("%s: not part of this batch" % name)
        elif row.get("hash") != (given["hash"] if given else piece["hash"]):
            errors.append("%s: wrong hash, the code handed out is %s" % (name, given["hash"] if given else piece["hash"]))
        elif given and given["code_hash"] != piece["code_hash"]:
            errors.append("%s: the code changed; only comments may be added" % name)
        else:
            comp = register.where.get(k) or component or piece["comp"]
            if index.components.state(comp) == "pending":
                errors.append("%s: component %s is pending" % (name, comp))
                continue
            if given:  # comments added since the batch was made move the lines
                ranges = row.get("ranges") or []
                moved = _moved(ranges, given["lines"], index.lines_of(piece))
                row["ranges"] = [new or old for new, old in zip(moved, ranges)]  # a bad one is reported below
                row["hash"] = piece["hash"]
            # The comment in the code is the description, so that the second reader checks that text.
            comment = doc_comment(index, piece)
            if piece["kind"] == "function" and not piece["test"]:
                if not comment:
                    errors.append("%s: no comment above the function" % name)
                    continue
                row["what"] = comment
            elif comment and not piece["test"]:
                row["what"] = comment
            row.setdefault("exits", {"returns": [], "errors": [], "state": []})
            found = validate_row(index, names, piece, row, given["lines"] if given else ())
            errors += ["%s: %s" % (name, e) for e in found]
            if not found:
                accepted.append((comp, piece, row))
    if errors:
        raise CodemapError("record refused\n" + "\n".join(errors))
    if not accepted:
        raise CodemapError("record refused: no rows")
    for comp, piece, row in accepted:
        fields = ("what", "why_source", "ranges", "exits", "hash", "source_ref")
        kept = {f: row[f] for f in fields if f in row}
        if kept.get("ranges"):  # to find the ranges again when comments are added later
            kept["lines"] = index.lines_of(piece)
        save_description(index.root, piece, kept)
        register.put(comp, piece, status="read", hash=piece["hash"], code_hash=piece["code_hash"],
                     kind=piece["kind"], reader=data["by"], checker="", why_source=row["why_source"],
                     note=row["what"] if piece["test"] else "")
    register.save()
    _close(claims, data.get("batch"), [key(p) for _, p, _ in accepted])
    _save_claims(index, claims)
    return "accepted: %d pieces are now read" % len(accepted)


def _record_check(index, claims, batch, data):
    register = Register(index.root)
    answers = {}
    for verdict in data.get("verdicts") or []:
        if verdict.get("verdict") not in ("true", "false", "not shown"):
            raise CodemapError("record refused: verdict of %s must be true, false or not shown" % verdict.get("id"))
        if not isinstance(verdict.get("line"), int):
            raise CodemapError("record refused: %s has no line number" % verdict.get("id"))
        answers[verdict.get("id")] = verdict
    statements = batch["statements"]
    ids = {s["id"] for s in statements}
    if set(answers) != ids:
        raise CodemapError("record refused: unanswered %s, unknown %s"
                           % (sorted(ids - set(answers)), sorted(set(answers) - ids)))
    pieces = []
    for k in batch["pieces"]:
        piece, row = index.by_key.get(tuple(k)), register.rows.get(tuple(k))
        if not piece or not row or row["code_hash"] != piece["code_hash"]:
            claims["batches"].pop(data["batch"])
            _save_claims(index, claims)
            raise CodemapError("record refused: %s::%s changed since the batch was made; batch released" % tuple(k[:2]))
        if row["reader"] == data["by"]:
            raise CodemapError("record refused: the reader cannot check its own work")
        pieces.append((piece, row))
    planted = [s for s in statements if s["planted"]]
    found = sum(1 for s in planted if answers[s["id"]]["verdict"] != "true")
    if planted and found < PASS_SHARE * len(planted):
        claims["batches"].pop(data["batch"])
        _save_claims(index, claims)
        raise CodemapError("record refused: %d of %d planted mistakes found; the whole batch must be "
                           "checked again" % (found, len(planted)))
    passed = 0
    for i, (piece, row) in enumerate(pieces):
        failed = [s for s in statements if s["piece"] == i and not s["planted"]
                  and answers[s["id"]]["verdict"] != "true"]
        if failed:
            note = "; ".join("%s: %s (line %d)" % (answers[s["id"]]["verdict"], s["text"][:80],
                                                   answers[s["id"]]["line"]) for s in failed)
            register.put(row_comp(register, piece), piece, status="listed", checker=data["by"], note=note,
                         hash=piece["hash"])
        else:
            passed += 1
            register.put(row_comp(register, piece), piece, status="checked", checker=data["by"], note="",
                         hash=piece["hash"])
    register.save()
    claims["batches"].pop(data["batch"])
    _save_claims(index, claims)
    return "planted mistakes found: %d of %d\nchecked: %d pieces, back to the reader: %d" % (
        found, len(planted), passed, len(pieces) - passed)


def row_comp(register, piece):
    return register.where.get(key(piece)) or piece["comp"]


def _close(claims, batch_id, done):
    batch = claims["batches"].get(batch_id)
    if not batch:
        return
    batch["pieces"] = [k for k in batch["pieces"] if tuple(k) not in done]
    batch["paths"] = sorted({k[0] for k in batch["pieces"]})
    if not batch["pieces"]:
        del claims["batches"][batch_id]
