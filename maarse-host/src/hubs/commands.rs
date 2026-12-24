//! Remote commands from a hub. The format is in `docs/reference/hub-feed.md`.
//!
//! A command is a JSON text signed by the hub's key. The backbone checks, in this order: the credential
//! (before this module is called), the size, the text, the credential id and the target backbone named in it,
//! its age (60 s), the signature, the nonce (never seen before), the action, and last of all the class of the
//! action against the ceiling of this hub. An unknown action, a refusal by the ceiling and everything that is run
//! (done or failed) is written to this server's audit chain with the hub user's name. A bad signature, a replay and
//! the rate limit are written without a person; a missing or malformed nonce or user is refused without an entry.

use super::{ActionClass, Ceiling, COMMAND_WINDOW_SECS, HubRecord, Hubs, from_hex};
use crate::audit::{self, Entry};
use ed25519_dalek::{Signature, VerifyingKey};
use serde_json::{Value, json};
use std::path::Path;

/// Prefix of the bytes a hub signs.
pub const SIGN_DOMAIN: &[u8] = b"maarse/hub-command/v1\n";
/// The longest command text accepted.
pub const MAX_COMMAND_BYTES: usize = 70 * 1024;

/// A failed action: an HTTP-like status and a sentence for the person.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Failure {
    pub status: u16,
    pub message: String,
}

impl Failure {
    /// A failure with this status and message.
    pub fn new(status: u16, message: impl Into<String>) -> Failure {
        Failure { status, message: message.into() }
    }
}

/// What the three classes of command actually do. The real one (`exec.rs`) calls the host functions the
/// dashboard routes call; the tests use a double. Nothing here is a new management feature.
pub trait Executor: Send + Sync {
    /// The settings text now (`settings.txt`).
    fn read_settings(&self) -> String;
    /// Saves new settings text (validated as the dashboard does) and restarts the server afterwards.
    fn save_settings(&self, text: &str, who: &str) -> Result<(), Failure>;
    /// Changes settings of a MeshCore gateway: `body` is `{"values": {...}, "trial": bool}`.
    fn gateway_config(&self, gateway: &str, body: &Value, who: &str) -> Result<Value, Failure>;
    /// Restarts the server after the answer has been sent.
    fn restart(&self, who: &str) -> Result<(), Failure>;
    /// Firmware of the Må:rse radios on this server: `op` is `check`, `update`, `confirm` or `stop`.
    fn radio_firmware(&self, op: &str, body: &Value, who: &str) -> Result<Value, Failure>;
    /// Firmware of a MeshCore gateway: `op` is `check`, `update`, `keep`, `revert` or `stop`.
    fn gateway_firmware(&self, gateway: &str, op: &str, body: &Value, who: &str) -> Result<Value, Failure>;
    /// One line on the terminal of a MeshCore gateway.
    fn gateway_terminal(&self, gateway: &str, line: &str, who: &str) -> Result<Value, Failure>;
}

/// The class of an action name, `None` for an action this backbone does not know.
pub fn class_of(action: &str) -> Option<ActionClass> {
    match action {
        "settings.set" | "gateway.config" => Some(ActionClass::Settings),
        "restart" | "radio.firmware" | "gateway.firmware" => Some(ActionClass::RestartFirmware),
        "gateway.terminal" => Some(ActionClass::Terminal),
        _ => None,
    }
}

/// The bytes a hub signs for a command text.
pub fn signing_bytes(command: &str) -> Vec<u8> {
    let mut bytes = SIGN_DOMAIN.to_vec();
    bytes.extend_from_slice(command.as_bytes());
    bytes
}

/// Settings text for the audit log: the value of every option that looks like a secret is hidden.
pub fn mask_settings(text: &str) -> String {
    text.lines().map(|line| {
        let t = line.trim();
        match t.split_once(char::is_whitespace) {
            Some((flag, _)) if ["pass", "key", "token", "secret", "psk", "pin"].iter().any(|w| flag.to_ascii_lowercase().contains(w)) => format!("{flag} ***"),
            _ => t.to_string(),
        }
    }).collect::<Vec<_>>().join("\n")
}

// Below the ceiling `everything` a remote `settings.set` may only touch these options. Deny by default: an option
// that is not named here (security, access, listening, hub feed, telemetry, observer and MQTT targets, block lists,
// paths, keys, anything that can delete data or cut the backbone off, and every option added later) needs `everything`.

/// Harmless options without a value.
pub const HARMLESS_SWITCHES: &[&str] = &["--no-browser", "--no-previews", "--no-bordercast"];
/// Harmless options with one value.
pub const HARMLESS_VALUES: &[&str] = &["--send-every", "--kiss-txdelay", "--kiss-persist", "--kiss-slottime"];

/// The settings of a MeshCore gateway that need only the ceiling `settings`: how the repeater sends and receives, and
/// its screen. Deny by default: Wi-Fi, the server tunnel, MQTT, the time server, passwords and PINs, the settings
/// API, what a server may do, regions, the frequency and every key added later need `everything`.
pub const HARMLESS_GATEWAY_KEYS: &[&str] = &[
    "tx", "rxdelay", "txdelay", "direct.txdelay", "advert.interval", "flood.advert.interval", "loop.detect", "agc.reset.interval",
    "radio.rxgain", "radio.fem.rxgain", "display.timeout",
];

