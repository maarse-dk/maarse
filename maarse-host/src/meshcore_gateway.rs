//! Authenticated TLS transport between the physical gateway and a local radio worker.
//!
//! The server keeps its own certificate authority for the gateway. The
//! dashboard shows the authority's certificate, which the gateway trusts, so
//! no certificate files have to be copied by hand. The server issues and
//! renews its own certificate for the gateway name.

use rcgen::{
    BasicConstraints, CertificateParams, DnType, ExtendedKeyUsagePurpose, IsCa, Issuer, KeyPair,
    KeyUsagePurpose, SanType,
};
use rustls::{
    ServerConfig, ServerConnection, StreamOwned,
    pki_types::{CertificateDer, PrivateKeyDer, pem::PemObject},
};
use sha2::{Digest, Sha256};
use std::{
    collections::BTreeMap,
    fs,
    io::{self, Read, Write},
    net::{SocketAddr, TcpListener, TcpStream},
    path::{Path, PathBuf},
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering},
    },
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};
use subtle::ConstantTimeEq;

// The whole TLS handshake and hello line. A small radio board does the key exchange in software (and may be on a weak
// Wi-Fi link), which can take several seconds: 5 s dropped a real Heltec V4 board in the handshake.
const AUTH_TIMEOUT: Duration = Duration::from_secs(25);
const READ_INTERVAL: Duration = Duration::from_millis(20);
const WRITE_TIMEOUT: Duration = Duration::from_secs(2);
const HELLO: &[u8] = b"MAARSE-KISS/1 ";
/// First line of a pairing exchange: `MAARSE-PAIR/1 <secret>`. The server answers
/// `PAIRED <token>` and a second line with the authority certificate (the base64
/// body), or `ERR`, and closes the connection.
const PAIR_HELLO: &[u8] = b"MAARSE-PAIR/1 ";
// It has to be easy to copy.

/// Longest pairing code `create_pairing` hands out.
const PAIRING_CODE_MAX: usize = 120;
/// A pairing code works for this long, and once.
const PAIRING_LIFETIME: u64 = 10 * 60;
/// Wrong secrets tolerated before the pending code is cancelled.
const PAIRING_MAX_FAILURES: u8 = 5;
// The gateway firmware waits two seconds for "OK". The worker has to be
// connected inside that window, so a worker that starts a moment late is
// given a short grace period instead of an immediate refusal.
const WORKER_WAIT: Duration = Duration::from_secs(1);

const AUTHORITY_CERT_FILE: &str = "meshcore-gateway-ca.pem";
const AUTHORITY_KEY_FILE: &str = "meshcore-gateway-ca-key.pem";
const CERT_FILE: &str = "meshcore-gateway-cert.pem";
const KEY_FILE: &str = "meshcore-gateway-key.pem";
const HOST_FILE: &str = "meshcore-gateway-host.txt";
const TOKEN_FILE: &str = "meshcore-gateway-token.txt";
const EXPIRES_FILE: &str = "meshcore-gateway-cert-expires.txt";
const AUTHORITY_LIFETIME: u64 = 10 * 365 * 86400;
const CERT_LIFETIME: u64 = 365 * 86400;
/// The server certificate is replaced this long before it expires.
const RENEW_BEFORE: u64 = 30 * 86400;

static ENABLED: AtomicBool = AtomicBool::new(false);
static ADDRESS: Mutex<String> = Mutex::new(String::new());

/// The first gateway. It always exists, keeps the token file of the single-gateway days
/// (`meshcore-gateway-token.txt`), and is where people without a choice are placed.
const FIRST_GATEWAY: &str = "g1";
/// Where the other gateways keep their name and token: `meshcore-gateways/<id>/`.
const GATEWAYS_DIR: &str = "meshcore-gateways";
/// At most this many gateways; the worker of gateway N listens on the worker port plus N - 1.
const MAX_GATEWAYS: usize = 16;

/// What the server knows about one gateway right now.
#[derive(Clone, Default)]
struct Live {
    /// The radio gateway is connected and relaying.
    up: bool,
    /// Its radio worker is connected to the server.
    worker_up: bool,
    since: u64,
    paired_at: u64,
    /// Number of the connection that wrote this, so an old connection that ends late does not mark a new one down.
    session: u64,
}

static LIVE: Mutex<BTreeMap<String, Live>> = Mutex::new(BTreeMap::new());
static SESSIONS: AtomicU64 = AtomicU64::new(0);
/// Raised to make the connection of a gateway end, when the same gateway connects again.
static STOP_FLAGS: Mutex<BTreeMap<String, Arc<AtomicBool>>> = Mutex::new(BTreeMap::new());
/// The loopback listener each gateway's radio worker connects to.
static LISTENERS: Mutex<BTreeMap<String, Arc<TcpListener>>> = Mutex::new(BTreeMap::new());
/// Connections being served at the same moment (handshake included).
static OPEN_CONNECTIONS: AtomicUsize = AtomicUsize::new(0);
const MAX_OPEN_CONNECTIONS: usize = 64;

/// What the gateways need to start another radio worker while the server runs.
#[derive(Clone)]
struct Runtime {
    binary: Option<PathBuf>,
    worker_base: SocketAddr,
}

static RUNTIME: Mutex<Option<Runtime>> = Mutex::new(None);
/// The server's data folder, once the gateway has been started.
static DATA: Mutex<Option<PathBuf>> = Mutex::new(None);

/// Locks a mutex, also after a panic in another holder.
fn lock<T>(mutex: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|error| error.into_inner())
}

/// A pairing code that has been created and not yet used or expired.
struct Pairing {
    secret_hash: [u8; 32],
    expires: u64,
    failures: u8,
    /// The gateway the code is for; pairing gives that gateway a new token.
    gateway: String,
}

static PAIRING: Mutex<Option<Pairing>> = Mutex::new(None);

/// The numbers count as current for this many seconds after the worker wrote them.
const RADIO_STATS_FRESH: u64 = 15;

/// Names of the files a gateway's radio worker reads and writes in `meshcore-nodes`:
/// the radio settings the dashboard saves (applied when the file changes), a one-line command
/// ("reboot"; the worker removes the file when it has read it) and the radio-time numbers.
fn radio_file(id: &str) -> String {
    format!("gateway-{id}-radio.txt")
}
/// File name of the one-line command for the radio worker.
fn command_file(id: &str) -> String {
    format!("gateway-{id}-command.txt")
}
/// File name of the radio-time numbers of a gateway.
fn stats_file(id: &str) -> String {
    format!("radio-stats-{id}.json")
}
/// Bandwidths (kHz) the LoRa radio supports.
const BANDWIDTHS_KHZ: [f64; 10] = [7.8, 10.4, 15.6, 20.8, 31.25, 41.7, 62.5, 125.0, 250.0, 500.0];

static WORKER_INSTALLED: AtomicBool = AtomicBool::new(false);
static WORKER_STOPPING: AtomicBool = AtomicBool::new(false);
/// The running radio workers, one per gateway.
static WORKERS: Mutex<BTreeMap<String, std::process::Child>> = Mutex::new(BTreeMap::new());
static LAST_WORKER_START_ERROR: AtomicU64 = AtomicU64::new(0);

/// Where the radio worker (meshcore-host) is: the environment variable
/// MAARSE_MESHCORE_WORKER, next to this program, or /usr/local/bin.
fn worker_binary() -> Option<std::path::PathBuf> {
    let name = if cfg!(windows) { "meshcore-host.exe" } else { "meshcore-host" };
    let mut candidates = Vec::new();
    if let Some(path) = std::env::var_os("MAARSE_MESHCORE_WORKER") {
        candidates.push(std::path::PathBuf::from(path));
    }
    if let Some(directory) = std::env::current_exe().ok().as_deref().and_then(Path::parent) {
        candidates.push(directory.join(name));
    }
    candidates.push(std::path::PathBuf::from("/usr/local/bin/meshcore-host"));
    candidates.into_iter().find(|path| path.is_file())
}

/// Keeps the radio worker of one gateway running for as long as the server and the gateway do.
/// It connects to the gateway's worker socket and exits when it cannot, so it is started again
/// every few seconds. Its output goes to the server's log.
fn supervise_worker(binary: std::path::PathBuf, worker_address: SocketAddr, nodes: std::path::PathBuf, id: String) {
    let _ = std::thread::Builder::new().name(format!("meshcore-worker-{id}")).spawn(move || {
        while !WORKER_STOPPING.load(Ordering::Relaxed) && lock(&LISTENERS).contains_key(&id) {
            let started = std::process::Command::new(&binary)
                .arg("--service")
                .arg("--tcp")
                .arg(worker_address.to_string())
                .arg("--data")
                .arg(&nodes)
                .arg("--gateway")
                .arg(&id)
                .stdin(std::process::Stdio::null())
                .spawn();
            match started {
                Ok(child) => {
                    lock(&WORKERS).insert(id.clone(), child);
                    loop {
                        std::thread::sleep(Duration::from_millis(500));
                        let mut workers = lock(&WORKERS);
                        match workers.get_mut(&id).map(|child| child.try_wait()) {
                            Some(Ok(None)) => continue,
                            _ => {
                                workers.remove(&id);
                                break;
                            }
                        }
                    }
                }
                Err(error) => report_often(
                    &LAST_WORKER_START_ERROR,
                    &format!("MeshCore radio worker could not start: {error}"),
                ),
            }
            std::thread::sleep(Duration::from_secs(3));
        }
    });
}

