"""One parser per language. The contract is in tools/codemap/DESIGN.md."""

import os

from .strip import LANGS, strip_comments

__all__ = ["LANGS", "parse", "strip_comments"]


def parse(root, files):
    """files are repo-relative with forward slashes.
    Returns {path: {"pieces": [Piece], "errors": [str]}}."""
    groups = {}
    for path in files:
        lang = LANGS.get(os.path.splitext(path)[1].lower())
        if lang:
            groups.setdefault("js" if lang == "html" else lang, []).append(path)
    out = {}
    for lang, paths in groups.items():
        try:
            if lang == "rust":
                from .rust import parse as one
            elif lang == "python":
                from .python import parse as one
            elif lang == "js":
                from .js import parse as one
            elif lang == "kotlin":
                from .kotlin import parse as one
            else:
                from .cpp import parse as one
            found = one(root, paths)
        except Exception as e:  # never a silently empty result
            found = {}
            failure = f"{lang} parser failed: {type(e).__name__}: {e}"
        else:
            failure = f"{lang} parser returned nothing for this file"
        for path in paths:
            out[path] = found.get(path) or {"pieces": [], "errors": [failure]}
    # files of no known language are not parsed and not reported
    return out
