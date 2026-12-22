//! The policy for API tokens. The tokens themselves (hash, listing, expiry, "used" time) are stored by the
//! accounts module (`accounts.rs`, `ApiToken`); this file decides what a token may hold and what a token
//! may reach.
//!
//! * Scope `read`: view of overview, traffic, network and log: exactly what the six read-only paths of the
//!   old MCP token reach (telemetry, snapshot, events, log, service status, service log).
//! * Scope `rows`: named rows. A row is `pages` (view) or `pages:change`. Never a dangerous row, never
//!   people, matrix, tokens or audit; never more than the person who makes the token has on that backbone.
//! * A token works on one backbone (`local`, another id, or `*`) and may expire (1 to 365 days).
//! * A token never passes step-up: dangerous rows are out of reach for it by construction.
//! * One thing is not a row: the trail permission (`ApiToken::trail_by`, off by default), which opens only
//!   `/api/trail/agent/…` with shortened addresses (see `access.rs`).

use super::rows::{Level, Levels, Row};
use super::store::{ALL, AccessError, Ctx, LOCAL, Store};

pub const SCOPE_READ: &str = "read";
pub const SCOPE_ROWS: &str = "rows";
pub const MAX_DAYS: u32 = 365;

/// The rows of scope `read`.
pub fn read_rows() -> Vec<(Row, Level)> {
    [Row::Overview, Row::Traffic, Row::Network, Row::Log].iter().map(|r| (*r, Level::View)).collect()
}

/// `pages` or `pages:change` (also `pages:view`).
pub fn parse_row_spec(spec: &str) -> Option<(Row, Level)> {
    let (id, level) = match spec.split_once(':') {
        Some((id, level)) => (id, Level::parse(level)?),
        None => (spec, Level::View),
    };
    Some((Row::from_id(id)?, level))
}

/// The levels a token has on `backbone`. A token made for another backbone has nothing here.
pub fn levels_on(scope: &str, rows: &[String], token_backbone: &str, backbone: &str) -> Levels {
    let mut levels = Levels::NONE;
    if token_backbone != ALL && token_backbone != backbone {
        return levels;
    }
    let list: Vec<(Row, Level)> = match scope {
        SCOPE_READ => read_rows(),
        SCOPE_ROWS => rows.iter().filter_map(|s| parse_row_spec(s)).collect(),
        _ => Vec::new(),
    };
    for (row, level) in list {
        // Whatever a stored token says, a token never holds a dangerous or access-managing row.
        if row.token_may_hold() && row.level_is_valid(level) && !row.is_dangerous_at(level) {
            levels.set(row, levels.get(row).max(level));
        }
    }
    levels
}

/// What a request to make a token has been checked and cleaned to.
#[derive(Debug, PartialEq, Eq)]
pub struct Checked {
    pub rows: Vec<String>,
    pub expires: Option<u64>,
}

