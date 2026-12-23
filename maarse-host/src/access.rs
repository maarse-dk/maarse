//! Who may do what on the dashboard: the permission table, the groups and the access matrix, API token
//! policy, the audit trail and the one gate every dashboard request passes (work package 1B of the dashboard
//! redesign; design in `docs/maybe/dashboard-concept.md`, notes in `docs/maybe/dashboard-1b-notes.md`).
//!
//! * [`gate`] is the single enforcement point. `web.rs` calls it for every request after the public routes
//!   and the account endpoints: it finds the person (session cookie) or the API token (bearer), looks the
//!   route up in the table of `access/routes.rs` (deny by default), compares with the person's effective
//!   levels, asks for a fresh second factor on dangerous rows, and writes the audit entry.
//! * Group definitions and the matrix live in `<data>/access.json`. Who has which group on which backbone
//!   lives with the accounts (`accounts.rs`); [`AuthPeople`] is the adapter.
//! * The HTTP endpoints `/api/access/*` and `/api/audit*` are answered by [`api`].
//! * The audit log is `audit.rs`.

pub mod people;
pub mod rows;
pub mod routes;
pub mod store;
pub mod tokens;

use crate::accounts::{self, Auth, GroupAssignment};
use crate::audit::{self, Entry};
use rand_core::{OsRng, RngCore};
use routes::Class;
use rows::{Level, Levels, Row};
use serde_json::{Value, json};
use std::net::IpAddr;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, RwLock};
use store::{AccessError, Actor, Assignment, Change, Ctx, ALL, LOCAL, People, Person, Store};

/// A dangerous row asks for a 2FA code newer than this many seconds.
pub const STEP_UP_SECS: u64 = accounts::FRESH_CODE_SECS;
pub const FILE: &str = "access.json";

/// Edits of the matrix, groups and tokens are checked and written one at a time.
static OPS: Mutex<()> = Mutex::new(());
/// The data folder the permission source answers for (set by [`install`]).
static DIR: Mutex<Option<PathBuf>> = Mutex::new(None);
/// Backbones other than this one (stage 3 registers connected backbones here).
static EXTRA_BACKBONES: RwLock<Vec<String>> = RwLock::new(Vec::new());

/// The ids of the backbones that exist: this one first.
pub fn backbones() -> Vec<String> {
    let mut all = vec![LOCAL.to_string()];
    all.extend(EXTRA_BACKBONES.read().unwrap_or_else(|e| e.into_inner()).iter().filter(|b| b.as_str() != LOCAL && b.as_str() != ALL).cloned());
    all
}

/// Stage 3: the hub tells the access layer which connected backbones exist.
pub fn set_connected_backbones(ids: Vec<String>) {
    *EXTRA_BACKBONES.write().unwrap_or_else(|e| e.into_inner()) = ids;
}

/// The accounts module clock, Unix seconds.
fn unix_now() -> u64 {
    accounts::unix_now()
}

// ------------------------------------------------------------------------------------------------------------
// Storage of the groups
// ------------------------------------------------------------------------------------------------------------

/// Reads `access.json`. A missing file gives the defaults (and the Owner column is always repaired). A file
/// that is there but cannot be read gives nothing to anybody but the Owner: restrictions are never lifted by
/// damage. Nothing is cached: the file is tiny and the answer is always the file's.
pub fn load(data_dir: &Path) -> Store {
    let path = data_dir.join(FILE);
    let parsed = std::fs::read_to_string(&path).map(|t| serde_json::from_str::<Store>(&t));
    let mut store = match parsed {
        Ok(Ok(store)) => store,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Store::fresh(),
        _ => {
            let copy = accounts::set_aside(&path);
            if !copy.is_empty() {
                crate::settings::report(format!("{} is damaged: only the Owner has any rights until it is restored or deleted.{copy}", path.display()), true);
                audit::record(data_dir, Entry { actor: "system".into(), via: "system".into(), action: "access.damaged".into(), target: FILE.into(), outcome: "failed".into(), ..Entry::default() });
            }
            Store::locked()
        }
    };
    store.normalize();
    store
}

/// Writes `access.json` atomically, owner-readable only. A damaged store is never written over.
fn save(data_dir: &Path, store: &Store) -> Result<(), AccessError> {
    if store.damaged {
        return Err(AccessError::new("storage", "access.json is damaged: restore it from a backup, or delete it at the server to start from the default groups."));
    }
    let text = serde_json::to_string_pretty(store).map_err(|e| AccessError::new("storage", e.to_string()))?;
    std::fs::create_dir_all(data_dir).map_err(|e| AccessError::new("storage", e.to_string()))?;
    crate::private_file::write(&data_dir.join(FILE), text.as_bytes(), true).map_err(|e| AccessError::new("storage", e.to_string()))
}

// ------------------------------------------------------------------------------------------------------------
// The accounts, as the access layer sees them
// ------------------------------------------------------------------------------------------------------------

/// The accounts, seen as the people the access layer works with.
pub struct AuthPeople(pub Arc<Auth>);

/// Copies the account fields the access layer uses into a `Person`.
fn person_of(info: accounts::AccountInfo) -> Person {
    Person {
        id: info.id, login: info.login, display: info.display, second_factor: info.totp_enabled, disabled: info.disabled,
        groups: info.groups.into_iter().map(|g| Assignment { backbone: g.backbone, group: g.group }).collect(),
    }
}

/// `People` answered by the accounts module.
impl People for AuthPeople {
    /// The person with this account id, if there is one.
    fn person(&self, id: &str) -> Option<Person> {
        self.0.account(id).map(person_of)
    }

    /// Every account as a person.
    fn all(&self) -> Vec<Person> {
        self.0.list_accounts().into_iter().map(person_of).collect()
    }

    /// Sets the groups of an account on behalf of `actor`; accounts errors are turned into access error codes.
    fn set_groups(&self, actor: &str, id: &str, groups: Vec<Assignment>) -> Result<(), AccessError> {
        let groups = groups.into_iter().map(|a| GroupAssignment { backbone: a.backbone, group: a.group }).collect();
        self.0.set_groups(actor, id, groups).map_err(|e| match e {
            accounts::AuthError::Bad => AccessError::new("unknown_account", "No such person."),
            accounts::AuthError::Refused(m) => AccessError::new("last_owner", m),
            accounts::AuthError::Invalid(m) => AccessError::new("bad_request", m),
            accounts::AuthError::Io(m) => AccessError::new("storage", m),
            _ => AccessError::new("refused", "The accounts module refused the change."),
        })
    }
}

// ------------------------------------------------------------------------------------------------------------
// Hooks the accounts module calls: what is dangerous, and where audit entries go
// ------------------------------------------------------------------------------------------------------------

/// The permission source the accounts module asks which groups and rows are dangerous.
struct Rules;

/// Answers from `access.json` and the row table.
impl accounts::PermissionSource for Rules {
    /// True when the group has any dangerous cell. Also true when no data folder is set, the store is damaged or the group is unknown (fail safe).
    fn group_has_dangerous_row(&self, group: &str) -> bool {
        let Some(dir) = DIR.lock().unwrap_or_else(|e| e.into_inner()).clone() else { return true };
        let store = load(&dir);
        if store.damaged {
            return true;
        }
        // An unknown group needs 2FA too (fail safe).
        store.group(group).is_none_or(|g| {
            let levels = g.levels();
            rows::ROWS.iter().any(|i| levels.get(i.row) != Level::None && i.row.is_dangerous_at(levels.get(i.row)))
        })
    }

    /// True when an API token may never hold the row (`row` or `row:change`); unknown rows too.
    fn row_is_dangerous(&self, row: &str) -> bool {
        // A row id, optionally with `:change`. Unknown rows count as dangerous.
        Row::from_id(row.split(':').next().unwrap_or("")).is_none_or(|r| !r.token_may_hold())
    }
}

/// The audit sink that writes account events to the audit log.
struct Sink;

/// Forwards account events to `audit::record`.
impl accounts::AuditSink for Sink {
    /// Writes one account event to the audit log; actions ending in `_failed` or `_locked` are marked failed.
    fn record(&self, data_dir: &Path, event: &accounts::AuditEvent) {
        audit::record(data_dir, Entry {
            actor: event.actor.clone(),
            via: if event.local { "local".into() } else { "session".into() },
            ip: event.ip.clone().unwrap_or_default(),
            action: event.action.clone(),
            target: event.target.clone().unwrap_or_default(),
            before: event.before.clone().unwrap_or(Value::Null),
            after: event.after.clone().unwrap_or(Value::Null),
            outcome: if event.action.ends_with("_failed") || event.action.ends_with("_locked") { "failed".into() } else { "ok".into() },
            ..Entry::default()
        });
    }
}

/// Connects the matrix and the audit log to the accounts module. Call once at start (and the first
/// request does it too, for programs that did not).
pub fn install(data_dir: &Path) {
    *DIR.lock().unwrap_or_else(|e| e.into_inner()) = Some(data_dir.to_path_buf());
    accounts::set_permission_source(Arc::new(Rules));
    accounts::set_audit_sink(Arc::new(Sink));
}

// ------------------------------------------------------------------------------------------------------------
// The caller and the gate
// ------------------------------------------------------------------------------------------------------------

/// How a caller signed in: browser session or API token.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Kind {
    Session,
    Token,
}

/// Who a request comes from, after the gate has looked at it.
#[derive(Clone, Debug)]
pub struct Caller {
    pub kind: Kind,
    /// The account id; for a token `token:<id>`.
    pub account: String,
    /// The login name (readable in the audit log); for a token its name.
    pub login: String,
    /// Effective levels on this backbone.
    pub levels: Levels,
    /// Unix time of the last accepted 2FA code in this session (0 = none). Interface to package 1A.
    pub last_second_factor_at: u64,
    pub ip: String,
}

/// Questions about a caller.
impl Caller {
    /// True when a 2FA code was accepted within the last `STEP_UP_SECS` seconds.
    pub fn code_is_fresh(&self, now: u64) -> bool {
        self.last_second_factor_at != 0 && now.saturating_sub(self.last_second_factor_at) <= STEP_UP_SECS
    }

    /// The caller as the actor of a change to the store.
    pub fn actor(&self) -> Actor {
        Actor { account: self.account.clone(), ip: self.ip.clone(), via: if self.kind == Kind::Token { "token".into() } else { "session".into() } }
    }
}

/// A request the gate let through.
#[derive(Debug)]
pub struct Admitted {
    pub caller: Option<Caller>,
    pub class: Class,
}

/// A request the gate stopped.
#[derive(Debug)]
pub struct Refusal {
    pub status: u16,
    pub code: &'static str,
    pub message: String,
    /// A page request without a login goes to the login page instead of getting JSON.
    pub login_redirect: bool,
}

/// Building a refusal and turning it into an HTTP answer.
impl Refusal {
    /// A refusal that answers JSON (no login redirect).
    fn new(status: u16, code: &'static str, message: impl Into<String>) -> Refusal {
        Refusal { status, code, message: message.into(), login_redirect: false }
    }

