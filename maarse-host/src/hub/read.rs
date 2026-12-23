//! On-demand reads, the hub side (`POST /api/connected/read`; format in `docs/reference/hub-feed.md`): a person opens
//! a page, this hub asks that backbone (`POST /hub/v1/read`, [`crate::hubs::read`]) and passes the answer on.
//!
//! * The person's rights **on that backbone** are asked before every use, also before a kept answer is given.
//! * An answer counts only when the key pinned at pairing signed it and it repeats the table, credential and nonce
//!   asked for. Every item then goes through the same allow list as on the backbone ([`allow`]).
//! * **Nothing of a read is written to disk.** Answers are kept in memory for a short while so that several people
//!   give one request, and are dropped when nobody reads them, on disconnect and when the backbone says no.

use super::client::{self, Target};
use super::{Hub, State, open_envelope, state_of};
use crate::access::rows::{Level, Row};
use crate::access::store::LOCAL;
use crate::access::{Caller, Kind};
use crate::hubs::read::{Query, READ_DOMAIN, allow, query};
use crate::hubs::random_hex;
use serde_json::{Value, json};
use std::collections::{HashMap, VecDeque};
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::time::{Duration, Instant};

const CONNECT: Duration = Duration::from_secs(4);
const ANSWER: Duration = Duration::from_secs(10);
/// The longest a person waits for somebody else's request.
const WAIT: Duration = Duration::from_secs(14);
const MAX_WAITING: u32 = 4;
const MAX_KEPT: usize = 8;
const RING: usize = 1000;
/// Dropped after this long without a reader.
const UNREAD_SECS: u64 = 600;
/// With nothing to continue from, a person gets at most this many events.
const FIRST_EVENTS: usize = 200;
const MAX_EVENTS: usize = 300;

/// How long a kept answer is given without asking again.
fn fresh_secs(table: &str) -> u64 {
    match table {
        "nodes" => 30,
        "journeys" => 10,
        _ => 3,
    }
}

/// Why a read of a backbone failed: a code and a message.
#[derive(Clone)]
struct Failed {
    code: String,
    message: String,
}

/// A `Failed` with this code and message.
fn failed(code: &str, message: impl Into<String>) -> Failed {
    Failed { code: code.into(), message: message.into() }
}

/// One accepted answer of a backbone, already through the allow list.
struct Reply {
    total: u64,
    matched: u64,
    truncated: bool,
    items: Vec<Value>,
    session: String,
    next: u64,
    skipped: u64,
}

/// A kept answer to `nodes` or `journeys`.
struct Kept {
    key: String,
    table: &'static str,
    reply: Reply,
    fetched: u64,
    used: u64,
    /// The request that brought it (see [`Shelf::flights`]).
    flight: u64,
}

/// The events of one backbone, shared by everybody who watches.
struct Ring {
    session: String,
    items: VecDeque<Value>,
    /// Events that were not sent: after which number, and how many.
    holes: Vec<(u64, u64)>,
    /// Nothing is known about numbers up to this one.
    floor: u64,
    next: u64,
    total: u64,
    truncated: bool,
    fetched: u64,
    used: u64,
    flight: u64,
}

/// An event's number in the backbone's ring; 0 if it has none.
fn seq(event: &Value) -> u64 {
    event["seq"].as_u64().unwrap_or(0)
}

impl Ring {
    /// A new ring from an answer to `asked` (session and number).
    fn new(asked_session: &str, asked: u64, reply: Reply) -> Ring {
        let floor = match reply.items.first() {
            _ if reply.session == asked_session && asked > 0 => asked,
            Some(first) => seq(first).saturating_sub(1),
            None => reply.next,
        };
        let mut ring = Ring { session: reply.session.clone(), items: VecDeque::new(), holes: Vec::new(), floor, next: floor, total: 0, truncated: false, fetched: 0, used: 0, flight: 0 };
        ring.add(reply);
        ring
    }

