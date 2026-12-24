//! The dashboard routes of the hub: `/api/connected/...`. The gate (`access.rs`) has already checked the row `backbones`
//! on this server (view or change, and the fresh 2FA code for a change). Every handler then asks again for the backbone
//! it touches: the person's groups there decide what is shown, renamed, disconnected or commanded. The handlers write
//! the audit entry with before and after.
//!
//! | Route | Row, level | What |
//! |---|---|---|
//! | `GET /api/connected/backbones` | backbones view | the connected backbones with state, last seen, ceiling, `maySee`, and with `overview` view `now`, `counts`, `delivery`, `alarms`, `gateways` (without it, gateway ids and names only for a person who may control a gateway there), and with `overview` and `network` view `links`; this server in `local` |
//! | `GET /api/connected/series?backbone=<id or all>&minutes=<n>` | backbones view | minute rows (10-minute rows over 2 days) |
//! | `GET /api/connected/graph` | backbones view | the link graph: nodes and edges |
//! | `GET /api/connected/overview?minutes=<n>` | backbones view | the overview graphs of every backbone |
//! | `POST /api/connected/command` | see [`super::commands`] | one command to one backbone |
//! | `POST /api/connected/read` | backbones view, then `network` or `traffic` view there | see [`super::read`] |
//! | `POST /api/connected/inspect` | backbones view | reads a pairing code (no network): what it names |
//! | `POST /api/connected/retry` | backbones view | pull again now |
//! | `POST /api/connected/connect` | backbones change | connect from a pairing code |
//! | `POST /api/connected/rename` | backbones change | rename |
//! | `POST /api/connected/disconnect` | backbones change | disconnect and delete the history |
//!
//! `series`, `overview` and `graph` only include a backbone on which the person has `backbones` **and** `overview` view.

use super::{Failure, Hub, history, unix_now};
use crate::access::Caller;
use crate::access::store::LOCAL;
use crate::access::rows::{Level, Row};
use crate::audit::{self, Entry};
use serde_json::{Value, json};
use std::sync::Arc;

/// Whether the path is one of the `/api/connected/` routes.
pub fn is_api_path(path: &str) -> bool {
    path.starts_with("/api/connected/")
}

/// An error answer with a message and a code.
fn error(status: u16, code: &str, message: impl Into<String>) -> (u16, Value) {
    (status, json!({"error": message.into(), "code": code}))
}

/// The HTTP status and answer for a failed hub action.
fn failed(f: Failure) -> (u16, Value) {
    let status = match f.code.as_str() {
        "bad_code" | "bad_name" | "too_many" => 400,
        "already" | "name_taken" => 409,
        "no_backbone" => 404,
        _ => 502,
    };
    error(status, &f.code, f.message)
}

/// An audit entry of a hub action by a signed-in person.
fn entry(caller: &Caller, action: &str, target: &str, before: Value, after: Value, outcome: &str, note: &str) -> Entry {
    Entry {
        actor: caller.login.clone(), via: "session".into(), ip: caller.ip.clone(), action: action.into(), row: Some("backbones".into()), target: target.into(), before, after,
        outcome: outcome.into(), note: note.into(), ..Entry::default()
    }
}

/// The value of `key` in a query string, not percent-decoded.
fn query_value(query: &str, key: &str) -> Option<String> {
    query.split('&').filter_map(|p| p.split_once('=')).find(|(k, _)| *k == key).map(|(_, v)| v.to_string())
}

/// The routes with the process's own hub.
pub fn api(method: &str, path: &str, query: &str, body: &[u8], caller: &Caller) -> (u16, Value) {
    match super::hub() {
        Some(hub) => api_at(&hub, method, path, query, body, caller, unix_now()),
        None => error(503, "not_available", "This program cannot connect to other backbones."),
    }
}

