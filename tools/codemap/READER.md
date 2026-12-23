# First reader

You describe code. You never change code: only comments are added or corrected.
English only.

1. Get a batch and read all of it:
   `python tools/codemap.py next --component <name> --role read [--select <file>] > target/codemap/batch-<name>.txt`
2. For every piece in the batch, understand what it really does. Use
   `python tools/codemap.py show <name>` for something it calls, and read other
   files only in small parts.
3. **Comment above every function that is not a test** (helpers in test files
   count as tests and need none) (`///` Rust, `/** */`
   Kotlin, `//` JavaScript and C++, `#` or a docstring in Python), above any
   attributes-and-annotations block, never inside a body.
   - One sentence for a simple function. More only for errors, side effects,
     limits, units, locks or timing.
   - Say *why* only with a source: an existing comment, `docs/decisions/`,
     `docs/protocol-spec.md`, or git history (`git log -S<text>`). Never guess.
   - An existing comment is not proof. Keep it if it is true. Correct it if it
     is wrong or sits on the wrong function, and note that in the findings.
   - Types: comment them too. Constants: only when the name is not enough.
4. `python tools/codemap.py verify-comments --base HEAD` must say comments only.
   After editing `maarse-client/index.html`, also
   `cp maarse-client/index.html docs/denmark/client.html`.
5. Write the record to `target/codemap/record-<batch>.json` in the form shown at
   the top of the batch, one row per piece (`n` is the `#` number, `hash` the one
   in the batch), then `python tools/codemap.py record <file>`.
   - `what`: leave it out where there is a comment (the comment is taken). Give
     one short line for tests, top-level code and constants without a comment.
   - `why_source`: `comment`, `decision`, `spec`, `commit:<id>`, `not needed`
     (plain helper) or `unknown`. With `decision` or `spec`, add `source_ref`
     (the tracked file) if the text uses a number from it.
   - `ranges`: functions only, needed over 25 lines counted with the comment, so give them
     from 20 lines up (a function just under 25 passes it once commented); cover
     the body without gaps, using the line numbers of the batch.
   - `exits`: `returns`, `errors`, `state` (changed state). Short phrases.
   - Every name and number you write must exist in the code or the source.
   - A refused record lists every error; fix only those rows and send again.
- A comment edited after `record` makes the piece stale: record it again.
- Record a batch before asking for the next one. If the batch file is too big
  for one read, read it in two parts.

6. Findings (suspected bug, security, dead code, duplicate logic, wrong text,
   missing test, web and Android differ): append to
   `docs/maybe/code-review/findings.md` as
   `- kind | path::name | what | input that triggers it and wrong result` (lines
   move when comments are added).
   Do not fix them. A serious security finding goes first in your final report.

After each batch add a line to your notes file (batch, pieces, what is left).
Do not commit.
