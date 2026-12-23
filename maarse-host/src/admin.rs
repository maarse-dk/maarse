//! Dashboard login and sessions for maarse-server: the thin layer the web code uses. The real work (accounts,
//! two-step login, TOTP, sessions, API tokens) is in `accounts.rs`; the HTTP endpoints are in `accounts_http.rs`.
//!
//! * Today's single password (`admin.hash`) becomes the account `owner` at the first start of this version, and
//!   today's read-only token becomes the API token "MCP (read only)". The Owner sets up 2FA at the first login.
//! * At the first start with no account a random password is made and written to `<data>/admin-password.txt`
//!   (delete that file after reading it); `maarse-server --set-admin-password <password>` sets another.
//! * A login gives a session cookie (HttpOnly, SameSite=Strict, 12 hours, 2 hours idle).
//! * 5 wrong passwords or codes lock the login name and the IP address for 15 minutes.
//!
//! The dashboard is plain HTTP: a password is refused over plain HTTP from another computer unless the
//! dashboard runs behind HTTPS (`--dashboard-https`); use a reverse proxy such as Caddy or nginx, or an SSH tunnel.

use crate::accounts;
use std::path::Path;
#[cfg(test)]
use std::net::IpAddr;
#[cfg(test)]
use std::sync::Mutex;

/// Tests that log in hold this: the accounts and sessions are shared by the whole process.
#[cfg(test)]
pub(crate) static TEST_LOCK: Mutex<()> = Mutex::new(());

/// Opens the accounts of this data folder (migrating today's `admin.hash` and read-only token the first time).
/// Call once at start.
pub fn load_sessions(data_dir: &Path) {
    let _ = accounts::instance(data_dir);
}

/// Sets the password of the account `owner` and ends its sessions (`--set-admin-password`).
pub fn set_password(data_dir: &Path, password: &str) -> std::io::Result<()> {
    accounts::instance(data_dir).set_owner_password(password)
}

/// Makes the account `owner` with a random password at the first start and saves the password for the
/// local operator in `admin-password.txt`. The owner must set up 2FA at the first login.
pub fn ensure_password(data_dir: &Path) -> std::io::Result<Option<String>> {
    use std::io::Write;
    let auth = accounts::instance(data_dir);
    let Some(pw) = auth.ensure_owner()? else { return Ok(None) };
    let mut options = std::fs::OpenOptions::new();
    options.create(true).truncate(true).write(true);
    #[cfg(unix)] {
        use std::os::unix::fs::OpenOptionsExt;
        options.mode(0o600);
    }
    let mut file = options.open(data_dir.join("admin-password.txt"))?;
    writeln!(file, "{pw}\n(delete this file once you have the password; you will be asked to set up 2FA at the first login)")?;
    file.sync_all()?;
    Ok(Some(pw))
}

/// A session without the password and code steps, for tests that need a signed-in dashboard request.
#[cfg(test)]
pub fn login(data_dir: &Path, _ip: IpAddr, _password: &str) -> Option<String> {
    Some(accounts::instance(data_dir).test_session(accounts::OWNER_LOGIN))
}

/// Ends the session of this token, if the accounts are open.
pub fn logout(token: &str) {
    if let Some(a) = accounts::current() {
        a.logout(token);
    }
}

/// The session token from a request's Cookie header when it is a live session that may use the dashboard.
/// A session that may only set up 2FA is not one (the account endpoints take it).
pub fn session(head: &str) -> Option<String> {
    let token = accounts::cookie_value(head, "maarse_session")?;
    let p = accounts::current()?.principal(&token, accounts::unix_now())?;
    (!p.setup_only).then_some(token)
}

// ---- The API token "MCP (read only)" (for the MCP and other tools that only look) ----

/// Paths meant for a read-only token, fetched with GET. Nothing reads this list today: what such a token may fetch
/// is decided by the access table.
pub const READONLY_PATHS: &[&str] = &[
    "/api/telemetry",
    "/api/debug/snapshot",
    "/api/debug/events",
    "/api/debug/log",
    "/api/service/status",
    "/api/service/log",
];

/// Is there a token "MCP (read only)"? Other read-only tokens are not counted.
pub fn readonly_exists(data_dir: &Path) -> bool {
    accounts::instance(data_dir).mcp_token_exists()
}

