//! HTTPS for maarse-server's dashboard, on the same port as plain HTTP.
//!
//! * A connection whose first byte is a TLS handshake record (a ClientHello) is served over TLS; anything else
//!   is plain HTTP as before. No new port and no new firewall rule.
//! * The server certificate is signed by the server's own small certificate authority (the one of the hub feed,
//!   [`crate::hubs::server`]). It names the public host, the LAN addresses, the computer's name and localhost,
//!   and is made again when those change or before it runs out.
//! * The authority certificate (public) is served at [`CA_PATH`] so a person can tell the browser to trust it.
//! * Whether a connection is encrypted is a property of [`Conn`], never of anything the client sends.

use crate::hubs::server as authority;
use rustls::pki_types::{CertificateDer, PrivateKeyDer, pem::PemObject};
use rustls::{ServerConfig, ServerConnection, StreamOwned};
use sha2::{Digest, Sha256};
use std::io::{self, Read, Write};
use std::net::{IpAddr, Shutdown, SocketAddr, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

pub const CA_PATH: &str = "/dashboard-ca.crt";
const CERT_FILE: &str = "dashboard-tls-cert.pem";
const KEY_FILE: &str = "dashboard-tls-key.pem";
const HOSTS_FILE: &str = "dashboard-tls-hosts.txt";
const EXPIRES_FILE: &str = "dashboard-tls-cert-expires.txt";
/// How often the addresses of this computer are looked up again.
const REFRESH: Duration = Duration::from_secs(3600);
/// The first byte of a TLS handshake record. No HTTP method starts with it.
const TLS_HANDSHAKE: u8 = 0x16;

// ------------------------------------------------------------------------------------------------------------
// The connection
// ------------------------------------------------------------------------------------------------------------

/// What the dashboard's request handling needs from a connection, encrypted or not.
pub(crate) trait Wire: Read + Write {
    /// Reads fail with a time-out once `deadline` has passed.
    fn wait_until(&mut self, deadline: Instant) -> io::Result<()>;
    /// Says that nothing more will be sent.
    fn end_writing(&mut self);
}

/// The time left until `deadline`; a time-out error once it has passed.
fn left(deadline: Instant) -> io::Result<Duration> {
    deadline.checked_duration_since(Instant::now()).filter(|d| !d.is_zero()).ok_or_else(|| io::ErrorKind::TimedOut.into())
}

/// A plain socket keeps the deadline as its read time-out.
impl Wire for TcpStream {
    /// Sets the read time-out to the time left.
    fn wait_until(&mut self, deadline: Instant) -> io::Result<()> {
        self.set_read_timeout(Some(left(deadline)?))
    }
    /// Shuts down the write side.
    fn end_writing(&mut self) {
        let _ = self.shutdown(Shutdown::Write);
    }
}

/// The socket under TLS. One TLS read may take several socket reads, so the deadline is kept here: a slow
/// sender cannot stretch it by sending a byte at a time.
pub(crate) struct Socket {
    socket: TcpStream,
    deadline: Option<Instant>,
}

/// Reads with the deadline kept.
impl Read for Socket {
    /// One socket read, limited to the time left when a deadline is set.
    fn read(&mut self, buffer: &mut [u8]) -> io::Result<usize> {
        if let Some(deadline) = self.deadline {
            self.socket.set_read_timeout(Some(left(deadline)?))?;
        }
        self.socket.read(buffer)
    }
}

/// Writes go straight to the socket.
impl Write for Socket {
    /// Writes to the socket.
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        self.socket.write(bytes)
    }
    /// Flushes the socket.
    fn flush(&mut self) -> io::Result<()> {
        self.socket.flush()
    }
}

/// A TLS connection over the deadline socket.
pub(crate) struct Tls(StreamOwned<ServerConnection, Socket>);

/// Ending a TLS connection.
impl Tls {
    /// Sends what TLS still holds back, then the close notice.
    fn close(&mut self) {
        self.0.conn.send_close_notify();
        while self.0.conn.wants_write() {
            if self.0.conn.write_tls(&mut self.0.sock).map_or(true, |n| n == 0) {
                break;
            }
        }
    }
}

/// Closes TLS properly when dropped.
impl Drop for Tls {
    /// Calls `close`.
    fn drop(&mut self) {
        self.close();
    }
}

/// A dashboard connection.
pub(crate) enum Conn {
    Plain(TcpStream),
    Tls(Box<Tls>),
}

