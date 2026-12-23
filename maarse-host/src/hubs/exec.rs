//! What a remote command really does: the same host functions the dashboard routes call. Nothing here is a new
//! management feature; a command is a dashboard action done on behalf of a person on a hub.

use super::commands::{Executor, Failure};
use crate::gateway_manage::{self, Caller};
use serde_json::{Value, json};
use std::path::PathBuf;
use std::time::Duration;

/// Carries out hub commands on this server; `dir` is its data folder.
pub struct RealExecutor {
    pub dir: PathBuf,
}

/// A route's status and body as the result of a command: a success status gives the body, anything else a failure with the route's message.
fn answer(status: u16, body: Value) -> Result<Value, Failure> {
    if (200..300).contains(&status) {
        Ok(body)
    } else {
        Err(Failure::new(status, body["error"].as_str().or_else(|| body["message"].as_str()).unwrap_or("The action failed.")))
    }
}

/// Restarts the server a moment after the answer has gone out (the dashboard does the same after saving settings).
fn restart_soon() {
    std::thread::spawn(|| {
        std::thread::sleep(Duration::from_millis(800));
        crate::settings::restart();
    });
}

impl Executor for RealExecutor {
    /// The settings text of this server.
    fn read_settings(&self) -> String {
        crate::settings::load(&self.dir)
    }

    /// Saves new settings text and restarts the server shortly after.
    fn save_settings(&self, text: &str, who: &str) -> Result<(), Failure> {
        crate::settings::save(&self.dir, text).map_err(|e| Failure::new(400, e))?;
        crate::debug::push("admin", json!({"op": "settings saved from a hub, restarting", "who": who}));
        restart_soon();
        Ok(())
    }

    /// Changes gateway settings through the same route as the dashboard.
    fn gateway_config(&self, gateway: &str, body: &Value, who: &str) -> Result<Value, Failure> {
        let path = format!("/api/meshcore/gateway/{gateway}/config");
        let (status, answer_body) = gateway_manage::handle(&self.dir, "PUT", &path, "", body, &Caller { ip: &format!("hub:{who}") });
        answer(status, answer_body)
    }

    /// Restarts the server shortly after the answer is sent.
    fn restart(&self, who: &str) -> Result<(), Failure> {
        crate::debug::push("admin", json!({"op": "restart requested from a hub", "who": who}));
        restart_soon();
        Ok(())
    }

    /// A radio firmware action through the `/api/firmware` routes.
    fn radio_firmware(&self, op: &str, body: &Value, _who: &str) -> Result<Value, Failure> {
        let path = format!("/api/firmware/{op}");
        let bytes = body.to_string();
        let Some((status, text)) = crate::fwupdate::api("POST", &path, "", bytes.as_bytes()) else { return Err(Failure::new(404, "Unknown firmware action.")) };
        let code = status.split_whitespace().next().and_then(|s| s.parse::<u16>().ok()).unwrap_or(500);
        answer(code, serde_json::from_str(&text).unwrap_or(Value::Null))
    }

    /// A gateway firmware action through the same route as the dashboard.
    fn gateway_firmware(&self, gateway: &str, op: &str, body: &Value, who: &str) -> Result<Value, Failure> {
        let path = format!("/api/meshcore/gateway/{gateway}/firmware/{op}");
        let (status, answer_body) = gateway_manage::handle(&self.dir, "POST", &path, "", body, &Caller { ip: &format!("hub:{who}") });
        answer(status, answer_body)
    }

    /// One terminal line to a gateway through the same route as the dashboard.
    fn gateway_terminal(&self, gateway: &str, line: &str, who: &str) -> Result<Value, Failure> {
        let path = format!("/api/meshcore/gateway/{gateway}/terminal");
        let (status, answer_body) = gateway_manage::handle(&self.dir, "POST", &path, "", &json!({"command": line}), &Caller { ip: &format!("hub:{who}") });
        answer(status, answer_body)
    }
}
