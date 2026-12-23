//! The separate TLS port a hub connects to (default 4344), its certificates, and the requests it may make.
//!
//! * The server keeps its own small certificate authority for this port (`hub-feed-ca*.pem`, apart from the
//!   gateway authority) and a server certificate for the host name in the pairing code. A hub checks the
//!   SHA-256 pin of that certificate when it pairs, receives the authority certificate in the answer and
//!   trusts the authority from then on, so a renewed server certificate does not break a paired hub.
//! * Requests (HTTP/1.1 over TLS, one request per connection, JSON):
//!   `POST /hub/v1/pair`, `GET /hub/v1/feed`, `POST /hub/v1/command`, `POST /hub/v1/lower`,
//!   `POST /hub/v1/disconnect`, `POST /hub/v1/read` (see `read.rs`). Everything except pairing needs `Authorization: Bearer <token>`.
//! * Every feed and every command answer is a signed envelope (see [`Service::envelope`]).

use super::commands::{self, Context, Executor};
use super::feed::{self, FeedSource};
use super::{AuthError, Ceiling, HubRecord, Hubs, PairError, clean_name, from_hex, hex, unix_now};
use crate::audit::{self, Entry};
use ed25519_dalek::{Signer, SigningKey};
use rcgen::{BasicConstraints, CertificateParams, DnType, ExtendedKeyUsagePurpose, IsCa, Issuer, KeyPair, KeyUsagePurpose};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, pem::PemObject};
use rustls::{ServerConfig, ServerConnection, StreamOwned};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// The default port of the hub feed.
pub const DEFAULT_PORT: u16 = 4344;
const MAX_OPEN: usize = 32;
const REQUEST_TIMEOUT: Duration = Duration::from_secs(15);
const MAX_HEAD: usize = 8 * 1024;
const MAX_BODY: usize = 80 * 1024;

pub const CA_FILE: &str = "hub-feed-ca.pem";
const CA_KEY_FILE: &str = "hub-feed-ca-key.pem";
const CERT_FILE: &str = "hub-feed-cert.pem";
const KEY_FILE: &str = "hub-feed-key.pem";
const HOSTS_FILE: &str = "hub-feed-hosts.txt";
const EXPIRES_FILE: &str = "hub-feed-cert-expires.txt";
const CA_LIFETIME: u64 = 10 * 365 * 86400;
pub(crate) const CERT_LIFETIME: u64 = 365 * 86400;
pub(crate) const RENEW_BEFORE: u64 = 30 * 86400;
const MAX_HOSTS: usize = 8;

/// Signed in front of the feed payload.
pub const FEED_DOMAIN: &[u8] = b"maarse/hub-feed/v1\n";
/// Signed in front of the answer to a command.
pub const REPLY_DOMAIN: &[u8] = b"maarse/hub-reply/v1\n";

/// The status and JSON body of an answer.
pub struct Response {
    pub status: u16,
    pub body: Value,
}

/// An answer with this status and body.
pub(super) fn reply(status: u16, body: Value) -> Response {
    Response { status, body }
}

/// A refusal with a fixed code and a message.
pub(super) fn fail(status: u16, code: &str, message: &str) -> Response {
    reply(status, json!({"ok": false, "code": code, "message": message}))
}

/// The parts of an HTTP request the feed port uses.
pub struct Request {
    pub method: String,
    pub path: String,
    pub query: String,
    pub bearer: String,
    pub body: Vec<u8>,
}

/// Everything the feed port needs, built once at start.
pub struct Service {
    pub dir: PathBuf,
    pub hubs: Hubs,
    pub source: Box<dyn FeedSource>,
    pub exec: Box<dyn Executor>,
    signer: SigningKey,
    /// This backbone's node address (hex).
    pub address: String,
    /// Where the feed port listens; `None` when it is switched off.
    pub bind: Option<SocketAddr>,
    /// The host name hubs are told to connect to, when the setting names one.
    pub public_host: Option<String>,
    port: Mutex<Option<u16>>,
    /// Rate limit and audit memory of the reads.
    pub(super) reads: super::read::Limits,
}

static SERVICE: Mutex<Option<Arc<Service>>> = Mutex::new(None);

/// The running service, once [`start`] has been called.
pub fn service() -> Option<Arc<Service>> {
    SERVICE.lock().unwrap_or_else(|e| e.into_inner()).clone()
}

impl Service {
    /// Builds the service; the signing key comes from the seed and no port is open yet.
    pub fn new(
        dir: &Path, source: Box<dyn FeedSource>, exec: Box<dyn Executor>, signing_seed: [u8; 32], address: &str, bind: Option<SocketAddr>, public_host: Option<String>,
    ) -> Service {
        Service {
            dir: dir.to_path_buf(), hubs: Hubs::new(dir), source, exec, signer: SigningKey::from_bytes(&signing_seed), address: address.to_string(), bind, public_host,
            port: Mutex::new(None), reads: Default::default(),
        }
    }

    /// This backbone's public signing key (hex): what a hub verifies the feed with.
    pub fn public_key(&self) -> String {
        hex(&self.signer.verifying_key().to_bytes())
    }

