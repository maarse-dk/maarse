//! Firmware update of a hybrid gateway over its backbone tunnel (TCP), from the dashboard.
//! See docs/guides/hybrid-gateway-management.md ("Firmware update").
//!
//! Same security and flow as the normal Må:rse firmware update (fwupdate.rs):
//!  * the source is the newest signed GitHub release (`maarse-<board>-ota.manifest` and `.bin`) or a pair
//!    uploaded by the administrator;
//!  * THIS server verifies the Ed25519 signature (`maarse_crypto::ota`), the board and the version before it
//!    sends a single byte; the radio verifies everything again, refuses older or equal versions and wrong boards;
//!  * the image goes to the spare slot, the radio restarts into it ON TEST and goes back by itself unless the
//!    server keeps it within the test window; the administrator can keep or go back at any time.
//! The radio worker (tools/meshcore-host, OtaSender.h) does the transfer over the KISS link; this module
//! prepares the files, asks the worker through the request files of gateway_manage.rs and watches the
//! status file `gateway-<id>-ota.json` the worker writes.
use maarse_crypto::ota::{self, Manifest};
use serde_json::{json, Value};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use crate::gateway_manage::{audit, fail, hybrid_file, lock, read_json, rpc, supported, Answer, Caller};
use crate::meshcore_gateway as gateway;

// The hybrid image is about 1.6 MB.

/// Largest firmware image `save_image` accepts.
pub const MAX_UPLOAD: usize = 4 * 1024 * 1024;
/// How long the radio tests the new firmware before it goes back by itself (its own timer; the build default).
const TEST_SECS: u64 = 15 * 60;
/// The new firmware must report on the tunnel with the expected version for this long before it is kept.
#[cfg(not(test))]
const VALIDATE_SECS: u64 = 120;
#[cfg(test)]
const VALIDATE_SECS: u64 = 2;
/// A whole update, from start to a final answer, takes at most this long.
#[cfg(not(test))]
const JOB_LIMIT: Duration = Duration::from_secs(40 * 60);
#[cfg(test)]
const JOB_LIMIT: Duration = Duration::from_secs(20);
/// The worker must pick up the job within this time.
#[cfg(not(test))]
const WORKER_PICKUP: Duration = Duration::from_secs(20);
#[cfg(test)]
const WORKER_PICKUP: Duration = Duration::from_secs(3);
/// Age in seconds up to which a status file still counts as current.
const STATUS_FRESH: u64 = 30;
/// The worker's status file is older than this while an update runs: the worker is gone.
const STALE_SECS: u64 = 45;
/// The boards a hybrid gateway can be; manifests for other boards are refused.
const HYBRID_BOARDS: [u16; 2] = [ota::board::HELTEC_V4_HYBRID, ota::board::HELTEC_V4_HYBRID_TFT];

/// The failure codes taken over from the radio worker; any other code from it is replaced.
pub const CODES: [&str; 16] = [
    "not_admin", "no_gateway", "not_supported", "wrong_board", "older", "same", "bad_signature", "no_file", "busy", "link_lost",
    "refused", "rejected_by_radio", "went_back", "stopped", "too_large", "bad_request",
];

/// The one firmware update this server is running.
struct Job {
    gateway: String,
    id: String,
    source: String,
    from: u32,
    to: u32,
    board: u16,
    started: u64,
    ip: String,
    began: Instant,
    keep_sent: bool,
}

/// The running update; `None` when there is none.
static JOB: Mutex<Option<Job>> = Mutex::new(None);
/// Numbers the jobs, so an old status file can never pass for the current job.
static JOB_NUMBER: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);
/// Writing and pruning firmware files (check and upload) happens one at a time.
static FILES: Mutex<()> = Mutex::new(());
/// Images kept per source folder; older ones are removed.
const KEPT_IMAGES: usize = 4;
/// The last finished update per gateway, shown until the next one starts.
static LAST: Mutex<Vec<(String, Value)>> = Mutex::new(Vec::new());
#[cfg(test)]
static TEST_KEY: Mutex<Option<[u8; 32]>> = Mutex::new(None);

/// The key manifests are checked against (tests can set their own).
fn release_key() -> Option<[u8; 32]> {
    #[cfg(test)]
    if let Some(key) = *lock(&TEST_KEY) {
        return Some(key);
    }
    crate::fwupdate::release_key()
}

/// The HTTP status of a failure code.
fn status_of(code: &str) -> u16 {
    match code {
        "not_admin" => 403,
        "no_gateway" => 503,
        "not_supported" => 501,
        "wrong_board" | "older" | "same" | "busy" => 409,
        "bad_signature" | "bad_request" => 400,
        "no_file" => 404,
        "too_large" => 413,
        "link_lost" | "refused" | "rejected_by_radio" => 502,
        _ => 400,
    }
}

/// A failed answer: `{error, code}` with the status of the code.
fn failure(code: &str, message: &str) -> Answer {
    (status_of(code), json!({"error": message, "code": code}))
}

/// A firmware version number as `a.b.c`.
fn ver(v: u32) -> String {
    let (a, b, c) = ota::version_parts(v);
    format!("{a}.{b}.{c}")
}

/// The firmware folder of a source: `local` (uploads), anything else is `github`.
fn dir(data: &Path, source: &str) -> PathBuf {
    data.join("firmware").join("hybrid").join(if source == "local" { "local" } else { "github" })
}

/// The radio worker's status file of an update for this gateway.
fn ota_file(data: &Path, id: &str) -> PathBuf {
    gateway::nodes_folder(data).join(format!("gateway-{id}-ota.json"))
}

/// Whether the board is one of `HYBRID_BOARDS`.
fn is_hybrid_board(board: u16) -> bool {
    HYBRID_BOARDS.contains(&board)
}

// ---------- what the gateway runs ----------

/// What the gateway runs right now, as far as the server knows.
struct Running {
    version: Option<u32>,
    board: Option<u16>,
    pending: bool,
    fresh: bool,
    link_up: bool,
}

