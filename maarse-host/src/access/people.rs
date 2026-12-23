//! Managing other people from the dashboard: create, remove, disable and enable, set a password, reset 2FA,
//! list and end sessions, and the "require 2FA for everyone" setting (work package 1D).
//!
//! The gate (`access::gate`) has already checked the `people` row and a fresh second factor (all of these are
//! dangerous at change). This module repeats the rules that do not depend on the route: nobody changes
//! themselves this way, nobody changes a person who has more rights than they have, only an Owner touches an
//! Owner, only an Owner sets the password of, resets the 2FA of or removes an administrator, a new person never
//! gets more than the maker has, and there is always an Owner with 2FA (the accounts module enforces the last one). Every operation writes one audit entry with the values before and after
//! (never a password, a secret or a recovery code); a refusal is an audit entry too.

use super::store::{AccessError, Change, Ctx, Person, Store, LOCAL};
use super::rows::{Level, Row, OWNER};
use super::{backbones, error_json, load, text, AuthPeople, Caller, OPS};
use crate::accounts::{self, Auth, AuthError, GroupAssignment};
use crate::audit::{self, Entry};
use serde_json::{Value, json};
use std::path::Path;

/// Turns a refusal of the accounts module into an access error with its code.
fn auth_error(e: AuthError) -> AccessError {
    match e {
        AuthError::Bad => AccessError::new("unknown_account", "No such person."),
        AuthError::Refused(m) if m.contains("taken") => AccessError::new("exists", m),
        AuthError::Refused(m) if m.contains("Owner") => AccessError::new("last_owner", m),
        AuthError::Refused(m) => AccessError::new("self_change", m),
        AuthError::Invalid(m) => AccessError::new("bad_request", m),
        AuthError::Io(m) => AccessError::new("storage", m),
        _ => AccessError::new("refused", "The accounts module refused the change."),
    }
}

/// The fields of a person that go into the audit log.
fn snapshot(p: &Person) -> Value {
    json!({"login": p.login, "display": p.display, "groups": p.groups, "disabled": p.disabled, "secondFactor": p.second_factor})
}

/// The changes to other people, each with its own permission checks.
impl Store {
    /// The checks every change to another person shares. Returns the person as they are now.
    fn guard_person(&self, ctx: &Ctx, account: &str) -> Result<Person, AccessError> {
        self.require(ctx, Row::People, Level::Change)?;
        if ctx.actor.account.eq_ignore_ascii_case(account) {
            return Err(AccessError::new("self_change", "You cannot do this to your own account here: use My account."));
        }
        let target = ctx.people.person(account).ok_or_else(|| AccessError::new("unknown_account", "No such person."))?;
        if target.groups.iter().any(|a| a.group == OWNER) && !self.actor_is_owner(ctx) {
            return Err(AccessError::new("owner_locked", "Only an Owner can change an Owner."));
        }
        for b in ctx.backbones {
            if !self.actor_levels(ctx, b).dominates(&self.levels_for(&target.groups, b)) {
                return Err(AccessError::new("escalation", "That person has more rights than you have, so you cannot change them."));
            }
        }
        Ok(target)
    }

    /// [`Self::guard_person`], plus: what would let the actor sign in as an administrator (or as a new account
    /// with that login name) is for an Owner alone.
    fn guard_takeover(&self, ctx: &Ctx, account: &str) -> Result<Person, AccessError> {
        let target = self.guard_person(ctx, account)?;
        if self.administrator(&target.groups) && !self.actor_is_owner(ctx) {
            return Err(Self::admin_locked());
        }
        Ok(target)
    }

    /// Makes a person with groups on this backbone. A new person never gets more than the maker has.
    pub fn create_person(&self, ctx: &Ctx, auth: &Auth, login: &str, display: &str, password: &str, groups: &[String]) -> Result<Change, AccessError> {
        let mine = self.require(ctx, Row::People, Level::Change)?;
        let mut wanted: Vec<String> = Vec::new();
        for id in groups {
            if self.group(id).is_none() {
                return Err(AccessError::new("unknown_group", "No such group."));
            }
            if !wanted.contains(id) {
                wanted.push(id.clone());
            }
        }
        let mut levels = super::rows::Levels::NONE;
        for id in &wanted {
            levels.union(&self.group(id).expect("checked").levels());
        }
        if !mine.dominates(&levels) {
            return Err(AccessError::new("escalation", "You cannot give a group with more rights than you have."));
        }
        if wanted.iter().any(|g| g == OWNER) && !self.actor_is_owner(ctx) {
            return Err(AccessError::new("owner_locked", "Only an Owner can give the Owner group."));
        }
        let assignments: Vec<GroupAssignment> = wanted.iter().map(|g| GroupAssignment { backbone: LOCAL.into(), group: g.clone() }).collect();
        let id = auth.create_account(login, display, password, assignments).map_err(auth_error)?;
        let made = ctx.people.person(&id).map(|p| snapshot(&p)).unwrap_or(Value::Null);
        Ok(Change { action: "access.person.create", row: Some("people"), target: id, before: Value::Null, after: made })
    }

