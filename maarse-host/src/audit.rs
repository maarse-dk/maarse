//! The dashboard's audit log: an append-only JSON-lines file with a hash chain.
//!
//! * One line per entry in `<data>/audit.jsonl`. Every line carries `prev`, the SHA-256 (hex) of the
//!   previous line exactly as it is stored, so a changed, removed, inserted or reordered line breaks the
//!   chain from that point on.
//! * `<data>/audit.anchor.json` holds the chain anchor (the `prev` of the first kept line) and the last
//!   line's number and hash, so cutting lines off the end is noticed too. Someone who can rewrite both
//!   files can still forge a log: the proof is against the page and against accidents, not against a
//!   root user on the machine. Copy `head_hash` from the verify answer somewhere else to pin a state.
//! * Kept 1 year, at most 20 MB; the oldest lines are dropped first and the chain is re-anchored (the
//!   trim is itself an entry). Nothing in the dashboard deletes or rewrites this file: "Erase data" must
//!   leave [`PROTECTED_FILES`] alone.
//! * Written by the access layer (`access.rs`) for every request that changes something, every denied
//!   change and every edit of people, groups, cells and tokens, with the person, the place and the values
//!   before and after. Other code adds its own entries through [`record`].

use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

pub const FILE: &str = "audit.jsonl";
pub const ANCHOR_FILE: &str = "audit.anchor.json";
/// Files that "Erase data" and every cleanup job must never touch.
pub const PROTECTED_FILES: [&str; 2] = [FILE, ANCHOR_FILE];
pub const MAX_BYTES: u64 = 20 * 1024 * 1024;
pub const MAX_AGE_SECS: u64 = 365 * 24 * 3600;
/// The `prev` of the very first line ever written.
pub const GENESIS: &str = "0000000000000000000000000000000000000000000000000000000000000000";
/// A value larger than this (as JSON text) is cut in the log.
const MAX_VALUE: usize = 4096;
/// After a trim for size the file is brought down to this share of the cap, so trimming is not done per line.
const TRIM_TO_PERCENT: u64 = 90;
/// The same failure (who, from where, what) within this time is written once and then counted.
const FOLD_SECS: u64 = 15 * 60;
const TOKEN_USE: &str = "trail.token_use";
// The limit keeps a flood of wrong passwords from pushing the real history out of the size cap.

/// Failures `AuditLog::write_failure` writes one by one per day; the ones above this are only counted and
/// written as one summary at most once an hour.
pub const FAILURES_PER_DAY: u32 = 50;

/// The size and age limits of a log.
#[derive(Clone, Copy)]
pub struct Config {
    pub max_bytes: u64,
    pub max_age_secs: u64,
}

/// The limits [`MAX_BYTES`] and [`MAX_AGE_SECS`].
impl Default for Config {
    /// The limits of the dashboard's log.
    fn default() -> Self {
        Config { max_bytes: MAX_BYTES, max_age_secs: MAX_AGE_SECS }
    }
}

/// What the caller says about one event. `seq`, `ts` and `prev` are added by the log.
#[derive(Clone, Debug, Default)]
pub struct Entry {
    /// Account id (or `token:<id>`, or `system`).
    pub actor: String,
    /// `session`, `token`, `local` or `system`.
    pub via: String,
    /// The full address; lists show it shortened unless the reader may see personal data.
    pub ip: String,
    /// A short dotted word, for example `access.cell.set` or `request`.
    pub action: String,
    /// The permission row it concerns, when there is one.
    pub row: Option<String>,
    pub target: String,
    pub before: Value,
    pub after: Value,
    /// `ok`, `allowed`, `denied` or `failed`.
    pub outcome: String,
    pub note: String,
}

/// Where the chain ends and how the log is doing, behind the log's lock.
struct State {
    next_seq: u64,
    last_hash: String,
    size: u64,
    appends: u64,
    /// The last write failed: dangerous actions are refused until one succeeds again.
    broken: bool,
    failures: Failures,
}

/// What is known about failures that are counted instead of written.
#[derive(Default)]
struct Failures {
    /// Per kind of failure: the first one of the running window and how many followed it.
    folds: HashMap<String, (u64, u64, Entry)>,
    day_start: u64,
    written_today: u32,
    over: u64,
    over_reported: u64,
}

/// The audit log of one data folder.
pub struct AuditLog {
    path: PathBuf,
    anchor_path: PathBuf,
    cfg: Config,
    state: Mutex<State>,
}

/// SHA-256 as lower-case hex.
pub fn sha256_hex(bytes: &[u8]) -> String {
    Sha256::digest(bytes).iter().map(|b| format!("{b:02x}")).collect()
}

/// The system clock in Unix seconds; 0 if it is before the Unix epoch.
pub fn unix_now() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_secs())
}

