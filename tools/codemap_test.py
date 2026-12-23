#!/usr/bin/env python3
"""Tests for the codemap core. A stub stands in for the parsers (same contract)."""
import json
import re
import subprocess
import sys
import tempfile
import types
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from codemap import batches, check, commands  # noqa: E402
from codemap.classify import Classifier, Components  # noqa: E402
from codemap.common import CodemapError, glob_regex, write_tsv  # noqa: E402
from codemap.graph import DEAD_COLUMNS, Graph, dead_rows  # noqa: E402
from codemap.index import Index  # noqa: E402
from codemap.register import Register, status, sync  # noqa: E402


def stub_parse(root, files):
    """A toy language: `fn name() {` ... `}` at column 0, `#[test]` and `#[export]` above."""
    result = {}
    for path in files:
        lines = (Path(root) / path).read_text(encoding="utf-8").splitlines()
        pieces, top_calls, inside = [], [], None
        for n, line in enumerate(lines, 1):
            match = re.match(r"(?:pub )?fn (\w+)", line)
            if match and inside is None:
                start = n
                while start > 1 and lines[start - 2].startswith(("#[", "///")):
                    start -= 1
                above = lines[start - 1:n - 1]
                inside = {"kind": "function", "name": match[1], "qualname": match[1], "start": start,
                          "sig": n, "test": "#[test]" in above,
                          "entry": "main" if match[1] == "main" else "export" if "#[export]" in above else None,
                          "cfg": None, "calls": []}
            code = line.split("//")[0]
            for call in re.finditer(r"(?<!fn )\b((?:\w+::)*)(\w+)\(", code):
                item = {"name": call[2], "qual": call[1] + call[2], "line": n,
                        "kind": "path" if call[1] else "free"}
                (inside["calls"] if inside else top_calls).append(item)
            if inside and (line == "}" or (n == inside["sig"] and line.endswith("}"))):
                inside["end"] = n
                pieces.append(inside)
                inside = None
        if lines:
            pieces.append({"kind": "module", "name": "<top>", "qualname": "<top>", "start": 1, "sig": 1,
                           "end": len(lines), "calls": top_calls})
        result[path] = {"pieces": pieces, "errors": ["unclosed function"] if inside else []}
    return result


def stub_strip(path, text):
    return " ".join(re.sub(r"//.*", "", text).split())


STUB = types.SimpleNamespace(parse=stub_parse, strip_comments=stub_strip, LANGS={".rs": "rust"})

LIB = """\
//! A library.

/// Adds one.
fn add_one(x: u32) -> u32 {
    x + 1
}

pub fn main() {
    add_one(1);
}

fn orphan() {
    orphan_child();
}

fn orphan_child() {}

fn named_only() {}

fn test_helper() {}

#[test]
fn works() {
    test_helper();
}
// named_only is mentioned here
"""

LONG = "fn long_one() {\n" + "".join("    let v%d = %d;\n" % (i, i + 100) for i in range(30)) + "}\n"

FILES_TSV = [("**/*.rs", "code", ""), ("**/*.md", "documentation", ""), ("**/*.tsv", "data", ""),
             (".gitignore", "data", ""), ("web/copy.rs", "copy", "src/lib.rs")]