/// Stops the radio workers. Called before the server restarts itself.
pub fn stop_worker() {
    WORKER_STOPPING.store(true, Ordering::Relaxed);
    let children: Vec<_> = std::mem::take(&mut *lock(&WORKERS)).into_values().collect();
    for mut child in children {
        let _ = child.kill();
        let _ = child.wait();
    }
}

/// Makes the radio workers of these gateways start again (a worker reads its people when it starts).
fn restart_workers(ids: &[&str]) {
    let mut workers = lock(&WORKERS);
    for id in ids {
        if let Some(child) = workers.get_mut(*id) {
            let _ = child.kill();
        }
    }
}

/// Tells the dashboard's live traffic when a MeshCore conversation grows: the
/// kind (direct or channel) and the channel name, never the text. The radio
/// worker appends every message to a history file, so a file that grows is a
/// new message.
fn watch_messages(nodes: PathBuf) {
    /// Every message history file below the folders of the people: path, short person address, conversation and size.
    fn sizes(nodes: &Path) -> Vec<(PathBuf, String, String, u64)> {
        let mut found = Vec::new();
        let Ok(people) = fs::read_dir(nodes) else { return found };
        for person in people.flatten() {
            let who: String = person.file_name().to_string_lossy().chars().take(8).collect();
            let Ok(files) = fs::read_dir(person.path()) else { continue };
            for file in files.flatten() {
                let name = file.file_name().to_string_lossy().into_owned();
                if let Some(stem) = name.strip_suffix("-history.txt")
                    && let Ok(meta) = file.metadata()
                {
                    found.push((file.path(), who.clone(), stem.to_string(), meta.len()));
                }
            }
        }
        found
    }
    let spawned = std::thread::Builder::new().name("meshcore-watch".into()).spawn(move || {
        let mut known: std::collections::HashMap<PathBuf, u64> = sizes(&nodes).into_iter().map(|(path, _, _, size)| (path, size)).collect();
        loop {
            std::thread::sleep(std::time::Duration::from_secs(2));
            for (path, who, stem, size) in sizes(&nodes) {
                let before = known.insert(path, size);
                if before.is_some_and(|before| size > before) || (before.is_none() && size > 0) {
                    let (conversation, channel) = match stem.strip_prefix("direct-") {
                        Some(_) => ("direct", None),
                        None => ("channel", Some(stem.strip_prefix("channel-").unwrap_or(&stem).to_string())),
                    };
                    crate::debug::push("meshcore", serde_json::json!({ "op": "message", "conversation": conversation, "channel": channel, "person": who }));
                }
            }
        }
    });
    if let Err(error) = spawned {
        crate::settings::report(format!("MeshCore message watch not started: {error}"), false);
    }
}

/// Starts the MeshCore gateway: the TLS listener for radio gateways, one worker socket per gateway and the radio workers. The worker address must be on loopback.
pub fn spawn(address: SocketAddr, worker_address: SocketAddr, data: &Path) -> io::Result<()> {
    if !worker_address.ip().is_loopback() {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "the MeshCore radio worker must listen on loopback",
        ));
    }
    let gateway = TcpListener::bind(address)?;
    if let Ok(mut shown) = ADDRESS.lock() {
        *shown = address.to_string();
    }
    ENABLED.store(true, Ordering::Relaxed);
    if let Err(error) = gateway_credentials(data) {
        crate::settings::report(format!("MeshCore gateway not ready: {error}"), false);
    }
    *lock(&DATA) = Some(data.to_path_buf());
    let nodes = nodes_folder(data);
    fs::create_dir_all(&nodes)?;
    place_people(data);
    let binary = worker_binary();
    match &binary {
        Some(binary) => {
            WORKER_INSTALLED.store(true, Ordering::Relaxed);
            crate::settings::report(format!("  MeshCore radio worker: {}", binary.display()), false);
            watch_messages(nodes.clone());
        }
        None => crate::settings::report(
            "MeshCore radio worker (meshcore-host) not found: gateways are turned away until it is installed (scripts/install-meshcore-worker.sh)",
            true,
        ),
    }
    *lock(&RUNTIME) = Some(Runtime { binary, worker_base: worker_address });
    for id in gateway_ids(data) {
        if let Err(error) = start_gateway_runtime(data, &id) {
            crate::settings::report(format!("MeshCore gateway {id}: its radio worker socket could not start: {error}"), true);
        }
    }
    let data = data.to_path_buf();
    std::thread::Builder::new()
        .name("meshcore-gateway".into())
        .spawn(move || {
            for socket in gateway.incoming() {
                let Ok(socket) = socket else { break };
                // Every gateway has its own connection, so one that stalls does not hold up the others.
                if OPEN_CONNECTIONS.fetch_add(1, Ordering::Relaxed) >= MAX_OPEN_CONNECTIONS {
                    OPEN_CONNECTIONS.fetch_sub(1, Ordering::Relaxed);
                    continue;
                }
                let data = data.clone();
                let spawned = std::thread::Builder::new().name("meshcore-gateway-session".into()).spawn(move || {
                    // Read per connection, so dashboard changes apply without a restart.
                    match gateway_credentials(&data) {
                        Ok(config) => {
                            let _ = serve(socket, config, &data);
                        }
                        Err(error) => {
                            crate::settings::report(format!("MeshCore gateway refused: {error}"), true);
                        }
                    }
                    OPEN_CONNECTIONS.fetch_sub(1, Ordering::Relaxed);
                });
                if spawned.is_err() {
                    OPEN_CONNECTIONS.fetch_sub(1, Ordering::Relaxed);
                }
            }
        })?;
    Ok(())
}

/// Gateway state for the backbone dashboard: the old single-gateway fields (a gateway counts as connected
/// when any is) and `gateways` with one entry per gateway.
pub fn status() -> serde_json::Value {
    let data = lock(&DATA).clone();
    let ids = data.as_deref().map(gateway_ids).unwrap_or_default();
    let live = lock(&LIVE).clone();
    let now = unix_now();
    let pending = lock(&PAIRING).as_ref().filter(|p| p.expires > now).map(|p| (p.expires, p.gateway.clone()));
    let mut gateways = Vec::new();
    let (mut any_up, mut any_worker, mut since, mut paired_at) = (false, false, 0u64, 0u64);
    for id in &ids {
        let state = live.get(id).cloned().unwrap_or_default();
        any_up |= state.up;
        any_worker |= state.worker_up;
        if state.up && (since == 0 || state.since < since) {
            since = state.since;
        }
        paired_at = paired_at.max(state.paired_at);
        let (name, radio, settings) = match &data {
            Some(data) => (gateway_name(data, id), radio_status(data, id), radio_settings(data, id)),
            None => (String::new(), serde_json::Value::Null, serde_json::Value::Null),
        };
        gateways.push(serde_json::json!({
            "id": id,
            "name": name,
            "gatewayConnected": state.up,
            "workerConnected": state.worker_up,
            "connectedSince": if state.up { state.since } else { 0 },
            "pairedAt": state.paired_at,
            "radio": radio,
            "radioSettings": settings,
            "pairingExpires": pending.as_ref().filter(|(_, gateway)| gateway == id).map(|(expires, _)| *expires).unwrap_or(0),
        }));
    }
    serde_json::json!({
        "pairingExpires": pending.as_ref().map(|(expires, _)| *expires).unwrap_or(0),
        "pairingGateway": pending.as_ref().map(|(_, gateway)| gateway.clone()).unwrap_or_default(),
        "pairedAt": paired_at,
        "workerInstalled": WORKER_INSTALLED.load(Ordering::Relaxed),
        "enabled": ENABLED.load(Ordering::Relaxed),
        "address": ADDRESS.lock().map(|shown| shown.clone()).unwrap_or_default(),
        "gatewayConnected": any_up,
        "workerConnected": any_worker,
        "connectedSince": since,
        "gateways": gateways,
    })
}

/// Whether the radio worker of this gateway is connected to the server, and the radio gateway behind it.
pub(crate) fn link_state(id: &str) -> (bool, bool) {
    let state = lock(&LIVE).get(id).cloned().unwrap_or_default();
    (state.worker_up, state.up)
}

#[cfg(test)]
pub(crate) fn test_mark_worker(id: &str, up: bool) {
    set_live(id, |live| live.worker_up = up);
}

/// Whether the gateway of this person is connected, and whether its radio worker is: what a client asks.
pub fn person_status(data: &Path, person: &str) -> (bool, bool) {
    let id = person_gateway(data, person);
    let state = lock(&LIVE).get(&id).cloned().unwrap_or_default();
    (state.up, state.worker_up)
}

/// The radio worker's time-on-air numbers for the dashboard: the last hour in total and per
/// person, as a share of the legal 10 % limit. `null` when the worker has not written any.
pub(crate) fn radio_status(data: &Path, id: &str) -> serde_json::Value {
    read_radio_stats(&nodes_folder(data).join(stats_file(id)), unix_now())
}

/// Reads the radio-time file, adds its age and whether it is fresh, and shortens the person addresses.
fn read_radio_stats(path: &Path, now: u64) -> serde_json::Value {
    let Ok(text) = fs::read_to_string(path) else { return serde_json::Value::Null };
    let Ok(mut stats) = serde_json::from_str::<serde_json::Value>(&text) else { return serde_json::Value::Null };
    let age = now.saturating_sub(stats["updated"].as_u64().unwrap_or(0));
    stats["ageSeconds"] = age.into();
    stats["fresh"] = (age <= RADIO_STATS_FRESH).into();
    // Like the live traffic view, name a person by the first eight characters of the address.
    if let Some(people) = stats["people"].as_array_mut() {
        for person in people {
            if let Some(address) = person["person"].as_str() {
                person["person"] = address.chars().take(8).collect::<String>().into();
            }
        }
    }
    stats
}

