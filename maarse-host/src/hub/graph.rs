//! The link graph: each connected backbone (and this server) reports its peer links in the feed; the hub joins the
//! reports into one graph.
//!
//! A circle per backbone, a hollow circle per server that is not in this dashboard, a line per pair. The peer of a link
//! is, first rule that fits: the backbone whose address has the link's `peerTag`; else the only other backbone whose
//! (shortened) host or name fits the link name; else a hollow circle, but only for a server (`server: true`, or an
//! outgoing link where that is not known). An incoming line that no rule names is given to the backbones that report
//! dialling this one, when that is the only reading. Ordinary computers that connect (`server: false`) are only counted. The feed
//! has no delay or error counters for a link, so those are `null` (not zero).

use super::State;
use crate::hubs::feed::{peer_tag, scrub};
use crate::hubs::from_hex;
use serde_json::{Value, json};
use std::collections::{BTreeMap, HashMap};

/// One backbone as the graph is built from it: who it is, its state, the last feed and the rates per link name.
pub struct Input {
    pub id: String,
    pub name: String,
    pub host: String,
    pub address: String,
    pub state: State,
    /// False when the person may not see this backbone: it is used for joining only and drawn without id and name.
    pub visible: bool,
    pub snapshot: Option<Value>,
    pub rates: HashMap<String, (Option<f64>, Option<f64>)>,
}

/// The peer part of a link name such as `tcp 92.43.75.x:4242`: the last word without the port.
pub fn peer_of(link_name: &str) -> String {
    let word = link_name.split_whitespace().last().unwrap_or(link_name);
    match word.rsplit_once(':') {
        Some((host, port)) if !host.is_empty() && port.chars().all(|c| c.is_ascii_digit()) && !port.is_empty() => host.trim_matches(['[', ']']).to_string(),
        _ => word.to_string(),
    }
}

/// Everything one side says about one line (several links between the same two are added together).
struct Report {
    by: String,
    up: bool,
    rx: Option<f64>,
    tx: Option<f64>,
    rx_packets: u64,
    tx_packets: u64,
    kind: String,
    name: String,
}

/// The sum of two rates, where an unknown one is left out.
fn add_rate(a: Option<f64>, b: Option<f64>) -> Option<f64> {
    match (a, b) {
        (Some(a), Some(b)) => Some(a + b),
        (a, b) => a.or(b),
    }
}

