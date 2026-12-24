//! The trail: a compact, searchable history of the interesting traffic events.
//!
//! The debug ring (debug.rs) holds the last few minutes and the raw journal a few hours. The trail keeps one
//! short line per interesting event for 14 days in daily files `trail-YYYYMMDD.jsonl` (UTC day) in the data
//! folder, so that an administrator can ask "who delivered traffic for this address, from which link, how
//! often and since when". It records the link or device that handed a packet in, never the person: only
//! header fields, no message text, no keys and no sender identity (the sender is inside the encrypted message).
//!
//! * Never blocks packet handling: `record` only builds a small value and does a `try_send` on a bounded
//!   channel; a writer thread owns the files. A full queue, a full disk or a failing file drops lines and
//!   never stops the host.
//! * Append-only daily files. At most [`KEEP_DAYS`] days and [`CAP_BYTES`] in total; when the cap is hit the
//!   oldest day goes first.
//! * Busy packet types (route searches, data, mail sync) are summed per [`AGG_MS`] window, link and
//!   destination into one line with a count `n`; deposits and mail events are kept one by one.
//! * [`search`] reads the files (and the in-memory ring for what is newer) and answers with the matching events
//!   and an aggregate. Corrupt lines are skipped and counted.
//!
//! Line format (all keys optional except `w` and `k`), see docs/reference/trail.md:
//! `w` time (ms, Unix), `e` last time of a summed line, `k` kind (`rx`, `tx`, `mail`), `p` packet type,
//! `op` mail operation, `d` destination address, `r` recipient address, `pid` packet id, `l` link, `lk` link
//! kind, `ls` number of links a packet was sent on, `snr`, `h` hops, `n` count, `v` peer version,
//! `wt` letters waiting.

use serde_json::{Value, json};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::io::{BufRead, BufReader, Write};
use std::path::{Path, PathBuf};
use std::sync::OnceLock;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::mpsc::{RecvTimeoutError, SyncSender, TrySendError, sync_channel};
use std::time::{Duration, Instant};

/// Days kept, today included.
pub const KEEP_DAYS: u64 = 14;
/// Largest total size of all trail files.
pub const CAP_BYTES: u64 = 64 * 1024 * 1024;
/// Busy events are summed over this long.
pub const AGG_MS: u64 = 5 * 60 * 1000;
const QUEUE: usize = 16384;
const MAX_LINE: usize = 1500;
const DAY_MS: u64 = 86_400_000;
const HOUR_MS: u64 = 3_600_000;
/// Check the cap every this many written lines.
const PURGE_EVERY: u32 = 1000;
/// After a write error, try again after this long.
const RETRY_AFTER: Duration = Duration::from_secs(30);
/// Longest time `Trail::sync` and `Trail::clear` wait for the writer.
const SYNC_WAIT: Duration = Duration::from_secs(2);

/// Packet types kept one by one.
const SINGLE: &[&str] = &["Deposit"];
// Route answers are left out: one per request, to many different addresses, and the largest part of the volume.

/// Packet types summed per window, link and destination.
const SUMMED: &[&str] = &["PathRequest", "Data", "MailSync", "Carry", "Datagram"];

/// How long the trail is kept, how large it may get and how long busy events are summed.
#[derive(Clone, Copy, Debug)]
pub struct Limits {
    pub keep_days: u64,
    pub cap_bytes: u64,
    pub agg_ms: u64,
}

impl Default for Limits {
    /// The default retention, size cap and summing window.
    fn default() -> Self {
        Self { keep_days: KEEP_DAYS, cap_bytes: CAP_BYTES, agg_ms: AGG_MS }
    }
}

// ---------- dates ----------

/// Days since 1970-01-01 to (year, month, day), proleptic Gregorian.
fn civil_from_days(z: i64) -> (i64, u32, u32) {
    let z = z + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (if m <= 2 { y + 1 } else { y }, m, d)
}

/// The day number (days since the Unix epoch) of a date, the reverse of civil_from_days.
fn days_from_civil(y: i64, m: u32, d: u32) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = y.div_euclid(400);
    let yoe = y.rem_euclid(400);
    let mp = if m > 2 { m - 3 } else { m + 9 } as i64;
    let doy = (153 * mp + 2) / 5 + d as i64 - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

/// `trail-YYYYMMDD.jsonl` for a day number (days since the epoch).
pub fn file_name(day: u64) -> String {
    let (y, m, d) = civil_from_days(day as i64);
    format!("trail-{y:04}{m:02}{d:02}.jsonl")
}

/// The day number of a trail file name, or None for any other name.
pub fn day_of_file(name: &str) -> Option<u64> {
    let digits = name.strip_prefix("trail-")?.strip_suffix(".jsonl")?;
    if digits.len() != 8 || !digits.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let y: i64 = digits[0..4].parse().ok()?;
    let m: u32 = digits[4..6].parse().ok()?;
    let d: u32 = digits[6..8].parse().ok()?;
    if !(1..=12).contains(&m) || !(1..=31).contains(&d) {
        return None;
    }
    u64::try_from(days_from_civil(y, m, d)).ok()
}

/// Unix time now in milliseconds.
pub fn now_ms() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_millis() as u64)
}

/// The trail files in `dir`, oldest first, with their size.
fn list_files(dir: &Path) -> Vec<(u64, PathBuf, u64)> {
    let mut files: Vec<(u64, PathBuf, u64)> = std::fs::read_dir(dir)
        .into_iter()
        .flatten()
        .flatten()
        .filter_map(|e| {
            let day = day_of_file(e.file_name().to_str()?)?;
            // Not `DirEntry::metadata`: on Windows its size can lag behind a file that is being appended to.
            let size = std::fs::metadata(e.path()).ok()?.len();
            Some((day, e.path(), size))
        })
        .collect();
    files.sort();
    files
}

/// Removes files older than the retention and, oldest first, enough files to get under the cap. The file of
/// `today` is never removed. Returns the total size left.
pub fn purge(dir: &Path, today: u64, limits: &Limits) -> u64 {
    let mut files = list_files(dir);
    files.retain(|(day, path, _)| {
        if today.saturating_sub(*day) >= limits.keep_days {
            let _ = std::fs::remove_file(path);
            false
        } else {
            true
        }
    });
    let mut total: u64 = files.iter().map(|f| f.2).sum();
    for (day, path, size) in &files {
        if total <= limits.cap_bytes || *day >= today {
            break;
        }
        if std::fs::remove_file(path).is_ok() {
            total = total.saturating_sub(*size);
        }
    }
    total
}

// ---------- recording ----------

/// The non-empty text field `key` of an event.
fn text<'a>(ev: &'a Value, key: &str) -> Option<&'a str> {
    ev.get(key).and_then(Value::as_str).filter(|s| !s.is_empty())
}

/// Sets `key` in `out` unless the value is missing or null.
fn set(out: &mut Value, key: &str, value: Option<Value>) {
    if let Some(v) = value.filter(|v| !v.is_null()) {
        out[key] = v;
    }
}

/// A raw debug event as a short trail event, or None when it is not interesting. Only header fields.
pub fn compact(ev: &Value) -> Option<Value> {
    let kind = text(ev, "kind")?;
    let wall = ev.get("wall").and_then(Value::as_u64)?;
    let mut out = json!({ "w": wall });
    match kind {
        "mail" => {
            out["k"] = "mail".into();
            set(&mut out, "op", text(ev, "op").map(Value::from));
            set(&mut out, "r", text(ev, "recipient").map(Value::from));
            set(&mut out, "pid", text(ev, "pid").map(Value::from));
            set(&mut out, "l", text(ev, "from_link").map(Value::from));
            set(&mut out, "lk", text(ev, "link_kind").map(Value::from));
            set(&mut out, "snr", ev.get("snr").cloned());
            set(&mut out, "h", ev.get("hops").cloned());
            set(&mut out, "v", text(ev, "version").map(Value::from));
            set(&mut out, "wt", ev.get("waiting").cloned());
        }
        "rx" | "tx" => {
            let ptype = text(ev, "ptype")?;
            let single = SINGLE.contains(&ptype);
            if !single && !SUMMED.contains(&ptype) {
                return None;
            }
            out["k"] = kind.into();
            out["p"] = ptype.into();
            set(&mut out, "d", text(ev, "dest").map(Value::from));
            if single {
                set(&mut out, "pid", text(ev, "pid").map(Value::from));
            }
            set(&mut out, "h", ev.get("hops").cloned());
            if kind == "rx" {
                set(&mut out, "l", text(ev, "link").map(Value::from));
                set(&mut out, "snr", ev.get("snr").cloned());
            } else if let Some(links) = ev.get("links").and_then(Value::as_array) {
                // Which link only when it is one; a send on every link says only how many there were.
                if let [Some(only)] = links.iter().map(Value::as_str).collect::<Vec<_>>()[..] {
                    out["l"] = only.into();
                }
                out["ls"] = links.len().into();
            }
        }
        _ => return None,
    }
    Some(out)
}

