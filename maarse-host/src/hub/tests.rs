//! Tests of the hub against the real server code of work package 3A, in one process: real TLS on 127.0.0.1, the real
//! pairing, the real signed feed. The data the backbone offers comes from a scripted source so gaps can be made.

use super::*;
use crate::hubs::commands::tests::{ADDRESS, Double};
use crate::hubs::feed::FeedSource;
use crate::hubs::server::Service;
use crate::hubs::Ceiling;

/// What a backbone reports: minutes `(t, rx)`, a version, and a fixed set of links.
#[derive(Clone)]
struct Script {
    minutes: Arc<Mutex<Vec<(u64, u64)>>>,
    version: Arc<Mutex<String>>,
    link_rx: Arc<Mutex<u64>>,
}

impl Script {
    fn new(minutes: &[(u64, u64)]) -> Script {
        Script { minutes: Arc::new(Mutex::new(minutes.to_vec())), version: Arc::new(Mutex::new("0.9.99".into())), link_rx: Arc::new(Mutex::new(100)) }
    }
}

impl FeedSource for Script {
    fn telemetry(&self) -> Value {
        let minutes: Vec<Value> = self.minutes.lock().unwrap().iter().map(|(t, rx)| json!({"t": t, "rx": rx, "tx": 1, "nodes": 7})).collect();
        let rx = *self.link_rx.lock().unwrap();
        json!({"started": 1, "types": ["data"], "minutes": minutes, "nodes": [], "links": {
            "tcp out 92.43.75.201:4242": {"rx": [rx, 0, 0], "tx": [rx / 2, 0, 0], "rx_bytes": 1, "tx_bytes": 1, "kind": "backbone", "first": 1, "last": 9_999_999_999u64}
        }})
    }
    fn gateways(&self) -> Value {
        json!({"gateways": []})
    }
    fn uptime_s(&self) -> u64 {
        42
    }
    fn version(&self) -> String {
        self.version.lock().unwrap().clone()
    }
}

struct Backbone {
    service: Arc<Service>,
    script: Script,
    dir: PathBuf,
}

