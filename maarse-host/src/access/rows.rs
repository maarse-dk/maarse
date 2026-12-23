//! The permission rows, levels and the default groups of the dashboard.
//!
//! The 24 rows are the ones of `docs/maybe/dashboard-concept.md` (People, groups and the access matrix).
//! A cell of the matrix is a [`Level`]: none, view or change. Change includes view. A row that has no
//! view level (the terminal, firmware, erase, remote control) only knows none and change; a row that
//! cannot be changed (overview, log, audit, post office, personal data) only knows none and view.

use serde::{Deserialize, Serialize};

/// What a matrix cell allows, ordered from least to most.
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Debug, Hash, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum Level {
    #[default]
    None,
    View,
    Change,
}

/// The text form of a level.
impl Level {
    /// The word used for the level in files and answers.
    pub fn as_str(self) -> &'static str {
        match self {
            Level::None => "none",
            Level::View => "view",
            Level::Change => "change",
        }
    }

    /// The level of a word; `None` for any other text.
    pub fn parse(text: &str) -> Option<Level> {
        match text {
            "none" => Some(Level::None),
            "view" => Some(Level::View),
            "change" => Some(Level::Change),
            _ => None,
        }
    }
}

/// When a row asks for a fresh second factor.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Danger {
    /// Never.
    No,
    /// When the request changes something (level change).
    OnChange,
    /// Whenever the row is used, also to look (personal data).
    OnUse,
}

/// The description of one permission row.
pub struct RowInfo {
    pub row: Row,
    pub id: &'static str,
    pub title: &'static str,
    /// The row has a view level.
    pub view: bool,
    /// The row has a change level.
    pub change: bool,
    pub danger: Danger,
    /// What view allows, in plain words (a verb phrase after "Can").
    pub view_text: &'static str,
    /// What change allows.
    pub change_text: &'static str,
}

/// Builds the [`Row`] enum and the [`ROWS`] table from one list, so both keep the same order.
macro_rules! rows {
    ($($variant:ident, $id:literal, $title:literal, $view:literal, $change:literal, $danger:ident, $vt:literal, $ct:literal;)+) => {
        #[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Debug, Hash)]
        pub enum Row { $($variant),+ }
        pub const ROWS: &[RowInfo] = &[
            $(RowInfo { row: Row::$variant, id: $id, title: $title, view: $view, change: $change, danger: Danger::$danger, view_text: $vt, change_text: $ct }),+
        ];
    };
}

rows! {
    Overview, "overview", "Overview and graphs", true, false, No, "see the overview and graphs", "";
    Traffic, "traffic", "Traffic", true, true, No, "see live traffic, journeys, delivery and counters", "pause and clear their own live view";
    Network, "network", "Network", true, true, No, "see nodes, the map, routes, links and the directory", "remove nodes and announce now";
    Connections, "connections", "Connections and block list", true, true, No, "see connections, the block list and bans", "close, block and unblock connections";
    PersonalData, "personal_data", "Personal data", true, false, OnUse, "search the trail and see full IP addresses", "";
    PostOffice, "post_office", "Post office", true, false, No, "see the post office and waiting mail (counts and addresses)", "";
    Pages, "pages", "Mail and pages", true, true, No, "see the page list, loads and files", "edit page files, upload and change page settings";
    Wardriving, "wardriving", "Wardriving", true, true, No, "see the wardriving contributors", "rename, block and unblock contributors and change their settings";
    Gateways, "gateways", "MeshCore gateways", true, true, No, "see MeshCore gateways, their status and radio time", "change gateway radio settings and people, add and rename gateways";
    GatewayTerminal, "gateway_terminal", "Gateway terminal", false, true, OnChange, "", "pair gateways, use the MeshCore terminal and change all gateway settings";
    GatewayFirmware, "gateway_firmware", "Gateway firmware", false, true, OnChange, "", "install, keep or go back on gateway firmware";
    Radios, "radios", "Må:rse radios", true, true, No, "see modems, counters and radio neighbours", "change radio settings";
    RadioFirmware, "radio_firmware", "Radio firmware", false, true, OnChange, "", "install firmware on a radio";
    ServerSettings, "server_settings", "Settings of this server", true, true, OnChange, "read the server settings", "save settings and restart the server";
    Log, "log", "Log", true, false, No, "read the server log and the traffic journal", "";
    Erase, "erase", "Erase data", false, true, OnChange, "", "erase waiting mail, the trail and stored history";
    Backbones, "backbones", "Backbones", true, true, OnChange, "see connected backbones, their health and ceilings", "connect, disconnect and rename backbones and change ceilings";
    RemoteSettings, "remote_settings", "Remote control: settings", false, true, OnChange, "", "change the settings of a connected backbone";
    RemoteRestartFirmware, "remote_restart_firmware", "Remote control: restart and firmware", false, true, OnChange, "", "restart a connected backbone and update its radios and gateways";
    RemoteTerminal, "remote_terminal", "Remote control: terminal", false, true, OnChange, "", "use the gateway terminal on a connected backbone";
    People, "people", "People and groups", true, true, OnChange, "see people, their groups and 2FA state", "add and remove people, give groups and reset 2FA";
    AccessMatrix, "access_matrix", "The access matrix", true, true, OnChange, "see the access matrix", "change cells and copy and add groups";
    ApiTokens, "api_tokens", "API tokens", true, true, OnChange, "list API tokens (never the token itself)", "make and remove API tokens";
    Audit, "audit", "Audit log", true, false, No, "read the audit log", "";
}

