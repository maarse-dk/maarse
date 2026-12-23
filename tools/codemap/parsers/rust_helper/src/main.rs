//! Reads `{"root": "...", "files": [...]}` on stdin and writes
//! `{"path": {"pieces": [...], "errors": [...]}}` on stdout.
//! The contract is in tools/codemap/DESIGN.md.

use proc_macro2::{Delimiter, Span, TokenStream, TokenTree};
use serde_json::{Map, Value, json};
use std::collections::{HashMap, HashSet};
use std::io::Read;
use syn::parse::Parser;
use syn::punctuated::Punctuated;
use syn::spanned::Spanned;
use syn::visit::{self, Visit};

#[derive(Clone)]
struct Call {
    name: String,
    qual: Option<String>,
    line: usize,
    kind: &'static str,
}

struct Piece {
    kind: &'static str,
    name: String,
    qualname: String,
    start: usize,
    sig: usize,
    end: usize,
    test: bool,
    entry: Option<&'static str>,
    cfg: Option<String>,
    calls: Vec<Call>,
}

/// An out-of-line `mod name;` declaration.
struct ModDecl {
    /// Inline modules around the declaration.
    inline: Vec<String>,
    name: String,
    path_attr: Option<String>,
    test: bool,
    cfg: Option<String>,
}

#[derive(Clone, Default)]
struct Scope {
    prefix: Vec<String>,
    inline_mods: Vec<String>,
    test: bool,
    cfg: Vec<String>,
    self_type: Option<String>,
    in_trait_impl: bool,
    in_fn: bool,
}

struct Walker {
    path: String,
    pieces: Vec<Piece>,
    mods: Vec<ModDecl>,
    /// Index of the piece that gets the calls; 0 is `<top>`.
    current: usize,
    scope: Scope,
    /// Names bound by patterns in the current function.
    locals: HashSet<String>,
    /// Locals bound to a closure: a call or use of one is not a call of a function piece.
    closures: HashSet<String>,
}

fn path_text(path: &syn::Path) -> String {
    path.segments.iter().map(|s| s.ident.to_string()).collect::<Vec<_>>().join("::")
}

fn token_text(tokens: TokenStream) -> String {
    let mut out = String::new();
    for tree in tokens {
        match tree {
            TokenTree::Group(g) => {
                let (open, close) = match g.delimiter() {
                    Delimiter::Parenthesis => ("(", ")"),
                    Delimiter::Brace => ("{", "}"),
                    Delimiter::Bracket => ("[", "]"),
                    Delimiter::None => ("", ""),
                };
                out.push_str(open);
                out.push_str(&token_text(g.stream()));
                out.push_str(close);
            }
            TokenTree::Punct(p) => match p.as_char() {
                ',' => out.push_str(", "),
                '=' => out.push_str(" = "),
                c => out.push(c),
            },
            other => out.push_str(&other.to_string()),
        }
    }
    out
}

/// `#[cfg(...)]` conditions (without plain `test`) and whether they mean "test only".
fn cfg_of(attrs: &[syn::Attribute]) -> (Vec<String>, bool) {
    let mut conds = Vec::new();
    let mut test = false;
    for a in attrs {
        if !a.path().is_ident("cfg") {
            continue;
        }
        let syn::Meta::List(list) = &a.meta else { continue };
        let text = token_text(list.tokens.clone());
        let only_test = text == "test"
            || (text.starts_with("all(")
                && text[4..text.len() - 1].split(", ").any(|p| p == "test"));
        if only_test {
            test = true;
        }
        if text != "test" {
            conds.push(text);
        }
    }
    (conds, test)
}

fn has_test_attr(attrs: &[syn::Attribute]) -> bool {
    attrs.iter().any(|a| {
        a.path().segments.last().is_some_and(|s| s.ident == "test" || s.ident == "bench")
    })
}

