use super::super::file_interop_tests::cfg;
use super::*;
use crate::ClientId;
use maarse_core::companion::{Command, person_op};
use maarse_crypto::Identity;
use maarse_crypto::person::{DeviceCert, DeviceList};
use std::path::PathBuf;

const CLIENT: ClientId = 1;

fn dir(name: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!("maarse-names-{name}-{}", std::process::id()));
    let _ = fs::remove_dir_all(&d);
    fs::create_dir_all(&d).unwrap();
    d
}

fn node(name: &str) -> Node {
    Node::new(&cfg(dir(name))).unwrap()
}

fn setup(n: &mut Node, op: u8, t: &str) {
    n.person_command(CLIENT, Command::PersonSetup { req: 1, op, text: text(t.as_bytes()) });
}

fn message(version: u32, account: &str, device: &str) -> Vec<u8> {
    let mut b = version.to_le_bytes().to_vec();
    b.push(account.len() as u8);
    b.extend_from_slice(account.as_bytes());
    b.push(device.len() as u8);
    b.extend_from_slice(device.as_bytes());
    b
}

/// The name in our announce.
fn announced(n: &Node) -> String {
    appdata::parse(&n.app_data()).name.map(|x| String::from_utf8_lossy(&x).into_owned()).unwrap_or_default()
}

fn event(n: &Node) -> (u32, bool, String, Vec<(Address, String)>) {
    let Event::Names { version, ask, name, devices } = n.names_event() else { panic!() };
    let s = |b: &[u8]| String::from_utf8_lossy(b).into_owned();
    (version, ask, s(&name), devices.iter().map(|(a, n)| (*a, s(n))).collect())
}

/// A node linked to an account together with another device whose keys it knows.
fn linked(name: &str) -> (Node, Address) {
    let mut n = node(name);
    let other = Identity::from_secret_bytes(&[9; 64]);
    let sibling = other.public().address();
    n.known.insert(sibling, other.public());
    n.link_with_sibling_for_test(sibling);
    (n, sibling)
}

#[test]
fn the_newest_name_wins_in_any_order() {
    let changes: [(u32, &str); 4] = [(5, "Old"), (9, "Abe"), (9, "Bo"), (7, "Zed")];
    for start in 0..4 {
        for step in [1, 3] {
            let mut a = AccountNames::default();
            for i in 0..4 {
                let (v, n) = changes[(start + i * step) % 4];
                a.take(v, n);
            }
            assert_eq!((a.version(), a.name()), (9, "Bo"));
        }
    }
    let mut a = AccountNames::default();
    assert!(!a.take(0, "Bo") && !a.take(3, ""));
}

#[test]
fn an_older_one_is_answered_once_and_does_not_loop() {
    let (mut n, sibling) = linked("answer");
    n.on_names(sibling, &message(5, "Morgan", "Phone"));
    assert_eq!(event(&n).2, "Morgan");
    let first = in_flight(&n).expect("answered, as it had not had ours");
    n.on_names(sibling, &message(5, "Morgan", "Phone"));
    assert_eq!(in_flight(&n), Some(first), "one on its way is enough");
    n.on_acked(first);
    assert!(n.persons.names.told(&sibling));
    n.on_names(sibling, &message(5, "Morgan", "Phone"));
    assert_eq!(in_flight(&n), None, "equal: silence");
    n.on_names(sibling, &message(0, "", "Phone"));
    let back = in_flight(&n).expect("older: ours goes back");
    n.on_acked(back);
    n.names_sync_request(sibling, 5, false);
    assert_eq!(in_flight(&n), None);
    n.names_sync_request(sibling, 4, false);
    assert!(in_flight(&n).is_some());
}

/// The name message to the other device that is not yet acknowledged.
fn in_flight(n: &Node) -> Option<u64> {
    n.persons.names.sent.first().map(|s| s.1)
}

fn now() -> u32 {
    super::super::unix_now()
}

