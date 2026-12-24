//! Managing a hybrid gateway (a Heltec running the Må:rse repeater firmware on the tunnel) from the
//! dashboard: its settings, live status and a command-line terminal. See docs/guides/hybrid-gateway-management.md.
//!
//! The radio worker of the gateway owns the radio link. The server talks to it through request and
//! reply files in `meshcore-nodes/gateway-<id>-rpc/` (the worker's own `ConfigRpc.h`), and reads the
//! status the worker keeps in `hybrid-<id>.json` and the schema it caches in `gateway-<id>-schema.json`.
//! Everything here is for the logged-in administrator; the web layer checks the login and the origin.
//! Signed commands from a hub reach the same routes through `hubs/exec.rs`.
use serde_json::{json, Value};
use std::collections::{BTreeMap, VecDeque};
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use crate::meshcore_gateway as gateway;

const POLL_STEP: Duration = Duration::from_millis(40);
const MAX_COMMAND: usize = 200;
const MAX_VALUE: usize = 300;
const MAX_KEYS: usize = 8;
/// At most this many terminal commands per gateway in a minute.
const TERMINAL_PER_MINUTE: usize = 30;
const AUDIT_FILE: &str = "gateway-audit.log";
const AUDIT_MAX: u64 = 4 * 1024 * 1024;
/// The status counts as live for this many seconds after the radio last answered.
const STATUS_FRESH: u64 = 30;
/// First words of terminal commands the server refuses, whatever the radio would say.
const DENIED_WORDS: [&str; 12] = ["erase", "format", "factory", "wipe", "nvs", "fs", "export", "import", "dump", "otaerase", "rm", "del"];
/// Parts of a key or argument that mean a secret.
const SECRET_PARTS: [&str; 7] = ["pass", "secret", "token", "psk", "prv", "private", "pwd"];

/// Settings that can only be changed on the gateway itself (the firmware refuses them over the tunnel too).
const LOCAL_ONLY: [&str; 5] = ["config.pin", "tunnel.pair", "ota.allow_remote", "server_may_set_radio", "prv.key"];

static COUNTER: AtomicU64 = AtomicU64::new(0);
static TERMINAL_TIMES: Mutex<BTreeMap<String, VecDeque<Instant>>> = Mutex::new(BTreeMap::new());
static TERMINAL_BUSY: Mutex<Vec<String>> = Mutex::new(Vec::new());
static AUDIT_LOCK: Mutex<()> = Mutex::new(());

/// Status code and JSON body of one reply.
pub(crate) type Answer = (u16, Value);

/// Locks the mutex, also when a panicking thread has poisoned it.
pub(crate) fn lock<T>(mutex: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|error| error.into_inner())
}

/// A reply that carries only an error message.
pub(crate) fn fail(status: u16, message: &str) -> Answer {
    (status, json!({"error": message}))
}

/// Who asked, for the audit log: the administrator's IP address, or `hub:<who>` for a command from a hub.
pub struct Caller<'a> {
    pub ip: &'a str,
}

const PARTS: [&str; 14] = [
    "schema", "config", "status", "terminal", "audit", "confirm", "revert", "firmware", "firmware/check", "firmware/upload", "firmware/update",
    "firmware/keep", "firmware/revert", "firmware/stop",
];

/// `/api/meshcore/gateway/<g1..g99>/<part>`
pub fn is_route(path: &str) -> bool {
    split(path).is_some()
}

/// The gateway id and the part of a management path; `None` unless the id is `g1` to `g99` (no leading zero) and
/// the part is in `PARTS`.
fn split(path: &str) -> Option<(&str, &str)> {
    let rest = path.strip_prefix("/api/meshcore/gateway/")?;
    let (id, part) = rest.split_once('/')?;
    let number = id.strip_prefix('g')?.parse::<u32>().ok()?;
    ((1..=99).contains(&number) && id == format!("g{number}") && PARTS.contains(&part)).then_some((id, part))
}

/// The gateway of `POST /api/meshcore/gateway/<id>/firmware/upload` (the body is a raw file, not JSON).
pub fn upload_route(path: &str) -> Option<&str> {
    split(path).filter(|(_, part)| *part == "firmware/upload").map(|(id, _)| id)
}

/// Whether the method changes something (the web layer then checks the origin and reads a body).
pub fn changes(method: &str) -> bool {
    method == "PUT" || method == "POST"
}

