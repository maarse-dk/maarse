#!/usr/bin/env python3
"""Turn two reach_check.py result files (before and after) into the screen x case table of docs/design/review-responsive-audit.md.

Usage: python tools/reach_report.py BEFORE.json AFTER.json > table.md
"""
import json
import sys

sys.stdout.reconfigure(encoding="utf-8")


def load(path):
    with open(path, encoding="utf-8") as f:
        return {(r["screen"], r["case"]): r for r in json.load(f)}


def cell(r):
    if r is None:
        return "-"
    v = r["verdict"]
    if v == "unreachable":
        return "**unreachable** (" + ", ".join(r.get("unreachable", []) + ["missing: " + m for m in r.get("missing_expected", [])]) + ")"
    return v if v != "error" else "not run (" + r.get("error", "")[:40] + ")"


def main():
    before, after = load(sys.argv[1]), load(sys.argv[2])
    cases = sorted({c for _, c in list(before) + list(after)})
    screens = []
    for s, _ in list(after) + list(before):
        if s not in screens:
            screens.append(s)
    print("| Screen | " + " | ".join(cases) + " |")
    print("|---|" + "---|" * len(cases))
    for s in screens:
        row = []
        for c in cases:
            b, a = before.get((s, c)), after.get((s, c))
            row.append(cell(b) + " → " + cell(a) if b else cell(a))
        print("| " + s + " | " + " | ".join(row) + " |")
    allr = [after.get(k) for k in after]
    bad_b = sum(1 for r in before.values() if r["verdict"] == "unreachable")
    bad_a = sum(1 for r in after.values() if r["verdict"] == "unreachable")
    err_a = sum(1 for r in after.values() if r["verdict"] == "error")
    print()
    print("Checks before: %d, unreachable: %d. Checks after: %d, unreachable: %d, not run: %d." % (len(before), bad_b, len(after), bad_a, err_a))


if __name__ == "__main__":
    main()