/// Questions about a connection.
impl Conn {
    /// The TCP socket under either kind.
    fn socket(&self) -> &TcpStream {
        match self {
            Conn::Plain(s) => s,
            Conn::Tls(t) => &t.0.sock.socket,
        }
    }
    /// True when this server itself decrypted the connection.
    pub fn is_tls(&self) -> bool {
        matches!(self, Conn::Tls(_))
    }
    /// The address of the other end.
    pub fn peer_addr(&self) -> io::Result<SocketAddr> {
        self.socket().peer_addr()
    }
}

/// Reads plain or decrypted bytes.
impl Read for Conn {
    /// Reads from the socket or the TLS stream.
    fn read(&mut self, buffer: &mut [u8]) -> io::Result<usize> {
        match self {
            Conn::Plain(s) => s.read(buffer),
            Conn::Tls(t) => t.0.read(buffer),
        }
    }
}

/// Writes plain or encrypted bytes.
impl Write for Conn {
    /// Writes to the socket or the TLS stream.
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> {
        match self {
            Conn::Plain(s) => s.write(bytes),
            Conn::Tls(t) => t.0.write(bytes),
        }
    }
    /// Flushes the socket or the TLS stream.
    fn flush(&mut self) -> io::Result<()> {
        match self {
            Conn::Plain(s) => s.flush(),
            Conn::Tls(t) => t.0.flush(),
        }
    }
}

/// Deadlines and end of writing for either kind.
impl Wire for Conn {
    /// Sets the deadline for later reads.
    fn wait_until(&mut self, deadline: Instant) -> io::Result<()> {
        match self {
            Conn::Plain(s) => s.wait_until(deadline),
            Conn::Tls(t) => {
                left(deadline)?;
                t.0.sock.deadline = Some(deadline);
                Ok(())
            }
        }
    }
    /// Sends the TLS close notice when encrypted, then shuts down the write side.
    fn end_writing(&mut self) {
        if let Conn::Tls(t) = self {
            t.close();
        }
        let _ = self.socket().shutdown(Shutdown::Write);
    }
}

// ------------------------------------------------------------------------------------------------------------
// Certificate and setting
// ------------------------------------------------------------------------------------------------------------

/// What HTTPS needs while it is on.
struct State {
    dir: PathBuf,
    /// Names the settings give for this server.
    named: Vec<String>,
    config: Arc<ServerConfig>,
    made: Instant,
}

static STATE: Mutex<Option<State>> = Mutex::new(None);

/// Locks the HTTPS state.
fn state() -> std::sync::MutexGuard<'static, Option<State>> {
    STATE.lock().unwrap_or_else(|e| e.into_inner())
}

/// Is HTTPS offered on the dashboard port?
pub fn active() -> bool {
    state().is_some()
}

/// The output of the `hostname` command, trimmed.
fn computer_name() -> Option<String> {
    let mut command = std::process::Command::new("hostname");
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        command.creation_flags(0x0800_0000);
    }
    command.output().ok().map(|o| String::from_utf8_lossy(&o.stdout).trim().to_string())
}

/// Names the certificate keeps after they are no longer the server's.
const OLD_NAMES: usize = 8;

/// The names and addresses people use to reach this server, without doubles.
pub(crate) fn certificate_hosts(named: &[String], lan: &[IpAddr]) -> Vec<String> {
    let mut hosts: Vec<String> = Vec::new();
    let fixed = ["localhost", "127.0.0.1", "::1"].map(String::from);
    for name in named.iter().cloned().chain(lan.iter().map(IpAddr::to_string)).chain(fixed) {
        let name = name.trim().trim_matches(['[', ']']).to_ascii_lowercase();
        let unspecified = name.parse::<IpAddr>().is_ok_and(|ip| ip.is_unspecified());
        if !unspecified && authority::valid_host(&name) && !hosts.contains(&name) {
            hosts.push(name);
        }
    }
    hosts
}