pub const ROW_COUNT: usize = ROWS.len();

/// What a row knows about itself.
impl Row {
    /// The row's entry in [`ROWS`].
    pub fn info(self) -> &'static RowInfo {
        &ROWS[self as usize]
    }

    /// The stable id used in files and requests.
    pub fn id(self) -> &'static str {
        self.info().id
    }

    /// The row with this id, or `None`.
    pub fn from_id(id: &str) -> Option<Row> {
        ROWS.iter().find(|r| r.id == id).map(|r| r.row)
    }

    /// The highest level the row has.
    pub fn max_level(self) -> Level {
        if self.info().change { Level::Change } else { Level::View }
    }

    /// Is `level` a value this row can have in a cell?
    pub fn level_is_valid(self, level: Level) -> bool {
        match level {
            Level::None => true,
            Level::View => self.info().view,
            Level::Change => self.info().change,
        }
    }

    /// Does using the row at `level` ask for a fresh second factor? See [`Danger`].
    pub fn is_dangerous_at(self, level: Level) -> bool {
        match self.info().danger {
            Danger::No => false,
            Danger::OnUse => level != Level::None,
            Danger::OnChange => level == Level::Change,
        }
    }

    /// May an API token ever hold this row? Never a dangerous one, never the rows that manage access.
    pub fn token_may_hold(self) -> bool {
        self.info().danger == Danger::No && !matches!(self, Row::People | Row::AccessMatrix | Row::ApiTokens | Row::Audit)
    }
}

/// The levels of one person (or group) on every row.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Levels(pub [Level; ROW_COUNT]);

/// Reading and combining the cells.
impl Levels {
    pub const NONE: Levels = Levels([Level::None; ROW_COUNT]);

    /// The level on one row.
    pub fn get(&self, row: Row) -> Level {
        self.0[row as usize]
    }

    /// Sets the level on one row, without checking that the row has that level.
    pub fn set(&mut self, row: Row, level: Level) {
        self.0[row as usize] = level;
    }

    /// The most permissive cell of each row (additive groups).
    pub fn union(&mut self, other: &Levels) {
        for (a, b) in self.0.iter_mut().zip(other.0.iter()) {
            *a = (*a).max(*b);
        }
    }

    /// The least permissive cell of each row.
    pub fn limit(&mut self, other: &Levels) {
        for (a, b) in self.0.iter_mut().zip(other.0.iter()) {
            *a = (*a).min(*b);
        }
    }

    /// True when every cell of `other` is at most this person's cell.
    pub fn dominates(&self, other: &Levels) -> bool {
        self.0.iter().zip(other.0.iter()).all(|(a, b)| a >= b)
    }

    /// The highest level on every row.
    pub fn owner() -> Levels {
        let mut levels = Levels::NONE;
        for info in ROWS {
            levels.set(info.row, info.row.max_level());
        }
        levels
    }
}

pub const OWNER: &str = "owner";

