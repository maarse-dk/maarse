"""strip_comments: the code without comments, docstrings and layout.

Pure Python and without state, so the result (and every hash made from it) is
the same on every machine. Tokens are joined with one space.
"""

import io
import os
import re
import textwrap
import tokenize as pytokenize

from .lex import tokenize

LANGS = {".rs": "rust", ".kt": "kotlin", ".kts": "kotlin", ".js": "js", ".mjs": "js",
         ".html": "html", ".c": "cpp", ".h": "cpp", ".cpp": "cpp", ".hpp": "cpp",
         ".py": "python"}

HASH_COMMENT = {".toml", ".yml", ".yaml", ".sh", ".ps1", ".properties", ".ini",
                ".conf", ".service", ".gitignore", ".gitattributes"}


def _tokens(lang, text):
    return " ".join(t[1] for t in tokenize(lang, text) if t[0] != "comment")


def _python(text):
    text = text.replace("\r\n", "\n")
    # a piece cut out of a class is indented as a whole
    text = textwrap.dedent(text)
    if text[:1] in (" ", "\t"):
        text = "if 1:\n" + text
    try:
        toks = list(pytokenize.generate_tokens(io.StringIO(text).readline))
    except (pytokenize.TokenError, SyntaxError):
        return " ".join(l.split("#")[0].strip() for l in text.split("\n")).strip()
    skip = {pytokenize.COMMENT, pytokenize.NL, pytokenize.ENDMARKER}
    toks = [t for t in toks if t.type not in skip]
    out = []
    statement = []        # tokens of the current logical line
    docstring_place = True  # start of module, or first line of a def/class body
    opens_body = False
    for t in toks:
        if t.type == pytokenize.INDENT:
            out.append("{")
            docstring_place = opens_body
        elif t.type == pytokenize.DEDENT:
            out.append("}")
        elif t.type == pytokenize.NEWLINE:
            only_string = statement and all(s.type == pytokenize.STRING for s in statement)
            if not (only_string and docstring_place):
                out.extend(s.string for s in statement)
                out.append(";")
            words = [s.string for s in statement]
            opens_body = bool(words) and words[-1] == ":" and (
                words[0] in ("def", "class", "@") or words[:2] == ["async", "def"])
            docstring_place = False
            statement = []
        else:
            statement.append(t)
    out.extend(s.string for s in statement)
    return " ".join(out)


_HTML_PART = re.compile(
    r"<!--.*?(?:-->|\Z)"
    r"|<(script|style)\b((?:\"[^\"]*\"|'[^']*'|[^>\"'])*)>(.*?)(</\1\s*>|\Z)"
    r"|<[A-Za-z/!](?:\"[^\"]*\"|'[^']*'|[^>\"'])*>",
    re.S | re.I)


def _html(text):
    text = text.replace("\r\n", "\n")
    out = []

    def plain(chunk):
        out.extend(chunk.split())

    def tag(chunk):
        parts = re.findall(r"\"[^\"]*\"|'[^']*'|\s+|[^\s\"']+", chunk)
        joined = "".join(" " if p.isspace() else p for p in parts)
        out.append(re.sub(r" ?(/?>)$", r"\1", joined))

    pos = 0
    for m in _HTML_PART.finditer(text):
        plain(text[pos:m.start()])
        pos = m.end()
        if m.group(0).startswith("<!--"):
            continue
        if m.group(1):
            name = m.group(1).lower()
            tag("<" + m.group(1) + m.group(2) + ">")
            body = m.group(3)
            if name == "style":
                out.append(_tokens("css", body))
            elif re.search(r"type\s*=\s*[\"']?(text/(template|html)|x-)", m.group(2), re.I):
                out.extend(body.split())
            else:
                out.append(_tokens("js", body))
            out.append(m.group(4))
        else:
            tag(m.group(0))
    plain(text[pos:])
    return " ".join(p for p in out if p)


def strip_comments(path, text):
    name = os.path.basename(path).lower()
    ext = os.path.splitext(name)[1] or name
    lang = LANGS.get(ext)
    if lang == "python":
        return _python(text)
    if lang == "html":
        return _html(text)
    if lang:
        return _tokens(lang, text)
    if ext == ".css":
        return _tokens("css", text)
    if ext in HASH_COMMENT:
        kept = []
        for line in text.split("\n"):
            # "#" starts a comment at the line start or after white space, outside quotes
            m = re.match(r"""((?:"(?:\\.|[^"\\])*"|'[^']*'|[^#"'\s]\#?|\s(?!\#))*)""", line)
            tail = line[m.end():].lstrip()
            kept.append(line[:m.end()] if tail.startswith("#") else line)
        return " ".join(" ".join(kept).split())
    return " ".join(text.split())
