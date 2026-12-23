//! Groups, the access matrix, and the rules that stop anyone from gaining rights they do not have.
//!
//! This file defines what a group *is* (its cells). Who has which group on which backbone lives with the
//! accounts (`accounts.rs`, package 1A) and is read and written through the [`People`] trait, so there is one
//! source of truth for it.
//!
//! The operations are pure (no file, no clock): `access.rs` loads the [`Store`], calls one operation, saves
//! the result and writes the audit entry. Every operation checks the actor itself, so a caller that forgets
//! the gate still cannot escalate.
//!
//! Rules (each has a test with a negative control):
//! * deny by default: a person without a group has no rights;
//! * nobody gives a cell, a group or a membership more than they have on that backbone;
//! * the Owner column is locked and cannot be renamed or deleted;
//! * nobody changes their own groups;
//! * nobody changes a person who has more rights than they have;
//! * only an Owner can do what would let someone sign in as an Owner or an administrator, or take that standing
//!   away (see [`Store::administrator`]);
//! * there is always at least one Owner, and one with a second factor when there was one.

use super::rows::{Level, Levels, OWNER, ROWS, Row, default_levels};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::collections::BTreeMap;

/// The backbone of this server. Connected backbones (stage 3) get ids of their own.
pub const LOCAL: &str = "local";
/// "All backbones" in an assignment.
pub const ALL: &str = "*";
/// The built-in Admin group.
pub const ADMIN: &str = "admin";

/// Why an access operation was refused.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AccessError {
    /// A stable word for the page: `escalation`, `owner_locked`, `self_change`, `last_owner`, ...
    pub code: &'static str,
    pub message: String,
}

/// Making an error and its HTTP status.
impl AccessError {
    /// An error with a code and a message for the person.
    pub fn new(code: &'static str, message: impl Into<String>) -> AccessError {
        AccessError { code, message: message.into() }
    }

    /// The HTTP status of the code; codes not listed answer 403.
    pub fn status(&self) -> u16 {
        match self.code {
            "bad_request" | "bad_level" | "bad_name" => 400,
            "unknown_group" | "unknown_account" | "unknown_token" | "unknown_session" => 404,
            "exists" | "in_use" => 409,
            "storage" => 500,
            _ => 403,
        }
    }
}

/// One group given to a person on one backbone (or on [`ALL`]).
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Assignment {
    pub backbone: String,
    pub group: String,
}

/// What the access layer needs to know about a person; the accounts module (package 1A) is the source.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Person {
    pub id: String,
    pub login: String,
    pub display: String,
    pub groups: Vec<Assignment>,
    pub second_factor: bool,
    pub disabled: bool,
}

/// The accounts, as the access layer sees them. `AuthPeople` (access.rs) is the real one, `Mem` in the tests.
pub trait People {
    fn person(&self, id: &str) -> Option<Person>;
    fn all(&self) -> Vec<Person>;
    /// Replaces the groups of a person. The accounts module repeats the Owner rule on its side.
    fn set_groups(&self, actor: &str, id: &str, groups: Vec<Assignment>) -> Result<(), AccessError>;
}

/// Who is doing it.
#[derive(Debug, Clone)]
pub struct Actor {
    /// The account id (never the login name).
    pub account: String,
    pub ip: String,
    /// `session`, `token` or `local`.
    pub via: String,
}

/// Who acts, the accounts and the existing backbones, as one operation gets them.
pub struct Ctx<'a> {
    pub actor: &'a Actor,
    pub people: &'a dyn People,
    /// Ids of the backbones that exist (always includes [`LOCAL`]).
    pub backbones: &'a [String],
}

/// What an operation changed, for the audit log.
#[derive(Debug, Clone)]
pub struct Change {
    pub action: &'static str,
    pub row: Option<&'static str>,
    pub target: String,
    pub before: Value,
    pub after: Value,
}

/// A group: its id, name and cells by row id.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Group {
    pub id: String,
    pub name: String,
    pub cells: BTreeMap<String, Level>,
}

/// Reading and writing the cells of a group.
impl Group {
    /// Is this the Owner group, which cannot be changed?
    pub fn locked(&self) -> bool {
        self.id == OWNER
    }

    /// The group's cells as levels. The Owner group is always the maximum; unknown rows and levels a row does
    /// not have are left out.
    pub fn levels(&self) -> Levels {
        if self.locked() {
            return Levels::owner();
        }
        let mut levels = Levels::NONE;
        for (id, level) in &self.cells {
            if let Some(row) = Row::from_id(id)
                && row.level_is_valid(*level)
            {
                levels.set(row, *level);
            }
        }
        levels
    }

    /// Replaces the cells with one cell for every row.
    fn set_levels(&mut self, levels: &Levels) {
        self.cells = ROWS.iter().map(|info| (info.id.to_string(), levels.get(info.row))).collect();
    }
}

/// The groups, as kept in `access.json`.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Store {
    pub version: u32,
    pub groups: Vec<Group>,
    /// Stands in for a file that cannot be read: it is never saved.
    #[serde(skip)]
    pub damaged: bool,
}

/// The default store is [`Store::fresh`].
impl Default for Store {
    /// Same as [`Store::fresh`].
    fn default() -> Self {
        Store::fresh()
    }
}