/// Answers one request. `body` is the parsed JSON body for PUT and POST.
pub fn handle(data: &Path, method: &str, path: &str, query: &str, body: &Value, caller: &Caller) -> Answer {
    let Some((id, part)) = split(path) else { return fail(404, "Unknown request.") };
    if gateway::ensure_gateway(data, id).is_err() {
        return fail(404, "This gateway does not exist.");
    }
    match (method, part) {
        ("GET", "status") => status(data, id),
        ("GET", "schema") => schema(data, id),
        ("GET", "config") => config_get(data, id, query),
        ("PUT", "config") => config_put(data, id, body, caller),
        ("POST", "terminal") => terminal(data, id, body, caller),
        ("GET", "audit") => audit_read(data, id, query),
        ("POST", "confirm") => confirm_or_revert(data, id, "confirm", caller),
        ("POST", "revert") => confirm_or_revert(data, id, "revert", caller),
        (_, part) if part == "firmware" || part.starts_with("firmware/") => {
            crate::gateway_firmware::dispatch(data, id, method, part.strip_prefix("firmware/").unwrap_or(""), body, caller)
        }
        _ => fail(405, "Not allowed."),
    }
}

// ---------- the worker's files ----------

/// The worker's status file of a gateway.
pub(crate) fn hybrid_file(data: &Path, id: &str) -> PathBuf {
    gateway::nodes_folder(data).join(format!("hybrid-{id}.json"))
}
/// Where the worker caches the settings schema of a gateway.
fn schema_file(data: &Path, id: &str) -> PathBuf {
    gateway::nodes_folder(data).join(format!("gateway-{id}-schema.json"))
}
/// The folder for request and reply files between the server and the worker of a gateway.
pub(crate) fn rpc_folder(data: &Path, id: &str) -> PathBuf {
    gateway::nodes_folder(data).join(format!("gateway-{id}-rpc"))
}

/// The file as JSON, or `None` if it cannot be read or parsed. Bytes that are not UTF-8 are replaced.
pub(crate) fn read_json(path: &Path) -> Option<Value> {
    let bytes = fs::read(path).ok()?;
    serde_json::from_str(&String::from_utf8_lossy(&bytes)).ok()
}

/// "yes", "no" or "unknown": is there hybrid firmware behind this gateway?
pub(crate) fn supported(data: &Path, id: &str) -> &'static str {
    match read_json(&hybrid_file(data, id)).and_then(|file| file["hybrid"].as_str().map(str::to_string)).as_deref() {
        Some("yes") => "yes",
        Some("no") => "no",
        _ => "unknown",
    }
}

const NOT_HYBRID: &str = "This gateway is a plain radio modem. Settings, status and terminal need the Må:rse repeater firmware.";

/// Sends one request to the worker and waits for the answer.
pub(crate) fn rpc(data: &Path, id: &str, op: &str, flags: &str, payload: &str, wait: Duration) -> Result<Value, Answer> {
    if supported(data, id) == "no" {
        return Err((501, json!({"error": NOT_HYBRID, "supported": false})));
    }
    if !gateway::link_state(id).0 {
        return Err(fail(503, "The gateway radio is not connected."));
    }
    let unreachable = |error: std::io::Error| fail(500, &format!("Could not reach the radio worker: {error}"));
    let folder = rpc_folder(data, id);
    fs::create_dir_all(&folder).map_err(unreachable)?;
    let name = format!(
        "{:x}{:x}{:x}",
        std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_nanos()).unwrap_or(0),
        std::process::id(),
        COUNTER.fetch_add(1, Ordering::Relaxed)
    );
    let request = folder.join(format!("req-{name}.txt"));
    let temporary = folder.join(format!("tmp-{name}"));
    fs::write(&temporary, format!("{op}\n{flags}\n{payload}")).map_err(unreachable)?;
    fs::rename(&temporary, &request).map_err(unreachable)?;
    let reply_path = folder.join(format!("rep-{name}.json"));
    let deadline = Instant::now() + wait;
    loop {
        if let Some(reply) = read_json(&reply_path) {
            let _ = fs::remove_file(&reply_path);
            return if reply["ok"].as_bool() == Some(true) {
                Ok(reply)
            } else {
                let message = reply["error"].as_str().unwrap_or("The gateway reported an error.");
                let status = if reply["code"].as_i64() == Some(6) {
                    403
                } else if reply["code"].as_i64() == Some(7) {
                    503
                } else if reply["notConnected"].as_bool() == Some(true) {
                    503
                } else if reply["unsupported"].as_bool() == Some(true) {
                    501
                } else if reply["timeout"].as_bool() == Some(true) {
                    504
                } else {
                    502
                };
                let mut body = json!({"error": message});
                if let Some(reason) = reply["reason"].as_str() {
                    body["reason"] = reason.into();
                }
                if status == 501 {
                    body["supported"] = false.into();
                    body["error"] = NOT_HYBRID.into();
                }
                Err((status, body))
            };
        }
        if Instant::now() >= deadline {
            let _ = fs::remove_file(&request);
            return Err(fail(504, "The radio worker did not answer. Is the worker the newest version?"));
        }
        std::thread::sleep(POLL_STEP);
    }
}

// ---------- status and schema ----------

