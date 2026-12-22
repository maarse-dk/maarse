//! Tests of the on-demand reads against the real server code (real TLS on 127.0.0.1, real pairing, real signed
//! answers), with scripted data on the backbone.

use super::*;
use crate::hub::api::api_at;
use crate::hubs::Ceiling;
use crate::hubs::commands::tests::{ADDRESS, Double};
use crate::hubs::feed::FeedSource;
use crate::hubs::server::Service;
use ed25519_dalek::{Signer, SigningKey};
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};

const NOW: u64 = 1_000;
const OTHER: &str = "ffeeddccbbaa99887766554433221100";
const PLANTED: &str = "Planted-node-name";

/// What the scripted backbone holds, and how often it was asked.
#[derive(Default)]
struct Data {
    telemetry_calls: AtomicU64,
    /// Milliseconds the telemetry takes.
    slow_ms: AtomicU64,
    /// Numbers of the events in the ring.
    events: Mutex<Vec<u64>>,
    session: Mutex<String>,
}

#[derive(Clone)]
struct Named(Arc<Data>);

impl FeedSource for Named {
    fn telemetry(&self) -> Value {
        self.0.telemetry_calls.fetch_add(1, Ordering::SeqCst);
        std::thread::sleep(Duration::from_millis(self.0.slow_ms.load(Ordering::SeqCst)));
        let now = crate::audit::unix_now();
        json!({"nodes": [{"addr": ADDRESS, "name": PLANTED, "role": "node", "last_seen": now}], "journeys": [], "minutes": [], "links": {}})
    }
    fn events(&self, session: &str, since: u64, _kinds: &[&str], limit: usize, first: usize) -> crate::debug::EventPage {
        let current = self.0.session.lock().unwrap().clone();
        let all = self.0.events.lock().unwrap().clone();
        let since = if session == current { since } else { 0 };
        let newer: Vec<u64> = all.iter().copied().filter(|s| *s > since).collect();
        let limit = if since == 0 { limit.min(first) } else { limit };
        let lines = newer.iter().skip(newer.len().saturating_sub(limit)).map(|s| json!({"seq": s, "wall": 1, "kind": "mail", "op": PLANTED}).to_string()).collect::<Vec<_>>();
        let skipped = if since == 0 { 0 } else { (newer.len() - lines.len()) as u64 };
        crate::debug::EventPage { session: current, next: all.last().copied().unwrap_or(0), total: all.len(), matched: newer.len(), skipped, lines }
    }
    fn gateways(&self) -> Value {
        json!({"gateways": [{"id": "g1", "name": "Roof", "gatewayConnected": true, "workerConnected": true, "radio": null}]})
    }
    fn uptime_s(&self) -> u64 {
        42
    }
    fn version(&self) -> String {
        "0.9.99".into()
    }
}

struct Backbone {
    service: Arc<Service>,
    data: Arc<Data>,
    id: String,
}

struct World {
    hub: Arc<Hub>,
    dir: PathBuf,
    a: Backbone,
    b: Backbone,
}