class Repo(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.addCleanup(self.tmp.cleanup)
        self.git("init", "-q")
        self.git("config", "user.email", "test@example.invalid")
        self.git("config", "user.name", "test")
        self.git("config", "core.autocrlf", "false")
        self.write("docs/code/files.tsv",
                   "pattern\tclass\tsource\tnote\n" + "".join("%s\t%s\t%s\n" % r for r in FILES_TSV))
        self.components("pending")
        self.write(".gitignore", "target/\n")
        self.write("src/lib.rs", LIB)
        self.write("web/copy.rs", LIB)

    def git(self, *args):
        subprocess.run(["git", "-C", str(self.root), *args], check=True, capture_output=True)

    def write(self, path, text):
        file = self.root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_bytes(text.encode("utf-8"))

    def components(self, state):
        self.write("docs/code/components.tsv", "name\tprefixes\tphase\tstate\nlib\tsrc/\t1\t%s\nrest\t*\t2\tpending\n"
                   % state)

    def index(self):
        self.git("add", "-A")
        return Index(self.root, parsers=STUB)

    def piece(self, index, name):
        return commands.one(index, name)

    def submit(self, data):
        file = self.root / "target/record.json"
        file.parent.mkdir(exist_ok=True)
        file.write_text(json.dumps(data), encoding="utf-8")
        return batches.record(self.index(), file)

    def reader_row(self, piece, **extra):
        row = {"path": piece["path"], "qualname": piece["qualname"], "ordinal": piece["ordinal"],
               "hash": piece["hash"], "what": "It is the function `%s`. It does its work." % piece["name"],
               "why_source": "unknown", "exits": {"returns": [], "errors": [], "state": []}}
        row.update(extra)
        return row


class Classification(Repo):
    def test_globs(self):
        self.assertTrue(glob_regex("**/*.rs").match("a.rs"))
        self.assertTrue(glob_regex("**/*.rs").match("a/b/c.rs"))
        self.assertFalse(glob_regex("docs/*.md").match("docs/a/b.md"))

    def test_exact_row_wins_then_last_glob(self):
        classes = Classifier([{"pattern": p, "class": c, "source": ""} for p, c in
                              (("a/x.rs", "generated"), ("**/*.rs", "code"), ("a/**", "third-party"))])
        self.assertEqual(classes.row("a/x.rs")["class"], "generated")
        self.assertEqual(classes.row("a/y.rs")["class"], "third-party")
        self.assertIsNone(classes.row("z.bin"))

    def test_longest_prefix_component(self):
        comps = Components([{"name": n, "prefixes": p, "phase": "1", "state": "pending"} for n, p in
                            (("android", "android/"), ("voice", "android/app/Media.kt"), ("rest", "*"))])
        self.assertEqual(comps.of("android/app/Media.kt"), "voice")
        self.assertEqual(comps.of("android/app/Other.kt"), "android")
        self.assertEqual(comps.of("tools/a.py"), "rest")

    def test_unclassified_and_copy_fail_check(self):
        self.write("odd.xyz", "?")
        self.write("web/copy.rs", LIB + "// changed\n")
        fail, _ = check.check(self.index())
        self.assertIn("unclassified file: odd.xyz", fail)
        self.assertIn("copy differs: web/copy.rs is not src/lib.rs", fail)


class Lines(Repo):
    def test_every_line_has_one_owner(self):
        index = self.index()
        pieces = index.by_path["src/lib.rs"]
        owned = sorted(n for p in pieces for a, b in p["owned"] for n in range(a, b + 1))
        self.assertEqual(owned, list(range(1, len(LIB.splitlines()) + 1)))
        top = [p for p in pieces if p["kind"] == "top"]
        self.assertEqual(len(top), 1)
        self.assertEqual(self.piece(index, "add_one")["start"], 3)

    def test_line_endings_do_not_change_hashes(self):
        before = self.piece(self.index(), "add_one")["hash"]
        self.write("src/lib.rs", LIB.replace("\n", "\r\n"))
        self.assertEqual(self.piece(self.index(), "add_one")["hash"], before)

    def test_parser_errors_and_bad_ranges_fail(self):
        self.write("src/broken.rs", "fn open() {\n")
        fail, _ = check.check(self.index())
        self.assertIn("parse: src/broken.rs: unclosed function", fail)

    def test_cache_parses_only_changed_files(self):
        self.index()
        self.assertEqual(self.index().parsed_now, 0)
        self.write("src/lib.rs", LIB + "fn more() {}\n")
        self.assertEqual(self.index().parsed_now, 1)


class Dead(Repo):
    def verdicts(self):
        return {p["name"]: v for p, v in Graph(self.index()).dead() if p["path"] == "src/lib.rs"}

    def test_verdicts(self):
        (self.root / "web/copy.rs").unlink()
        self.assertEqual(self.verdicts(), {"orphan": "dead", "orphan_child": "dead",
                                           "named_only": "maybe", "test_helper": "test-only"})

    def test_list_only_shrinks(self):
        (self.root / "web/copy.rs").unlink()
        index = self.index()
        write_tsv(self.root / "docs/code/dead.tsv", DEAD_COLUMNS, dead_rows(Graph(index).dead()))
        self.assertEqual(check.check(self.index())[0], [])
        self.write("src/lib.rs", LIB + "fn fresh_dead() {}\n")
        self.assertEqual(check.check(self.index())[0], ["new dead code: src/lib.rs::fresh_dead"])
        self.write("src/lib.rs", LIB.replace("    add_one(1);", "    add_one(1);\n    orphan();"))
        fail = check.check(self.index())[0]
        self.assertIn("dead.tsv: no longer dead, remove the row: src/lib.rs::orphan", fail)


class RegisterStates(Repo):
    def test_pending_components_get_no_rows(self):
        self.assertEqual(sync(self.index(), Register(self.root))["added"], 0)
        self.assertFalse((self.root / "docs/code/register").exists())

    def test_missing_stale_renamed_and_finished(self):
        self.components("started")
        self.assertIn("not in the register: src/lib.rs::add_one (run scan)", check.check(self.index())[0])
        sync(self.index(), Register(self.root))
        self.assertEqual([f for f in check.check(self.index())[0] if "register" in f], [])
        register = Register(self.root)
        index = self.index()
        register.put("lib", self.piece(index, "add_one"), status="checked")
        register.save()
        self.write("src/lib.rs", LIB.replace("add_one", "plus_one"))
        index = self.index()
        self.assertEqual(sync(index, Register(self.root))["moved"], 1)
        row = Register(self.root).rows[("src/lib.rs", "plus_one", 1)]
        self.assertEqual(status(row, self.piece(index, "plus_one")), "checked")
        self.write("src/lib.rs", LIB.replace("add_one", "plus_one").replace("x + 1", "x + 2"))
        index = self.index()
        sync(index, Register(self.root))
        row = Register(self.root).rows[("src/lib.rs", "plus_one", 1)]
        self.assertEqual(status(row, self.piece(index, "plus_one")), "stale")
        self.components("finished")
        self.assertIn("stale in finished component lib: src/lib.rs::plus_one", check.check(self.index())[0])
        fail, warn = check.check(self.index(), branch=True)
        self.assertIn("stale in finished component lib: src/lib.rs::plus_one", warn)
        self.assertNotIn("stale in finished component lib: src/lib.rs::plus_one", fail)

    def test_component_page(self):
        digest = self.piece(self.index(), "add_one")["hash"]
        self.write("docs/code/lib.md", "<!-- relies: src/lib.rs::add_one@%s, src/lib.rs::gone@0 -->\n" % digest)
        fail = [f for f in check.check(self.index())[0] if f.startswith("lib.md")]
        self.assertEqual(fail, ["lib.md: broken name src/lib.rs::gone@0"])


class Batches(Repo):
    def setUp(self):
        super().setUp()
        (self.root / "web/copy.rs").unlink()
        self.components("started")
        self.write("src/long.rs", LONG)

    def test_two_batches_never_share_a_file(self):
        first = batches.next_batch(self.index(), "lib", "read", max_bytes=10)
        second = batches.next_batch(self.index(), "lib", "read", max_bytes=10)
        files = lambda b: set(re.findall(r"== (\S+?)::", b))
        self.assertFalse(files(first) & files(second))
        self.assertIn("nothing to read", batches.next_batch(self.index(), "lib", "read"))
        batches.release(self.index())
        self.assertIn("BATCH r-3", batches.next_batch(self.index(), "lib", "read"))

    def test_select(self):
        self.write("target/select.txt", "src/lib.rs::add_*\n")
        out = batches.next_batch(self.index(), "lib", "read", select=self.root / "target/select.txt")
        self.assertIn("1 of 1 pieces", out)

    def comment_functions(self):
        """What a reader does between `next` and `record`: a comment above every bare function."""
        for path in ("src/lib.rs", "src/long.rs"):
            lines = (self.root / path).read_text(encoding="utf-8").splitlines()
            out = []
            for line in lines:
                if re.match(r"(?:pub )?fn ", line) and not (out and out[-1].startswith(("///", "#["))):
                    out.append("/// Does its work.")
                out.append(line)
            self.write(path, "\n".join(out) + "\n")
            if path == "src/lib.rs":
                self.write("web/copy.rs", "\n".join(out) + "\n")

    def refused(self, row, message):
        with self.assertRaisesRegex(CodemapError, message):
            self.submit({"role": "read", "component": "lib", "by": "a", "rows": [row]})

    def test_record_refuses_bad_rows(self):
        index = self.index()
        add, long_one = self.piece(index, "add_one"), self.piece(index, "long_one")
        self.refused(self.reader_row(add, hash="000000000000"), "wrong hash")
        self.refused(self.reader_row(add, qualname="nobody"), "no such piece")
        self.refused(self.reader_row(long_one, ranges=[[1, 32, "Sets values."]]), "no comment above")
        for comment, message in (("It calls `no_such_thing`.", "name no_such_thing does not exist"),
                                 ("It adds 4711.", "number 4711")):
            self.write("src/lib.rs", LIB.replace("Adds one.", comment))
            self.refused(self.reader_row(self.piece(self.index(), "add_one")), message)
        self.write("src/lib.rs", LIB)
        self.comment_functions()
        long_one = self.piece(self.index(), "long_one")
        self.refused(self.reader_row(long_one, ranges=[[1, 10, "Sets values."]]), "ranges leave")
        self.submit({"role": "read", "component": "lib", "by": "a",
                     "rows": [self.reader_row(long_one, ranges=[[1, 33, "Sets values from 100."]])]})

    def test_edited_comment_is_handed_out_again(self):
        self.read_everything()
        text = (self.root / "src/lib.rs").read_text(encoding="utf-8")
        for path in ("src/lib.rs", "web/copy.rs"):
            self.write(path, text.replace("Adds one.", "Adds one to x."))
        self.assertIn("add_one", batches.next_batch(self.index(), "lib", "read"))

    def test_record_refuses_changed_code(self):
        batch = batches.next_batch(self.index(), "lib", "read").split()[1]
        handed = batches.load_claims(self.index())["batches"][batch]["handed"]
        n = next(i for i, h in enumerate(handed, 1) if h["key"][1] == "add_one")
        self.write("src/lib.rs", LIB.replace("x + 1", "x + 2"))
        with self.assertRaisesRegex(CodemapError, "only comments may be added"):
            self.submit({"role": "read", "batch": batch, "by": "a", "rows": [
                {"n": n, "hash": handed[n - 1]["hash"], "why_source": "unknown"}]})

    def read_everything(self):
        out = batches.next_batch(self.index(), "lib", "read")
        batch = out.split()[1]
        index = self.index()
        rows = []
        for n, handed in enumerate(batches.load_claims(index)["batches"][batch]["handed"], 1):
            piece = index.by_key[tuple(handed["key"])]
            ranges = [[piece["sig"], piece["end"], "The body does the work."]] if piece["nlines"] > 25 else []
            rows.append({"n": n, "hash": handed["hash"], "why_source": "unknown", "ranges": ranges,
                         "what": "It is the top level code."})
        self.comment_functions()  # moves lines; the handed hashes must still be accepted
        self.submit({"role": "read", "batch": batch, "by": "reader", "rows": rows})
        self.assertEqual(batches.load_claims(index)["batches"], {})

    def answers(self, batch, honest):
        statements = batches.load_claims(self.index())["batches"][batch]["statements"]
        return [{"id": s["id"], "verdict": "false" if honest and s["planted"] else "true", "line": 1}
                for s in statements]

    def test_second_reader(self):
        self.read_everything()
        out = batches.next_batch(self.index(), "lib", "check")
        batch = out.split()[1]
        self.assertNotIn("/// Adds one.", out)  # comments are removed; the text is only a statement
        self.assertNotIn("planted", out)
        statements = batches.load_claims(self.index())["batches"][batch]["statements"]
        self.assertTrue(any(s["planted"] for s in statements))
        with self.assertRaisesRegex(CodemapError, "own work"):
            self.submit({"role": "check", "batch": batch, "by": "reader", "verdicts": self.answers(batch, True)})
        with self.assertRaisesRegex(CodemapError, "planted mistakes found"):
            self.submit({"role": "check", "batch": batch, "by": "second", "verdicts": self.answers(batch, False)})
        batch = batches.next_batch(self.index(), "lib", "check").split()[1]
        message = self.submit({"role": "check", "batch": batch, "by": "second",
                               "verdicts": self.answers(batch, True)})
        self.assertIn("back to the reader: 0", message)
        index = self.index()
        row = Register(self.root).rows[("src/lib.rs", "add_one", 1)]
        self.assertEqual(status(row, self.piece(index, "add_one")), "checked")


class Narrowing(unittest.TestCase):
    """Which of several functions with one name a call means."""

    def graph(self, pieces, calls, lang="kotlin"):
        made = [{"path": path, "qualname": qual, "name": re.split(r"::|\.", qual)[-1], "kind": "function",
                 "ordinal": 1, "test": False, "sig": n, "start": n, "end": n, "owned": [[n, n]], "calls": [],
                 "entry": None} for n, (path, qual) in enumerate(pieces, 1)]
        made[0]["calls"] = [dict({"qual": None, "line": 1}, **c) for c in calls]
        index = types.SimpleNamespace(
            root=Path("."), pieces=made, files={p["path"]: {"lang": lang} for p in made},
            by_path={path: [p for p in made if p["path"] == path] for path, _ in pieces},
            by_key={(p["path"], p["qualname"], 1): p for p in made})
        graph = Graph(index, exact=False)
        sure = sorted(k[1] for k, (how, _) in graph.edges.get((pieces[0][0], pieces[0][1], 1), {}).items()
                      if how == "name")
        return graph, sure

    PLAYERS = [("a.kt", "Player::play"), ("a.kt", "Player::stop"), ("a.kt", "Recorder::stop"),
               ("b.kt", "Cmd::stats"), ("a.kt", "Other::stats")]

    def test_own_class(self):
        for call, want in (({"name": "stop", "kind": "free"}, ["Player::stop"]),
                           ({"name": "stop", "kind": "method", "qual": "this.stop"}, ["Player::stop"]),
                           ({"name": "stop", "kind": "method"}, []),
                           ({"name": "stop", "kind": "free", "recv": True}, [])):
            self.assertEqual(self.graph(self.PLAYERS, [call])[1], want, call)

    def test_javascript_plain_call_is_no_method(self):
        self.assertEqual(self.graph(self.PLAYERS, [{"name": "stop", "kind": "free"}], "js")[1], [])

    def test_qualifier_on_a_method(self):
        call = {"name": "stats", "kind": "method", "qual": "Cmd.stats"}
        self.assertEqual(self.graph(self.PLAYERS, [call])[1], ["Cmd::stats"])
        call["qual"] = "cmd.stats"  # a variable says nothing
        self.assertEqual(self.graph(self.PLAYERS, [call])[1], [])

    def test_local_call_is_listed_not_resolved(self):
        graph, sure = self.graph(self.PLAYERS, [{"name": "stop", "kind": "local"}])
        self.assertEqual(sure, [])
        self.assertEqual(graph.local[("a.kt", "Player::play", 1)], [("stop", 1)])


class Ranges(Repo):
    comment_functions, read_everything = Batches.comment_functions, Batches.read_everything

    def setUp(self):
        super().setUp()
        (self.root / "web/copy.rs").unlink()
        self.components("started")
        self.write("src/long.rs", LONG)

    def test_ranges_follow_comments_added_later(self):
        self.read_everything()
        index = self.index()
        long_one = self.piece(index, "long_one")
        old = batches.description(self.root, long_one)["ranges"][0]
        text = (self.root / "src/long.rs").read_text(encoding="utf-8")
        self.write("src/long.rs", "// one\n// two\n\n" + text)
        index = self.index()
        long_one = self.piece(index, "long_one")
        claims = batches._claims_of(long_one, batches.description(self.root, long_one), index.lines_of(long_one))
        self.assertIn("Lines %d-%d: %s" % (old[0] + 3, old[1] + 3, old[2]), claims)
        record = batches.description(self.root, long_one)
        del record["lines"]  # an old record: rather no numbers than wrong ones
        self.assertIn("One part of the body: %s" % old[2], batches._claims_of(long_one, record))

    def test_and_is_not_swapped(self):
        self.assertFalse(any("and" in pair for pair in batches.SWAPS))


class Lookups(Repo):
    def test_show_find_impact_flow_file(self):
        (self.root / "web/copy.rs").unlink()
        index = self.index()
        graph = Graph(index)
        shown = "\n".join(commands.show(index, graph, "add_one"))
        self.assertIn("src/lib.rs::add_one", shown)
        self.assertIn("Adds one.", shown)
        self.assertRegex(shown, r"CALLED BY  main  src/lib.rs:9  \[name\]")
        self.assertIn("add_one", commands.find(index, ["adds"])[0])
        # one word that matches nothing must not hide the functions that match the others
        self.assertIn("add_one", commands.find(index, ["adds", "zzzz"])[0])
        self.assertIn("1 callers", commands.impact(index, graph, "add_one")[0])
        self.assertEqual(len(commands.flow(index, graph, "main", "add_one")), 2)
        self.assertIn("function", "\n".join(commands.file_listing(index, "lib.rs")))


class VerifyComments(Repo):
    def test_only_comments(self):
        self.git("add", "-A")
        self.git("commit", "-qm", "base")
        self.write("src/lib.rs", LIB.replace("/// Adds one.", "/// Adds exactly one."))
        self.assertEqual(check.verify_comments(self.index(), "HEAD"), [])
        self.write("src/lib.rs", LIB.replace("x + 1", "x + 2"))
        self.assertEqual(check.verify_comments(self.index(), "HEAD"), ["code changed: src/lib.rs"])


if __name__ == "__main__":
    unittest.main()