/// The dashboard status of a gateway: what the worker last wrote, whether the worker and radio are connected, the
/// radio time numbers, and whether the status is at most `STATUS_FRESH` seconds old.
fn status(data: &Path, id: &str) -> Answer {
    let file = read_json(&hybrid_file(data, id));
    let now = gateway::unix_now();
    let (worker_up, radio_up) = gateway::link_state(id);
    let status_at = file.as_ref().and_then(|f| f["statusAt"].as_u64()).unwrap_or(0);
    let age = if status_at == 0 { Value::Null } else { now.saturating_sub(status_at).into() };
    let fresh = status_at != 0 && now.saturating_sub(status_at) <= STATUS_FRESH;
    let (trial, hybrid_status, error, link_up) = match &file {
        Some(f) => (f["trial"].clone(), f["status"].clone(), f["error"].clone(), f["linkUp"].as_bool().unwrap_or(false)),
        None => (Value::Null, Value::Null, Value::Null, false),
    };
    (
        200,
        json!({
            "gateway": id,
            "supported": supported(data, id),
            "workerUp": worker_up,
            "gatewayUp": radio_up,
            "linkUp": link_up && worker_up,
            "fresh": fresh,
            "ageSeconds": age,
            "status": hybrid_status,
            "trial": trial,
            "error": error,
            "now": now,
            "radio": gateway::radio_status(data, id),
        }),
    )
}

/// The settings schema from the radio, or the cached one (marked `cached`) when the request fails for any other
/// reason than missing hybrid firmware.
fn schema(data: &Path, id: &str) -> Answer {
    match rpc(data, id, "schema", "", "", Duration::from_secs(16)) {
        Ok(reply) => (200, json!({"schema": reply["data"], "cached": false})),
        Err(failure) => {
            // The radio does not answer right now: the schema cached at the last connection still describes the form.
            if failure.0 != 501 {
                if let Some(schema) = read_json(&schema_file(data, id)) {
                    return (200, json!({"schema": schema, "cached": true}));
                }
            }
            failure
        }
    }
}

/// The settings in a schema: `{"settings":[{...}]}`, or a bare array.
fn schema_entries(schema: &Value) -> Vec<&Value> {
    let list = if schema.is_array() { schema } else { &schema["settings"] };
    list.as_array().map(|items| items.iter().collect()).unwrap_or_default()
}

/// Whether the name of a key contains one of `SECRET_PARTS`, ignoring case.
fn is_secret_name(key: &str) -> bool {
    let lower = key.to_ascii_lowercase();
    SECRET_PARTS.iter().any(|part| lower.contains(part))
}

/// The keys the schema flags as secret.
fn secret_keys(schema: Option<&Value>) -> Vec<String> {
    let mut keys = Vec::new();
    if let Some(schema) = schema {
        for entry in schema_entries(schema) {
            if let Some(key) = entry["key"].as_str() {
                if entry["secret"].as_bool() == Some(true) {
                    keys.push(key.to_string());
                }
            }
        }
    }
    keys
}

/// A secret setting: the schema's flag, or a name that says so.
fn secret(key: &str, known: &[String]) -> bool {
    known.iter().any(|k| k == key) || is_secret_name(key)
}

/// Whether the text can be a setting name: 1 to 48 ASCII letters, digits, `.`, `_` or `-`.
fn valid_key(key: &str) -> bool {
    (1..=48).contains(&key.len()) && key.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'_' || b == b'-')
}

// ---------- settings ----------

/// Reads all settings, or the one named by `key=` in the query. Secret settings are reported only as set or not
/// set.
fn config_get(data: &Path, id: &str, query: &str) -> Answer {
    let key = query.split('&').find_map(|kv| kv.strip_prefix("key=")).unwrap_or("");
    if !key.is_empty() && !valid_key(key) {
        return fail(400, "Not a setting name.");
    }
    let reply = match rpc(data, id, "get", "", key, Duration::from_secs(10)) {
        Ok(reply) => reply,
        Err(failure) => return failure,
    };
    let schema = read_json(&schema_file(data, id));
    let known = secret_keys(schema.as_ref());
    // `{"version":1,"settings":{...}}` for everything, a bare object for one key.
    let all = if reply["data"]["settings"].is_object() { &reply["data"]["settings"] } else { &reply["data"] };
    let mut values = serde_json::Map::new();
    let mut secrets = serde_json::Map::new();
    if let Some(map) = all.as_object() {
        for (name, value) in map {
            if secret(name, &known) {
                let is_set = match value {
                    Value::Null => false,
                    Value::String(text) => !text.is_empty(),
                    _ => true,
                };
                secrets.insert(name.clone(), is_set.into());
            } else {
                values.insert(name.clone(), value.clone());
            }
        }
    }
    (200, json!({"values": values, "secrets": secrets}))
}

