"""File classes (docs/code/files.tsv) and components (docs/code/components.tsv)."""
from pathlib import Path

from .common import CLASSES, CodemapError, glob_regex, read_tsv

FILES_COLUMNS = ("pattern", "class", "source", "note")
COMPONENT_COLUMNS = ("name", "prefixes", "phase", "state")
STATES = ("pending", "started", "finished")


class Classifier:
    """A row without wildcards beats the wildcard rows; among those the last match wins."""

    def __init__(self, rows):
        self.exact, self.globs = {}, []
        for row in rows:
            pattern, cls = row["pattern"], row["class"]
            if cls not in CLASSES:
                raise CodemapError("files.tsv: unknown class %r for %s" % (cls, pattern))
            if cls == "copy" and not row["source"]:
                raise CodemapError("files.tsv: copy %s names no source" % pattern)
            if "*" in pattern or "?" in pattern:
                self.globs.append((glob_regex(pattern), row))
            else:
                self.exact[pattern] = row

    @classmethod
    def load(cls, root):
        file = Path(root) / "docs/code/files.tsv"
        if not file.exists():
            raise CodemapError("docs/code/files.tsv is missing")
        return cls(read_tsv(file, FILES_COLUMNS))

    def row(self, path):
        if path in self.exact:
            return self.exact[path]
        for regex, row in reversed(self.globs):
            if regex.match(path):
                return row
        return None


class Components:
    """Longest matching prefix wins. A prefix ending in / is a folder, an empty one matches all."""

    def __init__(self, rows):
        self.rows = []
        self.by_name = {}
        for row in rows:
            if row["state"] not in STATES:
                raise CodemapError("components.tsv: unknown state %r for %s" % (row["state"], row["name"]))
            row = dict(row, prefixes=[p.strip() for p in row["prefixes"].split(",") if p.strip()])
            self.rows.append(row)
            self.by_name[row["name"]] = row

    @classmethod
    def load(cls, root):
        return cls(read_tsv(Path(root) / "docs/code/components.tsv", COMPONENT_COLUMNS))

    def of(self, path):
        best, best_len = None, -1
        for row in self.rows:
            for prefix in row["prefixes"]:
                if prefix == "*":
                    length, hit = 0, True
                elif prefix.endswith("/"):
                    length, hit = len(prefix), path.startswith(prefix)
                else:
                    length, hit = len(prefix), path == prefix or path.startswith(prefix + "/")
                if hit and length > best_len:
                    best, best_len = row["name"], length
        return best

    def state(self, name):
        row = self.by_name.get(name)
        return row["state"] if row else "pending"
