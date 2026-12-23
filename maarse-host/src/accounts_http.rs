//! HTTP endpoints of the accounts module: `/api/auth/*` (login, no session needed) and `/api/account/*`
//! (the signed-in person's own account). Called from `web.rs` before the normal session check. No page is
//! built here (the login page of package 1C and the account pages of 1D use these endpoints).
//!
//! | Method and path | Needs | Does |
//! |---|---|---|
//! | GET `/api/auth/state` | – | is there a session, does a password work from here |
//! | POST `/api/auth/login` `{login, password}` | – | step 1; answers `step`: `code` (with `ticket`), `setup` or `done` |
//! | POST `/api/auth/code` `{ticket, code, remember}` | ticket | step 2; `code` is a TOTP code or a recovery code |
//! | POST `/api/auth/logout` | – | ends this session |
//! | GET `/api/account/me` | session (also setup-only) | the person, groups per backbone, 2FA state |
//! | POST `/api/account/password` `{old, new}` | full session | also `/api/admin/password` (plain-text answers, old page) |
//! | POST `/api/account/2fa/begin` `{password?}` | session (also setup-only) | new secret + otpauth address |
//! | POST `/api/account/2fa/confirm` `{code}` | session (also setup-only) | turns 2FA on; recovery codes shown once |
//! | POST `/api/account/2fa/disable` `{password}` | full session, fresh code | only when 2FA is not required |
//! | POST `/api/account/reauth` `{code}` | full session | a fresh code for a dangerous action |
//! | POST `/api/account/recovery/new` `{password}` | full session, fresh code | 10 new recovery codes |
//! | GET `/api/account/sessions` | full session | the person's own sessions |
//! | POST `/api/account/sessions/end` `{id}` or `{others:true}` | full session | ends them |
//! | POST `/api/account/browsers/forget` | full session | forgets "remember this browser" |

use crate::accounts::{self, Auth, AuthError, CodeStep, PasswordStep, Principal};
use serde_json::{Value, json};
use std::net::IpAddr;
use std::path::Path;

/// The answer to one request: status line, content type, extra header lines and body.
pub struct Resp {
    pub status: &'static str,
    pub ctype: &'static str,
    pub headers: String,
    pub body: Vec<u8>,
}

const JSON: &str = "application/json; charset=utf-8";
const TEXT: &str = "text/plain; charset=utf-8";

/// A JSON answer.
fn jr(status: &'static str, v: Value) -> Resp {
    Resp { status, ctype: JSON, headers: String::new(), body: v.to_string().into_bytes() }
}

/// A JSON answer `{"error": msg}`.
fn err(status: &'static str, msg: &str) -> Resp {
    jr(status, json!({"error": msg}))
}

/// Does `web.rs` hand this path to `handle`?
pub fn is_auth_path(path: &str) -> bool {
    path.starts_with("/api/auth/") || path.starts_with("/api/account/") || path == "/api/admin/password"
}

/// Answers one `/api/auth/` or `/api/account/` request at the current time.
/// `tls`: this server decrypted the connection itself (dashboard_tls.rs).
pub fn handle(data_dir: &Path, method: &str, path: &str, head: &str, body: &[u8], peer: IpAddr, tls: bool) -> Resp {
    handle_on(tls, data_dir, method, path, head, body, peer, accounts::unix_now())
}

/// Says once per proxy in the server's log what to set; a few addresses only, since anybody can send the headers.
fn report_proxy(peer: IpAddr, head: &str, front: bool) {
    static TOLD: std::sync::Mutex<Vec<(IpAddr, bool)>> = std::sync::Mutex::new(Vec::new());
    let unknown = accounts::unknown_proxy(peer, head, front);
    if !unknown && !accounts::proxy_without_client(peer, head, front) {
        return;
    }
    let mut told = TOLD.lock().unwrap_or_else(|e| e.into_inner());
    if told.len() >= 8 || told.contains(&(peer, unknown)) {
        return;
    }
    told.push((peer, unknown));
    crate::settings::report(proxy_message(peer, unknown), true);
}

/// The log line that tells what to set for the proxy at `peer`: not set up, or sending no client address.
fn proxy_message(peer: IpAddr, unknown: bool) -> String {
    let peer = peer.to_canonical();
    if unknown {
        let proxy = if peer.is_loopback() { String::new() } else { format!(" and --dashboard-proxy {peer}") };
        format!("  Dashboard: a proxy at {peer} is not set up, so passwords sent through it are refused. Add --dashboard-https{proxy} to settings.txt and restart.")
    } else {
        format!("  Dashboard: the proxy at {peer} sends no X-Forwarded-For, so all visitors share one address and one lockout. Let it send that header.")
    }
}

