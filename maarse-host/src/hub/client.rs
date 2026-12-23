//! The hub's TLS client for the feed port of another backbone (HTTP/1.1, one request per connection).
//!
//! Trust is one of two things: the SHA-256 pin of the exact certificate (only while pairing) or the authority
//! certificate received when pairing (every later request, with the host name checked).

use crate::hubs::{from_hex, hex};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::pki_types::{CertificateDer, ServerName, UnixTime, pem::PemObject};
use rustls::{ClientConfig, ClientConnection, DigitallySignedStruct, RootCertStore, SignatureScheme, StreamOwned};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::io::{Read, Write};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, TcpStream, ToSocketAddrs};
use std::sync::Arc;
use std::time::{Duration, Instant};

/// How long to wait for the TCP connection.
const CONNECT_TIMEOUT: Duration = Duration::from_secs(10);
const IO_TIMEOUT: Duration = Duration::from_secs(20);
/// Largest answer read from a backbone, in bytes.
const MAX_ANSWER: usize = 2 * 1024 * 1024;

/// What the hub trusts on the other side.
#[derive(Clone, Debug)]
pub enum Trust {
    /// Exactly the certificate whose SHA-256 (of the DER) is this (64 hex digits).
    Pin(String),
    /// The authority certificate (PEM) received when pairing.
    Authority(String),
}

/// Where the feed port of another backbone is and what to trust there.
#[derive(Clone, Debug)]
pub struct Target {
    pub host: String,
    pub port: u16,
    pub trust: Trust,
}

/// Why a request did not get an answer, in words a person understands.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct NetError {
    /// `unreachable` (nothing was sent), `certificate`, and after the handshake `timeout`, `refused`, `bad_answer`.
    pub code: &'static str,
    pub message: String,
}

impl NetError {
    /// An error with its code and message.
    fn new(code: &'static str, message: impl Into<String>) -> NetError {
        NetError { code, message: message.into() }
    }
}

/// Verifier that accepts exactly the certificate with this SHA-256 (hex).
#[derive(Debug)]
struct Pin(String);

impl ServerCertVerifier for Pin {
    /// Accepts the certificate only if the SHA-256 of its DER equals the pin; name, issuer and dates are not looked
    /// at.
    fn verify_server_cert(&self, end_entity: &CertificateDer<'_>, _: &[CertificateDer<'_>], _: &ServerName<'_>, _: &[u8], _: UnixTime) -> Result<ServerCertVerified, rustls::Error> {
        if hex(&Sha256::digest(end_entity.as_ref())) == self.0 { Ok(ServerCertVerified::assertion()) } else { Err(rustls::Error::General("certificate pin does not match".into())) }
    }
    /// Checks a TLS 1.2 handshake signature with the usual algorithms.
    fn verify_tls12_signature(&self, message: &[u8], cert: &CertificateDer<'_>, dss: &DigitallySignedStruct) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls12_signature(message, cert, dss, &rustls::crypto::ring::default_provider().signature_verification_algorithms)
    }
    /// Checks a TLS 1.3 handshake signature with the usual algorithms.
    fn verify_tls13_signature(&self, message: &[u8], cert: &CertificateDer<'_>, dss: &DigitallySignedStruct) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls13_signature(message, cert, dss, &rustls::crypto::ring::default_provider().signature_verification_algorithms)
    }
    /// The signature algorithms of the ring provider.
    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        rustls::crypto::ring::default_provider().signature_verification_algorithms.supported_schemes()
    }
}

/// The TLS client settings for a pinned certificate or for the authority certificate from pairing. Fails with
/// `certificate` when that authority cannot be used.
fn config(trust: &Trust) -> Result<ClientConfig, NetError> {
    let builder = ClientConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
        .with_safe_default_protocol_versions()
        .map_err(|e| NetError::new("certificate", e.to_string()))?;
    match trust {
        Trust::Pin(pin) => Ok(builder.dangerous().with_custom_certificate_verifier(Arc::new(Pin(pin.to_ascii_lowercase()))).with_no_client_auth()),
        Trust::Authority(pem) => {
            let mut roots = RootCertStore::empty();
            for cert in CertificateDer::pem_slice_iter(pem.as_bytes()).flatten() {
                roots.add(cert).map_err(|e| NetError::new("certificate", format!("the stored authority certificate is not usable: {e}")))?;
            }
            if roots.is_empty() {
                return Err(NetError::new("certificate", "no authority certificate is stored for this backbone"));
            }
            Ok(builder.with_root_certificates(roots).with_no_client_auth())
        }
    }
}

