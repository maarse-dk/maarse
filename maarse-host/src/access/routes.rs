//! The permission table: every route of the dashboard, mapped to exactly one permission row and level,
//! or to one of the three classes that need no row. A route that is not here answers 403 (deny by default).
//!
//! Adding a route to `web.rs` means adding a line here; `every_dashboard_route_is_in_the_table` reads the
//! source of `server_http` and of the route helpers and fails when a route is missing, and
//! `every_rule_matches_a_route_in_the_source` fails when a line here points at nothing.

use super::rows::{Level, Row};

/// What a route asks of the caller.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Class {
    /// Needs no login (the login page, texts, the public feeds). These routes are served before the gate.
    Public,
    /// Has its own sign-in and its own permission system (the MeshCore session of a person with a grant).
    ExternalAuth,
    /// Only an API token that was allowed to search the trail (off by default, decided per token). No person's
    /// session and no permission row reaches it; the answers carry no whole IP address.
    TokenTrail,
    /// Any signed-in person, whatever their groups: the page shell and the person's own account.
    AnyLogin,
    /// A permission row at a level. `audited_by_handler`: the handler writes a fuller audit entry itself.
    Row { row: Row, level: Level, audited_by_handler: bool },
}

/// One line of the permission table.
pub struct Rule {
    /// `GET`, `POST`, `PUT`, `DELETE` or `*`.
    pub method: &'static str,
    pub path: &'static str,
    /// The rule covers every path that starts with `path`.
    pub prefix: bool,
    pub class: Class,
}

/// A table line for one path that needs a permission row; the gate writes the audit entry.
const fn exact(method: &'static str, path: &'static str, row: Row, level: Level) -> Rule {
    Rule { method, path, prefix: false, class: Class::Row { row, level, audited_by_handler: false } }
}

/// Like [`exact`], for a route whose handler writes its own audit entry.
const fn own(method: &'static str, path: &'static str, row: Row, level: Level) -> Rule {
    Rule { method, path, prefix: false, class: Class::Row { row, level, audited_by_handler: true } }
}

/// A table line open to every signed-in person.
const fn any_login(method: &'static str, path: &'static str, prefix: bool) -> Rule {
    Rule { method, path, prefix, class: Class::AnyLogin }
}

/// A table line that needs no login.
const fn public(method: &'static str, path: &'static str, prefix: bool) -> Rule {
    Rule { method, path, prefix, class: Class::Public }
}

use Level::{Change, View};

