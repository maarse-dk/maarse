# codemap: build design (phase 0)

Full plan: `docs/maybe/code-documentation-plan.html` (private, read it first).
This file is the contract between the parts of the tool.

## Entry point and layout

`python tools/codemap.py <command>`. Python 3.12+, standard library only.
No installs. Node may use one vendored copy of `acorn` (MIT, keep its licence).

| Path | Owner | Content |
|---|---|---|
| `tools/codemap.py`, `tools/codemap/*.py` | core | CLI, classification, line ownership, hashes, register, checks, call graph, dead code, batches |
| `tools/codemap/parsers/` and helper folders below `tools/codemap/` | parsers | one parser per language, comment stripping, exact Rust references |
| `tools/codemap_test.py` | core | tests for the core |
| `tools/codemap_parsers_test.py` | parsers | tests for the parsers |

Working data goes to `target/codemap/` (not in git). Cargo builds started by the
tool use `target/codemap/cargo`.

## Parser contract

`tools/codemap/parsers/__init__.py` exposes:

```python
LANGS = {".rs": "rust", ".kt": "kotlin", ".kts": "kotlin", ".js": "js", ".mjs": "js",
         ".html": "html", ".c": "cpp", ".h": "cpp", ".cpp": "cpp", ".hpp": "cpp",
         ".py": "python"}            # everything else: "other"

def parse(root: str, files: list[str]) -> dict[str, dict]:
    """files are repo-relative with forward slashes.
    Returns {path: {"pieces": [Piece], "errors": [str]}}."""

def strip_comments(path: str, text: str) -> str:
    """The code without comments, doc comments, docstrings and layout, so that
    two texts that differ only in comments or whitespace give the same result."""
```

`Piece`:

```json
{"kind": "function|type|const|macro|module|anon",
 "name": "on_receive", "qualname": "Router::on_receive",
 "start": 120, "sig": 124, "end": 180,
 "test": false, "entry": null, "cfg": null,
 "calls": [{"name": "verify", "qual": "stamp::verify", "line": 130, "kind": "free"}]}
```

- Lines are 1-based and inclusive. `start` includes the doc comment, attributes,
  annotations and decorators directly above; `sig` is the signature line.
- Pieces may nest (a method in an impl, a named function inside a function).
  The core gives each line to the innermost piece. Lines in no piece become
  "top level" pieces made by the core. Parsers do not report those, but they do
  report calls made at top level in a piece with `kind: "module"` covering line
  1 to the last line, named `<top>`. The core gives that piece no lines.
- `anon`: unnamed function or closure long enough to be listed (JavaScript).
  Its calls also belong to the enclosing named piece.
- `call.kind`: `free`, `path`, `method`, `macro`, or `ref` (the function is used
  as a value: callback, method reference, handler name in a string or HTML
  attribute). `ref` matters: without it, live code looks dead.
  `local` is a call of a local closure, lambda or function value: no piece, listed
  as `[local]`.
- `qual` of `this.x()` and `self.x()` is `this.x` / `self.x`; the core then looks in
  the caller's own class first. `recv: true` (optional, Kotlin) marks a plain call
  inside a lambda that may have another `this`, so the own class is not preferred.
- `entry`: why this piece can be called from outside the call graph, else null:
  `main`, `jni`, `wasm`, `ffi`, `interrupt`, `trait-impl`, `override`,
  `android-framework`, `event-handler`, `route`, `export`, `derive`, `build-script`.
  Be exact: a plain `pub fn` in our own workspace is not an entry.
- `test`: true for test functions and everything inside test modules/files.
- `cfg`: the condition that limits the piece to a board or system, else null.
- Parsers must work on a CI machine without ESP32 or MeshCore headers and without
  a built Android app. A file that cannot be parsed gives an error, never a
  silently empty result.

Exact Rust references: `parsers/rust_exact.py` exposes
`edges(root) -> list[{"from_path","from_line","to_path","to_line"}]` from
`rust-analyzer scip` (installed), for the workspace and, where they build, the
firmware crates. It returns `[]` with a message when rust-analyzer is missing.

## Core