// ---------- gateways: the list, their tokens and where their radio workers listen ----------

/// `g1`, `g2` ...: a `g` and a number from 1 to 99 without a leading zero.
fn gateway_number(id: &str) -> Option<u32> {
    let digits = id.strip_prefix('g')?;
    if digits.is_empty() || digits.len() > 2 || digits.starts_with('0') || !digits.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    digits.parse().ok()
}

/// The gateways this server knows: the first one, and every folder `meshcore-gateways/g<N>`.
pub fn gateway_ids(data: &Path) -> Vec<String> {
    let mut found: Vec<(u32, String)> = vec![(1, FIRST_GATEWAY.to_string())];
    if let Ok(entries) = fs::read_dir(data.join(GATEWAYS_DIR)) {
        for entry in entries.flatten() {
            let name = entry.file_name().to_string_lossy().into_owned();
            if let Some(number) = gateway_number(&name).filter(|&number| number > 1) {
                found.push((number, name));
            }
        }
    }
    found.sort();
    found.into_iter().map(|(_, id)| id).collect()
}

/// Fails when the server has no gateway with this id.
pub(crate) fn ensure_gateway(data: &Path, id: &str) -> Result<(), String> {
    if gateway_ids(data).iter().any(|known| known == id) {
        Ok(())
    } else {
        Err("This gateway does not exist.".into())
    }
}

/// The first gateway keeps the token file it always had; the others have their own folder.
fn token_path(data: &Path, id: &str) -> PathBuf {
    if id == FIRST_GATEWAY { data.join(TOKEN_FILE) } else { data.join(GATEWAYS_DIR).join(id).join("token.txt") }
}

/// File with the name of a gateway.
fn name_path(data: &Path, id: &str) -> PathBuf {
    data.join(GATEWAYS_DIR).join(id).join("name.txt")
}

/// The name the operator gave a gateway ("Gateway 2" until then).
pub fn gateway_name(data: &Path, id: &str) -> String {
    let saved = read_trimmed(&name_path(data, id));
    if saved.is_empty() { format!("Gateway {}", gateway_number(id).unwrap_or(0)) } else { saved }
}

/// A trimmed gateway name of 1 to 40 characters without control characters.
fn clean_name(name: &str) -> Result<String, String> {
    let name = name.trim();
    if name.is_empty() || name.chars().count() > 40 || name.chars().any(char::is_control) {
        return Err("Give the gateway a name of 1 to 40 characters.".into());
    }
    Ok(name.to_string())
}

/// The gateway whose token this is. Every token is compared, so the time does not show which one matched.
fn gateway_for_token(data: &Path, token: &[u8]) -> Option<String> {
    if !valid_token(token) {
        return None;
    }
    let hash = Sha256::digest(token);
    let mut found = None;
    for id in gateway_ids(data) {
        let saved = read_trimmed(&token_path(data, &id));
        if valid_token(saved.as_bytes()) && bool::from(Sha256::digest(saved.as_bytes()).as_slice().ct_eq(hash.as_slice())) {
            found = Some(id);
        }
    }
    found
}

/// Where the radio worker of a gateway listens: the worker port plus the gateway number minus one.
fn worker_port(base: SocketAddr, id: &str) -> io::Result<SocketAddr> {
    let number = gateway_number(id).ok_or_else(|| io::Error::new(io::ErrorKind::InvalidInput, "bad gateway id"))?;
    let port = base
        .port()
        .checked_add((number - 1) as u16)
        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidInput, "no free worker port"))?;
    Ok(SocketAddr::new(base.ip(), port))
}

/// Opens the worker socket of a gateway and starts its radio worker (when one is installed).
fn start_gateway_runtime(data: &Path, id: &str) -> io::Result<()> {
    let Some(runtime) = lock(&RUNTIME).clone() else { return Ok(()) };
    let address = worker_port(runtime.worker_base, id)?;
    let listener = TcpListener::bind(address)?;
    listener.set_nonblocking(true)?;
    lock(&LISTENERS).insert(id.to_string(), Arc::new(listener));
    if let Some(binary) = runtime.binary {
        supervise_worker(binary, address, nodes_folder(data), id.to_string());
    }
    Ok(())
}

/// Adds a gateway with a new token. Its radio worker starts at once when the server runs.
pub fn add_gateway(data: &Path, name: &str) -> Result<String, String> {
    let name = clean_name(name)?;
    let ids = gateway_ids(data);
    if ids.len() >= MAX_GATEWAYS {
        return Err(format!("A server can have at most {MAX_GATEWAYS} gateways."));
    }
    let number = (2..=99).find(|number| !ids.contains(&format!("g{number}"))).ok_or("No free gateway number.")?;
    let id = format!("g{number}");
    fs::create_dir_all(data.join(GATEWAYS_DIR).join(&id)).map_err(|error| format!("Could not add the gateway: {error}"))?;
    write_file(&name_path(data, &id), &name, false)?;
    create_token_for(data, &id)?;
    if let Err(error) = start_gateway_runtime(data, &id) {
        crate::settings::report(format!("MeshCore gateway {id}: its radio worker socket could not start: {error}"), true);
    }
    Ok(id)
}

/// Saves a new name for a gateway.
pub fn rename_gateway(data: &Path, id: &str, name: &str) -> Result<(), String> {
    ensure_gateway(data, id)?;
    let name = clean_name(name)?;
    fs::create_dir_all(data.join(GATEWAYS_DIR).join(id)).map_err(|error| format!("Could not rename the gateway: {error}"))?;
    write_file(&name_path(data, id), &name, false)
}

/// Removes a gateway, its token and its settings. The first gateway stays, and a gateway with people is kept.
pub fn remove_gateway(data: &Path, id: &str) -> Result<(), String> {
    ensure_gateway(data, id)?;
    if id == FIRST_GATEWAY {
        return Err("The first gateway cannot be removed.".into());
    }
    if !people_on(data, id).is_empty() {
        return Err("Move the people of this gateway to another gateway first.".into());
    }
    lock(&LISTENERS).remove(id);
    if let Some(stop) = lock(&STOP_FLAGS).remove(id) {
        stop.store(true, Ordering::Relaxed);
    }
    if let Some(mut child) = lock(&WORKERS).remove(id) {
        let _ = child.kill();
    }
    lock(&LIVE).remove(id);
    let _ = fs::remove_dir_all(data.join(GATEWAYS_DIR).join(id));
    let nodes = nodes_folder(data);
    for file in [radio_file(id), command_file(id), stats_file(id)] {
        let _ = fs::remove_file(nodes.join(file));
    }
    Ok(())
}

// ---------- which gateway a person uses ----------

