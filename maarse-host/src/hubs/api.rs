//! The dashboard routes of the backbone that is seen: `/api/backbones/...`. The gate (`access.rs`) has already
//! checked the row `backbones` (and the fresh second-factor code for a change); the handlers here add the rule
//! that nobody raises a ceiling above what they could grant on the hub side (the matching `remote_*` row), and
//! the changes are written to the audit log, with the values before and after.
//!
//! | Route | Row | What |
//! |---|---|---|
//! | `GET /api/backbones/hubs` | backbones view | the hubs, the pending code (never its secret), the feed state |
//! | `POST /api/backbones/pairing` | backbones change | make a pairing code (shown once) |
//! | `POST /api/backbones/pairing/cancel` | backbones change | cancel the pending code |
//! | `POST /api/backbones/hubs/ceiling` | backbones change | set the ceiling of a hub, optionally time limited |
//! | `POST /api/backbones/hubs/revoke` | backbones change | revoke a hub's credential |

use super::server::Service;
use super::{ActionClass, Ceiling, DEFAULT_RAISE_SECS, Hubs, unix_now};
use crate::access::Caller;
use crate::access::rows::Level;
use crate::audit::{self, Entry};
use serde_json::{Value, json};
use std::path::Path;
use std::sync::Arc;

/// Whether the path is one of the `/api/backbones/` routes.
pub fn is_api_path(path: &str) -> bool {
    path.starts_with("/api/backbones/")
}

/// An error answer with a message and a code.
fn error(status: u16, code: &str, message: impl Into<String>) -> (u16, Value) {
    (status, json!({"error": message.into(), "code": code}))
}

/// The row of the hub's matrix that stands for a ceiling. A person may set a ceiling at most as high as they
/// could use it themselves on this backbone ("nobody gives more than they have").
fn row_for(level: Ceiling) -> Option<ActionClass> {
    match level {
        Ceiling::None | Ceiling::Read => None,
        Ceiling::Settings => Some(ActionClass::Settings),
        Ceiling::RestartFirmware => Some(ActionClass::RestartFirmware),
        Ceiling::Everything => Some(ActionClass::Terminal),
    }
}

/// How long a raise lasts, from the request: `"1h"` (default), `"1d"` or `"until_lowered"`.
pub fn parse_duration(text: &str) -> Result<Option<u64>, String> {
    match text {
        "" | "1h" => Ok(Some(DEFAULT_RAISE_SECS)),
        "1d" => Ok(Some(86_400)),
        "until_lowered" => Ok(None),
        _ => Err("The duration is 1h, 1d or until_lowered.".into()),
    }
}

/// An audit entry of a change to the hubs by a signed-in person.
fn entry(caller: &Caller, action: &str, target: &str, before: Value, after: Value, outcome: &str, note: &str) -> Entry {
    Entry {
        actor: caller.login.clone(), via: "session".into(), ip: caller.ip.clone(), action: action.into(), row: Some("backbones".into()), target: target.into(),
        before, after, outcome: outcome.into(), note: note.into(), ..Entry::default()
    }
}

/// The routes with the process's own service.
pub fn api(data_dir: &Path, method: &str, path: &str, body: &[u8], caller: &Caller) -> (u16, Value) {
    match super::server::service() {
        Some(service) => api_at(&service, method, path, body, caller, unix_now()),
        None => {
            // The service always exists in a server; a program without one has no hubs.
            let _ = data_dir;
            error(503, "not_available", "Hubs are not available in this program.")
        }
    }
}