fn attr_names(attrs: &[syn::Attribute]) -> Vec<String> {
    let mut out = Vec::new();
    for a in attrs {
        let name = path_text(a.path());
        if name == "unsafe" || name == "cfg_attr" {
            if let syn::Meta::List(list) = &a.meta {
                for tree in list.tokens.clone() {
                    if let TokenTree::Ident(i) = tree {
                        out.push(i.to_string());
                    }
                }
            }
        }
        out.push(name);
    }
    out
}

fn entry_of(path: &str, attrs: &[syn::Attribute], sig: &syn::Signature, scope: &Scope) -> Option<&'static str> {
    let names = attr_names(attrs);
    let has = |want: &[&str]| {
        names.iter().any(|n| want.contains(&n.rsplit("::").next().unwrap_or("")))
    };
    let name = sig.ident.to_string();
    let exported = has(&["no_mangle", "export_name"]);
    if (exported || sig.abi.is_some()) && name.starts_with("Java_") {
        return Some("jni");
    }
    if has(&["wasm_bindgen"])
        || (exported && (path.contains("wasm") || scope.cfg.iter().any(|c| c.contains("wasm"))))
    {
        return Some("wasm");
    }
    if has(&["interrupt", "exception", "handler", "panic_handler", "ram_interrupt"]) {
        return Some("interrupt");
    }
    if has(&["main", "entry"]) {
        return Some("main");
    }
    if name == "main" && !scope.in_fn && scope.self_type.is_none() && scope.inline_mods.is_empty() {
        if path == "build.rs" || path.ends_with("/build.rs") {
            return Some("build-script");
        }
        let root = path.ends_with("src/main.rs")
            || path.contains("src/bin/")
            || path.contains("/examples/")
            || path.contains("/fuzz_targets/");
        if root {
            return Some("main");
        }
    }
    if exported || sig.abi.as_ref().is_some_and(|a| {
        a.name.as_ref().is_none_or(|n| n.value() != "Rust")
    }) {
        return Some("ffi");
    }
    if scope.in_trait_impl {
        return Some("trait-impl");
    }
    None
}

struct PatNames<'a>(&'a mut HashSet<String>);

impl<'ast> Visit<'ast> for PatNames<'_> {
    fn visit_pat_ident(&mut self, p: &'ast syn::PatIdent) {
        self.0.insert(p.ident.to_string());
        visit::visit_pat_ident(self, p);
    }
    // nested functions have their own names
    fn visit_item(&mut self, _: &'ast syn::Item) {}
}

fn lower(name: &str) -> bool {
    name.chars().next().is_some_and(|c| c.is_lowercase() || c == '_')
}

impl Walker {
    fn call(&mut self, name: String, qual: Option<String>, span: Span, kind: &'static str) {
        let line = span.start().line;
        self.pieces[self.current].calls.push(Call { name, qual, line, kind });
    }

    fn qualname(&self, name: &str) -> String {
        let mut parts = self.scope.prefix.clone();
        parts.push(name.to_string());
        parts.join("::")
    }

    fn cfg_text(&self) -> Option<String> {
        if self.scope.cfg.is_empty() { None } else { Some(self.scope.cfg.join(" && ")) }
    }

    /// Adds a piece and returns its index.
    fn piece(&mut self, kind: &'static str, name: &str, attrs: &[syn::Attribute], whole: Span, sig: Span) -> usize {
        let mut start = whole.start().line;
        for a in attrs {
            start = start.min(a.span().start().line);
        }
        let (conds, test) = cfg_of(attrs);
        let mut cfg = self.scope.cfg.clone();
        cfg.extend(conds);
        self.pieces.push(Piece {
            kind,
            name: name.to_string(),
            qualname: self.qualname(name),
            start,
            sig: sig.start().line,
            end: whole.end().line,
            test: self.scope.test || test || has_test_attr(attrs),
            entry: None,
            cfg: if cfg.is_empty() { None } else { Some(cfg.join(" && ")) },
            calls: Vec::new(),
        });
        self.pieces.len() - 1
    }

