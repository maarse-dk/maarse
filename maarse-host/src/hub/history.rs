//! The hub's history of one connected backbone: one row per minute for 7 days, then one row per 10 minutes for
//! 90 days. A minute that was never received has no row (a gap stays a gap; nothing is ever written as zero).
//!
//! Files (`hub-history/<id>.fine` and `.coarse`): fixed-size records, each with a marker and a checksum, so a
//! damaged or cut file loses only the records that are damaged. Files are replaced atomically (temp file, then
//! rename). The total size of all histories has a cap; the oldest day goes first.

use serde_json::{Value, json};
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};

/// The series fields of one minute, in the order of the feed (`byType` is kept in memory only, by the hub), followed by
/// the two gauges the hub stores itself in the newest minute of each feed: `nodesHour` (nodes heard in the last hour)
/// and `radio` (the busiest gateway's radio time in percent of its limit, times 100).
pub const FIELDS: [&str; 21] = [
    "rx", "tx", "rxBytes", "txBytes", "unique", "delivered", "forwarded", "dataSeen", "acksMatched", "routesFound", "announces", "dht", "mail", "invalid", "snrSum", "snrN",
    "radioRx", "backboneRx", "nodes", "nodesHour", "radio",
];
/// `nodes` is a level, not a count: a 10-minute row keeps the highest.
const GAUGE: usize = 18;
pub const NODES_HOUR: usize = 19;
pub const RADIO: usize = 20;
/// A gauge that is not known (written as `null`, ignored when rows are merged).
pub const UNKNOWN: u32 = u32::MAX;

/// Folds field `i` of a second row into a first one: a level keeps the highest, a count is added.
pub fn fold(i: usize, a: u32, b: u32) -> u32 {
    match i {
        NODES_HOUR | RADIO => match (a, b) {
            (UNKNOWN, x) | (x, UNKNOWN) => x,
            (x, y) => x.max(y),
        },
        _ => a.saturating_add(b),
    }
}
pub const FINE_SECS: u32 = 7 * 86_400;
pub const COARSE_SECS: u32 = 90 * 86_400;
pub const COARSE_STEP: u32 = 600;
/// The default cap for all histories together.
pub const DEFAULT_CAP: u64 = 500 * 1024 * 1024;
const MARKER: [u8; 2] = [0xA5, 0x5A];
/// marker 2 + time 4 + 21 fields of 4 + minutes covered 4 + checksum 4.
pub const RECORD: usize = 2 + 4 + FIELDS.len() * 4 + 4 + 4;

/// One minute, or up to ten folded minutes, of the fields in `FIELDS`; `t` is its Unix time in seconds.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Row {
    pub t: u32,
    pub v: [u32; FIELDS.len()],
    /// How many minutes this row covers (1, or up to 10 for a coarse row).
    pub n: u32,
}

impl Row {
    /// From one entry of the feed's `series`. Missing or odd numbers become 0 only inside a row that exists.
    pub fn from_feed(entry: &Value) -> Option<Row> {
        let t = u32::try_from(entry["t"].as_u64()?).ok()?;
        let mut v = [0u32; FIELDS.len()];
        for (i, name) in FIELDS.iter().enumerate().take(NODES_HOUR) {
            v[i] = entry[name].as_u64().unwrap_or(0).min(u32::MAX as u64) as u32;
        }
        (v[NODES_HOUR], v[RADIO]) = (UNKNOWN, UNKNOWN);
        Some(Row { t, v, n: 1 })
    }

    /// Folds another row into this one: `nodes` and the gauges keep the highest, counts are added.
    fn merge(&mut self, other: &Row) {
        for i in 0..FIELDS.len() {
            self.v[i] = if i == GAUGE { self.v[i].max(other.v[i]) } else { fold(i, self.v[i], other.v[i]) };
        }
        self.n += other.n;
    }