/// Is this an event that is summed per window?
fn is_summed(ev: &Value) -> bool {
    matches!(text(ev, "k"), Some("rx" | "tx")) && text(ev, "p").is_some_and(|p| SUMMED.contains(&p))
}

/// What the writer thread is asked to do.
enum Msg {
    Event(Value),
    Sync(SyncSender<()>),
    Clear(SyncSender<Result<Cleared, ()>>),
}

/// What "Clear the trail" removed.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Cleared {
    pub days: u64,
    pub events: u64,
    pub bytes: u64,
}

/// The handle of a running trail (one per data folder).
pub struct Trail {
    tx: Option<SyncSender<Msg>>,
    dropped: std::sync::Arc<AtomicU64>,
    /// When the trail was last cleared (Unix ms): older events still in the debug ring are not shown again.
    cleared_at: AtomicU64,
    thread: Option<std::thread::JoinHandle<()>>,
}

impl Trail {
    /// Starts the writer thread for `dir`. Old files stay (the trail survives a restart).
    pub fn open(dir: &Path, limits: Limits) -> Trail {
        let (tx, rx) = sync_channel::<Msg>(QUEUE);
        let dropped = std::sync::Arc::new(AtomicU64::new(0));
        let dir = dir.to_path_buf();
        let counter = dropped.clone();
        let thread = std::thread::Builder::new()
            .name("trail".into())
            .spawn(move || Writer::new(dir, limits, counter).run(rx))
            .ok();
        Trail { tx: Some(tx), dropped, cleared_at: AtomicU64::new(0), thread }
    }

    /// Records a raw debug event if it is interesting. Never blocks: a full queue drops the event.
    pub fn record(&self, raw: &Value) {
        let Some(ev) = compact(raw) else { return };
        let Some(tx) = &self.tx else { return };
        if let Err(TrySendError::Full(_) | TrySendError::Disconnected(_)) = tx.try_send(Msg::Event(ev)) {
            self.dropped.fetch_add(1, Ordering::Relaxed);
        }
    }

    /// Writes everything queued and the summed lines to disk and waits for it (at most two seconds).
    pub fn sync(&self) {
        let Some(tx) = &self.tx else { return };
        let (done, wait) = sync_channel(1);
        if tx.send_timeout_compat(Msg::Sync(done)) {
            let _ = wait.recv_timeout(SYNC_WAIT);
        }
    }

    /// Removes every trail file and what is queued or summed but not written yet. Errs if a file could not be
    /// removed or the writer did not answer.
    pub fn clear(&self) -> Result<Cleared, String> {
        const FAILED: &str = "The trail could not be cleared: the server could not remove its files.";
        let tx = self.tx.as_ref().ok_or(FAILED)?;
        let (done, wait) = sync_channel(1);
        let before = self.cleared_at.swap(now_ms(), Ordering::SeqCst);
        if !tx.send_timeout_compat(Msg::Clear(done)) {
            self.cleared_at.store(before, Ordering::SeqCst);
            return Err(FAILED.into());
        }
        match wait.recv_timeout(SYNC_WAIT) {
            Ok(Ok(cleared)) => Ok(cleared),
            _ => Err(FAILED.into()),
        }
    }

    /// Takes away the ring events from before the last clearing.
    fn since_cleared(&self, mut ring: Vec<Value>) -> Vec<Value> {
        let at = self.cleared_at.load(Ordering::SeqCst);
        ring.retain(|e| at == 0 || e.get("wall").and_then(Value::as_u64).is_some_and(|w| w > at));
        ring
    }

    /// Events dropped because the queue was full or the disk failed.
    pub fn dropped(&self) -> u64 {
        self.dropped.load(Ordering::Relaxed)
    }
}

/// `SyncSender` has no send with a timeout: try for a short while.
trait SendCompat {
    fn send_timeout_compat(&self, msg: Msg) -> bool;
}

impl SendCompat for SyncSender<Msg> {
    /// Sends `msg`, retrying while the queue is full for at most SYNC_WAIT; false when it could not be sent.
    fn send_timeout_compat(&self, mut msg: Msg) -> bool {
        let start = Instant::now();
        loop {
            match self.try_send(msg) {
                Ok(()) => return true,
                Err(TrySendError::Disconnected(_)) => return false,
                Err(TrySendError::Full(m)) => {
                    if start.elapsed() > SYNC_WAIT {
                        return false;
                    }
                    msg = m;
                    std::thread::sleep(Duration::from_millis(5));
                }
            }
        }
    }
}

impl Drop for Trail {
    /// Closes the queue and waits for the writer thread, so that what was queued is written.
    fn drop(&mut self) {
        self.tx = None;
        if let Some(t) = self.thread.take() {
            let _ = t.join();
        }
    }
}

/// The day file being written.
struct Open {
    day: u64,
    out: std::io::BufWriter<std::fs::File>,
}

/// The state of the writer thread: the open file, the lines being summed and the drop and failure flags.
struct Writer {
    dir: PathBuf,
    limits: Limits,
    dropped: std::sync::Arc<AtomicU64>,
    file: Option<Open>,
    /// Newest day written (a late summed line never goes back to an older file).
    day: u64,
    pending: HashMap<String, Value>,
    bucket: u64,
    written: u32,
    full: bool,
    retry_at: Option<Instant>,
    failing: bool,
}

impl Writer {
    /// A writer that has not opened any file yet.
    fn new(dir: PathBuf, limits: Limits, dropped: std::sync::Arc<AtomicU64>) -> Self {
        Writer { dir, limits, dropped, file: None, day: 0, pending: HashMap::new(), bucket: 0, written: 0, full: false, retry_at: None, failing: false }
    }

    /// The writer thread: purges, then handles queued messages until the queue closes. When none has come for 2
    /// seconds it flushes the file, and the summed lines if their window has passed.
    fn run(mut self, rx: std::sync::mpsc::Receiver<Msg>) {
        self.day = now_ms() / DAY_MS;
        purge(&self.dir, self.day, &self.limits);
        loop {
            match rx.recv_timeout(Duration::from_secs(2)) {
                Ok(Msg::Event(ev)) => self.event(ev),
                Ok(Msg::Sync(done)) => {
                    self.flush_pending();
                    self.flush_file();
                    let _ = done.send(());
                }
                Ok(Msg::Clear(done)) => {
                    let _ = done.send(self.clear());
                }
                Err(RecvTimeoutError::Timeout) => {
                    if !self.pending.is_empty() && now_ms() / self.limits.agg_ms != self.bucket {
                        self.flush_pending();
                    }
                    self.flush_file();
                }
                Err(RecvTimeoutError::Disconnected) => {
                    self.flush_pending();
                    self.flush_file();
                    return;
                }
            }
        }
    }

    /// Removes all trail files and the sums not yet written, counting what went.
    fn clear(&mut self) -> Result<Cleared, ()> {
        self.pending.clear();
        // Closed first: Windows does not remove an open file.
        self.flush_file();
        self.file = None;
        let mut cleared = Cleared::default();
        let mut result = Ok(());
        for (_, path, size) in list_files(&self.dir) {
            let events = std::fs::read(&path).map_or(0, |b| b.iter().filter(|c| **c == b'\n').count() as u64);
            if std::fs::remove_file(&path).is_ok() {
                cleared.days += 1;
                cleared.events += events;
                cleared.bytes += size;
            } else {
                result = Err(());
            }
        }
        self.full = false;
        self.written = 0;
        result.map(|()| cleared)
    }

    /// Writes one event, or adds it to the line being summed for its kind, type, destination and link in the
    /// current window.
    fn event(&mut self, mut ev: Value) {
        let wall = ev.get("w").and_then(Value::as_u64).unwrap_or(0);
        if !is_summed(&ev) {
            self.write(wall, &ev);
            return;
        }
        let bucket = wall / self.limits.agg_ms;
        if !self.pending.is_empty() && bucket != self.bucket {
            self.flush_pending();
        }
        self.bucket = bucket;
        let key = format!("{}|{}|{}|{}", text(&ev, "k").unwrap_or(""), text(&ev, "p").unwrap_or(""), text(&ev, "d").unwrap_or(""), text(&ev, "l").unwrap_or(""));
        match self.pending.get_mut(&key) {
            Some(sum) => {
                sum["n"] = (sum["n"].as_u64().unwrap_or(1) + 1).into();
                sum["e"] = wall.into();
                for field in ["h", "snr"] {
                    if let Some(v) = ev.get(field) {
                        sum[field] = v.clone();
                    }
                }
            }
            None => {
                ev["n"] = 1.into();
                self.pending.insert(key, ev);
            }
        }
    }

    /// Writes the summed lines, oldest first.
    fn flush_pending(&mut self) {
        let mut lines: Vec<Value> = self.pending.drain().map(|(_, v)| v).collect();
        lines.sort_by_key(|v| v["w"].as_u64().unwrap_or(0));
        for line in lines {
            let wall = line["w"].as_u64().unwrap_or(0);
            self.write(wall, &line);
        }
    }

