//! The backbone side of "one dashboard over several backbones" (work package 3A of the dashboard redesign;
//! design in `docs/maybe/dashboard-concept.md`, notes in `docs/maybe/dashboard-3a-notes.md`, formats in
//! `docs/reference/hub-feed.md`).
//!
//! A *hub* is another `maarse-server` that shows this backbone. This module is what the backbone that is
//! seen offers:
//!
//! * [`Hubs`]: the credential list (one entry per hub, each with its own ceiling), the pairing code (one at a
//!   time, 15 minutes, once, revocable), the ceiling with its time limit, and the replay memory of commands.
//! * [`server`]: the separate TLS port (default 4344) with a pinned certificate from this server's own small
//!   certificate authority, and the requests a hub may make (pair, feed, read, command, lower, disconnect).
//! * [`feed`]: the signed read-only feed. [`commands`]: the signed remote commands, checked against the ceiling
//!   and written to this server's audit chain with the hub user's name. [`exec`]: what a command really does.
//! * [`api`]: the dashboard routes under `/api/backbones/` (list, make a pairing code, change a ceiling,
//!   revoke).
//!
//! Two keys must both turn for a remote action: the person's group on the hub's matrix (checked on the hub) and
//! the ceiling granted here (checked here, for every command, whatever the hub claims).

pub mod api;
pub mod commands;
pub mod exec;
pub mod feed;
pub mod read;
pub mod server;

use crate::audit::{self, Entry};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use subtle::ConstantTimeEq;

/// The credential list (hashes and public keys only; the data folder is private).
pub const FILE: &str = "hub-credentials.json";
/// A pairing code works for this long, and once.
pub const PAIRING_SECS: u64 = 15 * 60;
/// Wrong pairing secrets tolerated from one address before that address is refused for [`PAIRING_SECS`].
/// A wrong secret never cancels the pending code, so a stranger cannot take the code away from its owner.
pub const MAX_PAIR_FAILURES: u32 = 5;
/// At most this many hubs may see this backbone.
pub const MAX_HUBS: usize = 16;
/// Nonces are remembered this long (twice the command window plus a margin).
pub const NONCE_KEEP_SECS: u64 = 180;
/// A command older than this (or this far in the future) is refused.
pub const COMMAND_WINDOW_SECS: u64 = 60;
/// A raise without a stated duration lasts this long.
pub const DEFAULT_RAISE_SECS: u64 = 3600;
/// Failed credential checks tolerated per address and minute.
pub const AUTH_FAILURES_PER_MINUTE: u32 = 20;

/// The system clock in Unix seconds.
pub fn unix_now() -> u64 {
    audit::unix_now()
}

/// Lowercase hex of the bytes.
pub fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

/// The bytes of a hex text; `None` if it has an odd length or another character.
pub fn from_hex(text: &str) -> Option<Vec<u8>> {
    if text.len() % 2 != 0 || !text.is_ascii() {
        return None;
    }
    (0..text.len() / 2).map(|i| u8::from_str_radix(&text[2 * i..2 * i + 2], 16).ok()).collect()
}

/// This many random bytes from the system generator, as hex.
pub fn random_hex(bytes: usize) -> String {
    use rand_core::RngCore;
    let mut b = vec![0u8; bytes];
    rand_core::OsRng.fill_bytes(&mut b);
    hex(&b)
}

/// The SHA-256 of a text, as hex.
pub fn sha256_hex(text: &str) -> String {
    hex(&Sha256::digest(text.as_bytes()))
}

/// Starts the hub service of a server: reads the signing seed from the node's `identity.key` (the first 32 bytes
/// are the Ed25519 seed). A server without a readable key has no hub service.
pub fn start_from_identity(dir: &Path, bind: Option<std::net::SocketAddr>, public_host: Option<String>, address: &[u8; 16]) {
    match std::fs::read(dir.join("identity.key")).ok().filter(|k| k.len() == 64).and_then(|k| <[u8; 32]>::try_from(&k[..32]).ok()) {
        Some(seed) => {
            server::start(dir, bind, public_host, seed, &hex(address));
        }
        None => crate::settings::report("  Hub feed: no identity key, so no hub can see this backbone", true),
    }
}