    /// Runs `inner` with the piece `index` as the current one and a new scope.
    fn within(&mut self, index: usize, attrs: &[syn::Attribute], change: impl FnOnce(&mut Scope), inner: impl FnOnce(&mut Self)) {
        let saved = self.scope.clone();
        let outer = self.current;
        let (conds, test) = cfg_of(attrs);
        self.scope.cfg.extend(conds);
        self.scope.test |= test || has_test_attr(attrs);
        change(&mut self.scope);
        self.current = index;
        inner(self);
        self.current = outer;
        self.scope = saved;
    }

    fn function(&mut self, attrs: &[syn::Attribute], sig: &syn::Signature, whole: Span, walk: impl FnOnce(&mut Self)) {
        let name = sig.ident.to_string();
        let index = self.piece("function", &name, attrs, whole, sig.fn_token.span);
        let (conds, _) = cfg_of(attrs);
        let mut scope = self.scope.clone();
        scope.cfg.extend(conds);
        self.pieces[index].entry = entry_of(&self.path, attrs, sig, &scope);
        let saved_locals = std::mem::take(&mut self.locals);
        let saved_closures = std::mem::take(&mut self.closures);
        self.within(
            index,
            attrs,
            |s| {
                s.prefix.push(name.clone());
                s.in_fn = true;
                s.in_trait_impl = false;
            },
            walk,
        );
        self.locals = saved_locals;
        self.closures = saved_closures;
    }

    /// Calls inside macro arguments that are not Rust expressions.
    fn scan_tokens(&mut self, tokens: TokenStream) {
        let trees: Vec<TokenTree> = tokens.into_iter().collect();
        for (i, tree) in trees.iter().enumerate() {
            match tree {
                TokenTree::Group(g) => self.scan_tokens(g.stream()),
                TokenTree::Ident(id) => {
                    let called = matches!(trees.get(i + 1), Some(TokenTree::Group(g)) if g.delimiter() == Delimiter::Parenthesis);
                    let name = id.to_string();
                    if !called || !lower(&name) || matches!(name.as_str(), "if" | "while" | "match" | "for" | "in" | "return") {
                        continue;
                    }
                    let punct = |n: usize| match i.checked_sub(n).and_then(|j| trees.get(j)) {
                        Some(TokenTree::Punct(p)) => Some(p.as_char()),
                        _ => None,
                    };
                    if punct(1) == Some('.') {
                        let on_self = i >= 2
                            && matches!(&trees[i - 2], TokenTree::Ident(r) if r == "self")
                            && punct(3) != Some('.');
                        let qual = on_self.then(|| format!("self.{name}"));
                        self.call(name, qual, id.span(), "method");
                    } else if punct(1) == Some(':') && punct(2) == Some(':') {
                        let qual = match i.checked_sub(3).and_then(|j| trees.get(j)) {
                            Some(TokenTree::Ident(q)) => Some(format!("{q}::{name}")),
                            _ => None,
                        };
                        self.call(name, qual, id.span(), "path");
                    } else {
                        let kind = if self.closures.contains(&name) { "local" } else { "free" };
                        self.call(name, None, id.span(), kind);
                    }
                }
                _ => {}
            }
        }
    }

    fn macro_body(&mut self, tokens: TokenStream) {
        if let Ok(list) = Punctuated::<syn::Expr, syn::Token![,]>::parse_terminated.parse2(tokens.clone()) {
            for e in &list {
                self.visit_expr(e);
            }
        } else if let Ok(stmts) = syn::Block::parse_within.parse2(tokens.clone()) {
            for s in &stmts {
                self.visit_stmt(s);
            }
        } else {
            self.scan_tokens(tokens);
        }
    }