/// Makes the certificate when there is none, when the names changed or when it is about to run out, and
/// returns the TLS configuration.
fn configure(dir: &Path, hosts: &[String]) -> Result<Arc<ServerConfig>, String> {
    let now = crate::hubs::unix_now();
    let _ = std::fs::create_dir_all(dir);
    let (authority_key, created) = authority::authority(dir, now)?;
    let read = |file: &str| std::fs::read_to_string(dir.join(file)).unwrap_or_default();
    let expires = read(EXPIRES_FILE).trim().parse::<u64>().unwrap_or(0);
    // A new certificate makes every browser warn again, so there is one only for a name it does not have
    // yet: the order says nothing, and a name that went away (an address that comes and goes) stays a while.
    let before: Vec<String> = read(HOSTS_FILE).lines().map(str::to_string).collect();
    let current = !created
        && hosts.iter().all(|h| before.contains(h))
        && dir.join(CERT_FILE).is_file()
        && dir.join(KEY_FILE).is_file()
        && expires > now + authority::RENEW_BEFORE;
    if !current {
        let mut names = hosts.to_vec();
        for old in before {
            if names.len() < hosts.len() + OLD_NAMES && authority::valid_host(&old) && !names.contains(&old) {
                names.push(old);
            }
        }
        // The same key as before, for whoever has noted it.
        let kept = (!created).then(|| read(KEY_FILE)).filter(|k| !k.is_empty());
        let (certificate, key) = authority::issue_with_key(&authority_key, kept.as_deref(), &names, now)?;
        authority::write_file(&dir.join(CERT_FILE), &certificate, false)?;
        authority::write_file(&dir.join(KEY_FILE), &key, true)?;
        authority::write_file(&dir.join(HOSTS_FILE), &names.join("\n"), false)?;
        authority::write_file(&dir.join(EXPIRES_FILE), &(now + authority::CERT_LIFETIME).to_string(), false)?;
    }
    let certs = CertificateDer::pem_slice_iter(read(CERT_FILE).as_bytes()).collect::<Result<Vec<_>, _>>().map_err(|_| "the dashboard certificate is not valid PEM".to_string())?;
    let key = PrivateKeyDer::from_pem_slice(read(KEY_FILE).as_bytes()).map_err(|_| "the dashboard key is not valid PEM".to_string())?;
    let mut config = ServerConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
        .with_safe_default_protocol_versions()
        .map_err(|e| e.to_string())?
        .with_no_client_auth()
        .with_single_cert(certs, key)
        .map_err(|e| e.to_string())?;
    config.alpn_protocols = vec![b"http/1.1".to_vec()];
    Ok(Arc::new(config))
}

/// The LAN IPv4 addresses of this computer.
fn lan() -> Vec<IpAddr> {
    crate::shareapp::lan_addresses().into_iter().map(IpAddr::V4).collect()
}

/// Turns HTTPS on. `named`: the public host and other names from the settings; the computer's own name is added.
pub fn start(dir: &Path, mut named: Vec<String>) -> Result<(), String> {
    named.extend(computer_name());
    let config = configure(dir, &certificate_hosts(&named, &lan()))?;
    *state() = Some(State { dir: dir.to_path_buf(), named, config, made: Instant::now() });
    Ok(())
}

#[cfg(test)]
pub(crate) fn stop() {
    *state() = None;
}

/// The configuration for a new connection; looks at the addresses again when it is old.
fn current() -> Option<Arc<ServerConfig>> {
    let (dir, named, old) = {
        let mut guard = state();
        let s = guard.as_mut()?;
        if s.made.elapsed() < REFRESH {
            return Some(s.config.clone());
        }
        // One connection does the work; the others go on with the old certificate meanwhile.
        s.made = Instant::now();
        (s.dir.clone(), s.named.clone(), s.config.clone())
    };
    match configure(&dir, &certificate_hosts(&named, &lan())) {
        Ok(config) => {
            if let Some(s) = state().as_mut() {
                s.config = config.clone();
            }
            Some(config)
        }
        Err(error) => {
            eprintln!("Dashboard HTTPS: the certificate could not be renewed: {error}");
            Some(old)
        }
    }
}

/// The authority certificate (PEM), for the download. Public: it holds no secret.
pub fn authority_certificate() -> Option<Vec<u8>> {
    let dir = state().as_ref()?.dir.clone();
    std::fs::read(dir.join(authority::CA_FILE)).ok()
}

/// SHA-256 of the authority certificate as browsers show it, so a person can compare.
pub fn authority_fingerprint() -> Option<String> {
    let pem = authority_certificate()?;
    let der = CertificateDer::pem_slice_iter(&pem).next()?.ok()?;
    Some(Sha256::digest(der.as_ref()).iter().map(|b| format!("{b:02X}")).collect::<Vec<_>>().join(":"))
}

/// Takes a new connection: TLS when it opens with a handshake, plain otherwise. `None`: closed, too slow or a
/// failed handshake.
pub(crate) fn accept(socket: TcpStream, timeout: Duration) -> Option<Conn> {
    let Some(config) = current() else { return Some(Conn::Plain(socket)) };
    let deadline = Instant::now() + timeout;
    socket.set_read_timeout(Some(timeout)).ok()?;
    let mut first = [0u8; 1];
    if socket.peek(&mut first).ok()? == 0 {
        return None;
    }
    if first[0] != TLS_HANDSHAKE {
        return Some(Conn::Plain(socket));
    }
    let connection = ServerConnection::new(config).ok()?;
    let mut stream = StreamOwned::new(connection, Socket { socket, deadline: Some(deadline) });
    while stream.conn.is_handshaking() {
        stream.conn.complete_io(&mut stream.sock).ok()?;
    }
    Some(Conn::Tls(Box::new(Tls(stream))))
}

