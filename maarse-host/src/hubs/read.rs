//! `POST /hub/v1/read`: what a hub may ask for while a person has a page open (nodes, message journeys, live
//! traffic). The format is in `docs/reference/hub-feed.md`.
//!
//! Every item goes through [`allow`]: only the fields named there leave this backbone, in the type named there,
//! and every text loses network addresses, long runs of hex digits and control characters. A new field or kind
//! stays here until it is added to [`allow`] and its test. The hub runs the same function over what it receives,
//! so it takes items in the form they are sent and leaves them unchanged.

use super::feed::{self, Connected};
use super::server::{Response, Service, fail, reply};
use super::{Ceiling, HubRecord};
use crate::audit::{self, Entry};
use serde_json::{Map, Value, json};
use std::collections::{HashMap, VecDeque};
use std::sync::Mutex;

/// Signed in front of the answer to a read.
pub const READ_DOMAIN: &[u8] = b"maarse/hub-read/v1\n";

const MAX_REQUEST: usize = 4 * 1024;
const MAX_PAYLOAD: usize = 512 * 1024;
const PER_MINUTE: usize = 60;
const AT_ONCE: u8 = 2;
const AUDIT_EVERY_SECS: u64 = 3600;
const MAX_STEPS: usize = 40;
const MAX_LINKS: usize = 32;
/// With nothing to continue from, at most this many events.
const FIRST_EVENTS: usize = 200;

/// The event kinds that may leave. `send`, `ack`, `remote`, `admin`, `log`, `modem`, `meshcore` and anything new
/// stay here.
const KINDS: [&str; 6] = ["rx", "tx", "outcome", "router", "mail", "dht"];
const ROUTER_ACTIONS: [&str; 6] = ["planned", "deliver", "route learned", "route search", "not sent", "flood cancelled (neighbours already sent it)"];

// ---- limits ----

/// Recent reads of one credential.
#[derive(Default)]
struct Use {
    recent: VecDeque<u64>,
    running: u8,
    /// Table to the time of its last audit entry.
    audited: HashMap<String, u64>,
}

/// Per credential, in memory.
#[derive(Default)]
pub struct Limits(Mutex<HashMap<String, Use>>);

/// One read in progress; gives its place back when dropped.
pub struct Slot<'a>(&'a Limits, String);

impl Limits {
    /// The map of credentials, locked also after a panic in another thread.
    fn lock(&self) -> std::sync::MutexGuard<'_, HashMap<String, Use>> {
        self.0.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// A place for one read of this credential; `None` when `AT_ONCE` are running or `PER_MINUTE` have been made in
    /// the last minute.
    pub fn take(&self, credential: &str, now: u64) -> Option<Slot<'_>> {
        let mut all = self.lock();
        let used = all.entry(credential.to_string()).or_default();
        while used.recent.front().is_some_and(|t| now.saturating_sub(*t) >= 60) {
            used.recent.pop_front();
        }
        if used.running >= AT_ONCE || used.recent.len() >= PER_MINUTE {
            return None;
        }
        used.recent.push_back(now);
        used.running += 1;
        Some(Slot(self, credential.to_string()))
    }

    /// True when this read of `table` is to be written to the audit log.
    fn audit_due(&self, credential: &str, table: &str, now: u64) -> bool {
        let mut all = self.lock();
        let audited = &mut all.entry(credential.to_string()).or_default().audited;
        if audited.get(table).is_some_and(|last| now.saturating_sub(*last) < AUDIT_EVERY_SECS) {
            return false;
        }
        audited.insert(table.to_string(), now);
        true
    }
}

impl Drop for Slot<'_> {
    /// Gives the place back.
    fn drop(&mut self) {
        if let Some(used) = self.0.lock().get_mut(&self.1) {
            used.running = used.running.saturating_sub(1);
        }
    }
}

// ---- texts and values ----

/// Replaces shortened addresses (`a.b.c.x`, `a:b:c::x`, `ipv6:x`): not even those are sent in a read.
fn drop_short_addresses(text: &str) -> String {
    let replaced = text.replace("ipv6:x", "(ip)");
    // A port after a bracketed address goes too. One pass: the text may come from another backbone.
    let mut text = String::with_capacity(replaced.len());
    let mut rest = replaced.as_str();
    while let Some(at) = rest.find("[(ip)]:") {
        text.push_str(&rest[..at]);
        text.push_str("(ip)");
        let after = &rest[at + "[(ip)]:".len()..];
        rest = &after[after.bytes().take_while(u8::is_ascii_digit).count()..];
    }
    text.push_str(rest);
    let in_run = |c: char| c.is_ascii_hexdigit() || matches!(c, '.' | ':' | 'x');
    let mut out = String::new();
    let mut run = String::new();
    let flush = |run: &mut String, out: &mut String| {
        let v4 = run.match_indices(".x").any(|(at, _)| {
            let mut parts = run[..at].rsplit('.');
            (0..3).all(|_| parts.next().is_some_and(|p| p.ends_with(|c: char| c.is_ascii_digit())))
        });
        out.push_str(if v4 || run.contains("::x") { "(ip)" } else { run });
        run.clear();
    };
    for c in text.chars() {
        if in_run(c) {
            run.push(c);
        } else {
            flush(&mut run, &mut out);
            out.push(c);
        }
    }
    flush(&mut run, &mut out);
    out
}

/// A run of 32 hex digits or more is a node address or a key: only its first 8 digits stay.
fn shorten_hex(text: &str) -> String {
    let mut out = String::new();
    let mut run = String::new();
    let flush = |run: &mut String, out: &mut String| {
        out.push_str(if run.len() >= 32 { &run[..8] } else { run });
        run.clear();
    };
    for c in text.chars() {
        if c.is_ascii_hexdigit() {
            run.push(c);
        } else {
            flush(&mut run, &mut out);
            out.push(c);
        }
    }
    flush(&mut run, &mut out);
    out
}

