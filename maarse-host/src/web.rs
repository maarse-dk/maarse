//! Web client over HTTP and the companion protocol over WebSocket (same port).

use crate::dashboard_tls::{self, Conn, Wire};
use crate::{In, next_id};
use std::io::{self, Cursor, Read, Write};
use std::net::{IpAddr, SocketAddr, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::mpsc::{Sender, channel};
use std::thread;
use std::time::{Duration, Instant};
use std::sync::{Arc, atomic::Ordering};
use maarse_core::companion::FrameDecoder;
use tungstenite::handshake::server::{ErrorResponse, Request, Response};
use tungstenite::{Error as WsError, Message};

/// The web client is built into the program, so there is only one file to run.
const INDEX_HTML: &str = include_str!("../../maarse-client/index.html");
/// maarse-server's dashboard: telemetry and everything passing through.
const SERVER_HTML: &str = include_str!("../../maarse-client/server.html");
/// The web flasher: installs firmware over USB (Web Serial) on blank boards.
const FLASH_HTML: &str = include_str!("../../maarse-client/flash.html");

/// The access key for remote access: read from `<data>/access-key.txt`
/// or created (32 hex characters) the first time.
pub fn access_token(data_dir: &std::path::Path) -> String {
    let p = data_dir.join("access-key.txt");
    if let Ok(bytes) = std::fs::read(&p) {
        let t = String::from_utf8_lossy(&bytes).trim().to_string();
        if t.len() >= 16 && t.bytes().all(|b| b.is_ascii_graphic()) {
            return t;
        }
        // Damaged (a crash can leave zero bytes): it must not be a key.
        let copy = data_dir.join("access-key.damaged");
        let _ = std::fs::rename(&p, &copy);
        eprintln!("The access key in {} was damaged: a new one is made (the old file is {})", p.display(), copy.display());
    }
    use rand_core::RngCore;
    let mut b = [0u8; 16];
    rand_core::OsRng.fill_bytes(&mut b);
    let t: String = b.iter().map(|x| format!("{x:02x}")).collect();
    if let Err(e) = crate::private_file::write(&p, format!("{t}\n").as_bytes(), true) {
        eprintln!("The access key could not be written to {}: {e}", p.display());
    }
    t
}

const MAX_WEB_CONNECTIONS: usize = 64;
const MAX_HTTP_HEAD: usize = 16 * 1024;
const HTTP_TIMEOUT: Duration = Duration::from_secs(5);
/// Time to send the request headers: a connection that says nothing gives its place back.
const HEAD_TIMEOUT: Duration = Duration::from_secs(3);
/// Connections one other computer may have open at once (IPv6: its /64).
const MAX_PER_ADDRESS: usize = 16;
/// Places that only this machine can take, so that the dashboard can be reached at the server itself.
const LOOPBACK_RESERVE: usize = 8;
/// MeshCore sessions at once, in all and per visitor: they are accepted before the sender has proven anything.
const MAX_MESH_SESSIONS: usize = 16;
const MESH_PER_ADDRESS: usize = 4;
/// Time for the whole MeshCore handshake and proof (an import of 1 MiB included).
const MESH_DEADLINE: Duration = Duration::from_secs(15);

/// How many connections are open, in all and per address; places are given out by the `take` methods and given back
/// when dropped.
#[derive(Default)]
struct Slots {
    open: std::sync::Mutex<(usize, std::collections::HashMap<IpAddr, usize>)>,
    /// Open MeshCore sessions: in all, and per known visitor.
    mesh: std::sync::Mutex<(usize, std::collections::HashMap<IpAddr, usize>)>,
}

impl Slots {
    /// Like [`Slots::take`]; the reverse proxy's connections carry many visitors, who are counted when their
    /// request has been read ([`Slots::take_visitor`]).
    fn take_from(self: &Arc<Self>, ip: IpAddr, proxy: Option<IpAddr>) -> Option<ConnectionSlot> {
        let proxied = proxy.is_some_and(|p| p.to_canonical() == ip.to_canonical()) && !ip.to_canonical().is_loopback();
        self.take_limited(ip, if proxied { usize::MAX } else { MAX_PER_ADDRESS })
    }

    /// One of the places of a visitor behind the reverse proxy (the connection's place is already held).
    fn take_visitor(self: &Arc<Self>, ip: IpAddr) -> Option<VisitorSlot> {
        let ip = crate::accounts::ip_key(ip);
        let mut open = self.open.lock().unwrap_or_else(|e| e.into_inner());
        let n = open.1.entry(ip).or_default();
        if *n >= MAX_PER_ADDRESS {
            return None;
        }
        *n += 1;
        Some(VisitorSlot(self.clone(), ip))
    }

    /// A MeshCore session; `visitor` is None when the proxy does not say who it is.
    fn take_mesh(self: &Arc<Self>, visitor: Option<IpAddr>) -> Option<MeshSlot> {
        let visitor = visitor.filter(|ip| !ip.to_canonical().is_loopback()).map(crate::accounts::ip_key);
        let mut mesh = self.mesh.lock().unwrap_or_else(|e| e.into_inner());
        if mesh.0 >= MAX_MESH_SESSIONS || visitor.is_some_and(|ip| mesh.1.get(&ip).is_some_and(|n| *n >= MESH_PER_ADDRESS)) {
            return None;
        }
        mesh.0 += 1;
        if let Some(ip) = visitor {
            *mesh.1.entry(ip).or_default() += 1;
        }
        Some(MeshSlot(self.clone(), visitor))
    }

    /// A place for a connection from `ip`, freed when dropped. None: close the connection.
    #[cfg(test)]
    fn take(self: &Arc<Self>, ip: IpAddr) -> Option<ConnectionSlot> {
        self.take_from(ip, None)
    }

    /// A connection place under the total limit; other computers also leave the loopback reserve free and have at
    /// most `per_address` places each.
    fn take_limited(self: &Arc<Self>, ip: IpAddr, per_address: usize) -> Option<ConnectionSlot> {
        let local = ip.to_canonical().is_loopback();
        let ip = crate::accounts::ip_key(ip);
        let mut open = self.open.lock().unwrap_or_else(|e| e.into_inner());
        let (total, per) = &mut *open;
        if local {
            if *total >= MAX_WEB_CONNECTIONS { return None; }
        } else if *total >= MAX_WEB_CONNECTIONS - LOOPBACK_RESERVE || per.get(&ip).is_some_and(|n| *n >= per_address) {
            return None;
        }
        *total += 1;
        *per.entry(ip).or_default() += 1;
        Some(ConnectionSlot(self.clone(), ip))
    }
}

/// One connection's place, given back when dropped.
struct ConnectionSlot(Arc<Slots>, IpAddr);
/// One proxied visitor's place, given back when dropped.
struct VisitorSlot(Arc<Slots>, IpAddr);
/// One MeshCore session's place, given back when dropped.
struct MeshSlot(Arc<Slots>, Option<IpAddr>);

/// Lowers the count of an address and forgets it at zero.
fn give_back(per: &mut std::collections::HashMap<IpAddr, usize>, ip: IpAddr) {
    if let Some(n) = per.get_mut(&ip) {
        *n -= 1;
        if *n == 0 { per.remove(&ip); }
    }
}

impl Drop for VisitorSlot {
    /// Gives the visitor place back.
    fn drop(&mut self) {
        give_back(&mut self.0.open.lock().unwrap_or_else(|e| e.into_inner()).1, self.1);
    }
}

impl Drop for MeshSlot {
    /// Gives the MeshCore place back.
    fn drop(&mut self) {
        let mut mesh = self.0.mesh.lock().unwrap_or_else(|e| e.into_inner());
        mesh.0 -= 1;
        if let Some(ip) = self.1 {
            give_back(&mut mesh.1, ip);
        }
    }
}

impl Drop for ConnectionSlot {
    /// Gives the connection place back.
    fn drop(&mut self) {
        let mut open = self.0.open.lock().unwrap_or_else(|e| e.into_inner());
        open.0 -= 1;
        give_back(&mut open.1, self.1);
    }
}

/// Listens on `addr` and serves each connection on its own thread, within the connection limits.
pub fn spawn(addr: SocketAddr, token: String, data_dir: PathBuf, tx: Sender<In>) -> io::Result<()> {
    let listener = crate::settings::bind(addr)?;
    let token = Arc::new(token);
    crate::clients::init(&data_dir);
    let data_dir = Arc::new(data_dir);
    let slots = Arc::new(Slots::default());
    thread::spawn(move || {
        for stream in listener.incoming().flatten() {
            let Ok(peer) = stream.peer_addr() else { continue };
            let Some(slot) = slots.take_from(peer.ip(), crate::accounts::proxy_in_use()) else { continue };
            let (tx, token, data_dir, slots) = (tx.clone(), token.clone(), data_dir.clone(), slots.clone());
            let _ = thread::Builder::new().name("web-client".into()).spawn(move || {
                let _slot = slot;
                if stream.set_write_timeout(Some(HTTP_TIMEOUT)).is_err() { return; }
                // HTTPS and plain HTTP share the port (dashboard_tls.rs); the place above is held for both.
                let Some(conn) = dashboard_tls::accept(stream, HEAD_TIMEOUT) else { return };
                handle(conn, &token, &data_dir, tx, &slots);
            });
        }
    });
    Ok(())
}

/// The local address of the connection, but only when the peer is this computer.
fn local_ip(stream: &TcpStream) -> Option<IpAddr> {
    let local = stream.local_addr().ok()?.ip();
    let peer = stream.peer_addr().ok()?.ip();
    (peer.is_loopback() || peer == local).then_some(local)
}

/// Reads the request up to the end of its headers, at most MAX_HTTP_HEAD bytes and before `deadline`; gives the
/// bytes and where the headers end.
fn read_head(stream: &mut impl Wire, deadline: Instant) -> io::Result<(Vec<u8>, usize)> {
    let mut request = Vec::with_capacity(1024);
    let mut buffer = [0; 1024];
    while request.len() < MAX_HTTP_HEAD {
        stream.wait_until(deadline)?;
        let limit = (MAX_HTTP_HEAD - request.len()).min(buffer.len());
        let n = stream.read(&mut buffer[..limit])?;
        if n == 0 { return Err(io::ErrorKind::UnexpectedEof.into()); }
        let start = request.len().saturating_sub(3);
        request.extend_from_slice(&buffer[..n]);
        if let Some(end) = request[start..].windows(4).position(|bytes| bytes == b"\r\n\r\n") {
            return Ok((request, start + end + 4));
        }
    }
    Err(io::ErrorKind::InvalidData.into())
}

// Hand the already-read bytes to tungstenite, including any frame bytes read
// together with the handshake. HTTP handlers reuse the same request buffer.
/// A socket that first hands out bytes already read from it, for the WebSocket handshake.
struct UpgradeStream<S = TcpStream> {
    socket: S,
    prefix: Cursor<Vec<u8>>,
}

impl<S: Read> Read for UpgradeStream<S> {
    /// Reads the already-read bytes first, then the socket.
    fn read(&mut self, buffer: &mut [u8]) -> io::Result<usize> {
        let count = self.prefix.read(buffer)?;
        if count > 0 { Ok(count) } else { self.socket.read(buffer) }
    }
}

impl<S: Write> Write for UpgradeStream<S> {
    /// Writes to the socket.
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> { self.socket.write(bytes) }
    /// Flushes the socket.
    fn flush(&mut self) -> io::Result<()> { self.socket.flush() }
}

/// CORS for the public feeds. A page on the open internet (the Real network view) that reads this server by its LAN address needs the private-network answer too, or the browser blocks the call.
const PUBLIC_CORS: &str = "Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Private-Network: true\r\n";

/// A stream whose reads all end at one moment, however slowly the bytes come.
struct Until<S: Wire>(S, Instant);

impl<S: Wire> Read for Until<S> {
    /// Reads, but never past the stream's end time.
    fn read(&mut self, buffer: &mut [u8]) -> io::Result<usize> {
        self.0.wait_until(self.1)?;
        self.0.read(buffer)
    }
}

impl<S: Wire> Write for Until<S> {
    /// Writes to the inner stream.
    fn write(&mut self, bytes: &[u8]) -> io::Result<usize> { self.0.write(bytes) }
    /// Flushes the inner stream.
    fn flush(&mut self) -> io::Result<()> { self.0.flush() }
}

/// Serves one connection: visitor limit, wardriving, the public feeds, MeshCore sessions, then the server dashboard
/// or the client web server and its WebSocket.
fn handle(mut stream: Conn, token: &str, data_dir: &Path, tx: Sender<In>, slots: &Arc<Slots>) {
    let Ok((request, end)) = read_head(&mut stream, Instant::now() + HEAD_TIMEOUT) else { return };
    let Ok(head) = std::str::from_utf8(&request[..end]) else { return };
    // Behind the reverse proxy the places are counted per visitor, now that the request says who that is.
    let peer = stream.peer_addr().map(|a| a.ip()).unwrap_or(IpAddr::from([0, 0, 0, 0]));
    let front = crate::accounts::https_front();
    let visitor = crate::accounts::client_ip(peer, head, front);
    let _visitor_slot = if visitor != peer && !visitor.to_canonical().is_loopback() {
        match slots.take_visitor(visitor) {
            Some(slot) => Some(slot),
            None => return send(&mut stream, "429 Too Many Requests", "text/plain; charset=utf-8", "Retry-After: 5\r\n", b"Too many connections at once."),
        }
    } else {
        None
    };
    let mut request_line = head.lines().next().unwrap_or("").split_whitespace();
    let (Some(method), Some(target)) = (request_line.next(), request_line.next()) else { return };
    let path = target.split('?').next().unwrap_or("");
    // Wardriving writes as well as reads, so it has its own preflight; only maarse-server has it.
    if path.starts_with(crate::wardriving::api::PREFIX) && crate::server_mode() {
        let (method, target) = (method.to_string(), target.to_string());
        return wardriving_http(stream, request, end, &method, &target);
    }
    if method == "OPTIONS" && path.starts_with("/api/public/") {
        return send(&mut stream, "204 No Content", "text/plain", &format!("{PUBLIC_CORS}Access-Control-Allow-Methods: GET, OPTIONS\r\nAccess-Control-Allow-Headers: Content-Type\r\nAccess-Control-Max-Age: 86400\r\n"), b"");
    }
    if method == "GET" && path == "/api/public/network" {
        let (status, body) = if crate::observe::public_enabled() {
            ("200 OK", crate::observe::public_feed())
        } else {
            ("404 Not Found", "{\"error\":\"this host does not share a network feed\"}".to_string())
        };
        return send(&mut stream, status, "application/json", PUBLIC_CORS, body.as_bytes());
    }
    if method == "GET" && path == "/api/public/history" {
        let since = target.split_once('?').map_or("", |(_, q)| q).split('&').find_map(|kv| kv.strip_prefix("since=")).and_then(|v| v.parse().ok()).unwrap_or(0);
        let (status, body) = if PUBLIC_MAP.load(Ordering::Relaxed) && PUBLIC_TRAFFIC.load(Ordering::Relaxed) && crate::public_history::enabled() {
            ("200 OK", crate::public_history::json(since))
        } else {
            ("404 Not Found", "{\"error\":\"this host does not keep a public history\"}".to_string())
        };
        return send(&mut stream, status, "application/json", PUBLIC_CORS, body.as_bytes());
    }
    if method == "GET" && path == "/api/public/traffic" {
        let (status, body) = if PUBLIC_MAP.load(Ordering::Relaxed) && PUBLIC_TRAFFIC.load(Ordering::Relaxed) {
            ("200 OK", crate::debug::public_traffic())
        } else {
            ("404 Not Found", "{\"error\":\"this host does not share public traffic\"}".to_string())
        };
        return send(&mut stream, status, "application/json", PUBLIC_CORS, body.as_bytes());
    }
    if method == "GET" && path == "/api/public/map" {
        return if PUBLIC_MAP.load(Ordering::Relaxed) {
            send(&mut stream, "200 OK", "application/json", PUBLIC_CORS, crate::debug::public_map().as_bytes())
        } else {
            send(&mut stream, "404 Not Found", "application/json", PUBLIC_CORS, "{\"error\":\"this host does not share a public map (--public-map)\"}".as_bytes())
        };
    }
    let upgrade = method == "GET" && header(head, "upgrade").is_some_and(|value| value.eq_ignore_ascii_case("websocket"));
    if crate::server_mode() {
        if upgrade && path == "/meshcore/session" {
            let known = (!crate::accounts::proxy_without_client(peer, head, front)).then_some(visitor);
            let Some(_mesh) = slots.take_mesh(known) else {
                return send(&mut stream, "429 Too Many Requests", "text/plain; charset=utf-8", "Retry-After: 5\r\n", b"Too many MeshCore sessions at once.");
            };
            return mesh_session(stream, request, data_dir, MESH_DEADLINE);
        }
        return server_http(stream, request, end, data_dir, &tx);
    }
    // Everything below is the client's web server, which has no HTTPS of its own.
    let Conn::Plain(mut stream) = stream else { return };
    if upgrade {
        if path != "/ws" {
            return reply(&mut stream, "404 Not Found", "text/plain; charset=utf-8", "Not found.");
        }
        return websocket(UpgradeStream { socket: stream, prefix: Cursor::new(request) }, token, tx);
    }
    http(stream, request, end, token, data_dir);
}

/// Runs a MeshCore session over the connection, whose reads all end after `within`.
fn mesh_session<S: Wire>(stream: S, request: Vec<u8>, data_dir: &Path, within: Duration) {
    let socket = Until(stream, Instant::now() + within);
    crate::meshcore_access::session(UpgradeStream { socket, prefix: Cursor::new(request) }, data_dir);
}

/// The client web server: the shared app file, the API, the offline map, translations and the built-in pages.
fn http(mut stream: TcpStream, req: Vec<u8>, head_end: usize, token: &str, data_dir: &Path) {
    let line = String::from_utf8_lossy(&req[..head_end]).into_owned();
    let mut words = line.split_whitespace();
    let method = words.next().unwrap_or("GET").to_string();
    let target = words.next().unwrap_or("/");
    let (path, query) = target.split_once('?').unwrap_or((target, ""));
    // The Android app for phones nearby: one file, only while sharing is on (see shareapp.rs); no access key.
    if path.starts_with(crate::shareapp::PREFIX) {
        return crate::shareapp::serve(&mut stream, &method, path, data_dir);
    }
    if path.starts_with("/api/") {
        return api(stream, &method, path, query, &line, req, token, data_dir);
    }
    // The offline map: public, read-only data (see docs/map.md), so no access key; fixed names only.
    if crate::map::is_map_path(path) {
        return crate::map::serve(&mut stream, &method, path, query, &line, data_dir);
    }
    if let Some((ctype, body)) = crate::i18n::route(path, data_dir) {
        return send(&mut stream, "200 OK", ctype, "", &body);
    }
    let sw;
    let (status, ctype, body): (&str, &str, &[u8]) = match path {
        "/" | "/index.html" => ("200 OK", "text/html; charset=utf-8", INDEX_HTML.as_bytes()),
        "/flash" | "/flash.html" => ("200 OK", "text/html; charset=utf-8", FLASH_HTML.as_bytes()),
        "/manifest.webmanifest" => ("200 OK", "application/manifest+json", MANIFEST.as_bytes()),
        "/sw.js" => {
            sw = service_worker();
            ("200 OK", "text/javascript; charset=utf-8", sw.as_bytes())
        }
        "/icon.svg" => ("200 OK", "image/svg+xml", ICON_SVG.as_bytes()),
        "/icon-192.png" => ("200 OK", "image/png", ICON_192),
        "/icon-512.png" => ("200 OK", "image/png", ICON_512),
        _ => ("404 Not Found", "text/plain; charset=utf-8", "Not found".as_bytes()),
    };
    send(&mut stream, status, ctype, "", body);
}

// ---------- maarse-server: wardriving ----------

const WARDRIVING_CORS: &str = "Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Private-Network: true\r\nAccess-Control-Allow-Methods: GET, POST, PATCH, DELETE, OPTIONS\r\nAccess-Control-Allow-Headers: Authorization, Content-Type\r\n";
/// A full batch over a poor mobile connection takes longer than other requests.
const WARDRIVING_BODY_TIMEOUT: Duration = Duration::from_secs(30);

/// A request below `/api/public/wardriving/`: no login, any origin.
fn wardriving_http(mut stream: Conn, mut request: Vec<u8>, head_end: usize, method: &str, target: &str) {
    use crate::wardriving::api;
    if method == "OPTIONS" {
        let headers = format!("{WARDRIVING_CORS}Access-Control-Max-Age: 86400\r\n");
        return send(&mut stream, "204 No Content", "text/plain", &headers, b"");
    }
    let head = String::from_utf8_lossy(&request[..head_end]).into_owned();
    let Ok(peer) = stream.peer_addr() else { return };
    let forwarded = header_list(&head, "x-forwarded-for");
    let client = api::client_address(peer.ip(), forwarded.as_deref(), api::trusted_proxy());
    let body = if method == "POST" || method == "PATCH" {
        match request_body(&mut stream, &mut request, head_end, api::MAX_BODY, WARDRIVING_BODY_TIMEOUT) {
            Ok(body) => body.to_vec(),
            Err(error) => {
                let status = if error == BODY_TOO_LARGE { "413 Payload Too Large" } else { "400 Bad Request" };
                let (status, content, body) = api::error(status, error);
                send(&mut stream, status, content, WARDRIVING_CORS, &body);
                return discard_rest(stream);
            }
        }
    } else {
        Vec::new()
    };
    let now_ms = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_millis() as u64);
    let (status, content, body) = api::handle(method, target, header(&head, "authorization"), &body, client, now_ms);
    send(&mut stream, status, content, WARDRIVING_CORS, &body);
}

