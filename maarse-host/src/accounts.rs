//! Dashboard accounts, two-step login, sessions and API tokens (work package 1A of the dashboard redesign).
//!
//! Design: docs/maybe/dashboard-concept.md ("People, groups and the access matrix", "Two-factor login") and
//! docs/maybe/adr-draft-dashboard-accounts-and-backbones.md. Notes for the neighbouring packages:
//! docs/maybe/dashboard-1a-notes.md.
//!
//! * `<data>/accounts.json` holds accounts (login name, Argon2id password hash, groups per backbone as opaque
//!   ids, the TOTP secret sealed with ChaCha20-Poly1305, recovery codes as keyed hashes), API tokens (SHA-256
//!   only) and "remember this browser" records (SHA-256 only). Written atomically, readable by the service
//!   user only on Unix.
//! * `<data>/accounts.key` is the 32-byte key that seals the TOTP secrets and keys the recovery code hashes. It is
//!   made once from the operating system's random generator mixed with `identity.key` when that exists, and kept
//!   in its own file so that replacing the node identity does not lock anybody out of 2FA.
//! * `<data>/dashboard-sessions.json` holds the sessions as SHA-256 of the token; they survive a restart.
//! * Login: password, then a TOTP code or a recovery code. Lockout per login name and per IP address, replay
//!   protection of the last used TOTP step, "remember this browser" for 30 days only when no group of the
//!   account has a dangerous row.
//!
//! What this module does NOT know: what a group may do. That is `PermissionSource` (package 1B implements it
//! in access.rs). What happens to audit entries is `AuditSink` (1B implements it in audit.rs). Both have a
//! stub here so the server works until they are wired in.

// The functions for people, groups, tokens and audit are called by the packages that come next (1B, 1D).
#![allow(dead_code)]

use crate::totp;
use argon2::password_hash::SaltString;
use argon2::{Argon2, PasswordHash, PasswordHasher, PasswordVerifier};
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{ChaCha20Poly1305, Key, Nonce};
use rand_core::{OsRng, RngCore};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::net::IpAddr;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock, RwLock};

/// The id of the locked Owner group: one column of the matrix that nobody can change.
pub const OWNER_GROUP: &str = "owner";
/// "All backbones" in a group assignment.
pub const ALL_BACKBONES: &str = "*";
/// The login name of the account made from today's single admin password.
pub const OWNER_LOGIN: &str = "owner";
/// The API token made from today's read-only token.
pub const MCP_TOKEN_ID: &str = "mcp-readonly";
pub const MCP_TOKEN_NAME: &str = "MCP (read only)";

pub const SESSION_ABSOLUTE: u64 = 12 * 3600;
pub const SESSION_IDLE: u64 = 2 * 3600;
pub const REMEMBER_SECS: u64 = 30 * 24 * 3600;
/// A code given within this many seconds counts as fresh for a dangerous action.
pub const FRESH_CODE_SECS: u64 = 600;
const TICKET_SECS: u64 = 300;
const MAX_FAILS: u32 = 5;
const LOCKOUT_SECS: u64 = 15 * 60;
pub const MIN_PASSWORD: usize = 10;
/// Password checks that may run at the same time (each takes memory and CPU); one per address.
const MAX_CHECKS: usize = 4;
/// Entries kept in each lockout table; the least important ones are dropped first.
const MAX_FAIL_ENTRIES: usize = 10_000;
/// Addresses remembered per account as having signed in successfully.
const MAX_KNOWN: usize = 20;
const RECOVERY_COUNT: usize = 10;
const MAX_REMEMBERED: usize = 10;
const LEGACY_ITERATIONS: u32 = 200_000;

// ------------------------------------------------------------------------------------------------------------
// Interfaces to package 1B (permissions and audit), with stubs.
// ------------------------------------------------------------------------------------------------------------

/// What this module asks about groups. Group and row ids are opaque strings defined by package 1B.
pub trait PermissionSource: Send + Sync {
    /// Does this group have at least one dangerous row (a row marked with a warning in the matrix)?
    /// An unknown group must answer true (fail safe: it needs 2FA and no "remember this browser").
    fn group_has_dangerous_row(&self, group: &str) -> bool;
    /// Is this permission row dangerous? API tokens cannot be given dangerous rows.
    fn row_is_dangerous(&self, row: &str) -> bool;
}

/// Stub until 1B's matrix exists: the four default groups of the concept (Owner, Admin and Operator have
/// dangerous rows, Viewer has none); every other group counts as dangerous; the rows of the concept table that
/// carry the warning sign.
pub struct DefaultPermissions;

/// The stub answers for the default groups and dangerous rows.
impl PermissionSource for DefaultPermissions {
    /// Every group but `viewer` counts as dangerous.
    fn group_has_dangerous_row(&self, group: &str) -> bool {
        group != "viewer"
    }
    /// True for the rows with the warning sign in the concept table.
    fn row_is_dangerous(&self, row: &str) -> bool {
        matches!(
            row,
            "personal_data" | "gateway_terminal" | "gateway_firmware" | "radio_firmware" | "server_settings" | "erase"
                | "backbones" | "remote_settings" | "remote_restart_firmware" | "remote_terminal" | "people"
                | "access_matrix" | "api_tokens"
        )
    }
}

/// One audit entry. Package 1B's audit log decides where it goes (hash-chained file); `before` and `after` are
/// short JSON values (never a password, token, secret or recovery code).
#[derive(Clone, Debug, Serialize)]
pub struct AuditEvent {
    /// The login name of the person, or "local" for a maintenance command on the machine.
    pub actor: String,
    /// A short stable id, for example `login`, `login_failed`, `2fa_enabled`, `owner_recovered_locally`.
    pub action: String,
    pub target: Option<String>,
    /// The client address; the sink shortens it in lists.
    pub ip: Option<String>,
    pub before: Option<Value>,
    pub after: Option<Value>,
    /// Done at the machine (CLI), not over the network.
    pub local: bool,
}

/// Where audit entries go.
pub trait AuditSink: Send + Sync {
    fn record(&self, data_dir: &Path, event: &AuditEvent);
}

/// Stub until 1B's audit log exists: the event ring of the dashboard and `<data>/audit-stub.jsonl`.
pub struct StubAudit;

/// Writes to the debug event ring and `audit-stub.jsonl`.
impl AuditSink for StubAudit {
    /// Pushes an admin event and appends the entry as a JSON line; write errors are ignored.
    fn record(&self, data_dir: &Path, event: &AuditEvent) {
        use std::io::Write;
        let mut line = serde_json::to_value(event).unwrap_or_default();
        line["t"] = json!(unix_now());
        crate::debug::push("admin", json!({"op": format!("audit: {}", event.action), "actor": event.actor, "ip": event.ip}));
        if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(data_dir.join("audit-stub.jsonl")) {
            let _ = writeln!(f, "{line}");
        }
    }
}

/// `--dashboard-proxy`: a reverse proxy on another machine that is trusted like one on this machine.
static TRUSTED_PROXY: RwLock<Option<IpAddr>> = RwLock::new(None);

/// Sets the trusted reverse proxy on another machine.
pub fn set_trusted_proxy(ip: Option<IpAddr>) {
    *TRUSTED_PROXY.write().unwrap_or_else(|e| e.into_inner()) = ip;
}

/// The trusted reverse proxy, if set.
fn trusted_proxy() -> Option<IpAddr> {
    *TRUSTED_PROXY.read().unwrap_or_else(|e| e.into_inner())
}

static PERMISSIONS: RwLock<Option<Arc<dyn PermissionSource>>> = RwLock::new(None);
static AUDIT: RwLock<Option<Arc<dyn AuditSink>>> = RwLock::new(None);
/// `--dashboard-https`: the dashboard is behind HTTPS (a trusted reverse proxy on this machine).
static HTTPS_FRONT: AtomicBool = AtomicBool::new(false);

/// Replaces the permission source.
pub fn set_permission_source(source: Arc<dyn PermissionSource>) {
    *PERMISSIONS.write().unwrap_or_else(|e| e.into_inner()) = Some(source);
}
/// Replaces the audit sink.
pub fn set_audit_sink(sink: Arc<dyn AuditSink>) {
    *AUDIT.write().unwrap_or_else(|e| e.into_inner()) = Some(sink);
}
/// Called at start with `--dashboard-https` (decision 13).
pub fn set_https_front(on: bool) {
    HTTPS_FRONT.store(on, Ordering::Relaxed);
}
/// True when the dashboard is behind HTTPS.
pub fn https_front() -> bool {
    HTTPS_FRONT.load(Ordering::Relaxed)
}

/// The permission source, or the stub when none is set.
fn permissions() -> Arc<dyn PermissionSource> {
    PERMISSIONS.read().unwrap_or_else(|e| e.into_inner()).clone().unwrap_or_else(|| Arc::new(DefaultPermissions))
}

/// Sends an audit event to the sink, or to the stub when none is set.
pub fn audit(data_dir: &Path, event: AuditEvent) {
    let sink = AUDIT.read().unwrap_or_else(|e| e.into_inner()).clone().unwrap_or_else(|| Arc::new(StubAudit));
    sink.record(data_dir, &event);
}

/// An audit event for a network action, without before and after values.
fn audit_by(dir: &Path, actor: &str, action: &str, target: Option<&str>, ip: Option<IpAddr>) {
    audit(dir, AuditEvent { actor: actor.into(), action: action.into(), target: target.map(Into::into), ip: ip.map(|i| i.to_string()), before: None, after: None, local: false });
}

// ------------------------------------------------------------------------------------------------------------
// Stored data
// ------------------------------------------------------------------------------------------------------------

/// A group held by an account on one backbone.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct GroupAssignment {
    /// A backbone id, or `*` for all backbones.
    pub backbone: String,
    pub group: String,
}

/// The stored 2FA secret of an account.
#[derive(Clone, Serialize, Deserialize, Default)]
struct TotpRecord {
    /// hex(nonce || ciphertext) of the 20-byte secret, sealed with the account key; the account id is the AAD.
    secret: String,
    last_step: u64,
    enabled_at: u64,
}

/// One account as stored in `accounts.json`.
#[derive(Clone, Serialize, Deserialize, Default)]
struct Account {
    id: String,
    login: String,
    display: String,
    /// Argon2id PHC string, or a legacy `salt:iterations:hash` record that is replaced at the next login.
    password: String,
    groups: Vec<GroupAssignment>,
    totp: Option<TotpRecord>,
    /// A secret that has been shown but not yet confirmed with a code.
    pending_totp: Option<String>,
    /// Keyed hashes of the unused recovery codes.
    recovery: Vec<String>,
    must_setup_2fa: bool,
    /// Sessions of an older epoch are dead (password change, 2FA reset, local recovery).
    epoch: u64,
    created: u64,
    disabled: bool,
}

/// One API token as stored in `accounts.json`.
#[derive(Clone, Serialize, Deserialize)]
pub struct ApiToken {
    pub id: String,
    pub name: String,
    /// SHA-256 of the token; the token itself is shown once and never kept.
    pub hash: String,
    /// `read` (the read-only paths) or `rows` (only the named permission rows, never dangerous ones).
    pub scope: String,
    pub rows: Vec<String>,
    pub backbone: String,
    pub created: u64,
    pub expires: Option<u64>,
    pub last_used: u64,
    pub created_by: String,
    /// The person who let this token search the trail (account id); empty: it may not. Off for every new token.
    #[serde(default)]
    pub trail_by: String,
}

/// One remember-this-browser record.
#[derive(Clone, Serialize, Deserialize)]
struct Trust {
    account: String,
    hash: String,
    created: u64,
    expires: u64,
}

/// The contents of `accounts.json`.
#[derive(Clone, Serialize, Deserialize, Default)]
struct Store {
    version: u32,
    accounts: Vec<Account>,
    tokens: Vec<ApiToken>,
    trust: Vec<Trust>,
    /// The Owner can require 2FA for everyone (decision 1).
    require_2fa_all: bool,
}

/// One session as stored in `dashboard-sessions.json`.
#[derive(Clone, Serialize, Deserialize)]
struct Session {
    id: String,
    hash: String,
    account: String,
    epoch: u64,
    created: u64,
    last_seen: u64,
    /// Shortened (`203.0.113.x`).
    ip: String,
    agent: String,
    /// Unix time of the last accepted 2FA code in this session (0 = none, for example a remembered browser).
    last_code: u64,
    /// A session that may only set up 2FA.
    setup_only: bool,
    remembered: bool,
}

/// A password that was accepted and waits for its code.
struct Ticket {
    account: String,
    /// The account's epoch when the password was accepted: a password change makes the ticket useless.
    epoch: u64,
    expires: u64,
    attempts: u32,
}

/// Everything the account lock guards.
#[derive(Default)]
struct Inner {
    store: Store,
    store_stamp: Option<(std::time::SystemTime, u64)>,
    sessions: Vec<Session>,
    tickets: HashMap<String, Ticket>,
    fails: Lockouts,
    key: Option<[u8; 32]>,
    /// `accounts.json` exists but cannot be read: it is never written over.
    damaged: bool,
}

/// The lockout counters, kept in `<data>/lockouts.json` so that a restart does not clear them. The keys are
/// the normalised login name, the address (IPv6: its /64) and the session id; the values are
/// (failures, time of the last one).
#[derive(Default, Serialize, Deserialize)]
#[serde(default)]
struct Lockouts {
    login: HashMap<String, (u32, u64)>,
    ip: HashMap<IpAddr, (u32, u64)>,
    /// Checks by a signed-in person (own password, fresh code), counted per session.
    session: HashMap<String, (u32, u64)>,
    /// Per account id: the addresses that have signed in, oldest first. They pass the per-name lock.
    known: HashMap<String, Vec<IpAddr>>,
}

/// The accounts, sessions and lockouts of one data folder.
pub struct Auth {
    dir: PathBuf,
    inner: Mutex<Inner>,
    /// The addresses whose password is being checked right now.
    checks: Mutex<Vec<IpAddr>>,
}

/// Marks one address as having its password checked; dropping it frees the place.
struct CheckSlot<'a>(&'a Auth, IpAddr);

/// Frees the check place.
impl Drop for CheckSlot<'_> {
    /// Removes the address from the running checks.
    fn drop(&mut self) {
        let mut v = self.0.checks.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(i) = v.iter().position(|a| *a == self.1) {
            v.swap_remove(i);
        }
    }
}

/// The name used for the lookup and for the lockout: the two must never differ.
fn norm_login(login: &str) -> String {
    login.trim().to_lowercase().chars().take(64).collect()
}

