// Lists the pieces and calls of JavaScript and HTML files with the vendored acorn.
// stdin: {"root": "...", "files": [...]}   stdout: {path: {pieces, errors}}
'use strict';
const fs = require('fs');
const path = require('path');
const acorn = require('../vendor/acorn.js');

// An unnamed function is listed from this many lines on.
const ANON_MIN_LINES = 3;
const BROWSER_OVERRIDES = new Set(['toString', 'toJSON', 'valueOf', 'connectedCallback',
  'disconnectedCallback', 'attributeChangedCallback', 'adoptedCallback', 'handleEvent', 'process']);
const TEST_PATH = /(^|\/)(tests?|androidTest|benches)\/|(^|\/)test_[^/]*$|_test\.[a-z]+$/;
const FUNCTION = /^(FunctionDeclaration|FunctionExpression|ArrowFunctionExpression)$/;

const isNode = (v) => v && typeof v === 'object' && typeof v.type === 'string';

function children(node) {
  const out = [];
  for (const key of Object.keys(node)) {
    if (key === 'loc') continue;
    const v = node[key];
    if (Array.isArray(v)) { for (const x of v) if (isNode(x)) out.push(x); }
    else if (isNode(v)) out.push(v);
  }
  return out;
}

function keyName(key) {
  if (!key) return null;
  if (key.type === 'Identifier') return key.name;
  if (key.type === 'PrivateIdentifier') return '#' + key.name;
  if (key.type === 'Literal') return String(key.value);
  return null;
}

function memberText(node) {
  if (node.type === 'Identifier') return node.name;
  if (node.type === 'ThisExpression') return 'this';
  if (node.type === 'MemberExpression') {
    const object = memberText(node.object);
    const prop = node.computed ? keyName(node.property.type === 'Literal' ? node.property : null)
      : keyName(node.property);
    return object && prop ? object + '.' + prop : null;
  }
  return null;
}