/// The longest text of a source field that is looked at at all.
pub(crate) const MAX_SOURCE_TEXT: usize = 1024;

/// A free text made safe to send: null if it is not a text or is longer than `MAX_SOURCE_TEXT`; else without
/// control characters, addresses and long hex runs, cut to `max` characters.
fn clean(value: &Value, max: usize) -> Value {
    // No name, note or kind is this long; checked before any work is spent on it (and not cut first, which
    // could leave half an address).
    let Some(text) = value.as_str().filter(|t| t.len() <= MAX_SOURCE_TEXT) else { return Value::Null };
    let text: String = text.chars().filter(|c| !c.is_control()).collect();
    let text = shorten_hex(&drop_short_addresses(&audit::redact_addresses(&feed::scrub(&text))));
    Value::String(text.chars().take(max).collect())
}

/// The value if it is exactly `len` hex digits, else null.
fn hex_of(value: &Value, len: usize) -> Value {
    match value.as_str() {
        Some(t) if t.len() == len && t.bytes().all(|b| b.is_ascii_hexdigit()) => value.clone(),
        _ => Value::Null,
    }
}

/// The first 8 hex digits of an address.
fn short_address(value: &Value) -> Value {
    match value.as_str().and_then(|t| t.get(..8)) {
        Some(head) if head.bytes().all(|b| b.is_ascii_hexdigit()) => Value::String(head.to_string()),
        _ => Value::Null,
    }
}

/// The value if it is a number, else null.
fn number(value: &Value) -> Value {
    if value.is_number() { value.clone() } else { Value::Null }
}

/// 255 means not known.
fn hops(value: &Value) -> Value {
    match value.as_u64() {
        Some(n) if n < 255 => value.clone(),
        _ => Value::Null,
    }
}

/// The value if it is true or false, else null.
fn boolean(value: &Value) -> Value {
    if value.is_boolean() { value.clone() } else { Value::Null }
}

/// The value if it is one of the allowed words, else null.
fn one_of(value: &Value, allowed: &[&str]) -> Value {
    if value.as_str().is_some_and(|t| allowed.contains(&t)) { value.clone() } else { Value::Null }
}

/// Up to 64 four-digit hex hops of a path.
fn path(value: &Value) -> Value {
    value.as_array().map_or(Value::Null, |a| a.iter().take(64).map(|p| hex_of(p, 4)).collect())
}

/// Only names that cannot hold an address or a host name: a link to a network radio keeps its first word.
fn link_name(value: &Value) -> Value {
    let Some(text) = value.as_str() else { return Value::Null };
    let word = text.split(' ').next().unwrap_or("");
    match word {
        "serial" | "serial-link" | "kiss" | "trunk" => clean(value, 48),
        "modem" | "kiss-tcp" | "wifi-modem" => Value::String(word.to_string()),
        _ => Value::Null,
    }
}

/// A link reduced to kind, name (radio and trunk only) and peer tag.
fn link(value: &Value) -> Value {
    if !value.is_object() {
        return Value::Null;
    }
    let kind = one_of(&value["kind"], &["radio", "trunk", "backbone"]);
    let name = if matches!(kind.as_str(), Some("radio" | "trunk")) { link_name(&value["name"]) } else { Value::Null };
    json!({"kind": kind, "name": name, "peerTag": hex_of(&value["peerTag"], 16)})
}

/// Up to `MAX_LINKS` links.
fn link_list(value: &Value) -> Value {
    value.as_array().map_or(Value::Null, |a| a.iter().take(MAX_LINKS).map(link).collect())
}

// ---- the allow list ----

/// The fields that may leave, by table. `None`: the table or the kind of event is not sent at all.
pub fn allow(table: &str, item: &Value) -> Option<Value> {
    let v = |key: &str| &item[key];
    match table {
        "nodes" => Some(json!({
            "id": short_address(v("id")), "name": clean(v("name"), 32), "role": clean(v("role"), 16),
            "mobile": boolean(v("mobile")), "postOffice": boolean(v("postOffice")), "hearsRepeater": boolean(v("hearsRepeater")),
            "firstSeen": number(v("firstSeen")), "lastSeen": number(v("lastSeen")), "announces": number(v("announces")),
            "lastHops": hops(v("lastHops")), "minHops": hops(v("minHops")), "via": one_of(v("via"), &["backbone", "radio"]),
            "snr": number(v("snr")), "batteryMv": number(v("batteryMv")), "extPower": boolean(v("extPower")),
        })),
        "journeys" => {
            let steps: Vec<Value> = v("steps").as_array().map(|a| a.iter().take(MAX_STEPS).map(|s| json!({
                "t": number(&s["t"]), "what": clean(&s["what"], 48), "hops": hops(&s["hops"]), "path": path(&s["path"]),
                "note": clean(&s["note"], 120), "links": link_list(&s["links"]),
            })).collect()).unwrap_or_default();
            Some(json!({
                "id": hex_of(v("id"), 16), "to": short_address(v("to")), "first": number(v("first")), "last": number(v("last")),
                "done": number(v("done")), "steps": steps,
            }))
        }
        "events" => {
            let kind = v("kind").as_str().filter(|k| KINDS.contains(k))?;
            let mut out = Map::new();
            out.insert("seq".into(), number(v("seq")));
            out.insert("wall".into(), number(v("wall")));
            out.insert("kind".into(), kind.into());
            let mut set = |key: &str, value: Value| {
                out.insert(key.to_string(), value);
            };
            match kind {
                "rx" | "tx" => {
                    set("ptype", clean(v("ptype"), 16));
                    set("hops", hops(v("hops")));
                    set("dest", short_address(v("dest")));
                    set("path", path(v("path")));
                    set("region", number(v("region")));
                    set("size", number(v("size")));
                    set("pid", hex_of(v("pid"), 16));
                    set("flood", boolean(v("flood")));
                    set("channel", one_of(v("channel"), &["public"]));
                    if kind == "rx" {
                        set("snr", number(v("snr")));
                        set("link", link(v("link")));
                    } else {
                        set("links", link_list(v("links")));
                    }
                }
                "outcome" => {
                    set("ptype", clean(v("ptype"), 16));
                    set("pid", hex_of(v("pid"), 16));
                    set("outcome", clean(v("outcome"), 64));
                }
                "router" => {
                    let action = v("action").as_str().filter(|a| ROUTER_ACTIONS.contains(a)).unwrap_or("other");
                    set("action", action.into());
                    set("ptype", clean(v("ptype"), 16));
                    set("pid", hex_of(v("pid"), 16));
                    set("dest", short_address(v("dest")));
                    set("hops", hops(v("hops")));
                    set("size", number(v("size")));
                    set("link", link(v("link")));
                }
                "mail" => {
                    set("op", clean(v("op"), 48));
                    set("recipient", short_address(v("recipient")));
                    set("waiting", number(v("waiting")));
                }
                "dht" => {
                    set("op", clean(v("op"), 48));
                    set("after_ms", number(v("after_ms")));
                }
                _ => return None,
            }
            Some(Value::Object(out))
        }
        _ => None,
    }
}