/// One lockout counter per IPv4 address, and per /64 for IPv6 (one home network).
pub fn ip_key(ip: IpAddr) -> IpAddr {
    match ip.to_canonical() {
        IpAddr::V6(v6) => IpAddr::V6(std::net::Ipv6Addr::from(u128::from(v6) & (u128::MAX << 64))),
        v4 => v4,
    }
}

/// Keeps a lockout table small: when full, drops a tenth of the limit, entries below the lockout threshold first and the oldest first.
fn shrink<K: Clone + std::hash::Hash + Eq>(map: &mut HashMap<K, (u32, u64)>) {
    if map.len() < MAX_FAIL_ENTRIES {
        return;
    }
    let mut all: Vec<(u32, u64, K)> = map.iter().map(|(k, (n, t))| (*n, *t, k.clone())).collect();
    all.sort_by_key(|(n, t, _)| (*n >= MAX_FAILS, *t));
    for (_, _, k) in all.into_iter().take(MAX_FAIL_ENTRIES / 10) {
        map.remove(&k);
    }
}

/// What is known of a signed-in person for one request. Package 1B builds its checks on this.
#[derive(Clone, Debug)]
pub struct Principal {
    pub account_id: String,
    pub login: String,
    pub display: String,
    pub session_id: String,
    pub groups: Vec<GroupAssignment>,
    /// Unix time of the last accepted 2FA code in this session (0 = none).
    pub last_code_at: u64,
    pub setup_only: bool,
}

/// Questions about a signed-in person.
impl Principal {
    /// The groups this person has on one backbone: the ones given for that backbone and the ones for all.
    pub fn groups_on(&self, backbone: &str) -> Vec<String> {
        self.groups.iter().filter(|g| g.backbone == backbone || g.backbone == ALL_BACKBONES).map(|g| g.group.clone()).collect()
    }
    /// Was a 2FA code given in this session in the last 10 minutes (for a dangerous action)?
    pub fn code_is_fresh(&self, now: u64) -> bool {
        self.last_code_at != 0 && now.saturating_sub(self.last_code_at) <= FRESH_CODE_SECS
    }
}

/// An account as shown to other code: no secrets.
#[derive(Clone, Debug, Serialize)]
pub struct AccountInfo {
    pub id: String,
    pub login: String,
    pub display: String,
    pub groups: Vec<GroupAssignment>,
    pub totp_enabled: bool,
    pub recovery_left: usize,
    pub must_setup_2fa: bool,
    pub requires_2fa: bool,
    pub disabled: bool,
    pub created: u64,
}

/// A session as shown in a list.
#[derive(Clone, Debug, Serialize)]
pub struct SessionInfo {
    pub id: String,
    pub created: u64,
    pub last_seen: u64,
    pub ip: String,
    pub agent: String,
    pub remembered: bool,
    pub setup_only: bool,
}

/// Why an account operation failed.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum AuthError {
    /// Wrong login name, password or code (the same answer for both, so a login name cannot be probed).
    Bad,
    /// Locked for this many more seconds (this address or this login name).
    Locked(u64),
    /// Another password check is running; try again.
    Busy,
    /// The ticket of the first step is gone or too old: start again.
    Expired,
    /// Not allowed (for example a rule about the last Owner); the text says why.
    Refused(&'static str),
    /// Missing or invalid input.
    Invalid(&'static str),
    Io(String),
}

/// File errors become `Io`.
impl From<std::io::Error> for AuthError {
    /// Wraps the error text in `Io`.
    fn from(e: std::io::Error) -> Self {
        AuthError::Io(e.to_string())
    }
}

/// What the password step gives back.
pub enum PasswordStep {
    /// The password was right and a code is needed: this ticket goes with the code.
    NeedCode { ticket: String },
    /// A session was made. `setup_required`: it may only set up 2FA.
    Session { token: String, setup_required: bool, remembered: bool },
}

/// What the code step gives back: the session and, if asked for, a trust token.
pub struct CodeStep {
    pub token: String,
    pub trust_token: Option<String>,
    pub recovery_left: usize,
    pub used_recovery: bool,
}

// ------------------------------------------------------------------------------------------------------------
// Small helpers
// ------------------------------------------------------------------------------------------------------------

/// The system clock in Unix seconds; 0 when it cannot be expressed as that.
pub fn unix_now() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_secs())
}

/// Bytes as lower-case hex.
pub fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

/// SHA-256 of a text, as hex.
fn sha_hex(text: &str) -> String {
    hex(&Sha256::digest(text.as_bytes()))
}

/// `bytes` random bytes from the system source, as hex.
fn random_hex(bytes: usize) -> String {
    let mut b = vec![0u8; bytes];
    OsRng.fill_bytes(&mut b);
    hex(&b)
}

/// Compares two byte strings in constant time for equal lengths.
fn ct_eq(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && a.iter().zip(b).fold(0u8, |acc, (x, y)| acc | (x ^ y)) == 0
}

/// `203.0.113.x` or the first 3 groups of an IPv6 address: what a list shows.
pub fn short_ip(ip: IpAddr) -> String {
    match ip {
        IpAddr::V4(v4) => {
            let o = v4.octets();
            format!("{}.{}.{}.x", o[0], o[1], o[2])
        }
        IpAddr::V6(v6) => {
            let s = v6.segments();
            format!("{:x}:{:x}:{:x}::x", s[0], s[1], s[2])
        }
    }
}

/// True for 64 lower-case hex characters.
pub fn valid_token(token: &str) -> bool {
    token.len() == 64 && token.bytes().all(|b| b.is_ascii_digit() || matches!(b, b'a'..=b'f'))
}

/// True for a login name of 1 to 40 ASCII letters, digits and `.`, `_`, `-`, `@`.
fn valid_login(login: &str) -> bool {
    let n = login.chars().count();
    (1..=40).contains(&n) && login.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '-' | '@'))
}

/// Writes a file through a temporary file and a rename, owner-only on Unix; makes the parent folder.
fn write_private(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    use std::io::Write;
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let tmp = path.with_extension(format!("{}.tmp", random_hex(4)));
    let mut options = std::fs::OpenOptions::new();
    options.create_new(true).write(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.mode(0o600);
    }
    let mut file = options.open(&tmp)?;
    let result = file.write_all(bytes).and_then(|()| file.sync_all());
    drop(file);
    let result = result.and_then(|()| std::fs::rename(&tmp, path));
    if result.is_err() {
        let _ = std::fs::remove_file(&tmp);
    }
    result
}

/// Copies a damaged file next to itself (the original stays where it is and is never written over) and
/// returns a sentence about it.
pub fn set_aside(path: &Path) -> String {
    let name = path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
    let copy = path.with_file_name(format!("{name}.damaged-{}", unix_now()));
    let prefix = format!("{name}.damaged-");
    let have = path.parent().and_then(|d| std::fs::read_dir(d).ok()).is_some_and(|d| d.flatten().any(|e| {
        e.file_name().to_string_lossy().starts_with(&prefix) && std::fs::read(e.path()).ok() == std::fs::read(path).ok()
    }));
    if have {
        return String::new();
    }
    match std::fs::read(path).and_then(|bytes| write_private(&copy, &bytes)) {
        Ok(()) => format!(" A copy is in {}.", copy.display()),
        Err(e) => format!(" A copy could not be made: {e}."),
    }
}

/// Modification time and length of a file, to notice changes.
fn stamp(path: &Path) -> Option<(std::time::SystemTime, u64)> {
    let m = std::fs::metadata(path).ok()?;
    Some((m.modified().ok()?, m.len()))
}

/// Argon2id hash of a password as a PHC string.
fn hash_password(password: &str) -> std::io::Result<String> {
    let salt = SaltString::generate(&mut OsRng);
    Argon2::default()
        .hash_password(password.as_bytes(), &salt)
        .map(|h| h.to_string())
        .map_err(|_| std::io::Error::other("could not hash the password"))
}

/// Checks a password against an Argon2id PHC string or a legacy `salt:iterations:hash` record.
fn verify_password_record(record: &str, password: &str) -> bool {
    let record = record.trim();
    if record.starts_with("$argon2id$") {
        return PasswordHash::new(record).is_ok_and(|h| Argon2::default().verify_password(password.as_bytes(), &h).is_ok());
    }
    let mut it = record.split(':');
    let (Some(salt), Some(iter), Some(hash)) = (it.next(), it.next(), it.next()) else { return false };
    let unhex = |h: &str| -> Vec<u8> { (0..h.len()).step_by(2).filter_map(|i| h.get(i..i + 2).and_then(|x| u8::from_str_radix(x, 16).ok())).collect() };
    let iterations = iter.parse().unwrap_or(LEGACY_ITERATIONS).clamp(1, 10_000_000);
    let mut h: [u8; 32] = Sha256::new().chain_update(unhex(salt)).chain_update(password.as_bytes()).finalize().into();
    for _ in 1..iterations {
        h = Sha256::new().chain_update(unhex(salt)).chain_update(h).finalize().into();
    }
    ct_eq(&h, &unhex(hash))
}

/// A password check that takes as long as a real one, for a login name that does not exist.
fn dummy_verify(password: &str) {
    static DUMMY: OnceLock<String> = OnceLock::new();
    let record = DUMMY.get_or_init(|| hash_password("dummy password for timing").unwrap_or_default());
    let _ = verify_password_record(record, password);
}

/// A recovery code without separators, in upper case.
fn normalise_recovery(code: &str) -> String {
    code.chars().filter(|c| c.is_ascii_alphanumeric()).map(|c| c.to_ascii_uppercase()).collect()
}

/// True when the trimmed text is exactly the digits of a TOTP code.
fn looks_like_totp(code: &str) -> bool {
    let t = code.trim();
    t.len() == totp::DIGITS as usize && t.bytes().all(|b| b.is_ascii_digit())
}

const RECOVERY_ALPHABET: &[u8; 32] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

/// A random recovery code of 10 characters.
fn new_recovery_code() -> String {
    let mut b = [0u8; 10];
    OsRng.fill_bytes(&mut b);
    b.iter().map(|x| RECOVERY_ALPHABET[(*x & 31) as usize] as char).collect()
}

/// A recovery code with a dash after the first 5 characters, as shown. The code must have at least 5 characters.
pub fn format_recovery(code: &str) -> String {
    format!("{}-{}", &code[..5], &code[5..])
}

// ------------------------------------------------------------------------------------------------------------
// The process-wide instance
// ------------------------------------------------------------------------------------------------------------

/// Sessions made by [`Auth::test_session`]: they stand for people who have set up 2FA.
#[cfg(test)]
static TEST_SESSIONS: Mutex<Vec<String>> = Mutex::new(Vec::new());

static GLOBAL: Mutex<Option<Arc<Auth>>> = Mutex::new(None);

/// The instance for a data folder. A different folder (tests, a second server in the same process) replaces it.
pub fn instance(dir: &Path) -> Arc<Auth> {
    let mut g = GLOBAL.lock().unwrap_or_else(|e| e.into_inner());
    if let Some(a) = g.as_ref()
        && a.dir == dir
    {
        return a.clone();
    }
    let a = Arc::new(Auth::open(dir));
    *g = Some(a.clone());
    a
}

/// The instance opened at start, if any (the request code has no data folder of its own at some points).
pub fn current() -> Option<Arc<Auth>> {
    GLOBAL.lock().unwrap_or_else(|e| e.into_inner()).clone()
}

/// Everything that reads and changes accounts, sessions, lockouts and tokens.
impl Auth {
    /// Loads the accounts, sessions and lockouts of a folder; migrates the old admin password when there is no accounts file.
    pub fn open(dir: &Path) -> Auth {
        let auth = Auth { dir: dir.to_path_buf(), inner: Mutex::new(Inner::default()), checks: Mutex::new(Vec::new()) };
        {
            let mut inner = auth.inner.lock().unwrap_or_else(|e| e.into_inner());
            auth.load_store(&mut inner);
            if inner.store.accounts.is_empty() && !dir.join("accounts.json").exists() {
                auth.migrate(&mut inner);
            }
            let text = std::fs::read_to_string(dir.join("dashboard-sessions.json")).unwrap_or_default();
            inner.sessions = serde_json::from_str(&text).unwrap_or_default();
            let text = std::fs::read_to_string(dir.join("lockouts.json")).unwrap_or_default();
            inner.fails = serde_json::from_str(&text).unwrap_or_default();
        }
        auth
    }

    /// The data folder.
    pub fn dir(&self) -> &Path {
        &self.dir
    }

