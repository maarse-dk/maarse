"""C and C++ by structure: tokens, braces and declaration heads.

No compiler and no headers are needed, so the ESP32 and MeshCore sources parse
on any machine. It does not expand macros and does not resolve types; calls are
matched by name. Of an #if group whose branches do not have balanced braces
only the first branch is read.
"""

import re

from . import common
from .lex import tokenize

KEYWORDS = set("""
if else for while do switch case default return sizeof alignof alignas decltype
static_cast const_cast reinterpret_cast dynamic_cast new delete throw catch try
static_assert defined __attribute__ __declspec noexcept typeid operator
const constexpr static inline extern volatile mutable virtual explicit friend
void bool char int long short unsigned signed float double auto wchar_t
struct class union enum namespace typedef using template typename public
private protected co_await co_return co_yield goto break continue
""".split())
NOT_A_NAME = {"__attribute__", "__declspec", "alignas", "decltype", "noexcept",
              "sizeof", "static_assert", "defined", "if", "for", "while", "switch", "return"}
AFTER_PARAMS = {"{", "const", "override", "final", "noexcept", ":", "->", "&", "&&",
                "try", "__attribute__", "volatile", "throw"}
OPEN = {"(": ")", "[": "]", "{": "}"}


class Tok:
    __slots__ = ("kind", "text", "line")

    def __init__(self, kind, text, line):
        self.kind, self.text, self.line = kind, text, line


def _comment_lines(text, tokens):
    """Lines that hold nothing but comment."""
    code, comment = set(), set()
    for kind, _, first, last in tokens:
        (comment if kind == "comment" else code).update(range(first, last + 1))
    return comment - code


def _split_directives(tokens):
    """Code tokens and directives: (position in code, [tokens])."""
    code, directives = [], []
    i, n = 0, len(tokens)
    line_of_last = 0
    while i < n:
        kind, text, line, end = tokens[i]
        if kind == "punct" and text == "#" and line != line_of_last:
            j = i + 1
            while j < n and tokens[j][0] != "eol":
                j += 1
            body = [Tok(t[0], t[1], t[2]) for t in tokens[i:j] if t[0] != "comment"]
            directives.append((len(code), body))
            line_of_last = tokens[j - 1][3]
            i = j + 1
            continue
        if kind not in ("comment", "eol"):
            code.append(Tok(kind, text, line))
            line_of_last = end
        i += 1
    return code, directives


def _condition(words):
    name = words[1].text if len(words) > 1 else ""
    rest = " ".join(t.text for t in words[2:])
    rest = re.sub(r" ?([()!.]) ?", r"\1", rest)
    if name == "ifdef":
        return f"defined({rest})"
    if name == "ifndef":
        return f"!defined({rest})"
    return rest


def _conditionals(code, directives):
    """Returns (positions to drop, [(first line, last line, condition)])."""
    stack, groups = [], []
    for index, (pos, words) in enumerate(directives):
        name = words[1].text if len(words) > 1 else ""
        line = words[0].line
        if name in ("if", "ifdef", "ifndef"):
            cond = _condition(words)
            guard = False
            if name == "ifndef" and index + 1 < len(directives):
                follow = directives[index + 1][1]
                guard = (len(follow) == 3 and follow[1].text == "define"
                         and follow[2].text == words[2].text)
            stack.append({"branches": [[pos, None, cond, line]], "seen": [cond], "guard": guard})
        elif name in ("elif", "else", "elifdef", "elifndef") and stack:
            group = stack[-1]
            group["branches"][-1][1] = pos
            previous = " && ".join(f"!({c})" for c in group["seen"])
            cond = previous
            if name != "else":
                own = _condition(words)
                group["seen"].append(own)
                cond = f"{previous} && {own}"
            group["branches"].append([pos, None, cond, line])
        elif name == "endif" and stack:
            group = stack.pop()
            group["branches"][-1][1] = pos
            group["end"] = line
            groups.append(group)
    drop, ranges = set(), []
    for group in groups:
        def balanced(a, b):
            texts = [t.text for t in code[a:b]]
            return texts.count("{") == texts.count("}") and texts.count("(") == texts.count(")")
        branches = group["branches"]
        if len(branches) > 1 and not all(balanced(a, b) for a, b, _, _ in branches):
            for a, b, _, _ in branches[1:]:
                drop.update(range(a, b))
        for i, (_, _, cond, line) in enumerate(branches):
            last = branches[i + 1][3] if i + 1 < len(branches) else group["end"]
            if not group["guard"] and "__cplusplus" not in cond:
                ranges.append((line, last, cond))
    return drop, sorted(ranges)


