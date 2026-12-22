# Trail (compact event history on a server)

> **Type:** reference · **Status:** step 1 built 2026-12-21 (recording, search function and admin route), the
> dashboard page Traffic, Trail built 2026-12-22 (not deployed); the MCP tools `trail_search` and `trail_summary` built 2026-12-22 (not deployed). Source: `maarse-host/src/trail.rs`, the stored event in
> `maarse-host/src/node.rs` (`store_mail_local`). Plan: `docs/maybe/tracker-plan.md`.

The trail answers one question for the administrator of a server such as nj01: "mail for this address keeps
arriving: from which link, how often, since when?". It finds the **link or device that handed a packet in**, never
the person. Message text, keys and the identity of the sender are never written (the sender is inside the
encrypted message).

## The page (Traffic, Trail; Danish "Spor")

Search by address, name, packet id or IP, for the last 24 hours or 14 days. It shows how often the traffic came in,
one row per delivering link, bars per hour or per day, how it arrived (radio or internet, hops, the route this server
last used, the node's position when it shares one), what waits in the post office and the events, newest first.
It needs the `personal_data` row and a fresh code ([dashboard access](dashboard-access.md)). Lists show public IP
addresses shortened; the full link, the addresses and the raw event are only under Details of one event. The browser
keeps up to six recent searches, never one that contains an IP address.

## Clear the trail

A red button at the bottom of the page, shown to a person with `erase` change (it does not need `personal_data`). The
dialog names what goes and what follows; the server then asks for a fresh 2FA code and `POST /api/trail/clear`
removes every `trail-*.jsonl` file, the sums not written yet, and the searching of older events still in the memory
ring. The audit log gets `trail.clear` with the number of days, events and bytes (never contents). The browser's
recent searches are forgotten. Recording goes on afterwards, so new events appear at once. **Not removed:** waiting
mail (including the link stored with each letter in `mailbox.bin`), the raw journal `traffic.jsonl` /
`traffic.1.jsonl` and the live traffic view (a few hours), telemetry and the audit log. A file that cannot be removed
gives an error and a `failed` audit entry; other files may already be gone.

## Where it is

| What | Where |
| --- | --- |
| Daily files | `trail-YYYYMMDD.jsonl` in the data folder (UTC day), one JSON object per line, append only |
| Retention | 14 days (today and the 13 days before); older files are deleted when a day starts and when the server starts |
| Size cap | 64 MB in total; when it is passed the oldest day is deleted first, today's file is never deleted. If today alone passes the cap, new lines are dropped until the next check (every 1000 lines) |
| Who runs it | a server (`--backbone`) only. Phones and PCs keep only the ring and the journal |
| Who can read it | whoever can read the data folder; over HTTP only the dashboard login (see below) |

The owner can delete the files at any time; the server starts a new trail without them.

## Safety

* Recording never blocks packet handling: the node hands a small value to a bounded queue (16 384 events) and a
  writer thread owns the files. A full queue, a full disk, a missing folder or a corrupt line drops events (counted
  in `dropped` in the search answer) and never stops the server; the writer tries a failing file again after 30 s.
* Reading takes no lock the writer needs: a search reads the files (read only) and a copy of the ring.
* Nothing is sent over the network.

## What is recorded

One line per interesting event, only header fields:

| Source | Lines |
| --- | --- |
| Mail (`kind` mail) | every event: `stored` (a letter was stored, with the link it came in on), `delivered`, `deliver waiting mail` |
| `Deposit` packets in and out | one line each (with the packet id, so a deposit can be tied to the letter it carried) |
| `PathRequest`, `Data`, `MailSync`, `Carry`, `Datagram` in and out | **summed**: one line per 5 minutes, link and destination, with the count `n` and the time of the last one `e` |

Not recorded: announces, hellos, acknowledgements, route answers (`PathResponse`), fragments, channel messages,
router decisions, DHT events. They stay in the ring and the raw journal as before.

### Line format

Keys that have no value are left out. Times are Unix milliseconds.

| Key | Meaning |
| --- | --- |
| `w` | time of the event (first one of a summed line) |
| `e` | time of the last event of a summed line |
| `k` | `rx` (in), `tx` (out) or `mail` |
| `p` | packet type (`rx`, `tx`) |
| `op` | mail operation (`mail`) |
| `d` | destination address, 32 hex digits (`rx`, `tx`) |
| `r` | recipient address (`mail`) |
| `pid` | packet id; for `stored` the id of the deposit packet that carried the letter, so it equals `pid` of the `rx` `Deposit` line |
| `l` | the link: where it came in (`rx`, `stored`), or the one link it was sent on (`tx`, only when it was one) |
| `lk` | link kind of a `stored` letter: `radio`, `internet`, `trunk`, `other` or `unknown` |
| `ls` | number of links a packet was sent on (`tx`) |
| `snr` | SNR in dB (radio links only) |
| `h` | hops |
| `n` | number of events a summed line stands for |
| `v` | version of the host on the other end of an internet link, when it said so |
| `wt` | letters waiting |

Example, tonight's pattern (a radio deposit, the letter stored, then the post office tries to deliver):

```json
{"d":"1a2b3c4d5e6f708192a3b4c5d6e7f801","h":0,"k":"rx","l":"wifi-modem 192.168.1.145:62132","p":"Deposit","pid":"5c6d7e8f90a1b2c3","snr":10,"w":1797871045781}
{"h":0,"k":"mail","l":"wifi-modem 192.168.1.145:62132","lk":"radio","op":"stored","pid":"5c6d7e8f90a1b2c3","r":"7a1e5c02...","snr":10,"w":1797871045782}
{"k":"mail","op":"deliver waiting mail","r":"7a1e5c02...","w":1797871045791,"wt":3}
```

Volume, measured on the first 2 MB (1752 s, 7994 events) of a copy of nj01's raw journal at the evening rate of
2026-12-21: 66 KB of trail, about **3.3 MB a day**, well under the 5 MB goal. Rerun:
`MAARSE_TRAIL_SAMPLE=<journal copy> cargo test -p maarse-host --bin maarse-host volume -- --nocapture`.

## The stored letter (`mailbox.bin`)

A stored letter now also keeps the link it arrived on (`arrived_via`: a kind and a label). The label is the peer's
host address and version for an internet link (`92.43.75.48 v0.9.51`), and `radio snr=9 hops=2` for the modem.
Format: bit 15 of the length field of a record says that a trailer follows the message (length byte, kind byte,
label). Records without the bit (older files) load with the link unknown; nothing else changes. When a letter is
stored the host also pushes the debug event
`{"kind":"mail","op":"stored","recipient","pid","mail","from_link","link_kind","snr","hops","version"}`.
A letter that no packet link carried has one of the names in [the table below](#which-link-a-stored-letter-came-in-on).

## Which link a stored letter came in on

Every way a letter gets into the post office writes a `stored` event with a link:

| How the letter arrived | `from_link` | `link_kind` |
| --- | --- | --- |
| A `Deposit` packet (radio, internet or trunk, also an old sender without an operation byte) | the link name | `radio`, `internet`, `trunk` |
| Another post office pushed a copy (DHT `MailStore`) | `copy from <ip:port>`, the address of the TCP connection | `other` |
| We fetched it from another post office (DHT `MailFetch`) | `fetched from <endpoint>` | `other` |
| Written by this server's own user and held here | `this server` | `other` |

A letter that is already stored and is handed in again (first and third rows: a `Deposit` or a pushed copy) writes
`stored again` with the link; a fetched or own letter does not. Letters stored before this was built have no link.

## For programs: the MCP tools `trail_search` and `trail_summary`

The [MCP server](../guides/mcp-server.md) asks two routes that only an **API token with the trail permission** may
use. The permission is **off for every token**, also for "MCP (read only)", and is separate from the permission rows:

* Switched on or off per token on the dashboard's API tokens page (**Allow trail search**, **Stop trail search**). It
  needs `api_tokens` change (so a 2FA code from the last 10 minutes). Switching on also needs `personal_data`, both
  for the person who switches and for the person who made the token (who holds its secret), and a token for this
  server (`local` or all backbones).
* Checked on every request: it stops working when either of the two is removed, disabled or loses `personal_data`.
* It opens these two routes and nothing else. A token still never reaches `/api/trail/search`, the clearing, or any
  dangerous row; a signed-in person does not reach the token routes.
* Every use writes an audit entry (`trail.token_use`, with the search). If the log cannot be written, no answer is
  given. Switching it is `access.token.trail`, a refused use `request.denied`.

| Route | Parameters | Answer |
| --- | --- | --- |
| `GET /api/trail/agent/search` | `q`, `since` (default `24h`), `limit` (default 50, at most 500) | the answer of the search below |
| `GET /api/trail/agent/summary` | `address` (4 to 32 hex digits, destination or recipient), `since` (default `14d`) | `address`, `since`, `aggregate`, `files`: no single events |

**IP addresses are always shortened** in these answers, private and loopback ones too (`192.168.1.x`, IPv6 to its
network part), in every text. The shortening happens **before** matching: a search for a whole IP address finds
nothing, so a token cannot confirm one by trying. Search for `92.43.75.x` or `92.43.75` instead. Peers of one /24
therefore count as one link here. Names of hosts (`office.example`) are not addresses and stay; numbers in them that
spell an address (`ip-92-43-75-48`) are shortened.

## HTTP: `GET /api/trail/search?q=&since=&limit=`

Admin login only (the dashboard cookie). Every API token is refused (403), also one with the trail permission, no login gives 401, an `Origin`
header that is not the host itself gives 403. Never cached.

| Parameter | Meaning |
| --- | --- |
| `q` | an address prefix in hex, a packet id (prefix), a name (contacts and nodes known to the host, from the snapshot) or link text (`92.43.75`, `serial COM6`, a version). Empty: everything |
| `since` | Unix milliseconds, or a span back from now: `90m`, `24h`, `7d`. Default `24h` |
| `limit` | at most this many events in the answer, the newest ones (default 200, at most 2000). The aggregate counts all matches |

Answer:

```json
{
  "query": "7a1e5c02", "since": 1797784000000,
  "events": [ { "w": 1797871045782, "k": "mail", "op": "stored", "l": "wifi-modem 192.168.1.145:62132", "...": "..." } ],
  "matched": 300,
  "aggregate": {
    "total": 200,
    "links": [ { "link": "wifi-modem 192.168.1.145", "kind": "radio", "count": 100, "first": 1797871045782, "last": 1797871738782,
                 "versions": [], "snr": { "min": 10, "max": 10, "avg": 10.0 }, "hops": { "min": 0, "max": 0 } } ],
    "ops": { "mail stored": 100, "mail deliver waiting mail": 100 },
    "hourly": [ 0, 0, "... 24 numbers, oldest first" ], "hourly_start": 1797784800000,
    "daily": [ 0, 0, "... 14 numbers, one per UTC day, oldest first" ], "daily_start": 1796688000000,
    "first": 1797871045782, "last": 1797871738782
  },
  "files": { "lines": 4312, "corrupt": 0 },
  "dropped": 0
}
```

* `events` carry the full link names. An event that matched only because its packet id equals the id of a matching
  stored letter (the deposit that carried it) has `"joined": true` and is not counted in the aggregate.
* In `aggregate.links` the same peer on different ports is one entry, and **public IPv4 addresses are shortened**
  (`92.43.75.x`); private and local addresses stay whole.
* The search reads the trail files and then the newest events of the in-memory ring that the files do not hold yet.
