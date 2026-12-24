//! The hub side of "one dashboard over several backbones" (work package 3B of the dashboard redesign; design in
//! `docs/maybe/dashboard-concept.md`, the format in `docs/reference/hub-feed.md`, notes in
//! `docs/maybe/dashboard-3b-notes.md`).
//!
//! This server is a *hub* for the backbones it is connected to. It
//!
//! * connects from a pairing code (`MHUB1;...`): TLS with the pin from the code, then trust of the received
//!   authority; the credential is stored sealed ([`Hub::connect`]),
//! * pulls the signed feed of every backbone each minute with back-off, checks the Ed25519 signature and the key pinned
//!   at pairing, and keeps the minutes in a downsampling history ([`history`]),
//! * says honestly what it knows ([`State`]): last seen, never zeros for a gap,
//! * answers the dashboard ([`api`]): the list, time series (one backbone or combined), the overview graphs
//!   ([`overview`]), the link graph.
//!
//! This server is in the data too, as the backbone [`LOCAL`]: the same feed is built from the running program each
//! minute ([`Hub::pull_local`]), without network or signature.
//!
//! Commands to a backbone are built, permitted and audited in [`commands`]; [`Hub::post_command`] sends them.

pub mod api;
pub mod client;
pub mod commands;
pub mod graph;
pub mod history;
pub mod overview;
pub mod read;

use crate::access::store::LOCAL;
use crate::hubs::feed::{self, FeedSource};
use crate::hubs::server::{FEED_DOMAIN, REPLY_DOMAIN};
use crate::hubs::{clean_name, from_hex, hex, random_hex};
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{ChaCha20Poly1305, Key, Nonce};
use client::{NetError, Target, Trust};
use ed25519_dalek::{Signature, Signer, SigningKey, VerifyingKey};
use history::{History, Row};
use rand_core::RngCore;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::collections::{BTreeMap, HashMap};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, OnceLock};

pub const FILE: &str = "hub-backbones.json";
const VAULT_FILE: &str = "hub-vault.key";
/// How often the feed is pulled.
pub const PULL_SECS: u64 = 60;
/// Older than this the values are marked slow; older than [`NOT_REACHED_AFTER`] the backbone is not reached.
pub const SLOW_AFTER: u64 = 120;
pub const NOT_REACHED_AFTER: u64 = 600;
/// A backbone older than this does not get compatibility work (the newest version only).
pub const MIN_BACKBONE_VERSION: &str = "0.9.51";
pub const MAX_BACKBONES: usize = 32;
/// At most this many links of one backbone go to the page (the feed itself sends no more).
const MAX_PAGE_LINKS: usize = 100;
/// The minutes pulled again on each request: the last minute of the previous answer was probably not finished.
const OVERLAP_SECS: u32 = 120;
const SAVE_EVERY_SECS: u64 = 300;
/// How long packet types (`byType`) are kept, in memory only.
pub const TYPES_SECS: u32 = 86_400;

/// The system clock in Unix seconds.
pub fn unix_now() -> u64 {
    crate::audit::unix_now()
}

// ------------------------------------------------------------------------------------------------------------
// State
// ------------------------------------------------------------------------------------------------------------

/// How fresh and usable what the hub knows about a backbone is.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum State {
    /// Never answered yet.
    Connecting,
    /// Last feed under 2 minutes ago.
    Ok,
    /// 2 to 10 minutes.
    Slow,
    /// Over 10 minutes (or the last tries failed and the values are old).
    NotReached,
    /// The backbone refused the credential: it stopped letting this hub see it.
    Revoked,
    /// The backbone's ceiling for this hub is none: paired, but no reading.
    Paused,
    /// The backbone speaks an older feed version: it must be updated first.
    TooOld,
}

impl State {
    /// The word for the state in answers to the page.
    pub fn id(self) -> &'static str {
        match self {
            State::Connecting => "connecting",
            State::Ok => "ok",
            State::Slow => "slow",
            State::NotReached => "not_reached",
            State::Revoked => "revoked",
            State::Paused => "paused",
            State::TooOld => "too_old",
        }
    }
}

/// Why the last try failed.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Problem {
    /// `refused`, `timeout`, `unreachable`, `certificate`, `signature`, `bad_answer`, `throttled`, `revoked`, `paused`, `too_old`.
    pub code: String,
    pub message: String,
    pub since: u64,
}

impl Problem {
    /// A problem that began at `now`.
    fn new(code: &str, message: impl Into<String>, now: u64) -> Problem {
        Problem { code: code.into(), message: message.into(), since: now }
    }
}

/// The state shown for a backbone. A refusal (revoked, paused, too old) counts until the next good answer; anything else
/// is judged by the age of the last good answer, so a single failed try does not turn a fresh backbone red.
pub fn state_of(now: u64, last_ok: Option<u64>, problem: Option<&Problem>) -> State {
    match problem.map(|p| p.code.as_str()) {
        Some("revoked") => return State::Revoked,
        Some("paused") => return State::Paused,
        Some("too_old") => return State::TooOld,
        _ => {}
    }
    match last_ok {
        None => {
            if problem.is_some_and(|p| now.saturating_sub(p.since) > NOT_REACHED_AFTER) { State::NotReached } else { State::Connecting }
        }
        Some(t) => match now.saturating_sub(t) {
            a if a < SLOW_AFTER => State::Ok,
            a if a < NOT_REACHED_AFTER => State::Slow,
            _ => State::NotReached,
        },
    }
}

/// Seconds to wait after the `fails`-th failure in a row.
pub fn backoff_secs(fails: u32, code: &str) -> u64 {
    if matches!(code, "revoked" | "paused" | "too_old") {
        return 300;
    }
    (20u64 << fails.saturating_sub(1).min(4)).min(300)
}

/// The numbers in a version text, in order.
fn version_parts(text: &str) -> Vec<u64> {
    text.split(|c: char| !c.is_ascii_digit()).filter(|p| !p.is_empty()).map(|p| p.parse().unwrap_or(0)).collect()
}

/// True when `version` is at least [`MIN_BACKBONE_VERSION`] (numbers compared part by part).
pub fn version_ok(version: &str) -> bool {
    let (have, need) = (version_parts(version), version_parts(MIN_BACKBONE_VERSION));
    !have.is_empty() && have >= need
}

// ------------------------------------------------------------------------------------------------------------
// Stored and live data
// ------------------------------------------------------------------------------------------------------------