    /// Adds the events after those already held, notes what was not sent and keeps at most `RING` events.
    fn add(&mut self, reply: Reply) {
        if reply.skipped > 0 {
            self.holes.push((self.next, reply.skipped));
        }
        let have = self.next;
        self.items.extend(reply.items.into_iter().filter(|e| seq(e) > have));
        self.next = self.next.max(reply.next);
        self.total = reply.total;
        self.truncated = reply.truncated;
        while self.items.len() > RING {
            if let Some(old) = self.items.pop_front() {
                self.floor = seq(&old);
            }
        }
        let floor = self.floor;
        self.holes.retain(|(after, _)| *after >= floor);
    }

    /// What a person who has everything up to `since` of `session` gets.
    fn serve(&self, session: &str, since: u64, limit: usize) -> Reply {
        let since = if session == self.session { since } else { 0 };
        let newer = self.items.iter().filter(|e| seq(e) > since).count();
        let limit = if since == 0 { limit.min(FIRST_EVENTS) } else { limit };
        let items: Vec<Value> = self.items.iter().skip(self.items.len() - newer.min(limit)).cloned().collect();
        let skipped = if since == 0 {
            0
        } else {
            // The counts of what was not sent come from the other backbone: they may be anything.
            self.holes.iter().filter(|(after, _)| *after >= since).fold((newer - items.len()) as u64, |sum, (_, n)| sum.saturating_add(*n)).saturating_add(self.floor.saturating_sub(since))
        };
        Reply { total: self.total, matched: skipped.saturating_add(items.len() as u64), truncated: self.truncated, items, session: self.session.clone(), next: self.next, skipped }
    }
}

/// What is kept of one backbone, and whose turn it is to ask it.
#[derive(Default)]
struct Shelf {
    kept: Vec<Kept>,
    ring: Option<Ring>,
    busy: bool,
    waiting: u32,
    /// Requests finished.
    flights: u64,
    /// The last one that failed: its number, what it asked, and why.
    failure: Option<(u64, String, Failed)>,
}

type Slot = Arc<(Mutex<Shelf>, Condvar)>;

/// The kept answers, in memory only.
#[derive(Default)]
pub struct Reads(Mutex<HashMap<String, Slot>>);

/// Locks the mutex, also when a panicking thread has poisoned it.
fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|e| e.into_inner())
}

impl Reads {
    /// The shelf of one backbone, made if there is none.
    fn slot(&self, id: &str) -> Slot {
        lock(&self.0).entry(id.to_string()).or_default().clone()
    }

    /// Drops everything kept of one backbone. A request that is under way stores into the dropped shelf.
    pub(super) fn forget(&self, id: &str) {
        lock(&self.0).remove(id);
    }

    /// Drops what nobody has read for [`UNREAD_SECS`].
    pub(super) fn sweep(&self, now: u64) {
        lock(&self.0).retain(|_, slot| {
            let mut shelf = lock(&slot.0);
            shelf.kept.retain(|k| now.saturating_sub(k.used) < UNREAD_SECS);
            if shelf.ring.as_ref().is_some_and(|r| now.saturating_sub(r.used) >= UNREAD_SECS) {
                shelf.ring = None;
            }
            shelf.busy || shelf.waiting > 0 || !shelf.kept.is_empty() || shelf.ring.is_some()
        });
    }

    #[cfg(test)]
    pub(super) fn held(&self, id: &str) -> usize {
        lock(&self.0).get(id).map_or(0, |slot| {
            let shelf = lock(&slot.0);
            shelf.kept.len() + usize::from(shelf.ring.is_some())
        })
    }
}

/// What a person asks for, as it is sent to the backbone and as it is kept.
struct Ask {
    table: &'static str,
    args: Value,
    /// Nodes and journeys: one kept answer per arguments. Events: one ring.
    key: String,
    since: (String, u64),
    limit: usize,
}

/// The request in the form it is sent and kept; `None` if the table or an argument is not allowed.
fn ask(table: &str, args: &Value) -> Option<Ask> {
    let (table, args, since, limit) = match query(table, args)? {
        Query::Nodes { within, q, limit } => ("nodes", json!({"within": within, "q": q, "limit": limit}), (String::new(), 0), limit),
        Query::Journeys { within, open, limit } => ("journeys", json!({"within": within, "open": open, "limit": limit}), (String::new(), 0), limit),
        Query::Events { session, since, limit } => ("events", json!({}), (session, since), limit),
    };
    let key = format!("{table} {args}");
    Some(Ask { table, args, key, since, limit })
}