/// The one answer for everything that fails before the TLS handshake is done: refused, timeout, unreachable, unknown
/// name, not TLS, blocked address. Different answers would let the connect form probe the server's network.
fn not_reached() -> NetError {
    NetError::new("unreachable", "no connection to a Må:rse backbone there")
}

/// Addresses that are never a backbone: link-local and the metadata services of cloud machines. Private networks
/// and loopback are allowed, because a backbone may well live there.
fn blocked(address: IpAddr) -> bool {
    const METADATA_V4: [Ipv4Addr; 3] = [Ipv4Addr::new(100, 100, 100, 200), Ipv4Addr::new(168, 63, 129, 16), Ipv4Addr::new(192, 0, 0, 192)];
    match address.to_canonical() {
        IpAddr::V4(v4) => v4.is_link_local() || v4.is_unspecified() || v4.is_broadcast() || METADATA_V4.contains(&v4),
        IpAddr::V6(v6) => {
            let s = v6.segments();
            // NAT64 (64:ff9b::/96) carries an IPv4 address in its last 32 bits.
            let nat64 = (s[..6] == [0x64, 0xff9b, 0, 0, 0, 0]).then(|| Ipv4Addr::from((u32::from(s[6]) << 16) | u32::from(s[7])));
            v6.is_unicast_link_local() || v6.is_unspecified() || v6 == Ipv6Addr::new(0xfd00, 0x0ec2, 0, 0, 0, 0, 0, 0x254) || nat64.is_some_and(|v4| blocked(IpAddr::V4(v4)))
        }
    }
}

/// Before the handshake is done only a wrong certificate is told apart.
fn describe_connect(error: &std::io::Error) -> NetError {
    let e = describe_io(error);
    if e.code == "certificate" { e } else { not_reached() }
}

/// Turns an I/O error into a `NetError`; a text that mentions a certificate or pin, also from rustls, becomes
/// `certificate`.
fn describe_io(error: &std::io::Error) -> NetError {
    use std::io::ErrorKind::*;
    let text = error.to_string();
    // rustls errors travel inside io errors.
    if text.to_ascii_lowercase().contains("certificate") || text.contains("pin") || text.to_ascii_lowercase().contains("invalid peer") {
        return NetError::new("certificate", format!("the certificate is not the one that was trusted when this backbone was connected ({text})"));
    }
    match error.kind() {
        ConnectionRefused => NetError::new("refused", "connection refused"),
        TimedOut | WouldBlock => NetError::new("timeout", "no answer in time"),
        _ => NetError::new("unreachable", text),
    }
}

/// One request. `bearer` is the token, `body` the JSON text. Returns the status and the parsed JSON answer.
pub fn request(target: &Target, method: &str, path_and_query: &str, bearer: Option<&str>, body: Option<&str>) -> Result<(u16, Value), NetError> {
    exchange(target, method, path_and_query, bearer, body, None)
}

/// [`request`] for a person who is waiting: at most `connect` to reach the other side and then `answer` for the
/// handshake and the whole answer together.
pub fn request_within(target: &Target, method: &str, path_and_query: &str, bearer: Option<&str>, body: Option<&str>, connect: Duration, answer: Duration) -> Result<(u16, Value), NetError> {
    exchange(target, method, path_and_query, bearer, body, Some((connect, answer)))
}

/// What is left until `end`, at most `step`; an error when there is nothing left.
fn left(end: Option<Instant>, step: Duration) -> Result<Duration, NetError> {
    match end {
        None => Ok(step),
        Some(end) => end.checked_duration_since(Instant::now()).filter(|d| !d.is_zero()).map(|d| d.min(step)).ok_or_else(|| NetError::new("timeout", "no answer in time")),
    }
}