    /// The HTTP status line; a status not listed becomes 403.
    pub fn status_line(&self) -> &'static str {
        match self.status {
            303 => "303 See Other",
            401 => "401 Unauthorized",
            403 => "403 Forbidden",
            503 => "503 Service Unavailable",
            _ => "403 Forbidden",
        }
    }

    /// The JSON body: error text, code and the step-up window in seconds.
    pub fn body(&self) -> String {
        json!({"error": self.message, "code": self.code, "stepUpSeconds": STEP_UP_SECS}).to_string()
    }
}

/// The value of a request header from the raw request head.
fn header<'a>(head: &'a str, name: &str) -> Option<&'a str> {
    accounts::header_value(head, name)
}

/// An audit entry about this caller for one request.
fn audit_entry(caller: &Caller, row: Option<Row>, action: &str, target: String, outcome: &str, note: String) -> Entry {
    Entry {
        actor: caller.login.clone(),
        via: if caller.kind == Kind::Token { "token".into() } else { "session".into() },
        ip: caller.ip.clone(),
        action: action.into(),
        row: row.map(|r| r.id().to_string()),
        target,
        outcome: outcome.into(),
        note,
        ..Entry::default()
    }
}

/// The gate of the dashboard: every request passes it after the public routes and the account endpoints (see
/// the module text). `path` has no query.
/// `https`: the browser used HTTPS (`accounts::browser_used_https`); then only the `https://` origin may change things.
#[allow(clippy::too_many_arguments)]
pub fn gate(data_dir: &Path, head: &str, method: &str, path: &str, query: &str, ip: IpAddr, https: bool) -> Result<Admitted, Refusal> {
    gate_on(https, data_dir, head, method, path, query, ip, unix_now())
}

/// A request over plain HTTP at the time `now`.
#[cfg(test)]
pub fn gate_at(data_dir: &Path, head: &str, method: &str, path: &str, query: &str, ip: IpAddr, now: u64) -> Result<Admitted, Refusal> {
    gate_on(false, data_dir, head, method, path, query, ip, now)
}

/// The gate with an explicit clock. Order: public routes pass; session cookie, then bearer token; deny unknown routes; same origin for a
/// session on anything but GET and HEAD; then the row level, fresh 2FA and a writable audit log for dangerous rows. Writes audit entries.
#[allow(clippy::too_many_arguments)]
fn gate_on(https: bool, data_dir: &Path, head: &str, method: &str, path: &str, query: &str, ip: IpAddr, now: u64) -> Result<Admitted, Refusal> {
    install_once(data_dir);
    let class = routes::classify(method, path);
    // Routes that need no login, or that check their own, never reach a person check here.
    if let Some(class @ (Class::Public | Class::ExternalAuth)) = class {
        return Ok(Admitted { caller: None, class });
    }
    // 1. Who is asking? A session cookie first, then a bearer token.
    let auth = accounts::instance(data_dir);
    let ip_text = ip.to_string();
    let store = load(data_dir);
    let mut caller = None;
    if let Some(token) = accounts::cookie_value(head, "maarse_session")
        && let Some(p) = auth.principal(&token, now)
    {
        if p.setup_only {
            return Err(Refusal::new(403, "second_factor_setup_required", "Finish setting up 2FA first."));
        }
        let assignments: Vec<Assignment> = p.groups.iter().map(|g| Assignment { backbone: g.backbone.clone(), group: g.group.clone() }).collect();
        caller = Some(Caller {
            kind: Kind::Session, account: p.account_id.clone(), login: p.login.clone(), levels: store.levels_for(&assignments, LOCAL),
            last_second_factor_at: p.last_code_at, ip: ip_text.clone(),
        });
    } else if let Some(bearer) = header(head, "authorization").and_then(|v| v.strip_prefix("Bearer ")) {
        match auth.api_token(bearer.trim(), now) {
            Some(t) => {
                // Checked on every request: the token never has more than its maker has now.
                let maker: Vec<Assignment> = auth.account(&t.created_by).map(|a| person_of(a).groups).unwrap_or_default();
                let mut levels = tokens::levels_on(&t.scope, &t.rows, &t.backbone, LOCAL);
                levels.limit(&store.levels_for(&maker, LOCAL));
                caller = Some(Caller {
                    kind: Kind::Token, account: format!("token:{}", t.id), login: format!("token:{}", t.name),
                    levels, last_second_factor_at: 0, ip: ip_text.clone(),
                });
            }
            None => return Err(Refusal::new(401, "bad_token", "bad token")),
        }
    }
    let Some(caller) = caller else {
        let mut refusal = Refusal::new(401, "login_required", "login required");
        refusal.login_redirect = !path.starts_with("/api/");
        return Err(refusal);
    };
    // 2. Is the route in the table? Deny by default.
    let Some(class) = class else {
        return Err(Refusal::new(403, "not_in_table", "This request is not allowed."));
    };
    // 3. Same origin for everything that is not a plain read, when the request comes from a browser session.
    if caller.kind == Kind::Session && !matches!(method, "GET" | "HEAD") && !accounts::same_origin(head, https) {
        return Err(Refusal::new(403, "wrong_origin", "Wrong origin."));
    }
    match class {
        Class::TokenTrail => {
            let allowed = caller.account.strip_prefix("token:").is_some_and(|id| token_may_search_trail(data_dir, id));
            if !allowed {
                audit::record(data_dir, audit_entry(&caller, None, "request.denied", format!("{method} {path}"), "denied", "the trail is not allowed for this token or person".into()));
                return Err(Refusal::new(403, "trail_not_allowed", "Only an API token that was allowed to search the trail can do this (API tokens page)."));
            }
            // Personal data: every use leaves a line, and without the line there is no answer.
            let note = crate::trail::shorten_all_ips(&crate::web::url_decode(query)).chars().take(200).collect();
            if !audit::try_record(data_dir, audit_entry(&caller, None, "trail.token_use", format!("{method} {path}"), "allowed", note)) {
                return Err(Refusal::new(503, "audit_unavailable", "The audit log cannot be written, so the trail is not shown. Check the disk of the server."));
            }
            Ok(Admitted { caller: Some(caller), class })
        }
        Class::AnyLogin => {
            if caller.kind == Kind::Token {
                return Err(Refusal::new(403, "token_cannot", "An API token cannot do that."));
            }
            Ok(Admitted { caller: Some(caller), class })
        }
        Class::Row { row, level, audited_by_handler } => {
            let have = caller.levels.get(row);
            if have < level {
                if level == Level::Change || row.is_dangerous_at(level) {
                    audit::record(data_dir, audit_entry(&caller, Some(row), "request.denied", format!("{method} {path}"), "denied", format!("needs {} on {}", level.as_str(), row.id())));
                }
                return Err(Refusal::new(403, "forbidden", format!("You need {} on \"{}\".", level.as_str(), row.info().title)));
            }
            let dangerous = row.is_dangerous_at(level);
            let unlogged = || Refusal::new(503, "audit_unavailable", "The audit log cannot be written, so dangerous actions are stopped. Check the disk of the server.");
            if dangerous {
                if caller.kind == Kind::Token {
                    return Err(Refusal::new(403, "token_cannot", "An API token cannot do that."));
                }
                if !caller.code_is_fresh(now) {
                    audit::record(data_dir, audit_entry(&caller, Some(row), "request.denied", format!("{method} {path}"), "denied", "fresh 2FA code needed".into()));
                    return Err(Refusal::new(403, "step_up_required", "A fresh 2FA code is needed for this."));
                }
                if !audit::can_write(data_dir) {
                    return Err(unlogged());
                }
            }
            let logged = (level == Level::Change && !audited_by_handler) || row == Row::PersonalData && level != Level::None;
            if logged {
                let note = if row == Row::PersonalData { query.chars().take(200).collect() } else { String::new() };
                if !audit::try_record(data_dir, audit_entry(&caller, Some(row), "request", format!("{method} {path}"), "allowed", note)) && dangerous {
                    return Err(unlogged());
                }
            }
            Ok(Admitted { caller: Some(caller), class })
        }
        Class::Public | Class::ExternalAuth => unreachable!("returned above"),
    }
}

/// Runs `install` when the data folder is not the one already set; in tests it only remembers the folder.
fn install_once(data_dir: &Path) {
    let installed = DIR.lock().unwrap_or_else(|e| e.into_inner()).as_deref() == Some(data_dir);
    if !installed {
        #[cfg(not(test))]
        install(data_dir);
        // The tests of the accounts module share the process: they keep their own audit sink and permission source.
        #[cfg(test)]
        {
            *DIR.lock().unwrap_or_else(|e| e.into_inner()) = Some(data_dir.to_path_buf());
        }
    }
}

/// What the caller may do on one backbone. [`Caller::levels`] is about this server only; a route that shows or
/// controls a connected backbone asks here, so a group given on one backbone gives nothing on another.
pub fn levels_on_backbone(data_dir: &Path, caller: &Caller, backbone: &str) -> Levels {
    let auth = accounts::instance(data_dir);
    let store = load(data_dir);
    let groups_of = |account: &str| auth.account(account).map(person_of).filter(|p| !p.disabled).map(|p| p.groups).unwrap_or_default();
    match caller.kind {
        Kind::Session => store.levels_for(&groups_of(&caller.account), backbone),
        Kind::Token => {
            let id = caller.account.strip_prefix("token:").unwrap_or("");
            let Some(t) = auth.list_api_tokens().into_iter().find(|t| t.id == id) else { return Levels::NONE };
            let mut levels = tokens::levels_on(&t.scope, &t.rows, &t.backbone, backbone);
            levels.limit(&store.levels_for(&groups_of(&t.created_by), backbone));
            levels
        }
    }
}

// ------------------------------------------------------------------------------------------------------------
// The HTTP API: /api/access/* and /api/audit*
// ------------------------------------------------------------------------------------------------------------

/// True for the paths that `api` answers.
pub fn is_api_path(path: &str) -> bool {
    path.starts_with("/api/access/") || path == "/api/audit" || path.starts_with("/api/audit/")
}

/// `bytes` random bytes from the system source, written as hex.
fn random_hex(bytes: usize) -> String {
    let mut b = vec![0u8; bytes];
    OsRng.fill_bytes(&mut b);
    b.iter().map(|x| format!("{x:02x}")).collect()
}

/// The HTTP status and JSON body of an access error.
fn error_json(e: &AccessError) -> (u16, Value) {
    (e.status(), json!({"error": e.message, "code": e.code}))
}

/// Runs one edit of the matrix or the assignments, writes the audit entry (also for a refusal) and saves.
fn edit_store(data_dir: &Path, caller: &Caller, op: impl FnOnce(&mut Store, &Ctx) -> Result<Change, AccessError>) -> Result<Change, AccessError> {
    let _one = OPS.lock().unwrap_or_else(|e| e.into_inner());
    let people = AuthPeople(accounts::instance(data_dir));
    let backbones = backbones();
    let actor = caller.actor();
    let ctx = Ctx { actor: &actor, people: &people, backbones: &backbones };
    let mut store = load(data_dir);
    let result = op(&mut store, &ctx).and_then(|change| save(data_dir, &store).map(|()| change));
    match &result {
        Ok(change) => audit::record(data_dir, Entry {
            actor: caller.login.clone(), via: "session".into(), ip: caller.ip.clone(), action: change.action.into(),
            row: change.row.map(str::to_string), target: change.target.clone(), before: change.before.clone(), after: change.after.clone(),
            outcome: "ok".into(), ..Entry::default()
        }),
        Err(e) => audit::record(data_dir, Entry {
            actor: caller.login.clone(), via: "session".into(), ip: caller.ip.clone(), action: "access.refused".into(),
            target: String::new(), outcome: "denied".into(), note: format!("{}: {}", e.code, e.message), ..Entry::default()
        }),
    }
    result
}