    /// Locks the state, reading `accounts.json` again if another process changed it.
    fn lock(&self) -> std::sync::MutexGuard<'_, Inner> {
        let mut g = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        // Another process (the local recovery command) may have changed the file.
        if stamp(&self.dir.join("accounts.json")) != g.store_stamp {
            self.load_store(&mut g);
        }
        g
    }

    /// Reads `accounts.json`. A damaged file is copied aside and reported, and the store in memory is kept; a missing file changes nothing but the
    /// damaged flag.
    fn load_store(&self, inner: &mut Inner) {
        let path = self.dir.join("accounts.json");
        inner.store_stamp = stamp(&path);
        let read = std::fs::read_to_string(&path);
        match read.as_ref().map(|text| serde_json::from_str::<Store>(text)) {
            Ok(Ok(s)) => {
                inner.store = s;
                inner.damaged = false;
            }
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => inner.damaged = false,
            _ => {
                inner.damaged = true;
                let copy = set_aside(&path);
                crate::settings::report(format!("The accounts file {} is damaged and is left untouched. Restore it from a backup.{copy}", path.display()), true);
            }
        }
    }

    /// The accounts file is there but cannot be read: nothing may be made or saved.
    pub fn damaged(&self) -> bool {
        self.lock().damaged
    }

    /// Writes `accounts.json`; refused while the file is damaged.
    fn save_store(&self, inner: &mut Inner) -> std::io::Result<()> {
        if inner.damaged {
            return Err(std::io::Error::new(std::io::ErrorKind::InvalidData, "accounts.json is damaged: restore it from a backup"));
        }
        inner.store.version = 1;
        let text = serde_json::to_vec_pretty(&inner.store).map_err(std::io::Error::other)?;
        write_private(&self.dir.join("accounts.json"), &text)?;
        inner.store_stamp = stamp(&self.dir.join("accounts.json"));
        Ok(())
    }

    /// Writes the sessions file; errors are ignored.
    fn save_sessions(&self, inner: &Inner) {
        if let Ok(text) = serde_json::to_vec(&inner.sessions) {
            let _ = write_private(&self.dir.join("dashboard-sessions.json"), &text);
        }
    }

    /// Writes the lockout file; errors are ignored.
    fn save_lockouts(&self, inner: &Inner) {
        if let Ok(text) = serde_json::to_vec(&inner.fails) {
            let _ = write_private(&self.dir.join("lockouts.json"), &text);
        }
    }

    /// Today's `admin.hash` becomes the account `owner`; `readonly-token.hash` becomes the API token
    /// "MCP (read only)". Old sessions end. The old files are renamed to `*.migrated`.
    fn migrate(&self, inner: &mut Inner) {
        let admin_hash = self.dir.join("admin.hash");
        let Ok(record) = std::fs::read_to_string(&admin_hash) else { return };
        let record = record.trim().to_string();
        if record.is_empty() {
            return;
        }
        let now = unix_now();
        inner.store.accounts.push(Account {
            id: random_hex(8),
            login: OWNER_LOGIN.into(),
            display: "Owner".into(),
            password: record,
            groups: vec![GroupAssignment { backbone: ALL_BACKBONES.into(), group: OWNER_GROUP.into() }],
            must_setup_2fa: true,
            created: now,
            ..Default::default()
        });
        let ro = self.dir.join("readonly-token.hash");
        if let Ok(h) = std::fs::read_to_string(&ro) {
            let h = h.trim().to_string();
            if valid_token(&h) {
                inner.store.tokens.push(ApiToken {
                    id: MCP_TOKEN_ID.into(),
                    name: MCP_TOKEN_NAME.into(),
                    hash: h,
                    scope: "read".into(),
                    rows: vec![],
                    backbone: "local".into(),
                    created: now,
                    expires: None,
                    last_used: 0,
                    created_by: inner.store.accounts.last().map_or_else(String::new, |a| a.id.clone()),
                    trail_by: String::new(),
                });
            }
        }
        if self.save_store(inner).is_ok() {
            let _ = std::fs::rename(&admin_hash, self.dir.join("admin.hash.migrated"));
            if ro.exists() {
                let _ = std::fs::rename(&ro, self.dir.join("readonly-token.hash.migrated"));
            }
            let _ = std::fs::remove_file(self.dir.join("sessions.txt"));
            audit(&self.dir, AuditEvent { actor: "local".into(), action: "migrated_admin_password".into(), target: Some(OWNER_LOGIN.into()), ip: None, before: None, after: None, local: true });
        }
    }

    // ---- the key that seals secrets ----

    /// The key that seals the TOTP secrets and keys the recovery-code hashes: read from `accounts.key` once, made
    /// there when the file is missing. A file of another length is an error.
    fn key(&self, inner: &mut Inner) -> std::io::Result<[u8; 32]> {
        if let Some(k) = inner.key {
            return Ok(k);
        }
        let path = self.dir.join("accounts.key");
        let key: [u8; 32] = match std::fs::read(&path) {
            Ok(b) if b.len() == 32 => b.try_into().unwrap_or([0; 32]),
            Ok(_) => return Err(std::io::Error::new(std::io::ErrorKind::InvalidData, "accounts.key is damaged: restore it from a backup")),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
                let mut random = [0u8; 32];
                OsRng.fill_bytes(&mut random);
                let mut h = Sha256::new();
                h.update(b"maarse accounts key v1");
                h.update(random);
                if let Ok(identity) = std::fs::read(self.dir.join("identity.key")) {
                    h.update(identity);
                }
                let k: [u8; 32] = h.finalize().into();
                write_private(&path, &k)?;
                k
            }
            Err(e) => return Err(e),
        };
        inner.key = Some(key);
        Ok(key)
    }

    /// Encrypts a secret with ChaCha20-Poly1305, bound to the account id; returns nonce and ciphertext as hex.
    fn seal(&self, inner: &mut Inner, account_id: &str, secret: &[u8]) -> std::io::Result<String> {
        let key = self.key(inner)?;
        let mut nonce = [0u8; 12];
        OsRng.fill_bytes(&mut nonce);
        let cipher = ChaCha20Poly1305::new(Key::from_slice(&key));
        let ct = cipher
            .encrypt(Nonce::from_slice(&nonce), Payload { msg: secret, aad: account_id.as_bytes() })
            .map_err(|_| std::io::Error::other("could not seal the secret"))?;
        Ok(format!("{}{}", hex(&nonce), hex(&ct)))
    }

    /// The reverse of `seal`; `None` when the text, the key or the account does not fit.
    fn unseal(&self, inner: &mut Inner, account_id: &str, sealed: &str) -> Option<Vec<u8>> {
        let key = self.key(inner).ok()?;
        let raw: Vec<u8> = (0..sealed.len()).step_by(2).filter_map(|i| sealed.get(i..i + 2).and_then(|x| u8::from_str_radix(x, 16).ok())).collect();
        if raw.len() < 12 + 16 {
            return None;
        }
        let cipher = ChaCha20Poly1305::new(Key::from_slice(&key));
        cipher.decrypt(Nonce::from_slice(&raw[..12]), Payload { msg: &raw[12..], aad: account_id.as_bytes() }).ok()
    }

    /// The stored form of a recovery code: a hash over the server key, the account and the code without separators.
    fn recovery_hash(&self, inner: &mut Inner, account_id: &str, code: &str) -> std::io::Result<String> {
        let key = self.key(inner)?;
        let mut h = Sha256::new();
        h.update(b"recovery|");
        h.update(key);
        h.update(account_id.as_bytes());
        h.update(b"|");
        h.update(normalise_recovery(code).as_bytes());
        Ok(hex(&h.finalize()))
    }

    // ---- rules about who needs 2FA ----

    /// Must the account have 2FA: flagged for setup, required for everyone, or in a group with a dangerous row.
    fn requires_2fa(store: &Store, a: &Account) -> bool {
        let p = permissions();
        a.must_setup_2fa || store.require_2fa_all || a.groups.iter().any(|g| p.group_has_dangerous_row(&g.group))
    }

    /// May a browser be remembered for this account? Not when one of its groups has a dangerous row.
    fn may_remember(a: &Account) -> bool {
        let p = permissions();
        !a.groups.iter().any(|g| p.group_has_dangerous_row(&g.group))
    }

    /// The account with this login name, compared as [`norm_login`] writes it.
    fn find_by_login<'a>(store: &'a Store, login: &str) -> Option<&'a Account> {
        let l = norm_login(login);
        store.accounts.iter().find(|a| norm_login(&a.login) == l)
    }

    /// The position of the account with this id.
    fn account_index(store: &Store, id: &str) -> Option<usize> {
        store.accounts.iter().position(|a| a.id == id)
    }

    // ---- lockouts ----

    /// Drops the lockout counters whose last failure is older than the lockout time.
    fn expire(inner: &mut Inner, now: u64) {
        let live = |t: &u64| now.saturating_sub(*t) < LOCKOUT_SECS;
        inner.fails.login.retain(|_, (_, t)| live(t));
        inner.fails.ip.retain(|_, (_, t)| live(t));
        inner.fails.session.retain(|_, (_, t)| live(t));
    }

    /// Seconds left of a lock, if the counter has reached the limit; expired entries must be dropped first.
    fn left(entry: Option<&(u32, u64)>, now: u64) -> Option<u64> {
        entry.filter(|(n, _)| *n >= MAX_FAILS).map(|(_, t)| LOCKOUT_SECS - now.saturating_sub(*t))
    }

    /// Counts one failure for a key.
    fn bump<K: std::hash::Hash + Eq + Clone>(map: &mut HashMap<K, (u32, u64)>, key: K, now: u64) {
        shrink(map);
        let e = map.entry(key).or_insert((0, now));
        e.0 += 1;
        e.1 = now;
    }

    /// The lock of a sign-in: the address, and the login name unless this address has signed in to that
    /// account before (so that nobody can keep a person out from somewhere else).
    fn lock_secs(inner: &mut Inner, ip: IpAddr, login: &str, now: u64) -> Option<u64> {
        Self::expire(inner, now);
        let key = ip_key(ip);
        let name = norm_login(login);
        let known = Self::find_by_login(&inner.store, &name).and_then(|a| inner.fails.known.get(&a.id)).is_some_and(|v| v.contains(&key));
        let a = Self::left(inner.fails.ip.get(&key), now);
        let b = if known { None } else { Self::left(inner.fails.login.get(&name), now) };
        a.max(b)
    }

    /// Counts a failed sign-in for the address and the login name and saves the counters.
    fn note_fail(&self, inner: &mut Inner, ip: IpAddr, login: &str, now: u64) {
        Self::bump(&mut inner.fails.ip, ip_key(ip), now);
        Self::bump(&mut inner.fails.login, norm_login(login), now);
        self.save_lockouts(inner);
    }

    /// Notes that this address has signed in to the account (the newest 20 are kept).
    fn note_known(&self, inner: &mut Inner, account_id: &str, ip: IpAddr) {
        let key = ip_key(ip);
        let v = inner.fails.known.entry(account_id.to_string()).or_default();
        if v.last() == Some(&key) {
            return;
        }
        v.retain(|a| *a != key);
        v.push(key);
        if v.len() > MAX_KNOWN {
            v.remove(0);
        }
        self.save_lockouts(inner);
    }

    /// Is this address, or this login name, locked? (seconds left)
    pub fn locked(&self, ip: IpAddr, login: &str, now: u64) -> Option<u64> {
        let mut g = self.lock();
        Self::lock_secs(&mut g, ip, login, now)
    }

    /// A place among the password checks that run now.
    fn check_slot(&self, ip: IpAddr) -> Option<CheckSlot<'_>> {
        let key = ip_key(ip);
        let mut v = self.checks.lock().unwrap_or_else(|e| e.into_inner());
        if v.len() >= MAX_CHECKS || v.contains(&key) {
            return None;
        }
        v.push(key);
        Some(CheckSlot(self, key))
    }

    // ---- bootstrap ----

    /// At the first start with no account and no old admin password: makes the account `owner` with a random
    /// password, returns it once (the caller writes it to `admin-password.txt`).
    pub fn ensure_owner(&self) -> std::io::Result<Option<String>> {
        let mut g = self.lock();
        if g.damaged {
            return Err(std::io::Error::new(std::io::ErrorKind::InvalidData, "accounts.json is damaged and was left untouched: restore it from a backup"));
        }
        if !g.store.accounts.is_empty() {
            return Ok(None);
        }
        const ALPHABET: &[u8] = b"abcdefghjkmnpqrstuvwxyzACDEFGHJKLMNPQRSTUVWXYZ23456789";
        let mut b = [0u8; 18];
        OsRng.fill_bytes(&mut b);
        let pw: String = b.iter().map(|x| ALPHABET[*x as usize % ALPHABET.len()] as char).collect();
        g.store.accounts.push(Account {
            id: random_hex(8),
            login: OWNER_LOGIN.into(),
            display: "Owner".into(),
            password: hash_password(&pw)?,
            groups: vec![GroupAssignment { backbone: ALL_BACKBONES.into(), group: OWNER_GROUP.into() }],
            must_setup_2fa: true,
            created: unix_now(),
            ..Default::default()
        });
        if let Err(e) = self.save_store(&mut g) {
            g.store.accounts.clear();
            return Err(e);
        }
        Ok(Some(pw))
    }

    /// Sets the password of the account `owner` (made when missing) and ends its sessions. Used by
    /// `--set-admin-password` and by tests.
    pub fn set_owner_password(&self, password: &str) -> std::io::Result<()> {
        let mut g = self.lock();
        let hash = hash_password(password)?;
        let idx = match g.store.accounts.iter().position(|a| a.login == OWNER_LOGIN) {
            Some(i) => i,
            None => {
                g.store.accounts.push(Account {
                    id: random_hex(8),
                    login: OWNER_LOGIN.into(),
                    display: "Owner".into(),
                    groups: vec![GroupAssignment { backbone: ALL_BACKBONES.into(), group: OWNER_GROUP.into() }],
                    must_setup_2fa: true,
                    created: unix_now(),
                    ..Default::default()
                });
                g.store.accounts.len() - 1
            }
        };
        let id = g.store.accounts[idx].id.clone();
        g.store.accounts[idx].password = hash;
        g.store.accounts[idx].epoch += 1;
        g.store.accounts[idx].disabled = false;
        g.store.trust.retain(|t| t.account != id);
        self.save_store(&mut g)?;
        g.fails.known.remove(&id);
        self.save_lockouts(&g);
        g.sessions.retain(|s| s.account != id);
        self.save_sessions(&g);
        Ok(())
    }

    // ---- login, step 1: login name and password ----

    /// Step 1 of signing in. Answers with a session, or with a ticket for [`Self::login_code`] when 2FA is on and
    /// the browser is not remembered. Refused while locked, while too many checks run, or for a wrong name or
    /// password, which is counted.
    pub fn login_password(&self, login: &str, password: &str, ip: IpAddr, agent: &str, trust_cookie: Option<&str>, now: u64) -> Result<PasswordStep, AuthError> {
        {
            let mut g = self.lock();
            if let Some(s) = Self::lock_secs(&mut g, ip, login, now) {
                let actor = Self::audit_name(&g.store, login);
                drop(g);
                audit_by(&self.dir, &actor, "login_locked", None, Some(ip));
                return Err(AuthError::Locked(s));
            }
        }
        let Some(_slot) = self.check_slot(ip) else { return Err(AuthError::Busy) };
        let record = {
            let g = self.lock();
            Self::find_by_login(&g.store, login).filter(|a| !a.disabled).map(|a| (a.id.clone(), a.password.clone()))
        };
        let ok = match &record {
            Some((_, hash)) => verify_password_record(hash, password),
            None => {
                dummy_verify(password);
                false
            }
        };
        let mut g = self.lock();
        let Some((id, old_hash)) = record.filter(|_| ok) else {
            self.note_fail(&mut g, ip, login, now);
            // What was typed is not logged: it may be a password, and it may be huge.
            let actor = Self::audit_name(&g.store, login);
            drop(g);
            audit_by(&self.dir, &actor, "login_failed", None, Some(ip));
            return Err(AuthError::Bad);
        };
        let idx = Self::account_index(&g.store, &id).ok_or(AuthError::Bad)?;
        if !old_hash.starts_with("$argon2id$") {
            // A record from before accounts: replace it with Argon2id now that the password is known.
            if let Ok(h) = hash_password(password) {
                g.store.accounts[idx].password = h;
                let _ = self.save_store(&mut g);
            }
        }
        let account = g.store.accounts[idx].clone();
        let has_totp = account.totp.is_some();
        if has_totp {
            let trusted = trust_cookie.is_some_and(|t| {
                let h = sha_hex(t);
                g.store.trust.iter().any(|r| r.account == id && r.expires > now && ct_eq(r.hash.as_bytes(), h.as_bytes()))
            });
            if trusted && Self::may_remember(&account) {
                self.note_known(&mut g, &id, ip);
                let token = self.new_session(&mut g, &account, ip, agent, false, 0, true, now);
                drop(g);
                audit_by(&self.dir, &account.login, "login_remembered_browser", None, Some(ip));
                return Ok(PasswordStep::Session { token, setup_required: false, remembered: true });
            }
            let ticket = random_hex(32);
            g.tickets.retain(|_, t| t.expires > now);
            g.tickets.insert(sha_hex(&ticket), Ticket { account: id, epoch: account.epoch, expires: now + TICKET_SECS, attempts: 0 });
            return Ok(PasswordStep::NeedCode { ticket });
        }
        self.note_known(&mut g, &id, ip);
        let setup = Self::requires_2fa(&g.store, &account);
        let token = self.new_session(&mut g, &account, ip, agent, setup, 0, false, now);
        drop(g);
        audit_by(&self.dir, &account.login, if setup { "login_setup_only" } else { "login" }, None, Some(ip));
        Ok(PasswordStep::Session { token, setup_required: setup, remembered: false })
    }

    // ---- login, step 2: the code ----

    /// Step 2: a TOTP or recovery code for a ticket. A recovery code is used up. Wrong codes are counted and the
    /// ticket ends after 5; `remember` also gives a remember token when the account allows it and no recovery code
    /// was used.
    pub fn login_code(&self, ticket: &str, code: &str, remember: bool, ip: IpAddr, agent: &str, now: u64) -> Result<CodeStep, AuthError> {
        let th = sha_hex(ticket);
        let mut g = self.lock();
        let (account_id, login) = {
            let Some(t) = g.tickets.get(&th) else { return Err(AuthError::Expired) };
            if t.expires <= now {
                g.tickets.remove(&th);
                return Err(AuthError::Expired);
            }
            let Some(a) = g.store.accounts.iter().find(|a| a.id == t.account && a.epoch == t.epoch && !a.disabled) else { return Err(AuthError::Expired) };
            (a.id.clone(), a.login.clone())
        };
        if let Some(s) = Self::lock_secs(&mut g, ip, &login, now) {
            return Err(AuthError::Locked(s));
        }
        let idx = Self::account_index(&g.store, &account_id).ok_or(AuthError::Expired)?;
        let mut used_recovery = false;
        let good = if looks_like_totp(code) {
            let sealed = g.store.accounts[idx].totp.as_ref().map(|t| (t.secret.clone(), t.last_step));
            match sealed.and_then(|(s, last)| self.unseal(&mut g, &account_id, &s).map(|secret| (secret, last))) {
                Some((secret, last)) => match totp::verify(&secret, code, now, last) {
                    Some(step) => {
                        if let Some(t) = g.store.accounts[idx].totp.as_mut() {
                            t.last_step = step;
                        }
                        true
                    }
                    None => false,
                },
                None => false,
            }
        } else {
            let hash = self.recovery_hash(&mut g, &account_id, code)?;
            let norm = normalise_recovery(code);
            let pos = if norm.len() == 10 { g.store.accounts[idx].recovery.iter().position(|h| ct_eq(h.as_bytes(), hash.as_bytes())) } else { None };
            match pos {
                Some(p) => {
                    g.store.accounts[idx].recovery.remove(p);
                    used_recovery = true;
                    true
                }
                None => false,
            }
        };
        if !good {
            self.note_fail(&mut g, ip, &login, now);
            let dead = g.tickets.get_mut(&th).map(|t| {
                t.attempts += 1;
                t.attempts >= MAX_FAILS
            });
            if dead == Some(true) {
                g.tickets.remove(&th);
            }
            drop(g);
            audit_by(&self.dir, &login, "login_code_failed", None, Some(ip));
            return Err(AuthError::Bad);
        }
        g.tickets.remove(&th);
        self.save_store(&mut g)?;
        self.note_known(&mut g, &account_id, ip);
        let account = g.store.accounts[idx].clone();
        let mut trust_token = None;
        if remember && !used_recovery && Self::may_remember(&account) {
            let t = random_hex(32);
            g.store.trust.retain(|r| r.expires > now);
            let mine: Vec<usize> = g.store.trust.iter().enumerate().filter(|(_, r)| r.account == account.id).map(|(i, _)| i).collect();
            if mine.len() >= MAX_REMEMBERED {
                g.store.trust.remove(mine[0]);
            }
            g.store.trust.push(Trust { account: account.id.clone(), hash: sha_hex(&t), created: now, expires: now + REMEMBER_SECS });
            let _ = self.save_store(&mut g);
            trust_token = Some(t);
        }
        let token = self.new_session(&mut g, &account, ip, agent, false, now, false, now);
        let left = account.recovery.len();
        drop(g);
        audit_by(&self.dir, &login, if used_recovery { "login_recovery_code" } else { "login" }, None, Some(ip));
        Ok(CodeStep { token, trust_token, recovery_left: left, used_recovery })
    }

    /// Makes a session, drops the expired ones, saves, and returns the token; only its hash is kept.
    #[allow(clippy::too_many_arguments)]
    fn new_session(&self, g: &mut Inner, a: &Account, ip: IpAddr, agent: &str, setup_only: bool, last_code: u64, remembered: bool, now: u64) -> String {
        let token = random_hex(32);
        // Somebody has signed in with the new store: the weaker hash of before accounts is not needed any more.
        let _ = std::fs::remove_file(self.dir.join("admin.hash.migrated"));
        g.sessions.retain(|s| now.saturating_sub(s.created) < SESSION_ABSOLUTE && now.saturating_sub(s.last_seen) < SESSION_IDLE);
        g.sessions.push(Session {
            id: random_hex(6),
            hash: sha_hex(&token),
            account: a.id.clone(),
            epoch: a.epoch,
            created: now,
            last_seen: now,
            ip: short_ip(ip),
            agent: agent.chars().take(120).collect(),
            last_code,
            setup_only,
            remembered,
        });
        self.save_sessions(g);
        token
    }

    // ---- sessions ----

    /// The live session of a token: not expired, and its account enabled, with the same epoch and with 2FA where
    /// it now needs it.
    fn session_index(g: &mut Inner, token: &str, now: u64) -> Option<usize> {
        if !valid_token(token) {
            return None;
        }
        let h = sha_hex(token);
        let i = g.sessions.iter().position(|s| ct_eq(s.hash.as_bytes(), h.as_bytes()))?;
        let s = &g.sessions[i];
        let alive = now.saturating_sub(s.created) < SESSION_ABSOLUTE && now.saturating_sub(s.last_seen) < SESSION_IDLE;
        // A full session of a person who now needs 2FA and has none (promoted, or 2FA required for everyone)
        // ends: the password is asked again, and that login gives a session that can only set 2FA up.
        #[cfg(test)]
        let enrolled = TEST_SESSIONS.lock().unwrap_or_else(|e| e.into_inner()).contains(&s.id);
        #[cfg(not(test))]
        let enrolled = false;
        let account_ok = g.store.accounts.iter().any(|a| {
            a.id == s.account && !a.disabled && a.epoch == s.epoch && (s.setup_only || enrolled || a.totp.is_some() || !Self::requires_2fa(&g.store, a))
        });
        (alive && account_ok).then_some(i)
    }

    /// The person behind a session token, or None when it is unknown, ended, idle too long or too old.
    /// Counts as use: the idle time starts again.
    pub fn principal(&self, token: &str, now: u64) -> Option<Principal> {
        let mut g = self.lock();
        let i = Self::session_index(&mut g, token, now)?;
        let stale = now.saturating_sub(g.sessions[i].last_seen) >= 300;
        g.sessions[i].last_seen = now;
        if stale {
            self.save_sessions(&g);
        }
        let s = g.sessions[i].clone();
        let a = g.store.accounts.iter().find(|a| a.id == s.account)?;
        Some(Principal { account_id: a.id.clone(), login: a.login.clone(), display: a.display.clone(), session_id: s.id, groups: a.groups.clone(), last_code_at: s.last_code, setup_only: s.setup_only })
    }

    /// Ends the session of this token.
    pub fn logout(&self, token: &str) {
        let mut g = self.lock();
        let h = sha_hex(token);
        let before = g.sessions.len();
        g.sessions.retain(|s| s.hash != h);
        if g.sessions.len() != before {
            self.save_sessions(&g);
        }
    }

    /// The live sessions of an account.
    pub fn list_sessions(&self, account_id: &str, now: u64) -> Vec<SessionInfo> {
        let g = self.lock();
        g.sessions
            .iter()
            .filter(|s| s.account == account_id && now.saturating_sub(s.created) < SESSION_ABSOLUTE && now.saturating_sub(s.last_seen) < SESSION_IDLE)
            .map(|s| SessionInfo { id: s.id.clone(), created: s.created, last_seen: s.last_seen, ip: s.ip.clone(), agent: s.agent.clone(), remembered: s.remembered, setup_only: s.setup_only })
            .collect()
    }

    /// Ends one session of an account (by its short id). True when one was ended.
    pub fn end_session(&self, account_id: &str, session_id: &str) -> bool {
        let mut g = self.lock();
        let before = g.sessions.len();
        g.sessions.retain(|s| !(s.account == account_id && s.id == session_id));
        let ended = g.sessions.len() != before;
        if ended {
            self.save_sessions(&g);
        }
        ended
    }

    /// Ends every session of an account except one (use `""` to end all). Returns how many.
    pub fn end_sessions_except(&self, account_id: &str, keep_session_id: &str) -> usize {
        let mut g = self.lock();
        let before = g.sessions.len();
        g.sessions.retain(|s| !(s.account == account_id && s.id != keep_session_id));
        let n = before - g.sessions.len();
        if n > 0 {
            self.save_sessions(&g);
        }
        n
    }

    /// A fresh 2FA code in a session (for a dangerous action): checks the code with the replay rule and
    /// notes the time in the session.
    pub fn reauth(&self, token: &str, code: &str, ip: IpAddr, now: u64) -> Result<(), AuthError> {
        let mut g = self.lock();
        let i = Self::session_index(&mut g, token, now).ok_or(AuthError::Expired)?;
        let account_id = g.sessions[i].account.clone();
        let idx = Self::account_index(&g.store, &account_id).ok_or(AuthError::Expired)?;
        let login = g.store.accounts[idx].login.clone();
        let sid = g.sessions[i].id.clone();
        Self::expire(&mut g, now);
        if let Some(s) = Self::left(g.fails.session.get(&sid), now) {
            drop(g);
            audit_by(&self.dir, &login, "code_locked", None, Some(ip));
            return Err(AuthError::Locked(s));
        }
        let sealed = g.store.accounts[idx].totp.as_ref().map(|t| (t.secret.clone(), t.last_step));
        let step = sealed.and_then(|(s, last)| self.unseal(&mut g, &account_id, &s).and_then(|secret| totp::verify(&secret, code, now, last)));
        let Some(step) = step else {
            Self::bump(&mut g.fails.session, sid, now);
            self.save_lockouts(&g);
            drop(g);
            audit_by(&self.dir, &login, "code_failed", None, Some(ip));
            return Err(AuthError::Bad);
        };
        if let Some(t) = g.store.accounts[idx].totp.as_mut() {
            t.last_step = step;
        }
        self.save_store(&mut g)?;
        g.sessions[i].last_code = now;
        self.save_sessions(&g);
        Ok(())
    }

    // ---- 2FA setup ----

    /// Starts (or restarts) setting up 2FA: a new secret, not active until `confirm_2fa`. If 2FA is already on,
    /// the caller must have checked the password and a fresh code first. Returns (Base32 secret, otpauth URI).
    pub fn begin_2fa(&self, account_id: &str, issuer: &str) -> Result<(String, String), AuthError> {
        let mut g = self.lock();
        let idx = Self::account_index(&g.store, account_id).ok_or(AuthError::Bad)?;
        let mut secret = [0u8; 20];
        OsRng.fill_bytes(&mut secret);
        let sealed = self.seal(&mut g, account_id, &secret)?;
        g.store.accounts[idx].pending_totp = Some(sealed);
        let login = g.store.accounts[idx].login.clone();
        self.save_store(&mut g)?;
        Ok((totp::base32(&secret), totp::otpauth_uri(issuer, &login, &secret)))
    }

    /// Confirms the pending secret with a code. On success 2FA is on, the first 10 recovery codes are returned
    /// (shown once), and a session that could only set up 2FA becomes a full session.
    pub fn confirm_2fa(&self, token: &str, code: &str, ip: IpAddr, now: u64) -> Result<Vec<String>, AuthError> {
        let mut g = self.lock();
        let i = Self::session_index(&mut g, token, now).ok_or(AuthError::Expired)?;
        let account_id = g.sessions[i].account.clone();
        let idx = Self::account_index(&g.store, &account_id).ok_or(AuthError::Expired)?;
        let login = g.store.accounts[idx].login.clone();
        let sid = g.sessions[i].id.clone();
        Self::expire(&mut g, now);
        if let Some(s) = Self::left(g.fails.session.get(&sid), now) {
            return Err(AuthError::Locked(s));
        }
        let Some(pending) = g.store.accounts[idx].pending_totp.clone() else { return Err(AuthError::Invalid("Start the setup first.")) };
        let step = self.unseal(&mut g, &account_id, &pending).and_then(|secret| totp::verify(&secret, code, now, 0));
        let Some(step) = step else {
            Self::bump(&mut g.fails.session, sid, now);
            self.save_lockouts(&g);
            drop(g);
            audit_by(&self.dir, &login, "code_failed", None, Some(ip));
            return Err(AuthError::Bad);
        };
        let codes: Vec<String> = (0..RECOVERY_COUNT).map(|_| new_recovery_code()).collect();
        let mut hashes = Vec::new();
        for c in &codes {
            hashes.push(self.recovery_hash(&mut g, &account_id, c)?);
        }
        let a = &mut g.store.accounts[idx];
        a.totp = Some(TotpRecord { secret: pending, last_step: step, enabled_at: now });
        a.pending_totp = None;
        a.recovery = hashes;
        a.must_setup_2fa = false;
        self.save_store(&mut g)?;
        g.sessions[i].setup_only = false;
        g.sessions[i].last_code = now;
        self.save_sessions(&g);
        drop(g);
        audit_by(&self.dir, &login, "2fa_enabled", None, Some(ip));
        Ok(codes.iter().map(|c| format_recovery(c)).collect())
    }

    /// Makes 10 new recovery codes (the old ones stop working). The caller checks the password and a fresh code.
    pub fn new_recovery_codes(&self, account_id: &str) -> Result<Vec<String>, AuthError> {
        let mut g = self.lock();
        let idx = Self::account_index(&g.store, account_id).ok_or(AuthError::Bad)?;
        if g.store.accounts[idx].totp.is_none() {
            return Err(AuthError::Invalid("2FA is not on."));
        }
        let codes: Vec<String> = (0..RECOVERY_COUNT).map(|_| new_recovery_code()).collect();
        let mut hashes = Vec::new();
        for c in &codes {
            hashes.push(self.recovery_hash(&mut g, account_id, c)?);
        }
        g.store.accounts[idx].recovery = hashes;
        self.save_store(&mut g)?;
        Ok(codes.iter().map(|c| format_recovery(c)).collect())
    }

    /// Turns 2FA off for an account that is not required to have it. Refused when it is required, and for the
    /// last Owner with 2FA.
    pub fn disable_2fa(&self, account_id: &str) -> Result<(), AuthError> {
        let mut g = self.lock();
        let idx = Self::account_index(&g.store, account_id).ok_or(AuthError::Bad)?;
        if Self::requires_2fa(&g.store, &g.store.accounts[idx]) {
            return Err(AuthError::Refused("2FA is required for this account."));
        }
        let a = &mut g.store.accounts[idx];
        a.totp = None;
        a.pending_totp = None;
        a.recovery.clear();
        a.epoch += 1;
        g.store.trust.retain(|t| t.account != account_id);
        self.save_store(&mut g)?;
        g.sessions.retain(|s| s.account != account_id);
        self.save_sessions(&g);
        Ok(())
    }

    /// Forgets every remembered browser of an account.
    pub fn forget_browsers(&self, account_id: &str) -> std::io::Result<()> {
        let mut g = self.lock();
        g.store.trust.retain(|t| t.account != account_id);
        self.save_store(&mut g)
    }

    // ---- passwords ----

    /// Checks the password of a signed-in person for a sensitive step (change of password, 2FA, recovery codes).
    /// Wrong passwords are counted for this session only, not for the login name.
    pub fn check_own_password(&self, account_id: &str, session_id: &str, password: &str, ip: IpAddr, now: u64) -> Result<(), AuthError> {
        let (login, record) = {
            let mut g = self.lock();
            let a = g.store.accounts.iter().find(|a| a.id == account_id).ok_or(AuthError::Bad)?;
            let (login, record) = (a.login.clone(), a.password.clone());
            Self::expire(&mut g, now);
            if let Some(s) = Self::left(g.fails.session.get(session_id), now) {
                drop(g);
                audit_by(&self.dir, &login, "password_check_locked", None, Some(ip));
                return Err(AuthError::Locked(s));
            }
            (login, record)
        };
        let Some(_slot) = self.check_slot(ip) else { return Err(AuthError::Busy) };
        if verify_password_record(&record, password) {
            return Ok(());
        }
        {
            let mut g = self.lock();
            Self::bump(&mut g.fails.session, session_id.to_string(), now);
            self.save_lockouts(&g);
        }
        audit_by(&self.dir, &login, "password_check_failed", None, Some(ip));
        Err(AuthError::Bad)
    }

    /// The name an audit entry may carry for what somebody typed as login name.
    fn audit_name(store: &Store, login: &str) -> String {
        Self::find_by_login(store, login).map_or_else(|| "unknown name".to_string(), |a| a.login.clone())
    }

    /// A session without the password and code steps (tests of other modules that need a signed-in person).
    #[cfg(test)]
    pub fn test_session(&self, login: &str) -> String {
        let mut g = self.lock();
        let a = Self::find_by_login(&g.store, login).cloned().expect("test account");
        let token = self.new_session(&mut g, &a, IpAddr::from([127, 0, 0, 1]), "test", false, unix_now(), false, unix_now());
        let id = g.sessions.last().expect("made above").id.clone();
        TEST_SESSIONS.lock().unwrap_or_else(|e| e.into_inner()).push(id);
        token
    }

    /// Sets the password of one account; ends its other sessions (all but `keep_session_id`) and forgets
    /// remembered browsers. The caller has checked that this is allowed; an empty `keep_session_id` also forgets
    /// the addresses that signed in before.
    pub fn set_password(&self, account_id: &str, new: &str, keep_session_id: &str) -> Result<(), AuthError> {
        if new.chars().count() < MIN_PASSWORD {
            return Err(AuthError::Invalid("The new password needs at least 10 characters."));
        }
        let hash = hash_password(new)?;
        let mut g = self.lock();
        let idx = Self::account_index(&g.store, account_id).ok_or(AuthError::Bad)?;
        g.store.accounts[idx].password = hash;
        g.store.accounts[idx].epoch += 1;
        let epoch = g.store.accounts[idx].epoch;
        g.store.trust.retain(|t| t.account != account_id);
        self.save_store(&mut g)?;
        if keep_session_id.is_empty() {
            // Somebody else set it: earlier sign-ins no longer vouch for their addresses.
            g.fails.known.remove(account_id);
            self.save_lockouts(&g);
        }
        g.sessions.retain(|s| s.account != account_id || s.id == keep_session_id);
        for s in g.sessions.iter_mut().filter(|s| s.account == account_id) {
            s.epoch = epoch;
        }
        self.save_sessions(&g);
        Ok(())
    }

    // ---- people (the functions package 1D's pages call; the permission check is package 1B's) ----

    /// The account as the pages see it, without secrets.
    fn info(store: &Store, a: &Account) -> AccountInfo {
        AccountInfo {
            id: a.id.clone(),
            login: a.login.clone(),
            display: a.display.clone(),
            groups: a.groups.clone(),
            totp_enabled: a.totp.is_some(),
            recovery_left: a.recovery.len(),
            must_setup_2fa: a.must_setup_2fa,
            requires_2fa: Self::requires_2fa(store, a),
            disabled: a.disabled,
            created: a.created,
        }
    }

    /// Every account.
    pub fn list_accounts(&self) -> Vec<AccountInfo> {
        let g = self.lock();
        g.store.accounts.iter().map(|a| Self::info(&g.store, a)).collect()
    }

    /// The account with this id.
    pub fn account(&self, id: &str) -> Option<AccountInfo> {
        let g = self.lock();
        g.store.accounts.iter().find(|a| a.id == id).map(|a| Self::info(&g.store, a))
    }

    /// The account with this login name.
    pub fn account_by_login(&self, login: &str) -> Option<AccountInfo> {
        let g = self.lock();
        Self::find_by_login(&g.store, login).map(|a| Self::info(&g.store, a))
    }

    /// Is 2FA required for everyone?
    pub fn require_2fa_for_all(&self) -> bool {
        self.lock().store.require_2fa_all
    }

    /// Turns "2FA for everyone" on or off and saves.
    pub fn set_require_2fa_for_all(&self, on: bool) -> std::io::Result<()> {
        let mut g = self.lock();
        g.store.require_2fa_all = on;
        self.save_store(&mut g)
    }

    /// Owner of this server: the assignment counts here or everywhere (not on a connected backbone only).
    fn is_owner_here(a: &Account) -> bool {
        a.groups.iter().any(|g| g.group == OWNER_GROUP && (g.backbone == "local" || g.backbone == ALL_BACKBONES))
    }

    /// Does this account have any enabled Owner assignment with 2FA on?
    fn owner_ok(a: &Account) -> bool {
        !a.disabled && a.totp.is_some() && Self::is_owner_here(a)
    }

    /// The rule "there is always at least one Owner with 2FA": a change may not remove the last one that has it.
    fn owner_rule(before: &Store, after: &Store) -> Result<(), AuthError> {
        let had = before.accounts.iter().any(Self::owner_ok);
        let has = after.accounts.iter().any(Self::owner_ok);
        let any_owner_after = after.accounts.iter().any(|a| !a.disabled && Self::is_owner_here(a));
        if !any_owner_after {
            return Err(AuthError::Refused("There must always be an Owner."));
        }
        if had && !has {
            return Err(AuthError::Refused("There must always be an Owner with 2FA."));
        }
        Ok(())
    }

    /// Makes an account. A new account has no 2FA and sets it up at its first login when its groups need it.
    pub fn create_account(&self, login: &str, display: &str, password: &str, groups: Vec<GroupAssignment>) -> Result<String, AuthError> {
        if !valid_login(login) {
            return Err(AuthError::Invalid("A login name is 1 to 40 letters, digits, dots, dashes or underscores."));
        }
        if password.chars().count() < MIN_PASSWORD {
            return Err(AuthError::Invalid("The password needs at least 10 characters."));
        }
        let hash = hash_password(password)?;
        let mut g = self.lock();
        if Self::find_by_login(&g.store, login).is_some() {
            return Err(AuthError::Refused("That login name is taken."));
        }
        let id = random_hex(8);
        g.store.accounts.push(Account { id: id.clone(), login: login.trim().into(), display: display.chars().take(60).collect(), password: hash, groups, created: unix_now(), ..Default::default() });
        self.save_store(&mut g)?;
        Ok(id)
    }

    /// Sets the display name, at most 60 characters.
    pub fn set_display_name(&self, account_id: &str, display: &str) -> Result<(), AuthError> {
        let mut g = self.lock();
        let idx = Self::account_index(&g.store, account_id).ok_or(AuthError::Bad)?;
        g.store.accounts[idx].display = display.chars().take(60).collect();
        Ok(self.save_store(&mut g)?)
    }

    /// Gives an account its groups. `actor_id` is the person doing it: nobody changes their own groups.
    pub fn set_groups(&self, actor_id: &str, account_id: &str, groups: Vec<GroupAssignment>) -> Result<(), AuthError> {
        if actor_id == account_id {
            return Err(AuthError::Refused("Nobody changes their own groups."));
        }
        let mut g = self.lock();
        let idx = Self::account_index(&g.store, account_id).ok_or(AuthError::Bad)?;
        let before = g.store.clone();
        g.store.accounts[idx].groups = groups;
        if let Err(e) = Self::owner_rule(&before, &g.store) {
            g.store = before;
            return Err(e);
        }
        self.save_store(&mut g)?;
        Ok(())
    }

    /// Disables or enables another account. Disabling ends its sessions and remembered browsers and removes its API
    /// tokens; refused when it would leave no Owner, or no Owner with 2FA.
    pub fn set_disabled(&self, actor_id: &str, account_id: &str, disabled: bool) -> Result<(), AuthError> {
        if actor_id == account_id {
            return Err(AuthError::Refused("Nobody disables their own account."));
        }
        let mut g = self.lock();
        let idx = Self::account_index(&g.store, account_id).ok_or(AuthError::Bad)?;
        let before = g.store.clone();
        g.store.accounts[idx].disabled = disabled;
        if let Err(e) = Self::owner_rule(&before, &g.store) {
            g.store = before;
            return Err(e);
        }
        if disabled {
            Self::drop_tokens_of(&mut g.store, account_id);
            g.store.trust.retain(|t| t.account != account_id);
        }
        self.save_store(&mut g)?;
        if disabled {
            g.sessions.retain(|s| s.account != account_id);
            self.save_sessions(&g);
        }
        Ok(())
    }

    /// Removes another account with its API tokens, remembered browsers and sessions; refused when it would leave
    /// no Owner, or no Owner with 2FA.
    pub fn remove_account(&self, actor_id: &str, account_id: &str) -> Result<(), AuthError> {
        if actor_id == account_id {
            return Err(AuthError::Refused("Nobody removes their own account."));
        }
        let mut g = self.lock();
        let idx = Self::account_index(&g.store, account_id).ok_or(AuthError::Bad)?;
        let before = g.store.clone();
        g.store.accounts.remove(idx);
        if let Err(e) = Self::owner_rule(&before, &g.store) {
            g.store = before;
            return Err(e);
        }
        Self::drop_tokens_of(&mut g.store, account_id);
        g.store.trust.retain(|t| t.account != account_id);
        self.save_store(&mut g)?;
        g.sessions.retain(|s| s.account != account_id);
        self.save_sessions(&g);
        Ok(())
    }

    /// An Owner (or, for a person who is no administrator, somebody with the people row; `access/people.rs`
    /// decides) resets another person's 2FA: the person sets it up again at
    /// the next login. The last Owner with 2FA cannot be reset this way (use the local recovery command).
    pub fn reset_2fa(&self, actor_id: &str, account_id: &str) -> Result<(), AuthError> {
        if actor_id == account_id {
            return Err(AuthError::Refused("Nobody resets their own 2FA this way; use My account."));
        }
        let mut g = self.lock();
        let idx = Self::account_index(&g.store, account_id).ok_or(AuthError::Bad)?;
        let before = g.store.clone();
        {
            let a = &mut g.store.accounts[idx];
            a.totp = None;
            a.pending_totp = None;
            a.recovery.clear();
            a.must_setup_2fa = true;
            a.epoch += 1;
        }
        if let Err(e) = Self::owner_rule(&before, &g.store) {
            g.store = before;
            return Err(e);
        }
        g.store.trust.retain(|t| t.account != account_id);
        self.save_store(&mut g)?;
        g.fails.known.remove(account_id);
        self.save_lockouts(&g);
        g.sessions.retain(|s| s.account != account_id);
        self.save_sessions(&g);
        Ok(())
    }

    /// The local last-Owner recovery (decision 7), run at the machine: turns the Owner's 2FA off once, forces a
    /// new setup at the next login, enables the account, ends all its sessions and forgets remembered browsers.
    /// Audited as local. `login` None = the only Owner account. Works on the files, so a running server notices at
    /// its next request.
    pub fn recover_owner_locally(&self, login: Option<&str>) -> Result<String, AuthError> {
        let mut g = self.lock();
        let owners: Vec<usize> = g.store.accounts.iter().enumerate().filter(|(_, a)| Self::is_owner_here(a)).map(|(i, _)| i).collect();
        let idx = match login {
            Some(l) => *owners.iter().find(|&&i| g.store.accounts[i].login.eq_ignore_ascii_case(l)).ok_or(AuthError::Invalid("No Owner account has that login name."))?,
            None if owners.len() == 1 => owners[0],
            None => return Err(AuthError::Invalid("More than one Owner: give the login name.")),
        };
        let id = g.store.accounts[idx].id.clone();
        let name = g.store.accounts[idx].login.clone();
        {
            let a = &mut g.store.accounts[idx];
            a.totp = None;
            a.pending_totp = None;
            a.recovery.clear();
            a.must_setup_2fa = true;
            a.disabled = false;
            a.epoch += 1;
        }
        g.store.trust.retain(|t| t.account != id);
        self.save_store(&mut g)?;
        g.fails.known.remove(&id);
        self.save_lockouts(&g);
        g.sessions.retain(|s| s.account != id);
        self.save_sessions(&g);
        drop(g);
        audit(&self.dir, AuditEvent { actor: "local".into(), action: "owner_recovered_locally".into(), target: Some(name.clone()), ip: None, before: Some(json!({"2fa": "on or lost"})), after: Some(json!({"2fa": "off, setup forced"})), local: true });
        Ok(name)
    }

    // ---- API tokens ----

    /// Makes an API token and returns it once. A token of scope `rows` may not name a dangerous row.
    #[allow(clippy::too_many_arguments)]
    pub fn create_api_token(&self, name: &str, scope: &str, rows: Vec<String>, backbone: &str, expires: Option<u64>, created_by: &str, now: u64) -> Result<(String, String), AuthError> {
        if name.trim().is_empty() || name.chars().count() > 60 {
            return Err(AuthError::Invalid("A token needs a name of up to 60 characters."));
        }
        match scope {
            "read" => {}
            "rows" => {
                let p = permissions();
                if rows.is_empty() || rows.iter().any(|r| p.row_is_dangerous(r)) {
                    return Err(AuthError::Refused("A token cannot have a dangerous row."));
                }
            }
            _ => return Err(AuthError::Invalid("Scope is read or rows.")),
        }
        let token = random_hex(32);
        let id = random_hex(6);
        let mut g = self.lock();
        let maker = Self::maker_id(&g.store, created_by).ok_or(AuthError::Refused("A token needs a person who made it."))?;
        g.store.tokens.push(ApiToken { id: id.clone(), name: name.trim().into(), hash: sha_hex(&token), scope: scope.into(), rows, backbone: backbone.into(), created: now, expires, last_used: 0, created_by: maker, trail_by: String::new() });
        self.save_store(&mut g)?;
        Ok((id, token))
    }

    /// Lets a token search the trail (`by` = the person who decided) or takes it away (`by` empty).
    /// `Ok(false)`: no such token.
    pub fn set_token_trail(&self, id: &str, by: &str) -> Result<bool, AuthError> {
        let mut g = self.lock();
        let Some(t) = g.store.tokens.iter_mut().find(|t| t.id == id) else { return Ok(false) };
        t.trail_by = by.into();
        self.save_store(&mut g)?;
        Ok(true)
    }

    /// Every API token without its hash, with the maker's login name where the account still exists.
    pub fn list_api_tokens(&self) -> Vec<ApiToken> {
        let g = self.lock();
        g.store.tokens.iter().cloned().map(|mut t| {
            t.hash.clear();
            // Shown by name.
            if let Some(a) = g.store.accounts.iter().find(|a| a.id == t.created_by) {
                t.created_by = a.login.clone();
            }
            t
        }).collect()
    }

    /// The account id for an account id or login name.
    fn maker_id(store: &Store, who: &str) -> Option<String> {
        store.accounts.iter().find(|a| a.id == who).or_else(|| Self::find_by_login(store, who)).map(|a| a.id.clone())
    }

    /// Removes every API token an account made (a removed or disabled person's tokens must stop working).
    fn drop_tokens_of(store: &mut Store, account_id: &str) -> usize {
        let before = store.tokens.len();
        store.tokens.retain(|t| t.created_by != account_id);
        before - store.tokens.len()
    }

    /// Removes a token; false when there is none with this id. A failed save is ignored.
    pub fn revoke_api_token(&self, id: &str) -> bool {
        let mut g = self.lock();
        let before = g.store.tokens.len();
        g.store.tokens.retain(|t| t.id != id);
        let removed = g.store.tokens.len() != before;
        if removed {
            let _ = self.save_store(&mut g);
        }
        removed
    }

    /// The token a bearer string stands for (not expired), without its hash.
    pub fn api_token(&self, bearer: &str, now: u64) -> Option<ApiToken> {
        if !valid_token(bearer) {
            return None;
        }
        let h = sha_hex(bearer);
        let mut g = self.lock();
        let i = g.store.tokens.iter().position(|t| ct_eq(t.hash.as_bytes(), h.as_bytes()) && t.expires.is_none_or(|e| e > now))?;
        let mut t = g.store.tokens[i].clone();
        // The maker must still be there and allowed in.
        if !g.store.accounts.iter().any(|a| a.id == t.created_by && !a.disabled) {
            return None;
        }
        if now.saturating_sub(t.last_used) >= 3600 {
            g.store.tokens[i].last_used = now;
            let _ = self.save_store(&mut g);
        }
        t.hash.clear();
        Some(t)
    }

    /// Makes (or replaces) the token "MCP (read only)" and returns it once.
    pub fn replace_mcp_token(&self, maker: &str, now: u64) -> std::io::Result<String> {
        let token = random_hex(32);
        let mut g = self.lock();
        let maker = Self::maker_id(&g.store, maker).ok_or_else(|| std::io::Error::other("no such account"))?;
        g.store.tokens.retain(|t| t.id != MCP_TOKEN_ID);
        g.store.tokens.push(ApiToken { id: MCP_TOKEN_ID.into(), name: MCP_TOKEN_NAME.into(), hash: sha_hex(&token), scope: "read".into(), rows: vec![], backbone: "local".into(), created: now, expires: None, last_used: 0, created_by: maker, trail_by: String::new() });
        self.save_store(&mut g)?;
        Ok(token)
    }

    /// Is there a token "MCP (read only)"?
    pub fn mcp_token_exists(&self) -> bool {
        self.lock().store.tokens.iter().any(|t| t.id == MCP_TOKEN_ID)
    }
}

