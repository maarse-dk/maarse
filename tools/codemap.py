#!/usr/bin/env python3
"""Entry point: python tools/codemap.py <command>. See tools/codemap/DESIGN.md."""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

# The package directory tools/codemap/ takes precedence over this file on import.
from codemap.cli import main  # noqa: E402

if __name__ == "__main__":
    sys.exit(main())