/// One connected backbone as it is stored in `FILE`.
#[derive(Clone, Serialize, Deserialize)]
struct Conn {
    id: String,
    /// How this hub calls the backbone (renamable).
    name: String,
    /// The name the backbone gave itself in the code.
    remote_name: String,
    address: String,
    /// The backbone's signing key, pinned at pairing.
    key: String,
    version: String,
    host: String,
    port: u16,
    /// The authority certificate (public).
    ca: String,
    credential: String,
    /// Sealed with the vault key.
    token: String,
    added: u64,
    added_by: String,
}

/// The content of `FILE`.
#[derive(Default, Serialize, Deserialize)]
struct Saved {
    /// The hub's own Ed25519 seed, sealed. It never leaves this computer.
    seed: String,
    hub_name: String,
    backbones: Vec<Conn>,
}

/// What the hub knows about one backbone while it runs.
#[derive(Default)]
struct Live {
    cursor: u32,
    last_ok: Option<u64>,
    problem: Option<Problem>,
    fails: u32,
    next_due: u64,
    busy: bool,
    /// The last accepted payload (parsed) and its envelope as evidence.
    snapshot: Option<Value>,
    evidence: Option<(String, String)>,
    /// Earlier counters of each link, to turn them into rates: name -> (time, rx, tx).
    prev_links: HashMap<String, (u64, u64, u64)>,
    rates: HashMap<String, (Option<f64>, Option<f64>)>,
    history: History,
    last_saved: u64,
    /// Packet counts by type per minute, the last [`TYPES_SECS`], and their names. Filled again after a start.
    types: BTreeMap<u32, Vec<u64>>,
    type_names: Value,
    types_filled: bool,
}

/// This server as a backbone of its own hub.
#[derive(Clone)]
struct Local {
    name: String,
    /// The node address, 32 hex digits.
    address: String,
    /// The public host name, when the server has one (only used to draw the link graph).
    host: String,
}

/// The state behind the lock of the hub.
struct Inner {
    saved: Saved,
    seed: [u8; 32],
    vault: [u8; 32],
    /// One per connected backbone, and one for [`LOCAL`] once [`Hub::set_local`] has run.
    live: HashMap<String, Live>,
    local: Option<Local>,
}

/// The hub of one data folder; `cap` is the size limit of all histories in bytes.
pub struct Hub {
    pub dir: PathBuf,
    pub cap: u64,
    inner: Mutex<Inner>,
    /// Kept answers of on-demand reads ([`read`]), in memory only.
    reads: read::Reads,
}

static HUB: OnceLock<Arc<Hub>> = OnceLock::new();

#[cfg(test)]
thread_local! {
    static PUBLISHED: std::cell::RefCell<Vec<String>> = const { std::cell::RefCell::new(Vec::new()) };
}

/// The hub of this process, once [`start`] has run.
pub fn hub() -> Option<Arc<Hub>> {
    HUB.get().cloned()
}

/// Opens the hub of a data folder, registers the backbone ids with the access layer and starts the puller.
pub fn start(dir: &Path, address: &[u8; 16], public_host: Option<&str>) -> Arc<Hub> {
    let hub = Hub::open(dir);
    hub.set_local(public_host.unwrap_or("This server"), &hex(address), public_host.unwrap_or(""));
    let _ = HUB.set(hub.clone());
    let puller = hub.clone();
    std::thread::spawn(move || puller.run());
    hub
}

/// Encrypts with the vault key (ChaCha20-Poly1305, random nonce): hex of nonce and ciphertext. `aad` ties it to its use.
fn seal(key: &[u8; 32], aad: &str, plain: &[u8]) -> String {
    let mut nonce = [0u8; 12];
    rand_core::OsRng.fill_bytes(&mut nonce);
    let ct = ChaCha20Poly1305::new(Key::from_slice(key)).encrypt(Nonce::from_slice(&nonce), Payload { msg: plain, aad: aad.as_bytes() }).unwrap_or_default();
    format!("{}{}", hex(&nonce), hex(&ct))
}

/// Opens what `seal` made; `None` if it is damaged or the key or `aad` does not match.
fn unseal(key: &[u8; 32], aad: &str, sealed: &str) -> Option<Vec<u8>> {
    let raw = from_hex(sealed)?;
    if raw.len() < 12 + 16 {
        return None;
    }
    ChaCha20Poly1305::new(Key::from_slice(key)).decrypt(Nonce::from_slice(&raw[..12]), Payload { msg: &raw[12..], aad: aad.as_bytes() }).ok()
}

/// The first 8 characters, to show a key or signature.
fn short(text: &str) -> String {
    text.chars().take(8).collect()
}

/// Why a request about backbones failed: a code for the page and a plain message.
#[derive(Debug)]
pub struct Failure {
    pub code: String,
    pub message: String,
}

/// A `Failure`.
fn failure(code: &str, message: impl Into<String>) -> Failure {
    Failure { code: code.into(), message: message.into() }
}

/// Opens a signed envelope: the signer must be the pinned key and the signature must hold for `domain + payload`.
fn open_envelope(domain: &[u8], envelope: &Value, pinned_key: &str) -> Result<Value, String> {
    let (payload, sig, signer) = (envelope["payload"].as_str(), envelope["sig"].as_str(), envelope["signer"].as_str());
    let (Some(payload), Some(sig), Some(signer)) = (payload, sig, signer) else { return Err("the answer is not a signed envelope".into()) };
    if !signer.eq_ignore_ascii_case(pinned_key) {
        return Err(format!("signed by {}, but this backbone was paired with {}", short(signer), short(pinned_key)));
    }
    let key_bytes: [u8; 32] = from_hex(pinned_key).and_then(|b| b.try_into().ok()).ok_or("the stored key is damaged")?;
    let sig_bytes: [u8; 64] = from_hex(sig).and_then(|b| b.try_into().ok()).ok_or("the signature is damaged")?;
    let key = VerifyingKey::from_bytes(&key_bytes).map_err(|_| "the stored key is damaged")?;
    let mut message = domain.to_vec();
    message.extend_from_slice(payload.as_bytes());
    key.verify_strict(&message, &Signature::from_bytes(&sig_bytes)).map_err(|_| "the signature does not match the key pinned at pairing")?;
    serde_json::from_str(payload).map_err(|_| "the signed text is not JSON".to_string())
}