/// The gateway's firmware version and board, and whether it is testing new firmware, from the status files and the tunnel.
/// A "testing" report older than the last finished update is ignored.
fn running(data: &Path, id: &str) -> Running {
    let file = read_json(&hybrid_file(data, id));
    let now = gateway::unix_now();
    let status = file.as_ref().map(|f| f["status"].clone()).unwrap_or(Value::Null);
    let at = file.as_ref().and_then(|f| f["statusAt"].as_u64()).unwrap_or(0);
    // The worker's own view counts only while it is recent: the file stays on disk after an update.
    let worker = read_json(&ota_file(data, id)).filter(|w| w["updated"].as_u64().is_some_and(|u| now.saturating_sub(u) <= STATUS_FRESH));
    // The update version is `ota.version_u32`; `status.firmware` is the MeshCore repeater's own version, not ours.
    let version = status["ota"]["version_u32"]
        .as_u64()
        .or_else(|| worker.as_ref().and_then(|w| w["running"].as_u64()))
        .filter(|v| *v > 0 && *v <= u32::MAX as u64)
        .map(|v| v as u32);
    let board = status["ota"]["board_id"]
        .as_u64()
        .or_else(|| worker.as_ref().and_then(|w| w["board"].as_u64()))
        .and_then(|b| u16::try_from(b).ok())
        .filter(|b| *b != 0);
    let pending = status["ota"]["pending_verify"].as_bool().or_else(|| worker.as_ref().and_then(|w| w["pending"].as_bool())).unwrap_or(false);
    // The status is only sent every few seconds: a report from before the update ended must not keep the test alive.
    let settled = lock(&LAST).iter().any(|(g, l)| g == id && matches!(l["result"].as_str(), Some("kept" | "went_back")) && l["at"].as_u64() >= Some(at));
    let pending = pending && !settled;
    Running {
        version,
        board,
        pending,
        fresh: at != 0 && now.saturating_sub(at) <= STATUS_FRESH,
        link_up: file.as_ref().and_then(|f| f["linkUp"].as_bool()).unwrap_or(false) && gateway::link_state(id).0,
    }
}

// ---------- the files ----------

/// A signed manifest on disk, with its image if that file is complete.
struct Found {
    manifest: Manifest,
    source: &'static str,
    image: Option<PathBuf>,
}

/// Checks one manifest file: structure, and the signature against the release key. A server without a release key
/// cannot check anything and therefore refuses.
fn accept(bytes: &[u8]) -> Result<Manifest, (&'static str, String)> {
    let manifest = Manifest::parse(bytes).map_err(|e| ("bad_request", e.text().to_string()))?;
    if !is_hybrid_board(manifest.board) {
        return Err(("wrong_board", "This file is not for a hybrid gateway.".into()));
    }
    let Some(key) = release_key() else {
        return Err(("bad_signature", "This server has no release key, so it cannot check the signature.".into()));
    };
    manifest.verify_signature(&key).map_err(|_| ("bad_signature", "The manifest is not signed with the Må:rse release key.".to_string()))?;
    Ok(manifest)
}

/// The newest signed manifest per board in one source folder.
fn scan(data: &Path, source: &'static str) -> Vec<Found> {
    let folder = dir(data, source);
    let mut best: Vec<Found> = Vec::new();
    for entry in fs::read_dir(&folder).into_iter().flatten().flatten() {
        let path = entry.path();
        if path.extension().and_then(|e| e.to_str()) != Some("manifest") {
            continue;
        }
        let Ok(bytes) = fs::read(&path) else { continue };
        let Ok(manifest) = accept(&bytes) else { continue };
        if best.iter().any(|f| f.manifest.board == manifest.board && f.manifest.version >= manifest.version) {
            continue;
        }
        best.retain(|f| f.manifest.board != manifest.board);
        let image = folder.join(format!("{}.bin", crate::fwupdate::hex(&manifest.sha256)));
        let image = image_ok(&image, &manifest).then_some(image);
        best.push(Found { manifest, source, image });
    }
    best
}

/// Why a manifest file in this source folder is not usable (a planted file with a bad signature), if there is one.
fn rejected_file(data: &Path, source: &str) -> Option<&'static str> {
    for entry in fs::read_dir(dir(data, source)).into_iter().flatten().flatten() {
        if entry.path().extension().and_then(|e| e.to_str()) == Some("manifest") {
            if let Ok(bytes) = fs::read(entry.path()) {
                if let Err((code, _)) = accept(&bytes) {
                    return Some(code);
                }
            }
        }
    }
    None
}

/// Whether the file has the manifest's size and SHA-256.
fn image_ok(path: &Path, manifest: &Manifest) -> bool {
    fs::read(path).is_ok_and(|bytes| bytes.len() == manifest.size as usize && ota::sha256(&bytes) == manifest.sha256)
}

/// How the manifest compares with what runs: `newer`, `same`, `older`, `wrong_board` or `unknown`.
fn verdict(manifest: &Manifest, running: &Running) -> &'static str {
    match (running.board, running.version) {
        (Some(board), _) if board != manifest.board => "wrong_board",
        (None, _) => "unknown",
        (_, Some(v)) if manifest.version > v => "newer",
        (_, Some(v)) if manifest.version == v => "same",
        (_, Some(_)) => "older",
        _ => "unknown",
    }
}

/// One available firmware as the dashboard shows it.
fn describe(found: &Found, running: &Running) -> Value {
    json!({
        "source": found.source, "board": ota::board::name(found.manifest.board), "version": ver(found.manifest.version),
        "versionNumber": found.manifest.version, "size": found.manifest.size, "haveImage": found.image.is_some(),
        "verdict": verdict(&found.manifest, running),
    })
}

// ---------- GET ----------