/// The opened logs by data folder, shared by the whole process.
fn registry() -> &'static Mutex<HashMap<PathBuf, Arc<AuditLog>>> {
    static CELL: std::sync::OnceLock<Mutex<HashMap<PathBuf, Arc<AuditLog>>>> = std::sync::OnceLock::new();
    CELL.get_or_init(|| Mutex::new(HashMap::new()))
}

/// The log of this data folder (opened once, then shared).
pub fn log_for(data_dir: &Path) -> Arc<AuditLog> {
    let mut map = registry().lock().unwrap_or_else(|e| e.into_inner());
    map.entry(data_dir.to_path_buf()).or_insert_with(|| Arc::new(AuditLog::open(data_dir, Config::default()))).clone()
}

/// Adds an entry to the log of `data_dir`. Failure to write is printed, never hidden: the caller goes on.
pub fn record(data_dir: &Path, entry: Entry) {
    try_record(data_dir, entry);
}

/// The same, answering `false` when the entry could not be written.
pub fn try_record(data_dir: &Path, entry: Entry) -> bool {
    match log_for(data_dir).append(entry) {
        Ok(_) => true,
        Err(error) => {
            eprintln!("The audit log could not be written: {error}");
            false
        }
    }
}

/// Can the log be written right now? Asked before a dangerous action.
pub fn can_write(data_dir: &Path) -> bool {
    log_for(data_dir).can_write()
}

/// Shortens every address in a text (a log line, a JSON answer) for a reader who may not see personal data.
/// Loopback and "any" addresses say nothing about a person and stay.
pub fn redact_addresses(text: &str) -> String {
    use std::net::{IpAddr, SocketAddr};
    let part = |c: char| c.is_ascii_hexdigit() || c == '.' || c == ':';
    let word = |c: Option<char>| c.is_some_and(|c| c.is_alphanumeric() || c == '_');
    let short = |ip: IpAddr| {
        let ip = ip.to_canonical();
        (!ip.is_loopback() && !ip.is_unspecified()).then(|| crate::accounts::short_ip(ip))
    };
    let replace = |run: &str| -> Option<String> {
        if let Ok(ip) = run.parse::<IpAddr>() {
            return short(ip);
        }
        let port = run.parse::<SocketAddr>().ok()?;
        Some(format!("{}:{}", short(port.ip())?, port.port()))
    };
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(start) = rest.find(part) {
        let end = rest[start..].find(|c| !part(c)).map_or(rest.len(), |e| start + e);
        out.push_str(&rest[..start]);
        let run = &rest[start..end];
        // A label written straight before an address ("from:203.0.113.7", "bad:10.0.0.1") is not part of it:
        // keep the label and look at what follows its colon.
        if let Some(i) = run.find(':') {
            let tail = &run[i + 1..];
            let whole = replace(run).is_some();
            let glued = i == 0 && !tail.starts_with(':') && word(out.chars().next_back());
            if !whole && (glued || (!run[..i].contains('.') && tail.contains('.'))) {
                out.push_str(&run[..=i]);
                rest = &rest[start + i + 1..];
                continue;
            }
        }
        // Part of a longer word (a Rust path, an id) is not an address.
        let inside = word(out.chars().next_back()) || word(rest[end..].chars().next());
        let inner = run.trim_matches(['.', ':']);
        let found = (!inside).then(|| {
            replace(run).map(|r| (0, run.len(), r)).or_else(|| {
                let at = run.find(inner).unwrap_or(0);
                replace(inner).map(|r| (at, at + inner.len(), r))
            })
        }).flatten();
        match found {
            Some((a, b, r)) => {
                out.push_str(&run[..a]);
                out.push_str(&r);
                out.push_str(&run[b..]);
            }
            None => out.push_str(run),
        }
        rest = &rest[end..];
    }
    out.push_str(rest);
    out
}

/// A value as it is, or, when its JSON text is over [`MAX_VALUE`] bytes, a note with its start.
fn cut(value: Value) -> Value {
    let text = value.to_string();
    if text.len() <= MAX_VALUE {
        return value;
    }
    let mut end = MAX_VALUE;
    while !text.is_char_boundary(end) {
        end -= 1;
    }
    json!({"truncated": true, "bytes": text.len(), "start": &text[..end]})
}

/// The stored line of an entry: one JSON object without the newline.
fn line_of(seq: u64, ts: u64, prev: &str, entry: Entry) -> String {
    let value = json!({
        "seq": seq, "ts": ts, "prev": prev,
        "actor": entry.actor, "via": entry.via, "ip": entry.ip,
        "action": entry.action, "row": entry.row, "target": entry.target,
        "before": cut(entry.before), "after": cut(entry.after),
        "outcome": entry.outcome, "note": entry.note,
    });
    value.to_string()
}