/// Holds a wrong password or code for one second (not in tests).
fn wrong_delay() {
    #[cfg(not(test))]
    std::thread::sleep(std::time::Duration::from_secs(1));
}

/// The answer for a refusal of the accounts module; a wrong secret answers `bad_msg` after [`wrong_delay`].
fn auth_error(e: AuthError, bad_msg: &str) -> Resp {
    match e {
        AuthError::Bad => {
            wrong_delay();
            err("401 Unauthorized", bad_msg)
        }
        AuthError::Locked(s) => {
            let mut r = jr("429 Too Many Requests", json!({"error": format!("Too many wrong attempts: locked for {} more minutes.", s.div_ceil(60)), "retry_after": s}));
            r.headers = format!("Retry-After: {s}\r\n");
            r
        }
        AuthError::Busy => err("503 Service Unavailable", "Another login is being checked: try again in a moment."),
        AuthError::Expired => err("401 Unauthorized", "The login has expired: start again."),
        AuthError::Refused(m) => err("403 Forbidden", m),
        AuthError::Invalid(m) => err("400 Bad Request", m),
        AuthError::Io(m) => err("500 Internal Server Error", &m),
    }
}

/// The `Set-Cookie` line of a session.
fn session_cookie(token: &str, secure: bool) -> String {
    format!("Set-Cookie: maarse_session={token}; HttpOnly; SameSite=Strict; Path=/; Max-Age={}{}\r\n", accounts::SESSION_ABSOLUTE, if secure { "; Secure" } else { "" })
}

/// The `Set-Cookie` line of "remember this browser", sent back only to `/api/auth`.
fn trust_cookie(token: &str, secure: bool) -> String {
    format!("Set-Cookie: maarse_trust={token}; HttpOnly; SameSite=Strict; Path=/api/auth; Max-Age={}{}\r\n", accounts::REMEMBER_SECS, if secure { "; Secure" } else { "" })
}

/// The signed-in person as the account pages get them.
fn principal_json(p: &Principal, auth: &Auth, now: u64) -> Value {
    let info = auth.account(&p.account_id);
    json!({
        "id": p.account_id,
        "login": p.login,
        "display": p.display,
        "groups": p.groups,
        "session_id": p.session_id,
        "setup_only": p.setup_only,
        "code_fresh": p.code_is_fresh(now),
        "totp_enabled": info.as_ref().is_some_and(|i| i.totp_enabled),
        "recovery_left": info.as_ref().map_or(0, |i| i.recovery_left),
        "requires_2fa": info.as_ref().is_some_and(|i| i.requires_2fa),
        "must_setup_2fa": info.as_ref().is_some_and(|i| i.must_setup_2fa),
    })
}

/// For the old `/api/admin/password` page (`legacy`) the answer as plain text: `ok_text` or the error.
fn text_or_json(legacy: bool, status: &'static str, ok_text: &str, r: Resp) -> Resp {
    if !legacy {
        return r;
    }
    let msg = if status.starts_with("200") {
        ok_text.to_string()
    } else {
        serde_json::from_slice::<Value>(&r.body).ok().and_then(|v| v["error"].as_str().map(str::to_string)).unwrap_or_default()
    };
    Resp { status: r.status, ctype: TEXT, headers: r.headers, body: msg.into_bytes() }
}

/// A request over plain HTTP at the time `now`.
#[cfg(test)]
pub fn handle_at(data_dir: &Path, method: &str, path: &str, head: &str, body: &[u8], peer: IpAddr, now: u64) -> Resp {
    handle_on(false, data_dir, method, path, head, body, peer, now)
}