/// The firmware page of one gateway: what it runs, the available files, the running job and the last result.
pub fn get(data: &Path, id: &str) -> Answer {
    let state = supported(data, id);
    let run = running(data, id);
    let mut available: Vec<Value> = Vec::new();
    for source in ["github", "local"] {
        for found in scan(data, source) {
            available.push(describe(&found, &run));
        }
    }
    let worker = read_json(&ota_file(data, id)).unwrap_or(Value::Null);
    let job = lock(&JOB).as_ref().filter(|j| j.gateway == id).map(|j| {
        json!({"id": j.id, "source": j.source, "from": ver(j.from), "to": ver(j.to), "started": j.started, "board": ota::board::name(j.board)})
    });
    let last = lock(&LAST).iter().find(|(g, _)| g == id).map(|(_, v)| v.clone());
    let busy_elsewhere = lock(&JOB).as_ref().is_some_and(|j| j.gateway != id);
    // Only what the worker says about the current job, never the file an earlier update left behind.
    let progress = match &job {
        Some(job) if worker["job"] == job["id"] => worker,
        _ => Value::Null,
    };
    (
        200,
        json!({
            "gateway": id,
            "supported": state,
            "running": {
                "version": run.version.map(ver), "board": run.board.map(ota::board::name), "pending": run.pending,
                "fresh": run.fresh, "linkUp": run.link_up,
            },
            "available": available,
            "job": job,
            "progress": progress,
            "last": last,
            "busyElsewhere": busy_elsewhere,
            "testSeconds": VALIDATE_SECS,
            "radioTestSeconds": TEST_SECS,
            "now": gateway::unix_now(),
            "checkedAt": read_json(&dir(data, "github").join("state.json")).and_then(|s| s["checkedAt"].as_u64()),
            "checkError": read_json(&dir(data, "github").join("state.json")).and_then(|s| s["error"].as_str().map(str::to_string)),
        }),
    )
}

// ---------- check (GitHub) and upload ----------

/// Checks a manifest (see `accept`) and writes it into the source folder, named by board and version.
fn save(data: &Path, source: &'static str, bytes: &[u8]) -> Result<Manifest, (&'static str, String)> {
    let manifest = accept(bytes)?;
    let folder = dir(data, source);
    fs::create_dir_all(&folder).map_err(|e| ("bad_request", e.to_string()))?;
    fs::write(folder.join(format!("{}-{:08x}.manifest", ota::board::name(manifest.board), manifest.version)), bytes).map_err(|e| ("bad_request", e.to_string()))?;
    Ok(manifest)
}

/// Writes an image into the source folder, named by its SHA-256, and prunes the older ones. Refuses more than `MAX_UPLOAD` bytes.
/// The content is not checked here; `scan` uses it only when a signed manifest matches it.
fn save_image(data: &Path, source: &'static str, bytes: &[u8]) -> Result<String, (&'static str, String)> {
    if bytes.len() > MAX_UPLOAD {
        return Err(("too_large", "The file is too large for a firmware image.".into()));
    }
    let sha = crate::fwupdate::hex(&ota::sha256(bytes));
    let folder = dir(data, source);
    fs::create_dir_all(&folder).map_err(|e| ("bad_request", e.to_string()))?;
    let part = folder.join(format!("{sha}.part"));
    fs::write(&part, bytes).map_err(|e| ("bad_request", e.to_string()))?;
    fs::rename(&part, folder.join(format!("{sha}.bin"))).map_err(|e| ("bad_request", e.to_string()))?;
    prune(&folder);
    Ok(sha)
}

/// Keeps the newest images of one folder, so uploads cannot fill the disk.
fn prune(folder: &Path) {
    let mut images: Vec<(std::time::SystemTime, PathBuf)> = fs::read_dir(folder)
        .into_iter()
        .flatten()
        .flatten()
        .filter(|e| e.path().extension().and_then(|x| x.to_str()) == Some("bin"))
        .filter_map(|e| Some((e.metadata().ok()?.modified().ok()?, e.path())))
        .collect();
    images.sort_by(|a, b| b.0.cmp(&a.0));
    for (_, path) in images.into_iter().skip(KEPT_IMAGES) {
        let _ = fs::remove_file(path);
    }
}

/// Remembers when GitHub was last asked and what went wrong (`state.json`).
fn write_state(data: &Path, error: &str) {
    let folder = dir(data, "github");
    let _ = fs::create_dir_all(&folder);
    let _ = fs::write(folder.join("state.json"), json!({"checkedAt": gateway::unix_now(), "error": error}).to_string());
}

/// The release URL for tests can be moved to a local folder with a `file:` base (see `check`).
fn release_base() -> String {
    std::env::var("MAARSE_FIRMWARE_BASE").unwrap_or_else(|_| crate::fwupdate::LATEST_URL.to_string())
}

/// Downloads the latest hybrid manifests from the release, and the images missing for this gateway, and
/// returns the firmware page. Holds `FILES` while downloading, so another check or upload waits. A download
/// error is remembered in `state.json` only when no manifest could be saved.
pub fn check(data: &Path, id: &str, caller: &Caller) -> Answer {
    let files = lock(&FILES);
    let mut found = 0;
    let mut last_error = String::new();
    for board in HYBRID_BOARDS {
        let name = ota::board::name(board);
        match crate::fwupdate::curl(&format!("{}maarse-{name}-ota.manifest", release_base()), "30") {
            Ok(bytes) => match save(data, "github", &bytes) {
                Ok(_) => found += 1,
                Err((_, text)) => last_error = text,
            },
            Err(text) => last_error = text,
        }
    }
    // The images behind the manifests that fit this gateway (all hybrid boards when it has not said which it is).
    let board = running(data, id).board;
    for found_one in scan(data, "github") {
        if found_one.image.is_some() || board.is_some_and(|b| b != found_one.manifest.board) {
            continue;
        }
        let name = ota::board::name(found_one.manifest.board);
        match crate::fwupdate::curl(&format!("{}maarse-{name}-ota.bin", release_base()), "300") {
            Ok(bytes) if bytes.len() == found_one.manifest.size as usize && ota::sha256(&bytes) == found_one.manifest.sha256 => {
                let _ = save_image(data, "github", &bytes);
            }
            Ok(_) => last_error = "The download does not match its signed manifest (a newer release may have come out; check again).".into(),
            Err(text) => last_error = text,
        }
    }
    let result = if found == 0 { "nothing found" } else { "ok" };
    write_state(data, if found == 0 { if last_error.is_empty() { "Nothing found on GitHub." } else { &last_error } } else { "" });
    audit(data, id, caller, "firmware", "check", result);
    drop(files);
    get(data, id)
}

