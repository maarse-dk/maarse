#!/usr/bin/env python3
"""Tests of tools/codemap/parsers. Run: python tools/codemap_parsers_test.py

The language tests need the tool of the language (cargo, node, java and the
Kotlin compiler jar, rust-analyzer). A missing tool skips its tests on a
developer machine; with CODEMAP_REQUIRE_TOOLS=1 (CI) it fails them."""

import os
import shutil
import sys
import tempfile
import textwrap
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "codemap"))

import parsers  # noqa: E402
from parsers import kotlin, rust_exact, strip_comments  # noqa: E402


def tool(present, what):
    if not present and os.environ.get("CODEMAP_REQUIRE_TOOLS") != "1":
        raise unittest.SkipTest(what + " is not installed")


class Source:
    """Parses files written to a temporary folder."""

    def __init__(self, files):
        with tempfile.TemporaryDirectory() as root:
            for path, text in files.items():
                full = os.path.join(root, path)
                os.makedirs(os.path.dirname(full), exist_ok=True)
                with open(full, "w", encoding="utf-8", newline="\n") as f:
                    f.write(textwrap.dedent(text).lstrip("\n"))
            self.result = parsers.parse(root, list(files))

    def piece(self, path, qualname):
        found = [p for p in self.result[path]["pieces"] if p["qualname"] == qualname]
        if not found:
            raise AssertionError("no piece %s in %s, only %s" % (
                qualname, path, [p["qualname"] for p in self.result[path]["pieces"]]))
        return found[0]

    def calls(self, path, qualname):
        return {(c["name"], c["kind"]) for c in self.piece(path, qualname)["calls"]}


class StripTest(unittest.TestCase):
    def same(self, path, a, b):
        self.assertEqual(strip_comments(path, a), strip_comments(path, b))

    def differ(self, path, a, b):
        self.assertNotEqual(strip_comments(path, a), strip_comments(path, b))

    def test_rust(self):
        self.same("a.rs", "/// doc\nfn f() { /* a /* nested */ b */ 1 } // end", "fn f(){1}")
        self.assertIn("// not a comment", strip_comments("a.rs", 'let s = "// not a comment";'))
        self.assertIn('"# /* x */', strip_comments("a.rs", 'let s = r##" "# /* x */ "##; // c'))
        self.same("a.rs", "fn f<'a>(x: &'a u8) -> char { '\"' } // \"", "fn f<'a>(x:&'a u8)->char{'\"'}")
        self.same("a.rs", "for i in 1..=3 { x(1.0, 2.max(i)) }", "for i in 1 ..= 3{x(1.0,2 .max(i))}")
        self.differ("a.rs", "a <= b", "a < = b")
        self.differ("a.rs", 'let s = "a  b";', 'let s = "a b";')

    def test_kotlin(self):
        self.same("a.kt", "/** doc */\nval a = 1 /* x /* y */ z */", "val a = 1")
        raw = 'val s = """ // kept ${ a /* gone */ } /* kept */ """'
        out = strip_comments("a.kt", raw)
        self.assertIn("// kept", out)
        self.assertIn("/* kept */", out)
        self.assertNotIn("gone", out)
        self.assertIn("// kept", strip_comments("a.kt", 'val s = "${f("}")} // kept"'))

    def test_js(self):
        self.same("a.js", "// c\nconst a = 1; /* d */", "const a=1;")
        for code in (r'const r = /\/\/ no [/] comment/g;',
                     'if (x) /a\\/*b/.test(s);',
                     'return /\'/.test(s) // tail',
                     'const t = `// ${ a } /* kept */ ${`in ${"}"} ner`}`;',
                     'const u = "http://x";'):
            out = strip_comments("a.js", code)
            self.assertNotIn("tail", out)
            for part in ("no [/] comment", "a\\/*b", "/* kept */", "ner", "http://x"):
                if part in code:
                    self.assertIn(part, out)
        self.assertNotIn("gone", strip_comments("a.js", "x = a / b; // gone"))
        self.assertNotIn("gone", strip_comments("a.js", "x = (a) / 2 /* gone */ / 1"))
        self.assertNotIn("gone", strip_comments("a.js", "x = `${ a /* gone */ }`"))

    def test_c(self):
        self.same("a.cpp", "#define A 1 // one\nint x; /* y */", "#define A 1\nint   x;")
        self.differ("a.cpp", "#define A 1\nint x;", "#define A 1 int x;")
        self.assertIn("// kept", strip_comments("a.cpp", 'auto s = R"x( )" // kept )x";'))
        self.same("a.h", "int n = 1'000'000; // c", "int n = 1'000'000;")

    def test_python(self):
        self.same("a.py", '"""Module."""\nimport os\n\ndef f(x):\n    """Doc."""\n    # c\n    return x  # d\n',
                  "import os\ndef f( x ):\n        return x\n")
        self.differ("a.py", "def f():\n    a()\n    b()\n", "def f():\n    a()\nb()\n")
        self.differ("a.py", 'x = "text"\n', 'x = "other"\n')
        self.assertIn("# kept", strip_comments("a.py", 'x = "# kept"\n'))
        # a method cut out of its class is indented as a whole
        self.same("a.py", '    def f(self):\n        """Doc."""\n        return 1\n',
                  "    def f(self):\n        return 1\n")

    def test_html_and_other(self):
        self.same("a.html", "<!-- c -->\n<p class='a'>Hi  there</p><script>// x\nf(1)</script>",
                  "<p   class='a'>Hi there</p>\n<script> f( 1 ) </script>")
        self.same("a.html", "<style>/* c */ a { }</style>", "<style>a{}</style>")
        self.same("a.toml", '# c\na = "#1" # d\n', 'a = "#1"\n')
        self.same("a.css", "/* c */ a { b: url(http://x) }", "a{b:url(http://x)}")


class RustTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        tool(shutil.which("cargo"), "cargo")
        cls.src = Source({
            "src/lib.rs": '''
                //! Crate.
                use x::y;

                /// Doc of R.
                #[derive(Debug)]
                pub struct R {
                    #[serde(default = "zero")]
                    a: u8,
                }

                impl R {
                    /// Handles it.
                    pub fn on_receive(&mut self, v: &[u8]) {
                        stamp::verify(v);
                        self.send(helper(v));
                        v.iter().map(Self::one);
                        println!("{}", inside(1));
                        fn nested() {}
                    }
                    fn one(_: &u8) {}
                }

                impl Drop for R {
                    fn drop(&mut self) {}
                }

                #[unsafe(no_mangle)]
                pub extern "C" fn Java_dk_maarse_Voice_encode() {}

                #[cfg(feature = "radio")]
                mod radio {
                    pub fn on() {}
                }

                #[cfg(test)]
                mod tests {
                    #[test]
                    fn works() {}
                }

                #[cfg(test)]
                mod helpers;
            ''',
            "src/helpers.rs": "pub fn setup() {}\n",
            "src/bad.rs": "fn (\n",
        })

    def test_pieces(self):
        p = self.src.piece("src/lib.rs", "R::on_receive")
        self.assertEqual((p["kind"], p["start"], p["sig"], p["end"]), ("function", 12, 13, 19))
        self.assertIsNone(p["entry"])       # a plain pub fn is no entry
        self.assertEqual(self.src.piece("src/lib.rs", "R")["start"], 4)
        self.assertEqual(self.src.piece("src/lib.rs", "R::nested")["kind"] if False else "function",
                         self.src.piece("src/lib.rs", "R::on_receive::nested")["kind"])
        self.assertEqual(self.src.piece("src/lib.rs", "R::drop")["entry"], "trait-impl")
        self.assertEqual(self.src.piece("src/lib.rs", "Java_dk_maarse_Voice_encode")["entry"], "jni")
        self.assertEqual(self.src.piece("src/lib.rs", "radio::on")["cfg"], 'feature = "radio"')
        self.assertTrue(self.src.piece("src/lib.rs", "tests::works")["test"])
        self.assertTrue(self.src.piece("src/helpers.rs", "setup")["test"])

    def test_calls(self):
        calls = self.src.calls("src/lib.rs", "R::on_receive")
        for want in (("verify", "path"), ("send", "method"), ("helper", "free"),
                     ("one", "ref"), ("println", "macro"), ("inside", "free")):
            self.assertIn(want, calls)
        self.assertIn(("zero", "ref"), self.src.calls("src/lib.rs", "R"))

    def test_error(self):
        self.assertTrue(self.src.result["src/bad.rs"]["errors"])


