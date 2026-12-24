//! The signed read-only feed a hub pulls. The format is in `docs/reference/hub-feed.md`.
//!
//! The feed is built from an allow list: only the fields named here leave this backbone. Message text and
//! keys are never known to the telemetry; the node table, the journeys, the trail and the live traffic are not
//! copied (nodes are only counted); full IP addresses are cut to `a.b.c.x` wherever a name could contain one.
//! The host's snapshot is read for which links are connected, whether the other end is a server, and to make
//! `peerTag`; no address or endpoint from it is copied.

use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, HashMap};

/// Where the numbers come from. The real source reads the telemetry and the gateway state of this process; the
/// tests give a fixed one.
pub trait FeedSource: Send + Sync {
    /// The telemetry document (what `/api/telemetry` answers): minute series, links, counters, nodes, ...
    fn telemetry(&self) -> Value;
    /// The host's snapshot (`debug::snapshot()`): its connected links and backbone table. Without one, `null`.
    fn snapshot(&self) -> Value {
        Value::Null
    }
    /// The newest traffic events of some kinds (`debug::events_after`), for a hub's read.
    fn events(&self, _session: &str, _since: u64, _kinds: &[&str], _limit: usize, _first: usize) -> crate::debug::EventPage {
        Default::default()
    }
    /// `meshcore_gateway::status()`.
    fn gateways(&self) -> Value;
    fn uptime_s(&self) -> u64;
    fn version(&self) -> String;
}

/// The feed source of the running program; `dir` is its data folder.
pub struct LiveSource {
    pub dir: std::path::PathBuf,
}

impl FeedSource for LiveSource {
    /// The telemetry of this process, `null` when it cannot be read.
    fn telemetry(&self) -> Value {
        serde_json::from_str(&crate::debug::telemetry()).unwrap_or(Value::Null)
    }

    /// The host's snapshot, `null` when it cannot be read.
    fn snapshot(&self) -> Value {
        serde_json::from_str(&crate::debug::snapshot()).unwrap_or(Value::Null)
    }

    /// The newest traffic events of the kinds asked for.
    fn events(&self, session: &str, since: u64, kinds: &[&str], limit: usize, first: usize) -> crate::debug::EventPage {
        crate::debug::events_after(session, since, kinds, limit, first)
    }

    /// The MeshCore gateway status.
    fn gateways(&self) -> Value {
        crate::meshcore_gateway::status()
    }

    /// Seconds this server has been running, 0 when not known.
    fn uptime_s(&self) -> u64 {
        serde_json::from_str::<Value>(&crate::service::status_json(&self.dir)).ok().and_then(|v| v["uptime_s"].as_u64()).unwrap_or(0)
    }

    /// The version of this program.
    fn version(&self) -> String {
        crate::VERSION.to_string()
    }
}

/// Cuts every IP address inside a text to its first three parts (`92.43.75.x`); an IPv6 address becomes `ipv6:x`.
pub fn scrub(text: &str) -> String {
    let mut out = String::new();
    let mut run = String::new();
    let flush = |run: &mut String, out: &mut String| {
        if run.is_empty() {
            return;
        }
        out.push_str(&scrub_run(run));
        run.clear();
    };
    for c in text.chars() {
        if c.is_ascii_hexdigit() || c == '.' || c == ':' {
            run.push(c);
        } else {
            flush(&mut run, &mut out);
            out.push(c);
        }
    }
    flush(&mut run, &mut out);
    out
}

/// One run of hex digits, dots and colons with an IP address cut short; anything that is not an address is returned unchanged.
fn scrub_run(run: &str) -> String {
    // A trailing dot or colon belongs to the sentence, not the address.
    let trimmed = run.trim_end_matches(['.', ':']);
    let tail = &run[trimmed.len()..];
    let (host, port) = match trimmed.rsplit_once(':') {
        Some((h, p)) if h.parse::<std::net::Ipv4Addr>().is_ok() && p.chars().all(|c| c.is_ascii_digit()) => (h, Some(p)),
        _ => (trimmed, None),
    };
    if let Ok(ip) = host.parse::<std::net::Ipv4Addr>() {
        let o = ip.octets();
        return format!("{}.{}.{}.x{}{tail}", o[0], o[1], o[2], port.map(|p| format!(":{p}")).unwrap_or_default());
    }
    if trimmed.matches(':').count() >= 2 && trimmed.parse::<std::net::Ipv6Addr>().is_ok() {
        return format!("ipv6:x{tail}");
    }
    // A bracketed socket address like [::1]:4242 leaves `::1` here: the same rule.
    run.to_string()
}