    /// The port the feed listens on, `None` when it is not listening.
    pub fn port(&self) -> Option<u16> {
        *self.port.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// `{"payload": "<json text>", "sig": "<hex>", "signer": "<hex public key>"}`. The signature covers the domain
    /// text followed by the exact bytes of `payload`, so nothing has to be re-serialised to check it.
    pub fn envelope(&self, domain: &[u8], payload: &Value) -> Value {
        let text = payload.to_string();
        let mut bytes = domain.to_vec();
        bytes.extend_from_slice(text.as_bytes());
        json!({"payload": text, "sig": hex(&self.signer.sign(&bytes).to_bytes()), "signer": self.public_key()})
    }

    // ---- the pairing code ----

    /// Makes a pairing code for a new hub: `MHUB1;<host>;<port>;<secret>;<pin>;<address>;<name>`. The feed port is
    /// started when it is not running yet. The code is shown once; only a hash of the secret is kept.
    pub fn create_pairing_code(self: &Arc<Self>, host: &str, label: &str, created_by: &str, now: u64) -> Result<(String, u64), String> {
        let Some(bind) = self.bind else {
            return Err("The hub feed is switched off. Remove --hub-feed off from the settings and restart.".into());
        };
        let host = host.trim().to_ascii_lowercase();
        if !valid_host(&host) {
            return Err("Enter the address hubs use to reach this backbone, for example backbone.example.org.".into());
        }
        let label = clean_name(label, 32);
        if label.is_empty() {
            return Err("Name this backbone for the hub (letters, digits and spaces).".into());
        }
        ensure_certificates(&self.dir, &host)?;
        let port = start_listening(self, bind)?;
        let pin = certificate_pin(&self.dir)?;
        let (secret, expires) = self.hubs.create_pairing(&label, created_by, now)?;
        Ok((format!("MHUB1;{host};{port};{secret};{pin};{};{label}", self.address), expires))
    }

    // ---- the requests ----

    /// Answers one request. `ip` is the hub's address (full; shortened where it is stored for lists).
    pub fn handle(&self, req: &Request, ip: &str, now: u64) -> Response {
        match (req.method.as_str(), req.path.as_str()) {
            ("POST", "/hub/v1/pair") => self.pair(&req.body, ip, now),
            ("GET", "/hub/v1/feed") => self.with_hub(req, ip, now, |hub| self.feed(hub, &req.query, now)),
            ("POST", "/hub/v1/read") => self.with_hub(req, ip, now, |hub| super::read::run(self, hub, &req.body, ip, now)),
            ("POST", "/hub/v1/command") => self.with_hub(req, ip, now, |hub| self.command(hub, &req.body, ip, now)),
            ("POST", "/hub/v1/lower") => self.with_hub(req, ip, now, |hub| self.lower(hub, ip, now)),
            ("POST", "/hub/v1/disconnect") => self.with_hub(req, ip, now, |hub| self.disconnect(hub, ip, now)),
            _ => fail(404, "not_found", "Unknown request."),
        }
    }

    /// Checks the bearer credential and runs `then` for the hub it belongs to; otherwise answers why not.
    fn with_hub(&self, req: &Request, ip: &str, now: u64, then: impl FnOnce(&HubRecord) -> Response) -> Response {
        match self.hubs.authenticate(&req.bearer, ip, now) {
            Ok(hub) => then(&hub),
            Err(AuthError::Revoked) => fail(401, "revoked", "This backbone has stopped letting this hub see it."),
            Err(AuthError::Throttled) => fail(429, "throttled", "Too many wrong credentials. Wait a minute."),
            Err(AuthError::Bad) => fail(401, "bad_credential", "The credential is not valid."),
        }
    }

    /// Takes a pairing code and the key of the hub, makes its credential with the ceiling `read`, and writes the audit log.
    fn pair(&self, body: &[u8], ip: &str, now: u64) -> Response {
        let Ok(request) = serde_json::from_slice::<Value>(body) else { return fail(400, "bad_request", "Send JSON.") };
        // One answer for every kind of failure, so the answer does not say whether a code is pending.
        let refused = || fail(403, "pairing_refused", "The pairing code is wrong, used or expired.");
        let (Some(secret), Some(hub_key)) = (request["secret"].as_str(), request["hubKey"].as_str()) else { return fail(400, "bad_request", "Send secret and hubKey.") };
        let key_ok = from_hex(hub_key).and_then(|k| <[u8; 32]>::try_from(k).ok()).is_some_and(|k| ed25519_dalek::VerifyingKey::from_bytes(&k).is_ok());
        if !key_ok {
            return fail(400, "bad_request", "hubKey must be an Ed25519 public key in 64 hex digits.");
        }
        let (label, made_by) = match self.hubs.take_pairing(secret, ip, now) {
            Ok(found) => found,
            // Not written to the audit log: a blocked address could otherwise fill it.
            Err(PairError::Throttled) => return fail(429, "throttled", "Too many wrong pairing codes from this address. Wait 15 minutes."),
            Err(PairError::NoCode | PairError::Wrong) => {
                audit::record(&self.dir, Entry {
                    actor: "system".into(), via: "hub".into(), ip: ip.into(), action: "backbones.pairing.failed".into(), row: Some("backbones".into()), outcome: "denied".into(),
                    note: "a hub tried a wrong, used or expired pairing code".into(), ..Entry::default()
                });
                return refused();
            }
        };
        let name = clean_name(request["hubName"].as_str().unwrap_or(""), 32);
        let name = if name.is_empty() { "hub".to_string() } else { name };
        let ca = std::fs::read_to_string(self.dir.join(CA_FILE)).unwrap_or_default();
        match self.hubs.add_hub(&name, &label, hub_key, &made_by, ip, now) {
            Ok((id, token)) => {
                audit::record(&self.dir, Entry {
                    actor: made_by.clone(), via: "hub".into(), ip: ip.into(), action: "backbones.hub.paired".into(), row: Some("backbones".into()), target: id.clone(),
                    after: json!({"name": name, "label": label, "ceiling": "read", "hubKey": hub_key.chars().take(16).collect::<String>()}), outcome: "ok".into(),
                    note: "paired with the code made by this person".into(), ..Entry::default()
                });
                reply(200, json!({
                    "ok": true, "credential": id, "token": token, "ceiling": "read", "ca": ca,
                    "backbone": {"name": label, "address": self.address, "key": self.public_key(), "version": self.source.version()},
                }))
            }
            Err(message) => fail(409, "cannot_pair", &message),
        }
    }

    /// The signed feed, when the ceiling of the hub allows reading.
    fn feed(&self, hub: &HubRecord, query: &str, now: u64) -> Response {
        let ceiling = hub.effective(now);
        if ceiling < Ceiling::Read {
            return fail(403, "ceiling", &format!("{} lets this hub see nothing right now.", hub.label));
        }
        let since = query.split('&').find_map(|kv| kv.strip_prefix("since=")).and_then(|v| v.parse::<u64>().ok()).unwrap_or(0);
        let who = feed::Identity { name: &hub.label, address: &self.address, credential: &hub.id, ceiling: ceiling.id(), ceiling_until: hub.until.filter(|_| ceiling > Ceiling::Read) };
        reply(200, self.envelope(FEED_DOMAIN, &feed::build(self.source.as_ref(), &who, since, now)))
    }

    /// Runs a signed command and signs the answer, which names the hub and the nonce.
    fn command(&self, hub: &HubRecord, body: &[u8], ip: &str, now: u64) -> Response {
        let cx = Context { dir: &self.dir, hubs: &self.hubs, exec: self.exec.as_ref(), address: &self.address, name: &hub.label };
        let (status, answer) = commands::run(&cx, hub, body, ip, now);
        // The answer names the credential and the nonce, so a hub can tie it to its request.
        let mut payload = answer;
        payload["v"] = json!(1);
        payload["kind"] = json!("maarse-hub-reply");
        payload["hub"] = json!(hub.id);
        payload["time"] = json!(now);
        payload["nonce"] = serde_json::from_slice::<Value>(body).ok().and_then(|e| e["command"].as_str().and_then(|c| serde_json::from_str::<Value>(c).ok())).map(|c| c["nonce"].clone()).unwrap_or(Value::Null);
        reply(status, self.envelope(REPLY_DOMAIN, &payload))
    }

    /// Lowers the ceiling at the hub's own request and writes the audit log when it changed.
    fn lower(&self, hub: &HubRecord, ip: &str, now: u64) -> Response {
        match self.hubs.lower(&hub.id, now) {
            Some((before, after)) => {
                if before.ceiling != after.ceiling {
                    audit::record(&self.dir, Entry {
                        actor: format!("hub {}", hub.name), via: "hub".into(), ip: ip.into(), action: "backbones.hub.ceiling.lowered".into(), row: Some("backbones".into()),
                        target: hub.id.clone(), before: json!({"ceiling": before.ceiling.id()}), after: json!({"ceiling": after.ceiling.id()}), outcome: "ok".into(),
                        note: "the hub lowered its own ceiling".into(), ..Entry::default()
                    });
                }
                reply(200, json!({"ok": true, "ceiling": after.ceiling.id()}))
            }
            None => fail(404, "not_found", "No such hub."),
        }
    }

    /// The hub drops itself: same effect as a revoke from this side.
    fn disconnect(&self, hub: &HubRecord, ip: &str, now: u64) -> Response {
        match self.hubs.revoke(&hub.id, now) {
            Some(before) => {
                audit::record(&self.dir, Entry {
                    actor: format!("hub {}", hub.name), via: "hub".into(), ip: ip.into(), action: "backbones.hub.disconnected".into(), row: Some("backbones".into()), target: hub.id.clone(),
                    before: super::Hubs::view(&before, now), outcome: "ok".into(), note: "the hub disconnected itself".into(), ..Entry::default()
                });
                reply(200, json!({"ok": true}))
            }
            None => fail(404, "not_found", "No such hub."),
        }
    }
}

// ------------------------------------------------------------------------------------------------------------
// Certificates
// ------------------------------------------------------------------------------------------------------------

/// Whether the text is an IP address or a well formed DNS name.
pub fn valid_host(host: &str) -> bool {
    host.parse::<std::net::IpAddr>().is_ok()
        || (!host.is_empty()
            && host.len() <= 253
            && host.split('.').all(|label| {
                !label.is_empty() && label.len() <= 63 && !label.starts_with('-') && !label.ends_with('-') && label.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-')
            }))
}

/// The text of a file without surrounding white space, empty when it cannot be read.
fn read_trimmed(path: &Path) -> String {
    std::fs::read_to_string(path).map(|t| t.trim().to_string()).unwrap_or_default()
}

/// Writes a text file; a private one with restricted access.
pub(crate) fn write_file(path: &Path, text: &str, private: bool) -> Result<(), String> {
    let result = if private { crate::private_file::write(path, text.as_bytes(), true) } else { std::fs::write(path, text) };
    result.map_err(|e| format!("could not write {}: {e}", path.display()))
}

/// Sets the period a certificate is valid, from a day before `now`.
fn validity(params: &mut CertificateParams, now: u64, lifetime: u64) -> Result<(), String> {
    // One day of slack for clock differences between the two servers.
    params.not_before = time::OffsetDateTime::from_unix_timestamp(now as i64 - 86400).map_err(|e| e.to_string())?;
    params.not_after = time::OffsetDateTime::from_unix_timestamp((now + lifetime) as i64).map_err(|e| e.to_string())?;
    Ok(())
}

/// The settings of the server's own certificate authority.
fn ca_params(now: u64) -> Result<CertificateParams, String> {
    let mut params = CertificateParams::default();
    // Shown in the trust store of a device that installs it, so it carries the product name as people read it.
    params.distinguished_name.push(DnType::CommonName, "Må:rse backbone CA");
    params.is_ca = IsCa::Ca(BasicConstraints::Constrained(0));
    params.key_usages = vec![KeyUsagePurpose::KeyCertSign, KeyUsagePurpose::CrlSign];
    validity(&mut params, now, CA_LIFETIME)?;
    Ok(params)
}

/// The settings of a server certificate for these hosts.
fn leaf_params(hosts: &[String], now: u64) -> Result<CertificateParams, String> {
    let mut params = CertificateParams::new(hosts.to_vec()).map_err(|e| e.to_string())?;
    params.distinguished_name.push(DnType::CommonName, hosts.first().map(String::as_str).unwrap_or("maarse"));
    params.is_ca = IsCa::NoCa;
    params.key_usages = vec![KeyUsagePurpose::DigitalSignature];
    params.extended_key_usages = vec![ExtendedKeyUsagePurpose::ServerAuth];
    validity(&mut params, now, CERT_LIFETIME)?;
    Ok(params)
}

/// The next DER element: (tag, content, what follows).
fn der(data: &[u8]) -> Option<(u8, &[u8], &[u8])> {
    let (&tag, rest) = data.split_first()?;
    let (&first, mut rest) = rest.split_first()?;
    let mut len = usize::from(first);
    if first & 0x80 != 0 {
        let (bytes, after) = rest.split_at_checked(usize::from(first & 0x7f))?;
        len = bytes.iter().try_fold(0usize, |n, b| n.checked_mul(256).map(|n| n + usize::from(*b)))?;
        rest = after;
    }
    let (content, after) = rest.split_at_checked(len)?;
    Some((tag, content, after))
}

/// When a certificate (PEM) stops being valid, in Unix seconds.
fn not_after(pem: &str) -> Option<u64> {
    let certificate = CertificateDer::pem_slice_iter(pem.as_bytes()).next()?.ok()?;
    let (_, body, _) = der(certificate.as_ref())?;
    let (_, mut fields, _) = der(body)?;
    // The optional version, then the serial number, the signature algorithm and the issuer.
    let skip = if fields.first() == Some(&0xa0) { 4 } else { 3 };
    for _ in 0..skip {
        fields = der(fields)?.2;
    }
    let (_, validity, _) = der(fields)?;
    let (tag, time, _) = der(der(validity)?.2)?;
    let time = std::str::from_utf8(time).ok()?;
    let (year, rest) = match tag {
        0x17 => {
            let y: u64 = time.get(..2)?.parse().ok()?;
            (if y < 50 { 2000 + y } else { 1900 + y }, time.get(2..)?)
        }
        0x18 => (time.get(..4)?.parse().ok()?, time.get(4..)?),
        _ => return None,
    };
    let part = |at: usize| rest.get(at..at + 2)?.parse::<u64>().ok();
    let (month, day) = (part(0)?, part(2)?);
    // Days since 1970 (Howard Hinnant's civil calendar).
    let y = if month <= 2 { year - 1 } else { year };
    let of_year = (153 * if month > 2 { month - 3 } else { month + 9 } + 2) / 5 + day - 1;
    let days = (y / 400 * 146_097 + (y % 400) * 365 + (y % 400) / 4 - (y % 400) / 100 + of_year).checked_sub(719_468)?;
    Some(days * 86_400 + part(4)? * 3_600 + part(6)? * 60 + part(8)?)
}

/// A warning from a year before the authority ends.
fn authority_ends_soon(pem: &str, now: u64) -> Option<String> {
    let left = not_after(pem)?.saturating_sub(now) / 86_400;
    (left <= 365).then(|| format!("  The server's certificate authority ends in {left} days. To make a new one, delete {CA_FILE} and {CA_KEY_FILE} in the data folder and restart; then install the new certificate on your devices and pair connected hubs again."))
}

/// The key of this server's own certificate authority; the authority is made on first use (`true`). The hub
/// feed and the dashboard's HTTPS (`dashboard_tls.rs`) share it, so a person or a hub trusts one authority.
pub(crate) fn authority(dir: &Path, now: u64) -> Result<(KeyPair, bool), String> {
    static MAKING: Mutex<()> = Mutex::new(());
    let _one = MAKING.lock().unwrap_or_else(|e| e.into_inner());
    match (std::fs::read_to_string(dir.join(CA_FILE)), std::fs::read_to_string(dir.join(CA_KEY_FILE))) {
        (Ok(certificate), Ok(key)) => {
            // Said once per start: the authority is never renewed by itself.
            static SAID: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
            if let Some(warning) = authority_ends_soon(&certificate, now)
                && !SAID.swap(true, std::sync::atomic::Ordering::Relaxed)
            {
                crate::settings::report(warning, true);
            }
            Ok((KeyPair::from_pem(&key).map_err(|e| e.to_string())?, false))
        }
        _ => {
            let key = KeyPair::generate().map_err(|e| e.to_string())?;
            let certificate = ca_params(now)?.self_signed(&key).map_err(|e| e.to_string())?;
            write_file(&dir.join(CA_FILE), &certificate.pem(), false)?;
            write_file(&dir.join(CA_KEY_FILE), &key.serialize_pem(), true)?;
            Ok((key, true))
        }
    }
}

/// A server certificate for `hosts`, signed by the authority: (certificate, private key), both PEM.
pub(crate) fn issue(authority_key: &KeyPair, hosts: &[String], now: u64) -> Result<(String, String), String> {
    issue_with_key(authority_key, None, hosts, now)
}

/// [`issue`] that keeps the private key `kept` (PEM) when it can be read.
pub(crate) fn issue_with_key(authority_key: &KeyPair, kept: Option<&str>, hosts: &[String], now: u64) -> Result<(String, String), String> {
    let authority = ca_params(now)?;
    let issuer = Issuer::from_params(&authority, authority_key);
    let key = match kept.and_then(|pem| KeyPair::from_pem(pem).ok()) {
        Some(key) => key,
        None => KeyPair::generate().map_err(|e| e.to_string())?,
    };
    let leaf = leaf_params(hosts, now)?.signed_by(&key, &issuer).map_err(|e| e.to_string())?;
    Ok((leaf.pem(), key.serialize_pem()))
}

/// Makes the authority on first use, and a server certificate that names `host` (and the hosts used before, up
/// to eight, so hubs paired under another name still verify). Does nothing when the current certificate already
/// does and is not about to expire.
pub fn ensure_certificates(dir: &Path, host: &str) -> Result<(), String> {
    let now = unix_now();
    let _ = std::fs::create_dir_all(dir);
    let (authority_key, created) = authority(dir, now)?;
    let mut hosts: Vec<String> = read_trimmed(&dir.join(HOSTS_FILE)).lines().map(str::to_string).filter(|h| valid_host(h)).collect();
    let known = hosts.iter().any(|h| h == host);
    let expires = read_trimmed(&dir.join(EXPIRES_FILE)).parse::<u64>().unwrap_or(0);
    if !created && known && dir.join(CERT_FILE).is_file() && dir.join(KEY_FILE).is_file() && expires > now + RENEW_BEFORE {
        return Ok(());
    }
    if !known {
        hosts.push(host.to_string());
        while hosts.len() > MAX_HOSTS {
            hosts.remove(0);
        }
    }
    let (certificate, key) = issue(&authority_key, &hosts, now)?;
    write_file(&dir.join(CERT_FILE), &certificate, false)?;
    write_file(&dir.join(KEY_FILE), &key, true)?;
    write_file(&dir.join(HOSTS_FILE), &hosts.join("\n"), false)?;
    write_file(&dir.join(EXPIRES_FILE), &(now + CERT_LIFETIME).to_string(), false)?;
    Ok(())
}

/// The SHA-256 of the server certificate, 64 hex digits: what a pairing code carries as the pin.
pub fn certificate_pin(dir: &Path) -> Result<String, String> {
    let pem = std::fs::read(dir.join(CERT_FILE)).map_err(|e| e.to_string())?;
    let der = CertificateDer::pem_slice_iter(&pem).next().ok_or("The feed certificate is missing.")?.map_err(|_| "The feed certificate is not valid PEM.".to_string())?;
    Ok(hex(&Sha256::digest(der.as_ref())))
}

/// The TLS server settings with the certificate and key of the feed; no client certificate is asked for.
fn tls_config(dir: &Path) -> Result<Arc<ServerConfig>, String> {
    let cert = std::fs::read(dir.join(CERT_FILE)).map_err(|e| e.to_string())?;
    let key = std::fs::read(dir.join(KEY_FILE)).map_err(|e| e.to_string())?;
    let certs = CertificateDer::pem_slice_iter(&cert).collect::<Result<Vec<_>, _>>().map_err(|_| "the feed certificate is not valid PEM".to_string())?;
    let key = PrivateKeyDer::from_pem_slice(&key).map_err(|_| "the feed key is not valid PEM".to_string())?;
    ServerConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
        .with_safe_default_protocol_versions()
        .map_err(|e| e.to_string())?
        .with_no_client_auth()
        .with_single_cert(certs, key)
        .map(Arc::new)
        .map_err(|e| e.to_string())
}

// ------------------------------------------------------------------------------------------------------------
// The listener
// ------------------------------------------------------------------------------------------------------------

static OPEN: AtomicUsize = AtomicUsize::new(0);

/// Starts the listener when it is not running. Returns the port.
pub fn start_listening(service: &Arc<Service>, bind: SocketAddr) -> Result<u16, String> {
    let mut port = service.port.lock().unwrap_or_else(|e| e.into_inner());
    if let Some(p) = *port {
        return Ok(p);
    }
    let listener = crate::settings::bind(bind).map_err(|e| format!("The hub feed could not listen on {bind}: {e}"))?;
    let actual = listener.local_addr().map_err(|e| e.to_string())?.port();
    *port = Some(actual);
    let service = service.clone();
    std::thread::spawn(move || accept_loop(listener, service));
    crate::settings::report(format!("  Hub feed: {} (TLS, pinned certificate; hubs need a pairing code)", bind.ip().to_string() + ":" + &actual.to_string()), false);
    Ok(actual)
}

/// Serves each connection in its own thread and drops new ones while `MAX_OPEN` are open.
fn accept_loop(listener: TcpListener, service: Arc<Service>) {
    for socket in listener.incoming().flatten() {
        if OPEN.load(Ordering::Relaxed) >= MAX_OPEN {
            continue;
        }
        OPEN.fetch_add(1, Ordering::Relaxed);
        let service = service.clone();
        std::thread::spawn(move || {
            let _ = serve(socket, &service);
            OPEN.fetch_sub(1, Ordering::Relaxed);
        });
    }
}

/// A socket that stops when the whole request has taken too long.
struct Limited {
    socket: TcpStream,
    deadline: Instant,
}

impl Read for Limited {
    /// Reads from the socket until the deadline of the request has passed.
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        let left = self.deadline.checked_duration_since(Instant::now()).filter(|d| !d.is_zero()).ok_or_else(|| std::io::Error::new(std::io::ErrorKind::TimedOut, "request too slow"))?;
        self.socket.set_read_timeout(Some(left.min(Duration::from_secs(5))))?;
        self.socket.read(buf)
    }
}