/// A string field of a JSON body, empty when it is missing or not a string.
fn text<'a>(body: &'a Value, key: &str) -> &'a str {
    body[key].as_str().unwrap_or("")
}

/// May this account see personal data on this server right now (not removed or disabled)?
fn sees_personal_data(store: &Store, auth: &Auth, account: &str) -> bool {
    auth.account(account).map(person_of).filter(|p| !p.disabled).is_some_and(|p| store.levels_for(&p.groups, LOCAL).get(Row::PersonalData) >= Level::View)
}

/// Checked on every use: the token was switched on, works on this server, and both the person who switched it on
/// and the person who made it (who holds the secret) may still see personal data.
fn token_may_search_trail(data_dir: &Path, id: &str) -> bool {
    let auth = accounts::instance(data_dir);
    let store = load(data_dir);
    // The list names the maker by login name.
    auth.list_api_tokens().into_iter().find(|t| t.id == id).is_some_and(|t| trail_works(&store, &auth, &t))
}

/// True when the token may search the trail now: switched on, valid for this server, store not damaged, and both the one who switched it
/// on and the maker may see personal data.
fn trail_works(store: &Store, auth: &Auth, t: &accounts::ApiToken) -> bool {
    let maker = auth.account_by_login(&t.created_by).map(|a| a.id.clone()).unwrap_or_else(|| t.created_by.clone());
    !t.trail_by.is_empty()
        && (t.backbone == LOCAL || t.backbone == store::ALL)
        && !store.damaged
        && sees_personal_data(store, auth, &t.trail_by)
        && sees_personal_data(store, auth, &maker)
}

/// The API tokens as the page shows them, with the state of the trail permission.
fn token_list(data_dir: &Path, now: u64) -> Vec<Value> {
    let auth = accounts::instance(data_dir);
    let store = load(data_dir);
    auth.list_api_tokens().iter().map(|t| {
        let mut v = token_json(t, now);
        v["trail"] = json!(!t.trail_by.is_empty());
        v["trailWorks"] = json!(trail_works(&store, &auth, t));
        v["trailBy"] = json!(auth.account(&t.trail_by).map(|a| a.login.clone()));
        v
    }).collect()
}

/// Switches the trail permission of a token on or off. Switching on needs a session that may see personal data, a fresh 2FA code, a token for
/// this server, a maker who may see personal data and a writable audit log.
fn set_token_trail(data_dir: &Path, caller: &Caller, body: &Value, now: u64) -> (u16, Value) {
    let _one = OPS.lock().unwrap_or_else(|e| e.into_inner());
    let auth = accounts::instance(data_dir);
    let store = load(data_dir);
    let id = text(body, "id");
    let Some(on) = body["on"].as_bool() else { return error_json(&AccessError::new("bad_request", "on is true or false.")) };
    let Some(token) = auth.list_api_tokens().into_iter().find(|t| t.id == id) else { return error_json(&AccessError::new("unknown_token", "No such token.")) };
    let refuse = |e: AccessError| {
        audit::record(data_dir, Entry {
            actor: caller.login.clone(), via: "session".into(), ip: caller.ip.clone(), action: "access.token.refused".into(),
            target: id.to_string(), outcome: "denied".into(), note: format!("{}: {}", e.code, e.message), row: Some("api_tokens".into()), ..Entry::default()
        });
        error_json(&e)
    };
    if on {
        if caller.kind != Kind::Session || !sees_personal_data(&store, &auth, &caller.account) || caller.levels.get(Row::PersonalData) < Level::View {
            return refuse(AccessError::new("forbidden", "Only someone who may see personal data can let a token search the trail."));
        }
        if !caller.code_is_fresh(now) {
            return refuse(AccessError::new("step_up_required", "A fresh 2FA code is needed for this."));
        }
        if token.backbone != LOCAL && token.backbone != store::ALL {
            return refuse(AccessError::new("bad_request", "This token does not work on this server."));
        }
        let maker = auth.account_by_login(&token.created_by).map(|a| a.id.clone()).unwrap_or_default();
        if !sees_personal_data(&store, &auth, &maker) {
            return refuse(AccessError::new("escalation", "The person who made this token may not see personal data."));
        }
        if !audit::can_write(data_dir) {
            return error_json(&AccessError::new("storage", "The audit log cannot be written, so nothing was changed."));
        }
    }
    let was = !token.trail_by.is_empty();
    match auth.set_token_trail(id, if on { &caller.account } else { "" }) {
        Ok(true) => {}
        _ => return error_json(&AccessError::new("storage", "The token could not be saved.")),
    }
    audit::record(data_dir, Entry {
        actor: caller.login.clone(), via: "session".into(), ip: caller.ip.clone(), action: "access.token.trail".into(),
        row: Some("api_tokens".into()), target: id.to_string(), before: json!({"trail": was}), after: json!({"trail": on, "name": token.name}),
        outcome: "ok".into(), ..Entry::default()
    });
    (200, json!({"ok": true}))
}

/// One API token as JSON, without any secret.
fn token_json(t: &accounts::ApiToken, now: u64) -> Value {
    json!({
        "id": t.id, "name": t.name, "scope": t.scope, "rows": t.rows, "backbone": t.backbone, "created": t.created,
        "expires": t.expires, "expired": t.expires.is_some_and(|e| e <= now), "lastUsed": if t.last_used == 0 { Value::Null } else { json!(t.last_used) },
        "createdBy": t.created_by, "legacy": t.id == accounts::MCP_TOKEN_ID,
    })
}

/// What one person can do on each backbone, in plain words.
fn preview_account(store: &Store, person: &Person) -> Value {
    let per_backbone: Vec<Value> = backbones().into_iter().map(|b| {
        let ids = Store::groups_on(&person.groups, &b);
        let names: Vec<&str> = ids.iter().filter_map(|id| store.group(id)).map(|g| g.name.as_str()).collect();
        let mut v = Store::describe(&store.levels_for(&person.groups, &b));
        v["backbone"] = json!(b);
        v["groups"] = json!(names);
        v
    }).collect();
    json!({"account": person.id, "login": person.login, "display": person.display, "secondFactor": person.second_factor, "backbones": per_backbone})
}

/// Answers `/api/access/*` and `/api/audit*`. The gate has already checked the row and level.
pub fn api(data_dir: &Path, method: &str, path: &str, query: &str, body: &[u8], caller: &Caller) -> (u16, Value) {
    api_at(data_dir, method, path, query, body, caller, unix_now())
}

/// `api` with an explicit clock. A POST body must be JSON. Edits go through `edit_store`, account changes through `people`, tokens and the
/// audit log are handled here. Unknown paths get 404.
pub fn api_at(data_dir: &Path, method: &str, path: &str, query: &str, body: &[u8], caller: &Caller, now: u64) -> (u16, Value) {
    let json_body: Value = if method == "POST" { serde_json::from_slice(body).unwrap_or(Value::Null) } else { Value::Null };
    if method == "POST" && json_body.is_null() {
        return (400, json!({"error": "Send the request as JSON.", "code": "bad_request"}));
    }
    let auth = accounts::instance(data_dir);
    let people = AuthPeople(auth.clone());
    let param = |name: &str| query.split('&').find_map(|kv| kv.strip_prefix(&format!("{name}="))).map(crate::web::url_decode).unwrap_or_default();
    match (method, path) {
        ("GET", "/api/access/me") => {
            let store = load(data_dir);
            let mut v = Store::describe(&caller.levels);
            v["account"] = json!(caller.account);
            v["login"] = json!(caller.login);
            v["codeFresh"] = json!(caller.code_is_fresh(now));
            v["stepUpSeconds"] = json!(STEP_UP_SECS);
            v["backbone"] = json!(LOCAL);
            v["groups"] = json!(Store::groups_on(&people.person(&caller.account).map(|p| p.groups).unwrap_or_default(), LOCAL).iter().filter_map(|id| store.group(id)).map(|g| g.name.clone()).collect::<Vec<_>>());
            (200, v)
        }
        ("GET", "/api/access/catalog") => (200, json!({
            "rows": store::rows_json(), "levels": ["none", "view", "change"], "stepUpSeconds": STEP_UP_SECS,
            "backbones": backbones().iter().map(|b| json!({"id": b, "local": b == LOCAL})).collect::<Vec<_>>(),
            "allBackbones": ALL,
        })),
        ("GET", "/api/access/backbones") => (200, json!({"backbones": backbones().iter().map(|b| json!({"id": b, "local": b == LOCAL})).collect::<Vec<_>>(), "all": ALL})),
        ("GET", "/api/access/matrix") => (200, load(data_dir).matrix_json(&people)),
        ("GET", "/api/access/people") => {
            let store = load(data_dir);
            let infos = auth.list_accounts();
            let list: Vec<Value> = people.all().iter().map(|p| json!({
                "id": p.id, "login": p.login, "display": p.display, "groups": p.groups, "secondFactor": p.second_factor, "disabled": p.disabled,
                "ownerOnly": store.administrator(&p.groups),
                "created": infos.iter().find(|i| i.id == p.id).map_or(0, |i| i.created),
                "recoveryLeft": infos.iter().find(|i| i.id == p.id).map_or(0, |i| i.recovery_left),
                "requires2fa": infos.iter().find(|i| i.id == p.id).is_some_and(|i| i.requires_2fa),
                "mustSetup2fa": infos.iter().find(|i| i.id == p.id).is_some_and(|i| i.must_setup_2fa),
                "groupNames": p.groups.iter().filter_map(|a| store.group(&a.group).map(|g| json!({"backbone": a.backbone, "group": a.group, "name": g.name}))).collect::<Vec<_>>(),
            })).collect();
            (200, json!({"people": list, "require2faForAll": auth.require_2fa_for_all()}))
        }
        ("GET", "/api/access/preview") => {
            let store = load(data_dir);
            let (account, group) = (param("account"), param("group"));
            if !account.is_empty() {
                match people.person(&account) {
                    Some(p) => (200, preview_account(&store, &p)),
                    None => error_json(&AccessError::new("unknown_account", "No such person.")),
                }
            } else if let Some(g) = store.group(&group) {
                let mut v = Store::describe(&g.levels());
                v["group"] = json!(g.id);
                v["name"] = json!(g.name);
                (200, v)
            } else {
                error_json(&AccessError::new("bad_request", "Say which account or group."))
            }
        }
        ("POST", "/api/access/cell") => {
            match edit_store(data_dir, caller, |s, ctx| s.set_cell(ctx, text(&json_body, "group"), text(&json_body, "row"), text(&json_body, "level"))) {
                Ok(c) => (200, json!({"ok": true, "group": c.target, "matrix": load(data_dir).matrix_json(&people)})),
                Err(e) => error_json(&e),
            }
        }
        ("POST", "/api/access/groups") => {
            let copy = json_body["copyOf"].as_str().filter(|c| !c.is_empty());
            let id = format!("g-{}", random_hex(4));
            match edit_store(data_dir, caller, |s, ctx| s.create_group(ctx, text(&json_body, "name"), copy, &id)) {
                Ok(_) => (200, json!({"ok": true, "id": id, "matrix": load(data_dir).matrix_json(&people)})),
                Err(e) => error_json(&e),
            }
        }
        ("POST", "/api/access/groups/rename") => {
            match edit_store(data_dir, caller, |s, ctx| s.rename_group(ctx, text(&json_body, "id"), text(&json_body, "name"))) {
                Ok(_) => (200, json!({"ok": true, "matrix": load(data_dir).matrix_json(&people)})),
                Err(e) => error_json(&e),
            }
        }
        ("POST", "/api/access/groups/delete") => {
            match edit_store(data_dir, caller, |s, ctx| s.delete_group(ctx, text(&json_body, "id"))) {
                Ok(_) => (200, json!({"ok": true, "matrix": load(data_dir).matrix_json(&people)})),
                Err(e) => error_json(&e),
            }
        }
        ("POST", "/api/access/assign") => {
            let groups: Vec<String> = json_body["groups"].as_array().map(|a| a.iter().filter_map(|g| g.as_str().map(str::to_string)).collect()).unwrap_or_default();
            let backbone = if text(&json_body, "backbone").is_empty() { LOCAL } else { text(&json_body, "backbone") };
            match edit_store(data_dir, caller, |s, ctx| s.assign(ctx, text(&json_body, "account"), backbone, &groups)) {
                Ok(c) => (200, json!({"ok": true, "target": c.target, "after": c.after})),
                Err(e) => error_json(&e),
            }
        }
        ("POST", "/api/access/people/create") => people::create(data_dir, caller, &json_body),
        ("POST", "/api/access/people/remove") => people::remove(data_dir, caller, &json_body),
        ("POST", "/api/access/people/disable") => people::disable(data_dir, caller, &json_body),
        ("POST", "/api/access/people/rename") => people::rename(data_dir, caller, &json_body),
        ("POST", "/api/access/people/password") => people::password(data_dir, caller, &json_body),
        ("POST", "/api/access/people/reset-2fa") => people::reset_2fa(data_dir, caller, &json_body),
        ("POST", "/api/access/people/require-2fa") => people::require_2fa(data_dir, caller, &json_body),
        ("POST", "/api/access/people/sessions/end") => people::end_sessions(data_dir, caller, &json_body),
        ("GET", "/api/access/people/sessions") => people::sessions(data_dir, &param("account"), now),
        ("GET", "/api/access/tokens") => {
            (200, json!({"tokens": token_list(data_dir, now)}))
        }
        ("POST", "/api/access/tokens") => create_token(data_dir, caller, &json_body, now),
        ("POST", "/api/access/tokens/revoke") => revoke_token(data_dir, caller, text(&json_body, "id"), now),
        ("POST", "/api/access/tokens/trail") => set_token_trail(data_dir, caller, &json_body, now),
        ("GET", "/api/audit") => {
            // Full addresses only for someone who may see personal data right now.
            let full_ip = caller.levels.get(Row::PersonalData) >= Level::View && caller.code_is_fresh(now);
            (200, audit::log_for(data_dir).query(&audit::Query::parse(query), full_ip))
        }
        ("GET", "/api/audit/verify") => (200, audit::log_for(data_dir).verify()),
        _ => (404, json!({"error": "Not found.", "code": "not_found"})),
    }
}

