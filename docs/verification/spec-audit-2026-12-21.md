# Protocol spec audit, sections 4-9 (2026-12-21)

> **Type:** reference · **Status:** audited 2026-12-21 by a cheap agent; every item was then checked against the code by hand and handled the same day (results below). The "Could not verify" lists inside each section are still open: nobody has checked those claims.

## Results

48 mismatches were reported (numbers 1-49; 43 is a note, not a mismatch). Verified against the code and handled:
45 fixed in the spec only, 2 fixed in the code (38, and 48 with a spec note), 2 where the audit was wrong (23, 43). Items 7 and 8 stay as the owner's
decision in the code; the spec now describes what the code does.

| Item | Result | What was done |
| --- | --- | --- |
| 1 | spec | 4.1 now says `ANNOUNCE_SCOPE` 3 / `LOCAL_SCOPE` 8 for mobile |
| 2 | spec | 4.1 gives 12 h (client) and 6 h (forwarder) defaults; 9.5 too |
| 3 | spec | 4.1 names the chosen edge bridge |
| 4 | spec | 4.2 lists `CAP_SEQ`, `CAP_CALL_DG`, `CAP_FILE_PULL`, `CAP_PAGES` |
| 5 | spec | 4.2 field list and constants have `0x08` and `0x09` |
| 6 | spec | 4.2 role flags bits 4-5 and `HELLO_TIME` |
| 7 | spec | parser accepts `0x01`/`0x02` anywhere; the spec says senders put them first. Code left as it is |
| 8 | spec | wording: the automatic role never makes a moving node a bridge; `is_edge_bridge` itself has no mobile test (left to the owner) |
| 9 | spec | 5.1 `MAX_RELAY_HOPS` = 12 |
| 10 | spec | 5.1 key request and mail sync are also local at `Low` |
| 11 | spec | 5.2 bare request is the third request |
| 12 | spec | 5.3.1 high-load doubling |
| 13 | spec | 5.3.2 announce scope 3 |
| 14 | spec | 5.3.2 `KeyRequest` 8, `MailSync` 2 |
| 15 | spec | 5.6 mobile destination |
| 16 | spec | 5.6.1 `PACE_PATIENCE` is a divisor |
| 17 | spec | 5.9 `FIXED_WINDOW_MS` in quiet mode |
| 18 | spec | 5.10 host 32 / `CARRY_CAP` 128 |
| 19 | spec | 5.11 `Hello`, `Summary` at `PRIO_CHANNEL` |
| 20 | spec | 5.11 `KeyRequest`, `MailSync` at `PRIO_FLOOD` |
| 21 | spec | 6.3 `XDG_STATE_HOME` |
| 22 | spec | 6.6 signature is over the SHA-256 digest |
| 23 | audit wrong | a channel packet has no path and no stamp: 255 - 18 (header) - 40 (`CHANNEL_OVERHEAD`) - 69 (bulletin `OVERHEAD`) = 128, and 126 with a region; the audit used `MAX_DIRECT_PAYLOAD` (212), which is for packets with a path |
| 24 | spec | 6.8 phrase is normalised on input; passphrase normalisation is the caller's job (web client does; host and Android use an empty passphrase) |
| 25 | spec | 7.1 table has `0x09`, `0x0A`, `0x0D` |
| 26 | spec | 7.1 sensor history 6000 batches / 1 MiB; also `HistoryRegister`, codebook 213 entries |
| 27 | spec | 7.1 page path trimming |
| 28 | spec | 8.2 modem stream exception |
| 29 | spec | 8.4 request table 0x08-0x0D |
| 30 | spec | 8.4 response table 0x86, 0x87 |
| 31 | spec | 9.2 `PostBoard` 0x2E |
| 32 | spec | 9.2 0x35-0x37 rows |
| 33 | spec | 9.2 `CancelFile` 0x38 |
| 34 | spec | 9.2 `SetSite`, `GetSite` |
| 35 | spec | 9.2 0x33 `Delete` |
| 36 | spec | 9.2 0x30 row |
| 37 | spec | 9.2 0x4F wording |
| 38 | code | history `Deleted` moved from 0xB9 to 0xAD (hostrules, host, sim-wasm, Android `Proto.kt`, web client, Denmark phone replica); tests added; spec 9.3 documents both |
| 39 | spec | 9.3 `PersonBackup` 0xB8 |
| 40 | spec | 9.3 `Site` 0xBB |
| 41 | spec | 9.3 `Gps`, `Sweep`, `SweepRecState` rows (and `Tone`, `ToneKinds`, `DeviceLinked`, `Person`, `PersonPhrase`) |
| 42 | spec | `MeshCoreProof` 0xBC is an ordinary node-to-client event; row added |
| 43 | audit wrong | no mismatch (the audit said so itself) |
| 44 | spec | `range config (15)` removed: the structure does not exist in the code (the range test was removed) |
| 45 | spec | 9.6 key 102 |
| 46 | spec | 9.6 second `Stats` frame: 93-102, 118, 126 |
| 47 | spec | GFSK section is now 9.9; the reference in `FastOtaStart` follows |
| 48 | code + spec | the host's web API already clamped to -9..22, the node did not: `fastota::session_dbm` now limits any value except -128 (test added); spec says so |
| 49 | spec | 9.6 experimental text: 255 is a count, at most `SWEEP_MAX` = 120 s |

`tools/spec_check.py` now also compares the command numbers in 9.2, the event numbers in 9.3 and the content types
in 7.1 with the code, so this kind of gap is found by a script.

The report below is the original audit text. Its spec line numbers refer to the spec before the fixes.

Method: each subsection of `docs/protocol-spec.md` sections 4-9 is read, then
compared with the source files named in its `Source:` lines, or with constants
found by grep in maarse-core/src, maarse-crypto/src, maarse-hostrules/src,
maarse-host/src, firmware/common, firmware/esp, firmware/nrf and
android/app/src/main/java. Only mismatches are listed per subsection, with
spec line, code file:line, and which side is probably right. Claims that could
not be checked are listed under "Could not verify". Read-only audit: no spec or
code edits.

Sections checked so far: 4.1-4.3, 5.1-5.13, 6.1-6.8, 7.1-7.4, 8.1-8.5, 9.1-9.8 and the GFSK 9.7 section (all of 4-9; section 10 not in scope)

## Section 4: Announces, app data and proof of work

### 4.1 Announce payload (checked)

Matches the code: packet type 2 (maarse-core/src/packet.rs:47), key order
Ed25519 then X25519 (maarse-crypto/src/lib.rs:102-106), timestamp u32 BE,
app data length byte, signature input `maarse/announce/v0 | address | body`
(lib.rs:44, 224-238, 305-307), `PUBLIC_IDENTITY_LEN`/`SIGNATURE_LEN` 64,
`ANNOUNCE_FIXED` 69, `MAX_APP_DATA` 99 (lib.rs:35-41, MAX_PACKET 255 and
STAMP_LEN 5 in maarse-core/src/lib.rs:51 and stamp.rs:62), timestamp window
7 days back and 10 minutes ahead, zero timestamp rule, equal timestamps accepted
(maarse-host/src/node/announce_freshness.rs:7-8, accept() at 58-60 and on), `ANNOUNCE_EVERY` 600 s
(maarse-host/src/node.rs:61), boot announce 15 min (companion.rs:912), first
announce 5-35 s (firmware/common/src/node.rs:657-659), ±10 % jitter
(node.rs:2156-2159).

Mismatches:

1. Spec line 274: "flooded within `LOCAL_SCOPE`" (LOCAL_SCOPE = 8).
   Code: maarse-core/src/router.rs:4135-4137: an announce keeps LOCAL_SCOPE only
   when it carries ROLE_MOBILE; all other announces use `self.announce_scope`,
   which defaults to `ANNOUNCE_SCOPE` = 3 (router.rs:323, 1036).
   Probably right: the code. Section 4.2 (spec lines 334-337) already says
   ANNOUNCE_SCOPE = 3 with the mobile exception, so the sentence in 4.1 is
   stale and contradicts 4.2.

2. Spec line 304: "`RadioConfig::announce_interval_s`, default 12 h".
   Code: maarse-core/src/companion.rs:916-922: with `announce_quarters` 0 the
   default is 12 h (`DEFAULT_ANNOUNCE_S`, companion.rs:907-909) for a client,
   and 6 h (`FORWARDER_ANNOUNCE_S`) for a node that forwards. The firmware comment
   at firmware/common/src/node.rs:351-352 documents both values.
   Probably right: the code. The spec gives only one of the two defaults.

3. Spec lines 301-303: the firmware goes to the long interval "until it hears a
   repeater or an anchor".
   Code: firmware/common/src/node.rs:1413-1417 also settles when
   `chosen_bridge(...)` returns a choice (`choice.is_some()`), so a chosen edge
   bridge also ends the boot interval.
   Probably right: the code, since a bridge is a relay that hears a repeater, but
   this is minor. The spec should name the bridge case.

Section 4.1 counts: 3 mismatches (1 stale sentence, 1 incomplete default, 1
minor trigger condition). Everything else in 4.1 matches.

### 4.2 App data fields (checked)

Matches the code: field type numbers 0x01-0x07 and their constants
(maarse-core/src/appdata.rs:41-49), position layout (encode, appdata.rs:330-334,
len 9), telemetry layout and flags (appdata.rs:365-383), `Energy` 0-3
(router.rs:383-389), `MAX_NAME` 24 (appdata.rs:228), precision grid
1 = 0.1°, 2 = 0.01°, 3 = 0.00001° (appdata.rs:262-293), centre-of-cell rounding
(appdata.rs:298-305), latitude/longitude bounds (appdata.rs:315-323), capability
bits CAP_TEXTZ 0x01, CAP_BUNDLE 0x02, CAP_COMPACT 0x40, CAP_PROOF 0x80
(appdata.rs:141-152), CAP2 bits 0x01/0x02/0x04 (appdata.rs:175-184), role
flags bits 0-3 (appdata.rs:186-195, `MOBILE_ROUTE_MS` = 300 000 at
router.rs:157), `ANNOUNCE_SCOPE` = 3 (router.rs:323), name cleaning
character list (appdata.rs:233-260), and the sender-side gating of TEXTZ and
BUNDLE by announced caps (maarse-host/src/node.rs:1958, 4105).

Mismatches:

4. Spec lines 322-327 (capability paragraph) list only CAP_TEXTZ, CAP_BUNDLE, CAP_COMPACT, CAP_PROOF.
   Code: CAP_SEQ 0x04 (appdata.rs:154), CAP_CALL_DG 0x08 (appdata.rs:157),
   CAP_FILE_PULL 0x10 (appdata.rs:161), CAP_PAGES 0x20 (appdata.rs:164) are
   defined and not in the spec.
   Probably right: the code. The spec is incomplete.

5. Spec field list (spec lines 312-319): fields 0x08 (person,
   17 bytes) and 0x09 (site) are not documented in 4.2.
   Code: appdata.rs:53 `APP_PERSON` = 0x08, appdata.rs:59 `APP_SITE` = 0x09,
   parsed at appdata.rs:466-467. The spec itself refers to "0x08 person claim
   (section 4.2)" at line 2006, so 4.2 is missing what 9.3 relies on.
   Probably right: the code. Missing from the spec.

6. Spec lines 353-357 (role flags): bits 0-3 are documented; bits 4-5 are not.
   Code: appdata.rs:196-199 `ROLE_MAIL_SHIFT` = 4, `ROLE_MAIL_MASK` = 0x30 (post
   office class 0-3). Also the hello time flag `HELLO_TIME` 0x40 (appdata.rs:202)
   and its u32 time and stratum fields are not described.
   Probably right: the code. Missing from the spec.

7. Spec lines 365-366: "Fields `0x01` and `0x02` ... must come first, in that
   order (when present)".
   Code: maarse-core/src/appdata.rs:442-478 (`parse`) accepts `0x01`/`0x02` at
   any position and does not enforce order; the builder puts them first
   (appdata.rs:421-428).
   Probably: the spec describes a rule for senders; the parser does not check it.
   Either the spec wording should say the parser tolerates other positions, or
   the parser should reject them. Needs a decision.

8. Spec lines 356-357 (role-flag paragraph): a moving node (ROLE_MOBILE)
   "never acts as an edge bridge".
   Code: maarse-core/src/router.rs:1393-1395 (`is_edge_bridge`) tests only
   `role == Relay`, `hears_repeater` and uncovered neighbours, not `self.mobile`.
   The firmware doc comment at firmware/common/src/node.rs:3012-3014 says a
   mobile node never acts as an edge bridge.
   Not settled here: the exclusion may be applied elsewhere (chosen-bridge code
   in router.rs around lines 1960-2020). Re-check in section 5.9. Listed as open.

Could not verify:

- Spec line 339 and docs/denmark/README.md:754: "16-32 % less airtime" from the
  simulator. The README states it; the simulation was not re-run.