/// A Må:rse person address: 32 lowercase hex characters.
fn valid_person(person: &str) -> bool {
    person.len() == 32 && person.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

/// The gateway a person uses: the one named in `gateway.txt` in their folder, or the first.
pub fn person_gateway(data: &Path, person: &str) -> String {
    let saved = read_trimmed(&nodes_folder(data).join(person).join("gateway.txt"));
    if !saved.is_empty() && gateway_ids(data).contains(&saved) { saved } else { FIRST_GATEWAY.to_string() }
}

/// Gives a new person the first gateway, unless they have one already.
pub fn ensure_person_gateway(data: &Path, person: &str) -> io::Result<()> {
    if !valid_person(person) {
        return Ok(());
    }
    let folder = nodes_folder(data).join(person);
    fs::create_dir_all(&folder)?;
    let file = folder.join("gateway.txt");
    if !file.exists() {
        fs::write(file, FIRST_GATEWAY)?;
    }
    Ok(())
}

/// People who were there before gateways were chosen use the first gateway.
fn place_people(data: &Path) {
    let Ok(entries) = fs::read_dir(nodes_folder(data)) else { return };
    for entry in entries.flatten() {
        let name = entry.file_name().to_string_lossy().into_owned();
        if valid_person(&name) && entry.path().is_dir() {
            let _ = ensure_person_gateway(data, &name);
        }
    }
}

/// The people (full addresses) placed on a gateway.
fn people_on(data: &Path, id: &str) -> Vec<String> {
    let Ok(entries) = fs::read_dir(nodes_folder(data)) else { return Vec::new() };
    entries
        .flatten()
        .filter_map(|entry| {
            let name = entry.file_name().to_string_lossy().into_owned();
            (valid_person(&name) && entry.path().is_dir() && person_gateway(data, &name) == id).then_some(name)
        })
        .collect()
}

/// Moves a person to another gateway. Both radio workers start again, because a worker reads its people when it starts.
pub fn set_person_gateway(data: &Path, person: &str, id: &str) -> Result<(), String> {
    if !valid_person(person) {
        return Err("Enter the person address (32 hex characters).".into());
    }
    ensure_gateway(data, id)?;
    let old = person_gateway(data, person);
    let folder = nodes_folder(data).join(person);
    fs::create_dir_all(&folder).map_err(|error| format!("Could not move the person: {error}"))?;
    write_file(&folder.join("gateway.txt"), id, false)?;
    if old != id {
        restart_workers(&[old.as_str(), id]);
    }
    Ok(())
}

// The callers check the admin login and the origin.

/// Whether the path is one of the POST requests about gateways, their radio settings and restart command, or
/// which gateway a person uses.
pub fn is_admin_path(path: &str) -> bool {
    matches!(
        path,
        "/api/meshcore/gateway/radio"
            | "/api/meshcore/gateway/command"
            | "/api/meshcore/gateways"
            | "/api/meshcore/gateways/rename"
            | "/api/meshcore/gateways/remove"
            | "/api/meshcore/person-gateway"
    )
}

/// Carries out one of the dashboard requests of [`is_admin_path`].
pub fn admin_post(data: &Path, path: &str, body: &serde_json::Value) -> Result<serde_json::Value, String> {
    let id = body["id"].as_str().unwrap_or(FIRST_GATEWAY);
    let done = serde_json::json!({"ok": true});
    match path {
        "/api/meshcore/gateway/radio" => save_radio_settings(data, id, body).map(|_| done),
        "/api/meshcore/gateway/command" => send_command(data, id, body["command"].as_str().unwrap_or("")).map(|_| done),
        "/api/meshcore/gateways" => add_gateway(data, body["name"].as_str().unwrap_or("")).map(|id| serde_json::json!({"ok": true, "id": id})),
        "/api/meshcore/gateways/rename" => rename_gateway(data, id, body["name"].as_str().unwrap_or("")).map(|_| done),
        "/api/meshcore/gateways/remove" => remove_gateway(data, id).map(|_| done),
        "/api/meshcore/person-gateway" => {
            set_person_gateway(data, body["person"].as_str().unwrap_or(""), body["gateway"].as_str().unwrap_or("")).map(|_| done)
        }
        _ => Err("Unknown request.".into()),
    }
}

/// Whether a token has 32 to 128 letters, digits, `-` or `_`.
fn valid_token(token: &[u8]) -> bool {
    (32..=128).contains(&token.len())
        && token
            .iter()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_'))
}

/// The socket of a gateway connection, with a deadline until it has said who it is.
struct GatewaySocket {
    socket: TcpStream,
    deadline: Option<Instant>,
}

impl Read for GatewaySocket {
    /// Reads from the socket within what is left of the deadline.
    fn read(&mut self, buffer: &mut [u8]) -> io::Result<usize> {
        if let Some(deadline) = self.deadline {
            self.socket.set_read_timeout(Some(time_left(deadline)?))?;
        }
        self.socket.read(buffer)
    }
}

impl Write for GatewaySocket {
    /// Writes to the socket.
    fn write(&mut self, buffer: &[u8]) -> io::Result<usize> { self.socket.write(buffer) }
    /// Flushes the socket.
    fn flush(&mut self) -> io::Result<()> { self.socket.flush() }
}

/// One gateway connection: TLS handshake and first line, then pairing, or token check and relay between the gateway and its radio worker.
fn serve(socket: TcpStream, config: Arc<ServerConfig>, data: &Path) -> io::Result<()> {
    socket.set_write_timeout(Some(WRITE_TIMEOUT))?;
    socket.set_nodelay(true)?;
    let deadline = Instant::now() + AUTH_TIMEOUT;
    let mut radio = StreamOwned::new(
        ServerConnection::new(config).map_err(io::Error::other)?,
        GatewaySocket { socket, deadline: Some(deadline) },
    );
    while radio.conn.is_handshaking() {
        radio.conn.complete_io(&mut radio.sock)?;
    }
    let mut hello = Vec::with_capacity(HELLO.len() + 128);
    loop {
        let mut byte = [0];
        radio.read_exact(&mut byte)?;
        if byte[0] == b'\n' {
            break;
        }
        if hello.len() == HELLO.len() + 128 {
            return Ok(());
        }
        hello.push(byte[0]);
    }
    if let Some(secret) = hello.strip_prefix(PAIR_HELLO) {
        return pair(&mut radio, secret, data);
    }
    let Some(token) = hello.strip_prefix(HELLO) else {
        return Ok(());
    };
    // The token says which gateway this is.
    let Some(id) = gateway_for_token(data, token) else {
        report_often(&LAST_TOKEN_REFUSED, "MeshCore gateway refused: it sent a token this server does not know. Pair it again.");
        refuse(&mut radio, "token");
        return Ok(());
    };
    let Some(listener) = lock(&LISTENERS).get(&id).cloned() else {
        refuse(&mut radio, "worker");
        return Ok(());
    };
    let mut worker = match accept_worker(&listener) {
        Ok(worker) => worker,
        Err(error) => {
            refuse(&mut radio, "worker");
            return Err(error);
        }
    };
    // A gateway that connects again (its old connection may be half dead) replaces the old connection.
    let session = SESSIONS.fetch_add(1, Ordering::Relaxed) + 1;
    let stop = Arc::new(AtomicBool::new(false));
    if let Some(old) = lock(&STOP_FLAGS).insert(id.clone(), stop.clone()) {
        old.store(true, Ordering::Relaxed);
    }
    set_live(&id, |state| {
        state.worker_up = true;
        state.session = session;
    });
    let _down_when_done = LiveGuard { id: id.clone(), session };
    worker.set_nonblocking(false)?;
    worker.set_nodelay(true)?;
    radio.sock.deadline = None;
    for socket in [&radio.sock.socket, &worker] {
        socket.set_read_timeout(Some(READ_INTERVAL))?;
        socket.set_write_timeout(Some(WRITE_TIMEOUT))?;
    }
    radio.write_all(b"OK\n")?;
    set_live(&id, |state| {
        state.since = unix_now();
        state.up = true;
    });
    let mut buffer = [0; 4096];
    while !stop.load(Ordering::Relaxed)
        && relay(&mut worker, &mut radio, &mut buffer)?
        && relay(&mut radio, &mut worker, &mut buffer)?
    {}
    Ok(())
}

/// Changes the state of a gateway, creating it when it is new.
fn set_live(id: &str, change: impl FnOnce(&mut Live)) {
    change(lock(&LIVE).entry(id.to_string()).or_default());
}

/// Marks a gateway down when its connection ends, unless a newer connection has taken over.
struct LiveGuard {
    id: String,
    session: u64,
}

impl Drop for LiveGuard {
    /// Marks the gateway and its worker as down, when this is still the newest connection.
    fn drop(&mut self) {
        if let Some(state) = lock(&LIVE).get_mut(&self.id).filter(|state| state.session == self.session) {
            state.up = false;
            state.worker_up = false;
        }
    }
}

static LAST_TOKEN_REFUSED: AtomicU64 = AtomicU64::new(0);
static LAST_NO_WORKER: AtomicU64 = AtomicU64::new(0);

/// Logs a problem at most once a minute per kind: a gateway that cannot connect
/// tries again every few seconds.
fn report_often(last: &AtomicU64, text: &str) {
    let now = unix_now();
    if now.saturating_sub(last.load(Ordering::Relaxed)) >= 60 {
        last.store(now, Ordering::Relaxed);
        crate::settings::report(text, true);
    }
}

// The gateway shows the reason.

/// Sends `ERR <reason>` to the gateway and closes the TLS session. The reason is `token` (unknown token) or
/// `worker` (no radio worker is connected).
fn refuse(radio: &mut StreamOwned<ServerConnection, GatewaySocket>, reason: &str) {
    let _ = radio.write_all(format!("ERR {reason}\n").as_bytes());
    let _ = radio.flush();
    radio.conn.send_close_notify();
    let _ = radio.flush();
}

/// Answers a pairing request with a new token and the authority certificate, or `ERR`.
fn pair(
    radio: &mut StreamOwned<ServerConnection, GatewaySocket>,
    secret: &[u8],
    data: &Path,
) -> io::Result<()> {
    let reply = match take_pairing(secret) {
        Some(id) => match create_token_for(data, &id).and_then(|token| authority_body(data).map(|authority| (token, authority))) {
            Ok((token, authority)) => {
                set_live(&id, |state| state.paired_at = unix_now());
                crate::settings::report(format!("MeshCore gateway {} paired; it has a new token", gateway_name(data, &id)), false);
                format!("PAIRED {token}\n{authority}\n")
            }
            Err(error) => {
                crate::settings::report(format!("MeshCore gateway pairing failed: {error}"), true);
                "ERR\n".to_string()
            }
        },
        None => "ERR\n".to_string(),
    };
    radio.write_all(reply.as_bytes())?;
    radio.flush()?;
    radio.conn.send_close_notify();
    radio.flush()
}

/// The gateway of the pending code when the secret is right; the code is used up, or cancelled after too many wrong secrets.
fn take_pairing(secret: &[u8]) -> Option<String> {
    let mut pending = lock(&PAIRING);
    let code = pending.as_mut()?;
    if unix_now() >= code.expires {
        *pending = None;
        return None;
    }
    if bool::from(Sha256::digest(secret).as_slice().ct_eq(&code.secret_hash)) {
        return pending.take().map(|code| code.gateway);
    }
    code.failures += 1;
    if code.failures >= PAIRING_MAX_FAILURES {
        *pending = None;
        crate::settings::report("MeshCore pairing code cancelled after too many wrong attempts", true);
    }
    None
}

/// The base64 body of the authority certificate: one line, without the PEM markers.
fn authority_body(data: &Path) -> Result<String, String> {
    let body: String = read_trimmed(&data.join(AUTHORITY_CERT_FILE))
        .lines()
        .filter(|line| !line.starts_with("-----"))
        .collect();
    if body.is_empty() {
        return Err("The gateway authority certificate is missing.".into());
    }
    Ok(body)
}

// The gateway checks it against the certificate it is shown, before it sends the pairing secret, so a server it
// has never met can be recognised.

/// The first 16 bytes of the SHA-256 of the server certificate, in hex: the pin in a pairing code.
fn certificate_pin(data: &Path) -> Result<String, String> {
    let pem = fs::read(data.join(CERT_FILE)).map_err(|e| e.to_string())?;
    let der = CertificateDer::pem_slice_iter(&pem)
        .next()
        .ok_or_else(|| "The gateway certificate is missing.".to_string())?
        .map_err(|_| "The gateway certificate is not valid PEM.".to_string())?;
    Ok(Sha256::digest(der.as_ref())[..16].iter().map(|byte| format!("{byte:02x}")).collect())
}

// The secret works once. The gateway checks the pin, sends the secret and gets its own token and the authority
// certificate over that connection.

/// Creates a pairing code for a new gateway, replacing any pending one: `MP1;<name>;<port>;<secret>;<pin>`,
/// at most `PAIRING_CODE_MAX` characters. Returns it with its expiry, `PAIRING_LIFETIME` seconds ahead; only a
/// hash of the secret is kept.
pub fn create_pairing(data: &Path, gateway: &str) -> Result<(String, u64), String> {
    ensure_gateway(data, gateway)?;
    let host = read_trimmed(&data.join(HOST_FILE));
    if !valid_host(&host) {
        return Err("Save the gateway name and port first.".into());
    }
    let port = config_listen(data)
        .parse::<SocketAddr>()
        .map_err(|_| "Save the gateway name and port first.".to_string())?
        .port();
    ensure_certificates(data, &host)?;
    authority_body(data)?;
    let pin = certificate_pin(data)?;
    // 80 bits: the code works once, for ten minutes, and is cancelled after five wrong guesses.
    let mut bytes = [0u8; 10];
    rand_core::RngCore::fill_bytes(&mut rand_core::OsRng, &mut bytes);
    let secret: String = bytes.iter().map(|byte| format!("{byte:02x}")).collect();
    let code = format!("MP1;{host};{port};{secret};{pin}");
    if code.len() > PAIRING_CODE_MAX {
        return Err(format!("The gateway name is too long for a pairing code of at most {PAIRING_CODE_MAX} characters. Use a shorter name."));
    }
    let expires = unix_now() + PAIRING_LIFETIME;
    let mut secret_hash = [0u8; 32];
    secret_hash.copy_from_slice(&Sha256::digest(secret.as_bytes()));
    *lock(&PAIRING) = Some(Pairing { secret_hash, expires, failures: 0, gateway: gateway.to_string() });
    Ok((code, expires))
}

/// Waits up to `WORKER_WAIT` for the radio worker to connect.
fn accept_worker(listener: &TcpListener) -> io::Result<TcpStream> {
    let deadline = Instant::now() + WORKER_WAIT;
    loop {
        match listener.accept() {
            Ok((socket, _)) => return Ok(socket),
            Err(error) if error.kind() == io::ErrorKind::WouldBlock => {
                if Instant::now() >= deadline {
                    report_often(
                        &LAST_NO_WORKER,
                        "MeshCore gateway authenticated, but no radio worker is connected to this server",
                    );
                    return Err(io::Error::new(
                        io::ErrorKind::NotConnected,
                        "MeshCore radio worker is not connected",
                    ));
                }
                std::thread::sleep(Duration::from_millis(20));
            }
            Err(error) => return Err(error),
        }
    }
}

/// The time left before the deadline; an error when it has passed.
fn time_left(deadline: Instant) -> io::Result<Duration> {
    deadline
        .checked_duration_since(Instant::now())
        .filter(|left| !left.is_zero())
        .ok_or_else(|| {
            io::Error::new(
                io::ErrorKind::TimedOut,
                "MeshCore gateway authentication timed out",
            )
        })
}

/// Copies what can be read now to the other side; `false` when the source has closed.
fn relay(
    source: &mut impl Read,
    destination: &mut impl Write,
    buffer: &mut [u8],
) -> io::Result<bool> {
    match source.read(buffer) {
        Ok(0) => Ok(false),
        Ok(count) => {
            destination.write_all(&buffer[..count])?;
            Ok(true)
        }
        Err(error)
            if matches!(
                error.kind(),
                io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock | io::ErrorKind::Interrupted
            ) =>
        {
            Ok(true)
        }
        Err(error) => Err(error),
    }
}

/// Unix time in seconds.
pub(crate) fn unix_now() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|elapsed| elapsed.as_secs())
        .unwrap_or(0)
}