/// Whether one settings line is an option that a limited hub may change: a listed switch without a value, or a
/// listed option with one value that does not start with `--`.
fn harmless(flag: &str, value: &str) -> bool {
    // A switch with a value would hand that value to the parser as an option of its own.
    (HARMLESS_SWITCHES.contains(&flag) && value.is_empty()) || (HARMLESS_VALUES.contains(&flag) && !value.is_empty() && !value.starts_with("--"))
}

/// The settings file a limited hub ends up with: every line of `stored` that is not a harmless option stays as it
/// is (also when the hub left it out), and the harmless options are those of `sent`. A line of `sent` that sets
/// anything else, unless it says exactly what is stored, is refused; the error names the option.
pub fn limited_settings(stored: &str, sent: &str) -> Result<String, String> {
    use crate::settings::{split_line, unmask_text};
    let is_option = |line: &&str| !line.trim().is_empty() && !line.trim().starts_with('#');
    let mut out: Vec<String> = stored.lines().filter(|l| !is_option(l) || !harmless(split_line(l).0, split_line(l).1)).map(str::to_string).collect();
    for line in unmask_text(sent, stored).lines().filter(is_option) {
        let (flag, value) = split_line(line);
        if harmless(flag, value) {
            out.push(line.trim().to_string());
        } else if !stored.lines().filter(is_option).any(|l| split_line(l) == (flag, value)) {
            return Err(flag.chars().take(40).collect());
        }
    }
    Ok(out.iter().map(|l| format!("{l}\n")).collect())
}

/// Everything the executor of one command needs about its place in the world.
pub struct Context<'a> {
    pub dir: &'a Path,
    pub hubs: &'a Hubs,
    pub exec: &'a dyn Executor,
    /// This backbone's node address (hex): a command names it, so it cannot be replayed at another backbone.
    pub address: &'a str,
    pub name: &'a str,
}

/// A refused command: status, code and message.
fn refusal(status: u16, code: &str, message: impl Into<String>) -> (u16, Value) {
    (status, json!({"ok": false, "code": code, "message": message.into()}))
}

/// The person named in a command (id cut to 64 characters, cleaned name); `None` if either is missing or empty.
fn user_of(command: &Value) -> Option<(String, String)> {
    let id: String = command["user"]["id"].as_str()?.chars().take(64).collect();
    let name = super::clean_name(command["user"]["name"].as_str()?, 64);
    (!id.is_empty() && !name.is_empty()).then_some((id, name))
}