/// Checks a request to make a token against the maker's own rights. Does not store anything.
pub fn check_create(store: &Store, ctx: &Ctx, scope: &str, rows: &[String], backbone: &str, days: Option<u32>, now: u64) -> Result<Checked, AccessError> {
    if ctx.actor.via == "token" {
        return Err(AccessError::new("token_cannot", "An API token cannot make API tokens."));
    }
    let mine_here = store.effective(ctx.people, &ctx.actor.account, LOCAL);
    if mine_here.get(Row::ApiTokens) < Level::Change {
        return Err(AccessError::new("forbidden", "You need to manage API tokens."));
    }
    if backbone != ALL && !ctx.backbones.iter().any(|b| b == backbone) {
        return Err(AccessError::new("bad_request", "Choose which backbone the token works on."));
    }
    if days.is_some_and(|d| d == 0 || d > MAX_DAYS) {
        return Err(AccessError::new("bad_request", format!("A token lasts 1 to {MAX_DAYS} days, or never expires.")));
    }
    // What the maker has on the token's backbone ("*": only what holds everywhere).
    let mine = store.effective(ctx.people, &ctx.actor.account, backbone);
    let wanted: Vec<(Row, Level, String)> = match scope {
        SCOPE_READ => read_rows().into_iter().map(|(r, l)| (r, l, String::new())).collect(),
        SCOPE_ROWS => {
            if rows.is_empty() {
                return Err(AccessError::new("bad_request", "Choose what the token may do."));
            }
            let mut out = Vec::new();
            for spec in rows {
                let (row, level) = parse_row_spec(spec).ok_or_else(|| AccessError::new("bad_request", "Unknown permission row."))?;
                if level == Level::None {
                    continue;
                }
                if !row.token_may_hold() || row.is_dangerous_at(level) {
                    return Err(AccessError::new("dangerous_row", format!("An API token cannot hold \"{}\".", row.info().title)));
                }
                if !row.level_is_valid(level) {
                    return Err(AccessError::new("bad_level", format!("\"{}\" has no {} level.", row.info().title, level.as_str())));
                }
                let spec = if level == Level::Change { format!("{}:change", row.id()) } else { row.id().to_string() };
                out.push((row, level, spec));
            }
            if out.is_empty() {
                return Err(AccessError::new("bad_request", "Choose what the token may do."));
            }
            out
        }
        _ => return Err(AccessError::new("bad_request", "Scope is read or rows.")),
    };
    for (row, level, _) in &wanted {
        if mine.get(*row) < *level {
            return Err(AccessError::new("escalation", format!("You cannot give a token more than you have on \"{}\".", row.info().title)));
        }
    }
    let rows = if scope == SCOPE_ROWS { wanted.into_iter().map(|(_, _, s)| s).collect() } else { Vec::new() };
    Ok(Checked { rows, expires: days.map(|d| now + u64::from(d) * 86_400) })
}

#[cfg(test)]
mod tests {
    use super::super::store::tests::{actor, backbones, ctx, world};
    use super::*;

    fn rows(items: &[&str]) -> Vec<String> {
        items.iter().map(|s| s.to_string()).collect()
    }

    #[test]
    fn a_read_token_reaches_exactly_what_the_old_one_did() {
        let on = levels_on(SCOPE_READ, &[], LOCAL, LOCAL);
        for row in [Row::Overview, Row::Traffic, Row::Network, Row::Log] {
            assert_eq!(on.get(row), Level::View);
        }
        for row in [Row::Pages, Row::PersonalData, Row::People, Row::ServerSettings, Row::Connections, Row::Gateways, Row::Audit] {
            assert_eq!(on.get(row), Level::None, "{row:?}");
        }
        assert_eq!(levels_on(SCOPE_READ, &[], LOCAL, "aarhus"), Levels::NONE, "per-backbone scope");
        assert_eq!(levels_on(SCOPE_READ, &[], ALL, "aarhus").get(Row::Log), Level::View, "a token for all backbones");
        assert_eq!(levels_on("nonsense", &[], ALL, LOCAL), Levels::NONE);
    }

    #[test]
    fn a_stored_token_cannot_hold_dangerous_rows_even_if_the_file_says_so() {
        let on = levels_on(SCOPE_ROWS, &rows(&["pages:change", "people:change", "server_settings:change", "personal_data", "traffic", "bogus"]), LOCAL, LOCAL);
        assert_eq!(on.get(Row::Pages), Level::Change);
        assert_eq!(on.get(Row::Traffic), Level::View);
        assert_eq!(on.get(Row::People), Level::None);
        assert_eq!(on.get(Row::ServerSettings), Level::None);
        assert_eq!(on.get(Row::PersonalData), Level::None);
    }

