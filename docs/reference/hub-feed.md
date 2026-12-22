# Hub feed: how another dashboard sees and controls a backbone

> **Type:** reference · **Status:** backbone side (3A), hub side (3B) and commands from the hub dashboard (3C) built
> 2026-12-22, tested with two local servers; not reviewed by the adversarial reviewer (3R), not deployed. Source of
> truth: `maarse-host/src/hubs/` (the backbone that is seen) and `maarse-host/src/hub/` (the hub). Design:
> [dashboard concept](../maybe/dashboard-concept.md#several-backbones-in-one-dashboard), decisions:
> [ADR draft](../maybe/adr-draft-dashboard-accounts-and-backbones.md).

A **hub** is a `maarse-server` whose dashboard shows other backbones. The backbone that is seen offers a separate TLS
port. This page is what the backbone does and the hub follows exactly; [The hub side](#the-hub-side) is at the end.

## Setting and port

| Setting | Meaning | Default |
| --- | --- | --- |
| `--hub-feed <addr:port>` | where hubs connect; the word `off` switches the feed off | `0.0.0.0:4344` |
| `--hub-feed-host <name>` | the address a pairing code tells hubs to use (the dashboard page may send its own `host`) | none |

The port opens only when a pairing code is made or a hub is already paired (at start). Nothing listens before that.
The port speaks HTTP/1.1 over TLS 1.2 or 1.3, one request per connection (`Connection: close`), JSON bodies, at most 80 KB.

## Certificates and the pin

* The server has its own small certificate authority for this port: `hub-feed-ca.pem` and `hub-feed-ca-key.pem` in the
  data folder (apart from the MeshCore gateway authority), and a server certificate `hub-feed-cert.pem` for the host
  names used so far (at most 8, listed in `hub-feed-hosts.txt`), valid one year, renewed 30 days before it ends.
* The **pin** is the SHA-256 of the DER of the server certificate, 64 hex digits.
* A hub trusts exactly that certificate when it pairs (pin check, no authority needed). The pairing answer carries the
  authority certificate (`ca`, PEM). From then on the hub trusts that authority and checks the host name, so a renewed
  or re-issued server certificate does not break a paired hub.

## Pairing code

Made on the backbone (dashboard: Backbones, "Let a hub see this backbone"). Shown once. Valid 15 minutes, one use,
revocable, one pending code at a time (a new one replaces the old).

```
MHUB1;<host>;<port>;<secret>;<pin>;<node address>;<name>
```

| Field | Content |
| --- | --- |
| `host` | DNS name or IP address the hub connects to (also in the certificate) |
| `port` | the feed port |
| `secret` | 32 hex digits (128 bit), single use; the backbone keeps only its SHA-256 |
| `pin` | 64 hex digits, the certificate pin |
| `node address` | this backbone's node address, 32 hex digits |
| `name` | how this backbone is named to the hub, letters, digits, space, `.`, `-`, `_`, at most 32 |

A wrong secret never cancels the pending code. After 5 wrong secrets from one address (IPv6: one /64) that address gets
`429 throttled` for 15 minutes, also with the right secret; other addresses are not affected.

## Requests

All answers are JSON. Failures: `{"ok": false, "code": "...", "message": "..."}`.

| Request | Auth | What |
| --- | --- | --- |
| `POST /hub/v1/pair` | the secret | body `{"secret", "hubKey", "hubName"}`; `hubKey` is the hub's Ed25519 public key, 64 hex digits; `hubName` letters, digits, space, `.-_`, at most 32. Answer `200 {"ok": true, "credential", "token", "ceiling": "read", "ca", "backbone": {"name", "address", "key", "version"}}`. `key` is the backbone's Ed25519 public key (64 hex digits) that signs everything below. Refused: `403 pairing_refused` (wrong, used or expired, one answer for all), `429 throttled` (see Pairing code), `400 bad_request`, `409 cannot_pair` (hub key already connected, or 16 hubs) |
| `GET /hub/v1/feed?since=<t>` | Bearer | the signed feed, see below |
| `POST /hub/v1/command` | Bearer | one signed command, see below |
| `POST /hub/v1/read` | Bearer | one on-demand read, see [Reads](#reads) |
| `POST /hub/v1/lower` | Bearer | the hub lowers its own ceiling to read only. `{"ok": true, "ceiling": "read"}` |
| `POST /hub/v1/disconnect` | Bearer | the hub removes itself (same as a revoke from this side) |

`Authorization: Bearer <token>`. The `token` is `h<8 hex>.<64 hex>`; its first part is the credential id. The backbone
stores only its SHA-256. A wrong token: `401 bad_credential`; a token this side revoked: `401 revoked` (the hub shows
"nj02 has stopped letting this hub see it"); 20 wrong tokens a minute from one address: `429 throttled`.

### Signed envelope

Every answer of `/feed` and `/command` is:

```json
{"payload": "<JSON text>", "sig": "<128 hex>", "signer": "<64 hex>"}
```

`payload` is a string holding the exact JSON text. `sig` is an Ed25519 signature (strict verification) over the bytes
`domain + payload`, where `domain` is `maarse/hub-feed/v1\n` for the feed and `maarse/hub-reply/v1\n` for the answer to a
command. `signer` must equal the `key` of the pairing answer; the hub verifies, then parses `payload`. Nothing is
re-serialised, so there is no canonical form to agree on. Keep the envelope as evidence ("signed by 4e41...").

### The feed payload

`GET /hub/v1/feed?since=<t>` where `t` is the `cursor` of the last answer (0 or missing: everything the backbone keeps,
24 hours per minute). Needs ceiling read only or higher; ceiling `none` gets `403 ceiling`.

```
v: 1, kind: "maarse-hub-feed", time, credential, since, cursor
backbone:  {name, address, version, uptimeS, startedAt}
ceiling:   {level: "read"|"settings"|"restart_firmware"|"everything", until: unix seconds | null}
typeNames: [packet type names, index = position in byType]
series:    [{t, rx, tx, rxBytes, txBytes, byType[], unique, delivered, forwarded, dataSeen, acksMatched, routesFound,
             announces, dht, mail, invalid, snrSum, snrN, radioRx, backboneRx, nodes}]   minutes with t > since, oldest first
links:     [{name, kind, up, server, peerTag, lastPacket, first, rx[], tx[], rxPackets, txPackets, rxBytes, txBytes}]
counts:    {nodesHeard, nodesLastHour, repeatersSeen, destinations, pagesServed, linksKnown, modems}
delivery:  {dataSeen, dataAcked, latencyP50, latencyP90, routeSearches, routesFound}
mailOps:   {operation: count}
modems:    [{name, lastSeen}]
gateways:  [{id, name, up, workerUp, since, radioTime, radioFresh, limitPercent}]
alarms:    [{kind: "gateway_down"|"worker_down", text, id}]
```

* `cursor` is the largest `t` sent (the old `since` when nothing is new). Times are unix seconds; `t` is the start of
  a minute.
* `counts.nodesLastHour`: nodes last heard within 3600 s (`nodesHeard` is all in the node table). `linksKnown` is the
  number of link names the backbone has counted, not the number of lines sent.
* `gateways[].limitPercent`: the radio time limit of the gateway (`radio.limitPercent`, else 10).
* **Links.** An incoming connection (`tcp in`, `wifi-modem`) loses its port in the name; all links with the same
  shortened name and kind are one line, counters added, `first` the smallest, `lastPacket` the largest. Only lines that
  are up or had a packet in the last 24 h, at most 100, up first, then newest.
  * `up`: the link is connected now (it is in the host's snapshot). Without a snapshot: a packet in the last 120 s.
  * `server`: the other end says it is a `maarse-server` (`true`), a computer or phone (`false`), or not known (`null`).
  * `peerTag`: only for `tcp out <endpoint>` with exactly one entry of the backbone table at that endpoint: the first
    16 hex digits of SHA-256 over `maarse/peer/v1\n` and the 16 address bytes. Otherwise `null`, also when the links of
    one line differ. A hub can recognise a backbone whose address it knows; the address itself is not sent.
* **Never in the feed** (the test `the_feed_contains_no_forbidden_fields` scans a feed built from planted data): full IP
  addresses (shortened to `a.b.c.x`, IPv6 to `ipv6:x`, also inside link and gateway names), the node table and node
  addresses, positions, journeys, the trail, live traffic, page paths, per-person radio time, message text, keys.
* The set of top-level fields is fixed by a test; a new field needs a code and a test change.

### Command

`POST /hub/v1/command`, body `{"command": "<JSON text>", "sig": "<128 hex>"}`. `sig` is the hub's Ed25519 signature
over the bytes `maarse/hub-command/v1\n` + the exact `command` text. The text is JSON:

```json
{"v": 1, "hub": "<credential id>", "backbone": "<node address of the target>", "nonce": "<8-64 letters and digits>",
 "ts": 1766400000, "action": "settings.set", "args": {"text": "--tun\n"},
 "user": {"id": "<person id on the hub>", "name": "morgan"}}
```

Checks, in this order (the first that fails answers; every command that passes the signature is audited, also refusals):

| Check | Failure |
| --- | --- |
| body at most 70 KB, JSON, `command` and `sig` present | `413 too_large`, `400 bad_request` |
| `v` is 1, `hub` equals the credential, `backbone` equals this node address | `400 wrong_target` |
| `ts` within 60 s of now, either way | `403 stale` |
| signature valid for the stored hub key | `403 bad_signature` |
| `nonce` never used for this credential in the last 3 minutes (kept on disk, so a restart does not forget); at most 30 commands a minute | `403 replay`, `429 rate` |
| `user.id` and `user.name` present | `400 bad_request` |
| action known | `400 unknown_action` |
| **ceiling** of this hub (as it is now, a time limit counts) allows the class | `403 ceiling` with `ceiling`, `needs`, `class` and a sentence naming this backbone |
| `settings.set` and `gateway.config` below `everything` touch only harmless options (see Ceiling) | `403 protected_option` with `ceiling`, `needs: "everything"` and the option in the sentence |
| the action itself | the executor's status and message, `code: "failed"` |

Actions and classes (the class is checked against the ceiling; the ceiling levels are `none` < `read` < `settings` <
`restart_firmware` < `everything`):

| Action | `args` | Class | Needs ceiling | Does |
| --- | --- | --- | --- | --- |
| `settings.set` | `{"text"}` (whole `settings.txt`, at most 64 KB) | settings | `settings` | saves as the dashboard does, then restarts the server; below `everything` only harmless options change |
| `gateway.config` | `{"gateway": "g1", "values": {...}, "trial": bool}` | settings | `settings` | the gateway settings route (`PUT .../config`); below `everything` only harmless radio fields |
| `restart` | `{}` | restart and firmware | `restart_firmware` | restarts the server after the answer |
| `radio.firmware` | `{"op": "check"|"update"|"confirm"|"stop", ...}` | restart and firmware | `restart_firmware` | the radio firmware routes |
| `gateway.firmware` | `{"gateway", "op": "check"|"update"|"keep"|"revert"|"stop", ...}` | restart and firmware | `restart_firmware` | the gateway firmware routes |
| `gateway.terminal` | `{"gateway", "command"}` | terminal | `everything` | one line on the gateway terminal (the same deny list as the dashboard) |

The reply is a signed envelope (domain `maarse/hub-reply/v1\n`) whose payload is
`{"v": 1, "kind": "maarse-hub-reply", "hub", "time", "nonce", "ok", "action", "result"}` or, on failure,
`{..., "ok": false, "code", "message"}`; it repeats the `nonce` of the command so the hub can tie answer to request.
Hubs must send times from a clock that is right within a few seconds.

## Reads

What a hub asks for while a person has a page open (source: `maarse-host/src/hubs/read.rs`). Ceiling read only is
enough. Body, at most 4 KB: `{"v": 1, "table": "nodes"|"journeys"|"events", "nonce": "<8-64 letters and digits>",
"args": {}}`. Refused, unsigned, in this order: `401`/`429` as for the feed, `403 ceiling`, `429 rate` (60 reads a
minute and 2 at once per credential), `413 too_large`, `400 bad_request`, `400 unknown_table`, `400 bad_args` (nothing is
silently corrected).

| Table | Args (default) |
| --- | --- |
| `nodes` | `within` 3600, 86400, 604800 or 0 = ever (86400); `q` at most 40 characters, searched only in the sent `id`, `name`, `role`; `limit` 1-1000 (500) |
| `journeys` | `within` 3600, 21600 or 86400 (86400); `open` (false); `limit` 1-200 (100) |
| `events` | `session`, `since` from the last answer (another session counts as 0); `limit` 1-300 (300); with `since` 0 the newest 200 |

The answer is a [signed envelope](#signed-envelope) with the domain `maarse/hub-read/v1\n` and the payload `{v: 1, kind:
"maarse-hub-read", table, credential, nonce, time, total, matched, truncated, items}`, for `events` also `session`,
`next`, `skipped`. It is at most 512 KB (the oldest items are dropped). Audit: `remote.read`, at most once per hub,
table and hour.

**What may leave** (an allow list; a short address is the first 8 hex digits, and every text loses network addresses and
long hex runs):

| Table | Fields |
| --- | --- |
| `nodes` | `id` (short), `name`, `role`, `mobile`, `postOffice`, `hearsRepeater`, `firstSeen`, `lastSeen`, `announces`, `lastHops`, `minHops`, `via`, `snr`, `batteryMv`, `extPower` |
| `journeys` | `id`, `to` (short), `first`, `last`, `done`, `steps[]` (`t`, `what`, `hops`, `path`, `note`, `links[]`) |
| `events` | `seq`, `wall`, `kind` and, per kind, packet facts (`ptype`, `hops`, `dest` short, `path`, `region`, `size`, `pid`, `flood`, `channel` only `public`, `snr`, `link`/`links`), `outcome`, router `action`, mail `op`/`recipient`/`waiting`, dht `op`/`after_ms` |

Kinds that leave: `rx`, `tx`, `outcome`, `router`, `mail`, `dht`. A link is `{kind, name, peerTag}` (`name` only for
radio and trunk links). Never: message text, keys, full addresses, IP addresses or host names, positions, antenna or
power details, the trail, page paths, the block list.

## Ceiling

Per credential, stored on this backbone only: `none`, `read` (default), `settings`, `restart_firmware`, `everything`.
A raise is made on this backbone's dashboard by a person with `change` on the row `backbones` **and** on the matching
remote row (`remote_settings`, `remote_restart_firmware`, `remote_terminal`), after a fresh 2FA code, and lasts `1h`
(default), `1d` or `until_lowered`. A raise that runs out lowers itself to `read` (an audit entry says so). Lowering
needs no extra right and works at once, from either side (`POST /hub/v1/lower` or the dashboard). Revoking removes the
hub from the next request on; the record stays, marked revoked, so the hub is told why.

What the levels let a hub do, in plain words:

| Level (shown as) | Allows |
| --- | --- |
| `none` (No reading) | nothing: no numbers and no reads |
| `read` (Read only) | numbers (traffic, delivery, gateway health, alarms), the list of links (shortened network addresses), and on demand the names and short addresses of nodes, message journeys and live traffic ([reads](#reads)). Never message text, keys, positions or full IP addresses. Every higher level includes this |
| `settings` (Harmless settings) | the harmless options below, and the harmless radio fields of the MeshCore gateways |
| `restart_firmware` (Harmless settings, restart and firmware) | the same, restart, and firmware of radios and gateways |
| `everything` (Everything, also the terminal) | every option of this server, also security and access, and the gateway terminal |

**Harmless options** (`HARMLESS_SWITCHES` and `HARMLESS_VALUES` in `hubs/commands.rs`; deny by default, so a new option
needs `everything` until it is added there): `--no-browser`, `--no-previews`, `--no-bordercast`, `--send-every`,
`--kiss-txdelay`, `--kiss-persist`, `--kiss-slottime`. Below `everything` a `settings.set` is not a replacement of the
file: these options become what the command says (left out = default), every other line stays as it is, also when the
command leaves it out, and a command that sets another option to something else than what is stored is refused as a
whole (`protected_option`). A switch with a value is refused.

**Harmless gateway fields** (`HARMLESS_GATEWAY_KEYS`, same rule: deny by default): `tx`, `rxdelay`, `txdelay`,
`direct.txdelay`, `advert.interval`, `flood.advert.interval`, `loop.detect`, `agc.reset.interval`, `radio.rxgain`,
`radio.fem.rxgain`, `display.timeout`. A `gateway.config` below `everything` that names any other key, also beside a
harmless one, is refused as a whole (`protected_option`). That covers Wi-Fi, the server tunnel, MQTT, the time server,
passwords and PINs, the settings API, remote firmware update, radio settings by the server, and also `radio`
(frequency and modulation), `regions` and `repeat`, which can cut the repeater off from its network.

## Dashboard routes (this backbone's own dashboard)

Handled by `maarse-host/src/hubs/api.rs`, in the permission table (`access/routes.rs`), every change audited with
before and after by the handler.

| Route | Row, level | Body and answer |
| --- | --- | --- |
| `GET /api/backbones/hubs` | `backbones` view | `{enabled, bind, port, defaultPort, address, key, publicHost, hubs[], pending, ceilings[], durations, defaultDuration, pairingMinutes}`; a hub is `{id, name, label, state: active|revoked, keyFingerprint, created, createdBy, ceiling, effectiveCeiling, until, lastSeen, lastAddress, lastCommand, revoked}`; `pending` is `{expires, label, madeBy}` (never the secret); `ceilings[]` says per level whether this person `mayRaise` it |
| `POST /api/backbones/pairing` | `backbones` change (2FA code) | `{"name", "host"}` gives `{ok, code, expires, shownOnce: true}` |
| `POST /api/backbones/pairing/cancel` | `backbones` change | cancels the pending code |
| `POST /api/backbones/hubs/ceiling` | `backbones` change (2FA code) | `{"id", "level", "duration"}`; above `read` needs `change` on the matching remote row, else `403 escalation` |
| `POST /api/backbones/hubs/revoke` | `backbones` change (2FA code) | `{"id"}` |

## Files in the data folder

`hub-credentials.json` (hub keys, token hashes, ceilings, command nonces; private), `hub-feed-ca.pem`,
`hub-feed-ca-key.pem` (private), `hub-feed-cert.pem`, `hub-feed-key.pem` (private), `hub-feed-hosts.txt`,
`hub-feed-cert-expires.txt`. Part of the backup. The signing key is the node's `identity.key` (its Ed25519 half).

## Audit entries written here

`backbones.pairing.create`, `.pairing.cancel`, `.pairing.failed`, `backbones.hub.paired`, `.hub.ceiling`,
`.hub.ceiling.expired`, `.hub.ceiling.lowered`, `.hub.revoke`, `.hub.disconnected`, `remote.<action>` (actor
`hub <hub name> states this was <person>`: only the hub's key is proven here, the name is the hub's claim; row `remote_*`, outcome ok, failed or denied), `remote.refused` (bad signature, replay).
Settings texts and terminal lines are masked before they reach the chain; the pairing secret and tokens never do.

## The hub side

Dashboard: Backbones, "Connect a backbone" (paste the code, check address and fingerprint, name it). The same page has
the other direction: "Let a hub see this server" (code shown once, as text and QR), cancel, the ceiling with its
duration, and revoke.

**Pulling.** Every backbone is pulled each 60 s (`since` = the newest stored minute less 120 s). After a failure the
hub waits 20, 40, 80, 160 and then 300 s; after a refusal (revoked, ceiling none, too old) 300 s. A feed is stored only
if the signer equals the key pinned at pairing, the signature holds, the credential and the node address match and the
version is at least 0.9.51. The last accepted envelope is kept as evidence.

| State shown | When |
| --- | --- |
| Connecting | no feed yet |
| Connected | last feed under 2 minutes ago |
| Late | 2 to 10 minutes |
| Not reached | 10 minutes or more (with the reason, when known) |
| Access withdrawn | `401` |
| Paused | `403 ceiling` (the ceiling is none) |
| Needs the newest version | the feed version or program version is older |

**History.** One row per received minute for 7 days, then one per 10 minutes up to 90 days; all backbones together at
most 500 MB (the oldest day goes first). A minute that was not received has no row, so graphs show a gap and never a
zero. Files: `hub-history/<id>.fine`, `.coarse` (checksummed records) and `<id>.last.json`. Disconnecting deletes them.

Two values that are only known "now" are stored in the newest minute of each feed: `nodesHour` (`counts.nodesLastHour`)
and `radio` (the highest `radioTime.percent / limitPercent` of the gateways with `radioFresh`, in percent times 100).
Not known is `null`, never zero; a minute that is received again keeps them. Packet types per minute (`byType`) are
kept in memory only, for 24 hours; the first pull after a start asks 24 hours back to fill them again.

**This server** is a backbone of its own hub, with the id `local`: each minute the hub builds the same feed from the
running program (no network, no signature) and stores it like a pulled one (`hub-history/local.*`, under the same
500 MB). It is not one of `backbones[]` in the list but the field `local` (same shape; `host`, `port`, `key`, `ceiling`
and `evidence` are `null`). It cannot be renamed, disconnected, retried or commanded (`404 no_backbone`).

**Stored secrets.** `hub-backbones.json` holds the connections; the bearer tokens and the hub's Ed25519 seed are sealed
with ChaCha20-Poly1305 under `hub-vault.key` in the same folder. That protects a copied list, not a copied folder:
whoever can read the data folder or a backup of it holds the live credentials to every connected backbone and can send
commands up to each ceiling. A damaged `hub-vault.key` is not overwritten: it and `hub-backbones.json` are kept as
`*.damaged` and the start log says so.

**Where a code may point.** Any host the server can reach, private networks and loopback included. Link-local and cloud
metadata addresses are never connected to (checked on the resolved address). Refused, timed out, unreachable, unknown
name, blocked and "not TLS" all give the same `unreachable` answer; only a TLS server with another certificate is told
apart (`pin`). How long the answer takes can still differ.

**Dashboard routes** (`maarse-host/src/hub/api.rs`, row `backbones`; `connect`, `rename` and `disconnect` are audited as
`hub.*`):

The level is needed on this server **and** on the backbone concerned: the lists, series and graph hold only backbones
the person has `backbones` view on (an unknown one and one they may not see both answer `404`), and rename and
disconnect need `backbones` change there. A group on this server only shows no connected backbone; a group on "all
backbones" shows every one, also new ones. `connect` needs change on this server and answers `visibleToYou`.

| Route | Level | What |
| --- | --- | --- |
| `GET /api/connected/backbones` | view | list with state, last seen, ceiling, counts, `now`, `maySee`, `mayManage` and `mayAsk` (per action); this server in `local` |
| `GET /api/connected/series?backbone=<id or all>&minutes=<n>` | view + `overview` | minute rows (10-minute rows beyond 2 days), per backbone and summed, with gaps; `byType` and `typeNames` only for one backbone and at most 1440 minutes |
| `GET /api/connected/overview?minutes=<n>` | view + `overview` | the overview graphs of every backbone, `local` first |
| `GET /api/connected/graph` | view + `overview` | link graph: nodes and edges |
| `POST /api/connected/inspect` | view | reads a pairing code, no network |
| `POST /api/connected/retry` | view | pull now |
| `POST /api/connected/connect` | change | `{"code", "name"}` |
| `POST /api/connected/rename` | change | `{"id", "name"}` |
| `POST /api/connected/disconnect` | change | `{"id"}`; tells the backbone and deletes the history |
| `POST /api/connected/command` | see below | `{"id", "action", "args"}`; one command to one backbone |
| `POST /api/connected/read` | view + `network` or `traffic` | one on-demand read ([below](#reads-on-demand-from-the-hub)) |

"View + `overview`": a backbone is only in the answer when the person has `backbones` view **and** `overview` view on it
(also for `local`). In the list, `now`, `counts`, `delivery`, `alarms` and `gateways` of a backbone (and of `local`) are
`null` without `overview` view on it; state, version, ceiling and the other details of the connection stay. One
exception: a person who may control a gateway there (`mayAsk` of `gateway.config`, `.firmware` or `.terminal`) gets
`gateways` as `{list: [{id, name}]}`, without totals or health.

`now` is `{packetsPerMin, linksUp, serversLinked, computersLinked}`: packets in and out per minute over the 5 minutes
before the newest stored minute, and the links of the last feed that are up (all, to servers, from computers). `null`
when not known. `maySee` is `{overview, network, traffic}`.

`links` is in a connected backbone's entry (not in `local`) only for a person with `overview` **and** `network` view on
it: at most 100 entries of the last feed's `links`, each `{name, kind, up, server, lastPacket, rxPackets, txPackets,
rxPerMin, txPerMin}` (the rates from the last two answers, `null` until there are two). `peerTag`, byte counts, counts
per packet type and `first` are not passed on. It is `null` without a feed and when the backbone has withdrawn or paused
the access or is too old; a backbone that is not reached keeps the last ones.

**Overview graphs.** `minutes` is 60, 360, 1440, 10080 or 43200 (else `400`). The answer is
`{now, from, to, step, deliveryStep, backbones: [{id, name, local, state, historyFrom, points: [[t, packetsPerMin,
nodesHour, radio]], delivery: [[t, percent, messagesSeen]]}]}`. Steps in seconds: 60, 300, 900, 7200, 28800 for points and
900, 900, 900, 7200, 28800 for delivery. The unfinished minute is left out, a bucket without rows is not sent, and
`packetsPerMin` divides by the minutes that were received, not by the step. `radio` is percent of the allowed limit.

**Link graph.** A link of kind `backbone` leads to, first rule that fits: the backbone whose address gives the link's
`peerTag`; else, unless `server` is false, the only other backbone whose shortened host or name fits the link name; else
a hollow circle, only for `server: true` or an outgoing link with `server` null. Computers (`server: false`) are only
counted (`computers` on the node). Several links between the same two are one edge (rates added, up when any is up);
`stale` is true when an end is not `ok` or `slow`. A backbone the person may not see is a hollow circle named only by
the shortened address in the other side's link.

An incoming link (`tcp in`) has no tag, and its shortened address need not fit the name the hub knows the dialler by.
When a backbone has exactly one incoming server line that no rule names, and other backbones report an outgoing link to
it that no incoming line accounts for, the line is theirs: with one such dialler it is that end's report of the edge,
with several it draws nothing (their own reports draw the edges). With two or more unnamed lines nothing is guessed. A
server outside the dashboard behind the same shortened address is part of the same line and cannot be told apart. This
uses only what the feed already carries.

The overview and series routes are what the dashboard's Overview draws ([design](../maybe/dashboard-4a-design.md), package P5); the graph route has no page yet (package P6).

### Reads on demand from the hub

`POST /api/connected/read`, body `{"id", "table", "args"}` (source: `maarse-host/src/hub/read.rs`). `table` is `nodes`,
`journeys` or `events`; `args` are those of the backbone's `POST /hub/v1/read`. The dashboard's Live page asks for `events` every 3 s per backbone (only while the page is open, visible and not
paused) and Journeys asks for `journeys` every 10 s.

Checks, in this order: an API token `403 token_cannot`; unknown table `400 unknown_table`; without `backbones` view on
**that** backbone `404 no_backbone` (also for `local` and an unknown id); without the table's row there `403 forbidden`
(`nodes`: `network` view; `journeys`, `events`: `traffic` view); arguments `400 bad_args`. The groups on the hub itself
do not count, and the rights are asked again before a kept answer is given. A read is not audited on the hub.

Answer (`200`): `{ok: true, id, table, fetched, ageS, stale, problem: {code, message} | null, total, matched,
truncated, items}`, for `events` also `session`, `next`, `skipped`; or `{ok: false, id, table, code, message}`.

| State of the backbone | Answer |
| --- | --- |
| `revoked`, `paused`, `too_old`, `connecting` | no request; `ok: false` with the state as `code`, and nothing kept |
| `not_reached` | no request; the kept answer with `stale: true`, else `ok: false` |
| `ok`, `slow` | a fresh kept answer (nodes 30 s, journeys 10 s, events 3 s), else one request |

* One request at a time per backbone (4 s to connect, 10 s for the answer). People asking the same get the same
  answer or the same failure; at most 4 wait, then and after 14 s of waiting `code: "busy"`.
* The answer counts only if the key pinned at pairing signed it and it repeats `kind`, `table`, `credential` and
  `nonce`. Every item goes through the backbone's own allow list again.
* A failed request gives the kept answer with `stale: true` and `problem`, else `ok: false`. `401` or `403 ceiling`
  empties what was kept, answers `revoked` or `paused` and makes the next pull due at once.
* **Kept in memory only, never written to disk:** at most 8 answers per backbone and one ring of 1 000 events, shared
  by everybody who may see them; dropped after 10 minutes without a reader, on disconnect, and when the backbone
  refuses (`revoked`, `paused`, `too_old`).
* Events: the hub asks from where its ring ends and serves each person from their own `since`. Without a point the
  newest 200; otherwise at most `limit`, and `skipped` counts what is newer than `since` and not sent (approximate
  when events have left a ring: it then counts numbers of every kind). Another `session` starts from the beginning.

### Commands from the hub

Source: `maarse-host/src/hub/commands.rs`; the controls are in the "Remote control" segment of a backbone.

**The first key** (this hub): a signed-in person (never an API token) whose groups **on that backbone** give `backbones`
view, *change* on the function row and *change* on the remote row, with a 2FA code from the last 10 minutes
(`403 step_up_required`).

| Action | Function row | Remote row |
| --- | --- | --- |
| `settings.set` | `server_settings` | `remote_settings` |
| `gateway.config` | `gateway_terminal` | `remote_settings` |
| `restart` | `server_settings` | `remote_restart_firmware` |
| `radio.firmware` | `radio_firmware` | `remote_restart_firmware` |
| `gateway.firmware` | `gateway_firmware` | `remote_restart_firmware` |
| `gateway.terminal` | `gateway_terminal` | `remote_terminal` |

**The second key** is the ceiling, checked by the backbone alone. The page greys a button out when the last reported
ceiling is too low, but the hub does not refuse for it.

The hub makes a new random nonce and takes the time from its own clock. It accepts a signed reply only when the pinned
key signed it and it repeats the command's `nonce` and `hub`; an unsigned answer only counts as a refusal. Once the
first key has passed, the route answers `200` with `outcome`:

| `outcome` | Meaning |
| --- | --- |
| `done` | the backbone accepted it (`result`); a restart or an update may still be under way |
| `refused` | the backbone said no: `code`, `message`, and for the ceiling `ceiling` and `needs` |
| `not_sent` | it could not be reached (no TLS connection was made); nothing was done |
| `unknown` | no usable answer (timeout, broken or wrong reply): it may or may not have been done |

This server's audit log gets `hub.command.<action>` before sending (`allowed`; nothing is sent if it cannot be written),
then the outcome (`ok`, `denied`, `failed`), and `denied` for a refusal by the first key, with the person's login and the
values masked as on the backbone. The person's id and login go to the backbone in `user`.

The hub cannot read a backbone's settings, radios or gateway schema, and sees no progress of an update: `settings.set`
sends the whole file blind (below `everything` only its harmless options count), a gateway setting is typed by name, and the radios are listed only by the answer to
`radio.firmware` `check`.

**Test with two servers:** the header of `tools/dashboard_backbones_test.mjs` (connecting) and
`tools/dashboard_remote_test.mjs` (commands; it starts both servers itself).