/// Checks one value against its schema entry (type, range, length, allowed words).
fn check_value(key: &str, value: &Value, entry: Option<&Value>) -> Result<(), String> {
    let text = match value {
        Value::String(text) => text.clone(),
        Value::Number(number) => number.to_string(),
        Value::Bool(flag) => flag.to_string(),
        Value::Null => String::new(),
        _ => return Err(format!("{key}: use a text, number or on/off value.")),
    };
    if text.chars().count() > MAX_VALUE || text.chars().any(|c| c.is_control()) {
        return Err(format!("{key}: the value is too long or has control characters."));
    }
    let Some(entry) = entry else { return Ok(()) };
    if text.is_empty() {
        return Ok(());
    }
    match entry["type"].as_str().unwrap_or("string") {
        "int" | "float" => {
            let number: f64 = text.trim().parse().map_err(|_| format!("{key}: enter a number."))?;
            if entry["type"] == "int" && number.fract() != 0.0 {
                return Err(format!("{key}: enter a whole number."));
            }
            let zero_ok = entry["zeroOk"].as_bool() == Some(true) && number == 0.0;
            if !zero_ok {
                if let Some(min) = entry["min"].as_f64() {
                    if number < min {
                        return Err(format!("{key}: the lowest value is {min}."));
                    }
                }
                if let Some(max) = entry["max"].as_f64() {
                    if number > max {
                        return Err(format!("{key}: the highest value is {max}."));
                    }
                }
            }
        }
        "bool" => {
            if !["true", "false", "on", "off", "1", "0", "yes", "no"].contains(&text.to_ascii_lowercase().as_str()) {
                return Err(format!("{key}: choose on or off."));
            }
        }
        "enum" => {
            let allowed = entry["enum"].as_array();
            if allowed.is_some_and(|list| !list.iter().any(|item| item.as_str() == Some(text.as_str()))) {
                return Err(format!("{key}: choose one of the listed values."));
            }
        }
        _ => {}
    }
    if let Some(max) = entry["maxLen"].as_u64().filter(|max| *max > 0) {
        if text.len() as u64 > max {
            return Err(format!("{key}: at most {max} characters."));
        }
    }
    if let Some(min) = entry["minLen"].as_u64().filter(|min| *min > 0) {
        if (text.len() as u64) < min {
            return Err(format!("{key}: at least {min} characters."));
        }
    }
    Ok(())
}

/// Changes up to `MAX_KEYS` settings. Each is checked against the cached schema, and names in `LOCAL_ONLY` are
/// refused. The attempt is written to the audit log with secrets hidden. With `trial` the answer says the change
/// reverts after 60 seconds.
fn config_put(data: &Path, id: &str, body: &Value, caller: &Caller) -> Answer {
    let Some(values) = body["values"].as_object().filter(|map| !map.is_empty()) else {
        return fail(400, "Send the settings as {\"values\": {...}}.");
    };
    if values.len() > MAX_KEYS {
        return fail(400, &format!("Change at most {MAX_KEYS} settings at a time."));
    }
    let trial = body["trial"].as_bool() == Some(true);
    let schema = read_json(&schema_file(data, id));
    let entries = schema.as_ref().map(schema_entries).unwrap_or_default();
    let known = secret_keys(schema.as_ref());
    let mut summary = Vec::new();
    for (key, value) in values {
        if !valid_key(key) {
            return fail(400, &format!("{key}: not a setting name."));
        }
        if LOCAL_ONLY.contains(&key.as_str()) {
            return fail(400, &format!("{key}: this can only be changed on the gateway itself."));
        }
        let entry = entries.iter().find(|entry| entry["key"].as_str() == Some(key.as_str())).copied();
        if !entries.is_empty() && entry.is_none() {
            return fail(400, &format!("{key}: this gateway has no such setting."));
        }
        if let Err(message) = check_value(key, value, entry) {
            return fail(400, &message);
        }
        let shown = match value {
            _ if secret(key, &known) => "***".to_string(),
            Value::String(text) => text.clone(),
            other => other.to_string(),
        };
        summary.push(format!("{key}={shown}"));
    }
    let mut request = Value::Object(values.clone());
    if trial {
        request["trial"] = true.into();
    }
    let line = format!("config set{} {}", if trial { " (trial)" } else { "" }, summary.join(" "));
    let flags = if trial { "trial auto" } else { "" };
    match rpc(data, id, "set", flags, &request.to_string(), Duration::from_secs(14)) {
        Ok(reply) => {
            audit(data, id, caller, "config", &line, "ok");
            let outcome = &reply["data"];
            (
                200,
                json!({
                    "ok": outcome["ok"].as_bool().unwrap_or(true),
                    "error": outcome["error"],
                    "needsReboot": outcome["needsReboot"].as_bool().unwrap_or(false),
                    "applied": outcome["applied"],
                    "trial": trial,
                    "revertAfterSeconds": if trial { 60 } else { 0 },
                    "linkDropped": reply["linkDropped"].as_bool().unwrap_or(false),
                }),
            )
        }
        Err(failure) => {
            audit(data, id, caller, "config", &line, &format!("failed: {}", failure.1["error"].as_str().unwrap_or("")));
            failure
        }
    }
}