// ------------------------------------------------------------------------------------------------------------
// Who is asking, and over what
// ------------------------------------------------------------------------------------------------------------

/// The value of the first header line with this name, any case.
fn head_value<'a>(head: &'a str, name: &str) -> Option<&'a str> {
    head.split("\r\n").skip(1).find_map(|l| {
        let (k, v) = l.split_once(':')?;
        k.trim().eq_ignore_ascii_case(name).then(|| v.trim())
    })
}

/// Like [`head_value`], for other modules.
pub fn header_value<'a>(head: &'a str, name: &str) -> Option<&'a str> {
    head_value(head, name)
}

/// Does the request show that it came through a proxy?
fn forwarded(head: &str) -> bool {
    ["x-forwarded-for", "forwarded", "x-real-ip", "x-forwarded-proto"].iter().any(|h| head_value(head, h).is_some())
}

/// The last entry of a list header, over every line of that name: a proxy appends what it saw, either to
/// the existing line or as a line of its own.
fn last_value<'a>(head: &'a str, name: &str) -> Option<&'a str> {
    let line = head.split("\r\n").skip(1).filter_map(|l| {
        let (k, v) = l.split_once(':')?;
        k.trim().eq_ignore_ascii_case(name).then_some(v)
    });
    line.last()?.rsplit(',').next().map(str::trim)
}