// ---- from this backbone's records to the items ----

/// A link name as `{kind, name, peerTag}`; [`allow`] then decides what of the name stays.
fn described(name: &str, connected: &Connected) -> Value {
    if name.is_empty() {
        return Value::Null;
    }
    let tag = name.strip_prefix("tcp out ").and_then(|ep| connected.tags.get(ep)).cloned().flatten();
    json!({"kind": crate::node::link_kind(name), "name": name, "peerTag": tag})
}

/// A node record of this backbone in the field names of the `nodes` table, before the allow list.
fn node_item(n: &Value) -> Value {
    json!({
        "id": n["addr"], "name": n["name"], "role": n["role"], "mobile": n["mobile"],
        "postOffice": n["mail_class"].as_u64().map(|c| c > 0), "hearsRepeater": n["hears_repeater"],
        "firstSeen": n["first_seen"], "lastSeen": n["last_seen"], "announces": n["announces"],
        "lastHops": n["last_hops"], "minHops": n["min_hops"],
        "via": n["via_backbone"].as_bool().map(|b| if b { "backbone" } else { "radio" }),
        "snr": n["snr"], "batteryMv": n["battery_mv"], "extPower": n["ext_power"],
    })
}

/// A journey record in the field names of the `journeys` table, before the allow list.
fn journey_item(j: &Value, connected: &Connected) -> Value {
    let steps: Vec<Value> = j["steps"].as_array().map(|a| a.iter().take(MAX_STEPS).map(|s| json!({
        "t": s["t"], "what": s["what"], "hops": s["hops"], "path": s["path"], "note": s["note"],
        "links": s["link"].as_str().unwrap_or("").split(", ").filter(|n| !n.is_empty()).map(|n| described(n, connected)).collect::<Vec<_>>(),
    })).collect()).unwrap_or_default();
    json!({"id": j["id"], "to": j["dest"], "first": j["first"], "last": j["last"], "done": j["done"], "steps": steps})
}

/// An event with its link names turned into link objects, before the allow list.
fn event_item(mut event: Value, connected: &Connected) -> Value {
    if let Some(name) = event["link"].as_str().map(str::to_string) {
        event["link"] = described(&name, connected);
    }
    let names = event["links"].as_array().map(|a| a.iter().filter_map(Value::as_str).map(|n| described(n, connected)).collect::<Vec<_>>());
    if let Some(links) = names {
        event["links"] = links.into();
    }
    event
}

// ---- the arguments ----

/// The checked arguments of a read, by table.
pub(crate) enum Query {
    Nodes { within: u64, q: String, limit: usize },
    Journeys { within: u64, open: bool, limit: usize },
    Events { session: String, since: u64, limit: usize },
}

/// The argument as one of the allowed numbers, the default when absent; `None` otherwise.
fn choice(value: Option<&Value>, default: u64, allowed: &[u64]) -> Option<u64> {
    match value {
        None => Some(default),
        Some(v) => v.as_u64().filter(|n| allowed.contains(n)),
    }
}

/// The argument as a number from 1 to `max`, the default when absent; `None` otherwise.
fn count(value: Option<&Value>, default: u64, max: u64) -> Option<usize> {
    match value {
        None => Some(default as usize),
        Some(v) => v.as_u64().filter(|n| (1..=max).contains(n)).map(|n| n as usize),
    }
}

/// The argument as a text of at most `max` characters, empty when absent; `None` otherwise.
fn text_arg(value: Option<&Value>, max: usize) -> Option<String> {
    match value {
        None => Some(String::new()),
        Some(v) => v.as_str().filter(|t| t.chars().count() <= max).map(str::to_string),
    }
}

/// Every argument must be known, of the right type and in range; nothing is corrected.
pub(crate) fn query(table: &str, args: &Value) -> Option<Query> {
    let empty = Map::new();
    let args = match args {
        Value::Null => &empty,
        Value::Object(o) => o,
        _ => return None,
    };
    let known: &[&str] = match table {
        "nodes" => &["within", "q", "limit"],
        "journeys" => &["within", "open", "limit"],
        _ => &["session", "since", "limit"],
    };
    if args.keys().any(|k| !known.contains(&k.as_str())) {
        return None;
    }
    let get = |key: &str| args.get(key);
    Some(match table {
        "nodes" => Query::Nodes { within: choice(get("within"), 86400, &[3600, 86400, 604800, 0])?, q: text_arg(get("q"), 40)?, limit: count(get("limit"), 500, 1000)? },
        "journeys" => Query::Journeys {
            within: choice(get("within"), 86400, &[3600, 21600, 86400])?,
            open: match get("open") {
                None => false,
                Some(v) => v.as_bool()?,
            },
            limit: count(get("limit"), 100, 200)?,
        },
        _ => Query::Events {
            session: text_arg(get("session"), 32)?,
            since: match get("since") {
                None => 0,
                Some(v) => v.as_u64()?,
            },
            limit: count(get("limit"), 300, 300)?,
        },
    })
}