/// A default group with the cells of column `column` of the defaults.
fn builtin(id: &str, name: &str, column: usize) -> Group {
    let mut group = Group { id: id.into(), name: name.into(), cells: BTreeMap::new() };
    group.set_levels(&default_levels(column));
    group
}

/// Owners that count (not disabled), and those with a second factor.
fn owners_of(persons: &[Person]) -> (usize, usize) {
    let owners: Vec<&Person> = persons.iter().filter(|p| !p.disabled && p.groups.iter().any(|a| a.group == OWNER && (a.backbone == LOCAL || a.backbone == ALL))).collect();
    (owners.len(), owners.iter().filter(|p| p.second_factor).count())
}

/// Refuses a change that would leave no Owner, or no Owner with a second factor when there was one.
fn owner_rule(before: &[Person], after: &[Person]) -> Result<(), AccessError> {
    let ((before_all, before_2fa), (after_all, after_2fa)) = (owners_of(before), owners_of(after));
    if before_all >= 1 && after_all == 0 {
        return Err(AccessError::new("last_owner", "There must always be at least one Owner."));
    }
    if before_2fa >= 1 && after_2fa == 0 {
        return Err(AccessError::new("last_owner", "There must always be at least one Owner with two-factor login."));
    }
    Ok(())
}

/// The operations on groups and memberships, each checking the actor itself.
impl Store {
    /// The four default groups.
    pub fn fresh() -> Store {
        Store {
            version: 1,
            groups: vec![builtin(OWNER, "Owner", 0), builtin("admin", "Admin", 1), builtin("operator", "Operator", 2), builtin("viewer", "Viewer", 3)],
            damaged: false,
        }
    }

    /// What applies while `access.json` cannot be read: the Owner, and nobody else has any right.
    pub fn locked() -> Store {
        let mut store = Store::fresh();
        for group in store.groups.iter_mut().filter(|g| g.id != OWNER) {
            group.set_levels(&Levels::NONE);
        }
        store.damaged = true;
        store
    }

    /// Repairs a store read from disk: the Owner group is always whole and locked, cells are valid.
    pub fn normalize(&mut self) {
        match self.groups.iter_mut().find(|g| g.id == OWNER) {
            Some(owner) => {
                owner.name = "Owner".into();
                owner.set_levels(&Levels::owner());
            }
            None => self.groups.insert(0, builtin(OWNER, "Owner", 0)),
        }
        for group in &mut self.groups {
            let levels = group.levels();
            group.set_levels(&levels);
        }
    }

    /// The group with this id, or `None`.
    pub fn group(&self, id: &str) -> Option<&Group> {
        self.groups.iter().find(|g| g.id == id)
    }

