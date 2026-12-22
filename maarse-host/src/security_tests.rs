//! Regression tests for the findings of the access control review (`docs/maybe/dashboard-1r-review.md`).
//! Each one names its finding and holds a negative control. The tests that need `web.rs` internals are there.

use crate::access::{self, Admitted, Refusal};
use crate::accounts::{self, Auth, AuthError, GroupAssignment as GA, PasswordStep};
use crate::audit;
use crate::totp;
use serde_json::{Value, json};
use std::net::IpAddr;
use std::path::PathBuf;
use std::sync::Arc;

const PW: &str = "a long test password";
const T0: u64 = 1_800_200_000;

struct World {
    dir: PathBuf,
    auth: Arc<Auth>,
    _guard: std::sync::MutexGuard<'static, ()>,
}

impl Drop for World {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.dir);
    }
}

fn world(name: &str) -> World {
    let guard = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let dir = std::env::temp_dir().join(format!("maarse-security-{name}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    access::install(&dir);
    let auth = accounts::instance(&dir);
    auth.set_owner_password(PW).unwrap();
    World { dir, auth, _guard: guard }
}

fn ip(n: u8) -> IpAddr {
    IpAddr::from([203, 0, 113, n])
}

impl World {
    fn add(&self, login: &str, group: &str) -> String {
        self.auth.create_account(login, login, PW, vec![GA { backbone: "*".into(), group: group.into() }]).unwrap()
    }

    fn cookie(&self, login: &str) -> String {
        format!("maarse_session={}", self.auth.test_session(login))
    }

    fn gate(&self, method: &str, path: &str, headers: &str) -> Result<Admitted, Refusal> {
        let head = format!("{method} {path} HTTP/1.1\r\nHost: localhost\r\nOrigin: http://localhost\r\n{headers}\r\n\r\n");
        access::gate_at(&self.dir, &head, method, path, "", ip(1), accounts::unix_now())
    }

    fn login(&self, login: &str, password: &str, from: IpAddr, now: u64) -> Result<PasswordStep, AuthError> {
        self.auth.login_password(login, password, from, "test", None, now)
    }

    /// Turns 2FA on for a login that has just been made; returns the session token and the secret.
    fn enrol(&self, login: &str, now: u64) -> (String, Vec<u8>) {
        let Ok(PasswordStep::Session { token, .. }) = self.login(login, PW, ip(1), now) else { panic!("a session") };
        let id = self.auth.account_by_login(login).unwrap().id;
        let (b32, _) = self.auth.begin_2fa(&id, "test").unwrap();
        let secret = totp::base32_decode(&b32).unwrap();
        self.auth.confirm_2fa(&token, &code(&secret, now), ip(1), now).unwrap();
        (token, secret)
    }

    fn audit_text(&self) -> String {
        std::fs::read_to_string(self.dir.join(audit::FILE)).unwrap_or_default()
    }
}

fn code(secret: &[u8], now: u64) -> String {
    format!("{:06}", totp::code_for_counter(secret, totp::step_at(now), 6))
}

fn status(r: Result<Admitted, Refusal>) -> String {
    r.map_or_else(|e| format!("{} {}", e.status, e.code), |_| "ok".into())
}

fn locked(r: Result<PasswordStep, AuthError>) -> bool {
    matches!(r, Err(AuthError::Locked(_)))
}

#[test]
fn h1_the_gateway_settings_never_carry_a_token() {
    let w = world("h1");
    let token = crate::meshcore_gateway::create_token(&w.dir).unwrap();
    let answer = crate::meshcore_gateway::config_json(&w.dir);
    assert!(!answer.to_string().contains(&token), "{answer}");
    assert_eq!(answer["gateways"][0]["tokenSet"], true);
    assert_eq!(answer["tokenSet"], true);
    // Negative control: the gateway does have this token.
    assert!(std::fs::read_to_string(w.dir.join("meshcore-gateway-token.txt")).unwrap().contains(&token));
}

#[test]
fn h2_passwords_in_the_settings_are_masked_and_kept_on_save() {
    let w = world("h2");
    let stored = "--mqtt broker.example:1883\n--mqtt-user me\n--mqtt-pass hunter2hunter2\n--modem-key modem secret words\n--aprs-is rotate.aprs2.net:14580\n--aprs-call N0CALL\n--aprs-passcode 12345\n";
    std::fs::write(crate::settings::file(&w.dir), stored).unwrap();
    let answer = crate::settings::status_json(&w.dir);
    for secret in ["hunter2hunter2", "modem secret words", "12345"] {
        assert!(!answer.contains(secret), "{secret} in {answer}");
    }
    let shown: Value = serde_json::from_str(&answer).unwrap();
    let shown = shown["settings"].as_str().unwrap().to_string();
    assert!(shown.contains("--mqtt-pass ********") && shown.contains("--mqtt-user me"), "{shown}");
    // Saving what was read keeps the secrets; a new value replaces one.
    crate::settings::save(&w.dir, &shown).unwrap();
    let kept = crate::settings::load(&w.dir);
    assert!(kept.contains("--mqtt-pass hunter2hunter2") && kept.contains("--modem-key modem secret words") && !kept.contains("********"), "{kept}");
    crate::settings::save(&w.dir, &shown.replace("--mqtt-pass ********", "--mqtt-pass another-password")).unwrap();
    assert!(crate::settings::load(&w.dir).contains("--mqtt-pass another-password"));
    assert_eq!(crate::settings::mask_args(&["--mqtt-pass".into(), "s3cret".into(), "--public".into()]), ["--mqtt-pass", "********", "--public"]);
}

#[test]
fn h3_spaces_around_the_login_name_share_its_lock() {
    let w = world("h3name");
    w.add("vera", "viewer");
    for (n, typed) in [(1, " vera"), (2, "vera "), (3, "  Vera"), (4, "vera  "), (5, "\tvera")] {
        assert!(matches!(w.login(typed, "wrong wrong wrong", ip(n), T0), Err(AuthError::Bad)));
    }
    assert!(locked(w.login("  vera", "wrong wrong wrong", ip(20), T0)));
    assert!(locked(w.login("VERA  ", PW, ip(21), T0)));
    // Negative control: another name is not locked.
    assert!(w.login("owner", PW, ip(22), T0).is_ok());
}

#[test]
fn h3_every_forwarded_line_is_read_and_ipv6_counts_per_network() {
    let local = IpAddr::from([127, 0, 0, 1]);
    let head = "POST / HTTP/1.1\r\nX-Forwarded-For: 198.51.100.66\r\nX-Forwarded-For: 203.0.113.9\r\n";
    assert_eq!(accounts::client_ip_via(local, head, true, None), ip(9), "the last line is the proxy's");
    assert_eq!(accounts::client_ip_via(local, "POST / HTTP/1.1\r\nX-Forwarded-For: 198.51.100.66, 203.0.113.9\r\n", true, None), ip(9));
    let w = world("h3v6");
    w.add("vera", "viewer");
    for n in 1..=5u16 {
        let from = IpAddr::from([0x2001, 0xdb8, 1, 2, 0, 0, 0, n]);
        let _ = w.login(&format!("nobody{n}"), "wrong wrong wrong", from, T0);
    }
    assert!(locked(w.login("vera", PW, "2001:db8:1:2:ffff::1".parse().unwrap(), T0)));
    // Negative control: the next /64 is another network.
    assert!(w.login("vera", PW, "2001:db8:1:3::1".parse().unwrap(), T0).is_ok());
}

#[test]
fn h3_a_full_lockout_table_drops_the_oldest_not_all() {
    let w = world("h3full");
    // A locked name, then more names than the table holds (written straight into the file the server reads).
    let mut login = serde_json::Map::new();
    login.insert("vera".into(), json!([5, T0]));
    for n in 0..9_999 {
        login.insert(format!("n{n}"), json!([1, T0 - 10]));
    }
    std::fs::write(w.dir.join("lockouts.json"), json!({"login": login}).to_string()).unwrap();
    let auth = Auth::open(&w.dir);
    let _ = auth.login_password("one more", "wrong wrong wrong", ip(3), "t", None, T0);
    let _ = auth.login_password("and another", "wrong wrong wrong", ip(3), "t", None, T0);
    assert!(auth.locked(ip(40), "vera", T0).is_some(), "the lock survives the flood");
    let kept: Value = serde_json::from_str(&std::fs::read_to_string(w.dir.join("lockouts.json")).unwrap()).unwrap();
    let n = kept["login"].as_object().unwrap().len();
    assert!((8_000..=10_000).contains(&n), "some were dropped, not all: {n}");
}

#[test]
fn m2_a_token_never_has_more_than_its_maker_has_now() {
    let w = world("m2");
    let anna = w.add("anna", "admin");
    let (_, token) = w.auth.create_api_token("bot", "rows", vec!["gateways:change".into(), "pages".into()], "local", None, &anna, accounts::unix_now()).unwrap();
    let bearer = format!("Authorization: Bearer {token}");
    assert_eq!(status(w.gate("POST", "/api/meshcore/gateways", &bearer)), "ok");
    let owner = w.auth.account_by_login("owner").unwrap().id;
    w.auth.set_groups(&owner, &anna, vec![GA { backbone: "*".into(), group: "viewer".into() }]).unwrap();
    assert_eq!(status(w.gate("POST", "/api/meshcore/gateways", &bearer)), "403 forbidden");
    assert_eq!(status(w.gate("GET", "/api/pages/files", &bearer)), "ok", "what the maker still has, the token keeps");
    w.auth.set_groups(&owner, &anna, vec![]).unwrap();
    assert_eq!(status(w.gate("GET", "/api/pages/files", &bearer)), "403 forbidden");
    // The "MCP" token is recorded as made by whoever made it, and goes with them.
    let olav = w.add("olav", "admin");
    let mcp = w.auth.replace_mcp_token("olav", accounts::unix_now()).unwrap();
    assert!(w.auth.api_token(&mcp, accounts::unix_now()).is_some());
    assert_eq!(w.auth.list_api_tokens().iter().find(|t| t.id == accounts::MCP_TOKEN_ID).unwrap().created_by, "olav");
    w.auth.remove_account(&owner, &olav).unwrap();
    assert!(w.auth.api_token(&mcp, accounts::unix_now()).is_none());
}

#[test]
fn m3_full_gateway_settings_keys_and_tokens_need_the_dangerous_row_and_a_fresh_code() {
    let w = world("m3");
    let anna = w.add("anna", "admin");
    w.add("olav", "operator");
    w.add("stale", "admin");
    let (_, bot) = w.auth.create_api_token("bot", "rows", vec!["gateways:change".into()], "local", None, &anna, accounts::unix_now()).unwrap();
    let bearer = format!("Authorization: Bearer {bot}");
    let operator = format!("Cookie: {}", w.cookie("olav"));
    let stale_session = w.auth.test_session("stale");
    let admin = format!("Cookie: {}", w.cookie("anna"));
    let dangerous = [("PUT", "/api/meshcore/gateway/g1/config"), ("POST", "/api/meshcore/import"), ("POST", "/api/meshcore/gateway/token"), ("POST", "/api/meshcore/gateway/pairing"), ("POST", "/api/meshcore/gateway")];
    for (method, path) in dangerous {
        assert_eq!(status(w.gate(method, path, &bearer)), "403 forbidden", "{path}");
        assert_eq!(status(w.gate(method, path, &operator)), "403 forbidden", "{path}");
        assert_eq!(status(w.gate(method, path, &admin)), "ok", "{path}");
        let head = format!("{method} {path} HTTP/1.1\r\nHost: localhost\r\nCookie: maarse_session={stale_session}\r\n\r\n");
        let later = accounts::unix_now() + 700;
        assert_eq!(status(access::gate_at(&w.dir, &head, method, path, "", ip(1), later)), "403 step_up_required", "{path}");
    }
    // Negative control: the everyday gateway changes stay on the gateways row.
    for path in ["/api/meshcore/gateway/radio", "/api/meshcore/gateways/rename"] {
        assert_eq!(status(w.gate("POST", path, &operator)), "ok", "{path}");
    }
}

#[test]
fn m3_lockouts_survive_a_restart() {
    let w = world("m3restart");
    for _ in 0..5 {
        let _ = w.login("owner", "wrong wrong wrong", ip(7), T0);
    }
    let again = Auth::open(&w.dir);
    assert!(again.locked(ip(8), "owner", T0 + 1).is_some());
    assert!(again.locked(ip(8), "owner", T0 + 16 * 60).is_none(), "and still end after 15 minutes");
}

#[test]
fn m4_others_cannot_lock_a_person_out_of_their_usual_place_or_their_session() {
    let w = world("m4");
    let (token, secret) = w.enrol("owner", T0);
    let owner = w.auth.account_by_login("owner").unwrap().id;
    let session = w.auth.principal(&token, T0).unwrap().session_id;
    for n in 50..60 {
        let _ = w.login("owner", "wrong wrong wrong", ip(n), T0 + 10);
    }
    assert!(locked(w.login("owner", PW, ip(99), T0 + 20)), "a new address is held back");
    assert!(w.login("owner", PW, ip(1), T0 + 20).is_ok(), "the address the owner has used is not");
    assert!(w.auth.check_own_password(&owner, &session, PW, ip(1), T0 + 20).is_ok());
    assert!(w.auth.reauth(&token, &code(&secret, T0 + 60), ip(1), T0 + 60).is_ok());
    // Negative control: wrong tries inside the session do lock the session's own checks.
    for _ in 0..5 {
        let _ = w.auth.check_own_password(&owner, &session, "wrong wrong wrong", ip(1), T0 + 70);
    }
    assert!(matches!(w.auth.check_own_password(&owner, &session, PW, ip(1), T0 + 71), Err(AuthError::Locked(_))));
    // And the usual address is still locked by its own counter when it guesses itself.
    for _ in 0..5 {
        let _ = w.login("owner", "wrong wrong wrong", ip(1), T0 + 80);
    }
    assert!(locked(w.login("owner", PW, ip(1), T0 + 81)));
}

#[test]
fn m5_the_audit_log_cannot_be_flushed_by_failures() {
    let w = world("m5");
    let huge = "secretpassword-in-the-name-field".repeat(500);
    let _ = w.login(&huge, "wrong wrong wrong", ip(2), T0);
    let text = w.audit_text();
    assert!(!text.contains("secretpassword") && text.contains("unknown name"), "{text}");
    assert!(text.len() < 1_000);
    let log = audit::log_for(&w.dir);
    let fail = |n: u32, target: &str| audit::Entry { actor: "unknown name".into(), via: "session".into(), ip: format!("198.51.100.{n}"), action: "login_failed".into(), outcome: "failed".into(), target: target.into(), ..Default::default() };
    let lines = || w.audit_text().lines().count();
    // The same failure again and again is one line, with a count after the window.
    let before = lines();
    for _ in 0..200 {
        log.append_at(fail(1, "x"), T0).unwrap();
    }
    assert_eq!(lines(), before + 1);
    log.append_at(fail(2, "y"), T0 + 1_000).unwrap();
    assert!(w.audit_text().contains("\"count\":199"), "{}", w.audit_text());
    // Many different failures stop at the daily share.
    for n in 0..500 {
        log.append_at(fail(3, &n.to_string()), T0 + 2_000).unwrap();
    }
    assert!(lines() <= audit::FAILURES_PER_DAY as usize + 6, "{}", lines());
    // Negative control: ordinary entries are all written.
    let before = lines();
    for _ in 0..20 {
        log.append_at(audit::Entry { actor: "owner".into(), action: "request".into(), outcome: "allowed".into(), ..Default::default() }, T0 + 2_001).unwrap();
    }
    assert_eq!(lines(), before + 20);
    assert_eq!(log.verify()["ok"], true, "{}", log.verify());
}

#[test]
fn m5_wrong_codes_own_passwords_and_locked_attempts_are_logged() {
    let w = world("m5events");
    let (token, _) = w.enrol("owner", T0);
    let owner = w.auth.account_by_login("owner").unwrap().id;
    let session = w.auth.principal(&token, T0).unwrap().session_id;
    assert!(w.auth.reauth(&token, "000000", ip(1), T0 + 40).is_err());
    assert!(w.auth.check_own_password(&owner, &session, "wrong wrong wrong", ip(1), T0 + 41).is_err());
    for _ in 0..6 {
        let _ = w.login("owner", "wrong wrong wrong", ip(4), T0 + 42);
    }
    let text = w.audit_text();
    for action in ["code_failed", "password_check_failed", "login_locked"] {
        assert!(text.contains(&format!("\"action\":\"{action}\"")), "{action}: {text}");
    }
}

#[test]
fn m7_a_damaged_accounts_file_is_not_replaced() {
    let w = world("m7accounts");
    w.add("vera", "viewer");
    let path = w.dir.join("accounts.json");
    let whole = std::fs::read(&path).unwrap();
    let cut = whole[..whole.len() - 20].to_vec();
    std::fs::write(&path, &cut).unwrap();
    let again = Auth::open(&w.dir);
    assert!(again.damaged());
    assert!(again.ensure_owner().is_err(), "no new Owner");
    assert!(again.set_owner_password(PW).is_err());
    assert_eq!(std::fs::read(&path).unwrap(), cut, "the file is left as it was");
    assert!(std::fs::read_dir(&w.dir).unwrap().flatten().any(|e| e.file_name().to_string_lossy().starts_with("accounts.json.damaged-")));
    // Negative control: the whole file opens, with everybody in it.
    std::fs::write(&path, &whole).unwrap();
    let fine = Auth::open(&w.dir);
    assert!(!fine.damaged() && fine.list_accounts().len() == 2);
}

#[test]
fn m7_a_damaged_access_file_gives_only_the_owner_rights() {
    let w = world("m7access");
    w.add("vera", "viewer");
    let cookie = format!("Cookie: {}", w.cookie("vera"));
    let owner = format!("Cookie: {}", w.cookie("owner"));
    assert_eq!(status(w.gate("GET", "/api/telemetry", &cookie)), "ok", "negative control: a Viewer sees the overview");
    std::fs::write(w.dir.join(access::FILE), "{\"version\":1,\"gro").unwrap();
    assert_eq!(status(w.gate("GET", "/api/telemetry", &cookie)), "403 forbidden");
    assert_eq!(status(w.gate("GET", "/api/telemetry", &owner)), "ok");
    assert_eq!(std::fs::read_to_string(w.dir.join(access::FILE)).unwrap(), "{\"version\":1,\"gro");
    assert!(w.audit_text().contains("access.damaged"));
}

#[test]
fn l1_a_promoted_person_without_2fa_must_log_in_again_and_set_it_up() {
    let w = world("l1");
    let vera = w.add("vera", "viewer");
    let Ok(PasswordStep::Session { token, .. }) = w.login("vera", PW, ip(2), accounts::unix_now()) else { panic!() };
    let cookie = format!("Cookie: maarse_session={token}");
    assert_eq!(status(w.gate("GET", "/api/telemetry", &cookie)), "ok", "negative control: as Viewer the session works");
    let owner = w.auth.account_by_login("owner").unwrap().id;
    w.auth.set_groups(&owner, &vera, vec![GA { backbone: "*".into(), group: "admin".into() }]).unwrap();
    assert_eq!(status(w.gate("GET", "/api/settings", &cookie)), "401 login_required");
    assert!(w.auth.principal(&token, accounts::unix_now()).is_none(), "the cookie alone cannot enrol 2FA");
    let step = w.login("vera", PW, ip(2), accounts::unix_now());
    assert!(matches!(step, Ok(PasswordStep::Session { setup_required: true, .. })));
}

#[test]
fn l2_a_password_change_ends_the_first_step_of_a_login() {
    let w = world("l2");
    let (_, secret) = w.enrol("owner", T0);
    let owner = w.auth.account_by_login("owner").unwrap().id;
    let Ok(PasswordStep::NeedCode { ticket }) = w.login("owner", PW, ip(2), T0 + 60) else { panic!() };
    w.auth.set_password(&owner, "a brand new password", "").unwrap();
    assert!(matches!(w.auth.login_code(&ticket, &code(&secret, T0 + 60), false, ip(2), "t", T0 + 60), Err(AuthError::Expired)));
    // Negative control: a ticket made after the change works.
    let Ok(PasswordStep::NeedCode { ticket }) = w.login("owner", "a brand new password", ip(2), T0 + 90) else { panic!() };
    assert!(w.auth.login_code(&ticket, &code(&secret, T0 + 90), false, ip(2), "t", T0 + 90).is_ok());
}

#[test]
fn l3_lines_cut_off_the_log_stay_visible_after_a_restart() {
    let dir = std::env::temp_dir().join(format!("maarse-security-l3-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    let entry = || audit::Entry { actor: "owner".into(), action: "request".into(), outcome: "allowed".into(), ..Default::default() };
    let log = audit::AuditLog::open(&dir, audit::Config::default());
    for n in 0..6 {
        log.append_at(entry(), 1_000 + n).unwrap();
    }
    let path = dir.join(audit::FILE);
    // Negative control: a plain restart adds no gap.
    let again = audit::AuditLog::open(&dir, audit::Config::default());
    assert_eq!(again.verify()["ok"], true);
    let text = std::fs::read_to_string(&path).unwrap();
    assert!(!text.contains("audit.gap"));
    let kept: String = text.lines().take(3).map(|l| format!("{l}\n")).collect();
    std::fs::write(&path, kept).unwrap();
    let after = audit::AuditLog::open(&dir, audit::Config::default());
    after.append_at(entry(), 2_000).unwrap();
    assert!(std::fs::read_to_string(&path).unwrap().contains("audit.gap"));
    assert_eq!(after.verify()["ok"], false, "{}", after.verify());
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn l4_a_cell_cannot_give_rights_on_a_backbone_where_the_maker_has_none() {
    use access::store::{Actor, Ctx, People, Store};
    let w = world("l4");
    let anna = w.add("anna", "admin");
    let vera = w.add("vera", "viewer");
    let owner = w.auth.account_by_login("owner").unwrap().id;
    let set = |id: &str, list: &[(&str, &str)]| w.auth.set_groups(&owner, id, list.iter().map(|(b, g)| GA { backbone: (*b).into(), group: (*g).into() }).collect()).unwrap();
    set(&anna, &[("local", "admin"), ("far", "viewer")]);
    set(&vera, &[("far", "viewer")]);
    let people = access::AuthPeople(w.auth.clone());
    assert!(people.person(&anna).is_some());
    let backbones = vec!["local".to_string(), "far".to_string()];
    let actor = Actor { account: anna.clone(), ip: "127.0.0.1".into(), via: "session".into() };
    let ctx = Ctx { actor: &actor, people: &people, backbones: &backbones };
    let mut store = Store::fresh();
    let err = store.set_cell(&ctx, "viewer", "pages", "change").unwrap_err();
    assert_eq!(err.code, "escalation");
    // Negative control: where the group is only given here, the same edit is fine.
    set(&vera, &[("local", "viewer")]);
    set(&anna, &[("local", "admin")]);
    assert!(store.set_cell(&ctx, "viewer", "pages", "change").is_ok());
}

#[test]
fn l5_owner_on_a_connected_backbone_is_not_owner_here() {
    let w = world("l5");
    let anna = w.add("anna", "admin");
    let owner = w.auth.account_by_login("owner").unwrap().id;
    let groups = |list: &[(&str, &str)]| list.iter().map(|(b, g)| GA { backbone: (*b).into(), group: (*g).into() }).collect::<Vec<_>>();
    w.auth.set_groups(&owner, &anna, groups(&[("far", "owner"), ("local", "admin")])).unwrap();
    // The only Owner of this server cannot be demoted on the strength of an Owner elsewhere.
    assert!(matches!(w.auth.set_groups(&anna, &owner, groups(&[("local", "admin")])), Err(AuthError::Refused(_))));
    assert!(matches!(w.auth.recover_owner_locally(Some("anna")), Err(AuthError::Invalid(_))));
    // Negative control.
    w.auth.set_groups(&owner, &anna, groups(&[("local", "owner")])).unwrap();
    assert!(w.auth.set_groups(&anna, &owner, groups(&[("local", "admin")])).is_ok());
}

#[test]
fn l6_the_old_password_hash_goes_after_the_first_login() {
    let w = world("l6");
    let old = w.dir.join("admin.hash.migrated");
    std::fs::write(&old, "salt:1:hash").unwrap();
    let _ = w.login("owner", "wrong wrong wrong", ip(2), T0);
    assert!(old.exists(), "negative control: a failed login changes nothing");
    w.login("owner", PW, ip(2), T0 + 1).map(|_| ()).unwrap();
    assert!(!old.exists());
}

#[test]
fn l7_dangerous_actions_stop_when_the_audit_log_cannot_be_written() {
    let w = world("l7");
    let admin = format!("Cookie: {}", w.cookie("owner"));
    assert_eq!(status(w.gate("POST", "/api/settings", &admin)), "ok", "negative control");
    let _ = std::fs::remove_file(w.dir.join(audit::FILE));
    std::fs::create_dir(w.dir.join(audit::FILE)).unwrap();
    assert_eq!(status(w.gate("POST", "/api/settings", &admin)), "503 audit_unavailable");
    assert_eq!(status(w.gate("POST", "/api/access/cell", &admin)), "503 audit_unavailable");
    assert_eq!(status(w.gate("GET", "/api/telemetry", &admin)), "ok", "looking still works");
    let _ = std::fs::remove_dir(w.dir.join(audit::FILE));
    assert_eq!(status(w.gate("POST", "/api/settings", &admin)), "ok");
}

#[test]
fn m1_a_password_needs_the_proxy_and_https() {
    let local = IpAddr::from([127, 0, 0, 1]);
    let far = ip(5);
    let https = "POST / HTTP/1.1\r\nX-Forwarded-For: 198.51.100.9\r\nX-Forwarded-Proto: https\r\n";
    let http = "POST / HTTP/1.1\r\nX-Forwarded-For: 198.51.100.9\r\nX-Forwarded-Proto: http\r\n";
    let ok = accounts::password_ok_via;
    assert!(!ok(far, "POST / HTTP/1.1\r\n", true, None), "a direct connection from elsewhere");
    assert!(!ok(far, https, true, None), "it cannot claim to be the proxy");
    assert!(!ok(local, http, true, None), "the proxy says the browser used plain HTTP");
    assert!(!ok(local, "POST / HTTP/1.1\r\nX-Forwarded-Proto: https\r\nX-Forwarded-Proto: http\r\n", true, None));
    // Negative controls: the proxy with HTTPS, this machine directly, and a proxy on another machine that is named.
    assert!(ok(local, https, true, None));
    assert!(ok(local, "POST / HTTP/1.1\r\n", true, None));
    assert!(ok(far, https, true, Some(far)));
    assert!(!ok(far, http, true, Some(far)));
}

#[test]
fn m8_addresses_are_shortened_in_texts() {
    let r = audit::redact_addresses;
    assert_eq!(r("{\"peer\":\"92.43.75.12:4242\"}"), "{\"peer\":\"92.43.75.x:4242\"}");
    assert_eq!(r("banned 92.43.75.12: too fast, 10.1.2.0/24."), "banned 92.43.75.x: too fast, 10.1.2.x/24.");
    assert_eq!(r("[2001:db8:1:2::9]:4242 and 2001:db8:1:2::9"), "[2001:db8:1::x]:4242 and 2001:db8:1::x");
    // A label written straight before the address, also one made of hex letters only.
    assert_eq!(r("from:203.0.113.7"), "from:203.0.113.x");
    assert_eq!(r("bad:203.0.113.7:4242"), "bad:203.0.113.x:4242");
    assert_eq!(r("peer:2001:db8:1:2::9"), "peer:2001:db8:1::x");
    // Negative control: what is not an address stays.
    for same in ["127.0.0.1:8080 and ::1", "at 12:34:56 version 0.9.51", "maarse_core::dedup::add", "ab12ab12ab12ab12ab12ab12ab12ab12", "0.0.0.0:4343", "from:here version:1.2.3", "std::add"] {
        assert_eq!(r(same), same);
    }
}