class FileParser:
    def __init__(self, path, text, names, virtuals):
        self.path = path
        self.names = names
        self.virtuals = virtuals
        self.test = common.is_test_path(path)
        raw = tokenize("cpp", text)
        self.comment_lines = _comment_lines(text, raw)
        code, self.directives = _split_directives(raw)
        drop, self.cfg_ranges = _conditionals(code, self.directives)
        self.t = [tok for i, tok in enumerate(code) if i not in drop]
        self.top = common.top_piece(common.line_count(text), self.test)
        self.pieces = [self.top]
        self.errors = []
        self.match = self._brackets()

    def _brackets(self):
        match, stack = {}, []
        for i, tok in enumerate(self.t):
            if tok.kind != "punct":
                continue
            if tok.text in OPEN:
                stack.append(i)
            elif tok.text in (")", "]", "}"):
                if stack and OPEN[self.t[stack[-1]].text] == tok.text:
                    match[stack.pop()] = i
                else:
                    self.errors.append(f"line {tok.line}: unmatched '{tok.text}'")
                    return match
        for i in stack:
            self.errors.append(f"line {self.t[i].line}: '{self.t[i].text}' is never closed")
        return match

    def _cfg(self, line):
        conds = [c for a, b, c in self.cfg_ranges if a <= line <= b]
        return " && ".join(conds) or None

    def _add(self, kind, name, prefix, first_line, sig_line, end_line, entry=None):
        start = first_line
        while start - 1 in self.comment_lines:
            start -= 1
        piece = common.piece(kind, name, "::".join(prefix + [name]), start, sig_line, end_line,
                             test=self.test, entry=entry, cfg=self._cfg(sig_line))
        self.pieces.append(piece)
        return piece

    # ---- calls ----
    def calls(self, first, last, owner):
        """Calls and uses of function names in tokens first..last-1."""
        t = self.t

        def text(i):
            return t[i].text if 0 <= i < len(t) else ""

        # `auto name = [..](..) {..}`: a local lambda, which is no piece
        lambdas = {t[i].text for i in range(first, last - 2)
                   if t[i].kind == "ident" and t[i + 1].text == "=" and t[i + 2].text == "["}

        for i in range(first, last):
            tok = t[i]
            if tok.kind != "ident" or tok.text in KEYWORDS:
                continue
            name, before, after = tok.text, text(i - 1), text(i + 1)
            qual = None
            if name in lambdas and before not in (".", "->", "::"):
                if after == "(" or (after in (",", ")") and before in ("(", ",", "&")):
                    owner["calls"].append(common.call(name, tok.line, "local"))
                continue
            if before == "::" and i >= 2 and t[i - 2].kind == "ident":
                qual = f"{text(i - 2)}::{name}"
            if after == "(":
                if before in (".", "->"):
                    on_this = before == "->" and text(i - 2) == "this"
                    owner["calls"].append(common.call(name, tok.line, "method", f"this.{name}" if on_this else None))
                elif qual:
                    owner["calls"].append(common.call(name, tok.line, "path", qual))
                elif i > 0 and t[i - 1].kind == "ident" and before not in KEYWORDS:
                    # "Type name(args);" constructs a Type
                    owner["calls"].append(common.call(before, tok.line, "free"))
                else:
                    owner["calls"].append(common.call(name, tok.line, "free"))
            elif after == "<" and self._template_call(i + 1, last):
                kind = "method" if before in (".", "->") else "path" if qual else "free"
                owner["calls"].append(common.call(name, tok.line, kind, qual))
                # make_unique<Type>(...) constructs a Type
                for j in range(i + 2, self._template_call(i + 1, last)):
                    if t[j].kind == "ident" and t[j].text[:1].isupper():
                        owner["calls"].append(common.call(t[j].text, t[j].line, "free"))
            elif (name[0].isupper() and i + 1 < last and t[i + 1].kind == "ident"
                    and text(i + 2) in (";", "{")):
                owner["calls"].append(common.call(name, tok.line, "free"))
            elif name in self.names:
                start = i - 2 if qual else i
                if (text(start - 1) in ("&", "(", ",", "=", "{", "?", ":", "return")
                        and after in (",", ")", ";", "}", ":")):
                    owner["calls"].append(common.call(name, tok.line, "ref", qual))

    def _template_call(self, i, last):
        """i is at "<": the index of the closing ">" if "(" follows it, else 0."""
        depth = 0
        for j in range(i, min(last, i + 30)):
            x = self.t[j].text
            if x in ("<", "<<"):
                depth += len(x)
            elif x in (">", ">>", ">>>"):
                depth -= len(x)
                if depth <= 0:
                    return j if j + 1 < len(self.t) and self.t[j + 1].text == "(" else 0
            elif x in (";", "{", "}", "&&", "||"):
                break
        return 0

    # ---- preprocessor ----
    def macros(self):
        guards = set()
        for index, (_, words) in enumerate(self.directives):
            if len(words) == 3 and words[1].text == "ifndef" and index + 1 < len(self.directives):
                guards.add(words[2].text)
        for _, words in self.directives:
            if len(words) < 3 or words[1].text != "define" or words[2].kind != "ident":
                continue
            name = words[2].text
            if name in guards and len(words) == 3:
                continue
            function_like = len(words) > 3 and words[3].text == "("
            piece = self._add("macro" if function_like else "const", name, [],
                              words[0].line, words[0].line, words[-1].line)
            for i in range(3, len(words) - 1):
                if words[i].kind == "ident" and words[i + 1].text == "(" and words[i].text not in KEYWORDS:
                    piece["calls"].append(common.call(words[i].text, words[i].line, "free"))

    # ---- declarations ----
    def scope(self, first, last, prefix, in_class=False, linkage_c=False):
        t = self.t
        i = first
        head = []       # indexes of the tokens of the current declaration
        while i < last:
            text = t[i].text
            if text == ":" and head and t[head[-1]].text in ("public", "private", "protected", "slots"):
                head = []
                i += 1
                continue
            if text in ("(", "["):
                end = self.match.get(i, i)
                head.extend(range(i, end + 1))
                i = end + 1
                continue
            if text == ";":
                self.declaration(head, prefix, in_class, t[i].line)
                head = []
                i += 1
                continue
            if text == "{":
                end = self.match.get(i)
                if end is None:
                    break
                if self._is_member_init(head):
                    head.extend(range(i, end + 1))
                    i = end + 1
                    continue
                if self.block(head, i, end, prefix, in_class, linkage_c):
                    head = []
                else:           # an initialiser: the declaration goes on to ";"
                    head.extend(range(i, end + 1))
                i = end + 1
                continue
            head.append(i)
            i += 1

    def _strip_head(self, head):
        """Without a leading template<...>."""
        t = self.t
        while len(head) > 1 and t[head[0]].text == "template" and t[head[1]].text == "<":
            depth, k = 0, 1
            while k < len(head):
                x = t[head[k]].text
                depth += x.count("<") if x in ("<", "<<") else 0
                depth -= x.count(">") if x in (">", ">>") else 0
                k += 1
                if depth <= 0:
                    break
            head = head[k:]
        return head

    def _top_level(self, head):
        """The head without what is inside brackets: [(index, text)]."""
        out, skip_to = [], -1
        for i in head:
            if i <= skip_to:
                continue
            out.append((i, self.t[i].text))
            if self.t[i].text in OPEN:
                skip_to = self.match.get(i, i)
        return out

    def _params(self, head):
        """Index of the "(" of the parameter list, or None."""
        flat = self._top_level(head)
        for k, (i, text) in enumerate(flat):
            if text == "=" and not (k and flat[k - 1][1] == "operator"):
                return None
            if text != "(" or k == 0:
                continue
            before = flat[k - 1][1]
            after = self.t[self.match.get(i, i) + 1].text
            operator = any(x == "operator" for _, x in flat[max(0, k - 3):k + 1])
            if before in NOT_A_NAME:
                continue
            if after in AFTER_PARAMS and (operator or self.t[flat[k - 1][0]].kind == "ident"):
                return i
        return None

    def _is_member_init(self, head):
        """Is the "{" that follows part of a constructor's initialiser list?"""
        if not head:
            return False
        head = self._strip_head(head)
        paren = self._params(head)
        if paren is None:
            return False
        after = self.match.get(paren, paren)
        if not any(x == ":" for i, x in self._top_level(head) if i > after):
            return False
        last = self.t[head[-1]]
        return last.kind == "ident" or last.text == ">"

    def block(self, head, brace, end, prefix, in_class, linkage_c):
        """Handles "head {...}". False when the braces are only an initialiser."""
        t = self.t
        first_line = t[head[0]].line if head else t[brace].line
        core = self._strip_head(head)
        texts = [t[i].text for i in core]
        flat = [x for _, x in self._top_level(core)]
        if "namespace" in flat and "=" not in flat:
            names = [x for x in texts[texts.index("namespace") + 1:] if x not in ("::", "inline")]
            self.scope(brace + 1, end, prefix + names, False, linkage_c)
            return True
        if len(texts) == 2 and texts[0] == "extern" and texts[1].startswith('"'):
            self.scope(brace + 1, end, prefix, False, True)
            return True
        paren = self._params(core)
        if paren is not None:
            self.function(head, core, paren, brace, end, prefix, linkage_c)
            return True
        keyword = next((x for x in flat if x in ("class", "struct", "union", "enum")), None)
        if keyword and "=" not in flat:
            names = []
            for x in flat[flat.index(keyword) + 1:]:
                if x == ":":
                    break
                if x not in ("class", "struct", "final", "alignas", "(", "[") and re.match(r"[A-Za-z_]", x):
                    names.append(x)
            name = names[-1] if names else "<unnamed>"
            sig = next(t[i].line for i in core if t[i].text == keyword)
            closing = end + 1
            while closing < len(t) - 1 and t[closing].text != ";" and t[closing].kind == "ident":
                closing += 1
            last_line = t[closing].line if closing < len(t) and t[closing].text == ";" else t[end].line
            piece = self._add("type", name, prefix, first_line, sig, last_line)
            if keyword == "enum":
                self.calls(brace + 1, end, piece)
            else:
                self.scope(brace + 1, end, prefix + ([name] if names else []), True, linkage_c)
            return True
        return False

    def function(self, head, core, paren, brace, end, prefix, linkage_c):
        t = self.t
        k = core.index(paren) - 1
        operator = None
        for back in range(k, max(-1, k - 4), -1):
            if t[core[back]].text == "operator":
                operator = back
                break
        if operator is not None:
            name = "operator" + "".join(t[i].text for i in core[operator + 1:k + 1])
            if name == "operator":       # operator()(...)
                name = "operator()"
            k = operator
        else:
            name = t[core[k]].text
            if k and t[core[k - 1]].text == "~":
                name, k = "~" + name, k - 1
        sig = t[core[k]].line
        scopes = []
        while k >= 2 and t[core[k - 1]].text == "::" and t[core[k - 2]].kind in ("ident", "punct"):
            if t[core[k - 2]].text in (">", ">>"):     # Class<T>::name
                j = k - 2
                while j > 0 and t[core[j]].text != "<":
                    j -= 1
                scopes.insert(0, t[core[j - 1]].text)
                k = j - 1
                continue
            scopes.insert(0, t[core[k - 2]].text)
            k -= 2
        words = {t[i].text for i in head}
        simple = name
        entry = None
        owner_class = (scopes or prefix or [""])[-1]
        if name.startswith("Java_"):
            entry = "jni"
        elif "IRAM_ATTR" in words or name == "ISR":
            entry = "interrupt"
        elif not scopes and name in ("main", "app_main", "setup", "loop") and not self.test_class(prefix):
            entry = "main"
        elif (words & {"override", "final", "virtual"} or name.startswith(("~", "operator"))
              or (owner_class, simple) in self.virtuals):
            entry = "override"
        elif linkage_c or ("extern" in words and '"C"' in words):
            entry = "ffi"
        piece = self._add("function", name, prefix + scopes, t[head[0]].line, sig, t[end].line, entry)
        # the initialiser list and the body
        self.calls(self.match.get(paren, paren) + 1, end, piece)

    def test_class(self, prefix):
        return bool(prefix) and prefix[-1][:1].isupper()

    def declaration(self, head, prefix, in_class, end_line):
        """A declaration that ended with ";"."""
        if not head:
            return
        t = self.t
        core = self._strip_head(head)
        if not core:
            return
        flat = [x for _, x in self._top_level(core)]
        first_line, sig = t[head[0]].line, t[core[0]].line
        if flat[0] in ("using", "typedef"):
            if flat[0] == "using" and len(flat) > 2 and flat[2] == "=":
                self._add("type", flat[1], prefix, first_line, sig, end_line)
            elif flat[0] == "typedef":
                names = [t[i].text for i in core if t[i].kind == "ident" and t[i].text not in KEYWORDS]
                if names:
                    pointer = re.search(r"\( \* (\w+)", " ".join(t[i].text for i in core))
                    self._add("type", pointer.group(1) if pointer else names[-1],
                              prefix, first_line, sig, end_line)
            return
        if flat[0] in ("friend", "static_assert", "class", "struct", "enum", "union", "namespace") \
                and "=" not in flat and "{" not in flat:
            return
        owner = self.top
        is_const = bool({"const", "constexpr"} & set(flat))
        prototype = "(" in flat and "=" not in flat and "{" not in flat
        if not prototype and (not in_class or ("static" in flat and is_const)) and flat[0] != "extern":
            stop = next((k for k, x in enumerate(flat) if x in ("=", "[", "{", "(")), len(flat))
            if stop > 1 and re.match(r"[A-Za-z_]", flat[stop - 1]):
                owner = self._add("const", flat[stop - 1], prefix, first_line, sig, end_line)
        if not prototype:
            self.calls(head[0], head[-1] + 1, owner)
        elif not in_class:
            # "Type object(args);" looks like a prototype; keep the constructor alive
            for k, x in enumerate(core[:-2]):
                if (t[x].kind == "ident" and t[x].text[:1].isupper() and t[core[k + 1]].kind == "ident"
                        and t[core[k + 2]].text == "("):
                    owner["calls"].append(common.call(t[x].text, t[x].line, "free"))

    def run(self):
        self.macros()
        self.scope(0, len(self.t), [])
        return {"pieces": self.pieces, "errors": self.errors[:5]}