#[test]
fn a_device_is_told_only_when_it_acknowledges_and_can_ask_again() {
    let (mut n, sibling) = linked("lost");
    n.set_visible_name(b"Morgan").unwrap();
    let first = in_flight(&n).expect("sent");
    assert!(!n.persons.names.told(&sibling), "queued is not delivered");
    assert!(n.names_missing(&sibling));
    // A carried delivery counts too.
    n.on_carry_acked(first);
    assert!(n.persons.names.told(&sibling));
    // The other device dropped it (read before the device list): it says so
    // in its sync request, with the same version as ours.
    let version = n.persons.names.version();
    n.names_sync_request(sibling, version, true);
    assert!(in_flight(&n).is_some(), "sent again");
    n.on_names(sibling, &message(0, "", "Phone"));
    assert!(!n.names_missing(&sibling));
}

#[test]
fn renames_do_not_pile_up_for_a_device_that_is_away() {
    let (mut n, _) = linked("pile");
    for name in [&b"A"[..], b"B", b"C", b"D"] {
        n.set_visible_name(name).unwrap();
    }
    assert_eq!(n.outbox.len(), 1);
    assert_eq!(n.persons.names.sent.len(), 1);
    assert!(n.outbox.contains_key(&in_flight(&n).unwrap()));
}

#[test]
fn a_version_far_in_the_future_is_refused() {
    assert!(crate::name_version_plausible(now() + 3600, now()));
    assert!(!crate::name_version_plausible(now() + 90_000, now()));
    assert!(crate::name_version_plausible(u32::MAX, 1000), "a clock that is not set cannot judge");
    let (mut n, sibling) = linked("future");
    n.on_names(sibling, &message(u32::MAX, "zzz", "Stolen"));
    assert_eq!(event(&n).2, "", "maximum version refused");
    n.set_visible_name(b"Morgan").unwrap();
    n.on_names(sibling, &message(u32::MAX, "zzz", "Stolen"));
    assert_eq!(event(&n).2, "Morgan");
    // A version already on disk counts as none.
    let d = dir("future-file");
    fs::write(d.join(FILE), format!("{}\nzzz\n", u32::MAX)).unwrap();
    let mut a = AccountNames::load(&d);
    assert_eq!((a.version(), a.name()), (0, ""));
    a.choose("Morgan");
    assert!(a.version() <= now() + 1);
}

#[test]
fn no_device_name_before_the_account_has_a_name() {
    let (mut n, _) = linked("unnamed");
    n.ext.name = "Old".into();
    assert!(n.set_device_name(b"Morgan bedroom PC").is_err());
    assert_eq!(announced(&n), "Old");
    n.set_visible_name(b"Morgan").unwrap();
    n.set_device_name(b"Morgan bedroom PC").unwrap();
    assert_eq!(announced(&n), "Morgan");
}

#[test]
fn a_rename_elsewhere_does_not_bring_the_old_name_back_as_device_name() {
    let mut n = node("creator");
    n.set_visible_name(b"Morgan").unwrap();
    setup(&mut n, person_op::CREATE, "");
    assert_eq!(n.ext.name, "");
    assert_eq!(fs::read_to_string(n.data_dir.join("name.txt")).unwrap().trim(), "");
    assert_eq!(announced(&n), "Morgan");
    assert_eq!(n.device_name(), system_name());
}

#[test]
fn a_changed_device_name_is_told() {
    // The same name was typed as the account name and as this device's name.
    let (mut n, sibling) = linked("changed");
    n.on_names(sibling, &message(5, "Morgan", "Phone"));
    n.ext.name = "Morgan".into();
    let first = in_flight(&n).unwrap();
    n.on_acked(first);
    n.on_names(sibling, &message(6, "Morgan J", "Phone"));
    assert_eq!(n.device_name(), "Morgan");
    assert!(in_flight(&n).is_some(), "the other device still has the old device name");
}

/// The announces sent on a link since the last call.
fn announces(rx: &std::sync::mpsc::Receiver<Vec<u8>>) -> usize {
    rx.try_iter()
        .filter(|p| maarse_core::packet::Header::decode(p).is_ok_and(|(h, _)| h.ptype == maarse_core::packet::PacketType::Announce))
        .count()
}