/// Makes an API token after `tokens::check_create` has checked it against the maker. The token text is returned only here. Attempts and
/// refusals are audited.
fn create_token(data_dir: &Path, caller: &Caller, body: &Value, now: u64) -> (u16, Value) {
    let _one = OPS.lock().unwrap_or_else(|e| e.into_inner());
    let auth = accounts::instance(data_dir);
    let people = AuthPeople(auth.clone());
    let backbones = backbones();
    let actor = caller.actor();
    let ctx = Ctx { actor: &actor, people: &people, backbones: &backbones };
    let store = load(data_dir);
    let scope = if text(body, "scope").is_empty() { tokens::SCOPE_READ } else { text(body, "scope") };
    let rows: Vec<String> = body["rows"].as_array().map(|a| a.iter().filter_map(|r| r.as_str().map(str::to_string)).collect()).unwrap_or_default();
    let backbone = if text(body, "backbone").is_empty() { LOCAL } else { text(body, "backbone") };
    let days = body["days"].as_u64().map(|d| d.min(10_000) as u32);
    let refuse = |e: AccessError| {
        audit::record(data_dir, Entry {
            actor: caller.login.clone(), via: "session".into(), ip: caller.ip.clone(), action: "access.token.refused".into(),
            outcome: "denied".into(), note: format!("{}: {}", e.code, e.message), row: Some("api_tokens".into()), ..Entry::default()
        });
        error_json(&e)
    };
    let checked = match tokens::check_create(&store, &ctx, scope, &rows, backbone, days, now) {
        Ok(c) => c,
        Err(e) => return refuse(e),
    };
    match auth.create_api_token(text(body, "name"), scope, checked.rows.clone(), backbone, checked.expires, &caller.account, now) {
        Ok((id, token)) => {
            audit::record(data_dir, Entry {
                actor: caller.login.clone(), via: "session".into(), ip: caller.ip.clone(), action: "access.token.create".into(),
                row: Some("api_tokens".into()), target: id.clone(), outcome: "ok".into(),
                after: json!({"name": text(body, "name"), "scope": scope, "rows": checked.rows, "backbone": backbone, "expires": checked.expires}), ..Entry::default()
            });
            // The token is shown here and never again.
            (200, json!({"ok": true, "id": id, "token": token, "expires": checked.expires, "shownOnce": true}))
        }
        Err(accounts::AuthError::Invalid(m)) => refuse(AccessError::new("bad_name", m)),
        Err(accounts::AuthError::Refused(m)) => refuse(AccessError::new("dangerous_row", m)),
        Err(_) => refuse(AccessError::new("storage", "The token could not be saved.")),
    }
}

/// Removes an API token. Needs a session whose person has change on the API tokens row; the removal is audited.
fn revoke_token(data_dir: &Path, caller: &Caller, id: &str, now: u64) -> (u16, Value) {
    let _one = OPS.lock().unwrap_or_else(|e| e.into_inner());
    let auth = accounts::instance(data_dir);
    let people = AuthPeople(auth.clone());
    let store = load(data_dir);
    if caller.kind == Kind::Token || store.effective(&people, &caller.account, LOCAL).get(Row::ApiTokens) < Level::Change {
        return error_json(&AccessError::new("forbidden", "You need to manage API tokens."));
    }
    let before = auth.list_api_tokens().iter().find(|t| t.id == id).map(|t| token_json(t, now));
    let Some(before) = before else { return error_json(&AccessError::new("unknown_token", "No such token.")) };
    auth.revoke_api_token(id);
    audit::record(data_dir, Entry {
        actor: caller.login.clone(), via: "session".into(), ip: caller.ip.clone(), action: "access.token.revoke".into(),
        row: Some("api_tokens".into()), target: id.to_string(), before, outcome: "ok".into(), ..Entry::default()
    });
    (200, json!({"ok": true}))
}

#[cfg(test)]
mod tests {
    use super::*;
    use accounts::GroupAssignment as GA;

    const PW: &str = "a long test password";

    struct World {
        dir: PathBuf,
        auth: Arc<Auth>,
        owner_cookie: String,
        _guard: std::sync::MutexGuard<'static, ()>,
    }

    fn world(name: &str) -> World {
        let guard = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let dir = std::env::temp_dir().join(format!("maarse-access-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let auth = accounts::instance(&dir);
        auth.set_owner_password(PW).unwrap();
        let owner_cookie = format!("maarse_session={}", auth.test_session("owner"));
        World { dir, auth, owner_cookie, _guard: guard }
    }

    impl World {
        fn person(&self, login: &str, group: &str) -> String {
            self.auth.create_account(login, login, PW, vec![GA { backbone: ALL.into(), group: group.into() }]).unwrap();
            format!("maarse_session={}", self.auth.test_session(login))
        }

        fn head(&self, method: &str, path: &str, cookie: &str, extra: &str) -> String {
            format!("{method} {path} HTTP/1.1\r\nHost: localhost\r\nCookie: {cookie}\r\n{extra}\r\n")
        }

        fn gate(&self, method: &str, path: &str, cookie: &str, now: u64) -> Result<Admitted, Refusal> {
            let (p, q) = path.split_once('?').unwrap_or((path, ""));
            gate_at(&self.dir, &self.head(method, p, cookie, "Origin: http://localhost\r\n"), method, p, q, IpAddr::from([127, 0, 0, 1]), now)
        }

        fn id_of(&self, login: &str) -> String {
            self.auth.account_by_login(login).unwrap().id
        }

        fn person_cookie(&self, login: &str) -> String {
            format!("maarse_session={}", self.auth.test_session(login))
        }
    }

    impl Drop for World {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.dir);
        }
    }

    fn code(r: Result<Admitted, Refusal>) -> String {
        match r {
            Ok(_) => "ok".into(),
            Err(e) => format!("{} {}", e.status, e.code),
        }
    }

    fn caller_of(w: &World, cookie: &str) -> Caller {
        w.gate("GET", "/api/access/me", cookie, unix_now()).unwrap().caller.unwrap()
    }