/// Checks and runs one command. Returns the status and the reply payload (the server signs it).
pub fn run(cx: &Context, hub: &HubRecord, body: &[u8], ip: &str, now: u64) -> (u16, Value) {
    if body.len() > MAX_COMMAND_BYTES {
        return refusal(413, "too_large", "The command is too large.");
    }
    let Ok(envelope) = serde_json::from_slice::<Value>(body) else { return refusal(400, "bad_request", "Send the command as JSON.") };
    let (Some(command_text), Some(sig_hex)) = (envelope["command"].as_str(), envelope["sig"].as_str()) else {
        return refusal(400, "bad_request", "A command has the fields command and sig.");
    };
    let Ok(command) = serde_json::from_str::<Value>(command_text) else { return refusal(400, "bad_request", "The command is not JSON.") };
    // The credential id and the target backbone are part of what was signed.
    if command["v"] != 1 || command["hub"].as_str() != Some(hub.id.as_str()) || command["backbone"].as_str() != Some(cx.address) {
        return refusal(400, "wrong_target", "The command is not for this hub and this backbone.");
    }
    let Some(ts) = command["ts"].as_u64() else { return refusal(400, "bad_request", "The command has no time.") };
    if now.saturating_sub(ts) > COMMAND_WINDOW_SECS || ts > now + COMMAND_WINDOW_SECS {
        return refusal(403, "stale", format!("The command is older than {COMMAND_WINDOW_SECS} seconds (or from the future). Check the clocks."));
    }
    // The signature, with the hub key stored at pairing. A wrong signature is not logged as a person's attempt: nobody is known.
    let verified = from_hex(&hub.hub_key)
        .and_then(|k| <[u8; 32]>::try_from(k).ok())
        .and_then(|k| VerifyingKey::from_bytes(&k).ok())
        .zip(from_hex(sig_hex).and_then(|s| <[u8; 64]>::try_from(s).ok()))
        .is_some_and(|(key, sig)| key.verify_strict(&signing_bytes(command_text), &Signature::from_bytes(&sig)).is_ok());
    if !verified {
        audit::record(cx.dir, Entry {
            actor: format!("hub {}", hub.name), via: "hub".into(), ip: ip.into(), action: "remote.refused".into(), target: hub.id.clone(), outcome: "denied".into(),
            note: "bad signature".into(), ..Entry::default()
        });
        return refusal(403, "bad_signature", "The signature is not valid for this hub.");
    }
    let Some(nonce) = command["nonce"].as_str().filter(|n| (8..=64).contains(&n.len()) && n.chars().all(|c| c.is_ascii_alphanumeric())) else {
        return refusal(400, "bad_request", "The command needs a nonce of 8 to 64 letters and digits.");
    };
    if let Err(why) = cx.hubs.use_nonce(&hub.id, nonce, ts, now) {
        let (status, code, message) = if why == "replay" { (403, "replay", "This command was already used.") } else { (429, "rate", "Too many commands. Wait a minute.") };
        audit::record(cx.dir, Entry {
            actor: format!("hub {}", hub.name), via: "hub".into(), ip: ip.into(), action: "remote.refused".into(), target: hub.id.clone(), outcome: "denied".into(),
            note: code.into(), ..Entry::default()
        });
        return refusal(status, code, message);
    }
    let Some((user_id, user_name)) = user_of(&command) else { return refusal(400, "bad_request", "The command must name the person who gave it.") };
    // The name is the hub's claim: the backbone proves only the hub's key, and the log says so.
    let who = format!("hub {} states this was {user_name}", hub.name);
    let action = command["action"].as_str().unwrap_or("");
    let args = &command["args"];
    let Some(class) = class_of(action) else {
        audit_remote(cx, hub, &who, &user_id, action, "", Value::Null, Value::Null, "denied", "unknown action", ip);
        return refusal(400, "unknown_action", "This backbone does not know that action.");
    };
    // The second key: the ceiling this backbone has granted this hub, as it is right now.
    let ceiling = hub.effective(now);
    if ceiling < class.needs() {
        audit_remote(cx, hub, &who, &user_id, action, "", Value::Null, json!({"class": class.id()}), "denied", &format!("ceiling {} does not allow {}", ceiling.id(), class.id()), ip);
        let mut answer = refusal(403, "ceiling", format!("{} allows {} from this hub; this needs {}.", cx.name, ceiling_words(ceiling), ceiling_words(class.needs())));
        answer.1["ceiling"] = json!(ceiling.id());
        answer.1["needs"] = json!(class.needs().id());
        answer.1["class"] = json!(class.id());
        return answer;
    }
    // Below `everything` the settings are not replaced as a whole: only the harmless options change.
    let mut args = args.clone();
    if action == "settings.set" && ceiling < Ceiling::Everything
        && let Some(sent) = args["text"].as_str()
    {
        match limited_settings(&cx.exec.read_settings(), sent) {
            Ok(text) => args["text"] = json!(text),
            Err(option) => {
                let message = format!("{} lets this hub change only harmless options. {option} needs: {}.", cx.name, ceiling_words(Ceiling::Everything));
                audit_remote(cx, hub, &who, &user_id, action, "settings", Value::Null, json!({"option": option}), "denied", &message, ip);
                let mut answer = refusal(403, "protected_option", message);
                answer.1["ceiling"] = json!(ceiling.id());
                answer.1["needs"] = json!(Ceiling::Everything.id());
                return answer;
            }
        }
    }
    if action == "gateway.config" && ceiling < Ceiling::Everything
        && let Some(key) = args["values"].as_object().and_then(|values| values.keys().find(|k| !HARMLESS_GATEWAY_KEYS.contains(&k.as_str())))
    {
        let key: String = key.chars().take(48).collect();
        let message = format!("{} lets this hub change only harmless options. {key} needs: {}.", cx.name, ceiling_words(Ceiling::Everything));
        audit_remote(cx, hub, &who, &user_id, action, "gateway", Value::Null, json!({"option": key}), "denied", &message, ip);
        let mut answer = refusal(403, "protected_option", message);
        answer.1["ceiling"] = json!(ceiling.id());
        answer.1["needs"] = json!(Ceiling::Everything.id());
        return answer;
    }
    execute(cx, hub, &who, &user_id, action, &args, ip)
}

/// What a ceiling allows, in words for a refusal.
fn ceiling_words(c: Ceiling) -> &'static str {
    match c {
        Ceiling::None => "nothing",
        Ceiling::Read => "read only",
        Ceiling::Settings => "harmless settings",
        Ceiling::RestartFirmware => "harmless settings, restart and firmware",
        Ceiling::Everything => "everything, also the terminal",
    }
}

/// Writes one remote command to the audit log, naming the hub and the person the hub says gave it.
#[allow(clippy::too_many_arguments)]
fn audit_remote(cx: &Context, hub: &HubRecord, who: &str, user_id: &str, action: &str, target: &str, before: Value, after: Value, outcome: &str, note: &str, ip: &str) {
    let class = class_of(action);
    audit::record(cx.dir, Entry {
        actor: who.to_string(), via: "hub".into(), ip: ip.into(), action: format!("remote.{action}"), row: class.map(|c| c.row().id().to_string()),
        target: target.to_string(), before, after, outcome: outcome.into(), note: format!("hub {} ({}), person id {user_id}{}{note}", hub.name, hub.id, if note.is_empty() { "" } else { ": " }), ..Entry::default()
    });
}