impl Hub {
    /// Opens the hub of a data folder: the vault key, the connections, the signing seed and the histories.
    /// A damaged vault key and the connections sealed under it are kept as `*.damaged` and a new key is made.
    pub fn open(dir: &Path) -> Arc<Hub> {
        let _ = std::fs::create_dir_all(dir);
        let stored = std::fs::read(dir.join(VAULT_FILE));
        let vault = match stored.as_ref().ok().and_then(|b| <[u8; 32]>::try_from(b.as_slice()).ok()) {
            Some(key) => key,
            None => {
                // As with the accounts key: a damaged key is never just overwritten. It and the data sealed under it
                // are set aside, so both can be restored from a backup.
                if !matches!(&stored, Err(e) if e.kind() == std::io::ErrorKind::NotFound) {
                    let _ = std::fs::rename(dir.join(VAULT_FILE), dir.join(format!("{VAULT_FILE}.damaged")));
                    if let Ok(saved) = std::fs::read(dir.join(FILE)) {
                        let _ = crate::private_file::write(&dir.join(format!("{FILE}.damaged")), &saved, true);
                    }
                    crate::settings::report(format!("  Hub: {VAULT_FILE} is damaged, so no connected backbone can be read. It and {FILE} were kept as *.damaged; restore both, or connect the backbones again"), true);
                }
                let mut key = [0u8; 32];
                rand_core::OsRng.fill_bytes(&mut key);
                let _ = crate::private_file::write(&dir.join(VAULT_FILE), &key, true);
                key
            }
        };
        let mut saved: Saved = std::fs::read_to_string(dir.join(FILE)).ok().and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default();
        let mut fresh_seed = false;
        let seed = match unseal(&vault, "seed", &saved.seed).and_then(|b| <[u8; 32]>::try_from(b.as_slice()).ok()) {
            Some(seed) => seed,
            None => {
                let mut seed = [0u8; 32];
                rand_core::OsRng.fill_bytes(&mut seed);
                saved.seed = seal(&vault, "seed", &seed);
                fresh_seed = true;
                seed
            }
        };
        if saved.hub_name.is_empty() {
            saved.hub_name = format!("hub-{}", random_hex(2));
        }
        let mut live = HashMap::new();
        for conn in &saved.backbones {
            live.insert(conn.id.clone(), Self::load_live(dir, &conn.id, &conn.name));
        }
        let hub = Arc::new(Hub { dir: dir.to_path_buf(), cap: history::DEFAULT_CAP, inner: Mutex::new(Inner { saved, seed, vault, live, local: None }), reads: Default::default() });
        if fresh_seed {
            hub.save_conns();
        }
        hub.register_ids();
        hub
    }

    /// The stored history and last accepted feed of one backbone.
    fn load_live(dir: &Path, id: &str, name: &str) -> Live {
        let (history, skipped) = History::load(dir, id);
        if skipped > 0 {
            crate::settings::report(format!("  Hub: the history of {name} had {skipped} damaged bytes; the rest was kept"), true);
        }
        let mut live = Live { cursor: history.newest().unwrap_or(0), history, ..Live::default() };
        if let Some(last) = std::fs::read_to_string(dir.join("hub-history").join(format!("{id}.last.json"))).ok().and_then(|t| serde_json::from_str::<Value>(&t).ok()) {
            live.last_ok = last["receivedAt"].as_u64();
            live.snapshot = serde_json::from_str(last["payload"].as_str().unwrap_or("")).ok();
            live.evidence = Some((last["sig"].as_str().unwrap_or("").into(), last["signer"].as_str().unwrap_or("").into()));
        }
        live
    }

    /// Makes this server a backbone of its own hub and loads what was stored about it.
    pub fn set_local(&self, name: &str, address: &str, host: &str) {
        let live = Self::load_live(&self.dir, LOCAL, name);
        let mut inner = self.lock();
        inner.local = Some(Local { name: name.into(), address: address.into(), host: host.into() });
        inner.live.insert(LOCAL.into(), live);
    }

    /// Takes the lock of the hub; a poisoned lock is still used.
    fn lock(&self) -> std::sync::MutexGuard<'_, Inner> {
        self.inner.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Writes the connections to `FILE`; an error is reported at startup lines, not returned.
    fn save_conns(&self) {
        let text = serde_json::to_string_pretty(&self.lock().saved).unwrap_or_default();
        if let Err(error) = crate::private_file::write(&self.dir.join(FILE), text.as_bytes(), true) {
            crate::settings::report(format!("  Hub: the connections could not be saved: {error}"), true);
        }
    }

    /// Tells the access layer which backbones exist, so the matrix per backbone works.
    fn register_ids(&self) {
        let ids: Vec<String> = self.lock().saved.backbones.iter().map(|c| c.id.clone()).collect();
        // Tests of the hub do not touch the process-wide list of the access layer (other tests read it); they read what was published here.
        #[cfg(test)]
        PUBLISHED.with(|p| *p.borrow_mut() = ids);
        #[cfg(not(test))]
        crate::access::set_connected_backbones(ids);
    }

    /// The name this hub gives when it pairs.
    pub fn hub_name(&self) -> String {
        self.lock().saved.hub_name.clone()
    }

    /// The hub's Ed25519 public key in hex.
    pub fn public_key(&self) -> String {
        hex(&SigningKey::from_bytes(&self.lock().seed).verifying_key().to_bytes())
    }

    /// Signs with the hub's key: `domain + text` (work package 3C: `maarse/hub-command/v1\n`). Returns 128 hex digits.
    pub fn sign(&self, domain: &[u8], text: &str) -> String {
        let mut bytes = domain.to_vec();
        bytes.extend_from_slice(text.as_bytes());
        hex(&SigningKey::from_bytes(&self.lock().seed).sign(&bytes).to_bytes())
    }

    // ---- connecting ----

