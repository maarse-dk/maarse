#!/usr/bin/env python3
"""Fail when upstream simple_repeater/main.cpp differs from the stored overlay copy.

The overlay main.cpp starts with a 3-line header comment. A line ending in "// MAARSE" is
ours and ignored; a line containing "// MAARSE-REPLACES: <text>" stands for <text> upstream.
Everything else must match upstream exactly (line endings ignored).
"""
import difflib
import pathlib
import sys

HERE = pathlib.Path(__file__).resolve().parent
GATEWAY = HERE.parents[2]  # firmware/meshcore-gateway
OVERLAY = HERE.parent / "main.cpp"
UPSTREAM = GATEWAY / "src" / "examples" / "simple_repeater" / "main.cpp"
HEADER_LINES = 3


# The overlay as upstream would read: header and marked lines removed, replaced lines restored.
def normalize_ours(text):
    out = []
    for line in text.splitlines()[HEADER_LINES:]:
        if "// MAARSE-REPLACES:" in line:
            out.append(line.split("// MAARSE-REPLACES:", 1)[1].strip())
        elif line.rstrip().endswith("// MAARSE"):
            continue
        else:
            out.append(line.rstrip())
    return out


# Compares the two files and prints a diff when they differ.
def main():
    upstream = [l.rstrip() for l in UPSTREAM.read_text(encoding="utf-8").splitlines()]
    ours = normalize_ours(OVERLAY.read_text(encoding="utf-8"))
    # Replaced lines lose their indentation in the marker, so indentation is not compared.
    up = [l.strip() for l in upstream]
    mine = [l.strip() for l in ours]
    if up == mine:
        print("main.cpp drift check: OK (overlay matches upstream apart from MAARSE lines)")
        return 0
    print("main.cpp drift check: FAILED, upstream changed or overlay edited without a marker")
    for line in difflib.unified_diff(up, mine, "upstream", "overlay", lineterm="", n=2):
        print(line)
    return 1


if __name__ == "__main__":
    sys.exit(main())