/// The graph `{nodes, edges, limits}` from the link reports. Backbones the person may not see are used for joining only; neither their id nor their name is drawn.
pub fn build(inputs: &[Input]) -> Value {
    let hosts: Vec<(String, String)> = inputs.iter().map(|i| (scrub(&i.host).to_ascii_lowercase(), i.name.to_ascii_lowercase())).collect();
    let tags: Vec<Option<String>> = inputs.iter().map(|i| from_hex(&i.address).and_then(|b| <[u8; 16]>::try_from(b).ok()).map(|a| peer_tag(&a))).collect();
    let mut nodes: BTreeMap<String, Value> = BTreeMap::new();
    for i in inputs.iter().filter(|i| i.visible) {
        nodes.insert(i.id.clone(), json!({"id": i.id, "name": i.name, "kind": "backbone", "connected": true, "local": i.id == crate::access::store::LOCAL, "state": i.state.id(), "address": i.address, "computers": 0}));
    }
    let late = |id: &str| inputs.iter().any(|i| i.visible && i.id == id && !matches!(i.state, State::Ok | State::Slow));
    // Which backbone a link leads to: the tag first, else the only other one whose host or name fits.
    let find = |at: usize, link: &Value, peer: &str| -> Option<usize> {
        let by_tag = link["peerTag"].as_str().and_then(|tag| tags.iter().position(|t| t.as_deref() == Some(tag)));
        by_tag.or_else(|| {
            if link["server"].as_bool() == Some(false) {
                return None;
            }
            let lower = peer.to_ascii_lowercase();
            let mut fits = hosts.iter().enumerate().filter(|(i, (host, label))| *i != at && (*host == lower || *label == lower)).map(|(i, _)| i);
            fits.next().filter(|_| fits.next().is_none())
        })
    };
    let links_of = |i: &Input| i.snapshot.as_ref().and_then(|s| s["links"].as_array()).cloned().unwrap_or_default();
    // Who dials whom, as reported by the dialling end while it is up to date: (dialler, dialled).
    let dials: Vec<(usize, usize)> = inputs.iter().enumerate().filter(|(_, i)| i.visible && !late(&i.id)).flat_map(|(at, input)| {
        links_of(input).iter().filter_map(|l| {
            let name = l["name"].as_str()?;
            let to = find(at, l, &peer_of(name))?;
            (l["kind"] == "backbone" && l["up"] == true && name.starts_with("tcp out ") && to != at).then_some((at, to))
        }).collect::<Vec<_>>()
    }).collect();
    let mut edges: BTreeMap<(String, String), Vec<Report>> = BTreeMap::new();
    for (at, input) in inputs.iter().enumerate().filter(|(_, i)| i.visible) {
        let links = links_of(input);
        let mut computers = 0;
        // An incoming line carries no tag, and its address need not fit the name the hub knows the dialler by. When
        // there is exactly one such server line and some backbones say they dial this one without having a line here,
        // that line is them: no hollow circle beside the real line. Anything less clear stays as reported.
        let incoming: Vec<(&str, Option<usize>)> = links.iter().filter(|l| l["kind"] == "backbone" && l["up"] == true && l["server"] == true)
            .filter_map(|l| l["name"].as_str().filter(|n| n.starts_with("tcp in ")).map(|n| (n, find(at, l, &peer_of(n))))).collect();
        let dialers: Vec<usize> = dials.iter().filter(|(_, to)| *to == at).map(|(from, _)| *from).collect();
        let unexplained: Vec<usize> = (0..inputs.len()).filter(|i| dialers.contains(i) && !incoming.iter().any(|(_, f)| *f == Some(*i))).collect();
        let nameless: Vec<&str> = incoming.iter().filter(|(_, f)| f.is_none()).map(|(n, _)| *n).collect();
        let sure = incoming.iter().all(|(_, f)| f.is_none_or(|i| i == at || dialers.contains(&i)));
        let theirs = (sure && nameless.len() == 1 && !unexplained.is_empty() && !late(&input.id)).then(|| nameless[0]);
        for link in links.iter().filter(|l| l["kind"] == "backbone") {
            let Some(name) = link["name"].as_str() else { continue };
            let peer = peer_of(name);
            let lower = peer.to_ascii_lowercase();
            let server = link["server"].as_bool();
            let mut found = find(at, link, &peer);
            if theirs == Some(name) {
                // Several share the line: their own reports draw their lines, its counts belong to none of them alone.
                match unexplained[..] {
                    [only] => found = Some(only),
                    _ => continue,
                }
            }
            if found == Some(at) {
                continue;
            }
            let peer_id = match found.map(|i| &inputs[i]).filter(|i| i.visible) {
                Some(other) => other.id.clone(),
                None => {
                    if server == Some(false) {
                        computers += usize::from(link["up"] == true);
                        continue;
                    }
                    if found.is_none() && server.is_none() && !name.starts_with("tcp out ") {
                        continue;
                    }
                    let id = format!("peer:{lower}");
                    nodes.entry(id.clone()).or_insert_with(|| json!({"id": id, "name": peer, "kind": "peer", "connected": false, "state": null, "address": null}));
                    id
                }
            };
            let (rx, tx) = input.rates.get(name).copied().unwrap_or((None, None));
            let report = Report {
                by: input.id.clone(), up: link["up"] == true, rx, tx, rx_packets: link["rxPackets"].as_u64().unwrap_or(0), tx_packets: link["txPackets"].as_u64().unwrap_or(0),
                kind: "backbone".into(), name: name.to_string(),
            };
            let key = if input.id <= peer_id { (input.id.clone(), peer_id) } else { (peer_id, input.id.clone()) };
            let reports = edges.entry(key).or_default();
            match reports.iter_mut().find(|r| r.by == report.by) {
                Some(sum) => {
                    sum.up |= report.up;
                    sum.rx = add_rate(sum.rx, report.rx);
                    sum.tx = add_rate(sum.tx, report.tx);
                    sum.rx_packets = sum.rx_packets.saturating_add(report.rx_packets);
                    sum.tx_packets = sum.tx_packets.saturating_add(report.tx_packets);
                }
                None => reports.push(report),
            }
        }
        if let Some(node) = nodes.get_mut(&input.id) {
            node["computers"] = json!(computers);
        }
    }
    let edge_list: Vec<Value> = edges.into_iter().map(|((a, b), reports)| {
        // Traffic from a to b: a's own transmit rate, else what b received.
        let from = |side: &str, want_tx: bool| -> Option<f64> { reports.iter().find(|r| r.by == side).and_then(|r| if want_tx { r.tx } else { r.rx }) };
        let a_to_b = from(&a, true).or_else(|| from(&b, false));
        let b_to_a = from(&a, false).or_else(|| from(&b, true));
        let up = reports.iter().all(|r| r.up);
        let disagree = reports.len() > 1 && reports.iter().any(|r| r.up != reports[0].up);
        json!({
            "a": a, "b": b, "up": up, "disagree": disagree, "stale": late(&a) || late(&b), "aToB": a_to_b, "bToA": b_to_a, "delayMs": null, "errors": null,
            "reports": reports.iter().map(|r| json!({"by": r.by, "up": r.up, "rxPerMin": r.rx, "txPerMin": r.tx, "rxPackets": r.rx_packets, "txPackets": r.tx_packets, "kind": r.kind, "name": r.name})).collect::<Vec<_>>(),
        })
    }).collect();
    json!({"nodes": nodes.into_values().collect::<Vec<_>>(), "edges": edge_list, "limits": "The feed carries no delay or error counters per link yet; they are null, not zero."})
}