/// The gateway id of a command; fails unless it is `g1` to `g99`.
fn gateway_of(args: &Value) -> Result<String, Failure> {
    let id = args["gateway"].as_str().unwrap_or("");
    let ok = id.strip_prefix('g').and_then(|n| n.parse::<u32>().ok()).is_some_and(|n| (1..=99).contains(&n) && id == format!("g{n}"));
    if ok { Ok(id.to_string()) } else { Err(Failure::new(400, "Name the gateway as g1 to g99.")) }
}

/// Does the action and writes the outcome to the audit log. A terminal command is logged as `mask_command`
/// leaves it, which does not hide every secret (not `maarse.set`). Answers 200 with the result, or the status
/// of the failure.
fn execute(cx: &Context, hub: &HubRecord, who: &str, user_id: &str, action: &str, args: &Value, ip: &str) -> (u16, Value) {
    // What the audit entry says before and after, and the result for the hub.
    let result: Result<(String, Value, Value, Value), Failure> = (|| match action {
        "settings.set" => {
            let text = args["text"].as_str().ok_or_else(|| Failure::new(400, "Send the new settings as args.text."))?;
            if text.len() > 64 * 1024 {
                return Err(Failure::new(413, "The settings are too large."));
            }
            let before = cx.exec.read_settings();
            cx.exec.save_settings(text, who)?;
            Ok(("settings".into(), json!({"settings": mask_settings(&before)}), json!({"settings": mask_settings(text)}), json!({"saved": true, "restarting": true})))
        }
        "gateway.config" => {
            let gateway = gateway_of(args)?;
            let result = cx.exec.gateway_config(&gateway, args, who)?;
            // The values may hold secrets: only the names go to the audit chain.
            let names: Vec<&String> = args["values"].as_object().map(|m| m.keys().collect()).unwrap_or_default();
            Ok((gateway, Value::Null, json!({"changed": names, "trial": args["trial"].as_bool().unwrap_or(false)}), result))
        }
        "restart" => {
            cx.exec.restart(who)?;
            Ok(("server".into(), Value::Null, json!({"restart": true}), json!({"restarting": true})))
        }
        "radio.firmware" => {
            let op = args["op"].as_str().unwrap_or("");
            if !["check", "update", "confirm", "stop"].contains(&op) {
                return Err(Failure::new(400, "op is check, update, confirm or stop."));
            }
            let result = cx.exec.radio_firmware(op, args, who)?;
            Ok(("radios".into(), Value::Null, json!({"op": op, "id": args["id"], "source": args["source"]}), result))
        }
        "gateway.firmware" => {
            let gateway = gateway_of(args)?;
            let op = args["op"].as_str().unwrap_or("");
            if !["check", "update", "keep", "revert", "stop"].contains(&op) {
                return Err(Failure::new(400, "op is check, update, keep, revert or stop."));
            }
            let result = cx.exec.gateway_firmware(&gateway, op, args, who)?;
            Ok((gateway, Value::Null, json!({"op": op}), result))
        }
        "gateway.terminal" => {
            let gateway = gateway_of(args)?;
            let line = args["command"].as_str().unwrap_or("").trim().to_string();
            let shown = crate::gateway_manage::mask_command(&line, &[]);
            let result = cx.exec.gateway_terminal(&gateway, &line, who)?;
            Ok((gateway, Value::Null, json!({"command": shown}), result))
        }
        _ => Err(Failure::new(400, "Unknown action.")),
    })();
    match result {
        Ok((target, before, after, answer)) => {
            audit_remote(cx, hub, who, user_id, action, &target, before, after, "ok", "", ip);
            (200, json!({"ok": true, "action": action, "result": answer}))
        }
        Err(failure) => {
            audit_remote(cx, hub, who, user_id, action, "", Value::Null, json!({"args": summarize(args)}), "failed", &failure.message, ip);
            let mut answer = refusal(failure.status, "failed", failure.message);
            answer.0 = failure.status;
            answer
        }
    }
}

/// The argument names of a failed command, for the audit chain (values may hold secrets).
fn summarize(args: &Value) -> Value {
    json!(args.as_object().map(|m| m.keys().cloned().collect::<Vec<_>>()).unwrap_or_default())
}