/// Does the file end in a newline? True also when it cannot be read or is empty.
fn ends_with_newline(path: &Path) -> bool {
    use std::io::{Read, Seek, SeekFrom};
    let Ok(mut file) = std::fs::File::open(path) else { return true };
    let mut last = [0u8; 1];
    file.seek(SeekFrom::End(-1)).and_then(|_| file.read_exact(&mut last)).map_or(true, |()| last[0] == b'\n')
}

/// Replaces a file with one only the owner can read and waits until it is on the disk.
fn write_private(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    crate::private_file::write(path, bytes, true)
}

/// Opening and writing the log.
impl AuditLog {
    /// Opens the log and goes on from its last line or, when lines are missing at the end, from the anchor's end,
    /// and then adds an `audit.gap` entry.
    pub fn open(data_dir: &Path, cfg: Config) -> AuditLog {
        let path = data_dir.join(FILE);
        let anchor_path = data_dir.join(ANCHOR_FILE);
        let text = std::fs::read_to_string(&path).unwrap_or_default();
        let size = text.len() as u64;
        let last = text.lines().rev().find(|l| !l.trim().is_empty());
        let anchor: Value = std::fs::read_to_string(&anchor_path).ok().and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default();
        let (mut next_seq, mut last_hash) = match last {
            Some(line) => {
                let seq = serde_json::from_str::<Value>(line).ok().and_then(|v| v["seq"].as_u64());
                let seq = seq.unwrap_or_else(|| text.lines().count() as u64);
                (seq + 1, sha256_hex(line.as_bytes()))
            }
            None => {
                // An emptied file keeps the numbering and the chain of the anchor.
                (anchor["last_seq"].as_u64().map_or(1, |n| n + 1), anchor["last_hash"].as_str().unwrap_or(GENESIS).to_string())
            }
        };
        // Does the file still end where the anchor says it did? (An anchor one line behind is a crash, not a cut.)
        let (end_seq, end_hash) = (anchor["last_seq"].as_u64().unwrap_or(0), anchor["last_hash"].as_str().unwrap_or(""));
        let cut = match last {
            Some(line) => end_seq >= next_seq || (end_seq == next_seq - 1 && end_hash != sha256_hex(line.as_bytes())),
            None => end_seq > 0,
        };
        if cut && !end_hash.is_empty() {
            // Go on from the end that is missing, so that the hole stays visible to `verify`.
            next_seq = end_seq + 1;
            last_hash = end_hash.to_string();
        }
        let log = AuditLog { path, anchor_path, cfg, state: Mutex::new(State { next_seq, last_hash, size, appends: 0, broken: false, failures: Failures::default() }) };
        if cut {
            let gap = Entry {
                actor: "system".into(), via: "system".into(), action: "audit.gap".into(), outcome: "failed".into(), target: FILE.into(),
                after: json!({"expected_last_seq": end_seq}),
                note: "the log did not end where it did before: lines were removed or changed outside the dashboard".into(), ..Entry::default()
            };
            let mut st = log.state.lock().unwrap_or_else(|e| e.into_inner());
            if let Err(error) = log.write_line(&mut st, gap, unix_now()) {
                eprintln!("The audit log could not be written: {error}");
                st.broken = true;
            }
            drop(st);
        }
        log
    }

    /// Is the log file open for appending and the last write good? After a failed write it tries an
    /// `audit.recovered` entry first.
    pub fn can_write(&self) -> bool {
        let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        if std::fs::OpenOptions::new().append(true).create(true).open(&self.path).is_err() {
            return false;
        }
        if st.broken {
            let note = Entry { actor: "system".into(), via: "system".into(), action: "audit.recovered".into(), outcome: "ok".into(), target: FILE.into(), ..Entry::default() };
            st.broken = self.write_line(&mut st, note, unix_now()).is_err();
        }
        !st.broken
    }

    /// Appends an entry now; see [`Self::append_at`].
    pub fn append(&self, entry: Entry) -> std::io::Result<u64> {
        self.append_at(entry, unix_now())
    }

    /// Appends an entry at the time `now` and returns its number. Failures and token searches may only be counted,
    /// and then the number of the last line is returned. An error marks the log broken.
    pub fn append_at(&self, entry: Entry, now: u64) -> std::io::Result<u64> {
        let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let result = self.append_locked(&mut st, entry, now);
        st.broken = result.is_err();
        result
    }