    /// The groups of an assignment list that count on `backbone`. Asking for [`ALL`] gives only the ones
    /// that hold everywhere.
    pub fn groups_on<'a>(assignments: &'a [Assignment], backbone: &str) -> Vec<&'a str> {
        let mut out: Vec<&str> = Vec::new();
        for a in assignments {
            if (a.backbone == ALL || a.backbone == backbone) && !out.contains(&a.group.as_str()) {
                out.push(&a.group);
            }
        }
        out
    }

    /// Effective levels on a backbone: the most permissive cell of the groups there, additive. Unknown
    /// groups give nothing (deny by default).
    pub fn levels_for(&self, assignments: &[Assignment], backbone: &str) -> Levels {
        let mut levels = Levels::NONE;
        for id in Self::groups_on(assignments, backbone) {
            if let Some(g) = self.group(id) {
                levels.union(&g.levels());
            }
        }
        levels
    }

    /// An account that only an Owner can take over: it holds Owner or Admin, or a group that manages people or
    /// the matrix, on any backbone (also one that is not connected now).
    pub fn administrator(&self, assignments: &[Assignment]) -> bool {
        assignments.iter().any(|a| {
            a.group == OWNER
                || a.group == ADMIN
                || self.group(&a.group).map(Group::levels).is_some_and(|l| l.get(Row::People) == Level::Change || l.get(Row::AccessMatrix) == Level::Change)
        })
    }

    /// The refusal for a non-Owner who would take over such an account, or make it an ordinary one first.
    pub(super) fn admin_locked() -> AccessError {
        AccessError::new("admin_locked", "Only an Owner can do that to an Owner or an Admin.")
    }

    /// The levels of an account on a backbone; nothing for an unknown or disabled account.
    pub fn effective(&self, people: &dyn People, account: &str, backbone: &str) -> Levels {
        people.person(account).filter(|p| !p.disabled).map_or(Levels::NONE, |p| self.levels_for(&p.groups, backbone))
    }

    /// The actor's own levels on a backbone; an API token has none here.
    pub(super) fn actor_levels(&self, ctx: &Ctx, backbone: &str) -> Levels {
        if ctx.actor.via == "token" {
            return Levels::NONE;
        }
        self.effective(ctx.people, &ctx.actor.account, backbone)
    }

    /// Is the actor an Owner of this server? A token never is.
    pub(super) fn actor_is_owner(&self, ctx: &Ctx) -> bool {
        // Owner of this server: an Owner on a connected backbone only is not one here.
        ctx.actor.via != "token" && ctx.people.person(&ctx.actor.account).is_some_and(|p| p.groups.iter().any(|a| a.group == OWNER && (a.backbone == LOCAL || a.backbone == ALL)))
    }

    /// The actor must hold `row` at `level` on this server. Tokens never do, whatever their scope says.
    pub(super) fn require(&self, ctx: &Ctx, row: Row, level: Level) -> Result<Levels, AccessError> {
        if ctx.actor.via == "token" {
            return Err(AccessError::new("token_cannot", "An API token cannot manage access."));
        }
        let mine = self.actor_levels(ctx, LOCAL);
        if mine.get(row) < level {
            return Err(AccessError::new("forbidden", format!("You need {} on \"{}\".", level.as_str(), row.info().title)));
        }
        Ok(mine)
    }

    // ---------- the matrix ----------

    /// Sets one cell of a group. Refused above the actor's own level on any backbone where the group is used,
    /// and, for a non-Owner, when it would turn an administrator into an ordinary account.
    pub fn set_cell(&mut self, ctx: &Ctx, group_id: &str, row_id: &str, level_text: &str) -> Result<Change, AccessError> {
        let mine = self.require(ctx, Row::AccessMatrix, Level::Change)?;
        let row = Row::from_id(row_id).ok_or_else(|| AccessError::new("bad_request", "Unknown permission row."))?;
        let level = Level::parse(level_text).ok_or_else(|| AccessError::new("bad_level", "A level is none, view or change."))?;
        let group = self.group(group_id).ok_or_else(|| AccessError::new("unknown_group", "No such group."))?;
        if group.locked() {
            return Err(AccessError::new("owner_locked", "The Owner group cannot be changed."));
        }
        if !row.level_is_valid(level) {
            return Err(AccessError::new("bad_level", format!("\"{}\" has no {} level.", row.info().title, level.as_str())));
        }
        if mine.get(row) < level {
            return Err(AccessError::new("escalation", format!("You cannot give more than you have: you have {} on \"{}\".", mine.get(row).as_str(), row.info().title)));
        }
        let before = group.levels().get(row);
        // The cell counts wherever the group is given: the maker needs the right on each of those backbones.
        if level > before {
            for person in ctx.people.all() {
                for held in person.groups.iter().filter(|a| a.group == group_id) {
                    let there: Vec<&str> = if held.backbone == ALL { ctx.backbones.iter().map(String::as_str).collect() } else { vec![held.backbone.as_str()] };
                    if let Some(b) = there.iter().find(|b| self.actor_levels(ctx, b).get(row) < level) {
                        return Err(AccessError::new("escalation", format!("This group is also used on \"{b}\", where you do not have that right yourself.")));
                    }
                }
            }
        }
        // Lowering a group must not turn an administrator into somebody a non-Owner can take over.
        if !self.actor_is_owner(ctx) {
            let mut after = self.clone();
            after.groups.iter_mut().find(|g| g.id == group_id).expect("found above").cells.insert(row.id().to_string(), level);
            if ctx.people.all().iter().any(|p| self.administrator(&p.groups) && !after.administrator(&p.groups)) {
                return Err(Self::admin_locked());
            }
        }
        let group = self.groups.iter_mut().find(|g| g.id == group_id).expect("found above");
        group.cells.insert(row.id().to_string(), level);
        Ok(Change {
            action: "access.cell.set", row: Some(row.id()), target: format!("{group_id}/{}", row.id()),
            before: json!({"level": before.as_str()}), after: json!({"level": level.as_str()}),
        })
    }

    /// Trims a group name; refuses an empty one, more than 40 characters or control characters.
    fn clean_name(name: &str) -> Result<String, AccessError> {
        let name = name.trim();
        if name.is_empty() || name.chars().count() > 40 || name.chars().any(char::is_control) {
            return Err(AccessError::new("bad_name", "A group name is 1 to 40 characters."));
        }
        Ok(name.to_string())
    }

    /// Is the name used by another group than `except`? ASCII case is ignored.
    fn name_taken(&self, name: &str, except: Option<&str>) -> bool {
        self.groups.iter().any(|g| Some(g.id.as_str()) != except && g.name.eq_ignore_ascii_case(name))
    }

    /// A new group, empty or a copy of another. `new_id` comes from the caller (random in production).
    pub fn create_group(&mut self, ctx: &Ctx, name: &str, copy_of: Option<&str>, new_id: &str) -> Result<Change, AccessError> {
        let mine = self.require(ctx, Row::AccessMatrix, Level::Change)?;
        let name = Self::clean_name(name)?;
        if self.name_taken(&name, None) {
            return Err(AccessError::new("exists", "A group with that name exists."));
        }
        let levels = match copy_of {
            Some(id) => self.group(id).ok_or_else(|| AccessError::new("unknown_group", "No such group to copy."))?.levels(),
            None => Levels::NONE,
        };
        if !mine.dominates(&levels) {
            return Err(AccessError::new("escalation", "You cannot make a group with more rights than you have."));
        }
        if self.group(new_id).is_some() || new_id == ALL || new_id == LOCAL || new_id.is_empty() {
            return Err(AccessError::new("exists", "That group id is taken."));
        }
        let mut group = Group { id: new_id.to_string(), name: name.clone(), cells: BTreeMap::new() };
        group.set_levels(&levels);
        self.groups.push(group);
        Ok(Change {
            action: "access.group.create", row: Some("access_matrix"), target: new_id.to_string(),
            before: Value::Null, after: json!({"name": name, "copyOf": copy_of}),
        })
    }

    /// Renames a group; not the Owner group, and not to a name in use.
    pub fn rename_group(&mut self, ctx: &Ctx, group_id: &str, name: &str) -> Result<Change, AccessError> {
        self.require(ctx, Row::AccessMatrix, Level::Change)?;
        let name = Self::clean_name(name)?;
        let group = self.group(group_id).ok_or_else(|| AccessError::new("unknown_group", "No such group."))?;
        if group.locked() {
            return Err(AccessError::new("owner_locked", "The Owner group cannot be renamed."));
        }
        if self.name_taken(&name, Some(group_id)) {
            return Err(AccessError::new("exists", "A group with that name exists."));
        }
        let before = group.name.clone();
        self.groups.iter_mut().find(|g| g.id == group_id).expect("found above").name = name.clone();
        Ok(Change { action: "access.group.rename", row: Some("access_matrix"), target: group_id.to_string(), before: json!({"name": before}), after: json!({"name": name}) })
    }

    /// Deletes a group that nobody has; not the Owner group.
    pub fn delete_group(&mut self, ctx: &Ctx, group_id: &str) -> Result<Change, AccessError> {
        self.require(ctx, Row::AccessMatrix, Level::Change)?;
        let group = self.group(group_id).ok_or_else(|| AccessError::new("unknown_group", "No such group."))?;
        if group.locked() {
            return Err(AccessError::new("owner_locked", "The Owner group cannot be deleted."));
        }
        if ctx.people.all().iter().any(|p| p.groups.iter().any(|a| a.group == group_id)) {
            return Err(AccessError::new("in_use", "Some people have this group. Give them another group first."));
        }
        let before = json!({"name": group.name, "cells": group.cells});
        self.groups.retain(|g| g.id != group_id);
        Ok(Change { action: "access.group.delete", row: Some("access_matrix"), target: group_id.to_string(), before, after: Value::Null })
    }

    // ---------- people ----------

    /// Sets the groups a person has on one backbone (an empty list takes them all away there). Written
    /// through [`People::set_groups`] only when every rule holds.
    pub fn assign(&self, ctx: &Ctx, account: &str, backbone: &str, groups: &[String]) -> Result<Change, AccessError> {
        let mine_local = self.require(ctx, Row::People, Level::Change)?;
        if ctx.actor.account.eq_ignore_ascii_case(account) {
            return Err(AccessError::new("self_change", "Nobody changes their own groups."));
        }
        let target = ctx.people.person(account).ok_or_else(|| AccessError::new("unknown_account", "No such person."))?;
        if backbone != ALL && !ctx.backbones.iter().any(|b| b == backbone) {
            return Err(AccessError::new("bad_request", "No such backbone."));
        }
        let mut wanted: Vec<String> = Vec::new();
        for id in groups {
            if self.group(id).is_none() {
                return Err(AccessError::new("unknown_group", "No such group."));
            }
            if !wanted.contains(id) {
                wanted.push(id.clone());
            }
        }
        // What the actor has on the backbone in question; for "all backbones" only what holds everywhere.
        let mine = if backbone == LOCAL { mine_local } else { self.actor_levels(ctx, backbone) };
        if mine.get(Row::People) < Level::Change {
            return Err(AccessError::new("forbidden", "You need to manage people on that backbone."));
        }
        let mut new_levels = Levels::NONE;
        for id in &wanted {
            new_levels.union(&self.group(id).expect("checked").levels());
        }
        if !mine.dominates(&new_levels) {
            return Err(AccessError::new("escalation", "You cannot give a group with more rights than you have on that backbone."));
        }
        let had_owner_here = target.groups.iter().any(|a| a.backbone == backbone && a.group == OWNER);
        if (wanted.iter().any(|g| g == OWNER) || had_owner_here) && !self.actor_is_owner(ctx) {
            return Err(AccessError::new("owner_locked", "Only an Owner can give or take the Owner group."));
        }
        // Nobody changes a person who has more rights than they have themselves.
        if !mine.dominates(&self.levels_for(&target.groups, backbone)) {
            return Err(AccessError::new("escalation", "That person has more rights than you have, so you cannot change their groups."));
        }
        let mut new_groups: Vec<Assignment> = target.groups.iter().filter(|a| a.backbone != backbone).cloned().collect();
        new_groups.extend(wanted.iter().map(|g| Assignment { backbone: backbone.to_string(), group: g.clone() }));
        if self.administrator(&target.groups) && !self.administrator(&new_groups) && !self.actor_is_owner(ctx) {
            return Err(Self::admin_locked());
        }
        let before_all = ctx.people.all();
        let after_all: Vec<Person> = before_all.iter().map(|p| if p.id == target.id { Person { groups: new_groups.clone(), ..p.clone() } } else { p.clone() }).collect();
        owner_rule(&before_all, &after_all)?;
        ctx.people.set_groups(&ctx.actor.account, &target.id, new_groups.clone())?;
        Ok(Change {
            action: "access.assign", row: Some("people"), target: format!("{}@{backbone}", target.id),
            before: json!({"login": target.login, "groups": target.groups}), after: json!({"login": target.login, "groups": new_groups}),
        })
    }

    /// May this account be removed, or lose its second factor, without breaking the Owner rule? The
    /// accounts module can ask before it does either.
    pub fn owner_guard(&self, people: &dyn People, account: &str, removing: bool) -> Result<(), AccessError> {
        let before = people.all();
        let after: Vec<Person> = before
            .iter()
            .filter(|p| !(removing && p.id == account))
            .map(|p| if p.id == account { Person { second_factor: false, ..p.clone() } } else { p.clone() })
            .collect();
        owner_rule(&before, &after)
    }

    // ---------- plain words ----------

    /// What a set of levels allows, in sentences for the page. Nothing here decides access.
    pub fn describe(levels: &Levels) -> Value {
        /// Joins the items with commas and a final "and".
        fn list(items: &[String]) -> String {
            match items.len() {
                0 => String::new(),
                1 => items[0].clone(),
                n => format!("{} and {}", items[..n - 1].join(", "), items[n - 1]),
            }
        }
        let (mut see, mut change, mut cannot, mut needs_code) = (Vec::new(), Vec::new(), Vec::new(), Vec::new());
        for info in ROWS {
            let level = levels.get(info.row);
            if level >= Level::View && info.view && !info.view_text.is_empty() {
                see.push(info.view_text.to_string());
            }
            if level == Level::Change && info.change {
                change.push(info.change_text.to_string());
            }
            if level == Level::None {
                cannot.push(info.title.to_string());
            }
            if level != Level::None && info.row.is_dangerous_at(level) {
                needs_code.push(info.title.to_string());
            }
        }
        let remote = [Row::RemoteSettings, Row::RemoteRestartFirmware, Row::RemoteTerminal].iter().any(|r| levels.get(*r) > Level::None);
        let mut sentences = Vec::new();
        if !see.is_empty() { sentences.push(format!("Can {}.", list(&see))); }
        if !change.is_empty() { sentences.push(format!("Can {}.", list(&change))); }
        if levels.get(Row::PersonalData) == Level::None { sentences.push("Cannot see IP addresses or search the trail.".into()); }
        if !remote { sentences.push("Cannot control other backbones.".into()); }
        if !needs_code.is_empty() { sentences.push(format!("Is asked for the 2FA code again for: {}.", list(&needs_code))); }
        let rows: Vec<Value> = ROWS.iter().map(|i| json!({"row": i.id, "title": i.title, "level": levels.get(i.row).as_str()})).collect();
        json!({"sentences": sentences, "canSee": see, "canChange": change, "cannot": cannot, "needsCode": needs_code, "rows": rows})
    }

    /// The matrix for the page: groups with their cells and members, and the row catalogue.
    pub fn matrix_json(&self, people: &dyn People) -> Value {
        let persons = people.all();
        let groups: Vec<Value> = self.groups.iter().map(|g| {
            let levels = g.levels();
            let cells: serde_json::Map<String, Value> = ROWS.iter().map(|i| (i.id.to_string(), json!(levels.get(i.row).as_str()))).collect();
            let members: Vec<&str> = persons.iter().filter(|p| p.groups.iter().any(|a| a.group == g.id)).map(|p| p.id.as_str()).collect();
            json!({"id": g.id, "name": g.name, "locked": g.locked(), "cells": cells, "members": members})
        }).collect();
        json!({"groups": groups, "rows": rows_json()})
    }
}