/// A text value with IP addresses cut short.
fn text(v: &Value) -> String {
    scrub(v.as_str().unwrap_or(""))
}

/// The value if it is a number, else 0.
fn number(v: &Value) -> Value {
    if v.is_number() { v.clone() } else { json!(0) }
}

/// One minute of the series, with only the numbers of the Overview graphs.
fn minute(m: &Value) -> Value {
    json!({
        "t": number(&m["t"]), "rx": number(&m["rx"]), "tx": number(&m["tx"]), "rxBytes": number(&m["rx_bytes"]), "txBytes": number(&m["tx_bytes"]),
        "byType": m["by_type"].as_array().map(|a| a.iter().map(number).collect::<Vec<_>>()).unwrap_or_default(),
        "unique": number(&m["unique"]), "delivered": number(&m["delivered"]), "forwarded": number(&m["forwarded"]), "dataSeen": number(&m["data_seen"]),
        "acksMatched": number(&m["acks_matched"]), "routesFound": number(&m["routes_found"]), "announces": number(&m["announces"]), "dht": number(&m["dht"]),
        "mail": number(&m["mail"]), "invalid": number(&m["invalid"]), "snrSum": number(&m["snr_sum"]), "snrN": number(&m["snr_n"]),
        "radioRx": number(&m["radio_rx"]), "backboneRx": number(&m["backbone_rx"]), "nodes": number(&m["nodes"]),
    })
}

/// Without a snapshot, a link is up when it carried a packet in the last two minutes.
const LINK_UP_SECS: u64 = 120;
/// A link that is not up is sent only if it carried a packet this recently.
const LINK_KEEP_SECS: u64 = 24 * 3600;
/// At most this many links are sent: those that are up first, then the newest.
const MAX_LINKS: usize = 100;
/// Prefix of the bytes a `peerTag` is the hash of.
const PEER_TAG_DOMAIN: &[u8] = b"maarse/peer/v1\n";

/// Lets a hub recognise a backbone it already knows by its address, and tells nothing else.
pub(crate) fn peer_tag(address: &[u8; 16]) -> String {
    let digest = Sha256::new().chain_update(PEER_TAG_DOMAIN).chain_update(address).finalize();
    digest[..8].iter().map(|b| format!("{b:02x}")).collect()
}

/// An incoming connection has a new port every time it connects, so the port is not part of its name.
fn without_incoming_port(name: &str) -> &str {
    if !(name.starts_with("tcp in ") || name.starts_with("wifi-modem ")) {
        return name;
    }
    match name.rsplit_once(':') {
        Some((head, port)) if !port.is_empty() && port.bytes().all(|b| b.is_ascii_digit()) => head,
        _ => name,
    }
}

/// What the snapshot says about the links.
pub(super) struct Connected {
    /// Connected link names with `caps.server` (`None`: not known). The whole field is `None` without a snapshot.
    links: Option<HashMap<String, Option<bool>>>,
    /// Backbone table: endpoint to the tag of its address. `None` when two entries share the endpoint.
    pub(super) tags: HashMap<String, Option<String>>,
}

impl Connected {
    /// Reads the connected links and backbone tags out of a snapshot.
    pub(super) fn read(snapshot: &Value) -> Connected {
        let links = snapshot["links"].as_array().map(|list| list.iter().filter_map(|l| Some((l["name"].as_str()?.to_string(), l["caps"]["server"].as_bool()))).collect());
        let mut tags: HashMap<String, Option<String>> = HashMap::new();
        for entry in snapshot["dht"]["table"].as_array().into_iter().flatten() {
            let Some(ep) = entry["ep"].as_str() else { continue };
            let tag = entry["id"].as_str().and_then(super::from_hex).and_then(|b| <[u8; 16]>::try_from(b).ok()).map(|a| peer_tag(&a));
            tags.entry(ep.to_string()).and_modify(|known| *known = None).or_insert(tag);
        }
        Connected { links, tags }
    }
}

/// One line of the feed: every link with the same shortened name and kind, added together.
#[derive(Default)]
struct Group {
    up: bool,
    last: u64,
    first: Option<u64>,
    rx: Vec<u64>,
    tx: Vec<u64>,
    rx_bytes: u64,
    tx_bytes: u64,
    server: Option<bool>,
    /// `None`: no member yet. `Some(None)`: not known, or the members differ.
    tag: Option<Option<String>>,
}