#[test]
fn a_new_device_announces_when_the_account_name_arrives() {
    let (mut n, sibling) = linked("joined");
    let (tx, rx) = std::sync::mpsc::channel();
    n.links.insert(1, ("tcp in 10.0.0.1:1".into(), tx.into()));
    n.ext.name = "FullTurtlePC".into();
    n.on_names(sibling, &message(5, "Morgan", "Phone"));
    assert_eq!(announces(&rx), 1);
    n.on_names(sibling, &message(6, "Morgan J", "Phone"));
    assert_eq!(announces(&rx), 0, "not on every later rename");
}

#[test]
fn restoring_over_another_account_drops_its_name() {
    let mut a = node("over-a");
    a.set_visible_name(b"Morgan").unwrap();
    setup(&mut a, person_op::CREATE, "");
    let (tx, rx) = std::sync::mpsc::channel();
    a.clients.insert(CLIENT, tx);
    setup(&mut a, person_op::BACKUP, "");
    let code = std::iter::from_fn(|| rx.try_recv().ok())
        .find_map(|f| match Event::decode(&f[2..]) {
            Ok(Event::PersonBackup { code }) => Some(String::from_utf8_lossy(&code).into_owned()),
            _ => None,
        })
        .expect("backup code");
    let (mut b, _) = linked("over-b");
    assert!(b.persons.names.take(now() + 600, "Other"));
    fs::copy(a.data_dir.join(super::super::person::BACKUP_FILE), b.data_dir.join(super::super::person::RESTORE_FILE)).unwrap();
    setup(&mut b, person_op::RESTORE_BACKUP, &code);
    assert_eq!(b.persons.names.name(), "Morgan");
}

#[test]
fn a_stranger_and_a_removed_device_are_ignored() {
    let (mut n, _) = linked("stranger");
    n.on_names(Address([77; 16]), &message(50, "Mallory", "X"));
    assert_eq!(event(&n).2, "");
    let mut alone = node("stranger-alone");
    alone.on_names(Address([77; 16]), &message(50, "Mallory", "X"));
    assert_eq!(event(&alone).2, "");
    assert!(alone.visible_name().is_empty());
}

#[test]
fn version_zero_announces_as_before_and_a_confirmed_name_hides_the_device_name() {
    let (mut n, sibling) = linked("announce");
    n.ext.name = "FullTurtlePC".into();
    assert_eq!(announced(&n), "FullTurtlePC");
    assert_eq!(event(&n).0, 0, "no MeshCore name at version 0");
    n.set_visible_name("Måarse Turtle".as_bytes()).unwrap();
    assert_eq!(announced(&n), "Måarse Turtle");
    let (version, ask, name, devices) = event(&n);
    assert!(version > 0 && !ask);
    assert_eq!(name, "Måarse Turtle");
    assert!(devices.contains(&(n.addr, "FullTurtlePC".into())));
    assert!(devices.contains(&(sibling, String::new())));
    n.set_device_name(b"Desk").unwrap();
    assert_eq!(announced(&n), "Måarse Turtle");
    assert!(event(&n).3.contains(&(n.addr, "Desk".into())));
    assert!(n.set_visible_name(b"  ").is_err());
    assert_eq!(announced(&n), "Måarse Turtle");
    // A device name equal to the account name is shown as the system's name.
    n.set_device_name("Måarse Turtle".as_bytes()).unwrap();
    assert_eq!(n.device_name(), system_name());
}

#[test]
fn without_an_account_the_device_name_is_the_name() {
    let mut n = node("alone");
    n.set_visible_name(b"Boat").unwrap();
    assert_eq!(n.visible_name(), "Boat");
    n.set_visible_name(b"").unwrap();
    assert_eq!(n.visible_name(), "");
}