#[cfg(test)]
mod tests {
    use super::*;
    use rustls::pki_types::ServerName;
    use rustls::{ClientConfig, ClientConnection, RootCertStore};
    use std::net::TcpListener;

    const PW: &str = "a long test password";

    fn temp(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("maarse-dashtls-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn the_certificate_names_what_people_type_and_keeps_its_authority() {
        let lan = [IpAddr::from([192, 168, 1, 10])];
        let hosts = certificate_hosts(&["Backbone.Example.org".into(), "0.0.0.0".into(), "bad name".into(), "localhost".into()], &lan);
        assert_eq!(hosts, ["backbone.example.org", "localhost", "192.168.1.10", "127.0.0.1", "::1"]);

        let dir = temp("cert");
        let read = |file: &str| std::fs::read_to_string(dir.join(file)).unwrap();
        configure(&dir, &hosts).unwrap();
        let (ca, first) = (read(authority::CA_FILE), read(CERT_FILE));
        configure(&dir, &hosts).unwrap();
        assert_eq!(read(CERT_FILE), first, "same names: same certificate");
        configure(&dir, &certificate_hosts(&["other.example".into()], &lan)).unwrap();
        assert_ne!(read(CERT_FILE), first, "a new name: a new certificate");
        assert_eq!(read(authority::CA_FILE), ca, "and the authority stays, so trust stays");
        // The hub feed uses the same authority afterwards, not a second one.
        authority::ensure_certificates(&dir, "backbone.example.org").unwrap();
        assert_eq!(read(authority::CA_FILE), ca);
        std::fs::remove_dir_all(&dir).ok();
    }

    /// F7c: only a name the certificate lacks makes a new one, and the key stays.
    #[test]
    fn f7c_names_that_move_or_go_away_keep_the_certificate_and_a_new_one_keeps_the_key() {
        let dir = temp("names");
        let read = |file: &str| std::fs::read_to_string(dir.join(file)).unwrap();
        let hosts = |names: &[&str]| names.iter().map(|s| s.to_string()).collect::<Vec<_>>();
        configure(&dir, &hosts(&["a.example", "192.168.1.10", "localhost"])).unwrap();
        let (certificate, key) = (read(CERT_FILE), read(KEY_FILE));
        for same in [&["localhost", "a.example", "192.168.1.10"][..], &["a.example", "localhost"], &["a.example", "192.168.1.10", "localhost"]] {
            configure(&dir, &hosts(same)).unwrap();
            assert_eq!(read(CERT_FILE), certificate, "{same:?}");
        }
        // Control: a name it does not have makes a new one, with the same key and the earlier names still in it.
        configure(&dir, &hosts(&["b.example", "localhost"])).unwrap();
        assert_ne!(read(CERT_FILE), certificate);
        assert_eq!(read(KEY_FILE), key);
        assert_eq!(read(HOSTS_FILE).lines().collect::<Vec<_>>(), ["b.example", "localhost", "a.example", "192.168.1.10"]);
        // The old names do not pile up.
        for n in 0..30 {
            configure(&dir, &hosts(&[&format!("n{n}.example")])).unwrap();
        }
        assert_eq!(read(HOSTS_FILE).lines().count(), 1 + OLD_NAMES);
        std::fs::remove_dir_all(&dir).ok();
    }

    /// One request over TLS, checked against `roots` for the name `name`.
    fn https(address: SocketAddr, roots: RootCertStore, name: &str, request: &str) -> io::Result<String> {
        let config = ClientConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
            .with_safe_default_protocol_versions()
            .unwrap()
            .with_root_certificates(roots)
            .with_no_client_auth();
        let connection = ClientConnection::new(Arc::new(config), ServerName::try_from(name.to_string()).unwrap()).unwrap();
        let mut stream = StreamOwned::new(connection, TcpStream::connect(address)?);
        stream.write_all(request.as_bytes())?;
        let mut answer = Vec::new();
        stream.read_to_end(&mut answer)?;
        Ok(String::from_utf8_lossy(&answer).into_owned())
    }

    fn http(address: SocketAddr, request: &str) -> String {
        let mut stream = TcpStream::connect(address).unwrap();
        stream.write_all(request.as_bytes()).unwrap();
        let mut answer = Vec::new();
        stream.read_to_end(&mut answer).unwrap();
        String::from_utf8_lossy(&answer).into_owned()
    }

    fn trusted() -> RootCertStore {
        let mut roots = RootCertStore::empty();
        for certificate in CertificateDer::pem_slice_iter(&authority_certificate().unwrap()) {
            roots.add(certificate.unwrap()).unwrap();
        }
        roots
    }

    /// The whole path over real sockets: one port, both protocols. Only test that switches HTTPS on.
    #[test]
    fn one_port_answers_https_and_plain_http() {
        let _alone = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let dir = temp("port");
        crate::access::install(&dir);
        crate::accounts::instance(&dir).set_owner_password(PW).unwrap();
        start(&dir, vec![]).unwrap();
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        {
            let dir = dir.clone();
            std::thread::spawn(move || loop {
                crate::web::serve_one_for_test(&listener, &dir);
            });
        }
        let get = |path: &str| format!("GET {path} HTTP/1.1\r\nHost: localhost\r\n\r\n");
        let login = |extra: &str| {
            let body = format!("{{\"login\":\"owner\",\"password\":\"{PW}\"}}");
            format!("POST /api/auth/login HTTP/1.1\r\nHost: localhost\r\n{extra}Content-Length: {}\r\n\r\n{body}", body.len())
        };

        // TLS: the certificate chains to the authority for the names used, and the cookie is Secure.
        for name in ["localhost", "127.0.0.1"] {
            let answer = https(address, trusted(), name, &login("")).unwrap();
            assert!(answer.starts_with("HTTP/1.1 200") && answer.contains("; Secure"), "{name}: {answer}");
        }
        assert!(https(address, RootCertStore::empty(), "localhost", &get("/login")).is_err(), "control: an unknown authority is not accepted");
        assert!(https(address, trusted(), "other.example", &get("/login")).is_err(), "control: nor another name");
        // A large page arrives whole.
        let page = https(address, trusted(), "localhost", &get("/login")).unwrap();
        assert!(page.len() > 300_000 && page.trim_end().ends_with("</html>"), "{}", page.len());

        // Plain HTTP on the same port works as before.
        let answer = http(address, &login(""));
        assert!(answer.starts_with("HTTP/1.1 200") && !answer.contains("; Secure"), "{answer}");
        // Through something that says it forwarded for another computer: refused, whatever scheme it claims.
        let answer = http(address, &login("X-Forwarded-For: 198.51.100.9\r\nX-Forwarded-Proto: https\r\n"));
        assert!(answer.starts_with("HTTP/1.1 403") && answer.contains("https_required") && !answer.contains("Set-Cookie"), "{answer}");
        // The page is told to offer the secure address.
        let state = http(address, "GET /api/auth/state HTTP/1.1\r\nHost: localhost\r\nX-Forwarded-For: 198.51.100.9\r\n\r\n");
        assert!(state.contains("\"proxy_setup\":true") && state.contains("\"https_available\":false") && state.contains("\"password_login_allowed\":false"), "{state}");
        // Control: without forwarding headers there is no proxy to set up, and HTTPS is offered.
        let state = http(address, &get("/api/auth/state"));
        assert!(state.contains("\"proxy_setup\":false") && state.contains("\"https_available\":true"), "{state}");
        // An API token over plain HTTP keeps working.
        let (_, token) = crate::accounts::instance(&dir).create_api_token("MCP", "read", vec![], "local", None, "owner", crate::hubs::unix_now()).unwrap();
        let answer = http(address, &format!("GET /api/telemetry HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer {token}\r\nX-Forwarded-For: 198.51.100.9\r\n\r\n"));
        assert!(answer.starts_with("HTTP/1.1 200"), "{answer}");
        // The authority certificate can be fetched, and no key with it.
        let ca = http(address, &get(CA_PATH));
        assert!(ca.contains("BEGIN CERTIFICATE") && !ca.contains("PRIVATE KEY") && ca.contains("maarse-server-ca.crt"), "{ca}");

        // A sender that stops is dropped by the same time limits, before and after the handshake.
        for first in [&[][..], &[TLS_HANDSHAKE][..]] {
            let started = Instant::now();
            let mut silent = TcpStream::connect(address).unwrap();
            silent.write_all(first).unwrap();
            silent.set_read_timeout(Some(Duration::from_secs(20))).unwrap();
            let mut answer = Vec::new();
            let _ = silent.read_to_end(&mut answer);
            assert!(started.elapsed() < Duration::from_secs(10), "{:?}", started.elapsed());
        }
        stop();
        std::fs::remove_dir_all(&dir).ok();
    }
}