/// The JSON answer for a person: the items, their age and, when `problem` is given, that they are stale.
fn answer_of(id: &str, table: &str, reply: &Reply, fetched: u64, now: u64, problem: Option<&Failed>) -> Value {
    let mut out = json!({
        "ok": true, "id": id, "table": table, "fetched": fetched, "ageS": now.saturating_sub(fetched), "stale": problem.is_some(),
        "problem": problem.map(|f| json!({"code": f.code, "message": f.message})),
        "total": reply.total, "matched": reply.matched, "truncated": reply.truncated, "items": reply.items,
    });
    if table == "events" {
        out["session"] = json!(reply.session);
        out["next"] = json!(reply.next);
        out["skipped"] = json!(reply.skipped);
    }
    out
}

/// The JSON answer when nothing can be shown.
fn no_answer(id: &str, table: &str, failure: &Failed) -> Value {
    json!({"ok": false, "id": id, "table": table, "code": failure.code, "message": failure.message})
}

/// The kept answer for `ask`, when there is one that `good` accepts (fetched at, request number).
fn kept(shelf: &mut Shelf, id: &str, ask: &Ask, now: u64, problem: Option<&Failed>, good: &dyn Fn(u64, u64) -> bool) -> Option<Value> {
    if ask.table == "events" {
        let ring = shelf.ring.as_mut().filter(|r| good(r.fetched, r.flight))?;
        ring.used = now;
        Some(answer_of(id, ask.table, &ring.serve(&ask.since.0, ask.since.1, ask.limit), ring.fetched, now, problem))
    } else {
        let kept = shelf.kept.iter_mut().find(|k| k.key == ask.key && good(k.fetched, k.flight))?;
        kept.used = now;
        Some(answer_of(id, kept.table, &kept.reply, kept.fetched, now, problem))
    }
}

/// Checks a signed answer against what was asked, and passes every item through the allow list.
fn accept(envelope: &Value, key: &str, credential: &str, table: &str, nonce: &str, limit: usize) -> Result<Reply, Failed> {
    let payload = open_envelope(READ_DOMAIN, envelope, key).map_err(|m| failed("signature", m))?;
    let wanted = [("kind", "maarse-hub-read"), ("table", table), ("credential", credential), ("nonce", nonce)];
    let (Some(total), Some(matched), Some(items)) = (payload["total"].as_u64(), payload["matched"].as_u64(), payload["items"].as_array()) else {
        return Err(failed("bad_answer", "The backbone's answer was incomplete."));
    };
    if payload["v"].as_u64() != Some(1) || wanted.iter().any(|(field, value)| payload[*field].as_str() != Some(value)) {
        return Err(failed("bad_answer", "The backbone's answer does not belong to this request."));
    }
    let limit = if table == "events" { MAX_EVENTS } else { limit };
    let items = items.iter().filter(|i| i.is_object()).filter_map(|i| allow(table, i)).take(limit).collect();
    let session = payload["session"].as_str().filter(|s| s.len() <= 32 && s.bytes().all(|b| b.is_ascii_alphanumeric())).unwrap_or("");
    let number = |field: &str| payload[field].as_u64().unwrap_or(0);
    Ok(Reply { total, matched, truncated: payload["truncated"] == true, items, session: session.to_string(), next: number("next"), skipped: number("skipped") })
}

/// What a read needs to know about a connected backbone.
struct Peer {
    name: String,
    state: State,
    problem: Option<Failed>,
    key: String,
    credential: String,
}

/// The current state, key and credential of a connected backbone; `None` if it is not connected.
fn peer(hub: &Hub, id: &str, now: u64) -> Option<Peer> {
    let inner = hub.lock();
    let conn = inner.saved.backbones.iter().find(|c| c.id == id)?;
    let live = inner.live.get(id)?;
    Some(Peer {
        name: conn.name.clone(), state: state_of(now, live.last_ok, live.problem.as_ref()), problem: live.problem.as_ref().map(|p| failed(&p.code, p.message.clone())),
        key: conn.key.clone(), credential: conn.credential.clone(),
    })
}