#[test]
fn an_unknown_device_is_told_when_it_is_heard() {
    let mut n = node("later");
    let other = Identity::from_secret_bytes(&[9; 64]);
    let sibling = other.public().address();
    n.link_with_sibling_for_test(sibling);
    n.set_visible_name(b"Morgan").unwrap();
    assert!(!n.persons.names.told(&sibling));
    n.known.insert(sibling, other.public());
    n.names_heard(sibling);
    let first = in_flight(&n).expect("told when heard");
    n.names_heard(sibling);
    assert_eq!(in_flight(&n), Some(first), "not queued again while on its way");
}

#[test]
fn the_question_waits() {
    let (mut n, _) = linked("ask");
    assert!(!event(&n).1);
    n.persons.names.ask_after = Some(Instant::now());
    assert!(event(&n).1);
    n.names_maintain();
    assert!(n.persons.names.asking);
}

#[test]
fn creating_takes_the_name_and_leaving_clears_both() {
    let mut n = node("leave");
    n.set_visible_name(b"Morgan").unwrap();
    setup(&mut n, person_op::CREATE, "");
    assert_eq!(event(&n).2, "Morgan");
    setup(&mut n, person_op::LEAVE, "");
    assert_eq!(n.visible_name(), "");
    assert_eq!(n.ext.name, "");
    assert!(!n.data_dir.join(FILE).exists());
    assert_eq!(announced(&n), "");
}

#[test]
fn removal_clears_both_names() {
    let mut n = node("removed");
    let master = Identity::from_secret_bytes(&[1; 64]);
    let other = master.address();
    n.link_with_sibling_for_test(other);
    n.ext.name = "Phone".into();
    n.set_visible_name(b"Morgan").unwrap();
    let list = DeviceList::issue(&master, 9, 200, true, &[other]).unwrap();
    let _ = DeviceCert::issue(&master, &n.addr, 0, 100);
    n.on_person(other, op::LIST, &list.to_bytes());
    assert!(!n.is_linked_device());
    assert_eq!((n.visible_name(), n.ext.name.as_str()), ("", ""));
    assert!(!n.data_dir.join(FILE).exists());
}

#[test]
fn backup_and_restore_keep_the_name() {
    let mut a = node("backup-a");
    a.set_visible_name(b"Morgan").unwrap();
    setup(&mut a, person_op::CREATE, "");
    let version = a.persons.names.version();
    let (tx, rx) = std::sync::mpsc::channel();
    a.clients.insert(CLIENT, tx);
    setup(&mut a, person_op::BACKUP, "");
    let code = std::iter::from_fn(|| rx.try_recv().ok())
        .find_map(|f| match Event::decode(&f[2..]) {
            Ok(Event::PersonBackup { code }) => Some(String::from_utf8_lossy(&code).into_owned()),
            _ => None,
        })
        .expect("backup code");
    let mut b = node("backup-b");
    fs::copy(a.data_dir.join(super::super::person::BACKUP_FILE), b.data_dir.join(super::super::person::RESTORE_FILE)).unwrap();
    setup(&mut b, person_op::RESTORE_BACKUP, &code);
    assert_eq!((b.persons.names.version(), b.persons.names.name()), (version, "Morgan"));
    assert_eq!(announced(&b), "Morgan");
}

#[test]
fn the_file_is_read_back_and_a_damaged_one_does_no_harm() {
    let d = dir("file");
    let mut a = AccountNames::default();
    a.take(12, "Måarse Turtle");
    a.device(Address([3; 16])).2 = "Living room PC".into();
    a.device(Address([3; 16])).1 = true;
    a.save(&d);
    let b = AccountNames::load(&d);
    assert_eq!((b.version(), b.name()), (12, "Måarse Turtle"));
    assert_eq!(b.devices, vec![(Address([3; 16]), true, "Living room PC".to_string())]);
    fs::write(d.join(FILE), b"\0\0garbage\nx y\n\xff\n").unwrap();
    let c = AccountNames::load(&d);
    assert_eq!((c.version(), c.name()), (0, ""));
    assert!(c.devices.is_empty());
}