    /// The work of [`Self::append_at`]: folds repeats, limits failures and writes the sums of ended windows.
    fn append_locked(&self, st: &mut State, entry: Entry, now: u64) -> std::io::Result<u64> {
        // Windows that have ended: say how often the failure came back.
        let flush = st.failures.folds.len() > 1_000;
        let ended: Vec<String> = st.failures.folds.iter().filter(|(_, (first, _, _))| flush || now.saturating_sub(*first) >= FOLD_SECS).map(|(k, _)| k.clone()).collect();
        for key in ended {
            let Some((_, count, first)) = st.failures.folds.remove(&key) else { continue };
            if count > 0 {
                let summary = Entry {
                    actor: first.actor, via: first.via, ip: first.ip, action: "audit.folded".into(), row: first.row, target: first.action,
                    after: json!({"count": count}), outcome: first.outcome, note: format!("{count} more like the first one"), ..Entry::default()
                };
                if summary.target == TOKEN_USE {
                    self.write_counted(st, summary, now)?;
                } else {
                    self.write_failure(st, summary, now)?;
                }
            }
        }
        // A token's searches are folded too: they are allowed, so nothing else would keep a repeating
        // program from filling the log. Not while the log is broken: then every use must try to write.
        let token_use = entry.action == TOKEN_USE && !st.broken;
        if entry.outcome != "denied" && entry.outcome != "failed" && !token_use {
            return self.write_counted(st, entry, now);
        }
        let key = if token_use {
            [&entry.action, &entry.actor, &entry.target].map(String::as_str).join("\u{1f}")
        } else {
            [&entry.action, &entry.actor, &entry.ip, &entry.target, &entry.note].map(String::as_str).join("\u{1f}")
        };
        if let Some((_, count, _)) = st.failures.folds.get_mut(&key) {
            *count += 1;
            return Ok(st.next_seq - 1);
        }
        st.failures.folds.insert(key.clone(), (now, 0, entry.clone()));
        if token_use {
            let written = self.write_counted(st, entry, now);
            if written.is_err() {
                st.failures.folds.remove(&key);
            }
            return written;
        }
        self.write_failure(st, entry, now)
    }

    /// Writes a failure, or only counts it after [`FAILURES_PER_DAY`] in a day, with a sum at most once an hour.
    fn write_failure(&self, st: &mut State, entry: Entry, now: u64) -> std::io::Result<u64> {
        if now.saturating_sub(st.failures.day_start) >= 86_400 {
            st.failures.day_start = now;
            st.failures.written_today = 0;
        }
        if st.failures.written_today < FAILURES_PER_DAY {
            st.failures.written_today += 1;
            return self.write_counted(st, entry, now);
        }
        st.failures.over += 1;
        if now.saturating_sub(st.failures.over_reported) < 3600 {
            return Ok(st.next_seq - 1);
        }
        let count = std::mem::take(&mut st.failures.over);
        st.failures.over_reported = now;
        let summary = Entry {
            actor: "system".into(), via: "system".into(), action: "audit.over_limit".into(), outcome: "failed".into(), target: FILE.into(),
            after: json!({"count": count}), note: "more failures today than are listed one by one".into(), ..Entry::default()
        };
        self.write_counted(st, summary, now)
    }

    /// Writes a line and trims the file when it is due: on the first write, every 64th and over the size cap.
    fn write_counted(&self, st: &mut State, entry: Entry, now: u64) -> std::io::Result<u64> {
        let seq = self.write_line(st, entry, now)?;
        st.appends += 1;
        let due = st.size > self.cfg.max_bytes || st.appends == 1 || st.appends.is_multiple_of(64);
        if due {
            self.trim_locked(st, now)?;
        }
        Ok(seq)
    }

    /// Appends the line to the file, syncs it, moves the chain on and writes the anchor.
    fn write_line(&self, st: &mut State, entry: Entry, now: u64) -> std::io::Result<u64> {
        if let Some(dir) = self.path.parent() {
            std::fs::create_dir_all(dir)?;
        }
        let seq = st.next_seq;
        let line = line_of(seq, now, &st.last_hash, entry);
        let mut options = std::fs::OpenOptions::new();
        options.create(true).append(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            options.mode(0o600);
        }
        let mut file = options.open(&self.path)?;
        // A file that does not end in a newline (a cut-off write) must not swallow the new line.
        if st.size > 0 && !ends_with_newline(&self.path) {
            file.write_all(b"\n")?;
            st.size += 1;
        }
        file.write_all(line.as_bytes())?;
        file.write_all(b"\n")?;
        file.sync_data()?;
        st.size += line.len() as u64 + 1;
        st.last_hash = sha256_hex(line.as_bytes());
        st.next_seq += 1;
        self.write_anchor(None, st)?;
        Ok(seq)
    }

