"""The register: docs/code/register/<component>.tsv and the private descriptions."""
import json
from pathlib import Path

from .common import read_json, read_tsv, write_atomic, write_tsv
from .index import key

COLUMNS = ("path", "qualname", "ordinal", "kind", "hash", "code_hash", "status",
           "reader", "checker", "why_source", "note")


def row_key(row):
    return (row["path"], row["qualname"], int(row["ordinal"] or 1))


class Register:
    def __init__(self, root):
        self.folder = Path(root) / "docs/code/register"
        self.tables = {}  # component -> {key: row}
        for file in sorted(self.folder.glob("*.tsv")) if self.folder.is_dir() else []:
            self.tables[file.stem] = {row_key(r): r for r in read_tsv(file, COLUMNS)}
        self.rows = {}
        self.where = {}
        for comp, table in self.tables.items():
            for k, row in table.items():
                self.rows[k], self.where[k] = row, comp

    def put(self, comp, piece, **changes):
        k = key(piece)
        comp = self.where.get(k, comp)
        table = self.tables.setdefault(comp, {})
        row = table.get(k) or new_row(piece)
        row.update(changes)
        table[k] = self.rows[k] = row
        self.where[k] = comp
        return row

    def save(self):
        for comp, table in self.tables.items():
            file = self.folder / (comp + ".tsv")
            rows = [table[k] for k in sorted(table)]
            if rows:
                write_tsv(file, COLUMNS, rows)
            elif file.exists():
                file.unlink()


def new_row(piece):
    return {"path": piece["path"], "qualname": piece["qualname"], "ordinal": str(piece["ordinal"]),
            "kind": piece["kind"], "hash": piece["hash"], "code_hash": piece["code_hash"],
            "status": "listed", "reader": "", "checker": "", "why_source": "", "note": ""}


def status(row, piece):
    """listed, read, checked or stale."""
    if not row:
        return "listed"
    if row["status"] != "listed" and row["hash"] != piece["hash"]:
        return "stale"
    return row["status"]


def required(index, piece):
    """Pieces that must have a row: everything but blank top-level gaps."""
    return not (piece["blank"] and piece["kind"] in ("top", "file"))


def sync(index, register):
    """Add, move and drop rows for started and finished components. Returns counts."""
    active = {c["name"] for c in index.components.rows if c["state"] != "pending"}
    gone = {k: row for k, row in register.rows.items() if k not in index.by_key}
    by_code = {}
    for k, row in gone.items():
        by_code.setdefault(row["code_hash"], []).append(k)
    counts = {"added": 0, "moved": 0, "removed": 0, "updated": 0}
    for piece in index.pieces:
        row = register.rows.get(key(piece))
        if row:
            if row["status"] == "listed" and (row["hash"], row["kind"]) != (piece["hash"], piece["kind"]):
                row.update(hash=piece["hash"], code_hash=piece["code_hash"], kind=piece["kind"])
                counts["updated"] += 1
            continue
        if not required(index, piece):
            continue
        matches = by_code.get(piece["code_hash"])
        if matches and piece["kind"] not in ("top", "file"):
            # Prefer the same name, then the same file.
            matches.sort(key=lambda k: (k[1] != piece["qualname"], k[0] != piece["path"]))
            old = matches.pop(0)
            row = gone.pop(old)
            comp = register.where.pop(old)
            del register.tables[comp][old], register.rows[old]
            row.update(path=piece["path"], qualname=piece["qualname"], ordinal=str(piece["ordinal"]))
            if row["status"] == "listed" or row["code_hash"] == piece["code_hash"]:
                row["hash"] = piece["hash"]
            target = piece["comp"] if piece["comp"] in active else comp
            register.tables.setdefault(target, {})[key(piece)] = register.rows[key(piece)] = row
            register.where[key(piece)] = target
            counts["moved"] += 1
        elif piece["comp"] in active:
            register.put(piece["comp"], piece)
            counts["added"] += 1
    for k in gone:
        comp = register.where.pop(k)
        del register.tables[comp][k], register.rows[k]
        counts["removed"] += 1
    register.save()
    return counts


def description(root, piece):
    """What the reader wrote, kept in docs/maybe/code-review/records/
    (private, not in git, and not lost when target/ is cleaned)."""
    data = read_json(_record_file(root, piece["path"]), {})
    return data.get("%s#%d" % (piece["qualname"], piece["ordinal"]))


def save_description(root, piece, record):
    file = _record_file(root, piece["path"])
    data = read_json(file, {})
    data["%s#%d" % (piece["qualname"], piece["ordinal"])] = record
    write_atomic(file, json.dumps(data, indent=1))


def _record_file(root, path):
    return Path(root) / "docs/maybe/code-review/records" / (path.replace("/", "__") + ".json")