#[cfg(test)]
mod tests {
    use super::*;

    fn input(id: &str, host: &str, links: Value, rates: &[(&str, f64, f64)]) -> Input {
        Input {
            id: id.into(), name: id.into(), host: host.into(), address: "0".repeat(32), state: State::Ok, visible: true,
            snapshot: Some(json!({"links": links})), rates: rates.iter().map(|(n, rx, tx)| (n.to_string(), (Some(*rx), Some(*tx)))).collect(),
        }
    }

    fn pairs(g: &Value) -> Vec<(String, String)> {
        g["edges"].as_array().unwrap().iter().map(|e| (e["a"].as_str().unwrap().to_string(), e["b"].as_str().unwrap().to_string())).collect()
    }

    #[test]
    fn peers_are_found_by_the_address_in_the_link_name() {
        assert_eq!(peer_of("tcp 92.43.75.x:4242"), "92.43.75.x");
        assert_eq!(peer_of("tcp backbone.example.org:4242"), "backbone.example.org");
        assert_eq!(peer_of("serial COM6"), "COM6");
    }

    #[test]
    fn two_reports_of_one_link_become_one_edge_and_unknown_peers_are_hollow() {
        let a = input("a", "10.0.0.1", json!([
            {"name": "tcp out 10.0.0.x:4242", "kind": "backbone", "up": true, "rxPackets": 5, "txPackets": 9},
            {"name": "tcp out 203.0.113.x:4242", "kind": "backbone", "up": true, "rxPackets": 1, "txPackets": 1},
            {"name": "serial COM6", "kind": "radio", "up": true}
        ]), &[("tcp out 10.0.0.x:4242", 2.0, 4.0)]);
        // b's host is shortened the same way as the peer name in a's link.
        let b = input("b", "10.0.0.7", json!([{"name": "tcp in 10.0.0.x", "kind": "backbone", "up": false, "server": true, "rxPackets": 1, "txPackets": 1}]), &[]);
        let g = build(&[a, b]);
        let nodes = g["nodes"].as_array().unwrap();
        assert_eq!(nodes.len(), 3);
        assert!(nodes.iter().any(|n| n["kind"] == "peer" && n["connected"] == false && n["name"] == "203.0.113.x"));
        let edges = g["edges"].as_array().unwrap();
        assert_eq!(edges.len(), 2, "the radio link is not a backbone link");
        let ab = edges.iter().find(|e| e["a"] == "a" && e["b"] == "b").unwrap();
        assert_eq!(ab["reports"].as_array().unwrap().len(), 2, "both ends reported");
        assert_eq!((&ab["disagree"], &ab["up"], &ab["stale"]), (&json!(true), &json!(false), &json!(false)));
        assert_eq!((ab["aToB"].as_f64(), ab["bToA"].as_f64()), (Some(4.0), Some(2.0)));
        assert!(ab["delayMs"].is_null() && ab["errors"].is_null());
    }

    #[test]
    fn two_backbones_on_one_network_are_not_mixed_up() {
        let address = |n: u8| crate::hubs::hex(&[n; 16]);
        let make = |links: Value| {
            let a = input("a", "192.0.2.1", links, &[]);
            let mut b = input("b", "10.0.0.5", json!([]), &[]);
            let mut c = input("c", "10.0.0.9", json!([]), &[]);
            (b.address, c.address) = (address(2), address(3));
            build(&[a, b, c])
        };
        let link = |extra: Value| {
            let mut l = json!({"name": "tcp out 10.0.0.x:4242", "kind": "backbone", "up": true, "server": true});
            l.as_object_mut().unwrap().extend(extra.as_object().unwrap().clone());
            l
        };
        // With the tag: the right one of the two, whichever it is.
        for (n, id) in [(2u8, "b"), (3, "c")] {
            let g = make(json!([link(json!({"peerTag": peer_tag(&[n; 16])}))]));
            assert_eq!(pairs(&g), vec![("a".to_string(), id.to_string())], "{g}");
        }
        // Without: the address fits both, so no line to either.
        let g = make(json!([link(json!({}))]));
        assert_eq!(pairs(&g), vec![("a".to_string(), "peer:10.0.0.x".to_string())], "{g}");
        // Two links between the same two are one line with the rates added.
        let mut a = input("a", "192.0.2.1", json!([link(json!({})), {"name": "tcp in 10.0.0.x", "kind": "backbone", "up": false, "server": true}]), &[("tcp out 10.0.0.x:4242", 1.0, 2.0), ("tcp in 10.0.0.x", 3.0, 4.0)]);
        a.visible = true;
        let g = build(&[a, input("b", "10.0.0.5", json!([]), &[])]);
        assert_eq!(g["edges"].as_array().unwrap().len(), 1);
        assert_eq!((g["edges"][0]["aToB"].as_f64(), g["edges"][0]["bToA"].as_f64(), &g["edges"][0]["up"]), (Some(6.0), Some(4.0), &json!(true)));
    }