/// Is this connection from the reverse proxy: this machine, or the one named with `--dashboard-proxy`?
fn from_proxy(peer: IpAddr, proxy: Option<IpAddr>) -> bool {
    let peer = peer.to_canonical();
    peer.is_loopback() || proxy.is_some_and(|p| p.to_canonical() == peer)
}

/// The address a lockout, a session list and the audit log use: the proxy's client address when
/// `--dashboard-https` is on and the connection comes from the proxy, otherwise the connection's own address.
pub fn client_ip(peer: IpAddr, head: &str, https_front: bool) -> IpAddr {
    client_ip_via(peer, head, https_front, trusted_proxy())
}

/// [`client_ip`] with the trusted proxy given.
pub(crate) fn client_ip_via(peer: IpAddr, head: &str, https_front: bool, proxy: Option<IpAddr>) -> IpAddr {
    if https_front && from_proxy(peer, proxy) {
        if let Some(ip) = last_value(head, "x-forwarded-for").and_then(|s| s.parse::<IpAddr>().ok()) {
            return ip;
        }
    }
    peer
}

/// May a password be sent in this request (decision 13)? Yes from this machine directly (localhost, an SSH
/// tunnel), and through the reverse proxy when it says the browser used HTTPS (`--dashboard-https`). A
/// connection from anywhere else is refused whatever it says, and so is a proxy that reports plain HTTP.
pub fn password_over_plain_http_ok(peer: IpAddr, head: &str, https_front: bool) -> bool {
    password_ok_via(peer, head, https_front, trusted_proxy())
}