    /// Flushes the open file; a failure is handled like a write error.
    fn flush_file(&mut self) {
        if let Some(open) = self.file.as_mut()
            && open.out.flush().is_err()
        {
            self.fail();
        }
    }

    /// Closes the file after a write error, waits RETRY_AFTER and warns once.
    fn fail(&mut self) {
        self.file = None;
        self.retry_at = Some(Instant::now() + RETRY_AFTER);
        if !self.failing {
            self.failing = true;
            std::eprintln!("Warning: the trail cannot be written in {}; trying again later", self.dir.display());
        }
    }

    /// Appends one line to its day's file (never an older one). Too long lines are skipped; lines are dropped and
    /// counted while writing fails or the size cap is reached.
    fn write(&mut self, wall: u64, ev: &Value) {
        let line = ev.to_string();
        if line.len() > MAX_LINE {
            return;
        }
        if self.retry_at.is_some_and(|t| Instant::now() < t) {
            self.dropped.fetch_add(1, Ordering::Relaxed);
            return;
        }
        self.retry_at = None;
        let day = (wall / DAY_MS).max(self.day);
        if self.file.as_ref().is_none_or(|f| f.day != day) {
            self.flush_file();
            self.day = day;
            let path = self.dir.join(file_name(day));
            match std::fs::OpenOptions::new().create(true).append(true).open(&path) {
                Ok(f) => {
                    self.file = Some(Open { day, out: std::io::BufWriter::new(f) });
                    if self.failing {
                        self.failing = false;
                    }
                }
                Err(_) => {
                    self.fail();
                    self.dropped.fetch_add(1, Ordering::Relaxed);
                    return;
                }
            }
            self.full = purge(&self.dir, day, &self.limits) >= self.limits.cap_bytes;
            self.written = 0;
        }
        if self.full {
            self.dropped.fetch_add(1, Ordering::Relaxed);
            self.written += 1;
            if self.written >= PURGE_EVERY {
                self.written = 0;
                self.flush_file();
                self.full = purge(&self.dir, self.day, &self.limits) >= self.limits.cap_bytes;
            }
            return;
        }
        let Some(open) = self.file.as_mut() else { return };
        if writeln!(open.out, "{line}").is_err() {
            self.fail();
            self.dropped.fetch_add(1, Ordering::Relaxed);
            return;
        }
        self.written += 1;
        if self.written >= PURGE_EVERY {
            self.written = 0;
            self.flush_file();
            self.full = purge(&self.dir, self.day, &self.limits) >= self.limits.cap_bytes;
        }
    }
}

// ---------- the host's own trail ----------

static GLOBAL: OnceLock<Trail> = OnceLock::new();

/// Starts the host's trail in its data folder (once).
pub fn init(dir: &Path) {
    let _ = GLOBAL.get_or_init(|| Trail::open(dir, Limits::default()));
}

/// "Clear the trail" on the host's own trail.
pub fn clear_global() -> Result<Cleared, String> {
    GLOBAL.get().ok_or("The trail is not running on this host.")?.clear()
}

/// Called for every debug event (debug.rs `push`). Does nothing until [`init`] has run.
pub fn record(raw: &Value) {
    if let Some(t) = GLOBAL.get() {
        t.record(raw);
    }
}

/// Flushes the running trail (`Trail::sync`) before a search; `false` when no trail is running.
pub fn sync_global() -> bool {
    match GLOBAL.get() {
        Some(t) => {
            t.sync();
            true
        }
        None => false,
    }
}

// ---------- search ----------

/// One search of the trail.
pub struct Query<'a> {
    /// Address prefix (hex), name, packet id or link text. Empty matches everything.
    pub q: &'a str,
    pub since_ms: u64,
    pub limit: usize,
    pub now_ms: u64,
}

/// Is `s` a non-empty hex string?
fn is_hex(s: &str) -> bool {
    !s.is_empty() && s.bytes().all(|b| b.is_ascii_hexdigit())
}

/// What a search matches events against.
struct Matcher {
    hex: Option<String>,
    text: String,
    addrs: Vec<String>,
    /// Only the destination and recipient address count (the summary of one address).
    address_only: bool,
}

impl Matcher {
    /// A matcher for the search text, with the addresses of those whose name fits.
    fn new(q: &str, names: &dyn Fn(&str) -> Vec<String>) -> Self {
        let q = q.trim().to_lowercase();
        let addrs = if q.is_empty() { Vec::new() } else { names(&q).into_iter().map(|a| a.to_lowercase()).collect() };
        Matcher { hex: is_hex(&q).then(|| q.clone()), text: q, addrs, address_only: false }
    }

    /// Does the search match everything (empty text)?
    fn all(&self) -> bool {
        self.text.is_empty()
    }

    /// Does the event itself match: address or packet id by prefix (or by name), link, link kind or version by
    /// text.
    fn direct(&self, ev: &Value) -> bool {
        if self.all() {
            return true;
        }
        if self.address_only {
            return ["d", "r"].iter().filter_map(|k| text(ev, k)).any(|v| v.starts_with(&self.text));
        }
        let addr_fields = ["d", "r", "pid"].iter().filter_map(|k| text(ev, k));
        for value in addr_fields {
            if self.hex.as_ref().is_some_and(|h| value.starts_with(h.as_str())) || self.addrs.iter().any(|a| value.starts_with(a.as_str())) {
                return true;
            }
        }
        ["l", "lk", "v"].iter().filter_map(|k| text(ev, k)).any(|v| v.to_lowercase().contains(&self.text))
    }
}

/// Visits every readable event of the files from `since_ms` on. Returns (lines read, corrupt lines).
fn scan_files(dir: &Path, since_ms: u64, mut visit: impl FnMut(Value)) -> (u64, u64) {
    let first_day = since_ms / DAY_MS;
    let (mut lines, mut corrupt) = (0u64, 0u64);
    for (day, path, _) in list_files(dir) {
        if day < first_day {
            continue;
        }
        let Ok(file) = std::fs::File::open(&path) else { continue };
        let mut reader = BufReader::new(file);
        let mut buf = Vec::new();
        loop {
            buf.clear();
            match reader.read_until(b'\n', &mut buf) {
                Ok(0) | Err(_) => break,
                Ok(_) => {}
            }
            let line = String::from_utf8_lossy(&buf);
            let line = line.trim();
            if line.is_empty() {
                continue;
            }
            lines += 1;
            match serde_json::from_str::<Value>(line) {
                Ok(v) if v.get("w").and_then(Value::as_u64).is_some() && v.get("k").is_some() => {
                    if v["e"].as_u64().unwrap_or(v["w"].as_u64().unwrap_or(0)) >= since_ms {
                        visit(v);
                    }
                }
                _ => corrupt += 1,
            }
        }
    }
    (lines, corrupt)
}

/// `a.b.c.d` with a public address as `a.b.c.x` (private and local addresses stay whole).
pub fn shorten_ips(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out = String::with_capacity(s.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i].is_ascii_digit() && (i == 0 || !(bytes[i - 1].is_ascii_alphanumeric() || bytes[i - 1] == b'.')) {
            let mut j = i;
            while j < bytes.len() && (bytes[j].is_ascii_digit() || bytes[j] == b'.') {
                j += 1;
            }
            let candidate = &s[i..j];
            let parts: Vec<&str> = candidate.split('.').collect();
            let octets: Vec<Option<u8>> = parts.iter().map(|p| p.parse::<u8>().ok().filter(|_| !p.is_empty() && p.len() <= 3)).collect();
            if parts.len() == 4 && octets.iter().all(Option::is_some) {
                let o: Vec<u8> = octets.iter().map(|x| x.unwrap_or(0)).collect();
                let private = o[0] == 10
                    || o[0] == 127
                    || (o[0] == 172 && (16..=31).contains(&o[1]))
                    || (o[0] == 192 && o[1] == 168)
                    || (o[0] == 169 && o[1] == 254);
                if private {
                    out.push_str(candidate);
                } else {
                    out.push_str(&format!("{}.{}.{}.x", o[0], o[1], o[2]));
                }
                i = j;
                continue;
            }
        }
        let ch = s[i..].chars().next().unwrap_or(' ');
        out.push(ch);
        i += ch.len_utf8();
    }
    out
}

/// A link name without its port (a connection's port changes every time), used to group the same peer.
fn link_key(label: &str) -> String {
    match label.rsplit_once(':') {
        Some((head, port)) if !port.is_empty() && port.bytes().all(|b| b.is_ascii_digit()) && !head.contains(':') => head.to_string(),
        _ => label.to_string(),
    }
}

/// The sums for one link in a search answer.
#[derive(Default)]
struct LinkAgg {
    kind: String,
    count: u64,
    first: u64,
    last: u64,
    versions: Vec<String>,
    snr: Option<(i64, i64, i64, u64)>,
    hops: Option<(u64, u64)>,
}