// ---- the answer ----

/// What one read found, before it is signed.
struct Found {
    total: usize,
    matched: usize,
    items: Vec<Value>,
    /// Session, next and skipped of the events.
    events: Option<(String, u64, u64)>,
}

/// Runs one checked query on the source; every item goes through `allow`, and only the listed fields are searched.
fn find(service: &Service, query: Query, now: u64) -> Found {
    let source = service.source.as_ref();
    match query {
        Query::Nodes { within, q, limit } => {
            let telemetry = source.telemetry();
            let all = telemetry["nodes"].as_array().map(Vec::as_slice).unwrap_or_default();
            let seen = |n: &Value| n["last_seen"].as_u64().unwrap_or(0);
            let mut recent: Vec<&Value> = all.iter().filter(|n| within == 0 || now.saturating_sub(seen(n)) <= within).collect();
            recent.sort_by_key(|n| std::cmp::Reverse(seen(n)));
            let q = q.to_lowercase();
            // The search looks only at what is sent, so it cannot test for a full address or a hidden field.
            let found: Vec<Value> = recent
                .into_iter()
                .filter_map(|n| allow("nodes", &node_item(n)))
                .filter(|n| q.is_empty() || ["id", "name", "role"].iter().any(|k| n[*k].as_str().is_some_and(|t| t.to_lowercase().contains(&q))))
                .collect();
            Found { total: all.len(), matched: found.len(), items: found.into_iter().take(limit).collect(), events: None }
        }
        Query::Journeys { within, open, limit } => {
            let telemetry = source.telemetry();
            let connected = Connected::read(&source.snapshot());
            let all = telemetry["journeys"].as_array().map(Vec::as_slice).unwrap_or_default();
            let since = now.saturating_sub(within).saturating_mul(1000);
            let mut found: Vec<&Value> = all.iter().filter(|j| j["first"].as_u64().unwrap_or(0) >= since && (!open || j["done"].is_null())).collect();
            found.sort_by_key(|j| std::cmp::Reverse(j["last"].as_u64().unwrap_or(0)));
            let matched = found.len();
            let items = found.into_iter().take(limit).filter_map(|j| allow("journeys", &journey_item(j, &connected))).collect();
            Found { total: all.len(), matched, items, events: None }
        }
        Query::Events { session, since, limit } => {
            let page = source.events(&session, since, &KINDS, limit, FIRST_EVENTS);
            let connected = Connected::read(&source.snapshot());
            let items = page.lines.iter().filter_map(|l| serde_json::from_str::<Value>(l).ok()).filter_map(|e| allow("events", &event_item(e, &connected))).collect();
            Found { total: page.total, matched: page.matched, items, events: Some((page.session, page.next, page.skipped)) }
        }
    }
}

/// How many of `sizes`, taken from the newest end, fit in `room` bytes (one comma each).
fn fitting(sizes: impl Iterator<Item = usize>, room: usize) -> usize {
    let mut used = 0;
    sizes.take_while(|n| {
        used += n + 1;
        used <= room
    })
    .count()
}

/// The signed payload, at most [`MAX_PAYLOAD`] bytes: the oldest items are dropped until it fits.
fn payload(mut found: Found, table: &str, credential: &str, nonce: &str, now: u64) -> Value {
    let mut out = json!({
        "v": 1, "kind": "maarse-hub-read", "table": table, "credential": credential, "nonce": nonce, "time": now,
        "total": found.total, "matched": found.matched, "truncated": false, "items": [],
    });
    if let Some((session, next, skipped)) = &found.events {
        out["session"] = json!(session);
        out["next"] = json!(next);
        out["skipped"] = json!(skipped);
    }
    // 32 bytes of room for `skipped` growing below.
    let room = MAX_PAYLOAD.saturating_sub(out.to_string().len() + 32);
    let sizes: Vec<usize> = found.items.iter().map(|i| i.to_string().len()).collect();
    // Events are oldest first; nodes and journeys newest first.
    let oldest_first = found.events.is_some();
    let keep = if oldest_first { fitting(sizes.iter().rev().copied(), room) } else { fitting(sizes.iter().copied(), room) };
    let dropped = found.items.len() - keep;
    if dropped > 0 {
        if oldest_first {
            found.items.drain(..dropped);
            if let Some((_, _, skipped)) = &found.events {
                out["skipped"] = json!(skipped + dropped as u64);
            }
        } else {
            found.items.truncate(keep);
        }
        out["truncated"] = json!(true);
    }
    out["items"] = Value::Array(found.items);
    out
}