def _known_names(tokens):
    """Function names and virtual methods declared or defined in one file."""
    names, virtuals = set(), set()
    classes = []        # (name, brace depth)
    depth, pending, words = 0, None, []
    for i, (kind, text, _, _) in enumerate(tokens):
        if text in ("class", "struct") and i + 1 < len(tokens) and tokens[i + 1][0] == "ident":
            pending = tokens[i + 1][1]
        elif text == "{":
            depth += 1
            if pending:
                classes.append((pending, depth))
                pending = None
            words = []
        elif text == "}":
            if classes and classes[-1][1] == depth:
                classes.pop()
            depth -= 1
            words = []
        elif text == ";":
            pending, words = None, []
        else:
            words.append(text)
            if text == "(" and i and tokens[i - 1][0] == "ident" and tokens[i - 1][1] not in KEYWORDS:
                prev = tokens[i - 2][1] if i > 1 else ""
                if prev not in (".", "->", "(", ",", "=") and (prev == "::" or re.match(r"[\w*&>~]", prev)):
                    names.add(tokens[i - 1][1])
            if classes and text in ("override", "virtual", "final") and "(" in words:
                names_before = words[:words.index("(")]
                if names_before:
                    virtuals.add((classes[-1][0], names_before[-1]))
            elif classes and text == "(" and "virtual" in words[:-1] and i:
                virtuals.add((classes[-1][0], tokens[i - 1][1]))
    return names, virtuals


def parse(root, files):
    out, texts = {}, {}
    names, virtuals = set(), set()
    for path in files:
        try:
            texts[path] = common.read(root, path)
        except OSError as e:
            out[path] = {"pieces": [], "errors": [str(e)]}
            continue
        found, declared = _known_names([t for t in tokenize("cpp", texts[path])
                                        if t[0] not in ("comment", "eol")])
        names |= found
        virtuals |= declared
    for path, text in texts.items():
        out[path] = FileParser(path, text, names, virtuals).run()
    return out