/// Builds and signs a command, as the hub does. Used by the tests and written down for package 3B.
#[cfg(test)]
pub fn sign_command(key: &ed25519_dalek::SigningKey, command: &Value) -> Value {
    use ed25519_dalek::Signer;
    let text = command.to_string();
    let sig = key.sign(&signing_bytes(&text));
    json!({"command": text, "sig": crate::hubs::hex(&sig.to_bytes())})
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use crate::hubs::hex;
    use ed25519_dalek::SigningKey;
    use std::sync::Mutex;

    /// Records what was asked; answers fine.
    #[derive(Default)]
    pub struct Double {
        pub calls: Mutex<Vec<String>>,
        pub settings: Mutex<String>,
        pub fail: bool,
    }

    impl Executor for Double {
        fn read_settings(&self) -> String {
            self.settings.lock().unwrap().clone()
        }
        fn save_settings(&self, text: &str, who: &str) -> Result<(), Failure> {
            self.calls.lock().unwrap().push(format!("settings by {who}"));
            if self.fail {
                return Err(Failure::new(400, "invalid option in settings"));
            }
            *self.settings.lock().unwrap() = text.to_string();
            Ok(())
        }
        fn gateway_config(&self, gateway: &str, _body: &Value, who: &str) -> Result<Value, Failure> {
            self.calls.lock().unwrap().push(format!("config {gateway} by {who}"));
            Ok(json!({"ok": true}))
        }
        fn restart(&self, who: &str) -> Result<(), Failure> {
            self.calls.lock().unwrap().push(format!("restart by {who}"));
            Ok(())
        }
        fn radio_firmware(&self, op: &str, _body: &Value, who: &str) -> Result<Value, Failure> {
            self.calls.lock().unwrap().push(format!("radio firmware {op} by {who}"));
            Ok(json!({"ok": true}))
        }
        fn gateway_firmware(&self, gateway: &str, op: &str, _body: &Value, who: &str) -> Result<Value, Failure> {
            self.calls.lock().unwrap().push(format!("gateway firmware {gateway} {op} by {who}"));
            Ok(json!({"ok": true}))
        }
        fn gateway_terminal(&self, gateway: &str, line: &str, who: &str) -> Result<Value, Failure> {
            self.calls.lock().unwrap().push(format!("terminal {gateway} {line} by {who}"));
            Ok(json!({"ok": true, "output": "done"}))
        }
    }

    pub const ADDRESS: &str = "0123456789abcdef0123456789abcdef";

    pub struct Fixture {
        pub dir: std::path::PathBuf,
        pub hubs: Hubs,
        pub double: Double,
        pub id: String,
        pub key: SigningKey,
    }

    impl Fixture {
        pub fn new(name: &str) -> Fixture {
            let dir = std::env::temp_dir().join(format!("maarse-hubcmd-{name}-{}", std::process::id()));
            let _ = std::fs::remove_dir_all(&dir);
            std::fs::create_dir_all(&dir).unwrap();
            let hubs = Hubs::new(&dir);
            let key = SigningKey::from_bytes(&[7u8; 32]);
            let (id, _) = hubs.add_hub("aarhus", "nj02", &hex(&key.verifying_key().to_bytes()), "morgan", "203.0.113.9", 1000).unwrap();
            Fixture { dir, hubs, double: Double::default(), id, key }
        }

        pub fn command(&self, action: &str, args: Value, nonce: &str, ts: u64) -> Value {
            json!({"v": 1, "hub": self.id, "backbone": ADDRESS, "nonce": nonce, "ts": ts, "action": action, "args": args, "user": {"id": "u1", "name": "morgan"}})
        }

        pub fn send(&self, body: &Value, now: u64) -> (u16, Value) {
            let hub = self.hubs.get(&self.id, now).unwrap();
            let cx = Context { dir: &self.dir, hubs: &self.hubs, exec: &self.double, address: ADDRESS, name: "nj02" };
            run(&cx, &hub, body.to_string().as_bytes(), "203.0.113.9", now)
        }

        pub fn do_(&self, action: &str, args: Value, nonce: &str, now: u64) -> (u16, Value) {
            self.send(&sign_command(&self.key, &self.command(action, args, nonce, now)), now)
        }

        pub fn calls(&self) -> Vec<String> {
            self.double.calls.lock().unwrap().clone()
        }

        pub fn audit_text(&self) -> String {
            std::fs::read_to_string(self.dir.join(audit::FILE)).unwrap_or_default()
        }
    }

    const NOW: u64 = 5000;

    #[test]
    fn the_default_ceiling_refuses_every_class() {
        let f = Fixture::new("read");
        for (i, (action, args)) in [
            ("settings.set", json!({"text": "--no-browser"})), ("gateway.config", json!({"gateway": "g1", "values": {"a": 1}})), ("restart", json!({})),
            ("radio.firmware", json!({"op": "check"})), ("gateway.firmware", json!({"gateway": "g1", "op": "check"})), ("gateway.terminal", json!({"gateway": "g1", "command": "ver"})),
        ].into_iter().enumerate() {
            let (status, answer) = f.do_(action, args, &format!("nonce{i:04}xx"), NOW);
            assert_eq!(status, 403, "{action}: {answer}");
            assert_eq!(answer["code"], "ceiling", "{action}");
            assert_eq!(answer["ceiling"], "read");
        }
        assert!(f.calls().is_empty(), "nothing ran: {:?}", f.calls());
        assert!(f.audit_text().contains("remote.settings.set"), "refusals are logged too");
    }

    #[test]
    fn each_ceiling_allows_exactly_its_classes() {
        // (ceiling, settings, restart_firmware, terminal)
        let table = [
            (Ceiling::None, false, false, false), (Ceiling::Read, false, false, false), (Ceiling::Settings, true, false, false),
            (Ceiling::RestartFirmware, true, true, false), (Ceiling::Everything, true, true, true),
        ];
        for (level, settings, restart, terminal) in table {
            let f = Fixture::new(&format!("level-{}", level.id()));
            f.hubs.set_ceiling(&f.id, level, None, NOW).unwrap();
            let ok = |action: &str, args: Value, n: &str| f.do_(action, args, n, NOW).0 == 200;
            assert_eq!(ok("settings.set", json!({"text": "--no-browser"}), "aaaaaaaa1"), settings, "settings at {}", level.id());
            assert_eq!(ok("gateway.config", json!({"gateway": "g2", "values": {"tx": 14}}), "aaaaaaaa2"), settings, "gateway config at {}", level.id());
            assert_eq!(ok("restart", json!({}), "aaaaaaaa3"), restart, "restart at {}", level.id());
            assert_eq!(ok("radio.firmware", json!({"op": "update"}), "aaaaaaaa4"), restart, "radio firmware at {}", level.id());
            assert_eq!(ok("gateway.firmware", json!({"gateway": "g1", "op": "update"}), "aaaaaaaa5"), restart, "gateway firmware at {}", level.id());
            assert_eq!(ok("gateway.terminal", json!({"gateway": "g1", "command": "ver"}), "aaaaaaaa6"), terminal, "terminal at {}", level.id());
            let ran = f.calls().len();
            assert_eq!(ran, [settings, settings, restart, restart, restart, terminal].iter().filter(|b| **b).count(), "calls at {}: {:?}", level.id(), f.calls());
        }
    }

    #[test]
    fn below_everything_settings_change_only_harmless_options() {
        let stored = "# mine\n--require-key\n--mqtt-pass secret\n--send-every 6\n--no-browser\n";
        for (i, level) in [Ceiling::Settings, Ceiling::RestartFirmware].into_iter().enumerate() {
            let f = Fixture::new(&format!("harmless-{i}"));
            f.hubs.set_ceiling(&f.id, level, None, NOW).unwrap();
            *f.double.settings.lock().unwrap() = stored.into();
            let refused = [
                "--observe-to 10.0.0.9:1", "--mqtt x:1883", "--mqtt-pass other", "--hub-feed off", "--block 10.0.0.1", "--wintun evil.dll",
                "--issuer-key /tmp/k", "--peer 10.0.0.2:4242", "--http 0.0.0.0:80", "--data /tmp", "--a-future-option",
                // A switch with a value would hide a second option in the value.
                "--no-previews --require-key", "--no-previews --public-map", "--send-every --public-map",
            ];
            for (n, line) in refused.into_iter().enumerate() {
                let (status, answer) = f.do_("settings.set", json!({"text": format!("--no-browser\n{line}\n")}), &format!("refused{n:04}"), NOW);
                assert_eq!((status, answer["code"].as_str(), answer["needs"].as_str()), (403, Some("protected_option"), Some("everything")), "{line}: {answer}");
            }
            assert!(f.calls().is_empty(), "{:?}", f.calls());
            assert_eq!(f.double.settings.lock().unwrap().as_str(), stored, "nothing changed");
            assert!(f.audit_text().contains("needs: everything") && !f.audit_text().contains("secret"), "{}", f.audit_text());
            // Harmless options are replaced; everything else stays, also when the hub leaves it out.
            assert_eq!(f.do_("settings.set", json!({"text": "--send-every 2\n--require-key\n--mqtt-pass ********\n"}), "allowed0001", NOW).0, 200);
            assert_eq!(f.double.settings.lock().unwrap().as_str(), "# mine\n--require-key\n--mqtt-pass secret\n--send-every 2\n");
        }
        // Negative control: `everything` replaces the whole file.
        let f = Fixture::new("harmless-all");
        f.hubs.set_ceiling(&f.id, Ceiling::Everything, None, NOW).unwrap();
        *f.double.settings.lock().unwrap() = stored.into();
        assert_eq!(f.do_("settings.set", json!({"text": "--block 10.0.0.1\n"}), "allowed0001", NOW).0, 200);
        assert_eq!(f.double.settings.lock().unwrap().as_str(), "--block 10.0.0.1\n");
    }

    #[test]
    fn below_everything_gateway_settings_change_only_harmless_fields() {
        for (i, level) in [Ceiling::Settings, Ceiling::RestartFirmware].into_iter().enumerate() {
            let f = Fixture::new(&format!("gwfields-{i}"));
            f.hubs.set_ceiling(&f.id, level, None, NOW).unwrap();
            let refused = [
                "wifi.ssid", "wifi.pwd", "wifi.password", "wifi.hostname", "tunnel.enabled", "tunnel.host", "tunnel.port", "tunnel.token", "tunnel.pin",
                "mqtt.enabled", "mqtt.owner", "mqtt1.server", "mqtt4.password", "mqtt2.token", "ntp.server", "password", "guest.password", "api.enabled",
                "ota.allow_remote", "server_may_set_radio", "portal.autostart", "radio", "regions", "repeat", "settings", "trial", "a.future.key", "TX",
            ];
            for (n, key) in refused.into_iter().enumerate() {
                // Also beside a harmless field: the whole command is refused.
                let args = json!({"gateway": "g1", "values": {"tx": 14, key: "hunter2"}, "trial": true});
                let (status, answer) = f.do_("gateway.config", args, &format!("refused{n:04}"), NOW);
                assert_eq!((status, answer["code"].as_str(), answer["needs"].as_str()), (403, Some("protected_option"), Some("everything")), "{key}: {answer}");
            }
            assert!(f.calls().is_empty(), "{:?}", f.calls());
            assert!(f.audit_text().contains("needs: everything") && !f.audit_text().contains("hunter2"), "{}", f.audit_text());
            // Control: the harmless fields pass at the same ceiling.
            let values: serde_json::Map<String, Value> = HARMLESS_GATEWAY_KEYS.iter().map(|k| (k.to_string(), json!(1))).collect();
            assert_eq!(f.do_("gateway.config", json!({"gateway": "g1", "values": values}), "allowed0001", NOW).0, 200);
            assert_eq!(f.calls().len(), 1);
        }
        // Control: `everything` changes the Wi-Fi.
        let f = Fixture::new("gwfields-all");
        f.hubs.set_ceiling(&f.id, Ceiling::Everything, None, NOW).unwrap();
        assert_eq!(f.do_("gateway.config", json!({"gateway": "g1", "values": {"wifi.pwd": "hunter2hunter2"}}), "allowed0001", NOW).0, 200);
        assert_eq!(f.calls().len(), 1);
    }

    #[test]
    fn a_refusal_says_which_key_refused() {
        let f = Fixture::new("which");
        f.hubs.set_ceiling(&f.id, Ceiling::Settings, None, NOW).unwrap();
        let (status, answer) = f.do_("restart", json!({}), "nonce0001x", NOW);
        assert_eq!(status, 403);
        assert_eq!(answer["code"], "ceiling");
        assert_eq!(answer["needs"], "restart_firmware");
        assert_eq!(answer["ceiling"], "settings");
        assert!(answer["message"].as_str().unwrap().contains("nj02 allows harmless settings from this hub"), "{answer}");
    }

    #[test]
    fn a_time_limited_raise_stops_working_when_it_runs_out() {
        let f = Fixture::new("limit");
        f.hubs.set_ceiling(&f.id, Ceiling::Everything, Some(3600), NOW).unwrap();
        assert_eq!(f.do_("gateway.terminal", json!({"gateway": "g1", "command": "ver"}), "nonce0001x", NOW + 3599).0, 200);
        let (status, answer) = f.do_("gateway.terminal", json!({"gateway": "g1", "command": "ver"}), "nonce0002x", NOW + 3600);
        assert_eq!((status, answer["code"].as_str()), (403, Some("ceiling")), "{answer}");
        // Read only now, so even settings are refused.
        assert_eq!(f.do_("settings.set", json!({"text": ""}), "nonce0003x", NOW + 3601).0, 403);
    }

    #[test]
    fn a_replayed_command_is_refused() {
        let f = Fixture::new("replay");
        f.hubs.set_ceiling(&f.id, Ceiling::Settings, None, NOW).unwrap();
        let signed = sign_command(&f.key, &f.command("settings.set", json!({"text": "--no-browser"}), "onceonlyxx", NOW));
        assert_eq!(f.send(&signed, NOW).0, 200);
        let (status, answer) = f.send(&signed, NOW + 1);
        assert_eq!((status, answer["code"].as_str()), (403, Some("replay")));
        assert_eq!(f.calls().len(), 1, "executed once");
        // Negative control: a fresh nonce is fine.
        assert_eq!(f.do_("settings.set", json!({"text": "--no-browser"}), "otheronceXX", NOW + 2).0, 200);
    }

    #[test]
    fn an_old_or_future_command_is_refused() {
        let f = Fixture::new("old");
        f.hubs.set_ceiling(&f.id, Ceiling::Settings, None, NOW).unwrap();
        let old = sign_command(&f.key, &f.command("settings.set", json!({"text": "--no-browser"}), "oldoldoldx", NOW - 61));
        assert_eq!(f.send(&old, NOW).1["code"], "stale");
        let future = sign_command(&f.key, &f.command("settings.set", json!({"text": "--no-browser"}), "futurefutu", NOW + 61));
        assert_eq!(f.send(&future, NOW).1["code"], "stale");
        assert!(f.calls().is_empty());
        // Negative control: right at the edge of the window.
        let edge = sign_command(&f.key, &f.command("settings.set", json!({"text": "--no-browser"}), "edgeedgeed", NOW - 60));
        assert_eq!(f.send(&edge, NOW).0, 200);
        // A refused old command did not use its nonce up.
        assert_eq!(f.hubs.use_nonce(&f.id, "oldoldoldx", NOW, NOW), Ok(()));
    }

    #[test]
    fn a_bad_signature_a_wrong_hub_and_a_wrong_backbone_are_refused() {
        let f = Fixture::new("sig");
        f.hubs.set_ceiling(&f.id, Ceiling::Everything, None, NOW).unwrap();
        let other = SigningKey::from_bytes(&[9u8; 32]);
        let forged = sign_command(&other, &f.command("restart", json!({}), "forgedforg", NOW));
        assert_eq!(f.send(&forged, NOW).1["code"], "bad_signature");
        // Changed after signing.
        let mut tampered = sign_command(&f.key, &f.command("settings.set", json!({"text": "--no-browser"}), "tamperedxx", NOW));
        tampered["command"] = json!(tampered["command"].as_str().unwrap().replace("--no-browser", "--aaa"));
        assert_eq!(f.send(&tampered, NOW).1["code"], "bad_signature");
        // Signed for another hub credential or another backbone.
        let mut elsewhere = f.command("restart", json!({}), "elsewherex", NOW);
        elsewhere["hub"] = json!("hother");
        assert_eq!(f.send(&sign_command(&f.key, &elsewhere), NOW).1["code"], "wrong_target");
        let mut elsewhere = f.command("restart", json!({}), "elsewhery", NOW);
        elsewhere["backbone"] = json!("ffffffffffffffffffffffffffffffff");
        assert_eq!(f.send(&sign_command(&f.key, &elsewhere), NOW).1["code"], "wrong_target");
        assert!(f.calls().is_empty());
        // Negative control: the real thing works.
        assert_eq!(f.do_("restart", json!({}), "realrealre", NOW).0, 200);
    }

    #[test]
    fn unknown_actions_and_missing_names_are_refused() {
        let f = Fixture::new("unknown");
        f.hubs.set_ceiling(&f.id, Ceiling::Everything, None, NOW).unwrap();
        assert_eq!(f.do_("erase.everything", json!({}), "nonce0001x", NOW).1["code"], "unknown_action");
        assert_eq!(f.do_("gateway.terminal", json!({"gateway": "../x", "command": "ver"}), "nonce0002x", NOW).0, 400);
        assert_eq!(f.do_("radio.firmware", json!({"op": "wipe"}), "nonce0003x", NOW).0, 400);
        let mut nameless = f.command("restart", json!({}), "nonce0004x", NOW);
        nameless["user"] = json!({"id": "", "name": ""});
        assert_eq!(f.send(&sign_command(&f.key, &nameless), NOW).1["code"], "bad_request");
        assert!(f.calls().is_empty(), "{:?}", f.calls());
    }

    #[test]
    fn a_revoked_credential_has_no_ceiling_left() {
        let f = Fixture::new("revoked");
        f.hubs.set_ceiling(&f.id, Ceiling::Everything, None, NOW).unwrap();
        f.hubs.revoke(&f.id, NOW).unwrap();
        let (status, answer) = f.do_("restart", json!({}), "nonce0001x", NOW);
        assert_eq!((status, answer["code"].as_str()), (403, Some("ceiling")), "{answer}");
        assert!(f.calls().is_empty());
    }

    #[test]
    fn executed_commands_are_on_the_audit_chain_with_the_hub_user() {
        let f = Fixture::new("audit");
        f.hubs.set_ceiling(&f.id, Ceiling::Everything, None, NOW).unwrap();
        *f.double.settings.lock().unwrap() = "--modem-key oldsecret\n--tun".into();
        assert_eq!(f.do_("settings.set", json!({"text": "--modem-key newsecret\n--tun\n--peer 10.0.0.2:4242"}), "nonce0001x", NOW).0, 200);
        assert_eq!(f.do_("gateway.terminal", json!({"gateway": "g3", "command": "set wifi.pass hunter2"}), "nonce0002x", NOW).0, 200);
        assert_eq!(f.do_("gateway.firmware", json!({"gateway": "g1", "op": "update"}), "nonce0003x", NOW).0, 200);
        assert_eq!(f.do_("restart", json!({}), "nonce0004x", NOW).0, 200);
        let log = f.audit_text();
        for needle in ["remote.settings.set", "remote.gateway.terminal", "remote.gateway.firmware", "remote.restart", "hub aarhus states this was morgan", "remote_settings", "remote_terminal", "remote_restart_firmware"] {
            assert!(log.contains(needle), "{needle} is missing from the audit chain:\n{log}");
        }
        // Before and after of the settings are there, secrets hidden.
        assert!(log.contains("--peer 10.0.0.2:4242") && log.contains("--modem-key ***"), "{log}");
        assert!(!log.contains("oldsecret") && !log.contains("newsecret"), "secrets stay out of the audit chain:\n{log}");
        // The terminal line is masked in the log too.
        assert!(!log.contains("hunter2"), "{log}");
        // The chain verifies.
        assert_eq!(audit::log_for(&f.dir).verify()["ok"], true);
    }

    #[test]
    fn a_failed_action_is_audited_as_failed_and_the_hub_is_told() {
        let mut f = Fixture::new("failed");
        f.double.fail = true;
        f.hubs.set_ceiling(&f.id, Ceiling::Everything, None, NOW).unwrap();
        let (status, answer) = f.do_("settings.set", json!({"text": "not an option"}), "nonce0001x", NOW);
        assert_eq!(status, 400);
        assert_eq!(answer["ok"], false);
        assert!(f.audit_text().contains("\"outcome\":\"failed\""), "{}", f.audit_text());
    }

    #[test]
    fn mask_settings_hides_secret_values_only() {
        assert_eq!(mask_settings("--tun\n--peer 1.2.3.4:5\n--modem-key abc\n--mqtt-pass x\n--observe-allow 00"), "--tun\n--peer 1.2.3.4:5\n--modem-key ***\n--mqtt-pass ***\n--observe-allow 00");
    }
}