fn folder(name: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!("maarse-p4-{name}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    dir
}

fn world(test: &str) -> World {
    let dir = folder(&format!("{test}-hub"));
    let hub = Hub::open(&dir);
    let connect = |name: &str, seed: u8, address: &str| {
        let data = Arc::new(Data::default());
        *data.session.lock().unwrap() = "one".into();
        let service = Arc::new(Service::new(&folder(&format!("{test}-{name}")), Box::new(Named(data.clone())), Box::new(Double::default()), [seed; 32], address, Some("127.0.0.1:0".parse().unwrap()), None));
        let code = service.create_pairing_code("localhost", name, "morgan", crate::audit::unix_now()).unwrap().0;
        let id = hub.connect(&code, None, "d", NOW).unwrap()["id"].as_str().unwrap().to_string();
        Backbone { service, data, id }
    };
    let a = connect("north", 41, ADDRESS);
    let b = connect("south", 42, OTHER);
    World { hub, dir, a, b }
}

/// A group with exactly these rows at view (and, for the remote rows, change).
fn group(dir: &std::path::Path, id: &str, view: &[&str], change: &[&str]) {
    let mut store = crate::access::load(dir);
    let cells = view.iter().map(|r| (r.to_string(), Level::View)).chain(change.iter().map(|r| (r.to_string(), Level::Change))).collect();
    store.groups.push(crate::access::store::Group { id: id.into(), name: id.into(), cells });
    std::fs::write(dir.join(crate::access::FILE), serde_json::to_string(&store).unwrap()).unwrap();
}

fn person(dir: &std::path::Path, login: &str, groups: &[(&str, &str)]) -> Caller {
    let assignments: Vec<crate::accounts::GroupAssignment> = groups.iter().map(|(b, g)| crate::accounts::GroupAssignment { backbone: (*b).into(), group: (*g).into() }).collect();
    let account = crate::accounts::instance(dir).create_account(login, login, "a long test password 1", assignments.clone()).unwrap();
    let local: Vec<crate::access::store::Assignment> = assignments.into_iter().map(|g| crate::access::store::Assignment { backbone: g.backbone, group: g.group }).collect();
    let levels = crate::access::load(dir).levels_for(&local, "local");
    Caller { kind: Kind::Session, account, login: login.into(), levels, last_second_factor_at: NOW, ip: "198.51.100.4".into() }
}

/// The accounts are one per process: hold the lock the access tests hold.
fn guard() -> MutexGuard<'static, ()> {
    crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner())
}

fn post(w: &World, who: &Caller, id: &str, table: &str, args: Value, now: u64) -> (u16, Value) {
    let body = json!({"id": id, "table": table, "args": args}).to_string();
    api_at(&w.hub, "POST", "/api/connected/read", "", body.as_bytes(), who, now)
}

fn calls(b: &Backbone) -> u64 {
    b.data.telemetry_calls.load(Ordering::SeqCst)
}

#[test]
fn rights_are_asked_per_backbone_and_before_every_use() {
    let _guard = guard();
    let w = world("rights");
    let (a, b) = (w.a.id.clone(), w.b.id.clone());
    group(&w.dir, "net", &["backbones", "network"], &[]);
    let net = person(&w.dir, "net", &[("local", "viewer"), (a.as_str(), "net")]);
    let (status, nodes) = post(&w, &net, &a, "nodes", json!({}), NOW);
    assert_eq!((status, nodes["ok"].as_bool(), nodes["items"][0]["name"].as_str(), nodes["items"][0]["id"].as_str()), (200, Some(true), Some(PLANTED), Some(&ADDRESS[..8])), "{nodes}");
    assert_eq!((nodes["stale"].as_bool(), nodes["ageS"].as_u64(), nodes["total"].as_u64()), (Some(false), Some(0), Some(1)));
    for table in ["events", "journeys"] {
        assert_eq!(post(&w, &net, &a, table, json!({}), NOW).0, 403, "{table}");
    }
    for id in [b.as_str(), "local", "bb000000"] {
        let (status, answer) = post(&w, &net, id, "nodes", json!({}), NOW);
        assert_eq!((status, answer["code"].as_str()), (404, Some("no_backbone")), "{id}");
    }
    // Owner of the hub alone does not open a connected backbone.
    let owner_here = person(&w.dir, "here", &[("local", "owner")]);
    assert_eq!(post(&w, &owner_here, &a, "nodes", json!({}), NOW).0, 404);
    // The kept answer of the allowed person is there, and is not given to one who is not.
    assert_eq!(w.hub.reads.held(&a), 1);
    group(&w.dir, "traffic", &["backbones", "traffic"], &[]);
    let traffic = person(&w.dir, "traffic", &[("local", "viewer"), (a.as_str(), "traffic")]);
    let (status, answer) = post(&w, &traffic, &a, "nodes", json!({}), NOW);
    assert_eq!(status, 403);
    assert!(!answer.to_string().contains(PLANTED));
    // Control: the same person does get the table of their row.
    assert_eq!(post(&w, &traffic, &a, "events", json!({}), NOW).1["ok"], true);
    // A token is refused whatever it holds; bad requests are not sent on.
    let mut token = person(&w.dir, "boss", &[("*", "owner")]);
    let boss = token.clone();
    token.kind = Kind::Token;
    let (status, answer) = post(&w, &token, &a, "nodes", json!({}), NOW);
    assert_eq!((status, answer["code"].as_str()), (403, Some("token_cannot")));
    assert_eq!(post(&w, &boss, &a, "secrets", json!({}), NOW).1["code"], "unknown_table");
    assert_eq!(post(&w, &boss, &a, "nodes", json!({"limit": 0}), NOW).1["code"], "bad_args");
    assert_eq!(post(&w, &boss, &a, "nodes", json!({"all": true}), NOW).1["code"], "bad_args");
}