    /// Items written inside an item macro, for example `cfg_if!`.
    fn macro_items(&mut self, tokens: TokenStream) {
        if let Ok(file) = syn::parse2::<syn::File>(tokens.clone()) {
            for item in &file.items {
                self.visit_item(item);
            }
            return;
        }
        let mut found = false;
        for tree in tokens.clone() {
            if let TokenTree::Group(g) = tree {
                if g.delimiter() == Delimiter::Brace {
                    if let Ok(file) = syn::parse2::<syn::File>(g.stream()) {
                        found = true;
                        for item in &file.items {
                            self.visit_item(item);
                        }
                    }
                }
            }
        }
        if !found {
            self.scan_tokens(tokens);
        }
    }

    /// Function names given as strings or paths in derive helper attributes.
    fn attr_refs(&mut self, tokens: TokenStream) {
        let trees: Vec<TokenTree> = tokens.into_iter().collect();
        for (i, tree) in trees.iter().enumerate() {
            if let TokenTree::Group(g) = tree {
                self.attr_refs(g.stream());
            }
            let TokenTree::Ident(key) = tree else { continue };
            let key = key.to_string();
            if !matches!(key.as_str(), "default" | "with" | "serialize_with" | "deserialize_with" | "skip_serializing_if" | "value_parser" | "serialize" | "deserialize") {
                continue;
            }
            if !matches!(trees.get(i + 1), Some(TokenTree::Punct(p)) if p.as_char() == '=') {
                continue;
            }
            match trees.get(i + 2) {
                Some(TokenTree::Literal(l)) => {
                    let Ok(s) = syn::parse_str::<syn::LitStr>(&l.to_string()) else { continue };
                    let Ok(path) = syn::parse_str::<syn::Path>(&s.value()) else { continue };
                    let text = path_text(&path);
                    let targets = if key == "with" {
                        vec![format!("{text}::serialize"), format!("{text}::deserialize")]
                    } else {
                        vec![text]
                    };
                    for t in targets {
                        let name = t.rsplit("::").next().unwrap_or("").to_string();
                        let qual = self.resolve_self(&t);
                        self.call(name, Some(qual), l.span(), "ref");
                    }
                }
                Some(TokenTree::Ident(id)) if key == "value_parser" => {
                    self.call(id.to_string(), None, id.span(), "ref");
                }
                _ => {}
            }
        }
    }

    fn resolve_self(&self, qual: &str) -> String {
        match (&self.scope.self_type, qual.strip_prefix("Self::")) {
            (Some(t), Some(rest)) => format!("{t}::{rest}"),
            _ => qual.to_string(),
        }
    }
}

impl<'ast> Visit<'ast> for Walker {
    fn visit_item_fn(&mut self, f: &'ast syn::ItemFn) {
        self.function(&f.attrs, &f.sig, f.span(), |w| {
            PatNames(&mut w.locals).visit_item_fn_parts(&f.sig, &f.block);
            visit::visit_item_fn(w, f);
        });
    }

    fn visit_impl_item_fn(&mut self, f: &'ast syn::ImplItemFn) {
        self.function(&f.attrs, &f.sig, f.span(), |w| {
            PatNames(&mut w.locals).visit_item_fn_parts(&f.sig, &f.block);
            visit::visit_impl_item_fn(w, f);
        });
    }

    fn visit_trait_item_fn(&mut self, f: &'ast syn::TraitItemFn) {
        match &f.default {
            Some(block) => self.function(&f.attrs, &f.sig, f.span(), |w| {
                PatNames(&mut w.locals).visit_item_fn_parts(&f.sig, block);
                visit::visit_trait_item_fn(w, f);
            }),
            None => visit::visit_trait_item_fn(self, f),
        }
    }