/// Every route of the dashboard (`maarse-server`). The gateway routes with a gateway id in the path are
/// handled by [`gateway_class`].
pub const RULES: &[Rule] = &[
    // ---- no login ----
    public("*", "/login", false),
    public("*", "/login/", true),
    public("GET", "/i18n.js", false),
    public("GET", "/i18n/", true),
    public("*", "/api/public/", true),
    Rule { method: "GET", path: "/meshcore/session", prefix: false, class: Class::ExternalAuth },
    // Login, 2FA and the person's own account: `accounts_http.rs` checks the session itself (a session that may only
    // set up 2FA is accepted there and nowhere else).
    Rule { method: "*", path: "/api/auth/", prefix: true, class: Class::ExternalAuth },
    Rule { method: "*", path: "/api/account/", prefix: true, class: Class::ExternalAuth },
    Rule { method: "POST", path: "/api/admin/password", prefix: false, class: Class::ExternalAuth },
    // ---- any signed-in person ----
    any_login("GET", "/", false),
    any_login("GET", "/index.html", false),
    any_login("GET", "/logout", false),
    any_login("GET", "/icon.svg", false),
    any_login("GET", "/meshcore-access", false),
    any_login("GET", "/api/access/me", false),
    // ---- overview, traffic, network, log ----
    exact("GET", "/api/telemetry", Row::Overview, View),
    exact("GET", "/api/service/status", Row::Overview, View),
    exact("GET", "/api/debug/events", Row::Traffic, View),
    exact("GET", "/api/debug/snapshot", Row::Network, View),
    exact("POST", "/api/announce", Row::Network, Change),
    exact("POST", "/api/forget-node", Row::Network, Change),
    exact("GET", "/api/debug/log", Row::Log, View),
    exact("GET", "/api/service/log", Row::Log, View),
    // ---- connections ----
    exact("GET", "/api/guard", Row::Connections, View),
    exact("POST", "/api/guard", Row::Connections, Change),
    // ---- personal data ----
    exact("GET", "/api/trail/search", Row::PersonalData, View),
    // The trail for programs (the MCP): its own permission per token, see `Class::TokenTrail`.
    Rule { method: "GET", path: "/api/trail/agent/search", prefix: false, class: Class::TokenTrail },
    Rule { method: "GET", path: "/api/trail/agent/summary", prefix: false, class: Class::TokenTrail },
    // ---- post office: erase the waiting mail ----
    own("POST", "/api/post-office/erase", Row::Erase, Change),
    own("POST", "/api/trail/clear", Row::Erase, Change),
    // ---- pages ----
    exact("GET", "/api/pages/status", Row::Pages, View),
    exact("GET", "/api/pages/files", Row::Pages, View),
    exact("GET", "/api/pages/file", Row::Pages, View),
    exact("PUT", "/api/pages/file", Row::Pages, Change),
    exact("DELETE", "/api/pages/file", Row::Pages, Change),
    exact("POST", "/api/pages/mkdir", Row::Pages, Change),
    // ---- wardriving ----
    exact("GET", "/api/wardriving/contributors", Row::Wardriving, View),
    exact("POST", "/api/wardriving/contributor", Row::Wardriving, Change),
    // ---- MeshCore gateways (the ones without a gateway id in the path) ----
    exact("GET", "/api/meshcore", Row::Gateways, View),
    exact("POST", "/api/meshcore/import", Row::GatewayTerminal, Change),
    exact("POST", "/api/meshcore/grant", Row::Gateways, Change),
    exact("GET", "/api/meshcore/gateway", Row::Gateways, View),
    // The listen address and the certificate name: written to settings.txt, and the server restarts.
    exact("POST", "/api/meshcore/gateway", Row::ServerSettings, Change),
    // A pairing code gives the gateway a new token, so it is as dangerous as making one.
    exact("POST", "/api/meshcore/gateway/pairing", Row::GatewayTerminal, Change),
    exact("POST", "/api/meshcore/gateway/token", Row::GatewayTerminal, Change),
    exact("POST", "/api/meshcore/gateway/radio", Row::Gateways, Change),
    exact("POST", "/api/meshcore/gateway/command", Row::Gateways, Change),
    exact("POST", "/api/meshcore/gateways", Row::Gateways, Change),
    exact("POST", "/api/meshcore/gateways/rename", Row::Gateways, Change),
    exact("POST", "/api/meshcore/gateways/remove", Row::Gateways, Change),
    exact("POST", "/api/meshcore/person-gateway", Row::Gateways, Change),
    // ---- Må:rse radios and their firmware ----
    exact("GET", "/api/firmware", Row::Radios, View),
    exact("POST", "/api/firmware/check", Row::RadioFirmware, Change),
    exact("POST", "/api/firmware/upload", Row::RadioFirmware, Change),
    exact("POST", "/api/firmware/update", Row::RadioFirmware, Change),
    exact("POST", "/api/firmware/confirm", Row::RadioFirmware, Change),
    exact("POST", "/api/firmware/fast", Row::RadioFirmware, Change),
    exact("POST", "/api/firmware/stop", Row::RadioFirmware, Change),
    // ---- settings of this server ----
    exact("GET", "/api/settings", Row::ServerSettings, View),
    exact("POST", "/api/settings", Row::ServerSettings, Change),
    // ---- the old read-only token routes (the API tokens page replaces them) ----
    exact("GET", "/api/readonly-token", Row::ApiTokens, View),
    exact("POST", "/api/readonly-token", Row::ApiTokens, Change),
    exact("POST", "/api/readonly-token/revoke", Row::ApiTokens, Change),
    // ---- access: the matrix, people, tokens, audit ----
    exact("GET", "/api/access/catalog", Row::AccessMatrix, View),
    exact("GET", "/api/access/matrix", Row::AccessMatrix, View),
    exact("GET", "/api/access/backbones", Row::AccessMatrix, View),
    own("POST", "/api/access/cell", Row::AccessMatrix, Change),
    own("POST", "/api/access/groups", Row::AccessMatrix, Change),
    own("POST", "/api/access/groups/rename", Row::AccessMatrix, Change),
    own("POST", "/api/access/groups/delete", Row::AccessMatrix, Change),
    exact("GET", "/api/access/people", Row::People, View),
    exact("GET", "/api/access/preview", Row::People, View),
    own("POST", "/api/access/assign", Row::People, Change),
    own("POST", "/api/access/people/create", Row::People, Change),
    own("POST", "/api/access/people/remove", Row::People, Change),
    own("POST", "/api/access/people/disable", Row::People, Change),
    own("POST", "/api/access/people/rename", Row::People, Change),
    own("POST", "/api/access/people/password", Row::People, Change),
    own("POST", "/api/access/people/reset-2fa", Row::People, Change),
    own("POST", "/api/access/people/require-2fa", Row::People, Change),
    own("POST", "/api/access/people/sessions/end", Row::People, Change),
    exact("GET", "/api/access/people/sessions", Row::People, View),
    exact("GET", "/api/access/tokens", Row::ApiTokens, View),
    own("POST", "/api/access/tokens", Row::ApiTokens, Change),
    own("POST", "/api/access/tokens/revoke", Row::ApiTokens, Change),
    own("POST", "/api/access/tokens/trail", Row::ApiTokens, Change),
    // ---- backbones that see this one (hubs/api.rs): the handlers write their own audit entries with before and after ----
    exact("GET", "/api/backbones/hubs", Row::Backbones, View),
    own("POST", "/api/backbones/pairing", Row::Backbones, Change),
    own("POST", "/api/backbones/pairing/cancel", Row::Backbones, Change),
    own("POST", "/api/backbones/hubs/ceiling", Row::Backbones, Change),
    own("POST", "/api/backbones/hubs/revoke", Row::Backbones, Change),
    // ---- backbones this one shows as a hub (hub/api.rs): connect, disconnect and rename write their own audit entries ----
    exact("GET", "/api/connected/backbones", Row::Backbones, View),
    exact("GET", "/api/connected/series", Row::Backbones, View),
    exact("GET", "/api/connected/graph", Row::Backbones, View),
    exact("GET", "/api/connected/overview", Row::Backbones, View),
    exact("POST", "/api/connected/inspect", Row::Backbones, View),
    exact("POST", "/api/connected/retry", Row::Backbones, View),
    own("POST", "/api/connected/connect", Row::Backbones, Change),
    own("POST", "/api/connected/rename", Row::Backbones, Change),
    own("POST", "/api/connected/disconnect", Row::Backbones, Change),
    // One command to a backbone: the handler asks for the function row and the remote_* row on that backbone, for a
    // fresh 2FA code, and audits (hub/commands.rs).
    own("POST", "/api/connected/command", Row::Backbones, View),
    // A plain read; the handler asks for `network` or `traffic` view on that backbone (hub/read.rs).
    exact("POST", "/api/connected/read", Row::Backbones, View),
    exact("GET", "/api/audit", Row::Audit, View),
    exact("GET", "/api/audit/verify", Row::Audit, View),
];