/// Passes `confirm` or `revert` of a trial change to the worker and logs the result.
fn confirm_or_revert(data: &Path, id: &str, op: &str, caller: &Caller) -> Answer {
    let line = format!("config {op}");
    match rpc(data, id, op, "", "", Duration::from_secs(10)) {
        Ok(_) => {
            audit(data, id, caller, "config", &line, "ok");
            (200, json!({"ok": true}))
        }
        Err(failure) => {
            audit(data, id, caller, "config", &line, "failed");
            failure
        }
    }
}

// ---------- terminal ----------

/// Why a command is refused, or None. Checked here and not only in the firmware.
pub fn denied(line: &str) -> Option<&'static str> {
    let words: Vec<String> = line.split_whitespace().map(|word| word.to_ascii_lowercase()).collect();
    let first = words.first()?;
    if DENIED_WORDS.contains(&first.as_str()) || words.iter().any(|word| word.contains("erase") || word.contains("factory")) {
        return Some("This command can destroy data and is not allowed from the dashboard. Use the serial console.");
    }
    if first == "set" && words.iter().skip(1).any(|w| LOCAL_ONLY.contains(&w.as_str())) {
        return Some("This setting can only be changed on the gateway itself.");
    }
    if words.iter().any(|w| w.contains("prv") || w.contains("private")) {
        return Some("Private keys cannot be read or changed from the dashboard.");
    }
    if ["get", "print", "show", "cat"].contains(&first.as_str()) && words.iter().skip(1).any(|w| is_secret_name(w)) {
        return Some("Secrets cannot be read from the dashboard.");
    }
    None
}

/// The command as it is written to the audit log. Only the value after `password` or `passwd` and after
/// `set <secret key>` is hidden; other forms such as `maarse.set <key> <value>` are not.
pub fn mask_command(line: &str, known: &[String]) -> String {
    let words: Vec<&str> = line.split_whitespace().collect();
    let Some(first) = words.first().map(|w| w.to_ascii_lowercase()) else { return String::new() };
    if first == "password" || first == "passwd" {
        return format!("{} ***", words[0]);
    }
    if first == "set" && words.len() >= 3 && secret(&words[1].to_ascii_lowercase(), known) {
        return format!("{} {} ***", words[0], words[1]);
    }
    words.join(" ")
}

/// Refuses an empty command, one over `MAX_COMMAND` bytes and one with control characters.
fn valid_command(line: &str) -> Result<(), &'static str> {
    if line.trim().is_empty() {
        return Err("Type a command.");
    }
    if line.len() > MAX_COMMAND {
        return Err("The command is too long (at most 200 bytes).");
    }
    if line.chars().any(|c| c.is_control()) {
        return Err("The command has control characters.");
    }
    Ok(())
}

/// Runs one terminal command on the gateway. Refused commands and results go to the audit log as
/// `mask_command` writes them, which does not hide every secret (not `maarse.set`).
/// One command per gateway at a time and at most `TERMINAL_PER_MINUTE` a minute (both answer 429).
fn terminal(data: &Path, id: &str, body: &Value, caller: &Caller) -> Answer {
    let line = body["command"].as_str().unwrap_or("").trim().to_string();
    let known = secret_keys(read_json(&schema_file(data, id)).as_ref());
    if let Err(message) = valid_command(&line) {
        return fail(400, message);
    }
    let shown = mask_command(&line, &known);
    if let Some(reason) = denied(&line) {
        audit(data, id, caller, "terminal", &shown, "denied");
        return fail(403, reason);
    }
    // One command at a time per gateway, and at most so many a minute.
    {
        let mut busy = lock(&TERMINAL_BUSY);
        if busy.iter().any(|other| other == id) {
            return fail(429, "The previous command is still running.");
        }
        let mut times = lock(&TERMINAL_TIMES);
        let recent = times.entry(id.to_string()).or_default();
        let now = Instant::now();
        while recent.front().is_some_and(|t| now.duration_since(*t) > Duration::from_secs(60)) {
            recent.pop_front();
        }
        if recent.len() >= TERMINAL_PER_MINUTE {
            drop(times);
            drop(busy);
            audit(data, id, caller, "terminal", &shown, "rate limited");
            return fail(429, "Too many commands. Wait a moment.");
        }
        recent.push_back(now);
        busy.push(id.to_string());
    }
    let started = Instant::now();
    let result = rpc(data, id, "cli", "", &line, Duration::from_secs(12));
    lock(&TERMINAL_BUSY).retain(|other| other != id);
    match result {
        Ok(reply) => {
            audit(data, id, caller, "terminal", &shown, "ok");
            let output = match (reply["text"].as_str(), reply["data"].is_null()) {
                (Some(text), _) => text.to_string(),
                (None, false) => reply["data"].to_string(),
                _ => String::new(),
            };
            (200, json!({"ok": true, "command": shown, "output": output, "ms": started.elapsed().as_millis() as u64}))
        }
        Err(failure) => {
            audit(data, id, caller, "terminal", &shown, &format!("failed: {}", failure.1["error"].as_str().unwrap_or("")));
            failure
        }
    }
}