    fn visit_item_impl(&mut self, i: &'ast syn::ItemImpl) {
        let self_type = match &*i.self_ty {
            syn::Type::Path(p) => p.path.segments.last().map(|s| s.ident.to_string()),
            _ => None,
        }
        .unwrap_or_else(|| token_text(quote_type(&i.self_ty)));
        let name = match &i.trait_ {
            Some((_, path, _)) => {
                let last = path.segments.last().map(|s| s.ident.to_string()).unwrap_or_default();
                format!("impl {last} for {self_type}")
            }
            None => format!("impl {self_type}"),
        };
        let index = self.piece("type", &name, &i.attrs, i.span(), i.impl_token.span);
        let is_trait = i.trait_.is_some();
        self.within(
            index,
            &i.attrs,
            |s| {
                s.prefix.push(self_type.clone());
                s.self_type = Some(self_type.clone());
                s.in_trait_impl = is_trait;
            },
            |w| visit::visit_item_impl(w, i),
        );
    }

    fn visit_item_trait(&mut self, t: &'ast syn::ItemTrait) {
        let name = t.ident.to_string();
        let index = self.piece("type", &name, &t.attrs, t.span(), t.ident.span());
        self.within(
            index,
            &t.attrs,
            |s| {
                s.prefix.push(name.clone());
                s.self_type = Some(name.clone());
            },
            |w| visit::visit_item_trait(w, t),
        );
    }

    fn visit_item_mod(&mut self, m: &'ast syn::ItemMod) {
        let name = m.ident.to_string();
        if m.content.is_none() {
            let (conds, test) = cfg_of(&m.attrs);
            let mut cfg = self.scope.cfg.clone();
            cfg.extend(conds);
            let path_attr = m.attrs.iter().find_map(|a| match &a.meta {
                syn::Meta::NameValue(nv) if nv.path.is_ident("path") => match &nv.value {
                    syn::Expr::Lit(syn::ExprLit { lit: syn::Lit::Str(s), .. }) => Some(s.value()),
                    _ => None,
                },
                _ => None,
            });
            self.mods.push(ModDecl {
                inline: self.scope.inline_mods.clone(),
                name,
                path_attr,
                test: self.scope.test || test,
                cfg: if cfg.is_empty() { None } else { Some(cfg.join(" && ")) },
            });
            return;
        }
        let index = self.piece("module", &name, &m.attrs, m.span(), m.mod_token.span);
        self.within(
            index,
            &m.attrs,
            |s| {
                s.prefix.push(name.clone());
                s.inline_mods.push(name.clone());
            },
            |w| visit::visit_item_mod(w, m),
        );
    }

    fn visit_item_struct(&mut self, s: &'ast syn::ItemStruct) {
        let index = self.piece("type", &s.ident.to_string(), &s.attrs, s.span(), s.struct_token.span);
        self.within(index, &s.attrs, |_| {}, |w| visit::visit_item_struct(w, s));
    }

    fn visit_item_enum(&mut self, e: &'ast syn::ItemEnum) {
        let index = self.piece("type", &e.ident.to_string(), &e.attrs, e.span(), e.enum_token.span);
        self.within(index, &e.attrs, |_| {}, |w| visit::visit_item_enum(w, e));
    }

    fn visit_item_union(&mut self, u: &'ast syn::ItemUnion) {
        let index = self.piece("type", &u.ident.to_string(), &u.attrs, u.span(), u.union_token.span);
        self.within(index, &u.attrs, |_| {}, |w| visit::visit_item_union(w, u));
    }

    fn visit_item_type(&mut self, t: &'ast syn::ItemType) {
        if !self.scope.in_fn {
            self.piece("type", &t.ident.to_string(), &t.attrs, t.span(), t.type_token.span);
        }
    }

    fn visit_item_const(&mut self, c: &'ast syn::ItemConst) {
        if self.scope.in_fn {
            return visit::visit_item_const(self, c);
        }
        let index = self.piece("const", &c.ident.to_string(), &c.attrs, c.span(), c.const_token.span);
        self.within(index, &c.attrs, |_| {}, |w| visit::visit_item_const(w, c));
    }