/// Reads away what a refused sender is still sending (a little, for a short while): closing with unread data
/// resets the connection, and then the sender may never see why it was refused.
fn discard_rest(mut stream: impl Wire) {
    stream.end_writing();
    let deadline = Instant::now() + Duration::from_secs(1);
    let mut buffer = [0; 4096];
    let mut left = 1usize << 20;
    while left > 0 && stream.wait_until(deadline).is_ok() {
        match stream.read(&mut buffer) {
            Ok(0) | Err(_) => break,
            Ok(count) => left = left.saturating_sub(count),
        }
    }
}

// ---------- maarse-server: login and dashboard ----------

/// The wardriving page of the dashboard and its settings fields, added to the dashboard's own page.
const WARDRIVING_JS: &str = include_str!("wardriving/dashboard.js");

/// What the dashboard page may load: itself, the map library and tiles. No plugins, no framing, no other forms.
const DASHBOARD_CSP: &str = "Content-Security-Policy: default-src 'self'; script-src 'self' 'unsafe-inline' https://cdnjs.cloudflare.com; style-src 'self' 'unsafe-inline' https://cdnjs.cloudflare.com; img-src 'self' data: blob: https:; font-src 'self' data:; connect-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'\r\n";

/// The dashboard page with the wardriving script added.
fn server_page() -> String {
    SERVER_HTML.replacen("</body>", &format!("<script>\n{WARDRIVING_JS}</script>\n</body>"), 1)
}

/// Decodes `%XX` and `+` in a query value; a broken escape is kept as it is.
pub(crate) fn url_decode(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        match b[i] {
            b'+' => out.push(b' '),
            b'%' if i + 2 < b.len() => {
                match u8::from_str_radix(std::str::from_utf8(&b[i + 1..i + 3]).unwrap_or("zz"), 16) {
                    Ok(v) => {
                        out.push(v);
                        i += 2;
                    }
                    Err(_) => out.push(b'%'),
                }
            }
            c => out.push(c),
        }
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// Writes a whole response that closes the connection, with the standard security headers; write errors are
/// ignored.
fn send(stream: &mut impl Write, status: &str, ctype: &str, extra: &str, body: &[u8]) {
    let head = format!(
        "HTTP/1.1 {status}\r\nContent-Type: {ctype}\r\nContent-Length: {}\r\nCache-Control: no-store\r\nX-Frame-Options: DENY\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: strict-origin-when-cross-origin\r\n{extra}Connection: close\r\n\r\n",
        body.len()
    );
    let _ = stream.write_all(head.as_bytes());
    let _ = stream.write_all(body);
}

const BODY_TOO_LARGE: &str = "Request body is too large";

/// Answers an upload that is over `max` bytes with a clear 413. The rest of the body is read and thrown away first: a
/// server that answers and closes with unread data makes the connection reset, and a reverse proxy in front then shows
/// "502 Bad Gateway" instead of this message.
fn refuse_large_body(stream: &mut impl Wire, request: &[u8], head_end: usize, max: usize) {
    const DRAIN_AT_MOST: usize = 64 * 1024 * 1024;
    let len = std::str::from_utf8(&request[..head_end]).ok()
        .and_then(|h| h.lines().skip(1).find_map(|l| {
            let (n, v) = l.split_once(':')?;
            n.trim().eq_ignore_ascii_case("content-length").then(|| v.trim().parse::<usize>().ok()).flatten()
        }))
        .unwrap_or(0);
    let mut left = len.saturating_sub(request.len().saturating_sub(head_end)).min(DRAIN_AT_MOST);
    let deadline = Instant::now() + Duration::from_secs(30);
    let mut buffer = [0; 16384];
    while left > 0 && stream.wait_until(deadline).is_ok() {
        match stream.read(&mut buffer[..left.min(16384)]) {
            Ok(0) | Err(_) => break,
            Ok(n) => left -= n,
        }
    }
    let text = format!("The file is too large. The most this server accepts is {} MB.", max / (1024 * 1024));
    send(stream, "413 Payload Too Large", "text/plain; charset=utf-8", "", text.as_bytes());
}

/// The gateway a pairing or token request is for: `{"id":"g2"}` in the body, the first gateway when there is none.
fn optional_gateway_id(stream: &mut impl Wire, request: &mut Vec<u8>, head_end: usize) -> String {
    request_body(stream, request, head_end, 1024, HTTP_TIMEOUT)
        .ok()
        .and_then(|body| serde_json::from_slice::<serde_json::Value>(body).ok())
        .and_then(|value| value["id"].as_str().map(str::to_string))
        .unwrap_or_else(|| "g1".to_string())
}

/// The status line text for a status code; an unknown code becomes 502.
fn status_line(status: u16) -> &'static str {
    match status {
        200 => "200 OK",
        400 => "400 Bad Request",
        403 => "403 Forbidden",
        404 => "404 Not Found",
        405 => "405 Method Not Allowed",
        409 => "409 Conflict",
        413 => "413 Payload Too Large",
        429 => "429 Too Many Requests",
        500 => "500 Internal Server Error",
        501 => "501 Not Implemented",
        503 => "503 Service Unavailable",
        504 => "504 Gateway Timeout",
        _ => "502 Bad Gateway",
    }
}

/// Reads the request body given by one Content-Length, at most `max` bytes and within `timeout`; chunked bodies are
/// refused.
fn request_body<'a>(stream: &mut impl Wire, request: &'a mut Vec<u8>, head_end: usize, max: usize, timeout: Duration) -> Result<&'a [u8], &'static str> {
    let head = std::str::from_utf8(&request[..head_end]).map_err(|_| "Invalid headers")?;
    let mut lengths = head.lines().skip(1).filter_map(|line| {
        let (name, value) = line.split_once(':')?;
        name.trim().eq_ignore_ascii_case("content-length").then_some(value.trim())
    });
    let len = lengths.next().ok_or("Missing Content-Length")?.parse::<usize>().map_err(|_| "Invalid Content-Length")?;
    if lengths.next().is_some() || header(head, "transfer-encoding").is_some() { return Err("Ambiguous request body"); }
    if len > max { return Err(BODY_TOO_LARGE); }
    let end = head_end + len;
    let deadline = Instant::now() + timeout;
    let mut buffer = [0; 4096];
    while request.len() < end {
        stream.wait_until(deadline).map_err(|_| "Incomplete request body")?;
        let limit = (end - request.len()).min(buffer.len());
        let count = stream.read(&mut buffer[..limit]).map_err(|_| "Incomplete request body")?;
        if count == 0 { return Err("Incomplete request body"); }
        request.extend_from_slice(&buffer[..count]);
    }
    Ok(&request[head_end..end])
}

/// Notes a read-only token in use: one admin event per address per hour, so a tool that asks often does not fill the log.
fn readonly_note(ip: std::net::IpAddr) {
    use std::collections::HashMap;
    static LAST: std::sync::Mutex<Option<HashMap<std::net::IpAddr, Instant>>> = std::sync::Mutex::new(None);
    let mut last = LAST.lock().unwrap_or_else(|e| e.into_inner());
    let map = last.get_or_insert_with(HashMap::new);
    if map.get(&ip).is_none_or(|t| t.elapsed() > Duration::from_secs(3600)) {
        map.insert(ip, Instant::now());
        crate::debug::push("admin", serde_json::json!({"op": "read-only token used", "ip": ip.to_string()}));
    }
}

