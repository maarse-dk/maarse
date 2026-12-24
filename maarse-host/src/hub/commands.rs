//! Commands from this hub to a connected backbone (`POST /api/connected/command`, format in
//! `docs/reference/hub-feed.md`).
//!
//! Two keys must both turn. The first is checked here: the person's groups **on that backbone** hold the function row
//! of the action and the matching `remote_*` row, and the session has a fresh 2FA code. The second is the ceiling the
//! backbone has granted this hub; only the backbone checks it, whatever this hub believes. Every attempt is written
//! to this server's audit chain with the person's name; `masked` says what it keeps of the values.

use super::{Hub, unix_now};
use crate::access::rows::{Level, Levels, Row};
use crate::access::{Caller, Kind};
use crate::audit::{self, Entry};
use crate::hubs::commands::{MAX_COMMAND_BYTES, class_of, mask_settings};
use crate::hubs::random_hex;
use serde_json::{Map, Value, json};
use std::sync::Arc;

// It is the row the same function needs on a server's own dashboard.

/// The actions this hub can ask a backbone for, each with the function row `may_ask` demands of the person.
pub const ACTIONS: &[(&str, Row)] = &[
    ("settings.set", Row::ServerSettings),
    ("gateway.config", Row::GatewayTerminal),
    ("restart", Row::ServerSettings),
    ("radio.firmware", Row::RadioFirmware),
    ("gateway.firmware", Row::GatewayFirmware),
    ("gateway.terminal", Row::GatewayTerminal),
];

/// The first key: `levels` are the person's rights on the target backbone.
pub fn may_ask(levels: &Levels, action: &str) -> bool {
    let function = ACTIONS.iter().find(|(a, _)| *a == action).map(|(_, row)| *row);
    let (Some(function), Some(class)) = (function, class_of(action)) else { return false };
    levels.get(Row::Backbones) >= Level::View && levels.get(function) >= Level::Change && levels.get(class.row()) >= Level::Change
}

/// Per action, whether this person may ask: the page greys out what they may not. A token never may.
pub fn may_ask_all(caller: &Caller, levels: &Levels) -> Value {
    Value::Object(ACTIONS.iter().map(|(a, _)| (a.to_string(), json!(caller.kind == Kind::Session && may_ask(levels, a)))).collect::<Map<_, _>>())
}

/// What the audit chain keeps of the arguments. A terminal command goes through `mask_command` without the
/// schema's secret keys, so not every secret is hidden (not `maarse.set`).
fn masked(action: &str, args: &Value) -> Value {
    let text = |key: &str| args[key].as_str().unwrap_or("").chars().take(200).collect::<String>();
    match action {
        "settings.set" => json!({"settings": mask_settings(args["text"].as_str().unwrap_or(""))}),
        "gateway.config" => json!({"gateway": text("gateway"), "changed": args["values"].as_object().map(|m| m.keys().cloned().collect::<Vec<_>>()).unwrap_or_default(), "trial": args["trial"] == true}),
        "gateway.terminal" => json!({"gateway": text("gateway"), "command": crate::gateway_manage::mask_command(&text("command"), &[])}),
        "radio.firmware" => json!({"op": text("op"), "id": args["id"], "source": args["source"]}),
        "gateway.firmware" => json!({"gateway": text("gateway"), "op": text("op")}),
        _ => Value::Null,
    }
}

/// The audit line of a command: who, from where, which action, on which backbone and with what outcome.
fn entry(caller: &Caller, action: &str, target: &str, after: Value, outcome: &str, note: String) -> Entry {
    Entry {
        actor: caller.login.clone(), via: "session".into(), ip: caller.ip.clone(), action: format!("hub.command.{action}"),
        row: class_of(action).map(|c| c.row().id().to_string()), target: target.into(), after, outcome: outcome.into(), note, ..Entry::default()
    }
}

/// A refusal by this hub: `{error, code}` with its status.
fn error(status: u16, code: &str, message: impl Into<String>) -> (u16, Value) {
    (status, json!({"error": message.into(), "code": code}))
}