    /// Writes the anchor file: the chain start (kept from the old file unless a new one is given) and the end.
    fn write_anchor(&self, new_anchor: Option<(&str, u64, u64)>, st: &State) -> std::io::Result<()> {
        let old: Value = std::fs::read_to_string(&self.anchor_path).ok().and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default();
        let (anchor, first_seq, dropped) = match new_anchor {
            Some((a, f, d)) => (a.to_string(), f, old["dropped"].as_u64().unwrap_or(0) + d),
            None => (
                old["anchor"].as_str().unwrap_or(GENESIS).to_string(),
                old["first_seq"].as_u64().unwrap_or(1),
                old["dropped"].as_u64().unwrap_or(0),
            ),
        };
        let value = json!({
            "anchor": anchor, "first_seq": first_seq, "dropped": dropped,
            "last_seq": st.next_seq - 1, "last_hash": st.last_hash,
        });
        write_private(&self.anchor_path, value.to_string().as_bytes())
    }

    /// Drops lines older than the age limit and, when the file is over the size cap, the oldest lines
    /// until it is under 90 % of it. The first kept line's `prev` becomes the new anchor.
    fn trim_locked(&self, st: &mut State, now: u64) -> std::io::Result<()> {
        let text = std::fs::read_to_string(&self.path).unwrap_or_default();
        let lines: Vec<&str> = text.lines().filter(|l| !l.trim().is_empty()).collect();
        if lines.len() < 2 {
            return Ok(());
        }
        let oldest_allowed = now.saturating_sub(self.cfg.max_age_secs);
        let mut drop = 0usize;
        while drop + 1 < lines.len() {
            let ts = serde_json::from_str::<Value>(lines[drop]).ok().and_then(|v| v["ts"].as_u64()).unwrap_or(u64::MAX);
            if ts < oldest_allowed { drop += 1 } else { break }
        }
        let mut size: u64 = lines[drop..].iter().map(|l| l.len() as u64 + 1).sum();
        if size > self.cfg.max_bytes {
            let target = self.cfg.max_bytes / 100 * TRIM_TO_PERCENT;
            while drop + 1 < lines.len() && size > target {
                size -= lines[drop].len() as u64 + 1;
                drop += 1;
            }
        }
        if drop == 0 {
            return Ok(());
        }
        let first: Value = serde_json::from_str(lines[drop]).unwrap_or_default();
        let anchor = first["prev"].as_str().unwrap_or(GENESIS).to_string();
        let first_seq = first["seq"].as_u64().unwrap_or(0);
        let mut kept = lines[drop..].join("\n");
        kept.push('\n');
        write_private(&self.path, kept.as_bytes())?;
        st.size = kept.len() as u64;
        self.write_anchor(Some((&anchor, first_seq, drop as u64)), st)?;
        // The trim is part of the record.
        let note = Entry {
            actor: "system".into(), via: "system".into(), action: "audit.trim".into(), outcome: "ok".into(),
            target: FILE.into(), after: json!({"dropped": drop, "first_seq": first_seq}),
            note: "oldest entries dropped (age or size cap); chain re-anchored".into(), ..Entry::default()
        };
        self.write_line(st, note, now)?;
        Ok(())
    }

    /// Forces a trim now (used by tests).
    pub fn trim_now(&self, now: u64) -> std::io::Result<()> {
        let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        self.trim_locked(&mut st, now)
    }

    /// The path of the log file.
    pub fn path(&self) -> &Path {
        &self.path
    }
}

/// Shortens an address for lists: `92.43.75.x`, `2001:db8:1::x`.
pub fn shorten_ip(ip: &str) -> String {
    if let Some((head, _)) = ip.rsplit_once('.') {
        return format!("{head}.x");
    }
    let parts: Vec<&str> = ip.split(':').take(3).collect();
    if parts.len() >= 2 { format!("{}::x", parts.join(":")) } else { String::new() }
}

/// Which entries a read of the log returns.
#[derive(Default, Clone, Debug)]
pub struct Query {
    pub since_seq: u64,
    pub from_ts: Option<u64>,
    pub to_ts: Option<u64>,
    pub actor: Option<String>,
    /// Matches an action that starts with this text.
    pub action: Option<String>,
    pub row: Option<String>,
    pub outcome: Option<String>,
    pub limit: usize,
}

/// Reading the query of a request.
impl Query {
    /// Reads a query string (`since_seq=`, `from=`, `to=`, `actor=`, `action=`, `row=`, `outcome=`, `limit=`).
    pub fn parse(query: &str) -> Query {
        let mut q = Query { limit: 100, ..Query::default() };
        for kv in query.split('&') {
            let Some((k, v)) = kv.split_once('=') else { continue };
            let v = crate::web::url_decode(v);
            match k {
                "since_seq" => q.since_seq = v.parse().unwrap_or(0),
                "from" => q.from_ts = v.parse().ok(),
                "to" => q.to_ts = v.parse().ok(),
                "actor" if !v.is_empty() => q.actor = Some(v),
                "action" if !v.is_empty() => q.action = Some(v),
                "row" if !v.is_empty() => q.row = Some(v),
                "outcome" if !v.is_empty() => q.outcome = Some(v),
                "limit" => q.limit = v.parse().unwrap_or(100),
                _ => {}
            }
        }
        q.limit = q.limit.clamp(1, 500);
        q
    }
}