impl Write for Limited {
    /// Writes to the socket.
    fn write(&mut self, buf: &[u8]) -> std::io::Result<usize> {
        self.socket.write(buf)
    }
    /// Flushes the socket.
    fn flush(&mut self) -> std::io::Result<()> {
        self.socket.flush()
    }
}

/// One connection: TLS handshake, one request, one answer.
fn serve(socket: TcpStream, service: &Service) -> std::io::Result<()> {
    let ip = socket.peer_addr().map(|a| a.ip().to_string()).unwrap_or_default();
    socket.set_write_timeout(Some(Duration::from_secs(5)))?;
    let config = tls_config(&service.dir).map_err(std::io::Error::other)?;
    let mut stream = StreamOwned::new(ServerConnection::new(config).map_err(std::io::Error::other)?, Limited { socket, deadline: Instant::now() + REQUEST_TIMEOUT });
    while stream.conn.is_handshaking() {
        stream.conn.complete_io(&mut stream.sock)?;
    }
    let response = match read_request(&mut stream) {
        Ok(request) => service.handle(&request, &ip, unix_now()),
        Err(message) => fail(400, "bad_request", message),
    };
    let text = response.body.to_string();
    let status = match response.status {
        200 => "200 OK", 400 => "400 Bad Request", 401 => "401 Unauthorized", 403 => "403 Forbidden", 404 => "404 Not Found", 409 => "409 Conflict",
        413 => "413 Payload Too Large", 429 => "429 Too Many Requests", _ => "500 Internal Server Error",
    };
    write!(stream, "HTTP/1.1 {status}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n{text}", text.len())?;
    stream.flush()?;
    stream.conn.send_close_notify();
    let _ = stream.flush();
    Ok(())
}