Commands: `scan`, `show <name>`, `find <words>`, `impact <name>`,
`flow <from> <to>`, `file <path>`, `next`, `record <file>`, `check`, `dead`,
`verify-comments --base <rev>`, `stats`. Long answers are cut with "and N more".
`show` prints the layout of the example in section 4 of the plan.

- **Classes** (`docs/code/files.tsv`, rules plus explicit rows): code,
  third-party, generated, copy, data, documentation. Every file from
  `git ls-files` has exactly one. A `copy` names its source and `check` compares
  them byte for byte (`docs/denmark/client.html`). A row without wildcards beats
  wildcard rows; among wildcard rows the last match wins.
- **Components** (`docs/code/components.tsv`): name, path prefixes, plan phase,
  state `pending|started|finished`. A prefix ending in `/` is a folder, `*` is
  everything else; the longest match wins.
- **Register** (`docs/code/register/<component>.tsv`): path, qualname, ordinal,
  kind, hash, code_hash, status `listed|read|checked`, reader, checker,
  why_source, note. No line numbers. Rows are written only for components that
  are `started` or `finished`, so work elsewhere causes no churn. `stale` is
  computed: stored hash differs from the current one. A moved or renamed piece
  with the same code_hash (computed without the piece's own name) keeps its
  status. A register may hold rows for pieces in another component's files (the
  voice functions in `index.html` chosen with `--select`); a piece has at most
  one row. `scan` updates the registers. Blank top-level gaps need no row.
- **Descriptions** (what, ranges, exits, and the piece's lines of that day, so that
  ranges follow when comments are added) are kept in
  `docs/maybe/code-review/records/`, not in git; the register stores only status, people and the why source.
- **Line endings** are normalised before hashing.
- **Batches**: `next --component X --role read|check [--max-bytes 60000]
  [--select file]` prints a batch: code with line numbers and hashes plus one
  line for each thing called. It remembers what is handed out in
  `target/codemap/`; `next --release` puts it back. Two batches never share a file.
- **record** accepts JSON. Reader rows: path, qualname, ordinal, hash, what,
  why_source (`comment|decision|spec|commit:<id>|user|not needed|unknown`),
  ranges `[[from,to,text]]` (required over 25 lines, covering the body with no
  gaps), exits (returns, errors, changed state). It refuses a wrong hash, names
  that do not exist and numbers that are neither in the code nor in the source.
  Checker rows: statement id, verdict `true|false|not shown`, line.
- **Second reader and planted mistakes**: the check batch lists numbered
  statements next to the code with the new comments removed. About 5 % are false
  on purpose (a statement moved from another function, a changed number, a
  negation). The key is kept where the batch does not show it. `record` reports
  how many were found; under 90 % the whole batch goes back. A function becomes
  `checked` when none of its true-meant statements were answered false or not
  shown.
- **Call graph**: labels `exact` (rust_exact), `name`, `link` (rules for JNI and
  WebAssembly names, plus `docs/code/links.tsv`), `said`, `unknown`.
- **Dead code**: reachability from entry pieces and top-level code, following
  calls generously (an ambiguous name reaches every candidate of that language),
  so that live code is not reported. Unreached and the name used nowhere else in
  code, HTML or workflow files: `dead`. Unreached but the name occurs elsewhere:
  `maybe`. Reached only from tests: `test-only`. `docs/code/dead.tsv` is the
  starting list (path, qualname, verdict, reason); `check` fails on a new `dead`
  piece that is not in it, and on a listed row that is no longer dead (the list
  only shrinks). Exceptions are rows with verdict `keep` and a reason.
  Without `dead.tsv`, `check` only warns; `dead --write` creates it.
- **check** (exit 1 on failure): unclassified file; line without an owner; parse
  error; copy differs; in `started`/`finished` components a piece missing in the
  register; in `finished` components a piece that is stale or not checked
  (only a warning with `--branch`); broken name or changed hash in a component
  page `docs/code/<component>.md` (pages list what they rely on in a
  `<!-- relies: path::qualname@hash, ... -->` comment); new dead code.

## Rules

English only. No product code changes. No git commits, branch changes or pushes
(the coordinator commits). Run no formatter over existing files.