/// Parts of `/api/meshcore/gateway/<g1..g99>/<part>`: the part and what it needs.
const GATEWAY_PARTS: &[(&str, &str, Row, Level)] = &[
    ("GET", "status", Row::Gateways, View),
    ("GET", "schema", Row::Gateways, View),
    ("GET", "config", Row::Gateways, View),
    ("PUT", "config", Row::GatewayTerminal, Change),
    ("GET", "audit", Row::Gateways, View),
    ("POST", "confirm", Row::GatewayTerminal, Change),
    ("POST", "revert", Row::GatewayTerminal, Change),
    ("POST", "terminal", Row::GatewayTerminal, Change),
    ("GET", "firmware", Row::Gateways, View),
    ("POST", "firmware/check", Row::GatewayFirmware, Change),
    ("POST", "firmware/upload", Row::GatewayFirmware, Change),
    ("POST", "firmware/update", Row::GatewayFirmware, Change),
    ("POST", "firmware/keep", Row::GatewayFirmware, Change),
    ("POST", "firmware/revert", Row::GatewayFirmware, Change),
    ("POST", "firmware/stop", Row::GatewayFirmware, Change),
];

/// The parts the table knows for a gateway route, for the tests.
pub fn gateway_parts() -> impl Iterator<Item = &'static str> {
    GATEWAY_PARTS.iter().map(|(_, part, _, _)| *part)
}