// ---------- audit log ----------

/// Adds one line to the audit log. The log is only ever appended to; a full log is moved aside whole.
pub(crate) fn audit(data: &Path, id: &str, caller: &Caller, kind: &str, command: &str, result: &str) {
    let _guard = lock(&AUDIT_LOCK);
    let folder = gateway::nodes_folder(data);
    let _ = fs::create_dir_all(&folder);
    let path = folder.join(AUDIT_FILE);
    if fs::metadata(&path).map(|m| m.len() > AUDIT_MAX).unwrap_or(false) {
        let _ = fs::rename(&path, folder.join(format!("{AUDIT_FILE}.1")));
    }
    let line = json!({"t": gateway::unix_now(), "gateway": id, "who": "admin", "ip": caller.ip, "kind": kind, "command": command, "result": result});
    if let Ok(mut file) = fs::OpenOptions::new().create(true).append(true).open(&path) {
        let _ = writeln!(file, "{line}");
    }
}

/// The last entries for one gateway from the current audit log (`limit=`, default 200, 1 to 1000). The moved-aside
/// file is not read.
fn audit_read(data: &Path, id: &str, query: &str) -> Answer {
    let limit = query.split('&').find_map(|kv| kv.strip_prefix("limit=")).and_then(|v| v.parse::<usize>().ok()).unwrap_or(200).clamp(1, 1000);
    let text = fs::read(gateway::nodes_folder(data).join(AUDIT_FILE)).map(|b| String::from_utf8_lossy(&b).into_owned()).unwrap_or_default();
    let mut entries: Vec<Value> = text
        .lines()
        .filter_map(|line| serde_json::from_str::<Value>(line).ok())
        .filter(|entry| entry["gateway"].as_str() == Some(id))
        .collect();
    let skip = entries.len().saturating_sub(limit);
    entries.drain(..skip);
    (200, json!({"entries": entries}))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicBool;
    use std::sync::Arc;

    fn temp(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("maarse-manage-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(gateway::nodes_folder(&dir)).unwrap();
        for id in ["g2", "g3", "g4", "g5"] {
            fs::create_dir_all(dir.join("meshcore-gateways").join(id)).unwrap();
        }
        dir
    }

    const SCHEMA: &str = r#"{"version":1,"settings":[
        {"key":"wifi.ssid","type":"string","maxLen":32,"group":"Wi-Fi","label":"Network name"},
        {"key":"wifi.pwd","type":"string","secret":true,"group":"Wi-Fi","label":"Password"},
        {"key":"mqtt1.port","type":"int","min":1,"max":65535},
        {"key":"mqtt1.mode","type":"enum","enum":["off","ws","tcp"]},
        {"key":"mqtt1.tls","type":"bool"}]}"#;

    /// A radio worker that answers requests like ConfigRpc.h does, for the tests.
    fn fake_worker(data: &Path, id: &str) -> Arc<AtomicBool> {
        let stop = Arc::new(AtomicBool::new(false));
        let flag = stop.clone();
        let folder = rpc_folder(data, id);
        fs::create_dir_all(&folder).unwrap();
        std::thread::spawn(move || {
            while !flag.load(Ordering::Relaxed) {
                if let Ok(entries) = fs::read_dir(&folder) {
                    for entry in entries.flatten() {
                        let name = entry.file_name().to_string_lossy().into_owned();
                        let Some(stem) = name.strip_prefix("req-").and_then(|n| n.strip_suffix(".txt")) else { continue };
                        let text = fs::read_to_string(entry.path()).unwrap_or_default();
                        let _ = fs::remove_file(entry.path());
                        let mut lines = text.splitn(3, '\n');
                        let op = lines.next().unwrap_or("");
                        let flags = lines.next().unwrap_or("");
                        let payload = lines.next().unwrap_or("");
                        let reply = match op {
                            "schema" => json!({"ok": true, "data": serde_json::from_str::<Value>(SCHEMA).unwrap()}),
                            "get" => json!({"ok": true, "data": {"version": 1, "settings": {"wifi.ssid": "home", "wifi.pwd": "********", "mqtt1.port": 443}}}),
                            "set" => json!({"ok": true, "data": {"ok": true, "needsReboot": false, "applied": ["x"], "echo": payload, "flags": flags}}),
                            "cli" if payload == "slow" => {
                                std::thread::sleep(Duration::from_millis(600));
                                json!({"ok": true, "text": "done"})
                            }
                            "cli" => json!({"ok": true, "text": format!("echo: {payload}")}),
                            _ => json!({"ok": true, "data": {}}),
                        };
                        let _ = fs::write(folder.join(format!("rep-{stem}.json")), reply.to_string());
                    }
                }
                std::thread::sleep(Duration::from_millis(20));
            }
        });
        stop
    }

    fn caller() -> Caller<'static> {
        Caller { ip: "10.0.0.9" }
    }

    #[test]
    fn routes_are_for_known_gateways_and_parts_only() {
        assert!(is_route("/api/meshcore/gateway/g1/status"));
        assert!(is_route("/api/meshcore/gateway/g16/terminal"));
        assert!(!is_route("/api/meshcore/gateway/g01/status"));
        assert!(!is_route("/api/meshcore/gateway/g1/other"));
        assert!(!is_route("/api/meshcore/gateway/token"));
        assert!(!is_route("/api/meshcore/gateway/x1/status"));
        assert!(!is_route("/api/meshcore/gateway/g1/../status"));
    }

    #[test]
    fn dangerous_commands_are_refused_and_secrets_masked() {
        for line in ["erase", "ERASE all", "format fs", "factory reset", "get prv.key", "get wifi.pwd", "set prv.key abc", "set tunnel.pair MP1;x", "set config.pin 1234", "export", "start ota erase"] {
            assert!(denied(line).is_some(), "{line} should be refused");
        }
        for line in ["ver", "get radio", "set mqtt1.server wss://mqtt.meshview.dk:443/mqtt", "reboot", "maarse.status", "set name Morgan"] {
            assert!(denied(line).is_none(), "{line} should pass");
        }
        assert_eq!(mask_command("password hunter2", &[]), "password ***");
        assert_eq!(mask_command("set wifi.pwd  hunter2", &[]), "set wifi.pwd ***");
        assert_eq!(mask_command("set mqtt1.secretish x", &[]), "set mqtt1.secretish ***");
        assert_eq!(mask_command("set custom.thing abc", &["custom.thing".to_string()]), "set custom.thing ***");
        assert_eq!(mask_command("set name  Morgan", &[]), "set name Morgan");
        assert!(valid_command("a\nb").is_err() && valid_command(&"x".repeat(201)).is_err() && valid_command("  ").is_err());
    }

    #[test]
    fn a_plain_modem_and_a_missing_worker_answer_clearly() {
        let dir = temp("plain");
        gateway::test_mark_worker("g3", false);
        let (status, body) = handle(&dir, "POST", "/api/meshcore/gateway/g3/terminal", "", &json!({"command": "ver"}), &caller());
        assert_eq!(status, 503, "{body}");
        fs::write(hybrid_file(&dir, "g3"), r#"{"hybrid":"no","linkUp":true}"#).unwrap();
        gateway::test_mark_worker("g3", true);
        for (method, part) in [("GET", "schema"), ("GET", "config"), ("POST", "terminal")] {
            let (status, body) = handle(&dir, method, &format!("/api/meshcore/gateway/g3/{part}"), "", &json!({"command": "ver"}), &caller());
            assert_eq!(status, 501, "{part}: {body}");
            assert_eq!(body["supported"], false);
        }
        let (status, body) = handle(&dir, "GET", "/api/meshcore/gateway/g3/status", "", &Value::Null, &caller());
        assert_eq!((status, body["supported"].as_str()), (200, Some("no")));
        let (status, _) = handle(&dir, "GET", "/api/meshcore/gateway/g7/status", "", &Value::Null, &caller());
        assert_eq!(status, 404);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn settings_are_checked_masked_and_passed_to_the_worker() {
        let dir = temp("settings");
        let id = "g4";
        gateway::test_mark_worker(id, true);
        let stop = fake_worker(&dir, id);
        let (status, body) = handle(&dir, "GET", "/api/meshcore/gateway/g4/schema", "", &Value::Null, &caller());
        assert_eq!(status, 200, "{body}");
        assert_eq!(body["cached"], false);
        // The worker caches the schema at every connection; the test does it by hand.
        fs::write(schema_file(&dir, id), SCHEMA).unwrap();

        let (status, body) = handle(&dir, "GET", "/api/meshcore/gateway/g4/config", "", &Value::Null, &caller());
        assert_eq!(status, 200, "{body}");
        assert_eq!(body["values"]["wifi.ssid"], "home");
        assert!(body["values"].get("wifi.pwd").is_none(), "{body}");
        assert_eq!(body["secrets"]["wifi.pwd"], true);

        let put = |values: Value, trial: bool| {
            handle(&dir, "PUT", "/api/meshcore/gateway/g4/config", "", &json!({"values": values, "trial": trial}), &caller())
        };
        assert_eq!(put(json!({"mqtt1.port": 70000}), false).0, 400);
        assert_eq!(put(json!({"mqtt1.port": "abc"}), false).0, 400);
        assert_eq!(put(json!({"mqtt1.mode": "carrier-pigeon"}), false).0, 400);
        assert_eq!(put(json!({"mqtt1.tls": "maybe"}), false).0, 400);
        assert_eq!(put(json!({"wifi.ssid": "x".repeat(40)}), false).0, 400);
        assert_eq!(put(json!({"nonsense": 1}), false).0, 400);
        assert_eq!(put(json!({"bad key!": 1}), false).0, 400);
        assert_eq!(put(json!({}), false).0, 400);
        assert_eq!(put(json!({"tunnel.pair": "MP1;a;1;b;c"}), false).0, 400);
        let (status, body) = put(json!({"mqtt1.port": 8883, "mqtt1.mode": "ws", "wifi.pwd": "supersecret"}), true);
        assert_eq!(status, 200, "{body}");
        assert_eq!(body["trial"], true);
        assert_eq!(body["revertAfterSeconds"], 60);

        // The audit log has the change, with the password hidden.
        let log = fs::read_to_string(gateway::nodes_folder(&dir).join(AUDIT_FILE)).unwrap();
        assert!(log.contains("mqtt1.port=8883") && log.contains("wifi.pwd=***") && !log.contains("supersecret"), "{log}");
        stop.store(true, Ordering::Relaxed);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn terminal_runs_commands_logs_them_masked_and_limits_the_rate() {
        let dir = temp("terminal");
        let id = "g2";
        fs::create_dir_all(dir.join("meshcore-gateways").join(id)).unwrap();
        gateway::test_mark_worker(id, true);
        let stop = fake_worker(&dir, id);
        let ask = |command: &str| handle(&dir, "POST", "/api/meshcore/gateway/g2/terminal", "", &json!({"command": command}), &caller());
        let (status, body) = ask("get radio");
        assert_eq!(status, 200, "{body}");
        assert_eq!(body["output"], "echo: get radio");
        let (status, body) = ask("set wifi.pwd hunter2");
        assert_eq!(status, 200, "{body}");
        assert_eq!(body["command"], "set wifi.pwd ***");
        assert_eq!(ask("erase").0, 403);
        assert_eq!(ask("").0, 400);

        let (status, body) = handle(&dir, "GET", "/api/meshcore/gateway/g2/audit", "limit=10", &Value::Null, &caller());
        assert_eq!(status, 200);
        let entries = body["entries"].as_array().unwrap();
        assert_eq!(entries.len(), 3, "{body}");
        assert_eq!(entries[2]["result"], "denied");
        assert_eq!(entries[0]["ip"], "10.0.0.9");
        assert!(!body.to_string().contains("hunter2"));
        // Another gateway's log is not shown here.
        let (_, other) = handle(&dir, "GET", "/api/meshcore/gateway/g3/audit", "", &Value::Null, &caller());
        assert_eq!(other["entries"].as_array().unwrap().len(), 0);

        // One command at a time.
        let slow = std::thread::scope(|scope| {
            let first = scope.spawn(|| ask("slow"));
            std::thread::sleep(Duration::from_millis(250));
            let second = ask("ver").0;
            (first.join().unwrap().0, second)
        });
        assert_eq!(slow, (200, 429));
        // Too many in a minute.
        let mut limited = false;
        for _ in 0..(TERMINAL_PER_MINUTE + 2) {
            if ask("ver").0 == 429 {
                limited = true;
                break;
            }
        }
        assert!(limited, "the rate limit never applied");
        stop.store(true, Ordering::Relaxed);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn status_shows_the_workers_numbers_and_their_age() {
        let dir = temp("status");
        let now = gateway::unix_now();
        fs::write(
            hybrid_file(&dir, "g5"),
            json!({"updated": now, "hybrid": "yes", "linkUp": true, "statusAt": now - 5, "status": {"uptime": 77}, "trial": {"active": false}}).to_string(),
        )
        .unwrap();
        gateway::test_mark_worker("g5", true);
        let (status, body) = handle(&dir, "GET", "/api/meshcore/gateway/g5/status", "", &Value::Null, &caller());
        assert_eq!(status, 200);
        assert_eq!(body["supported"], "yes");
        assert_eq!(body["status"]["uptime"], 77);
        assert_eq!(body["fresh"], true);
        assert!(body["ageSeconds"].as_u64().unwrap() >= 5);
        fs::write(hybrid_file(&dir, "g5"), json!({"hybrid": "yes", "linkUp": true, "statusAt": now - 120, "status": {}}).to_string()).unwrap();
        let (_, old) = handle(&dir, "GET", "/api/meshcore/gateway/g5/status", "", &Value::Null, &caller());
        assert_eq!(old["fresh"], false);
        let _ = fs::remove_dir_all(&dir);
    }
}