    fn visit_item_static(&mut self, c: &'ast syn::ItemStatic) {
        if self.scope.in_fn {
            return visit::visit_item_static(self, c);
        }
        let index = self.piece("const", &c.ident.to_string(), &c.attrs, c.span(), c.static_token.span);
        self.within(index, &c.attrs, |_| {}, |w| visit::visit_item_static(w, c));
    }

    fn visit_impl_item_const(&mut self, c: &'ast syn::ImplItemConst) {
        let index = self.piece("const", &c.ident.to_string(), &c.attrs, c.span(), c.const_token.span);
        self.within(index, &c.attrs, |_| {}, |w| visit::visit_impl_item_const(w, c));
    }

    fn visit_trait_item_const(&mut self, c: &'ast syn::TraitItemConst) {
        let index = self.piece("const", &c.ident.to_string(), &c.attrs, c.span(), c.const_token.span);
        self.within(index, &c.attrs, |_| {}, |w| visit::visit_trait_item_const(w, c));
    }

    fn visit_item_macro(&mut self, m: &'ast syn::ItemMacro) {
        if let Some(ident) = &m.ident {
            let index = self.piece("macro", &ident.to_string(), &m.attrs, m.span(), ident.span());
            let tokens = m.mac.tokens.clone();
            self.within(index, &m.attrs, |_| {}, |w| w.scan_tokens(tokens));
            return;
        }
        let name = m.mac.path.segments.last().map(|s| s.ident.to_string()).unwrap_or_default();
        self.call(name, None, m.mac.path.span(), "macro");
        self.macro_items(m.mac.tokens.clone());
    }

    fn visit_macro(&mut self, m: &'ast syn::Macro) {
        let name = m.path.segments.last().map(|s| s.ident.to_string()).unwrap_or_default();
        self.call(name, None, m.path.span(), "macro");
        self.macro_body(m.tokens.clone());
    }

    fn visit_attribute(&mut self, a: &'ast syn::Attribute) {
        if let syn::Meta::List(list) = &a.meta {
            let p = path_text(&list.path);
            if matches!(p.as_str(), "serde" | "arg" | "clap" | "command") {
                self.attr_refs(list.tokens.clone());
            }
        }
    }

    fn visit_expr_call(&mut self, c: &'ast syn::ExprCall) {
        let mut func = &*c.func;
        while let syn::Expr::Paren(p) = func {
            func = &p.expr;
        }
        if let syn::Expr::Path(p) = func {
            let segs = &p.path.segments;
            let last = segs.last().unwrap();
            let name = last.ident.to_string();
            // Upper case names are tuple structs and enum variants, not functions.
            if lower(&name) {
                if segs.len() == 1 && p.qself.is_none() {
                    let kind = if self.locals.contains(&name) { "local" } else { "free" };
                    self.call(name, None, last.ident.span(), kind);
                } else {
                    let qual = self.resolve_self(&path_text(&p.path));
                    self.call(name, Some(qual), last.ident.span(), "path");
                }
            }
            for a in &c.args {
                self.visit_expr(a);
            }
            return;
        }
        visit::visit_expr_call(self, c);
    }

    fn visit_expr_method_call(&mut self, m: &'ast syn::ExprMethodCall) {
        self.visit_expr(&m.receiver);
        let on_self = matches!(&*m.receiver, syn::Expr::Path(p) if p.path.is_ident("self"));
        let qual = on_self.then(|| format!("self.{}", m.method));
        self.call(m.method.to_string(), qual, m.method.span(), "method");
        for a in &m.args {
            self.visit_expr(a);
        }
    }

    fn visit_local(&mut self, l: &'ast syn::Local) {
        let pat = match &l.pat {
            syn::Pat::Type(t) => &*t.pat,
            other => other,
        };
        if let (syn::Pat::Ident(p), Some(init)) = (pat, &l.init) {
            if matches!(&*init.expr, syn::Expr::Closure(_)) {
                self.closures.insert(p.ident.to_string());
            }
        }
        visit::visit_local(self, l);
    }