/// The gateway radio's LoRa settings. The limits are what the radio chip and the modem can do (the
/// modem takes the power as an unsigned byte), not a legal check.
#[derive(Clone, Debug, PartialEq)]
pub struct RadioSettings {
    pub freq_mhz: f64,
    pub bw_khz: f64,
    pub sf: u8,
    /// The 8 in 4/8.
    pub cr: u8,
    pub power_dbm: u8,
}

impl Default for RadioSettings {
    // The EU/DK narrow MeshCore preset, which is also what the worker uses without a file.

    /// 869.618 MHz, 62.5 kHz, spreading factor 8, coding rate 8 and 22 dBm.
    fn default() -> Self {
        RadioSettings { freq_mhz: 869.618, bw_khz: 62.5, sf: 8, cr: 8, power_dbm: 22 }
    }
}

impl RadioSettings {
    /// Settings from a dashboard request, refused when outside what the radio can do.
    fn from_json(update: &serde_json::Value) -> Result<RadioSettings, String> {
        let number = |key: &str, name: &str| -> Result<f64, String> {
            update[key].as_f64().filter(|value| value.is_finite()).ok_or_else(|| format!("Enter the {name} as a number."))
        };
        let freq_mhz = number("freqMHz", "frequency")?;
        let bw_khz = number("bwKHz", "bandwidth")?;
        let sf = number("sf", "spreading factor")?;
        let cr = number("cr", "coding rate")?;
        let power = number("powerDbm", "power")?;
        if !(150.0..=960.0).contains(&freq_mhz) {
            return Err("The frequency must be between 150 and 960 MHz.".into());
        }
        if !BANDWIDTHS_KHZ.iter().any(|allowed| (allowed - bw_khz).abs() < 0.001) {
            return Err("The bandwidth must be 7.8, 10.4, 15.6, 20.8, 31.25, 41.7, 62.5, 125, 250 or 500 kHz.".into());
        }
        if sf.fract() != 0.0 || !(5.0..=12.0).contains(&sf) {
            return Err("The spreading factor must be a whole number from 5 to 12.".into());
        }
        if cr.fract() != 0.0 || !(5.0..=8.0).contains(&cr) {
            return Err("The coding rate must be 5, 6, 7 or 8 (for 4/5 to 4/8).".into());
        }
        if power.fract() != 0.0 || !(0.0..=22.0).contains(&power) {
            return Err("The power must be a whole number from 0 to 22 dBm.".into());
        }
        Ok(RadioSettings {
            freq_mhz: (freq_mhz * 1e6).round() / 1e6,
            bw_khz,
            sf: sf as u8,
            cr: cr as u8,
            power_dbm: power as u8,
        })
    }

    /// The file text the worker reads (see tools/meshcore-host/app/RadioSettings.h).
    fn to_file(&self) -> String {
        format!(
            "freq_mhz={}\nbw_khz={}\nsf={}\ncr={}\npower_dbm={}\n",
            self.freq_mhz, self.bw_khz, self.sf, self.cr, self.power_dbm
        )
    }

    /// Settings from the file of the worker; `None` when it has an unknown or unreadable line.
    fn from_file(text: &str) -> Option<RadioSettings> {
        let mut settings = RadioSettings::default();
        for line in text.lines().map(str::trim).filter(|line| !line.is_empty() && !line.starts_with('#')) {
            let (key, value) = line.split_once('=')?;
            let number: f64 = value.trim().parse().ok()?;
            match key.trim() {
                "freq_mhz" => settings.freq_mhz = number,
                "bw_khz" => settings.bw_khz = number,
                "sf" => settings.sf = number as u8,
                "cr" => settings.cr = number as u8,
                "power_dbm" => settings.power_dbm = number as u8,
                _ => return None,
            }
        }
        Some(settings)
    }

    /// The settings as the dashboard gets them; `saved` says whether they come from a file.
    fn to_json(&self, saved: bool) -> serde_json::Value {
        serde_json::json!({
            "freqMHz": self.freq_mhz, "bwKHz": self.bw_khz, "sf": self.sf, "cr": self.cr, "powerDbm": self.power_dbm,
            "saved": saved,
        })
    }
}

/// The folder the worker watches for settings and commands.
pub(crate) fn nodes_folder(data: &Path) -> PathBuf {
    data.join("meshcore-nodes")
}

/// The saved radio settings of a gateway, or the defaults.
pub fn radio_settings(data: &Path, id: &str) -> serde_json::Value {
    match fs::read_to_string(nodes_folder(data).join(radio_file(id))) {
        Ok(text) => match RadioSettings::from_file(&text) {
            Some(settings) => settings.to_json(true),
            None => RadioSettings::default().to_json(false),
        },
        Err(_) => RadioSettings::default().to_json(false),
    }
}

/// Checks and saves the radio settings of a gateway for its worker.
pub fn save_radio_settings(data: &Path, id: &str, update: &serde_json::Value) -> Result<(), String> {
    ensure_gateway(data, id)?;
    let settings = RadioSettings::from_json(update)?;
    let folder = nodes_folder(data);
    fs::create_dir_all(&folder).map_err(|error| format!("Could not save the radio settings: {error}"))?;
    write_file(&folder.join(radio_file(id)), &settings.to_file(), false)
}

/// Leaves a command for the radio worker; only `reboot` exists.
pub fn send_command(data: &Path, id: &str, command: &str) -> Result<(), String> {
    ensure_gateway(data, id)?;
    if command != "reboot" {
        return Err("Unknown command.".into());
    }
    if !lock(&LIVE).get(id).is_some_and(|state| state.worker_up) {
        return Err("The gateway radio is not connected.".into());
    }
    let folder = nodes_folder(data);
    fs::create_dir_all(&folder).map_err(|error| format!("Could not send the command: {error}"))?;
    write_file(&folder.join(command_file(id)), "reboot\n", false)
}