/// One uploaded file: a 112-byte manifest ("MOTA") or an image (`?name=x.bin`).
pub fn upload(data: &Path, id: &str, query: &str, bytes: &[u8], caller: &Caller) -> Answer {
    if gateway::ensure_gateway(data, id).is_err() {
        return fail(404, "This gateway does not exist.");
    }
    let name = query.split('&').find_map(|kv| kv.strip_prefix("name=")).unwrap_or("");
    let files = lock(&FILES);
    let saved = if bytes.len() == ota::MANIFEST_LEN && bytes.starts_with(b"MOTA") {
        save(data, "local", bytes).map(|m| format!("manifest {} {}", ota::board::name(m.board), ver(m.version)))
    } else if bytes.is_empty() {
        Err(("bad_request", "The file is empty.".to_string()))
    } else if name.ends_with(".bin") || bytes.first() == Some(&0xE9) {
        save_image(data, "local", bytes).map(|sha| format!("image {}", &sha[..12]))
    } else {
        Err(("bad_request", "Upload the .manifest and the .bin file of a release.".to_string()))
    };
    drop(files);
    match saved {
        Ok(what) => {
            audit(data, id, caller, "firmware", &format!("upload {what}"), "ok");
            get(data, id)
        }
        Err((code, text)) => {
            audit(data, id, caller, "firmware", "upload", code);
            failure(code, &text)
        }
    }
}

// ---------- update ----------

/// The newest signed firmware of a source for one board.
fn pick(data: &Path, source: &str, board: u16) -> Option<Found> {
    let source: &'static str = if source == "local" { "local" } else { "github" };
    scan(data, source).into_iter().filter(|f| f.manifest.board == board).max_by_key(|f| f.manifest.version)
}

/// Starts an update of the gateway: checks its state and the signed file (board and newer version), asks the
/// radio worker and watches the job on a thread. Only one update runs at a time on the server. The outcome is
/// written to the audit log, except for a bad source and a gateway that is a plain modem or has not answered.
pub fn update(data: &Path, id: &str, body: &Value, caller: &Caller) -> Answer {
    let source = body["source"].as_str().unwrap_or("github");
    if source != "github" && source != "local" {
        return failure("bad_request", "The source is github or local.");
    }
    let log = |text: &str, result: &str| audit(data, id, caller, "firmware", text, result);
    match supported(data, id) {
        "no" => return failure("not_supported", "This gateway is a plain radio modem. A firmware update needs the Må:rse repeater firmware."),
        "yes" => {}
        _ => return failure("no_gateway", "The gateway has not answered yet."),
    }
    let run = running(data, id);
    if !run.link_up || !run.fresh {
        log(&format!("update {source}"), "no_gateway");
        return failure("no_gateway", "The gateway is not connected.");
    }
    let (Some(board), Some(from)) = (run.board.filter(|b| is_hybrid_board(*b)), run.version) else {
        log(&format!("update {source}"), "not_supported");
        return failure("not_supported", "The gateway did not say which firmware and board it runs.");
    };
    if run.pending {
        log(&format!("update {source}"), "busy");
        return failure("busy", "The gateway is still testing a new firmware. Keep it or go back first.");
    }
    // One update at a time per server (and so per gateway).
    let mut slot = lock(&JOB);
    if slot.is_some() {
        log(&format!("update {source}"), "busy");
        return failure("busy", "An update is already running.");
    }
    // The newest file for this board. A file for another board is reported as wrong_board.
    let any = scan(data, if source == "local" { "local" } else { "github" });
    let Some(found) = pick(data, source, board) else {
        let code = if !any.is_empty() {
            "wrong_board"
        } else {
            rejected_file(data, source).unwrap_or("no_file")
        };
        log(&format!("update {source}"), code);
        return failure(code, match code {
            "wrong_board" => "The firmware is for a different board.",
            "bad_signature" => "The signature on that firmware is not valid, so nothing was sent.",
            _ => "There is no signed firmware for this gateway. Check for updates or upload a file.",
        });
    };
    // Signature and board were checked by `scan`; now the version.
    let code = match found.manifest.version.cmp(&from) {
        std::cmp::Ordering::Less => Some("older"),
        std::cmp::Ordering::Equal => Some("same"),
        _ => None,
    };
    if let Some(code) = code {
        log(&format!("update {source} {} -> {}", ver(from), ver(found.manifest.version)), code);
        return failure(code, if code == "older" { "That firmware is older than the one running." } else { "That firmware is already running." });
    }
    let Some(image) = found.image.clone() else {
        // A release image is downloaded in the background by `check`; here only a complete file can be sent.
        log(&format!("update {source}"), "no_file");
        return failure("no_file", "The firmware image is not on the server yet. Check for updates, then try again.");
    };
    let job_id = format!("j{:x}-{}", gateway::unix_now(), JOB_NUMBER.fetch_add(1, std::sync::atomic::Ordering::Relaxed));
    let manifest_file = dir(data, &found.source.to_string()).join(format!("{}-{:08x}.manifest", ota::board::name(board), found.manifest.version));
    // Full paths: the worker may run in another folder than the server.
    let full = |path: &Path| std::path::absolute(path).unwrap_or_else(|_| path.to_path_buf());
    let payload = format!("{job_id}\n{}\n{}\n{}\n{from}", full(&manifest_file).display(), full(&image).display(), found.manifest.version);
    let command = format!("update {source} {} -> {}", ver(from), ver(found.manifest.version));
    // Reserved before the worker is asked, so a second request sees `busy` at once.
    *slot = Some(Job {
        gateway: id.to_string(),
        id: job_id.clone(),
        source: source.to_string(),
        from,
        to: found.manifest.version,
        board,
        started: gateway::unix_now(),
        ip: caller.ip.to_string(),
        began: Instant::now(),
        keep_sent: false,
    });
    drop(slot);
    if let Err((_, body)) = rpc(data, id, "ota-start", "", &payload, Duration::from_secs(12)) {
        *lock(&JOB) = None;
        let code = body["reason"].as_str().filter(|c| CODES.contains(c)).unwrap_or("refused").to_string();
        let message = body["error"].as_str().unwrap_or("The gateway did not accept the update.").to_string();
        log(&command, &code);
        return failure(&code, &message);
    }
    lock(&LAST).retain(|(g, _)| g != id);
    log(&command, "started");
    let answer = get(data, id);
    let (data, id) = (data.to_path_buf(), id.to_string());
    std::thread::spawn(move || monitor(&data, &id, &job_id));
    answer
}