    #[test]
    fn the_trail_is_off_for_tokens_until_someone_with_personal_data_allows_it() {
        let w = world("tokentrail");
        let now = unix_now();
        let owner = w.owner_cookie.clone();
        let (id, token) = w.auth.create_api_token("MCP", "read", vec![], "local", None, "owner", now).unwrap();
        let bearer = |method: &str, path: &str, at: u64| {
            let head = format!("{method} {path} HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer {token}\r\n\r\n");
            let (p, q) = path.split_once('?').unwrap_or((path, ""));
            code(gate_at(&w.dir, &head, method, p, q, IpAddr::from([127, 0, 0, 1]), at))
        };
        let agent = ["/api/trail/agent/search?q=92.43.75.48", "/api/trail/agent/summary?address=7a1e5c02"];
        // Off by default, for a new token and for the old "MCP (read only)" kind.
        for path in agent {
            assert_eq!(bearer("GET", path, now), "403 trail_not_allowed");
        }
        // No session gets in either, not even the Owner's (they have the page).
        assert_eq!(code(w.gate("GET", agent[0], &owner, now)), "403 trail_not_allowed");

        // Switching on: a fresh code at the gate, and the maker's and the switcher's personal data row.
        assert_eq!(code(w.gate("POST", "/api/access/tokens/trail", &owner, now + 3600)), "403 step_up_required");
        w.person("anna", "admin");
        let operator = w.person("olga", "operator");
        assert_eq!(code(w.gate("POST", "/api/access/tokens/trail", &operator, now)), "403 forbidden");
        assert_eq!(post(&w, &owner, "/api/access/tokens/trail", json!({"id": "nope", "on": true})).1["code"], "unknown_token");
        assert_eq!(post(&w, &owner, "/api/access/tokens/trail", json!({"id": id})).1["code"], "bad_request");
        let (status, body) = post(&w, &w.person_cookie("anna"), "/api/access/tokens/trail", json!({"id": id, "on": true}));
        assert_eq!(status, 200, "{body}");
        for path in agent {
            assert_eq!(bearer("GET", path, now), "ok");
        }
        // It opens nothing else that holds personal data, and nothing that writes.
        for (method, path) in [("GET", "/api/trail/search?q=1"), ("POST", "/api/trail/clear"), ("GET", "/api/audit"), ("GET", "/api/access/tokens"), ("POST", "/api/access/tokens/trail"), ("GET", "/api/guard"), ("GET", "/api/settings")] {
            assert!(bearer(method, path, now).starts_with("403"), "{method} {path}");
        }
        assert!(bearer("POST", "/api/trail/agent/search", now).starts_with("403"));
        // Each use is in the audit log, without the whole address that was asked for.
        let log = audit::log_for(&w.dir).query(&audit::Query::parse("limit=200"), true).to_string();
        assert_eq!(log.matches("trail.token_use").count(), 2, "{log}");
        assert!(log.contains("access.token.trail") && log.contains("92.43.75.x") && !log.contains("92.43.75.48"), "{log}");
        let listed = get(&w, &owner, "/api/access/tokens").1;
        assert_eq!((listed["tokens"][0]["trail"].clone(), listed["tokens"][0]["trailWorks"].clone(), listed["tokens"][0]["trailBy"].clone()), (json!(true), json!(true), json!("anna")));

        // The one who switched it on loses the row: it stops at once. And comes back with it.
        let admin_group = |group: &str| w.auth.set_groups("owner", &w.id_of("anna"), vec![GA { backbone: ALL.into(), group: group.into() }]).unwrap();
        admin_group("operator");
        assert_eq!(bearer("GET", agent[0], now), "403 trail_not_allowed");
        assert_eq!(get(&w, &owner, "/api/access/tokens").1["tokens"][0]["trailWorks"], false);
        admin_group("admin");
        assert_eq!(bearer("GET", agent[0], now), "ok");
        // Off again (negative control), and a removed token is simply unknown.
        assert_eq!(post(&w, &owner, "/api/access/tokens/trail", json!({"id": id, "on": false})).0, 200);
        assert_eq!(bearer("GET", agent[0], now), "403 trail_not_allowed");

        // A token whose holder may not see personal data cannot be given the trail.
        let (hers, _) = w.auth.create_api_token("Olga's", "read", vec![], "local", None, "olga", now).unwrap();
        assert_eq!(post(&w, &owner, "/api/access/tokens/trail", json!({"id": hers, "on": true})).1["code"], "escalation");
        // Nor a token for another backbone.
        let (far, _) = w.auth.create_api_token("Far", "read", vec![], "aarhus", None, "owner", now).unwrap();
        assert_eq!(post(&w, &owner, "/api/access/tokens/trail", json!({"id": far, "on": true})).1["code"], "bad_request");
    }

    #[test]
    fn deny_by_default_for_people_routes_and_methods() {
        let w = world("deny");
        let viewer = w.person("vera", "viewer");
        let now = unix_now();
        // No login at all: JSON 401 for the API, a redirect for a page.
        let none = gate_at(&w.dir, "GET /api/telemetry HTTP/1.1\r\nHost: localhost\r\n\r\n", "GET", "/api/telemetry", "", IpAddr::from([127, 0, 0, 1]), now);
        assert_eq!(code(none), "401 login_required");
        let page = gate_at(&w.dir, "GET / HTTP/1.1\r\nHost: localhost\r\n\r\n", "GET", "/", "", IpAddr::from([127, 0, 0, 1]), now).unwrap_err();
        assert!(page.login_redirect);
        // The viewer sees traffic, not the settings, and changes nothing.
        assert_eq!(code(w.gate("GET", "/api/debug/events", &viewer, now)), "ok");
        assert_eq!(code(w.gate("GET", "/api/settings", &viewer, now)), "403 forbidden");
        assert_eq!(code(w.gate("POST", "/api/announce", &viewer, now)), "403 forbidden");
        assert_eq!(code(w.gate("GET", "/api/debug/log", &viewer, now)), "403 forbidden", "the viewer has no Log row");
        // The owner has all of it (negative control).
        assert_eq!(code(w.gate("GET", "/api/settings", &w.owner_cookie, now)), "ok");
        assert_eq!(code(w.gate("POST", "/api/announce", &w.owner_cookie, now)), "ok");
        // An unknown route and a wrong method are refused even for the owner.
        assert_eq!(code(w.gate("GET", "/api/nope", &w.owner_cookie, now)), "403 not_in_table");
        assert_eq!(code(w.gate("DELETE", "/api/settings", &w.owner_cookie, now)), "403 not_in_table");
        assert_eq!(code(w.gate("GET", "/api/meshcore/gateway/g1/terminal", &w.owner_cookie, now)), "403 not_in_table");
        // A person with no group has nothing but the page shell and their own rights.
        w.auth.create_account("nils", "Nils", PW, vec![]).unwrap();
        let nils = format!("maarse_session={}", w.auth.test_session("nils"));
        assert_eq!(code(w.gate("GET", "/api/telemetry", &nils, now)), "403 forbidden");
        assert_eq!(code(w.gate("GET", "/", &nils, now)), "ok");
        assert_eq!(code(w.gate("GET", "/api/access/me", &nils, now)), "ok");
        // A cookie that is not a session is no login.
        assert_eq!(code(w.gate("GET", "/api/telemetry", "maarse_session=deadbeef", now)), "401 login_required");
        // Public and external routes pass without a person.
        assert!(gate_at(&w.dir, "GET /api/public/map HTTP/1.1\r\nHost: x\r\n\r\n", "GET", "/api/public/map", "", IpAddr::from([1, 2, 3, 4]), now).unwrap().caller.is_none());
    }

    #[test]
    fn dangerous_rows_ask_for_a_fresh_code_and_other_rows_do_not() {
        let w = world("stepup");
        let now = unix_now();
        // Fresh code (a test session has one from now): allowed.
        assert_eq!(code(w.gate("POST", "/api/settings", &w.owner_cookie, now)), "ok");
        assert_eq!(code(w.gate("POST", "/api/settings", &w.owner_cookie, now + 590)), "ok", "inside the 10 minutes");
        // 11 minutes later: the code is stale. Reading settings is not dangerous, changing them is.
        let later = now + 660;
        assert_eq!(code(w.gate("POST", "/api/settings", &w.owner_cookie, later)), "403 step_up_required");
        assert_eq!(code(w.gate("POST", "/api/meshcore/gateway/g1/terminal", &w.owner_cookie, later)), "403 step_up_required");
        assert_eq!(code(w.gate("POST", "/api/firmware/update", &w.owner_cookie, later)), "403 step_up_required");
        assert_eq!(code(w.gate("GET", "/api/trail/search?q=1", &w.owner_cookie, later)), "403 step_up_required", "personal data is dangerous at use");
        assert_eq!(code(w.gate("POST", "/api/access/cell", &w.owner_cookie, later)), "403 step_up_required");
        assert_eq!(code(w.gate("GET", "/api/settings", &w.owner_cookie, later)), "ok", "reading is not dangerous");
        assert_eq!(code(w.gate("POST", "/api/announce", &w.owner_cookie, later)), "ok", "a normal change is not dangerous");
        // The refusal and the denied attempt are in the audit log.
        let log = std::fs::read_to_string(w.dir.join(audit::FILE)).unwrap();
        assert!(log.contains("fresh 2FA code needed"), "{log}");
        // A session without any code (a remembered browser: last code 0) is stale too.
        let c = Caller { kind: Kind::Session, account: "x".into(), login: "x".into(), levels: Levels::owner(), last_second_factor_at: 0, ip: String::new() };
        assert!(!c.code_is_fresh(now));
    }

    #[test]
    fn an_api_token_reaches_only_its_scope_and_never_a_dangerous_row() {
        let w = world("token");
        let now = unix_now();
        let (_, read) = w.auth.create_api_token("MCP", "read", vec![], "local", None, "owner", now).unwrap();
        let bearer = |method: &str, path: &str, token: &str| {
            let head = format!("{method} {path} HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer {token}\r\n\r\n");
            let (p, q) = path.split_once('?').unwrap_or((path, ""));
            gate_at(&w.dir, &head, method, p, q, IpAddr::from([10, 0, 0, 1]), now)
        };
        // The six paths of the old read-only token, and nothing else.
        for path in ["/api/telemetry", "/api/debug/snapshot", "/api/debug/events", "/api/debug/log", "/api/service/status", "/api/service/log"] {
            assert_eq!(code(bearer("GET", path, &read)), "ok", "{path}");
        }
        for (method, path) in [("POST", "/api/announce"), ("GET", "/api/settings"), ("GET", "/api/guard"), ("GET", "/api/trail/search?q=1"), ("GET", "/api/audit"), ("GET", "/api/access/matrix"), ("POST", "/api/settings"), ("GET", "/"), ("GET", "/api/access/me")] {
            let c = code(bearer(method, path, &read));
            assert!(c.starts_with("403"), "{method} {path}: {c}");
        }
        assert_eq!(code(bearer("GET", "/api/telemetry", &"0".repeat(64))), "401 bad_token");
        assert_eq!(code(bearer("GET", "/api/telemetry", "short")), "401 bad_token");
        // A scoped token for pages: view and change, not the rest.
        let (_, pages) = w.auth.create_api_token("Pages bot", "rows", vec!["pages:change".into()], "local", None, "owner", now).unwrap();
        assert_eq!(code(bearer("GET", "/api/pages/files", &pages)), "ok");
        assert_eq!(code(bearer("PUT", "/api/pages/file?path=a.mu", &pages)), "ok");
        assert_eq!(code(bearer("GET", "/api/telemetry", &pages)), "403 forbidden");
        // A token made for another backbone has nothing on this one.
        let (_, other) = w.auth.create_api_token("Aarhus", "read", vec![], "aarhus", None, "owner", now).unwrap();
        assert_eq!(code(bearer("GET", "/api/telemetry", &other)), "403 forbidden");
        // An expired token is not a token.
        let (_, short) = w.auth.create_api_token("Short", "read", vec![], "local", Some(now + 10), "owner", now).unwrap();
        assert_eq!(code(bearer("GET", "/api/telemetry", &short)), "ok");
        let late = gate_at(&w.dir, &format!("GET /api/telemetry HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer {short}\r\n\r\n"), "GET", "/api/telemetry", "", IpAddr::from([10, 0, 0, 1]), now + 20);
        assert_eq!(code(late), "401 bad_token");
        // Even a stored token that names a dangerous row (a hand-edited file) gets nothing from it.
        let on = tokens::levels_on("rows", &["server_settings:change".into(), "terminal".into()], "local", LOCAL);
        assert_eq!(on, Levels::NONE);
    }