/// The defaults of the concept, per row: Owner, Admin, Operator, Viewer. `v` view, `c` change, `-` none.
/// The Owner column is always the maximum of the row.
const DEFAULTS: [(Row, &str); ROW_COUNT] = [
    (Row::Overview, "vvvv"),
    (Row::Traffic, "cccv"),
    (Row::Network, "cccv"),
    (Row::Connections, "ccvv"),
    (Row::PersonalData, "vv--"),
    (Row::PostOffice, "vvvv"),
    (Row::Pages, "cccv"),
    (Row::Wardriving, "ccvv"),
    (Row::Gateways, "cccv"),
    (Row::GatewayTerminal, "cc--"),
    (Row::GatewayFirmware, "ccc-"),
    (Row::Radios, "cccv"),
    (Row::RadioFirmware, "ccc-"),
    (Row::ServerSettings, "ccv-"),
    (Row::Log, "vvv-"),
    (Row::Erase, "cc--"),
    (Row::Backbones, "ccvv"),
    (Row::RemoteSettings, "cc--"),
    (Row::RemoteRestartFirmware, "cc--"),
    (Row::RemoteTerminal, "c---"),
    (Row::People, "cc--"),
    (Row::AccessMatrix, "cc--"),
    (Row::ApiTokens, "cc--"),
    (Row::Audit, "vv--"),
];

/// The levels of default group `column` (0 Owner, 1 Admin, 2 Operator, 3 Viewer).
pub fn default_levels(column: usize) -> Levels {
    let mut levels = Levels::NONE;
    for (row, text) in DEFAULTS {
        let level = match text.as_bytes()[column] {
            b'c' => Level::Change,
            b'v' => Level::View,
            _ => Level::None,
        };
        levels.set(row, level);
    }
    levels
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn there_are_24_rows_in_the_concepts_order_with_unique_ids() {
        assert_eq!(ROW_COUNT, 24);
        for (i, info) in ROWS.iter().enumerate() {
            assert_eq!(info.row as usize, i, "{}", info.id);
            assert_eq!(Row::from_id(info.id), Some(info.row));
            assert!(info.view || info.change, "{} has at least one level", info.id);
            assert_eq!(ROWS.iter().filter(|o| o.id == info.id).count(), 1);
        }
        assert_eq!(Row::from_id("nope"), None);
        assert_eq!(Row::Overview.id(), "overview");
        assert_eq!(Row::Audit as usize, 23);
    }

    #[test]
    fn the_defaults_are_valid_for_every_row_and_owner_is_the_maximum() {
        for column in 0..4 {
            let levels = default_levels(column);
            for info in ROWS {
                assert!(info.row.level_is_valid(levels.get(info.row)), "column {column} row {} = {:?}", info.id, levels.get(info.row));
            }
        }
        assert_eq!(default_levels(0), Levels::owner(), "the Owner column is the maximum");
        // Spot checks against the concept's table.
        assert_eq!(default_levels(1).get(Row::RemoteTerminal), Level::None, "Admin has no remote terminal");
        assert_eq!(default_levels(2).get(Row::Connections), Level::View);
        assert_eq!(default_levels(3).get(Row::Log), Level::None);
        assert_eq!(default_levels(3).get(Row::Traffic), Level::View);
        assert!(default_levels(1).dominates(&default_levels(2)) && default_levels(2).dominates(&default_levels(3)));
    }

    #[test]
    fn levels_are_ordered_and_danger_follows_the_row() {
        assert!(Level::Change > Level::View && Level::View > Level::None);
        assert!(Row::PersonalData.is_dangerous_at(Level::View), "personal data is dangerous at use");
        assert!(!Row::ServerSettings.is_dangerous_at(Level::View), "reading the settings is not");
        assert!(Row::ServerSettings.is_dangerous_at(Level::Change));
        assert!(!Row::Traffic.is_dangerous_at(Level::Change));
        assert!(!Row::Overview.level_is_valid(Level::Change), "a view-only row has no change level");
        assert!(!Row::GatewayTerminal.level_is_valid(Level::View), "a change-only row has no view level");
        assert!(Row::Traffic.token_may_hold() && !Row::PersonalData.token_may_hold() && !Row::People.token_may_hold());
    }
}