#[test]
fn only_a_signed_answer_to_this_request_counts_and_extra_fields_are_removed() {
    let key = SigningKey::from_bytes(&[9; 32]);
    let pinned = crate::hubs::hex(&key.verifying_key().to_bytes());
    let envelope = |signer: &SigningKey, table: &str, nonce: &str| {
        let payload = json!({"v": 1, "kind": "maarse-hub-read", "table": table, "credential": "c1", "nonce": nonce, "time": 1, "total": 1, "matched": 1, "truncated": false,
            "items": [{"id": ADDRESS, "name": "x 92.43.75.9", "owner": "SECRET", "lat": "55.6761"}, "not an object"]})
        .to_string();
        let mut bytes = READ_DOMAIN.to_vec();
        bytes.extend_from_slice(payload.as_bytes());
        json!({"payload": payload, "sig": crate::hubs::hex(&signer.sign(&bytes).to_bytes()), "signer": crate::hubs::hex(&signer.verifying_key().to_bytes())})
    };
    let check = |e: &Value| accept(e, &pinned, "c1", "nodes", "abcdefgh", 500);
    let good = check(&envelope(&key, "nodes", "abcdefgh")).ok().unwrap();
    assert_eq!(good.items.len(), 1);
    let text = Value::Array(good.items).to_string();
    assert!(!text.contains("SECRET") && !text.contains("55.6761") && !text.contains("92.43.75") && !text.contains(ADDRESS), "{text}");
    let code = |e: &Value| check(e).err().map(|f| f.code);
    assert_eq!(code(&envelope(&SigningKey::from_bytes(&[8; 32]), "nodes", "abcdefgh")).as_deref(), Some("signature"));
    assert_eq!(code(&envelope(&key, "nodes", "oldnonce1")).as_deref(), Some("bad_answer"));
    assert_eq!(code(&envelope(&key, "journeys", "abcdefgh")).as_deref(), Some("bad_answer"));
    assert!(accept(&envelope(&key, "nodes", "abcdefgh"), &pinned, "c2", "nodes", "abcdefgh", 500).is_err());
}

#[test]
fn two_people_give_one_request_and_a_silent_backbone_ends_in_time() {
    let _guard = guard();
    let w = world("once");
    let a = w.a.id.clone();
    let boss = person(&w.dir, "boss", &[("*", "owner")]);
    w.a.data.slow_ms.store(600, Ordering::SeqCst);
    let before = calls(&w.a);
    std::thread::scope(|s| {
        let both: Vec<_> = (0..2).map(|_| s.spawn(|| post(&w, &boss, &a, "nodes", json!({}), NOW).1)).collect();
        for one in both {
            assert_eq!(one.join().unwrap()["items"][0]["name"], PLANTED);
        }
    });
    assert_eq!(calls(&w.a) - before, 1);
    // Control: a kept answer is used for 30 seconds, then the backbone is asked again.
    let at = post(&w, &boss, &a, "nodes", json!({}), NOW).1["fetched"].as_u64().unwrap();
    assert_eq!(post(&w, &boss, &a, "nodes", json!({}), at + 29).1["ageS"], 29);
    assert_eq!(calls(&w.a) - before, 1);
    w.a.data.slow_ms.store(0, Ordering::SeqCst);
    assert_eq!(post(&w, &boss, &a, "nodes", json!({}), at + 30).1["ageS"], 0);
    assert_eq!(calls(&w.a) - before, 2);
    // An answer that never comes: the kept one, marked stale, and nothing for a question never asked before.
    w.a.data.slow_ms.store(25_000, Ordering::SeqCst);
    let started = Instant::now();
    std::thread::scope(|s| {
        let kept = s.spawn(|| post(&w, &boss, &a, "nodes", json!({}), NOW + 100).1);
        std::thread::sleep(Duration::from_millis(200));
        let second = s.spawn(|| post(&w, &boss, &a, "nodes", json!({}), NOW + 100).1);
        for one in [kept.join().unwrap(), second.join().unwrap()] {
            assert_eq!((one["ok"].as_bool(), one["stale"].as_bool(), one["problem"]["code"].as_str()), (Some(true), Some(true), Some("timeout")), "{one}");
        }
    });
    let took = started.elapsed();
    assert!(took >= Duration::from_secs(9) && took < Duration::from_secs(14), "{took:?}");
}