- Spec lines 357-359: "Firmware sets the bit ... for clients and relays whose
  best repeater keeps changing; a repeater or anchor never sets it." The
  firmware path is consistent (firmware/common/src/node.rs:3012-3036 returns
  early for repeaters and anchors and clears `mobile`), but the detector's
  full logic was not read.
- Spec line 354: "hellos send 0" for bridge count. router.rs:1457 passes 0
  to `role_flags` in the hello builder; the caller was not traced in full.
- Dates in the spec ("since 0.9.13", "since 2026-11-27", "0.9.14", "0.9.15")
  are release history; not checked against git tags.
- Spec lines 326-327: "A sender compresses text and bundles mail only for a
  recipient whose announce has the bit". The gating is at node.rs:1958 and 4105;
  the other send paths were not checked.

Section 4 counts so far: 4.1 = 3 mismatches; 4.2 = 5 mismatches (4-8), plus
open item 8 that depends on 5.9.

### 4.3 Proof of work (stamps) (checked)

Matches the code: stamp layout version (1) + nonce u32 BE, hash domain
`maarse/stamp`, field order version | type | destination | binding | nonce
(maarse-core/src/stamp.rs:1-12, 60-68, 180-205), `STAMP_LEN` 5 (stamp.rs:62),
`STAMP_VERSION` 1 (stamp.rs:60), `ANNOUNCE_BITS` 12 and `PATH_REQUEST_BITS` 8
(stamp.rs:64-66), the difficulty table for version 1 (stamp.rs:86-96: Announce
12; PathRequest, KeyRequest, MailSync, Deposit 8), the required types
(stamp.rs:81-83), the bindings (stamp.rs:99-107: Announce bytes 64..68,
PathRequest bytes 0..16, KeyRequest/MailSync/Deposit the whole body), unknown
version rejected (stamp.rs:149-158), bad stamp dropped before any forwarding
and counted in `bad_stamps` (router.rs:3476-3483; companion stat key 77 at
companion.rs:1079, mapped at maarse-host/src/node.rs:5128), and the payload
given to the app without the stamp (router.rs:4162 on).

Mismatches: none.

Could not verify:

- Spec lines 427-428 ("Nodes drop ... before any other processing"): the check (router.rs:3477) runs after `Packet::decode` and
  before neighbour notes and the rest of `on_receive`. The duplicate filter's
  position relative to the check was not traced.
- The hash-input size and cost statements ("at most 50 bytes", "2^D attempts")
  are in stamp.rs comments and were not re-measured.

### 5.1 Roles and forwarding permission (checked)

Matches the code: role numbers 0-3 (router.rs:356-368), `Role::Client` never
forwards (router.rs:1150-1156 `may_forward`), Repeater and Anchor forward unless
energy is Critical (router.rs:1153), `DEFAULT_RELAY_HOPS` = 4 (router.rs:125),
the Auto value 4 (autorole.rs:16), `AUTO_SWITCH_MS` 120 000 and
`AUTO_CHECK_MS` 15 000 (autorole.rs:20-22), and "a moving node never bridges"
(autorole.rs:23 comment and the step at about line 37 with `!router.mobile`).

Mismatches:

9. Spec line 445 (Relay row): "only while `hops < min(relay_hops, 7)`".
   Code: maarse-core/src/router.rs:1154 and 1934 use
   `relay_hops.min(MAX_RELAY_HOPS)`, and `MAX_RELAY_HOPS` = 12 (router.rs:127,
   doc: "the most hops a relay may forward a flood to, whatever `relay_hops`
   says"). The cap is 12, not 7.
   Probably right: the code (12); the spec's 7 looks stale. Check whether 7 is
   intended before changing either side.

10. Spec line 453-454 (Energy paragraph): "at `Low`, local floods (channel,
    announce, probe) are not forwarded".
    Code: maarse-core/src/router.rs:4120-4124: the "local" set is
    `Channel | Announce | Probe | KeyRequest | MailSync`, and `Energy::Low`
    forwards only non-local packets (router.rs:4125-4128). `KeyRequest`
    and `MailSync` are also not forwarded at Low; the spec omits them.
    Probably right: the code. The spec list is incomplete.

Could not verify:

- Spec line 447-450 ("Auto ... an edge bridge for a neighbour without coverage"):
  the transitions were checked only at the level of the constants and the
  bridge comments (autorole.rs:15-25). The state machine in `AutoRole::step`
  (autorole.rs:25-60) was not traced line by line.
- Spec line 453-454 "at Critical nothing is forwarded": consistent with
  `may_forward` (router.rs:1150-1156) for routed packets, but the rule for
  delivery to the app was not checked.

Section 4 is complete. Section 5 counts so far: 5.1 = 2 mismatches (9, 10).

### 5.2 Path discovery (checked)

Matches the code: `MAX_DIRECT_PAYLOAD` = 255 − 18 − 1 − 2×12 (router.rs:114) and
the inclusion test `16 + len + STAMP_LEN <= MAX_DIRECT_PAYLOAD` (router.rs:3373-3378),
record route with a 12-entry path and the drop when it is full for a non-anchor
(router.rs:3686-3692, `MAX_PATH` = 12 in lib.rs:55), `RESPONSE_WAIT_SLOTS` = 10
(router.rs:132, 3625), `PathResponse` payload `count | trail (u16 BE each)` and
header path = reversed trail (router.rs:3648-3656, 2088), `PATH_RETRY_MS` = 20 000
(router.rs:166), `PATH_RETRIES` = 2 with the give-up branch (router.rs:2143-2145),
the new token from the last byte + 1 (router.rs:2164), two old tokens kept
(router.rs:2168-2170, `heapless::Vec<_, 2>`), `MAX_PENDING` = 8 (router.rs:129)
and the replace-only-idle rule (router.rs:3305-3314).

Mismatches:

11. Spec lines 463-466 (step 1, "Since 0.9.14 one attempt, the second after the
    first one failed ... `BARE_ATTEMPT`"): the wording says the second attempt.
    Code: `BARE_ATTEMPT` = 2 (router.rs:175) and the bare test is
    `tries + resent != BARE_ATTEMPT` (router.rs:3382). `tries` starts at 0
    (router.rs:3315) and rises by 1 per retry (router.rs:2172), so the bare
    request is the third request overall (the second retry), not the second.
    Probably right: the constant, since the code comment at router.rs:3366-3368
    also says "second attempt"; the spec and the comment should say
    "the third request (second retry)". Wording only, low severity.

Could not verify:

- Spec step 3 "The target delivers any included message at once": the delivery
  call on the target side was not traced.
- Spec step 5 "A late reply to an older token is still accepted" and the rule
  "a sender that no longer remembers which message an older token carried counts
  none": `old_tokens` exists (router.rs:2168-2170), but the reply handler
  (router.rs:3762 on) was not read in full.

### 5.3 Floods (checked, with 5.3.1-5.3.3)

Matches the code: `REQUEST_FWD_MIN_NEIGHBORS` = 3 (router.rs:170),
`REQUEST_FWD_PERMILLE` = 800 (router.rs:168), applied only to path requests
and decided from packet ID and own ID (router.rs:3708-3712), `DEFAULT_SLOT_MS` =
200 (router.rs:118), the bucket formula and the relay term
(router.rs:1105-1113), energy penalties 0/150/800/3000 (router.rs:394-401),
`suppress_after` default 1 (router.rs:983), suppression only by copies with
`snr >= weak_snr_db` (router.rs:1315-1317), `weak_snr_for_sf` table
(router.rs:628-640, all seven rows match), default `weak_snr_db` =
`weak_snr_for_sf(9)` = −8 (router.rs:1025), and the reply score
`(weak, hops, -snr)`, lower is better (router.rs:3561-3572).

Mismatches:

12. Spec line 511 (5.3.1 formula): no term for high load.
    Code: router.rs:1116-1117 `if self.load_control && self.load_high { base * 2 } else { base }`.
    The formula in the spec omits the doubling under high load.
    Probably right: the code. Spec incomplete.

13. Spec line 535 ("Scope: channel, announce and probe floods stop at
    `LOCAL_SCOPE` (8) hops"): for announces the code uses a different scope.
    Code: router.rs:4132-4137: a non-mobile announce uses `self.announce_scope`
    = `ANNOUNCE_SCOPE` = 3 (router.rs:323, 1036); only a mobile announce uses
    LOCAL_SCOPE. The spec's own section 4.2 (spec lines 334-337) also says 3.
    Probably right: the code (3). Spec 5.3.2 is wrong for announces.

14. Spec line 536 ("other floods at `MAX_HOPS` (64)"): two types are missed.
    Code: `KeyRequest` uses LOCAL_SCOPE (8) as a local flood (router.rs:4120-4123,
    4135-4137); `MailSync` uses `MAIL_SCOPE` = 2 (router.rs:4131-4133, mail.rs:61).
    Probably right: the code. The spec lists neither.

Could not verify:

- Spec line 516 "The radio layer should add a random 0..`slot_ms`": not found in
  the firmware flood code in the time available (firmware/common/src/node.rs
  was only grepped). Re-check with a targeted grep for the flood jitter.
- Spec lines 502-504 (the simulation result percentages, "−9 % forest, −24 % car"):
  stated results; the simulator was not re-run.

Section 5 counts so far: 5.1 = 2 (9, 10); 5.2 = 1 (11, wording); 5.3 = 3 (12-14).

### 5.4 Source routing and per-hop acknowledgement (checked)

Matches the code: forward only when `path[hops]` is our ID and `may_forward`,
then `hops += 1` and a 50 ms delay (router.rs:3719-3745, `SOURCE_ROUTE_DELAY_MS`
= 50 at router.rs:112); end of path handled locally (router.rs:3746 on);
`DEFAULT_HOP_TIMEOUT_MS` = 3000 (router.rs:120); `HOP_RETRIES` = 4 with local
repair after the last retry (router.rs:122, 2181-2185); retry jitter derived from
the packet ID and the attempt (router.rs:2191-2192); the ack ends the wait
(test at router.rs:4750). Note: `companion.rs:1029` has a different
`HOP_RETRIES` (= 19), which is a stat key number, not this constant.

Mismatches: none.

Could not verify:

- Spec lines 562-563: "on a host, a packet that went only to its next hop over
  TCP ends the wait". The host side (maarse-host) was not traced; only the test
  name at router.rs:4750 was seen.

### 5.5 End-to-end acknowledgement (checked)

Matches the code: `ack_token` = msg_id LE | !msg_id LE (router.rs:663-668);
`Datagram` never acknowledged end to end (router.rs:3421-3422); Ack
destination `ack_token(id)` with the reversed path (router.rs:3063, 3285);
`Data`, `Fragment` and `Deposit` acknowledged (router.rs:3888-3928);
`PROOF_LEN` = 8 (router.rs:642); proof HKDF salt `maarse/receipt/v1`, DH between
the two static keys, info = recipient (16) | SHA-256 over 48 bytes
(maarse-crypto/src/lib.rs:186-199); signed mail bundle domain
`maarse/bundle/v1` (maarse-crypto/src/lib.rs:322); `E2E_RETRIES` = 2
(router.rs:137).

Mismatches: none found.

Could not verify:

- Spec line 588: the proof info is "SHA-256(sealed message)". The code
  hashes the `payload` argument of `receipt_proof` (maarse-crypto/src/lib.rs:196).
  Whether the caller passes the sealed bytes was not traced at every call site.
  If the caller passes the sealed bytes, this matches.
- Spec lines 593-597 (where the proof is carried: Ack payload, PathResponse after
  the path, delivered notice, RECEIPT deposit): only the Ack path was read.
- Spec lines 599-613 (behaviour of the sender with and without
  `CAP_PROOF`, and of the post office when it gets a bundle ack): router
  behaviour was not traced in full.
- Spec line 603 "remember only the last 16" and "MAX_AWAIT" history: `MAX_AWAIT` = 32
  (router.rs:179) is a current limit, and the 16 is a release-history claim that
  cannot be checked against code here.
- Spec line 606 "A message the recipient cannot open is not acknowledged and
  gets no path reply": not traced.

Section 5 counts so far: 5.1 = 2 (9, 10); 5.2 = 1 (11); 5.3 = 3 (12-14); 5.4 = 0;
5.5 = 0.

### 5.6 Route repair, with 5.6.1 Many messages at once (checked)

Matches the code: `DEFAULT_ACK_TIMEOUT_MS` = 20 000 (router.rs:135), `E2E_RETRIES`
= 2 (router.rs:137), `MOBILE_ROUTE_MS` = 300 000 (router.rs:157), `PACE_WINDOW` = 4
(router.rs:140), `PACE_SPAN` = 6 (router.rs:149), `PACE_MAX` = `MAX_AWAIT` − 8 = 24
(router.rs:152, 179), the 8-entry queue without a route (`MAX_QUEUE` = 8,
router.rs:178, `paced_room` at router.rs:2222-2228), `QueueFull` refusal before
sealing (router.rs:2259-2261), and the claim that the host does not pace (only
firmware/common/src/node.rs and router.rs call `send_paced`).

Mismatches:

15. Spec line 661 (last sentence of 5.6): "A node marked `mobile` ignores
    routes older than `MOBILE_ROUTE_MS`".
    Code: router.rs:2415-2419 applies the age test when the sender is mobile
    **or the destination is mobile** (`is_mobile_dest`), and then removes the
    route and looks again. The spec describes only the sender case.
    Probably right: the code (it also covers routes to a mobile destination,
    which spec section 4.2 line 355-357 already describes). Spec incomplete.

16. Spec line 671 (5.6.1, `PACE_PATIENCE`): "a quarter of the ack timeout
    (`PACE_PATIENCE`, 5 s by default ...)".
    Code: `PACE_PATIENCE` = 4 (router.rs:145) is a divisor, not a time: the wait is
    `ack_timeout / PACE_PATIENCE` (router.rs:2232-2233, test at router.rs:6753),
    which is 5 s at the default. The spec's table-like reading of the name suggests
    a time value of 5 s.
    Probably right: the code. Wording/naming only, low severity.

Could not verify:

- Spec lines 649-657 (resend carries the same bytes, the Deposit stamp
  included; the resend is dropped when an earlier ack arrives during the route
  search): the resend code path (router.rs around 2044-2200 and the stored
  payload) was not traced in full. The 5.2 counterpart was checked.
- Spec lines 673-680 ("Sent is reported when a message is accepted, also while it
  waits"; "a waiting message has no ack timeout"; "not resent before its first
  send"): event ordering not traced.
- Spec line 689 ("Resync, session probes, mail and file chunks are not
  paced"): not traced.

### 5.7 Local repair (checked)

Matches the code: `DEAD_HOP_MS` = 300 000 (router.rs:333), `MAX_DEAD_HOPS` = 8
(router.rs:331, `dead_hops` capacity at router.rs:884), dead hop cleared when heard
again (router.rs:1535, 2529), `BYPASS_FRESH_MS` = 120 000 (router.rs:336),
bypass logic: destination heard fresh -> path cut at the current hop
(router.rs:1229-1262, `dest_near` branch); otherwise continues at the farthest
fresh node further along (router.rs:1238-1248); no node -> dropped
(router.rs:1247 `?`, then `local_repair` returns at router.rs:1288-1292);
rewrite applied to later packets with a known dead next hop
(`is_dead_hop` at router.rs:1219-1224, used at router.rs:3741-3744).

Mismatches: none.

Could not verify:

- Spec step 3 "Sends the rewritten packet at once": the send part of
  `local_repair` (after router.rs:1290) was not read.
- Spec "nodes that do not do local repair interoperate": the format claim is
  consistent with the code (no new field), not traced further.

Section 5 counts so far: 5.1 = 2 (9, 10); 5.2 = 1 (11); 5.3 = 3 (12-14); 5.4 = 0;
5.5 = 0; 5.6 (+5.6.1) = 2 (15, 16); 5.7 = 0.

### 5.8 Anchors: paths beyond 12 hops (checked)

Matches the code: `ANCHOR_TTL_MS` = 120 000 (router.rs:310), `MAX_ANCHORED` = 16
(router.rs:307), leg table replacement order expired / done / oldest
(router.rs:3944-3965), the empty trail forwarded by an anchor (router.rs:3728-3733
region, `record = Path::new()`), `ANCHOR_REPEATS` = 8 (router.rs:314), the
three-quarters gap of `ack_timeout_ms` (router.rs:4036-4041, `* 3 / 4`, 15 s at
the default), and the anchor relaying `Data`/`Fragment`/`Deposit`/`Datagram`
with `(ack_token(id), reversed path)` (router.rs:4031-4060, 3940-3950). The
`PathResponse` handling for a split request is in `anchor_path_response`
(router.rs:3965 on).

Mismatches: none.

Could not verify:

- Spec line 727: "up to `MAX_HOPS` in total" for several anchors in a row: the
  hop limit at the far end was not traced.
- Spec lines 735-740 ("it still remembers the leg ... it has forwarded fewer than
  ANCHOR_REPEATS further copies, and the copy is not its own onward transmission
  heard again"): the code's `echo` test (router.rs:4039-4040) is
  `*path == route && reversed(path) != a.back`. Whether this is exactly "its own
  onward transmission heard again" was not confirmed.
- Spec lines 731-732 ("passes one `Ack` back for each time it forwarded the packet"):
  the Ack relay path was not traced.

### 5.9 Edge bridge (checked)

Matches the code: `is_edge_bridge` = Relay && hears a repeater && has an uncovered
neighbour (router.rs:1393-1395); the uncovered-neighbour rule uses the neighbour's
`ROLE_HEARS_REPEATER` flag, and for neighbours without it a guess from
`forwarded_ms` and `covered_ms` (router.rs:2022-2031); a duplicate flood copy
counts only if its previous hop is a repeater or anchor while we are an edge
bridge (router.rs:1319-1321); the automatic role only makes a non-mobile node a
bridge (`steady` includes `!router.mobile`, autorole.rs:37-40).

Mismatches:

17. Spec line 758 ("within `EDGE_WINDOW_MS` = 300 000 ms"): in quiet mode the window
    for a fixed repeater or anchor is longer.
    Code: `window()` (router.rs:1360-1362) returns `FIXED_WINDOW_MS` = 13 h
    (router.rs:202) for a repeater or anchor that is not mobile when the node is
    quiet (`is_quiet()`, router.rs:1365-1367), and `is_repeater_neighbor` uses
    that window (router.rs:1381).
    Probably right: the code. The spec omits the quiet-mode window. Note that the
    `quiet-only` feature makes quiet mode always on.

Open item from 4.2 (item 8), updated: the automatic role never sets a mobile node
to bridge (autorole.rs:37), but `is_edge_bridge` itself (router.rs:1393-1395) has
no mobile test, so a relay that is mobile by hand would still report as an edge
bridge. The spec line 356-357 ("it never acts as an edge bridge") holds in auto
mode only. Probably: a wording gap, low severity; the code guard should be
decided by the owner.

Could not verify:

- Spec line 755-756 ("neighbours learn each other's role from the role app-data
  field from 0-hop announces"): the 0-hop announce path was not traced.
- Spec line 758-759 "at least one recent non-repeater neighbour": the `recent()`
  helper (router.rs:2025) was not read.

Section 5 counts so far: 5.1 = 2 (9, 10); 5.2 = 1 (11); 5.3 = 3 (12-14); 5.4 = 0;
5.5 = 0; 5.6 (+5.6.1) = 2 (15, 16); 5.7 = 0; 5.8 = 0; 5.9 = 1 (17) plus the
updated item 8.

### 5.10 Store-carry-forward and the delivered notice (checked)

Matches the code: `CARRY_TTL_MS` = 2 h (router.rs:240), `CARRY_EVERY_MS` = 5 s
(router.rs:242), `CARRY_FRESH_MS` = 30 s (router.rs:244), `CARRY_RETRY_MS` = 60 s
(router.rs:246), `CARRY_REROUTE_MS` = 300 s (router.rs:302), `CARRY_DONE_MAX` = 16
notices kept (router.rs:248, spec line 829), `RETRY_WINDOW_MS` = 4 h
(router.rs:265), `RETRY_AT_MS` = 5, 10, 30, 60 min and 2 h (router.rs:268), `RETRY_LAST_MS`
= window − 2 min = 3 h 58 min (router.rs:270), `RETRY_HEARD_MS` = 60 s
(router.rs:272), relay carry copies 4 (`RELAY_CARRY_COPIES`, autorole.rs:24, and
set by role at firmware/common/src/node.rs:2486), and the carry capacity by build
feature: nRF uses `carry32` (firmware/nrf/Cargo.toml:49), ESP uses `carry16`
(firmware/esp/Cargo.toml:73), CARRY_MAX default 8 (router.rs:226-233).

Mismatches:

18. Spec line 772 ("32 on nRF52840 radios, 16 on ESP32-S3 radios, 8 elsewhere"):
    the host build does not match "elsewhere".
    Code: maarse-host/Cargo.toml:36 enables `carry32` and `big-carry` for
    maarse-host, so `CARRY_MAX` = 32 and `CARRY_CAP` = 128 there
    (router.rs:226-241).
    Probably right: the code. The spec should name the host (32, cap 128).
    Note: the ESP32-S3 mapping of firmware/esp was not confirmed, see below.

Could not verify:

- Spec line 767-770 ("firmware: relays with 4 copies; off elsewhere"): consistent
  with node.rs:2486 (relay only), but the "off elsewhere" case for hosts was not
  traced.
- Spec line 770 "(30 min up to 0.9.23)": release-history claim, not checkable
  here.
- Spec line 772 "ESP32-S3 radios": firmware/esp is the crate built with `carry16`;
  the mapping from that crate to the S3 chip was not checked.
- Spec lines 817-832 (delivered notice rules, e.g. the second half equals the NOT
  of the first, payload empty or 8 bytes): the receive-side check was not read.
- Spec lines 813-816 (carry handoff format `tokens | ttl | from | message`, type 11):
  not checked against the encoder.

### 5.11 Send priorities (checked)

Matches the code: `PRIO_CONTROL` 0, `PRIO_DIRECT` 1, `PRIO_CHANNEL` 2,
`PRIO_BULK` 3, `PRIO_FLOOD` 4 (qos.rs:15-23); `Ack`, `PathResponse`, and
`Carry` without a path at priority 0 (qos.rs:33-38); `Data`, `Datagram`, `Carry`
with a path, `Deposit`, `Control` at 1 (qos.rs:39-44); channel to the urgent
channel upgraded to 1 (`priority_with`, qos.rs:57-63); `Fragment` at 3 (qos.rs:50);
the first byte read for the priority (qos.rs:28); `slot_ms` = airtime of a
24-byte packet clamped to 20–2000 ms (qos.rs:68, 80-81); host fixed slot 5 ms
(maarse-host/src/node.rs:790); `WINDOW_MS` = 3 600 000 (duty.rs:8); EU default
duty 100 ‰ (companion.rs `EU_DEFAULT`, `duty_permille: 100`).

Mismatches:

19. Spec line 849 (`PRIO_CHANNEL` row): lists only `Channel`.
    Code: qos.rs:51 also puts `Hello` and `Summary` at `PRIO_CHANNEL`
    ("Hellos are small and keep the neighbor picture fresh", qos.rs:50 comment).
    Probably right: the code. The spec table is incomplete.

20. Spec line 851 (`PRIO_FLOOD` row): lists `PathRequest`, `Announce`, `Probe`.
    Code: qos.rs:49 also puts `KeyRequest` and `MailSync` at `PRIO_FLOOD`.
    Probably right: the code. The spec table is incomplete.

Could not verify:

- Spec line 853-856: the statement that `qos::slot_ms` sizes the flood slot
  and that `Router::set_slot` is called from `apply_radio_timing`: the firmware
  call is at firmware/common/src/node.rs:774 (`self.router.set_slot(slot, true)`);
  the function name `apply_radio_timing` was not confirmed.
- Spec line 856 (`maarse-host` uses a fixed slot of 5 ms "also on a LoRa modem
  link"): node.rs:790 sets 5 ms in one place; the LoRa modem path was not traced.

Section 5 counts so far: 5.1 = 2 (9, 10); 5.2 = 1 (11); 5.3 = 3 (12-14); 5.4 = 0;
5.5 = 0; 5.6 (+5.6.1) = 2 (15, 16); 5.7 = 0; 5.8 = 0; 5.9 = 1 (17); 5.10 = 1 (18);
5.11 = 2 (19, 20). Section 5.12 and 5.13 still to do.

### 5.12 Regions (checked)

Matches the code: `region_id` = FNV-1a-32 over `maarse-region:` plus the
lowercased, trimmed name, folded as `(h >> 16) ^ (h & 0xffff)`, 0 becomes 1,
empty name gives 0 (maarse-core/src/region.rs:19-50; offset 0x811c9dc5 and prime
0x01000193 at region.rs:30-31); `MAX_REGIONS` = 8 (region.rs:15); forwarding rule
(region 0 always forwarded; empty list forwarded unless strict; otherwise must be
in the list) at region.rs:73-81 and its use in the router (router.rs:4139-4140
through `forwards_region`); the test vectors file and its test exist
(maarse-core/tests/region_vectors.json and region_vectors.rs).

Mismatches: none.

Could not verify:

- Spec 5.12 "Reception for the node's own user is never filtered" (the bullet
  after the forwarding rule): the receive path was not traced.
- Spec 5.12 channel suffix rules (`name@region`, replacing the stored name when a
  channel is joined again, `channels.txt` saving in the host, `ChannelJoined`
  answer): not traced in maarse-host or the firmware.
- Spec 5.12 `ChannelReceived` (0x84) carrying the region as 2 bytes after `hops`,
  and `HistoryItem` (0xb0): these are companion frame layouts, to be checked in
  section 9.3, not here.

### 5.13 Trace route, `Probe` (checked)

Matches the code: `TRACE_MAGIC` = 0x7E, `TRACE_REQUEST` = 0, `TRACE_RESPONSE` = 1
(maarse-core/src/diag.rs:31-33); request writes fixed length 16 (diag.rs:52);
`trace_fixed_len` = 3 + n (diag.rs:41-47); reply fixed part
`k | k × PathId (BE) | m | m × SNR` (diag.rs:88-92); the packet ID covers only the
fixed part (maarse-core/src/dedup.rs:21); each forwarder appends its SNR
(router.rs:3750 forward path and router.rs:3850 reply path, `trace_append`).

Mismatches: none.

Could not verify:

- Spec 5.13 "The target answers to the token along the reverse path, and
  forwarders append their SNR again": the reply forwarding path was not traced
  past the `trace_append` call.
- Spec line 896 ("Source: `maarse-core/src/diag.rs`"): the probe is sent from
  the host with `Probe`; the host side was not read.

Section 5 counts so far: 5.1 = 2 (9, 10); 5.2 = 1 (11); 5.3 = 3 (12-14); 5.4 = 0;
5.5 = 0; 5.6 (+5.6.1) = 2 (15, 16); 5.7 = 0; 5.8 = 0; 5.9 = 1 (17); 5.10 = 1 (18);
5.11 = 2 (19, 20); 5.12 = 0; 5.13 = 0. Section 5 complete.

## Section 6: Cryptography

### 6.1 Identities, with the safety number (checked)

Matches the code: secret form `seed (32) | X25519 secret (32)` (maarse-crypto/src/lib.rs:138-150);
public form `sign (32) | dh (32)` (lib.rs:102-106); `SAFETY_CONTEXT` =
`maarse/safety-number/v0` (lib.rs:386); `SAFETY_ITERATIONS` = 512 (lib.rs:389),
with h0 plus 511 further rounds (lib.rs:398-408); 6 groups of 5 bytes, big-endian
mod 100000, 5 digits (lib.rs:409-421); the safety number is the two fingerprints
sorted and joined, 60 digits (lib.rs:425-437).

Mismatches: none.

Could not verify:

- Spec 6.1 "The address is defined in section 2": section 2 is outside this audit.
- The primitive list at the top of section 6 (ChaCha20-Poly1305 with a 96-bit
  nonce and a 128-bit tag, PBKDF2-HMAC-SHA512 for the recovery phrase only): the
  crate dependencies were not read. Re-check against maarse-crypto/Cargo.toml.

### 6.2 Static seal (checked)

Matches the code: layout `e_pub (32) | sender XOR k1 (16) | ciphertext | tag (16)`
(maarse-crypto/src/seal.rs:8, 113-116); `k1` = HKDF with salt `maarse/dm/v0/sender`,
ikm `es`, info `e_pub | R_addr` (seal.rs:56-63); `k2` = HKDF with salt
`maarse/dm/v0`, ikm `es || ss` (seal.rs:72-77, ikm built at 73-76), info
`e_pub | R | S` (seal.rs:78-83); zero 12-byte nonce, the first 48 bytes as AAD
(seal.rs:117-123); `DM_OVERHEAD` = 32 + 16 + 16 = 64 (seal.rs:37);
`MAX_DM_TEXT` = `MAX_DIRECT_PAYLOAD` − 64 = 148 (seal.rs:40; MAX_DIRECT_PAYLOAD = 212);
non-contributory DH rejected (seal.rs:108, 148).

Mismatches: none.

Could not verify:

- Spec 6.2 "the recipient must know the sender's public keys (from an announce)
  to verify `ss`": the open path (seal.rs:137 on) was only partly read.

Section 6 counts so far: 6.1 = 0; 6.2 = 0.

### 6.3 Forward-secrecy ratchet, draft (checked)

Matches the code: type bytes INIT 0xF0, RATCHET 0xF1, COMPACT 0xF2
(maarse-crypto/src/ratchet.rs:140-143); header order and widths
`type | ratchet key 32 | sender XOR mask 16 | n u16 LE | pn u16 LE`
(ratchet.rs:585-591, `HEADER_LEN` = 53 at ratchet.rs:144); `FS_OVERHEAD` = 69
(ratchet.rs:145); `MAX_FS_TEXT` = 212 − 69 = 143 (ratchet.rs:156); compact form
`0xF2 | sid 3 | n u16 LE` with `COMPACT_OVERHEAD` = 22 (ratchet.rs:147-149, 579-581);
all-zero 12-byte nonce (ratchet.rs:596, 723); `STEP_EVERY` = 8 (ratchet.rs:152),
`FULL_FIRST` = 2 (ratchet.rs:154), `MAX_SKIP` = 8 (ratchet.rs:158), `MAX_JUMP` = 512
(ratchet.rs:161), `OLD_INITS` = 4 (ratchet.rs:168), session v3 = v2 + 32 bytes
(`OLD_INITS * 8`, ratchet.rs:269) and v2 = v1 + 9 bytes (`SID_LEN * 2 + 2 + 1`,
ratchet.rs:267); `APP_FS` = 0x02 (ratchet.rs:163); KDF labels and inputs: init
salt `maarse/fs/v1/init`, 64-byte output split, info `init_pub | R | S`
(ratchet.rs:340-354), root `maarse/fs/v1/root` (ratchet.rs:357-361), chain
`maarse/fs/v1/chain` and `maarse/fs/v1/message` (ratchet.rs:366-374), mask salt
`maarse/fs/v1/sender` with info `ratchet pub | R` (ratchet.rs:377-383), sid
`maarse/fs/v2/sid` (ratchet.rs:393-398); `SESSION_PROBE` = 12 (maarse-core/src/content.rs:125);
`RESYNC` = 0x04 (content.rs:33); `PROBE_WAIT` = 60 s (maarse-host/src/node.rs:177,
firmware/common/src/node/guard.rs:22); `RESYNC_EVERY` = 60 s (maarse-host/src/node.rs:172,
firmware/common/src/node.rs:59); `RESTORE_SKIP` = 3 × `SEND_RESERVE` = 96 with
`SEND_RESERVE` = 32 (maarse-host/src/sessions.rs:46-49); trailer magic `EPO1`
(sessions.rs:52); replay memory 20 000 on hosts (maarse-host/src/node/seen.rs:18,
`seen.bin` at seen.rs:31); radio replay memory 24 (firmware/common/src/node/guard.rs:26,
storage.rs:192), 16-byte slots (storage.rs:189), area from 0x780 (storage.rs:160),
136 slots before a rewrite with a 4096-byte page (storage.rs:78, 190: (4096 − 1920)/16 = 136).

Mismatches:

21. Spec line 1074 ("`~/.local/state/maarse` elsewhere"): the spec omits the
    `XDG_STATE_HOME` variable.
    Code: maarse-host/src/sessions.rs:61-69: on non-Windows, `MAARSE_STATE_DIR`
    first, then `$XDG_STATE_HOME/maarse`, and only then `$HOME/.local/state/maarse`.
    Probably right: the code. The spec gives the fallback path only.

Could not verify:

- Spec line 1000-1001 (a node that cannot read a compact message announces within a
  second, at most every 30 s): the announce trigger was not traced.
- Spec line 1003 "Call audio datagrams and mail copies never use the compact form":
  the send-side choice was not traced.
- Spec lines 1004-1008 (overhead 29.7 and 33.6 bytes; 0.1 % loss result): test
  output from maarse-crypto tests; not re-run.
- Spec line 1036 "the init from the numerically lower address wins": not traced.
- Spec line 1045 "Hosts keep backups in memory only; a radio has room for one":
  not traced.
- Spec line 1057 "less than an hour": the `PROBE_WAIT` branch in guard.rs:92 was
  seen, but no one-hour bound was found.
- Spec line 1061 "Radio nodes test at most four sessions at a time": no limit of 4 was
  found in firmware/common (`SESSIONS` = 8 at node.rs:57 is the store size).
  Could not confirm.
- Spec lines 1074-1081 (Android no-backup folder, `/var/lib/<service>-state` in the
  Linux service files and `install-server.sh`): not checked.
- Spec lines 1064-1069 (saving 32 ahead, refusing to send if the file cannot be
  written) and 1076-1086 (epoch rules): the send gating was not traced; the
  constants are checked above.
- Spec "Known gaps" (line 1098-1103): consistent with the 20 000 / 24 / 4 constants;
  the replay logic was not traced.

Section 6 counts so far: 6.1 = 0; 6.2 = 0; 6.3 = 1 (21).

### 6.4 Channels (checked)

Matches the code: channel seal layout `nonce 8 | ciphertext (sender 16 | message) | tag 16`
(maarse-crypto/src/seal.rs:188-212), `CHANNEL_OVERHEAD` = 8 + 16 + 16 = 40
(seal.rs:38), channel key `HKDF(salt "maarse/channel/v0", ikm key, info "message")`
(seal.rs:181-186), nonce = 8 bytes + 4 zero bytes (seal.rs:200-202), AAD = the 8
nonce bytes (seal.rs:203-206); public key = SHA-256("maarse-public")
(maarse-crypto/src/lib.rs:379-381 `public_channel_key`); hashtag key =
SHA-256("maarse/hashtag/v0" | name) (lib.rs:373-378), and `CHANNEL_NAME` = "#bulletin"
includes the `#` (maarse-crypto/src/bulletin.rs:29, 33-35); host spacing for channel
and group messages: `CHANNEL_GAP` = 3 s and `CHANNEL_WAIT_MAX` = 15 s
(maarse-host/src/node.rs:195-196).

Mismatches: none.

Could not verify:

- Spec 6.4 "private: 32 random bytes shared by invitation (companion command `0x13`)":
  the command number is checked against the table in section 9, not here.
- Spec 6.4 "The first goes at once" and "A radio used on its own (no host) does not
  space them": the host send path and the firmware path were not traced
  (`CHANNEL_GAP` is only seen in maarse-host).
- Spec 6.4 "Linked devices" paragraph (the host maps the claimed sender to a person;
  own-device rule; certificate check for other persons): behaviour in maarse-host
  not traced.
- Spec 6.4 "the host adds `#` if missing; `public` and `#public` mean the public
  channel": not traced in the host.

### 6.5 File chunks (checked)

Matches the code: chunk layout `file ID u64 LE | index u16 LE | ciphertext | tag`
(maarse-crypto/src/seal.rs:406-420 region, `out[..8]` and `out[8..10]`);
nonce `file ID (8, LE) | index (2, LE) | 0 0`, a 12-byte value
(seal.rs:394-399 `chunk_nonce`); AAD = the first 10 bytes (`split_at_mut(10)`,
seal.rs:416-418); `CHUNK_OVERHEAD` = 8 + 2 + 16 = 26 (seal.rs:390);
`CHUNK_DATA` = `MAX_DIRECT_PAYLOAD` − 26 = 186 (seal.rs:392, 212 from router.rs:114).

Mismatches: none.

Could not verify:

- Spec 6.5 "the file key is random per file and travels in the encrypted file offer
  (section 7.2)": the offer encoder was not read (section 7.2 is audited later).

Section 6 counts so far: 6.1 = 0; 6.2 = 0; 6.3 = 1 (21); 6.4 = 0; 6.5 = 0.

### 6.6 Signed bulletins (checked)

Matches the code: `TAG` = 0xB1 (maarse-crypto/src/bulletin.rs:25), `OVERHEAD` = 1 + 4 + 64
= 69 (bulletin.rs:27), layout `tag | timestamp u32 BE | signature 64 | text`
(bulletin.rs:58-59), context `maarse/bulletin/v1` (bulletin.rs:30) and the input
order context | channel address | timestamp BE | text (bulletin.rs:42-49),
accepted only from a trusted identity (maarse-host/src/node/alerts.rs:114); the
v1 bulletin is treated as an alert valid for 24 h (alerts.rs:117-122,
`expires_min: 24 * 60`); the channel `#bulletin` (bulletin.rs:29).

Mismatches:

22. Spec line 1159 (the signature line for v1): "signature over: `maarse/bulletin/v1`
    | channel address | timestamp | text".
    Code: bulletin.rs:57 and 91 sign and verify `digest(...)`, a SHA-256 of those
    bytes (bulletin.rs:42-49), not the bytes themselves. Ed25519 is applied to the
    32-byte digest.
    Probably right: the code. The spec should say the Ed25519 signature is over
    the SHA-256 digest of that input (the same is true for alerts, see 6.6.1).
    Low severity: wording.

23. Spec line 1165 ("Room for text: 128 bytes (126 with a region)"), suspected mismatch,
    not confirmed:
    Arithmetic from the constants: a channel message is sealed with
    `CHANNEL_OVERHEAD` = 40 (maarse-crypto/src/seal.rs:38) inside a payload of at most
    `MAX_DIRECT_PAYLOAD` = 212 (maarse-core/src/router.rs:114). The bulletin plaintext
    has `OVERHEAD` = 69 before the text (bulletin.rs:27). That leaves 212 − 40 − 69 = 103
    bytes of text, not 128 (and 101, not 126, with a region, if the region adds 2 bytes
    to the channel header). The send path that sets the limit was not found.
    Probably: the spec figure is stale, or the send path uses a different limit.
    Needs a check of the bulletin send path before any change.

### 6.6.1 Alerts v2 (checked)

Matches the code: `TAG` = 0xB2 and `CERT_TAG` = 0xC1 (maarse-crypto/src/alert.rs:34-35);
header of 14 bytes before the event: tag 1 + flags 1 + serial 4 + issued 4 + expires 2
+ event 1 + severity 1 (alert.rs:38, 144-151); `reference` present only for update and
cancel (alert.rs:150-151, `kind != ALERT`); area fields `lat_e5`, `lon_e5` (i32 BE)
and `radius_100m` (u16 BE) (alert.rs:152-156, 197); flags: status in bits 0-1,
kind in bits 2-3, area in bit 4 (alert.rs:144, 175-176); status values 0-3 and kind
values 0-2 (alert.rs:47-58); signed input `maarse/alert/v2` | channel | issuer address |
bytes before the signature (alert.rs:111-120, 159); cert layout: issuer identity
at 1..65, `not_after` at 65..69, `events` u16 at 69..71, `max_severity` at 71, flags
at 72 (= 0), name length at 73, name up to `MAX_NAME` = 24 (alert.rs:41, 226-235);
cert signed by a root with `maarse/alert-cert/v1` (alert.rs:37, 232, 249-250);
`MAX_FUTURE_S` = 600 (alert.rs:43, 340); replay guard size 256 in the host
(maarse-host/src/node/alerts.rs:17).

Mismatches: none.

Could not verify:

- Spec line 1186-1187 (the seal's sender field is the issuer key's address, and that
  this key is used only for alerts): the sealing call site was not traced.
- Spec line 1200-1203 (issuer certificates sent on the same channel and cached; the
  `--alert-root` option): the host cache and option parsing were seen
  (maarse-host/src/app.rs:348, 579), not the certificate cache. Note: the spec
  gives a command-line option; the project rule on settings (settings, not args)
  applies to user docs; not judged here.
- Spec 1205-1210 ("each (issuer, serial) is shown once"; "a node without a clock uses
  the newest verified issue time as a lower bound"): the host logic was not traced.

Section 6 counts so far: 6.1 = 0; 6.2 = 0; 6.3 = 1 (21); 6.4 = 0; 6.5 = 0;
6.6 = 2 (22, 23 suspected); 6.6.1 = 0.

### 6.7 Firmware update signing (checked)

Matches the code: `MANIFEST_LEN` = 112 (maarse-crypto/src/ota.rs:32); `MOTA` magic
(ota.rs:33), format 1 (ota.rs:34), flags 0 reserved (ota.rs:204), field offsets
0/4/5/6/8/12/16/48 (ota.rs:5-15, 243-262); signed context `maarse/firmware/v1`
(ota.rs:36); board IDs 1 to 8 with 5 and 6 as the hybrid images (ota.rs:48-57, the
same numbers as the spec); `BLOCK` = 4096 (ota.rs:38); meta page magic `OTM1`
(ota.rs:41); release domain `maarse-release-v1\n` and the 50-byte message
(domain 18 + SHA-256 32) (ota.rs:100-104); OTA disabled for a missing, invalid,
weak or development key (`usable_key` at ota.rs:88-90, test at ota.rs:718); the
downgrade flag `OTA_ALLOW_DOWNGRADE` only without a remote (firmware/common/src/ota/fast.rs:220).

Mismatches: none.

Could not verify:

- Spec lines 1236-1238 ("a node installs only if the signature matches its built-in
  release key, the board ID matches and the version is newer"): the install check
  was not traced (only the constants and the downgrade flag).
- Spec lines 1242-1243 (staging on a meta page, resumable): `BLOCK` and `OTM1` were seen;
  the resume logic was not traced.

### 6.8 Recovery phrase (checked)

Matches the code: 32 bytes of entropy, 24 words (maarse-crypto/src/recovery.rs:28-29);
PBKDF2-HMAC-SHA512 with salt `"mnemonic" | passphrase` and 2048 iterations
(recovery.rs:123-133); HKDF-SHA256 with salt `maarse/master/v1`, empty info, 64 bytes
(recovery.rs:31, 144-147); identity = master split into seed and X25519 secret
(recovery.rs:153-156, `Identity::from_secret_bytes`).

Mismatches:

24. Spec line 1257 ("The phrase must be canonical (lowercase, single spaces)"): the code
    accepts any case and spacing and canonicalises the phrase.
    Code: recovery.rs:88-100 (`phrase_to_entropy` splits on whitespace and lowercases
    each character with `to_ascii_lowercase`), then `identity_from_phrase`
    (recovery.rs:153-156) re-encodes the entropy into canonical form.
    Probably right: the code (lenient on input, canonical in use). The spec's
    "must" describes the stored form; it should say the input is normalised.
    Low severity, wording only.

Could not verify:

- Spec line 1257-1258 ("the passphrase must be NFKD-normalised"): the Rust code does
  not normalise the passphrase (recovery.rs:123-128 uses the bytes as given; the
  module doc at recovery.rs:16-18 says the web client normalises). Whether the Android
  app and the host normalise was not checked. This is a real gap if a non-ASCII
  passphrase comes from a non-web client; needs a check of those callers.
- Spec line 1258-1259 "Today the node identity is the master identity": consistent with
  `identity_from_phrase`, but the host/firmware identity path was not traced.

Section 6 counts (final): 6.1 = 0; 6.2 = 0; 6.3 = 1 (21); 6.4 = 0; 6.5 = 0;
6.6 = 2 (22, 23 suspected); 6.6.1 = 0; 6.7 = 0; 6.8 = 1 (24).

## Section 7: Content of direct messages, files and fragments

### 7.1 Content types (checked, with the group and history rules)

Matches the code: type bytes 0x00-0x08, 0x0B, 0x0C, 0x0E, 0x0F (maarse-core/src/content.rs:29-72,
spec lines 1272-1284); `FILE_CANCEL` values 1 and 2 (content.rs:55-56); `RESYNC` 0x04
(content.rs:33); `PAGE_REQUEST` 0x05 (content.rs:34); `MAX_PAGE_PATH` = 60 and
`PAGE_MIME` = `text/x-maarse-page;deflate` (content.rs:138-140); `TEXT_Z` escapes ESC 254
and RUN 255 (maarse-core/src/textz.rs:10-11); group and history backbone op numbers
GroupStore 9, GroupFetch 10, HistoryStore 11, HistoryFetch 12 (maarse-host/src/dht.rs:602-605);
group limits 200 groups, 25 new per node, 500 messages, 128 KB, 30 days, 7 days idle
(maarse-host/src/group_store.rs:13-23), `PAGE_BYTES` = 3500 (group_store.rs:25), request
slack 10 min (group_store.rs:28); sensor history streams 2000, new per node 10, five
slots (maarse-host/src/node/sensor_history.rs:27-33, app.rs `--sensor-history-mb`);
group domains `maarse/group-proof/v1`, `maarse/group-history/v1`, `maarse/group-address/v1`
(maarse-crypto/src/lib.rs:314, 341, 355); history signature domain `maarse/history/v1`
and group request domain `maarse/group-request/v1` (sensor_history.rs:96,
group_store.rs:33).

Mismatches:

25. Spec 7.1 table (spec lines 1272-1284) omits three content types:
    `0x09 PERSON` (maarse-core/src/content.rs:43), `0x0A SEQ` (content.rs:49) and
    `0x0D BOARD_POST` (content.rs:66).
    Probably right: the code. The table is incomplete.

26. Spec line 1290 (sensor history limits): "1500 batches and 384 KB per stream".
    Code: `MAX_ITEMS` = 6000 batches per stream (maarse-host/src/node/sensor_history.rs:29-30,
    commented as "a batch an hour for 30 days, with room for two", 4320 for a sensor that
    writes every 10 minutes) and `MAX_STREAM_BYTES` = 1024 × 1024 = 1 MiB
    (sensor_history.rs:31).
    Probably right: the code (its comment explains the number). The spec figures look
    stale; both numbers differ (1500 vs 6000, 384 KB vs 1 MiB).

27. Spec lines 1308-1311 (page requests): the path rules are listed (allowed characters,
    no empty segments, no segment starting with `.`), but the spec does not say that the
    validator trims whitespace and leading and trailing `/` first.
    Code: maarse-core/src/content.rs:288-291 (`page_path`: `trim()` and `trim_matches('/')`,
    empty becomes `index`).
    Probably right: the code. Spec incomplete (minor).

Could not verify:

- Spec line 1292-1295 "about 230" codebook entries: a count of quoted strings in
  `BOOK` (maarse-core/src/textz.rs:15 onward, up to the closing `];`) gives 213. The
  count is by quote characters, so escaped quotes could change it. Not settled;
  "about 230" may be stale.
- Spec line 1296 "Short chat messages shrink to about 56 %" ("textz test"): a
  test result; not re-run.
- Spec lines 1295-1296 "the receiver expands it to TEXT before anything else looks at
  it": not traced.
- Spec line 1288 "at most about 3500 bytes": the code constant is `PAGE_BYTES` = 3500
  (group_store.rs:25); the reply encoder was not traced.
- Spec line 1288-1289: "the time may differ 10 minutes" (`REQUEST_SLACK_MS`, group_store.rs:28)
  and the "reads from the time it joined" / replica rules: the replica rules were not
  traced.
- Spec line 1286 and the group message rules (31-day age limit, the 2-minute / every
  5th / 10-minute signing rules, the message ID as the first 8 bytes of SHA-256):
  not found by grep (the `31`-day and 5th-message rules), and the code was not traced.
- Spec line 1290 "`--sensor-history-mb`": the option exists (maarse-host/src/app.rs:520,
  970-971); the "0 = refused" behaviour was not traced.
- Spec line 1290-1291: the history key derivation (master key and inbox chain number,
  device key without an account): not traced.
- Spec line 1276 "RESYNC ... sent as the first message of a new FS session": not traced.

### 7.2 File offer (checked)

Matches the code: `0x01 | file ID u64 LE | size u32 LE | chunk count u16 LE | chunk size u8
| key 32 | hash 16 | MIME length u8 | MIME | name` (maarse-core/src/content.rs:195-204,
decode at 209-222); `OFFER_FIXED` = 1 + 8 + 4 + 2 + 1 + 32 + 16 + 1 = 65
(content.rs:143); name capacity `Small` = 64 bytes (content.rs:145, 148-160), so a longer
name is refused.

Mismatches: none.

Could not verify:

- Spec line 1316-1320: the hash is "SHA-256(file)[0..16]": the code stores the field as
  `hash: [u8; 16]`; the computation of the hash on the sender side was not traced.

Section 7 counts so far: 7.1 = 3 (25, 26, 27); 7.2 = 0.

### 7.3 Chunks as fragments (checked)

Matches the code: `MAX_FILE` = 8 KiB (maarse-crypto/src/files.rs:18), `MAX_CHUNKS` = 64
(files.rs:20), `WINDOW` = 1 (files.rs:27), `CHUNK_TIMEOUT_MS` = 30 000 (files.rs:31),
`EARLY_RESENDS` = 4 (files.rs:36), `STALL_TIMEOUT_MS` = 300 000 (files.rs:40), early resend
only while `early < EARLY_RESENDS` and `patience < CHUNK_TIMEOUT_MS` (files.rs:298);
patience = ack timeout × (2 + hops) / 8, which is a quarter of the ack timeout times
(1 + hops/2) (files.rs:50-56); host values `FILE_WINDOW` = 8 (maarse-host/src/node.rs:67),
`FILE_WINDOW_LORA` = 1 (node.rs:72), `CHUNK_TIMEOUT` = 20 s (node.rs:74), `FILE_TIMEOUT`
= 600 s (node.rs:118), `FILE_CONFIRM_TIMEOUT` = 120 s (node.rs:121, used at node.rs:3017);
`CancelFile` = 0x38 (maarse-core/src/companion.rs:1467, 1595).

Mismatches: none.

Could not verify:

- Spec line 1326 "the 16-byte hash when all chunks are in": the check was not traced.
- Spec lines 1350-1351 "a sender gives up an offer not answered within 10 minutes":
  no 10-minute offer timer was found by a targeted grep (only the 120 s confirm and 600 s
  transfer timers were seen). Not settled.
- Spec lines 1336-1337 (host LoRa resend timeout "from the measured round trip, 2.5 to
  20 s"): not traced.
- Spec lines 1337-1338 "`maarse-host` ... allows larger files over TCP": `MAX_FILE` in
  maarse-host/src/pagefiles.rs:16 is 2 MiB, a different constant; the TCP file size
  rule was not traced.
- Spec lines 1347-1348 "count 255, send it your way" and the pull transfer: not traced.
- Spec lines 1370-1371 (`FileDone` with ok = false; radio nodes refuse the stopped file
  again): not traced.

### 7.4 Games between two contacts (checked)

Matches the code: the move marker is `" [mg1:"` followed by base64url and `]`
(maarse-hostrules/src/games/mod.rs:32; format comment at mod.rs:6); the rules are in
`docs/reference/games.md`, which exists.

Mismatches: none.

Could not verify:

- Spec line 1381 "From 0.9.23": release history.

Section 7 counts (final): 7.1 = 3 (25, 26, 27); 7.2 = 0; 7.3 = 0; 7.4 = 0.

## Section 8: Mailboxes and the backbone

### 8.1 Post offices (Deposit, MailSync) (checked)

Matches the code: `DEPOSIT_AFTER_MS` = 45 s (maarse-core/src/mail.rs:64); post office classes
0 none, 1 small, 2 medium, 3 large (mail.rs:66-69) in role flag bits 4-5
(appdata.rs:196-199; spec 1399-1402); hosts announce class 3 (maarse-host/src/node.rs:784);
radio nodes do not set a class (no assignment in firmware/common); best post office =
highest class then best SNR (router.rs:1829-1835; spec 1404-1406 "Home post office");
weekly inbox key: `maarse/inbox/next` step (maarse-crypto/src/person.rs:275), inbox tag
`0xF2`, `INBOX_OVERHEAD` = 68 (person.rs:217-222), `DEVICE_INBOX` = op 11 of PERSON
(maarse-core/src/content.rs:121; PERSON = 0x09, content.rs:43), state 35 bytes =
`INBOX_STATE_LEN` (person.rs:252); host files `mailkey.bin` and `mailkey-peers.bin`
(maarse-host/src/node/mailkey.rs:36-37); radio: `MBX1` at 0x620 (firmware/common/src/storage.rs:
21, 123-124), four contacts (firmware/common/src/node/mailkey.rs:28, `PEERS` = 4); keep
2 previous weeks (`KEEP_WEEKS` = 2, host mailkey.rs:35, firmware mailkey.rs:33); `Deposit`
ops STORE 0, SYNC 1, FETCH 2, DELIVERED 3, BUNDLE 4, RECEIPT 5 (mail.rs:45-56); sizes:
`MAX_BUNDLED` = 212 − 5 − 18 = 189 and `MAX_DEPOSITED` = 212 − 5 − 17 = 190
(mail.rs:75-78); radio receipt memory `MAX_STORED` = 16 (router.rs:658); mail ID = top 32
bits of the packet ID (mail.rs:81-82); receipt ID = packet ID (mail.rs:88-90); `REPLICAS`
= 3 (mail.rs:59); `MailSync` = packet type 14 (packet.rs:88) with `MAIL_SCOPE` = 2
(mail.rs:61); host `OWN_MAIL_AFTER_LINK` = 20 s, `ASK_MIN` = 10 min, `ASK_EVERY` = 6 h
(maarse-host/src/node/handover.rs:31-36); outbox record header 43 bytes = 8 + 16 + 8 + 1 + 8
+ 2 (handover.rs:40-45, `HEADER`); outbox file `outbox.bin` (handover.rs:44); the radio
retry values `DEPOSIT_AGAIN` = 180 s, `DEPOSIT_SILENT` = 60 s, `OUTBOX_GIVE_UP` = 600 s,
`OUTBOX` = 4 copies or the carry size (firmware/common/src/node.rs:82-87); host
`NO_OFFICE_RETRY` = 15 s and `RETRY_MAX` = 15 min (handover.rs:26-28); mailbox limits
100 per recipient and 7 days (maarse-hostrules/src/rules.rs:53-54).

Mismatches: none found.

Could not verify:

- Spec 1408-1412 and 1413-1420 (weekly key: once a week per contact; `DEVICE_INBOX` sent
  again after an hour; the inbox format used when the key is at most a week old): the
  send-side scheduler was not traced. The 35-byte size of the public body was read from
  the constant `INBOX_STATE_LEN`; the `InboxPublic::to_bytes` length was not checked.
- Spec 1420-1424 (`KEEP_WEEKS` meaning "current and the two previous weeks"; "one step
  a week since 1970"): the chain-step week counter was not traced.
- Spec 1443-1448 "A host that has an account uses the account's inbox chain": not traced.
- Spec 1461-1475 (the handover timing: 15 s then 1, 2, 4, 8 min, then every 15 min;
  "seven days"; `Held` and `Deposited` rules; `Undelivered` 10 min after sending):
  `NO_OFFICE_RETRY`, `RETRY_MAX` and `AFTER_LINK` were checked; the 1-2-4-8 minute steps
  and the `Held`/`Deposited` decision were not traced in full.
- Spec 1475-1478 (outbox copies per board, "4, 16 or 32"): the code gives 4 or
  `CARRY_MAX` (16 or 32 with the carry features; firmware/common/src/node.rs:82). Consistent.
- Spec 1501-1507 ("One path at a time", `Router::stop_resending`, `SEQ` shown once):
  `stop_resending` exists (router.rs:3142); the rules were not traced.
- Spec 1515-1517 "A host that is its own post office keeps up to 196 bytes": no 196-byte
  limit was found in the host code by grep. Not settled.
- Spec 1523-1530 (`BUNDLE` packing, one end-to-end ack, `CAP_BUNDLE` gating): the send
  path (node.rs:4105 gates on `CAP_BUNDLE`) was seen; packing not traced.
- Spec 1534-1538 "a host ... remembers a deposited copy for seven days": a 7-day keep
  is in handover.rs:309 via `RETRY_WINDOW_MS` + 600 s and `MAILBOX_TTL` (7 days from the
  rules). The exact rule was not confirmed.
- Spec 1548-1553 (three replica hosts by rendezvous score `packet_id(Deposit, host,
  recipient)`): `REPLICAS` = 3 was seen; the scoring function was not traced.
- Spec 1564-1566 "a post office's hello carries up to 4 path IDs of recipients with mail
  waiting": not traced (the `MAX_PER_NET` = 4 in dht.rs:229 is a DHT constant, not this).
- Spec 1582-1590 (retries after 5, 15 and 35 minutes; once a minute; "maarse-sim
  ... 40 %"): not found by grep; not traced.
- Spec 1555-1560 (`MailSync` payload: home PathId BE, 0xFFFF for none, at most 8 IDs,
  nonce u16; "every 6 hours"): the encoder was not read.
- Spec 1499-1500: "a host that hears from a replica ... reports `Deposited`": not traced.

Section 8.1 counts: 0 mismatches so far.

### 8.2 TCP packet links (checked)

Matches the code: backbone frame `length u16 LE | packet`, zero or above `MAX_PACKET`
closes the link (maarse-host/src/links.rs:475-477); `TCP_SNR` = 10 (links.rs:38);
keepalive idle 30 s and interval 10 s (links.rs:402-403, 409, 598); reconnect every 5 s
(links.rs:357, extra_links.rs:146); magic `D7 D7` (maarse-host/src/dht.rs:51), `MM`
(`MODEM_HELLO`, links.rs:41), both not valid frame lengths; region hello `0xFF 'R' 'G' |
strict (1) | count (1) | count × u16 BE` (links.rs:210, 239-249); capability bit 5
observe and bit 6 open channel names (dht.rs:101-105, Caps encode/decode at dht.rs:105,
129); observation magic `OBS2` (observe.rs:19), flags bit 0 fixed node (observe.rs:20),
2400 rows per minute for unlisted reporters (observe.rs:38, 442); open-channel
descriptor prefix `0xFF 'O' 'C'` (observe.rs:17, `PublicChannel::frame` at observe.rs:157-158),
sent as a length-prefixed frame before the channel packet (links.rs:435-441); serial
modem framing `0x40` host to node and `0xC0 | snr` node to host (links.rs:14-15, 1048-1049,
1118-1120); OTA mark `0xFF 'O' 'T'` (links.rs:44) and `0x7D` replies (links.rs:656, 778);
firmware chunk `CHUNK` = 240 (maarse-host/src/fwupdate.rs:53); `WINDOW` = 8 (fwupdate.rs:56).

Mismatches:

28. Spec line 1600-1601 ("A zero length or one above `MAX_PACKET` closes the link"), for
    backbone frames only: the rule holds in links.rs:475-477, but the serial and Wi-Fi
    modem stream readers accept one byte more, `MAX_PACKET + 1` (links.rs:578, 652), and
    accept a longer frame only when its first byte is `0x7D` or `0x7E` (links.rs:652-653).
    Probably right: the code (the modem stream carries a marker byte, so the length is
    one more). The spec does not mention the modem exception. Spec incomplete (minor).

Could not verify:

- Spec lines 1640-1650 (observation row layout: packet ID 8, age 2, type 1, hops 1,
  flags 1, SNR 1, path 2 bytes per repeater; flag bits 0-7): the row encoder in observe.rs
  was not read.
- Spec line 1652-1653 ("the receiver checks the timestamp within 30 seconds"): the
  collector's time check was not traced.
- Spec line 1663-1664 ("remember up to 256 such names") and "name up to 240 bytes" on
  line 1659: no constant for 256 or 240 was found for the descriptors (`names` cache not
  located). Not settled.
- Spec line 1679-1680 (Wi-Fi modem framing `length (u16 LE) | snr (i8) | packet`, host
  to node `length (u16 LE) | packet`): the Wi-Fi modem read path in links.rs (around
  646-660) was only partly traced; the serial path was checked.
- Spec line 1686-1690 "the node accepts only those five commands from the link, ignores
  the allow-older flag there, and refuses `OtaConfirm` without keep": firmware side
  (firmware/common/src/ota/fast.rs) not traced.
- Spec line 1699-1700 "measured ... about 40 KB/s" and "11-13 KB/s": a measurement; not
  re-run.
- Spec line 1683-1688 `OtaState` (0x9a) and `OtaInfo` (0x9b) numbers: to be checked in
  section 9.3.

Section 8.2 counts: 1 (28, minor).

### 8.3 DHT purpose and records (checked)

Matches the code: `MAX_PER_NET` = 4 (maarse-host/src/dht.rs:229); contacts file
`dht-contacts.txt` (node.rs:168, `save_contacts`/`load_contacts` at dht.rs:248-260);
`--min-peers` with backbone default 6 (app.rs:275); `K` = 8 (dht.rs:39), `ALPHA` = 3
(dht.rs:41), `RPC_TIMEOUT` = 3 s (dht.rs:56), `FULL_REPLICA_MAX` = 64 (dht.rs:63),
`RECORD_TTL` = 2 h (dht.rs:43), `REPUBLISH` = 30 min (dht.rs:45), `MOVED_AFTER` = 2 ×
REPUBLISH = 1 h (dht.rs:49), `MAX_EP` = 100 (dht.rs:57, 199, 268, 295); `RADIO_LIFETIME`
= 30 h and `HOST_LIFETIME` = 45 min (maarse-host/src/node/reach.rs:12, 15); the modem key
(maarse-core/src/modemauth.rs:9-11, 25-30: `CHALLENGE` `0xFF 'M' 'K'`, `RESPONSE`
`0xFF 'M' 'R'` after `0x7F`, `NONCE_LEN` 16, `TAG_LEN` 16); a backbone server requires the
key (links.rs:550-551, `set_modem_auth(cfg.backbone, ...)`); `--public-addr` required for
the server (app.rs:1077); the gateway proof extension of 136 bytes = 8 + 64 + 64 (dht.rs:571
`take(136)`); capabilities flags bits 0-6 (dht.rs:101-105, 129) and mail-free `u32::MAX` =
no limit (dht.rs:87); `Req::Caps` = request type 8 (dht.rs:601, 685) and response 0x86
(dht.rs:735, 809); the radio lifetime arithmetic (30 h, 12 h ±10 %, "about 27 h" and "about
13 h") is consistent: 1.1 × T < 30 h gives T < 27.3 h, and 2 × 1.1 × T < 30 h gives T < 13.6 h.

Mismatches: none.

Could not verify:

- Spec lines 1750-1755 "A store never replaces a record with one carrying an older
  announce ... keeps the new record if ...": the store function was not read in full.
- Spec lines 1770-1777 (host publishes its own and the link-announced addresses; "a
  repeated copy of a dated announce does not extend the lifetime"): reach.rs was seen
  only for constants.
- Spec lines 1784-1790 "A node that has moved" rule (drop the radio observation on a
  clearly newer gateway record): not traced.
- Spec lines 1794-1800 (gateway proof signed fields and the 136-byte extension): the
  length is confirmed (dht.rs:571); the signing input was not read.
- Spec line 1711-1713 ("`--no-post-office` answers `MailStore` with `Stored(false)`"):
  the `MailDelivered` case is `Stored(false)` (node.rs:5246); the `MailStore` branch
  was not found in the grep.
- Spec lines 1720-1722 (Wi-Fi modem status every 30 s: `Stats` twice, then `Radio`):
  not traced (the 0x7E counters path was seen at links.rs:660-661, 683, 715).
- Spec lines 1717 ("ten seconds, 16 frames" for the modem key answer): the 16-frame
  loop is at links.rs:589 (`for _ in 0..16` in the key challenge code); the 10 s timeout
  was not confirmed for that loop.

### 8.4 DHT wire protocol (checked)

Matches the code: `D7 D9` mutual magic (dht.rs:53) and `D7 D8` authenticated magic
(dht.rs:52), `D7 D7` (dht.rs:51); `MAX_MSG` = 4096 (dht.rs:64, 865, 947); request
types 1-7 (dht.rs:594-600, 674-684) and their bodies: `MailFetch` count u8 + u32 BE ids
(dht.rs:511-514, `get_ids`), `MailStore` length u16 LE (dht.rs:680-681); response types
0x81-0x85 (dht.rs:730-734, 787-799); `Nodes` count at most `K * 2` = 16 (dht.rs:742-743);
`Stored` ok as one byte (dht.rs:799); lookup rounds 20 (dht.rs:1001), `ALPHA` per round
(dht.rs:40-41); `MailDelivered` refused by an updated host with `Stored(false)` (node.rs:5246).

Mismatches:

29. Spec 8.4 request table (spec lines 1841-1846): lists types 0x01-0x07 only.
    Code: dht.rs:601 `Req::Caps` = 8, dht.rs:602-606 `GroupStore` 9, `GroupFetch` 10,
    `HistoryStore` 11, `HistoryFetch` 12 and `HistoryRegister` 13 (decode at dht.rs:685-715).
    Probably right: the code. The table is incomplete. The spec mentions 8 in 8.3, and 9-12 in
    7.1 text, but the table is the list a reader uses. `HistoryRegister` (13) is not
    described anywhere in the spec (grep found no other mention in 8.x).

30. Spec 8.4 response table (spec lines 1848-1854): lists 0x81-0x85 only.
    Code: dht.rs:735 `Resp::Caps` = 0x86 (decode dht.rs:809) and dht.rs:736 `Resp::GroupItems`
    = 0x87 (decode dht.rs:810). The spec mentions 0x86 in 8.3 and 0x87 in 7.1 text.
    Probably right: the code. The table is incomplete.

Could not verify:

- Spec line 1856 "`FindValue` returns `Value` if the record is stored, otherwise
  `Nodes`": not traced in the handler.
- Spec lines 1808-1813 (the mutual identity exchange, 64-byte identity and 64-byte signature
  over both challenges and the request): the verify functions are at maarse-crypto/src/lib.rs:87-99
  (`verify_dht_request`, `verify_dht_reply`); the caller was not traced.
- Spec line 1814 "An eligible, explicitly configured endpoint can try older exchanges": not traced.

Section 8 counts so far: 8.1 = 0; 8.2 = 1 (28, minor); 8.3 = 0; 8.4 = 2 (29, 30).

### 8.5 Full replication (checked)

Matches the code: `FULL_REPLICA_MAX` = 64 (maarse-host/src/dht.rs:63); the store-on-all rule
applies when the table holds at most that many contacts (node.rs:5295); on a new backbone
link the host clears `published` on everything it heard so it republishes at the next
maintenance (node.rs:1127-1135, `is_backbone` check and `announce_on(Only::Backbone)`);
the module doc states the same (dht.rs:18-24). A lookup then connects to the gateway as a
normal TCP peer (not separately traced; no mismatch found).

Mismatches: none.

Section 8 total: 8.1 = 0; 8.2 = 1 (28, minor); 8.3 = 0; 8.4 = 2 (29, 30); 8.5 = 0.

### 9.1 Framing and 9.2 Commands (checked)

Matches the code: `MAX_FRAME` = 300 and `MAX_TEXT` = 240 (maarse-core/src/companion.rs:25-26),
`PROTOCOL_VERSION` = 2 (companion.rs:27); the decoder rejects length 0 or above `MAX_FRAME`
and drops one byte to resynchronise (companion.rs:2171-2176); text is cut to 240 bytes
(companion.rs:1314-1316). Command decode arms match the spec table for 0x01-0x0f, 0x10-0x13,
0x18-0x1c, 0x20-0x27, 0x28-0x29, 0x2b, 0x2c, 0x2d, 0x34, 0x39, 0x40, 0x44-0x4f (decode at
companion.rs:1479-1599 and encode at 1329-1471). Field layouts checked: FileBegin, FileData,
FileEnd, GetStats (24 keys, companion.rs:1510), SetRadio with the optional trial byte
(companion.rs:1511-1514; a remote SetRadio without the byte becomes a 5-minute trial,
radiotrial.rs:10-13, node.rs:2320-2332), JoinPrivateChannel, SetBlePin (not above 999999 and
not 123456, blepair.rs:16, node.rs:2000), SetBleName (20 characters, blepair.rs:91), SetWifi,
SetModemKey (empty removes the key, node.rs:1895), SetFriends (32 kept on a radio,
firmware/common/src/node/files.rs:83; 1000 on the host, maarse-host/src/node.rs:124),
GetHistory etc. (maarse-host/src/history.rs). Firmware answers 0x14 and 0x30-0x33 with an error
(firmware/common/src/node.rs:1918; companion.rs:16-18), as the spec says at line 2030-2031.

Mismatches:

31. Spec 9.2 table lacks command 0x2E `PostBoard` (spec has no row). Code: companion.rs:1568-1573
    (decode) and 1426 (encode); the firmware handles it at firmware/common/src/node.rs:1769.
    Probably right: the code. Spec incomplete (medium).
32. Spec 9.2 table (spec line 1948 "0x35–0x37 reserved (linked devices)") says these codes are
    reserved, but the code defines `0x35 LinkDevice` (companion.rs:1592, encode 1464),
    `0x36 GetPerson` (companion.rs:1593, 1465) and `0x37 PersonSetup` (companion.rs:1594, 1466);
    the doc comments at companion.rs:278-296 describe them. Probably right: the code. Spec out of date (medium).
33. Spec 9.2 table lacks command 0x38 `CancelFile` (only mentioned in text at spec lines 1369-1370
    and in the 0x4e row at 1927). Code: companion.rs:1595 (decode), 1467 (encode). Spec incomplete (low).
34. Spec 9.2 table lacks 0x3A `SetSite` and 0x3B `GetSite` (only a passing mention at spec line 2303).
    Code: companion.rs:1565-1566, 1423-1424; doc at companion.rs:206-211. Spec incomplete (low).
35. Spec 9.2 table row 0x33 says "reserved for history" but the history module documents a
    command 0x33 `Delete` (conv (16) | flags (1) | unix (u32) | content). Code: maarse-hostrules/src/history.rs:11
    (`CMD_DELETE` = 0x33), maarse-host/src/history.rs:46-49. The spec does not describe it.
    Probably right: the code (the command is implemented in maarse-host/src/node/hist.rs:199). Spec incomplete (medium).
36. Spec 9.2 row 0x30 says "count (1)" and host only; the history module adds `conv` all-zeros = all
    conversations and count at most 200 (maarse-host/src/history.rs:40-42). Minor omission (low).
37. Spec 9.2 row 0x4f SetFriends says `addresses (16 each)`; the code takes the rest as text
    (companion.rs:1469 / decode 1597) and the host splits it in 16-byte chunks
    (maarse-host/src/node.rs:3230). Same wire format, just not described as a 16-byte list (low, wording).

Could not verify:

- Spec 9.2 row 0x18 `OtaBegin | req (2) | flags (1) | manifest (112)`: the code reads the manifest
  as "rest of frame" (companion.rs:1575). The 112-byte length check was not traced in the firmware.
- Spec 9.2 row 0x0c `Remote`: frame "(type + content, no length)" matches the code as `text`
  (companion.rs:1517), but the 240-byte cap applies (not checked against the spec's limit).
- Spec 9.2 row 0x44 ConfirmRadio "with a trial reply Radio with the settings in use" (node side not traced).
- Spec line 2030-2031: "firmware answers commands it does not know ... with `Error`": firmware
  error text confirmed for 0x14 only; other unknown codes not traced.

### 9.3 Events (checked)

Matches the code for: 0x81 Info (companion.rs:1622-1626, fields in order), 0x8c FileDone
(1695-1699), 0x96 FileLimit (1757-1761, flags bits 0-1), 0x9e MessageInfo (1714), 0xa0
TraceResult (1769-1779: req, dest, k, k × path ID, m, m × SNR out, SNR back in one list),
0xa6 Wifi, 0xab Power (1875-1885, fields in spec order), 0xac Alert (1850-1852: issuer,
serial, issued, AlertMeta, hops, trust, name length, name), 0xb4 IdentityChanged (1848),
0xc1 BlePin (1796), 0xc3 ScanStarted (1799), 0xc4 BleName (1797), 0xc5 FastOta (1740), 0xc0 DhtLine
(1795), 0x8f Error (1763), 0x95 Regions (1727), 0x9a OtaState (1729), 0x9b OtaInfo (1738).
Event type values 0x81-0x8f, 0x90, 0x91-0x98, 0x9a-0x9f, 0xa0-0xa7, 0xab, 0xac, 0xc0-0xc7 are as the spec says.

Mismatches:

38. Event code 0xB9 is used for two different events. The spec defines `0xB9 SweepRecState`
    (spec line 2219; companion.rs:747, 1811 encode, 2060 decode). The host history module defines
    `EV_DELETED = 0xB9` (maarse-hostrules/src/history.rs:12), documents it at
    maarse-host/src/history.rs:59 and sends it at maarse-host/src/history.rs:387. The Android app
    decodes 0xb9 twice: Proto.kt:345 as SweepRecState and Proto.kt:391 as Deleted. The web client
    does the same: maarse-client/index.html:2475 (SweepRecState) and :16772 (deleted). Which side is
    right: the spec and the companion protocol agree on SweepRecState, so the history `Deleted` event
    most likely has to move to a free code. The spec does not document `Deleted` at all.
    HIGH severity: a client cannot tell the two apart from the code alone; the Android and web clients
    will misread one of them depending on the order of the `when` arms (it is the same code value).
    Needs a decision by the user or the maintainer; not changed here.
39. Spec 9.3 table lacks event 0xB8 `PersonBackup` (companion.rs:842, encode 1872, decode 2106:
    "a backup was written; its 6-word code"). Probably right: the code. Spec incomplete (medium).
40. Spec 9.3 table lacks 0xBB `Site` (companion.rs:1819; reply to 0x3A/0x3B). Spec incomplete (low).
41. Spec 9.3 table lacks 0xBE `Gps` (companion.rs:1794), 0xBF `Sweep` (1808-1810) and 0xB9
    `SweepRecState` (1811): spec mentions them only in the experimental text at spec lines 2159-2164
    and 2219. Spec incomplete in the table only (low).
42. Spec line 2470 says "The host sends `0xbc` proof chunks". Under spec lines 1891-1892 (9.1) the convention
    is that event types are >= 0x80 and sent node to client. The code defines 0xBC as an event
    (`Event::MeshCoreProof`, companion.rs:845, 1873, 2107). Direction unclear: the spec wording
    suggests a host-to-client frame of the same kind. Not settled from the code alone; spec 9.3 table
    has no row for 0xBC (low).
43. Spec 9.3 table row 0xB0-0xB3: "host only, see history.rs" with no fields. Matches the code
    (maarse-hostrules/src/history.rs:15-18), so no mismatch; noted for completeness.

Could not verify:

- Spec 9.3 row 0xa3 NodeInfo (role/person forwarded "since 2026-11-27"): the TLV encoder was not traced.
- Spec 9.3 row 0x91 Stats "at most 59 pairs": the cap was not traced.
- Spec 9.3 row 0x9d GroupMark and 0x99 Group fields: not traced.
- Spec 9.3 row 0xb0 HistoryItem field order: matches the doc at maarse-host/src/history.rs:52-56 but the
  encoder was not traced.
- Spec 9.3 row 0x97 Held / 0x98 Undelivered "from 0.9.23": version tags are not checked.

Section 9 counts so far: 9.1 = 0; 9.2 = 7 (31-37); 9.3 = 6 (38-43; 43 is a non-mismatch note, so 5 real: 38-42).

### 9.4 Error codes and state values (checked)

Matches the code: error codes 1-9 (maarse-core/src/companion.rs:1194-1203); OTA states 0-7
(companion.rs:556-569, `IDLE`..`ROLLED_BACK`); fast states 8-11 (companion.rs:571-577); Wi-Fi
states 0-3, 10-12 (companion.rs:55-67). Firmware trial length 15 min (firmware/common/src/ota.rs:55
`TRIAL_SECS` = 15 * 60; trial started at ota.rs:132). Report schedule: `REPORT_WAIT` = [4, 15, 30, 60]
seconds, applied as intervals from the previous report, four at most (firmware/common/src/ota.rs:61, 183),
and it stops when the administrator is heard (ota.rs:171-181, `heard_from`). The host side:
`START_AGAIN` = 25 s (maarse-host/src/fwupdate/fast.rs:56), `READY_WAIT` = 120 s (fast.rs:49),
`ASK_FIRST` = 25 s and `ASK_EVERY` = 15 s (fast.rs:77, 79 region), `CONFIRM_AGAIN` = 7 s with
`confirms.min(3)` giving 7, 14, then 21 s (fast.rs:87, 306). The counter moved 60 s ahead on restart:
`last_control = max(last_control, unix_now() + 60)` (maarse-host/src/node.rs:2654). Watchdog 60 s
(firmware/common/src/health.rs:12, `TIMEOUT_S` = 60).

Mismatches: none in 9.4 (the spec's "from 0.9.21/0.9.22" version tags were not checked).

Could not verify:

- Spec lines 2080-2082 "the host ... moves its remote command counter 60 s ahead ... up to what it had
  reserved": matched by node.rs:2654 (`up to 60 s`); the reserved-counter logic on the node side
  (section 9.7) was not traced.
- Spec lines 2070-2072 ("while the radios switch, the route ... for a fast update already when the radio
  switches"): not traced.
- Spec lines 2068-2070 "`OtaState` ... the previous firmware reports state 7 from `OtaStatus` until the
  next `OtaBegin`": not traced beyond the state constant.
- Spec lines 2076-2078 "A host ... sends `OtaConfirm` again after 7, 14 and then every 21 s until the node answers
  state 0": matched by fast.rs:306-317 (the 'until state 0' stop was not traced).

### 9.5 Structures (checked)

Matches the code: radio config (16) byte layout (companion.rs:939-955: freq u32, bw u32, sf, cr,
tx power i8, duty u16, preamble u16, announce quarters) and the EU default values (companion.rs:925-934:
869 525 000 Hz, 125 kHz, SF9, CR 5 (4/5), 22 dBm, 100 permille, preamble 16, announce 0). Sharing (10)
(companion.rs:464-483: precision u8 clamped to 3, lat/lon i32 1e-7 degrees, flags bit 0 telemetry,
bit 1 moves, bit 2 carry). Neighbour (15) (companion.rs:1785-1790 and the struct at 504-511: id u16,
prefix 4, SNR i8, RSSI i16, age u32, count u16 = 15 bytes).

Mismatches:

44. Spec 9.5 defines a `range config (15)` structure: mode (1) | flags (1) | interval s (u16) | sf mask (1) |
    per step (1) | pad (1) | lat (i32) | lon (i32) (spec line 2107-2108). No such structure exists in the
    code: a search of the repo (maarse-core, maarse-host, firmware, Android, web client) finds no
    `RangeConfig`, no `range config` and no `sf_mask`/`per_step` field. The spec copy in
    radiolab/work/sim-study-2026-11-30/sim-check/src/docs/protocol-spec.md:1841 also has it. Probably
    right: the code (the structure is not implemented, the spec is stale or describes a removed or planned
    feature). Not confirmed by the owner (medium: the spec promises a structure the protocol does not have).

Could not verify:

- Spec 9.5 "sharing (10)" with `precision (1)` range limit (the code clamps to 3; the spec gives no range).
- Spec 9.5 "neighbour (15)" field order: matches the struct and the encoder order; the decoder side in the
  Android and web clients was not checked.
- Spec 9.5 "EU default" as the default in firmware for a fresh radio: `EU_DEFAULT` exists (companion.rs:925),
  but the code that uses it for the first boot was not traced.

Section 9 counts so far: 9.1 = 0; 9.2 = 7 (31-37); 9.3 = 5 (38-42); 9.4 = 0; 9.5 = 1 (44). Mismatch 43 is a non-mismatch note.

### 9.6 Stats keys (checked)

Matches the code (maarse-core/src/companion.rs:1009 `pub mod stat`, keys 1-101 at 1011-1125 and
103-126 at 1127-1175): keys 1-8, 10-20, 30-54, 60-77, 80-101, 103-126 have the names and numbers
the spec gives (checked key by key, including 82 external power, 98 mobile, 99 quota, 100 await key,
101 outbox, 116/117 GPS lat/lon x 10^7, 118 radio trial seconds, 119 battery minutes, 120 basis,
121-124 currents, 125 fall, 126 firmware slots). Frame split: the first `Stats` set (firmware
`stats()`, firmware/common/src/node.rs:3117-3177) has no 60, 61, 70, 93-101; `more_stats()`
(node.rs:3178-3200) has 60, 61, 70, 93-101 and 126; the 25-value chunks over remote control
(node.rs:2305, 2398). The 59-value cap is consistent with the 300-byte frame limit. `FIRMWARE_SLOTS`
only when the board has rollback (node.rs:3180-3181). Local-only and remote handling of `GetStats`
and `GetNeighbors` (ext.rs:342-346, first 8 neighbours) matches section 9.7 of the spec.
Modem fallback after 60 s without host (node.rs:475 `MODEM_FALLBACK_AFTER` = 60 s; matches the
"from 0.9.23" statement in 9.6, which the spec states as 60 s).

Mismatches:

45. Stats key 102 `MODEM_FALLBACK` (1 when a Wi-Fi modem works as an ordinary node; companion.rs:1127-1128,
    sent by firmware/common/src/node.rs:3198) is not in the spec's key list (spec goes from 101 to 103,
    spec line 2117-2121). Probably right: the code. Spec incomplete (low).
46. The spec's description of the second `Stats` frame (lines 2153-2154: "the post office counters (60,
    61, 70) and keys 93–101") is incomplete: the code's second frame also carries 102, 118 and 126
    (node.rs:3178-3200). Probably right: the code. Spec incomplete (low; same root cause as 45).

Could not verify:

- Spec 9.6 (line 2148) "116/117 are sent only to a directly attached companion ... never in a remote-control reply":
  the filter for remote replies was not traced.
- Spec 9.6 "In modem mode the firmware answers GetStats and GetRadio without leaving modem mode": not traced.
- Spec 9.6 "Clients must ignore unknown keys": client side (Android, web) not traced.
- Spec 9.6 battery basis codes 0-3 and the fall measurement key 125: the calculation was not traced.

### 9.7 Local-only commands (checked)

Matches the code: the remote reserve size of 60 counter values (firmware/common/src/node.rs:2243
`RESERVATION` = 60), and the persistent reserved counter (node.rs:2242-2250; reserve refused until
counters are ready, node.rs:2244 and 2301-2302). Remote handler accepts GetStats/GetStatsKeys,
GetNeighbors, GetRadio, SetRadio, SetRadioTrial, ConfirmRadio, SetBlePin/GetBlePin, SetBleName/GetBleName,
SetName/GetName, SetRegions/GetRegions, SetSharing/GetSharing, SetSite/GetSite, SetRole, SweepRecStart/Stop/Status,
Sensor and the OTA commands (node.rs:2302-2417); everything else is denied (node.rs:2446), including
`SetAdmins`, `SetWifi`, `SetIdentity` (node.rs:1845, 1899, 1968 are local arms; the remote fall-through
denies them). Radio change on trial: default 5 min and max 30 (maarse-core/src/radiotrial.rs:10-13, 45),
`ConfirmRadio` saves (node.rs:2336), `SetRadio` through Remote starts the trial with 0 minutes = default
(node.rs:2320-2328). Setters reserve a counter as state-changing (node.rs:2291 `updates_node` list).

Mismatches: none, except the remote `Sensor` command, which the code also treats as state-changing for
some operations (node.rs:2291-2293) and the spec does not mention (not counted; low).

Could not verify:

- Spec 9.7 "a radio whose stored counters cannot be read ... refuses state-changing remote commands until the
  administrators are set again locally": the refusal text at node.rs:2301-2302 matches; the flash read path was not traced.
- Spec 9.7 "the administrator list stays local-only": SetAdmins is local-only (node.rs:1845, remote fall-through denies it).
- Spec 9.7 "a reboot during the trial returns to flash settings": not traced.

### 9.8 The Bluetooth code (checked)

Matches the code: factory code 123456 `DEFAULT_PIN` (maarse-core/src/blepair.rs:18) and "cannot be set again"
(node.rs:2000); `MAX_BONDS` = 4 (blepair.rs:89); failed pairing refusal: three free tries, then 10 s,
doubling to at most 1 h (blepair.rs:39-40, 56-60, `FREE_TRIES` = 3, `LONGEST_WAIT_MS` = 1 h); code range
0-999999 (blepair.rs:16, 22).

Mismatches: none.

Could not verify:

- Spec 9.8 "while it has that code, it takes only GetInfo, GetBlePin and SetBlePin over Bluetooth ... sends only
  Info, Error and BlePin": the Bluetooth gate was not traced (firmware/nrf/src/ble.rs, firmware/esp/src/ble.rs).
- Spec 9.8 "Changing it forgets the paired devices and drops the connection, except for the Bluetooth client that
  sent the change": not traced.
- Spec 9.8 "LE Secure Connections pairing ... passkey" and "no notifications before encryption": the BLE stack
  configuration was not traced.

### GFSK fast update (spec's second "9.7", checked)

The second heading is numbered 9.7 in the spec (line 2332), duplicating "### 9.7 Local-only commands" (line 2286).
Renumbering is needed (see mismatch 47 below).

Matches the code: sync word `6A D3 1C E5` (maarse-core/src/fastota.rs:60); profiles 0 and 1 with 100 kbit/s and
25 kHz deviation (rx bandwidth code 0x12 = 187.2 kHz) and 200 kbit/s, 20 kHz (0x0A = 234.3 kHz)
(fastota.rs:54-57); preamble 64 bits (fastota.rs:55-56); PA ramp code 0x02 = 40 us (fastota.rs:45-47);
10 % duty band `BAND_PERMILLE` = 100 (fastota.rs:38-39); fragment 244 bytes = (255 - 8) & !3
(fastota.rs:14-20); frame types data = 1, poll = 2, status = 3 (fastota.rs:283-285); data header 8 bytes
(type 1 + session 2 + block 2 + fragment 1 + block length 2); `SWITCH_LOCAL` = 0.3 s (firmware/common/src/ota/fast.rs:15);
`SWITCH_REMOTE` = 8 s (fast.rs:16); `IDLE_MS` = 10 s (fastota.rs:113); `TOTAL_MS` = 5 min (fastota.rs:115);
`DBM_OWN` = -128 (fastota.rs:31) and `session_dbm` (fastota.rs:34-36).

Mismatches:

47. Spec numbering: two sections are numbered 9.7 (spec lines 2286 and 2332) and 9.8 precedes the second 9.7
    (spec line 2314). Spec error (low).
48. Spec 9.7 GFSK "Output power: dbm in FastOtaStart and FastOtaSend is -9 to 22, or -128" (spec
    line 2362). The code passes any value through (`session_dbm`, fastota.rs:34-36, the decoder reads `dbm` as
    i8 at companion.rs:1580-1581) and no range check was found on the path. Not confirmed whether the host
    or firmware clamps it. Could not verify; possibly a missing validation (low-medium: a value outside -9..22
    other than -128 would go to the radio unchecked, unless the SX126x driver clamps it).
49. Sweep `sweeps` of 255 (spec 9.6 experimental text, spec lines 2162-2163: "255 = until stopped or 2 minutes"). Code: sweeps is
    a count (firmware/common/src/radio.rs:431-447 `left = req.sweeps`, loop `while left > 0`); no special value for 255
    found; the run is capped at `SWEEP_MAX` = 120 s (radio.rs:422, 431). So 255 means "255 sweeps, at most 2 minutes".
    Probably right: the code (short sweeps can finish 255 times within 2 minutes). Spec imprecise (low).

Could not verify:

- Spec GFSK "the host also leaves 2 ms between firmware data frames": no 2 ms pause found in maarse-host/src/fwupdate*.rs
  or the firmware radio path (grep for 2 ms / `from_millis(2)` empty). Not confirmed.
- Spec GFSK "the sender checks the CRC of a block ... (from 0.9.23)" and "polls, sends missing fragments, waits 2 ms and
  polls again": the sender loop was not traced.
- Spec GFSK "the sender refuses a session that does not fit in what is left of the hour": the airtime check (fastota.rs:655
  test `airtime_of_a_whole_image_fits_the_hour`) exists but the refusal path was not traced.
- Spec GFSK "CRC-32 (IEEE, little-endian)" and "whitening, CRC 2 bytes": the radio config was not traced beyond the constants above.
- Spec GFSK "a WisMesh Tag loses USB data" (rationale): not verifiable here.

Section 9 counts: 9.1 = 0; 9.2 = 7 (31-37); 9.3 = 5 (38-42); 9.4 = 0; 9.5 = 1 (44); 9.6 = 2 (45-46);
9.7 local-only = 0; 9.8 = 0; GFSK 9.7 = 3 (47 numbering, 48 power range, 49 sweeps 255).
Overall section 9 mismatches (real): 7 + 5 + 1 + 2 + 3 = 18 items (numbered 31-49, with 43 a non-mismatch note).