    /// The row as an object with `t`, `n` and the named fields; an unknown gauge is `null`.
    pub fn to_json(&self) -> Value {
        let mut map = serde_json::Map::new();
        map.insert("t".into(), json!(self.t));
        map.insert("n".into(), json!(self.n));
        for (i, name) in FIELDS.iter().enumerate() {
            let unknown = matches!(i, NODES_HOUR | RADIO) && self.v[i] == UNKNOWN;
            map.insert((*name).into(), if unknown { Value::Null } else { json!(self.v[i]) });
        }
        Value::Object(map)
    }

    /// The row as one file record with its checksum.
    fn encode(&self) -> Vec<u8> {
        let mut out = Vec::with_capacity(RECORD);
        out.extend_from_slice(&MARKER);
        out.extend_from_slice(&self.t.to_le_bytes());
        for v in self.v {
            out.extend_from_slice(&v.to_le_bytes());
        }
        out.extend_from_slice(&self.n.to_le_bytes());
        let check = fnv(&out);
        out.extend_from_slice(&check.to_le_bytes());
        out
    }

    /// The record at the start of `bytes`; `None` unless the marker and checksum are right.
    fn decode(bytes: &[u8]) -> Option<Row> {
        if bytes.len() < RECORD || bytes[..2] != MARKER || fnv(&bytes[..RECORD - 4]) != u32::from_le_bytes(bytes[RECORD - 4..RECORD].try_into().ok()?) {
            return None;
        }
        let word = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().unwrap());
        let mut v = [0u32; FIELDS.len()];
        for (i, slot) in v.iter_mut().enumerate() {
            *slot = word(6 + i * 4);
        }
        let n = word(6 + FIELDS.len() * 4);
        Some(Row { t: word(2), v, n })
    }
}

/// FNV-1a, the checksum of a record.
fn fnv(bytes: &[u8]) -> u32 {
    bytes.iter().fold(0x811c_9dc5u32, |h, b| (h ^ *b as u32).wrapping_mul(0x0100_0193))
}

/// Reads records out of a file's bytes; a damaged stretch is skipped byte by byte until the next valid record.
pub fn decode_all(bytes: &[u8]) -> (Vec<Row>, usize) {
    let (mut rows, mut skipped, mut at) = (Vec::new(), 0usize, 0usize);
    while at + RECORD <= bytes.len() {
        match Row::decode(&bytes[at..]) {
            Some(row) => {
                rows.push(row);
                at += RECORD;
            }
            None => {
                skipped += 1;
                at += 1;
            }
        }
    }
    (rows, skipped)
}

/// The rows of one backbone by time; `dirty` marks changes not yet saved.
#[derive(Default, Clone)]
pub struct History {
    pub fine: BTreeMap<u32, Row>,
    pub coarse: BTreeMap<u32, Row>,
    pub dirty: bool,
}

impl History {
    /// Adds one minute (a newer answer for the same minute replaces the older, partial one). Refused: minute 0, a
    /// time that is not a whole minute, one more than 120 seconds ahead of `now`, and one older than `FINE_SECS`.
    pub fn add(&mut self, row: Row, now: u64) -> bool {
        let now = now.min(u32::MAX as u64) as u32;
        if row.t == 0 || row.t % 60 != 0 || row.t > now.saturating_add(120) || row.t.saturating_add(FINE_SECS) < now {
            return false;
        }
        let mut row = row;
        // A minute that is received again keeps the gauges stored earlier.
        if let Some(old) = self.fine.get(&row.t) {
            for i in [NODES_HOUR, RADIO] {
                if row.v[i] == UNKNOWN {
                    row.v[i] = old.v[i];
                }
            }
        }
        self.fine.insert(row.t, row);
        self.dirty = true;
        true
    }

    /// Folds minutes older than 7 days into 10-minute rows and drops rows older than 90 days.
    pub fn compact(&mut self, now: u64) {
        let now = now.min(u32::MAX as u64) as u32;
        let limit = now.saturating_sub(FINE_SECS);
        let old: Vec<u32> = self.fine.range(..limit).map(|(t, _)| *t).collect();
        for t in old {
            if let Some(row) = self.fine.remove(&t) {
                let bucket = t - t % COARSE_STEP;
                match self.coarse.get_mut(&bucket) {
                    Some(existing) => existing.merge(&row),
                    None => {
                        self.coarse.insert(bucket, Row { t: bucket, ..row });
                    }
                }
                self.dirty = true;
            }
        }
        let keep_from = now.saturating_sub(COARSE_SECS);
        let drop: Vec<u32> = self.coarse.range(..keep_from).map(|(t, _)| *t).collect();
        for t in drop {
            self.coarse.remove(&t);
            self.dirty = true;
        }
    }