/// Reads one HTTP request, with limits on the size of the head and the body.
fn read_request(stream: &mut impl Read) -> Result<Request, &'static str> {
    let mut buffer = Vec::new();
    let mut chunk = [0u8; 2048];
    let head_end = loop {
        if let Some(at) = buffer.windows(4).position(|w| w == b"\r\n\r\n") {
            break at;
        }
        if buffer.len() > MAX_HEAD {
            return Err("The request head is too large.");
        }
        let n = stream.read(&mut chunk).map_err(|_| "The request could not be read.")?;
        if n == 0 {
            return Err("The request ended too early.");
        }
        buffer.extend_from_slice(&chunk[..n]);
    };
    let head = String::from_utf8_lossy(&buffer[..head_end]).into_owned();
    let mut lines = head.lines();
    let mut first = lines.next().unwrap_or("").split_whitespace();
    let (Some(method), Some(target)) = (first.next(), first.next()) else { return Err("Not an HTTP request.") };
    let (path, query) = target.split_once('?').unwrap_or((target, ""));
    let mut bearer = String::new();
    let mut length = 0usize;
    for line in lines {
        let Some((name, value)) = line.split_once(':') else { continue };
        match name.trim().to_ascii_lowercase().as_str() {
            "authorization" => bearer = value.trim().strip_prefix("Bearer ").unwrap_or("").trim().to_string(),
            "content-length" => length = value.trim().parse().map_err(|_| "Bad Content-Length.")?,
            _ => {}
        }
    }
    if length > MAX_BODY {
        return Err("The request body is too large.");
    }
    let mut body = buffer[head_end + 4..].to_vec();
    while body.len() < length {
        let n = stream.read(&mut chunk).map_err(|_| "The request body could not be read.")?;
        if n == 0 {
            return Err("The request body ended too early.");
        }
        body.extend_from_slice(&chunk[..n]);
    }
    body.truncate(length);
    Ok(Request { method: method.to_string(), path: path.to_string(), query: query.to_string(), bearer, body })
}