/// Whether `send` reports a failure with this code as `not_sent` rather than `unknown`.
fn not_sent(code: &str) -> bool {
    matches!(code, "no_backbone" | "refused" | "unreachable" | "certificate")
}

/// Checks the first key, sends the command and reports what is known. A refusal by this hub is an error status (400,
/// 403, 404, 413 or 503); once the command has been tried the answer is 200 with `outcome` `done`, `refused`, `not_sent` or `unknown`.
pub fn send(hub: &Arc<Hub>, caller: &Caller, id: &str, action: &str, args: &Value, now: u64) -> (u16, Value) {
    if class_of(action).is_none() || !ACTIONS.iter().any(|(a, _)| *a == action) {
        return error(400, "unknown_action", "This hub does not know that action.");
    }
    if caller.kind != Kind::Session {
        return error(403, "token_cannot", "An API token cannot do that.");
    }
    let dir = &hub.dir;
    let levels = crate::access::levels_on_backbone(dir, caller, id);
    let Some((credential, address, name)) = hub.command_target(id).filter(|_| levels.get(Row::Backbones) >= Level::View) else {
        return error(404, "no_backbone", "No such backbone.");
    };
    let target = format!("{name} ({id})");
    if !may_ask(&levels, action) {
        audit::record(dir, entry(caller, action, &target, Value::Null, "denied", "the person's groups on this backbone do not allow it".into()));
        return error(403, "forbidden", "Your groups on that backbone do not allow this.");
    }
    if !caller.code_is_fresh(now) {
        audit::record(dir, entry(caller, action, &target, Value::Null, "denied", "fresh 2FA code needed".into()));
        return error(403, "step_up_required", "A fresh 2FA code is needed for this.");
    }
    let args = if args.is_object() { args.clone() } else { json!({}) };
    let command = json!({
        // The clock of the computer, not `now` of the page: the backbone allows 60 seconds.
        "v": 1, "hub": credential, "backbone": address, "nonce": random_hex(16), "ts": unix_now(), "action": action, "args": args,
        "user": {"id": caller.account, "name": caller.login},
    })
    .to_string();
    // The backbone takes 70 KB for the command and its signature together.
    if json!({"command": command, "sig": "0".repeat(128)}).to_string().len() > MAX_COMMAND_BYTES {
        return error(413, "too_large", "That is too large to send to another backbone.");
    }
    // Nothing dangerous leaves this hub when it cannot be written down first.
    if !audit::try_record(dir, entry(caller, action, &target, masked(action, &args), "allowed", "sending".into())) {
        return error(503, "audit_unavailable", "The audit log cannot be written, so dangerous actions are stopped. Check the disk of the server.");
    }
    let (outcome, body) = match hub.post_command(id, &command) {
        Ok((200, reply)) if reply["ok"] == true => ("done", json!({"ok": true, "result": reply["result"]})),
        Ok((_, reply)) => ("refused", json!({"ok": false, "code": reply["code"], "message": reply["message"], "ceiling": reply["ceiling"], "needs": reply["needs"]})),
        Err(f) if not_sent(&f.code) => ("not_sent", json!({"ok": false, "code": f.code, "message": f.message})),
        Err(f) => ("unknown", json!({"ok": false, "code": f.code, "message": f.message})),
    };
    let (result, note) = match outcome {
        "done" => ("ok", "the backbone accepted it".to_string()),
        "refused" => ("denied", format!("the backbone refused: {}", body["message"].as_str().unwrap_or(""))),
        "not_sent" => ("failed", format!("not sent: {}", body["message"].as_str().unwrap_or(""))),
        _ => ("failed", format!("no usable answer, it may have been done: {}", body["message"].as_str().unwrap_or(""))),
    };
    audit::record(dir, entry(caller, action, &target, Value::Null, result, note));
    let mut body = body;
    body["outcome"] = json!(outcome);
    body["backbone"] = json!(name);
    (200, body)
}