/// What the dashboard shows and edits: the listen address (kept in settings.txt),
/// the gateway name, the token, and the authority certificate the gateway trusts.
pub fn config_json(data: &Path) -> serde_json::Value {
    let gateways: Vec<serde_json::Value> = gateway_ids(data)
        .iter()
        .map(|id| {
            serde_json::json!({
                "id": id,
                "name": gateway_name(data, id),
                // Never the token itself: whoever holds it can connect as the gateway.
                "tokenSet": !read_trimmed(&token_path(data, id)).is_empty(),
                "radioSettings": radio_settings(data, id),
            })
        })
        .collect();
    serde_json::json!({
        "gateways": gateways,
        "listen": config_listen(data),
        "host": read_trimmed(&data.join(HOST_FILE)),
        "tokenSet": !read_trimmed(&data.join(TOKEN_FILE)).is_empty(),
        "authorityPem": read_trimmed(&data.join(AUTHORITY_CERT_FILE)),
        "certificateExpires": read_trimmed(&data.join(EXPIRES_FILE)).parse::<u64>().unwrap_or(0),
        "overriddenByCommandLine": crate::cli_args().iter().any(|arg| arg == "--meshcore-gateway"),
    })
}

/// The saved gateway listen address ("0.0.0.0:4343"), or empty.
fn config_listen(data: &Path) -> String {
    crate::settings::load(data)
        .lines()
        .find_map(|line| line.trim().strip_prefix("--meshcore-gateway").map(|value| value.trim().to_string()))
        .unwrap_or_default()
}

/// The text of a file without surrounding white space, empty when it cannot be read.
fn read_trimmed(path: &Path) -> String {
    fs::read_to_string(path).map(|text| text.trim().to_string()).unwrap_or_default()
}

// Use `create_token` to replace a token. The caller restarts the server so the listener uses the new port.

/// Saves the gateway listen address in the settings (`--meshcore-gateway`) and makes sure the certificates match
/// the host name. A token is created when there is no valid one.
pub fn save_config(data: &Path, update: &serde_json::Value) -> Result<(), String> {
    let listen: SocketAddr = update["listen"]
        .as_str()
        .unwrap_or("")
        .trim()
        .parse()
        .map_err(|_| "The listen address must look like 0.0.0.0:4343.".to_string())?;
    if listen.port() == 0 {
        return Err("Choose a port from 1 to 65535.".into());
    }
    let host = update["host"].as_str().unwrap_or("").trim().to_ascii_lowercase();
    if !valid_host(&host) {
        return Err("Enter the DNS name the gateway connects to, for example backbone.example.org.".into());
    }
    if !valid_token(read_trimmed(&data.join(TOKEN_FILE)).as_bytes()) {
        create_token(data)?;
    }
    ensure_certificates(data, &host)?;
    let mut lines: Vec<String> = crate::settings::load(data)
        .lines()
        .filter(|line| !line.trim().starts_with("--meshcore-gateway"))
        .map(str::to_string)
        .collect();
    lines.push(format!("--meshcore-gateway {listen}"));
    crate::settings::save(data, &lines.join("\n"))
}

/// A new token for the first gateway.
pub fn create_token(data: &Path) -> Result<String, String> {
    create_token_for(data, FIRST_GATEWAY)
}

/// Creates a new token for one gateway and returns it. That gateway must be given the
/// new token before it can connect again.
pub fn create_token_for(data: &Path, id: &str) -> Result<String, String> {
    ensure_gateway(data, id)?;
    let mut bytes = [0u8; 32];
    rand_core::RngCore::fill_bytes(&mut rand_core::OsRng, &mut bytes);
    let token: String = bytes.iter().map(|byte| format!("{byte:02x}")).collect();
    write_file(&token_path(data, id), &token, true)?;
    Ok(token)
}

/// Creates the gateway authority on first use. Creates a server certificate
/// for `host` when none exists, when the name changed, or when the current one
/// is close to expiry. The authority is kept, so the gateway needs its
/// certificate only once.
pub fn ensure_certificates(data: &Path, host: &str) -> Result<(), String> {
    let now = unix_now();
    let (authority_key, created) = match (
        fs::read_to_string(data.join(AUTHORITY_CERT_FILE)),
        fs::read_to_string(data.join(AUTHORITY_KEY_FILE)),
    ) {
        (Ok(_), Ok(key)) => (KeyPair::from_pem(&key).map_err(|e| e.to_string())?, false),
        _ => (create_authority(data, now)?, true),
    };
    let expires = read_trimmed(&data.join(EXPIRES_FILE)).parse::<u64>().unwrap_or(0);
    let current = !created
        && read_trimmed(&data.join(HOST_FILE)) == host
        && data.join(CERT_FILE).is_file()
        && data.join(KEY_FILE).is_file()
        && expires > now + RENEW_BEFORE;
    if current {
        return Ok(());
    }
    let authority = ca_params(now)?;
    let issuer = Issuer::from_params(&authority, authority_key);
    let leaf_key = KeyPair::generate().map_err(|e| e.to_string())?;
    let leaf = leaf_params(host, now)?
        .signed_by(&leaf_key, &issuer)
        .map_err(|e| e.to_string())?;
    write_file(&data.join(CERT_FILE), &leaf.pem(), false)?;
    write_file(&data.join(KEY_FILE), &leaf_key.serialize_pem(), true)?;
    write_file(&data.join(HOST_FILE), host, false)?;
    write_file(&data.join(EXPIRES_FILE), &(now + CERT_LIFETIME).to_string(), false)?;
    Ok(())
}

/// Makes the certificate authority of the gateway and saves it.
fn create_authority(data: &Path, now: u64) -> Result<KeyPair, String> {
    let key = KeyPair::generate().map_err(|e| e.to_string())?;
    let certificate = ca_params(now)?.self_signed(&key).map_err(|e| e.to_string())?;
    write_file(&data.join(AUTHORITY_CERT_FILE), &certificate.pem(), false)?;
    write_file(&data.join(AUTHORITY_KEY_FILE), &key.serialize_pem(), true)?;
    Ok(key)
}

/// The settings of the gateway certificate authority.
fn ca_params(now: u64) -> Result<CertificateParams, String> {
    let mut params = CertificateParams::default();
    params.distinguished_name.push(DnType::CommonName, "Maarse MeshCore gateway CA");
    params.is_ca = IsCa::Ca(BasicConstraints::Constrained(0));
    params.key_usages = vec![KeyUsagePurpose::KeyCertSign, KeyUsagePurpose::CrlSign];
    set_validity(&mut params, now, AUTHORITY_LIFETIME)?;
    Ok(params)
}

/// The settings of the server certificate for this host name.
fn leaf_params(host: &str, now: u64) -> Result<CertificateParams, String> {
    let mut params = CertificateParams::new(vec![host.to_string()]).map_err(|e| e.to_string())?;
    // A host that is an IP address becomes an IP entry. The radio's TLS library (mbedTLS) only compares DNS entries,
    // so the same text is also written as a DNS entry; otherwise a gateway paired by IP address rejects the server.
    if host.parse::<std::net::IpAddr>().is_ok() {
        let name = rcgen::string::Ia5String::try_from(host.to_string()).map_err(|e| e.to_string())?;
        params.subject_alt_names.push(SanType::DnsName(name));
    }
    params.distinguished_name.push(DnType::CommonName, host);
    params.is_ca = IsCa::NoCa;
    params.key_usages = vec![KeyUsagePurpose::DigitalSignature];
    params.extended_key_usages = vec![ExtendedKeyUsagePurpose::ServerAuth];
    set_validity(&mut params, now, CERT_LIFETIME)?;
    Ok(params)
}

/// Sets the period a certificate is valid, from a day before `now`.
fn set_validity(params: &mut CertificateParams, now: u64, lifetime: u64) -> Result<(), String> {
    // One day of slack for clock differences between the server and the gateway.
    params.not_before = time::OffsetDateTime::from_unix_timestamp((now - 86400) as i64).map_err(|e| e.to_string())?;
    params.not_after = time::OffsetDateTime::from_unix_timestamp((now + lifetime) as i64).map_err(|e| e.to_string())?;
    Ok(())
}

/// Builds the TLS configuration from PEM text, as the listener uses it.
fn tls_config(certificate: &[u8], key: &[u8]) -> Result<Arc<ServerConfig>, String> {
    let certs = CertificateDer::pem_slice_iter(certificate)
        .collect::<Result<Vec<_>, _>>()
        .map_err(|_| "the gateway certificate is not valid PEM".to_string())?;
    if certs.is_empty() {
        return Err("the gateway certificate file is empty".into());
    }
    let key = PrivateKeyDer::from_pem_slice(key).map_err(|_| "the gateway key is not valid PEM".to_string())?;
    ServerConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
        .with_safe_default_protocol_versions()
        .map_err(|e| e.to_string())?
        .with_no_client_auth()
        .with_single_cert(certs, key)
        .map(Arc::new)
        .map_err(|e| e.to_string())
}

/// The TLS settings of the listener, with the certificate made or renewed for the saved host name.
fn gateway_credentials(data: &Path) -> Result<Arc<ServerConfig>, String> {
    let host = read_trimmed(&data.join(HOST_FILE));
    if !valid_host(&host) {
        return Err("no gateway name is set in the dashboard".into());
    }
    ensure_certificates(data, &host)?;
    let certificate = fs::read(data.join(CERT_FILE)).map_err(|e| e.to_string())?;
    let key = fs::read(data.join(KEY_FILE)).map_err(|e| e.to_string())?;
    tls_config(&certificate, &key)
}