    #[test]
    fn an_incoming_link_from_a_backbone_known_by_another_name_is_not_a_second_circle() {
        let address = |n: u8| crate::hubs::hex(&[n; 16]);
        let incoming = |from: &str| json!({"name": format!("tcp in {from}"), "kind": "backbone", "up": true, "server": true, "rxPackets": 3, "txPackets": 2});
        let out = json!([{"name": "tcp out 192.0.2.x:4242", "kind": "backbone", "up": true, "server": true, "peerTag": peer_tag(&[1; 16])}]);
        let make = |a_links: Value, c_links: &Value| {
            let mut a = input("a", "hub.example", a_links, &[]);
            let mut b = input("b", "bb.example", out.clone(), &[]);
            let mut c = input("c", "cc.example", c_links.clone(), &[]);
            (a.address, b.address, c.address) = (address(1), address(2), address(3));
            build(&[a, b, c])
        };
        let ab = ("a".to_string(), "b".to_string());
        let none = json!([]);
        let g = make(json!([incoming("203.0.113.x")]), &none);
        assert_eq!(pairs(&g), vec![ab.clone()], "{g}");
        assert_eq!(g["edges"][0]["reports"].as_array().unwrap().len(), 2, "both ends");
        // Two diallers behind one shortened address: their own reports draw the lines.
        let g = make(json!([incoming("203.0.113.x")]), &out);
        assert_eq!(pairs(&g), vec![ab.clone(), ("a".to_string(), "c".to_string())], "{g}");
        // Two unnamed lines: which is which is not known, so both stay.
        let g = make(json!([incoming("203.0.113.x"), incoming("198.51.100.x")]), &none);
        assert_eq!(g["edges"].as_array().unwrap().len(), 3, "{g}");
        // Nobody says it dials this server: a real outsider.
        let g = build(&[input("a", "hub.example", json!([incoming("203.0.113.x")]), &[])]);
        assert_eq!(pairs(&g), vec![("a".to_string(), "peer:203.0.113.x".to_string())], "{g}");
    }

    #[test]
    fn a_computer_gives_no_circle_and_is_counted() {
        let links = |server: bool| json!([{"name": "tcp in 10.0.0.x", "kind": "backbone", "up": true, "server": server}]);
        // Also when a backbone is on the same network as the computer.
        let g = build(&[input("a", "192.0.2.1", links(false), &[]), input("b", "10.0.0.5", json!([]), &[])]);
        assert_eq!((g["nodes"].as_array().unwrap().len(), g["edges"].as_array().unwrap().len()), (2, 0), "{g}");
        assert_eq!(g["nodes"][0]["computers"], 1);
        // Control: the same link from a server is a line.
        let g = build(&[input("a", "192.0.2.1", links(true), &[]), input("b", "10.0.0.5", json!([]), &[])]);
        assert_eq!(pairs(&g), vec![("a".to_string(), "b".to_string())]);
    }

    #[test]
    fn a_hidden_backbone_is_a_hollow_circle_without_its_name_and_a_late_end_makes_the_line_stale() {
        let link = json!([{"name": "tcp out 10.0.0.x:4242", "kind": "backbone", "up": true, "server": true}]);
        let mut b = input("secretid", "10.0.0.5", json!([]), &[]);
        b.name = "Secret name".into();
        b.visible = false;
        let g = build(&[input("a", "192.0.2.1", link.clone(), &[]), b]);
        assert!(!g.to_string().contains("secretid") && !g.to_string().contains("Secret name"), "{g}");
        assert_eq!(pairs(&g), vec![("a".to_string(), "peer:10.0.0.x".to_string())]);
        let mut b = input("b", "10.0.0.5", json!([]), &[]);
        b.state = State::NotReached;
        let g = build(&[input("a", "192.0.2.1", link, &[]), b]);
        assert_eq!(g["edges"][0]["stale"], true);
    }

    #[test]
    fn a_backbone_without_a_snapshot_has_no_edges_and_nothing_is_invented() {
        let mut a = input("a", "10.0.0.1", json!([]), &[]);
        a.snapshot = None;
        a.state = State::NotReached;
        let g = build(&[a]);
        assert_eq!(g["edges"].as_array().unwrap().len(), 0);
        assert_eq!(g["nodes"][0]["state"], "not_reached");
    }
}
