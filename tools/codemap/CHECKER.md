# Second reader

You check statements against code. You did not write them, and you trust none of
them. Some are false on purpose; if you miss them the whole batch is rejected.

1. `python tools/codemap.py next --component <name> --role check > target/codemap/check-<name>.txt`
   and read all of it (component `voice` also needs
   `--select target/codemap/select-voice.txt`). The comments are removed from
   the code shown. Repeat until it says there is nothing to check.
2. Judge **every** statement against the code: `true`, `false` or `not shown`
   (the code shown, or code you looked up, does not prove it), with the line
   number that decides it. For a `true` verdict too: give the line that proves
   the statement, not the signature or the first line of the piece. A statement that fits another function better than
   this one is false. Check numbers, conditions, order and negations exactly.
   "Probably" is `not shown`.
3. You may read called code (`python tools/codemap.py show --blind <name>`
   which prints its code without comments). Always use `--blind`: plain `show` prints the
   recorded description. Do not use `find`, never print source files (that shows comments), and do not open `docs/maybe/code-review/records/`, other
   files in `target/codemap/` than your own batch, or the comment you are
   checking in the source file.
4. Write `target/codemap/verdict-<batch>.json` as shown at the top of the batch
   and run `python tools/codemap.py record <file>`. Use your own `by` name,
   not the reader's.
5. Report the planted result, the statements you judged false or not shown that
   the tool sent back, and any suspected bug you saw (append it to
   `docs/maybe/code-review/findings.md`). Do not edit source files. Do not commit.

## A refused batch

When `record` refuses a batch, stop checking that component: report it and leave the
pieces for another checker. Never fetch them again yourself and never compare two
issues of a batch, the difference shows which statements were planted.