    /// Connects a backbone from a pairing code. Does the pairing (pinned TLS), stores the credential sealed and pulls
    /// the first feed. A wrong pin sends nothing, so the code stays usable.
    pub fn connect(&self, code_text: &str, name: Option<&str>, by: &str, now: u64) -> Result<Value, Failure> {
        let code = client::parse_code(code_text).map_err(|m| failure("bad_code", m))?;
        let name = clean_name(name.filter(|n| !n.trim().is_empty()).unwrap_or(&code.name), 32);
        if name.is_empty() {
            return Err(failure("bad_name", "Give the backbone a name (letters, digits and spaces)."));
        }
        let (hub_name, hub_key) = {
            let inner = self.lock();
            if inner.saved.backbones.len() >= MAX_BACKBONES {
                return Err(failure("too_many", format!("At most {MAX_BACKBONES} backbones can be connected.")));
            }
            if inner.saved.backbones.iter().any(|c| c.address == code.address) {
                return Err(failure("already", "This backbone is already connected."));
            }
            if inner.saved.backbones.iter().any(|c| c.name.eq_ignore_ascii_case(&name)) {
                return Err(failure("name_taken", "Another backbone has this name. Choose another."));
            }
            (inner.saved.hub_name.clone(), hex(&SigningKey::from_bytes(&inner.seed).verifying_key().to_bytes()))
        };
        let target = Target { host: code.host.clone(), port: code.port, trust: Trust::Pin(code.pin.clone()) };
        let body = json!({"secret": code.secret, "hubKey": hub_key, "hubName": hub_name}).to_string();
        let (status, answer) = client::request(&target, "POST", "/hub/v1/pair", None, Some(&body)).map_err(|e| match e.code {
            "certificate" => failure("pin", "The certificate at that address is not the one in the code, so nothing was sent. Check the address, or make a new code."),
            _ => failure(e.code, format!("The backbone could not be reached at {}:{} ({}).", code.host, code.port, e.message)),
        })?;
        if status != 200 || answer["ok"] != true {
            let message = &short_message(answer["message"].as_str().unwrap_or("The backbone refused the pairing."));
            return Err(failure(answer["code"].as_str().unwrap_or("refused"), match answer["code"].as_str() {
                Some("pairing_refused") => "The code was refused: it is wrong, already used or has expired. Make a new code on that backbone.".to_string(),
                _ => message.to_string(),
            }));
        }
        let text = |v: &Value| v.as_str().unwrap_or("").to_string();
        let (credential, token, ca) = (text(&answer["credential"]), text(&answer["token"]), text(&answer["ca"]));
        let (key, address, version) = (text(&answer["backbone"]["key"]), text(&answer["backbone"]["address"]), text(&answer["backbone"]["version"]));
        if credential.is_empty() || token.is_empty() || ca.is_empty() || from_hex(&key).is_none_or(|k| k.len() != 32) {
            return Err(failure("bad_answer", "The backbone's answer was incomplete."));
        }
        if !address.eq_ignore_ascii_case(&code.address) {
            let _ = client::request(&Target { trust: Trust::Authority(ca.clone()), ..target }, "POST", "/hub/v1/disconnect", Some(&token), Some("{}"));
            return Err(failure("bad_answer", "The backbone answered with another address than the code. Nothing was connected."));
        }
        let id = format!("bb{}", random_hex(4));
        {
            let mut inner = self.lock();
            let sealed = seal(&inner.vault, &format!("token:{id}"), token.as_bytes());
            inner.saved.backbones.push(Conn {
                id: id.clone(), name, remote_name: code.name.clone(), address: code.address.clone(), key, version, host: code.host, port: code.port, ca, credential, token: sealed, added: now,
                added_by: by.into(),
            });
            inner.live.insert(id.clone(), Live { next_due: now, ..Live::default() });
        }
        self.save_conns();
        self.register_ids();
        let _ = self.pull(&id, now);
        self.view(&id, now).ok_or_else(|| failure("gone", "The backbone disappeared while it was connected."))
    }

    /// Removes the connection and its history. The backbone is told (best effort) so it drops this hub too.
    pub fn disconnect(&self, id: &str) -> bool {
        let Some((target, token)) = self.target(id) else { return false };
        let _ = client::request(&target, "POST", "/hub/v1/disconnect", Some(&token), Some("{}"));
        {
            let mut inner = self.lock();
            inner.saved.backbones.retain(|c| c.id != id);
            inner.live.remove(id);
        }
        self.reads.forget(id);
        History::delete_files(&self.dir, id);
        let _ = std::fs::remove_file(self.dir.join("hub-history").join(format!("{id}.last.json")));
        self.save_conns();
        self.register_ids();
        true
    }

    /// Changes the name this hub uses for a backbone; names are unique, ignoring case.
    pub fn rename(&self, id: &str, name: &str) -> Result<(), Failure> {
        let name = clean_name(name, 32);
        if name.is_empty() {
            return Err(failure("bad_name", "Give the backbone a name (letters, digits and spaces)."));
        }
        {
            let mut inner = self.lock();
            if inner.saved.backbones.iter().any(|c| c.id != id && c.name.eq_ignore_ascii_case(&name)) {
                return Err(failure("name_taken", "Another backbone has this name. Choose another."));
            }
            let Some(conn) = inner.saved.backbones.iter_mut().find(|c| c.id == id) else { return Err(failure("no_backbone", "No such backbone.")) };
            conn.name = name;
        }
        self.save_conns();
        Ok(())
    }

    /// Makes the next pull due now (the ticker picks it up within a second).
    pub fn retry_now(&self, id: &str) -> bool {
        if id == LOCAL {
            return false;
        }
        match self.lock().live.get_mut(id) {
            Some(live) => {
                live.next_due = 0;
                true
            }
            None => false,
        }
    }

    /// The ids of the connected backbones.
    pub fn ids(&self) -> Vec<String> {
        self.lock().saved.backbones.iter().map(|c| c.id.clone()).collect()
    }

    /// How to reach a backbone, with its token unsealed; `None` if unknown or the token cannot be opened.
    fn target(&self, id: &str) -> Option<(Target, String)> {
        let inner = self.lock();
        let conn = inner.saved.backbones.iter().find(|c| c.id == id)?;
        let token = String::from_utf8(unseal(&inner.vault, &format!("token:{id}"), &conn.token)?).ok()?;
        Some((Target { host: conn.host.clone(), port: conn.port, trust: Trust::Authority(conn.ca.clone()) }, token))
    }

    // ---- pulling ----

    /// The ticker: starts a pull for every backbone that is due, one thread each.
    fn run(self: Arc<Self>) {
        let mut last_compact = 0u64;
        loop {
            std::thread::sleep(std::time::Duration::from_secs(1));
            let now = unix_now();
            self.reads.sweep(now);
            let due: Vec<String> = {
                let mut inner = self.lock();
                let ids: Vec<String> = inner.live.iter().filter(|(_, l)| !l.busy && l.next_due <= now).map(|(id, _)| id.clone()).collect();
                for id in &ids {
                    if let Some(l) = inner.live.get_mut(id) {
                        l.busy = true;
                    }
                }
                ids
            };
            for id in due {
                let me = self.clone();
                std::thread::spawn(move || {
                    if id == LOCAL {
                        me.pull_local(&feed::LiveSource { dir: me.dir.clone() }, unix_now());
                    } else {
                        let _ = me.pull(&id, unix_now());
                    }
                });
            }
            if now.saturating_sub(last_compact) >= SAVE_EVERY_SECS {
                last_compact = now;
                self.save_histories(now, false);
            }
        }
    }