/// Handles one `/api/backbones/` request for the hubs that may see this server. A ceiling above read only is set
/// only by a person with change on the matching remote row. Pairing, cancel, ceiling and revoke are written to
/// the audit log.
pub fn api_at(service: &Arc<Service>, method: &str, path: &str, body: &[u8], caller: &Caller, now: u64) -> (u16, Value) {
    let json_body: Value = if method == "POST" { serde_json::from_slice(body).unwrap_or(Value::Null) } else { Value::Null };
    if method == "POST" && !json_body.is_object() {
        return error(400, "bad_request", "Send the request as JSON.");
    }
    let text = |key: &str| json_body[key].as_str().unwrap_or("").to_string();
    let dir = &service.dir;
    match (method, path) {
        ("GET", "/api/backbones/hubs") => {
            let hubs: Vec<Value> = service.hubs.list(now).iter().map(|h| Hubs::view(h, now)).collect();
            let pending = service.hubs.pending(now).map(|(expires, label, by)| json!({"expires": expires, "label": label, "madeBy": by}));
            let can = |class: ActionClass| caller.levels.get(class.row()) >= Level::Change;
            let ceilings: Vec<Value> = [Ceiling::None, Ceiling::Read, Ceiling::Settings, Ceiling::RestartFirmware, Ceiling::Everything]
                .iter().map(|c| json!({"id": c.id(), "raiseNeeds": row_for(*c).map(|k| k.row().id()), "mayRaise": row_for(*c).is_none_or(can)})).collect();
            (200, json!({
                "enabled": service.bind.is_some(), "bind": service.bind.map(|b| b.to_string()), "port": service.port(), "defaultPort": super::server::DEFAULT_PORT,
                "address": service.address, "key": service.public_key(), "publicHost": service.public_host,
                "hubs": hubs, "pending": pending,
                "ceilings": ceilings,
                "durations": ["1h", "1d", "until_lowered"], "defaultDuration": "1h", "pairingMinutes": super::PAIRING_SECS / 60,
            }))
        }
        ("POST", "/api/backbones/pairing") => {
            let host = if text("host").is_empty() { service.public_host.clone().unwrap_or_default() } else { text("host") };
            match service.create_pairing_code(&host, &text("name"), &caller.login, now) {
                Ok((code, expires)) => {
                    // The code itself is not written anywhere: only that it was made, for which name and address.
                    audit::record(dir, entry(caller, "backbones.pairing.create", &text("name"), Value::Null, json!({"host": host.to_ascii_lowercase(), "expires": expires}), "ok", ""));
                    (200, json!({"ok": true, "code": code, "expires": expires, "shownOnce": true}))
                }
                Err(message) => {
                    audit::record(dir, entry(caller, "backbones.pairing.create", &text("name"), Value::Null, Value::Null, "failed", &message));
                    error(400, "pairing", message)
                }
            }
        }
        ("POST", "/api/backbones/pairing/cancel") => {
            let pending = service.hubs.pending(now);
            if !service.hubs.cancel_pairing() {
                return error(404, "no_code", "No pairing code is waiting.");
            }
            audit::record(dir, entry(caller, "backbones.pairing.cancel", "", json!({"expires": pending.map(|p| p.0)}), Value::Null, "ok", ""));
            (200, json!({"ok": true}))
        }
        ("POST", "/api/backbones/hubs/ceiling") => {
            let id = text("id");
            let Some(level) = Ceiling::parse(&text("level")) else { return error(400, "bad_request", "level is none, read, settings, restart_firmware or everything.") };
            let secs = match parse_duration(&text("duration")) {
                Ok(secs) => secs,
                Err(message) => return error(400, "bad_request", message),
            };
            let Some(hub) = service.hubs.get(&id, now).filter(|h| h.revoked.is_none()) else { return error(404, "no_hub", "No such hub.") };
            // Anything above read only is a raise that needs the matching right; lowering and "read only" need none.
            if let Some(class) = row_for(level)
                && caller.levels.get(class.row()) < Level::Change
            {
                audit::record(dir, entry(caller, "backbones.hub.ceiling", &id, json!({"ceiling": hub.ceiling.id()}), json!({"ceiling": level.id()}), "denied", &format!("needs change on {}", class.row().id())));
                return error(403, "escalation", format!("You cannot grant more than you have yourself: this needs change on \"{}\".", class.row().info().title));
            }
            match service.hubs.set_ceiling(&id, level, secs, now) {
                Ok((before, after)) => {
                    audit::record(dir, entry(caller, "backbones.hub.ceiling", &id, json!({"ceiling": before.effective(now).id(), "until": before.until}), json!({"ceiling": after.ceiling.id(), "until": after.until}), "ok", &format!("hub {}", after.name)));
                    (200, json!({"ok": true, "hub": Hubs::view(&after, now)}))
                }
                Err(message) => error(404, "no_hub", message),
            }
        }
        ("POST", "/api/backbones/hubs/revoke") => {
            let id = text("id");
            match service.hubs.revoke(&id, now) {
                Some(before) => {
                    audit::record(dir, entry(caller, "backbones.hub.revoke", &id, Hubs::view(&before, now), json!({"state": "revoked"}), "ok", &format!("hub {}", before.name)));
                    (200, json!({"ok": true}))
                }
                None => error(404, "no_hub", "No such hub."),
            }
        }
        _ => error(404, "not_found", "Not found."),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::access::Kind;
    use crate::access::rows::{Levels, Row};
    use crate::hubs::server::tests::{pair, test_service};

    fn caller(levels: &[(Row, Level)]) -> Caller {
        let mut l = Levels::NONE;
        for (row, level) in levels {
            l.set(*row, *level);
        }
        Caller { kind: Kind::Session, account: "a1".into(), login: "morgan".into(), levels: l, last_second_factor_at: 0, ip: "198.51.100.4".into() }
    }

    fn owner() -> Caller {
        caller(&[(Row::Backbones, Level::Change), (Row::RemoteSettings, Level::Change), (Row::RemoteRestartFirmware, Level::Change), (Row::RemoteTerminal, Level::Change)])
    }

    fn post(service: &Arc<Service>, path: &str, body: Value, who: &Caller, now: u64) -> (u16, Value) {
        api_at(service, "POST", path, body.to_string().as_bytes(), who, now)
    }

    fn log(service: &Service) -> String {
        std::fs::read_to_string(service.dir.join(audit::FILE)).unwrap_or_default()
    }

    #[test]
    fn the_pairing_code_is_shown_once_and_audited_without_the_secret() {
        let (service, _) = test_service("api-pair", Some("127.0.0.1:0".parse().unwrap()));
        let (status, made) = post(&service, "/api/backbones/pairing", json!({"name": "nj02", "host": "localhost"}), &owner(), 1000);
        assert_eq!(status, 200, "{made}");
        let code = made["code"].as_str().unwrap();
        let secret = code.split(';').nth(3).unwrap();
        let (_, listed) = api_at(&service, "GET", "/api/backbones/hubs", &[], &owner(), 1001);
        assert!(!listed.to_string().contains(secret), "the list never shows the secret");
        assert_eq!(listed["pending"]["label"], "nj02");
        assert_eq!(listed["pending"]["madeBy"], "morgan");
        assert!(!log(&service).contains(secret), "the audit chain never has the secret");
        assert!(log(&service).contains("backbones.pairing.create"));
        // Revocable.
        assert_eq!(post(&service, "/api/backbones/pairing/cancel", json!({}), &owner(), 1002).0, 200);
        assert_eq!(post(&service, "/api/backbones/pairing/cancel", json!({}), &owner(), 1003).0, 404);
        assert!(api_at(&service, "GET", "/api/backbones/hubs", &[], &owner(), 1004).1["pending"].is_null());
    }

    #[test]
    fn a_raise_is_time_limited_by_default_and_audited_with_before_and_after() {
        let (service, _) = test_service("api-raise", Some("127.0.0.1:0".parse().unwrap()));
        let (id, _) = pair(&service, 1000);
        let (status, answer) = post(&service, "/api/backbones/hubs/ceiling", json!({"id": id, "level": "settings"}), &owner(), 2000);
        assert_eq!(status, 200, "{answer}");
        assert_eq!(answer["hub"]["ceiling"], "settings");
        assert_eq!(answer["hub"]["until"], 2000 + 3600, "the default is one hour");
        let text = log(&service);
        assert!(text.contains("backbones.hub.ceiling") && text.contains("\"ceiling\":\"read\"") && text.contains("\"ceiling\":\"settings\""), "{text}");
        // One day, and until lowered.
        let (_, day) = post(&service, "/api/backbones/hubs/ceiling", json!({"id": id, "level": "restart_firmware", "duration": "1d"}), &owner(), 2001);
        assert_eq!(day["hub"]["until"], 2001 + 86_400);
        let (_, forever) = post(&service, "/api/backbones/hubs/ceiling", json!({"id": id, "level": "everything", "duration": "until_lowered"}), &owner(), 2002);
        assert!(forever["hub"]["until"].is_null());
        assert_eq!(post(&service, "/api/backbones/hubs/ceiling", json!({"id": id, "level": "settings", "duration": "5y"}), &owner(), 2003).0, 400);
        // It lowers itself.
        post(&service, "/api/backbones/hubs/ceiling", json!({"id": id, "level": "settings"}), &owner(), 3000);
        let (_, list) = api_at(&service, "GET", "/api/backbones/hubs", &[], &owner(), 3000 + 3600);
        assert_eq!(list["hubs"][0]["ceiling"], "read");
        assert_eq!(list["hubs"][0]["effectiveCeiling"], "read");
        assert!(log(&service).contains("backbones.hub.ceiling.expired"));
    }

    #[test]
    fn nobody_raises_above_their_own_rights() {
        let (service, _) = test_service("api-escalate", Some("127.0.0.1:0".parse().unwrap()));
        let (id, _) = pair(&service, 1000);
        // An Admin of the defaults: remote settings and restart, no terminal.
        let admin = caller(&[(Row::Backbones, Level::Change), (Row::RemoteSettings, Level::Change), (Row::RemoteRestartFirmware, Level::Change)]);
        assert_eq!(post(&service, "/api/backbones/hubs/ceiling", json!({"id": id, "level": "restart_firmware"}), &admin, 2000).0, 200);
        let (status, answer) = post(&service, "/api/backbones/hubs/ceiling", json!({"id": id, "level": "everything"}), &admin, 2001);
        assert_eq!((status, answer["code"].as_str()), (403, Some("escalation")), "{answer}");
        assert_eq!(service.hubs.get(&id, 2002).unwrap().ceiling, Ceiling::RestartFirmware, "unchanged");
        assert!(log(&service).contains("needs change on remote_terminal"));
        // Someone who may only change backbones, and nothing remote, can lower and set read only but not raise.
        let plain = caller(&[(Row::Backbones, Level::Change)]);
        assert_eq!(post(&service, "/api/backbones/hubs/ceiling", json!({"id": id, "level": "settings"}), &plain, 2003).0, 403);
        assert_eq!(post(&service, "/api/backbones/hubs/ceiling", json!({"id": id, "level": "read"}), &plain, 2004).0, 200);
        assert_eq!(post(&service, "/api/backbones/hubs/ceiling", json!({"id": id, "level": "none"}), &plain, 2005).0, 200);
        // The list says what this person may raise to.
        let (_, list) = api_at(&service, "GET", "/api/backbones/hubs", &[], &plain, 2006);
        let may: Vec<(String, bool)> = list["ceilings"].as_array().unwrap().iter().map(|c| (c["id"].as_str().unwrap().to_string(), c["mayRaise"].as_bool().unwrap())).collect();
        assert_eq!(may, [("none".into(), true), ("read".into(), true), ("settings".into(), false), ("restart_firmware".into(), false), ("everything".into(), false)]);
    }

    #[test]
    fn revoking_ends_the_hub_and_is_audited() {
        let (service, _) = test_service("api-revoke", Some("127.0.0.1:0".parse().unwrap()));
        let (id, token) = pair(&service, 1000);
        let (status, _) = post(&service, "/api/backbones/hubs/revoke", json!({"id": id}), &owner(), 2000);
        assert_eq!(status, 200);
        assert_eq!(post(&service, "/api/backbones/hubs/revoke", json!({"id": id}), &owner(), 2001).0, 404);
        assert!(service.hubs.authenticate(&token, "203.0.113.9", 2002).is_err());
        assert!(log(&service).contains("backbones.hub.revoke"));
        // A revoked hub cannot be given a ceiling any more.
        assert_eq!(post(&service, "/api/backbones/hubs/ceiling", json!({"id": id, "level": "settings"}), &owner(), 2003).0, 404);
        // The list still shows it, as revoked, without any secret.
        let (_, list) = api_at(&service, "GET", "/api/backbones/hubs", &[], &owner(), 2004);
        assert_eq!(list["hubs"][0]["state"], "revoked");
        assert!(!list.to_string().contains(&token));
    }

    #[test]
    fn bad_requests_are_refused() {
        let (service, _) = test_service("api-bad", Some("127.0.0.1:0".parse().unwrap()));
        assert_eq!(api_at(&service, "POST", "/api/backbones/pairing", b"nope", &owner(), 1).0, 400);
        assert_eq!(post(&service, "/api/backbones/pairing", json!({"name": "nj02", "host": "bad host"}), &owner(), 1).0, 400);
        assert_eq!(post(&service, "/api/backbones/hubs/ceiling", json!({"id": "x", "level": "root"}), &owner(), 1).0, 400);
        assert_eq!(post(&service, "/api/backbones/hubs/ceiling", json!({"id": "x", "level": "read"}), &owner(), 1).0, 404);
        assert_eq!(api_at(&service, "GET", "/api/backbones/other", &[], &owner(), 1).0, 404);
    }
}