// Script blocks and handler attributes of an HTML page.
function htmlParts(text) {
  const scripts = [];
  const handlers = [];
  const lineAt = lineIndex(text);
  const re = /<!--[\s\S]*?(?:-->|$)|<(script|style)\b((?:"[^"]*"|'[^']*'|[^>"'])*)>([\s\S]*?)(?:<\/\1\s*>|$)|<[A-Za-z](?:"[^"]*"|'[^']*'|[^>"'])*>/gi;
  const attr = /\s(on[a-z]+)\s*=\s*(?:"([^"]*)"|'([^']*)')/gi;
  let m;
  while ((m = re.exec(text))) {
    if (m[0].startsWith('<!--')) continue;
    let tag = m[0];
    if (m[1]) {
      tag = '<' + m[1] + m[2] + '>';
      const type = (/\btype\s*=\s*["']?([^"'\s>]+)/i.exec(m[2]) || [])[1];
      const isJs = !type || /^(module|(text|application)\/(java|ecma)script)$/i.test(type);
      if (m[1].toLowerCase() === 'script' && isJs && m[3].trim()) {
        const start = m.index + tag.length;
        scripts.push({ code: m[3], line: lineAt(start), module: /module/i.test(type || '') });
      }
    }
    let a;
    attr.lastIndex = 0;
    while ((a = attr.exec(tag))) {
      handlers.push({ code: decode(a[2] !== undefined ? a[2] : a[3]), line: lineAt(m.index + a.index) });
    }
  }
  return { scripts, handlers };
}

const decode = (s) => s.replace(/&quot;/g, '"').replace(/&#39;|&apos;/g, "'")
  .replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&');

function lineIndex(text) {
  const starts = [0];
  for (let i = text.indexOf('\n'); i >= 0; i = text.indexOf('\n', i + 1)) starts.push(i + 1);
  return (pos) => {
    let lo = 0, hi = starts.length - 1;
    while (lo < hi) {
      const mid = (lo + hi + 1) >> 1;
      if (starts[mid] <= pos) lo = mid; else hi = mid - 1;
    }
    return lo + 1;
  };
}

function parseCode(code, preferModule) {
  const comments = [];
  let failure;
  for (const sourceType of preferModule ? ['module', 'script'] : ['script', 'module']) {
    comments.length = 0;
    try {
      const ast = acorn.parse(code, {
        ecmaVersion: 'latest', sourceType, locations: true, allowHashBang: true,
        allowReturnOutsideFunction: true, allowAwaitOutsideFunction: true, onComment: comments,
      });
      return { ast, comments };
    } catch (e) {
      failure = failure || e;
    }
  }
  throw failure;
}

// Every name that is a function somewhere: used to tell "value used" from a plain variable.
function collectFunctionNames(node, names) {
  if (node.type === 'FunctionDeclaration' && node.id) names.add(node.id.name);
  else if (node.type === 'VariableDeclarator' && node.init && FUNCTION.test(node.init.type) && node.id.name) names.add(node.id.name);
  else if (node.type === 'AssignmentExpression' && FUNCTION.test(node.right.type)) {
    const n = node.left.type === 'Identifier' ? node.left.name : keyName(node.left.property);
    if (n) names.add(n);
  } else if ((node.type === 'Property' || node.type === 'MethodDefinition' || node.type === 'PropertyDefinition')
      && node.value && FUNCTION.test(node.value.type)) {
    const n = keyName(node.key);
    if (n) names.add(n);
  }
  for (const c of children(node)) collectFunctionNames(c, names);
}

// Objects that hold functions: name -> keys. "TABLE[kind](...)" reaches all of them.
function collectTables(node, tables) {
  // only constants in capitals: "r[i]" on an ordinary variable says nothing about tables
  const put = (name, key) => {
    if (!name || !key || !/^[A-Z][A-Z0-9_]+$/.test(name)) return;
    if (!tables.has(name)) tables.set(name, new Set());
    tables.get(name).add(key);
  };
  if (node.type === 'AssignmentExpression' && node.left.type === 'MemberExpression' && !node.left.computed
      && FUNCTION.test(node.right.type)) {
    put(memberText(node.left.object), keyName(node.left.property));
  } else if (node.type === 'VariableDeclarator' && node.init && node.init.type === 'ObjectExpression') {
    for (const p of node.init.properties) {
      if (p.value && FUNCTION.test(p.value.type)) put(node.id.name, keyName(p.key));
    }
  }
  for (const c of children(node)) collectTables(c, tables);
}

// Names bound inside a function that are not functions themselves.
function localNames(fn) {
  const out = new Set();
  const pattern = (p) => {
    if (!p) return;
    if (p.type === 'Identifier') out.add(p.name);
    else if (p.type === 'AssignmentPattern') pattern(p.left);
    else if (p.type === 'RestElement') pattern(p.argument);
    else if (p.type === 'ArrayPattern') p.elements.forEach(pattern);
    else if (p.type === 'ObjectPattern') p.properties.forEach((q) => pattern(q.value || q.argument));
  };
  fn.params.forEach(pattern);
  const walk = (n) => {
    if (FUNCTION.test(n.type)) return;
    if (n.type === 'VariableDeclarator' && !(n.init && FUNCTION.test(n.init.type))) pattern(n.id);
    if (n.type === 'CatchClause') pattern(n.param);
    children(n).forEach(walk);
  };
  walk(fn.body);
  return out;
}

class FileWalker {
  constructor(file, lines, names, tables) {
    this.tables = tables;
    this.file = file;
    this.test = TEST_PATH.test(file);
    this.names = names;
    this.top = this.make('module', '<top>', '<top>', 1, 1, lines);
    this.pieces = [this.top];
    this.anonTotal = 0;
  }

  make(kind, name, qualname, start, sig, end) {
    return { kind, name, qualname, start, sig, end, test: this.test, entry: null, cfg: null, calls: [] };
  }

  add(kind, name, ctx, node, sigNode, qualHint) {
    const offset = ctx.offset;
    const qualname = ctx.prefix.concat(qualHint || name).join('::');
    let start = node.loc.start.line;
    // comment lines directly above belong to the piece
    while (ctx.commentLines.has(start - 1)) start -= 1;
    const p = this.make(kind, name, qualname, start + offset, (sigNode || node).loc.start.line + offset,
      node.loc.end.line + offset);
    this.pieces.push(p);
    return p;
  }

  call(ctx, name, kind, node, qual) {
    const entry = { name, qual: qual || null, line: node.loc.start.line + ctx.offset, kind };
    for (const owner of ctx.owners) owner.calls.push(entry);
  }

  // Handler code written inside an HTML attribute or a string.
  handlerRefs(ctx, code, line) {
    const re = /(?<![.\w$])([A-Za-z_$][\w$]*)\s*\(|(?<=\.)([A-Za-z_$][\w$]*)\s*\(/g;
    let m;
    while ((m = re.exec(code))) {
      const name = m[1] || m[2];
      if (['if', 'for', 'while', 'switch', 'function', 'return', 'catch'].includes(name)) continue;
      if (m[2] && !this.names.has(name)) continue;
      const entry = { name, qual: null, line, kind: 'ref' };
      for (const owner of ctx.owners) owner.calls.push(entry);
    }
  }

  markup(ctx, text, node) {
    const re = /\son[a-z]+\s*=\s*\\?(["'])([\s\S]*?)\\?\1/g;
    let m;
    while ((m = re.exec(' ' + text))) this.handlerRefs(ctx, m[2], node.loc.start.line + ctx.offset);
  }

  // The name an unnamed function gets from its surroundings, for the register.
  anonHint(parent) {
    if (parent && (parent.type === 'CallExpression' || parent.type === 'NewExpression')) {
      const callee = parent.callee.type === 'Identifier' ? parent.callee.name
        : keyName(parent.callee.property) || 'call';
      const first = parent.arguments[0];
      const tag = first && first.type === 'Literal' && typeof first.value === 'string'
        ? ' ' + first.value.slice(0, 30).replace(/[^\w.:/-]+/g, '_') : '';
      return `<anon ${callee}${tag}>`;
    }
    return '<anon>';
  }

  fn(node, parent, ctx, given) {
    let name = node.id ? node.id.name : null;
    let qualHint = null;
    let holder = node;
    let entry = null;
    if (given) {
      name = given.name;
      qualHint = given.qual;
      holder = given.holder;
      entry = given.entry || null;
    }
    let piece = null;
    const inner = { ...ctx, locals: new Set([...ctx.locals, ...localNames(node)]) };
    const lines = node.loc.end.line - node.loc.start.line + 1;
    if (name) {
      piece = this.add('function', name, ctx, holder, node.id || holder, qualHint);
      if (!entry && BROWSER_OVERRIDES.has(name) && given && given.method) entry = 'override';
      // el("details", { ontoggle: ... }): the browser calls it
      if (!entry && given && given.method && /^on[a-z]+$/.test(name)) entry = 'event-handler';
      piece.entry = entry;
      inner.owners = [piece];
      inner.prefix = ctx.prefix.concat(qualHint || name);
    } else {
      this.anonTotal += 1;
      if (lines >= ANON_MIN_LINES) {
        const hint = this.anonHint(parent);
        piece = this.add('anon', hint, ctx, node, node);
        piece.entry = entry;
        inner.owners = [piece, ...ctx.owners.filter((o) => o.kind !== 'anon')];
        inner.prefix = ctx.prefix.concat(hint);
      }
    }
    for (const p of node.params) this.walk(p, node, inner);
    this.walk(node.body, node, inner);
  }

  // "TABLE[key]" with a key that is not fixed: any function of the table may be meant.
  tableRefs(node, ctx) {
    if (!node.computed || node.property.type === 'Literal') return;
    const object = memberText(node.object);
    for (const key of this.tables.get(object) || []) this.call(ctx, key, 'ref', node, object + '.' + key);
  }

  valueRef(node, parent, ctx) {
    const name = node.name;
    if (!this.names.has(name) || ctx.locals.has(name)) return;
    this.call(ctx, name, 'ref', node);
  }

  walk(node, parent, ctx) {
    if (!node) return;
    switch (node.type) {
      case 'FunctionDeclaration':
        return this.fn(node, parent, ctx, node.id && parent && /^Export/.test(parent.type)
          ? { name: node.id.name, holder: parent, entry: parent.type === 'ExportDefaultDeclaration' ? 'export' : null }
          : null);
      case 'FunctionExpression':
      case 'ArrowFunctionExpression':
        return this.fn(node, parent, ctx, null);
      case 'VariableDeclaration': {
        const topLevel = ctx.owners.length === 1 && ctx.owners[0] === this.top
          && (parent.type === 'Program' || parent.type === 'ExportNamedDeclaration');
        const plain = node.declarations.filter((d) => !(d.init && FUNCTION.test(d.init.type)));
        if (topLevel && plain.length === node.declarations.length && !ctx.noConst) {
          const d = node.declarations[0];
          const name = d.id.type === 'Identifier' ? d.id.name : '<destructured>';
          this.add('const', name, ctx, parent.type === 'Program' ? node : parent, node);
          // calls in the initialiser are top-level code: they stay with <top>
        }
        for (const d of node.declarations) {
          if (d.init && FUNCTION.test(d.init.type) && d.id.type === 'Identifier') {
            const holder = node.declarations.length === 1 ? node : d;
            this.fn(d.init, d, ctx, { name: d.id.name, holder });
          } else {
            if (d.id.type !== 'Identifier') this.walk(d.id, d, { ...ctx, binding: true });
            this.walk(d.init, d, ctx);
          }
        }
        return;
      }
      case 'AssignmentExpression': {
        const left = node.left;
        if (FUNCTION.test(node.right.type) && (left.type === 'Identifier' || left.type === 'MemberExpression')) {
          const name = left.type === 'Identifier' ? left.name : keyName(left.property);
          const text = memberText(left);
          if (name && text) {
            let entry = null;
            if (/(^|\.)on[a-z]+$/.test(text) && left.type === 'MemberExpression') entry = 'event-handler';
            else if (/^(module\.exports|exports)(\.|$)/.test(text)) entry = 'export';
            if (left.type === 'MemberExpression') this.walk(left.object, left, ctx);
            const holder = parent && parent.type === 'ExpressionStatement' ? parent : node;
            return this.fn(node.right, node, ctx, { name, qual: text, holder, entry });
          }
        }
        if (left.type !== 'Identifier') this.walk(left, node, ctx);
        return this.walk(node.right, node, ctx);
      }
      case 'Property':
      case 'MethodDefinition':
      case 'PropertyDefinition': {
        if (node.computed) this.walk(node.key, node, ctx);
        const name = keyName(node.key);
        if (node.value && FUNCTION.test(node.value.type) && name) {
          const owner = ctx.objectName ? ctx.objectName + '.' + name : name;
          return this.fn(node.value, node, ctx, { name, qual: owner, holder: node, method: true });
        }
        if (node.value) this.walk(node.value, node, ctx);
        return;
      }
      case 'ClassDeclaration':
      case 'ClassExpression': {
        const name = node.id ? node.id.name : parent && parent.id ? parent.id.name : null;
        this.walk(node.superClass, node, ctx);
        if (!name) return this.walk(node.body, node, ctx);
        this.add('type', name, ctx, node, node);
        return this.walk(node.body, node, { ...ctx, prefix: ctx.prefix.concat(name), objectName: null });
      }
      case 'CallExpression':
      case 'NewExpression': {
        const callee = node.callee;
        if (callee.type === 'Identifier') {
          this.call(ctx, callee.name, 'free', callee);
        } else if (callee.type === 'MemberExpression') {
          const name = keyName(callee.property);
          if (name && !(callee.computed && callee.property.type !== 'Literal')) {
            this.call(ctx, name, 'method', callee.property, memberText(callee));
            if (['call', 'apply', 'bind'].includes(name)) {
              const target = callee.object;
              if (target.type === 'Identifier') this.call(ctx, target.name, 'ref', target);
              else if (target.type === 'MemberExpression' && keyName(target.property)) {
                this.call(ctx, keyName(target.property), 'ref', target.property);
              }
            }
          } else {
            this.tableRefs(callee, ctx);
            this.walk(callee.property, callee, ctx);
          }
          this.walk(callee.object, callee, ctx);
        } else {
          this.walk(callee, node, ctx);
        }
        for (const a of node.arguments) this.walk(a, node, ctx);
        return;
      }
      case 'MemberExpression': {
        this.walk(node.object, node, ctx);
        if (node.computed) {
          this.tableRefs(node, ctx);
          return this.walk(node.property, node, ctx);
        }
        const name = keyName(node.property);
        const used = parent && !['MemberExpression', 'UpdateExpression', 'UnaryExpression', 'BinaryExpression'].includes(parent.type);
        if (used && name && this.names.has(name)) this.call(ctx, name, 'ref', node.property, memberText(node));
        return;
      }
      case 'Identifier':
        if (!ctx.binding) this.valueRef(node, parent, ctx);
        return;
      case 'Literal':
        if (typeof node.value === 'string') this.markup(ctx, node.value, node);
        return;
      case 'TemplateLiteral': {
        this.markup(ctx, node.quasis.map((q) => q.value.raw).join('x'), node);
        for (const e of node.expressions) this.walk(e, node, ctx);
        return;
      }
      case 'ExportNamedDeclaration':
      case 'ExportDefaultDeclaration':
        if (node.declaration) this.walk(node.declaration, node, ctx);
        for (const s of node.specifiers || []) {
          if (s.local && s.local.name) this.call(ctx, s.local.name, 'ref', s);
        }
        return;
      case 'ImportDeclaration':
      case 'BreakStatement':
      case 'ContinueStatement':
        return;
      case 'LabeledStatement':
        return this.walk(node.body, node, ctx);
      case 'VariableDeclarator':
        return;
      default: {
        let next = ctx;
        if (node.type === 'ObjectExpression') {
          let objectName = null;
          if (parent && parent.type === 'VariableDeclarator') objectName = parent.id.name || null;
          else if (parent && parent.type === 'AssignmentExpression') objectName = memberText(parent.left);
          else if (parent && parent.type === 'Property') objectName = keyName(parent.key);
          next = { ...ctx, objectName };
        }
        for (const c of children(node)) this.walk(c, node, next);
      }
    }
  }
}

function commentOnlyLines(code, comments) {
  const lines = code.split('\n');
  const out = new Set();
  for (const c of comments) {
    const first = c.loc.start.line, last = c.loc.end.line;
    if (lines[first - 1].slice(0, c.loc.start.column).trim()) continue;
    if (lines[last - 1].slice(c.loc.end.column).trim()) continue;
    for (let i = first; i <= last; i++) out.add(i);
  }
  return out;
}

// Pieces may nest but not cross. In "}).catch(() => {" one piece ends on the line where the
// next begins: the line goes to the later one.
function unshareLines(pieces) {
  const open = [];
  for (const p of pieces.slice(1).sort((a, b) => a.start - b.start || b.end - a.end)) {
    while (open.length && open[open.length - 1].end < p.start) open.pop();
    for (let i = open.length - 1; i >= 0; i--) {
      const q = open[i];
      if (p.end <= q.end) break;
      if (p.start - 1 >= q.sig) {
        q.end = p.start - 1;
        open.splice(i, 1);
      } else {            // both begin on one line: the outer one covers both
        q.end = p.end;
      }
    }
    open.push(p);
  }
}

function main() {
  const { root, files } = JSON.parse(fs.readFileSync(0, 'utf8'));
  const loaded = files.map((file) => {
    const item = { file, errors: [], units: [], handlers: [], lines: 1 };
    try {
      const text = fs.readFileSync(path.join(root, file), 'utf8').replace(/^\uFEFF/, '').replace(/\r\n?/g, '\n');
      item.lines = Math.max(1, text.split('\n').length - (text.endsWith('\n') ? 1 : 0));
      const html = /\.html?$/i.test(file);
      const parts = html ? htmlParts(text)
        : { scripts: [{ code: text, line: 1, module: /\.mjs$/i.test(file) }], handlers: [] };
      item.handlers = parts.handlers;
      for (const s of parts.scripts) {
        try {
          item.units.push({ ...parseCode(s.code, s.module), code: s.code, offset: s.line - 1 });
        } catch (e) {
          const line = e.loc ? e.loc.line + s.line - 1 : s.line;
          item.errors.push(`line ${line}: ${e.message.replace(/ \(\d+:\d+\)$/, '')}`);
        }
      }
    } catch (e) {
      item.errors.push(e.message);
    }
    return item;
  });
  const names = new Set();
  for (const item of loaded) {
    item.tables = new Map();
    for (const u of item.units) {
      collectFunctionNames(u.ast, names);
      collectTables(u.ast, item.tables);
    }
  }
  const out = {};
  for (const item of loaded) {
    const walker = new FileWalker(item.file, item.lines, names, item.tables);
    const base = { owners: [walker.top], prefix: [], locals: new Set(), offset: 0, commentLines: new Set() };
    for (const u of item.units) {
      const ctx = { ...base, offset: u.offset, commentLines: commentOnlyLines(u.code, u.comments) };
      try {
        walker.walk(u.ast, null, ctx);
      } catch (e) {
        item.errors.push('walk failed: ' + e.message);
      }
    }
    for (const h of item.handlers) walker.handlerRefs(base, h.code, h.line);
    unshareLines(walker.pieces);
    out[item.file] = { pieces: walker.pieces, errors: item.errors, anon_total: walker.anonTotal };
  }
  process.stdout.write(JSON.stringify(out));
}

main();
