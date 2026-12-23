//! The account's one name (docs/concepts/identity-and-keys.md).
//!
//! What others see is the account name, once the person has chosen one; the
//! names of the single devices are seen by the account's own devices only.
//! Both travel between own devices in `person::NAMES` messages, end-to-end
//! encrypted and accepted only from a device on the signed device list. The
//! newest account name wins (version, then the bytewise greater name).
//!
//! `account-name.txt`: the version, the account name, then one line per other
//! own device: address, whether it has been told our names (0/1), its name.
//! `name.txt` stays this device's own name.

use super::{Node, Pending, unix_now};
use maarse_core::Address;
use maarse_core::appdata;
use maarse_core::companion::{Event, text};
use maarse_core::content::{self, person as op};
use std::fs;
use std::path::Path;
use std::time::{Duration, Instant};

/// How long a sent name message is on its way (the router tries four hours).
const IN_FLIGHT: Duration = Duration::from_secs(4 * 3600);

const FILE: &str = "account-name.txt";
/// The question for a name waits this long after start or linking, so that a
/// name already chosen on another device arrives first.
const ASK_AFTER: Duration = Duration::from_secs(120);

/// The account name and the names of the other own devices, as this device knows them.
/// The sensors, radios and links keep working without a name; this is only what people read.
#[derive(Default)]
pub(super) struct AccountNames {
    /// 0 = no account name chosen.
    version: u32,
    name: String,
    /// Other own devices: address, told our names, its name.
    devices: Vec<(Address, bool, String)>,
    ask_after: Option<Instant>,
    /// Name messages not yet acknowledged: device, message, content, when.
    sent: Vec<(Address, u64, Vec<u8>, Instant)>,
    /// Whether the clients were last told to ask.
    asking: bool,
}

/// A cleaned name as a string; empty if nothing is left.
fn clean(raw: &[u8]) -> String {
    appdata::clean_name(raw).map(|n| String::from_utf8_lossy(&n).into_owned()).unwrap_or_default()
}

/// A cleaned name cut to the length of an announced name.
fn short_name(s: &str) -> heapless::Vec<u8, { appdata::MAX_NAME }> {
    appdata::clean_name(s.as_bytes()).unwrap_or_default()
}

/// What the system calls this machine, for a device nobody has named.
fn system_name() -> String {
    let n = match crate::SYSTEM_NAME.get() {
        Some(n) => n.clone(),
        None if crate::web::TRUST_INGRESS.load(std::sync::atomic::Ordering::Relaxed) => "Home Assistant".into(),
        None => crate::lan_announce::computer_name(),
    };
    clean(n.as_bytes())
}

impl AccountNames {
    /// Reads `account-name.txt`; an implausible version or empty name counts as no name chosen.
    pub(super) fn load(dir: &Path) -> Self {
        let s = super::datafiles::read_text(dir, FILE);
        let mut lines = s.lines();
        let version: u32 = lines.next().and_then(|l| l.trim().parse().ok()).unwrap_or(0);
        let name = clean(lines.next().unwrap_or("").as_bytes());
        let devices = lines
            .filter_map(|l| {
                let mut f = l.splitn(3, ' ');
                let a = super::parse_addr(f.next()?)?;
                let told = f.next()? == "1";
                Some((a, told, clean(f.next().unwrap_or("").as_bytes())))
            })
            .collect();
        let valid = !name.is_empty() && version != 0 && crate::name_version_plausible(version, unix_now());
        let (version, name) = if valid { (version, name) } else { (0, String::new()) };
        AccountNames { version, name, devices, ask_after: Some(Instant::now() + ASK_AFTER), ..Default::default() }
    }

    /// Writes `account-name.txt`, or removes it when there is nothing to keep.
    fn save(&self, dir: &Path) {
        if self.version == 0 && self.devices.is_empty() {
            let _ = fs::remove_file(dir.join(FILE));
            return;
        }
        let mut s = format!("{}\n{}\n", self.version, self.name);
        for (a, told, name) in &self.devices {
            s.push_str(&format!("{} {} {name}\n", crate::debug::hex(&a.0), *told as u8));
        }
        super::datafiles::write(dir, FILE, &s);
    }

    /// Version of the account name; 0 when none is chosen.
    pub(super) fn version(&self) -> u32 {
        self.version
    }

    /// The account name.
    pub(super) fn name(&self) -> &str {
        &self.name
    }

    /// The entry of an own device, made if it is missing.
    fn device(&mut self, a: Address) -> &mut (Address, bool, String) {
        let i = self.devices.iter().position(|d| d.0 == a).unwrap_or_else(|| {
            self.devices.push((a, false, String::new()));
            self.devices.len() - 1
        });
        &mut self.devices[i]
    }

    /// Has this device been told our names?
    fn told(&self, a: &Address) -> bool {
        self.devices.iter().any(|d| d.0 == *a && d.1)
    }