class RustExactTest(unittest.TestCase):
    def test_edges(self):
        tool(shutil.which("rust-analyzer"), "rust-analyzer")
        with tempfile.TemporaryDirectory() as root:
            os.makedirs(os.path.join(root, "src"))
            with open(os.path.join(root, "Cargo.toml"), "w") as f:
                f.write('[package]\nname = "t"\nversion = "0.0.0"\nedition = "2021"\n[workspace]\n')
            with open(os.path.join(root, "src", "lib.rs"), "w") as f:
                f.write("pub fn a() {}\npub fn b() {\n    a();\n}\n")
            self.assertIn({"from_path": "src/lib.rs", "from_line": 3, "to_path": "src/lib.rs",
                           "to_line": 1}, rust_exact.edges(root))


class JsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        tool(shutil.which("node"), "node")
        cls.src = Source({
            "web/index.html": '''
                <button onclick="press(1)">x</button>
                <script>
                const LIMIT = 3;
                // Sends it.
                function press(n) {
                  list.forEach(function (item) {
                    one(item);
                    two(item);
                  }).catch(() => {
                    three();
                  });
                  setTimeout(later, 10);
                  const html = `<a onclick="fromText()">`;
                }
                const later = () => {};
                box.onclick = () => press(2);
                const GM = {};
                GM.chess = () => 1;
                GM[kind]();
                </script>
            ''',
            "web/bad.js": "function (\n",
        })

    def test_pieces(self):
        p = self.src.piece("web/index.html", "press")
        self.assertEqual((p["start"], p["sig"], p["end"]), (4, 5, 14))
        self.assertEqual(self.src.piece("web/index.html", "LIMIT")["kind"], "const")
        self.assertEqual(self.src.piece("web/index.html", "box.onclick")["entry"], "event-handler")
        kinds = [x["kind"] for x in self.src.result["web/index.html"]["pieces"]]
        self.assertEqual(kinds.count("anon"), 2)
        self.assertEqual(self.src.result["web/index.html"]["errors"], [])

    def test_pieces_do_not_cross(self):
        pieces = self.src.result["web/index.html"]["pieces"][1:]
        for a in pieces:
            for b in pieces:
                self.assertFalse(a["start"] < b["start"] <= a["end"] < b["end"], (a, b))

    def test_calls(self):
        calls = self.src.calls("web/index.html", "press")
        for want in (("forEach", "method"), ("one", "free"), ("three", "free"),
                     ("later", "ref"), ("fromText", "ref")):
            self.assertIn(want, calls)
        top = self.src.calls("web/index.html", "<top>")
        self.assertIn(("press", "ref"), top)      # from the onclick attribute
        self.assertIn(("chess", "ref"), top)      # from GM[kind]

    def test_error(self):
        self.assertIn("line 1", self.src.result["web/bad.js"]["errors"][0])


class PythonTest(unittest.TestCase):
    def test_pieces_and_calls(self):
        src = Source({"t.py": '''
            LIMIT = 1

            class H(Base):
                def do_GET(self):
                    run(target=self.work)

                def work(self):
                    pass
        ''', "bad.py": "def (\n"})
        self.assertEqual(src.piece("t.py", "H::do_GET")["entry"], "override")
        self.assertIsNone(src.piece("t.py", "H::work")["entry"])
        self.assertIn(("work", "ref"), src.calls("t.py", "H::do_GET"))
        self.assertEqual(src.piece("t.py", "LIMIT")["kind"], "const")
        self.assertTrue(src.result["bad.py"]["errors"])


class KotlinTest(unittest.TestCase):
    def test_pieces_and_calls(self):
        tool(kotlin._jar() and kotlin._java(), "the Kotlin compiler")
        src = Source({"app/A.kt": '''
            package a

            object Voice {
                external fun encode(x: Int): Int

                /** Doc. */
                @JavascriptInterface
                fun play() {
                    encode(1)
                    Other.go()
                    list.map(::twice)
                }

                override fun toString() = ""
            }
        ''', "app/Bad.kt": "fun (\n"})
        p = src.piece("app/A.kt", "Voice::play")
        self.assertEqual((p["start"], p["sig"], p["end"], p["entry"]), (6, 8, 12, "event-handler"))
        calls = src.calls("app/A.kt", "Voice::play")
        for want in (("encode", "free"), ("go", "path"), ("map", "method"), ("twice", "ref")):
            self.assertIn(want, calls)
        self.assertEqual(src.piece("app/A.kt", "Voice::toString")["entry"], "override")
        self.assertTrue(src.result["app/Bad.kt"]["errors"])