// ---------- watching the update ----------

/// Ends the job, if it is still the current one: audit line and last result.
fn finish(data: &Path, id: &str, job_id: &str, code: &str) {
    let job = {
        let mut slot = lock(&JOB);
        if slot.as_ref().is_none_or(|j| j.id != job_id) {
            return;
        }
        slot.take().unwrap()
    };
    let ok = code == "kept";
    let command = format!("update {} {} -> {}", job.source, ver(job.from), ver(job.to));
    let caller = Caller { ip: &job.ip };
    audit(data, id, &caller, "firmware", &command, code);
    let seconds = job.began.elapsed().as_secs();
    let mut last = lock(&LAST);
    last.retain(|(g, _)| g != id);
    last.push((id.to_string(), json!({"result": code, "ok": ok, "from": ver(job.from), "to": ver(job.to), "at": gateway::unix_now(), "seconds": seconds})));
}

/// Follows the worker's status file until the job ends. Sends `keep` once the new version has reported healthy for `VALIDATE_SECS`.
/// The job is failed as `link_lost` when the worker does not pick it up, goes silent, or `JOB_LIMIT` passes.
fn monitor(data: &Path, id: &str, job_id: &str) {
    let mut healthy_since: Option<Instant> = None;
    let mut last_keep: Option<Instant> = None;
    loop {
        std::thread::sleep(Duration::from_millis(if cfg!(test) { 100 } else { 1000 }));
        let (to, began) = match lock(&JOB).as_ref() {
            Some(job) if job.id == job_id => (job.to, job.began),
            _ => return,
        };
        let worker = read_json(&ota_file(data, id)).filter(|w| w["job"].as_str() == Some(job_id));
        let Some(worker) = worker else {
            if began.elapsed() > WORKER_PICKUP {
                finish(data, id, job_id, "link_lost");
                return;
            }
            continue;
        };
        // The worker writes this file about every second while an update runs; silence for this long means it is gone.
        let state = worker["state"].as_str().unwrap_or("");
        let active = ["offering", "sending", "installing", "restarting", "testing"].contains(&state);
        if active && gateway::unix_now().saturating_sub(worker["updated"].as_u64().unwrap_or(0)) > STALE_SECS {
            finish(data, id, job_id, "link_lost");
            return;
        }
        match state {
            "failed" => {
                let code = worker["code"].as_str().filter(|c| CODES.contains(c)).unwrap_or("rejected_by_radio").to_string();
                finish(data, id, job_id, &code);
                return;
            }
            "stopped" => return finish(data, id, job_id, "stopped"),
            "went_back" => return finish(data, id, job_id, "went_back"),
            "kept" => return finish(data, id, job_id, "kept"),
            "testing" => {
                let run = running(data, id);
                let healthy = run.fresh && run.link_up && run.version == Some(to);
                if !healthy {
                    healthy_since = None;
                } else {
                    let since = *healthy_since.get_or_insert_with(Instant::now);
                    let due = since.elapsed() >= Duration::from_secs(VALIDATE_SECS);
                    if due && last_keep.is_none_or(|t| t.elapsed() > Duration::from_secs(5)) {
                        last_keep = Some(Instant::now());
                        if let Some(job) = lock(&JOB).as_mut() {
                            job.keep_sent = true;
                        }
                        if rpc(data, id, "ota-keep", "", "", Duration::from_secs(8)).is_ok() {
                            audit(data, id, &Caller { ip: "server" }, "firmware", "keep (automatic: the new version reported healthy)", "ok");
                        }
                    }
                }
            }
            _ => {}
        }
        if began.elapsed() > JOB_LIMIT {
            let _ = rpc(data, id, "ota-stop", "", "", Duration::from_secs(5));
            return finish(data, id, job_id, "link_lost");
        }
    }
}

// ---------- keep, go back, stop ----------

/// The administrator's keep, go back or stop, passed on to the radio worker.
fn act(data: &Path, id: &str, op: &str, caller: &Caller) -> Answer {
    let run = running(data, id);
    let known = lock(&JOB).as_ref().is_some_and(|j| j.gateway == id);
    if op != "ota-stop" && !run.pending && !known {
        return failure("bad_request", "There is no firmware on test.");
    }
    if !known && op == "ota-stop" {
        return failure("bad_request", "No update is running.");
    }
    let text = match op {
        "ota-keep" => "keep",
        "ota-revert" => "go back",
        _ => "stop",
    };
    match rpc(data, id, op, "", "", Duration::from_secs(10)) {
        Ok(_) => {
            audit(data, id, caller, "firmware", text, "ok");
            get(data, id)
        }
        Err((status, body)) => {
            let code = body["reason"].as_str().filter(|c| CODES.contains(c)).unwrap_or(if status == 503 { "no_gateway" } else { "refused" }).to_string();
            audit(data, id, caller, "firmware", text, &code);
            failure(&code, body["error"].as_str().unwrap_or("The gateway did not accept that."))
        }
    }
}