// ------------------------------------------------------------------------------------------------------------
// Start
// ------------------------------------------------------------------------------------------------------------

/// Creates the service of this process. `bind`: where the feed port listens (`None`: switched off). The listener
/// starts now when a hub is already paired, and otherwise when the first pairing code is made.
pub fn start(dir: &Path, bind: Option<SocketAddr>, public_host: Option<String>, identity_seed: [u8; 32], address: &str) -> Arc<Service> {
    let service = Arc::new(Service::new(
        dir,
        Box::new(feed::LiveSource { dir: dir.to_path_buf() }),
        Box::new(super::exec::RealExecutor { dir: dir.to_path_buf() }),
        identity_seed,
        address,
        bind,
        public_host,
    ));
    *SERVICE.lock().unwrap_or_else(|e| e.into_inner()) = Some(service.clone());
    let paired = service.hubs.list(unix_now()).iter().any(|h| h.revoked.is_none());
    if let (true, Some(bind)) = (paired, bind) {
        let host = read_trimmed(&dir.join(HOSTS_FILE)).lines().next().unwrap_or("").to_string();
        match ensure_certificates(dir, &host).and_then(|()| start_listening(&service, bind)) {
            Ok(_) => {}
            Err(error) => crate::settings::report(format!("  Hub feed: {error}"), true),
        }
    }
    service
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use crate::hubs::commands::tests::{Double, ADDRESS};
    use crate::hubs::feed::tests::Fixed;

    pub fn test_service(name: &str, bind: Option<SocketAddr>) -> (Arc<Service>, PathBuf) {
        let dir = std::env::temp_dir().join(format!("maarse-hubsrv-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let service = Arc::new(Service::new(&dir, Box::new(Fixed), Box::new(Double::default()), [3u8; 32], ADDRESS, bind, None));
        (service, dir)
    }

    pub fn hub_key() -> SigningKey {
        SigningKey::from_bytes(&[7u8; 32])
    }

    pub fn request(method: &str, path: &str, bearer: &str, body: &Value) -> Request {
        let body = if body.is_null() { Vec::new() } else { body.to_string().into_bytes() };
        Request { method: method.into(), path: path.into(), query: String::new(), bearer: bearer.into(), body }
    }

    /// Pairs the test hub; returns (credential id, token).
    pub fn pair(service: &Arc<Service>, now: u64) -> (String, String) {
        let (code, _) = service.create_pairing_code("localhost", "nj02", "morgan", now).unwrap();
        let secret = code.split(';').nth(3).unwrap().to_string();
        let answer = service.handle(&request("POST", "/hub/v1/pair", "", &json!({"secret": secret, "hubKey": hex(&hub_key().verifying_key().to_bytes()), "hubName": "aarhus"})), "203.0.113.9", now);
        assert_eq!(answer.status, 200, "{}", answer.body);
        (answer.body["credential"].as_str().unwrap().to_string(), answer.body["token"].as_str().unwrap().to_string())
    }

    fn open_envelope(service: &Service, domain: &[u8], envelope: &Value) -> Value {
        use ed25519_dalek::Verifier;
        let payload = envelope["payload"].as_str().unwrap();
        let mut bytes = domain.to_vec();
        bytes.extend_from_slice(payload.as_bytes());
        let key = ed25519_dalek::VerifyingKey::from_bytes(&<[u8; 32]>::try_from(from_hex(envelope["signer"].as_str().unwrap()).unwrap()).unwrap()).unwrap();
        let sig = ed25519_dalek::Signature::from_bytes(&<[u8; 64]>::try_from(from_hex(envelope["sig"].as_str().unwrap()).unwrap()).unwrap());
        key.verify(&bytes, &sig).expect("the envelope signature is valid");
        assert_eq!(envelope["signer"], service.public_key().as_str());
        serde_json::from_str(payload).unwrap()
    }

    #[test]
    fn pairing_gives_a_credential_with_a_read_only_ceiling() {
        let (service, dir) = test_service("pair", Some("127.0.0.1:0".parse().unwrap()));
        let (code, expires) = service.create_pairing_code("localhost", "nj02", "morgan", 1000).unwrap();
        assert_eq!(expires, 1000 + 900);
        let parts: Vec<&str> = code.split(';').collect();
        assert_eq!(parts[0], "MHUB1");
        assert_eq!(parts[1], "localhost");
        assert!(parts[2].parse::<u16>().unwrap() > 0);
        assert_eq!(parts[3].len(), 32, "128 bit secret");
        assert_eq!(parts[4], certificate_pin(&dir).unwrap(), "the pin is the certificate's");
        assert_eq!(parts[4].len(), 64);
        assert_eq!((parts[5], parts[6]), (ADDRESS, "nj02"));
        // The secret is not stored in the clear.
        let (secret, hub) = (parts[3], hex(&hub_key().verifying_key().to_bytes()));
        let answer = service.handle(&request("POST", "/hub/v1/pair", "", &json!({"secret": secret, "hubKey": hub, "hubName": "aarhus"})), "203.0.113.9", 1100);
        assert_eq!(answer.status, 200, "{}", answer.body);
        assert_eq!(answer.body["ceiling"], "read");
        assert!(answer.body["ca"].as_str().unwrap().contains("BEGIN CERTIFICATE"));
        assert_eq!(answer.body["backbone"]["key"], service.public_key().as_str());
        let stored = std::fs::read_to_string(dir.join(super::super::FILE)).unwrap();
        assert!(!stored.contains(secret) && !stored.contains(answer.body["token"].as_str().unwrap()));
        // The audit chain has the pairing, with the person who made the code.
        let log = std::fs::read_to_string(dir.join(audit::FILE)).unwrap();
        assert!(log.contains("backbones.hub.paired") && log.contains("morgan"), "{log}");
        // Single use.
        let again = service.handle(&request("POST", "/hub/v1/pair", "", &json!({"secret": secret, "hubKey": hub, "hubName": "other"})), "203.0.113.9", 1101);
        assert_eq!((again.status, again.body["code"].as_str()), (403, Some("pairing_refused")));
    }

    #[test]
    fn pairing_after_the_code_expired_is_refused() {
        let (service, _) = test_service("pairexpire", Some("127.0.0.1:0".parse().unwrap()));
        let (code, _) = service.create_pairing_code("localhost", "nj02", "morgan", 1000).unwrap();
        let secret = code.split(';').nth(3).unwrap();
        let hub = hex(&hub_key().verifying_key().to_bytes());
        let late = service.handle(&request("POST", "/hub/v1/pair", "", &json!({"secret": secret, "hubKey": hub})), "203.0.113.9", 1000 + 900);
        assert_eq!(late.status, 403);
        assert!(service.hubs.list(2000).is_empty(), "no credential was made");
    }

    #[test]
    fn the_feed_needs_a_credential_and_is_signed() {
        let (service, _) = test_service("feed", Some("127.0.0.1:0".parse().unwrap()));
        let (id, token) = pair(&service, 1000);
        let none = service.handle(&request("GET", "/hub/v1/feed", "", &Value::Null), "203.0.113.9", 1100);
        assert_eq!((none.status, none.body["code"].as_str()), (401, Some("bad_credential")));
        let wrong = service.handle(&request("GET", "/hub/v1/feed", &format!("{id}.{}", "0".repeat(64)), &Value::Null), "203.0.113.9", 1100);
        assert_eq!(wrong.status, 401);
        let ok = service.handle(&request("GET", "/hub/v1/feed", &token, &Value::Null), "203.0.113.9", 1100);
        assert_eq!(ok.status, 200);
        let payload = open_envelope(&service, FEED_DOMAIN, &ok.body);
        assert_eq!(payload["credential"], id.as_str());
        assert_eq!(payload["ceiling"]["level"], "read");
        assert_eq!(payload["series"].as_array().unwrap().len(), 2);
        // A changed payload does not verify (negative control for open_envelope).
        let mut forged = ok.body.clone();
        forged["payload"] = json!(forged["payload"].as_str().unwrap().replace("\"nj02\"", "\"nj99\""));
        let broke = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| open_envelope(&service, FEED_DOMAIN, &forged)));
        assert!(broke.is_err(), "a changed payload must fail the signature check");
        // The same envelope is not valid under the reply domain.
        let swapped = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| open_envelope(&service, REPLY_DOMAIN, &ok.body)));
        assert!(swapped.is_err(), "the domains are separate");
    }

    #[test]
    fn a_revoked_credential_is_told_why_and_a_ceiling_of_none_sees_nothing() {
        let (service, _) = test_service("revoked", Some("127.0.0.1:0".parse().unwrap()));
        let (id, token) = pair(&service, 1000);
        service.hubs.set_ceiling(&id, Ceiling::None, None, 1100).unwrap();
        let none = service.handle(&request("GET", "/hub/v1/feed", &token, &Value::Null), "203.0.113.9", 1101);
        assert_eq!((none.status, none.body["code"].as_str()), (403, Some("ceiling")));
        service.hubs.set_ceiling(&id, Ceiling::Read, None, 1102).unwrap();
        assert_eq!(service.handle(&request("GET", "/hub/v1/feed", &token, &Value::Null), "203.0.113.9", 1103).status, 200);
        service.hubs.revoke(&id, 1104).unwrap();
        let gone = service.handle(&request("GET", "/hub/v1/feed", &token, &Value::Null), "203.0.113.9", 1105);
        assert_eq!((gone.status, gone.body["code"].as_str()), (401, Some("revoked")));
        let command = service.handle(&request("POST", "/hub/v1/command", &token, &json!({})), "203.0.113.9", 1105);
        assert_eq!(command.status, 401, "commands are refused too");
    }

    #[test]
    fn a_command_goes_through_the_port_signed_in_both_directions() {
        let (service, dir) = test_service("command", Some("127.0.0.1:0".parse().unwrap()));
        let (id, token) = pair(&service, unix_now());
        let now = unix_now();
        service.hubs.set_ceiling(&id, Ceiling::Settings, None, now).unwrap();
        let command = json!({"v": 1, "hub": id, "backbone": ADDRESS, "nonce": "abcdef0123456789", "ts": now, "action": "settings.set", "args": {"text": "--no-browser"}, "user": {"id": "u1", "name": "morgan"}});
        let signed = commands::sign_command(&hub_key(), &command);
        let answer = service.handle(&request("POST", "/hub/v1/command", &token, &signed), "203.0.113.9", now);
        assert_eq!(answer.status, 200, "{}", answer.body);
        let payload = open_envelope(&service, REPLY_DOMAIN, &answer.body);
        assert_eq!(payload["ok"], true);
        assert_eq!(payload["nonce"], "abcdef0123456789");
        assert_eq!(payload["hub"], id.as_str());
        // Again: refused as a replay, and the refusal is signed too.
        let again = service.handle(&request("POST", "/hub/v1/command", &token, &signed), "203.0.113.9", now + 1);
        assert_eq!(again.status, 403);
        assert_eq!(open_envelope(&service, REPLY_DOMAIN, &again.body)["code"], "replay");
        assert!(std::fs::read_to_string(dir.join(audit::FILE)).unwrap().contains("hub aarhus states this was morgan"));
    }

    #[test]
    fn a_hub_can_lower_itself_and_disconnect() {
        let (service, dir) = test_service("lower", Some("127.0.0.1:0".parse().unwrap()));
        let (id, token) = pair(&service, 1000);
        service.hubs.set_ceiling(&id, Ceiling::Everything, None, 1100).unwrap();
        let lowered = service.handle(&request("POST", "/hub/v1/lower", &token, &Value::Null), "203.0.113.9", 1101);
        assert_eq!((lowered.status, lowered.body["ceiling"].as_str()), (200, Some("read")));
        let gone = service.handle(&request("POST", "/hub/v1/disconnect", &token, &Value::Null), "203.0.113.9", 1102);
        assert_eq!(gone.status, 200);
        assert_eq!(service.handle(&request("GET", "/hub/v1/feed", &token, &Value::Null), "203.0.113.9", 1103).status, 401);
        let log = std::fs::read_to_string(dir.join(audit::FILE)).unwrap();
        assert!(log.contains("backbones.hub.ceiling.lowered") && log.contains("backbones.hub.disconnected"), "{log}");
    }

    #[test]
    fn a_switched_off_feed_makes_no_codes() {
        let (service, _) = test_service("off", None);
        let error = service.create_pairing_code("localhost", "nj02", "morgan", 1000).unwrap_err();
        assert!(error.contains("switched off"), "{error}");
        let (service, _) = test_service("host", Some("127.0.0.1:0".parse().unwrap()));
        assert!(service.create_pairing_code("not a host!", "nj02", "morgan", 1000).is_err());
        assert!(service.create_pairing_code("localhost", "", "morgan", 1000).is_err());
    }

    #[test]
    fn unknown_requests_are_404() {
        let (service, _) = test_service("404", None);
        assert_eq!(service.handle(&request("GET", "/", "", &Value::Null), "203.0.113.9", 1).status, 404);
        assert_eq!(service.handle(&request("GET", "/hub/v1/pair", "", &Value::Null), "203.0.113.9", 1).status, 404);
        assert_eq!(service.handle(&request("POST", "/hub/v1/feed", "", &Value::Null), "203.0.113.9", 1).status, 404);
    }

    // ---- over a real TLS connection ----

    use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerifier, ServerCertVerified};
    use rustls::pki_types::{ServerName, UnixTime};
    use rustls::{ClientConfig, ClientConnection, DigitallySignedStruct, RootCertStore, SignatureScheme};

    /// What a hub does when it pairs: trust exactly the certificate with this SHA-256 (package 3B reuses the idea).
    #[derive(Debug)]
    struct Pin(String);

    impl ServerCertVerifier for Pin {
        fn verify_server_cert(&self, end_entity: &CertificateDer<'_>, _: &[CertificateDer<'_>], _: &ServerName<'_>, _: &[u8], _: UnixTime) -> Result<ServerCertVerified, rustls::Error> {
            if hex(&Sha256::digest(end_entity.as_ref())) == self.0 { Ok(ServerCertVerified::assertion()) } else { Err(rustls::Error::General("certificate pin does not match".into())) }
        }
        fn verify_tls12_signature(&self, message: &[u8], cert: &CertificateDer<'_>, dss: &DigitallySignedStruct) -> Result<HandshakeSignatureValid, rustls::Error> {
            rustls::crypto::verify_tls12_signature(message, cert, dss, &rustls::crypto::ring::default_provider().signature_verification_algorithms)
        }
        fn verify_tls13_signature(&self, message: &[u8], cert: &CertificateDer<'_>, dss: &DigitallySignedStruct) -> Result<HandshakeSignatureValid, rustls::Error> {
            rustls::crypto::verify_tls13_signature(message, cert, dss, &rustls::crypto::ring::default_provider().signature_verification_algorithms)
        }
        fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
            rustls::crypto::ring::default_provider().signature_verification_algorithms.supported_schemes()
        }
    }

    fn client(config: ClientConfig, port: u16, request: &str) -> Result<String, String> {
        let socket = TcpStream::connect(("127.0.0.1", port)).map_err(|e| e.to_string())?;
        socket.set_read_timeout(Some(Duration::from_secs(10))).unwrap();
        let mut tls = StreamOwned::new(ClientConnection::new(Arc::new(config), ServerName::try_from("localhost").unwrap()).map_err(|e| e.to_string())?, socket);
        tls.write_all(request.as_bytes()).map_err(|e| e.to_string())?;
        let mut text = String::new();
        let _ = tls.read_to_string(&mut text);
        if text.is_empty() { Err("no answer (the handshake failed)".into()) } else { Ok(text) }
    }

    fn pinned(pin: &str) -> ClientConfig {
        ClientConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider())).with_safe_default_protocol_versions().unwrap()
            .dangerous().with_custom_certificate_verifier(Arc::new(Pin(pin.to_string()))).with_no_client_auth()
    }

    fn trusting(ca_pem: &str) -> ClientConfig {
        let mut roots = RootCertStore::empty();
        for cert in CertificateDer::pem_slice_iter(ca_pem.as_bytes()) {
            roots.add(cert.unwrap()).unwrap();
        }
        ClientConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider())).with_safe_default_protocol_versions().unwrap().with_root_certificates(roots).with_no_client_auth()
    }

    #[test]
    fn over_tls_the_pin_and_then_the_authority_are_checked() {
        let (service, dir) = test_service("tls", Some("127.0.0.1:0".parse().unwrap()));
        let now = unix_now();
        let (code, _) = service.create_pairing_code("localhost", "nj02", "morgan", now).unwrap();
        let parts: Vec<String> = code.split(';').map(str::to_string).collect();
        let port: u16 = parts[2].parse().unwrap();
        let body = json!({"secret": parts[3], "hubKey": hex(&hub_key().verifying_key().to_bytes()), "hubName": "aarhus"}).to_string();
        let post = format!("POST /hub/v1/pair HTTP/1.1\r\nHost: localhost\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len());
        // A wrong pin: the hub refuses the certificate before it sends the secret, so the code is not used up.
        let wrong = client(pinned(&"00".repeat(32)), port, &post);
        assert!(wrong.is_err() || !wrong.as_ref().unwrap().contains("200 OK"), "{wrong:?}");
        assert!(service.hubs.pending(now).is_some(), "the code is still unused");
        // The right pin: pairing works over a real connection.
        let text = client(pinned(&parts[4]), port, &post).unwrap();
        assert!(text.starts_with("HTTP/1.1 200 OK"), "{text}");
        let answer: Value = serde_json::from_str(text.split("\r\n\r\n").nth(1).unwrap()).unwrap();
        let (ca, token) = (answer["ca"].as_str().unwrap().to_string(), answer["token"].as_str().unwrap().to_string());
        // From now on the hub trusts the authority and checks the name: the feed over TLS.
        let get = format!("GET /hub/v1/feed?since=0 HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer {token}\r\nConnection: close\r\n\r\n");
        let feed = client(trusting(&ca), port, &get).unwrap();
        assert!(feed.starts_with("HTTP/1.1 200 OK"), "{feed}");
        let envelope: Value = serde_json::from_str(feed.split("\r\n\r\n").nth(1).unwrap()).unwrap();
        assert_eq!(open_envelope(&service, FEED_DOMAIN, &envelope)["kind"], "maarse-hub-feed");
        // A foreign authority is refused (negative control).
        let other = std::env::temp_dir().join(format!("maarse-hubsrv-other-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&other);
        ensure_certificates(&other, "localhost").unwrap();
        let foreign = client(trusting(&std::fs::read_to_string(other.join(CA_FILE)).unwrap()), port, &get);
        assert!(foreign.is_err(), "a hub that trusts another authority must not get an answer: {foreign:?}");
        let _ = std::fs::remove_dir_all(&other);
        let _ = dir;
    }

    #[test]
    fn a_renewed_certificate_for_another_host_keeps_the_old_names() {
        let dir = std::env::temp_dir().join(format!("maarse-hubsrv-hosts-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        ensure_certificates(&dir, "a.example.org").unwrap();
        let first = certificate_pin(&dir).unwrap();
        ensure_certificates(&dir, "a.example.org").unwrap();
        assert_eq!(certificate_pin(&dir).unwrap(), first, "nothing changes when nothing is new");
        ensure_certificates(&dir, "b.example.org").unwrap();
        assert_ne!(certificate_pin(&dir).unwrap(), first);
        let hosts = std::fs::read_to_string(dir.join(HOSTS_FILE)).unwrap();
        assert!(hosts.contains("a.example.org") && hosts.contains("b.example.org"), "{hosts}");
    }

    #[test]
    fn host_names_are_checked() {
        for ok in ["localhost", "nj01.example.org", "192.0.2.5", "::1"] {
            assert!(valid_host(ok), "{ok}");
        }
        for bad in ["", "a b", "a;b", "-x.org", "x..org", "x/y"] {
            assert!(!valid_host(bad), "{bad}");
        }
    }

    /// F7d: the authority is never renewed, so its end is told a year ahead.
    #[test]
    fn f7d_the_end_of_the_authority_is_told_a_year_ahead() {
        let now = crate::hubs::unix_now();
        let key = rcgen::KeyPair::generate().unwrap();
        let pem = super::ca_params(now).unwrap().self_signed(&key).unwrap().pem();
        let end = super::not_after(&pem).unwrap();
        assert!(end.abs_diff(now + super::CA_LIFETIME) <= 2 * 86_400, "{end} {now}");
        assert_eq!(super::authority_ends_soon(&pem, now), None);
        assert_eq!(super::authority_ends_soon(&pem, end - 400 * 86_400), None);
        let warning = super::authority_ends_soon(&pem, end - 300 * 86_400).unwrap();
        assert!(warning.contains("300 days"), "{warning}");
        assert_eq!(super::not_after("not a certificate"), None);
    }
}