#[test]
fn events_are_shared_and_nothing_goes_missing_silently() {
    let _guard = guard();
    let w = world("events");
    let a = w.a.id.clone();
    let boss = person(&w.dir, "boss", &[("*", "owner")]);
    *w.a.data.events.lock().unwrap() = (1..=250).collect();
    let first = post(&w, &boss, &a, "events", json!({}), NOW).1;
    let seqs = |v: &Value| v["items"].as_array().unwrap().iter().map(|e| e["seq"].as_u64().unwrap()).collect::<Vec<_>>();
    assert_eq!((seqs(&first).len(), first["next"].as_u64(), first["skipped"].as_u64(), first["session"].as_str()), (200, Some(250), Some(0), Some("one")), "{first}");
    // 400 new ones: the backbone sends the newest 300, and the 100 that are not sent are counted.
    w.a.data.events.lock().unwrap().extend(251..=650);
    let next = post(&w, &boss, &a, "events", json!({"session": "one", "since": 250}), NOW + 20).1;
    assert_eq!((seqs(&next).first().copied(), seqs(&next).len(), next["skipped"].as_u64(), next["next"].as_u64()), (Some(351), 300, Some(100), Some(650)), "{next}");
    // A second person, further on and within 3 s: from the ring, with their own point.
    let at = next["fetched"].as_u64().unwrap();
    let near = post(&w, &boss, &a, "events", json!({"session": "one", "since": 645, "limit": 3}), at + 1).1;
    assert_eq!((seqs(&near), near["skipped"].as_u64(), near["ageS"].as_u64()), (vec![648, 649, 650], Some(2), Some(1)));
    // The backbone restarted: everybody starts again.
    *w.a.data.session.lock().unwrap() = "two".into();
    *w.a.data.events.lock().unwrap() = (1..=5).collect();
    let again = post(&w, &boss, &a, "events", json!({"session": "one", "since": 650}), NOW + 40).1;
    assert_eq!((again["session"].as_str(), seqs(&again)), (Some("two"), vec![1, 2, 3, 4, 5]), "{again}");
}