    /// Removes a person. An administrator can only be removed by an Owner.
    pub fn remove_person(&self, ctx: &Ctx, auth: &Auth, account: &str) -> Result<Change, AccessError> {
        let target = self.guard_takeover(ctx, account)?;
        auth.remove_account(&ctx.actor.account, account).map_err(auth_error)?;
        Ok(Change { action: "access.person.remove", row: Some("people"), target: account.to_string(), before: snapshot(&target), after: Value::Null })
    }

    /// Disables or enables another person.
    pub fn set_person_disabled(&self, ctx: &Ctx, auth: &Auth, account: &str, disabled: bool) -> Result<Change, AccessError> {
        let target = self.guard_person(ctx, account)?;
        auth.set_disabled(&ctx.actor.account, account, disabled).map_err(auth_error)?;
        Ok(Change {
            action: if disabled { "access.person.disable" } else { "access.person.enable" }, row: Some("people"), target: account.to_string(),
            before: json!({"login": target.login, "disabled": target.disabled}), after: json!({"login": target.login, "disabled": disabled}),
        })
    }

    /// Changes another person's display name; the accounts module keeps at most 60 characters.
    pub fn set_person_display(&self, ctx: &Ctx, auth: &Auth, account: &str, display: &str) -> Result<Change, AccessError> {
        let target = self.guard_person(ctx, account)?;
        auth.set_display_name(account, display).map_err(auth_error)?;
        Ok(Change {
            action: "access.person.rename", row: Some("people"), target: account.to_string(),
            before: json!({"login": target.login, "display": target.display}), after: json!({"login": target.login, "display": display.chars().take(60).collect::<String>()}),
        })
    }

    /// Sets a new password for another person: their sessions and remembered browsers end. The values are never logged.
    pub fn reset_person_password(&self, ctx: &Ctx, auth: &Auth, account: &str, password: &str) -> Result<Change, AccessError> {
        let target = self.guard_takeover(ctx, account)?;
        auth.set_password(account, password, "").map_err(auth_error)?;
        Ok(Change {
            action: "access.person.password", row: Some("people"), target: account.to_string(),
            before: json!({"login": target.login}), after: json!({"login": target.login, "passwordSet": true, "sessionsEnded": true}),
        })
    }

    /// Resets another person's 2FA so they set it up again. An administrator's can only be reset by an Owner.
    pub fn reset_person_2fa(&self, ctx: &Ctx, auth: &Auth, account: &str) -> Result<Change, AccessError> {
        let target = self.guard_takeover(ctx, account)?;
        auth.reset_2fa(&ctx.actor.account, account).map_err(auth_error)?;
        Ok(Change {
            action: "access.person.reset_2fa", row: Some("people"), target: account.to_string(),
            before: json!({"login": target.login, "secondFactor": target.second_factor}), after: json!({"login": target.login, "secondFactor": false, "setupRequired": true}),
        })
    }

    /// Ends one session of another person, or all of them.
    pub fn end_person_sessions(&self, ctx: &Ctx, auth: &Auth, account: &str, session: Option<&str>) -> Result<Change, AccessError> {
        let target = self.guard_person(ctx, account)?;
        let (before, ended) = match session {
            Some(id) => (1, usize::from(auth.end_session(account, id))),
            None => {
                let n = auth.list_sessions(account, accounts::unix_now()).len();
                (n, auth.end_sessions_except(account, ""))
            }
        };
        if session.is_some() && ended == 0 {
            return Err(AccessError::new("unknown_session", "No such session."));
        }
        Ok(Change {
            action: "access.person.sessions_end", row: Some("people"), target: account.to_string(),
            before: json!({"login": target.login, "sessions": before}), after: json!({"login": target.login, "ended": ended}),
        })
    }

    /// "Require 2FA for everyone": only an Owner.
    pub fn set_require_2fa(&self, ctx: &Ctx, auth: &Auth, on: bool) -> Result<Change, AccessError> {
        self.require(ctx, Row::People, Level::Change)?;
        if !self.actor_is_owner(ctx) {
            return Err(AccessError::new("owner_locked", "Only an Owner can change whether everybody needs 2FA."));
        }
        let was = auth.require_2fa_for_all();
        auth.set_require_2fa_for_all(on).map_err(|e| AccessError::new("storage", e.to_string()))?;
        Ok(Change { action: "access.require_2fa", row: Some("people"), target: "all".into(), before: json!({"require2faForAll": was}), after: json!({"require2faForAll": on}) })
    }
}

/// Runs one operation as the caller, audits it (a refusal too) and answers.
fn run(data_dir: &Path, caller: &Caller, what: &str, op: impl FnOnce(&Store, &Ctx, &Auth) -> Result<Change, AccessError>) -> Result<Change, AccessError> {
    let _one = OPS.lock().unwrap_or_else(|e| e.into_inner());
    let auth = accounts::instance(data_dir);
    let people = AuthPeople(auth.clone());
    let backbones = backbones();
    let actor = caller.actor();
    let ctx = Ctx { actor: &actor, people: &people, backbones: &backbones };
    let store = load(data_dir);
    let result = op(&store, &ctx, &auth);
    match &result {
        Ok(c) => audit::record(data_dir, Entry {
            actor: caller.login.clone(), via: "session".into(), ip: caller.ip.clone(), action: c.action.into(),
            row: c.row.map(str::to_string), target: c.target.clone(), before: c.before.clone(), after: c.after.clone(), outcome: "ok".into(), ..Entry::default()
        }),
        Err(e) => audit::record(data_dir, Entry {
            actor: caller.login.clone(), via: "session".into(), ip: caller.ip.clone(), action: "access.refused".into(), row: Some("people".into()),
            outcome: "denied".into(), note: format!("{what}: {}: {}", e.code, e.message), ..Entry::default()
        }),
    }
    result
}