/// The row catalogue for the page, in table order.
pub fn rows_json() -> Value {
    Value::Array(ROWS.iter().map(|i| json!({
        "id": i.id, "number": i.row as usize + 1, "title": i.title, "hasView": i.view, "hasChange": i.change,
        "danger": match i.danger { super::rows::Danger::No => "no", super::rows::Danger::OnChange => "change", super::rows::Danger::OnUse => "use" },
        "viewText": i.view_text, "changeText": i.change_text,
    })).collect())
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use std::sync::Mutex;

    /// In-memory accounts for the tests.
    pub struct Mem(pub Mutex<Vec<Person>>);

    impl Mem {
        pub fn with(accounts: &[(&str, &[(&str, &str)], bool)]) -> Mem {
            Mem(Mutex::new(accounts.iter().map(|(id, groups, second_factor)| Person {
                id: id.to_string(), login: id.to_string(), display: id.to_string(), second_factor: *second_factor, disabled: false,
                groups: groups.iter().map(|(b, g)| Assignment { backbone: b.to_string(), group: g.to_string() }).collect(),
            }).collect()))
        }

        pub fn groups(&self, id: &str) -> Vec<Assignment> {
            self.person(id).unwrap().groups
        }

        pub fn put(&self, id: &str, groups: &[(&str, &str)], second_factor: bool) {
            let mut all = self.0.lock().unwrap();
            let person = Person {
                id: id.into(), login: id.into(), display: id.into(), second_factor, disabled: false,
                groups: groups.iter().map(|(b, g)| Assignment { backbone: b.to_string(), group: g.to_string() }).collect(),
            };
            match all.iter_mut().find(|p| p.id == id) {
                Some(p) => *p = person,
                None => all.push(person),
            }
        }
    }

    impl People for Mem {
        fn person(&self, id: &str) -> Option<Person> { self.0.lock().unwrap().iter().find(|p| p.id == id).cloned() }
        fn all(&self) -> Vec<Person> { self.0.lock().unwrap().clone() }
        fn set_groups(&self, _actor: &str, id: &str, groups: Vec<Assignment>) -> Result<(), AccessError> {
            self.0.lock().unwrap().iter_mut().find(|p| p.id == id).ok_or_else(|| AccessError::new("unknown_account", "x"))?.groups = groups;
            Ok(())
        }
    }

    pub fn actor(account: &str) -> Actor {
        Actor { account: account.into(), ip: "203.0.113.1".into(), via: "session".into() }
    }

    pub fn backbones() -> Vec<String> {
        vec![LOCAL.to_string(), "aarhus".to_string()]
    }

    /// owner (Owner, 2FA), anna (Admin, 2FA), olav (Operator), vera (Viewer), mette (no group).
    pub fn world() -> Mem {
        Mem::with(&[
            ("owner", &[(ALL, "owner")], true),
            ("anna", &[(ALL, "admin")], true),
            ("olav", &[(ALL, "operator")], false),
            ("vera", &[(ALL, "viewer")], false),
            ("mette", &[], false),
        ])
    }

    pub fn ctx<'a>(actor: &'a Actor, people: &'a Mem, b: &'a [String]) -> Ctx<'a> {
        Ctx { actor, people, backbones: b }
    }

    fn g(ids: &[&str]) -> Vec<String> {
        ids.iter().map(|s| s.to_string()).collect()
    }

    #[test]
    fn deny_by_default_and_additive_groups() {
        let (store, people) = (Store::fresh(), world());
        assert_eq!(store.effective(&people, "mette", LOCAL), Levels::NONE, "no group, no rights");
        assert_eq!(store.effective(&people, "nobody", LOCAL), Levels::NONE);
        assert_eq!(store.effective(&people, "vera", LOCAL).get(Row::Traffic), Level::View);
        assert_eq!(store.effective(&people, "vera", LOCAL).get(Row::Log), Level::None);
        // Two groups: the most permissive cell wins, per row.
        let mut groups = people.groups("vera");
        groups.push(Assignment { backbone: LOCAL.into(), group: "operator".into() });
        let levels = store.levels_for(&groups, LOCAL);
        assert_eq!(levels.get(Row::Traffic), Level::Change);
        assert_eq!(levels.get(Row::Log), Level::View);
        // A group given on one backbone gives nothing on another.
        let aarhus_only = [Assignment { backbone: "aarhus".into(), group: "admin".into() }];
        assert_eq!(store.levels_for(&aarhus_only, "aarhus").get(Row::People), Level::Change);
        assert_eq!(store.levels_for(&aarhus_only, LOCAL), Levels::NONE, "the UniFi trap: nothing leaks to another backbone");
        assert_eq!(store.levels_for(&aarhus_only, ALL), Levels::NONE, "all backbones: only what holds everywhere");
        // A deleted group gives nothing; a disabled account has nothing.
        assert_eq!(store.levels_for(&[Assignment { backbone: ALL.into(), group: "ghost".into() }], LOCAL), Levels::NONE);
        people.0.lock().unwrap()[1].disabled = true;
        assert_eq!(store.effective(&people, "anna", LOCAL), Levels::NONE);
    }

    #[test]
    fn the_owner_column_is_locked() {
        let (mut store, people) = (Store::fresh(), world());
        let (owner, b) = (actor("owner"), backbones());
        for attempt in [
            store.set_cell(&ctx(&owner, &people, &b), "owner", "traffic", "none"),
            store.rename_group(&ctx(&owner, &people, &b), "owner", "Boss"),
            store.delete_group(&ctx(&owner, &people, &b), "owner"),
        ] {
            assert_eq!(attempt.unwrap_err().code, "owner_locked");
        }
        // A tampered file cannot weaken Owner either.
        let mut broken = store.clone();
        broken.groups[0].cells.insert("traffic".into(), Level::None);
        broken.normalize();
        assert_eq!(broken.group("owner").unwrap().levels(), Levels::owner());
        broken.groups.retain(|g| g.id != "owner");
        broken.normalize();
        assert!(broken.group("owner").is_some(), "a missing Owner group is made again");
        // Negative control: another group can be edited by the Owner.
        assert!(store.set_cell(&ctx(&owner, &people, &b), "viewer", "traffic", "change").is_ok());
        let copy = store.create_group(&ctx(&owner, &people, &b), "Boss copy", Some("owner"), "g-1").unwrap();
        assert_eq!(copy.action, "access.group.create");
        assert!(!store.group("g-1").unwrap().locked(), "a copy of Owner is an ordinary group");
        assert!(store.rename_group(&ctx(&owner, &people, &b), "g-1", "Chief").is_ok());
    }

    #[test]
    fn nobody_gives_a_cell_more_than_they_have() {
        let (mut store, people) = (Store::fresh(), world());
        let b = backbones();
        // Anna (Admin) has remote_terminal none: she cannot raise it for anyone.
        let anna = actor("anna");
        let error = store.set_cell(&ctx(&anna, &people, &b), "operator", "remote_terminal", "change").unwrap_err();
        assert_eq!(error.code, "escalation", "{error:?}");
        // Negative control: a row she has she may give, lower, or set equal to her own.
        assert!(store.set_cell(&ctx(&anna, &people, &b), "operator", "connections", "change").is_ok());
        assert!(store.set_cell(&ctx(&anna, &people, &b), "operator", "traffic", "view").is_ok());
        assert!(store.set_cell(&ctx(&anna, &people, &b), "operator", "people", "change").is_ok(), "equal to her own level");
        // Someone without the matrix row cannot edit at all.
        let olav = actor("olav");
        assert_eq!(store.set_cell(&ctx(&olav, &people, &b), "viewer", "traffic", "none").unwrap_err().code, "forbidden");
        // Invalid rows and levels.
        let owner = actor("owner");
        assert_eq!(store.set_cell(&ctx(&owner, &people, &b), "viewer", "nonsense", "view").unwrap_err().code, "bad_request");
        assert_eq!(store.set_cell(&ctx(&owner, &people, &b), "viewer", "traffic", "root").unwrap_err().code, "bad_level");
        assert_eq!(store.set_cell(&ctx(&owner, &people, &b), "viewer", "overview", "change").unwrap_err().code, "bad_level", "overview has no change level");
        assert_eq!(store.set_cell(&ctx(&owner, &people, &b), "viewer", "gateway_terminal", "view").unwrap_err().code, "bad_level", "terminal has no view level");
        assert_eq!(store.set_cell(&ctx(&owner, &people, &b), "nope", "traffic", "view").unwrap_err().code, "unknown_group");
        // A token never manages access, even a token made by the Owner.
        let token = Actor { account: "owner".into(), ip: String::new(), via: "token".into() };
        assert_eq!(store.set_cell(&ctx(&token, &people, &b), "viewer", "traffic", "none").unwrap_err().code, "token_cannot");
    }

    #[test]
    fn a_copy_cannot_hold_more_than_the_copier_has() {
        let (mut store, people) = (Store::fresh(), world());
        let b = backbones();
        let anna = actor("anna");
        let error = store.create_group(&ctx(&anna, &people, &b), "Terminal people", Some("owner"), "g-x").unwrap_err();
        assert_eq!(error.code, "escalation");
        assert!(store.group("g-x").is_none());
        // Negative control: Anna may copy a group she dominates.
        assert!(store.create_group(&ctx(&anna, &people, &b), "Night shift", Some("operator"), "g-n").is_ok());
        assert_eq!(store.create_group(&ctx(&anna, &people, &b), "night SHIFT", None, "g-m").unwrap_err().code, "exists");
        assert_eq!(store.create_group(&ctx(&anna, &people, &b), "  ", None, "g-m").unwrap_err().code, "bad_name");
        // A group in use cannot be deleted; an unused one can.
        people.put("mette", &[(LOCAL, "g-n")], false);
        assert_eq!(store.delete_group(&ctx(&anna, &people, &b), "g-n").unwrap_err().code, "in_use");
        people.put("mette", &[], false);
        assert!(store.delete_group(&ctx(&anna, &people, &b), "g-n").is_ok());
    }

    #[test]
    fn nobody_changes_their_own_groups_or_anyone_with_more_rights() {
        let (mut store, people) = (Store::fresh(), world());
        let b = backbones();
        let anna = actor("anna");
        assert_eq!(store.assign(&ctx(&anna, &people, &b), "anna", LOCAL, &g(&["owner"])).unwrap_err().code, "self_change");
        assert_eq!(store.assign(&ctx(&anna, &people, &b), "ANNA", LOCAL, &g(&["viewer"])).unwrap_err().code, "self_change", "case does not matter");
        // Anna cannot make anyone an Owner (more than she has), nor change the Owner's groups.
        assert_eq!(store.assign(&ctx(&anna, &people, &b), "mette", LOCAL, &g(&["owner"])).unwrap_err().code, "escalation");
        assert_eq!(store.assign(&ctx(&anna, &people, &b), "owner", LOCAL, &g(&["viewer"])).unwrap_err().code, "escalation");
        assert_eq!(people.groups("owner").len(), 1, "nothing was written");
        // Negative control: Anna can give Mette Operator; the write went through the accounts.
        let change = store.assign(&ctx(&anna, &people, &b), "mette", LOCAL, &g(&["operator"])).unwrap();
        assert_eq!(change.action, "access.assign");
        assert_eq!(people.groups("mette"), vec![Assignment { backbone: LOCAL.into(), group: "operator".into() }]);
        assert_eq!(store.assign(&ctx(&anna, &people, &b), "mette", LOCAL, &g(&["ghost"])).unwrap_err().code, "unknown_group");
        assert_eq!(store.assign(&ctx(&anna, &people, &b), "mette", "mars", &g(&["viewer"])).unwrap_err().code, "bad_request");
        assert_eq!(store.assign(&ctx(&anna, &people, &b), "stranger", LOCAL, &g(&["viewer"])).unwrap_err().code, "unknown_account");
        // Olav (no People row) cannot assign.
        let olav = actor("olav");
        assert_eq!(store.assign(&ctx(&olav, &people, &b), "vera", LOCAL, &g(&["operator"])).unwrap_err().code, "forbidden");
        // Someone whose rights Anna does not dominate cannot be changed by her: the Owner makes Operator
        // hold the remote terminal, which Anna lacks.
        let owner = actor("owner");
        store.set_cell(&ctx(&owner, &people, &b), "operator", "remote_terminal", "change").unwrap();
        assert_eq!(store.assign(&ctx(&anna, &people, &b), "mette", LOCAL, &g(&["viewer"])).unwrap_err().code, "escalation", "Mette now holds more than Anna");
        // The Owner may.
        assert!(store.assign(&ctx(&owner, &people, &b), "mette", LOCAL, &g(&["viewer"])).is_ok());
    }

    #[test]
    fn a_group_on_one_backbone_needs_rights_on_that_backbone() {
        let (store, people) = (Store::fresh(), world());
        let b = backbones();
        people.put("berit", &[("aarhus", "admin")], false);
        // On this server Berit has nothing, so she cannot manage anyone at all.
        assert_eq!(store.assign(&ctx(&actor("berit"), &people, &b), "mette", "aarhus", &g(&["viewer"])).unwrap_err().code, "forbidden");
        // Negative control: Anna (all backbones) can give Viewer on aarhus.
        let anna = actor("anna");
        assert!(store.assign(&ctx(&anna, &people, &b), "mette", "aarhus", &g(&["viewer"])).is_ok());
        assert_eq!(store.effective(&people, "mette", "aarhus").get(Row::Traffic), Level::View);
        assert_eq!(store.effective(&people, "mette", LOCAL), Levels::NONE);
        // Removing the groups there takes the rights away; other backbones are kept.
        assert!(store.assign(&ctx(&anna, &people, &b), "mette", LOCAL, &g(&["viewer"])).is_ok());
        assert!(store.assign(&ctx(&anna, &people, &b), "mette", "aarhus", &[]).is_ok());
        assert_eq!(store.effective(&people, "mette", "aarhus").get(Row::Traffic), Level::None);
        assert_eq!(store.effective(&people, "mette", LOCAL).get(Row::Traffic), Level::View);
    }

    #[test]
    fn there_is_always_an_owner_and_one_with_a_second_factor() {
        let (store, people) = (Store::fresh(), world());
        let b = backbones();
        // Only an Owner can make an Owner.
        assert_eq!(store.assign(&ctx(&actor("anna"), &people, &b), "olav", ALL, &g(&["owner"])).unwrap_err().code, "escalation");
        store.assign(&ctx(&actor("owner"), &people, &b), "anna", ALL, &g(&["owner"])).unwrap();
        // Anna, an Owner now, may demote the other Owner while she stays.
        store.assign(&ctx(&actor("anna"), &people, &b), "owner", ALL, &g(&["admin"])).unwrap();
        // Now Anna is the last Owner: an Admin cannot touch her, and she cannot touch herself.
        assert_eq!(store.assign(&ctx(&actor("owner"), &people, &b), "anna", ALL, &g(&["viewer"])).unwrap_err().code, "owner_locked");
        assert_eq!(store.assign(&ctx(&actor("anna"), &people, &b), "anna", ALL, &[]).unwrap_err().code, "self_change");
        // Guard for the accounts module: the last Owner cannot be removed or lose 2FA.
        assert_eq!(store.owner_guard(&people, "anna", true).unwrap_err().code, "last_owner");
        assert_eq!(store.owner_guard(&people, "anna", false).unwrap_err().code, "last_owner");
        assert!(store.owner_guard(&people, "olav", true).is_ok(), "not an Owner");
        // A second Owner without 2FA does not take Anna's place.
        people.put("olav", &[(ALL, "owner")], false);
        assert_eq!(store.owner_guard(&people, "anna", false).unwrap_err().code, "last_owner", "olav has no 2FA");
        assert_eq!(store.owner_guard(&people, "anna", true).unwrap_err().code, "last_owner");
        // Olav is an Owner, so he may try to demote Anna, the only Owner with 2FA: refused.
        assert_eq!(store.assign(&ctx(&actor("olav"), &people, &b), "anna", ALL, &g(&["viewer"])).unwrap_err().code, "last_owner");
        assert!(people.groups("anna").iter().any(|a| a.group == "owner"), "nothing was written");
        // Negative control: with a second factor on Olav the same demotion is fine.
        people.put("olav", &[(ALL, "owner")], true);
        assert!(store.owner_guard(&people, "anna", false).is_ok());
        assert!(store.assign(&ctx(&actor("olav"), &people, &b), "anna", ALL, &g(&["viewer"])).is_ok());
        // Nobody can leave the server without an Owner at all.
        people.put("anna", &[(ALL, "viewer")], true);
        people.put("olav", &[], false);
        people.put("owner", &[(ALL, "owner")], true);
        people.put("solo", &[(ALL, "admin")], true);
        assert_eq!(store.assign(&ctx(&actor("solo"), &people, &b), "owner", ALL, &g(&["viewer"])).unwrap_err().code, "owner_locked");
    }

    #[test]
    fn plain_words_describe_what_a_person_can_do() {
        let (store, people) = (Store::fresh(), world());
        let viewer = Store::describe(&store.effective(&people, "vera", LOCAL));
        let text = viewer["sentences"].to_string();
        assert!(text.contains("see live traffic"), "{text}");
        assert!(text.contains("Cannot see IP addresses"), "{text}");
        assert!(text.contains("Cannot control other backbones"), "{text}");
        assert!(viewer["canChange"].as_array().unwrap().is_empty());
        let owner = Store::describe(&store.effective(&people, "owner", LOCAL));
        assert!(owner["needsCode"].as_array().unwrap().len() >= 10);
        assert!(!owner["sentences"].to_string().contains("Cannot control other backbones"));
        assert_eq!(owner["rows"].as_array().unwrap().len(), 24);
        // The matrix lists every group and its members.
        let matrix = store.matrix_json(&people);
        assert_eq!(matrix["groups"].as_array().unwrap().len(), 4);
        assert_eq!(matrix["groups"][0]["locked"], true);
        assert_eq!(matrix["groups"][1]["members"][0], "anna");
        assert_eq!(matrix["rows"].as_array().unwrap().len(), 24);
    }
}