    #[test]
    fn making_a_token_is_checked_against_the_makers_rights() {
        let (store, people, b) = (Store::fresh(), world(), backbones());
        let anna = actor("anna");
        let c = ctx(&anna, &people, &b);
        // Negative control: allowed rows, an expiry, a normal result.
        let ok = check_create(&store, &c, SCOPE_ROWS, &rows(&["pages:change", "traffic"]), LOCAL, Some(30), 1_000).unwrap();
        assert_eq!(ok.rows, rows(&["pages:change", "traffic"]));
        assert_eq!(ok.expires, Some(1_000 + 30 * 86_400));
        assert_eq!(check_create(&store, &c, SCOPE_READ, &[], ALL, None, 1).unwrap().expires, None);
        // Dangerous and access rows are refused whatever the maker has.
        for spec in ["personal_data", "server_settings:change", "gateway_terminal:change", "people", "api_tokens:change", "audit"] {
            assert_eq!(check_create(&store, &c, SCOPE_ROWS, &rows(&[spec]), LOCAL, None, 1).unwrap_err().code, "dangerous_row", "{spec}");
        }
        assert_eq!(check_create(&store, &c, SCOPE_ROWS, &rows(&["overview:change"]), LOCAL, None, 1).unwrap_err().code, "bad_level");
        assert_eq!(check_create(&store, &c, SCOPE_ROWS, &rows(&["nope"]), LOCAL, None, 1).unwrap_err().code, "bad_request");
        assert_eq!(check_create(&store, &c, SCOPE_ROWS, &[], LOCAL, None, 1).unwrap_err().code, "bad_request");
        assert_eq!(check_create(&store, &c, "weird", &[], LOCAL, None, 1).unwrap_err().code, "bad_request");
        assert_eq!(check_create(&store, &c, SCOPE_READ, &[], "mars", None, 1).unwrap_err().code, "bad_request");
        assert_eq!(check_create(&store, &c, SCOPE_READ, &[], LOCAL, Some(0), 1).unwrap_err().code, "bad_request");
        assert_eq!(check_create(&store, &c, SCOPE_READ, &[], LOCAL, Some(366), 1).unwrap_err().code, "bad_request");
        // A person without the token row cannot make one; a token cannot make tokens.
        let vera = actor("vera");
        assert_eq!(check_create(&store, &ctx(&vera, &people, &b), SCOPE_READ, &[], LOCAL, None, 1).unwrap_err().code, "forbidden");
        let token = super::super::store::Actor { account: "owner".into(), ip: String::new(), via: "token".into() };
        assert_eq!(check_create(&store, &ctx(&token, &people, &b), SCOPE_READ, &[], LOCAL, None, 1).unwrap_err().code, "token_cannot");
    }

    #[test]
    fn a_token_never_has_more_than_its_maker_on_that_backbone() {
        let (mut store, people, b) = (Store::fresh(), world(), backbones());
        // Vera gets the token row but keeps view-only pages.
        let owner = actor("owner");
        store.set_cell(&ctx(&owner, &people, &b), "viewer", "api_tokens", "change").unwrap();
        let vera = actor("vera");
        let c = ctx(&vera, &people, &b);
        assert_eq!(check_create(&store, &c, SCOPE_ROWS, &rows(&["pages:change"]), LOCAL, None, 1).unwrap_err().code, "escalation");
        assert!(check_create(&store, &c, SCOPE_ROWS, &rows(&["pages"]), LOCAL, None, 1).is_ok(), "view equals her own");
        // A viewer has no Log, so even the plain read scope is more than she has.
        assert_eq!(check_create(&store, &c, SCOPE_READ, &[], LOCAL, None, 1).unwrap_err().code, "escalation");
        // Berit manages tokens here but has Viewer only on aarhus: a token for aarhus is bounded by that.
        people.put("berit", &[(LOCAL, "admin"), ("aarhus", "viewer")], false);
        let berit = actor("berit");
        assert_eq!(check_create(&store, &ctx(&berit, &people, &b), SCOPE_ROWS, &rows(&["pages:change"]), "aarhus", None, 1).unwrap_err().code, "escalation");
        assert!(check_create(&store, &ctx(&berit, &people, &b), SCOPE_ROWS, &rows(&["pages:change"]), LOCAL, None, 1).is_ok());
        // "All backbones" needs the rights on all of them.
        assert_eq!(check_create(&store, &ctx(&berit, &people, &b), SCOPE_ROWS, &rows(&["pages:change"]), ALL, None, 1).unwrap_err().code, "escalation");
    }
}