    /// Compacts, applies the cap and writes the histories that changed (all of them when `force`).
    pub fn save_histories(&self, now: u64, force: bool) {
        let mut inner = self.lock();
        let ids: Vec<String> = inner.live.keys().cloned().collect();
        for id in &ids {
            inner.live.get_mut(id).unwrap().history.compact(now);
        }
        let cap = self.cap;
        {
            let mut all: Vec<&mut History> = inner.live.values_mut().map(|l| &mut l.history).collect();
            history::enforce_cap(&mut all, cap);
        }
        for id in ids {
            let live = inner.live.get_mut(&id).unwrap();
            if force || live.history.dirty {
                if let Err(error) = live.history.save(&self.dir, &id) {
                    crate::settings::report(format!("  Hub: the history of {id} could not be written: {error}"), true);
                }
                live.last_saved = now;
            }
        }
    }

    /// One pull of one backbone. Returns the problem when it failed (also kept for the state).
    pub fn pull(&self, id: &str, now: u64) -> Result<(), Problem> {
        let (conn, since) = {
            let inner = self.lock();
            let Some(conn) = inner.saved.backbones.iter().find(|c| c.id == id).cloned() else { return Err(Problem::new("unreachable", "no such backbone", now)) };
            (conn, inner.live.get(id).map(|l| since_of(l, now)).unwrap_or(0))
        };
        let outcome = match self.target(id) {
            None => Err(Problem::new("certificate", "the stored credential could not be read", now)),
            Some((target, token)) => {
                match client::request(&target, "GET", &format!("/hub/v1/feed?since={since}"), Some(&token), None) {
                    Err(NetError { code, message }) => Err(Problem::new(code, message, now)),
                    Ok((200, envelope)) => self.accept(&conn, &envelope, now),
                    Ok((status, body)) => Err(match (status, body["code"].as_str().unwrap_or("")) {
                        (401, "revoked") => Problem::new("revoked", format!("{} has stopped letting this hub see it.", conn.name), now),
                        (401, _) => Problem::new("revoked", format!("{} no longer accepts this hub's credential.", conn.name), now),
                        (403, "ceiling") => Problem::new("paused", format!("{} allows this hub no reading at the moment.", conn.name), now),
                        (429, _) => Problem::new("throttled", "the backbone asks this hub to slow down", now),
                        _ => Problem::new("bad_answer", short_message(body["message"].as_str().unwrap_or("the backbone gave an unexpected answer")), now),
                    }),
                }
            }
        };
        let mut inner = self.lock();
        let Some(live) = inner.live.get_mut(id) else { return outcome };
        live.busy = false;
        match outcome {
            Ok(()) => {
                live.problem = None;
                live.fails = 0;
                live.next_due = now + PULL_SECS;
                Ok(())
            }
            Err(problem) => {
                live.fails += 1;
                live.next_due = now + backoff_secs(live.fails, &problem.code);
                // Keep the first moment of this kind of trouble.
                let since = live.problem.as_ref().filter(|p| p.code == problem.code).map(|p| p.since).unwrap_or(now);
                live.problem = Some(Problem { since, ..problem.clone() });
                // A backbone that says no leaves nothing behind of what was read from it.
                if matches!(problem.code.as_str(), "revoked" | "paused" | "too_old") {
                    drop(inner);
                    self.reads.forget(id);
                }
                Err(problem)
            }
        }
    }

    /// Checks the envelope and stores what it holds. Nothing is stored when anything is wrong.
    fn accept(&self, conn: &Conn, envelope: &Value, now: u64) -> Result<(), Problem> {
        let payload = open_envelope(FEED_DOMAIN, envelope, &conn.key).map_err(|m| Problem::new("signature", m, now))?;
        if payload["kind"] != "maarse-hub-feed" || payload["credential"].as_str() != Some(conn.credential.as_str()) {
            return Err(Problem::new("bad_answer", "the feed is not meant for this hub", now));
        }
        if payload["backbone"]["address"].as_str().is_some_and(|a| !a.eq_ignore_ascii_case(&conn.address)) {
            return Err(Problem::new("signature", "the feed comes from another backbone than the one that was paired", now));
        }
        let version = payload["backbone"]["version"].as_str().unwrap_or("");
        if payload["v"].as_u64() != Some(1) || !version_ok(version) {
            return Err(Problem::new("too_old", format!("It runs version {version}. Update it first."), now));
        }
        let (sig, signer) = (envelope["sig"].as_str().unwrap_or("").to_string(), envelope["signer"].as_str().unwrap_or("").to_string());
        self.ingest(&conn.id, payload, sig, signer, now);
        Ok(())
    }

    /// Builds this server's own feed and stores it like a pulled one (no network, no signature).
    pub fn pull_local(&self, source: &dyn FeedSource, now: u64) {
        let (local, since) = {
            let inner = self.lock();
            let (Some(local), Some(live)) = (inner.local.clone(), inner.live.get(LOCAL)) else { return };
            (local, since_of(live, now))
        };
        let who = feed::Identity { name: &local.name, address: &local.address, credential: LOCAL, ceiling: "read", ceiling_until: None };
        let payload = feed::build(source, &who, since as u64, now);
        self.ingest(LOCAL, payload, String::new(), String::new(), now);
        if let Some(live) = self.lock().live.get_mut(LOCAL) {
            live.busy = false;
            live.next_due = now + PULL_SECS;
        }
    }