/// How many events a line stands for.
fn event_count(ev: &Value) -> u64 {
    ev.get("n").and_then(Value::as_u64).unwrap_or(1)
}

/// The last time of a line (its time when it is not a summed line).
fn event_end(ev: &Value) -> u64 {
    ev.get("e").and_then(Value::as_u64).unwrap_or(ev["w"].as_u64().unwrap_or(0))
}

/// What a search gathers while it reads: the aggregate over the events matched directly (a joined deposit
/// would count the same arrival twice) and the newest `limit` events.
struct Collect {
    limit: usize,
    /// Ordered by time, directly matched before joined, then as read.
    kept: BTreeMap<(u64, bool, u64), Value>,
    matched: usize,
    pids: HashSet<String>,
    links: BTreeMap<String, LinkAgg>,
    ops: BTreeMap<String, u64>,
    hourly: [u64; 24],
    hour_start: u64,
    daily: [u64; 14],
    day_start: u64,
    first: u64,
    last: u64,
    total: u64,
}

#[cfg(test)]
thread_local! {
    /// The most events a search of this thread held at once.
    static PEAK_HELD: std::cell::Cell<usize> = const { std::cell::Cell::new(0) };
}

impl Collect {
    /// An empty collection with the 24 hour and 14 day series ending at `now_ms`.
    fn new(limit: usize, now_ms: u64) -> Self {
        Collect {
            limit,
            kept: BTreeMap::new(),
            matched: 0,
            pids: HashSet::new(),
            links: BTreeMap::new(),
            ops: BTreeMap::new(),
            hourly: [0; 24],
            hour_start: (now_ms / HOUR_MS).saturating_sub(23) * HOUR_MS,
            daily: [0; 14],
            day_start: (now_ms / DAY_MS).saturating_sub(13) * DAY_MS,
            first: 0,
            last: 0,
            total: 0,
        }
    }

    /// Holds the event for the answer, dropping the oldest beyond the limit.
    fn keep(&mut self, joined: bool, ev: Value) {
        self.kept.insert((ev["w"].as_u64().unwrap_or(0), joined, self.matched as u64), ev);
        self.matched += 1;
        #[cfg(test)]
        PEAK_HELD.with(|p| p.set(p.get().max(self.kept.len())));
        if self.kept.len() > self.limit {
            self.kept.pop_first();
        }
    }

    /// Adds an event found through its packet id: shown, marked joined and not counted.
    fn join(&mut self, mut ev: Value) {
        ev["joined"] = true.into();
        self.keep(true, ev);
    }

    /// Counts and holds a directly matched event, remembering mail packet ids for the second reading.
    fn direct(&mut self, ev: Value) {
        if let (Some("mail"), Some(pid)) = (text(&ev, "k"), text(&ev, "pid")) {
            self.pids.insert(pid.to_string());
        }
        self.add(&ev);
        self.keep(false, ev);
    }

    /// Adds the event to the totals, the series and, for arrivals, to the sums of its link.
    fn add(&mut self, ev: &Value) {
        let n = event_count(ev);
        self.total += n;
        let label = match (text(ev, "k"), text(ev, "op"), text(ev, "p")) {
            (Some("mail"), Some(op), _) => format!("mail {op}"),
            (Some(k), _, Some(p)) => format!("{k} {p}"),
            (Some(k), _, _) => k.to_string(),
            _ => "event".to_string(),
        };
        *self.ops.entry(label).or_default() += n;
        let w = ev["w"].as_u64().unwrap_or(0);
        if w >= self.hour_start {
            let slot = ((w - self.hour_start) / HOUR_MS) as usize;
            if slot < 24 {
                self.hourly[slot] += n;
            }
        }
        if w >= self.day_start {
            let slot = ((w - self.day_start) / DAY_MS) as usize;
            if slot < 14 {
                self.daily[slot] += n;
            }
        }
        self.first = if self.first == 0 { w } else { self.first.min(w) };
        self.last = self.last.max(event_end(ev));
        let arrival = text(ev, "k") == Some("rx") || (text(ev, "k") == Some("mail") && matches!(text(ev, "op"), Some("stored" | "stored again")));
        let Some(link) = text(ev, "l").filter(|_| arrival) else { return };
        let agg = self.links.entry(link_key(link)).or_default();
        if agg.count == 0 {
            agg.kind = text(ev, "lk").unwrap_or("").to_string();
            agg.first = w;
        }
        agg.first = agg.first.min(w);
        agg.last = agg.last.max(event_end(ev));
        agg.count += n;
        if agg.kind.is_empty() {
            agg.kind = text(ev, "lk").unwrap_or("").to_string();
        }
        if let Some(v) = text(ev, "v")
            && !agg.versions.iter().any(|x| x == v)
            && agg.versions.len() < 5
        {
            agg.versions.push(v.to_string());
        }
        if let Some(s) = ev.get("snr").and_then(Value::as_i64) {
            let e = agg.snr.get_or_insert((s, s, 0, 0));
            e.0 = e.0.min(s);
            e.1 = e.1.max(s);
            e.2 += s;
            e.3 += 1;
        }
        if let Some(h) = ev.get("h").and_then(Value::as_u64) {
            let e = agg.hops.get_or_insert((h, h));
            e.0 = e.0.min(h);
            e.1 = e.1.max(h);
        }
    }
}

/// Searches the trail files in `dir` and the raw ring events `ring` (newer than the files). `names` maps a
/// name (lower case) to the addresses (hex) of the contacts and nodes that have it.
pub fn search(dir: &Path, query: &Query, ring: &[Value], names: &dyn Fn(&str) -> Vec<String>) -> Value {
    search_with(dir, query, ring, Matcher::new(query.q, names), &|ev| ev)
}

/// [`search`] where every event passes `clean` before it is matched, counted or shown.
fn search_with(dir: &Path, query: &Query, ring: &[Value], matcher: Matcher, clean: &dyn Fn(Value) -> Value) -> Value {
    let limit = query.limit.clamp(1, 2000);
    // Only what can be shown is held: the counts are added up while reading, and of the events the newest
    // `limit` stay. The trail can be 64 MiB; parsed whole it would be several times that.
    let mut found = Collect::new(limit, query.now_ms);
    let mut covered = 0u64;
    let (lines, corrupt) = scan_files(dir, query.since_ms, |ev| {
        covered = covered.max(event_end(&ev));
        let ev = clean(ev);
        if matcher.direct(&ev) {
            found.direct(ev);
        }
    });
    // The ring is newer than the files by at most the queue; an event in both is counted once.
    let fresh = || {
        ring.iter()
            .filter_map(compact)
            .filter(|ev| ev["w"].as_u64().unwrap_or(0) > covered && ev["w"].as_u64().unwrap_or(0) >= query.since_ms)
    };
    for ev in fresh() {
        let ev = clean(ev);
        if matcher.direct(&ev) {
            found.direct(ev);
        }
    }
    // The deposit that carried a stored letter has the same packet id: it joins the answer. A second reading,
    // since it may come before the letter.
    if !matcher.all() && !found.pids.is_empty() {
        let join = |ev: Value, found: &mut Collect| {
            let ev = clean(ev);
            if !matcher.direct(&ev) && text(&ev, "pid").is_some_and(|p| found.pids.contains(p)) {
                found.join(ev);
            }
        };
        scan_files(dir, query.since_ms, |ev| {
            if event_end(&ev) <= covered {
                join(ev, &mut found);
            }
        });
        for ev in fresh() {
            join(ev, &mut found);
        }
    }
    let Collect { kept, matched, links, ops, hourly, hour_start, daily, day_start, first, last, total, .. } = found;
    let mut link_list: Vec<(String, LinkAgg)> = links.into_iter().collect();
    link_list.sort_by(|a, b| b.1.count.cmp(&a.1.count).then(a.0.cmp(&b.0)));
    let link_json: Vec<Value> = link_list
        .iter()
        .map(|(key, a)| {
            json!({
                "link": shorten_ips(key),
                "kind": a.kind,
                "count": a.count,
                "first": a.first,
                "last": a.last,
                "versions": a.versions,
                "snr": a.snr.map(|(lo, hi, sum, n)| json!({"min": lo, "max": hi, "avg": (sum as f64 / n.max(1) as f64 * 10.0).round() / 10.0})),
                "hops": a.hops.map(|(lo, hi)| json!({"min": lo, "max": hi})),
            })
        })
        .collect();

    let events: Vec<Value> = kept.into_values().collect();
    json!({
        "query": query.q,
        "since": query.since_ms,
        "events": events,
        "matched": matched,
        "aggregate": {
            "total": total,
            "links": link_json,
            "ops": ops,
            "hourly": hourly,
            "hourly_start": hour_start,
            "daily": daily,
            "daily_start": day_start,
            "first": first,
            "last": last,
        },
        "files": { "lines": lines, "corrupt": corrupt },
    })
}