/// `/api/meshcore/gateway/g7/terminal` -> the part `terminal`. The id must be `g1`..`g99`.
pub fn gateway_part(path: &str) -> Option<&str> {
    let rest = path.strip_prefix("/api/meshcore/gateway/")?;
    let (id, part) = rest.split_once('/')?;
    let number = id.strip_prefix('g')?.parse::<u32>().ok()?;
    ((1..=99).contains(&number) && id == format!("g{number}")).then_some(part)
}

/// The permission of a `/api/meshcore/gateway/<id>/<part>` route; `None` for an unknown method or part.
fn gateway_class(method: &str, path: &str) -> Option<Class> {
    let part = gateway_part(path)?;
    GATEWAY_PARTS
        .iter()
        .find(|(m, p, _, _)| *m == method && *p == part)
        .map(|(_, _, row, level)| Class::Row { row: *row, level: *level, audited_by_handler: false })
}

/// What a request needs. `None` means the table does not know the route: the gate answers 403.
pub fn classify(method: &str, path: &str) -> Option<Class> {
    let method_ok = |rule: &Rule| rule.method == "*" || rule.method == method;
    if let Some(rule) = RULES.iter().find(|r| !r.prefix && method_ok(r) && r.path == path) {
        return Some(rule.class);
    }
    if let Some(class) = gateway_class(method, path) {
        return Some(class);
    }
    RULES.iter().filter(|r| r.prefix && method_ok(r) && path.starts_with(r.path)).max_by_key(|r| r.path.len()).map(|r| r.class)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::BTreeSet;

    /// A source file with LF line ends (the working copy may have CRLF).
    fn norm(source: &str) -> String {
        source.replace("\r\n", "\n")
    }

    /// The text of one function of a source file: from `fn name(` to its closing brace at column 0.
    fn function_text(source: &str, name: &str) -> String {
        let source = norm(source);
        let start = source.find(&format!("\nfn {name}(")).or_else(|| source.find(&format!("\npub fn {name}("))).unwrap_or_else(|| panic!("fn {name} not found")) + 1;
        let rest = &source[start..];
        let end = rest.find("\n}\n").map_or(rest.len(), |e| e + 3);
        rest[..end].to_string()
    }

    fn string_literals(text: &str) -> Vec<String> {
        let mut out = Vec::new();
        let mut chars = text.char_indices().peekable();
        while let Some((i, c)) = chars.next() {
            if c == '"' {
                let mut end = None;
                let mut escaped = false;
                for (j, d) in chars.by_ref() {
                    if escaped { escaped = false } else if d == '\\' { escaped = true } else if d == '"' { end = Some(j); break }
                }
                if let Some(j) = end {
                    out.push(text[i + 1..j].to_string());
                }
            }
        }
        out
    }

    /// Every `("METHOD", "/path")` and `(_, "/path")` arm and `path == "/x"` test of a function, as (method, path).
    fn routes_in(text: &str) -> BTreeSet<(String, String)> {
        let mut found = BTreeSet::new();
        let lines: Vec<&str> = text.lines().collect();
        for line in &lines {
            let t = line.trim();
            // match arms: ("GET", "/api/x")  or  ("GET", "/a") | ("POST", "/b")
            for part in t.split("=>").next().unwrap_or("").split(") | (") {
                let lits = string_literals(part);
                if lits.len() >= 2 && lits[1].starts_with('/') && ["GET", "POST", "PUT", "DELETE", "PATCH"].contains(&lits[0].as_str()) {
                    found.insert((lits[0].clone(), lits[1].clone()));
                }
            }
            // path == "/x" tests, with an optional method test on the same line
            if let Some(at) = t.find("path == \"") {
                let after = &t[at + 8..];
                if let Some(lit) = string_literals(after).first().filter(|l| l.starts_with('/')) {
                    let method = ["GET", "POST", "PUT", "DELETE"].iter().find(|m| t.contains(&format!("method == \"{m}\""))).map_or("*", |m| m);
                    found.insert((method.to_string(), lit.clone()));
                }
            }
            if let Some(at) = t.find("path.starts_with(\"") {
                let lit = string_literals(&t[at + 17..]).into_iter().next();
                if let Some(lit) = lit.filter(|l| l.starts_with('/') && l != "/api/") {
                    found.insert(("*".into(), lit));
                }
            }
        }
        found
    }

    fn covered(method: &str, path: &str) -> bool {
        if method == "*" {
            // A route written for any method must be covered for the methods the table lists, or be public.
            return ["GET", "POST", "PUT", "DELETE"].iter().any(|m| classify(m, path).is_some()) || classify("*", path).is_some();
        }
        classify(method, path).is_some()
    }

    #[test]
    fn every_dashboard_route_is_in_the_table() {
        let web = include_str!("../web.rs");
        let server = function_text(web, "server_http");
        let mut routes = routes_in(&server);
        // The routes served before the gate in `handle` (public feeds, the sign-in of the MeshCore session).
        routes.extend(routes_in(&function_text(web, "handle")));
        assert!(routes.len() > 40, "the scan found only {} routes: {routes:?}", routes.len());
        let mut missing = Vec::new();
        for (method, path) in &routes {
            // Arms that are dispatched by a helper are checked below; wildcards that are prefixes too.
            if path.starts_with("/api/meshcore/gateway/g") { continue; }
            if !covered(method, path) {
                missing.push(format!("{method} {path}"));
            }
        }
        assert!(missing.is_empty(), "routes in web.rs that the permission table does not know (they would answer 403): {missing:?}");
    }

    #[test]
    fn the_helper_routes_are_in_the_table_too() {
        // gateway_manage: every part of /api/meshcore/gateway/<id>/<part>.
        let manage = norm(include_str!("../gateway_manage.rs"));
        let parts_block = &manage[manage.find("const PARTS").unwrap()..];
        let parts_block = &parts_block[..parts_block.find("];").unwrap()];
        let parts = string_literals(parts_block);
        assert!(parts.len() >= 14, "{parts:?}");
        for part in &parts {
            let known = gateway_parts().any(|p| p == part);
            assert!(known, "gateway part {part} is not in the table");
        }
        for part in gateway_parts() {
            assert!(parts.iter().any(|p| p == part), "the table has a gateway part the code does not: {part}");
        }
        // meshcore_gateway::is_admin_path
        let gateway = norm(include_str!("../meshcore_gateway.rs"));
        let block = &gateway[gateway.find("pub fn is_admin_path").unwrap()..];
        let block = &block[..block.find("\n}\n").unwrap()];
        let admin_paths = string_literals(block);
        assert!(admin_paths.len() >= 6, "{admin_paths:?}");
        for path in &admin_paths {
            assert!(classify("POST", path).is_some(), "admin path {path} is not in the table");
        }
        // fwupdate::api: every arm under /api/firmware.
        let fw = norm(include_str!("../fwupdate.rs"));
        let block = &fw[fw.find("pub fn api(").unwrap()..];
        let fw_routes = routes_in(&block[..block.find("\n}\n").unwrap_or(block.len())]);
        assert!(fw_routes.len() >= 7, "{fw_routes:?}");
        for (method, path) in &fw_routes {
            assert!(classify(method, path).is_some(), "firmware route {method} {path} is not in the table");
        }
        // Every arm of the access API (access.rs) is classified, so a new endpoint cannot go in unprotected.
        let access = include_str!("../access.rs");
        let api_routes = routes_in(&function_text(access, "api_at"));
        assert!(api_routes.len() >= 15, "{api_routes:?}");
        for (method, path) in &api_routes {
            assert!(classify(method, path).is_some(), "access API route {method} {path} is not in the table");
        }
        // Every arm of the hub routes (hubs/api.rs) is classified too.
        let hubs_api = include_str!("../hubs/api.rs");
        let hub_routes = routes_in(&function_text(hubs_api, "api_at"));
        assert!(hub_routes.len() >= 5, "{hub_routes:?}");
        for (method, path) in &hub_routes {
            assert!(classify(method, path).is_some(), "hub API route {method} {path} is not in the table");
        }
        // The routes of the hub (hub/api.rs, backbones this one shows) are classified too.
        let connected_routes = routes_in(&function_text(include_str!("../hub/api.rs"), "api_at"));
        assert!(connected_routes.len() >= 8, "{connected_routes:?}");
        for (method, path) in &connected_routes {
            assert!(classify(method, path).is_some(), "hub route {method} {path} is not in the table");
        }
        // The upload route is the same part as its table line.
        assert!(manage.contains("\"firmware/upload\""));
    }

    #[test]
    fn every_rule_matches_a_route_in_the_source() {
        let web = include_str!("../web.rs");
        let server = function_text(web, "server_http");
        let mut routes = routes_in(&server);
        routes.extend(routes_in(&function_text(web, "handle")));
        let access_api = include_str!("../access.rs");
        let access_routes: BTreeSet<String> = string_literals(access_api).into_iter().filter(|l| l.starts_with("/api/access/") || l.starts_with("/api/audit")).collect();
        let mut stale = Vec::new();
        for rule in RULES {
            if rule.prefix || rule.class == Class::Public || rule.class == Class::ExternalAuth {
                continue;
            }
            let in_web = routes.iter().any(|(m, p)| p == rule.path && (m == rule.method || m == "*"));
            let in_helpers = ["/api/meshcore/", "/api/firmware"].iter().any(|h| rule.path.starts_with(h));
            // The two files the table may not reach: the account routes of package 1A and our own API.
            let in_access = access_routes.contains(rule.path);
            let owned_elsewhere = rule.path.starts_with("/api/backbones/") && string_literals(include_str!("../hubs/api.rs")).iter().any(|l| l == rule.path);
            let owned_by_hub = rule.path.starts_with("/api/connected/") && string_literals(include_str!("../hub/api.rs")).iter().any(|l| l == rule.path);
            if !(in_web || in_helpers || in_access || owned_elsewhere || owned_by_hub) {
                stale.push(format!("{} {}", rule.method, rule.path));
            }
        }
        assert!(stale.is_empty(), "table lines that match no route in the source: {stale:?}");
    }

    #[test]
    fn unknown_routes_and_wrong_methods_are_not_in_the_table() {
        for (method, path) in [
            ("GET", "/api/nope"), ("POST", "/api/telemetry"), ("DELETE", "/api/settings"), ("GET", "/api/meshcore/gateway/g1/terminal"),
            ("GET", "/api/meshcore/gateway/g100/status"), ("GET", "/api/meshcore/gateway/g01/status"), ("POST", "/api/firmware/other"),
            ("GET", "/api/access/cell"), ("POST", "/api/audit"), ("GET", "/api/../api/settings"), ("GET", "/API/settings"),
        ] {
            assert!(classify(method, path).is_none(), "{method} {path} must be denied");
        }
        // A trailing slash or a query-looking suffix is a different path.
        assert!(classify("GET", "/api/settings/").is_none());
        assert!(classify("GET", "/api/settings?x=1").is_none());
        // Negative control: known routes.
        assert_eq!(classify("GET", "/api/settings"), Some(Class::Row { row: Row::ServerSettings, level: View, audited_by_handler: false }));
        assert_eq!(classify("POST", "/api/meshcore/gateway/g12/terminal"), Some(Class::Row { row: Row::GatewayTerminal, level: Change, audited_by_handler: false }));
        assert_eq!(classify("GET", "/api/public/map"), Some(Class::Public));
        assert_eq!(classify("GET", "/api/account/sessions"), Some(Class::ExternalAuth));
        assert_eq!(classify("GET", "/api/access/me"), Some(Class::AnyLogin));
    }

    #[test]
    fn dangerous_things_sit_on_dangerous_rows() {
        // The routes that install, restart, open a terminal, change settings or manage access are all behind dangerous rows.
        for (method, path, row) in [
            ("POST", "/api/settings", Row::ServerSettings),
            ("POST", "/api/meshcore/gateway/g1/terminal", Row::GatewayTerminal),
            ("POST", "/api/meshcore/gateway/g1/firmware/update", Row::GatewayFirmware),
            ("POST", "/api/firmware/update", Row::RadioFirmware),
            ("POST", "/api/access/cell", Row::AccessMatrix),
            ("POST", "/api/access/assign", Row::People),
            ("POST", "/api/access/tokens", Row::ApiTokens),
            ("POST", "/api/readonly-token", Row::ApiTokens),
            ("GET", "/api/trail/search", Row::PersonalData),
        ] {
            match classify(method, path) {
                Some(Class::Row { row: r, level, .. }) => {
                    assert_eq!(r, row, "{path}");
                    assert!(r.is_dangerous_at(level), "{method} {path} should ask for the code again");
                }
                other => panic!("{method} {path}: {other:?}"),
            }
        }
        // Routes that only look are not dangerous (negative control).
        for path in ["/api/telemetry", "/api/debug/events", "/api/settings"] {
            let Some(Class::Row { row, level, .. }) = classify("GET", path) else { panic!("{path}") };
            assert!(!row.is_dangerous_at(level), "{path}");
        }
    }

    #[test]
    fn every_row_that_can_be_used_has_a_route_or_is_reserved() {
        // Rows with no route of their own yet (the post office page reads the telemetry and snapshot routes; the others arrive in later work packages): the list must be updated when one gets a route.
        let reserved: BTreeSet<Row> = [Row::PostOffice, Row::RemoteSettings, Row::RemoteRestartFirmware, Row::RemoteTerminal].into();
        let mut used: BTreeSet<Row> = BTreeSet::new();
        for rule in RULES {
            if let Class::Row { row, .. } = rule.class { used.insert(row); }
        }
        for part in GATEWAY_PARTS { used.insert(part.2); }
        for info in super::super::rows::ROWS {
            assert!(used.contains(&info.row) || reserved.contains(&info.row), "row {} has no route and is not reserved", info.id);
        }
        for row in &reserved {
            assert!(!used.contains(row), "{row:?} has a route now: take it off the reserved list");
        }
    }
}