    /// Stores one accepted feed payload.
    fn ingest(&self, id: &str, payload: Value, sig: String, signer: String, now: u64) {
        let mut inner = self.lock();
        let Some(live) = inner.live.get_mut(id) else { return };
        let mut received: Option<u32> = None;
        let oldest_type = now.saturating_sub(TYPES_SECS as u64);
        for entry in payload["series"].as_array().map(|a| a.as_slice()).unwrap_or(&[]) {
            if let Some(row) = Row::from_feed(entry) {
                let t = row.t;
                if live.history.add(row, now) {
                    received = received.max(Some(t));
                    if let Some(counts) = entry["byType"].as_array().filter(|_| t as u64 >= oldest_type) {
                        live.types.insert(t, counts.iter().map(|n| n.as_u64().unwrap_or(0)).collect());
                    }
                }
            }
        }
        live.types.retain(|t, _| *t as u64 >= oldest_type);
        live.type_names = payload["typeNames"].clone();
        live.types_filled = true;
        // The two levels that are only known "now" go into the newest minute of this answer.
        if let Some(row) = received.and_then(|t| live.history.fine.get_mut(&t)) {
            if let Some(nodes) = payload["counts"]["nodesLastHour"].as_u64() {
                row.v[history::NODES_HOUR] = nodes.min(history::UNKNOWN as u64 - 1) as u32;
            }
            if let Some(radio) = radio_of_limit(&payload) {
                row.v[history::RADIO] = radio;
            }
        }
        if let Some(newest) = live.history.newest() {
            live.cursor = live.cursor.max(newest);
        }
        live.rates = link_rates(&payload, &mut live.prev_links, now);
        live.snapshot = Some(payload.clone());
        live.last_ok = Some(now);
        live.evidence = Some((sig.clone(), signer.clone()));
        let last = json!({"receivedAt": now, "payload": payload.to_string(), "sig": sig, "signer": signer}).to_string();
        let _ = std::fs::create_dir_all(self.dir.join("hub-history"));
        let _ = crate::private_file::write(&self.dir.join("hub-history").join(format!("{id}.last.json")), last.as_bytes(), false);
        // A new backbone, or one that has not been written for a while, gets its history written now.
        if live.last_saved == 0 || now.saturating_sub(live.last_saved) >= SAVE_EVERY_SECS {
            live.history.compact(now);
            if live.history.save(&self.dir, id).is_ok() {
                live.last_saved = now;
            }
        }
    }

    // ---- answers for the dashboard ----

    /// One backbone as the dashboard shows it.
    pub fn view(&self, id: &str, now: u64) -> Option<Value> {
        let inner = self.lock();
        let conn = inner.saved.backbones.iter().find(|c| c.id == id)?;
        Some(view_of(conn, inner.live.get(id)?, now))
    }

    /// All connected backbones as the dashboard shows them.
    pub fn list(&self, now: u64) -> Vec<Value> {
        self.list_where(now, &|_| true)
    }

    /// The backbones `allowed` lets through (the ones the person may see).
    pub fn list_where(&self, now: u64, allowed: &dyn Fn(&str) -> bool) -> Vec<Value> {
        let inner = self.lock();
        inner.saved.backbones.iter().filter(|c| allowed(&c.id)).filter_map(|c| inner.live.get(&c.id).map(|l| view_of(c, l, now))).collect()
    }

    /// The links of a connected backbone's last feed, for its Links page (the caller checks the rights). The feed is
    /// another server's text: only these fields are taken, each with its type, and names lose addresses again. `None`
    /// when there is no feed, or the backbone has withdrawn or paused the access or is too old.
    pub fn links(&self, id: &str, now: u64) -> Option<Vec<Value>> {
        let inner = self.lock();
        let live = inner.live.get(id)?;
        if matches!(state_of(now, live.last_ok, live.problem.as_ref()), State::Revoked | State::Paused | State::TooOld) {
            return None;
        }
        let links = live.snapshot.as_ref()?["links"].as_array()?;
        Some(links.iter().take(MAX_PAGE_LINKS).filter_map(|l| {
            // The same limit as in a read: nothing longer is a link's name, and it is not worth looking through.
            let name = l["name"].as_str().filter(|n| n.len() <= crate::hubs::read::MAX_SOURCE_TEXT)?;
            let (rx, tx) = live.rates.get(name).copied().unwrap_or((None, None));
            Some(json!({
                "name": feed::scrub(name), "kind": feed::scrub(l["kind"].as_str().filter(|k| k.len() <= crate::hubs::read::MAX_SOURCE_TEXT).unwrap_or("")), "up": l["up"] == true, "server": l["server"].as_bool(),
                "lastPacket": l["lastPacket"].as_u64().unwrap_or(0), "rxPackets": l["rxPackets"].as_u64().unwrap_or(0), "txPackets": l["txPackets"].as_u64().unwrap_or(0),
                "rxPerMin": rx, "txPerMin": tx,
            }))
        }).collect())
    }

    /// This server in the shape of a connected backbone, without host, key and ceiling.
    pub fn local_view(&self, now: u64) -> Option<Value> {
        let inner = self.lock();
        let local = inner.local.as_ref()?;
        let conn = Conn {
            id: LOCAL.into(), name: local.name.clone(), remote_name: local.name.clone(), address: local.address.clone(), key: String::new(), version: crate::VERSION.into(),
            host: String::new(), port: 0, ca: String::new(), credential: String::new(), token: String::new(), added: 0, added_by: String::new(),
        };
        let mut view = view_of(&conn, inner.live.get(LOCAL)?, now);
        for key in ["host", "port", "key", "signedBy", "ceiling", "evidence", "added", "addedBy"] {
            view[key] = Value::Null;
        }
        Some(view)
    }

    /// The overview graphs of the backbones `allowed` lets through, this server first.
    pub fn overview(&self, minutes: u64, now: u64, allowed: &dyn Fn(&str) -> bool) -> Option<Value> {
        let inner = self.lock();
        let inputs: Vec<overview::Input> = members(&inner).into_iter().filter(|(id, _)| allowed(id)).filter_map(|(id, name)| {
            let live = inner.live.get(&id)?;
            Some(overview::Input { id, name, state: state_of(now, live.last_ok, live.problem.as_ref()), history: &live.history })
        }).collect();
        overview::build(&inputs, minutes, now)
    }

    /// The longest history we hold, in minutes (what the time range may offer).
    pub fn history_minutes(&self, now: u64, allowed: &dyn Fn(&str) -> bool) -> u64 {
        self.lock().live.iter().filter(|(id, _)| allowed(id)).filter_map(|(_, l)| l.history.oldest()).map(|t| now.saturating_sub(t as u64) / 60).max().unwrap_or(0)
    }

    /// The size of the histories of the backbones `allowed` lets through.
    pub fn history_bytes(&self, allowed: &dyn Fn(&str) -> bool) -> u64 {
        self.lock().live.iter().filter(|(id, _)| allowed(id)).map(|(_, l)| l.history.bytes()).sum()
    }