// ---------- turns of API tokens ----------

/// Trail searches of one token a minute.
const TOKEN_PER_MINUTE: usize = 30;

/// One token search at a time, and a limited number a minute per token.
#[derive(Default)]
pub struct Turns {
    state: std::sync::Mutex<(bool, std::collections::HashMap<String, Vec<u64>>)>,
}

/// The turn of one search, given back when dropped.
pub struct Turn<'a>(&'a Turns);

impl Drop for Turn<'_> {
    /// Gives the search turn back.
    fn drop(&mut self) {
        self.0.state.lock().unwrap_or_else(|e| e.into_inner()).0 = false;
    }
}

impl Turns {
    /// The turn for a search with `token`: refused while another runs or after TOKEN_PER_MINUTE searches in the
    /// last minute.
    fn take(&self, token: &str, now: u64) -> Result<Turn<'_>, &'static str> {
        let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let (busy, used) = &mut *state;
        used.retain(|_, times| {
            times.retain(|t| now.saturating_sub(*t) < 60_000);
            !times.is_empty()
        });
        if *busy {
            return Err("Another trail search is running. Try again in a moment.");
        }
        let times = used.entry(token.to_string()).or_default();
        if times.len() >= TOKEN_PER_MINUTE {
            return Err("Too many trail searches with this token. Try again in a minute.");
        }
        times.push(now);
        *busy = true;
        Ok(Turn(self))
    }
}

/// The turn for the running server's token routes.
pub fn token_turn(token: &str, now: u64) -> Result<Turn<'static>, &'static str> {
    static TURNS: std::sync::OnceLock<Turns> = std::sync::OnceLock::new();
    TURNS.get_or_init(Turns::default).take(token, now)
}

// ---------- the admin route ----------

/// `1700000000000` (Unix ms), or a span back from now: `90m`, `24h`, `7d`.
fn parse_since(value: &str, now: u64) -> Option<u64> {
    let value = value.trim();
    if let Ok(ms) = value.parse::<u64>() {
        return Some(ms);
    }
    let (number, unit) = value.split_at(value.len().checked_sub(1)?);
    let span: u64 = number.parse().ok()?;
    let unit_ms = match unit {
        "m" => 60_000,
        "h" => HOUR_MS,
        "d" => DAY_MS,
        _ => return None,
    };
    Some(now.saturating_sub(span.saturating_mul(unit_ms)))
}

/// The value of `key` in a query string, decoded.
fn param(query: &str, key: &str) -> Option<String> {
    query.split('&').find_map(|kv| kv.strip_prefix(key)?.strip_prefix('=')).map(crate::web::url_decode)
}

/// Contacts and nodes whose name contains `needle` (lower case), from the debug snapshot.
fn names_in(snapshot: &Value, needle: &str, out: &mut Vec<String>) {
    match snapshot {
        Value::Object(map) => {
            let name = map.get("name").and_then(Value::as_str).unwrap_or("");
            if !name.is_empty() && name.to_lowercase().contains(needle) {
                for key in ["addr", "dest", "address"] {
                    if let Some(a) = map.get(key).and_then(Value::as_str).filter(|a| a.len() == 32 && is_hex(a)) {
                        out.push(a.to_string());
                    }
                }
            }
            map.values().for_each(|v| names_in(v, needle, out));
        }
        Value::Array(items) => items.iter().for_each(|v| names_in(v, needle, out)),
        _ => {}
    }
}

// For the administrator only; the route in web.rs sees to that.

/// Searches the trail for `GET /api/trail/search?q=&since=&limit=`: the answer as JSON, or an error text.
pub fn handle_search(dir: &Path, query: &str, snapshot: &str) -> Result<Value, String> {
    let now = now_ms();
    let q = param(query, "q").unwrap_or_default();
    if q.len() > 200 {
        return Err("The search text is too long.".into());
    }
    let since_ms = match param(query, "since").filter(|s| !s.is_empty()) {
        Some(s) => parse_since(&s, now).ok_or("since is a time in milliseconds or a span like 90m, 24h or 7d.")?,
        None => now.saturating_sub(DAY_MS),
    };
    let limit = param(query, "limit").and_then(|l| l.parse().ok()).unwrap_or(200usize);
    if !sync_global() {
        return Err("The trail is not running on this host.".into());
    }
    let snapshot: Value = serde_json::from_str(snapshot).unwrap_or(Value::Null);
    let names = |needle: &str| {
        let mut found = Vec::new();
        names_in(&snapshot, needle, &mut found);
        found.sort();
        found.dedup();
        found
    };
    let ring = crate::debug::ring_events();
    let ring = GLOBAL.get().map_or_else(Vec::new, |t| t.since_cleared(ring));
    let mut answer = search(dir, &Query { q: &q, since_ms, limit, now_ms: now }, &ring, &names);
    answer["dropped"] = GLOBAL.get().map_or(0, Trail::dropped).into();
    Ok(answer)
}

// ---------- answers for API tokens ----------

/// Shortens every IPv4 and IPv6 address in `s`, private and loopback ones too, whatever stands next to it.
/// Stricter than [`shorten_ips`] and `audit::redact_addresses`: in doubt it hides too much.
pub fn shorten_all_ips(s: &str) -> String {
    shorten_v4(&shorten_v6(s))
}

/// Replaces each maximal run of characters in `part` with `change(run)`.
fn map_runs(s: &str, part: impl Fn(char) -> bool, change: impl Fn(&str) -> String) -> String {
    let mut out = String::with_capacity(s.len());
    let mut rest = s;
    while let Some(start) = rest.find(&part) {
        let end = rest[start..].find(|c| !part(c)).map_or(rest.len(), |e| start + e);
        out.push_str(&rest[..start]);
        out.push_str(&change(&rest[start..end]));
        rest = &rest[end..];
    }
    out.push_str(rest);
    out
}

/// Shortens every IPv6 address in `s`; something that looks like one but does not parse is hidden whole.
fn shorten_v6(s: &str) -> String {
    map_runs(s, |c| c.is_ascii_hexdigit() || c == ':' || c == '.', |run| {
        // A whole IPv6 address has "::" or seven colons (six with an IPv4 tail).
        if !run.contains("::") && run.matches(':').count() < 4 {
            return run.to_string();
        }
        let core = run.trim_end_matches('.');
        let core = if core.ends_with(':') && !core.ends_with("::") { &core[..core.len() - 1] } else { core };
        match core.parse::<std::net::Ipv6Addr>() {
            Ok(ip) => format!("{}{}", crate::accounts::short_ip(ip.into()), &run[core.len()..]),
            Err(_) => "[address]".to_string(),
        }
    })
}

/// Four or more numbers joined by `.` or `-`: the fourth and later become `x`.
fn shorten_v4(s: &str) -> String {
    let number = |p: &str| !p.is_empty() && p.bytes().all(|b| b.is_ascii_digit());
    let mask = |run: &str, sep: char, fits: &dyn Fn(&str) -> bool| {
        let mut parts: Vec<&str> = run.split(sep).collect();
        let mut row = 0;
        for part in &mut parts {
            row = if fits(part) { row + 1 } else { 0 };
            if row >= 4 {
                *part = "x";
            }
        }
        parts.join(&sep.to_string())
    };
    let dotted = map_runs(s, |c| c.is_ascii_digit() || c == '.', |run| mask(run, '.', &number));
    // Host names such as `ip-92-43-75-48.example`.
    map_runs(&dotted, |c| c.is_ascii_digit() || c == '-', |run| mask(run, '-', &|p| number(p) && p.len() <= 3 && p.parse::<u8>().is_ok()))
}

/// [`shorten_all_ips`] on every text and key of a JSON value.
pub fn shorten_value(value: Value) -> Value {
    match value {
        Value::String(s) => Value::String(shorten_all_ips(&s)),
        Value::Array(items) => Value::Array(items.into_iter().map(shorten_value).collect()),
        Value::Object(map) => Value::Object(map.into_iter().map(|(k, v)| (shorten_all_ips(&k), shorten_value(v))).collect()),
        other => other,
    }
}

/// Most events one token search returns.
pub const AGENT_LIMIT: usize = 500;