/// Adds an array of counters to a sum, element by element.
fn add_counts(sum: &mut Vec<u64>, counts: &Value) {
    let Some(counts) = counts.as_array() else { return };
    sum.resize(sum.len().max(counts.len()), 0);
    for (total, n) in sum.iter_mut().zip(counts) {
        *total = total.saturating_add(n.as_u64().unwrap_or(0));
    }
}

/// The feed's link lines: links with the same shortened name and kind added together, at most `MAX_LINKS`, those up first.
fn links(telemetry: &Value, snapshot: &Value, now: u64) -> Vec<Value> {
    let Some(map) = telemetry["links"].as_object() else { return Vec::new() };
    let connected = Connected::read(snapshot);
    let mut groups: BTreeMap<(String, String), Group> = BTreeMap::new();
    for (name, l) in map {
        let g = groups.entry((scrub(without_incoming_port(name)), text(&l["kind"]))).or_default();
        let last = l["last"].as_u64().unwrap_or(0);
        g.up |= match &connected.links {
            Some(links) => links.contains_key(name),
            None => last != 0 && now.saturating_sub(last) <= LINK_UP_SECS,
        };
        g.last = g.last.max(last);
        let first = l["first"].as_u64().unwrap_or(0);
        g.first = Some(g.first.map_or(first, |f| f.min(first)));
        add_counts(&mut g.rx, &l["rx"]);
        add_counts(&mut g.tx, &l["tx"]);
        g.rx_bytes = g.rx_bytes.saturating_add(l["rx_bytes"].as_u64().unwrap_or(0));
        g.tx_bytes = g.tx_bytes.saturating_add(l["tx_bytes"].as_u64().unwrap_or(0));
        // A server among the members makes the line a server; "not known" never overrides an answer.
        g.server = g.server.max(connected.links.as_ref().and_then(|links| links.get(name)).copied().flatten());
        let tag = name.strip_prefix("tcp out ").and_then(|ep| connected.tags.get(ep)).cloned().flatten();
        g.tag = Some(match g.tag.take() {
            Some(other) if other != tag => None,
            _ => tag,
        });
    }
    let mut list: Vec<((String, String), Group)> = groups.into_iter().filter(|(_, g)| g.up || (g.last != 0 && now.saturating_sub(g.last) <= LINK_KEEP_SECS)).collect();
    // Stable: equal links stay in name order.
    list.sort_by(|(_, a), (_, b)| b.up.cmp(&a.up).then(b.last.cmp(&a.last)));
    list.truncate(MAX_LINKS);
    list.into_iter().map(|((name, kind), g)| json!({
        "name": name, "kind": kind, "up": g.up, "lastPacket": g.last, "first": g.first.unwrap_or(0),
        "server": g.server, "peerTag": g.tag.flatten(),
        "rxPackets": g.rx.iter().sum::<u64>(), "txPackets": g.tx.iter().sum::<u64>(), "rx": g.rx, "tx": g.tx, "rxBytes": g.rx_bytes, "txBytes": g.tx_bytes,
    })).collect()
}

/// The gateways as the feed carries them.
fn gateways(status: &Value) -> Vec<Value> {
    status["gateways"].as_array().map(|list| list.iter().map(|g| json!({
        "id": text(&g["id"]), "name": text(&g["name"]), "up": g["gatewayConnected"].as_bool().unwrap_or(false),
        "workerUp": g["workerConnected"].as_bool().unwrap_or(false), "since": number(&g["connectedSince"]),
        // Radio time only: the per-person lines of the radio status are not part of the feed.
        "radioTime": g["radio"]["total"].clone(), "radioFresh": g["radio"]["fresh"].as_bool().unwrap_or(false),
        "limitPercent": g["radio"]["limitPercent"].as_f64().unwrap_or(10.0),
    })).collect()).unwrap_or_default()
}

/// An alarm for each gateway that is not connected or whose radio worker is not.
fn alarms(gateways: &[Value]) -> Vec<Value> {
    let mut list = Vec::new();
    for g in gateways {
        if !g["up"].as_bool().unwrap_or(false) {
            list.push(json!({"kind": "gateway_down", "text": format!("MeshCore gateway {} is not connected", g["name"].as_str().filter(|n| !n.is_empty()).unwrap_or_else(|| g["id"].as_str().unwrap_or("?"))), "id": g["id"]}));
        } else if !g["workerUp"].as_bool().unwrap_or(false) {
            list.push(json!({"kind": "worker_down", "text": format!("The radio worker of gateway {} is not connected", g["id"].as_str().unwrap_or("?")), "id": g["id"]}));
        }
    }
    list
}