    /// The size the history takes on disk.
    pub fn bytes(&self) -> u64 {
        ((self.fine.len() + self.coarse.len()) * RECORD) as u64
    }

    /// The time of the oldest row.
    pub fn oldest(&self) -> Option<u32> {
        self.coarse.keys().next().or_else(|| self.fine.keys().next()).copied()
    }

    /// The time of the newest row.
    pub fn newest(&self) -> Option<u32> {
        self.fine.keys().next_back().or_else(|| self.coarse.keys().next_back()).copied()
    }

    /// The rows of `[from, to]` in steps of `step` seconds (60 or 600). Only buckets that have data appear.
    /// A 10-minute step folds minute rows together; a 60 s step cannot use coarse rows and leaves them out.
    pub fn series(&self, from: u32, to: u32, step: u32) -> Vec<Row> {
        let step = if step >= COARSE_STEP { COARSE_STEP } else { 60 };
        let mut out: BTreeMap<u32, Row> = BTreeMap::new();
        let mut put = |row: &Row| {
            let bucket = row.t - row.t % step;
            match out.get_mut(&bucket) {
                Some(existing) => existing.merge(row),
                None => {
                    out.insert(bucket, Row { t: bucket, ..row.clone() });
                }
            }
        };
        if step == COARSE_STEP {
            self.coarse.range(from..=to).for_each(|(_, r)| put(r));
        }
        self.fine.range(from..=to).for_each(|(_, r)| put(r));
        out.into_values().collect()
    }

    /// Removes the oldest calendar day (UTC) of rows. Returns how many rows went.
    pub fn drop_oldest_day(&mut self) -> usize {
        let Some(first) = self.oldest() else { return 0 };
        let end = first - first % 86_400 + 86_400;
        let before = self.fine.len() + self.coarse.len();
        self.fine.retain(|t, _| *t >= end);
        self.coarse.retain(|t, _| *t >= end);
        self.dirty = true;
        before - self.fine.len() - self.coarse.len()
    }

    /// The two files of a backbone: minute rows and 10-minute rows.
    fn paths(dir: &Path, id: &str) -> (PathBuf, PathBuf) {
        (dir.join("hub-history").join(format!("{id}.fine")), dir.join("hub-history").join(format!("{id}.coarse")))
    }

    /// Loads both files; a missing file is empty and a damaged one gives what is readable. Returns how many bytes were skipped.
    pub fn load(dir: &Path, id: &str) -> (History, usize) {
        let (fine_path, coarse_path) = Self::paths(dir, id);
        let mut history = History::default();
        let mut skipped = 0;
        for (path, target) in [(fine_path, &mut history.fine), (coarse_path, &mut history.coarse)] {
            if let Ok(bytes) = std::fs::read(&path) {
                let (rows, bad) = decode_all(&bytes);
                skipped += bad;
                for row in rows {
                    target.insert(row.t, row);
                }
            }
        }
        (history, skipped)
    }

    /// Writes both files, each replaced atomically.
    pub fn save(&mut self, dir: &Path, id: &str) -> std::io::Result<()> {
        let (fine_path, coarse_path) = Self::paths(dir, id);
        std::fs::create_dir_all(dir.join("hub-history"))?;
        for (path, rows) in [(fine_path, &self.fine), (coarse_path, &self.coarse)] {
            let bytes: Vec<u8> = rows.values().flat_map(Row::encode).collect();
            crate::private_file::write(&path, &bytes, true)?;
        }
        self.dirty = false;
        Ok(())
    }