/// Makes a new read-only token (the old one stops working) and returns it once; only its SHA-256 is kept.
pub fn create_readonly_token(data_dir: &Path) -> std::io::Result<String> {
    create_readonly_token_by(data_dir, accounts::OWNER_LOGIN)
}

/// The same, recorded as made by `maker` (an account id or login name): the token never has more than that
/// person, and goes when they do.
pub fn create_readonly_token_by(data_dir: &Path, maker: &str) -> std::io::Result<String> {
    accounts::instance(data_dir).replace_mcp_token(maker, accounts::unix_now())
}

/// Removes the read-only token.
pub fn revoke_readonly_token(data_dir: &Path) {
    accounts::instance(data_dir).revoke_api_token(accounts::MCP_TOKEN_ID);
}

/// Does this bearer token stand for a live API token of scope `read`?
pub fn readonly_token_ok(data_dir: &Path, token: &str) -> bool {
    accounts::instance(data_dir).api_token(token, accounts::unix_now()).is_some_and(|t| t.scope == "read")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn readonly_token_roundtrip() {
        let _alone = TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let dir = std::env::temp_dir().join(format!("maarse-admin-ro-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        set_password(&dir, "a long test password").unwrap();
        assert!(!readonly_exists(&dir));
        assert!(!readonly_token_ok(&dir, &"a".repeat(64)));
        let token = create_readonly_token(&dir).unwrap();
        assert!(readonly_exists(&dir));
        assert!(readonly_token_ok(&dir, &token));
        assert!(!readonly_token_ok(&dir, &"0".repeat(64)));
        {
            use sha2::Digest;
            let stored = crate::accounts::hex(&sha2::Sha256::digest(token.as_bytes()));
            assert!(!readonly_token_ok(&dir, &stored), "the stored hash is not a credential");
        }
        assert!(!std::fs::read_to_string(dir.join("accounts.json")).unwrap().contains(&token));
        let second = create_readonly_token(&dir).unwrap();
        assert!(!readonly_token_ok(&dir, &token), "a new token replaces the old one");
        assert!(readonly_token_ok(&dir, &second));
        revoke_readonly_token(&dir);
        assert!(!readonly_token_ok(&dir, &second));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn first_password_session_cookie_and_setup_only_sessions() {
        let _alone = TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let dir = std::env::temp_dir().join(format!("maarse-admin-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        load_sessions(&dir);
        let pw = ensure_password(&dir).unwrap().expect("a first password");
        assert!(ensure_password(&dir).unwrap().is_none(), "only once");
        assert!(std::fs::read_to_string(dir.join("admin-password.txt")).unwrap().starts_with(&pw));
        let auth = accounts::instance(&dir);
        let ip: IpAddr = "203.0.113.9".parse().unwrap();
        let t = accounts::unix_now();
        // The first login of the Owner only reaches the 2FA setup: it is not a dashboard session.
        let accounts::PasswordStep::Session { token, setup_required, .. } = auth.login_password("owner", &pw, ip, "t", None, t).unwrap() else { panic!() };
        assert!(setup_required);
        let head = format!("GET / HTTP/1.1\r\nHost: x\r\nCookie: a=b; maarse_session={token}\r\n\r\n");
        assert_eq!(session(&head), None, "a setup-only session does not open the dashboard");
        assert!(accounts::principal_from_head(&head).is_some_and(|p| p.setup_only));
        // A full session does.
        let full = login(&dir, ip, &pw).unwrap();
        let head2 = format!("GET / HTTP/1.1\r\nCookie: maarse_session={full}\r\n\r\n");
        assert_eq!(session(&head2), Some(full.clone()));
        // A restart keeps it (only the hash is on disk); a new password ends it.
        load_sessions(&dir);
        assert_eq!(session(&head2), Some(full.clone()));
        assert!(!std::fs::read_to_string(dir.join("dashboard-sessions.json")).unwrap().contains(&full));
        logout(&full);
        assert_eq!(session(&head2), None);
        let again = login(&dir, ip, &pw).unwrap();
        let head3 = format!("GET / HTTP/1.1\r\nCookie: maarse_session={again}\r\n\r\n");
        assert!(session(&head3).is_some());
        set_password(&dir, "a new password for this test").unwrap();
        assert!(session(&head3).is_none(), "password rotation invalidates active sessions");
        assert!(auth.login_password("owner", "a new password for this test", ip, "t", None, t + 1).is_ok());
        assert!(accounts::instance(&dir).login_password("owner", &pw, ip, "t", None, t + 2).is_err());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