/// Who `build` makes a feed for and how this backbone names itself in it: its name and address, the hub's
/// credential and the ceiling granted to it.
pub struct Identity<'a> {
    pub name: &'a str,
    pub address: &'a str,
    pub credential: &'a str,
    pub ceiling: &'a str,
    pub ceiling_until: Option<u64>,
}

/// Builds the feed payload for one hub: the minutes after `since`, links, counts, delivery numbers, gateways and alarms.
pub fn build(source: &dyn FeedSource, who: &Identity, since: u64, now: u64) -> Value {
    let telemetry = source.telemetry();
    let series: Vec<Value> = telemetry["minutes"].as_array().map(|a| a.iter().filter(|m| m["t"].as_u64().unwrap_or(0) > since).map(minute).collect()).unwrap_or_default();
    let cursor = series.iter().filter_map(|m| m["t"].as_u64()).max().unwrap_or(since);
    let gateway_list = gateways(&source.gateways());
    let alarm_list = alarms(&gateway_list);
    let count = |key: &str| telemetry[key].as_array().map(Vec::len).or_else(|| telemetry[key].as_object().map(|o| o.len())).unwrap_or(0);
    let nodes_last_hour = telemetry["nodes"].as_array().map_or(0, |a| a.iter().filter(|n| n["last_seen"].as_u64().is_some_and(|t| now.saturating_sub(t) <= 3600)).count());
    let delivery = &telemetry["delivery"];
    let modems: Vec<Value> = telemetry["modems"].as_object().map(|m| m.iter().map(|(name, s)| json!({"name": scrub(name), "lastSeen": number(&s["last_t"])})).collect()).unwrap_or_default();
    json!({
        "v": 1,
        "kind": "maarse-hub-feed",
        "time": now,
        "credential": who.credential,
        "since": since,
        "cursor": cursor,
        "backbone": {"name": who.name, "address": who.address, "version": source.version(), "uptimeS": source.uptime_s(), "startedAt": number(&telemetry["started"])},
        "ceiling": {"level": who.ceiling, "until": who.ceiling_until},
        "typeNames": telemetry["types"].as_array().map(|a| a.iter().map(text).collect::<Vec<_>>()).unwrap_or_default(),
        "series": series,
        "links": links(&telemetry, &source.snapshot(), now),
        "counts": {
            "nodesHeard": count("nodes"), "nodesLastHour": nodes_last_hour, "repeatersSeen": count("repeaters"), "destinations": count("dests"), "pagesServed": count("pages"),
            "linksKnown": count("links"), "modems": count("modems"),
        },
        "delivery": {
            "dataSeen": number(&delivery["data_seen"]), "dataAcked": number(&delivery["data_acked"]), "latencyP50": delivery["latency_p50"].clone(),
            "latencyP90": delivery["latency_p90"].clone(), "routeSearches": number(&delivery["route_searches"]), "routesFound": number(&delivery["routes_found"]),
        },
        "mailOps": telemetry["mail_ops"].as_object().map(|o| o.iter().filter(|(_, v)| v.is_number()).map(|(k, v)| (scrub(k), v.clone())).collect::<serde_json::Map<_, _>>()).unwrap_or_default(),
        "modems": modems,
        "gateways": gateway_list,
        "alarms": alarm_list,
    })
}