/// Connects and sends one HTTP/1.1 request over TLS. Addresses that are `blocked` are never tried. Failures before
/// the handshake is done all give `not_reached`, except a wrong certificate. The answer is capped at `MAX_ANSWER`.
/// Without `within` there is no limit on the total time, only `IO_TIMEOUT` for each read or write; the name lookup
/// is never limited.
fn exchange(target: &Target, method: &str, path_and_query: &str, bearer: Option<&str>, body: Option<&str>, within: Option<(Duration, Duration)>) -> Result<(u16, Value), NetError> {
    let config = Arc::new(config(&target.trust)?);
    // A name can have several addresses (for example ::1 and 127.0.0.1): the first that answers is used. The check
    // is on the resolved address, the one that is connected to.
    let addresses: Vec<_> = (target.host.as_str(), target.port).to_socket_addrs().map_err(|_| not_reached())?.filter(|a| !blocked(a.ip())).collect();
    let connect_end = within.map(|(connect, _)| Instant::now() + connect);
    let mut socket = addresses.iter().find_map(|address| TcpStream::connect_timeout(address, left(connect_end, CONNECT_TIMEOUT).ok()?).ok()).ok_or_else(not_reached)?;
    let end = within.map(|(_, answer)| Instant::now() + answer);
    let step = left(end, IO_TIMEOUT)?;
    socket.set_read_timeout(Some(step)).ok();
    socket.set_write_timeout(Some(step)).ok();
    let name = ServerName::try_from(target.host.clone()).map_err(|_| NetError::new("certificate", "the host name is not valid"))?;
    let mut connection = ClientConnection::new(config, name).map_err(|e| NetError::new("certificate", e.to_string()))?;
    // The handshake first: until it is done nothing of the request has left, and the answer stays the same one.
    while connection.is_handshaking() {
        socket.set_read_timeout(Some(left(end, IO_TIMEOUT).map_err(|_| not_reached())?)).ok();
        connection.complete_io(&mut socket).map_err(|e| describe_connect(&e))?;
    }
    let mut tls = StreamOwned::new(connection, socket);
    let body = body.unwrap_or("");
    let mut head = format!("{method} {path_and_query} HTTP/1.1\r\nHost: {}\r\nConnection: close\r\nAccept: application/json\r\n", target.host);
    if let Some(token) = bearer {
        head.push_str(&format!("Authorization: Bearer {token}\r\n"));
    }
    if method == "POST" {
        head.push_str(&format!("Content-Type: application/json\r\nContent-Length: {}\r\n", body.len()));
    }
    head.push_str("\r\n");
    tls.write_all(head.as_bytes()).and_then(|()| tls.write_all(body.as_bytes())).and_then(|()| tls.flush()).map_err(|e| describe_io(&e))?;
    let mut raw = Vec::new();
    let mut chunk = [0u8; 8192];
    loop {
        tls.sock.set_read_timeout(Some(left(end, IO_TIMEOUT)?)).ok();
        match tls.read(&mut chunk) {
            Ok(0) => break,
            Ok(n) => {
                raw.extend_from_slice(&chunk[..n]);
                if raw.len() > MAX_ANSWER {
                    return Err(NetError::new("bad_answer", "the answer is too large"));
                }
            }
            // A server that closes without the TLS goodbye: what arrived is what there is.
            Err(e) if !raw.is_empty() && matches!(e.kind(), std::io::ErrorKind::UnexpectedEof | std::io::ErrorKind::ConnectionReset) => break,
            Err(e) => return Err(describe_io(&e)),
        }
    }
    parse_answer(&raw)
}

/// The status code and JSON body of an HTTP answer.
fn parse_answer(raw: &[u8]) -> Result<(u16, Value), NetError> {
    let split = raw.windows(4).position(|w| w == b"\r\n\r\n").ok_or_else(|| NetError::new("bad_answer", "no answer (the other side closed the connection)"))?;
    let head = String::from_utf8_lossy(&raw[..split]);
    let status: u16 = head.lines().next().and_then(|l| l.split_whitespace().nth(1)).and_then(|s| s.parse().ok()).ok_or_else(|| NetError::new("bad_answer", "the answer is not HTTP"))?;
    let json: Value = serde_json::from_slice(&raw[split + 4..]).map_err(|_| NetError::new("bad_answer", "the answer is not JSON"))?;
    Ok((status, json))
}

/// What a pairing code holds.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Code {
    pub host: String,
    pub port: u16,
    pub secret: String,
    pub pin: String,
    pub address: String,
    pub name: String,
}