/// Why nothing is shown of a backbone in this state (and nothing old either).
fn closed(peer: &Peer) -> Option<Failed> {
    let name = &peer.name;
    let message = match peer.state {
        State::Revoked => format!("{name} has stopped letting this hub see it."),
        State::Paused => format!("{name} allows no reading at the moment."),
        State::TooOld => format!("{name} runs an older version. Update it first."),
        State::Connecting => format!("Waiting for the first numbers from {name}."),
        State::Ok | State::Slow | State::NotReached => return None,
    };
    Some(failed(peer.state.id(), message))
}

/// One request to the backbone.
fn fetch(hub: &Hub, id: &str, peer: &Peer, table: &str, args: &Value, limit: usize) -> Result<Reply, Failed> {
    let Some((target, token)): Option<(Target, String)> = hub.target(id) else { return Err(failed("certificate", "The stored credential could not be read.")) };
    let nonce = random_hex(16);
    let body = json!({"v": 1, "table": table, "nonce": nonce, "args": args}).to_string();
    let (status, answer) = client::request_within(&target, "POST", "/hub/v1/read", Some(&token), Some(&body), CONNECT, ANSWER).map_err(|e| failed(e.code, e.message))?;
    match (status, answer["code"].as_str().unwrap_or("")) {
        (200, _) => accept(&answer, &peer.key, &peer.credential, table, &nonce, limit),
        (401, _) => Err(failed("revoked", format!("{} has stopped letting this hub see it.", peer.name))),
        (403, "ceiling") => Err(failed("paused", format!("{} allows no reading at the moment.", peer.name))),
        (429, _) => Err(failed("throttled", "The backbone asks this hub to slow down.")),
        _ => Err(failed("bad_answer", super::short_message(answer["message"].as_str().unwrap_or("The backbone gave an unexpected answer.")))),
    }
}

