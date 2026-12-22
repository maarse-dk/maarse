# Dashboard access: permission rows, groups, API and audit log

> **Type:** reference · **Status:** built 2026-12-22 (work package 1B of the dashboard redesign; the pages and the
> people routes came with 1D). Source: `maarse-host/src/access.rs`, `maarse-host/src/access/`, `maarse-host/src/audit.rs`.
> Design: [dashboard-concept.md](../maybe/dashboard-concept.md), decisions:
> [ADR draft](../maybe/adr-draft-dashboard-accounts-and-backbones.md), notes for the packages around it:
> [dashboard-1b-notes.md](../maybe/dashboard-1b-notes.md).

What a signed-in person or an API token may do on the dashboard of `maarse-server` is decided in one place, the
**gate** (`access::gate`). Every dashboard request passes it before a handler runs.

## The gate

1. Public routes and the account endpoints (`/api/auth/`, `/api/account/`, `/api/admin/password`, handled by
   `accounts_http.rs`) are served before the gate.
2. The gate finds the person (session cookie `maarse_session`) or the API token (`Authorization: Bearer`). No
   person and no token: `401` for `/api/...`, a redirect to `/login` for a page. A session that may only set up
   2FA is refused everywhere (`403 second_factor_setup_required`).
3. The route is looked up in the table below. **A route that is not in the table answers `403 not_in_table`**, also
   for the Owner (deny by default). The test `every_dashboard_route_is_in_the_table` reads the source of
   `server_http` and fails when a route is missing; `every_rule_matches_a_route_in_the_source` fails when a table
   line points at nothing.
4. A change from a browser session must carry no foreign `Origin` (`403 wrong_origin`).
5. The person's effective level on the row must be at least the level the route needs (`403 forbidden`). The
   effective level is the most permissive cell of the person's groups on this backbone; groups given on one
   backbone give nothing on another.
6. A **dangerous** request needs a 2FA code given in the last 10 minutes in this session
   (`Principal.last_code_at`, 600 s, `accounts::FRESH_CODE_SECS`); otherwise `403 step_up_required` and the page asks
   for the code at `/api/account/reauth`. An API token never passes a dangerous request (`403 token_cannot`). A
   dangerous request is also refused when the audit log cannot be written (`503 audit_unavailable`), so it never
   happens without a trace.
7. A request that changes something, every denied change and every use of personal data is an audit entry
   (action `request` or `request.denied`). Plain reads are not logged. Routes whose handler writes a fuller entry
   itself (before and after) are marked in the table.

Refusals are JSON: `{"error": "...", "code": "...", "stepUpSeconds": 600}`.

## Permission rows

Levels: **none**, **view**, **change** (change includes view). A row without a view level only knows none and change;
a row that cannot be changed only knows none and view. Danger: *at change* asks for a fresh code when the request
changes something, *at use* asks even to look. Defaults are the groups Owner (locked, always the maximum), Admin,
Operator and Viewer; they can be copied and edited, except Owner.

| # | Row id | Row | Levels | Danger | Owner / Admin / Operator / Viewer |
| --- | --- | --- | --- | --- | --- |
| 1 | `overview` | Overview and graphs | view |  | view / view / view / view |
| 2 | `traffic` | Traffic | view / change |  | change / change / change / view |
| 3 | `network` | Network | view / change |  | change / change / change / view |
| 4 | `connections` | Connections and block list | view / change |  | change / change / view / view |
| 5 | `personal_data` | Personal data | view | at use | view / view / none / none |
| 6 | `post_office` | Post office | view |  | view / view / view / view |
| 7 | `pages` | Mail and pages | view / change |  | change / change / change / view |
| 8 | `wardriving` | Wardriving | view / change |  | change / change / view / view |
| 9 | `gateways` | MeshCore gateways | view / change |  | change / change / change / view |
| 10 | `gateway_terminal` | Gateway terminal | change | at change | change / change / none / none |
| 11 | `gateway_firmware` | Gateway firmware | change | at change | change / change / change / none |
| 12 | `radios` | Må:rse radios | view / change |  | change / change / change / view |
| 13 | `radio_firmware` | Radio firmware | change | at change | change / change / change / none |
| 14 | `server_settings` | Settings of this server | view / change | at change | change / change / view / none |
| 15 | `log` | Log | view |  | view / view / view / none |
| 16 | `erase` | Erase data | change | at change | change / change / none / none |
| 17 | `backbones` | Backbones | view / change | at change | change / change / view / view |
| 18 | `remote_settings` | Remote control: settings | change | at change | change / change / none / none |
| 19 | `remote_restart_firmware` | Remote control: restart and firmware | change | at change | change / change / none / none |
| 20 | `remote_terminal` | Remote control: terminal | change | at change | change / none / none / none |
| 21 | `people` | People and groups | view / change | at change | change / change / none / none |
| 22 | `access_matrix` | The access matrix | view / change | at change | change / change / none / none |
| 23 | `api_tokens` | API tokens | view / change | at change | change / change / none / none |
| 24 | `audit` | Audit log | view |  | view / view / none / none |