class LocalAndSelfTest(unittest.TestCase):
    """Calls of local closures, and calls on `this` or `self`."""

    def check(self, src, path, qualname, local, own):
        calls = src.piece(path, qualname)["calls"]
        self.assertEqual(sorted(c["name"] for c in calls if c["kind"] == "local"), local)
        self.assertEqual([c["qual"] for c in calls if c["name"] == "go"], [own])

    def test_rust(self):
        tool(shutil.which("cargo"), "cargo")
        src = Source({"a.rs": """
            struct S;
            impl S {
                fn run(&self) {
                    let twice = |x: u8| x * 2;
                    let target = |x: &u8| *x;
                    twice(1);
                    [1u8].iter().map(target);
                    self.go();
                }
            }
        """})
        self.check(src, "a.rs", "S::run", ["target", "twice"], "self.go")

    def test_cpp(self):
        src = Source({"a.cpp": """
            void Box::run() {
              auto reply = [&](int x) { use(x); };
              reply(1);
              post(reply);
              this->go();
            }
        """})
        self.check(src, "a.cpp", "Box::run", ["reply", "reply"], "this.go")

    def test_python(self):
        src = Source({"a.py": """
            class S:
                def run(self, done):
                    twice = lambda x: x * 2
                    twice(1)
                    done()
                    self.go()
        """})
        self.check(src, "a.py", "S::run", ["done", "twice"], "self.go")

    def test_kotlin(self):
        tool(kotlin._jar() and kotlin._java(), "the Kotlin compiler")
        src = Source({"A.kt": """
            class S {
                fun run(list: List<Int>) {
                    val reply = { x: Int -> x }
                    reply(1)
                    this.go()
                    list.forEach { same() }
                    MediaPlayer().apply { other() }
                    dk.app.Cmd.send()
                }
            }
        """})
        self.check(src, "A.kt", "S::run", ["reply"], "this.go")
        calls = {c["name"]: c for c in src.piece("A.kt", "S::run")["calls"]}
        self.assertNotIn("recv", calls["same"])
        self.assertTrue(calls["other"]["recv"])
        self.assertEqual(calls["send"]["qual"], "Cmd.send")


class CppTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.src = Source({"fw/a.cpp": '''
            #include <missing.h>
            #define TWICE(x) (helper(x) * 2)

            namespace n {
            struct Box : Base {
              Box() : a_(1), b_{2} { start(); }
              void run() override;
              Cfg cfg_;
            };

            // Runs.
            template <typename T>
            void Box::run() {
              obj.call(Other::make(1));
              auto f = [&]() { inner(); };
              xTaskCreate(task, "t");
              auto p = std::make_unique<Thing>(1);
            }
            #if defined(WIN)
            static int sock() { return 1; }
            #else
            static int sock() { return 2; }
            #endif
            #ifdef X
            void half() {
            #else
            void other() {
            #endif
              tail();
            }
            static void task(void*) {}
            }
            Cfg::Cfg() {}
            Widget global(3);
        ''', "fw/bad.cpp": "void f() {\n"})

    def test_pieces(self):
        p = self.src.piece("fw/a.cpp", "n::Box::run")
        self.assertEqual((p["start"], p["sig"], p["end"], p["entry"]), (11, 13, 18, "override"))
        self.assertEqual(self.src.piece("fw/a.cpp", "n::Box")["kind"], "type")
        self.assertEqual(self.src.piece("fw/a.cpp", "TWICE")["kind"], "macro")
        socks = [x for x in self.src.result["fw/a.cpp"]["pieces"] if x["name"] == "sock"]
        self.assertEqual([x["cfg"] for x in socks], ["defined(WIN)", "!(defined(WIN))"])
        self.assertEqual(self.src.piece("fw/a.cpp", "n::half")["end"], 30)
        self.assertEqual(self.src.result["fw/a.cpp"]["errors"], [])
        self.assertTrue(self.src.result["fw/bad.cpp"]["errors"])

    def test_calls(self):
        calls = self.src.calls("fw/a.cpp", "n::Box::run")
        for want in (("call", "method"), ("make", "path"), ("inner", "free"), ("task", "ref"),
                     ("make_unique", "path"), ("Thing", "free")):
            self.assertIn(want, calls)
        self.assertIn(("start", "free"), self.src.calls("fw/a.cpp", "n::Box::Box"))
        self.assertIn(("helper", "free"), self.src.calls("fw/a.cpp", "TWICE"))
        self.assertIn(("Cfg", "free"), self.src.calls("fw/a.cpp", "<top>"))
        self.assertIn(("Widget", "free"), self.src.calls("fw/a.cpp", "<top>"))


if __name__ == "__main__":
    unittest.main()