/// A name that is safe in a pairing code, a list and the audit log: letters, digits, space, dot, dash, underscore.
pub fn clean_name(text: &str, max: usize) -> String {
    text.chars().filter(|c| c.is_alphanumeric() || matches!(c, ' ' | '.' | '-' | '_')).take(max).collect::<String>().trim().to_string()
}

// ------------------------------------------------------------------------------------------------------------
// The ceiling
// ------------------------------------------------------------------------------------------------------------

/// What a hub may do here, at most. The order is the order of power.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Ceiling {
    /// Paired, but the hub may do nothing, not even read the feed.
    None,
    /// The feed (default).
    Read,
    /// The feed and settings changes.
    Settings,
    /// The above, restart and firmware installs.
    RestartFirmware,
    /// The above, and the gateway terminal.
    Everything,
}

impl Ceiling {
    /// The word used for the ceiling in files and requests.
    pub fn id(self) -> &'static str {
        match self {
            Ceiling::None => "none",
            Ceiling::Read => "read",
            Ceiling::Settings => "settings",
            Ceiling::RestartFirmware => "restart_firmware",
            Ceiling::Everything => "everything",
        }
    }

    /// The ceiling named by this word, or `None`.
    pub fn parse(text: &str) -> Option<Ceiling> {
        [Ceiling::None, Ceiling::Read, Ceiling::Settings, Ceiling::RestartFirmware, Ceiling::Everything].into_iter().find(|c| c.id() == text)
    }
}

/// The three kinds of remote action. They match the rows `remote_settings`, `remote_restart_firmware` and
/// `remote_terminal` of the hub's matrix.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ActionClass {
    Settings,
    RestartFirmware,
    Terminal,
}

impl ActionClass {
    /// The lowest ceiling that allows the class.
    pub fn needs(self) -> Ceiling {
        match self {
            ActionClass::Settings => Ceiling::Settings,
            ActionClass::RestartFirmware => Ceiling::RestartFirmware,
            ActionClass::Terminal => Ceiling::Everything,
        }
    }

    /// The row of the hub's matrix that guards the class.
    pub fn row(self) -> crate::access::rows::Row {
        use crate::access::rows::Row;
        match self {
            ActionClass::Settings => Row::RemoteSettings,
            ActionClass::RestartFirmware => Row::RemoteRestartFirmware,
            ActionClass::Terminal => Row::RemoteTerminal,
        }
    }

    /// The word used for the class in answers.
    pub fn id(self) -> &'static str {
        match self {
            ActionClass::Settings => "settings",
            ActionClass::RestartFirmware => "restart_firmware",
            ActionClass::Terminal => "terminal",
        }
    }
}

// ------------------------------------------------------------------------------------------------------------
// The stored credentials
// ------------------------------------------------------------------------------------------------------------

/// One paired hub as it is stored.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct HubRecord {
    pub id: String,
    pub name: String,
    /// How this backbone is named to this hub (from the pairing code).
    #[serde(default)]
    pub label: String,
    /// The hub's Ed25519 public key (hex): commands must be signed by it.
    pub hub_key: String,
    /// SHA-256 (hex) of the credential token. The token itself is stored only on the hub.
    pub token_hash: String,
    pub created: u64,
    pub created_by: String,
    pub ceiling: Ceiling,
    /// When a raised ceiling lowers itself to read only. `None`: until a person lowers it.
    #[serde(default)]
    pub until: Option<u64>,
    #[serde(default)]
    pub last_seen: u64,
    /// The hub's address, shortened.
    #[serde(default)]
    pub last_ip: String,
    #[serde(default)]
    pub last_command: u64,
    /// Set when this side revoked the credential; the record stays so the hub is told why it is refused.
    #[serde(default)]
    pub revoked: Option<u64>,
}