    fn visit_expr_path(&mut self, p: &'ast syn::ExprPath) {
        let last = p.path.segments.last().unwrap();
        let name = last.ident.to_string();
        if !lower(&name) || name == "self" || name == "_" {
            return;
        }
        if p.path.segments.len() == 1 && p.qself.is_none() {
            if self.closures.contains(&name) {
                self.call(name, None, last.ident.span(), "local");
            } else if self.current != 0 && !self.locals.contains(&name) {
                self.call(name, None, last.ident.span(), "ref");
            }
        } else {
            let qual = self.resolve_self(&path_text(&p.path));
            self.call(name, Some(qual), last.ident.span(), "ref");
        }
    }
}

fn quote_type(t: &syn::Type) -> TokenStream {
    // The text of a type that is not a plain path, for example `[u8; 4]`.
    let span = t.span();
    span.source_text()
        .and_then(|s| s.parse().ok())
        .unwrap_or_default()
}

trait FnParts {
    fn visit_item_fn_parts(&mut self, sig: &syn::Signature, block: &syn::Block);
}

impl FnParts for PatNames<'_> {
    fn visit_item_fn_parts(&mut self, sig: &syn::Signature, block: &syn::Block) {
        self.visit_signature(sig);
        self.visit_block(block);
    }
}

struct FileResult {
    pieces: Vec<Piece>,
    errors: Vec<String>,
    mods: Vec<ModDecl>,
}

fn parse_one(path: &str, text: &str) -> FileResult {
    let text = text.strip_prefix('\u{feff}').unwrap_or(text).replace("\r\n", "\n");
    let lines = text.lines().count().max(1);
    let file = match syn::parse_file(&text) {
        Ok(f) => f,
        Err(e) => {
            return FileResult {
                pieces: Vec::new(),
                errors: vec![format!("line {}: {e}", e.span().start().line)],
                mods: Vec::new(),
            };
        }
    };
    let top = Piece {
        kind: "module",
        name: "<top>".into(),
        qualname: "<top>".into(),
        start: 1,
        sig: 1,
        end: lines,
        test: false,
        entry: None,
        cfg: None,
        calls: Vec::new(),
    };
    let mut w = Walker {
        path: path.to_string(),
        pieces: vec![top],
        mods: Vec::new(),
        current: 0,
        scope: Scope::default(),
        locals: HashSet::new(),
        closures: HashSet::new(),
    };
    let (conds, test) = cfg_of(&file.attrs);
    let test_dir = format!("/{path}");
    w.scope.cfg = conds;
    w.scope.test = test || test_dir.contains("/tests/") || test_dir.contains("/benches/");
    w.pieces[0].test = w.scope.test;
    w.pieces[0].cfg = w.cfg_text();
    for item in &file.items {
        w.visit_item(item);
    }
    FileResult { pieces: w.pieces, errors: Vec::new(), mods: w.mods }
}

/// The files that `mod name;` in `parent` may mean.
fn mod_targets(parent: &str, m: &ModDecl) -> Vec<String> {
    let (dir, file) = parent.rsplit_once('/').unwrap_or(("", parent));
    let stem = file.trim_end_matches(".rs");
    let mut base: Vec<String> = dir.split('/').filter(|s| !s.is_empty()).map(String::from).collect();
    let is_root = matches!(stem, "lib" | "main" | "mod");
    let join = |parts: &[String]| parts.join("/");
    if let Some(p) = &m.path_attr {
        if !m.inline.is_empty() {
            if !is_root {
                base.push(stem.into());
            }
            base.extend(m.inline.clone());
        }
        for part in p.split(['/', '\\']) {
            match part {
                "." | "" => {}
                ".." => {
                    base.pop();
                }
                other => base.push(other.into()),
            }
        }
        return vec![join(&base)];
    }
    let mut out = Vec::new();
    let mut with_stem = base.clone();
    if !is_root {
        with_stem.push(stem.into());
    }
    // a file that is a crate root (src/bin/x.rs) keeps its modules next to itself
    for mut b in [with_stem, base] {
        b.extend(m.inline.clone());
        let b = join(&b);
        let sep = if b.is_empty() { "" } else { "/" };
        out.push(format!("{b}{sep}{}.rs", m.name));
        out.push(format!("{b}{sep}{}/mod.rs", m.name));
    }
    out
}

