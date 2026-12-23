"""Python, with the built-in ast module."""

import ast
import os
import re

from . import common

PLAIN_DECORATORS = {"staticmethod", "classmethod", "property", "cache", "lru_cache",
                    "cached_property", "dataclass", "contextmanager", "wraps", "setter",
                    "abstractmethod", "total_ordering"}
# methods a standard library base class calls for us
STDLIB_HOOKS = re.compile(
    r"^(do_[A-Z]+|visit_\w+|redirect_request|handle_(starttag|endtag|data|startendtag|comment)|"
    r"log_message|handle|handle_error|end_headers|setUp|tearDown|default|emit)$")
DEFS = (ast.FunctionDef, ast.AsyncFunctionDef)


def _dotted(node):
    if isinstance(node, ast.Name):
        return node.id
    if isinstance(node, ast.Attribute):
        base = _dotted(node.value)
        return f"{base}.{node.attr}" if base else None
    return None


def _locals(fn):
    """Names bound inside a function that are not functions."""
    out = set()
    args = fn.args
    for a in args.posonlyargs + args.args + args.kwonlyargs + [args.vararg, args.kwarg]:
        if a:
            out.add(a.arg)
    todo = list(fn.body) if isinstance(fn.body, list) else [fn.body]
    while todo:
        node = todo.pop()
        if isinstance(node, DEFS + (ast.ClassDef,)):
            continue
        if isinstance(node, ast.Name) and isinstance(node.ctx, ast.Store):
            out.add(node.id)
        todo.extend(ast.iter_child_nodes(node))
    return out


class Walker(ast.NodeVisitor):
    def __init__(self, path, lines, names):
        self.test = common.is_test_path(path)
        self.lines = lines
        self.names = names
        self.top = common.top_piece(common.line_count("\n".join(lines)), self.test)
        self.pieces = [self.top]
        self.owner = self.top
        self.prefix = []
        self.locals = set()
        self.in_class = False

    def _add(self, kind, name, node, sig, entry=None):
        start = min([sig] + [d.lineno for d in getattr(node, "decorator_list", [])])
        while start > 1 and self.lines[start - 2].lstrip().startswith("#") \
                and not self.lines[start - 2].startswith("#!"):
            start -= 1
        p = common.piece(kind, name, "::".join(self.prefix + [name]), start, sig,
                         node.end_lineno, test=self.test, entry=entry)
        self.pieces.append(p)
        return p

    def _call(self, name, node, kind, qual=None):
        self.owner["calls"].append(common.call(name, node.lineno, kind, qual))

    def _entry(self, node):
        if node.name.startswith("__") and node.name.endswith("__"):
            return "override"
        if self.in_class and STDLIB_HOOKS.match(node.name):
            return "override"
        for d in node.decorator_list:
            text = _dotted(d.func if isinstance(d, ast.Call) else d) or ""
            if text.split(".")[-1] not in PLAIN_DECORATORS:
                return "route" if text.split(".")[-1] == "route" else "event-handler"
        return None

    def _function(self, node):
        piece = self._add("function", node.name, node, node.lineno, self._entry(node))
        for d in node.decorator_list:
            self.visit(d)
        for default in node.args.defaults + [d for d in node.args.kw_defaults if d]:
            self.visit(default)
        saved = self.owner, self.prefix, self.locals, self.in_class
        self.owner, self.prefix = piece, self.prefix + [node.name]
        self.locals, self.in_class = self.locals | _locals(node), False
        for statement in node.body:
            self.visit(statement)
        self.owner, self.prefix, self.locals, self.in_class = saved

    visit_FunctionDef = visit_AsyncFunctionDef = _function

    def visit_ClassDef(self, node):
        self._add("type", node.name, node, node.lineno)
        for expr in node.decorator_list + node.bases + [k.value for k in node.keywords]:
            self.visit(expr)
        saved = self.prefix, self.in_class
        self.prefix, self.in_class = self.prefix + [node.name], True
        for statement in node.body:
            self.visit(statement)
        self.prefix, self.in_class = saved

    def visit_Assign(self, node):
        targets = node.targets if isinstance(node, ast.Assign) else [node.target]
        if self.owner is self.top and not self.prefix and isinstance(targets[0], ast.Name) \
                and re.fullmatch(r"_?[A-Z][A-Z0-9_]*", targets[0].id):
            self._add("const", targets[0].id, node, node.lineno)
        self.generic_visit(node)

    visit_AnnAssign = visit_Assign

    def visit_Call(self, node):
        func = node.func
        if isinstance(func, ast.Name):
            # a parameter or variable that is called: a lambda or a function value
            self._call(func.id, func, "local" if func.id in self.locals else "free")
        elif isinstance(func, ast.Attribute):
            self._call(func.attr, func, "method", _dotted(func))
            self.visit(func.value)
        else:
            self.visit(func)
        for arg in node.args + [k.value for k in node.keywords]:
            self.visit(arg)

    def visit_Name(self, node):
        if isinstance(node.ctx, ast.Load) and node.id in self.names and node.id not in self.locals:
            self._call(node.id, node, "ref")

    def visit_Attribute(self, node):
        if isinstance(node.ctx, ast.Load) and node.attr in self.names:
            self._call(node.attr, node, "ref", _dotted(node))
        self.visit(node.value)


def parse(root, files):
    out, trees = {}, {}
    names = set()
    for path in files:
        try:
            text = common.read(root, path)
            trees[path] = (ast.parse(text, filename=path), text.split("\n"))
        except (SyntaxError, ValueError, OSError) as e:
            line = getattr(e, "lineno", None)
            out[path] = {"pieces": [], "errors": [f"line {line}: {e}" if line else str(e)]}
            continue
        names.update(n.name for n in ast.walk(trees[path][0]) if isinstance(n, DEFS))
    for path, (tree, lines) in trees.items():
        if lines and lines[-1] == "":
            lines = lines[:-1]
        walker = Walker(path, lines, names)
        walker.visit(tree)
        out[path] = {"pieces": walker.pieces, "errors": []}
    return out