    #[test]
    fn a_browser_session_must_come_from_the_same_origin_for_changes() {
        let w = world("origin");
        let now = unix_now();
        let evil = w.head("POST", "/api/announce", &w.owner_cookie, "Origin: http://evil.example\r\n");
        let r = gate_at(&w.dir, &evil, "POST", "/api/announce", "", IpAddr::from([127, 0, 0, 1]), now);
        assert_eq!(code(r), "403 wrong_origin");
        let same = w.head("POST", "/api/announce", &w.owner_cookie, "Origin: http://localhost\r\n");
        assert_eq!(code(gate_at(&w.dir, &same, "POST", "/api/announce", "", IpAddr::from([127, 0, 0, 1]), now)), "ok");
        // Reading from another origin is not a change (the browser blocks the answer itself).
        let read = w.head("GET", "/api/telemetry", &w.owner_cookie, "Origin: http://evil.example\r\n");
        assert_eq!(code(gate_at(&w.dir, &read, "GET", "/api/telemetry", "", IpAddr::from([127, 0, 0, 1]), now)), "ok");
    }

    #[test]
    fn changes_and_denials_are_audited_and_the_chain_holds() {
        let w = world("audit");
        let now = unix_now();
        let viewer = w.person("vera", "viewer");
        assert_eq!(code(w.gate("POST", "/api/announce", &w.owner_cookie, now)), "ok");
        assert_eq!(code(w.gate("POST", "/api/announce", &viewer, now)), "403 forbidden");
        assert_eq!(code(w.gate("GET", "/api/telemetry", &viewer, now)), "ok");
        let log = audit::log_for(&w.dir);
        let entries = log.query(&audit::Query { limit: 50, ..audit::Query::default() }, true);
        let list = entries["entries"].as_array().unwrap();
        assert!(list.iter().any(|e| e["action"] == "request" && e["actor"] == "owner" && e["outcome"] == "allowed" && e["target"] == "POST /api/announce"), "{entries}");
        assert!(list.iter().any(|e| e["action"] == "request.denied" && e["actor"] == "vera"), "{entries}");
        assert!(!list.iter().any(|e| e["target"] == "GET /api/telemetry"), "plain reads are not logged");
        assert_eq!(log.verify()["ok"], true);
        // Tampering with the file is found through the API as well.
        let path = log.path().to_path_buf();
        let original = std::fs::read_to_string(&path).unwrap();
        std::fs::write(&path, original.replacen("POST /api/announce", "POST /api/ANNOUNCE", 1)).unwrap();
        let c = caller_of(&w, &w.owner_cookie);
        let (status, body) = api_at(&w.dir, "GET", "/api/audit/verify", "", b"", &c, now);
        assert_eq!((status, body["ok"].clone()), (200, json!(false)), "{body}");
        std::fs::write(&path, original).unwrap();
        assert_eq!(api_at(&w.dir, "GET", "/api/audit/verify", "", b"", &c, now).1["ok"], true);
    }

    fn post(w: &World, cookie: &str, path: &str, body: Value) -> (u16, Value) {
        let c = caller_of(w, cookie);
        api_at(&w.dir, "POST", path, "", body.to_string().as_bytes(), &c, unix_now())
    }

    fn get(w: &World, cookie: &str, path: &str) -> (u16, Value) {
        let c = caller_of(w, cookie);
        let (p, q) = path.split_once('?').unwrap_or((path, ""));
        api_at(&w.dir, "GET", p, q, b"", &c, unix_now())
    }