fn piece_json(p: Piece) -> Value {
    let calls: Vec<Value> = p
        .calls
        .into_iter()
        .map(|c| json!({"name": c.name, "qual": c.qual, "line": c.line, "kind": c.kind}))
        .collect();
    json!({
        "kind": p.kind, "name": p.name, "qualname": p.qualname,
        "start": p.start, "sig": p.sig, "end": p.end,
        "test": p.test, "entry": p.entry, "cfg": p.cfg, "calls": calls,
    })
}

fn run() -> Result<Value, String> {
    let mut input = String::new();
    std::io::stdin().read_to_string(&mut input).map_err(|e| e.to_string())?;
    let input: Value = serde_json::from_str(&input).map_err(|e| e.to_string())?;
    let root = std::path::PathBuf::from(input["root"].as_str().ok_or("no root")?);
    let files: Vec<String> = input["files"]
        .as_array()
        .ok_or("no files")?
        .iter()
        .filter_map(|f| f.as_str().map(String::from))
        .collect();
    let mut results: HashMap<String, FileResult> = HashMap::new();
    for path in &files {
        let result = match std::fs::read_to_string(root.join(path)) {
            Ok(text) => parse_one(path, &text),
            Err(e) => FileResult { pieces: Vec::new(), errors: vec![e.to_string()], mods: Vec::new() },
        };
        results.insert(path.clone(), result);
    }
    // Hand "test" and "cfg" down from `mod name;` to the file, until nothing changes.
    let mut marks: HashMap<String, (bool, Option<String>)> = HashMap::new();
    for _ in 0..8 {
        let mut changed = false;
        for (path, r) in &results {
            let parent = marks.get(path).cloned().unwrap_or_default();
            for m in &r.mods {
                let test = m.test || parent.0;
                let cfg = match (&parent.1, &m.cfg) {
                    (Some(a), Some(b)) => Some(format!("{a} && {b}")),
                    (a, b) => a.clone().or_else(|| b.clone()),
                };
                if !test && cfg.is_none() {
                    continue;
                }
                let target = mod_targets(path, m).into_iter().find(|t| results.contains_key(t));
                if let Some(t) = target {
                    let mark = (test, cfg);
                    if marks.get(&t) != Some(&mark) {
                        marks.insert(t, mark);
                        changed = true;
                    }
                }
            }
        }
        if !changed {
            break;
        }
    }
    let mut out = Map::new();
    for path in &files {
        let Some(mut r) = results.remove(path) else { continue };
        if let Some((test, cfg)) = marks.get(path) {
            for p in &mut r.pieces {
                p.test |= *test;
                if let Some(c) = cfg {
                    p.cfg = Some(match &p.cfg {
                        Some(own) if own != c => format!("{c} && {own}"),
                        _ => c.clone(),
                    });
                }
            }
        }
        let pieces: Vec<Value> = r.pieces.into_iter().map(piece_json).collect();
        out.insert(path.clone(), json!({"pieces": pieces, "errors": r.errors}));
    }
    Ok(Value::Object(out))
}

fn main() {
    // Deeply nested expressions need more than the default stack.
    let worker = std::thread::Builder::new().stack_size(256 << 20).spawn(|| match run() {
        Ok(v) => println!("{v}"),
        Err(e) => {
            eprintln!("codemap-rust-parser: {e}");
            std::process::exit(2);
        }
    });
    worker.expect("thread").join().expect("parser thread");
}