    /// The history rows of one backbone (`Some(id)`) or of each backbone and their sum (`None`) for the last
    /// `minutes`: `series_where` without a filter. A row covers one minute, or longer for ranges over 2880 minutes.
    pub fn series(&self, only: Option<&str>, minutes: u64, now: u64) -> Option<Value> {
        self.series_where(only, minutes, now, &|_| true)
    }

    /// [`Hub::series`] over the backbones `allowed` lets through; one that is not let through counts as unknown.
    pub fn series_where(&self, only: Option<&str>, minutes: u64, now: u64, allowed: &dyn Fn(&str) -> bool) -> Option<Value> {
        let minutes = minutes.clamp(10, (history::COARSE_SECS / 60) as u64);
        let step: u32 = if minutes > 2880 { history::COARSE_STEP } else { 60 };
        let to = (now.min(u32::MAX as u64) as u32) / step * step;
        let from = (to as u64).saturating_sub(minutes * 60) as u32 / step * step;
        let inner = self.lock();
        let mut sources: Vec<((String, String), Vec<Row>)> = Vec::new();
        for (id, name) in members(&inner).into_iter().filter(|(id, _)| allowed(id) && only.is_none_or(|o| o == id)) {
            let rows = inner.live.get(&id)?.history.series(from, to, step);
            sources.push(((id, name), rows));
        }
        if only.is_some() && sources.is_empty() {
            return None;
        }
        let gaps = |rows: &[Row]| -> Vec<Value> { rows.windows(2).filter(|w| w[1].t - w[0].t > step).map(|w| json!([w[0].t + step, w[1].t])).collect() };
        let mut per: Vec<Value> = sources.iter().map(|((id, name), rows)| json!({"id": id, "name": name, "rows": rows.iter().map(Row::to_json).collect::<Vec<_>>(), "gaps": gaps(rows)})).collect();
        // Packet types: for one backbone and at most 24 hours (they are kept no longer).
        let mut type_names = None;
        if only.is_some() && minutes <= (TYPES_SECS / 60) as u64 {
            if let Some(((id, _), rows)) = sources.first()
                && let Some(live) = inner.live.get(id)
            {
                for (json_row, row) in per[0]["rows"].as_array_mut().into_iter().flatten().zip(rows) {
                    json_row["byType"] = json!(live.types.get(&row.t));
                }
                type_names = Some(live.type_names.clone());
            }
        }
        let mut combined: std::collections::BTreeMap<u32, (Row, u32)> = std::collections::BTreeMap::new();
        for (_, rows) in &sources {
            for row in rows {
                match combined.get_mut(&row.t) {
                    Some((sum, have)) => {
                        for i in 0..history::FIELDS.len() {
                            sum.v[i] = history::fold(i, sum.v[i], row.v[i]);
                        }
                        sum.n = sum.n.max(row.n);
                        *have += 1;
                    }
                    None => {
                        combined.insert(row.t, (row.clone(), 1));
                    }
                }
            }
        }
        let total = sources.len() as u32;
        let rows: Vec<Value> = combined.values().map(|(r, have)| {
            let mut j = r.to_json();
            j["have"] = json!(have);
            j["of"] = json!(total);
            j
        }).collect();
        let combined_rows: Vec<Row> = combined.values().map(|(r, _)| r.clone()).collect();
        let mut out = json!({"from": from, "to": to, "step": step, "fields": history::FIELDS, "backbones": per, "combined": {"rows": rows, "gaps": gaps(&combined_rows)}});
        if let Some(names) = type_names {
            out["typeNames"] = names;
        }
        Some(out)
    }

    /// The link graph: each backbone's reported links joined into nodes and edges.
    pub fn graph(&self, now: u64, allowed: &dyn Fn(&str) -> bool) -> Value {
        let inner = self.lock();
        let input = |id: &str, name: &str, host: &str, address: &str| {
            let live = inner.live.get(id)?;
            Some(graph::Input {
                id: id.into(), name: name.into(), host: host.into(), address: address.into(), visible: allowed(id),
                state: state_of(now, live.last_ok, live.problem.as_ref()), snapshot: live.snapshot.clone(), rates: live.rates.clone(),
            })
        };
        // Backbones the person may not see are passed too, so they cannot be mistaken for another one on the same network.
        let inputs: Vec<graph::Input> = inner.local.iter().filter_map(|l| input(LOCAL, &l.name, &l.host, &l.address))
            .chain(inner.saved.backbones.iter().filter_map(|c| input(&c.id, &c.name, &c.host, &c.address)))
            .collect();
        graph::build(&inputs)
    }

    // ---- commands ----

    /// What a command to this backbone has to name: the credential id, the backbone's node address and its name here.
    pub fn command_target(&self, id: &str) -> Option<(String, String, String)> {
        self.lock().saved.backbones.iter().find(|c| c.id == id).map(|c| (c.credential.clone(), c.address.clone(), c.name.clone()))
    }

    /// Posts one signed command to a backbone and returns the HTTP status and the reply payload (`ok`, `code`,
    /// `message`, `result`). `command_text` is the exact JSON text of the command; the signature (domain
    /// `maarse/hub-command/v1\n`) is made here. The reply is accepted only when [`check_reply`] does.
    pub fn post_command(&self, id: &str, command_text: &str) -> Result<(u16, Value), Failure> {
        let (target, token) = self.target(id).ok_or_else(|| failure("no_backbone", "No such backbone."))?;
        let key = self.lock().saved.backbones.iter().find(|c| c.id == id).map(|c| c.key.clone()).unwrap_or_default();
        let body = json!({"command": command_text, "sig": self.sign(crate::hubs::commands::SIGN_DOMAIN, command_text)}).to_string();
        let (status, answer) = client::request(&target, "POST", "/hub/v1/command", Some(&token), Some(&body)).map_err(|e| failure(e.code, e.message))?;
        check_reply(command_text, &key, status, answer).map(|payload| (status, payload))
    }
}

/// Accepts the answer to a command. A signed answer must be signed by the pinned key and repeat the command's
/// nonce and credential, so an old or another command's answer cannot pass for this one. An unsigned answer is only
/// accepted as a refusal (the port refuses a bad token or too many requests before it signs anything).
fn check_reply(command_text: &str, pinned_key: &str, status: u16, answer: Value) -> Result<Value, Failure> {
    if answer.get("payload").is_none() {
        if status >= 400 && answer["ok"] != true {
            return Ok(answer);
        }
        return Err(failure("bad_answer", "The backbone's answer was not signed."));
    }
    let payload = open_envelope(REPLY_DOMAIN, &answer, pinned_key).map_err(|m| failure("signature", m))?;
    let command: Value = serde_json::from_str(command_text).map_err(|_| failure("bad_answer", "The command is not JSON."))?;
    let same = |field: &str| command[field].as_str().is_some() && payload[field] == command[field];
    if payload["kind"] != "maarse-hub-reply" || !same("nonce") || !same("hub") {
        return Err(failure("bad_answer", "The backbone's answer does not belong to this command."));
    }
    Ok(payload)
}