/// `verb` is what follows `firmware` in the path ("" for the state itself).
pub fn dispatch(data: &Path, id: &str, method: &str, verb: &str, body: &Value, caller: &Caller) -> Answer {
    match (method, verb) {
        ("GET", "") => get(data, id),
        ("POST", "check") => check(data, id, caller),
        ("POST", "update") => update(data, id, body, caller),
        ("POST", "keep") => act(data, id, "ota-keep", caller),
        ("POST", "revert") => act(data, id, "ota-revert", caller),
        ("POST", "stop") => act(data, id, "ota-stop", caller),
        _ => fail(405, "Not allowed."),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::Arc;

    fn signing_key() -> ota::SigningKey {
        ota::SigningKey::from_bytes(&[7u8; 32])
    }
    fn other_key() -> ota::SigningKey {
        ota::SigningKey::from_bytes(&[9u8; 32])
    }
    /// The update slot is one per server, so the tests that start updates run one after the other.
    static SERIAL: Mutex<()> = Mutex::new(());
    fn serial() -> std::sync::MutexGuard<'static, ()> {
        SERIAL.lock().unwrap_or_else(|e| e.into_inner())
    }
    fn use_test_key() {
        *lock(&TEST_KEY) = Some(signing_key().verifying_key().to_bytes());
    }

    fn temp(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("maarse-gwfw-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(gateway::nodes_folder(&dir)).unwrap();
        for id in ["g2", "g3", "g4", "g5", "g6", "g7"] {
            fs::create_dir_all(dir.join("meshcore-gateways").join(id)).unwrap();
        }
        use_test_key();
        dir
    }

    fn caller() -> Caller<'static> {
        Caller { ip: "10.0.0.9" }
    }

    fn image(len: usize) -> Vec<u8> {
        (0..len).map(|i| (i * 7) as u8).collect()
    }

    /// The status file the worker keeps: a hybrid gateway running `firmware`, fresh now.
    fn write_hybrid(data: &Path, id: &str, firmware: &str, board: u16) {
        let doc = json!({"updated": gateway::unix_now(), "hybrid": "yes", "linkUp": true, "statusAt": gateway::unix_now(),
                         "status": {"firmware": "v1.19.0", "board": "Heltec V4 OLED",
                                    "ota": {"pending_verify": false, "version_u32": ota::parse_version(firmware).unwrap(), "board_id": board}}});
        fs::write(hybrid_file(data, id), doc.to_string()).unwrap();
    }

    /// Signs and stores a release pair in the `github` or `local` folder.
    fn put_release(data: &Path, source: &'static str, board: u16, version: &str, size: usize, with_image: bool) -> Manifest {
        put_release_with(data, source, &signing_key(), board, version, size, with_image)
    }
    fn put_release_with(data: &Path, source: &'static str, key: &ota::SigningKey, board: u16, version: &str, size: usize, with_image: bool) -> Manifest {
        let img = image(size);
        let manifest = Manifest::sign(key, board, ota::parse_version(version).unwrap(), &img);
        let folder = dir(data, source);
        fs::create_dir_all(&folder).unwrap();
        fs::write(folder.join(format!("{}-{:08x}.manifest", ota::board::name(board), manifest.version)), manifest.to_bytes()).unwrap();
        if with_image {
            fs::write(folder.join(format!("{}.bin", crate::fwupdate::hex(&manifest.sha256))), &img).unwrap();
        }
        manifest
    }

    fn setup(name: &str, id: &str, firmware: &str) -> PathBuf {
        let data = temp(name);
        write_hybrid(&data, id, firmware, ota::board::HELTEC_V4_HYBRID);
        gateway::test_mark_worker(id, true);
        data
    }

    /// A radio worker that plays an update: `script` lists the states it reports, one per 150 ms.
    fn fake_worker(data: &Path, id: &str, script: Vec<(&'static str, &'static str)>, firmware_after: Option<&'static str>) -> Arc<AtomicBool> {
        let stop = Arc::new(AtomicBool::new(false));
        let flag = stop.clone();
        let folder = data.to_path_buf();
        let id = id.to_string();
        std::thread::spawn(move || {
            let rpc = crate::gateway_manage::rpc_folder(&folder, &id);
            fs::create_dir_all(&rpc).unwrap();
            let mut job = String::new();
            let mut step = 0usize;
            let mut kept = false;
            let mut to = 0u32;
            while !flag.load(Ordering::Relaxed) {
                for entry in fs::read_dir(&rpc).unwrap().flatten() {
                    let name = entry.file_name().to_string_lossy().into_owned();
                    let Some(stem) = name.strip_prefix("req-").and_then(|n| n.strip_suffix(".txt")) else { continue };
                    let text = fs::read_to_string(entry.path()).unwrap_or_default();
                    let _ = fs::remove_file(entry.path());
                    let mut lines = text.splitn(3, '\n');
                    let op = lines.next().unwrap_or("");
                    let payload: Vec<&str> = lines.nth(1).unwrap_or("").lines().collect();
                    let reply = match op {
                        "ota-start" => {
                            job = payload[0].to_string();
                            to = payload[3].parse().unwrap();
                            step = 0;
                            kept = false;
                            json!({"ok": true})
                        }
                        "ota-keep" => {
                            kept = true;
                            json!({"ok": true})
                        }
                        "ota-revert" | "ota-stop" => json!({"ok": true}),
                        _ => json!({"ok": true}),
                    };
                    let _ = fs::write(rpc.join(format!("rep-{stem}.json")), reply.to_string());
                }
                if !job.is_empty() {
                    let (state, code) = if kept { ("kept", "") } else { script[step.min(script.len() - 1)] };
                    let testing = state == "testing" || state == "kept";
                    let doc = json!({"updated": gateway::unix_now(), "job": job, "state": state, "code": code, "sent": 100, "total": 200, "rate": 50,
                                     "running": if testing { to } else { 0 }, "pending": state == "testing"});
                    let _ = fs::write(gateway::nodes_folder(&folder).join(format!("gateway-{id}-ota.json")), doc.to_string());
                    if testing {
                        if let Some(text) = firmware_after {
                            write_hybrid(&folder, &id, text, ota::board::HELTEC_V4_HYBRID);
                        }
                    }
                    step += 1;
                }
                std::thread::sleep(Duration::from_millis(150));
            }
        });
        stop
    }

    fn wait_until(what: &str, mut condition: impl FnMut() -> bool) {
        for _ in 0..200 {
            if condition() {
                return;
            }
            std::thread::sleep(Duration::from_millis(100));
        }
        panic!("timeout waiting for {what}");
    }

    fn audit_text(data: &Path) -> String {
        fs::read_to_string(gateway::nodes_folder(data).join("gateway-audit.log")).unwrap_or_default()
    }

    #[test]
    fn available_files_get_a_verdict_and_unsigned_files_are_not_listed() {
        let data = setup("verdicts", "g2", "0.3.0");
        put_release(&data, "github", ota::board::HELTEC_V4_HYBRID, "0.4.0", 3000, true);
        put_release(&data, "local", ota::board::HELTEC_V4_HYBRID, "0.3.0", 3000, true);
        put_release(&data, "local", ota::board::HELTEC_V4_HYBRID_TFT, "0.5.0", 3000, true);
        put_release_with(&data, "local", &other_key(), ota::board::HELTEC_V4_HYBRID, "0.9.0", 3000, true);
        let (status, answer) = get(&data, "g2");
        assert_eq!(status, 200);
        let list = answer["available"].as_array().unwrap();
        let verdict = |source: &str, board: &str| list.iter().find(|e| e["source"] == source && e["board"] == board).map(|e| e["verdict"].as_str().unwrap().to_string());
        assert_eq!(verdict("github", "heltec-v4-hybrid").as_deref(), Some("newer"));
        assert_eq!(verdict("local", "heltec-v4-hybrid").as_deref(), Some("same"));
        assert_eq!(verdict("local", "heltec-v4-hybrid-tft").as_deref(), Some("wrong_board"));
        assert_eq!(list.len(), 3, "the file signed by another key is not offered: {list:?}");
        assert_eq!(answer["running"]["version"], "0.3.0");
        assert_eq!(answer["running"]["board"], "heltec-v4-hybrid");
    }

    #[test]
    fn refusals_happen_before_a_single_byte_is_sent() {
        let _one = serial();
        let data = setup("refusals", "g3", "0.3.5");
        // The worker must never be asked: a worker that fails the test if it sees a request.
        let asked = Arc::new(AtomicBool::new(false));
        let watch = asked.clone();
        let folder = crate::gateway_manage::rpc_folder(&data, "g3");
        fs::create_dir_all(&folder).unwrap();
        let stop = Arc::new(AtomicBool::new(false));
        let flag = stop.clone();
        std::thread::spawn(move || {
            while !flag.load(Ordering::Relaxed) {
                if fs::read_dir(&folder).map(|d| d.flatten().any(|e| e.file_name().to_string_lossy().starts_with("req-"))).unwrap_or(false) {
                    watch.store(true, Ordering::Relaxed);
                }
                std::thread::sleep(Duration::from_millis(10));
            }
        });
        let ask = |source: &str| update(&data, "g3", &json!({"source": source}), &caller());
        let code = |answer: Answer| answer.1["code"].as_str().unwrap_or("").to_string();
        assert_eq!(code(ask("github")), "no_file", "nothing there yet");
        put_release(&data, "github", ota::board::HELTEC_V4_HYBRID, "0.3.0", 3000, true);
        assert_eq!(code(ask("github")), "older", "0.3.0 is older than 0.3.5");
        put_release(&data, "github", ota::board::HELTEC_V4_HYBRID, "0.3.5", 3000, true);
        assert_eq!(code(ask("github")), "same");
        put_release(&data, "local", ota::board::HELTEC_V4_HYBRID_TFT, "0.4.0", 3000, true);
        assert_eq!(code(ask("local")), "wrong_board");
        put_release(&data, "github", ota::board::HELTEC_V4_HYBRID, "0.4.0", 3100, false);
        assert_eq!(code(ask("github")), "no_file", "no image on disk yet");
        // A planted manifest signed by someone else.
        put_release_with(&data, "local", &other_key(), ota::board::HELTEC_V4_HYBRID, "0.6.0", 3000, true);
        let local_only_bad = dir(&data, "local");
        let _ = fs::remove_file(local_only_bad.join("heltec-v4-hybrid-tft-00000400.manifest"));
        assert_eq!(code(ask("local")), "bad_signature");
        assert_eq!(code(ask("nonsense")), "bad_request");
        // A gateway that is not connected, and a plain radio modem.
        gateway::test_mark_worker("g3", false);
        assert_eq!(code(ask("github")), "no_gateway");
        gateway::test_mark_worker("g3", true);
        fs::write(hybrid_file(&data, "g3"), json!({"hybrid": "no"}).to_string()).unwrap();
        assert_eq!(code(ask("github")), "not_supported");
        stop.store(true, Ordering::Relaxed);
        assert!(!asked.load(Ordering::Relaxed), "the worker was asked although the update was refused");
        let log = audit_text(&data);
        for wanted in ["\"no_file\"", "\"older\"", "\"same\"", "\"wrong_board\"", "\"bad_signature\"", "\"no_gateway\""] {
            assert!(log.contains(wanted), "audit lacks {wanted}: {log}");
        }
    }

    #[test]
    fn an_update_runs_to_kept_and_only_one_runs_at_a_time() {
        let _one = serial();
        let data = setup("run", "g4", "0.3.0");
        write_hybrid(&data, "g5", "0.3.0", ota::board::HELTEC_V4_HYBRID);
        gateway::test_mark_worker("g5", true);
        put_release(&data, "github", ota::board::HELTEC_V4_HYBRID, "0.4.0", 3000, true);
        let worker = fake_worker(&data, "g4", vec![("offering", ""), ("sending", ""), ("installing", ""), ("restarting", ""), ("testing", "")], Some("0.4.0"));
        let (status, answer) = update(&data, "g4", &json!({"source": "github"}), &caller());
        assert_eq!(status, 200, "{answer}");
        assert!(answer["job"]["to"] == "0.4.0" && answer["job"]["from"] == "0.3.0");
        // One at a time: the same gateway, and another one at the same moment.
        assert_eq!(update(&data, "g4", &json!({"source": "github"}), &caller()).1["code"], "busy");
        let other = fake_worker(&data, "g5", vec![("offering", "")], None);
        assert_eq!(update(&data, "g5", &json!({"source": "github"}), &caller()).1["code"], "busy");
        other.store(true, Ordering::Relaxed);
        // The new version reports healthy on the tunnel for the validation time: the server keeps it.
        wait_until("the update to be kept", || get(&data, "g4").1["last"]["result"] == "kept");
        let (_, final_answer) = get(&data, "g4");
        assert_eq!(final_answer["last"]["ok"], true);
        assert!(final_answer["job"].is_null());
        worker.store(true, Ordering::Relaxed);
        let log = audit_text(&data);
        assert!(log.contains("update github 0.3.0 -> 0.4.0") && log.contains("\"started\"") && log.contains("\"kept\""), "{log}");
        assert!(log.contains("keep (automatic"), "{log}");
        assert!(log.contains("\"ip\":\"10.0.0.9\"") && log.contains("\"gateway\":\"g4\"") && log.contains("\"who\":\"admin\""), "{log}");
    }

    #[test]
    fn a_new_version_that_does_not_report_is_not_kept_and_the_radio_goes_back() {
        let _one = serial();
        let data = setup("noreport", "g6", "0.3.0");
        put_release(&data, "github", ota::board::HELTEC_V4_HYBRID, "0.4.0", 3000, true);
        // The worker reports testing but the gateway never shows the new version: nothing is kept; then the radio is back.
        let worker = fake_worker(&data, "g6", vec![("sending", ""), ("testing", ""), ("testing", ""), ("testing", ""), ("went_back", "")], None);
        assert_eq!(update(&data, "g6", &json!({"source": "github"}), &caller()).0, 200);
        wait_until("went back", || get(&data, "g6").1["last"]["result"] == "went_back");
        worker.store(true, Ordering::Relaxed);
        let log = audit_text(&data);
        assert!(!log.contains("keep (automatic"), "{log}");
        assert!(log.contains("\"went_back\""));
    }

    #[test]
    fn radio_failures_are_reported_in_plain_codes() {
        let _one = serial();
        let data = setup("failures", "g7", "0.3.0");
        put_release(&data, "github", ota::board::HELTEC_V4_HYBRID, "0.4.0", 3000, true);
        let worker = fake_worker(&data, "g7", vec![("sending", ""), ("failed", "rejected_by_radio")], None);
        assert_eq!(update(&data, "g7", &json!({"source": "github"}), &caller()).0, 200);
        wait_until("the failure", || get(&data, "g7").1["last"]["result"] == "rejected_by_radio");
        worker.store(true, Ordering::Relaxed);
        assert_eq!(get(&data, "g7").1["last"]["ok"], false);
    }

    #[test]
    fn uploads_are_checked_and_limited() {
        let data = setup("upload", "g2", "0.3.0");
        let img = image(5000);
        let good = Manifest::sign(&signing_key(), ota::board::HELTEC_V4_HYBRID, 0x000400, &img);
        let evil = Manifest::sign(&other_key(), ota::board::HELTEC_V4_HYBRID, 0x000500, &img);
        let (status, _) = upload(&data, "g2", "", &good.to_bytes(), &caller());
        assert_eq!(status, 200);
        let (status, answer) = upload(&data, "g2", "name=x.bin", &img, &caller());
        assert_eq!(status, 200, "{answer}");
        assert_eq!(answer["available"][0]["haveImage"], true);
        assert_eq!(answer["available"][0]["verdict"], "newer");
        let (status, answer) = upload(&data, "g2", "", &evil.to_bytes(), &caller());
        assert_eq!((status, answer["code"].as_str()), (400, Some("bad_signature")));
        let tft = Manifest::sign(&signing_key(), ota::board::HELTEC_V4, 0x000400, &img);
        assert_eq!(upload(&data, "g2", "", &tft.to_bytes(), &caller()).1["code"], "wrong_board", "a normal Må:rse board is not a hybrid image");
        let big = vec![0xE9u8; MAX_UPLOAD + 1];
        assert_eq!(upload(&data, "g2", "name=big.bin", &big, &caller()).1["code"], "too_large");
        assert_eq!(upload(&data, "g2", "", b"hello", &caller()).1["code"], "bad_request");
        assert_eq!(upload(&data, "g2", "", b"", &caller()).1["code"], "bad_request");
        // A server without a release key cannot check anything and takes nothing.
        *lock(&TEST_KEY) = None;
        if crate::fwupdate::release_key().is_none() {
            assert_eq!(upload(&data, "g2", "", &good.to_bytes(), &caller()).1["code"], "bad_signature");
        }
        use_test_key();
    }

    #[test]
    fn keep_and_go_back_need_a_test_in_progress() {
        let data = setup("keepnone", "g2", "0.3.0");
        assert_eq!(act(&data, "g2", "ota-keep", &caller()).1["code"], "bad_request");
        assert_eq!(act(&data, "g2", "ota-stop", &caller()).1["code"], "bad_request");
    }

    #[test]
    fn firmware_routes_are_routes_and_upload_is_recognised() {
        assert!(crate::gateway_manage::is_route("/api/meshcore/gateway/g1/firmware"));
        for part in ["check", "update", "keep", "revert", "stop", "upload"] {
            assert!(crate::gateway_manage::is_route(&format!("/api/meshcore/gateway/g1/firmware/{part}")), "{part}");
        }
        assert!(!crate::gateway_manage::is_route("/api/meshcore/gateway/g1/firmware/other"));
        assert_eq!(crate::gateway_manage::upload_route("/api/meshcore/gateway/g3/firmware/upload"), Some("g3"));
        assert_eq!(crate::gateway_manage::upload_route("/api/meshcore/gateway/g3/firmware/update"), None);
        for code in CODES {
            assert!(!status_of(code).to_string().is_empty());
        }
    }
}