#[test]
fn a_refusal_disconnect_or_silence_empties_what_was_kept_and_nothing_reaches_the_disk() {
    let _guard = guard();
    let w = world("empty");
    let (a, b) = (w.a.id.clone(), w.b.id.clone());
    let boss = person(&w.dir, "boss", &[("*", "owner")]);
    let fill = |id: &str, now: u64| {
        for table in ["nodes", "events"] {
            assert_eq!(post(&w, &boss, id, table, json!({}), now).1["ok"], true);
        }
    };
    w.a.data.events.lock().unwrap().extend([1, 2]);
    fill(&a, NOW);
    fill(&b, NOW);
    w.hub.save_histories(NOW, true);
    // No file of the hub holds anything that was read; the control shows that the scan finds what is there.
    let found = |needle: &str| {
        fn scan(dir: &std::path::Path, needle: &str) -> bool {
            std::fs::read_dir(dir).unwrap().flatten().any(|e| if e.path().is_dir() { scan(&e.path(), needle) } else { String::from_utf8_lossy(&std::fs::read(e.path()).unwrap()).contains(needle) })
        }
        scan(&w.dir, needle)
    };
    assert!(found("north"), "control");
    assert!(!found(PLANTED));
    // Ten minutes without a reader.
    w.hub.reads.sweep(NOW + 599);
    assert_eq!(w.hub.reads.held(&a), 2);
    w.hub.reads.sweep(NOW + 600);
    assert_eq!((w.hub.reads.held(&a), w.hub.reads.held(&b)), (0, 0));
    // Revoked, found by a read: no old answer, and the next pull is due at once.
    fill(&a, NOW);
    let seen = w.a.service.hubs.list(crate::audit::unix_now());
    w.a.service.hubs.revoke(&seen[0].id, crate::audit::unix_now()).unwrap();
    let answer = post(&w, &boss, &a, "nodes", json!({}), NOW + 60).1;
    assert_eq!((answer["ok"].as_bool(), answer["code"].as_str()), (Some(false), Some("revoked")), "{answer}");
    assert!(!answer.to_string().contains(PLANTED));
    assert_eq!(w.hub.reads.held(&a), 0);
    assert_eq!(w.hub.lock().live[&a].next_due, 0);
    // Paused, found by the puller: emptied at once.
    fill(&b, NOW);
    let seen = w.b.service.hubs.list(crate::audit::unix_now());
    w.b.service.hubs.set_ceiling(&seen[0].id, Ceiling::None, None, crate::audit::unix_now()).unwrap();
    assert!(w.hub.pull(&b, NOW + 1).is_err());
    assert_eq!(w.hub.reads.held(&b), 0);
    assert_eq!(post(&w, &boss, &b, "nodes", json!({}), NOW + 1).1["code"], "paused");
    // Not reached: the kept answer with its age, else the reason.
    w.b.service.hubs.set_ceiling(&seen[0].id, Ceiling::Read, None, crate::audit::unix_now()).unwrap();
    w.hub.pull(&b, NOW + 2).unwrap();
    fill(&b, NOW + 2);
    let calls_before = calls(&w.b);
    let at = post(&w, &boss, &b, "nodes", json!({}), NOW + 2).1["fetched"].as_u64().unwrap();
    let old = post(&w, &boss, &b, "nodes", json!({}), NOW + 2 + 601).1;
    assert_eq!((old["ok"].as_bool(), old["stale"].as_bool(), old["problem"]["code"].as_str(), old["ageS"].as_u64()), (Some(true), Some(true), Some("not_reached"), Some(NOW + 2 + 601 - at)), "{old}");
    let none = post(&w, &boss, &b, "journeys", json!({}), NOW + 2 + 601).1;
    assert_eq!((none["ok"].as_bool(), none["code"].as_str()), (Some(false), Some("not_reached")));
    assert_eq!(calls(&w.b), calls_before);
    w.hub.disconnect(&b);
    assert_eq!(w.hub.reads.held(&b), 0);
}

#[test]
fn whoever_may_control_a_gateway_without_overview_gets_ids_and_names_only() {
    let _guard = guard();
    let w = world("gateways");
    let a = w.a.id.clone();
    group(&w.dir, "remote", &["backbones", "gateway_terminal"], &["gateway_terminal", "remote_terminal"]);
    group(&w.dir, "list", &["backbones"], &[]);
    let view = |who: &Caller| api_at(&w.hub, "GET", "/api/connected/backbones", "", b"", who, NOW).1["backbones"][0].clone();
    let remote = view(&person(&w.dir, "remote", &[("local", "viewer"), (a.as_str(), "remote")]));
    assert_eq!(remote["gateways"], json!({"list": [{"id": "g1", "name": "Roof"}]}), "{remote}");
    for key in ["now", "counts", "delivery", "alarms"] {
        assert!(remote[key].is_null(), "{key}");
    }
    // Without a right to control a gateway there: nothing. With overview: everything.
    assert!(view(&person(&w.dir, "list", &[("local", "viewer"), (a.as_str(), "list")]))["gateways"].is_null());
    assert_eq!(view(&person(&w.dir, "boss", &[("*", "owner")]))["gateways"]["list"][0]["up"], true);
}

/// F7e: how much was not sent is the other backbone's word; it cannot overflow.
#[test]
fn f7e_skipped_numbers_from_another_backbone_cannot_overflow() {
    let reply = |next, skipped| Reply { total: 0, matched: 0, truncated: false, items: Vec::new(), session: "s".into(), next, skipped };
    let mut ring = Ring::new("s", 1, reply(5, u64::MAX));
    ring.add(reply(9, u64::MAX));
    let served = ring.serve("s", 1, 10);
    assert_eq!((served.skipped, served.matched), (u64::MAX, u64::MAX));
    let mut ring = Ring::new("s", 1, reply(5, 3));
    ring.add(reply(9, 4));
    assert_eq!(ring.serve("s", 1, 10).skipped, 7, "control");
}