    /// Takes `(version, name)` if it is newer than ours.
    pub(super) fn take(&mut self, version: u32, name: &str) -> bool {
        if version == 0
            || name.is_empty()
            || !crate::name_version_plausible(version, unix_now())
            || (version, name.as_bytes()) <= (self.version, self.name.as_bytes())
        {
            return false;
        }
        self.version = version;
        self.name = name.to_string();
        true
    }

    /// A name chosen here: later than every name before it.
    fn choose(&mut self, name: &str) {
        self.version = unix_now().max(self.version.saturating_add(1));
        self.name = name.to_string();
    }
}

impl Node {
    /// The account name, when this device is in an account that has one.
    fn account_name(&self) -> Option<&str> {
        let n = &self.persons.names;
        (self.is_linked_device() && n.version > 0).then_some(n.name.as_str())
    }

    /// The name others see.
    pub(super) fn visible_name(&self) -> &str {
        self.account_name().unwrap_or(&self.ext.name)
    }

    /// The name of this device, as the account's own devices see it.
    pub(super) fn device_name(&self) -> String {
        if self.ext.name.is_empty() || self.account_name() == Some(self.ext.name.as_str()) {
            system_name()
        } else {
            self.ext.name.clone()
        }
    }

    /// Should the person be asked for an account name?
    fn asks_for_name(&self) -> bool {
        let n = &self.persons.names;
        self.is_linked_device() && n.version == 0 && n.ask_after.is_none_or(|t| Instant::now() >= t)
    }

    /// The `Names` event: the account name and the name of every own device.
    pub(super) fn names_event(&self) -> Event {
        let n = &self.persons.names;
        let mut devices = heapless::Vec::new();
        let listed = self.own_devices();
        for d in if listed.is_empty() { vec![self.addr] } else { listed } {
            let name = if d == self.addr {
                self.device_name()
            } else {
                n.devices.iter().find(|x| x.0 == d).map(|x| x.2.clone()).unwrap_or_default()
            };
            let _ = devices.push((d, short_name(&name)));
        }
        let account = self.account_name().unwrap_or("");
        Event::Names { version: if account.is_empty() { 0 } else { n.version }, ask: self.asks_for_name(), name: short_name(account), devices }
    }

    /// Tells the clients the names as they are now.
    pub(super) fn names_changed(&mut self) {
        self.persons.names.asking = self.asks_for_name();
        let name = text(self.visible_name().as_bytes());
        self.broadcast(&Event::Name { name });
        let ev = self.names_event();
        self.broadcast(&ev);
    }

    /// Our names to one of our own devices. A device we have no keys for yet
    /// stays untold and is told when it is heard.
    fn tell_names(&mut self, device: Address) {
        if !self.is_sibling(&device) {
            return;
        }
        let account = short_name(self.account_name().unwrap_or(""));
        let version = if account.is_empty() { 0 } else { self.persons.names.version };
        let own = short_name(&self.device_name());
        let mut b = vec![content::PERSON, op::NAMES];
        b.extend_from_slice(&version.to_le_bytes());
        b.push(account.len() as u8);
        b.extend_from_slice(&account);
        b.push(own.len() as u8);
        b.extend_from_slice(&own);
        // One on its way is enough; one with older names is taken back.
        if let Some(i) = self.persons.names.sent.iter().position(|s| s.0 == device) {
            let (_, msg_id, content, at) = &self.persons.names.sent[i];
            let ours = self.outbox.get(msg_id);
            if *content == b && ours.is_some_and(|m| m.deposited || at.elapsed() < IN_FLIGHT) {
                return;
            }
            let msg_id = *msg_id;
            self.persons.names.sent.remove(i);
            if ours.is_some() {
                self.router.give_up(msg_id);
                self.awaiting.remove(&msg_id);
                self.drop_own_copy(msg_id);
                self.forget_outgoing(msg_id);
            }
        }
        if let Ok(msg_id) = self.send_sealed(device, &b, Pending::Message) {
            self.persons.names.sent.push((device, msg_id, b, Instant::now()));
        }
    }

    /// The device itself has acknowledged `msg_id`: if it was our names, it
    /// has been told.
    pub(super) fn names_acked(&mut self, msg_id: u64) {
        let Some(i) = self.persons.names.sent.iter().position(|s| s.1 == msg_id) else { return };
        let device = self.persons.names.sent.remove(i).0;
        self.persons.names.device(device).1 = true;
        self.persons.names.save(&self.data_dir);
    }

    /// Something of ours changed: every own device is to be told again.
    fn tell_all_names(&mut self) {
        for d in &mut self.persons.names.devices {
            d.1 = false;
        }
        self.persons.names.save(&self.data_dir);
        for d in self.own_devices() {
            self.tell_names(d);
        }
    }