/// Reading and checking the log.
impl AuditLog {
    /// Entries newest first. Addresses are shortened unless `full_ip`.
    pub fn query(&self, q: &Query, full_ip: bool) -> Value {
        let _guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let text = std::fs::read_to_string(&self.path).unwrap_or_default();
        let mut out = Vec::new();
        let mut more = false;
        for line in text.lines().rev() {
            let Ok(mut v) = serde_json::from_str::<Value>(line) else { continue };
            let seq = v["seq"].as_u64().unwrap_or(0);
            if seq <= q.since_seq { break; }
            let ts = v["ts"].as_u64().unwrap_or(0);
            let text_of = |k: &str| v[k].as_str().unwrap_or("").to_string();
            if q.from_ts.is_some_and(|f| ts < f) || q.to_ts.is_some_and(|t| ts > t) { continue; }
            if q.actor.as_ref().is_some_and(|a| text_of("actor") != *a) { continue; }
            if q.action.as_ref().is_some_and(|a| !text_of("action").starts_with(a.as_str())) { continue; }
            if q.row.as_ref().is_some_and(|r| text_of("row") != *r) { continue; }
            if q.outcome.as_ref().is_some_and(|o| text_of("outcome") != *o) { continue; }
            if out.len() >= q.limit { more = true; break; }
            if !full_ip {
                let short = shorten_ip(v["ip"].as_str().unwrap_or(""));
                v["ip"] = Value::String(short);
            }
            out.push(v);
        }
        json!({"entries": out, "more": more, "ipShortened": !full_ip})
    }

    /// Checks the whole chain. The answer says where it first breaks and why.
    pub fn verify(&self) -> Value {
        let _guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        verify_files(&self.path, &self.anchor_path)
    }
}