/// The top-level fields of the payload. A test fails when the payload has any other.
#[cfg(test)]
pub const TOP_LEVEL: [&str; 17] = [
    "v", "kind", "time", "credential", "since", "cursor", "backbone", "ceiling", "typeNames", "series", "links", "counts", "delivery", "mailOps", "modems", "gateways", "alarms",
];

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    /// A fixed source that is full of things that must NOT leave the backbone.
    pub struct Fixed;

    pub const SECRET_TEXT: &str = "SECRETMESSAGETEXT-do-not-leak";
    pub const SECRET_KEY: &str = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";
    pub const SECRET_PLACE: &str = "55.6761";

    impl FeedSource for Fixed {
        fn telemetry(&self) -> Value {
            json!({
                "started": 1_000, "types": ["data", "ack", "announce"],
                "minutes": [
                    {"t": 600, "rx": 5, "tx": 2, "rx_bytes": 500, "tx_bytes": 200, "by_type": [3, 1, 1], "unique": 4, "delivered": 1, "forwarded": 2, "data_seen": 2,
                     "acks_matched": 1, "routes_found": 0, "announces": 1, "dht": 0, "mail": 0, "invalid": 0, "snr_sum": 20, "snr_n": 2, "radio_rx": 3, "backbone_rx": 2, "nodes": 7},
                    {"t": 660, "rx": 6, "tx": 3, "rx_bytes": 600, "tx_bytes": 300, "by_type": [3, 2, 1], "unique": 5, "delivered": 2, "forwarded": 2, "data_seen": 3,
                     "acks_matched": 2, "routes_found": 1, "announces": 1, "dht": 1, "mail": 1, "invalid": 0, "snr_sum": 24, "snr_n": 3, "radio_rx": 4, "backbone_rx": 2, "nodes": 8},
                ],
                "links": {
                    "tcp 92.43.75.201:4242": {"rx": [3, 1, 0], "tx": [1, 1, 0], "rx_bytes": 900, "tx_bytes": 400, "kind": "backbone", "first": 100, "last": 1_990},
                    "tcp [2001:db8::7]:4242": {"rx": [1, 0, 0], "tx": [0, 0, 0], "rx_bytes": 90, "tx_bytes": 0, "kind": "backbone", "first": 100, "last": 500},
                    "serial COM6": {"rx": [9, 0, 0], "tx": [0, 0, 0], "rx_bytes": 90, "tx_bytes": 0, "kind": "radio", "first": 100, "last": 1_995},
                },
                "nodes": [
                    {"addr": SECRET_KEY, "lat": SECRET_PLACE, "lon": 12.5683, "name": "Anna's phone", "last_hops": 2},
                    {"addr": "ffeeddccbbaa99887766554433221100", "lat": SECRET_PLACE, "lon": 12.5683},
                ],
                "repeaters": {"4660": {"seen": 3, "addr": SECRET_KEY}},
                "dests": {SECRET_KEY: {"packets": 3}},
                "journeys": [{"id": "ab", "dest": SECRET_KEY, "steps": [{"what": "stored", "note": SECRET_TEXT}]}],
                "pages": [{"path": "/private/page", "served": 4, "readers": 2}],
                "modems": {"serial COM6": {"last_t": 1_990, "radio": format!("freq secret {SECRET_TEXT}"), "last": [[30, 5]], "series": []}},
                "delivery": {"data_seen": 10, "data_acked": 8, "latency_p50": 1200, "latency_p90": 3000, "route_searches": 4, "routes_found": 3, "latency": [[1, 2, 3]]},
                "mail_ops": {"stored": 2, "delivered": 1},
                "journey_text": SECRET_TEXT,
                "me": [55.6761, 12.5683],
            })
        }

        fn gateways(&self) -> Value {
            json!({"gateways": [
                {"id": "g1", "name": "Roof", "gatewayConnected": true, "workerConnected": true, "connectedSince": 1_500,
                 "radio": {"total": {"airMs": 1800, "percent": 0.05}, "fresh": true, "people": [{"person": "9a8b7c6d", "airMs": 1800}]}},
                {"id": "g2", "name": "Cellar 92.43.75.9", "gatewayConnected": false, "workerConnected": false, "connectedSince": 0, "radio": null},
            ]})
        }

        fn uptime_s(&self) -> u64 {
            3_600
        }

        fn version(&self) -> String {
            "0.9.99".into()
        }
    }

    /// `Fixed` with a host snapshot that is full of peer addresses and endpoints.
    pub struct Planted;

    pub const PEER_ID: &str = "c0ffee00c0ffee11c0ffee22c0ffee33";

    impl FeedSource for Planted {
        fn telemetry(&self) -> Value {
            let mut t = Fixed.telemetry();
            t["links"]["tcp out 198.51.100.23:4242"] = json!({"rx": [1], "tx": [1], "rx_bytes": 1, "tx_bytes": 1, "kind": "backbone", "first": 100, "last": 1_990});
            t
        }

        fn snapshot(&self) -> Value {
            json!({
                "me": {"addr": PEER_ID, "public_ep": "203.0.113.77:4242"},
                "links": [{"id": 1, "name": "tcp out 198.51.100.23:4242", "kind": "backbone", "caps": {"version": "0.9.51", "server": true}},
                          {"id": 2, "name": "serial COM6", "kind": "radio", "caps": null}],
                "contacts": [{"addr": SECRET_KEY, "name": "Anna's phone"}],
                "dht": {"table": [{"id": PEER_ID, "ep": "198.51.100.23:4242"}], "peers": ["203.0.113.88:4242"], "seeds": ["203.0.113.99:4242"]},
            })
        }

        fn gateways(&self) -> Value {
            Fixed.gateways()
        }

        fn uptime_s(&self) -> u64 {
            Fixed.uptime_s()
        }

        fn version(&self) -> String {
            Fixed.version()
        }
    }

    pub fn who() -> Identity<'static> {
        Identity { name: "nj02", address: "0123456789abcdef0123456789abcdef", credential: "h1", ceiling: "read", ceiling_until: None }
    }

    fn walk(v: &Value, path: &str, out: &mut Vec<(String, String)>) {
        match v {
            Value::Object(map) => map.iter().for_each(|(k, x)| walk(x, &format!("{path}.{k}"), out)),
            Value::Array(list) => list.iter().enumerate().for_each(|(i, x)| walk(x, &format!("{path}[{i}]"), out)),
            Value::String(s) => out.push((path.to_string(), s.clone())),
            _ => {}
        }
    }

    fn has_full_ipv4(s: &str) -> bool {
        // Four numbers separated by dots, the last one not x.
        let mut run = String::new();
        let mut found = false;
        for c in s.chars().chain(std::iter::once(' ')) {
            if c.is_ascii_digit() || c == '.' {
                run.push(c);
            } else {
                let parts: Vec<&str> = run.trim_matches('.').split('.').collect();
                if parts.len() == 4 && parts.iter().all(|p| !p.is_empty() && p.chars().all(|d| d.is_ascii_digit())) {
                    found = true;
                }
                run.clear();
            }
        }
        found
    }

    #[test]
    fn the_feed_contains_no_forbidden_fields() {
        for source in [&Fixed as &dyn FeedSource, &Planted] {
            check_nothing_forbidden(source);
        }
        // The planted snapshot was read: its link is there, shortened, with a tag instead of the address.
        let feed = build(&Planted, &who(), 0, 2_000);
        let out = feed["links"].as_array().unwrap().iter().find(|l| l["name"] == "tcp out 198.51.100.x:4242").unwrap();
        assert_eq!((out["up"].as_bool(), out["server"].as_bool()), (Some(true), Some(true)));
        assert_eq!(out["peerTag"].as_str().map(str::len), Some(16));
    }

    fn check_nothing_forbidden(source: &dyn FeedSource) {
        let feed = build(source, &who(), 0, 2_000);
        let text = feed.to_string();
        // Only the allowed top-level fields.
        let top: Vec<&str> = feed.as_object().unwrap().keys().map(String::as_str).collect();
        for key in &top {
            assert!(TOP_LEVEL.contains(key), "unexpected top-level field {key}");
        }
        assert_eq!(top.len(), TOP_LEVEL.len(), "{top:?}");
        // Nothing of what must not leave: message text, node keys and addresses, positions, trail and node table fields, per-person radio time.
        for forbidden in [SECRET_TEXT, SECRET_KEY, SECRET_PLACE, "12.5683", "Anna", "ffeeddcc", "/private/page", "92.43.75.201", "92.43.75.9\"", "2001:db8", "9a8b7c6d", PEER_ID, "c0ffee", "198.51.100.23", "203.0.113.", "contacts", "\"ep\"", "journeys", "\"nodes\":[", "\"lat\"", "\"lon\"", "people", "\"dests"] {
            assert!(!text.contains(forbidden), "the feed contains {forbidden:?}: {text}");
        }
        // No full IP address in any string, anywhere.
        let mut strings = Vec::new();
        walk(&feed, "", &mut strings);
        for (path, s) in &strings {
            assert!(!has_full_ipv4(s), "full IP address at {path}: {s}");
        }
        // Negative control: the scan can see a leak.
        let mut leaky = feed.clone();
        leaky["links"][0]["name"] = json!("tcp 92.43.75.201:4242");
        let mut found = Vec::new();
        walk(&leaky, "", &mut found);
        assert!(found.iter().any(|(_, s)| has_full_ipv4(s)));
        // What is there: the minutes, the shortened link names, the counts and the gateway health.
        assert_eq!(feed["series"].as_array().unwrap().len(), 2);
        assert!(feed["links"].as_array().unwrap().iter().any(|l| l["name"] == "tcp 92.43.75.x:4242"));
        assert!(feed["links"].as_array().unwrap().iter().any(|l| l["name"] == "tcp [ipv6:x]:4242" || l["name"].as_str().unwrap().contains("ipv6:x")));
        assert_eq!(feed["counts"]["nodesHeard"], 2);
        assert_eq!(feed["gateways"][0]["radioTime"]["airMs"], 1800);
        assert_eq!(feed["gateways"][1]["name"], "Cellar 92.43.75.x");
        assert_eq!(feed["alarms"][0]["kind"], "gateway_down");
        assert_eq!(feed["backbone"]["version"], "0.9.99");
    }

    #[test]
    fn the_cursor_returns_only_new_minutes() {
        let all = build(&Fixed, &who(), 0, 2_000);
        assert_eq!(all["cursor"], 660);
        let new = build(&Fixed, &who(), 600, 2_000);
        assert_eq!(new["series"].as_array().unwrap().len(), 1);
        assert_eq!(new["series"][0]["t"], 660);
        let none = build(&Fixed, &who(), 660, 2_000);
        assert!(none["series"].as_array().unwrap().is_empty());
        assert_eq!(none["cursor"], 660, "the cursor does not go back");
    }

    #[test]
    fn links_are_up_when_they_carried_a_packet_lately() {
        let feed = build(&Fixed, &who(), 0, 2_000);
        let state = |name: &str| feed["links"].as_array().unwrap().iter().find(|l| l["name"] == name).unwrap()["up"].clone();
        assert_eq!(state("tcp 92.43.75.x:4242"), true);
        assert_eq!(state("serial COM6"), true);
        let old = build(&Fixed, &who(), 0, 2_000 + 3_000);
        assert!(old["links"].as_array().unwrap().iter().all(|l| l["up"] == false));
    }

    /// A source with only the given telemetry links, snapshot and nodes.
    struct Links(Value, Value);

    impl FeedSource for Links {
        fn telemetry(&self) -> Value {
            self.0.clone()
        }
        fn snapshot(&self) -> Value {
            self.1.clone()
        }
        fn gateways(&self) -> Value {
            json!({"gateways": [{"id": "g1", "radio": {"limitPercent": 1.0}}, {"id": "g2", "radio": null}]})
        }
        fn uptime_s(&self) -> u64 {
            1
        }
        fn version(&self) -> String {
            "0.9.99".into()
        }
    }

    fn link(rx: [u64; 2], tx: [u64; 2], kind: &str, first: u64, last: u64) -> Value {
        json!({"rx": rx, "tx": tx, "rx_bytes": 10, "tx_bytes": 20, "kind": kind, "first": first, "last": last})
    }

    #[test]
    fn many_old_links_do_not_grow_the_feed() {
        let now = 10_000_000;
        let mut map = serde_json::Map::new();
        // 5 000 old incoming links, from 5 000 different networks, most of them older than a day.
        for i in 0..5_000u64 {
            let last = if i < 300 { now - 1_000 - i } else { now - 90_000 - i };
            map.insert(format!("tcp in 10.{}.{}.7:{}", i / 250, i % 250, 30_000 + i), link([1, 2], [3, 4], "backbone", 1, last));
        }
        map.insert("serial COM6".into(), link([1, 0], [0, 0], "radio", 1, now - 500_000));
        let snapshot = json!({"links": [{"name": "serial COM6"}]});
        let feed = build(&Links(json!({"links": map}), snapshot), &who(), 0, now);
        let list = feed["links"].as_array().unwrap();
        assert_eq!(list.len(), MAX_LINKS);
        assert_eq!(list[0]["name"], "serial COM6", "the one that is up comes first, however quiet");
        assert_eq!(list[1]["lastPacket"], now - 1_000, "then the newest");
        assert_eq!(list[99]["lastPacket"], now - 1_098);
        assert!(feed.to_string().len() < 200_000, "{}", feed.to_string().len());
        assert_eq!(feed["counts"]["linksKnown"], 5_001);
    }

    #[test]
    fn incoming_links_are_added_together_and_connected_links_are_up() {
        let now = 100_000;
        let telemetry = json!({"links": {
            "tcp in 92.43.75.48:5131": link([3, 1], [1, 0], "backbone", 200, 50_000),
            "tcp in 92.43.75.48:6000": link([2, 0], [0, 5], "backbone", 100, 60_000),
            "tcp in 92.43.75.9:1": link([1, 0], [0, 0], "radio", 300, 99_000),
        }});
        let snapshot = json!({"links": [{"name": "tcp in 92.43.75.48:6000", "caps": {"server": false}}]});
        let feed = build(&Links(telemetry.clone(), snapshot), &who(), 0, now);
        let list = feed["links"].as_array().unwrap();
        assert_eq!(list.len(), 2, "another kind stays its own line: {list:?}");
        let one = &list[0];
        assert_eq!(one["name"], "tcp in 92.43.75.x");
        assert_eq!((&one["rx"], &one["tx"]), (&json!([5, 1]), &json!([1, 5])));
        assert_eq!((one["rxPackets"].as_u64(), one["txPackets"].as_u64(), one["rxBytes"].as_u64(), one["txBytes"].as_u64()), (Some(6), Some(6), Some(20), Some(40)));
        assert_eq!((one["first"].as_u64(), one["lastPacket"].as_u64()), (Some(100), Some(60_000)));
        // Quiet for hours, but still connected.
        assert_eq!((&one["up"], &one["server"], &one["peerTag"]), (&json!(true), &json!(false), &Value::Null));
        assert_eq!((&list[1]["up"], &list[1]["server"]), (&json!(false), &Value::Null));
        // Negative control: without a snapshot the same quiet link is down.
        let feed = build(&Links(telemetry, json!({})), &who(), 0, now);
        assert!(feed["links"].as_array().unwrap().iter().all(|l| l["up"] == false || l["kind"] == "radio"), "{}", feed["links"]);
    }

    const PEER_TAG_VECTOR: &str = "494462a12fb29373";

    #[test]
    fn the_peer_tag_needs_exactly_one_entry_with_the_endpoint() {
        let telemetry = json!({"links": {"tcp out nj01.example:4242": link([1, 0], [1, 0], "backbone", 1, 900), "tcp in nj01.example:4242": link([1, 0], [1, 0], "backbone", 1, 900)}});
        let tag_of = |table: Value| {
            let feed = build(&Links(telemetry.clone(), json!({"links": [], "dht": {"table": table}})), &who(), 0, 1_000);
            let list = feed["links"].as_array().unwrap().clone();
            assert!(list.iter().filter(|l| l["name"] == "tcp in nj01.example").all(|l| l["peerTag"].is_null()), "only outgoing links are tagged: {list:?}");
            list.iter().find(|l| l["name"] == "tcp out nj01.example:4242").unwrap()["peerTag"].clone()
        };
        let entry = json!({"id": "000102030405060708090a0b0c0d0e0f", "ep": "nj01.example:4242"});
        // Worked out outside this code: SHA-256 of "maarse/peer/v1\n" and the bytes 00 to 0f, first 8 bytes.
        assert_eq!(tag_of(json!([entry])), PEER_TAG_VECTOR);
        assert_eq!(tag_of(json!([entry, {"id": "ff0102030405060708090a0b0c0d0e0f", "ep": "nj01.example:4242"}])), Value::Null);
        assert_eq!(tag_of(json!([{"id": "000102030405060708090a0b0c0d0e0f", "ep": "other.example:4242"}])), Value::Null);
    }

    #[test]
    fn nodes_of_the_last_hour_and_the_radio_limit() {
        let telemetry = json!({"nodes": [{"last_seen": 10_000}, {"last_seen": 6_400}, {"last_seen": 6_399}, {}]});
        let feed = build(&Links(telemetry, Value::Null), &who(), 0, 10_000);
        assert_eq!((feed["counts"]["nodesLastHour"].as_u64(), feed["counts"]["nodesHeard"].as_u64()), (Some(2), Some(4)));
        assert_eq!((feed["gateways"][0]["limitPercent"].as_f64(), feed["gateways"][1]["limitPercent"].as_f64()), (Some(1.0), Some(10.0)));
    }

    #[test]
    fn scrub_shortens_addresses_and_leaves_words() {
        assert_eq!(scrub("tcp 1.2.3.4:5555 ok"), "tcp 1.2.3.x:5555 ok");
        assert_eq!(scrub("from 10.0.0.1."), "from 10.0.0.x.");
        assert_eq!(scrub("[2001:db8::1]:4242"), "[ipv6:x]:4242");
        assert_eq!(scrub("serial COM6 v1.2"), "serial COM6 v1.2", "a version is not an address");
        assert_eq!(scrub("Roof gateway"), "Roof gateway");
        assert_eq!(scrub("dead beef cafe"), "dead beef cafe");
    }
}