    /// `SetName`: the name others see. `Err` when an account is given no name.
    pub(super) fn set_visible_name(&mut self, raw: &[u8]) -> Result<(), &'static str> {
        let name = clean(raw);
        if self.is_linked_device() {
            if name.is_empty() {
                return Err("Write a name.");
            }
            if self.account_name() != Some(name.as_str()) {
                self.persons.names.choose(&name);
                self.tell_all_names();
            }
        } else {
            self.ext.name = name;
            self.write_device_name();
        }
        self.names_changed();
        self.announce();
        Ok(())
    }

    /// `PersonSetup DEVICE_NAME`: the name of this device.
    pub(super) fn set_device_name(&mut self, raw: &[u8]) -> Result<(), &'static str> {
        // Until the account has a name, this one would be what everybody sees.
        if self.is_linked_device() && self.account_name().is_none() {
            return Err("Choose the name others should see first.");
        }
        self.ext.name = clean(raw);
        self.write_device_name();
        self.tell_all_names();
        self.names_changed();
        // Others only see it without an account.
        if self.account_name().is_none() {
            self.announce();
        }
        Ok(())
    }

    /// Writes this device's name to `name.txt`.
    pub(super) fn write_device_name(&mut self) {
        super::datafiles::write(&self.data_dir, "name.txt", &format!("{}\n", self.ext.name));
    }

    /// A new account on this device (created or restored from the words): the
    /// name others already see becomes the account name.
    pub(super) fn names_on_create(&mut self) {
        self.names_reset();
        if !self.ext.name.is_empty() {
            let name = self.ext.name.clone();
            self.persons.names.choose(&name);
            self.persons.names.save(&self.data_dir);
            // It is the account's name now, not a name of this device.
            self.ext.name.clear();
            self.write_device_name();
        }
    }

    /// Forgets the names of an account (before joining one).
    pub(super) fn names_reset(&mut self) {
        self.persons.names = AccountNames { ask_after: Some(Instant::now() + ASK_AFTER), ..Default::default() };
        self.persons.names.save(&self.data_dir);
    }

    /// This device left the account or was removed: it stops using the
    /// account's name, and its device name does not become public.
    pub(super) fn names_on_leave(&mut self) {
        self.names_reset();
        self.ext.name.clear();
        self.write_device_name();
    }

    /// This device has been linked: ask for the account's name (version 0, so
    /// the others answer with it) and tell them what this device is called.
    pub(super) fn names_on_join(&mut self) {
        self.tell_all_names();
    }

    /// `NAMES` from another device.
    pub(super) fn on_names(&mut self, from: Address, data: &[u8]) {
        if !self.is_sibling(&from) {
            return self.log("names ignored: not one of our devices");
        }
        let field = |at: usize| -> Option<(&[u8], usize)> {
            let n = *data.get(at)? as usize;
            (n <= appdata::MAX_NAME).then_some(())?;
            Some((data.get(at + 1..at + 1 + n)?, at + 1 + n))
        };
        let Some(version) = data.get(..4).and_then(|v| v.try_into().ok()).map(u32::from_le_bytes) else { return };
        let Some((account, next)) = field(4) else { return };
        let Some((device, _)) = field(next) else { return };
        let (account, device) = (clean(account), clean(device));
        let version = if account.is_empty() { 0 } else { version };
        let ours = self.account_name().map_or((0, Vec::new()), |n| (self.persons.names.version, n.as_bytes().to_vec()));
        let older = (version, account.as_bytes()) < (ours.0, &ours.1[..]);
        let was_unnamed = self.persons.names.version == 0;
        let device_name = self.device_name();
        let taken = self.persons.names.take(version, &account);
        let entry = self.persons.names.device(from);
        let renamed = entry.2 != device;
        entry.2 = device;
        self.persons.names.save(&self.data_dir);
        // A new account name can change what this device is called.
        if self.device_name() != device_name {
            self.tell_all_names();
        } else if older || !self.persons.names.told(&from) {
            // Answered when theirs is older, or if they have not had ours.
            self.tell_names(from);
        }
        if taken || renamed {
            self.names_changed();
        }
        // A newly linked device has been announcing its own name until now.
        if was_unnamed && self.persons.names.version > 0 {
            self.announce();
        }
    }

    /// An own device was heard.
    pub(super) fn names_heard(&mut self, device: Address) {
        if self.is_sibling(&device) && !self.persons.names.told(&device) {
            self.tell_names(device);
        }
    }

    /// Whether we have no name for `device` (asked for in the sync request).
    pub(super) fn names_missing(&self, device: &Address) -> bool {
        !self.persons.names.devices.iter().any(|d| d.0 == *device && !d.2.is_empty())
    }

    /// The version another device has, from its sync request, and whether it
    /// lacks our device name.
    pub(super) fn names_sync_request(&mut self, from: Address, version: u32, missing: bool) {
        if version != self.persons.names.version || missing {
            self.tell_names(from);
        }
    }

    /// Tells the clients when the time to ask for a name has come.
    pub(super) fn names_maintain(&mut self) {
        if self.asks_for_name() != self.persons.names.asking {
            self.names_changed();
        }
    }
}

#[cfg(test)]
mod tests;