fn backbone(name: &str, seed: u8, address: &str, minutes: &[(u64, u64)]) -> Backbone {
    let dir = std::env::temp_dir().join(format!("maarse-hub3b-{name}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    let script = Script::new(minutes);
    let service = Arc::new(Service::new(&dir, Box::new(script.clone()), Box::new(Double::default()), [seed; 32], address, Some("127.0.0.1:0".parse().unwrap()), None));
    Backbone { service, script, dir }
}

impl Backbone {
    fn code(&self, name: &str) -> String {
        self.service.create_pairing_code("localhost", name, "morgan", unix_now()).unwrap().0
    }
}

fn hub_in(name: &str) -> (Arc<Hub>, PathBuf) {
    let dir = std::env::temp_dir().join(format!("maarse-hub3b-hub-{name}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    (Hub::open(&dir), dir)
}

const NOW: u64 = 1_000;

/// A signed-in person with these groups (backbone, group), with a fresh 2FA code. The account is real, in the hub's
/// data folder, because the routes ask the accounts what the person may do on each backbone.
fn person(dir: &std::path::Path, login: &str, groups: &[(&str, &str)]) -> crate::access::Caller {
    let assignments: Vec<crate::accounts::GroupAssignment> = groups.iter().map(|(b, g)| crate::accounts::GroupAssignment { backbone: (*b).into(), group: (*g).into() }).collect();
    let account = crate::accounts::instance(dir).create_account(login, login, "a long test password 1", assignments.clone()).unwrap();
    let local: Vec<crate::access::store::Assignment> = assignments.into_iter().map(|g| crate::access::store::Assignment { backbone: g.backbone, group: g.group }).collect();
    let levels = crate::access::load(dir).levels_for(&local, "local");
    crate::access::Caller { kind: crate::access::Kind::Session, account, login: login.into(), levels, last_second_factor_at: NOW, ip: "198.51.100.4".into() }
}

fn owner(dir: &std::path::Path) -> crate::access::Caller {
    person(dir, "morgan", &[("*", "owner")])
}
const OTHER: &str = "ffeeddccbbaa99887766554433221100";

fn rows(hub: &Hub, only: Option<&str>, minutes: u64, now: u64) -> Vec<(u64, u64)> {
    let series = hub.series(only, minutes, now).unwrap();
    series["combined"]["rows"].as_array().unwrap().iter().map(|r| (r["t"].as_u64().unwrap(), r["rx"].as_u64().unwrap())).collect()
}

#[test]
fn state_follows_the_age_of_the_last_good_answer() {
    let none: Option<&Problem> = None;
    assert_eq!(state_of(1_000, None, none), State::Connecting);
    assert_eq!(state_of(1_000, Some(1_000 - 119), none), State::Ok);
    assert_eq!(state_of(1_000, Some(1_000 - 120), none), State::Slow);
    assert_eq!(state_of(1_000, Some(1_000 - 599), none), State::Slow);
    assert_eq!(state_of(1_000, Some(1_000 - 600), none), State::NotReached);
    // A failed try alone does not turn a fresh backbone red, but never having answered for 10 minutes does.
    let refused = Problem { code: "refused".into(), message: "connection refused".into(), since: 1_000 };
    assert_eq!(state_of(1_000, Some(990), Some(&refused)), State::Ok);
    assert_eq!(state_of(1_000, None, Some(&refused)), State::Connecting);
    assert_eq!(state_of(1_000 + 601, None, Some(&refused)), State::NotReached);
    for (code, state) in [("revoked", State::Revoked), ("paused", State::Paused), ("too_old", State::TooOld)] {
        let p = Problem { code: code.into(), message: String::new(), since: 0 };
        assert_eq!(state_of(1_000, Some(999), Some(&p)), state, "{code} wins over a fresh answer");
    }
    assert_eq!([backoff_secs(1, "refused"), backoff_secs(2, "refused"), backoff_secs(3, "refused"), backoff_secs(5, "refused"), backoff_secs(50, "timeout")], [20, 40, 80, 300, 300]);
    assert_eq!(backoff_secs(1, "revoked"), 300);
    assert!(version_ok("0.9.99") && version_ok("0.9.51") && version_ok("1.0.0"));
    assert!(!version_ok("0.9.9") && !version_ok("0.9.50") && !version_ok(""));
}

#[test]
fn pairing_pulling_and_storing_work_against_the_real_server() {
    let b = backbone("pair", 3, ADDRESS, &[(600, 5), (660, 6)]);
    let (hub, dir) = hub_in("pair");
    let view = hub.connect(&b.code("nj02"), None, "morgan", NOW).unwrap();
    assert_eq!((view["state"].as_str(), view["name"].as_str(), view["version"].as_str()), (Some("ok"), Some("nj02"), Some("0.9.99")));
    assert_eq!(view["signedBy"], b.service.public_key()[..8]);
    assert_eq!(view["ceiling"]["level"], "read");
    assert_eq!(view["history"]["rows"], 2);
    assert_eq!(view["evidence"]["signer"], b.service.public_key()[..8]);
    assert_eq!(rows(&hub, None, 60, NOW), vec![(600, 5), (660, 6)]);
    // The backbone sees the hub with the hub's name and key.
    let seen = b.service.hubs.list(unix_now());
    assert_eq!(seen.len(), 1);
    assert_eq!(seen[0].name, hub.hub_name());
    // The access layer is told about the new id.
    let id = view["id"].as_str().unwrap().to_string();
    assert_eq!(PUBLISHED.with(|p| p.borrow().clone()), vec![id.clone()]);
    // The credential is on disk sealed: neither the token nor the signing seed is readable in the files.
    let (_, token) = hub.target(&id).unwrap();
    let file = std::fs::read_to_string(dir.join(FILE)).unwrap();
    assert!(!file.contains(&token) && !file.contains(&token[token.find('.').unwrap() + 1..]));
    assert!(file.contains("\"token\""));
    // The same backbone cannot be connected twice, and a second name must be free.
    let again = hub.connect(&b.code("nj02"), None, "morgan", NOW).unwrap_err();
    assert_eq!(again.code, "already");
    // Restart: connections, history, last seen and the cursor survive; the credential still works.
    drop(hub);
    let hub = Hub::open(&dir);
    assert_eq!(hub.ids(), vec![id.clone()]);
    assert_eq!(rows(&hub, None, 60, NOW), vec![(600, 5), (660, 6)]);
    let after = hub.view(&id, NOW + 30).unwrap();
    assert_eq!((after["state"].as_str(), after["lastSeen"].as_u64(), after["ageS"].as_u64()), (Some("ok"), Some(NOW), Some(30)));
    assert_eq!(after["ceiling"]["level"], "read");
    assert_eq!(hub.lock().live[&id].cursor, 660);
    b.script.minutes.lock().unwrap().push((720, 7));
    hub.pull(&id, NOW + 60).unwrap();
    assert_eq!(rows(&hub, None, 60, NOW + 60), vec![(600, 5), (660, 6), (720, 7)]);
}

#[test]
fn a_damaged_vault_key_is_set_aside_not_overwritten() {
    let (hub, dir) = hub_in("vault");
    drop(hub);
    let good = std::fs::read(dir.join("hub-vault.key")).unwrap();
    let saved = std::fs::read(dir.join(FILE)).unwrap();
    // Negative control: a healthy key is left alone.
    drop(Hub::open(&dir));
    assert_eq!(std::fs::read(dir.join("hub-vault.key")).unwrap(), good);
    assert!(!dir.join("hub-vault.key.damaged").exists());
    std::fs::write(dir.join("hub-vault.key"), &good[..31]).unwrap();
    drop(Hub::open(&dir));
    assert_eq!(std::fs::read(dir.join("hub-vault.key.damaged")).unwrap(), &good[..31]);
    assert_eq!(std::fs::read(dir.join(format!("{FILE}.damaged"))).unwrap(), saved, "the sealed data can still be restored");
}

#[test]
fn a_wrong_pin_sends_nothing_and_a_used_code_is_refused() {
    let b = backbone("pin", 4, ADDRESS, &[(600, 1)]);
    let (hub, _) = hub_in("pin");
    let code = b.code("nj02");
    let parts: Vec<&str> = code.split(';').collect();
    let wrong = code.replace(parts[4], &"0".repeat(64));
    let error = hub.connect(&wrong, None, "morgan", NOW).unwrap_err();
    assert_eq!(error.code, "pin", "{error:?}");
    assert!(hub.ids().is_empty());
    // The secret was never sent, so the right code still works.
    hub.connect(&code, None, "morgan", NOW).unwrap();
    // Used once: the same code now fails, and nothing new is stored.
    let (second, _) = hub_in("pin2");
    let error = second.connect(&code, None, "morgan", NOW).unwrap_err();
    assert_eq!(error.code, "pairing_refused", "{error:?}");
    assert!(error.message.contains("expired"));
    assert!(second.ids().is_empty());
    // Damaged and foreign texts are told apart from network trouble.
    assert_eq!(hub.connect("hello", None, "d", NOW).unwrap_err().code, "bad_code");
    assert_eq!(hub.connect(&format!("MHUB1;localhost;1;{};{};{};x", "a".repeat(32), "b".repeat(64), "c".repeat(32)), None, "d", NOW).unwrap_err().code, "unreachable");
}

#[test]
fn revoked_paused_signature_and_old_version_are_each_their_own_state_and_store_nothing() {
    let b = backbone("states", 5, ADDRESS, &[(600, 5)]);
    let (hub, _) = hub_in("states");
    let view = hub.connect(&b.code("nj02"), None, "morgan", NOW).unwrap();
    let id = view["id"].as_str().unwrap().to_string();
    let credential = hub.lock().saved.backbones[0].credential.clone();
    let real = unix_now();

    // Signature mismatch: the key pinned at pairing is not the one that signed. Nothing is stored, the state is not "ok".
    let genuine = hub.lock().saved.backbones[0].key.clone();
    b.script.minutes.lock().unwrap().push((660, 99));
    hub.lock().saved.backbones[0].key = hex(&SigningKey::from_bytes(&[9u8; 32]).verifying_key().to_bytes());
    let problem = hub.pull(&id, NOW + 60).unwrap_err();
    assert_eq!(problem.code, "signature", "{problem:?}");
    assert!(problem.message.contains("pinned") || problem.message.contains("paired"));
    assert_eq!(rows(&hub, None, 60, NOW + 60), vec![(600, 5)], "an answer that fails the check is not stored");
    assert_eq!(hub.view(&id, NOW + 60).unwrap()["state"], "ok", "the old values are still fresh");
    assert_eq!(hub.view(&id, NOW + 400).unwrap()["state"], "slow", "and then they age honestly");
    // A valid signature of a different key over the same text fails as well (the signer field is not trusted).
    hub.lock().saved.backbones[0].key = genuine;
    hub.pull(&id, NOW + 120).unwrap();
    assert_eq!(rows(&hub, None, 60, NOW + 120), vec![(600, 5), (660, 99)]);

    // Old version: refused, named, nothing stored.
    *b.script.version.lock().unwrap() = "0.9.3".into();
    b.script.minutes.lock().unwrap().push((720, 1));
    let problem = hub.pull(&id, NOW + 180).unwrap_err();
    assert_eq!(problem.code, "too_old");
    assert!(problem.message.contains("0.9.3") && problem.message.contains("Update"));
    assert_eq!(hub.view(&id, NOW + 180).unwrap()["state"], "too_old");
    assert_eq!(rows(&hub, None, 60, NOW + 180).len(), 2);
    *b.script.version.lock().unwrap() = "0.9.99".into();
    hub.pull(&id, NOW + 240).unwrap();
    assert_eq!(hub.view(&id, NOW + 240).unwrap()["state"], "ok");

    // Ceiling none on the backbone: paired, but no reading.
    b.service.hubs.set_ceiling(&credential, Ceiling::None, None, real).unwrap();
    assert_eq!(hub.pull(&id, NOW + 300).unwrap_err().code, "paused");
    assert_eq!(hub.view(&id, NOW + 300).unwrap()["state"], "paused");
    b.service.hubs.set_ceiling(&credential, Ceiling::Read, None, real).unwrap();
    hub.pull(&id, NOW + 360).unwrap();
    assert_eq!(hub.view(&id, NOW + 360).unwrap()["state"], "ok");

    // Revoked by the backbone: told in words, the last values and the history stay.
    b.service.hubs.revoke(&credential, real).unwrap();
    let problem = hub.pull(&id, NOW + 420).unwrap_err();
    assert_eq!(problem.code, "revoked");
    assert!(problem.message.contains("stopped letting this hub see it"), "{}", problem.message);
    let revoked = hub.view(&id, NOW + 420).unwrap();
    assert_eq!((revoked["state"].as_str(), revoked["lastSeen"].as_u64()), (Some("revoked"), Some(NOW + 360)));
    assert_eq!(rows(&hub, None, 60, NOW + 420).len(), 3);
    assert!(hub.lock().live[&id].next_due >= NOW + 420 + 300, "no hammering after a refusal");
}

#[test]
fn an_unreachable_backbone_keeps_its_last_seen_and_the_gap_stays_a_gap() {
    let b = backbone("gap", 6, ADDRESS, &[(600, 5), (660, 6)]);
    let (hub, _) = hub_in("gap");
    let id = hub.connect(&b.code("nj02"), None, "morgan", NOW).unwrap()["id"].as_str().unwrap().to_string();
    // The backbone goes silent for two minutes; when it answers again it has minutes 780 and 840 (720 was never seen).
    let real_port = hub.lock().saved.backbones[0].port;
    hub.lock().saved.backbones[0].port = 1;
    let problem = hub.pull(&id, NOW + 60).unwrap_err();
    assert!(matches!(problem.code.as_str(), "refused" | "unreachable" | "timeout"), "{problem:?}");
    let view = hub.view(&id, NOW + 60).unwrap();
    assert_eq!(view["lastSeen"], NOW, "last seen is the last good answer, not the last try");
    assert_eq!(view["state"], "ok");
    assert_eq!(view["fails"], 1);
    assert_eq!(hub.view(&id, NOW + 700).unwrap()["state"], "not_reached");
    assert!(hub.view(&id, NOW + 700).unwrap()["problem"]["message"].as_str().is_some());
    hub.lock().saved.backbones[0].port = real_port;
    *b.script.minutes.lock().unwrap() = vec![(660, 60), (780, 8), (840, 9)];
    hub.pull(&id, NOW + 240).unwrap();
    let list = rows(&hub, None, 60, NOW + 240);
    assert_eq!(list, vec![(600, 5), (660, 60), (780, 8), (840, 9)], "minute 720 has no row, and 660 was replaced by the later answer");
    let series = hub.series(None, 60, NOW + 240).unwrap();
    assert_eq!(series["combined"]["gaps"], json!([[720, 780]]));
    assert_eq!(series["backbones"][0]["gaps"], json!([[720, 780]]));
    assert!(!series["combined"]["rows"].as_array().unwrap().iter().any(|r| r["t"] == 720));
    assert_eq!(hub.view(&id, NOW + 240).unwrap()["fails"], 0);
}

#[test]
fn two_backbones_combine_and_the_graph_joins_their_links() {
    let a = backbone("two-a", 11, ADDRESS, &[(600, 5), (660, 6)]);
    let b = backbone("two-b", 12, OTHER, &[(660, 10), (720, 20)]);
    let (hub, _) = hub_in("two");
    let ida = hub.connect(&a.code("alpha"), None, "morgan", NOW).unwrap()["id"].as_str().unwrap().to_string();
    let idb = hub.connect(&b.code("beta"), Some("Beta two"), "morgan", NOW).unwrap()["id"].as_str().unwrap().to_string();
    assert_eq!(hub.view(&idb, NOW).unwrap()["name"], "Beta two");
    assert_eq!(PUBLISHED.with(|p| p.borrow().len()), 2);
    let c = backbone("two-c", 13, "00112233445566778899aabbccddeeff", &[(600, 1)]);
    assert_eq!(hub.connect(&c.code("gamma"), Some("beta two"), "d", NOW).unwrap_err().code, "name_taken");
    let series = hub.series(None, 60, NOW).unwrap();
    let combined = series["combined"]["rows"].as_array().unwrap();
    let at = |t: u64| combined.iter().find(|r| r["t"] == t).cloned().unwrap();
    assert_eq!((at(600)["rx"].as_u64(), at(600)["have"].as_u64(), at(600)["of"].as_u64()), (Some(5), Some(1), Some(2)), "only alpha has minute 600: it is not completed with a zero");
    assert_eq!((at(660)["rx"].as_u64(), at(660)["have"].as_u64()), (Some(16), Some(2)));
    assert_eq!((at(720)["rx"].as_u64(), at(720)["have"].as_u64()), (Some(20), Some(1)));
    assert_eq!(rows(&hub, Some(&idb), 60, NOW), vec![(660, 10), (720, 20)]);
    assert!(hub.series(Some("nope"), 60, NOW).is_none());
    // A second pull a minute later gives rates for the links; the first answer gave none.
    let first = hub.graph(NOW, &|_| true);
    assert!(first["edges"].as_array().unwrap().iter().all(|e| e["aToB"].is_null() && e["bToA"].is_null()), "no rate from a single answer: {first}");
    *a.script.link_rx.lock().unwrap() = 160;
    hub.pull(&ida, NOW + 60).unwrap();
    let graph = hub.graph(NOW + 60, &|_| true);
    let nodes = graph["nodes"].as_array().unwrap();
    assert_eq!(nodes.iter().filter(|n| n["kind"] == "backbone").count(), 2);
    assert!(nodes.iter().any(|n| n["kind"] == "peer" && n["connected"] == false && n["name"] == "92.43.75.x"), "{nodes:?}");
    let edge = graph["edges"].as_array().unwrap().iter().find(|e| e["a"] == ida.as_str() || e["b"] == ida.as_str()).unwrap();
    assert_eq!(edge["reports"][0]["rxPerMin"].as_f64(), Some(60.0));
    assert_eq!(edge["reports"][0]["txPerMin"].as_f64(), Some(30.0));
    assert!(edge["delayMs"].is_null());
    // Rename and disconnect.
    hub.rename(&ida, "Alpha one").unwrap();
    assert_eq!(hub.rename(&ida, "beta two").unwrap_err().code, "name_taken");
    assert_eq!(hub.rename("nope", "x").unwrap_err().code, "no_backbone");
    assert!(hub.disconnect(&ida));
    assert!(!hub.disconnect(&ida));
    assert_eq!(hub.ids(), vec![idb.clone()]);
    assert_eq!(PUBLISHED.with(|p| p.borrow().clone()), vec![idb.clone()]);
    assert!(!hub.dir.join("hub-history").join(format!("{ida}.fine")).exists());
    assert!(a.service.hubs.list(unix_now()).iter().all(|h| h.revoked.is_some()), "the backbone is told and drops the hub");
    assert_eq!(rows(&hub, None, 60, NOW), vec![(660, 10), (720, 20)]);
}

#[test]
fn the_cap_and_the_downsampling_apply_to_the_stored_histories() {
    let b = backbone("cap", 13, ADDRESS, &[(600, 5)]);
    let (mut hub, dir) = hub_in("cap");
    Arc::get_mut(&mut hub).unwrap().cap = 3 * history::RECORD as u64;
    let id = hub.connect(&b.code("nj02"), None, "d", NOW).unwrap()["id"].as_str().unwrap().to_string();
    // Minutes of three different days, far apart, are added as the pull would add them.
    {
        let mut inner = hub.lock();
        let live = inner.live.get_mut(&id).unwrap();
        for day in [10u32, 11, 12] {
            for i in 0..2 {
                assert!(live.history.add(Row { t: day * 86_400 + 60 * i, v: [1; history::FIELDS.len()], n: 1 }, 12 * 86_400 + 1_000));
            }
        }
    }
    hub.save_histories(12 * 86_400 + 1_000, true);
    let kept: Vec<u32> = hub.lock().live[&id].history.fine.keys().copied().collect();
    assert!(kept.len() <= 3, "{kept:?}");
    assert_eq!(kept.last().copied(), Some(12 * 86_400 + 60), "the newest minutes are the last to go");
    // What was written is what was kept.
    drop(hub);
    let (reloaded, _) = History::load(&dir, &id);
    assert_eq!(reloaded.fine.keys().copied().collect::<Vec<_>>(), kept);
}

#[test]
fn a_signed_command_goes_through_the_boundary_and_the_ceiling_answers_in_words() {
    let b = backbone("cmd", 14, ADDRESS, &[(600, 5)]);
    let (hub, _) = hub_in("cmd");
    let id = hub.connect(&b.code("nj02"), None, "morgan", NOW).unwrap()["id"].as_str().unwrap().to_string();
    let credential = hub.lock().saved.backbones[0].credential.clone();
    let command = |nonce: &str| json!({"v": 1, "hub": credential, "backbone": ADDRESS, "nonce": nonce, "ts": unix_now(), "action": "restart", "args": {}, "user": {"id": "p1", "name": "morgan"}}).to_string();
    let (status, body) = hub.post_command(&id, &command("abcd1234")).unwrap();
    assert_eq!((status, body["code"].as_str()), (403, Some("ceiling")), "{body}");
    assert!(body["message"].as_str().unwrap().contains("nj02") || body["needs"].is_string(), "{body}");
    b.service.hubs.set_ceiling(&credential, Ceiling::RestartFirmware, Some(3_600), unix_now()).unwrap();
    let (status, reply) = hub.post_command(&id, &command("abcd5678")).unwrap();
    assert_eq!(status, 200, "{reply}");
    assert_eq!((reply["ok"].as_bool(), reply["nonce"].as_str()), (Some(true), Some("abcd5678")), "the reply is signed by the backbone and repeats the nonce: {reply}");
    // The same nonce again is a replay.
    let (status, again) = hub.post_command(&id, &command("abcd5678")).unwrap();
    assert_eq!((status, again["code"].as_str()), (403, Some("replay")), "{again}");
    assert_eq!(hub.post_command("nope", "{}").unwrap_err().code, "no_backbone");
}

#[test]
fn the_dashboard_routes_work_and_audit_without_secrets() {
    // The accounts are one per process: hold the lock the access tests hold.
    let _guard = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let b = backbone("api", 15, ADDRESS, &[(600, 5), (660, 6)]);
    let (hub, dir) = hub_in("api");
    let owner = owner(&dir);
    let post = |path: &str, body: Value| api::api_at(&hub, "POST", path, "", body.to_string().as_bytes(), &owner, NOW);
    let code = b.code("nj02");
    let (status, inspect) = post("/api/connected/inspect", json!({"code": code}));
    assert_eq!((status, inspect["name"].as_str(), inspect["alreadyConnected"].as_bool()), (200, Some("nj02"), Some(false)));
    assert!(!inspect.to_string().contains(code.split(';').nth(3).unwrap()), "the secret is not echoed");
    let (status, connected) = post("/api/connected/connect", json!({"code": code, "name": "North"}));
    assert_eq!((status, connected["backbone"]["state"].as_str()), (200, Some("ok")), "{connected}");
    let id = connected["backbone"]["id"].as_str().unwrap().to_string();
    let (status, list) = api::api_at(&hub, "GET", "/api/connected/backbones", "", b"", &owner, NOW);
    assert_eq!((status, list["backbones"].as_array().unwrap().len(), list["fineDays"].as_u64(), list["coarseDays"].as_u64()), (200, 1, Some(7), Some(90)));
    let (_, series) = api::api_at(&hub, "GET", "/api/connected/series", &format!("backbone={id}&minutes=60"), b"", &owner, NOW);
    assert_eq!(series["backbones"][0]["rows"].as_array().unwrap().len(), 2);
    assert_eq!(api::api_at(&hub, "GET", "/api/connected/series", "backbone=zz", b"", &owner, NOW).0, 404);
    assert_eq!(post("/api/connected/rename", json!({"id": id, "name": "Northern"})).0, 200);
    assert_eq!(post("/api/connected/retry", json!({"id": id})).0, 200);
    assert_eq!(post("/api/connected/connect", json!({"code": "junk"})).0, 400);
    assert_eq!(post("/api/connected/disconnect", json!({"id": "nope"})).0, 404);
    assert_eq!(api::api_at(&hub, "POST", "/api/connected/rename", "", b"not json", &owner, NOW).0, 400);
    assert_eq!(post("/api/connected/disconnect", json!({"id": id})).0, 200);
    let log = std::fs::read_to_string(dir.join("audit.jsonl")).unwrap_or_default();
    for action in ["hub.connect", "hub.rename", "hub.disconnect"] {
        assert!(log.contains(action), "{action} is audited");
    }
    assert!(!log.contains(code.split(';').nth(3).unwrap()), "the pairing secret never reaches the log");
}

// ------------------------------------------------------------------------------------------------------------
// Per-backbone rights on the read routes
// ------------------------------------------------------------------------------------------------------------

fn get(hub: &Arc<Hub>, who: &crate::access::Caller, path: &str, query: &str) -> (u16, Value) {
    api::api_at(hub, "GET", path, query, b"", who, NOW)
}

fn post(hub: &Arc<Hub>, who: &crate::access::Caller, path: &str, body: Value) -> (u16, Value) {
    api::api_at(hub, "POST", path, "", body.to_string().as_bytes(), who, NOW)
}

#[test]
fn every_connected_route_asks_for_the_rights_on_that_backbone() {
    // The accounts are one per process: hold the lock the access tests hold.
    let _guard = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let north = backbone("scope-n", 21, ADDRESS, &[(600, 5)]);
    let south = backbone("scope-s", 22, OTHER, &[(600, 7)]);
    let (hub, dir) = hub_in("scope");
    let n = hub.connect(&north.code("north"), None, "d", NOW).unwrap()["id"].as_str().unwrap().to_string();
    let s = hub.connect(&south.code("south"), None, "d", NOW).unwrap()["id"].as_str().unwrap().to_string();
    let ids = |who: &crate::access::Caller| {
        let (status, list) = get(&hub, who, "/api/connected/backbones", "");
        assert_eq!(status, 200);
        list["backbones"].as_array().unwrap().iter().map(|b| b["id"].as_str().unwrap().to_string()).collect::<Vec<_>>()
    };
    let series_ids = |who: &crate::access::Caller| get(&hub, who, "/api/connected/series", "minutes=60").1["backbones"].as_array().unwrap().iter().map(|b| b["id"].as_str().unwrap().to_string()).collect::<Vec<_>>();
    // Negative control: a viewer of all backbones sees both, so the filter is what hides them below.
    let all = person(&dir, "all", &[("*", "viewer")]);
    assert_eq!(ids(&all), vec![n.clone(), s.clone()]);
    assert_eq!(series_ids(&all), vec![n.clone(), s.clone()]);
    // A viewer of this server only: the global right opens the route, but shows no other backbone.
    let here = person(&dir, "here", &[("local", "viewer")]);
    assert!(ids(&here).is_empty());
    assert!(series_ids(&here).is_empty());
    assert_eq!(get(&hub, &here, "/api/connected/series", &format!("backbone={n}&minutes=60")).0, 404);
    let graph = get(&hub, &here, "/api/connected/graph", "").1;
    assert!(!graph.to_string().contains(&n) && !graph.to_string().contains(&s), "{graph}");
    assert_eq!(get(&hub, &here, "/api/connected/backbones", "").1["historyBytes"], 0);
    assert_eq!(post(&hub, &here, "/api/connected/retry", json!({"id": n})).0, 404);
    // A viewer here and on north only.
    let one = person(&dir, "one", &[("local", "viewer"), (n.as_str(), "viewer")]);
    assert_eq!(ids(&one), vec![n.clone()]);
    assert_eq!(series_ids(&one), vec![n.clone()]);
    assert_eq!(get(&hub, &one, "/api/connected/series", &format!("backbone={s}&minutes=60")).0, 404);
    assert!(!get(&hub, &one, "/api/connected/graph", "").1.to_string().contains(&s));
    assert_eq!(post(&hub, &one, "/api/connected/retry", json!({"id": s})).0, 404);
    assert_eq!(post(&hub, &one, "/api/connected/retry", json!({"id": n})).0, 200);
    // Rename and disconnect need change there, not only on this server.
    let admin_here = person(&dir, "admin", &[("local", "admin"), (n.as_str(), "viewer")]);
    assert_eq!(post(&hub, &admin_here, "/api/connected/rename", json!({"id": n, "name": "Mine"})).0, 403);
    assert_eq!(post(&hub, &admin_here, "/api/connected/disconnect", json!({"id": n})).0, 403);
    assert_eq!(post(&hub, &admin_here, "/api/connected/disconnect", json!({"id": s})).0, 404);
    assert_eq!(hub.ids().len(), 2);
    let admin_there = person(&dir, "admin2", &[("local", "admin"), (n.as_str(), "admin")]);
    assert_eq!(post(&hub, &admin_there, "/api/connected/rename", json!({"id": n, "name": "Mine"})).0, 200);
}

// ------------------------------------------------------------------------------------------------------------
// Commands (3C)
// ------------------------------------------------------------------------------------------------------------

#[test]
fn a_command_needs_both_keys_and_is_audited_on_both_sides() {
    // The accounts are one per process: hold the lock the access tests hold.
    let _guard = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let dir_b = std::env::temp_dir().join(format!("maarse-hub3c-exec-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir_b);
    std::fs::create_dir_all(&dir_b).unwrap();
    let double = Arc::new(Double::default());
    struct Shared(Arc<Double>);
    impl crate::hubs::commands::Executor for Shared {
        fn read_settings(&self) -> String { self.0.read_settings() }
        fn save_settings(&self, t: &str, w: &str) -> Result<(), crate::hubs::commands::Failure> { self.0.save_settings(t, w) }
        fn gateway_config(&self, g: &str, b: &Value, w: &str) -> Result<Value, crate::hubs::commands::Failure> { self.0.gateway_config(g, b, w) }
        fn restart(&self, w: &str) -> Result<(), crate::hubs::commands::Failure> { self.0.restart(w) }
        fn radio_firmware(&self, o: &str, b: &Value, w: &str) -> Result<Value, crate::hubs::commands::Failure> { self.0.radio_firmware(o, b, w) }
        fn gateway_firmware(&self, g: &str, o: &str, b: &Value, w: &str) -> Result<Value, crate::hubs::commands::Failure> { self.0.gateway_firmware(g, o, b, w) }
        fn gateway_terminal(&self, g: &str, l: &str, w: &str) -> Result<Value, crate::hubs::commands::Failure> { self.0.gateway_terminal(g, l, w) }
    }
    let service = Arc::new(Service::new(&dir_b, Box::new(Script::new(&[(600, 5)])), Box::new(Shared(double.clone())), [23; 32], ADDRESS, Some("127.0.0.1:0".parse().unwrap()), None));
    let b = Backbone { service, script: Script::new(&[]), dir: dir_b.clone() };
    let (hub, dir) = hub_in("cmd3c");
    let code = b.code("nj02");
    let id = hub.connect(&code, None, "morgan", NOW).unwrap()["id"].as_str().unwrap().to_string();
    let credential = hub.lock().saved.backbones[0].credential.clone();
    let boss = owner(&dir);
    let send = |who: &crate::access::Caller, action: &str, args: Value| post(&hub, who, "/api/connected/command", json!({"id": id, "action": action, "args": args}));
    let calls = || double.calls.lock().unwrap().len();
    let remote_log = || std::fs::read_to_string(dir_b.join("audit.jsonl")).unwrap_or_default();

    // Second key missing: the ceiling is read only.
    let (status, answer) = send(&boss, "restart", json!({}));
    assert_eq!((status, answer["outcome"].as_str(), answer["code"].as_str(), answer["needs"].as_str()), (200, Some("refused"), Some("ceiling"), Some("restart_firmware")), "{answer}");
    assert_eq!(calls(), 0);
    b.service.hubs.set_ceiling(&credential, Ceiling::Everything, Some(3_600), unix_now()).unwrap();

    // First key missing: an operator has no remote row, a local admin does not see the backbone, a token never may,
    // and an old code does not do. Nothing reaches the backbone.
    let before = remote_log();
    let operator = person(&dir, "oper", &[("local", "owner"), (id.as_str(), "operator")]);
    assert_eq!(send(&operator, "restart", json!({})).0, 403);
    let admin = person(&dir, "adm", &[("local", "admin"), (id.as_str(), "admin")]);
    assert_eq!(send(&admin, "gateway.terminal", json!({"gateway": "g1", "command": "ver"})).0, 403, "Admin has no remote terminal by default");
    let elsewhere = person(&dir, "local", &[("local", "owner")]);
    assert_eq!(send(&elsewhere, "restart", json!({})).0, 404);
    let mut token = boss.clone();
    token.kind = crate::access::Kind::Token;
    assert_eq!(send(&token, "restart", json!({})).1["code"], "token_cannot");
    let mut stale = boss.clone();
    stale.last_second_factor_at = 0;
    assert_eq!(send(&stale, "restart", json!({})).1["code"], "step_up_required");
    assert_eq!(send(&boss, "format.disk", json!({})).1["code"], "unknown_action");
    assert_eq!(calls(), 0);
    assert_eq!(remote_log(), before, "the backbone heard nothing");
    // Negative control: the same admin may restart (both rows), so the refusals above come from the rights.
    let (_, answer) = send(&admin, "restart", json!({}));
    assert_eq!(answer["outcome"], "done", "{answer}");
    assert_eq!(double.calls.lock().unwrap().last().unwrap(), &format!("restart by hub {} states this was adm", hub.hub_name()));

    // All six actions arrive; secrets stay out of both logs.
    let (_, terminal) = send(&boss, "gateway.terminal", json!({"gateway": "g1", "command": "set wifi.pwd hunter2secret"}));
    assert_eq!((terminal["outcome"].as_str(), terminal["result"]["output"].as_str()), (Some("done"), Some("done")), "{terminal}");
    for (action, args) in [
        ("settings.set", json!({"text": "--tun\n--admin-password hunter2secret\n"})),
        ("gateway.config", json!({"gateway": "g1", "values": {"wifi.pwd": "hunter2secret"}, "trial": true})),
        ("radio.firmware", json!({"op": "check"})),
        ("gateway.firmware", json!({"gateway": "g1", "op": "check"})),
    ] {
        let (_, answer) = send(&boss, action, args);
        assert_eq!(answer["outcome"], "done", "{action}: {answer}");
    }
    assert_eq!(calls(), 6);
    let hub_log = std::fs::read_to_string(dir.join("audit.jsonl")).unwrap();
    for text in [&hub_log, &remote_log()] {
        assert!(!text.contains("hunter2secret"), "{text}");
    }
    assert!(hub_log.contains("hub.command.restart") && hub_log.contains("\"actor\":\"morgan\""));
    assert!(hub_log.contains("\"outcome\":\"denied\""));
    assert!(remote_log().contains("remote.restart") && remote_log().contains("states this was morgan"));

    // A backbone that does not answer: said as it is, not as done and not as refused.
    {
        let mut inner = hub.lock();
        inner.saved.backbones[0].port = 1;
    }
    let (status, answer) = send(&boss, "restart", json!({}));
    assert_eq!((status, answer["outcome"].as_str()), (200, Some("not_sent")), "{answer}");
}

#[test]
fn a_reply_must_repeat_the_nonce_of_its_command() {
    use ed25519_dalek::{Signer, SigningKey};
    let key = SigningKey::from_bytes(&[9; 32]);
    let pinned = crate::hubs::hex(&key.verifying_key().to_bytes());
    let command = json!({"v": 1, "hub": "h1", "nonce": "aaaaaaaa1111", "action": "restart"}).to_string();
    let signed = |payload: Value| {
        let text = payload.to_string();
        let mut bytes = REPLY_DOMAIN.to_vec();
        bytes.extend_from_slice(text.as_bytes());
        json!({"payload": text, "sig": crate::hubs::hex(&key.sign(&bytes).to_bytes()), "signer": pinned})
    };
    let reply = |nonce: Value, hub: &str| signed(json!({"kind": "maarse-hub-reply", "hub": hub, "nonce": nonce, "ok": true}));
    // Negative control: the right nonce passes.
    assert_eq!(check_reply(&command, &pinned, 200, reply(json!("aaaaaaaa1111"), "h1")).unwrap()["ok"], true);
    // A genuine, signed reply to another command does not.
    for wrong in [reply(json!("bbbbbbbb2222"), "h1"), reply(Value::Null, "h1"), reply(json!("aaaaaaaa1111"), "h2")] {
        assert_eq!(check_reply(&command, &pinned, 200, wrong).unwrap_err().code, "bad_answer");
    }
    // Unsigned: only a refusal counts.
    assert_eq!(check_reply(&command, &pinned, 200, json!({"ok": true})).unwrap_err().code, "bad_answer");
    assert_eq!(check_reply(&command, &pinned, 401, json!({"ok": false, "code": "revoked"})).unwrap()["code"], "revoked");
}

// ------------------------------------------------------------------------------------------------------------
// This server in the hub, the overview graphs and their rights (work package 4B, P2)
// ------------------------------------------------------------------------------------------------------------

/// This server's own numbers: the minutes given, three nodes (two heard lately) and one gateway at half its limit.
struct Here {
    minutes: Vec<(u64, u64)>,
    now: u64,
}

impl FeedSource for Here {
    fn telemetry(&self) -> Value {
        let minutes: Vec<Value> = self.minutes.iter().map(|(t, rx)| json!({"t": t, "rx": rx, "tx": 1, "data_seen": 4, "acks_matched": 3, "by_type": [*rx, 1]})).collect();
        json!({"minutes": minutes, "types": ["data", "ack"], "links": {}, "nodes": [{"last_seen": self.now}, {"last_seen": self.now}, {"last_seen": 1}]})
    }
    fn gateways(&self) -> Value {
        json!({"gateways": [{"id": "g1", "gatewayConnected": true, "radio": {"total": {"percent": 5.0}, "fresh": true, "limitPercent": 10.0}},
                            {"id": "g2", "radio": {"total": {"percent": 9.0}, "fresh": false}}]})
    }
    fn uptime_s(&self) -> u64 {
        1
    }
    fn version(&self) -> String {
        crate::VERSION.into()
    }
}

const LATER: u64 = 3_000_000;

#[test]
fn this_server_is_in_the_overview_and_survives_a_restart() {
    let (hub, dir) = hub_in("local");
    hub.set_local("here", ADDRESS, "");
    // A multiple of every step, one hour of which nothing was received, and a bucket with 3 of its 15 minutes.
    let base = (LATER - 4 * 3600) / 28_800 * 28_800 + 3 * 3600;
    let mut minutes: Vec<(u64, u64)> = (0..3).map(|i| (base + 60 * i, 29)).collect();
    hub.pull_local(&Here { minutes: minutes.clone(), now: base + 180 }, base + 180);
    minutes.push((base + 7200, 9));
    let now = base + 7_300;
    hub.pull_local(&Here { minutes, now }, now);
    let points = |hub: &Hub, range: u64| hub.overview(range, now, &|_| true).unwrap()["backbones"][0]["points"].clone();
    // 30 packets a minute, not a fifth of it; the second hour has no point; the gauges sit in the last minute received.
    assert_eq!(points(&hub, 1440), json!([[base, 30.0, 2, 50.0], [base + 7200, 10.0, 2, 50.0]]));
    let week = hub.overview(10_080, now, &|_| true).unwrap();
    assert_eq!((week["step"].as_u64(), week["deliveryStep"].as_u64(), week["backbones"][0]["local"].as_bool()), (Some(7200), Some(7200), Some(true)));
    assert_eq!(week["backbones"][0]["delivery"][0], json!([base - 3600, 75.0, 12]), "two-hour buckets");
    assert!(hub.overview(61, now, &|_| true).is_none());
    // Series: packet types for one backbone and up to 24 hours only.
    let series = hub.series(Some("local"), 1440, now).unwrap();
    assert_eq!((series["typeNames"].clone(), series["backbones"][0]["rows"][0]["byType"].clone()), (json!(["data", "ack"]), json!([29, 1])));
    assert_eq!(series["backbones"][0]["rows"][0]["nodesHour"], Value::Null, "an earlier minute of the first answer has no gauge");
    assert!(hub.series(Some("local"), 2880, now).unwrap()["typeNames"].is_null());
    assert!(hub.series(None, 60, now).unwrap()["typeNames"].is_null());
    // The list: its own field, not one of the backbones, without host, key and ceiling.
    let view = hub.local_view(now).unwrap();
    assert!(view["host"].is_null() && view["key"].is_null() && view["ceiling"].is_null());
    assert!(hub.list(now).is_empty());
    assert!(!hub.retry_now("local") && !hub.disconnect("local") && hub.rename("local", "x").is_err());
    // Restart: the rows come back from the files.
    hub.save_histories(now, true);
    drop(hub);
    let hub = Hub::open(&dir);
    assert!(hub.overview(10_080, now, &|_| true).unwrap()["backbones"].as_array().unwrap().is_empty(), "control: not there until it is set");
    hub.set_local("here", ADDRESS, "");
    assert_eq!(points(&hub, 1440), json!([[base, 30.0, 2, 50.0], [base + 7200, 10.0, 2, 50.0]]));
}

#[test]
fn now_is_the_mean_of_the_minutes_before_the_newest() {
    let (hub, _) = hub_in("now");
    hub.set_local("here", ADDRESS, "");
    assert!(hub.local_view(LATER).unwrap()["now"]["packetsPerMin"].is_null(), "not known is not zero");
    let base = LATER / 60 * 60 - 600;
    let minutes = vec![(base, 100), (base + 300, 5), (base + 360, 7), (base + 540, 1000)];
    hub.pull_local(&Here { minutes, now: LATER }, LATER);
    let now = hub.local_view(LATER).unwrap()["now"].clone();
    assert_eq!((now["packetsPerMin"].as_f64(), now["linksUp"].as_u64()), (Some(7.0), Some(0)), "{now}");
}

#[test]
fn ten_backbones_with_thirty_days_fit_in_the_overview() {
    let mut histories = vec![History::default(); 10];
    let now = 100 * 86_400u64;
    for h in &mut histories {
        for i in 0..43_200u32 / 10 {
            let t = now as u32 - 600 * (i + 1);
            h.coarse.insert(t, Row { t, v: [123_456; history::FIELDS.len()], n: 10 });
        }
    }
    let inputs: Vec<overview::Input> = histories.iter().enumerate().map(|(i, h)| overview::Input { id: format!("bb{i:08}"), name: format!("backbone number {i}"), state: State::Ok, history: h }).collect();
    for minutes in [60, 360, 1440, 10_080, 43_200] {
        let size = overview::build(&inputs, minutes, now).unwrap().to_string().len();
        assert!(size < 200_000, "{minutes}: {size}");
    }
}

#[test]
fn overview_series_and_graph_need_the_overview_row_on_that_backbone() {
    let _guard = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let north = backbone("ov-n", 31, ADDRESS, &[(600, 5)]);
    let south = backbone("ov-s", 32, OTHER, &[(600, 7)]);
    let (hub, dir) = hub_in("ov");
    hub.set_local("here", "00112233445566778899aabbccddeeff", "");
    hub.pull_local(&Here { minutes: vec![(600, 1)], now: NOW }, NOW);
    let n = hub.connect(&north.code("north"), None, "d", NOW).unwrap()["id"].as_str().unwrap().to_string();
    let s = hub.connect(&south.code("south"), None, "d", NOW).unwrap()["id"].as_str().unwrap().to_string();
    // A group that may see the list of backbones and nothing else.
    let mut store = crate::access::load(&dir);
    let cells = [("backbones".to_string(), crate::access::rows::Level::View)].into_iter().collect();
    store.groups.push(crate::access::store::Group { id: "listonly".into(), name: "List only".into(), cells });
    std::fs::write(dir.join(crate::access::FILE), serde_json::to_string(&store).unwrap()).unwrap();
    let who = person(&dir, "listonly", &[("local", "viewer"), (n.as_str(), "viewer"), (s.as_str(), "listonly")]);
    let ids = |v: &Value| v["backbones"].as_array().unwrap().iter().map(|b| b["id"].as_str().unwrap().to_string()).collect::<Vec<_>>();
    let expected = vec!["local".to_string(), n.clone()];
    let list = get(&hub, &who, "/api/connected/backbones", "").1;
    assert_eq!(ids(&list), vec![n.clone(), s.clone()], "the list itself needs only the backbones row");
    assert_eq!((list["backbones"][1]["maySee"]["overview"].as_bool(), list["backbones"][1]["now"].is_null()), (Some(false), true));
    assert_eq!((list["backbones"][0]["maySee"]["overview"].as_bool(), list["backbones"][0]["now"].is_object()), (Some(true), true));
    assert_eq!(list["local"]["id"], "local");
    // Numbers in the list too: none without the overview row, all of them (control) with it.
    for key in ["now", "counts", "delivery", "alarms", "gateways"] {
        assert!(list["backbones"][1][key].is_null(), "{key}: {list}");
        assert!(!list["backbones"][0][key].is_null(), "control {key}: {list}");
    }
    // overview
    let (status, over) = get(&hub, &who, "/api/connected/overview", "minutes=60");
    assert_eq!((status, ids(&over)), (200, expected.clone()), "{over}");
    assert_eq!(get(&hub, &who, "/api/connected/overview", "minutes=61").0, 400);
    // series
    assert_eq!(ids(&get(&hub, &who, "/api/connected/series", "minutes=60").1), expected);
    assert_eq!(get(&hub, &who, "/api/connected/series", &format!("backbone={s}&minutes=60")).0, 404);
    assert_eq!(get(&hub, &who, "/api/connected/series", &format!("backbone={n}&minutes=60")).0, 200);
    // graph
    let graph = get(&hub, &who, "/api/connected/graph", "").1.to_string();
    assert!(graph.contains(&n) && !graph.contains(&s), "{graph}");
    // Control: an Owner of everything gets all three.
    let all = person(&dir, "boss", &[("*", "owner")]);
    for path in ["/api/connected/overview", "/api/connected/series"] {
        assert_eq!(ids(&get(&hub, &all, path, "minutes=60").1), vec!["local".to_string(), n.clone(), s.clone()]);
    }
    assert!(get(&hub, &all, "/api/connected/graph", "").1.to_string().contains(&s));
    // This server cannot be handled like a connected backbone.
    for (path, body) in [("retry", json!({"id": "local"})), ("rename", json!({"id": "local", "name": "x"})), ("disconnect", json!({"id": "local"})), ("command", json!({"id": "local", "action": "restart", "args": {}}))] {
        let (status, answer) = post(&hub, &all, &format!("/api/connected/{path}"), body);
        assert_eq!((status, answer["code"].as_str()), (404, Some("no_backbone")), "{path}");
    }
}

#[test]
fn the_list_carries_a_backbones_links_only_with_network_and_overview() {
    // The accounts are one per process: hold the lock the access tests hold.
    let _guard = crate::admin::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let north = backbone("links-n", 41, ADDRESS, &[(600, 5)]);
    let (hub, dir) = hub_in("links");
    let n = hub.connect(&north.code("north"), None, "d", NOW).unwrap()["id"].as_str().unwrap().to_string();
    let mut store = crate::access::load(&dir);
    use crate::access::rows::Level::View;
    for (id, rows) in [("nonet", ["backbones", "overview"]), ("noover", ["backbones", "network"])] {
        let cells = rows.iter().map(|r| (r.to_string(), View)).collect();
        store.groups.push(crate::access::store::Group { id: id.into(), name: id.into(), cells });
    }
    std::fs::write(dir.join(crate::access::FILE), serde_json::to_string(&store).unwrap()).unwrap();
    let links = |who: &crate::access::Caller, at: u64| api::api_at(&hub, "GET", "/api/connected/backbones", "", b"", who, at).1["backbones"][0]["links"].clone();
    // Control: with both rows the links are there, with these fields and no others.
    let all = person(&dir, "seeslinks", &[("local", "viewer"), (n.as_str(), "viewer")]);
    let got = links(&all, NOW);
    let one = got[0].as_object().unwrap();
    let mut keys: Vec<&str> = one.keys().map(String::as_str).collect();
    keys.sort();
    assert_eq!(keys, ["kind", "lastPacket", "name", "rxPackets", "rxPerMin", "server", "txPackets", "txPerMin", "up"]);
    assert_eq!((one["name"].as_str(), one["rxPackets"].as_u64(), one["txPackets"].as_u64(), one["lastPacket"].as_u64()), (Some("tcp out 92.43.75.x:4242"), Some(100), Some(50), Some(9_999_999_999)), "{got}");
    // Without the network row, or without the overview row, on that backbone: nothing, although the backbone is listed.
    for (login, group) in [("nonet", "nonet"), ("noover", "noover")] {
        // The same person has full rights on this server, which must not count.
        let who = person(&dir, login, &[("local", "owner"), (n.as_str(), group)]);
        assert!(links(&who, NOW).is_null(), "{login}");
        assert!(!api::api_at(&hub, "GET", "/api/connected/backbones", "", b"", &who, NOW).1.to_string().contains("92.43.75"), "{login}");
    }
    // A backbone that has withdrawn the access gives no links any more.
    let hub_id = north.service.hubs.list(unix_now())[0].id.clone();
    north.service.hubs.revoke(&hub_id, unix_now()).unwrap();
    hub.pull(&n, NOW + 60).unwrap_err();
    assert_eq!(hub.view(&n, NOW + 60).unwrap()["state"], "revoked");
    assert!(links(&all, NOW + 60).is_null());
}

/// A backbone whose link has an absurd name beside an ordinary one.
struct LongLinks;

impl FeedSource for LongLinks {
    fn telemetry(&self) -> Value {
        let link = json!({"rx": [1, 0, 0], "tx": [1, 0, 0], "rx_bytes": 1, "tx_bytes": 1, "kind": "backbone", "first": 1, "last": 9_999_999_999u64});
        let mut links = serde_json::Map::new();
        links.insert("x".repeat(100_000), link.clone());
        links.insert("tcp out peer".into(), link);
        json!({"started": 1, "types": ["data"], "minutes": [], "nodes": [], "links": links})
    }
    fn gateways(&self) -> Value {
        json!({"gateways": []})
    }
    fn uptime_s(&self) -> u64 {
        1
    }
    fn version(&self) -> String {
        "0.9.99".into()
    }
}

/// F4 and F7f: a link name over 1 KiB is left out; an error text of another backbone is cut to 200 characters.
#[test]
fn f4_long_link_names_and_error_texts_are_not_passed_on() {
    let (hub, _dir) = hub_in("f4links");
    hub.set_local("here", ADDRESS, "localhost");
    hub.pull_local(&LongLinks, NOW);
    let names: Vec<String> = hub.links("local", NOW).unwrap().iter().map(|l| l["name"].as_str().unwrap().to_string()).collect();
    assert_eq!(names, ["tcp out peer"]);
    assert_eq!(short_message(&"\u{e5}".repeat(5_000)).chars().count(), 200);
    assert_eq!(short_message("refused"), "refused");
}