/// Verification of a log file and its anchor; usable without an open log.
pub fn verify_files(path: &Path, anchor_path: &Path) -> Value {
    let text = std::fs::read_to_string(path).unwrap_or_default();
    let anchor: Option<Value> = std::fs::read_to_string(anchor_path).ok().and_then(|t| serde_json::from_str(&t).ok());
    let lines: Vec<&str> = text.lines().filter(|l| !l.trim().is_empty()).collect();
    let fail = |at: Option<u64>, line: usize, reason: &str| {
        json!({"ok": false, "entries": lines.len(), "brokenAtSeq": at, "brokenAtLine": line, "reason": reason})
    };
    let mut expected_prev = anchor.as_ref().and_then(|a| a["anchor"].as_str()).map(str::to_string);
    let mut expected_seq: Option<u64> = anchor.as_ref().and_then(|a| a["first_seq"].as_u64());
    if anchor.is_none() && !lines.is_empty() {
        expected_prev = Some(GENESIS.to_string());
        expected_seq = Some(1);
    }
    let mut last_hash = expected_prev.clone().unwrap_or_else(|| GENESIS.to_string());
    let mut last_seq = 0u64;
    for (i, line) in lines.iter().enumerate() {
        let Ok(v) = serde_json::from_str::<Value>(line) else { return fail(None, i + 1, "a line is not readable") };
        let (Some(seq), Some(prev)) = (v["seq"].as_u64(), v["prev"].as_str()) else { return fail(None, i + 1, "a line lacks seq or prev") };
        if prev != last_hash {
            return fail(Some(seq), i + 1, if i == 0 { "the first line does not match the anchor" } else { "the previous line was changed, removed or replaced" });
        }
        if let Some(e) = expected_seq && seq != e {
            return fail(Some(seq), i + 1, "a line is missing or out of order");
        }
        expected_seq = Some(seq + 1);
        last_hash = sha256_hex(line.as_bytes());
        last_seq = seq;
    }
    if let Some(a) = &anchor {
        let (a_seq, a_hash) = (a["last_seq"].as_u64().unwrap_or(0), a["last_hash"].as_str().unwrap_or(""));
        if lines.is_empty() {
            if a_seq != 0 && a["dropped"].as_u64().unwrap_or(0) == 0 && a_seq >= 1 {
                return fail(None, 0, "the log is empty but the anchor says it had entries");
            }
        } else if a_seq > last_seq {
            return fail(Some(last_seq), lines.len(), "lines were cut off the end of the log");
        } else if a_seq == last_seq && a_hash != last_hash {
            return fail(Some(last_seq), lines.len(), "the last line does not match the anchor");
        }
        // a_seq == last_seq - 1 happens when a crash came between the line and the anchor: accepted.
        if a_seq + 1 < last_seq {
            return fail(Some(last_seq), lines.len(), "the anchor is behind the log: lines were added outside the dashboard");
        }
    } else if !lines.is_empty() {
        // No anchor but a log: only fine when the log starts at the very beginning.
    }
    json!({
        "ok": true, "entries": lines.len(),
        "firstSeq": expected_seq.map(|_| lines.first().and_then(|l| serde_json::from_str::<Value>(l).ok()).and_then(|v| v["seq"].as_u64())).flatten(),
        "lastSeq": last_seq, "headHash": last_hash,
        "dropped": anchor.as_ref().and_then(|a| a["dropped"].as_u64()).unwrap_or(0),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("maarse-audit-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn entry(n: u32) -> Entry {
        Entry { actor: "owner".into(), via: "session".into(), ip: "203.0.113.7".into(), action: format!("test.{n}"), outcome: "ok".into(), target: "x".into(), ..Entry::default() }
    }

    #[test]
    fn a_log_of_entries_verifies_and_survives_a_reopen() {
        let dir = temp("chain");
        let log = AuditLog::open(&dir, Config::default());
        for n in 0..5 { log.append_at(entry(n), 1_000 + u64::from(n)).unwrap(); }
        let report = log.verify();
        assert_eq!(report["ok"], true, "{report}");
        assert_eq!(report["lastSeq"], 5);
        let head = report["headHash"].as_str().unwrap().to_string();
        let again = AuditLog::open(&dir, Config::default());
        again.append_at(entry(9), 2_000).unwrap();
        let report = again.verify();
        assert_eq!(report["ok"], true, "a reopened log continues the chain: {report}");
        assert_eq!(report["lastSeq"], 6);
        assert_ne!(report["headHash"], head);
    }

    #[test]
    fn tampering_is_found_wherever_it_happens() {
        let dir = temp("tamper");
        let log = AuditLog::open(&dir, Config::default());
        for n in 0..6 { log.append_at(entry(n), 1_000).unwrap(); }
        let path = dir.join(FILE);
        let original = std::fs::read_to_string(&path).unwrap();
        assert_eq!(log.verify()["ok"], true);
        let check = |changed: String, what: &str| {
            std::fs::write(&path, changed).unwrap();
            let report = log.verify();
            assert_eq!(report["ok"], false, "{what}: {report}");
            std::fs::write(&path, &original).unwrap();
            assert_eq!(log.verify()["ok"], true, "restored after {what}");
        };
        // A value changed in the middle.
        check(original.replacen("test.2", "test.X", 1), "a changed value");
        // A line removed from the middle.
        let lines: Vec<&str> = original.lines().collect();
        let mut cut = lines.clone();
        cut.remove(2);
        check(cut.join("\n") + "\n", "a removed line");
        // Two lines swapped.
        let mut swapped = lines.clone();
        swapped.swap(1, 2);
        check(swapped.join("\n") + "\n", "swapped lines");
        // The first line removed (no anchor update).
        check(lines[1..].join("\n") + "\n", "the first line removed");
        // Cut off the end: only the anchor can tell.
        check(lines[..4].join("\n") + "\n", "lines cut off the end");
        // A line inserted.
        let mut inserted = lines.clone();
        inserted.insert(3, lines[1]);
        check(inserted.join("\n") + "\n", "an inserted line");
        // Negative control: appending through the log keeps it valid.
        log.append_at(entry(7), 1_001).unwrap();
        assert_eq!(log.verify()["ok"], true);
    }

    #[test]
    fn retention_by_size_drops_the_oldest_and_reanchors_the_chain() {
        let dir = temp("size");
        let cfg = Config { max_bytes: 6_000, max_age_secs: MAX_AGE_SECS };
        let log = AuditLog::open(&dir, cfg);
        for n in 0..80 { log.append_at(entry(n), 1_000 + u64::from(n)).unwrap(); }
        let size = std::fs::metadata(dir.join(FILE)).unwrap().len();
        assert!(size <= cfg.max_bytes + 600, "the file stays near the cap: {size}");
        let report = log.verify();
        assert_eq!(report["ok"], true, "{report}");
        assert!(report["dropped"].as_u64().unwrap() > 0, "something was dropped: {report}");
        assert_eq!(report["lastSeq"].as_u64().unwrap() >= 80, true);
        let text = std::fs::read_to_string(dir.join(FILE)).unwrap();
        assert!(text.contains("audit.trim"), "the trim is itself an entry");
        assert!(!text.contains("\"test.0\""), "the oldest entry is gone");
        assert!(text.contains("\"test.79\""), "the newest is kept");
        // Negative control: damage after a trim is still found.
        std::fs::write(dir.join(FILE), text.replacen("test.79", "test.00", 1)).unwrap();
        assert_eq!(log.verify()["ok"], false);
    }

    #[test]
    fn retention_by_age_drops_entries_older_than_a_year() {
        let dir = temp("age");
        let log = AuditLog::open(&dir, Config::default());
        let day = 86_400;
        log.append_at(entry(1), 1_000).unwrap();
        log.append_at(entry(2), 1_000 + 10 * day).unwrap();
        let now = 1_000 + 400 * day;
        log.append_at(entry(3), now).unwrap();
        log.trim_now(now).unwrap();
        let text = std::fs::read_to_string(dir.join(FILE)).unwrap();
        assert!(!text.contains("\"test.1\"") && !text.contains("\"test.2\""), "{text}");
        assert!(text.contains("\"test.3\""));
        assert_eq!(log.verify()["ok"], true, "{}", log.verify());
        // Negative control: entries inside the year stay.
        let fresh = temp("age2");
        let log = AuditLog::open(&fresh, Config::default());
        log.append_at(entry(1), 1_000).unwrap();
        log.append_at(entry(2), 1_000 + 300 * day).unwrap();
        log.trim_now(1_000 + 300 * day).unwrap();
        assert!(std::fs::read_to_string(fresh.join(FILE)).unwrap().contains("\"test.1\""));
    }

    #[test]
    fn queries_filter_and_shorten_addresses() {
        let dir = temp("query");
        let log = AuditLog::open(&dir, Config::default());
        for n in 0..4 {
            let mut e = entry(n);
            e.actor = if n % 2 == 0 { "owner".into() } else { "mette".into() };
            e.row = Some("traffic".into());
            log.append_at(e, 5_000 + u64::from(n)).unwrap();
        }
        let all = log.query(&Query { limit: 10, ..Query::default() }, false);
        let entries = all["entries"].as_array().unwrap();
        assert_eq!(entries.len(), 4);
        assert_eq!(entries[0]["seq"], 4, "newest first");
        assert_eq!(entries[0]["ip"], "203.0.113.x", "shortened for a reader without personal data");
        let full = log.query(&Query { limit: 10, ..Query::default() }, true);
        assert_eq!(full["entries"][0]["ip"], "203.0.113.7");
        let mette = log.query(&Query { actor: Some("mette".into()), limit: 10, ..Query::default() }, false);
        assert_eq!(mette["entries"].as_array().unwrap().len(), 2);
        let after = log.query(&Query { since_seq: 3, limit: 10, ..Query::default() }, false);
        assert_eq!(after["entries"].as_array().unwrap().len(), 1);
        let limited = Query::parse("limit=1&action=test.&outcome=ok");
        assert_eq!(limited.limit, 1);
        let one = log.query(&limited, false);
        assert_eq!(one["entries"].as_array().unwrap().len(), 1);
        assert_eq!(one["more"], true);
        assert_eq!(shorten_ip("2001:db8:1:2::9"), "2001:db8:1::x");
    }

    #[test]
    fn large_values_are_cut_and_the_audit_files_are_listed_as_protected() {
        let dir = temp("big");
        let log = AuditLog::open(&dir, Config::default());
        let mut e = entry(1);
        e.after = json!({"blob": "x".repeat(20_000)});
        log.append_at(e, 1).unwrap();
        let size = std::fs::metadata(dir.join(FILE)).unwrap().len();
        assert!(size < 6_000, "{size}");
        assert_eq!(log.verify()["ok"], true);
        assert!(PROTECTED_FILES.contains(&"audit.jsonl") && PROTECTED_FILES.contains(&"audit.anchor.json"));
    }

    /// F6: a token's searches become one line each quarter hour, with the number.
    #[test]
    fn f6_repeated_token_searches_are_counted_not_listed() {
        let dir = temp("f6");
        let log = AuditLog::open(&dir, Config::default());
        let used = |actor: &str, n: u32| Entry {
            actor: actor.into(), via: "token".into(), action: TOKEN_USE.into(), target: "GET /api/trail/agent/search".into(),
            outcome: "allowed".into(), note: format!("q={n}"), ..Entry::default()
        };
        let lines = || std::fs::read_to_string(dir.join(FILE)).unwrap().lines().count();
        for n in 0..200 {
            log.append_at(used("token:a", n), 1_000).unwrap();
        }
        log.append_at(used("token:b", 0), 1_000).unwrap();
        assert_eq!(lines(), 2, "one for each token");
        log.append_at(used("token:a", 200), 1_000 + FOLD_SECS).unwrap();
        let text = std::fs::read_to_string(dir.join(FILE)).unwrap();
        assert!(text.contains("199 more like the first one"), "{text}");
        assert_eq!(lines(), 4, "{text}");
        // Control: other entries are all written, and the chain holds.
        for _ in 0..3 {
            log.append_at(entry(1), 1_000 + FOLD_SECS).unwrap();
        }
        assert_eq!(lines(), 7);
        assert_eq!(log.verify()["ok"], true);
    }
}