/// Whether the text is a well formed DNS name.
fn valid_host(host: &str) -> bool {
    !host.is_empty()
        && host.len() <= 253
        && host.split('.').all(|label| {
            !label.is_empty()
                && label.len() <= 63
                && !label.starts_with('-')
                && !label.ends_with('-')
                && label.bytes().all(|byte| byte.is_ascii_alphanumeric() || byte == b'-')
        })
}

/// Writes a file through a temporary name. Private files are readable by the
/// owner only on Unix.
fn write_file(path: &Path, text: &str, private: bool) -> Result<(), String> {
    let pending = path.with_extension("tmp");
    fs::write(&pending, text).map_err(|e| format!("could not write {}: {e}", path.display()))?;
    #[cfg(unix)]
    if private {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(&pending, fs::Permissions::from_mode(0o600)).map_err(|e| e.to_string())?;
    }
    #[cfg(not(unix))]
    let _ = private;
    fs::rename(&pending, path).map_err(|e| format!("could not save {}: {e}", path.display()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use rustls::{
        ClientConfig, ClientConnection, RootCertStore,
        pki_types::{CertificateDer, ServerName, pem::PemObject},
    };

    #[test]
    fn radio_stats_are_read_with_age_and_short_names() {
        let dir = std::env::temp_dir().join(format!("maarse-radio-stats-test-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        let file = dir.join(stats_file("g1"));
        assert!(read_radio_stats(&file, 1000).is_null(), "no file: null");
        fs::write(&file, "not json").unwrap();
        assert!(read_radio_stats(&file, 1000).is_null(), "broken file: null");
        fs::write(
            &file,
            r#"{"updated":990,"total":{"airMs":1800,"percent":0.05},"people":[{"person":"0123456789abcdef0123456789abcdef","airMs":1800}]}"#,
        )
        .unwrap();
        let fresh = read_radio_stats(&file, 1000);
        assert_eq!(fresh["ageSeconds"], 10);
        assert_eq!(fresh["fresh"], true);
        assert_eq!(fresh["people"][0]["person"], "01234567");
        assert_eq!(fresh["total"]["airMs"], 1800);
        let stale = read_radio_stats(&file, 1000 + RADIO_STATS_FRESH + 5);
        assert_eq!(stale["fresh"], false);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn radio_settings_are_validated_saved_and_read_back() {
        let data = std::env::temp_dir().join(format!("maarse-radio-settings-test-{}", std::process::id()));
        fs::create_dir_all(&data).unwrap();
        // Nothing saved: the defaults, marked as not saved.
        let shown = radio_settings(&data, "g1");
        assert_eq!(shown["saved"], false);
        assert_eq!(shown["sf"], 8);
        assert_eq!(shown["bwKHz"], 62.5);
        // A good change is written for the worker.
        let good = serde_json::json!({"freqMHz": 869.525, "bwKHz": 125, "sf": 9, "cr": 5, "powerDbm": 14});
        save_radio_settings(&data, "g1", &good).unwrap();
        let file = fs::read_to_string(data.join("meshcore-nodes").join(radio_file("g1"))).unwrap();
        assert_eq!(file, "freq_mhz=869.525\nbw_khz=125\nsf=9\ncr=5\npower_dbm=14\n");
        let shown = radio_settings(&data, "g1");
        assert_eq!(shown["saved"], true);
        assert_eq!(shown["freqMHz"], 869.525);
        assert_eq!(shown["powerDbm"], 14);
        // Bad values change nothing.
        for (key, value) in [("sf", 13), ("sf", 4), ("cr", 9), ("powerDbm", 23), ("powerDbm", -1), ("bwKHz", 100), ("freqMHz", 1000)] {
            let mut bad = good.clone();
            bad[key] = serde_json::json!(value);
            assert!(save_radio_settings(&data, "g1", &bad).is_err(), "{key}={value}");
        }
        let mut bad = good.clone();
        bad["sf"] = serde_json::json!(8.5);
        assert!(save_radio_settings(&data, "g1", &bad).is_err());
        bad = good.clone();
        bad["sf"] = serde_json::json!("nine");
        assert!(save_radio_settings(&data, "g1", &bad).is_err());
        assert_eq!(fs::read_to_string(data.join("meshcore-nodes").join(radio_file("g1"))).unwrap(), file);
        // Only the reboot command exists.
        assert!(send_command(&data, "g1", "format").is_err());
        let _ = fs::remove_dir_all(&data);
    }

    #[test]
    fn gateways_have_own_tokens_settings_and_people() {
        let data = std::env::temp_dir().join(format!("maarse-multi-gateway-test-{}", std::process::id()));
        let _ = fs::remove_dir_all(&data);
        fs::create_dir_all(&data).unwrap();
        // Only the first gateway to begin with.
        assert_eq!(gateway_ids(&data), vec!["g1"]);
        let first = create_token(&data).unwrap();
        let id = add_gateway(&data, "  Roof  ").unwrap();
        assert_eq!(id, "g2");
        assert_eq!(gateway_name(&data, "g2"), "Roof");
        assert_eq!(gateway_name(&data, "g1"), "Gateway 1");
        assert_eq!(gateway_ids(&data), vec!["g1", "g2"]);
        // A token belongs to exactly one gateway; a replaced token stops working.
        let second = read_trimmed(&token_path(&data, "g2"));
        assert_ne!(first, second);
        assert_eq!(gateway_for_token(&data, first.as_bytes()).as_deref(), Some("g1"));
        assert_eq!(gateway_for_token(&data, second.as_bytes()).as_deref(), Some("g2"));
        let newer = create_token_for(&data, "g2").unwrap();
        assert_eq!(gateway_for_token(&data, second.as_bytes()), None);
        assert_eq!(gateway_for_token(&data, newer.as_bytes()).as_deref(), Some("g2"));
        assert_eq!(gateway_for_token(&data, b"not a token"), None);
        // Settings and commands are per gateway.
        let wide = serde_json::json!({"freqMHz": 869.525, "bwKHz": 125, "sf": 9, "cr": 5, "powerDbm": 14});
        save_radio_settings(&data, "g2", &wide).unwrap();
        assert_eq!(radio_settings(&data, "g2")["sf"], 9);
        assert_eq!(radio_settings(&data, "g1")["saved"], false);
        assert!(save_radio_settings(&data, "g3", &wide).is_err(), "unknown gateway");
        // People: the first gateway unless moved; a gateway with people cannot be removed.
        let person = "0123456789abcdef0123456789abcdef";
        assert_eq!(person_gateway(&data, person), "g1");
        ensure_person_gateway(&data, person).unwrap();
        assert_eq!(person_gateway(&data, person), "g1");
        set_person_gateway(&data, person, "g2").unwrap();
        assert_eq!(person_gateway(&data, person), "g2");
        ensure_person_gateway(&data, person).unwrap();
        assert_eq!(person_gateway(&data, person), "g2", "an existing choice is kept");
        assert!(set_person_gateway(&data, person, "g9").is_err());
        assert!(set_person_gateway(&data, "short", "g2").is_err());
        assert!(remove_gateway(&data, "g2").unwrap_err().contains("Move the people"));
        set_person_gateway(&data, person, "g1").unwrap();
        // A gateway that is removed takes its token and settings with it; the first one stays.
        assert!(remove_gateway(&data, "g1").is_err());
        remove_gateway(&data, "g2").unwrap();
        assert_eq!(gateway_ids(&data), vec!["g1"]);
        assert_eq!(gateway_for_token(&data, newer.as_bytes()), None);
        assert!(!nodes_folder(&data).join(radio_file("g2")).exists());
        // A person pointing at a gateway that is gone falls back to the first.
        fs::write(nodes_folder(&data).join(person).join("gateway.txt"), "g2").unwrap();
        assert_eq!(person_gateway(&data, person), "g1");
        // Bad names and ids.
        assert!(add_gateway(&data, "").is_err());
        assert!(add_gateway(&data, &"x".repeat(41)).is_err());
        assert!(gateway_number("g0").is_none() && gateway_number("g01").is_none() && gateway_number("../g2").is_none());
        assert_eq!(gateway_number("g12"), Some(12));
        let _ = fs::remove_dir_all(&data);
    }

    #[test]
    fn worker_ports_follow_the_gateway_number() {
        let base: SocketAddr = "127.0.0.1:5057".parse().unwrap();
        assert_eq!(worker_port(base, "g1").unwrap().port(), 5057);
        assert_eq!(worker_port(base, "g4").unwrap().port(), 5060);
        assert!(worker_port(base, "x").is_err());
    }

    #[test]
    fn valid_host_names() {
        assert!(valid_host("backbone.example.org"));
        assert!(valid_host("a-b.c1"));
        assert!(!valid_host(""));
        assert!(!valid_host("-bad.example"));
        assert!(!valid_host("bad-.example"));
        assert!(!valid_host("two..dots"));
        assert!(!valid_host("with space.example"));
        assert!(!valid_host("under_score.example"));
    }

    #[test]
    fn create_token_writes_a_valid_token() {
        let dir = std::env::temp_dir().join(format!("maarse-token-test-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        let token = create_token(&dir).unwrap();
        assert!(valid_token(token.as_bytes()));
        assert_eq!(read_trimmed(&dir.join(TOKEN_FILE)), token);
        assert_ne!(create_token(&dir).unwrap(), token);
        fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn save_config_rejects_bad_input_before_writing() {
        let dir = std::env::temp_dir().join(format!("maarse-save-test-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        for update in [
            serde_json::json!({"listen": "nonsense", "host": "backbone.example.org"}),
            serde_json::json!({"listen": "0.0.0.0:0", "host": "backbone.example.org"}),
            serde_json::json!({"listen": "0.0.0.0:4343", "host": "bad host"}),
            serde_json::json!({"listen": "0.0.0.0:4343"}),
        ] {
            assert!(save_config(&dir, &update).is_err(), "{update}");
        }
        assert!(!dir.join(TOKEN_FILE).exists());
        assert!(!dir.join(AUTHORITY_CERT_FILE).exists());
        fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn tls_config_rejects_garbage() {
        assert!(tls_config(b"not pem", b"not pem").is_err());
    }

    /// Issues certificates into a temporary folder and checks that a gateway
    /// trusting only the dashboard's authority accepts the name and nothing else.
    #[test]
    fn gateway_verifies_the_issued_certificate() {
        let dir = std::env::temp_dir().join(format!("maarse-gateway-test-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        ensure_certificates(&dir, "backbone.example.org").unwrap();
        let (config, _) = gateway_credentials_for_test(&dir);
        let authority = fs::read(dir.join(AUTHORITY_CERT_FILE)).unwrap();
        assert!(handshake(config.clone(), &authority, "backbone.example.org").is_ok());
        assert!(handshake(config, &authority, "other.example.org").is_err());
        fs::remove_dir_all(&dir).ok();
    }

    /// One test function, because the pending pairing code is process-wide state.
    #[test]
    fn pairing_gives_a_new_token_once() {
        let dir = std::env::temp_dir().join(format!("maarse-pairing-test-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        fs::write(crate::settings::file(&dir), "--meshcore-gateway 0.0.0.0:4343\n").unwrap();
        fs::write(dir.join(HOST_FILE), "backbone.example.org").unwrap();
        let old_token = create_token(&dir).unwrap();

        // The code carries the name, the port, a secret and a pin of the server certificate.
        let (code, expires) = create_pairing(&dir, "g1").unwrap();
        assert!(expires > unix_now());
        let fields: Vec<&str> = code.split(';').collect();
        assert_eq!(fields.len(), 5, "{code}");
        assert_eq!((fields[0], fields[1], fields[2]), ("MP1", "backbone.example.org", "4343"));
        // The gateway firmware expects a secret of 20 and a pin of 32 hex characters.
        assert_eq!(fields[3].len(), 20);
        assert_eq!(fields[4].len(), 32);
        assert!(fields[3..].iter().all(|field| field.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))));
        assert!(code.len() <= PAIRING_CODE_MAX, "{}", code.len());
        println!("pairing code length: {}", code.len());
        // The pin is what a gateway computes from the certificate it is shown.
        let shown = CertificateDer::pem_slice_iter(&fs::read(dir.join(CERT_FILE)).unwrap()).next().unwrap().unwrap();
        let expected: String = Sha256::digest(shown.as_ref())[..16].iter().map(|b| format!("{b:02x}")).collect();
        assert_eq!(fields[4], expected);
        let authority = fs::read_to_string(dir.join(AUTHORITY_CERT_FILE)).unwrap();
        let authority_line: String = authority.lines().filter(|line| !line.starts_with("-----")).collect();
        let secret = fields[3].to_string();

        // A wrong secret is refused and does not use the code up.
        assert_eq!(pair_over_tls(&dir, &authority, &"0".repeat(20)), "ERR");
        // The right secret gives a new token and the authority, and replaces the old token.
        let reply = pair_over_tls(&dir, &authority, &secret);
        let mut lines = reply.lines();
        let token = lines.next().unwrap().strip_prefix("PAIRED ").unwrap_or_else(|| panic!("{reply}"));
        assert!(valid_token(token.as_bytes()));
        assert_ne!(token, old_token);
        assert_eq!(read_trimmed(&dir.join(TOKEN_FILE)), token);
        assert_eq!(lines.next(), Some(authority_line.as_str()));
        // A code works once.
        assert_eq!(pair_over_tls(&dir, &authority, &secret), "ERR");

        // An expired code is refused, and five wrong secrets cancel a code.
        let (code, _) = create_pairing(&dir, "g1").unwrap();
        let secret = code.split(';').nth(3).unwrap().to_string();
        PAIRING.lock().unwrap().as_mut().unwrap().expires = unix_now() - 1;
        assert_eq!(pair_over_tls(&dir, &authority, &secret), "ERR");
        let (code, _) = create_pairing(&dir, "g1").unwrap();
        let secret = code.split(';').nth(3).unwrap().to_string();
        for _ in 0..PAIRING_MAX_FAILURES {
            assert_eq!(pair_over_tls(&dir, &authority, &"1".repeat(32)), "ERR");
        }
        assert_eq!(pair_over_tls(&dir, &authority, &secret), "ERR");

        // A gateway name that makes the code longer than the limit is refused.
        fs::write(dir.join(HOST_FILE), format!("{}.example.org", "a".repeat(60))).unwrap();
        assert!(create_pairing(&dir, "g1").unwrap_err().contains("too long"));
        fs::remove_dir_all(&dir).ok();
    }

    /// A gateway that trusts only `authority` sends a pairing request.
    fn pair_over_tls(dir: &Path, authority: &str, secret: &str) -> String {
        hello_over_tls(dir, authority, &format!("MAARSE-PAIR/1 {secret}"))
    }

    #[test]
    fn gateway_is_told_why_it_is_refused() {
        let dir = std::env::temp_dir().join(format!("maarse-refuse-test-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join(HOST_FILE), "backbone.example.org").unwrap();
        let token = create_token(&dir).unwrap();
        ensure_certificates(&dir, "backbone.example.org").unwrap();
        let authority = fs::read_to_string(dir.join(AUTHORITY_CERT_FILE)).unwrap();
        // A token the server does not know.
        let unknown = "MAARSE-KISS/1 not-a-token-the-server-knows-at-all-1234";
        assert_eq!(hello_over_tls(&dir, &authority, unknown), "ERR token");
        // The right token, but no radio worker has connected to the server.
        assert_eq!(hello_over_tls(&dir, &authority, &format!("MAARSE-KISS/1 {token}")), "ERR worker");
        fs::remove_dir_all(&dir).ok();
    }

    /// Connects as a gateway that trusts only `authority`, sends `hello` as its
    /// first line and returns what the server answers.
    fn hello_over_tls(dir: &Path, authority: &str, hello: &str) -> String {
        let config = gateway_credentials(dir).unwrap();
        let mut roots = RootCertStore::empty();
        for certificate in CertificateDer::pem_slice_iter(authority.as_bytes()) {
            roots.add(certificate.unwrap()).unwrap();
        }
        let client = ClientConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
            .with_safe_default_protocol_versions()
            .unwrap()
            .with_root_certificates(roots)
            .with_no_client_auth();
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let data = dir.to_path_buf();
        let gateway = std::thread::spawn(move || {
            let (socket, _) = listener.accept().unwrap();
            let _ = serve(socket, config, &data);
        });
        let reply = {
            let socket = TcpStream::connect(address).unwrap();
            let name = ServerName::try_from("backbone.example.org").unwrap();
            let connection = ClientConnection::new(Arc::new(client), name).unwrap();
            let mut stream = StreamOwned::new(connection, socket);
            stream.write_all(format!("{hello}\n").as_bytes()).unwrap();
            let mut reply = String::new();
            let _ = stream.read_to_string(&mut reply);
            reply
        };
        gateway.join().unwrap();
        reply.trim().to_string()
    }

    fn gateway_credentials_for_test(dir: &Path) -> (Arc<ServerConfig>, ()) {
        gateway_credentials_with(dir, "backbone.example.org")
    }

    fn gateway_credentials_with(dir: &Path, host: &str) -> (Arc<ServerConfig>, ()) {
        fs::write(dir.join(HOST_FILE), host).unwrap();
        create_token(dir).unwrap();
        (gateway_credentials(dir).unwrap(), ())
    }

    fn handshake(server: Arc<ServerConfig>, authority: &[u8], name: &str) -> Result<(), String> {
        let mut roots = RootCertStore::empty();
        for certificate in CertificateDer::pem_slice_iter(authority) {
            roots.add(certificate.map_err(|e| e.to_string())?).map_err(|e| e.to_string())?;
        }
        let client = ClientConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
            .with_safe_default_protocol_versions()
            .map_err(|e| e.to_string())?
            .with_root_certificates(roots)
            .with_no_client_auth();
        let listener = TcpListener::bind("127.0.0.1:0").map_err(|e| e.to_string())?;
        let address = listener.local_addr().map_err(|e| e.to_string())?;
        let gateway = std::thread::spawn(move || -> Result<(), String> {
            let (mut socket, _) = listener.accept().map_err(|e| e.to_string())?;
            let mut connection = ServerConnection::new(server).map_err(|e| e.to_string())?;
            while connection.is_handshaking() {
                connection.complete_io(&mut socket).map_err(|e| e.to_string())?;
            }
            Ok(())
        });
        // The client socket is dropped before joining, so a refused handshake
        // cannot leave the gateway thread waiting for more bytes.
        let client_result = {
            let mut socket = TcpStream::connect(address).map_err(|e| e.to_string())?;
            let server_name = ServerName::try_from(name.to_string()).map_err(|e| e.to_string())?;
            let mut connection = ClientConnection::new(Arc::new(client), server_name).map_err(|e| e.to_string())?;
            (|| -> Result<(), String> {
                while connection.is_handshaking() {
                    connection.complete_io(&mut socket).map_err(|e| e.to_string())?;
                }
                Ok(())
            })()
        };
        let _ = gateway.join();
        client_result
    }
}