/// Handles one `/api/connected/` request. The caller has passed the gate in `access.rs`; every route that names a
/// backbone asks again for the person's rights on that backbone. The audit log gets every connect that was tried,
/// each rename or disconnect that was made, and one refused for lack of the right to manage the backbone.
pub fn api_at(hub: &Arc<Hub>, method: &str, path: &str, query: &str, body: &[u8], caller: &Caller, now: u64) -> (u16, Value) {
    let json_body: Value = if method == "POST" { serde_json::from_slice(body).unwrap_or(Value::Null) } else { Value::Null };
    if method == "POST" && !json_body.is_object() {
        return error(400, "bad_request", "Send the request as JSON.");
    }
    let text = |key: &str| json_body[key].as_str().unwrap_or("").to_string();
    let dir = &hub.dir;
    // The person's rights on each connected backbone, not on this server.
    let levels = |id: &str| crate::access::levels_on_backbone(dir, caller, id);
    let sees = |id: &str| levels(id).get(Row::Backbones) >= Level::View;
    let manages = |id: &str| levels(id).get(Row::Backbones) >= Level::Change;
    // The numbers of a backbone need its overview row too.
    let overview = |id: &str| sees(id) && levels(id).get(Row::Overview) >= Level::View;
    let may_see = |id: &str| {
        let l = levels(id);
        json!({"overview": l.get(Row::Overview) >= Level::View, "network": l.get(Row::Network) >= Level::View, "traffic": l.get(Row::Traffic) >= Level::View})
    };
    // The list itself needs only the backbones row; a backbone's numbers in it are left out without the overview row.
    let withhold = |view: &mut Value| {
        for key in ["now", "counts", "delivery", "alarms", "gateways"] {
            view[key] = Value::Null;
        }
    };
    let not_found = || error(404, "no_backbone", "No such backbone.");
    let not_yours = || error(403, "forbidden", "Your groups on that backbone do not allow this.");
    match (method, path) {
        ("GET", "/api/connected/backbones") => {
            let mut list = hub.list_where(now, &sees);
            for view in &mut list {
                let id = view["id"].as_str().unwrap_or("").to_string();
                let mine = levels(&id);
                view["mayManage"] = json!(manages(&id));
                view["mayAsk"] = super::commands::may_ask_all(caller, &mine);
                view["maySee"] = may_see(&id);
                // The Links page of that backbone: its links need the network row there as well as the overview row.
                if overview(&id) && mine.get(Row::Network) >= Level::View {
                    view["links"] = json!(hub.links(&id, now));
                }
                if !overview(&id) {
                    // Whoever may control a gateway there still needs to know which there are: ids and names only.
                    let asks = ["gateway.config", "gateway.firmware", "gateway.terminal"].iter().any(|a| view["mayAsk"][*a] == true);
                    let named = view["gateways"]["list"].as_array().filter(|_| asks).map(|list| list.iter().map(|g| json!({"id": g["id"], "name": g["name"]})).collect::<Vec<_>>());
                    withhold(view);
                    if let Some(list) = named {
                        view["gateways"] = json!({"list": list});
                    }
                }
            }
            // This server: not one of `backbones`, it cannot be renamed, disconnected or commanded.
            let local = hub.local_view(now).filter(|_| sees(LOCAL)).map(|mut view| {
                view["maySee"] = may_see(LOCAL);
                if !overview(LOCAL) {
                    withhold(&mut view);
                }
                view
            });
            (200, json!({
                "now": now, "hubName": hub.hub_name(), "hubKey": hub.public_key(), "backbones": list, "local": local, "historyMinutes": hub.history_minutes(now, &sees), "historyBytes": hub.history_bytes(&sees),
                "capBytes": hub.cap, "fineDays": history::FINE_SECS / 86_400, "coarseDays": history::COARSE_SECS / 86_400, "pullSeconds": super::PULL_SECS,
                "slowAfterSeconds": super::SLOW_AFTER, "notReachedAfterSeconds": super::NOT_REACHED_AFTER, "minVersion": super::MIN_BACKBONE_VERSION,
            }))
        }
        ("GET", "/api/connected/series") => {
            let which = query_value(query, "backbone").unwrap_or_else(|| "all".into());
            let minutes: u64 = query_value(query, "minutes").and_then(|m| m.parse().ok()).unwrap_or(1440);
            match hub.series_where(if which == "all" { None } else { Some(which.as_str()) }, minutes, now, &overview) {
                Some(series) => (200, series),
                None => not_found(),
            }
        }
        ("GET", "/api/connected/graph") => (200, hub.graph(now, &overview)),
        ("GET", "/api/connected/overview") => match query_value(query, "minutes").and_then(|m| m.parse().ok()).and_then(|m| hub.overview(m, now, &overview)) {
            Some(answer) => (200, answer),
            None => error(400, "bad_request", "The range is 60, 360, 1440, 10080 or 43200 minutes."),
        },
        ("POST", "/api/connected/inspect") => match super::client::parse_code(&text("code")) {
            Ok(code) => {
                let known = hub.list(now).iter().any(|b| b["address"].as_str().is_some_and(|a| a == code.address));
                (200, json!({"ok": true, "name": code.name, "host": code.host, "port": code.port, "address": code.address, "pin": code.pin, "alreadyConnected": known}))
            }
            Err(message) => error(400, "bad_code", message),
        },
        ("POST", "/api/connected/retry") => {
            let id = text("id");
            if sees(&id) && hub.retry_now(&id) { (200, json!({"ok": true})) } else { not_found() }
        }
        ("POST", "/api/connected/connect") => match hub.connect(&text("code"), json_body["name"].as_str(), &caller.login, now) {
            Ok(view) => {
                // The code and everything secret stay out of the log: the name, the address and the key that was pinned.
                audit::record(dir, entry(caller, "hub.connect", view["name"].as_str().unwrap_or(""), Value::Null, json!({"address": view["address"], "host": view["host"], "port": view["port"], "signedBy": view["signedBy"]}), "ok", ""));
                // A new backbone is nobody's by itself: only groups on all backbones include it.
                let visible = sees(view["id"].as_str().unwrap_or(""));
                (200, json!({"ok": true, "backbone": view, "visibleToYou": visible}))
            }
            Err(f) => {
                audit::record(dir, entry(caller, "hub.connect", &text("name"), Value::Null, Value::Null, "failed", &f.message));
                failed(f)
            }
        },
        ("POST", "/api/connected/rename") => {
            let (id, name) = (text("id"), text("name"));
            if id == LOCAL || !sees(&id) {
                return not_found();
            }
            if !manages(&id) {
                audit::record(dir, entry(caller, "hub.rename", &id, Value::Null, Value::Null, "denied", "no change on this backbone"));
                return not_yours();
            }
            let before = hub.view(&id, now).map(|v| v["name"].clone()).unwrap_or(Value::Null);
            match hub.rename(&id, &name) {
                Ok(()) => {
                    let after = hub.view(&id, now).map(|v| v["name"].clone()).unwrap_or(Value::Null);
                    audit::record(dir, entry(caller, "hub.rename", &id, json!({"name": before}), json!({"name": after}), "ok", ""));
                    (200, json!({"ok": true, "backbone": hub.view(&id, now)}))
                }
                Err(f) => failed(f),
            }
        }
        ("POST", "/api/connected/disconnect") => {
            let id = text("id");
            let Some(view) = hub.view(&id, now).filter(|_| sees(&id)) else { return not_found() };
            if !manages(&id) {
                audit::record(dir, entry(caller, "hub.disconnect", &id, Value::Null, Value::Null, "denied", "no change on this backbone"));
                return not_yours();
            }
            hub.disconnect(&id);
            audit::record(dir, entry(caller, "hub.disconnect", &id, json!({"name": view["name"], "address": view["address"], "state": view["state"]}), Value::Null, "ok", "history deleted"));
            (200, json!({"ok": true}))
        }
        ("POST", "/api/connected/command") => super::commands::send(hub, caller, &text("id"), &text("action"), &json_body["args"], now),
        ("POST", "/api/connected/read") => super::read::route(hub, caller, &json_body, now),
        _ => error(404, "not_found", "Unknown request."),
    }
}