/// Answers one read of an authenticated hub. Refusals are not signed, like those of the feed.
pub fn run(service: &Service, hub: &HubRecord, body: &[u8], ip: &str, now: u64) -> Response {
    if hub.effective(now) < Ceiling::Read {
        return fail(403, "ceiling", &format!("{} lets this hub see nothing right now.", hub.label));
    }
    let Some(_slot) = service.reads.take(&hub.id, now) else { return fail(429, "rate", "Too many reads. Wait a little.") };
    if body.len() > MAX_REQUEST {
        return fail(413, "too_large", "The request is too large.");
    }
    let request = serde_json::from_slice::<Value>(body).unwrap_or(Value::Null);
    let nonce = request["nonce"].as_str().filter(|n| (8..=64).contains(&n.len()) && n.bytes().all(|b| b.is_ascii_alphanumeric()));
    let (Some(1), Some(nonce)) = (request["v"].as_u64(), nonce) else { return fail(400, "bad_request", "Send JSON with v 1 and a nonce of 8 to 64 letters and digits.") };
    let Some(table) = request["table"].as_str().filter(|t| matches!(*t, "nodes" | "journeys" | "events")) else { return fail(400, "unknown_table", "Unknown table.") };
    let Some(query) = query(table, &request["args"]) else { return fail(400, "bad_args", "An argument is unknown or out of range.") };
    let answer = payload(find(service, query, now), table, &hub.id, nonce, now);
    if service.reads.audit_due(&hub.id, table, now) {
        audit::record(&service.dir, Entry {
            actor: format!("hub {}", hub.name), via: "hub".into(), ip: ip.into(), action: "remote.read".into(), row: Some("backbones".into()), target: table.into(), outcome: "ok".into(),
            note: "the hub read this table; written at most once an hour".into(), ..Entry::default()
        });
    }
    reply(200, service.envelope(READ_DOMAIN, &answer))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::hubs::commands::tests::{ADDRESS, Double};
    use crate::hubs::feed::FeedSource;
    use crate::hubs::server::tests::{pair, request};
    use std::sync::Arc;

    const NOW: u64 = 1_000_000;
    const ADDR: &str = "a1b2c3d4e5f60718293a4b5c6d7e8f90";
    const OTHER: &str = "0f0e0d0c0b0a09080706050403020100";

    /// Planted values that must never be in an answer, one or more per entry of "Never" in the design.
    const PLANTED: &[&str] = &[
        "SECRET",                                                   // message text and every field marked below
        "00112233445566778899aabbccddeeff00112233445566778899aabb", // keys
        ADDR, OTHER,                                                // full node addresses
        "92.43.75.", "203.0.113.", "2001:db8", "ipv6:x", ":4242",   // IP addresses, full or shortened, and ports
        "secret-host.example",                                      // host names
        "55.6761", "12.5683",                                       // position
    ];

    fn hidden() -> Value {
        json!("SECRET")
    }

    /// Adds a field marked SECRET for every name that must not leave.
    fn plant(mut item: Value) -> Value {
        for key in [
            "lat", "lon", "precision", "km", "site_h", "site_gain", "site_tx", "owner", "postbox", "bridge", "caps", "path_id", "packets_to", "temp_c", "uptime_s", "why", "reach",
            "own", "from_link", "skipped_trunks", "req", "ep", "found", "gateway", "target", "from", "text", "key", "destinations", "page", "trail", "blocked", "radioTime", "brand_new_field",
        ] {
            if item.get(key).is_none() {
                item[key] = match key {
                    "lat" => json!("55.6761"),
                    "lon" => json!(12.5683),
                    "key" => json!("00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"),
                    _ => hidden(),
                };
            }
        }
        item
    }

    fn address_text() -> String {
        format!("{ADDR} at 92.43.75.201:4242 and 92.43.75.x and [2001:db8::7]:4242\u{7}\n")
    }

    #[derive(Clone)]
    struct Planted {
        nodes: Vec<Value>,
        journeys: Vec<Value>,
        events: Vec<String>,
    }

    fn node(addr: &str, name: &str, last_seen: u64) -> Value {
        plant(json!({
            "addr": addr, "name": name, "role": "repeater", "mobile": false, "mail_class": 1, "hears_repeater": null, "first_seen": 1, "last_seen": last_seen, "announces": 3,
            "last_hops": 2, "min_hops": 255, "via": "tcp out secret-host.example:4242", "via_backbone": true, "snr": -4, "battery_mv": 4000, "ext_power": "SECRET",
        }))
    }

    fn event(kind: &str, seq: u64) -> String {
        let mut e = plant(json!({
            "seq": seq, "wall": NOW * 1000, "t": 5, "kind": kind, "ptype": "Data", "hops": 1, "dest": ADDR, "path": ["12ab"], "region": 0, "size": 40, "pid": "00000000000000aa",
            "flood": false, "channel": "SECRET", "snr": 5, "link": "tcp out 92.43.75.201:4242", "links": ["serial COM6", "wifi-modem secret-host.example:4242", "udp 203.0.113.5:4242"],
            "outcome": address_text(), "action": "SECRET action", "op": "lookup found", "recipient": OTHER, "waiting": 2, "after_ms": 30,
        }));
        if kind == "tx" {
            e["link"] = Value::Null;
        }
        e.to_string()
    }

    impl FeedSource for Planted {
        fn telemetry(&self) -> Value {
            json!({"nodes": self.nodes, "journeys": self.journeys})
        }
        fn snapshot(&self) -> Value {
            json!({"dht": {"table": [{"id": ADDR, "ep": "92.43.75.201:4242"}]}})
        }
        fn events(&self, _: &str, _: u64, kinds: &[&str], _: usize, _: usize) -> crate::debug::EventPage {
            // Every kind is handed over, so the allow list itself is what is tested.
            assert!(!kinds.contains(&"admin"));
            crate::debug::EventPage { session: "77".into(), next: 99, total: self.events.len(), matched: self.events.len(), skipped: 0, lines: self.events.clone() }
        }
        fn gateways(&self) -> Value {
            Value::Null
        }
        fn uptime_s(&self) -> u64 {
            1
        }
        fn version(&self) -> String {
            "0".into()
        }
    }

    fn planted() -> Planted {
        let journey = json!({
            "id": "00000000000000aa", "dest": ADDR, "first": NOW * 1000 - 5000, "last": NOW * 1000, "done": null,
            "steps": [plant(json!({"t": NOW * 1000, "what": "received", "link": "tcp in 203.0.113.9:4242, trunk COM7", "hops": 1, "path": ["12ab", "SECRET"], "note": address_text()}))],
        });
        Planted {
            nodes: vec![node(ADDR, "Anna's phone", NOW - 10), node(OTHER, &address_text(), NOW - 100_000)],
            journeys: vec![plant(journey)],
            events: ["rx", "tx", "outcome", "router", "mail", "dht", "send", "ack", "remote", "admin", "log", "modem", "meshcore", "brand_new_kind"]
                .iter().enumerate().map(|(i, k)| event(k, i as u64 + 1)).collect(),
        }
    }

    struct Rig {
        service: Arc<Service>,
        dir: std::path::PathBuf,
        id: String,
        token: String,
    }

    fn rig(name: &str, source: Planted) -> Rig {
        let dir = std::env::temp_dir().join(format!("maarse-hubread-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let service = Arc::new(Service::new(&dir, Box::new(source), Box::new(Double::default()), [3u8; 32], ADDRESS, Some("127.0.0.1:0".parse().unwrap()), None));
        let (id, token) = pair(&service, NOW);
        Rig { service, dir, id, token }
    }

    impl Rig {
        fn send(&self, token: &str, body: &Value, now: u64) -> Response {
            self.service.handle(&request("POST", "/hub/v1/read", token, body), "203.0.113.9", now)
        }
        fn read(&self, table: &str, args: Value, now: u64) -> Response {
            self.send(&self.token, &json!({"v": 1, "table": table, "nonce": "abcdef0123456789", "args": args}), now)
        }
        /// The payload of an accepted read, with its text as signed.
        fn ok(&self, table: &str, args: Value) -> (Value, String) {
            let answer = self.read(table, args, NOW);
            assert_eq!(answer.status, 200, "{}", answer.body);
            let text = answer.body["payload"].as_str().unwrap().to_string();
            (serde_json::from_str(&text).unwrap(), text)
        }
    }

    fn leaks(text: &str) -> Vec<&'static str> {
        PLANTED.iter().copied().filter(|p| text.contains(p)).collect()
    }

    fn keys(v: &Value) -> Vec<&str> {
        let mut k: Vec<&str> = v.as_object().unwrap().keys().map(String::as_str).collect();
        k.sort_unstable();
        k
    }

    fn sorted<'a>(list: &[&'a str]) -> Vec<&'a str> {
        let mut l = list.to_vec();
        l.sort_unstable();
        l
    }

    const ENVELOPE: [&str; 10] = ["v", "kind", "table", "credential", "nonce", "time", "total", "matched", "truncated", "items"];

    #[test]
    fn the_scan_finds_a_planted_leak() {
        // Negative control: the source holds every planted value, so the scan must find them there.
        let p = planted();
        let raw = format!("{}{}{}", p.telemetry(), p.events.join(""), "ipv6:x");
        assert_eq!(leaks(&raw).len(), PLANTED.len(), "{:?}", leaks(&raw));
    }

    #[test]
    fn nodes_hold_only_the_listed_fields() {
        let rig = rig("nodes", planted());
        let (payload, text) = rig.ok("nodes", json!({"within": 0}));
        assert_eq!(leaks(&text), Vec::<&str>::new(), "{text}");
        assert_eq!(keys(&payload), sorted(&ENVELOPE));
        for item in payload["items"].as_array().unwrap() {
            assert_eq!(keys(item), sorted(&["id", "name", "role", "mobile", "postOffice", "hearsRepeater", "firstSeen", "lastSeen", "announces", "lastHops", "minHops", "via", "snr", "batteryMv", "extPower"]));
        }
        let first = &payload["items"][0];
        assert_eq!((first["id"].as_str(), first["name"].as_str(), first["via"].as_str()), (Some("a1b2c3d4"), Some("Anna's phone"), Some("backbone")));
        assert_eq!((&first["minHops"], &first["extPower"], &first["postOffice"]), (&Value::Null, &Value::Null, &json!(true)));
        assert!(!payload["items"][1]["name"].as_str().unwrap().chars().any(char::is_control));
        assert_eq!((payload["total"].as_u64(), payload["matched"].as_u64()), (Some(2), Some(2)));
        // The default is one day.
        assert_eq!(rig.ok("nodes", json!({})).0["matched"], 1);
        assert_eq!(rig.ok("nodes", json!({"within": 0, "limit": 1})).0["items"].as_array().unwrap().len(), 1);
    }

    #[test]
    fn the_real_records_of_this_program_fill_the_listed_fields() {
        // What `LiveSource` reads: the telemetry document and the traffic ring, not a hand-written copy of them.
        let mut tele = crate::telemetry::Telemetry::new();
        tele.nodes.insert(
            ADDR.into(),
            crate::telemetry::NodeInfo { name: "Real".into(), role: Some("repeater".into()), last_seen: NOW, mail_class: 1, via_backbone: false, last_hops: 2, ..Default::default() },
        );
        let step = crate::telemetry::Step { t: NOW * 1000, what: "received".into(), link: "serial COM6, tcp in 203.0.113.9:4242".into(), hops: 1, path: vec!["12ab".into()], note: "waited".into() };
        tele.journey_step(7, &maarse_core::Address([0xa1; 16]), step, false);
        let doc = tele.json(None);
        let node = allow("nodes", &node_item(&doc["nodes"][0])).unwrap();
        assert_eq!((node["id"].as_str(), node["name"].as_str(), node["via"].as_str(), node["postOffice"].as_bool(), node["lastSeen"].as_u64()), (Some("a1b2c3d4"), Some("Real"), Some("radio"), Some(true), Some(NOW)));
        let journey = allow("journeys", &journey_item(&doc["journeys"][0], &Connected::read(&Value::Null))).unwrap();
        assert_eq!((journey["id"].as_str(), journey["to"].as_str()), (Some("0000000000000007"), Some("a1a1a1a1")));
        assert_eq!(journey["steps"][0]["links"], json!([{"kind": "radio", "name": "serial COM6", "peerTag": null}, {"kind": "backbone", "name": null, "peerTag": null}]));

        let marker = format!("{:016x}", std::process::id() as u64 + 0x5eed);
        let mut fields = crate::debug::packet_fields(&[0u8; 0]);
        fields["pid"] = marker.clone().into();
        fields["link"] = "serial COM6".into();
        crate::debug::push("rx", fields);
        let source = feed::LiveSource { dir: std::env::temp_dir() };
        let page = source.events("", 0, &KINDS, 300, FIRST_EVENTS);
        let line = page.lines.iter().find(|l| l.contains(&marker)).expect("the pushed event is read back");
        let event = allow("events", &event_item(serde_json::from_str(line).unwrap(), &Connected::read(&Value::Null))).unwrap();
        assert_eq!((event["kind"].as_str(), event["link"]["name"].as_str()), (Some("rx"), Some("serial COM6")));
        assert!(event["seq"].is_u64() && event["wall"].is_u64() && !page.session.is_empty());
    }

    #[test]
    fn a_search_cannot_test_for_what_is_not_sent() {
        let rig = rig("search", planted());
        for q in [ADDR, OTHER, "92.43.75.201", "92.43.75", "55.6761", "secret-host", "SECRET"] {
            assert_eq!(rig.ok("nodes", json!({"within": 0, "q": q})).0["matched"], 0, "{q}");
        }
        // Control: the search does find what is sent, case ignored.
        for q in ["anna", "A1B2C3D4", "REPEATER"] {
            assert!(rig.ok("nodes", json!({"within": 0, "q": q})).0["matched"].as_u64().unwrap() >= 1, "{q}");
        }
    }

    #[test]
    fn journeys_hold_only_the_listed_fields() {
        let rig = rig("journeys", planted());
        let (payload, text) = rig.ok("journeys", json!({}));
        assert_eq!(leaks(&text), Vec::<&str>::new(), "{text}");
        assert_eq!(keys(&payload), sorted(&ENVELOPE));
        let journey = &payload["items"][0];
        assert_eq!(keys(journey), sorted(&["id", "to", "first", "last", "done", "steps"]));
        let step = &journey["steps"][0];
        assert_eq!(keys(step), sorted(&["t", "what", "hops", "path", "note", "links"]));
        assert_eq!(step["path"], json!(["12ab", null]));
        assert_eq!(step["links"], json!([{"kind": "backbone", "name": null, "peerTag": null}, {"kind": "trunk", "name": "trunk COM7", "peerTag": null}]));
        assert_eq!(rig.ok("journeys", json!({"open": true})).0["matched"], 1);
    }

    #[test]
    fn events_hold_only_the_listed_kinds_and_fields() {
        let rig = rig("events", planted());
        let (payload, text) = rig.ok("events", json!({}));
        assert_eq!(leaks(&text), Vec::<&str>::new(), "{text}");
        assert_eq!(keys(&payload), sorted(&[&ENVELOPE[..], &["session", "next", "skipped"]].concat()));
        let items = payload["items"].as_array().unwrap();
        let kinds: Vec<&str> = items.iter().map(|e| e["kind"].as_str().unwrap()).collect();
        assert_eq!(kinds, KINDS, "every other kind stays");
        let radio = ["ptype", "hops", "dest", "path", "region", "size", "pid", "flood", "channel"];
        let lists: [Vec<&str>; 6] = [
            [&radio[..], &["snr", "link"]].concat(),
            [&radio[..], &["links"]].concat(),
            vec!["ptype", "pid", "outcome"],
            vec!["action", "ptype", "pid", "dest", "hops", "size", "link"],
            vec!["op", "recipient", "waiting"],
            vec!["op", "after_ms"],
        ];
        for (item, list) in items.iter().zip(&lists) {
            assert_eq!(keys(item), sorted(&[&["seq", "wall", "kind"][..], list].concat()), "{item}");
        }
        let tag = feed::peer_tag(&<[u8; 16]>::try_from(super::super::from_hex(ADDR).unwrap()).unwrap());
        assert_eq!(items[0]["link"], json!({"kind": "backbone", "name": null, "peerTag": tag}));
        assert_eq!(
            items[1]["links"],
            json!([{"kind": "radio", "name": "serial COM6", "peerTag": null}, {"kind": "radio", "name": "wifi-modem", "peerTag": null}, {"kind": "backbone", "name": null, "peerTag": null}])
        );
        assert_eq!(items[3]["action"], "other");
        assert_eq!((items[0]["dest"].as_str(), items[4]["recipient"].as_str()), (Some("a1b2c3d4"), Some("0f0e0d0c")));
        // The hub runs the same function over what it got: it changes nothing.
        for item in items {
            assert_eq!(allow("events", item).as_ref(), Some(item));
        }
        for table in ["nodes", "journeys"] {
            for item in rig.ok(table, json!({})).0["items"].as_array().unwrap() {
                assert_eq!(allow(table, item).as_ref(), Some(item));
            }
        }
    }

    #[test]
    fn refusals_come_in_the_given_order() {
        let rig = rig("refusals", planted());
        let code = |a: Response| (a.status, a.body["code"].as_str().unwrap_or("ok").to_string());
        let want = |status: u16, c: &str| (status, c.to_string());
        let good = json!({"v": 1, "table": "nodes", "nonce": "abcdef0123456789", "args": {}});
        assert_eq!(code(rig.send(&rig.token, &good, NOW)), want(200, "ok"), "control");
        // Credential first, even with everything else wrong.
        assert_eq!(code(rig.send("", &json!({}), NOW)), want(401, "bad_credential"));
        rig.service.hubs.set_ceiling(&rig.id, Ceiling::None, None, NOW).unwrap();
        assert_eq!(code(rig.send(&rig.token, &json!({}), NOW)), want(403, "ceiling"), "a lowered ceiling stops the next read");
        rig.service.hubs.set_ceiling(&rig.id, Ceiling::Read, None, NOW).unwrap();
        for bad in [json!("x"), json!({"v": 2, "table": "?", "nonce": "abcdef0123456789"}), json!({"v": 1, "table": "?", "nonce": "short"}), json!({"v": 1, "table": "nodes", "nonce": "abcdef 0123456"})] {
            assert_eq!(code(rig.send(&rig.token, &bad, NOW + 100)), want(400, "bad_request"), "{bad}");
        }
        assert_eq!(code(rig.send(&rig.token, &json!({"pad": "x".repeat(5000)}), NOW + 100)), want(413, "too_large"));
        assert_eq!(code(rig.read("trail", json!({"nope": 1}), NOW + 100)), want(400, "unknown_table"));
        for (table, args) in [
            ("nodes", json!({"within": 7200})), ("nodes", json!({"limit": 0})), ("nodes", json!({"limit": 1001})), ("nodes", json!({"limit": "5"})),
            ("nodes", json!({"q": "x".repeat(41)})), ("nodes", json!({"open": true})), ("nodes", json!([])), ("journeys", json!({"within": 0})),
            ("journeys", json!({"open": 1})), ("journeys", json!({"limit": 201})), ("events", json!({"since": -1})), ("events", json!({"limit": 301})), ("events", json!({"session": 5})),
        ] {
            assert_eq!(code(rig.read(table, args.clone(), NOW + 200)), want(400, "bad_args"), "{table} {args}");
        }
        rig.service.hubs.revoke(&rig.id, NOW + 300).unwrap();
        assert_eq!(code(rig.send(&rig.token, &good, NOW + 300)), want(401, "revoked"));
    }

    #[test]
    fn the_rate_limit_is_per_minute_and_two_at_once() {
        let rig = rig("rate", planted());
        for n in 0..PER_MINUTE {
            assert_eq!(rig.read("nodes", json!({}), NOW).status, 200, "read {n}");
        }
        let refused = rig.read("nodes", json!({}), NOW + 59);
        assert_eq!((refused.status, refused.body["code"].as_str()), (429, Some("rate")));
        assert_eq!(rig.read("nodes", json!({}), NOW + 60).status, 200, "a minute later");
        let one = rig.service.reads.take(&rig.id, NOW + 500);
        let two = rig.service.reads.take(&rig.id, NOW + 500);
        assert!(one.is_some() && two.is_some());
        assert_eq!(rig.read("nodes", json!({}), NOW + 500).status, 429, "two are already running");
        assert!(rig.service.reads.take("another", NOW + 500).is_some(), "per credential");
        drop(one);
        assert_eq!(rig.read("nodes", json!({}), NOW + 500).status, 200);
    }

    #[test]
    fn fifty_reads_in_an_hour_are_one_audit_entry() {
        let rig = rig("audit", planted());
        let entries = || std::fs::read_to_string(rig.dir.join(audit::FILE)).unwrap().matches("remote.read").count();
        for n in 0..50 {
            assert_eq!(rig.read("nodes", json!({}), NOW + n * 2).status, 200);
        }
        assert_eq!(entries(), 1);
        rig.read("events", json!({}), NOW + 200);
        assert_eq!(entries(), 2, "per table");
        rig.read("nodes", json!({}), NOW + 3600);
        assert_eq!(entries(), 3, "and again after an hour");
    }

    #[test]
    fn a_big_answer_is_cut_to_size_from_the_old_end() {
        let mut source = planted();
        source.nodes = (0..20_000u64).map(|n| node(&format!("{n:08x}{:024x}", 0), &"\u{e5}".repeat(32), NOW - n)).collect();
        source.journeys = (0..200u64).map(|n| json!({
            "id": format!("{n:016x}"), "dest": ADDR, "first": NOW * 1000 - n, "last": NOW * 1000 - n, "done": null,
            "steps": vec![json!({"t": 1, "what": "received", "link": "serial COM6", "hops": 1, "path": ["12ab"], "note": "n".repeat(120)}); 40],
        })).collect();
        let rig = rig("big", source);
        let started = std::time::Instant::now();
        let (payload, text) = rig.ok("nodes", json!({"within": 0, "limit": 1000}));
        let took = started.elapsed();
        assert!(text.len() <= MAX_PAYLOAD, "{}", text.len());
        assert_eq!((payload["total"].as_u64(), payload["matched"].as_u64()), (Some(20_000), Some(20_000)));
        // The target of 1 s is for a release build; a debug build is several times slower.
        assert!(took.as_secs() < if cfg!(debug_assertions) { 15 } else { 1 }, "{took:?}");
        println!("20 000 nodes: {took:?}, {} bytes", text.len());
        let (payload, text) = rig.ok("journeys", json!({"limit": 200}));
        let items = payload["items"].as_array().unwrap();
        assert!(text.len() <= MAX_PAYLOAD && payload["truncated"] == true && !items.is_empty() && items.len() < 200);
        assert_eq!(items[0]["id"], "0000000000000000", "the newest stay");
    }

    #[test]
    fn dropped_events_are_the_oldest_and_are_counted() {
        let items: Vec<Value> = (0..3000).map(|n| json!({"seq": n, "pad": "x".repeat(300)})).collect();
        let found = Found { total: 3000, matched: 3000, items, events: Some(("s".into(), 3000, 5)) };
        let out = payload(found, "events", "c", "n", NOW);
        let kept = out["items"].as_array().unwrap();
        assert!(out.to_string().len() <= MAX_PAYLOAD && out["truncated"] == true);
        assert_eq!(kept.last().unwrap()["seq"], 2999);
        assert_eq!(out["skipped"].as_u64(), Some(5 + 3000 - kept.len() as u64));
    }

    /// F4: a text made to be slow costs nothing; ordinary ones are cleaned as before.
    #[test]
    fn f4_a_hostile_text_from_another_backbone_is_not_worked_on() {
        let hostile = Value::String("[(ip)]:".repeat(300_000));
        let started = std::time::Instant::now();
        assert_eq!(clean(&hostile, 48), Value::Null);
        assert!(started.elapsed() < std::time::Duration::from_secs(2), "{:?}", started.elapsed());
        assert_eq!(drop_short_addresses(&"[(ip)]:12".repeat(3)), "(ip)".repeat(3));
        assert_eq!(clean(&Value::String("peer [ipv6:x]:4242 up".into()), 48), Value::String("peer (ip) up".into()));
        assert_eq!(clean(&Value::String("n".repeat(1_024)), 48).as_str().map(str::len), Some(48));
    }
}