/// This server (when set) and then the connected backbones, as (id, name).
fn members(inner: &Inner) -> Vec<(String, String)> {
    inner.local.iter().map(|l| (LOCAL.to_string(), l.name.clone())).chain(inner.saved.backbones.iter().map(|c| (c.id.clone(), c.name.clone()))).collect()
}

/// The `since` of the next feed: a little before the newest stored minute. The first one after a start goes back far
/// enough to fill the packet types again.
fn since_of(live: &Live, now: u64) -> u32 {
    let since = live.cursor.saturating_sub(OVERLAP_SECS);
    if live.types_filled { since } else { since.min(now.saturating_sub(TYPES_SECS as u64).min(u32::MAX as u64) as u32) }
}

/// The busiest gateway with fresh radio numbers, in percent of its limit times 100. `None`: not known.
fn radio_of_limit(payload: &Value) -> Option<u32> {
    payload["gateways"].as_array()?.iter().filter(|g| g["radioFresh"] == true).filter_map(|g| {
        let (percent, limit) = (g["radioTime"]["percent"].as_f64()?, g["limitPercent"].as_f64()?);
        (limit > 0.0 && percent >= 0.0).then(|| (percent / limit * 10_000.0).round().min(1e9) as u32)
    }).max()
}

/// The list's "now": packets per minute over the 5 minutes before the newest row (which is not finished yet), and the
/// links of the last feed. `null` where not known.
fn now_of(live: &Live) -> Value {
    let packets = live.history.newest().and_then(|newest| {
        let (mut packets, mut minutes) = (0u64, 0u64);
        for row in live.history.fine.range(newest.saturating_sub(300)..newest).map(|(_, r)| r) {
            packets += row.v[0] as u64 + row.v[1] as u64;
            minutes += row.n as u64;
        }
        (minutes > 0).then(|| (packets as f64 / minutes as f64 * 10.0).round() / 10.0)
    });
    let up: Option<Vec<&Value>> = live.snapshot.as_ref().and_then(|s| s["links"].as_array()).map(|a| a.iter().filter(|l| l["up"] == true).collect());
    let count = |server: Option<bool>| up.as_ref().map(|a| a.iter().filter(|l| server.is_none_or(|s| l["server"].as_bool() == Some(s))).count());
    json!({"packetsPerMin": packets, "linksUp": count(None), "serversLinked": count(Some(true)), "computersLinked": count(Some(false))})
}

/// Packets per minute of each link, from the counters of two answers. A first answer, a reset counter or a zero
/// interval gives no rate (`None`), never a zero.
fn link_rates(payload: &Value, prev: &mut HashMap<String, (u64, u64, u64)>, now: u64) -> HashMap<String, (Option<f64>, Option<f64>)> {
    let mut rates = HashMap::new();
    let mut next = HashMap::new();
    for link in payload["links"].as_array().map(|a| a.as_slice()).unwrap_or(&[]) {
        let Some(name) = link["name"].as_str() else { continue };
        let (rx, tx) = (link["rxPackets"].as_u64().unwrap_or(0), link["txPackets"].as_u64().unwrap_or(0));
        let rate = match prev.get(name) {
            Some(&(t0, rx0, tx0)) if now > t0 && rx >= rx0 && tx >= tx0 => {
                let minutes = (now - t0) as f64 / 60.0;
                (Some((rx - rx0) as f64 / minutes), Some((tx - tx0) as f64 / minutes))
            }
            _ => (None, None),
        };
        rates.insert(name.to_string(), rate);
        next.insert(name.to_string(), (now, rx, tx));
    }
    *prev = next;
    rates
}

/// One backbone as the dashboard shows it: state, last feed values and history range.
fn view_of(conn: &Conn, live: &Live, now: u64) -> Value {
    let state = state_of(now, live.last_ok, live.problem.as_ref());
    let snap = live.snapshot.as_ref();
    let get = |k: &str| snap.map(|s| s[k].clone()).unwrap_or(Value::Null);
    let gateways = get("gateways");
    let total_gateways = gateways.as_array().map(Vec::len).unwrap_or(0);
    let up_gateways = gateways.as_array().map(|a| a.iter().filter(|g| g["up"] == true).count()).unwrap_or(0);
    let skew = snap.and_then(|s| s["time"].as_u64()).zip(live.last_ok).map(|(theirs, ours)| theirs as i64 - ours as i64);
    json!({
        "id": conn.id, "name": conn.name, "remoteName": conn.remote_name, "address": conn.address, "host": conn.host, "port": conn.port,
        "state": state.id(), "lastSeen": live.last_ok, "ageS": live.last_ok.map(|t| now.saturating_sub(t)),
        "problem": live.problem.as_ref().map(|p| json!({"code": p.code, "message": p.message, "since": p.since, "forS": now.saturating_sub(p.since)})),
        "nextPull": live.next_due, "fails": live.fails,
        "version": snap.and_then(|s| s["backbone"]["version"].as_str()).unwrap_or(&conn.version), "uptimeS": snap.map(|s| s["backbone"]["uptimeS"].clone()).unwrap_or(Value::Null),
        "ceiling": get("ceiling"), "now": now_of(live), "counts": get("counts"), "delivery": get("delivery"), "alarms": get("alarms"),
        "gateways": {"total": total_gateways, "up": up_gateways, "list": gateways},
        "signedBy": short(&conn.key), "key": conn.key,
        "evidence": live.evidence.as_ref().map(|(sig, signer)| json!({"sig": short(sig), "signer": short(signer)})),
        "clockSkewS": skew,
        "history": {"from": live.history.oldest(), "to": live.history.newest(), "rows": live.history.fine.len() + live.history.coarse.len(), "bytes": live.history.bytes()},
        "added": conn.added, "addedBy": conn.added_by,
    })
}

/// Another backbone's error text, cut before it is kept or shown.
fn short_message(text: &str) -> String {
    text.chars().take(200).collect()
}

#[cfg(test)]
mod tests;