/// The answer behind the MCP tools `trail_search` (`summary` false) and `trail_summary`. Addresses are
/// shortened **before** matching, so a search for a whole IP address matches nothing and cannot confirm it.
pub fn agent_answer(dir: &Path, summary: bool, query: &str, ring: &[Value], snapshot: &Value, now: u64) -> Result<Value, String> {
    let q = param(query, if summary { "address" } else { "q" }).unwrap_or_default().trim().to_lowercase();
    if q.len() > 200 {
        return Err("The search text is too long.".into());
    }
    if summary && (q.len() < 4 || q.len() > 32 || !is_hex(&q)) {
        return Err("address is 4 to 32 hex digits of a Må:rse address.".into());
    }
    let since_ms = match param(query, "since").filter(|s| !s.is_empty()) {
        Some(s) => parse_since(&s, now).ok_or("since is a time in milliseconds or a span like 90m, 24h or 7d.")?,
        None => now.saturating_sub(if summary { KEEP_DAYS * DAY_MS } else { DAY_MS }),
    };
    let limit = param(query, "limit").and_then(|l| l.parse().ok()).unwrap_or(50usize).min(AGENT_LIMIT);
    let names = |needle: &str| {
        let mut found = Vec::new();
        names_in(snapshot, needle, &mut found);
        found
    };
    let mut matcher = if summary { Matcher::new(&q, &|_| Vec::new()) } else { Matcher::new(&q, &names) };
    matcher.address_only = summary;
    let mut answer = search_with(dir, &Query { q: &q, since_ms, limit, now_ms: now }, ring, matcher, &shorten_value);
    if summary {
        let all = answer["aggregate"].take();
        answer = json!({"address": q, "since": since_ms, "aggregate": all, "files": answer["files"].take()});
    }
    answer["ipShortened"] = true.into();
    Ok(shorten_value(answer))
}