impl HubRecord {
    /// The ceiling that counts right now: a raise that has run out counts as read only.
    pub fn effective(&self, now: u64) -> Ceiling {
        match self.until {
            Some(until) if now >= until && self.ceiling > Ceiling::Read => Ceiling::Read,
            _ => self.ceiling,
        }
    }
}

/// A nonce already used by a hub.
#[derive(Clone, Debug, Serialize, Deserialize)]
struct Seen {
    hub: String,
    nonce: String,
    ts: u64,
}

/// What is saved: the hubs and the used nonces.
#[derive(Default, Serialize, Deserialize)]
struct Data {
    hubs: Vec<HubRecord>,
    nonces: Vec<Seen>,
}

/// The pairing code that waits to be used.
struct Pending {
    secret_hash: [u8; 32],
    expires: u64,
    /// How this backbone is named in the code.
    label: String,
    created_by: String,
}

/// The state behind the lock: saved data and the counters kept only in memory.
#[derive(Default)]
struct Inner {
    data: Data,
    pending: Option<Pending>,
    /// Failed credential checks per address: (window start, count).
    failures: HashMap<String, (u64, u32)>,
    /// Wrong pairing secrets per address: (window start, count).
    pair_failures: HashMap<String, (u64, u32)>,
    /// Commands per hub: (window start, count).
    commands: HashMap<String, (u64, u32)>,
    saved_seen: u64,
}

/// Why a pairing was refused.
#[derive(Debug, PartialEq, Eq)]
pub enum PairError {
    /// No code is pending (never made, used, cancelled or expired).
    NoCode,
    /// The secret is wrong.
    Wrong,
    /// [`MAX_PAIR_FAILURES`] wrong secrets from this address: it has to wait.
    Throttled,
}

/// Why a credential was refused.
#[derive(Debug, PartialEq, Eq)]
pub enum AuthError {
    /// Unknown or wrong credential.
    Bad,
    /// Right credential, but this backbone has revoked it.
    Revoked,
    /// Too many wrong credentials from this address.
    Throttled,
}

/// What a failed pairing try is counted against: an IPv4 address, or the /64 of an IPv6 address.
fn address_group(ip: &str) -> String {
    match ip.parse::<std::net::IpAddr>().map(|a| a.to_canonical()) {
        Ok(std::net::IpAddr::V6(v6)) => {
            let s = v6.segments();
            format!("{:x}:{:x}:{:x}:{:x}::/64", s[0], s[1], s[2], s[3])
        }
        Ok(v4) => v4.to_string(),
        Err(_) => ip.to_string(),
    }
}

/// The credential list of one data folder.
pub struct Hubs {
    dir: PathBuf,
    inner: Mutex<Inner>,
}