/// The endpoints of the module text. A POST must come from the same origin; passwords are only taken where
/// plain HTTP is safe or over HTTPS.
#[allow(clippy::too_many_arguments)]
fn handle_on(tls: bool, data_dir: &Path, method: &str, path: &str, head: &str, body: &[u8], peer: IpAddr, now: u64) -> Resp {
    let auth = accounts::instance(data_dir);
    let front = accounts::https_front();
    let ip = accounts::client_ip(peer, head, front);
    let secure = tls || accounts::request_is_https(head, front);
    report_proxy(peer, head, front);
    let agent = accounts::header_value(head, "user-agent").unwrap_or("");
    let post = method == "POST";
    if method != "GET" && !post {
        return err("405 Method Not Allowed", "Method not allowed.");
    }
    if post && !accounts::same_origin(head, accounts::browser_used_https(tls, peer, head, front)) {
        return err("403 Forbidden", "Wrong origin.");
    }
    let json_body: Value = if post { serde_json::from_slice(body).unwrap_or_default() } else { Value::Null };
    let field = |k: &str| json_body[k].as_str().unwrap_or("").to_string();
    let plain_ok = accounts::password_ok_on(tls, peer, head, front);
    let https_needed = || {
        let mut r = jr("403 Forbidden", json!({"error": "Passwords are not accepted over plain HTTP from another computer. Use HTTPS, or open the dashboard on the server itself (or through an SSH tunnel).", "code": "https_required"}));
        r.headers = String::new();
        r
    };
    let token = accounts::cookie_value(head, "maarse_session");
    let who = || token.as_deref().and_then(|t| auth.principal(t, now));
    let need_full = || match who() {
        Some(p) if !p.setup_only => Ok(p),
        Some(_) => Err(err("403 Forbidden", "Finish setting up 2FA first.")),
        None => Err(err("401 Unauthorized", "Login required.")),
    };
    let need_any = || who().ok_or_else(|| err("401 Unauthorized", "Login required."));
    let fresh_code = |p: &Principal| if p.code_is_fresh(now) { Ok(()) } else { Err(jr("403 Forbidden", json!({"error": "A fresh 2FA code is needed.", "code": "code_needed"}))) };

    match (method, path) {
        ("GET", "/api/auth/state") => {
            let p = who();
            jr("200 OK", json!({
                "logged_in": p.as_ref().is_some_and(|p| !p.setup_only),
                "setup_only": p.as_ref().is_some_and(|p| p.setup_only),
                "login": p.as_ref().map(|p| p.login.clone()),
                "password_login_allowed": plain_ok,
                // The login page offers the https:// address when the password is not taken here.
                "https_available": !tls && crate::dashboard_tls::active() && !accounts::unknown_proxy(peer, head, front),
                // There is a proxy the server was not told about: the page says what to set.
                "proxy_setup": accounts::unknown_proxy(peer, head, front),
            }))
        }
        ("POST", "/api/auth/login") => {
            if !plain_ok {
                return https_needed();
            }
            let trust = accounts::cookie_value(head, "maarse_trust");
            match auth.login_password(&field("login"), &field("password"), ip, agent, trust.as_deref(), now) {
                Ok(PasswordStep::NeedCode { ticket }) => jr("200 OK", json!({"step": "code", "ticket": ticket})),
                Ok(PasswordStep::Session { token, setup_required, remembered }) => {
                    let mut r = jr("200 OK", json!({"step": if setup_required { "setup" } else { "done" }, "remembered": remembered}));
                    r.headers = session_cookie(&token, secure);
                    r
                }
                Err(e) => auth_error(e, "Wrong login name or password."),
            }
        }
        ("POST", "/api/auth/code") => {
            match auth.login_code(&field("ticket"), &field("code"), json_body["remember"].as_bool().unwrap_or(false), ip, agent, now) {
                Ok(CodeStep { token, trust_token, recovery_left, used_recovery }) => {
                    let mut r = jr("200 OK", json!({"step": "done", "recovery_left": recovery_left, "used_recovery": used_recovery}));
                    r.headers = session_cookie(&token, secure);
                    if let Some(t) = trust_token {
                        r.headers.push_str(&trust_cookie(&t, secure));
                    }
                    r
                }
                Err(e) => auth_error(e, "Wrong code."),
            }
        }
        ("POST", "/api/auth/logout") => {
            if let Some(t) = &token {
                auth.logout(t);
            }
            let mut r = jr("200 OK", json!({"ok": true}));
            r.headers = "Set-Cookie: maarse_session=; Max-Age=0; Path=/\r\n".into();
            r
        }
        ("GET", "/api/account/me") => match need_any() {
            Ok(p) => jr("200 OK", principal_json(&p, &auth, now)),
            Err(r) => r,
        },
        ("POST", "/api/account/password") | ("POST", "/api/admin/password") => {
            let legacy = path == "/api/admin/password";
            let r = (|| {
                let p = need_full()?;
                if !plain_ok {
                    return Err(https_needed());
                }
                auth.check_own_password(&p.account_id, &p.session_id, &field("old"), ip, now).map_err(|e| auth_error(e, "The current password is wrong."))?;
                auth.set_password(&p.account_id, &field("new"), &p.session_id).map_err(|e| auth_error(e, "The new password is not accepted."))?;
                accounts::audit(data_dir, accounts::AuditEvent { actor: p.login.clone(), action: "password_changed".into(), target: Some(p.login.clone()), ip: Some(ip.to_string()), before: None, after: None, local: false });
                Ok::<Resp, Resp>(jr("200 OK", json!({"ok": true})))
            })();
            let r = r.unwrap_or_else(|e| e);
            let status = r.status;
            text_or_json(legacy, status, "Password changed.", r)
        }
        ("POST", "/api/account/2fa/begin") => {
            let p = match need_any() {
                Ok(p) => p,
                Err(r) => return r,
            };
            let info = auth.account(&p.account_id);
            if info.as_ref().is_some_and(|i| i.totp_enabled) {
                // Setting it up again: the password and a fresh code, so a stolen cookie is not enough.
                if p.setup_only {
                    return err("403 Forbidden", "2FA is already on.");
                }
                if !plain_ok {
                    return https_needed();
                }
                if let Err(e) = fresh_code(&p) {
                    return e;
                }
                if let Err(e) = auth.check_own_password(&p.account_id, &p.session_id, &field("password"), ip, now) {
                    return auth_error(e, "The password is wrong.");
                }
            }
            let raw_host = accounts::header_value(head, "host").unwrap_or("");
            // The name of this server for the authenticator app's list (no port; an IPv6 literal stays whole).
            let host = if raw_host.matches(':').count() == 1 { raw_host.split(':').next().unwrap_or("") } else { raw_host };
            let issuer = if host.is_empty() { "Må:rse".to_string() } else { format!("Må:rse {host}") };
            match auth.begin_2fa(&p.account_id, &issuer) {
                Ok((secret, uri)) => jr("200 OK", json!({"secret": secret, "secret_grouped": secret.as_bytes().chunks(4).map(|c| String::from_utf8_lossy(c).into_owned()).collect::<Vec<_>>().join(" "), "otpauth": uri})),
                Err(e) => auth_error(e, "Could not start the setup."),
            }
        }
        ("POST", "/api/account/2fa/confirm") => {
            let (Some(t), Some(_)) = (token.as_deref(), who()) else { return err("401 Unauthorized", "Login required.") };
            match auth.confirm_2fa(t, &field("code"), ip, now) {
                Ok(codes) => jr("200 OK", json!({"recovery_codes": codes, "shown_once": true})),
                Err(e) => auth_error(e, "Wrong code. Check the clock of your phone and try the next code."),
            }
        }
        ("POST", "/api/account/2fa/disable") => {
            let p = match need_full() {
                Ok(p) => p,
                Err(r) => return r,
            };
            if !plain_ok {
                return https_needed();
            }
            if let Err(e) = fresh_code(&p) {
                return e;
            }
            if let Err(e) = auth.check_own_password(&p.account_id, &p.session_id, &field("password"), ip, now) {
                return auth_error(e, "The password is wrong.");
            }
            match auth.disable_2fa(&p.account_id) {
                Ok(()) => {
                    accounts::audit(data_dir, accounts::AuditEvent { actor: p.login.clone(), action: "2fa_disabled".into(), target: Some(p.login.clone()), ip: Some(ip.to_string()), before: None, after: None, local: false });
                    let mut r = jr("200 OK", json!({"ok": true}));
                    r.headers = "Set-Cookie: maarse_session=; Max-Age=0; Path=/\r\n".into();
                    r
                }
                Err(e) => auth_error(e, "Could not turn 2FA off."),
            }
        }
        ("POST", "/api/account/reauth") => {
            let p = match need_full() {
                Ok(p) => p,
                Err(r) => return r,
            };
            let _ = p;
            match auth.reauth(token.as_deref().unwrap_or(""), &field("code"), ip, now) {
                Ok(()) => jr("200 OK", json!({"ok": true})),
                Err(e) => auth_error(e, "Wrong code."),
            }
        }
        ("POST", "/api/account/recovery/new") => {
            let p = match need_full() {
                Ok(p) => p,
                Err(r) => return r,
            };
            if !plain_ok {
                return https_needed();
            }
            if let Err(e) = fresh_code(&p) {
                return e;
            }
            if let Err(e) = auth.check_own_password(&p.account_id, &p.session_id, &field("password"), ip, now) {
                return auth_error(e, "The password is wrong.");
            }
            match auth.new_recovery_codes(&p.account_id) {
                Ok(codes) => {
                    accounts::audit(data_dir, accounts::AuditEvent { actor: p.login.clone(), action: "recovery_codes_renewed".into(), target: Some(p.login.clone()), ip: Some(ip.to_string()), before: None, after: None, local: false });
                    jr("200 OK", json!({"recovery_codes": codes, "shown_once": true}))
                }
                Err(e) => auth_error(e, "Could not make new codes."),
            }
        }
        ("GET", "/api/account/sessions") => match need_full() {
            Ok(p) => {
                let list: Vec<Value> = auth.list_sessions(&p.account_id, now).into_iter().map(|s| {
                    let current = s.id == p.session_id;
                    json!({"id": s.id, "created": s.created, "last_seen": s.last_seen, "ip": s.ip, "agent": s.agent, "remembered": s.remembered, "current": current})
                }).collect();
                jr("200 OK", json!({"sessions": list}))
            }
            Err(r) => r,
        },
        ("POST", "/api/account/sessions/end") => match need_full() {
            Ok(p) => {
                if json_body["others"].as_bool().unwrap_or(false) {
                    let n = auth.end_sessions_except(&p.account_id, &p.session_id);
                    return jr("200 OK", json!({"ended": n}));
                }
                let id = field("id");
                let ended = auth.end_session(&p.account_id, &id);
                let mut r = jr(if ended { "200 OK" } else { "404 Not Found" }, json!({"ended": usize::from(ended)}));
                if ended && id == p.session_id {
                    r.headers = "Set-Cookie: maarse_session=; Max-Age=0; Path=/\r\n".into();
                }
                r
            }
            Err(r) => r,
        },
        ("POST", "/api/account/browsers/forget") => match need_full() {
            Ok(p) => match auth.forget_browsers(&p.account_id) {
                Ok(()) => jr("200 OK", json!({"ok": true})),
                Err(e) => err("500 Internal Server Error", &e.to_string()),
            },
            Err(r) => r,
        },
        _ => err("404 Not Found", "No such endpoint."),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    const PW: &str = "a long test password";
    const T0: u64 = 1_800_100_000;

    fn dir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("maarse-accounts-http-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    fn local() -> IpAddr {
        IpAddr::from([127, 0, 0, 1])
    }

    fn call(d: &Path, method: &str, path: &str, cookie: &str, body: Value, peer: IpAddr, now: u64) -> (Resp, Value) {
        let head = format!("{method} {path} HTTP/1.1\r\nHost: localhost\r\nOrigin: http://localhost\r\nCookie: {cookie}\r\n");
        let r = handle_at(d, method, path, &head, body.to_string().as_bytes(), peer, now);
        let v = serde_json::from_slice(&r.body).unwrap_or_default();
        (r, v)
    }

    fn cookie_of(r: &Resp) -> String {
        let h = &r.headers;
        let start = h.find("maarse_session=").expect("session cookie") + "maarse_session=".len();
        h[start..].split(';').next().unwrap().to_string()
    }

    #[test]
    fn full_flow_first_login_setup_then_two_step() {
        let _alone = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let d = dir("flow");
        accounts::instance(&d).set_owner_password(PW).unwrap();
        // Step 1 at the first login: only a setup session.
        let (r, v) = call(&d, "POST", "/api/auth/login", "", json!({"login": "owner", "password": PW}), local(), T0);
        assert!(r.status.starts_with("200") && v["step"] == "setup", "{v}");
        let setup_cookie = format!("maarse_session={}", cookie_of(&r));
        let (_, v) = call(&d, "GET", "/api/auth/state", &setup_cookie, Value::Null, local(), T0);
        assert_eq!((v["logged_in"].as_bool(), v["setup_only"].as_bool()), (Some(false), Some(true)), "a setup session is not a login");
        // A setup session cannot reach the rest of the account.
        for (m, p) in [("GET", "/api/account/sessions"), ("POST", "/api/account/password"), ("POST", "/api/account/reauth")] {
            let (r, _) = call(&d, m, p, &setup_cookie, json!({}), local(), T0);
            assert!(r.status.starts_with("403"), "{p}: {}", r.status);
        }
        // Begin, confirm.
        let (r, v) = call(&d, "POST", "/api/account/2fa/begin", &setup_cookie, json!({}), local(), T0);
        assert!(r.status.starts_with("200"));
        let secret = crate::totp::base32_decode(v["secret"].as_str().unwrap()).unwrap();
        assert!(v["otpauth"].as_str().unwrap().starts_with("otpauth://totp/M%C3%A5%3Arse"));
        let code = |t: u64| format!("{:06}", crate::totp::code_for_counter(&secret, crate::totp::step_at(t), 6));
        let (r, _) = call(&d, "POST", "/api/account/2fa/confirm", &setup_cookie, json!({"code": "000000"}), local(), T0);
        assert!(r.status.starts_with("401"), "{}", r.status);
        let (r, v) = call(&d, "POST", "/api/account/2fa/confirm", &setup_cookie, json!({"code": code(T0)}), local(), T0);
        assert!(r.status.starts_with("200"), "{v}");
        assert_eq!(v["recovery_codes"].as_array().unwrap().len(), 10);
        let (_, v) = call(&d, "GET", "/api/auth/state", &setup_cookie, Value::Null, local(), T0 + 1);
        assert_eq!(v["logged_in"], true, "the session is full after setup");
        // The next login: password then code.
        let t = T0 + 120;
        let (_, v) = call(&d, "POST", "/api/auth/login", "", json!({"login": "owner", "password": PW}), local(), t);
        assert_eq!(v["step"], "code");
        let ticket = v["ticket"].as_str().unwrap().to_string();
        let (r, _) = call(&d, "POST", "/api/auth/code", "", json!({"ticket": ticket, "code": "111111"}), local(), t);
        assert!(r.status.starts_with("401"));
        let (r, v) = call(&d, "POST", "/api/auth/code", "", json!({"ticket": ticket, "code": code(t)}), local(), t);
        assert!(r.status.starts_with("200") && v["step"] == "done", "{v}");
        let cookie = format!("maarse_session={}", cookie_of(&r));
        assert!(r.headers.contains("HttpOnly") && r.headers.contains("SameSite=Strict"));
        // Sessions list and end.
        let (_, v) = call(&d, "GET", "/api/account/sessions", &cookie, Value::Null, local(), t + 1);
        assert!(v["sessions"].as_array().unwrap().iter().any(|s| s["current"] == true));
        let (_, v) = call(&d, "POST", "/api/account/sessions/end", &cookie, json!({"others": true}), local(), t + 2);
        assert!(v["ended"].as_u64().unwrap() >= 1);
        // The old setup cookie died with "end others".
        let (_, v) = call(&d, "GET", "/api/auth/state", &setup_cookie, Value::Null, local(), t + 3);
        assert_eq!(v["logged_in"], false);
        // Password change needs the old password, keeps this session, kills others.
        let (r, _) = call(&d, "POST", "/api/account/password", &cookie, json!({"old": "nope nope nope", "new": "another long password"}), local(), t + 4);
        assert!(r.status.starts_with("401"), "{}", r.status);
        let (r, _) = call(&d, "POST", "/api/account/password", &cookie, json!({"old": PW, "new": "short"}), local(), t + 5);
        assert!(r.status.starts_with("400"));
        let (r, _) = call(&d, "POST", "/api/account/password", &cookie, json!({"old": PW, "new": "another long password"}), local(), t + 6);
        assert!(r.status.starts_with("200"), "{}", r.status);
        let (_, v) = call(&d, "GET", "/api/auth/state", &cookie, Value::Null, local(), t + 7);
        assert_eq!(v["logged_in"], true);
        // The old page's route answers in plain text.
        let (r, _) = call(&d, "POST", "/api/admin/password", &cookie, json!({"old": "another long password", "new": "a third long password"}), local(), t + 8);
        assert!(r.ctype.starts_with("text/plain") && r.status.starts_with("200") && r.body == b"Password changed.");
        // Logout ends it.
        let (_, _) = call(&d, "POST", "/api/auth/logout", &cookie, json!({}), local(), t + 9);
        let (_, v) = call(&d, "GET", "/api/auth/state", &cookie, Value::Null, local(), t + 10);
        assert_eq!(v["logged_in"], false);
    }

    #[test]
    fn password_login_over_plain_http_from_another_machine_is_refused() {
        let _alone = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let d = dir("plain");
        accounts::instance(&d).set_owner_password(PW).unwrap();
        let remote = IpAddr::from([198, 51, 100, 9]);
        let (r, v) = call(&d, "POST", "/api/auth/login", "", json!({"login": "owner", "password": PW}), remote, T0);
        assert!(r.status.starts_with("403") && v["code"] == "https_required", "{v}");
        assert!(r.headers.is_empty(), "no cookie");
        // The same request from this machine works, and a proxy header on a local connection counts as remote.
        let (r, _) = call(&d, "POST", "/api/auth/login", "", json!({"login": "owner", "password": PW}), local(), T0);
        assert!(r.status.starts_with("200"));
        let head = "POST /api/auth/login HTTP/1.1\r\nHost: localhost\r\nX-Forwarded-For: 198.51.100.9\r\n";
        let r = handle_at(&d, "POST", "/api/auth/login", head, json!({"login": "owner", "password": PW}).to_string().as_bytes(), local(), T0);
        assert!(r.status.starts_with("403"));
        // The state endpoint tells the page.
        let head = "GET /api/auth/state HTTP/1.1\r\nHost: x\r\n";
        let r = handle_at(&d, "GET", "/api/auth/state", head, b"", remote, T0);
        assert_eq!(serde_json::from_slice::<Value>(&r.body).unwrap()["password_login_allowed"], false);
    }

    /// HTTPS by the server itself (dashboard_tls.rs): another computer may sign in and gets a Secure cookie.
    /// Controls: the same request over plain HTTP, also when it claims to have come over HTTPS.
    #[test]
    fn our_own_https_takes_the_password_and_no_header_does() {
        let _alone = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let d = dir("tls");
        accounts::instance(&d).set_owner_password(PW).unwrap();
        let remote = IpAddr::from([198, 51, 100, 9]);
        let body = json!({"login": "owner", "password": PW}).to_string();
        let head = "POST /api/auth/login HTTP/1.1\r\nHost: x\r\nOrigin: https://x\r\n";
        let r = handle_on(true, &d, "POST", "/api/auth/login", head, body.as_bytes(), remote, T0);
        assert!(r.status.starts_with("200") && r.headers.contains("; Secure"), "{} {}", r.status, r.headers);
        for claim in ["", "X-Forwarded-Proto: https\r\n", "Forwarded: proto=https\r\n", "X-Forwarded-Proto: https\r\nX-Forwarded-For: 127.0.0.1\r\n"] {
            let head = format!("POST /api/auth/login HTTP/1.1\r\nHost: x\r\n{claim}");
            let r = handle_on(false, &d, "POST", "/api/auth/login", &head, body.as_bytes(), remote, T0);
            assert!(r.status.starts_with("403") && r.headers.is_empty(), "{claim:?}: {}", r.status);
        }
        // A proxy on this machine that says the browser used plain HTTP is believed, even over our HTTPS.
        assert!(!accounts::password_ok_on(true, local(), "POST / HTTP/1.1\r\nX-Forwarded-Proto: http\r\n", true));
    }

    #[test]
    fn cross_origin_posts_are_refused_and_unknown_paths_404() {
        let _alone = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let d = dir("origin");
        accounts::instance(&d).set_owner_password(PW).unwrap();
        let head = "POST /api/auth/login HTTP/1.1\r\nHost: localhost\r\nOrigin: http://evil.example\r\n";
        let r = handle_at(&d, "POST", "/api/auth/login", head, json!({"login": "owner", "password": PW}).to_string().as_bytes(), local(), T0);
        assert!(r.status.starts_with("403"));
        let (r, _) = call(&d, "GET", "/api/auth/nothing", "", Value::Null, local(), T0);
        assert!(r.status.starts_with("404"));
        let (r, _) = call(&d, "GET", "/api/account/me", "", Value::Null, local(), T0);
        assert!(r.status.starts_with("401"), "no login, no account data");
    }

    #[test]
    fn lockout_answers_429_with_retry_after() {
        let _alone = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let d = dir("lock429");
        accounts::instance(&d).set_owner_password(PW).unwrap();
        for _ in 0..5 {
            let (r, _) = call(&d, "POST", "/api/auth/login", "", json!({"login": "owner", "password": "wrong wrong"}), local(), T0);
            assert!(r.status.starts_with("401"));
        }
        let (r, v) = call(&d, "POST", "/api/auth/login", "", json!({"login": "owner", "password": PW}), local(), T0 + 5);
        assert!(r.status.starts_with("429") && r.headers.contains("Retry-After"), "{v}");
        assert!(!r.headers.contains("maarse_session"));
    }

    /// Puts the two proxy settings on for one test, and back.
    struct Settings;
    impl Settings {
        fn set(https: bool, proxy: Option<IpAddr>) -> Settings {
            accounts::set_https_front(https);
            accounts::set_trusted_proxy(proxy);
            Settings
        }
    }
    impl Drop for Settings {
        fn drop(&mut self) {
            accounts::set_https_front(false);
            accounts::set_trusted_proxy(None);
        }
    }

    /// The owner's setup: nginx on another machine ends HTTPS and sends plain HTTP on, with
    /// `Host $http_host`, `X-Forwarded-Proto` and `X-Forwarded-For`; the server has `--dashboard-https`
    /// and `--dashboard-proxy`. F1: without them the page is told that the proxy has to be set up.
    #[test]
    fn f1_nginx_on_another_machine_signs_in_with_both_settings_and_is_named_without_them() {
        let _alone = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let d = dir("nginx");
        accounts::instance(&d).set_owner_password(PW).unwrap();
        let nginx = IpAddr::from([192, 168, 1, 245]);
        let body = json!({"login": "owner", "password": PW}).to_string();
        for host in ["dash.example.dk", "dash.example.dk:8443"] {
            let head = |line: &str| format!("{line} HTTP/1.1\r\nHost: {host}\r\nOrigin: https://{host}\r\nX-Forwarded-Proto: https\r\nX-Forwarded-For: 203.0.113.7\r\n");
            let login = || handle_on(false, &d, "POST", "/api/auth/login", &head("POST /api/auth/login"), body.as_bytes(), nginx, T0);
            let state = || serde_json::from_slice::<Value>(&handle_on(false, &d, "GET", "/api/auth/state", &head("GET /api/auth/state"), b"", nginx, T0).body).unwrap();
            for (https, proxy) in [(false, None), (true, None), (false, Some(nginx))] {
                let _settings = Settings::set(https, proxy);
                let r = login();
                assert!(r.status.starts_with("403") && r.headers.is_empty(), "{https} {proxy:?}: {}", r.status);
                let s = state();
                assert!(s["proxy_setup"] == true && s["password_login_allowed"] == false && s["https_available"] == false, "{s}");
                assert!(!s.to_string().contains("192.168.1.245"), "the page is not told addresses: {s}");
            }
            let _settings = Settings::set(true, Some(nginx));
            let r = login();
            assert!(r.status.starts_with("200") && r.headers.contains("; Secure"), "{} {}", r.status, r.headers);
            let s = state();
            assert!(s["proxy_setup"] == false && s["password_login_allowed"] == true, "{s}");
        }
    }

    /// F3: through a proxy the server does not know, also over its own HTTPS, no password is taken: all
    /// visitors would share the proxy's address, and so one lockout.
    #[test]
    fn f3_a_proxy_the_server_does_not_know_cannot_be_used_to_lock_people_out() {
        let _alone = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let d = dir("unknown-proxy");
        accounts::instance(&d).set_owner_password(PW).unwrap();
        let proxy = IpAddr::from([192, 168, 1, 245]);
        let head = "POST /api/auth/login HTTP/1.1\r\nHost: x\r\nX-Forwarded-Proto: https\r\nX-Forwarded-For: 203.0.113.7\r\n";
        let wrong = json!({"login": "owner", "password": "not the password"}).to_string();
        for peer in [proxy, local()] {
            for _ in 0..8 {
                let r = handle_on(true, &d, "POST", "/api/auth/login", head, wrong.as_bytes(), peer, T0);
                assert!(r.status.starts_with("403"), "{}", r.status);
            }
        }
        // Control: nobody is locked, and the same address without a proxy in between signs in.
        let right = json!({"login": "owner", "password": PW}).to_string();
        let direct = "POST /api/auth/login HTTP/1.1\r\nHost: x\r\n";
        for peer in [proxy, local()] {
            let r = handle_on(true, &d, "POST", "/api/auth/login", direct, right.as_bytes(), peer, T0);
            assert!(r.status.starts_with("200"), "{}", r.status);
        }
        // A trusted proxy that names nobody is allowed, and reported.
        let _settings = Settings::set(true, Some(proxy));
        let nameless = "POST /api/auth/login HTTP/1.1\r\nHost: x\r\nX-Forwarded-Proto: https\r\n";
        assert!(handle_on(false, &d, "POST", "/api/auth/login", nameless, right.as_bytes(), proxy, T0).status.starts_with("200"));
        assert!(accounts::proxy_without_client(proxy, nameless, true) && !accounts::proxy_without_client(proxy, head, true));
        assert!(!accounts::proxy_without_client(local(), direct, true), "an SSH tunnel is not a proxy");
        assert!(proxy_message(proxy, true).contains("--dashboard-proxy 192.168.1.245") && proxy_message(proxy, false).contains("X-Forwarded-For"));
    }

    /// F5: over HTTPS only the https:// origin may change anything.
    #[test]
    fn f5_the_plain_origin_of_the_same_host_cannot_post_over_https() {
        let _alone = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let d = dir("downgrade");
        accounts::instance(&d).set_owner_password(PW).unwrap();
        let body = json!({"login": "owner", "password": PW}).to_string();
        let post = |tls: bool, origin: &str, extra: &str| {
            let head = format!("POST /api/auth/login HTTP/1.1\r\nHost: x:8080\r\nOrigin: {origin}\r\n{extra}");
            handle_on(tls, &d, "POST", "/api/auth/login", &head, body.as_bytes(), local(), T0).status
        };
        assert!(post(true, "http://x:8080", "").starts_with("403"));
        assert!(post(true, "https://x:8080", "").starts_with("200"));
        assert!(post(false, "http://x:8080", "").starts_with("200"), "control: plain HTTP on this machine");
        let _settings = Settings::set(true, None);
        let forwarded = "X-Forwarded-Proto: https\r\nX-Forwarded-For: 203.0.113.7\r\n";
        assert!(post(false, "http://x:8080", forwarded).starts_with("403"), "behind the proxy");
        assert!(post(false, "https://x:8080", forwarded).starts_with("200"));
    }
}