/// The strings of the array `body[key]`; empty when it is missing or no array.
fn strings(body: &Value, key: &str) -> Vec<String> {
    body[key].as_array().map(|a| a.iter().filter_map(|g| g.as_str().map(str::to_string)).collect()).unwrap_or_default()
}

/// The HTTP answer of an operation: 200 with `extra` and `ok`, or the error.
fn answer(r: Result<Change, AccessError>, extra: impl FnOnce(&Change) -> Value) -> (u16, Value) {
    match r {
        Ok(c) => {
            let mut v = extra(&c);
            v["ok"] = json!(true);
            (200, v)
        }
        Err(e) => error_json(&e),
    }
}

/// Request handler: creates a person from `login`, `display`, `password` and `groups`; answers with the new id.
pub fn create(data_dir: &Path, caller: &Caller, body: &Value) -> (u16, Value) {
    let r = run(data_dir, caller, "create", |s, ctx, auth| s.create_person(ctx, auth, text(body, "login"), text(body, "display"), text(body, "password"), &strings(body, "groups")));
    answer(r, |c| json!({"id": c.target}))
}

/// Request handler: removes the person `account`.
pub fn remove(data_dir: &Path, caller: &Caller, body: &Value) -> (u16, Value) {
    answer(run(data_dir, caller, "remove", |s, ctx, auth| s.remove_person(ctx, auth, text(body, "account"))), |_| json!({}))
}

/// Request handler: disables `account`, or enables it when `disabled` is false (missing means true).
pub fn disable(data_dir: &Path, caller: &Caller, body: &Value) -> (u16, Value) {
    let off = body["disabled"].as_bool().unwrap_or(true);
    answer(run(data_dir, caller, "disable", |s, ctx, auth| s.set_person_disabled(ctx, auth, text(body, "account"), off)), |_| json!({"disabled": off}))
}

/// Request handler: sets the display name of `account`.
pub fn rename(data_dir: &Path, caller: &Caller, body: &Value) -> (u16, Value) {
    answer(run(data_dir, caller, "rename", |s, ctx, auth| s.set_person_display(ctx, auth, text(body, "account"), text(body, "display"))), |_| json!({}))
}

/// Request handler: sets a new password for `account`.
pub fn password(data_dir: &Path, caller: &Caller, body: &Value) -> (u16, Value) {
    answer(run(data_dir, caller, "password", |s, ctx, auth| s.reset_person_password(ctx, auth, text(body, "account"), text(body, "password"))), |_| json!({}))
}

/// Request handler: resets the 2FA of `account`.
pub fn reset_2fa(data_dir: &Path, caller: &Caller, body: &Value) -> (u16, Value) {
    answer(run(data_dir, caller, "reset_2fa", |s, ctx, auth| s.reset_person_2fa(ctx, auth, text(body, "account"))), |_| json!({}))
}

/// Request handler: ends the session `id` of `account`, or all its sessions when `id` is empty or missing.
pub fn end_sessions(data_dir: &Path, caller: &Caller, body: &Value) -> (u16, Value) {
    let one = body["id"].as_str().filter(|s| !s.is_empty());
    answer(run(data_dir, caller, "sessions_end", |s, ctx, auth| s.end_person_sessions(ctx, auth, text(body, "account"), one)), |c| json!({"ended": c.after["ended"]}))
}

/// Request handler: turns "require 2FA for everyone" on or off (`on`, missing means off).
pub fn require_2fa(data_dir: &Path, caller: &Caller, body: &Value) -> (u16, Value) {
    let on = body["on"].as_bool().unwrap_or(false);
    answer(run(data_dir, caller, "require_2fa", |s, ctx, auth| s.set_require_2fa(ctx, auth, on)), |_| json!({"require2faForAll": on}))
}

/// The sessions of another person (listing needs the `people` row at view; ending them needs change).
pub fn sessions(data_dir: &Path, account: &str, now: u64) -> (u16, Value) {
    let auth = accounts::instance(data_dir);
    let Some(info) = auth.account(account) else { return error_json(&AccessError::new("unknown_account", "No such person.")) };
    let list: Vec<Value> = auth.list_sessions(account, now).iter().map(|s| json!({
        "id": s.id, "created": s.created, "lastSeen": s.last_seen, "ip": s.ip, "agent": s.agent, "remembered": s.remembered, "setupOnly": s.setup_only,
    })).collect();
    (200, json!({"account": info.id, "login": info.login, "sessions": list}))
}