## Routes

Gateway routes carry a gateway id (`g1` to `g99`):

| Method | Path | Needs |
| --- | --- | --- |
| GET | `/api/meshcore/gateway/<g1..g99>/status` | `gateways` view |
| GET | `/api/meshcore/gateway/<g1..g99>/schema` | `gateways` view |
| GET | `/api/meshcore/gateway/<g1..g99>/config` | `gateways` view |
| PUT | `/api/meshcore/gateway/<g1..g99>/config` | `gateway_terminal` change (the full gateway configuration) |
| GET | `/api/meshcore/gateway/<g1..g99>/audit` | `gateways` view |
| POST | `/api/meshcore/gateway/<g1..g99>/confirm` | `gateway_terminal` change |
| POST | `/api/meshcore/gateway/<g1..g99>/revert` | `gateway_terminal` change |
| POST | `/api/meshcore/gateway/<g1..g99>/terminal` | `gateway_terminal` change |
| GET | `/api/meshcore/gateway/<g1..g99>/firmware` | `gateways` view |
| POST | `/api/meshcore/gateway/<g1..g99>/firmware/check` | `gateway_firmware` change |
| POST | `/api/meshcore/gateway/<g1..g99>/firmware/upload` | `gateway_firmware` change |
| POST | `/api/meshcore/gateway/<g1..g99>/firmware/update` | `gateway_firmware` change |
| POST | `/api/meshcore/gateway/<g1..g99>/firmware/keep` | `gateway_firmware` change |
| POST | `/api/meshcore/gateway/<g1..g99>/firmware/revert` | `gateway_firmware` change |
| POST | `/api/meshcore/gateway/<g1..g99>/firmware/stop` | `gateway_firmware` change |

All other routes. A trailing `…` means "every path that starts with this":