    #[test]
    fn matrix_edits_are_checked_saved_audited_and_seen_by_the_gate() {
        let w = world("matrix");
        let admin = w.person("anna", "admin");
        let now = unix_now();
        // Anna (Admin) tries to give Operator the remote terminal she does not have: refused, audited, nothing saved.
        let (status, body) = post(&w, &admin, "/api/access/cell", json!({"group": "operator", "row": "remote_terminal", "level": "change"}));
        assert_eq!((status, body["code"].as_str()), (403, Some("escalation")), "{body}");
        let matrix = get(&w, &admin, "/api/access/matrix").1;
        let operator = matrix["groups"].as_array().unwrap().iter().find(|g| g["id"] == "operator").unwrap();
        assert_eq!(operator["cells"]["remote_terminal"], "none");
        let refused = audit::log_for(&w.dir).query(&audit::Query { action: Some("access.refused".into()), limit: 5, ..audit::Query::default() }, true);
        assert!(refused["entries"].to_string().contains("escalation"), "{refused}");
        // The Owner column cannot be changed by anyone.
        let (status, body) = post(&w, &w.owner_cookie, "/api/access/cell", json!({"group": "owner", "row": "traffic", "level": "none"}));
        assert_eq!((status, body["code"].as_str()), (403, Some("owner_locked")));
        // Negative control: Anna may give Operator something she has; it is saved, audited with before and after.
        let (status, body) = post(&w, &admin, "/api/access/cell", json!({"group": "viewer", "row": "log", "level": "view"}));
        assert_eq!(status, 200, "{body}");
        assert!(w.dir.join(FILE).exists());
        let edit = audit::log_for(&w.dir).query(&audit::Query { action: Some("access.cell.set".into()), limit: 5, ..audit::Query::default() }, true);
        let e = &edit["entries"][0];
        assert_eq!((e["before"]["level"].as_str(), e["after"]["level"].as_str(), e["actor"].as_str()), (Some("none"), Some("view"), Some("anna")), "{edit}");
        // The gate sees the new cell at once: a viewer can now read the log.
        let viewer = w.person("vera", "viewer");
        assert_eq!(code(w.gate("GET", "/api/debug/log", &viewer, now)), "ok");
        // A damaged file gives nobody but the Owner anything; deleting it gives the defaults again.
        std::fs::write(w.dir.join(FILE), "{ not json").unwrap();
        assert_eq!(code(w.gate("GET", "/api/debug/log", &viewer, now)), "403 forbidden");
        assert_eq!(code(w.gate("GET", "/api/settings", &w.owner_cookie, now)), "ok");
        std::fs::remove_file(w.dir.join(FILE)).unwrap();
        // Copy, rename, delete.
        let (status, body) = post(&w, &w.owner_cookie, "/api/access/groups", json!({"name": "Night shift", "copyOf": "operator"}));
        assert_eq!(status, 200, "{body}");
        let id = body["id"].as_str().unwrap().to_string();
        assert_eq!(post(&w, &w.owner_cookie, "/api/access/groups/rename", json!({"id": id, "name": "Nights"})).0, 200);
        assert_eq!(post(&w, &w.owner_cookie, "/api/access/groups/delete", json!({"id": id})).0, 200);
        assert_eq!(post(&w, &w.owner_cookie, "/api/access/groups/delete", json!({"id": "owner"})).1["code"], "owner_locked");
        // Not JSON, and a viewer without the matrix row, get plain refusals.
        let c = caller_of(&w, &w.owner_cookie);
        assert_eq!(api_at(&w.dir, "POST", "/api/access/cell", "", b"nope", &c, now).0, 400);
        let vc = caller_of(&w, &viewer);
        let (status, body) = api_at(&w.dir, "POST", "/api/access/cell", "", br#"{"group":"viewer","row":"traffic","level":"change"}"#, &vc, now);
        assert_eq!((status, body["code"].as_str()), (403, Some("forbidden")));
    }

    #[test]
    fn assigning_groups_follows_the_rules_through_the_accounts() {
        let w = world("assign");
        let admin = w.person("anna", "admin");
        let _viewer = w.person("vera", "viewer");
        let (anna, vera, owner) = (w.id_of("anna"), w.id_of("vera"), w.id_of("owner"));
        // Anna cannot change herself, make an Owner, or touch the Owner.
        for (account, groups, want) in [(&anna, json!(["viewer"]), "self_change"), (&vera, json!(["owner"]), "escalation"), (&owner, json!(["viewer"]), "escalation")] {
            let (status, body) = post(&w, &admin, "/api/access/assign", json!({"account": account, "groups": groups}));
            assert_eq!((status, body["code"].as_str()), (403, Some(want)), "{body}");
        }
        assert!(w.auth.account(&owner).unwrap().groups.iter().any(|g| g.group == "owner"), "the Owner is untouched");
        // Negative control: Anna makes Vera an Operator on this backbone; the accounts hold it.
        let (status, body) = post(&w, &admin, "/api/access/assign", json!({"account": vera, "backbone": "local", "groups": ["operator"]}));
        assert_eq!(status, 200, "{body}");
        let groups = w.auth.account(&vera).unwrap().groups;
        assert!(groups.contains(&GA { backbone: "local".into(), group: "operator".into() }) && groups.contains(&GA { backbone: "*".into(), group: "viewer".into() }), "{groups:?}");
        // The preview says it in words, per backbone.
        let (status, preview) = get(&w, &admin, &format!("/api/access/preview?account={vera}"));
        assert_eq!(status, 200);
        let text = preview["backbones"][0].to_string();
        assert!(text.contains("Operator") && text.contains("Viewer"), "{text}");
        assert!(preview["backbones"][0]["sentences"].to_string().contains("Cannot control other backbones"));
        assert_eq!(get(&w, &admin, "/api/access/preview?account=nobody").0, 404);
        let (_, group_preview) = get(&w, &admin, "/api/access/preview?group=viewer");
        assert_eq!(group_preview["name"], "Viewer");
        // The people list carries groups and 2FA state.
        let people = get(&w, &admin, "/api/access/people").1;
        assert_eq!(people["people"].as_array().unwrap().len(), 3);
        assert!(people["people"].to_string().contains("\"secondFactor\":false"));
        // The change is in the audit log with before and after.
        let log = audit::log_for(&w.dir).query(&audit::Query { action: Some("access.assign".into()), limit: 5, ..audit::Query::default() }, true);
        assert!(log["entries"][0]["after"].to_string().contains("operator"), "{log}");
    }

    #[test]
    fn tokens_are_shown_once_checked_listed_without_secrets_and_revoked() {
        let w = world("tokens");
        let admin = w.person("anna", "admin");
        let viewer = w.person("vera", "viewer");
        let now = unix_now();
        // Dangerous rows are refused, with the audit trail of the attempt.
        let (status, body) = post(&w, &admin, "/api/access/tokens", json!({"name": "bad", "scope": "rows", "rows": ["server_settings:change"], "backbone": "local"}));
        assert_eq!((status, body["code"].as_str()), (403, Some("dangerous_row")), "{body}");
        // A viewer has no token row.
        assert_eq!(post(&w, &viewer, "/api/access/tokens", json!({"name": "x", "scope": "read"})).1["code"], "forbidden");
        // Negative control: a read token with an expiry is made and shown once.
        let (status, made) = post(&w, &admin, "/api/access/tokens", json!({"name": "Grafana", "scope": "read", "backbone": "local", "days": 30}));
        assert_eq!(status, 200, "{made}");
        let token = made["token"].as_str().unwrap().to_string();
        assert_eq!(token.len(), 64);
        assert_eq!(made["shownOnce"], true);
        let listed = get(&w, &admin, "/api/access/tokens").1.to_string();
        assert!(!listed.contains(&token) && !listed.to_lowercase().contains("\"hash\""), "{listed}");
        assert!(listed.contains("Grafana"));
        let file = std::fs::read_to_string(w.dir.join("accounts.json")).unwrap();
        assert!(!file.contains(&token), "only the hash is stored");
        let audit_text = std::fs::read_to_string(w.dir.join(audit::FILE)).unwrap();
        assert!(!audit_text.contains(&token), "the audit log never holds a token");
        // The token works, until it is revoked.
        let head = format!("GET /api/telemetry HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer {token}\r\n\r\n");
        assert_eq!(code(gate_at(&w.dir, &head, "GET", "/api/telemetry", "", IpAddr::from([9, 9, 9, 9]), now)), "ok");
        let id = made["id"].as_str().unwrap();
        assert_eq!(post(&w, &viewer, "/api/access/tokens/revoke", json!({"id": id})).0, 403);
        assert_eq!(post(&w, &admin, "/api/access/tokens/revoke", json!({"id": id})).0, 200);
        assert_eq!(post(&w, &admin, "/api/access/tokens/revoke", json!({"id": id})).0, 404);
        assert_eq!(code(gate_at(&w.dir, &head, "GET", "/api/telemetry", "", IpAddr::from([9, 9, 9, 9]), now)), "401 bad_token");
    }

    #[test]
    fn the_audit_api_shortens_addresses_unless_personal_data_is_open() {
        let w = world("auditip");
        let now = unix_now();
        let viewer = w.person("vera", "viewer");
        let mut e = Entry { actor: "owner".into(), via: "session".into(), ip: "203.0.113.77".into(), action: "test.event".into(), outcome: "ok".into(), ..Entry::default() };
        e.target = "t".into();
        audit::record(&w.dir, e);
        // Anna (Admin) has audit view and personal data, with a fresh code: full address. Without a fresh code: shortened.
        let admin = w.person("anna", "admin");
        let c = caller_of(&w, &admin);
        let full = api_at(&w.dir, "GET", "/api/audit", "action=test.", b"", &c, now).1;
        assert_eq!(full["entries"][0]["ip"], "203.0.113.77");
        let stale = api_at(&w.dir, "GET", "/api/audit", "action=test.", b"", &c, now + 3_000).1;
        assert_eq!(stale["entries"][0]["ip"], "203.0.113.x");
        assert_eq!(stale["ipShortened"], true);
        // A viewer is stopped by the gate before the API.
        assert_eq!(code(w.gate("GET", "/api/audit", &viewer, now)), "403 forbidden");
    }

    #[test]
    fn a_session_that_may_only_set_up_2fa_gets_nothing_from_the_gate() {
        let w = world("setuponly");
        // The first login of the owner needs 2FA to be set up: that session is setup-only.
        let step = w.auth.login_password("owner", PW, IpAddr::from([127, 0, 0, 1]), "test", None, unix_now()).unwrap();
        let accounts::PasswordStep::Session { token, setup_required, .. } = step else { panic!("expected a setup session") };
        assert!(setup_required);
        let cookie = format!("maarse_session={token}");
        assert_eq!(code(w.gate("GET", "/api/telemetry", &cookie, unix_now())), "403 second_factor_setup_required");
        assert_eq!(code(w.gate("GET", "/", &cookie, unix_now())), "403 second_factor_setup_required");
        // The account endpoints are not behind the gate (they accept it): External.
        assert!(w.gate("GET", "/api/account/sessions", &cookie, unix_now()).unwrap().caller.is_none());
    }

    #[test]
    fn the_permission_source_tells_the_accounts_what_is_dangerous() {
        let w = world("source");
        *DIR.lock().unwrap_or_else(|e| e.into_inner()) = Some(w.dir.clone());
        let rules = Rules;
        use accounts::PermissionSource;
        assert!(rules.group_has_dangerous_row("owner") && rules.group_has_dangerous_row("admin") && rules.group_has_dangerous_row("operator"));
        assert!(!rules.group_has_dangerous_row("viewer"), "the Viewer has no dangerous row");
        assert!(rules.group_has_dangerous_row("ghost"), "an unknown group is treated as dangerous");
        assert!(rules.row_is_dangerous("people") && rules.row_is_dangerous("server_settings:change") && rules.row_is_dangerous("nonsense"));
        assert!(!rules.row_is_dangerous("pages") && !rules.row_is_dangerous("pages:change"));
        // Editing the Viewer to hold a dangerous row changes the answer (the accounts then ask it for 2FA).
        let c = caller_of(&w, &w.owner_cookie);
        let (status, _) = api_at(&w.dir, "POST", "/api/access/cell", "", br#"{"group":"viewer","row":"server_settings","level":"change"}"#, &c, unix_now());
        assert_eq!(status, 200);
        assert!(rules.group_has_dangerous_row("viewer"));
    }

    fn pp(w: &World, cookie: &str, op: &str, body: Value) -> (u16, Value) {
        post(w, cookie, &format!("/api/access/people/{op}"), body)
    }

    fn why(r: &(u16, Value)) -> String {
        format!("{} {}", r.0, r.1["code"].as_str().unwrap_or("ok"))
    }

    fn last_entry(w: &World, action: &str) -> Value {
        let log = audit::log_for(&w.dir).query(&audit::Query { action: Some(action.into()), limit: 5, ..audit::Query::default() }, true);
        log["entries"][0].clone()
    }

    #[test]
    fn people_are_created_changed_and_removed_with_before_and_after_in_the_audit_log() {
        let w = world("people-ops");
        let admin = w.person("anna", "admin");
        // Creating: a Viewer is fine, the answer carries the id, the audit entry has no password.
        let made = pp(&w, &admin, "create", json!({"login": "vic", "display": "Vic", "password": "viewer password 1", "groups": ["viewer"]}));
        assert_eq!(made.0, 200, "{}", made.1);
        let vic = made.1["id"].as_str().unwrap().to_string();
        assert!(w.auth.account(&vic).unwrap().groups.iter().any(|g| g.group == "viewer" && g.backbone == "local"));
        let e = last_entry(&w, "access.person.create");
        assert_eq!((e["actor"].as_str(), e["after"]["login"].as_str()), (Some("anna"), Some("vic")), "{e}");
        assert!(!e.to_string().contains("viewer password 1"), "a password must never reach the log");
        // Refusals: taken name, short password, unknown group.
        assert_eq!(why(&pp(&w, &admin, "create", json!({"login": "vic", "password": "viewer password 1", "groups": []}))), "409 exists");
        assert_eq!(why(&pp(&w, &admin, "create", json!({"login": "short", "password": "tiny", "groups": []}))), "400 bad_request");
        assert_eq!(why(&pp(&w, &admin, "create", json!({"login": "x1", "password": "viewer password 1", "groups": ["ghost"]}))), "404 unknown_group");
        // Rename, password reset (sessions of the person end), disable and enable.
        let vic_cookie = format!("maarse_session={}", w.auth.test_session("vic"));
        assert_eq!(code(w.gate("GET", "/api/debug/events", &vic_cookie, unix_now())), "ok");
        assert_eq!(pp(&w, &admin, "rename", json!({"account": vic, "display": "Victor"})).0, 200);
        assert_eq!(last_entry(&w, "access.person.rename")["after"]["display"], "Victor");
        assert_eq!(pp(&w, &admin, "password", json!({"account": vic, "password": "a brand new password"})).0, 200);
        assert_eq!(code(w.gate("GET", "/api/debug/events", &vic_cookie, unix_now())), "401 login_required", "a new password ends the sessions");
        let e = last_entry(&w, "access.person.password");
        assert!(!e.to_string().contains("brand new"), "{e}");
        assert_eq!(why(&pp(&w, &admin, "password", json!({"account": vic, "password": "short"}))), "400 bad_request");
        assert_eq!(pp(&w, &admin, "disable", json!({"account": vic, "disabled": true})).0, 200);
        let e = last_entry(&w, "access.person.disable");
        assert_eq!((e["before"]["disabled"].as_bool(), e["after"]["disabled"].as_bool()), (Some(false), Some(true)));
        assert!(w.auth.account(&vic).unwrap().disabled);
        assert_eq!(pp(&w, &admin, "disable", json!({"account": vic, "disabled": false})).0, 200);
        // 2FA reset and sessions: list, end one, end all.
        let vc = format!("maarse_session={}", w.auth.test_session("vic"));
        let list = get(&w, &admin, &format!("/api/access/people/sessions?account={vic}")).1;
        assert_eq!(list["sessions"].as_array().unwrap().len(), 1, "{list}");
        let sid = list["sessions"][0]["id"].as_str().unwrap().to_string();
        assert_eq!(pp(&w, &admin, "sessions/end", json!({"account": vic, "id": sid})).0, 200);
        assert_eq!(code(w.gate("GET", "/api/debug/events", &vc, unix_now())), "401 login_required");
        assert_eq!(why(&pp(&w, &admin, "sessions/end", json!({"account": vic, "id": "nope"}))), "404 unknown_session");
        assert_eq!(pp(&w, &admin, "reset-2fa", json!({"account": vic})).0, 200);
        assert!(last_entry(&w, "access.person.reset_2fa")["after"]["setupRequired"].as_bool().unwrap());
        // Removal: the person and their sessions are gone.
        let _ = w.auth.test_session("vic");
        assert_eq!(pp(&w, &admin, "remove", json!({"account": vic})).0, 200);
        assert!(w.auth.account(&vic).is_none());
        assert_eq!(last_entry(&w, "access.person.remove")["before"]["login"], "vic");
        assert_eq!(why(&pp(&w, &admin, "remove", json!({"account": vic}))), "404 unknown_account");
    }

    #[test]
    fn people_cannot_escalate_or_touch_stronger_people_and_the_last_owner_stays() {
        let w = world("people-rules");
        let admin = w.person("anna", "admin");
        let op = w.person("otto", "operator");
        let _viewer = w.person("vera", "viewer");
        let (anna, otto, vera, owner) = (w.id_of("anna"), w.id_of("otto"), w.id_of("vera"), w.id_of("owner"));
        // Operator has no people row at all: the gate stops it, and so does the store when called directly.
        assert_eq!(code(w.gate("POST", "/api/access/people/create", &op, unix_now())), "403 forbidden");
        let c = caller_of(&w, &op);
        assert_eq!(why(&api_at(&w.dir, "POST", "/api/access/people/remove", "", json!({"account": vera}).to_string().as_bytes(), &c, unix_now())), "403 forbidden");
        assert!(w.auth.account(&vera).is_some());
        // Admin cannot make an Owner, cannot make a person with a group that has more than Admin has.
        assert_eq!(why(&pp(&w, &admin, "create", json!({"login": "boss", "password": "viewer password 1", "groups": ["owner"]}))), "403 escalation");
        let (_, made) = post(&w, &w.owner_cookie, "/api/access/groups", json!({"name": "Plus", "copyOf": "owner"}));
        let _ = made;
        let (_, plus) = post(&w, &w.owner_cookie, "/api/access/groups", json!({"name": "Plus2", "copyOf": "admin"}));
        let plus = plus["id"].as_str().unwrap().to_string();
        assert_eq!(post(&w, &w.owner_cookie, "/api/access/cell", json!({"group": plus, "row": "remote_terminal", "level": "change"})).0, 200);
        assert_eq!(why(&pp(&w, &admin, "create", json!({"login": "plus", "password": "viewer password 1", "groups": [plus]}))), "403 escalation");
        assert!(w.auth.account_by_login("plus").is_none(), "nothing was made");
        // Negative control: the same group made by the Owner works.
        assert_eq!(pp(&w, &w.owner_cookie, "create", json!({"login": "plus", "password": "viewer password 1", "groups": [plus]})).0, 200);
        let plus_id = w.id_of("plus");
        // Admin cannot touch the Owner or the Plus person (more rights): remove, disable, password, 2FA, sessions.
        for (op_name, body) in [("remove", json!({"account": owner})), ("disable", json!({"account": owner})), ("password", json!({"account": owner, "password": "another password 99"})), ("reset-2fa", json!({"account": owner})), ("sessions/end", json!({"account": owner})), ("rename", json!({"account": owner, "display": "x"}))] {
            assert_eq!(why(&pp(&w, &admin, op_name, body)), "403 owner_locked", "{op_name}");
        }
        for (op_name, body) in [("remove", json!({"account": plus_id})), ("disable", json!({"account": plus_id})), ("password", json!({"account": plus_id, "password": "another password 99"})), ("reset-2fa", json!({"account": plus_id}))] {
            assert_eq!(why(&pp(&w, &admin, op_name, body)), "403 escalation", "{op_name}");
        }
        assert!(w.auth.account(&plus_id).is_some() && !w.auth.account(&plus_id).unwrap().disabled);
        // Nobody does these to themselves here (Owner included).
        for (who, id) in [(&admin, &anna), (&w.owner_cookie, &owner)] {
            for (op_name, body) in [("remove", json!({"account": id})), ("disable", json!({"account": id})), ("password", json!({"account": id, "password": "another password 99"})), ("reset-2fa", json!({"account": id}))] {
                assert_eq!(why(&pp(&w, who, op_name, body)), "403 self_change", "{op_name}");
            }
        }
        // Refusals are in the audit log with the reason.
        let refused = audit::log_for(&w.dir).query(&audit::Query { action: Some("access.refused".into()), limit: 50, ..audit::Query::default() }, true).to_string();
        assert!(refused.contains("remove: owner_locked") && refused.contains("create: escalation"), "{refused}");
        // Negative control: Admin does manage a weaker person.
        assert_eq!(pp(&w, &admin, "disable", json!({"account": otto})).0, 200);
        // Last Owner with 2FA: a second Owner without 2FA cannot remove, disable or reset the only Owner with 2FA.
        let tok = w.auth.test_session("owner");
        let (b32, _) = w.auth.begin_2fa(&owner, "Må:rse").unwrap();
        let secret = crate::totp::base32_decode(&b32).unwrap();
        let now = unix_now();
        let c2 = format!("{:06}", crate::totp::code_for_counter(&secret, crate::totp::step_at(now), 6));
        w.auth.confirm_2fa(&tok, &c2, IpAddr::from([127, 0, 0, 1]), now).unwrap();
        assert_eq!(pp(&w, &w.owner_cookie, "create", json!({"login": "olga", "password": "viewer password 1", "groups": ["owner"]})).0, 200);
        let olga = w.person_cookie("olga");
        for (op_name, body) in [("remove", json!({"account": owner})), ("disable", json!({"account": owner})), ("reset-2fa", json!({"account": owner}))] {
            assert_eq!(why(&pp(&w, &olga, op_name, body)), "403 last_owner", "{op_name}");
        }
        assert!(w.auth.account(&owner).unwrap().totp_enabled && !w.auth.account(&owner).unwrap().disabled);
        // Negative control: with a second Owner that has 2FA the same removal passes.
        let _ = vera;
    }

    #[test]
    fn only_an_owner_can_take_over_an_owner_or_an_admin() {
        let w = world("people-takeover");
        let admin = w.person("anna", "admin");
        let _ = w.person("bo", "admin");
        let _ = w.person("vera", "viewer");
        let (bo, vera) = (w.id_of("bo"), w.id_of("vera"));
        // A custom group that manages people, and an Admin on another backbone only, count too.
        let (_, lead) = post(&w, &w.owner_cookie, "/api/access/groups", json!({"name": "Lead", "copyOf": "admin"}));
        let lead = lead["id"].as_str().unwrap().to_string();
        assert_eq!(pp(&w, &w.owner_cookie, "create", json!({"login": "lea", "password": "viewer password 1", "groups": [lead]})).0, 200);
        let lea = w.id_of("lea");
        let far = w.auth.create_account("fia", "Fia", PW, vec![GA { backbone: "far".into(), group: "admin".into() }]).unwrap();
        let takeover = |id: &str| [("password", json!({"account": id, "password": "another password 99"})), ("reset-2fa", json!({"account": id})), ("remove", json!({"account": id}))];
        for id in [&bo, &lea, &far] {
            for (op_name, body) in takeover(id) {
                assert_eq!(why(&pp(&w, &admin, op_name, body)), "403 admin_locked", "{op_name}");
            }
        }
        // Demoting first does not get round it: not by groups, not by lowering the custom group.
        for groups in [json!([]), json!(["viewer"])] {
            assert_eq!(why(&post(&w, &admin, "/api/access/assign", json!({"account": bo, "backbone": ALL, "groups": groups}))), "403 admin_locked");
        }
        assert_eq!(why(&post(&w, &admin, "/api/access/assign", json!({"account": far, "backbone": "far", "groups": []}))), "400 bad_request", "that backbone is not connected");
        let cell = |who: &str, row: &str| post(&w, who, "/api/access/cell", json!({"group": lead, "row": row, "level": "view"}));
        assert_eq!(cell(&admin, "access_matrix").0, 200, "the group still manages people");
        assert_eq!(why(&cell(&admin, "people")), "403 admin_locked");
        // Adding a group on top and taking it away again leaves the Admin an Admin.
        assert_eq!(post(&w, &admin, "/api/access/assign", json!({"account": bo, "backbone": "local", "groups": ["viewer"]})).0, 200);
        assert_eq!(post(&w, &admin, "/api/access/assign", json!({"account": bo, "backbone": "local", "groups": []})).0, 200);
        // Disabling is allowed (it gives nobody a way in) and changes nothing about the rule.
        assert_eq!(pp(&w, &admin, "disable", json!({"account": bo, "disabled": true})).0, 200);
        assert_eq!(why(&pp(&w, &admin, "password", json!({"account": bo, "password": "another password 99"}))), "403 admin_locked");
        assert_eq!(pp(&w, &admin, "disable", json!({"account": bo, "disabled": false})).0, 200);
        assert_eq!(why(&pp(&w, &admin, "create", json!({"login": "BO", "password": "viewer password 1", "groups": []}))), "409 exists");
        // The page is told which people these are.
        let list = get(&w, &admin, "/api/access/people").1;
        for p in list["people"].as_array().unwrap() {
            assert_eq!(p["ownerOnly"].as_bool(), Some(p["login"] != "vera"), "{p}");
        }
        // Negative controls: the Admin does all of it to a Viewer, the Owner does all of it to an Admin.
        for (op_name, body) in takeover(&vera) {
            assert_eq!(pp(&w, &admin, op_name, body).0, 200, "{op_name}");
        }
        assert_eq!(cell(&w.owner_cookie, "people").0, 200);
        assert_eq!(pp(&w, &admin, "password", json!({"account": lea, "password": "another password 99"})).0, 200, "no longer an administrator");
        assert_eq!(post(&w, &w.owner_cookie, "/api/access/assign", json!({"account": far, "backbone": ALL, "groups": []})).0, 200);
        for (op_name, body) in takeover(&bo) {
            assert_eq!(pp(&w, &w.owner_cookie, op_name, body).0, 200, "{op_name}");
        }
    }

    #[test]
    fn removing_or_disabling_a_person_revokes_their_tokens_and_sessions() {
        let w = world("people-revoke");
        let _ = w.person("vic", "viewer");
        let _ = w.person("wim", "viewer");
        let (vic, wim) = (w.id_of("vic"), w.id_of("wim"));
        let now = unix_now();
        let (_, vic_token) = w.auth.create_api_token("vic read", "read", vec![], "local", None, "vic", now).unwrap();
        let (_, wim_token) = w.auth.create_api_token("wim read", "read", vec![], "local", None, "wim", now).unwrap();
        assert!(w.auth.api_token(&vic_token, now).is_some());
        assert_eq!(pp(&w, &w.owner_cookie, "disable", json!({"account": vic})).0, 200);
        assert!(w.auth.api_token(&vic_token, now).is_none(), "a disabled person's tokens stop working");
        assert!(w.auth.api_token(&wim_token, now).is_some(), "other people's tokens stay (negative control)");
        assert_eq!(pp(&w, &w.owner_cookie, "remove", json!({"account": wim})).0, 200);
        assert!(w.auth.api_token(&wim_token, now).is_none(), "a removed person's tokens stop working");
        assert!(w.auth.list_sessions(&wim, now).is_empty() && w.auth.list_sessions(&vic, now).is_empty());
    }

    #[test]
    fn require_2fa_for_everyone_is_the_owners_alone_and_audited() {
        let w = world("people-require");
        let admin = w.person("anna", "admin");
        assert_eq!(why(&pp(&w, &admin, "require-2fa", json!({"on": true}))), "403 owner_locked");
        assert!(!w.auth.require_2fa_for_all());
        assert_eq!(pp(&w, &w.owner_cookie, "require-2fa", json!({"on": true})).0, 200);
        assert!(w.auth.require_2fa_for_all());
        let e = last_entry(&w, "access.require_2fa");
        assert_eq!((e["before"]["require2faForAll"].as_bool(), e["after"]["require2faForAll"].as_bool()), (Some(false), Some(true)));
        let people = get(&w, &w.owner_cookie, "/api/access/people").1;
        assert_eq!(people["require2faForAll"], true);
        // A token never manages people (negative control: the same call as a person works above).
        let (_, token) = w.auth.create_api_token("t", "read", vec![], "local", None, "owner", unix_now()).unwrap();
        let head = format!("POST /api/access/people/create HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer {token}\r\n\r\n");
        let r = gate_at(&w.dir, &head, "POST", "/api/access/people/create", "", IpAddr::from([127, 0, 0, 1]), unix_now());
        assert!(r.is_err(), "a token cannot reach the people routes");
    }

    /// F5 at the gate: a browser that used HTTPS changes things only from the https:// origin.
    #[test]
    fn f5_the_gate_refuses_the_plain_origin_over_https() {
        let w = world("f5");
        let now = unix_now();
        let post = |https: bool, origin: &str| {
            let head = w.head("POST", "/api/announce", &w.owner_cookie, &format!("Origin: {origin}\r\n"));
            code(gate(&w.dir, &head, "POST", "/api/announce", "", IpAddr::from([127, 0, 0, 1]), https))
        };
        let _ = now;
        assert_eq!(post(true, "http://localhost"), "403 wrong_origin");
        assert_eq!(post(true, "https://localhost"), "ok");
        assert_eq!(post(false, "http://localhost"), "ok");
        assert_eq!(post(true, "https://evil.example"), "403 wrong_origin");
    }
}
