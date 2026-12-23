"""Small tokenizers for Rust, Kotlin, JavaScript, C/C++ and CSS.

They know enough to tell code from comments and strings. Used by
strip_comments (strip.py) and by the C/C++ parser (cpp.py).

A token is (kind, text, line, end_line). Kinds: ident, num, str, regex,
punct, comment, eol (end of a C preprocessor line).
"""

import re

IDENT = re.compile(r"[^\W\d][\w$]*|\$[\w$]*")
# a "." belongs to the number unless it starts a range or a member name
NUMBER = re.compile(r"\.?\d(?:[eEpP][+-]|\w|\.(?![.A-Za-z_])|'(?=[0-9a-fA-F]))*")

OPERATORS = sorted("""
>>>= <<= >>= === !== >>> ... ..= **= &&= ||= ??= <=> ->* :: -> => == != <= >= &&
|| ++ -- += -= *= /= %= &= |= ^= << >> ?. ?? ** .. ## !! .*
""".split(), key=len, reverse=True)

JS_REGEX_AFTER_WORD = {
    "return", "typeof", "instanceof", "in", "of", "new", "delete", "void", "throw",
    "case", "do", "else", "yield", "await",
}


class _Lexer:
    def __init__(self, lang, text):
        self.lang = lang
        self.s = text
        self.n = len(text)
        self.i = 0
        self.line = 1
        self.out = []
        # open braces: "block", "object" or ("tmpl", resume_function)
        self.braces = []
        self.parens = []          # word before each open "("
        self.last_paren_word = ""
        self.last_brace = "block"
        self.directive = False    # inside a C preprocessor line

    def emit(self, kind, start):
        text = self.s[start:self.i]
        line = self.line
        self.line += text.count("\n")
        self.out.append((kind, text, line, self.line))

    def prev(self):
        for tok in reversed(self.out):
            if tok[0] != "comment":
                return tok
        return None

    # ---- comments ----
    def comment(self):
        s, i = self.s, self.i
        if s.startswith("//", i):
            j = i
            while True:
                j = s.find("\n", j)
                if j < 0:
                    j = self.n
                    break
                # a backslash continues a line comment in C
                if self.lang == "cpp" and s[j - 1] == "\\":
                    j += 1
                    continue
                break
            if self.lang == "css":
                return False
            self.i = j
        elif s.startswith("/*", i):
            if self.lang in ("rust", "kotlin"):
                depth, j = 1, i + 2
                while j < self.n and depth:
                    if s.startswith("/*", j):
                        depth, j = depth + 1, j + 2
                    elif s.startswith("*/", j):
                        depth, j = depth - 1, j + 2
                    else:
                        j += 1
                self.i = j
            else:
                j = s.find("*/", i + 2)
                self.i = self.n if j < 0 else j + 2
        else:
            return False
        self.emit("comment", i)
        return True

    # ---- strings ----
    def quoted(self, start, quote, multiline):
        """self.i is just after the opening quote."""
        s = self.s
        while self.i < self.n:
            c = s[self.i]
            if c == "\\":
                self.i += 2
                continue
            self.i += 1
            if c == quote:
                break
            if c == "\n" and not multiline:
                self.i -= 1
                break
        self.emit("str", start)

    def template(self, start, end, escapes):
        """Template string: JS backtick, Kotlin " or \"\"\". Stops at ${."""
        s = self.s
        while self.i < self.n:
            if escapes and s[self.i] == "\\":
                self.i += 2
                continue
            if s.startswith(end, self.i):
                self.i += len(end)
                # a Kotlin raw string may end in extra quotes: """a""""
                while end == '"""' and s.startswith('"', self.i):
                    self.i += 1
                break
            if s.startswith("${", self.i):
                self.i += 2
                self.emit("str", start)
                self.braces.append(("tmpl", end, escapes))
                return
            self.i += 1
        self.emit("str", start)

    def until(self, start, end):
        j = self.s.find(end, self.i)
        self.i = self.n if j < 0 else j + len(end)
        self.emit("str", start)

    def string(self):
        s, i, lang = self.s, self.i, self.lang
        c = s[i]
        if lang == "rust":
            m = re.compile(r'(?:br|cr|r)(#*)"').match(s, i)
            if m:
                self.i = m.end()
                self.until(i, '"' + m.group(1))
                return True
            if c == '"' or (c in "bc" and s.startswith('"', i + 1)):
                self.i = i + (1 if c == '"' else 2)
                self.quoted(i, '"', True)
                return True
            if c == "'" or (c == "b" and s.startswith("'", i + 1)):
                q = i + (0 if c == "'" else 1)
                if s.startswith("\\", q + 1) or s.startswith("'", q + 2):
                    self.i = q + 1
                    self.quoted(i, "'", False)
                    return True
                if c == "'":  # lifetime or label
                    m = IDENT.match(s, i + 1)
                    self.i = m.end() if m else i + 1
                    self.emit("ident", i)
                    return True
        elif lang == "kotlin":
            if s.startswith('"""', i):
                self.i = i + 3
                self.template(i, '"""', False)
                return True
            if c == '"':
                self.i = i + 1
                self.template(i, '"', True)
                return True
            if c == "'":
                self.i = i + 1
                self.quoted(i, "'", False)
                return True
            if c == "`":
                self.i = i + 1
                self.until(i, "`")
                return True
        elif lang == "js":
            if c in "\"'":
                self.i = i + 1
                self.quoted(i, c, False)
                return True
            if c == "`":
                self.i = i + 1
                self.template(i, "`", True)
                return True
        elif lang == "cpp":
            m = re.compile(r'(?:u8|[uUL])?R"([^ ()\\\t\n]{0,16})\(').match(s, i)
            if m:
                self.i = m.end()
                self.until(i, ")" + m.group(1) + '"')
                return True
            m = re.compile(r"""(?:u8|[uUL])?(["'])""").match(s, i)
            if m:
                self.i = m.end()
                self.quoted(i, m.group(1), False)
                return True
        else:  # css
            if c in "\"'":
                self.i = i + 1
                self.quoted(i, c, False)
                return True
        return False

    # ---- JS regex literal ----
    def regex_allowed(self):
        tok = self.prev()
        if tok is None:
            return True
        kind, text = tok[0], tok[1]
        if kind == "ident":
            if text in JS_REGEX_AFTER_WORD:
                before = [t for t in self.out[-6:] if t[0] != "comment"]
                return not (len(before) > 1 and before[-2][1] in (".", "?."))
            return False
        if kind in ("num", "regex"):
            return False
        if kind == "str":
            return text.endswith("${")
        if text == ")":
            return self.last_paren_word in ("if", "while", "for", "with")
        if text == "]":
            return False
        if text == "}":
            return self.last_brace == "block"
        if text in ("++", "--"):
            return False
        return True

    def regex(self):
        s, i = self.s, self.i
        j, in_class = i + 1, False
        while j < self.n and s[j] != "\n":
            c = s[j]
            if c == "\\":
                j += 2
                continue
            if in_class:
                in_class = c != "]"
            elif c == "[":
                in_class = True
            elif c == "/":
                j += 1
                while j < self.n and (s[j].isalnum() or s[j] == "_"):
                    j += 1
                self.i = j
                self.emit("regex", i)
                return True
            j += 1
        return False

    # ---- punctuation ----
    def punct(self):
        s, i = self.s, self.i
        c = s[i]
        if c == "{":
            tok = self.prev()
            kind = "block"
            if tok and tok[0] == "punct" and tok[1] not in (")", "]", "}", "{", ";", "=>"):
                kind = "object"
            elif tok and tok[0] == "ident" and tok[1] in ("return", "yield", "default"):
                kind = "object"
            self.braces.append(kind)
        elif c == "}":
            if self.braces:
                top = self.braces.pop()
                if isinstance(top, tuple):  # back into the template string
                    self.i = i + 1
                    self.template(i, top[1], top[2])
                    return
                self.last_brace = top
        elif c == "(":
            tok = self.prev()
            self.parens.append(tok[1] if tok and tok[0] == "ident" else "")
        elif c == ")":
            self.last_paren_word = self.parens.pop() if self.parens else ""
        for op in OPERATORS:
            if s.startswith(op, i):
                if self.lang == "css":
                    break
                self.i = i + len(op)
                self.emit("punct", i)
                return
        self.i = i + 1
        self.emit("punct", i)

    def run(self):
        s = self.s
        line_start = True
        if self.lang == "js" and s.startswith("#!"):
            j = s.find("\n")
            self.i = self.n if j < 0 else j
        while self.i < self.n:
            c = s[self.i]
            if c == "\n":
                if self.directive:
                    self.out.append(("eol", "\n", self.line, self.line))
                    self.directive = False
                self.line += 1
                self.i += 1
                line_start = True
                continue
            if c.isspace() or c == "\ufeff":
                self.i += 1
                continue
            if c == "\\" and self.lang == "cpp" and s.startswith("\n", self.i + 1):
                self.line += 1
                self.i += 2
                continue
            if c == "/" and self.comment():
                continue
            if c == "#" and self.lang == "cpp" and line_start:
                self.directive = True
            line_start = False
            if self.string():
                continue
            if c.isdigit() or (c == "." and s[self.i + 1:self.i + 2].isdigit()):
                m = NUMBER.match(s, self.i)
                start = self.i
                self.i = m.end()
                self.emit("num", start)
                continue
            if self.lang == "rust" and s.startswith("r#", self.i):
                m = IDENT.match(s, self.i + 2)
                if m:
                    start = self.i
                    self.i = m.end()
                    self.emit("ident", start)
                    continue
            m = IDENT.match(s, self.i)
            if m and not (c == "$" and self.lang != "js"):
                start = self.i
                self.i = m.end()
                self.emit("ident", start)
                continue
            if c == "#" and self.lang == "js":  # private class member
                m = IDENT.match(s, self.i + 1)
                if m:
                    start = self.i
                    self.i = m.end()
                    self.emit("ident", start)
                    continue
            if c == "/" and self.lang == "js" and self.regex_allowed() and self.regex():
                continue
            self.punct()
        if self.directive:
            self.out.append(("eol", "\n", self.line, self.line))
        return self.out


def tokenize(lang, text):
    return _Lexer(lang, text.replace("\r\n", "\n").replace("\r", "\n")).run()