/// `MHUB1;<host>;<port>;<secret>;<pin>;<node address>;<name>`. Spaces around the text are ignored.
pub fn parse_code(text: &str) -> Result<Code, String> {
    let parts: Vec<&str> = text.trim().split(';').collect();
    if parts.first().copied() != Some("MHUB1") || parts.len() != 7 {
        return Err("This is not a pairing code. It starts with MHUB1 and is made on the backbone you want to connect (Backbones, Let a hub see this backbone).".into());
    }
    let hexn = |s: &str, n: usize| s.len() == n && from_hex(s).is_some();
    let port: u16 = parts[2].parse().ok().filter(|p| *p != 0).ok_or("The port in the code is not valid.")?;
    if !crate::hubs::server::valid_host(parts[1]) {
        return Err("The address in the code is not valid.".into());
    }
    if !hexn(parts[3], 32) || !hexn(parts[4], 64) || !hexn(parts[5], 32) {
        return Err("The code is damaged: copy all of it again.".into());
    }
    let name = crate::hubs::clean_name(parts[6], 32);
    if name.is_empty() {
        return Err("The code has no name.".into());
    }
    Ok(Code { host: parts[1].to_ascii_lowercase(), port, secret: parts[3].into(), pin: parts[4].to_ascii_lowercase(), address: parts[5].into(), name })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn codes_are_parsed_and_damage_is_refused() {
        let good = format!("MHUB1;nj02.example.org;4344;{};{};{};nj02", "a".repeat(32), "b".repeat(64), "c".repeat(32));
        let code = parse_code(&format!("  {good}\n")).unwrap();
        assert_eq!((code.host.as_str(), code.port, code.name.as_str()), ("nj02.example.org", 4344, "nj02"));
        for bad in ["", "MHUB2;a;1;x;y;z;n", &good.replace("4344", "0"), &good.replace(&"a".repeat(32), "zz"), &good[..good.len() - 6], &format!("{good};extra")] {
            assert!(parse_code(bad).is_err(), "{bad}");
        }
    }

    #[test]
    fn link_local_and_metadata_are_blocked_private_and_loopback_are_not() {
        for no in ["169.254.169.254", "169.254.1.1", "0.0.0.0", "100.100.100.200", "168.63.129.16", "fe80::1", "fd00:ec2::254", "::ffff:169.254.169.254", "64:ff9b::a9fe:a9fe"] {
            assert!(blocked(no.parse().unwrap()), "{no}");
        }
        for yes in ["127.0.0.1", "::1", "10.1.2.3", "172.16.0.9", "192.168.1.20", "fd12:3456::1", "100.64.0.1", "92.43.75.10", "2001:db8::1", "64:ff9b::5c2b:4b0a"] {
            assert!(!blocked(yes.parse().unwrap()), "{yes}");
        }
    }

    #[test]
    fn a_probe_learns_nothing_from_the_answer() {
        use std::io::ErrorKind;
        let ask = |host: &str, port: u16| request(&Target { host: host.into(), port, trust: Trust::Pin("ab".repeat(32)) }, "GET", "/", None, None).unwrap_err();
        // An open port that is not TLS, one that closes at once, a closed one, a blocked address and an unknown name.
        let listen = |reply: &'static [u8]| {
            let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
            let port = listener.local_addr().unwrap().port();
            std::thread::spawn(move || {
                if let Ok((mut s, _)) = listener.accept() {
                    let _ = s.read(&mut [0u8; 4096]);
                    let _ = s.write_all(reply);
                }
            });
            port
        };
        let closed = std::net::TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port();
        let answers = [ask("127.0.0.1", listen(b"HTTP/1.1 200 OK\r\n\r\nhi")), ask("127.0.0.1", listen(b"")), ask("127.0.0.1", closed), ask("169.254.169.254", 80), ask("no-such-host.invalid", 80)];
        for answer in &answers {
            assert_eq!(*answer, not_reached());
        }
        for kind in [ErrorKind::ConnectionRefused, ErrorKind::TimedOut, ErrorKind::HostUnreachable] {
            assert_eq!(describe_connect(&std::io::Error::from(kind)), not_reached());
        }
        // Negative control: after the handshake the kinds are still told apart, and a wrong certificate always is.
        assert_eq!(describe_io(&std::io::Error::from(ErrorKind::TimedOut)).code, "timeout");
        assert_eq!(describe_connect(&std::io::Error::other("invalid peer certificate")).code, "certificate");
    }

    #[test]
    fn answers_are_parsed() {
        let (status, json) = parse_answer(b"HTTP/1.1 401 Unauthorized\r\nX: y\r\n\r\n{\"code\":\"revoked\"}").unwrap();
        assert_eq!((status, json["code"].as_str()), (401, Some("revoked")));
        assert!(parse_answer(b"HTTP/1.1 200 OK\r\n\r\nnot json").is_err());
        assert!(parse_answer(b"").is_err());
    }
}