/// The answer for one person who may see this table of this backbone.
fn read(hub: &Hub, id: &str, ask: Ask, now: u64) -> Value {
    let Some(peer) = peer(hub, id, now) else { return no_answer(id, ask.table, &failed("no_backbone", "No such backbone.")) };
    if let Some(why) = closed(&peer) {
        hub.reads.forget(id);
        return no_answer(id, ask.table, &why);
    }
    let slot = hub.reads.slot(id);
    let (mutex, turn) = (&slot.0, &slot.1);
    let mut shelf = lock(mutex);
    if peer.state == State::NotReached {
        // The puller tries; a person's page does not.
        let why = peer.problem.clone().unwrap_or_else(|| failed("not_reached", format!("{} is not reached.", peer.name)));
        return kept(&mut shelf, id, &ask, now, Some(&why), &|_, _| true).unwrap_or_else(|| no_answer(id, ask.table, &why));
    }
    let arrived = shelf.flights;
    let started = Instant::now();
    let mut queued = false;
    let busy = || no_answer(id, ask.table, &failed("busy", format!("Many are asking {} at once. Try again in a moment.", peer.name)));
    let early = loop {
        let fresh = |fetched: u64, flight: u64| flight > arrived || now.saturating_sub(fetched) < fresh_secs(ask.table);
        if let Some(answer) = kept(&mut shelf, id, &ask, now, None, &fresh) {
            break Some(answer);
        }
        // The request this person waited for failed: its answer is theirs too.
        if let Some((_, _, why)) = shelf.failure.clone().filter(|(flight, key, _)| *flight > arrived && *key == ask.key) {
            break Some(kept(&mut shelf, id, &ask, now, Some(&why), &|_, _| true).unwrap_or_else(|| no_answer(id, ask.table, &why)));
        }
        if !shelf.busy {
            break None;
        }
        if !queued {
            if shelf.waiting >= MAX_WAITING {
                break Some(busy());
            }
            shelf.waiting += 1;
            queued = true;
        }
        let Some(left) = WAIT.checked_sub(started.elapsed()) else { break Some(busy()) };
        shelf = turn.wait_timeout(shelf, left).unwrap_or_else(|e| e.into_inner()).0;
    };
    if queued {
        shelf.waiting -= 1;
    }
    if let Some(answer) = early {
        return answer;
    }
    shelf.busy = true;
    // The events are asked for from where the ring ends; without one, from where this person is.
    let (args, asked) = match (ask.table, &shelf.ring) {
        ("events", ring) => {
            let (session, since) = ring.as_ref().map_or((ask.since.0.clone(), ask.since.1), |r| (r.session.clone(), r.next));
            (json!({"session": session, "since": since, "limit": MAX_EVENTS}), (session, since))
        }
        _ => (ask.args.clone(), (String::new(), 0)),
    };
    drop(shelf);
    let outcome = fetch(hub, id, &peer, ask.table, &args, ask.limit);
    let fetched = now + started.elapsed().as_secs();
    // The puller may have learnt in the meantime that the backbone says no.
    let after = self::peer(hub, id, fetched);
    let refused = match &outcome {
        Err(why) if matches!(why.code.as_str(), "revoked" | "paused") => {
            hub.retry_now(id);
            Some(why.clone())
        }
        _ => after.as_ref().and_then(closed),
    };
    let mut shelf = lock(mutex);
    shelf.busy = false;
    shelf.flights += 1;
    let flight = shelf.flights;
    let answer = match (refused, after, outcome) {
        (Some(why), _, _) => {
            // Not `Reads::forget` here: it takes the map's lock, which is never taken while a shelf is locked.
            shelf.kept.clear();
            shelf.ring = None;
            shelf.failure = Some((flight, ask.key.clone(), why.clone()));
            no_answer(id, ask.table, &why)
        }
        // Disconnected while the request was under way.
        (None, None, _) => no_answer(id, ask.table, &failed("no_backbone", "No such backbone.")),
        (None, _, Ok(reply)) => {
            if ask.table == "events" {
                match shelf.ring.as_mut().filter(|r| r.session == reply.session) {
                    Some(ring) if ring.session == asked.0 => ring.add(reply),
                    _ => shelf.ring = Some(Ring::new(&asked.0, asked.1, reply)),
                }
                if let Some(ring) = shelf.ring.as_mut() {
                    (ring.fetched, ring.used, ring.flight) = (fetched, now, flight);
                }
            } else {
                shelf.kept.retain(|k| k.key != ask.key);
                if shelf.kept.len() >= MAX_KEPT
                    && let Some(oldest) = (0..shelf.kept.len()).min_by_key(|i| shelf.kept[*i].fetched)
                {
                    shelf.kept.remove(oldest);
                }
                shelf.kept.push(Kept { key: ask.key.clone(), table: ask.table, reply, fetched, used: now, flight });
            }
            kept(&mut shelf, id, &ask, now, None, &|_, _| true).unwrap_or_else(|| no_answer(id, ask.table, &failed("bad_answer", "The answer was lost.")))
        }
        (None, _, Err(why)) => {
            shelf.failure = Some((flight, ask.key.clone(), why.clone()));
            kept(&mut shelf, id, &ask, now, Some(&why), &|_, _| true).unwrap_or_else(|| no_answer(id, ask.table, &why))
        }
    };
    drop(shelf);
    turn.notify_all();
    answer
}

/// An error answer with a message and a code.
fn error(status: u16, code: &str, message: &str) -> (u16, Value) {
    (status, json!({"error": message, "code": code}))
}

/// `POST /api/connected/read`, body `{"id", "table", "args"}`. The gate has checked `backbones` view on this server;
/// everything else is asked about the backbone in question.
pub fn route(hub: &Hub, caller: &Caller, body: &Value, now: u64) -> (u16, Value) {
    if caller.kind != Kind::Session {
        return error(403, "token_cannot", "An API token cannot do that.");
    }
    let id = body["id"].as_str().unwrap_or("");
    let table = body["table"].as_str().unwrap_or("");
    let row = match table {
        "nodes" => Row::Network,
        "journeys" | "events" => Row::Traffic,
        _ => return error(400, "unknown_table", "Unknown table."),
    };
    let levels = crate::access::levels_on_backbone(&hub.dir, caller, id);
    if id == LOCAL || levels.get(Row::Backbones) < Level::View || peer(hub, id, now).is_none() {
        return error(404, "no_backbone", "No such backbone.");
    }
    if levels.get(row) < Level::View {
        return error(403, "forbidden", "Your groups on that backbone do not allow this.");
    }
    match ask(table, &body["args"]) {
        Some(ask) => (200, read(hub, id, ask, now)),
        None => error(400, "bad_args", "An argument is unknown or out of range."),
    }
}

#[cfg(test)]
mod tests;