    /// Removes both files of a backbone.
    pub fn delete_files(dir: &Path, id: &str) {
        let (a, b) = Self::paths(dir, id);
        let _ = std::fs::remove_file(a);
        let _ = std::fs::remove_file(b);
    }
}

/// Keeps all histories together under the cap: the oldest day of the history that holds the oldest data goes first.
/// Returns how many rows were dropped.
pub fn enforce_cap(histories: &mut [&mut History], cap: u64) -> usize {
    let mut dropped = 0;
    loop {
        let total: u64 = histories.iter().map(|h| h.bytes()).sum();
        if total <= cap {
            return dropped;
        }
        let Some(oldest) = histories.iter_mut().filter_map(|h| h.oldest().map(|t| (t, h))).min_by_key(|(t, _)| *t).map(|(_, h)| h) else { return dropped };
        let n = oldest.drop_oldest_day();
        if n == 0 {
            return dropped;
        }
        dropped += n;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const DAY: u32 = 86_400;
    const NOW: u64 = 200 * DAY as u64;

    fn row(t: u32, rx: u32, nodes: u32) -> Row {
        let mut v = [0u32; FIELDS.len()];
        v[0] = rx;
        v[GAUGE] = nodes;
        Row { t, v, n: 1 }
    }

    fn temp(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("maarse-hubhist-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        dir
    }

    #[test]
    fn a_record_survives_the_round_trip_and_damage_is_skipped() {
        let a = row(600, 5, 7);
        assert_eq!(Row::decode(&a.encode()), Some(a.clone()));
        let mut bytes = Vec::new();
        for t in [60u32, 120, 180, 240] {
            bytes.extend(row(t, t, 1).encode());
        }
        // Flip a byte in the second record and cut the last one in half: two records remain, in order.
        bytes[RECORD + 10] ^= 0xFF;
        bytes.truncate(bytes.len() - RECORD / 2);
        let (rows, skipped) = decode_all(&bytes);
        assert_eq!(rows.iter().map(|r| r.t).collect::<Vec<_>>(), vec![60, 180]);
        assert!(skipped > 0);
        // Garbage in front does not hide what follows.
        let mut with_junk = vec![1u8, 2, 3, 4, 5];
        with_junk.extend(row(900, 1, 1).encode());
        assert_eq!(decode_all(&with_junk).0.len(), 1);
    }

    #[test]
    fn minutes_older_than_a_week_become_ten_minute_rows_with_the_right_sums() {
        let mut h = History::default();
        let base = 150 * DAY; // a multiple of 600
        // Ten minutes of one bucket; the minute at +180 is missing (a gap). Nodes is a level: the highest stays.
        for (i, (rx, nodes)) in [(1, 5), (2, 6), (3, 9), (0, 0), (5, 8), (6, 7), (7, 7), (8, 7), (9, 7), (10, 7)].into_iter().enumerate() {
            if i != 3 {
                assert!(h.add(row(base + 60 * i as u32, rx, nodes), base as u64 + 1_000));
            }
        }
        assert!(h.add(row(199 * DAY, 4, 1), NOW));
        h.compact(NOW);
        assert_eq!(h.fine.len(), 1, "the recent minute stays");
        let bucket = &h.coarse[&base];
        assert_eq!((bucket.v[0], bucket.v[GAUGE], bucket.n), (1 + 2 + 3 + 5 + 6 + 7 + 8 + 9 + 10, 9, 9), "nine minutes were there, one was a gap");
        // A second compaction does not count anything twice.
        h.compact(NOW);
        assert_eq!(h.coarse[&base].v[0], 51);
        // Ninety days later the bucket is gone.
        h.compact(NOW + 100 * DAY as u64);
        assert!(h.coarse.is_empty());
    }

    #[test]
    fn bad_times_are_refused_and_a_later_answer_replaces_a_partial_minute() {
        let mut h = History::default();
        let now = 1_000_000u64;
        let t = (now / 60 * 60) as u32;
        assert!(!h.add(row(0, 1, 1), now));
        assert!(!h.add(row(t + 7, 1, 1), now), "not a whole minute");
        assert!(!h.add(row(t + 3_600, 1, 1), now), "future");
        assert!(!h.add(row(t - FINE_SECS - 60, 1, 1), now), "older than the fine period");
        assert!(h.add(row(t, 3, 1), now));
        assert!(h.add(row(t, 5, 1), now));
        assert_eq!(h.fine[&t].v[0], 5);
        assert_eq!(h.fine.len(), 1);
    }

    #[test]
    fn series_keeps_gaps_and_folds_to_ten_minutes_on_request() {
        let mut h = History::default();
        let base = 195 * DAY;
        for i in [0u32, 1, 2, 5, 6, 12] {
            h.add(row(base + 60 * i, 10, 4), NOW);
        }
        let minutes = h.series(base, base + 3_600, 60);
        assert_eq!(minutes.iter().map(|r| (r.t - base) / 60).collect::<Vec<_>>(), vec![0, 1, 2, 5, 6, 12], "no row for a minute that has none");
        let ten = h.series(base, base + 3_600, 600);
        assert_eq!(ten.len(), 2);
        assert_eq!((ten[0].v[0], ten[0].n), (50, 5));
        assert_eq!((ten[1].v[0], ten[1].n), (10, 1));
        assert_eq!(ten[0].v[GAUGE], 4, "a level is not summed");
    }

    #[test]
    fn files_are_atomic_survive_restart_and_a_damaged_file_loses_only_the_damage() {
        let dir = temp("files");
        let mut h = History::default();
        let base = 195 * DAY;
        for i in 0..20u32 {
            h.add(row(base + 60 * i, i, 1), NOW);
        }
        h.save(&dir, "bb1").unwrap();
        assert!(!dir.join("hub-history").join("bb1.tmp").exists());
        let (again, skipped) = History::load(&dir, "bb1");
        assert_eq!((again.fine.len(), skipped), (20, 0));
        assert_eq!(again.fine[&(base + 60 * 7)].v[0], 7);
        // Damage the middle of the file.
        let path = dir.join("hub-history").join("bb1.fine");
        let mut bytes = std::fs::read(&path).unwrap();
        for b in &mut bytes[5 * RECORD..6 * RECORD] {
            *b = 0;
        }
        std::fs::write(&path, &bytes).unwrap();
        let (damaged, skipped) = History::load(&dir, "bb1");
        assert_eq!(damaged.fine.len(), 19);
        assert!(skipped > 0 && !damaged.fine.contains_key(&(base + 60 * 5)));
        // Nothing at all is fine too.
        assert!(History::load(&dir, "nobody").0.fine.is_empty());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn the_cap_drops_the_oldest_day_first_across_backbones() {
        let (mut a, mut b) = (History::default(), History::default());
        let now = 144 * DAY as u64;
        // a holds days 140-142, b holds days 141-143, two rows a day each.
        for day in 140..143u32 {
            for i in 0..2 {
                a.add(row(day * DAY + 60 * i, 1, 1), now);
            }
        }
        for day in 141..144u32 {
            for i in 0..2 {
                b.add(row(day * DAY + 60 * i, 1, 1), now);
            }
        }
        assert_eq!((a.bytes(), b.bytes()), (6 * RECORD as u64, 6 * RECORD as u64));
        let cap = 10 * RECORD as u64;
        let dropped = enforce_cap(&mut [&mut a, &mut b], cap);
        assert_eq!(dropped, 2, "one day of a (day 140) is enough");
        assert!(a.oldest().unwrap() >= 141 * DAY);
        assert_eq!(b.oldest().unwrap(), 141 * DAY);
        // A tighter cap goes on with day 141, from both (a first, then b).
        enforce_cap(&mut [&mut a, &mut b], 6 * RECORD as u64);
        assert!(a.bytes() + b.bytes() <= 6 * RECORD as u64);
        assert_eq!(b.newest().unwrap() / DAY, 143, "the newest day is the last to go");
        // An empty cap empties everything and ends.
        enforce_cap(&mut [&mut a, &mut b], 0);
        assert_eq!(a.bytes() + b.bytes(), 0);
    }
}