/// Locks the mutex, also when a panicking thread has poisoned it.
fn lock<T>(m: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

impl Hubs {
    /// Reads the credential file of the folder; a missing or unreadable file gives an empty list.
    pub fn new(dir: &Path) -> Hubs {
        let data = std::fs::read_to_string(dir.join(FILE)).ok().and_then(|t| serde_json::from_str::<Data>(&t).ok()).unwrap_or_default();
        Hubs { dir: dir.to_path_buf(), inner: Mutex::new(Inner { data, ..Inner::default() }) }
    }

    /// Writes the file, readable only by the owner. A failure is not reported.
    fn save(&self, inner: &Inner) {
        if let Ok(text) = serde_json::to_string_pretty(&inner.data) {
            let _ = std::fs::create_dir_all(&self.dir);
            let _ = crate::private_file::write(&self.dir.join(FILE), text.as_bytes(), true);
        }
    }

    /// Lowers every raise that has run out, writes the audit entry and forgets nonces older than `NONCE_KEEP_SECS`.
    /// Called at the start of the operations on hub records.
    fn sweep(&self, inner: &mut Inner, now: u64) {
        let mut changed = false;
        for hub in inner.data.hubs.iter_mut().filter(|h| h.revoked.is_none()) {
            if hub.until.is_some_and(|u| now >= u && hub.ceiling > Ceiling::Read) {
                let before = hub.ceiling;
                hub.ceiling = Ceiling::Read;
                hub.until = None;
                changed = true;
                audit::record(&self.dir, Entry {
                    actor: "system".into(), via: "system".into(), action: "backbones.hub.ceiling.expired".into(), row: Some("backbones".into()),
                    target: hub.id.clone(), before: json!({"ceiling": before.id()}), after: json!({"ceiling": hub.ceiling.id()}), outcome: "ok".into(),
                    note: format!("the time limit of the raise for hub {} ran out", hub.name), ..Entry::default()
                });
            } else if hub.until.is_some() && hub.ceiling <= Ceiling::Read {
                hub.until = None;
                changed = true;
            }
        }
        inner.data.nonces.retain(|n| now.saturating_sub(n.ts) <= NONCE_KEEP_SECS);
        if changed {
            self.save(inner);
        }
    }

    // ---- pairing ----

    /// Makes the one-time secret of a new pairing code, replacing any pending one. The caller builds the code text.
    pub fn create_pairing(&self, label: &str, created_by: &str, now: u64) -> Result<(String, u64), String> {
        let mut inner = lock(&self.inner);
        self.sweep(&mut inner, now);
        if inner.data.hubs.iter().filter(|h| h.revoked.is_none()).count() >= MAX_HUBS {
            return Err(format!("At most {MAX_HUBS} hubs can see this backbone. Revoke one first."));
        }
        // 128 bits, as the concept says.
        let secret = random_hex(16);
        let expires = now + PAIRING_SECS;
        let mut secret_hash = [0u8; 32];
        secret_hash.copy_from_slice(&Sha256::digest(secret.as_bytes()));
        inner.pending = Some(Pending { secret_hash, expires, label: label.to_string(), created_by: created_by.to_string() });
        Ok((secret, expires))
    }

    /// Cancels the pending code. True when there was one.
    pub fn cancel_pairing(&self) -> bool {
        lock(&self.inner).pending.take().is_some()
    }

    /// The pending code, without its secret: (expires, label, made by).
    pub fn pending(&self, now: u64) -> Option<(u64, String, String)> {
        let mut inner = lock(&self.inner);
        if inner.pending.as_ref().is_some_and(|p| now >= p.expires) {
            inner.pending = None;
        }
        inner.pending.as_ref().map(|p| (p.expires, p.label.clone(), p.created_by.clone()))
    }

    /// Checks the secret a hub at `ip` sent. Right: the code is used up (single use) and its label and maker are returned.
    pub fn take_pairing(&self, secret: &str, ip: &str, now: u64) -> Result<(String, String), PairError> {
        let mut inner = lock(&self.inner);
        let group = address_group(ip);
        inner.pair_failures.retain(|_, (start, _)| now.saturating_sub(*start) < PAIRING_SECS);
        if inner.pair_failures.get(&group).is_some_and(|(_, count)| *count >= MAX_PAIR_FAILURES) {
            return Err(PairError::Throttled);
        }
        if inner.pending.as_ref().is_some_and(|code| now >= code.expires) {
            inner.pending = None;
        }
        let right = inner.pending.as_ref().map(|code| bool::from(Sha256::digest(secret.as_bytes()).as_slice().ct_eq(&code.secret_hash)));
        if right == Some(true) {
            let code = inner.pending.take().expect("checked above");
            return Ok((code.label, code.created_by));
        }
        // A bound on memory against very many addresses; the 128-bit secret does not depend on this throttle.
        if inner.pair_failures.len() >= 4096 {
            inner.pair_failures.clear();
        }
        inner.pair_failures.entry(group).or_insert((now, 0)).1 += 1;
        Err(if right.is_some() { PairError::Wrong } else { PairError::NoCode })
    }

    /// Adds a hub after a good pairing. Returns its id and the token (shown to the hub once).
    pub fn add_hub(&self, name: &str, label: &str, hub_key: &str, created_by: &str, ip: &str, now: u64) -> Result<(String, String), String> {
        let mut inner = lock(&self.inner);
        self.sweep(&mut inner, now);
        if inner.data.hubs.iter().filter(|h| h.revoked.is_none()).count() >= MAX_HUBS {
            return Err(format!("At most {MAX_HUBS} hubs can see this backbone."));
        }
        if inner.data.hubs.iter().any(|h| h.revoked.is_none() && h.hub_key == hub_key) {
            return Err("This hub is already connected. Revoke it first to pair again.".into());
        }
        let id = format!("h{}", random_hex(4));
        let token = format!("{id}.{}", random_hex(32));
        inner.data.hubs.push(HubRecord {
            id: id.clone(), name: name.to_string(), label: label.to_string(), hub_key: hub_key.to_string(), token_hash: sha256_hex(&token), created: now, created_by: created_by.to_string(),
            ceiling: Ceiling::Read, until: None, last_seen: now, last_ip: audit::shorten_ip(ip), last_command: 0, revoked: None,
        });
        self.save(&inner);
        Ok((id, token))
    }

    // ---- credentials ----

    /// Finds the hub a bearer token belongs to. A wrong token counts against the address.
    pub fn authenticate(&self, bearer: &str, ip: &str, now: u64) -> Result<HubRecord, AuthError> {
        let mut inner = lock(&self.inner);
        self.sweep(&mut inner, now);
        let (window, count) = inner.failures.get(ip).copied().unwrap_or((now, 0));
        if now.saturating_sub(window) < 60 && count >= AUTH_FAILURES_PER_MINUTE {
            return Err(AuthError::Throttled);
        }
        let hash = sha256_hex(bearer);
        let found = bearer.split('.').next().and_then(|id| inner.data.hubs.iter().position(|h| h.id == id)).filter(|&i| {
            // Constant time on the hash, so the answer does not say how much of it was right.
            bool::from(inner.data.hubs[i].token_hash.as_bytes().ct_eq(hash.as_bytes()))
        });
        let Some(i) = found else {
            let entry = inner.failures.entry(ip.to_string()).or_insert((now, 0));
            if now.saturating_sub(entry.0) >= 60 {
                *entry = (now, 0);
            }
            entry.1 += 1;
            if inner.failures.len() > 1024 {
                inner.failures.retain(|_, (w, _)| now.saturating_sub(*w) < 60);
            }
            return Err(AuthError::Bad);
        };
        if inner.data.hubs[i].revoked.is_some() {
            return Err(AuthError::Revoked);
        }
        let short = audit::shorten_ip(ip);
        let hub = &mut inner.data.hubs[i];
        hub.last_seen = now;
        hub.last_ip = short;
        let record = hub.clone();
        if now.saturating_sub(inner.saved_seen) >= 60 {
            inner.saved_seen = now;
            self.save(&inner);
        }
        Ok(record)
    }

    /// All hub records, the revoked ones too.
    pub fn list(&self, now: u64) -> Vec<HubRecord> {
        let mut inner = lock(&self.inner);
        self.sweep(&mut inner, now);
        inner.data.hubs.clone()
    }

    /// The record with this id.
    pub fn get(&self, id: &str, now: u64) -> Option<HubRecord> {
        self.list(now).into_iter().find(|h| h.id == id)
    }

    /// Sets the ceiling. `secs`: how long a raise lasts (`None`: until lowered). Returns the record before and after.
    pub fn set_ceiling(&self, id: &str, level: Ceiling, secs: Option<u64>, now: u64) -> Result<(HubRecord, HubRecord), String> {
        let mut inner = lock(&self.inner);
        self.sweep(&mut inner, now);
        let Some(hub) = inner.data.hubs.iter_mut().find(|h| h.id == id && h.revoked.is_none()) else { return Err("No such hub.".into()) };
        let before = hub.clone();
        hub.ceiling = level;
        // A time limit only means something for a ceiling above read only.
        hub.until = if level > Ceiling::Read { secs.map(|s| now + s) } else { None };
        let after = hub.clone();
        self.save(&inner);
        Ok((before, after))
    }

    /// The hub lowers itself to read only (or this side does, with the same effect).
    pub fn lower(&self, id: &str, now: u64) -> Option<(HubRecord, HubRecord)> {
        let before = self.get(id, now).filter(|h| h.revoked.is_none())?;
        if before.ceiling <= Ceiling::Read {
            return Some((before.clone(), before));
        }
        self.set_ceiling(id, Ceiling::Read, None, now).ok()
    }

    /// Revokes the credential. The hub is refused from its next request on.
    pub fn revoke(&self, id: &str, now: u64) -> Option<HubRecord> {
        let mut inner = lock(&self.inner);
        self.sweep(&mut inner, now);
        let hub = inner.data.hubs.iter_mut().find(|h| h.id == id && h.revoked.is_none())?;
        let before = hub.clone();
        hub.revoked = Some(now);
        hub.ceiling = Ceiling::None;
        hub.until = None;
        inner.data.nonces.retain(|n| n.hub != id);
        self.save(&inner);
        Some(before)
    }

    // ---- commands ----

    /// Remembers a nonce and saves it. Fails with `replay` when it was seen before and with `rate` above 30 new commands
    /// from one hub in a minute.
    pub fn use_nonce(&self, hub: &str, nonce: &str, ts: u64, now: u64) -> Result<(), &'static str> {
        let mut inner = lock(&self.inner);
        self.sweep(&mut inner, now);
        if inner.data.nonces.iter().any(|n| n.hub == hub && n.nonce == nonce) {
            return Err("replay");
        }
        let entry = inner.commands.entry(hub.to_string()).or_insert((now, 0));
        if now.saturating_sub(entry.0) >= 60 {
            *entry = (now, 0);
        }
        entry.1 += 1;
        if entry.1 > 30 {
            return Err("rate");
        }
        inner.data.nonces.push(Seen { hub: hub.to_string(), nonce: nonce.to_string(), ts });
        if let Some(h) = inner.data.hubs.iter_mut().find(|h| h.id == hub) {
            h.last_command = now;
        }
        // Written at once: a restart must not make a command usable twice.
        self.save(&inner);
        Ok(())
    }

    // ---- views ----

    /// One hub for the dashboard: no secret, no token hash.
    pub fn view(hub: &HubRecord, now: u64) -> Value {
        let state = if hub.revoked.is_some() { "revoked" } else { "active" };
        json!({
            "id": hub.id, "name": hub.name, "label": hub.label, "state": state,
            "keyFingerprint": hub.hub_key.chars().take(16).collect::<String>(),
            "created": hub.created, "createdBy": hub.created_by,
            "ceiling": hub.ceiling.id(), "effectiveCeiling": hub.effective(now).id(), "until": hub.until,
            "lastSeen": if hub.last_seen == 0 { Value::Null } else { json!(hub.last_seen) }, "lastAddress": hub.last_ip,
            "lastCommand": if hub.last_command == 0 { Value::Null } else { json!(hub.last_command) }, "revoked": hub.revoked,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn dir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("maarse-hubs-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn a_pairing_code_works_once() {
        let hubs = Hubs::new(&dir("once"));
        let (secret, expires) = hubs.create_pairing("nj02", "morgan", 1000).unwrap();
        assert_eq!(secret.len(), 32, "128 bits");
        assert_eq!(expires, 1000 + PAIRING_SECS);
        assert_eq!(hubs.take_pairing(&secret, "10.0.0.1", 1010), Ok(("nj02".into(), "morgan".into())));
        // Negative control: the same secret again.
        assert_eq!(hubs.take_pairing(&secret, "10.0.0.1", 1011), Err(PairError::NoCode));
    }

    #[test]
    fn a_pairing_code_expires_after_fifteen_minutes() {
        let hubs = Hubs::new(&dir("expiry"));
        let (secret, _) = hubs.create_pairing("nj02", "morgan", 1000).unwrap();
        assert_eq!(hubs.take_pairing(&secret, "10.0.0.1", 1000 + PAIRING_SECS), Err(PairError::NoCode), "the last second is already too late");
        let (secret, _) = hubs.create_pairing("nj02", "morgan", 1000).unwrap();
        assert!(hubs.pending(1000 + PAIRING_SECS - 1).is_some());
        // Negative control: one second before the end it still works.
        assert!(hubs.take_pairing(&secret, "10.0.0.1", 1000 + PAIRING_SECS - 1).is_ok());
        let _ = hubs.create_pairing("nj02", "morgan", 1000).unwrap();
        assert!(hubs.pending(1000 + PAIRING_SECS).is_none());
    }

    #[test]
    fn wrong_secrets_block_their_address_and_leave_the_code_alone() {
        let dir = std::env::temp_dir().join(format!("maarse-hubs-pairthrottle-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let hubs = Hubs::new(&dir);
        let (secret, _) = hubs.create_pairing("nj02", "morgan", 1000).unwrap();
        for _ in 0..MAX_PAIR_FAILURES {
            assert_eq!(hubs.take_pairing("00", "203.0.113.9", 1001), Err(PairError::Wrong));
        }
        assert_eq!(hubs.take_pairing(&secret, "203.0.113.9", 1002), Err(PairError::Throttled), "that address has to wait");
        // Another address is not affected and the code is still there.
        assert!(hubs.take_pairing(&secret, "198.51.100.2", 1003).is_ok());
        // One IPv6 /64 is one address; the neighbouring /64 is not.
        let (secret, _) = hubs.create_pairing("nj02", "morgan", 1010).unwrap();
        for i in 0..MAX_PAIR_FAILURES {
            let _ = hubs.take_pairing("00", &format!("2001:db8:1:2::{i}"), 1011);
        }
        assert_eq!(hubs.take_pairing(&secret, "2001:db8:1:2:ffff::1", 1012), Err(PairError::Throttled));
        assert!(hubs.take_pairing(&secret, "2001:db8:1:3::1", 1013).is_ok());
        // Negative control: one wrong secret fewer does not block.
        let (secret, _) = hubs.create_pairing("nj02", "morgan", 1020).unwrap();
        for _ in 0..MAX_PAIR_FAILURES - 1 {
            let _ = hubs.take_pairing("00", "192.0.2.1", 1021);
        }
        assert!(hubs.take_pairing(&secret, "192.0.2.1", 1022).is_ok());
        // The block ends.
        let (secret, _) = hubs.create_pairing("nj02", "morgan", 1001 + PAIRING_SECS).unwrap();
        assert!(hubs.take_pairing(&secret, "203.0.113.9", 1001 + PAIRING_SECS).is_ok());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn a_pairing_code_can_be_cancelled() {
        let hubs = Hubs::new(&dir("cancel"));
        let (secret, _) = hubs.create_pairing("nj02", "morgan", 1000).unwrap();
        assert!(hubs.cancel_pairing());
        assert!(!hubs.cancel_pairing());
        assert_eq!(hubs.take_pairing(&secret, "10.0.0.1", 1001), Err(PairError::NoCode));
    }

    #[test]
    fn credentials_are_checked_and_revoked() {
        let d = dir("auth");
        let hubs = Hubs::new(&d);
        let (id, token) = hubs.add_hub("aarhus", "nj02", &"ab".repeat(32), "morgan", "203.0.113.9", 1000).unwrap();
        let hub = hubs.authenticate(&token, "203.0.113.9", 1001).unwrap();
        assert_eq!(hub.ceiling, Ceiling::Read, "the default ceiling is read only");
        assert_eq!(hub.last_ip, "203.0.113.x", "the stored address is shortened");
        assert_eq!(hubs.authenticate("h00000000.deadbeef", "203.0.113.9", 1001), Err(AuthError::Bad));
        assert_eq!(hubs.authenticate(&format!("{id}.wrong"), "203.0.113.9", 1001), Err(AuthError::Bad));
        // The token is stored only as a hash.
        let file = std::fs::read_to_string(d.join(FILE)).unwrap();
        assert!(!file.contains(&token) && file.contains(&sha256_hex(&token)));
        assert!(hubs.revoke(&id, 1002).is_some());
        assert_eq!(hubs.authenticate(&token, "203.0.113.9", 1003), Err(AuthError::Revoked));
        assert!(hubs.revoke(&id, 1004).is_none(), "revoking twice does nothing");
        // It survives a restart.
        let again = Hubs::new(&d);
        assert_eq!(again.authenticate(&token, "203.0.113.9", 1005), Err(AuthError::Revoked));
    }

    #[test]
    fn many_wrong_credentials_from_one_address_are_throttled() {
        let hubs = Hubs::new(&dir("throttle"));
        let (_, token) = hubs.add_hub("aarhus", "nj02", &"ab".repeat(32), "morgan", "203.0.113.9", 1000).unwrap();
        for _ in 0..AUTH_FAILURES_PER_MINUTE {
            assert_eq!(hubs.authenticate("h1.x", "198.51.100.7", 1001), Err(AuthError::Bad));
        }
        assert_eq!(hubs.authenticate("h1.x", "198.51.100.7", 1002), Err(AuthError::Throttled));
        // Another address is not affected, and the window ends.
        assert!(hubs.authenticate(&token, "203.0.113.9", 1002).is_ok());
        assert_eq!(hubs.authenticate("h1.x", "198.51.100.7", 1002 + 60), Err(AuthError::Bad));
    }

    #[test]
    fn a_time_limited_raise_lowers_itself_and_is_audited() {
        let d = dir("raise");
        let hubs = Hubs::new(&d);
        let (id, _) = hubs.add_hub("aarhus", "nj02", &"ab".repeat(32), "morgan", "203.0.113.9", 1000).unwrap();
        hubs.set_ceiling(&id, Ceiling::RestartFirmware, Some(3600), 2000).unwrap();
        assert_eq!(hubs.get(&id, 5599).unwrap().effective(5599), Ceiling::RestartFirmware);
        // The effective ceiling is read only from the second the limit is reached, without anyone looking.
        assert_eq!(hubs.get(&id, 5599).unwrap().ceiling, Ceiling::RestartFirmware);
        assert_eq!(hubs.get(&id, 5600).unwrap().ceiling, Ceiling::Read);
        assert_eq!(hubs.get(&id, 5600).unwrap().until, None);
        let log = std::fs::read_to_string(d.join(audit::FILE)).unwrap();
        assert!(log.contains("backbones.hub.ceiling.expired"), "{log}");
        // "Until lowered" never expires (negative control).
        hubs.set_ceiling(&id, Ceiling::Settings, None, 6000).unwrap();
        assert_eq!(hubs.get(&id, 6000 + 10 * 86400).unwrap().ceiling, Ceiling::Settings);
        assert_eq!(hubs.lower(&id, 7000).unwrap().1.ceiling, Ceiling::Read);
    }

    #[test]
    fn nonces_are_single_use_and_survive_a_restart() {
        let d = dir("nonce");
        let hubs = Hubs::new(&d);
        let (id, _) = hubs.add_hub("aarhus", "nj02", &"ab".repeat(32), "morgan", "203.0.113.9", 1000).unwrap();
        assert_eq!(hubs.use_nonce(&id, "n1", 1000, 1000), Ok(()));
        assert_eq!(hubs.use_nonce(&id, "n1", 1000, 1001), Err("replay"));
        assert_eq!(Hubs::new(&d).use_nonce(&id, "n1", 1000, 1002), Err("replay"), "also after a restart");
        assert_eq!(hubs.use_nonce(&id, "n2", 1000, 1001), Ok(()), "another nonce is fine");
        // Forgotten after the window (the timestamp check refuses such a command anyway).
        assert_eq!(hubs.use_nonce(&id, "n1", 1000 + 500, 1000 + 500), Ok(()));
    }
}