/// maarse-server's dashboard: sign-in routes, then every other route behind the access gate; changing requests must
/// also pass a same-origin check.
fn server_http(mut stream: Conn, mut req: Vec<u8>, head_end: usize, data_dir: &Path, node_tx: &Sender<In>) {
    let head = String::from_utf8_lossy(&req[..head_end]).into_owned();
    let mut words = head.split_whitespace();
    let method = words.next().unwrap_or("GET").to_string();
    let target = words.next().unwrap_or("/").to_string();
    let (path, query) = target.split_once('?').unwrap_or((target.as_str(), ""));
    let peer = stream.peer_addr().map(|a| a.ip()).unwrap_or(std::net::IpAddr::from([0, 0, 0, 0]));
    // Encrypted by this server itself; nothing the client sends can make this true.
    let tls = stream.is_tls();
    // The client's address: the one the trusted proxy names, otherwise the connection's. Used for the audit
    // log, the event log and the lockout; `peer` only where the connection itself matters.
    let ip = crate::accounts::client_ip(peer, &head, crate::accounts::https_front());
    // Did the browser use HTTPS? Then only the https:// origin may change anything.
    let https = crate::accounts::browser_used_https(tls, peer, &head, crate::accounts::https_front());
    let html = "text/html; charset=utf-8";
    let jsn = "application/json; charset=utf-8";
    // Login, 2FA and the person's own account: /api/auth/* and /api/account/* (accounts_http.rs). They do their own
    // session checks (a session that may only set up 2FA is accepted there and nowhere else).
    if crate::accounts_http::is_auth_path(path) {
        let body = if method == "POST" {
            match request_body(&mut stream, &mut req, head_end, 16 * 1024, HTTP_TIMEOUT) {
                Ok(body) => body.to_vec(),
                Err(error) => return reply(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", error),
            }
        } else {
            Vec::new()
        };
        let r = crate::accounts_http::handle(data_dir, &method, path, &head, &body, peer, tls);
        return send(&mut stream, r.status, r.ctype, &r.headers, &r.body);
    }
    // The authority certificate is public: it is what a person installs to trust the server's HTTPS.
    if method == "GET" && path == dashboard_tls::CA_PATH {
        return match dashboard_tls::authority_certificate() {
            Some(pem) => send(&mut stream, "200 OK", "application/x-x509-ca-cert", "Content-Disposition: attachment; filename=\"maarse-server-ca.crt\"\r\n", &pem),
            None => reply(&mut stream, "404 Not Found", "text/plain; charset=utf-8", "HTTPS is switched off on this server."),
        };
    }
    // The login page is part of the dashboard page (maarse-client/server.html): it asks /api/auth/state and shows the login view itself.
    if path == "/login" {
        return send(&mut stream, "200 OK", html, DASHBOARD_CSP, server_page().as_bytes());
    }
    if method == "GET" {
        if let Some((ctype, body)) = crate::i18n::route(path, data_dir) {
            return send(&mut stream, "200 OK", ctype, "", &body);
        }
    }
    // The one gate (access.rs): login or API token, the permission table (deny by default), a fresh second factor
    // for dangerous rows, and the audit entry. Every route below has been let through for its row and level.
    // The trail holds personal data and its token is a secret: the same connection rule as for a password.
    // Asked before the gate, so that a refused request is not logged as a use.
    if matches!(path, "/api/trail/agent/search" | "/api/trail/agent/summary") && !crate::accounts::password_ok_on(tls, peer, &head, crate::accounts::https_front()) {
        return send(&mut stream, "403 Forbidden", jsn, "", b"{\"error\":\"The trail is not sent over plain HTTP to another computer. Use https://, or an SSH tunnel.\",\"code\":\"https_required\"}");
    }
    let admitted = match crate::access::gate(data_dir, &head, &method, path, query, ip, https) {
        Ok(admitted) => admitted,
        Err(refusal) if refusal.login_redirect => return send(&mut stream, "303 See Other", html, "Location: /login\r\n", b""),
        Err(refusal) => return send(&mut stream, refusal.status_line(), jsn, "", refusal.body().as_bytes()),
    };
    if admitted.caller.as_ref().is_some_and(|c| c.kind == crate::access::Kind::Token) {
        readonly_note(ip);
    }
    let session = crate::accounts::cookie_value(&head, "maarse_session").unwrap_or_default();
    // Full addresses only with "Personal data" and a fresh code; admin events only with the audit log.
    let sees = |row: crate::access::rows::Row| admitted.caller.as_ref().is_some_and(|c| c.levels.get(row) >= crate::access::rows::Level::View);
    let full_ip = sees(crate::access::rows::Row::PersonalData) && admitted.caller.as_ref().is_some_and(|c| c.code_is_fresh(crate::accounts::unix_now()));
    let audit_view = sees(crate::access::rows::Row::Audit);
    let private = |text: String| if full_ip { text } else { crate::audit::redact_addresses(&text) };
    match (method.as_str(), path) {
        ("GET", "/logout") => {
            crate::admin::logout(&session);
            send(&mut stream, "303 See Other", html, "Location: /login\r\nSet-Cookie: maarse_session=; Max-Age=0; Path=/\r\n", b"")
        }
        ("GET", "/") | ("GET", "/index.html") => send(&mut stream, "200 OK", html, DASHBOARD_CSP, server_page().as_bytes()),
        // The wardriving contributors (the dashboard's Wardriving tab).
        ("GET", "/api/wardriving/contributors") => {
            let (status, content, body) = crate::wardriving::api::admin("GET", path, b"");
            send(&mut stream, status, content, "", private(String::from_utf8_lossy(&body).into_owned()).as_bytes())
        }
        ("POST", "/api/wardriving/contributor") => {
            if !crate::accounts::same_origin(&head, https) {
                return send(&mut stream, "403 Forbidden", jsn, "", b"{\"error\":\"Wrong origin.\"}");
            }
            let body = match request_body(&mut stream, &mut req, head_end, 4096, HTTP_TIMEOUT) {
                Ok(body) => body,
                Err(error) => return send(&mut stream, "400 Bad Request", jsn, "", serde_json::json!({"error": error}).to_string().as_bytes()),
            };
            let (status, content, answer) = crate::wardriving::api::admin("POST", path, body);
            if status.starts_with("200") {
                let request: serde_json::Value = serde_json::from_slice(body).unwrap_or_default();
                let op = format!("wardriving: {} {}", request["action"].as_str().unwrap_or("?"), request["id"].as_str().unwrap_or("?"));
                crate::debug::push("admin", serde_json::json!({"op": op, "ip": ip.to_string()}));
            }
            send(&mut stream, status, content, "", &answer)
        }
        // The read-only token for tools that only look (the MCP): status, make a new one (shown once), remove it.
        ("GET", "/api/readonly-token") => {
            let body = serde_json::json!({"exists": crate::admin::readonly_exists(data_dir)}).to_string();
            send(&mut stream, "200 OK", jsn, "", body.as_bytes())
        }
        ("POST", "/api/readonly-token") | ("POST", "/api/readonly-token/revoke") => {
            if !crate::accounts::same_origin(&head, https) {
                return send(&mut stream, "403 Forbidden", jsn, "", b"{\"error\":\"wrong origin\"}");
            }
            if path.ends_with("/revoke") {
                crate::admin::revoke_readonly_token(data_dir);
                crate::debug::push("admin", serde_json::json!({"op": "read-only token removed", "ip": ip.to_string()}));
                return send(&mut stream, "200 OK", jsn, "", b"{\"exists\":false}");
            }
            match crate::admin::create_readonly_token_by(data_dir, admitted.caller.as_ref().map_or("", |c| c.account.as_str())) {
                Ok(token) => {
                    crate::debug::push("admin", serde_json::json!({"op": "read-only token made", "ip": ip.to_string()}));
                    send(&mut stream, "200 OK", jsn, "", serde_json::json!({"exists": true, "token": token}).to_string().as_bytes())
                }
                Err(e) => send(&mut stream, "500 Internal Server Error", jsn, "", serde_json::json!({"error": e.to_string()}).to_string().as_bytes()),
            }
        }
        ("GET", "/icon.svg") => send(&mut stream, "200 OK", "image/svg+xml", "", ICON_SVG.as_bytes()),
        ("GET", "/api/debug/snapshot") => send(&mut stream, "200 OK", jsn, "", private(crate::debug::snapshot()).as_bytes()),
        ("GET", "/api/debug/log") => {
            let mut text = String::from_utf8_lossy(&crate::debug::journal_bytes()).into_owned();
            if !audit_view {
                text = text.lines().filter(|l| !l.contains("\"kind\":\"admin\"")).map(|l| format!("{l}\n")).collect();
            }
            send(&mut stream, "200 OK", "application/x-ndjson", "Content-Disposition: attachment; filename=\"maarse-traffic.jsonl\"\r\n", private(text).as_bytes())
        }
        ("GET", "/api/telemetry") => send(&mut stream, "200 OK", jsn, "", private(crate::debug::telemetry()).as_bytes()),
        ("GET", "/api/debug/events") => {
            let since = query.split('&').find_map(|kv| kv.strip_prefix("since=")).and_then(|v| v.parse().ok()).unwrap_or(0);
            send(&mut stream, "200 OK", jsn, "", private(crate::debug::events_json_for(since, audit_view)).as_bytes())
        }
        ("GET", "/api/service/log") => {
            let since = query.split('&').find_map(|kv| kv.strip_prefix("since=")).and_then(|v| v.parse().ok()).unwrap_or(0);
            send(&mut stream, "200 OK", jsn, "", private(crate::service::log_json(since)).as_bytes())
        }
        ("GET", "/api/service/status") => send(&mut stream, "200 OK", jsn, "", private(crate::service::status_json(data_dir)).as_bytes()),
        // Replaced by the Connections page of the dashboard.
        ("GET", "/meshcore-access") => send(&mut stream, "303 See Other", html, "Location: /\r\n", b""),
        ("GET", "/api/meshcore") => {
            let grants = match crate::meshcore_access::grants(data_dir) {
                Ok(grants) => grants,
                Err(_) => return reply(&mut stream, "500 Internal Server Error", jsn, "{\"error\":\"Could not read MeshCore grants.\"}"),
            };
            let places: serde_json::Map<String, serde_json::Value> = grants.iter().map(|person| (person.to_string(), crate::meshcore_gateway::person_gateway(data_dir, &person.to_string()).into())).collect();
            let body = serde_json::json!({"gateway": crate::meshcore_gateway::status(), "grants": grants, "personGateways": places});
            reply(&mut stream, "200 OK", "application/json; charset=utf-8", &body.to_string())
        }
        // A person's MeshCore key or export, uploaded by the operator.
        ("POST", "/api/meshcore/import") => {
            if !crate::accounts::same_origin(&head, https) {
                return reply(&mut stream, "403 Forbidden", jsn, "{\"error\":\"Wrong origin.\"}");
            }
            let body = match request_body(&mut stream, &mut req, head_end, 2 * crate::meshcore_import::MAX_BYTES, HTTP_TIMEOUT) {
                Ok(body) => body,
                Err(error) => return reply(&mut stream, "400 Bad Request", jsn, &serde_json::json!({"error": error}).to_string()),
            };
            let request: serde_json::Value = serde_json::from_slice(body).unwrap_or_default();
            let (Some(person), Some(data)) = (request["person"].as_str(), request["data"].as_str()) else {
                return reply(&mut stream, "400 Bad Request", jsn, "{\"error\":\"Send JSON with person and data.\"}");
            };
            match crate::meshcore_access::import_identity(data_dir, person, data) {
                Ok(answer) => {
                    if answer["imported"].is_object() {
                        crate::debug::push("admin", serde_json::json!({"op": "MeshCore identity imported", "person": person, "ip": ip.to_string()}));
                    }
                    reply(&mut stream, "200 OK", jsn, &answer.to_string())
                }
                Err(error) => reply(&mut stream, "400 Bad Request", jsn, &serde_json::json!({"error": error.to_string()}).to_string()),
            }
        }
        ("POST", "/api/meshcore/grant") => {
            if !crate::accounts::same_origin(&head, https) {
                return reply(&mut stream, "403 Forbidden", "application/json; charset=utf-8", "{\"error\":\"Wrong origin.\"}");
            }
            let body = match request_body(&mut stream, &mut req, head_end, 512, HTTP_TIMEOUT) {
                Ok(body) => body,
                Err(error) => return reply(&mut stream, "400 Bad Request", "application/json; charset=utf-8", &serde_json::json!({"error": error}).to_string()),
            };
            let Ok(request) = serde_json::from_slice::<serde_json::Value>(body) else {
                return reply(&mut stream, "400 Bad Request", "application/json; charset=utf-8", "{\"error\":\"Send JSON with person and allowed.\"}");
            };
            let (Some(person), Some(allowed)) = (request["person"].as_str(), request["allowed"].as_bool()) else {
                return reply(&mut stream, "400 Bad Request", "application/json; charset=utf-8", "{\"error\":\"Send JSON with person and allowed.\"}");
            };
            match crate::meshcore_access::set_grant(data_dir, person, allowed) {
                Ok(()) => {
                    let grants = crate::meshcore_access::grants(data_dir).unwrap_or_default();
                    reply(&mut stream, "200 OK", "application/json; charset=utf-8", &serde_json::json!({"grants": grants}).to_string())
                }
                Err(err) if err.kind() == std::io::ErrorKind::InvalidInput => {
                    reply(&mut stream, "400 Bad Request", "application/json; charset=utf-8", &serde_json::json!({"error": err.to_string()}).to_string())
                }
                Err(_) => reply(&mut stream, "500 Internal Server Error", jsn, "{\"error\":\"Could not save MeshCore grants.\"}"),
            }
        }
        ("GET", "/api/settings") => send(&mut stream, "200 OK", jsn, "", crate::settings::status_json(data_dir).as_bytes()),
        // Is this node sharing pages? Only a repeater, relay or anchor does (a client does not); --no-pages switches it off.
        ("GET", "/api/pages/status") => {
            let state = crate::node::pages_state();
            let name = ["unknown", "sharing", "needs_role", "off"][state.min(3) as usize];
            let body = serde_json::json!({"state": name, "index": crate::pagefiles::read(data_dir, "index.mu").is_ok()});
            send(&mut stream, "200 OK", jsn, "", body.to_string().as_bytes())
        }
        // The page server's files (the dashboard's Pages tab).
        ("GET", "/api/pages/files") => send(&mut stream, "200 OK", jsn, "", crate::pagefiles::list(data_dir).to_string().as_bytes()),
        ("GET", "/api/pages/file") => {
            let rel = url_decode(query.split('&').find_map(|kv| kv.strip_prefix("path=")).unwrap_or(""));
            match crate::pagefiles::read(data_dir, &rel) {
                Ok(d) => send(&mut stream, "200 OK", "application/octet-stream", "", &d),
                Err(e) => send(&mut stream, "404 Not Found", "text/plain; charset=utf-8", "", e.as_bytes()),
            }
        }
        ("PUT", "/api/pages/file") | ("DELETE", "/api/pages/file") | ("POST", "/api/pages/mkdir") => {
            if !crate::accounts::same_origin(&head, https) {
                return send(&mut stream, "403 Forbidden", "text/plain; charset=utf-8", "", b"wrong origin");
            }
            let rel = url_decode(query.split('&').find_map(|kv| kv.strip_prefix("path=")).unwrap_or(""));
            let result = match method.as_str() {
                "PUT" => {
                    let body = match request_body(&mut stream, &mut req, head_end, crate::pagefiles::MAX_FILE, Duration::from_secs(30)) {
                        Ok(body) => body,
                        Err(error) if error == BODY_TOO_LARGE => return refuse_large_body(&mut stream, &req, head_end, crate::pagefiles::MAX_FILE),
                        Err(error) => return reply(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", error),
                    };
                    crate::pagefiles::write(data_dir, &rel, body)
                }
                "DELETE" => crate::pagefiles::delete(data_dir, &rel),
                _ => crate::pagefiles::mkdir(data_dir, &rel),
            };
            match result {
                Ok(()) => {
                    crate::debug::push("admin", serde_json::json!({"op": format!("pages: {method} {rel}"), "ip": ip.to_string()}));
                    send(&mut stream, "200 OK", "text/plain; charset=utf-8", "", b"ok")
                }
                Err(e) => send(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", "", e.as_bytes()),
            }
        }
        // Force a fresh announce on every link (the dashboard's Backbone tab), e.g. after a change or to test reach.
        ("POST", "/api/announce") => {
            if !crate::accounts::same_origin(&head, https) {
                return send(&mut stream, "403 Forbidden", "text/plain; charset=utf-8", "", b"wrong origin");
            }
            let _ = node_tx.send(In::AnnounceNow);
            crate::debug::push("admin", serde_json::json!({"op": "announce now", "ip": ip.to_string()}));
            send(&mut stream, "200 OK", "text/plain; charset=utf-8", "", b"Announce sent on every link")
        }
        ("POST", "/api/forget-node") => {
            if !crate::accounts::same_origin(&head, https) {
                return send(&mut stream, "403 Forbidden", "text/plain; charset=utf-8", "", b"wrong origin");
            }
            let body = match request_body(&mut stream, &mut req, head_end, 4096, HTTP_TIMEOUT) {
                Ok(body) => body,
                Err(error) => return reply(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", error),
            };
            let v: serde_json::Value = serde_json::from_slice(body).unwrap_or_default();
            let addr = v["addr"].as_str().unwrap_or("");
            if addr.len() != 32 || !addr.bytes().all(|b| b.is_ascii_hexdigit()) {
                return send(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", "", b"not a node address");
            }
            let _ = node_tx.send(In::ForgetNode(addr.to_ascii_lowercase()));
            crate::debug::push("admin", serde_json::json!({"op": format!("node removed: {addr}"), "ip": ip.to_string()}));
            send(&mut stream, "200 OK", "text/plain; charset=utf-8", "", b"Removed")
        }
        // The gate has checked the "erase" row, the fresh 2FA code, the origin and that the audit log can be written.
        ("POST", "/api/post-office/erase") => {
            let Some(caller) = admitted.caller.as_ref() else {
                return send(&mut stream, "403 Forbidden", jsn, "", b"{\"error\":\"Not allowed.\"}");
            };
            let (reply, answer) = std::sync::mpsc::channel();
            let _ = node_tx.send(In::EraseWaitingMail { reply });
            let result = answer.recv_timeout(Duration::from_secs(10)).unwrap_or_else(|_| {
                Err("The server did not answer in time. Look at the waiting mail before you try again.".into())
            });
            let (outcome, before, note) = match &result {
                Ok(e) => ("ok", serde_json::json!({"people": e.people, "letters": e.letters, "bytes": e.bytes}), String::new()),
                Err(error) => ("failed", serde_json::Value::Null, error.clone()),
            };
            crate::audit::record(data_dir, crate::audit::Entry {
                actor: caller.login.clone(),
                via: "session".into(),
                ip: caller.ip.clone(),
                action: "post_office.erase".into(),
                row: Some("erase".into()),
                target: "waiting mail".into(),
                before: before.clone(),
                outcome: outcome.into(),
                note,
                ..Default::default()
            });
            match result {
                Ok(_) => send(&mut stream, "200 OK", jsn, "Cache-Control: no-store\r\n", before.to_string().as_bytes()),
                Err(error) => send(&mut stream, "500 Internal Server Error", jsn, "", serde_json::json!({"error": error}).to_string().as_bytes()),
            }
        }
        // The same gate as erasing the waiting mail: "erase" row, fresh 2FA code, origin, a writable audit log.
        ("POST", "/api/trail/clear") => {
            let Some(caller) = admitted.caller.as_ref() else {
                return send(&mut stream, "403 Forbidden", jsn, "", b"{\"error\":\"Not allowed.\"}");
            };
            let result = crate::trail::clear_global();
            let (outcome, before, note) = match &result {
                Ok(c) => ("ok", serde_json::json!({"days": c.days, "events": c.events, "bytes": c.bytes}), String::new()),
                Err(error) => ("failed", serde_json::Value::Null, error.clone()),
            };
            crate::audit::record(data_dir, crate::audit::Entry {
                actor: caller.login.clone(),
                via: "session".into(),
                ip: caller.ip.clone(),
                action: "trail.clear".into(),
                row: Some("erase".into()),
                target: "trail".into(),
                before: before.clone(),
                outcome: outcome.into(),
                note,
                ..Default::default()
            });
            match result {
                Ok(_) => send(&mut stream, "200 OK", jsn, "Cache-Control: no-store\r\n", before.to_string().as_bytes()),
                Err(error) => send(&mut stream, "500 Internal Server Error", jsn, "", serde_json::json!({"error": error}).to_string().as_bytes()),
            }
        }
        ("GET", "/api/guard") => {
            let devices: serde_json::Value = serde_json::from_str(&crate::links::devices_json()).unwrap_or_default();
            let mut body = serde_json::json!({"guard": crate::guard::json(), "links": devices["devices"]});
            if !full_ip {
                let refs: Vec<String> = body["guard"]["blocked"].as_array().into_iter().flatten().filter_map(|v| v.as_str()).map(crate::guard::entry_ref).collect();
                body["guard"]["blockedRefs"] = serde_json::json!(refs);
            }
            send(&mut stream, "200 OK", jsn, "", private(body.to_string()).as_bytes())
        }
        ("POST", "/api/guard") => {
            if !crate::accounts::same_origin(&head, https) {
                return send(&mut stream, "403 Forbidden", "text/plain; charset=utf-8", "", b"wrong origin");
            }
            let body = match request_body(&mut stream, &mut req, head_end, 4096, HTTP_TIMEOUT) {
                Ok(body) => body,
                Err(error) => return reply(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", error),
            };
            let v: serde_json::Value = serde_json::from_slice(body).unwrap_or_default();
            let target = v["target"].as_str().unwrap_or("").trim().to_string();
            let result: Result<String, String> = match v["op"].as_str().unwrap_or("") {
                "block" => crate::guard::block(&target).map(|_| format!("{target} blocked")),
                "unblock" => Ok(if crate::guard::unblock(&target) { format!("{target} unblocked") } else { format!("{target} was not blocked") }),
                op @ ("disconnect" | "disconnect_block") => match v["id"].as_u64().and_then(|i| crate::links::disconnect(i as u32).map(|ip| (i, ip))) {
                    Some((i, ip)) if op == "disconnect_block" => crate::guard::block(&ip.to_string()).map(|_| format!("link {i} closed and {ip} blocked")),
                    Some((i, ip)) => Ok(format!("link {i} to {ip} closed")),
                    None => Err("no such TCP link (or it cannot be closed)".into()),
                },
                _ => Err("unknown operation".into()),
            };
            match result {
                Ok(m) => {
                    crate::debug::push("admin", serde_json::json!({"op": m, "ip": ip.to_string()}));
                    // The answer to "close this link" names an address the caller did not type.
                    let m = if v["id"].is_u64() { private(m) } else { m };
                    send(&mut stream, "200 OK", "text/plain; charset=utf-8", "", m.as_bytes())
                }
                Err(e) => send(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", "", e.as_bytes()),
            }
        }
        ("POST", "/api/settings") => {
            // Same-origin only (the session cookie is SameSite=Strict too).
            if !crate::accounts::same_origin(&head, https) {
                return send(&mut stream, "403 Forbidden", "text/plain; charset=utf-8", "", b"wrong origin");
            }
            let body = match request_body(&mut stream, &mut req, head_end, 64 * 1024, HTTP_TIMEOUT) {
                Ok(body) => body,
                Err(error) => return reply(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", error),
            };
            let text = String::from_utf8_lossy(body);
            match crate::settings::save(data_dir, &text) {
                Ok(()) => {
                    crate::debug::push("admin", serde_json::json!({"op": "settings saved, restarting", "ip": ip.to_string()}));
                    send(&mut stream, "200 OK", "text/plain; charset=utf-8", "", b"Saved. Restarting ...");
                    drop(stream);
                    thread::sleep(Duration::from_millis(400));
                    crate::settings::restart();
                }
                Err(e) => send(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", "", e.as_bytes()),
            }
        }
        ("GET", "/api/meshcore/gateway") => {
            send(&mut stream, "200 OK", jsn, "", crate::meshcore_gateway::config_json(data_dir).to_string().as_bytes())
        }
        ("POST", "/api/meshcore/gateway/pairing") => {
            if !crate::accounts::same_origin(&head, https) {
                return send(&mut stream, "403 Forbidden", jsn, "", b"{\"error\":\"Wrong origin.\"}");
            }
            let gateway = optional_gateway_id(&mut stream, &mut req, head_end);
            match crate::meshcore_gateway::create_pairing(data_dir, &gateway) {
                Ok((code, expires)) => {
                    crate::debug::push("admin", serde_json::json!({"op": "gateway pairing code created", "ip": ip.to_string()}));
                    send(&mut stream, "200 OK", jsn, "", serde_json::json!({"code": code, "expires": expires}).to_string().as_bytes())
                }
                Err(error) => send(&mut stream, "400 Bad Request", jsn, "", serde_json::json!({"error": error}).to_string().as_bytes()),
            }
        }
        ("POST", "/api/meshcore/gateway/token") => {
            if !crate::accounts::same_origin(&head, https) {
                return send(&mut stream, "403 Forbidden", jsn, "", b"{\"error\":\"Wrong origin.\"}");
            }
            let gateway = optional_gateway_id(&mut stream, &mut req, head_end);
            match crate::meshcore_gateway::create_token_for(data_dir, &gateway) {
                Ok(token) => send(&mut stream, "200 OK", jsn, "", serde_json::json!({"token": token}).to_string().as_bytes()),
                Err(error) => send(&mut stream, "500 Internal Server Error", jsn, "", serde_json::json!({"error": error}).to_string().as_bytes()),
            }
        }
        // A firmware file for a hybrid gateway: a raw body (manifest or image), up to 4 MB.
        ("POST", path) if crate::gateway_manage::upload_route(path).is_some() => {
            if !crate::accounts::same_origin(&head, https) {
                return send(&mut stream, "403 Forbidden", jsn, "", b"{\"error\":\"Wrong origin.\"}");
            }
            let id = crate::gateway_manage::upload_route(path).unwrap_or("g1").to_string();
            let bytes = match request_body(&mut stream, &mut req, head_end, crate::gateway_firmware::MAX_UPLOAD + 1024, HTTP_TIMEOUT) {
                Ok(bytes) => bytes.to_vec(),
                Err(error) if error == BODY_TOO_LARGE => return send(&mut stream, "413 Payload Too Large", jsn, "", b"{\"error\":\"The file is too large.\",\"code\":\"too_large\"}"),
                Err(error) => return send(&mut stream, "400 Bad Request", jsn, "", serde_json::json!({"error": error}).to_string().as_bytes()),
            };
            let ip_text = ip.to_string();
            let (status, answer) = crate::gateway_firmware::upload(data_dir, &id, query, &bytes, &crate::gateway_manage::Caller { ip: &ip_text });
            send(&mut stream, status_line(status), jsn, "Cache-Control: no-store\r\n", answer.to_string().as_bytes())
        }
        // Search of the traffic trail: who delivered traffic for an address, from which link, how often (trail.rs).
        // Admin login only (a read-only token does not reach this route); never cached.
        ("GET", "/api/trail/search") => {
            if !crate::accounts::same_origin(&head, https) {
                return send(&mut stream, "403 Forbidden", jsn, "", b"{\"error\":\"Wrong origin.\"}");
            }
            match crate::trail::handle_search(data_dir, query, &crate::debug::snapshot()) {
                Ok(answer) => send(&mut stream, "200 OK", jsn, "Cache-Control: no-store\r\n", answer.to_string().as_bytes()),
                Err(error) => send(&mut stream, "400 Bad Request", jsn, "", serde_json::json!({"error": error}).to_string().as_bytes()),
            }
        }
        // The trail for a program with its own trail permission (the MCP tools); IP addresses always shortened.
        ("GET", "/api/trail/agent/search") | ("GET", "/api/trail/agent/summary") => {
            // One search at a time and a limited number a minute per token: a search reads the whole trail.
            let token = admitted.caller.as_ref().map_or("", |c| c.account.as_str());
            let _turn = match crate::trail::token_turn(token, crate::trail::now_ms()) {
                Ok(turn) => turn,
                Err(error) => return send(&mut stream, "429 Too Many Requests", jsn, "Retry-After: 5\r\n", serde_json::json!({"error": error}).to_string().as_bytes()),
            };
            match crate::trail::handle_agent(data_dir, path.ends_with("/summary"), query, &crate::debug::snapshot()) {
                Ok(answer) => send(&mut stream, "200 OK", jsn, "Cache-Control: no-store\r\n", answer.to_string().as_bytes()),
                Err(error) => send(&mut stream, "400 Bad Request", jsn, "", serde_json::json!({"error": crate::trail::shorten_all_ips(&error)}).to_string().as_bytes()),
            }
        }
        // Managing a hybrid gateway: its settings, status, command terminal and audit log (gateway_manage.rs).
        (_, path) if crate::gateway_manage::is_route(path) => {
            let mut body = serde_json::Value::Null;
            if crate::gateway_manage::changes(&method) {
                if !crate::accounts::same_origin(&head, https) {
                    return send(&mut stream, "403 Forbidden", jsn, "", b"{\"error\":\"Wrong origin.\"}");
                }
                match request_body(&mut stream, &mut req, head_end, 8 * 1024, HTTP_TIMEOUT) {
                    Ok(bytes) => body = serde_json::from_slice(bytes).unwrap_or(serde_json::Value::Null),
                    Err(error) if error == BODY_TOO_LARGE => return send(&mut stream, "413 Payload Too Large", jsn, "", b"{\"error\":\"The request is too large.\"}"),
                    Err(_) => {}
                }
            } else if method != "GET" {
                return send(&mut stream, "405 Method Not Allowed", jsn, "", b"{\"error\":\"Not allowed.\"}");
            }
            let ip_text = ip.to_string();
            let (status, answer) = crate::gateway_manage::handle(data_dir, &method, path, query, &body, &crate::gateway_manage::Caller { ip: &ip_text });
            let line = status_line(status);
            let answer = if path.ends_with("/audit") { private(answer.to_string()) } else { answer.to_string() };
            send(&mut stream, line, jsn, "Cache-Control: no-store\r\n", answer.as_bytes())
        }
        // Gateways, their radio settings and restart command, and which gateway a person uses; the radio workers apply them.
        ("POST", path) if crate::meshcore_gateway::is_admin_path(path) => {
            if !crate::accounts::same_origin(&head, https) {
                return send(&mut stream, "403 Forbidden", jsn, "", b"{\"error\":\"Wrong origin.\"}");
            }
            let body = match request_body(&mut stream, &mut req, head_end, 4 * 1024, HTTP_TIMEOUT) {
                Ok(body) => body,
                Err(error) => return send(&mut stream, "400 Bad Request", jsn, "", serde_json::json!({"error": error}).to_string().as_bytes()),
            };
            let Ok(update) = serde_json::from_slice::<serde_json::Value>(body) else {
                return send(&mut stream, "400 Bad Request", jsn, "", b"{\"error\":\"Send the request as JSON.\"}");
            };
            match crate::meshcore_gateway::admin_post(data_dir, path, &update) {
                Ok(answer) => {
                    crate::debug::push("admin", serde_json::json!({"op": format!("gateway request {path}"), "ip": ip.to_string()}));
                    send(&mut stream, "200 OK", jsn, "", answer.to_string().as_bytes())
                }
                Err(error) => send(&mut stream, "400 Bad Request", jsn, "", serde_json::json!({"error": error}).to_string().as_bytes()),
            }
        }
        ("POST", "/api/meshcore/gateway") => {
            if !crate::accounts::same_origin(&head, https) {
                return send(&mut stream, "403 Forbidden", jsn, "", b"{\"error\":\"Wrong origin.\"}");
            }
            let body = match request_body(&mut stream, &mut req, head_end, 64 * 1024, HTTP_TIMEOUT) {
                Ok(body) => body,
                Err(error) => return send(&mut stream, "400 Bad Request", jsn, "", serde_json::json!({"error": error}).to_string().as_bytes()),
            };
            let Ok(update) = serde_json::from_slice::<serde_json::Value>(body) else {
                return send(&mut stream, "400 Bad Request", jsn, "", b"{\"error\":\"Send the gateway settings as JSON.\"}");
            };
            match crate::meshcore_gateway::save_config(data_dir, &update) {
                Ok(()) => {
                    crate::debug::push("admin", serde_json::json!({"op": "gateway settings saved, restarting", "ip": ip.to_string()}));
                    send(&mut stream, "200 OK", "text/plain; charset=utf-8", "", b"Saved. Restarting ...");
                    drop(stream);
                    thread::sleep(Duration::from_millis(400));
                    crate::settings::restart();
                }
                Err(error) => send(&mut stream, "400 Bad Request", jsn, "", serde_json::json!({"error": error}).to_string().as_bytes()),
            }
        }
        // Access: the matrix, people, API tokens and the audit log (access.rs). The gate has checked the row.
        (_, p) if crate::access::is_api_path(p) => {
            let body: Vec<u8> = if method == "POST" {
                match request_body(&mut stream, &mut req, head_end, 16 * 1024, HTTP_TIMEOUT) {
                    Ok(body) => body.to_vec(),
                    Err(error) => return send(&mut stream, "400 Bad Request", jsn, "", serde_json::json!({"error": error}).to_string().as_bytes()),
                }
            } else {
                Vec::new()
            };
            let Some(caller) = admitted.caller.as_ref() else {
                return send(&mut stream, "403 Forbidden", jsn, "", b"{\"error\":\"Not allowed.\"}");
            };
            // A password for another person travels like the sign-in password: not over plain HTTP from another computer.
            if matches!(p, "/api/access/people/create" | "/api/access/people/password") && !crate::accounts::password_ok_on(tls, peer, &head, crate::accounts::https_front()) {
                return send(&mut stream, "403 Forbidden", jsn, "", b"{\"error\":\"Passwords are not accepted over plain HTTP from another computer. Use HTTPS, or open the dashboard on the server itself.\",\"code\":\"https_required\"}");
            }
            let (status, answer) = crate::access::api(data_dir, &method, p, query, &body, caller);
            send(&mut stream, status_line(status), jsn, "Cache-Control: no-store\r\n", answer.to_string().as_bytes())
        }
        // Hubs that see this backbone: pairing code, ceilings, revoking (hubs/api.rs). The gate has checked the row.
        (_, p) if crate::hubs::api::is_api_path(p) => {
            let body: Vec<u8> = if method == "POST" {
                match request_body(&mut stream, &mut req, head_end, 16 * 1024, HTTP_TIMEOUT) {
                    Ok(body) => body.to_vec(),
                    Err(error) => return send(&mut stream, "400 Bad Request", jsn, "", serde_json::json!({"error": error}).to_string().as_bytes()),
                }
            } else {
                Vec::new()
            };
            let Some(caller) = admitted.caller.as_ref() else {
                return send(&mut stream, "403 Forbidden", jsn, "", b"{\"error\":\"Not allowed.\"}");
            };
            let (status, answer) = crate::hubs::api::api(data_dir, &method, p, &body, caller);
            send(&mut stream, status_line(status), jsn, "Cache-Control: no-store\r\n", answer.to_string().as_bytes())
        }
        // Backbones this one shows as a hub (hub/api.rs). The gate has checked the row.
        (_, p) if crate::hub::api::is_api_path(p) => {
            let body: Vec<u8> = if method == "POST" {
                match request_body(&mut stream, &mut req, head_end, if p == "/api/connected/command" { 128 * 1024 } else { 16 * 1024 }, HTTP_TIMEOUT) {
                    Ok(body) => body.to_vec(),
                    Err(error) => return send(&mut stream, "400 Bad Request", jsn, "", serde_json::json!({"error": error}).to_string().as_bytes()),
                }
            } else {
                Vec::new()
            };
            let Some(caller) = admitted.caller.as_ref() else {
                return send(&mut stream, "403 Forbidden", jsn, "", b"{\"error\":\"Not allowed.\"}");
            };
            let (status, answer) = crate::hub::api::api(&method, p, query, &body, caller);
            send(&mut stream, status_line(status), jsn, "Cache-Control: no-store\r\n", answer.to_string().as_bytes())
        }
        (_, p) if p.starts_with("/api/firmware") => {
            let body: Vec<u8> = if method == "POST" {
                match request_body(&mut stream, &mut req, head_end, 3 * 1024 * 1024 + 1024, HTTP_TIMEOUT) {
                    Ok(body) => body.to_vec(),
                    Err(error) => return send(&mut stream, "400 Bad Request", jsn, "", serde_json::json!({"error": error}).to_string().as_bytes()),
                }
            } else {
                Vec::new()
            };
            match crate::fwupdate::api(&method, p, query, &body) {
                Some((status, json)) => send(&mut stream, status, jsn, "", json.as_bytes()),
                None => send(&mut stream, "404 Not Found", "text/plain; charset=utf-8", "", b"Not found"),
            }
        }
        _ => send(&mut stream, "404 Not Found", "text/plain; charset=utf-8", "", b"Not found"),
    }
}

// ---------- settings (/api/…) ----------

/// The first value of a request header, matched without case.
fn header<'a>(head: &'a str, name: &str) -> Option<&'a str> {
    head.split("\r\n").skip(1).find_map(|l| {
        let (k, v) = l.split_once(':')?;
        k.trim().eq_ignore_ascii_case(name).then(|| v.trim())
    })
}

/// Every value of a header that may occur more than once, in order, joined with commas.
fn header_list(head: &str, name: &str) -> Option<String> {
    let values: Vec<&str> = head
        .split("\r\n")
        .skip(1)
        .filter_map(|l| {
            let (k, v) = l.split_once(':')?;
            k.trim().eq_ignore_ascii_case(name).then(|| v.trim())
        })
        .collect();
    (!values.is_empty()).then(|| values.join(","))
}

/// Sends a text response with the open CORS headers of the client API.
fn reply(stream: &mut impl Write, status: &str, ctype: &str, body: &str) {
    send(stream, status, ctype,
        "Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Headers: Authorization, Content-Type\r\nAccess-Control-Allow-Methods: GET, POST, OPTIONS\r\n",
        body.as_bytes());
}

/// The client web server's `/api/` routes; all but the preflight and pairing enrolment need the access key, a
/// paired device's key or a request from this computer.
#[allow(clippy::too_many_arguments)]
fn api(mut stream: TcpStream, method: &str, path: &str, query: &str, head: &str, mut req: Vec<u8>, token: &str, data_dir: &Path) {
    let head_end = head.len();
    let provided = bearer(header(head, "authorization")).or_else(|| legacy_token(query));
    let ok = allowed(provided, header(head, "host"), header(head, "origin"), local_ip(&stream), stream.peer_addr().ok().map(|a| a.ip()), token);
    if method == "OPTIONS" {
        return reply(&mut stream, "204 No Content", "text/plain", "");
    }
    // A new device has no key yet: it proves itself with the pairing code (clients.rs).
    if method == "POST" && path == "/api/clients/enroll" {
        let body = match request_body(&mut stream, &mut req, head_end, 1024, HTTP_TIMEOUT) {
            Ok(body) => body,
            Err(error) => return reply(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", error),
        };
        let v: serde_json::Value = serde_json::from_slice(body).unwrap_or(serde_json::Value::Null);
        let code = v.get("code").and_then(|c| c.as_str()).unwrap_or("");
        let name = v.get("name").and_then(|c| c.as_str()).unwrap_or("");
        return match crate::clients::enroll(code, name) {
            Ok((id, key)) => reply(&mut stream, "200 OK", "application/json; charset=utf-8", &format!("{{\"id\":\"{id}\",\"key\":\"{key}\"}}")),
            Err(crate::clients::EnrollError::BadCode) => reply(&mut stream, "403 Forbidden", "text/plain; charset=utf-8", "The code is wrong or has run out"),
            Err(crate::clients::EnrollError::Full) => reply(&mut stream, "409 Conflict", "text/plain; charset=utf-8", "This computer already has as many devices as it allows"),
        };
    }
    if !ok {
        return reply(&mut stream, "403 Forbidden", "text/plain; charset=utf-8", "Access key missing or wrong");
    }
    let restart_soon = |mut stream: TcpStream| {
        reply(&mut stream, "200 OK", "text/plain; charset=utf-8", "ok");
        drop(stream);
        thread::sleep(Duration::from_millis(300));
        crate::settings::restart();
    };
    match (method, path) {
        ("GET", "/api/settings") => {
            let body = crate::settings::status_json(data_dir);
            reply(&mut stream, "200 OK", "application/json; charset=utf-8", &body)
        }
        ("POST", "/api/settings") => {
            let body = match request_body(&mut stream, &mut req, head_end, 64 * 1024, HTTP_TIMEOUT) {
                Ok(body) => body,
                Err(error) => return reply(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", error),
            };
            let text = String::from_utf8_lossy(body);
            match crate::settings::save(data_dir, &text) {
                Ok(()) => restart_soon(stream),
                Err(e) => reply(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", &e),
            }
        }
        ("POST", "/api/restart") => restart_soon(stream),
        ("GET", "/api/share/app") => {
            let port = stream.local_addr().map_or(0, |a| a.port());
            reply(&mut stream, "200 OK", "application/json; charset=utf-8", &crate::shareapp::status_json(data_dir, port))
        }
        ("POST", "/api/share/app") => {
            let body = match request_body(&mut stream, &mut req, head_end, 1024, HTTP_TIMEOUT) {
                Ok(body) => body,
                Err(error) => return reply(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", error),
            };
            let on = serde_json::from_slice::<serde_json::Value>(body).ok().and_then(|v| v.get("on").and_then(|o| o.as_bool())).unwrap_or(false);
            match crate::shareapp::set(data_dir, on) {
                Ok(()) => {
                    let port = stream.local_addr().map_or(0, |a| a.port());
                    reply(&mut stream, "200 OK", "application/json; charset=utf-8", &crate::shareapp::status_json(data_dir, port))
                }
                Err(e) => reply(&mut stream, "409 Conflict", "text/plain; charset=utf-8", &e),
            }
        }
        ("GET", "/api/service/status") => {
            let body = crate::service::status_json(data_dir);
            reply(&mut stream, "200 OK", "application/json; charset=utf-8", &body)
        }
        ("GET", "/api/service/log") => {
            let since = query
                .split('&')
                .find_map(|kv| kv.strip_prefix("since="))
                .and_then(|v| v.parse().ok())
                .unwrap_or(0);
            let body = crate::service::log_json(since);
            reply(&mut stream, "200 OK", "application/json; charset=utf-8", &body)
        }
        ("POST", "/api/service/restart") => restart_soon(stream),
        ("POST", "/api/service/stop") => {
            reply(&mut stream, "200 OK", "text/plain; charset=utf-8", "ok");
            drop(stream);
            thread::sleep(Duration::from_millis(300));
            crate::service::stop();
        }
        ("POST", "/api/service/update") if crate::settings::launcher() => {
            reply(&mut stream, "200 OK", "text/plain; charset=utf-8", "ok");
            drop(stream);
            thread::sleep(Duration::from_millis(300));
            crate::service::update();
        }
        // Linked devices: the master's encrypted backup (node/person.rs), and
        // a backup to restore from (the code goes over the WebSocket).
        ("GET", "/api/account-backup") => match std::fs::read(data_dir.join(crate::node::BACKUP_FILE)) {
            Ok(b) => send(&mut stream, "200 OK", "application/octet-stream", "Content-Disposition: attachment; filename=\"maarse-account.maarse\"\r\n", &b),
            Err(_) => reply(&mut stream, "404 Not Found", "text/plain; charset=utf-8", "No backup has been made"),
        },
        ("POST", "/api/account-restore") => {
            let body = match request_body(&mut stream, &mut req, head_end, 4096, HTTP_TIMEOUT) {
                Ok(body) => body,
                Err(error) => return reply(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", error),
            };
            match std::fs::write(data_dir.join(crate::node::RESTORE_FILE), body) {
                Ok(()) => reply(&mut stream, "200 OK", "text/plain; charset=utf-8", "ok"),
                Err(e) => reply(&mut stream, "500 Internal Server Error", "text/plain; charset=utf-8", &e.to_string()),
            }
        }
        // The Traffic view (debug.rs): events since a number, the tables, and the whole journal to save.
        ("GET", "/api/debug/events") => {
            let since = query.split('&').find_map(|kv| kv.strip_prefix("since=")).and_then(|v| v.parse().ok()).unwrap_or(0);
            reply(&mut stream, "200 OK", "application/json; charset=utf-8", &crate::debug::events_json(since))
        }
        ("GET", "/api/debug/snapshot") => reply(&mut stream, "200 OK", "application/json; charset=utf-8", &crate::debug::snapshot()),
        ("GET", "/api/debug/log") => send(
            &mut stream,
            "200 OK",
            "application/x-ndjson",
            "Content-Disposition: attachment; filename=\"maarse-traffic.jsonl\"\r\n",
            &crate::debug::journal_bytes(),
        ),
        // Approved devices (clients.rs): the list, a pairing code for a new one, removing one.
        ("GET", "/api/clients") => reply(&mut stream, "200 OK", "application/json; charset=utf-8", &crate::clients::list_json()),
        // The MeshCore gateway of this host (Settings > MeshCore gateway): a Wi-Fi radio that reaches MeshCore for us.
        ("GET", "/api/meshcore/gateway") => reply(&mut stream, "200 OK", "application/json; charset=utf-8", &crate::meshcore_gateway::config_json(data_dir).to_string()),
        ("GET", "/api/meshcore/gateway/status") => reply(&mut stream, "200 OK", "application/json; charset=utf-8", &crate::meshcore_gateway::status().to_string()),
        ("POST", "/api/meshcore/gateway/pairing") => match crate::meshcore_gateway::create_pairing(data_dir, &optional_gateway_id(&mut stream, &mut req, head_end)) {
            Ok((code, expires)) => reply(&mut stream, "200 OK", "application/json; charset=utf-8", &serde_json::json!({"code": code, "expires": expires}).to_string()),
            Err(error) => reply(&mut stream, "400 Bad Request", "application/json; charset=utf-8", &serde_json::json!({"error": error}).to_string()),
        },
        ("POST", "/api/meshcore/gateway/token") => match crate::meshcore_gateway::create_token_for(data_dir, &optional_gateway_id(&mut stream, &mut req, head_end)) {
            Ok(token) => reply(&mut stream, "200 OK", "application/json; charset=utf-8", &serde_json::json!({"token": token}).to_string()),
            Err(error) => reply(&mut stream, "500 Internal Server Error", "application/json; charset=utf-8", &serde_json::json!({"error": error}).to_string()),
        },
        ("POST", path) if crate::meshcore_gateway::is_admin_path(path) => {
            let body = match request_body(&mut stream, &mut req, head_end, 4 * 1024, HTTP_TIMEOUT) {
                Ok(body) => body,
                Err(error) => return reply(&mut stream, "400 Bad Request", "application/json; charset=utf-8", &serde_json::json!({"error": error}).to_string()),
            };
            let Ok(update) = serde_json::from_slice::<serde_json::Value>(body) else {
                return reply(&mut stream, "400 Bad Request", "application/json; charset=utf-8", "{\"error\":\"Send the request as JSON.\"}");
            };
            match crate::meshcore_gateway::admin_post(data_dir, path, &update) {
                Ok(answer) => reply(&mut stream, "200 OK", "application/json; charset=utf-8", &answer.to_string()),
                Err(error) => reply(&mut stream, "400 Bad Request", "application/json; charset=utf-8", &serde_json::json!({"error": error}).to_string()),
            }
        }
        ("POST", "/api/meshcore/gateway") => {
            let body = match request_body(&mut stream, &mut req, head_end, 64 * 1024, HTTP_TIMEOUT) {
                Ok(body) => body,
                Err(error) => return reply(&mut stream, "400 Bad Request", "application/json; charset=utf-8", &serde_json::json!({"error": error}).to_string()),
            };
            let Ok(update) = serde_json::from_slice::<serde_json::Value>(body) else {
                return reply(&mut stream, "400 Bad Request", "application/json; charset=utf-8", "{\"error\":\"Send the gateway settings as JSON.\"}");
            };
            match crate::meshcore_gateway::save_config(data_dir, &update) {
                Ok(()) => {
                    reply(&mut stream, "200 OK", "text/plain; charset=utf-8", "Saved. Restarting ...");
                    thread::sleep(Duration::from_millis(400));
                    crate::settings::restart();
                }
                Err(error) => reply(&mut stream, "400 Bad Request", "application/json; charset=utf-8", &serde_json::json!({"error": error}).to_string()),
            }
        }
        // APRS stations heard (the map layer). Read only; the gateway sends nothing because of it.
        ("GET", "/api/aprs/stations") => reply(&mut stream, "200 OK", "application/json; charset=utf-8", &crate::aprs::stations_json()),
        // This host's page files (Settings > Share pages). A client-role node does not share them: see /api/pages/status.
        ("GET", "/api/pages/status") => {
            let name = ["unknown", "sharing", "needs_role", "off"][crate::node::pages_state().min(3) as usize];
            let body = serde_json::json!({"state": name, "index": crate::pagefiles::read(data_dir, "index.mu").is_ok()});
            reply(&mut stream, "200 OK", "application/json; charset=utf-8", &body.to_string())
        }
        ("GET", "/api/pages/files") => reply(&mut stream, "200 OK", "application/json; charset=utf-8", &crate::pagefiles::list(data_dir).to_string()),
        ("GET", "/api/pages/file") => {
            let rel = url_decode(query.split('&').find_map(|kv| kv.strip_prefix("path=")).unwrap_or(""));
            match crate::pagefiles::read(data_dir, &rel) {
                Ok(d) => send(&mut stream, "200 OK", "application/octet-stream", "", &d),
                Err(e) => reply(&mut stream, "404 Not Found", "text/plain; charset=utf-8", e),
            }
        }
        // A file received from a contact (kept in <data>/files), for the history: the clients ask for it by
        // conversation and file name, because the history keeps only the name.
        ("GET", "/api/files/received") => {
            let get = |key: &str| url_decode(query.split('&').find_map(|kv| kv.strip_prefix(key).and_then(|v| v.strip_prefix('='))).unwrap_or(""));
            let (conv, name, mime) = (get("conv"), get("name"), get("mime"));
            if conv.len() < 8 || !conv.is_char_boundary(8) || !conv[..8].chars().all(|c| c.is_ascii_hexdigit()) {
                return reply(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", "Which conversation?");
            }
            let stored = format!("{}-{}", conv[..8].to_ascii_lowercase(), crate::node::safe_name(name.as_bytes()));
            match std::fs::read(data_dir.join("files").join(stored)) {
                Ok(d) => {
                    // Only types a screen shows without running anything are shown; the rest is a download.
                    let shown = matches!(mime.as_str(), "image/png" | "image/jpeg" | "image/gif" | "image/webp" | "audio/ogg" | "audio/mpeg" | "audio/mp4" | "audio/webm" | "audio/wav" | "video/mp4" | "video/webm");
                    let (ctype, extra) = if shown { (mime.as_str(), "Content-Security-Policy: sandbox; default-src 'none'\r\n") } else { ("application/octet-stream", "Content-Security-Policy: sandbox\r\nContent-Disposition: attachment\r\n") };
                    send(&mut stream, "200 OK", ctype, extra, &d)
                }
                Err(_) => reply(&mut stream, "404 Not Found", "text/plain; charset=utf-8", "The file is not on this host"),
            }
        }
        ("PUT", "/api/pages/file") | ("DELETE", "/api/pages/file") | ("POST", "/api/pages/mkdir") => {
            let rel = url_decode(query.split('&').find_map(|kv| kv.strip_prefix("path=")).unwrap_or(""));
            let result = match method {
                "PUT" => {
                    let body = match request_body(&mut stream, &mut req, head_end, crate::pagefiles::MAX_FILE, Duration::from_secs(30)) {
                        Ok(body) => body,
                        Err(error) if error == BODY_TOO_LARGE => return refuse_large_body(&mut stream, &req, head_end, crate::pagefiles::MAX_FILE),
                        Err(error) => return reply(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", error),
                    };
                    crate::pagefiles::write(data_dir, &rel, body)
                }
                "DELETE" => crate::pagefiles::delete(data_dir, &rel),
                _ => crate::pagefiles::mkdir(data_dir, &rel),
            };
            match result {
                Ok(()) => reply(&mut stream, "200 OK", "text/plain; charset=utf-8", "ok"),
                Err(e) => reply(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", &e),
            }
        }
        ("POST", "/api/clients/pair") => {
            let (code, expires) = crate::clients::new_code();
            reply(&mut stream, "200 OK", "application/json; charset=utf-8", &format!("{{\"code\":\"{code}\",\"expires\":{expires}}}"))
        }
        ("POST", "/api/clients/remove") => {
            let id = query.split('&').find_map(|kv| kv.strip_prefix("id=")).unwrap_or("");
            if crate::clients::remove(id) {
                reply(&mut stream, "200 OK", "text/plain; charset=utf-8", "ok")
            } else {
                reply(&mut stream, "404 Not Found", "text/plain; charset=utf-8", "No such device")
            }
        }
        ("GET", "/api/radios") => {
            let body = crate::links::radios_json();
            reply(&mut stream, "200 OK", "application/json; charset=utf-8", &body)
        }
        ("GET", "/api/devices") => {
            let body = crate::links::devices_json();
            reply(&mut stream, "200 OK", "application/json; charset=utf-8", &body)
        }
        // Firmware updates of the attached nodes (src/fwupdate.rs).
        (_, p) if p.starts_with("/api/firmware") => {
            let body: Vec<u8> = if method == "POST" {
                match request_body(&mut stream, &mut req, head_end, 3 * 1024 * 1024 + 1024, HTTP_TIMEOUT) {
                    Ok(body) => body.to_vec(),
                    Err(error) => return reply(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", error),
                }
            } else {
                Vec::new()
            };
            match crate::fwupdate::api(method, p, query, &body) {
                Some((status, json)) => reply(&mut stream, status, "application/json; charset=utf-8", &json),
                None => reply(&mut stream, "404 Not Found", "text/plain; charset=utf-8", "Not found"),
            }
        }
        // The offline map of Denmark: status, download, delete (src/map.rs). The tiles themselves are at /map/.
        (_, p) if p.starts_with("/api/map/") => {
            let body: Vec<u8> = if method == "POST" {
                match request_body(&mut stream, &mut req, head_end, 256 * 1024, HTTP_TIMEOUT) {
                    Ok(body) => body.to_vec(),
                    Err(error) => return reply(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", error),
                }
            } else {
                Vec::new()
            };
            match crate::map::api(method, p, query, &body) {
                Some((status, json)) => reply(&mut stream, status, "application/json; charset=utf-8", &json),
                None => reply(&mut stream, "404 Not Found", "text/plain; charset=utf-8", "Not found"),
            }
        }
        // Sensor nodes: history, designer help (src/sensors.rs).
        // Games between contacts (games.rs).
        ("POST", "/api/games") => {
            let body = match request_body(&mut stream, &mut req, head_end, 4 * 1024, HTTP_TIMEOUT) {
                Ok(body) => body,
                Err(error) => return reply(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", error),
            };
            let (status, json) = crate::games::api(data_dir, body);
            reply(&mut stream, status, "application/json; charset=utf-8", &json)
        }
        (_, p) if p.starts_with("/api/sensors") => {
            let body: Vec<u8> = if matches!(method, "POST" | "PUT") {
                match request_body(&mut stream, &mut req, head_end, 256 * 1024, HTTP_TIMEOUT) {
                    Ok(body) => body.to_vec(),
                    Err(error) => return reply(&mut stream, "400 Bad Request", "text/plain; charset=utf-8", error),
                }
            } else {
                Vec::new()
            };
            match crate::sensors::api(method, p, query, &body) {
                Some((status, json)) => reply(&mut stream, status, "application/json; charset=utf-8", &json),
                None => reply(&mut stream, "404 Not Found", "text/plain; charset=utf-8", "Not found"),
            }
        }
        _ => reply(&mut stream, "404 Not Found", "text/plain; charset=utf-8", "Not found"),
    }
}

// ---------- PWA: manifest, service worker and icons ----------

const MANIFEST: &str = include_str!("../../maarse-client/manifest.webmanifest");
const SW_JS: &str = include_str!("../../maarse-client/sw.js");
const ICON_SVG: &str = include_str!("../../maarse-client/icon.svg");
const ICON_192: &[u8] = include_bytes!("../../maarse-client/icon-192.png");
const ICON_512: &[u8] = include_bytes!("../../maarse-client/icon-512.png");

/// The service worker gets a cache version derived from the contents of the built-in files.
/// That way the browser discovers a new client by itself when maarse-host is updated.
fn service_worker() -> String {
    let mut h: u64 = 0xcbf2_9ce4_8422_2325; // FNV-1a
    for part in [INDEX_HTML.as_bytes(), crate::i18n::SCRIPT.as_bytes(), MANIFEST.as_bytes(), SW_JS.as_bytes(), ICON_SVG.as_bytes(), ICON_192, ICON_512] {
        for &b in part {
            h = (h ^ b as u64).wrapping_mul(0x0100_0000_01b3);
        }
    }
    SW_JS.replacen("\"maarse-v1\"", &format!("\"maarse-{h:016x}\""), 1)
}

/// Who may control the node over WebSocket?
///
/// * From this computer (loopback or its own IP) and from a page with the same host: yes, as
///   before. The Origin check prevents a web site you visit from sending
///   messages in your name via localhost.
/// * Remote clients must supply the access key. Native clients use a bearer
///   header and browsers offer a credential with the WebSocket subprotocol.
///
/// Backbone mode and `--require-key` apply the same policy to loopback.
pub static REQUIRE_KEY: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
/// `--trust-ingress`: the Home Assistant Supervisor (172.30.32.2) is let in without the access key. It has
/// already asked the person to log in to Home Assistant (the add-on's side menu entry).
pub static TRUST_INGRESS: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
const INGRESS_PEER: IpAddr = IpAddr::V4(std::net::Ipv4Addr::new(172, 30, 32, 2));
/// Temporary migration switch for clients that send the key in the request URL.
pub static ALLOW_LEGACY_WEB_TOKEN: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
/// `--public-map`: serve `/api/public/map` to everyone.
pub static PUBLIC_MAP: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
/// `--public-traffic`: collect and publish aggregate traffic counts.
pub static PUBLIC_TRAFFIC: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// The key in an `Authorization: Bearer` header.
fn bearer(header: Option<&str>) -> Option<&str> {
    header?.strip_prefix("Bearer ")
}

/// The key from a `token=` query value, only when the legacy switch is on.
fn legacy_token(query: &str) -> Option<&str> {
    if !ALLOW_LEGACY_WEB_TOKEN.load(std::sync::atomic::Ordering::Relaxed) {
        return None;
    }
    query.split('&').find_map(|parameter| parameter.strip_prefix("token="))
}

/// Whether a request may control the node: the access key or a paired key, the trusted ingress, or this computer
/// with a matching Host and Origin.
fn allowed(given: Option<&str>, host: Option<&str>, origin: Option<&str>, local: Option<IpAddr>, peer: Option<IpAddr>, token: &str) -> bool {
    if TRUST_INGRESS.load(Ordering::Relaxed) && peer == Some(INGRESS_PEER) {
        return true;
    }
    if !token.is_empty() && given.is_some_and(|given| ct_eq(given.as_bytes(), token.as_bytes())) {
        return true;
    }
    // A device approved by pairing has its own key (see clients.rs).
    if given.is_some_and(crate::clients::verify) {
        return true;
    }
    let Some(local) = local else { return false };
    let Some(host) = host else { return false };
    local_authority(host, local) && origin.is_none_or(|origin| origin == format!("http://{host}"))
        && !REQUIRE_KEY.load(Ordering::Relaxed)
}

/// Constant-time comparison (the key must not be guessable character by character).
fn ct_eq(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && a.iter().zip(b).fold(0u8, |acc, (x, y)| acc | (x ^ y)) == 0
}

/// Whether the Host header names the address the connection came in on (or localhost on loopback), so a foreign
/// name pointed at this computer is refused.
fn local_authority(host: &str, local: IpAddr) -> bool {
    let Ok(authority) = host.parse::<tungstenite::http::uri::Authority>() else { return false };
    let name = authority.host();
    (local.is_loopback() && name.eq_ignore_ascii_case("localhost"))
        || name.trim_matches(['[', ']']).parse::<IpAddr>().is_ok_and(|ip| ip == local)
}

type Ws = tungstenite::WebSocket<UpgradeStream>;

/// WebSocket handshake with access check (see [`allowed`]).
fn accept(stream: UpgradeStream, token: &str) -> Option<Ws> {
    let peer = stream.socket.peer_addr().map(|a| a.to_string()).unwrap_or_default();
    // Local: loopback, or the same machine via its own network address
    // (e.g. a browser on the PC opening http://<the-pc's-ip>:8080/).
    let local = local_ip(&stream.socket);
    let peer_ip = stream.socket.peer_addr().ok().map(|a| a.ip());
    #[allow(clippy::result_large_err)] // the signature is given by tungstenite
    let check = |req: &Request, mut resp: Response| -> Result<Response, ErrorResponse> {
        let origin = req.headers().get("origin").and_then(|v| v.to_str().ok()).unwrap_or("-");
        let h = req.headers();
        let get = |n: &str| h.get(n).and_then(|v| v.to_str().ok());
        let protocols = get("sec-websocket-protocol").unwrap_or("");
        let offered = |name| protocols.split(',').any(|p| p.trim() == name);
        let app_protocol = offered("maarse");
        let provided = bearer(get("authorization"))
            .or_else(|| {
                if app_protocol {
                    protocols.split(',').find_map(|p| p.trim().strip_prefix("maarse-key."))
                } else {
                    None
                }
            })
            .or_else(|| legacy_token(req.uri().query().unwrap_or("")));
        if allowed(provided, get("host"), get("origin"), local, peer_ip, token) {
            if app_protocol {
                resp.headers_mut().insert("sec-websocket-protocol", tungstenite::http::HeaderValue::from_static("maarse"));
            }
            if local.is_none() {
                println!("[web] client connected from {peer} (origin {origin}, {})", req.uri().path());
            }
            Ok(resp)
        } else {
            let has = provided.is_some();
            println!("[web] rejected {peer} (origin {origin}, {})", if has { "wrong key" } else { "no key" });
            let mut r = ErrorResponse::new(Some("Access key missing or wrong".into()));
            *r.status_mut() = tungstenite::http::StatusCode::FORBIDDEN;
            Err(r)
        }
    };
    let config = tungstenite::protocol::WebSocketConfig {
        max_message_size: Some(64 * 1024), max_frame_size: Some(64 * 1024),
        ..Default::default()
    };
    let ws = tungstenite::accept_hdr_with_config(stream, check, Some(config)).ok()?;
    let _ = ws.get_ref().socket.set_read_timeout(Some(Duration::from_millis(30)));
    Some(ws)
}

/// Runs one WebSocket client: passes its companion frames to the node and the node's frames back until either side
/// closes.
fn websocket(stream: UpgradeStream, token: &str, tx: Sender<In>) {
    let Some(mut ws) = accept(stream, token) else { return };
    let id = next_id();
    let (ctx, crx) = channel::<Vec<u8>>();
    if tx.send(In::ClientUp { id, tx: ctx }).is_err() {
        return;
    }
    let mut dec = FrameDecoder::new();
    'outer: loop {
        match ws.read() {
            Ok(Message::Binary(b)) => {
                dec.push(&b);
                while let Some(f) = dec.next_frame() {
                    if tx
                        .send(In::ClientFrame {
                            id,
                            frame: f.to_vec(),
                        })
                        .is_err()
                    {
                        break 'outer;
                    }
                }
            }
            Ok(Message::Close(frame)) => {
                println!("[web] client {id} closed the socket: {frame:?}");
                break;
            }
            Ok(_) => {}
            Err(WsError::Io(e))
                if matches!(
                    e.kind(),
                    std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut | std::io::ErrorKind::Interrupted
                ) => {}
            Err(e) => {
                println!("[web] client {id} read failed: {e}");
                break;
            }
        }
        while let Ok(frame) = crx.try_recv() {
            if let Err(e) = ws.send(Message::Binary(frame)) {
                println!("[web] client {id} write failed: {e}");
                break 'outer;
            }
        }
    }
    let _ = tx.send(In::ClientDown { id });
}


/// One dashboard connection from `listener`, taken as the server takes it (TLS or plain), for the tests.
#[cfg(test)]
pub(crate) fn serve_one_for_test(listener: &std::net::TcpListener, data_dir: &Path) {
    let (stream, _) = listener.accept().unwrap();
    let Some(mut conn) = dashboard_tls::accept(stream, HEAD_TIMEOUT) else { return };
    let Ok((request, end)) = read_head(&mut conn, Instant::now() + HEAD_TIMEOUT) else { return };
    let (tx, _rx) = std::sync::mpsc::channel();
    server_http(conn, request, end, data_dir, &tx);
}

#[cfg(test)]
mod tests {
    /// Only the Home Assistant Supervisor, and only when asked for, is let in without the key.
    #[test]
    fn the_ingress_peer_is_trusted_only_when_switched_on() {
        use super::*;
        let ip = |s: &str| Some(s.parse::<IpAddr>().unwrap());
        let ask = |peer| allowed(None, Some("172.30.33.7:8080"), Some("http://192.168.1.180:8123"), ip("172.30.33.7"), peer, "secret-secret-secret");
        TRUST_INGRESS.store(false, Ordering::Relaxed);
        assert!(!ask(ip("172.30.32.2")), "off: the Supervisor needs the key too");
        TRUST_INGRESS.store(true, Ordering::Relaxed);
        assert!(ask(ip("172.30.32.2")), "on: the Supervisor is let in");
        assert!(!ask(ip("172.30.32.1")), "the Docker gateway is not the Supervisor");
        assert!(!ask(ip("192.168.1.50")), "a computer on the network still needs the key");
        assert!(!ask(None));
        TRUST_INGRESS.store(false, Ordering::Relaxed);
    }

    use super::*;
    use std::net::TcpListener;

    /// An access key damaged by a crash or the disk (zero bytes, a cut line)
    /// must not become a key: it is set aside and a new one made.
    #[test]
    fn a_damaged_access_key_is_replaced() {
        let dir = std::env::temp_dir().join(format!("maarse-web-key-{}", std::process::id()));
        for damaged in [&[0u8; 33][..], b"0123456789ab", b"                    ", b"0123456789abcdef0123456789ab \x01\x02"] {
            let _ = std::fs::remove_dir_all(&dir);
            std::fs::create_dir_all(&dir).unwrap();
            let file = dir.join("access-key.txt");
            std::fs::write(&file, damaged).unwrap();
            let key = access_token(&dir);
            assert!(key.len() == 32 && key.bytes().all(|b| b.is_ascii_hexdigit()), "{damaged:?} gave {key:?}");
            assert_eq!(std::fs::read_to_string(&file).unwrap().trim(), key);
            assert_eq!(std::fs::read(dir.join("access-key.damaged")).unwrap(), damaged, "no copy kept");
            assert_eq!(access_token(&dir), key, "not the same at the next start");
        }
        // A key someone wrote there by hand is theirs.
        std::fs::write(dir.join("access-key.txt"), "my-own-long-access-key\n").unwrap();
        assert_eq!(access_token(&dir), "my-own-long-access-key");
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// The gateway routes are used by the server dashboard, so they must be
    /// served by `server_http` behind the admin login. They were once placed in
    /// the PC host's `api` only, where the server never routes them.
    #[test]
    fn server_dashboard_serves_gateway_routes() {
        let dir = std::env::temp_dir().join(format!("maarse-web-gateway-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let _alone = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        crate::admin::set_password(&dir, "a long test password").unwrap();
        let session = crate::admin::login(&dir, IpAddr::from([127, 0, 0, 1]), "a long test password").unwrap();
        let cookie = format!("Cookie: maarse_session={session}\r\n");

        let config = dashboard_request(&dir, &format!("GET /api/meshcore/gateway HTTP/1.1\r\nHost: localhost\r\n{cookie}\r\n"));
        assert!(config.starts_with("HTTP/1.1 200"), "{config}");
        assert!(config.contains("\"listen\""), "{config}");

        let token = dashboard_request(&dir, &format!(
            "POST /api/meshcore/gateway/token HTTP/1.1\r\nHost: localhost\r\nOrigin: http://localhost\r\n{cookie}Content-Length: 0\r\n\r\n"
        ));
        assert!(token.starts_with("HTTP/1.1 200"), "{token}");
        assert!(token.contains("\"token\""), "{token}");

        let other_origin = dashboard_request(&dir, &format!(
            "POST /api/meshcore/gateway/token HTTP/1.1\r\nHost: localhost\r\nOrigin: http://evil.example\r\n{cookie}Content-Length: 0\r\n\r\n"
        ));
        assert!(other_origin.starts_with("HTTP/1.1 403"), "{other_origin}");

        // A pairing code needs the gateway name and port to be saved first.
        let pairing = dashboard_request(&dir, &format!(
            "POST /api/meshcore/gateway/pairing HTTP/1.1\r\nHost: localhost\r\nOrigin: http://localhost\r\n{cookie}Content-Length: 0\r\n\r\n"
        ));
        assert!(pairing.starts_with("HTTP/1.1 400"), "{pairing}");
        assert!(pairing.contains("Save the gateway name and port first"), "{pairing}");
        let pairing_other_origin = dashboard_request(&dir, &format!(
            "POST /api/meshcore/gateway/pairing HTTP/1.1\r\nHost: localhost\r\nOrigin: http://evil.example\r\n{cookie}Content-Length: 0\r\n\r\n"
        ));
        assert!(pairing_other_origin.starts_with("HTTP/1.1 403"), "{pairing_other_origin}");

        let no_login = dashboard_request(&dir, "GET /api/meshcore/gateway HTTP/1.1\r\nHost: localhost\r\n\r\n");
        assert!(no_login.starts_with("HTTP/1.1 401"), "{no_login}");
        std::fs::remove_dir_all(&dir).ok();
    }

    /// The trail search is for the admin login only: not anonymous, not with a read-only token, and the
    /// same origin when the browser sends one.
    #[test]
    fn the_trail_search_route_needs_the_admin_login() {
        let dir = std::env::temp_dir().join(format!("maarse-web-trail-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let _alone = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        crate::admin::set_password(&dir, "a long test password").unwrap();
        let session = crate::admin::login(&dir, IpAddr::from([127, 0, 0, 1]), "a long test password").unwrap();
        let cookie = format!("Cookie: maarse_session={session}\r\n");
        let none = dashboard_request(&dir, "GET /api/trail/search?q=7a1e HTTP/1.1\r\nHost: localhost\r\n\r\n");
        assert!(none.starts_with("HTTP/1.1 401"), "{none}");
        let token = crate::admin::create_readonly_token(&dir).unwrap();
        let readonly = dashboard_request(&dir, &format!("GET /api/trail/search?q=7a1e HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer {token}\r\n\r\n"));
        assert!(readonly.starts_with("HTTP/1.1 403"), "{readonly}");
        let evil = dashboard_request(&dir, &format!("GET /api/trail/search?q=7a1e HTTP/1.1\r\nHost: localhost\r\nOrigin: http://evil.example\r\n{cookie}\r\n"));
        assert!(evil.starts_with("HTTP/1.1 403"), "{evil}");
        // Logged in, the answer is JSON; a host without a running trail says so plainly.
        let ok = dashboard_request(&dir, &format!("GET /api/trail/search?q=7a1e&since=24h&limit=5 HTTP/1.1\r\nHost: localhost\r\nOrigin: http://localhost\r\n{cookie}\r\n"));
        assert!(ok.starts_with("HTTP/1.1 200") || (ok.starts_with("HTTP/1.1 400") && ok.contains("trail is not running")), "{ok}");
        std::fs::remove_dir_all(&dir).ok();
    }

    /// What leaves through the token routes of the trail holds no whole IP address, through the real handler.
    #[test]
    fn the_token_trail_routes_give_no_whole_address() {
        let dir = std::env::temp_dir().join(format!("maarse-web-agent-trail-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let _alone = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        crate::admin::set_password(&dir, "a long test password").unwrap();
        let session = crate::admin::login(&dir, IpAddr::from([127, 0, 0, 1]), "a long test password").unwrap();
        crate::trail::init(&dir);
        let now = crate::trail::now_ms();
        let line = serde_json::json!({"w": now - 1000, "k": "mail", "op": "stored", "r": "7a1e5c02aabbccddeeff001122334455", "l": "copy from 92.43.75.48:50123", "lk": "other", "v": "[2001:db8:1:2:3:4:5:6]:4242"});
        std::fs::write(dir.join(crate::trail::file_name(now / 86_400_000)), format!("{line}\n")).unwrap();
        let token = crate::admin::create_readonly_token(&dir).unwrap();
        let auth = crate::accounts::instance(&dir);
        let ask = |path: &str, credential: &str| dashboard_request(&dir, &format!("GET {path} HTTP/1.1\r\nHost: localhost\r\n{credential}\r\n\r\n"));
        let bearer = format!("Authorization: Bearer {token}");
        let paths = ["/api/trail/agent/search?q=7a1e&since=24h", "/api/trail/agent/search?q=92.43.75.48", "/api/trail/agent/summary?address=7a1e5c02"];
        for path in paths {
            assert!(ask(path, &bearer).starts_with("HTTP/1.1 403"), "off by default: {path}");
        }
        assert!(auth.set_token_trail(crate::accounts::MCP_TOKEN_ID, "owner").unwrap());
        let owner = auth.account_by_login("owner").unwrap().id;
        auth.set_token_trail(crate::accounts::MCP_TOKEN_ID, &owner).unwrap();
        for path in paths {
            let answer = ask(path, &bearer);
            assert!(answer.starts_with("HTTP/1.1 200") && answer.contains("\"ipShortened\":true"), "{path}: {answer}");
            assert!(!answer.contains("92.43.75.48") && !answer.contains("3:4:5:6"), "{path}: {answer}");
        }
        assert!(ask(paths[0], &bearer).contains("copy from 92.43.75.x:50123"), "control: the event is in the answer");
        // Control: the admin search of the same file has the whole address.
        let admin = ask("/api/trail/search?q=7a1e&since=24h", &format!("Cookie: maarse_session={session}"));
        assert!(admin.contains("92.43.75.48"), "{admin}");
        // And the token still cannot use it.
        assert!(ask("/api/trail/search?q=7a1e", &bearer).starts_with("HTTP/1.1 403"));
        std::fs::remove_dir_all(&dir).ok();
    }

    /// The management routes of a hybrid gateway need the admin login, the same origin for changes, and
    /// give a plain modem a clear "not supported".
    #[test]
    fn gateway_management_routes_need_the_admin_login() {
        let dir = std::env::temp_dir().join(format!("maarse-web-manage-{}", std::process::id()));
        std::fs::create_dir_all(dir.join("meshcore-nodes")).unwrap();
        let _alone = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        crate::admin::set_password(&dir, "a long test password").unwrap();
        let session = crate::admin::login(&dir, IpAddr::from([127, 0, 0, 1]), "a long test password").unwrap();
        let cookie = format!("Cookie: maarse_session={session}\r\n");
        let none = dashboard_request(&dir, "GET /api/meshcore/gateway/g1/status HTTP/1.1\r\nHost: localhost\r\n\r\n");
        assert!(none.starts_with("HTTP/1.1 401"), "{none}");
        let terminal_no_login = dashboard_request(&dir, "POST /api/meshcore/gateway/g1/terminal HTTP/1.1\r\nHost: localhost\r\nContent-Length: 2\r\n\r\n{}");
        assert!(terminal_no_login.starts_with("HTTP/1.1 401"), "{terminal_no_login}");
        let status = dashboard_request(&dir, &format!("GET /api/meshcore/gateway/g1/status HTTP/1.1\r\nHost: localhost\r\n{cookie}\r\n"));
        assert!(status.starts_with("HTTP/1.1 200") && status.contains("\"supported\":\"unknown\""), "{status}");
        let evil = dashboard_request(&dir, &format!(
            "POST /api/meshcore/gateway/g1/terminal HTTP/1.1\r\nHost: localhost\r\nOrigin: http://evil.example\r\n{cookie}Content-Length: 2\r\n\r\n{{}}"
        ));
        assert!(evil.starts_with("HTTP/1.1 403"), "{evil}");
        let body = "{\"command\":\"erase\"}";
        let denied = dashboard_request(&dir, &format!(
            "POST /api/meshcore/gateway/g1/terminal HTTP/1.1\r\nHost: localhost\r\nOrigin: http://localhost\r\n{cookie}Content-Length: {}\r\n\r\n{body}",
            body.len()
        ));
        assert!(denied.starts_with("HTTP/1.1 403") && denied.contains("serial console"), "{denied}");
        std::fs::remove_dir_all(&dir).ok();
    }

    /// The firmware routes of a gateway: the admin login, the same origin for every change, and the 4 MB upload limit.
    #[test]
    fn gateway_firmware_routes_need_the_admin_login_and_the_same_origin() {
        let dir = std::env::temp_dir().join(format!("maarse-web-gwfw-{}", std::process::id()));
        std::fs::create_dir_all(dir.join("meshcore-nodes")).unwrap();
        let _alone = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        crate::admin::set_password(&dir, "a long test password").unwrap();
        let session = crate::admin::login(&dir, IpAddr::from([127, 0, 0, 1]), "a long test password").unwrap();
        let cookie = format!("Cookie: maarse_session={session}\r\n");
        for (method, part) in [("GET", ""), ("POST", "/check"), ("POST", "/update"), ("POST", "/keep"), ("POST", "/revert"), ("POST", "/stop"), ("POST", "/upload")] {
            let anonymous = dashboard_request(&dir, &format!("{method} /api/meshcore/gateway/g1/firmware{part} HTTP/1.1\r\nHost: localhost\r\nContent-Length: 2\r\n\r\n{{}}"));
            assert!(anonymous.starts_with("HTTP/1.1 401"), "{method} {part}: {anonymous}");
            if method == "POST" {
                let evil = dashboard_request(&dir, &format!("POST /api/meshcore/gateway/g1/firmware{part} HTTP/1.1\r\nHost: localhost\r\nOrigin: http://evil.example\r\n{cookie}Content-Length: 2\r\n\r\n{{}}"));
                assert!(evil.starts_with("HTTP/1.1 403"), "{part}: {evil}");
            }
        }
        let state = dashboard_request(&dir, &format!("GET /api/meshcore/gateway/g1/firmware HTTP/1.1\r\nHost: localhost\r\n{cookie}\r\n"));
        assert!(state.starts_with("HTTP/1.1 200") && state.contains("\"available\""), "{state}");
        let update = dashboard_request(&dir, &format!("POST /api/meshcore/gateway/g1/firmware/update HTTP/1.1\r\nHost: localhost\r\nOrigin: http://localhost\r\n{cookie}Content-Length: 2\r\n\r\n{{}}"));
        assert!(update.contains("\"code\""), "a refusal carries a plain code: {update}");
        // A file over 4 MB is refused with 413 before it is read.
        let big = dashboard_request(&dir, &format!("POST /api/meshcore/gateway/g1/firmware/upload HTTP/1.1\r\nHost: localhost\r\nOrigin: http://localhost\r\n{cookie}Content-Length: 5000000\r\n\r\nxx"));
        assert!(big.starts_with("HTTP/1.1 413") || big.starts_with("HTTP/1.1 400"), "{}", &big[..big.len().min(200)]);
        std::fs::remove_dir_all(&dir).ok();
    }

    fn dashboard_request(dir: &Path, request: &str) -> String {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let request = request.to_string();
        let client = thread::spawn(move || {
            let mut stream = TcpStream::connect(address).unwrap();
            stream.write_all(request.as_bytes()).unwrap();
            let mut response = String::new();
            stream.read_to_string(&mut response).unwrap();
            response
        });
        let (mut stream, _) = listener.accept().unwrap();
        let (request, head_end) = read_head(&mut stream, Instant::now() + HTTP_TIMEOUT).unwrap();
        let (tx, _rx) = std::sync::mpsc::channel();
        server_http(Conn::Plain(stream), request, head_end, dir, &tx);
        client.join().unwrap()
    }

    #[test]
    fn admin_actions_need_a_login() {
        let dir = std::env::temp_dir().join(format!("maarse-web-wardriving-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let _alone = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        crate::admin::set_password(&dir, "a long test password").unwrap();
        let session = crate::admin::login(&dir, IpAddr::from([127, 0, 0, 1]), "a long test password").unwrap();
        let cookie = format!("Cookie: maarse_session={session}\r\n");
        crate::wardriving::api::init(&dir, true, 500, None, 60).unwrap();
        let (_, _, made) = crate::wardriving::api::handle(
            "POST", "/api/public/wardriving/contributor", None, br#"{"nickname":"Driver"}"#, IpAddr::from([192, 0, 2, 1]), 1_795_000_000_000,
        );
        let id = serde_json::from_slice::<serde_json::Value>(&made).unwrap()["id"].as_str().unwrap().to_string();
        let list = format!("GET /api/wardriving/contributors HTTP/1.1\r\nHost: localhost\r\n{cookie}\r\n");
        let act = |headers: &str, body: String| {
            dashboard_request(&dir, &format!(
                "POST /api/wardriving/contributor HTTP/1.1\r\nHost: localhost\r\n{headers}Content-Length: {}\r\n\r\n{body}",
                body.len()
            ))
        };
        let own = format!("Origin: http://localhost\r\n{cookie}");
        let block = format!(r#"{{"id":"{id}","action":"block"}}"#);

        let no_login = dashboard_request(&dir, "GET /api/wardriving/contributors HTTP/1.1\r\nHost: localhost\r\n\r\n");
        assert!(no_login.starts_with("HTTP/1.1 401"), "{no_login}");
        let no_login = act("", block.clone());
        assert!(no_login.starts_with("HTTP/1.1 401"), "{no_login}");
        let other_origin = act(&format!("Origin: http://evil.example\r\n{cookie}"), block.clone());
        assert!(other_origin.starts_with("HTTP/1.1 403"), "{other_origin}");
        let listed = dashboard_request(&dir, &list);
        assert!(listed.starts_with("HTTP/1.1 200"), "{listed}");
        assert!(listed.contains(r#""nickname":"Driver""#) && listed.contains(r#""blocked":false"#), "{listed}");
        assert!(!listed.contains("key_hash"), "{listed}");

        assert!(act(&own, block).starts_with("HTTP/1.1 200"));
        assert!(dashboard_request(&dir, &list).contains(r#""blocked":true"#));
        assert!(act(&own, format!(r#"{{"id":"{id}","action":"unblock"}}"#)).starts_with("HTTP/1.1 200"));
        assert!(act(&own, format!(r#"{{"id":"{id}","action":"rename","nickname":"x"}}"#)).starts_with("HTTP/1.1 400"));
        assert!(act(&own, format!(r#"{{"id":"{id}","action":"rename"}}"#)).starts_with("HTTP/1.1 400"));
        assert!(act(&own, format!(r#"{{"id":"{id}","action":"rename","nickname":"Walker"}}"#)).starts_with("HTTP/1.1 200"));
        assert!(dashboard_request(&dir, &list).contains(r#""nickname":"Walker""#));
        assert!(act(&own, format!(r#"{{"id":"{id}","action":"explode"}}"#)).starts_with("HTTP/1.1 400"));
        assert!(act(&own, format!(r#"{{"id":"{id}","action":"delete"}}"#)).starts_with("HTTP/1.1 200"));
        assert!(act(&own, format!(r#"{{"id":"{id}","action":"delete"}}"#)).starts_with("HTTP/1.1 404"));
        assert!(dashboard_request(&dir, &list).contains(r#""contributors":[]"#));
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn war_driving_requests_have_their_own_cors_and_body_limit() {
        let ask = |request: &str| {
            let listener = TcpListener::bind("127.0.0.1:0").unwrap();
            let address = listener.local_addr().unwrap();
            let sent = request.to_string();
            let client = thread::spawn(move || {
                let mut stream = TcpStream::connect(address).unwrap();
                stream.write_all(sent.as_bytes()).unwrap();
                let mut response = String::new();
                stream.read_to_string(&mut response).unwrap();
                response
            });
            let (mut stream, _) = listener.accept().unwrap();
            let (request, head_end) = read_head(&mut stream, Instant::now() + HTTP_TIMEOUT).unwrap();
            let mut words = std::str::from_utf8(&request[..head_end]).unwrap().split_whitespace();
            let (method, target) = (words.next().unwrap().to_string(), words.next().unwrap().to_string());
            wardriving_http(Conn::Plain(stream), request, head_end, &method, &target);
            client.join().unwrap()
        };
        let preflight = ask("OPTIONS /api/public/wardriving/mine HTTP/1.1\r\nOrigin: https://example.org\r\n\r\n");
        assert!(preflight.starts_with("HTTP/1.1 204"), "{preflight}");
        let large = ask(&format!("POST /api/public/wardriving/points HTTP/1.1\r\nContent-Length: {}\r\n\r\n{{", 128 * 1024 + 1));
        assert!(large.starts_with("HTTP/1.1 413"), "{large}");
        let unsized_body = ask("POST /api/public/wardriving/points HTTP/1.1\r\n\r\n");
        assert!(unsized_body.starts_with("HTTP/1.1 400"), "{unsized_body}");
        for answer in [preflight, large, unsized_body] {
            assert!(answer.contains("Access-Control-Allow-Origin: *\r\n"), "{answer}");
            assert!(answer.contains("Access-Control-Allow-Methods: GET, POST, PATCH, DELETE, OPTIONS\r\n"), "{answer}");
            assert!(answer.contains("Access-Control-Allow-Headers: Authorization, Content-Type\r\n"), "{answer}");
        }
    }

    #[test]
    fn forwarded_headers_are_read_together_so_the_proxys_own_comes_last() {
        let head = "GET / HTTP/1.1\r\nX-Forwarded-For: 1.2.3.4\r\nHost: a\r\nx-forwarded-for: 203.0.113.9\r\n\r\n";
        assert_eq!(header_list(head, "x-forwarded-for").as_deref(), Some("1.2.3.4,203.0.113.9"));
        assert_eq!(header_list(head, "origin"), None);
    }

    #[test]
    fn the_dashboard_has_the_war_driving_page() {
        let page = server_page();
        assert_eq!(page.matches("</body>").count(), 1);
        let script = page.find(WARDRIVING_JS).expect("the wardriving script is in the page");
        assert!(script < page.find("</body>").unwrap());
        // The script adds to these; if the page renames one, the script must follow.
        for name in ["const PAGES = ", "const FIELDS = [", "function show(p)", "function table(", "id=\"nav\"", "<main>", "--public-history-hours"] {
            assert!(page[..script].contains(name), "{name}");
        }
    }

    #[test]
    fn tokenless_authorities_identify_the_local_listener() {
        let v4 = "127.0.0.1".parse().unwrap();
        let v6 = "::1".parse().unwrap();
        let lan = "192.0.2.17".parse().unwrap();
        assert!(local_authority("localhost:8080", v4));
        assert!(local_authority("[::1]:8080", v6));
        assert!(local_authority("192.0.2.17:8080", lan));
        assert!(!local_authority("host.example:8080", v4));
        assert!(!local_authority("localhost:8080", lan));
        assert!(!local_authority("192.0.2.18:8080", lan));
    }

    #[test]
    fn request_parsing_preserves_body_and_handles_incomplete_uploads() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let client = thread::spawn(move || {
            let mut stream = TcpStream::connect(address).unwrap();
            stream.write_all(b"PUT /api/pages/file HTTP/1.1\r\nContent-Length: 5\r\n").unwrap();
            stream.write_all(b"\r\nabc").unwrap();
        });
        let (mut stream, _) = listener.accept().unwrap();
        let (mut request, head_end) = read_head(&mut stream, Instant::now() + HTTP_TIMEOUT).unwrap();
        assert_eq!(request_body(&mut stream, &mut request, head_end, 64, HTTP_TIMEOUT), Err("Incomplete request body"));
        client.join().unwrap();
    }

    #[test]
    fn a_too_large_upload_gets_413_after_the_body_is_read() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let client = thread::spawn(move || {
            let mut stream = TcpStream::connect(address).unwrap();
            let body = vec![7u8; 300_000];
            stream.write_all(format!("PUT /api/pages/file?path=a.png HTTP/1.1\r\nContent-Length: {}\r\n\r\n", body.len()).as_bytes()).unwrap();
            stream.write_all(&body).unwrap();
            let mut answer = String::new();
            std::io::Read::read_to_string(&mut stream, &mut answer).unwrap();
            answer
        });
        let (mut stream, _) = listener.accept().unwrap();
        let (mut request, head_end) = read_head(&mut stream, Instant::now() + HTTP_TIMEOUT).unwrap();
        assert_eq!(request_body(&mut stream, &mut request, head_end, 1024, HTTP_TIMEOUT), Err(BODY_TOO_LARGE));
        refuse_large_body(&mut stream, &request, head_end, 2 * 1024 * 1024);
        drop(stream);
        let answer = client.join().unwrap();
        assert!(answer.starts_with("HTTP/1.1 413 Payload Too Large"), "{answer}");
        assert!(answer.contains("most this server accepts is 2 MB"));
    }
}

/// Regression tests of the access control review that need the server's own request handling
/// (`docs/maybe/dashboard-1r-review.md`; the rest are in `security_tests.rs`).
#[cfg(test)]
mod security_tests {
    use super::*;
    use std::net::TcpListener;

    const PW: &str = "a long test password";

    fn request(dir: &Path, request: &str) -> String {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let request = request.to_string();
        let client = thread::spawn(move || {
            let mut stream = TcpStream::connect(address).unwrap();
            stream.write_all(request.as_bytes()).unwrap();
            let mut response = Vec::new();
            stream.read_to_end(&mut response).unwrap();
            String::from_utf8_lossy(&response).into_owned()
        });
        let (mut stream, _) = listener.accept().unwrap();
        let (request, head_end) = read_head(&mut stream, Instant::now() + HTTP_TIMEOUT).unwrap();
        let (tx, _rx) = std::sync::mpsc::channel();
        server_http(Conn::Plain(stream), request, head_end, dir, &tx);
        client.join().unwrap()
    }

    fn setup(name: &str) -> (PathBuf, std::sync::MutexGuard<'static, ()>) {
        let guard = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let dir = std::env::temp_dir().join(format!("maarse-web-security-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        crate::access::install(&dir);
        crate::accounts::instance(&dir).set_owner_password(PW).unwrap();
        (dir, guard)
    }

    fn session(dir: &Path, login: &str, group: Option<&str>) -> String {
        let auth = crate::accounts::instance(dir);
        if let Some(group) = group {
            auth.create_account(login, login, PW, vec![crate::accounts::GroupAssignment { backbone: "*".into(), group: group.into() }]).unwrap();
        }
        format!("Cookie: maarse_session={}\r\n", auth.test_session(login))
    }

    fn get(dir: &Path, path: &str, cookie: &str) -> String {
        request(dir, &format!("GET {path} HTTP/1.1\r\nHost: localhost\r\n{cookie}\r\n"))
    }

    /// H1: a Viewer asking for the gateway settings gets no token.
    #[test]
    fn h1_a_viewer_cannot_read_a_gateway_token() {
        let (dir, _guard) = setup("h1");
        let token = crate::meshcore_gateway::create_token(&dir).unwrap();
        let viewer = session(&dir, "vera", Some("viewer"));
        let answer = get(&dir, "/api/meshcore/gateway", &viewer);
        assert!(answer.starts_with("HTTP/1.1 200") && answer.contains("tokenSet"), "{answer}");
        assert!(!answer.contains(&token), "{answer}");
    }

    /// M6: behind the proxy the audit log holds the client's address, not the proxy's.
    #[test]
    fn m6_changes_are_logged_with_the_client_address() {
        let (dir, _guard) = setup("m6");
        let owner = session(&dir, "owner", None);
        let change = |n: u8| {
            let body = r#"{"op":"unblock","target":"198.51.100.1"}"#;
            request(&dir, &format!("POST /api/guard HTTP/1.1\r\nHost: localhost\r\n{owner}X-Forwarded-For: 203.0.113.{n}\r\nContent-Length: {}\r\n\r\n{body}", body.len()))
        };
        let log = || std::fs::read_to_string(dir.join(crate::audit::FILE)).unwrap_or_default();
        // Negative control: without `--dashboard-https` nobody may name their own address.
        assert!(change(5).starts_with("HTTP/1.1 200"));
        assert!(!log().contains("203.0.113.5"));
        crate::accounts::set_https_front(true);
        let answer = change(90);
        crate::accounts::set_https_front(false);
        assert!(answer.starts_with("HTTP/1.1 200"), "{answer}");
        assert!(log().contains("\"ip\":\"203.0.113.90\""), "{}", log());
    }

    /// M8: full addresses and admin events only for those who may see them.
    #[test]
    fn m8_view_rights_show_shortened_addresses_and_no_admin_events() {
        let (dir, _guard) = setup("m8");
        crate::debug::enable();
        // Other tests fill the same event ring: read from where it stands now.
        let mark: serde_json::Value = serde_json::from_str(&crate::debug::events_json_for(u64::MAX, false)).unwrap();
        let events_path = format!("/api/debug/events?since={}", mark["next"]);
        crate::debug::push("admin", serde_json::json!({"op": "m8 admin act", "ip": "92.43.75.12"}));
        crate::debug::push("link", serde_json::json!({"op": "m8 link", "peer": "92.43.75.13:4242"}));
        crate::guard::block("92.43.75.99").unwrap();
        let viewer = session(&dir, "vera", Some("viewer"));
        let owner = session(&dir, "owner", None);
        let events = get(&dir, &events_path, &viewer);
        assert!(events.contains("92.43.75.x:4242") && !events.contains("92.43.75.13"), "{events}");
        assert!(!events.contains("m8 admin act"), "{events}");
        let journal = get(&dir, "/api/debug/log", &session(&dir, "olav", Some("operator")));
        assert!(!journal.contains("92.43.75.1") && !journal.contains("m8 admin act"), "{journal}");
        let guard = get(&dir, "/api/guard", &viewer);
        assert!(!guard.contains("92.43.75.99") && guard.contains("blockedRefs"), "{guard}");
        // Negative control: the Owner with a fresh code sees it all.
        let events = get(&dir, &events_path, &owner);
        assert!(events.contains("92.43.75.13:4242") && events.contains("m8 admin act"), "{events}");
        assert!(get(&dir, "/api/guard", &owner).contains("92.43.75.99"));
        // A shortened entry can still be taken off the list.
        assert!(crate::guard::unblock(&crate::guard::entry_ref("92.43.75.99")));
        assert!(!crate::guard::unblock("ref:0000000000000000"));
    }

    /// M9: one computer cannot take all the places.
    #[test]
    fn m9_one_address_cannot_fill_the_server() {
        let slots = Arc::new(Slots::default());
        let far: IpAddr = "198.51.100.1".parse().unwrap();
        let held: Vec<_> = (0..MAX_WEB_CONNECTIONS).filter_map(|_| slots.take(far)).collect();
        assert_eq!(held.len(), MAX_PER_ADDRESS);
        let others: Vec<_> = (0..200u8).filter_map(|n| slots.take(IpAddr::from([203, 0, 113, n]))).collect();
        assert_eq!(held.len() + others.len(), MAX_WEB_CONNECTIONS - LOOPBACK_RESERVE);
        let local: Vec<_> = (0..MAX_WEB_CONNECTIONS).filter_map(|_| slots.take(IpAddr::from([127, 0, 0, 1]))).collect();
        assert_eq!(local.len(), LOOPBACK_RESERVE, "this machine still gets in");
        // Negative control: places come back.
        drop(held);
        assert!(slots.take(far).is_some());
        assert!(HEAD_TIMEOUT < HTTP_TIMEOUT);
    }

    /// L9: the dashboard page forbids plugins, framing and foreign scripts.
    #[test]
    fn l9_the_dashboard_page_has_a_content_security_policy() {
        let (dir, _guard) = setup("l9");
        for path in ["/", "/login"] {
            let answer = get(&dir, path, &session(&dir, "owner", None));
            let head = answer.split("\r\n\r\n").next().unwrap();
            assert!(head.contains("Content-Security-Policy: default-src 'self'") && head.contains("object-src 'none'"), "{head}");
        }
        // Negative control: an API answer is not a page.
        assert!(!get(&dir, "/api/access/me", &session(&dir, "owner", None)).contains("Content-Security-Policy"));
    }

    /// F2: the reverse proxy's connections carry many visitors, who are counted one by one.
    #[test]
    fn f2_visitors_behind_the_proxy_are_counted_each_for_themselves() {
        let slots = Arc::new(Slots::default());
        let proxy: IpAddr = "192.168.1.245".parse().unwrap();
        let held: Vec<_> = (0..30).filter_map(|_| slots.take_from(proxy, Some(proxy))).collect();
        assert_eq!(held.len(), 30);
        let stranger: IpAddr = "198.51.100.1".parse().unwrap();
        let others: Vec<_> = (0..30).filter_map(|_| slots.take_from(stranger, Some(proxy))).collect();
        assert_eq!(others.len(), MAX_PER_ADDRESS, "control: anybody else is held to the limit");
        let one: IpAddr = "203.0.113.1".parse().unwrap();
        let mut visits: Vec<_> = (0..30).filter_map(|_| slots.take_visitor(one)).collect();
        assert_eq!(visits.len(), MAX_PER_ADDRESS);
        assert!(slots.take_visitor("203.0.113.2".parse().unwrap()).is_some());
        visits.pop();
        assert!(slots.take_visitor(one).is_some(), "places come back");

        // MeshCore sessions have their own, smaller limit.
        let mine: Vec<_> = (0..10).filter_map(|_| slots.take_mesh(Some(one))).collect();
        assert_eq!(mine.len(), MESH_PER_ADDRESS);
        let rest: Vec<_> = (0..40).filter_map(|_| slots.take_mesh(None)).collect();
        assert_eq!(mine.len() + rest.len(), MAX_MESH_SESSIONS);
        assert!(slots.take_mesh(Some("203.0.113.3".parse().unwrap())).is_none());
        drop(mine);
        assert!(slots.take_mesh(Some(one)).is_some());
    }

    /// F2 through `handle`: a visitor at the limit is refused, another one behind the same proxy is not.
    #[test]
    fn f2_one_visitor_behind_the_proxy_cannot_take_every_place() {
        let (dir, _guard) = setup("f2");
        crate::accounts::set_https_front(true);
        let slots = Arc::new(Slots::default());
        let held: Vec<_> = (0..MAX_PER_ADDRESS).filter_map(|_| slots.take_visitor("203.0.113.50".parse().unwrap())).collect();
        let ask = |visitor: &str| {
            let listener = TcpListener::bind("127.0.0.1:0").unwrap();
            let address = listener.local_addr().unwrap();
            let request = format!("GET /nothing HTTP/1.1\r\nHost: localhost\r\nX-Forwarded-For: {visitor}\r\n\r\n");
            let client = thread::spawn(move || {
                let mut stream = TcpStream::connect(address).unwrap();
                stream.write_all(request.as_bytes()).unwrap();
                let mut response = Vec::new();
                stream.read_to_end(&mut response).unwrap();
                String::from_utf8_lossy(&response).into_owned()
            });
            let (stream, _) = listener.accept().unwrap();
            let (tx, _rx) = std::sync::mpsc::channel();
            handle(Conn::Plain(stream), "key", &dir, tx, &slots);
            client.join().unwrap()
        };
        let (full, other) = (ask("203.0.113.50"), ask("203.0.113.51"));
        crate::accounts::set_https_front(false);
        assert!(full.starts_with("HTTP/1.1 429"), "{full}");
        assert!(other.starts_with("HTTP/1.1 404"), "{other}");
        drop(held);
    }

    /// F2: the MeshCore handshake and proof have one time for the whole, however slowly the bytes come.
    #[test]
    fn f2_a_trickling_meshcore_session_ends_at_its_deadline() {
        let dir = std::env::temp_dir().join(format!("maarse-web-mesh-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let client = thread::spawn(move || {
            let mut stream = TcpStream::connect(address).unwrap();
            stream.write_all(b"GET /meshcore/session HTTP/1.1\r\nHost: localhost\r\nConnection: Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n").unwrap();
            // A masked text frame of 125 bytes, sent a byte at a time.
            let frame = [&[0x81u8, 0xfd, 0, 0, 0, 0][..], &[b'x'; 125]].concat();
            for byte in frame.iter().take(60) {
                if stream.write_all(&[*byte]).is_err() {
                    break;
                }
                thread::sleep(Duration::from_millis(100));
            }
        });
        let (mut stream, _) = listener.accept().unwrap();
        let (request, _) = read_head(&mut stream, Instant::now() + HEAD_TIMEOUT).unwrap();
        stream.set_write_timeout(Some(HTTP_TIMEOUT)).unwrap();
        let started = Instant::now();
        mesh_session(stream, request, &dir, Duration::from_millis(700));
        assert!(started.elapsed() < Duration::from_secs(3), "{:?}", started.elapsed());
        client.join().unwrap();
        std::fs::remove_dir_all(&dir).ok();
    }

    /// F7a: a trail token is not taken over plain HTTP from another computer. F6: a second search waits.
    #[test]
    fn f7a_the_trail_needs_the_same_connection_as_a_password_and_searches_take_turns() {
        let (dir, _guard) = setup("f7a");
        let auth = crate::accounts::instance(&dir);
        let (id, token) = auth.create_api_token("MCP", "read", vec![], "local", None, "owner", crate::accounts::unix_now()).unwrap();
        let ask = |extra: &str| request(&dir, &format!("GET /api/trail/agent/search?q=ab HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer {token}\r\n{extra}\r\n"));
        let owner = session(&dir, "owner", None);
        let body = format!("{{\"id\":\"{id}\",\"on\":true}}");
        let on = request(&dir, &format!("POST /api/access/tokens/trail HTTP/1.1\r\nHost: localhost\r\n{owner}Content-Length: {}\r\n\r\n{body}", body.len()));
        assert!(on.starts_with("HTTP/1.1 200"), "{on}");
        // Something that forwarded for another computer: the same rule as for a password.
        let far = ask("X-Forwarded-For: 198.51.100.9\r\n");
        assert!(far.starts_with("HTTP/1.1 403") && far.contains("https_required"), "{far}");
        let near = ask("");
        assert!(!near.starts_with("HTTP/1.1 403") && !near.starts_with("HTTP/1.1 429"), "control: {near}");
        let turn = crate::trail::token_turn("token:another", crate::trail::now_ms()).unwrap();
        let busy = ask("");
        drop(turn);
        assert!(busy.starts_with("HTTP/1.1 429"), "{busy}");
    }

    /// F5 in the web server's own handlers: behind HTTPS the plain origin of the same host changes nothing.
    #[test]
    fn f5_the_plain_origin_changes_nothing_behind_https() {
        let (dir, _guard) = setup("f5");
        let owner = session(&dir, "owner", None);
        let post = |origin: &str, extra: &str| request(&dir, &format!("POST /api/announce HTTP/1.1\r\nHost: localhost\r\nOrigin: {origin}\r\n{owner}{extra}Content-Length: 0\r\n\r\n"));
        assert!(post("http://localhost", "").starts_with("HTTP/1.1 200"), "control: plain HTTP on this machine");
        crate::accounts::set_https_front(true);
        let extra = "X-Forwarded-Proto: https\r\nX-Forwarded-For: 203.0.113.9\r\n";
        let (plain, secure) = (post("http://localhost", extra), post("https://localhost", extra));
        crate::accounts::set_https_front(false);
        assert!(plain.starts_with("HTTP/1.1 403"), "{plain}");
        assert!(secure.starts_with("HTTP/1.1 200"), "{secure}");
    }
}