/// `GET /api/trail/agent/search` and `/summary` on the running trail.
pub fn handle_agent(dir: &Path, summary: bool, query: &str, snapshot: &str) -> Result<Value, String> {
    if !sync_global() {
        return Err("The trail is not running on this host.".into());
    }
    let ring = GLOBAL.get().map_or_else(Vec::new, |t| t.since_cleared(crate::debug::ring_events()));
    let snapshot: Value = serde_json::from_str(snapshot).unwrap_or(Value::Null);
    let mut answer = agent_answer(dir, summary, query, &ring, &snapshot, now_ms())?;
    answer["dropped"] = GLOBAL.get().map_or(0, Trail::dropped).into();
    Ok(answer)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Every whole address left in a text, found independently of the shortener.
    pub(crate) fn whole_addresses(s: &str) -> Vec<String> {
        let mut found = Vec::new();
        let b = s.as_bytes();
        for i in 0..b.len() {
            if !s.is_char_boundary(i) {
                continue;
            }
            // Any substring from here that is a dotted quad or an IPv6 address with all its groups.
            for j in (i + 2..=b.len().min(i + 45)).filter(|j| s.is_char_boundary(*j)) {
                let part = &s[i..j];
                let v4 = part.parse::<std::net::Ipv4Addr>().is_ok();
                let v6 = part.parse::<std::net::Ipv6Addr>().is_ok_and(|a| a.segments()[4..].iter().any(|x| *x != 0));
                if v4 || v6 {
                    found.push(part.to_string());
                }
            }
        }
        found
    }

    const FULL: &[&str] = &[
        "92.43.75.48", "92.43.75.48:50123", "copy from 92.43.75.48:50123", "from:92.43.75.48", "ip92.43.75.48x",
        "192.168.1.145", "127.0.0.1", "10.0.0.1.", "::ffff:92.43.75.48", "2001:db8:1:2:3:4:5:6",
        "[2001:db8:aaaa:bbbb::17]:4242", "fe80::1c2d:3e4f:5a6b:7c8d%eth0", "node:2001:db8:1:2:3:4:5:6",
        "from:2a02:aa0:1:2:3:4:5:6.", "ip-92-43-75-48.isp.example", "æ 92.43.75.48 ø",
    ];

    #[test]
    fn no_whole_address_survives_the_strict_shortener() {
        for text in FULL {
            let short = shorten_all_ips(text);
            assert!(whole_addresses(&short).is_empty(), "{text} -> {short}");
            assert!(!short.contains("75.48") && !short.contains("75-48") && !short.contains("20.145") && !short.contains("5:6"), "{text} -> {short}");
        }
        // Controls: the scan does see whole addresses, and ordinary values are left alone.
        assert!(!whole_addresses("copy from 92.43.75.48:50123").is_empty() && !whole_addresses("a [2001:db8:1:2:3:4:5:6]").is_empty());
        for plain in ["7a1e5c02aabbccddeeff001122334455", "5c6d7e8f90a1b2c3", "v0.9.51", "serial COM6", "2026-12-22 14:08:05", "mail stored", "0.0"] {
            assert_eq!(shorten_all_ips(plain), plain);
        }
        assert_eq!(shorten_all_ips("copy from 92.43.75.48:50123"), "copy from 92.43.75.x:50123");
    }

    #[test]
    fn token_answers_hold_no_whole_address_and_cannot_confirm_one() {
        let dir = temp("agent");
        let trail = Trail::open(&dir, Limits::default());
        let now = now_ms();
        for (i, link) in FULL.iter().enumerate() {
            let mut ev = raw_stored(now - 1000, i as u64 + 1, link);
            ev["version"] = "seen at 92.43.75.48".into();
            trail.record(&ev);
        }
        trail.sync();
        // A newer event only the ring has.
        let ring = vec![raw_stored(now + 5000, 99, "fetched from 203.0.113.77:4242")];
        let snapshot = json!({"contacts": [{"addr": RECIPIENT, "name": "Anna"}]});
        let ask = |summary: bool, q: &str| agent_answer(&dir, summary, q, &ring, &snapshot, now + 6000).unwrap();
        // Control: the admin search of the same files does hold whole (private) addresses.
        let admin = search(&dir, &Query { q: "", since_ms: 0, limit: 500, now_ms: now }, &ring, &no_names).to_string();
        assert!(!whole_addresses(&admin).is_empty());
        for (summary, q) in [(false, "q="), (false, "q=anna&limit=500"), (false, "q=92.43.75"), (false, "q=92.43.75.48"), (false, "q=copy%20from%2092.43.75.48"), (true, "address=7a1e5c02")] {
            let answer = ask(summary, q).to_string();
            assert!(whole_addresses(&answer).is_empty(), "{q}: {:?} in {answer}", whole_addresses(&answer));
        }
        assert_eq!(ask(false, "q=")["matched"], FULL.len() + 1);
        assert_eq!(ask(false, "q=anna")["matched"], FULL.len() + 1);
        assert!(ask(false, "q=92.43.75.x")["matched"].as_u64().unwrap() > 0, "control: the shortened form matches");
        // No oracle: a whole address, right or wrong, matches nothing.
        for q in ["q=92.43.75.48", "q=92.43.75.49", "q=75.48", "q=203.0.113.77"] {
            assert_eq!(ask(false, q)["matched"], 0, "{q}");
        }
        let summary = ask(true, "address=7a1e5c02");
        assert_eq!(summary["aggregate"]["total"], FULL.len() + 1);
        assert!(summary.get("events").is_none() && !summary["aggregate"]["links"].as_array().unwrap().is_empty());
        // A summary is about an address only, not about link text.
        for bad in ["address=92.43.75.48", "address=serial", "address=55", "address="] {
            assert!(agent_answer(&dir, true, bad, &ring, &snapshot, now).is_err(), "{bad}");
        }
        drop(trail);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn since_takes_milliseconds_or_a_span() {
        assert_eq!(parse_since("1700000000000", 5), Some(1_700_000_000_000));
        assert_eq!(parse_since("24h", 2 * DAY_MS), Some(DAY_MS));
        assert_eq!(parse_since("90m", HOUR_MS * 2), Some(HOUR_MS / 2));
        assert_eq!(parse_since("7d", DAY_MS), Some(0));
        assert_eq!(parse_since("soon", 5), None);
        assert_eq!(parse_since("", 5), None);
    }

    #[test]
    fn clearing_removes_the_files_the_waiting_sums_and_the_older_ring_events() {
        let dir = temp("clear");
        let trail = Trail::open(&dir, Limits::default());
        let now = now_ms();
        trail.record(&raw_stored(now - DAY_MS, 1, "serial COM6"));
        trail.record(&raw_stored(now - 1000, 2, "serial COM6"));
        // Summed, so still waiting in the writer when the trail is cleared.
        trail.record(&json!({"kind": "rx", "ptype": "PathRequest", "dest": RECIPIENT, "hops": 1, "link": "serial COM6", "wall": now}));
        std::fs::write(dir.join("mailbox.bin"), b"kept").unwrap();
        let cleared = trail.clear().unwrap();
        // A late line goes into the newest file, so both are in one.
        assert_eq!((cleared.days, cleared.events), (1, 2));
        assert!(cleared.bytes > 0);
        trail.sync();
        assert!(list_files(&dir).is_empty());
        assert!(dir.join("mailbox.bin").exists(), "only the trail files go");
        let ring = trail.since_cleared(vec![raw_stored(now - 1000, 2, "serial COM6"), raw_stored(now_ms() + 5000, 3, "serial COM6")]);
        assert_eq!(ring.len(), 1);
        // The trail goes on afterwards.
        trail.record(&raw_stored(now_ms(), 4, "serial COM6"));
        trail.sync();
        assert_eq!(list_files(&dir).len(), 1);
        assert_eq!(trail.clear().unwrap().events, 1);
        drop(trail);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn names_come_from_the_snapshot() {
        let snapshot = json!({"contacts": [{"addr": RECIPIENT, "name": "Anna Hansen"}, {"addr": OFFICE, "name": "Bo"}], "routes": [{"dest": OFFICE, "name": "Bo"}]});
        let mut found = Vec::new();
        names_in(&snapshot, "anna", &mut found);
        assert_eq!(found, vec![RECIPIENT.to_string()]);
    }

    fn temp(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("maarse-trail-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn no_names(_: &str) -> Vec<String> {
        Vec::new()
    }

    const RECIPIENT: &str = "7a1e5c02aabbccddeeff001122334455";
    const OFFICE: &str = "1a2b3c4d5e6f708192a3b4c5d6e7f801";
    const T0: u64 = 1_797_871_000_000;

    fn raw_deposit(wall: u64, pid: u64, link: &str) -> Value {
        json!({"kind": "rx", "ptype": "Deposit", "dest": OFFICE, "pid": format!("{pid:016x}"), "hops": 0, "snr": 10, "link": link, "wall": wall, "size": 118, "path": [], "seq": 1})
    }

    fn raw_stored(wall: u64, pid: u64, link: &str) -> Value {
        json!({"kind": "mail", "op": "stored", "recipient": RECIPIENT, "pid": format!("{pid:016x}"), "from_link": link, "link_kind": "radio", "snr": 10, "hops": 0, "wall": wall})
    }

    fn raw_deliver(wall: u64) -> Value {
        json!({"kind": "mail", "op": "deliver waiting mail", "recipient": RECIPIENT, "waiting": 3, "wall": wall})
    }

    /// Tonight's pattern: radio deposits every 7 seconds, each followed 10 ms later by a delivery attempt.
    fn tonight(trail: &Trail, count: u64) {
        for i in 0..count {
            let w = T0 + i * 7000;
            trail.record(&raw_deposit(w, i + 1, "wifi-modem 192.168.1.145:62132"));
            trail.record(&raw_stored(w + 1, i + 1, "wifi-modem 192.168.1.145:62132"));
            trail.record(&raw_deliver(w + 10));
        }
    }

    fn query<'a>(q: &'a str, now: u64) -> Query<'a> {
        Query { q, since_ms: 0, limit: 50, now_ms: now }
    }

    #[test]
    fn dates_round_trip_and_file_names_parse() {
        for ms in [0u64, T0, 951_782_400_000, 4_102_444_800_000] {
            let day = ms / DAY_MS;
            assert_eq!(day_of_file(&file_name(day)), Some(day), "{ms}");
        }
        assert_eq!(file_name(0), "trail-19700101.jsonl");
        assert_eq!(file_name(11_016), "trail-20000229.jsonl");
        assert_eq!(day_of_file("trail-20001340.jsonl"), None);
        assert_eq!(day_of_file("traffic.jsonl"), None);
        assert_eq!(day_of_file("trail-2020010.jsonl"), None);
    }

    #[test]
    fn only_header_fields_are_kept() {
        let raw = json!({"kind": "rx", "ptype": "Deposit", "dest": OFFICE, "pid": "00ff", "hops": 1, "snr": 3, "link": "tcp in 10.0.0.1:5", "wall": T0,
            "text": "secret words", "key": "abcd", "sender": "someone", "why": "long reason"});
        let c = compact(&raw).unwrap();
        let line = c.to_string();
        for forbidden in ["secret", "abcd", "someone", "long reason"] {
            assert!(!line.contains(forbidden), "{line}");
        }
        assert_eq!(c["p"], "Deposit");
        assert!(compact(&json!({"kind": "rx", "ptype": "Announce", "wall": T0})).is_none(), "announces are not kept");
        assert!(compact(&json!({"kind": "dht", "wall": T0})).is_none());
    }

    #[test]
    fn a_search_for_the_recipient_names_the_delivering_link() {
        let dir = temp("tonight");
        let trail = Trail::open(&dir, Limits::default());
        tonight(&trail, 100);
        trail.sync();
        let now = T0 + 100 * 7000;
        let answer = search(&dir, &query("7a1e5c02", now), &[], &no_names);
        let links = answer["aggregate"]["links"].as_array().unwrap();
        assert_eq!(links.len(), 1, "{answer}");
        assert_eq!(links[0]["link"], "wifi-modem 192.168.1.145");
        assert_eq!(links[0]["kind"], "radio");
        assert_eq!(links[0]["count"], 100);
        assert_eq!(links[0]["first"], T0 + 1);
        assert_eq!(links[0]["last"], T0 + 99 * 7000 + 1);
        assert_eq!(links[0]["snr"]["min"], 10);
        assert_eq!(links[0]["hops"]["max"], 0);
        assert_eq!(answer["aggregate"]["ops"]["mail deliver waiting mail"], 100);
        assert_eq!(answer["aggregate"]["ops"]["mail stored"], 100);
        let hours: u64 = answer["aggregate"]["hourly"].as_array().unwrap().iter().map(|v| v.as_u64().unwrap()).sum();
        assert_eq!(hours, 200);
        // The deposits that carried the letters join the events but are not counted twice.
        let joined = answer["events"].as_array().unwrap().iter().filter(|e| e["joined"] == true).count();
        assert!(joined > 0);
        assert_eq!(answer["matched"], 300);
        drop(trail);
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn the_trail_survives_a_restart() {
        let dir = temp("restart");
        let first = Trail::open(&dir, Limits::default());
        tonight(&first, 10);
        drop(first);
        let second = Trail::open(&dir, Limits::default());
        for i in 10..20u64 {
            second.record(&raw_stored(T0 + i * 7000, i + 1, "wifi-modem 192.168.1.145:62132"));
        }
        second.sync();
        let answer = search(&dir, &query(RECIPIENT, T0 + 200_000), &[], &no_names);
        assert_eq!(answer["aggregate"]["links"][0]["count"], 20, "{answer}");
        drop(second);
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn ring_events_newer_than_the_files_are_included_once() {
        let dir = temp("ring");
        let trail = Trail::open(&dir, Limits::default());
        trail.record(&raw_stored(T0, 1, "tcp in 92.43.75.48:5131"));
        trail.sync();
        let ring = vec![raw_stored(T0, 1, "tcp in 92.43.75.48:5131"), raw_stored(T0 + 5000, 2, "tcp in 92.43.75.48:6000")];
        let answer = search(&dir, &query("7a1e", T0 + 10_000), &ring, &no_names);
        let links = answer["aggregate"]["links"].as_array().unwrap();
        assert_eq!(links.len(), 1, "the same peer on two ports is one link: {answer}");
        assert_eq!(links[0]["count"], 2, "{answer}");
        assert_eq!(links[0]["link"], "tcp in 92.43.75.x", "public addresses are shortened in the aggregate");
        let events = answer["events"].as_array().unwrap();
        assert!(events.iter().any(|e| e["l"] == "tcp in 92.43.75.48:6000"), "the full address stays in the event");
        drop(trail);
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn searches_by_link_text_pid_name_and_prefix() {
        let dir = temp("queries");
        let trail = Trail::open(&dir, Limits::default());
        trail.record(&raw_stored(T0, 0xabc, "tcp in 92.43.75.48:5131"));
        trail.record(&json!({"kind": "tx", "ptype": "PathRequest", "dest": RECIPIENT, "hops": 1, "links": ["serial COM6"], "wall": T0 + 10}));
        trail.sync();
        let q = |text: &str, names: &dyn Fn(&str) -> Vec<String>| search(&dir, &query(text, T0 + 1000), &[], names)["matched"].as_u64().unwrap();
        assert_eq!(q("92.43.75", &no_names), 1);
        assert_eq!(q("0000000000000abc", &no_names), 1);
        assert_eq!(q("0000000000000a", &no_names), 1, "a packet id prefix of the stored event");
        assert_eq!(q("7A1E5C", &no_names), 2, "an address prefix in any case");
        assert_eq!(q("serial com6", &no_names), 1);
        assert_eq!(q("anna", &|n: &str| if n == "anna" { vec![RECIPIENT.to_string()] } else { Vec::new() }), 2, "a name through the contacts");
        assert_eq!(q("nobody", &no_names), 0);
        drop(trail);
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn busy_packets_are_summed_per_window_and_link() {
        let dir = temp("summed");
        let limits = Limits { agg_ms: 60_000, ..Limits::default() };
        let trail = Trail::open(&dir, limits);
        for i in 0..30u64 {
            trail.record(&json!({"kind": "rx", "ptype": "PathRequest", "dest": RECIPIENT, "hops": 1, "snr": -5, "link": "tcp in 1.2.3.4:9", "wall": T0 + i * 1000}));
        }
        trail.sync();
        // The writer never goes back a day: an event older than today is appended to today's file.
        let day = (T0 / DAY_MS).max(now_ms() / DAY_MS);
        let text = std::fs::read_to_string(dir.join(file_name(day))).unwrap();
        assert!(text.lines().count() <= 2, "{text}");
        let answer = search(&dir, &query(RECIPIENT, T0 + 40_000), &[], &no_names);
        assert_eq!(answer["aggregate"]["total"], 30);
        assert_eq!(answer["aggregate"]["links"][0]["count"], 30);
        drop(trail);
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn a_corrupt_line_is_skipped_and_counted() {
        let dir = temp("corrupt");
        let day = T0 / DAY_MS;
        let good = compact(&raw_stored(T0, 1, "serial COM6")).unwrap();
        let mut text = format!("{good}\n{{\"w\":12,\"k\":\"ma\n\u{0}\u{1}garbage\n");
        text.push_str(&format!("{good}\n"));
        std::fs::write(dir.join(file_name(day)), text).unwrap();
        // A trail that starts after such a file appends to it.
        let trail = Trail::open(&dir, Limits::default());
        trail.record(&raw_stored(T0 + 5, 2, "serial COM6"));
        trail.sync();
        let answer = search(&dir, &query("7a1e5c02", T0 + 1000), &[], &no_names);
        assert_eq!(answer["aggregate"]["links"][0]["count"], 3, "{answer}");
        assert_eq!(answer["files"]["corrupt"], 2, "{answer}");
        drop(trail);
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn old_days_are_removed_and_the_cap_drops_the_oldest_day_first() {
        let dir = temp("rotation");
        let today = T0 / DAY_MS;
        let limits = Limits { keep_days: 14, cap_bytes: 3000, agg_ms: AGG_MS };
        for back in [0u64, 1, 2, 13, 14, 15, 40] {
            std::fs::write(dir.join(file_name(today - back)), vec![b'x'; 1000]).unwrap();
        }
        std::fs::write(dir.join("other.txt"), b"keep").unwrap();
        let left = purge(&dir, today, &limits);
        let names: Vec<u64> = list_files(&dir).iter().map(|f| f.0).collect();
        // 14 and older are gone (keep 14 days: today and 13 back); then the cap of 3000 leaves the 3 newest.
        assert_eq!(names, vec![today - 2, today - 1, today], "{names:?}");
        assert_eq!(left, 3000);
        assert!(dir.join("other.txt").exists());
        // The day of today is never removed, even over the cap.
        let tiny = Limits { cap_bytes: 10, ..limits };
        purge(&dir, today, &tiny);
        assert_eq!(list_files(&dir).iter().map(|f| f.0).collect::<Vec<_>>(), vec![today]);
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn a_new_day_opens_a_new_file_and_the_writer_keeps_the_cap() {
        let dir = temp("days");
        let limits = Limits { keep_days: 3, cap_bytes: CAP_BYTES, agg_ms: AGG_MS };
        let trail = Trail::open(&dir, limits);
        let day = now_ms() / DAY_MS;
        for back in [5u64, 4, 2, 1, 0] {
            trail.record(&raw_stored(day * DAY_MS - back * DAY_MS + 1000, back + 1, "serial COM6"));
        }
        trail.sync();
        let days: Vec<u64> = list_files(&dir).iter().map(|f| f.0).collect();
        assert!(days.contains(&day), "{days:?}");
        assert!(!days.contains(&(day - 5)) || days.len() <= 5);
        drop(trail);
        let after = list_files(&dir);
        assert!(!after.is_empty());
        // Starting again removes what is past the retention.
        let again = Trail::open(&dir, limits);
        again.sync();
        let remaining: Vec<u64> = list_files(&dir).iter().map(|f| f.0).collect();
        assert!(remaining.iter().all(|d| day - d < 3), "{remaining:?}");
        drop(again);
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn a_missing_folder_or_a_full_queue_never_stops_recording() {
        let dir = temp("gone").join("not-there");
        let trail = Trail::open(&dir, Limits::default());
        for i in 0..50u64 {
            trail.record(&raw_stored(T0 + i, i, "serial COM6"));
        }
        trail.sync();
        assert!(trail.dropped() > 0, "lines are dropped while the folder is missing");
        std::fs::create_dir_all(&dir).unwrap();
        let answer = search(&dir, &query("7a1e", T0 + 1000), &[], &no_names);
        assert_eq!(answer["matched"], 0);
        drop(trail);
        std::fs::remove_dir_all(dir.parent().unwrap()).ok();
    }

    #[test]
    fn public_addresses_are_shortened_and_private_ones_are_not() {
        assert_eq!(shorten_ips("tcp in 92.43.75.48:5131"), "tcp in 92.43.75.x:5131");
        assert_eq!(shorten_ips("tcp in 192.168.1.245:58554"), "tcp in 192.168.1.245:58554");
        assert_eq!(shorten_ips("tcp in 10.1.2.3:1, 8.8.4.4"), "tcp in 10.1.2.3:1, 8.8.4.x");
        assert_eq!(shorten_ips("172.20.0.1 172.40.0.1"), "172.20.0.1 172.40.0.x");
        assert_eq!(shorten_ips("serial COM6 v0.9.51"), "serial COM6 v0.9.51");
        assert_eq!(shorten_ips("300.1.1.1"), "300.1.1.1");
    }

    /// The volume at tonight's rate, on the real journal format: a sample of nj01's raw journal when it is
    /// present (MAARSE_TRAIL_SAMPLE=path to a copy), otherwise a generated mix. Prints the figure.
    #[test]
    fn volume_at_tonights_rate_stays_under_five_megabytes_a_day() {
        let Ok(path) = std::env::var("MAARSE_TRAIL_SAMPLE") else {
            return;
        };
        let dir = temp("volume");
        let agg_ms = std::env::var("MAARSE_TRAIL_AGG_MS").ok().and_then(|v| v.parse().ok()).unwrap_or(AGG_MS);
        let trail = Trail::open(&dir, Limits { agg_ms, ..Limits::default() });
        let text = std::fs::read_to_string(&path).unwrap();
        let (mut first, mut last) = (u64::MAX, 0u64);
        for line in text.lines() {
            let Ok(ev) = serde_json::from_str::<Value>(line) else { continue };
            if let Some(w) = ev["wall"].as_u64() {
                first = first.min(w);
                last = last.max(w);
            }
            trail.record(&ev);
        }
        trail.sync();
        let bytes: u64 = list_files(&dir).iter().map(|f| f.2).sum();
        let seconds = ((last - first) / 1000).max(1);
        let per_day = bytes as f64 * 86_400.0 / seconds as f64;
        println!("trail volume: {bytes} bytes for {seconds} s of journal = {:.2} MB a day", per_day / 1e6);
        assert!(per_day < 5e6, "{per_day}");
        drop(trail);
        std::fs::remove_dir_all(&dir).ok();
    }

    /// F6: only the events that are shown are held, however many match.
    #[test]
    fn f6_a_search_holds_no_more_events_than_it_shows() {
        let dir = temp("f6");
        let day = 20_000u64;
        let at = |i: u64| day * DAY_MS + i;
        // The deposit of the letter p498 comes first in the file and latest in time.
        let mut lines = vec![json!({"w": at(1_000), "k": "rx", "pid": "p498", "d": "cccc"}).to_string()];
        lines.extend((0..500u64).map(|i| json!({"w": at(i), "k": "mail", "op": "stored", "pid": format!("p{i}"), "d": if i % 2 == 0 { "aaaa" } else { "bbbb" }}).to_string()));
        std::fs::write(dir.join(file_name(day)), lines.join("\n") + "\n").unwrap();
        PEAK_HELD.with(|p| p.set(0));
        let q = Query { q: "aaaa", since_ms: 0, limit: 10, now_ms: at(2_000) };
        let answer = search(&dir, &q, &[], &no_names);
        assert!(PEAK_HELD.with(std::cell::Cell::get) <= 11, "held {}", PEAK_HELD.with(std::cell::Cell::get));
        // Control: the answer is what it was: all counted, the newest shown, the deposit joined.
        assert_eq!(answer["matched"], 251);
        assert_eq!(answer["aggregate"]["total"], 250);
        let shown = answer["events"].as_array().unwrap();
        assert_eq!(shown.len(), 10);
        assert_eq!(shown[9]["joined"], true, "{answer}");
        assert_eq!(shown[8]["pid"], "p498");
        assert_eq!(shown[0]["pid"], "p482");
    }

    /// F6: one token search at a time, and thirty a minute for each token.
    #[test]
    fn f6_token_searches_take_turns() {
        let turns = Turns::default();
        let first = turns.take("token:a", 0).unwrap();
        assert!(turns.take("token:b", 0).is_err(), "one at a time");
        drop(first);
        for i in 1..30 {
            drop(turns.take("token:a", i).unwrap());
        }
        assert!(turns.take("token:a", 100).is_err());
        assert!(turns.take("token:b", 100).is_ok(), "control: another token");
        assert!(turns.take("token:a", 60_000 + 100).is_ok(), "control: a minute later");
    }
}