| Method | Path | Needs |
| --- | --- | --- |
| * | `/login` | no login |
| * | `/login/`… | no login |
| GET | `/i18n.js` | no login |
| GET | `/i18n/`… | no login |
| * | `/api/public/`… | no login |
| GET | `/` | any signed-in person |
| GET | `/index.html` | any signed-in person |
| GET | `/logout` | any signed-in person |
| GET | `/icon.svg` | any signed-in person |
| GET | `/meshcore-access` | any signed-in person |
| GET | `/api/access/me` | any signed-in person |
| GET | `/api/telemetry` | `overview` view |
| GET | `/api/service/status` | `overview` view |
| GET | `/api/debug/events` | `traffic` view |
| GET | `/api/debug/snapshot` | `network` view |
| POST | `/api/announce` | `network` change |
| POST | `/api/post-office/erase` | `erase` change, fresh 2FA code (audited by the handler, with counts) |
| POST | `/api/forget-node` | `network` change |
| GET | `/api/debug/log` | `log` view |
| GET | `/api/service/log` | `log` view |
| GET | `/api/guard` | `connections` view |
| POST | `/api/guard` | `connections` change |
| GET | `/api/trail/search` | `personal_data` view |
| GET | `/api/trail/agent/search` | an API token with the trail permission ([below](#the-trail-permission-of-a-token)) |
| GET | `/api/trail/agent/summary` | an API token with the trail permission |
| POST | `/api/trail/clear` | `erase` change, fresh 2FA code (audited by the handler, with counts) |
| GET | `/api/pages/status` | `pages` view |
| GET | `/api/pages/files` | `pages` view |
| GET | `/api/pages/file` | `pages` view |
| PUT | `/api/pages/file` | `pages` change |
| DELETE | `/api/pages/file` | `pages` change |
| POST | `/api/pages/mkdir` | `pages` change |
| GET | `/api/wardriving/contributors` | `wardriving` view |
| POST | `/api/wardriving/contributor` | `wardriving` change |
| GET | `/api/meshcore` | `gateways` view |
| POST | `/api/meshcore/import` | `gateway_terminal` change (imports a private key) |
| POST | `/api/meshcore/grant` | `gateways` change |
| GET | `/api/meshcore/gateway` | `gateways` view |
| POST | `/api/meshcore/gateway` | `server_settings` change (where this server listens for gateways) |
| POST | `/api/meshcore/gateway/pairing` | `gateway_terminal` change (the code gives the gateway a new token) |
| POST | `/api/meshcore/gateway/token` | `gateway_terminal` change (makes a gateway token) |
| POST | `/api/meshcore/gateway/radio` | `gateways` change |
| POST | `/api/meshcore/gateway/command` | `gateways` change |
| POST | `/api/meshcore/gateways` | `gateways` change |
| POST | `/api/meshcore/gateways/rename` | `gateways` change |
| POST | `/api/meshcore/gateways/remove` | `gateways` change |
| POST | `/api/meshcore/person-gateway` | `gateways` change |
| GET | `/api/firmware` | `radios` view |
| POST | `/api/firmware/check` | `radio_firmware` change |
| POST | `/api/firmware/upload` | `radio_firmware` change |
| POST | `/api/firmware/update` | `radio_firmware` change |
| POST | `/api/firmware/confirm` | `radio_firmware` change |
| POST | `/api/firmware/fast` | `radio_firmware` change |
| POST | `/api/firmware/stop` | `radio_firmware` change |
| GET | `/api/settings` | `server_settings` view |
| POST | `/api/settings` | `server_settings` change |
| GET | `/api/readonly-token` | `api_tokens` view |
| POST | `/api/readonly-token` | `api_tokens` change |
| POST | `/api/readonly-token/revoke` | `api_tokens` change |
| GET | `/api/access/catalog` | `access_matrix` view |
| GET | `/api/access/matrix` | `access_matrix` view |
| GET | `/api/access/backbones` | `access_matrix` view |
| POST | `/api/access/cell` | `access_matrix` change (audited by the handler) |
| POST | `/api/access/groups` | `access_matrix` change (audited by the handler) |
| POST | `/api/access/groups/rename` | `access_matrix` change (audited by the handler) |
| POST | `/api/access/groups/delete` | `access_matrix` change (audited by the handler) |
| POST | `/api/access/people/create` | `people` change (audited by the handler) |
| POST | `/api/access/people/remove` | `people` change (audited by the handler) |
| POST | `/api/access/people/disable` | `people` change (audited by the handler) |
| POST | `/api/access/people/rename` | `people` change (audited by the handler) |
| POST | `/api/access/people/password` | `people` change (audited by the handler) |
| POST | `/api/access/people/reset-2fa` | `people` change (audited by the handler) |
| POST | `/api/access/people/require-2fa` | `people` change, Owner only (audited by the handler) |
| POST | `/api/access/people/sessions/end` | `people` change (audited by the handler) |
| GET | `/api/access/people/sessions` | `people` view |
| GET | `/api/access/people` | `people` view |
| GET | `/api/access/preview` | `people` view |
| POST | `/api/access/assign` | `people` change (audited by the handler) |
| GET | `/api/access/tokens` | `api_tokens` view |
| POST | `/api/access/tokens` | `api_tokens` change (audited by the handler) |
| POST | `/api/access/tokens/revoke` | `api_tokens` change (audited by the handler) |
| POST | `/api/access/tokens/trail` | `api_tokens` change; switching on also `personal_data` (audited by the handler) |
| GET | `/api/backbones/hubs` | `backbones` view |
| POST | `/api/backbones/pairing` | `backbones` change (handler audits) |
| POST | `/api/backbones/pairing/cancel` | `backbones` change (handler audits) |
| POST | `/api/backbones/hubs/ceiling` | `backbones` change (handler audits; raising also needs the matching `remote_*` row) |
| POST | `/api/backbones/hubs/revoke` | `backbones` change (handler audits) |
| GET | `/api/connected/backbones` | `backbones` view |
| GET | `/api/connected/series` | `backbones` view |
| GET | `/api/connected/graph` | `backbones` view |
| POST | `/api/connected/inspect` | `backbones` view |
| POST | `/api/connected/retry` | `backbones` view |
| POST | `/api/connected/connect` | `backbones` change (handler audits) |
| POST | `/api/connected/rename` | `backbones` change (handler audits) |
| POST | `/api/connected/disconnect` | `backbones` change (handler audits) |
| POST | `/api/connected/command` | `backbones` view; the handler asks more (handler audits) |
| POST | `/api/connected/read` | `backbones` view; the handler asks more (a plain read, not audited) |
| GET | `/api/audit` | `audit` view |
| GET | `/api/audit/verify` | `audit` view |
| GET | `/meshcore/session` | own sign-in (accounts_http.rs / MeshCore grant) |
| * | `/api/auth/`… | own sign-in (accounts_http.rs / MeshCore grant) |
| * | `/api/account/`… | own sign-in (accounts_http.rs / MeshCore grant) |
| POST | `/api/admin/password` | own sign-in (accounts_http.rs / MeshCore grant) |

`POST /api/post-office/erase` throws away the letters this server's post office holds for others and answers with
`people`, `letters` and `bytes`. It touches `mailbox.bin` only (and a `mailbox.bin.damaged` copy): not the file
mailbox, message history, the traffic trail or the audit log. Copies at other post offices are not erased. The audit
entry (`post_office.erase`) holds the same three counts and never contents. If the emptied mailbox cannot be saved,
nothing is erased.

`POST /api/trail/clear` removes the [trail](trail.md#clear-the-trail) files and answers with `days`, `events` and
`bytes`; the audit entry is `trail.clear` with the same counts.

Rows with no route of their own: `post_office` (the page reads the telemetry and snapshot routes) and the
three `remote_*` rows (a test lists them so a new route for one is noticed). The `remote_*` rows are checked inside
`POST /api/connected/command` and when a ceiling is raised.

### Connected backbones: the rights on that backbone

For `/api/connected/*` the table above is only the first check. The handler then takes the person's groups **on the
backbone concerned** (`access::levels_on_backbone`; for an API token also its own backbone and its maker):

* list, series, link graph, retry: only backbones with `backbones` view;
* a backbone's `links` in the list: `overview` and `network` view there ([fields](hub-feed.md#the-hub-side));
* rename, disconnect: `backbones` change there;
* on-demand read: `backbones` view and `network` view (nodes) or `traffic` view (journeys, events) there, a session
  (no token), asked before every answer, also a kept one ([reads](hub-feed.md#reads-on-demand-from-the-hub));
* command: `backbones` view, change on the action's function row and on its `remote_*` row there, a session (no token)
  and a fresh 2FA code ([table](hub-feed.md#commands-from-the-hub)).

People made on this server get their groups on this server only. An Owner gives them a group on a connected backbone, or
on all backbones, under People and access.

### What a hub sees of this server

A hub is another dashboard that was given a pairing code under **Backbones > Let a hub see this server**. The guide
and the ceiling picker say what *Read only* (the default) lets the people who use that hub see:

| Sent | How |
| --- | --- |
| numbers (packets, delivery, gateway health, alarms) and the list of links, with shortened network addresses (`92.43.75.x`) | every minute; the hub keeps a history of the numbers and the last feed |
| names and short addresses of nodes, message journeys, live traffic (so who gets messages here) | only while a person has the page open; the hub keeps the answers in memory only, at most 10 minutes without a reader, and never on disk |
| message text, keys, positions, full IP addresses | never |

The fields are listed in [hub-feed.md](hub-feed.md#reads). The ceiling *No reading* stops all of it; so does
**Stop letting ... see this server**. That the hub does not store reads is how this program behaves: a changed hub
program could keep what it is sent.

### What an answer leaves out

| Answer | Left out, unless the person may see it |
| --- | --- |
| `GET /api/meshcore/gateway` | the gateway tokens, for everybody: `tokenSet` (true or false) instead. A new token is shown once, in the answer that made it |
| `GET /api/settings` | the values of `--mqtt-pass`, `--modem-key` and `--aprs-passcode`, for everybody: `********`. Saving `********` keeps the stored value |
| traffic, network, log, overview, connections, wardriving contributors, a gateway's audit, a disconnect | full IP addresses without `personal_data` view and a fresh code (`92.43.75.x`, `2001:db8:1::x`) |
| traffic events and the log | entries about what administrators did, without `audit` view |

A shortened block list entry carries an opaque reference (`blockedRefs`) that `POST /api/guard` accepts for unblocking.
The hub routes (`/api/backbones`, `/api/connected`) were not part of this review and are not filtered by these rules.

## Sign-in protection

* 5 wrong passwords or codes lock the login name (spaces and capital letters ignored) and the address (an IPv6 /64
  counts as one address) for 15 minutes. The name lock does not hold back an address that person has signed in from
  before; the address lock still does.
* Wrong codes and passwords typed inside a session count against that session only, so strangers cannot lock a
  signed-in person out.
* The counters are kept in `lockouts.json` and survive a restart. When the table is full the least important tenth
  is dropped, never all of it. One address can have one password check running at a time, four in all.
* Behind a reverse proxy, the client address and `X-Forwarded-Proto` are read only from the trusted proxy: one on the
  same machine with `--dashboard-https`, or the address given with `--dashboard-proxy <ip>`. Of several header lines
  the last value counts. A password is accepted from this machine directly, or through the trusted proxy saying
  `https`. It is also accepted over the server's own HTTPS (next section). No header makes a plain connection count
  as encrypted.
* A request that carries forwarding headers (`X-Forwarded-For`, `X-Forwarded-Proto`, `Forwarded`, `X-Real-IP`) from
  anything else than the trusted proxy gets no password login, also over HTTPS: all visitors of that proxy would share
  one address and so one lockout. The login page says which settings to add and the server's log names the proxy's
  address. A trusted proxy that sends no usable `X-Forwarded-For` is reported in the log.
* Behind HTTPS (the server's own, or the trusted proxy reporting `https`), a change is accepted only from the
  `https://` origin of the server, not from the `http://` address of the same host.
* The dashboard reads a request head for at most 3 seconds and takes at most 16 connections from one address, with 8
  places kept for this machine. The connections of the proxy named with `--dashboard-proxy` are not held to 16; they are
  counted per visitor (`X-Forwarded-For`) once the request is read, and a visitor over the limit gets 429. A MeshCore
  session (`/meshcore/session`) has 15 seconds for its handshake and proof; there are at most 16 at once, 4 for one
  visitor. The page is served with a Content-Security-Policy.
* A person whose groups now require 2FA and who has none loses the session and sets it up at the next login. A
  password change also ends a login that is waiting for its code.
* An `accounts.json` or `access.json` that cannot be read is copied to `<name>.damaged-<time>` and left as it is.
  A damaged `accounts.json` is not replaced and no new Owner is made; with a damaged `access.json` only the Owner has
  any rights. Both are reported at start: restore from a backup (or delete `access.json` to get the default groups).

## A reverse proxy in front of the server

The proxy ends HTTPS and passes plain HTTP (or HTTPS) on to the dashboard port. The server must be told, in
`settings.txt` in its data folder:

```
--dashboard-https
--dashboard-proxy 192.168.1.5
```

`--dashboard-proxy` is the address the server sees the proxy connect from; leave the line out when the proxy runs on
the same machine as the server. It does nothing without `--dashboard-https` (the start messages say so). nginx:

```
location / {
    proxy_pass http://<server>:8080;
    proxy_set_header Host $http_host;
    proxy_set_header X-Forwarded-For $remote_addr;
    proxy_set_header X-Forwarded-Proto $scheme;
}
```

All three headers are needed: by default nginx sends its own upstream name as `Host` (the sign-in then fails with
"Wrong origin"), and passes on whatever `X-Forwarded-*` a visitor made up. `$http_host` keeps a port other than 443,
which `$host` drops. The MeshCore session is a WebSocket, so the same `location` also needs
`proxy_http_version 1.1;`, `proxy_set_header Upgrade $http_upgrade;` and `proxy_set_header Connection $connection_upgrade;`
(with the usual `map $http_upgrade $connection_upgrade { default upgrade; '' close; }`).

### Upgrading a server that is behind a proxy

A server from before the accounts and HTTPS took passwords through any proxy. Do this before the upgrade:

1. Back up the data folder.
2. Add the two lines above to `settings.txt` and the headers to nginx.
3. Keep a second way in, and try it first: `https://<server's own address>:8080/` (the port must be reachable), or
   `ssh -L 8080:127.0.0.1:8080 <server>` and then `http://localhost:8080/`.
4. Install the new `maarse-server`, restart it, open the usual address and sign in as `owner` with the old admin
   password.

Without the two lines the sign-in through the proxy is refused and the login page names them.

## The server's own HTTPS

maarse-server answers `https://` on the dashboard port, next to plain HTTP (`maarse-host/src/dashboard_tls.rs`): a
connection that starts with a TLS handshake is served over TLS, anything else as before. No new port or firewall rule.
It is on by default; switch it off with **HTTPS on the dashboard** on the Settings page (`--dashboard-tls off` in
`settings.txt`). The maarse-host web client has no HTTPS.

| Who connects | Over plain HTTP | Over `https://` |
|---|---|---|
| This machine, an SSH tunnel | password accepted | password accepted |
| Another computer | password refused (`https_required`); the login page offers the `https://` address | password accepted, cookie `Secure` |
| Through the trusted proxy | as the proxy reports (`X-Forwarded-Proto`) | the same; a proxy that reports `http` is refused |
| API token (MCP) | works; the trail routes only from this machine or a tunnel | works |

A token with the trail permission is held to the password column for the two trail routes (`403 https_required`).

The connection limits and time limits are the same; the TLS handshake has its own 3 seconds, then the request head.

**Certificate.** Signed by the server's own certificate authority (`hub-feed-ca.pem` in the data folder, shared with the
hub feed, 10 years; browsers list it as "Må:rse backbone CA"). The server certificate (`dashboard-tls-cert.pem`,
1 year) names the host of `--public-addr`, `--hub-feed-host`, a specific `--http` address, the computer's name, its
IPv4 LAN addresses, `localhost`, `127.0.0.1` and `::1`. It is made again at start and within an hour when those change
or less than 30 days are left. "Change" means a name it does not have yet: another order or a name that went away
keeps the certificate (up to 8 earlier names stay in it), so browsers are not warned again, and a new certificate
keeps the private key. The authority itself is never renewed; from a year before its end the start messages say how
many days are left and what to do. An address the server cannot know about (a public IP in front of NAT) is not in it
unless `--public-addr` or `--hub-feed-host` names it: the browser then warns about the name too.

**Removing the browser warning.** A browser warns the first time, because nobody else vouches for the certificate. You
can continue past the warning, or trust the authority once on your own device: download it from
`https://<server>:8080/dashboard-ca.crt` (also linked on the login page) and

* Windows: open the file, **Install certificate**, place it in **Trusted Root Certification Authorities**;
* Mac: open it in Keychain Access and set **Always Trust**;
* Firefox: **Settings, Certificates, View certificates, Authorities, Import**, trust for websites;
* phone: install it as a **CA certificate** in the security settings.

Compare the certificate's SHA-256 fingerprint with the one the server prints at start ("Dashboard HTTPS: ...
fingerprint"), read on the server or through SSH: a download over an untrusted network can be swapped. The authority
has no name limits, so whoever holds `hub-feed-ca-key.pem` can make certificates that a device which trusts it
accepts for any site. Only trust the authority of a server you control.

## Rules the server enforces on edits

Every operation checks the person doing it, not only the gate (`access/store.rs`, `access/tokens.rs`):

| Rule | Code |
| --- | --- |
| Nobody gives a cell, a group copy, a group membership or a token more than they have on that backbone ("all backbones": only what holds everywhere) | `escalation` |
| The Owner group cannot be changed, renamed or deleted; only an Owner gives or takes it | `owner_locked` |
| Nobody changes their own groups | `self_change` |
| Nobody changes a person who has more rights than they have | `escalation` |
| Only an Owner sets the password of, resets the 2FA of or removes an [administrator](#who-only-an-owner-can-take-over), or takes that standing away (groups or matrix) | `admin_locked` |
| There is always an Owner, and an Owner with 2FA when there was one | `last_owner` |
| A group that people have cannot be deleted | `in_use` |
| An API token cannot manage access, make tokens or hold a dangerous row, people, matrix, tokens or audit | `token_cannot`, `dangerous_row` |

The people routes (`access/people.rs`) repeat the rules for every action on another person: nobody does it to themselves
(`self_change`, use My account), nobody touches a person who has more rights on any backbone (`escalation`), only an Owner
touches an Owner (`owner_locked`), a new person never gets more than the maker has, only an Owner changes "require 2FA for
everyone", and the accounts module keeps "always an Owner with 2FA" (`last_owner`). Disabling or removing a person ends their
sessions and removes their API tokens. A password for another person (create, set) is refused over plain HTTP from another
computer (`https_required`, same rule as the sign-in). Every one of these writes an audit entry with before and after (never a
password, secret or recovery code); a refusal is an `access.refused` entry.

Refusals of edits are audit entries (`access.refused`, `access.token.refused`) with the reason.

### Who only an Owner can take over

An **administrator** is a person who, on any backbone (also one that is not connected), has the Owner or Admin group, or
a group with `people` or `access_matrix` at change. An Owner means an Owner of this server. For everyone else:

| Attempt on an administrator by a non-Owner | Answer |
| --- | --- |
| Set a password, reset 2FA | `admin_locked` |
| Remove the person (the login name could then be made again with a new password) | `admin_locked` |
| Take the groups away so that the person is no administrator (then reset) | `admin_locked` |
| Lower a custom group in the matrix with the same effect | `admin_locked` |

Disable, enable, the display name, ending sessions and other group changes follow the ordinary rules: none of them lets
anyone sign in as the person. Login names cannot be changed. A person with the Owner group on any backbone is already
closed to non-Owners for every action (`owner_locked`). `GET /api/access/people` marks administrators with `ownerOnly`;
the page leaves the refused buttons out and says why. Changing one's own password and 2FA (**My account**) and the local
Owner recovery command are not affected. An Admin can still reset people who are not administrators.

## HTTP API

All answers are JSON, `Cache-Control: no-store`. Changes are `POST` with a JSON body (up to 16 KiB).

| Method and path | Row, level | Body or query | Answer |
| --- | --- | --- | --- |
| `GET /api/access/me` | any signed-in person | | own effective levels in plain words, groups, `codeFresh`, `stepUpSeconds` |
| `GET /api/access/catalog` | `access_matrix` view | | the 24 rows (ids, titles, levels, danger, plain texts), levels, backbones |
| `GET /api/access/backbones` | `access_matrix` view | | `local` and connected backbones |
| `GET /api/access/matrix` | `access_matrix` view | | groups with cells and members, and the rows |
| `POST /api/access/cell` | `access_matrix` change | `group`, `row`, `level` | the new matrix |
| `POST /api/access/groups` | `access_matrix` change | `name`, optional `copyOf` | `id` of the new group, the matrix |
| `POST /api/access/groups/rename` | `access_matrix` change | `id`, `name` | the matrix |
| `POST /api/access/groups/delete` | `access_matrix` change | `id` | the matrix |
| `GET /api/access/people` | `people` view | | people with groups (`backbone`, `group`, name), 2FA state, `ownerOnly` |
| `GET /api/access/preview` | `people` view | `account=<id>` or `group=<id>` | "what can this person do", per backbone, in sentences and per row |
| `POST /api/access/people/create` | `people` change | `login`, `display`, `password` (10+ characters), `groups` (ids, given on this backbone) | `id` of the new person |
| `POST /api/access/people/remove` | `people` change | `account` | `ok`; the person's sessions and API tokens end |
| `POST /api/access/people/disable` | `people` change | `account`, `disabled` (true or false) | `ok`; disabling ends sessions and revokes the person's API tokens |
| `POST /api/access/people/rename` | `people` change | `account`, `display` | `ok` |
| `POST /api/access/people/password` | `people` change | `account`, `password` (10+ characters) | `ok`; the person's sessions and remembered browsers end |
| `POST /api/access/people/reset-2fa` | `people` change | `account` | `ok`; the person sets 2FA up again at the next login |
| `POST /api/access/people/require-2fa` | `people` change and Owner | `on` | `ok` |
| `GET /api/access/people/sessions` | `people` view | `account=<id>` | the person's sessions (`id`, `created`, `lastSeen`, `ip`, `agent`, `remembered`) |
| `POST /api/access/people/sessions/end` | `people` change | `account`, `id` (one session) or nothing (all) | `ended` |
| `POST /api/access/assign` | `people` change | `account` (id), `backbone` (`local`, an id or `*`), `groups` (list; empty removes) | the new groups |
| `GET /api/access/tokens` | `api_tokens` view | | tokens without their secret or hash |
| `POST /api/access/tokens` | `api_tokens` change | `name`, `scope` (`read` or `rows`), `rows` (`pages`, `pages:change`), `backbone`, `days` (1 to 365 or none) | `id` and the token, **shown once** |
| `POST /api/access/tokens/revoke` | `api_tokens` change | `id` | `ok` |
| `POST /api/access/tokens/trail` | `api_tokens` change (switching on: `personal_data` too) | `id`, `on` (true or false) | `ok`; the token list shows `trail`, `trailWorks`, `trailBy` |
| `GET /api/audit` | `audit` view | `since_seq`, `from`, `to` (Unix), `actor`, `action` (prefix), `row`, `outcome`, `limit` (1 to 500, default 100) | entries newest first; addresses shortened unless the person has `personal_data` and a fresh code |
| `GET /api/audit/verify` | `audit` view | | `ok`, `entries`, `lastSeq`, `headHash`, `dropped`, or where the chain breaks and why |

### API tokens

Stored by the accounts module (`accounts.json`, SHA-256 only); the policy is `access/tokens.rs`.

* Scope `read`: view of `overview`, `traffic`, `network` and `log`: exactly the six paths of the old read-only token
  (`/api/telemetry`, `/api/debug/snapshot`, `/api/debug/events`, `/api/debug/log`, `/api/service/status`,
  `/api/service/log`). The token "MCP (read only)" made from the old one has this scope.
* Scope `rows`: named rows, `pages` for view and `pages:change` for change.
* A token works on one backbone (`local`, an id, or `*`) and may expire after 1 to 365 days.
* A token never has more than the person who made it has at the moment it is used, and it stops working when that
  person is disabled or removed. This includes the "MCP (read only)" token.

#### The trail permission of a token

One permission is not a row: a token may be allowed to search the [traffic trail](trail.md#for-programs-the-mcp-tools-trail_search-and-trail_summary).
It is off for every token, is decided per token by someone who may see personal data, reaches only
`/api/trail/agent/…`, gives answers with shortened IP addresses and writes an audit entry at every use. The
`personal_data` row itself can still not be given to a token. It is stored as `trail_by` (who allowed it) on the
token in `accounts.json`. One trail search of a token runs at a time and each token gets 30 a minute (`429`
otherwise). In the audit log the searches of one token on one route are one `trail.token_use` entry per 15 minutes: the
first with its search text, the rest as a count (`audit.folded`, written with the next entry after the 15 minutes).

## Where the data is

| File | Holds |
| --- | --- |
| `access.json` | the groups and their cells (not who has them: that is `accounts.json`). An edited file is repaired on read (the Owner group is always whole); a file that cannot be read is set aside and gives only the Owner rights until it is restored |
| `audit.jsonl`, `audit.anchor.json` | the audit log and its chain anchor; never touched by "Erase data" (`audit::PROTECTED_FILES`) |

## Audit log

* One JSON line per entry: `seq`, `ts`, `prev`, `actor`, `via`, `ip`, `action`, `row`, `target`, `before`, `after`,
  `outcome` (`ok`, `allowed`, `denied`, `failed`), `note`. `prev` is the SHA-256 (hex) of the previous line as stored.
  Values over 4 KB are cut. Passwords, tokens, secrets and recovery codes are never written.
* Failures and refusals cannot push the rest out: the same one again within 15 minutes is counted, not written
  (`audit.folded`), and at most 50 are written a day (`audit.over_limit`). A login name nobody has is logged as
  `unknown name`.
* Lines found cut off when the server starts are recorded as `audit.gap`, and `verify` keeps failing on them.
* Kept 1 year and at most 20 MB. When a limit is passed the oldest lines are dropped (down to 90 % of the size cap),
  the first kept line's `prev` becomes the anchor in `audit.anchor.json`, and the trim itself is an entry
  (`audit.trim`).
* `verify` finds a changed, removed, inserted, swapped or appended line, and lines cut off the end. It cannot
  tell a forged log from a real one when someone rewrites both files: copy `headHash` somewhere else to pin a state.