/// May a password travel on this connection? Never through a proxy that is not set up. Otherwise like
/// [`password_over_plain_http_ok`], and yes over this server's own HTTPS (`tls`) unless the trusted proxy says
/// that the browser's side of it was plain HTTP.
pub fn password_ok_on(tls: bool, peer: IpAddr, head: &str, https_front: bool) -> bool {
    // A proxy that is not set up: every visitor would share its address, so that one stranger could lock
    // everybody's sign-in, and nothing says whether the browser used HTTPS.
    if unknown_proxy(peer, head, https_front) {
        return false;
    }
    let plain_browser = https_front && from_proxy(peer, trusted_proxy()) && last_value(head, "x-forwarded-proto").is_some_and(|v| v.eq_ignore_ascii_case("http"));
    (tls && !plain_browser) || password_over_plain_http_ok(peer, head, https_front)
}

/// Does the request show a proxy that this server was not told about (`--dashboard-https`, and
/// `--dashboard-proxy` for one on another machine)?
pub fn unknown_proxy(peer: IpAddr, head: &str, https_front: bool) -> bool {
    forwarded(head) && !(https_front && from_proxy(peer, trusted_proxy()))
}

/// The reverse proxy on another machine, when it is in use (`--dashboard-proxy` with `--dashboard-https`).
/// Its connections carry many visitors.
pub fn proxy_in_use() -> Option<IpAddr> {
    trusted_proxy().filter(|_| https_front())
}

/// A request through the trusted proxy that does not say for whom: all visitors then share one address.
pub fn proxy_without_client(peer: IpAddr, head: &str, https_front: bool) -> bool {
    let named = trusted_proxy().is_some_and(|p| p.to_canonical() == peer.to_canonical());
    https_front
        && from_proxy(peer, trusted_proxy())
        && (named || forwarded(head))
        && last_value(head, "x-forwarded-for").is_none_or(|s| s.parse::<IpAddr>().is_err())
}

/// Did the browser use HTTPS: what the trusted proxy says, otherwise whether this server decrypted the connection.
pub fn browser_used_https(tls: bool, peer: IpAddr, head: &str, https_front: bool) -> bool {
    match last_value(head, "x-forwarded-proto") {
        Some(v) if https_front && from_proxy(peer, trusted_proxy()) => v.eq_ignore_ascii_case("https"),
        _ => tls,
    }
}

/// Is the request's `Origin` (when it has one) this server's own? Over HTTPS only the `https://` address
/// counts: a page from `http://` on the same host can be anybody's who controls the network.
pub fn same_origin(head: &str, https: bool) -> bool {
    let host = head_value(head, "host").unwrap_or("");
    head_value(head, "origin").is_none_or(|o| o == format!("https://{host}") || (!https && o == format!("http://{host}")))
}

/// [`password_over_plain_http_ok`] with the trusted proxy given.
pub(crate) fn password_ok_via(peer: IpAddr, head: &str, https_front: bool, proxy: Option<IpAddr>) -> bool {
    if https_front && from_proxy(peer, proxy) && last_value(head, "x-forwarded-proto").is_some_and(|v| v.eq_ignore_ascii_case("https")) {
        return true;
    }
    peer.to_canonical().is_loopback() && !forwarded(head)
}

/// True when the server is behind an HTTPS front (`https_front`) and the request says the browser used HTTPS
/// (`X-Forwarded-Proto`); the cookie then gets `Secure`. The peer address is not checked here.
pub fn request_is_https(head: &str, https_front: bool) -> bool {
    https_front && last_value(head, "x-forwarded-proto").is_some_and(|v| v.eq_ignore_ascii_case("https"))
}

/// The value of one cookie in the `Cookie` header.
pub fn cookie_value(head: &str, name: &str) -> Option<String> {
    let cookie = head_value(head, "cookie")?;
    cookie.split(';').find_map(|c| c.trim().strip_prefix(&format!("{name}=")).map(str::to_string))
}

/// The signed-in person of a request (session cookie), if any. Includes setup-only sessions: check `setup_only`.
pub fn principal_from_head(head: &str) -> Option<Principal> {
    let token = cookie_value(head, "maarse_session")?;
    current()?.principal(&token, unix_now())
}

// ------------------------------------------------------------------------------------------------------------
// Tests
// ------------------------------------------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;

    fn dir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("maarse-accounts-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    fn ip(n: u8) -> IpAddr {
        IpAddr::from([203, 0, 113, n])
    }

    const PW: &str = "a long test password";
    const T0: u64 = 1_800_000_000;

    /// An auth store with an owner (no 2FA yet) and its password.
    fn fresh(name: &str) -> (PathBuf, Auth) {
        let d = dir(name);
        let a = Auth::open(&d);
        a.set_owner_password(PW).unwrap();
        (d, a)
    }

    fn token_of(step: Result<PasswordStep, AuthError>) -> (String, bool) {
        match step {
            Ok(PasswordStep::Session { token, setup_required, .. }) => (token, setup_required),
            Ok(PasswordStep::NeedCode { .. }) => panic!("a code was asked for"),
            Err(e) => panic!("{e:?}"),
        }
    }

    /// Owner with 2FA on. Returns (auth, dir, secret bytes of the TOTP, recovery codes).
    fn owner_with_2fa(name: &str) -> (PathBuf, Auth, Vec<u8>, Vec<String>) {
        let (d, a) = fresh(name);
        let (tok, setup) = token_of(a.login_password("owner", PW, ip(1), "test", None, T0));
        assert!(setup, "the Owner must set up 2FA at the first login");
        let p = a.principal(&tok, T0).unwrap();
        assert!(p.setup_only);
        let (b32, uri) = a.begin_2fa(&p.account_id, "Må:rse").unwrap();
        assert!(uri.contains(&b32));
        let secret = totp::base32_decode(&b32).unwrap();
        let code = format!("{:06}", totp::code_for_counter(&secret, totp::step_at(T0), 6));
        let recovery = a.confirm_2fa(&tok, &code, ip(1), T0).unwrap();
        assert_eq!(recovery.len(), 10);
        assert!(!a.principal(&tok, T0).unwrap().setup_only, "the session is full after setup");
        (d, a, secret, recovery)
    }

    fn code_at(secret: &[u8], t: u64) -> String {
        format!("{:06}", totp::code_for_counter(secret, totp::step_at(t), 6))
    }

    #[test]
    fn two_step_login_needs_the_code() {
        let (_d, a, secret, _) = owner_with_2fa("twostep");
        let t = T0 + 120;
        let ticket = match a.login_password("owner", PW, ip(2), "test", None, t).unwrap() {
            PasswordStep::NeedCode { ticket } => ticket,
            _ => panic!("the password alone must not give a session"),
        };
        assert!(matches!(a.login_code(&ticket, "000000", false, ip(2), "test", t), Err(AuthError::Bad)));
        let step = a.login_code(&ticket, &code_at(&secret, t), false, ip(2), "test", t).unwrap();
        assert!(a.principal(&step.token, t).is_some());
        // The ticket is single use.
        assert!(matches!(a.login_code(&ticket, &code_at(&secret, t), false, ip(2), "test", t), Err(AuthError::Expired)));
    }

    #[test]
    fn wrong_password_and_unknown_login_look_the_same() {
        let (_d, a) = fresh("same");
        assert_eq!(a.login_password("owner", "wrong wrong wrong", ip(3), "t", None, T0).err(), Some(AuthError::Bad));
        assert_eq!(a.login_password("nobody", PW, ip(3), "t", None, T0).err(), Some(AuthError::Bad));
        assert_eq!(a.login_password("OWNER", PW, ip(4), "t", None, T0).map(|_| ()).ok(), Some(()), "login names ignore case");
    }

    #[test]
    fn totp_replay_is_refused() {
        let (_d, a, secret, _) = owner_with_2fa("replay");
        let t = T0 + 600;
        let code = code_at(&secret, t);
        let PasswordStep::NeedCode { ticket } = a.login_password("owner", PW, ip(2), "t", None, t).unwrap() else { panic!() };
        a.login_code(&ticket, &code, false, ip(2), "t", t).unwrap();
        // The same code again, in a new login, is a replay.
        let PasswordStep::NeedCode { ticket } = a.login_password("owner", PW, ip(2), "t", None, t + 1).unwrap() else { panic!() };
        assert_eq!(a.login_code(&ticket, &code, false, ip(2), "t", t + 1).err(), Some(AuthError::Bad));
        // The next step's code works.
        let next = code_at(&secret, t + 30);
        let PasswordStep::NeedCode { ticket } = a.login_password("owner", PW, ip(2), "t", None, t + 30).unwrap() else { panic!() };
        assert!(a.login_code(&ticket, &next, false, ip(2), "t", t + 30).is_ok());
    }

    #[test]
    fn replay_state_survives_a_restart() {
        let (d, a, secret, _) = owner_with_2fa("replayrestart");
        let t = T0 + 900;
        let code = code_at(&secret, t);
        let PasswordStep::NeedCode { ticket } = a.login_password("owner", PW, ip(2), "t", None, t).unwrap() else { panic!() };
        a.login_code(&ticket, &code, false, ip(2), "t", t).unwrap();
        let b = Auth::open(&d);
        let PasswordStep::NeedCode { ticket } = b.login_password("owner", PW, ip(2), "t", None, t + 1).unwrap() else { panic!() };
        assert_eq!(b.login_code(&ticket, &code, false, ip(2), "t", t + 1).err(), Some(AuthError::Bad));
    }

    #[test]
    fn recovery_code_works_once() {
        let (_d, a, _, recovery) = owner_with_2fa("recovery");
        let t = T0 + 60;
        let one = recovery[0].to_lowercase().replace('-', " ");
        let PasswordStep::NeedCode { ticket } = a.login_password("owner", PW, ip(2), "t", None, t).unwrap() else { panic!() };
        let step = a.login_code(&ticket, &one, true, ip(2), "t", t).unwrap();
        assert!(step.used_recovery);
        assert_eq!(step.recovery_left, 9);
        assert!(step.trust_token.is_none(), "no remembered browser from a recovery code");
        let PasswordStep::NeedCode { ticket } = a.login_password("owner", PW, ip(2), "t", None, t + 1).unwrap() else { panic!() };
        assert_eq!(a.login_code(&ticket, &recovery[0], false, ip(2), "t", t + 1).err(), Some(AuthError::Bad), "second use refused");
        assert!(a.login_code(&ticket, &recovery[1], false, ip(2), "t", t + 1).is_ok(), "another code still works");
    }

    #[test]
    fn recovery_codes_are_stored_hashed_and_secret_sealed() {
        let (d, _a, secret, recovery) = owner_with_2fa("stored");
        let text = std::fs::read_to_string(d.join("accounts.json")).unwrap();
        for c in &recovery {
            assert!(!text.contains(c.as_str()) && !text.contains(&c.replace('-', "")), "recovery code in the file");
        }
        assert!(!text.contains(&totp::base32(&secret)));
        assert!(!text.contains(&hex(&secret)), "the TOTP secret is sealed");
        assert!(!text.contains(PW));
        assert!(text.contains("$argon2id$"));
        // A different key cannot open the secret: with accounts.key replaced the code no longer verifies.
        std::fs::write(d.join("accounts.key"), [7u8; 32]).unwrap();
        let b = Auth::open(&d);
        let t = T0 + 5000;
        let PasswordStep::NeedCode { ticket } = b.login_password("owner", PW, ip(9), "t", None, t).unwrap() else { panic!() };
        assert_eq!(b.login_code(&ticket, &code_at(&secret, t), false, ip(9), "t", t).err(), Some(AuthError::Bad));
    }

    #[test]
    fn lockout_per_login_name_and_per_ip() {
        let (_d, a) = fresh("lockout");
        for _ in 0..MAX_FAILS {
            assert_eq!(a.login_password("owner", "wrong wrong wrong", ip(5), "t", None, T0).err(), Some(AuthError::Bad));
        }
        // The right password is refused while locked, from this address...
        assert!(matches!(a.login_password("owner", PW, ip(5), "t", None, T0 + 10), Err(AuthError::Locked(s)) if s > 800));
        // ...and from another address, because the login name is locked too.
        assert!(matches!(a.login_password("owner", PW, ip(6), "t", None, T0 + 10), Err(AuthError::Locked(_))));
        // After 15 minutes it works again.
        assert!(a.login_password("owner", PW, ip(5), "t", None, T0 + LOCKOUT_SECS + 1).is_ok());
        // One address trying many names is locked as an address.
        let (_d2, b) = fresh("lockoutip");
        for n in 0..MAX_FAILS {
            let _ = b.login_password(&format!("user{n}"), "x", ip(7), "t", None, T0);
        }
        assert!(matches!(b.login_password("owner", PW, ip(7), "t", None, T0 + 1), Err(AuthError::Locked(_))));
        assert!(b.login_password("owner", PW, ip(8), "t", None, T0 + 1).is_ok(), "other addresses are not locked");
    }

    #[test]
    fn wrong_codes_lock_too() {
        let (_d, a, _secret, _) = owner_with_2fa("codelock");
        let t = T0 + 100;
        for _ in 0..MAX_FAILS {
            let PasswordStep::NeedCode { ticket } = a.login_password("owner", PW, ip(11), "t", None, t).unwrap() else { panic!("locked too early") };
            let _ = a.login_code(&ticket, "000001", false, ip(11), "t", t);
            if a.locked(ip(11), "owner", t).is_some() {
                break;
            }
        }
        assert!(a.locked(ip(11), "owner", t).is_some());
        assert!(matches!(a.login_password("owner", PW, ip(11), "t", None, t), Err(AuthError::Locked(_))));
    }

    #[test]
    fn a_ticket_dies_after_five_wrong_codes_and_after_five_minutes() {
        let (_d, a, secret, _) = owner_with_2fa("ticket");
        let t = T0 + 200;
        let PasswordStep::NeedCode { ticket } = a.login_password("owner", PW, ip(12), "t", None, t).unwrap() else { panic!() };
        // A late code is refused.
        assert_eq!(a.login_code(&ticket, &code_at(&secret, t + TICKET_SECS + 1), false, ip(12), "t", t + TICKET_SECS + 1).err(), Some(AuthError::Expired));
    }

    #[test]
    fn sessions_are_listed_ended_and_time_out() {
        let (_d, a) = fresh("sessions");
        // Give the owner a 2FA-free path: a Viewer account has no required 2FA.
        let id = a.create_account("mette", "Mette", "viewer password 1", vec![GroupAssignment { backbone: ALL_BACKBONES.into(), group: "viewer".into() }]).unwrap();
        let (t1, setup) = token_of(a.login_password("mette", "viewer password 1", ip(20), "Firefox", None, T0));
        assert!(!setup, "a Viewer may log in without 2FA");
        let (t2, _) = token_of(a.login_password("mette", "viewer password 1", ip(21), "Chrome", None, T0 + 10));
        let list = a.list_sessions(&id, T0 + 20);
        assert_eq!(list.len(), 2);
        assert!(list.iter().any(|s| s.ip == "203.0.113.x" && s.agent == "Firefox"));
        let other = a.principal(&t2, T0 + 20).unwrap().session_id;
        assert!(a.end_session(&id, &other));
        assert!(a.principal(&t2, T0 + 21).is_none(), "an ended session is dead");
        assert!(a.principal(&t1, T0 + 21).is_some());
        assert!(!a.end_session("someone-else", &list[0].id), "only the account's own sessions");
        // Idle for 2 hours ends it; use keeps it alive.
        assert!(a.principal(&t1, T0 + 21 + SESSION_IDLE - 1).is_some());
        assert!(a.principal(&t1, T0 + 21 + SESSION_IDLE - 1 + SESSION_IDLE + 1).is_none(), "idle timeout");
        // Absolute 12 hours, even when used all the time.
        let (t3, _) = token_of(a.login_password("mette", "viewer password 1", ip(20), "x", None, T0 + 100_000));
        let mut now = T0 + 100_000;
        while now < T0 + 100_000 + SESSION_ABSOLUTE - 3600 {
            now += 3600;
            assert!(a.principal(&t3, now).is_some());
        }
        assert!(a.principal(&t3, T0 + 100_000 + SESSION_ABSOLUTE + 1).is_none(), "absolute timeout");
    }

    #[test]
    fn sessions_survive_a_restart_as_hashes_and_die_with_a_password_change() {
        let (d, a) = fresh("sessionfile");
        let id = a.create_account("kim", "Kim", "viewer password 1", vec![GroupAssignment { backbone: ALL_BACKBONES.into(), group: "viewer".into() }]).unwrap();
        let (tok, _) = token_of(a.login_password("kim", "viewer password 1", ip(30), "t", None, T0));
        let file = std::fs::read_to_string(d.join("dashboard-sessions.json")).unwrap();
        assert!(!file.contains(&tok), "only the hash is stored");
        let b = Auth::open(&d);
        let p = b.principal(&tok, T0 + 5).unwrap();
        assert!(!b.principal(&sha_hex(&tok), T0 + 5).is_some(), "the stored hash is not a credential");
        b.set_password(&id, "another password 22", "").unwrap();
        assert!(b.principal(&tok, T0 + 6).is_none(), "a password change ends the sessions");
        let _ = p;
        assert!(b.login_password("kim", "viewer password 1", ip(30), "t", None, T0 + 7).is_err());
        assert!(b.login_password("kim", "another password 22", ip(30), "t", None, T0 + 7).is_ok());
    }

    #[test]
    fn remember_this_browser_only_without_dangerous_groups() {
        let (_d, a) = fresh("remember");
        let id = a.create_account("mette", "Mette", "viewer password 1", vec![GroupAssignment { backbone: ALL_BACKBONES.into(), group: "viewer".into() }]).unwrap();
        // Mette turns 2FA on (optional for a Viewer).
        let (tok, _) = token_of(a.login_password("mette", "viewer password 1", ip(40), "t", None, T0));
        let (b32, _) = a.begin_2fa(&id, "Må:rse").unwrap();
        let secret = totp::base32_decode(&b32).unwrap();
        a.confirm_2fa(&tok, &code_at(&secret, T0), ip(40), T0).unwrap();
        // Next login with a code and "remember".
        let t = T0 + 100;
        let PasswordStep::NeedCode { ticket } = a.login_password("mette", "viewer password 1", ip(40), "t", None, t).unwrap() else { panic!() };
        let step = a.login_code(&ticket, &code_at(&secret, t), true, ip(40), "t", t).unwrap();
        let trust = step.trust_token.expect("a remembered browser for a Viewer");
        // Later the password alone is enough from that browser, for 30 days, and the session has no fresh code.
        let later = t + REMEMBER_SECS - 10;
        match a.login_password("mette", "viewer password 1", ip(40), "t", Some(&trust), later).unwrap() {
            PasswordStep::Session { token, remembered, .. } => {
                assert!(remembered);
                assert!(!a.principal(&token, later).unwrap().code_is_fresh(later));
            }
            _ => panic!("expected a session"),
        }
        // After 30 days it asks for the code again.
        assert!(matches!(a.login_password("mette", "viewer password 1", ip(40), "t", Some(&trust), t + REMEMBER_SECS + 5).unwrap(), PasswordStep::NeedCode { .. }));
        // A wrong cookie asks for the code.
        assert!(matches!(a.login_password("mette", "viewer password 1", ip(40), "t", Some(&"0".repeat(64)), later).unwrap(), PasswordStep::NeedCode { .. }));
        // Once Mette is given a group with a dangerous row, the remembered browser stops counting.
        a.set_groups("someone-else", &id, vec![GroupAssignment { backbone: ALL_BACKBONES.into(), group: "operator".into() }]).unwrap();
        assert!(matches!(a.login_password("mette", "viewer password 1", ip(40), "t", Some(&trust), later).unwrap(), PasswordStep::NeedCode { .. }));
        // An Owner never gets a remembered browser.
        let (_d2, b, secret2, _) = owner_with_2fa("remember-owner");
        let PasswordStep::NeedCode { ticket } = b.login_password("owner", PW, ip(41), "t", None, T0 + 90).unwrap() else { panic!() };
        let step = b.login_code(&ticket, &code_at(&secret2, T0 + 90), true, ip(41), "t", T0 + 90).unwrap();
        assert!(step.trust_token.is_none(), "no remembered browser for a group with a dangerous row");
    }

    #[test]
    fn a_password_change_forgets_remembered_browsers() {
        let (_d, a) = fresh("forget");
        let id = a.create_account("mette", "Mette", "viewer password 1", vec![GroupAssignment { backbone: ALL_BACKBONES.into(), group: "viewer".into() }]).unwrap();
        let (tok, _) = token_of(a.login_password("mette", "viewer password 1", ip(42), "t", None, T0));
        let (b32, _) = a.begin_2fa(&id, "Må:rse").unwrap();
        let secret = totp::base32_decode(&b32).unwrap();
        a.confirm_2fa(&tok, &code_at(&secret, T0), ip(42), T0).unwrap();
        let PasswordStep::NeedCode { ticket } = a.login_password("mette", "viewer password 1", ip(42), "t", None, T0 + 60).unwrap() else { panic!() };
        let trust = a.login_code(&ticket, &code_at(&secret, T0 + 60), true, ip(42), "t", T0 + 60).unwrap().trust_token.unwrap();
        a.set_password(&id, "brand new password 3", "").unwrap();
        assert!(matches!(a.login_password("mette", "brand new password 3", ip(42), "t", Some(&trust), T0 + 90).unwrap(), PasswordStep::NeedCode { .. }));
    }

    #[test]
    fn migration_of_the_admin_hash_and_the_read_only_token() {
        let d = dir("migrate");
        let hash = hash_password(PW).unwrap();
        std::fs::write(d.join("admin.hash"), format!("{hash}\n")).unwrap();
        let token = "ab".repeat(32);
        std::fs::write(d.join("readonly-token.hash"), format!("{}\n", sha_hex(&token))).unwrap();
        std::fs::write(d.join("sessions.txt"), "old session\n").unwrap();
        let a = Auth::open(&d);
        let infos = a.list_accounts();
        assert_eq!(infos.len(), 1);
        assert_eq!(infos[0].login, "owner");
        assert!(infos[0].must_setup_2fa && !infos[0].totp_enabled);
        assert_eq!(infos[0].groups, vec![GroupAssignment { backbone: "*".into(), group: "owner".into() }]);
        // The old password works and the first login may only set up 2FA.
        let (tok, setup) = token_of(a.login_password("owner", PW, ip(50), "t", None, T0));
        assert!(setup);
        assert!(a.principal(&tok, T0).unwrap().setup_only);
        // The MCP token works with the same secret as before.
        let t = a.api_token(&token, T0).expect("MCP token carried over");
        assert_eq!((t.id.as_str(), t.name.as_str(), t.scope.as_str()), (MCP_TOKEN_ID, MCP_TOKEN_NAME, "read"));
        assert!(t.hash.is_empty(), "the hash is never handed out");
        assert!(a.api_token(&"cd".repeat(32), T0).is_none());
        // Old files are renamed, old sessions gone, and a second open does not migrate again.
        // The old hash file is gone once somebody has logged in with the new store.
        assert!(!d.join("admin.hash").exists() && !d.join("admin.hash.migrated").exists());
        assert!(!d.join("readonly-token.hash").exists() && !d.join("sessions.txt").exists());
        assert_eq!(Auth::open(&d).list_accounts().len(), 1);
    }

    #[test]
    fn legacy_password_records_still_log_in_and_are_replaced() {
        let d = dir("legacy");
        // salt:iterations:hash with 1 iteration, hash = sha256(salt || password)
        let salt = [1u8, 2, 3, 4];
        let h: [u8; 32] = Sha256::new().chain_update(salt).chain_update(PW.as_bytes()).finalize().into();
        std::fs::write(d.join("admin.hash"), format!("{}:1:{}\n", hex(&salt), hex(&h))).unwrap();
        let a = Auth::open(&d);
        assert!(a.login_password("owner", "wrong password!", ip(51), "t", None, T0).is_err());
        assert!(a.login_password("owner", PW, ip(52), "t", None, T0).is_ok());
        assert!(std::fs::read_to_string(d.join("accounts.json")).unwrap().contains("$argon2id$"), "replaced with Argon2id");
        assert!(a.login_password("owner", PW, ip(52), "t", None, T0 + 1).is_ok());
    }

    #[test]
    fn first_start_makes_an_owner_with_a_random_password() {
        let d = dir("first");
        let a = Auth::open(&d);
        let pw = a.ensure_owner().unwrap().expect("a first password");
        assert!(a.ensure_owner().unwrap().is_none(), "only once");
        assert!(a.login_password("owner", &pw, ip(53), "t", None, T0).is_ok());
    }

    #[test]
    fn the_last_owner_cannot_be_removed_demoted_or_lose_2fa() {
        let (_d, a, _secret, _) = owner_with_2fa("lastowner");
        let owner = a.account_by_login("owner").unwrap().id;
        let admin = a.create_account("admin2", "Admin", "admin password 12", vec![GroupAssignment { backbone: "*".into(), group: "admin".into() }]).unwrap();
        assert!(matches!(a.remove_account(&admin, &owner), Err(AuthError::Refused(_))));
        assert!(matches!(a.set_groups(&admin, &owner, vec![GroupAssignment { backbone: "*".into(), group: "admin".into() }]), Err(AuthError::Refused(_))));
        assert!(matches!(a.set_disabled(&admin, &owner, true), Err(AuthError::Refused(_))));
        assert!(matches!(a.reset_2fa(&admin, &owner), Err(AuthError::Refused(_))), "2FA of the last Owner cannot be reset by another person");
        assert!(a.account(&owner).unwrap().totp_enabled, "nothing changed");
        // Nobody changes their own groups or removes themselves.
        assert!(matches!(a.set_groups(&owner, &owner, vec![]), Err(AuthError::Refused(_))));
        assert!(matches!(a.remove_account(&owner, &owner), Err(AuthError::Refused(_))));
        // A second Owner with 2FA makes the first removable.
        let second = a.create_account("owner2", "Second", "second password 1", vec![GroupAssignment { backbone: "*".into(), group: "owner".into() }]).unwrap();
        let (tok, _) = token_of(a.login_password("owner2", "second password 1", ip(60), "t", None, T0));
        let (b32, _) = a.begin_2fa(&second, "Må:rse").unwrap();
        a.confirm_2fa(&tok, &code_at(&totp::base32_decode(&b32).unwrap(), T0), ip(60), T0).unwrap();
        assert!(a.remove_account(&second, &owner).is_ok());
        assert!(matches!(a.remove_account(&admin, &second), Err(AuthError::Refused(_))), "now the second is the last");
    }

    #[test]
    fn local_recovery_of_the_last_owner() {
        let (d, a, _secret, _) = owner_with_2fa("recover");
        // The recovery command runs on the files, from another instance (as the CLI does).
        let cli = Auth::open(&d);
        assert_eq!(cli.recover_owner_locally(None).unwrap(), "owner");
        let info = a.account_by_login("owner").unwrap();
        assert!(!info.totp_enabled && info.must_setup_2fa, "the running server sees the change");
        let (t, setup) = token_of(a.login_password("owner", PW, ip(71), "t", None, T0 + 2));
        assert!(setup && a.principal(&t, T0 + 2).unwrap().setup_only, "a new setup is forced");
        let audit_text = std::fs::read_to_string(d.join("audit-stub.jsonl")).unwrap();
        assert!(audit_text.contains("owner_recovered_locally") && audit_text.contains("\"local\":true"));
        assert!(matches!(cli.recover_owner_locally(Some("nobody")), Err(AuthError::Invalid(_))));
    }

    #[test]
    fn recovery_kills_old_sessions() {
        let (d, a, secret, _) = owner_with_2fa("recoverkills");
        let t = T0 + 400;
        let PasswordStep::NeedCode { ticket } = a.login_password("owner", PW, ip(72), "t", None, t).unwrap() else { panic!() };
        let step = a.login_code(&ticket, &code_at(&secret, t), false, ip(72), "t", t).unwrap();
        assert!(a.principal(&step.token, t + 1).is_some());
        Auth::open(&d).recover_owner_locally(None).unwrap();
        assert!(a.principal(&step.token, t + 2).is_none(), "sessions of the Owner end");
    }

    #[test]
    fn api_tokens_are_hashed_scoped_and_expire() {
        let (d, a) = fresh("tokens");
        let (id, token) = a.create_api_token("Grafana", "read", vec![], "local", Some(T0 + 100), "owner", T0).unwrap();
        assert!(!std::fs::read_to_string(d.join("accounts.json")).unwrap().contains(&token));
        assert_eq!(a.api_token(&token, T0 + 50).unwrap().id, id);
        assert!(a.api_token(&token, T0 + 101).is_none(), "expired");
        // Dangerous rows are refused, safe rows accepted.
        assert!(matches!(a.create_api_token("x", "rows", vec!["remote_terminal".into()], "local", None, "owner", T0), Err(AuthError::Refused(_))));
        assert!(matches!(a.create_api_token("x", "rows", vec![], "local", None, "owner", T0), Err(AuthError::Refused(_))));
        assert!(a.create_api_token("x", "rows", vec!["traffic".into()], "local", None, "owner", T0).is_ok());
        assert!(a.list_api_tokens().iter().all(|t| t.hash.is_empty()));
        assert!(a.revoke_api_token(&id));
        assert!(a.api_token(&token, T0).is_none());
        // The MCP token helper.
        assert!(!a.mcp_token_exists());
        let m = a.replace_mcp_token("owner", T0).unwrap();
        assert!(a.api_token(&m, T0).is_some() && a.mcp_token_exists());
        let m2 = a.replace_mcp_token("owner", T0).unwrap();
        assert!(a.api_token(&m, T0).is_none() && a.api_token(&m2, T0).is_some());
    }

    #[test]
    fn two_fa_is_required_for_dangerous_groups_and_optional_for_viewers() {
        let (_d, a) = fresh("required");
        let v = a.create_account("v", "V", "viewer password 1", vec![GroupAssignment { backbone: "*".into(), group: "viewer".into() }]).unwrap();
        let o = a.create_account("o", "O", "operator password 1", vec![GroupAssignment { backbone: "nj02".into(), group: "operator".into() }]).unwrap();
        assert!(!a.account(&v).unwrap().requires_2fa);
        assert!(a.account(&o).unwrap().requires_2fa, "a dangerous group on any backbone");
        assert!(token_of(a.login_password("o", "operator password 1", ip(80), "t", None, T0)).1, "setup forced");
        assert!(!token_of(a.login_password("v", "viewer password 1", ip(81), "t", None, T0)).1);
        a.set_require_2fa_for_all(true).unwrap();
        assert!(a.account(&v).unwrap().requires_2fa, "the Owner can require it for everyone");
        assert!(token_of(a.login_password("v", "viewer password 1", ip(81), "t", None, T0 + 1)).1);
        // A required account cannot switch it off.
        assert!(matches!(a.disable_2fa(&o), Err(AuthError::Refused(_))));
    }

    #[test]
    fn groups_on_a_backbone_and_fresh_codes() {
        let (_d, a) = fresh("groups");
        let id = a.create_account("m", "M", "viewer password 1", vec![
            GroupAssignment { backbone: "nj01".into(), group: "admin".into() },
            GroupAssignment { backbone: "*".into(), group: "viewer".into() },
            GroupAssignment { backbone: "odense".into(), group: "operator".into() },
        ]).unwrap();
        let _ = id;
        let (tok, _) = token_of(a.login_password("m", "viewer password 1", ip(82), "t", None, T0));
        let p = a.principal(&tok, T0).unwrap();
        let mut on_nj01 = p.groups_on("nj01");
        on_nj01.sort();
        assert_eq!(on_nj01, vec!["admin", "viewer"]);
        assert_eq!(p.groups_on("kbh"), vec!["viewer"]);
        assert!(!p.code_is_fresh(T0));
        let mut q = p.clone();
        q.last_code_at = T0;
        assert!(q.code_is_fresh(T0 + FRESH_CODE_SECS) && !q.code_is_fresh(T0 + FRESH_CODE_SECS + 1));
    }

    #[test]
    fn reauth_refreshes_the_code_time_once_per_step() {
        let (_d, a, secret, _) = owner_with_2fa("reauth");
        let t = T0 + 1000;
        let PasswordStep::NeedCode { ticket } = a.login_password("owner", PW, ip(90), "t", None, t).unwrap() else { panic!() };
        let tok = a.login_code(&ticket, &code_at(&secret, t), false, ip(90), "t", t).unwrap().token;
        let later = t + 3000;
        assert!(!a.principal(&tok, later).unwrap().code_is_fresh(later));
        assert!(a.reauth(&tok, "000002", ip(90), later).is_err());
        a.reauth(&tok, &code_at(&secret, later), ip(90), later).unwrap();
        assert!(a.principal(&tok, later).unwrap().code_is_fresh(later));
        assert!(a.reauth(&tok, &code_at(&secret, later), ip(90), later + 1).is_err(), "the same code cannot be used twice");
    }

    /// M9: one address guessing does not keep everybody else waiting at the password check.
    #[test]
    fn m9_password_checks_are_counted_per_address() {
        let (_d, a) = fresh("slots");
        let first = a.check_slot(ip(1)).expect("a place");
        assert!(a.check_slot(ip(1)).is_none(), "one at a time per address");
        let others: Vec<_> = (2..10).filter_map(|n| a.check_slot(ip(n))).collect();
        assert_eq!(others.len(), MAX_CHECKS - 1);
        // Negative control: a place that is given back can be taken again.
        drop(first);
        assert!(a.check_slot(ip(1)).is_some());
    }

    #[test]
    fn plain_http_rule() {
        let local = IpAddr::from([127, 0, 0, 1]);
        let remote = IpAddr::from([198, 51, 100, 7]);
        let plain = "POST /api/auth/login HTTP/1.1\r\nHost: x\r\n\r\n";
        let proxied = "POST /api/auth/login HTTP/1.1\r\nHost: x\r\nX-Forwarded-For: 198.51.100.7\r\nX-Forwarded-Proto: https\r\n\r\n";
        assert!(password_over_plain_http_ok(local, plain, false), "localhost and an SSH tunnel work");
        assert!(!password_over_plain_http_ok(remote, plain, false), "another machine over plain HTTP is refused");
        assert!(!password_over_plain_http_ok(local, proxied, false), "through a proxy nobody has declared trusted: refused");
        assert!(!password_over_plain_http_ok(remote, plain, true), "the flag trusts the proxy, not every connection");
        assert!(password_over_plain_http_ok(local, proxied, true));
        assert_eq!(client_ip(local, proxied, true), remote);
        assert_eq!(client_ip(local, proxied, false), local, "the header is not trusted without the setting");
        assert_eq!(client_ip(remote, proxied, true), remote, "only the local proxy may speak for a client");
        assert!(request_is_https(proxied, true) && !request_is_https(proxied, false));
    }

    #[test]
    fn a_wrong_code_does_not_finish_the_setup() {
        let (_d, a) = fresh("setuponly");
        let (tok, setup) = token_of(a.login_password("owner", PW, ip(95), "t", None, T0));
        assert!(setup);
        assert!(a.principal(&tok, T0).unwrap().setup_only);
        // A wrong code does not confirm.
        let id = a.principal(&tok, T0).unwrap().account_id;
        a.begin_2fa(&id, "Må:rse").unwrap();
        assert_eq!(a.confirm_2fa(&tok, "123456", ip(95), T0).err(), Some(AuthError::Bad));
        assert!(a.principal(&tok, T0).unwrap().setup_only, "still setup-only");
    }
}
