# Component: crypto (`maarse-crypto/`)

Identities, signatures and every end-to-end encrypted or signed format. The
crate is `no_std` outside its own tests, forbids `unsafe` and does no I/O:
callers give the buffers, the random generator, the time and the storage.
Feature `fast` (default) adds Ed25519 base point tables; `firmware/common` and
`firmware/nrf` build without it.

Protocol text: `docs/protocol-spec.md`. Packet and content types live in
`maarse-core` (`content.rs`, `router.rs`, `stamp.rs`), not here.

## Files

| File in `src/` | Owns |
|---|---|
| `lib.rs` | `Identity`, `PublicIdentity`, address, announce, delivery proofs, DHT and group signatures, channel keys, safety numbers |
| `seal.rs` | static direct messages, channel messages, file chunks, `CryptoError` |
| `ratchet.rs` | forward secrecy sessions, `SessionStore`, `FixedStore`; tests in `ratchet/tests.rs` |
| `person.rs` | linked devices: certificates, device list, inbox chain, inbox mail, account backup, link words |
| `person_v1.rs` | certificates and lists up to 0.9.22, read for carry-over |
| `recovery.rs` | 24-word phrase (BIP39) to master identity; `bip39_english.txt` |
| `meshcore_access.rs` | a linked device proves itself to a MeshCore backbone service |
| `files.rs` | file transfer state machines without heap |
| `alert.rs` | signed alerts, issuer certificates, replay guard |
| `bulletin.rs` | signed bulletins |
| `sealed_box.rs` | lock to a public key, anonymous writer (sensor readings) |
| `ota.rs` | firmware manifest, release signature, chunked receiver |

## Identity

An identity is an Ed25519 key and an X25519 key; stored as 64 secret bytes
(`Identity::to_secret_bytes`). The address is SHA-256(sign || dh), first 16 bytes
(`PublicIdentity::address`).

Announce payload (`Identity::announce`, `verify_announce`): keys 64 | timestamp
u32 BE | app length 1 | app data | signature 64. `verify_announce` checks that
the destination address matches the keys and the signature; the timestamp is
**not** checked, the caller must. App data is at most `MAX_APP_DATA`, so that a
stamped announce fits one packet.

`safety_number` is 60 digits, order independent, from two `safety_fingerprint`s
(`SAFETY_ITERATIONS` = 512). The web client repeats it in JavaScript
(`maarse-client/index.html`); both share a test vector.

## Direct messages

| First byte | Format | Overhead | Made by / read by |
|---|---|---|---|
| random (part of `e_pub`) | static | `DM_OVERHEAD` 64 | `seal::seal_direct` / `seal::open_direct` |
| `0xF0` `ratchet::INIT` | session, first messages | `FS_OVERHEAD` 69 | `Session::seal` / `open_fs` |
| `0xF1` `ratchet::RATCHET` | session | 69 | same |
| `0xF2` `ratchet::COMPACT` | session, short form | `COMPACT_OVERHEAD` 22 | `Session::seal` / `open_compact` |
| `0xF2` `person::INBOX` | mail to a weekly inbox key | `INBOX_OVERHEAD` 68 | `seal_inbox` / `open_inbox` |

Telling them apart: there is no version field, only trial.

1. Host `Node::open_direct` and firmware `on_data` first try the inbox form
   (host `try_open_inbox`, firmware `mail_open`, using `inbox_header` to pick
   the key). `INBOX` and `COMPACT` are the same byte: if no held key opens it,
   the ordinary formats are tried.
2. `ratchet::open` then branches on byte and length: `0xF2` to `open_compact`,
   `0xF0`/`0xF1` to `open_fs`, both falling back to `open_direct` on failure (a
   static message can start with any byte); everything else is static.

Static: `e_pub 32 | sender XOR mask 16 | ciphertext | tag 16`. The mask needs
only `DH(e, recipient)`, the key also `DH(sender, recipient)`, which
authenticates the sender. The recipient needs the sender's public keys
(`lookup`), else `CryptoError::UnknownSender`; callers keep the message and ask
for the announce.

### Ratchet

Long header: `type | ratchet key 32 | masked sender 16 | n u16 LE | pn u16 LE`,
all authenticated. Compact header: `0xF2 | session id 3 | n u16 LE`.

- Send: `seal` / `seal_compact` (`fs_ok`: peer does forward secrecy;
  `compact_ok`: peer announces `CAP_COMPACT`) use or create the session
  (`Session::initiate`). **Any session error falls back to the static format
  silently**, including a text over `MAX_FS_TEXT` in the long form.
- `Session::seal` decides the step and the form. Without compact support it
  steps at every turn. With it, after the first step, a step waits for
  `STEP_EVERY` = 8 messages; the short form needs `FULL_FIRST` = 2 long messages
  in the chain and `confirmed` (the peer built on the chain, or
  `Session::confirm` after an acknowledgement).
- `force_full` makes the next message long: set on a static message from a
  peer with a session (`note_static`), and by callers on an announce.
- Receive: every attempt runs on a clone; the session changes only when the
  message opens. Skipped keys: `MAX_SKIP` = 8 kept, `MAX_JUMP` = 512 ahead at
  most (`skip_to`).
- Errors from `open_fs`: `NoSession` (ratchet, no session), `Desync` (unknown
  ratchet key, does not open), `UnknownSender` (init only). Callers answer with
  `reset` and a `content::RESYNC` message (host and firmware `resync`).
- Replacing (`replace_session`): a `proven` session is kept as backup until the
  new one is proven (`session_proven`, `keep_opened_backup`, `open_backup`).
  `OLD_INITS` = 4 init keys are remembered so a recorded init cannot return.
  Simultaneous start: the init from the lowest address wins.

Stores: `SessionStore` is implemented by `FixedStore<N>` (firmware,
least recently used evicted, one backup in total) and by host `Sessions`
(`maarse-host/src/sessions.rs`, on disk, never reuses a message number:
`send_position`, `advance_send`). `Session::to_bytes` writes version 3 and
`from_bytes` also reads 1 and 2. All message nonces in sessions and static
messages are zero because each key is used once. The module calls itself a draft
awaiting external review.

`ratchet::forge_sender_for_test` is public test support.

## Channels and groups

Channel message: `nonce 8 | ChaCha20-Poly1305(sender 16 | text) | tag`
(`seal_channel`, `open_channel`; `open_channel`'s `out` needs 16 spare bytes).
The sender is **not** authenticated. Keys: `hashtag_key`, `public_channel_key`;
destination `channel_address`.

Private groups with members derive a signing key from the channel key
(`group_public`, `group_address`, `sign_group_request`,
`verify_group_request`). `sign_group_request` signs the data as given: the
caller must put a context in it. Users: host `node/groups.rs` and
`node/sensor_history.rs`.

## Signatures and their domains

| Context string | Signs | Functions |
|---|---|---|
| `maarse/announce/v0` | announce | `announce`, `verify_announce` |
| `maarse/group-proof/v1` | member's sender proof | `sign_group_proof`, `verify_group_proof` |
| `maarse/bundle/v1` | mail bundle arrived | `sign_delivery`, `verify_delivery` |
| `maarse/dht-reply/v1`, `dht-request/v1`, `dht-route/v1` | DHT (host `dht.rs`) | `sign_dht_*`, `verify_dht_*` |
| `maarse/meshcore-access/v1` | service request | `meshcore_access::sign_request`, `verify_request` |
| `maarse/device/v2`, `devlist/v2` | linking | `DeviceCert`, `DeviceList` |
| `maarse/device/v1` | old certificate | `person_v1` |
| `maarse/alert/v2`, `alert-cert/v1` | alerts | `alert::sign`, `sign_cert` |
| `maarse/bulletin/v1` | bulletins | `bulletin::sign`, `verify` |
| `maarse/firmware/v1` | OTA manifest | `Manifest::sign`, `verify_signature` |
| `maarse-release-v1` + newline | SHA256SUMS | `sign_release`, `verify_release` |

`receipt_proof` is not a signature: 8 bytes of HKDF over the static DH secret,
recipient and SHA-256 of the sealed payload, so only sender and recipient can
make it (router delivery proof; callers `proof_to` in host and firmware).

## Files

The offer (`content::FileOffer`: file key, size, chunk count, SHA-256/16) goes
as a direct message. Chunks are `file_id u64 | index u16 | data | tag`
(`seal_chunk`, `chunk_header`, `open_chunk`), nonce = file id and index, at most
`CHUNK_DATA` bytes. A (key, file id, index) triple must never carry two
different plaintexts. The host also seals the recipient's file requests with the
file key, at indices from `PULL_REQ_INDEX` 0x8000 so they never meet data chunks
(`send_pull_request`, `on_sealed_request` in `node.rs`).

`files::Upload` (client to node), `Outgoing` and `Incoming` are used by
`firmware/common/src/node/files.rs`. The host node has its own transfer code in
`node.rs` and uses only the chunk functions.

Limits: `MAX_FILE` 8 KiB, `MAX_CHUNKS` 64 (one bit each in a `u64`), `WINDOW` 1,
`CHUNK_TIMEOUT_MS` 30 s, `EARLY_RESENDS` 4 (shorter wait from
`chunk_patience_ms`), `STALL_TIMEOUT_MS` 5 min, `ANSWER_TIMEOUT_MS` 10 min
before `Outgoing::go`. `Incoming::accept` sets `accepted = true`; a caller that
must ask the user clears it. `Incoming::on_chunk` checks the hash after the last
chunk.

## Alerts and bulletins

Both are plaintexts inside channel messages on `#bulletin`
(`bulletin::channel`), so repeaters forward them unchanged.

- Bulletin: `0xB1 | timestamp u32 BE | signature | text`. `verify` accepts only
  a signer in the configured list whose address is the channel message's sender.
  It has no replay or expiry check.
- Alert: `0xB2 | flags | serial | issued | expires (minutes) | event | severity
  | reference (update, cancel) | area (optional) | text | signature`, big endian.
  `parse` verifies nothing. `verify` accepts a configured key without limits, or
  the first certificate for the issuer, which limits events, severity and the
  latest issue time.
- Certificate: `0xC1`, signed by a root key (`sign_cert`, `verify_cert`), name at
  most `MAX_NAME` 24. Its expiry is compared in `verify`, against the alert's
  `issued`.
- `ReplayGuard::check`: `Future` (over `MAX_FUTURE_S` 600 s ahead), `Expired`,
  `Repeat` (same issuer and serial, last `N` kept), `New`. Without a clock the
  newest issue time seen is the lower bound.

Callers: `maarse-host/src/node/alerts.rs` (guard of 256), host `app.rs`
(certificates), `maarse-sim-wasm`.

## Linked devices and recovery

`recovery`: entropy 32 bytes, 24 words, BIP39 seed (PBKDF2-SHA512, 2048), HKDF
with `MASTER_SALT`, `Identity::from_secret_bytes` (`identity_from_phrase`; errors
`PhraseError`). The master is the **person**; each device keeps its own identity.

- `DeviceCert` (133 bytes): master identity, index, issued, signature. The
  device address is signed but not sent, so `verify(device, ..)` binds it to
  whoever presents it.
- `DeviceList`: at most `MAX_DEVICES` 4. `removes(cert)` is true when the device
  is unlisted and the certificate is not newer than `issued_until`. `verify`
  does not compare versions: the caller keeps the highest.
- Host flows in `maarse-host/src/node/person.rs`: create or restore from words
  (`person_setup`), `link_device` (new certificate, list, `link_words` to
  compare), `remove_device` (new list and new inbox chain), `person_backup` /
  `person_restore_backup`, incoming operations (`on_person`, `content::person`).
  Old accounts: `node/person/upgrade.rs` with `person_v1::cert`, `list_entries`
  (the latter checks no signature).
- Inbox: `InboxChain` moves one HKDF step per week (`at`, at most 520 ahead,
  never back). `InboxPublic` is what senders hold. A firmware node uses a chain
  for its own address too (`node/mailkey.rs`), for mail through post offices.
- Backup file: `MAB2 | salt 16 | nonce 12 | ciphertext | tag`, key from a
  6-word code (`backup_code`, `normalise_code`) by PBKDF2-SHA256,
  `BACKUP_ROUNDS` 600 000. Only the magic is authenticated data.
- `meshcore_access::verify_request` checks certificate, the device's signature
  and list membership. The caller must issue the challenge once, compare the
  list with the newest stored one and check the grant.

`sealed_box::seal` / `open`: `ephemeral 32 | ciphertext | tag`; the writer is
anonymous. Used for sensor readings (firmware `node/sensor.rs`, host
`node/sensor_history.rs`).

## OTA

Manifest, 112 bytes, numbers little endian: `"MOTA" | format 1 | flags 0 | board
u16 | version u32 | size u32 | SHA-256 32 | signature 64`; the signature covers
the context and the first 48 bytes.

- `Manifest::check(policy, allow_downgrade)`: signature, board, newer version,
  size within `capacity` and `MAX_BLOCKS`. Board ids in `ota::board`.
- `Receiver`: `begin` (resumes if the meta page holds the same manifest), `chunk`
  (in order, multiple of 4 except the last), `erase_ahead`, `end`, `recheck`
  (hash again before install), `abort`. `finish` checks SHA-256 of the staging
  area. The platform implements `Staging`; progress is one word per `BLOCK`
  (4096) after offset 128 of the meta page.
- `valid_release_key` refuses the public development key (`dev_signing_key`,
  `DEV_SEED_TEXT`) and weak keys.
- Callers: `firmware/common/src/ota.rs` (`OtaManager`, downgrade only when not
  remote) and `ota/fast.rs`; host `fwupdate.rs`, `gateway_firmware.rs`,
  `sensors/catalog_update.rs`; `maarse-service/src/update.rs`;
  `maarse-uf2/src/bin/maarse-sign.rs` (signs).

## Tests

Unit tests in each file (`ratchet/tests.rs`), fuzz-style tests in
`maarse-fuzz/tests/crypto.rs`. Run `cargo test -p maarse-crypto`.

## Before you change something

- A wire or stored format is read by host, firmware and the WebAssembly
  simulator; `Session::to_bytes` and `InboxChain::to_bytes` are also on disk or
  in flash.
- A new signed object needs its own context string.
- A new first byte for direct messages collides with random static messages
  and needs the fallback order above, in both `open_direct` and `on_data`.

<!-- relies:
maarse-crypto/src/lib.rs::PublicIdentity::address@21614fedc7bb, maarse-crypto/src/lib.rs::Identity::announce@abe6c1ab524c, maarse-crypto/src/lib.rs::verify_announce@1317386ad836,
maarse-crypto/src/lib.rs::Identity::receipt_proof@75df9a30b668, maarse-crypto/src/lib.rs::safety_fingerprint@5a3cb6b7df5a, maarse-crypto/src/lib.rs::safety_number@a4f40c6cfc2b,
maarse-crypto/src/lib.rs::group_signing_key@0d5f25c2bf2e, maarse-crypto/src/lib.rs::sign_group_request@d2c352f99bfb, maarse-crypto/src/seal.rs::seal_direct@db2bd1076623,
maarse-crypto/src/seal.rs::open_direct@ee55fdd1e5a4, maarse-crypto/src/seal.rs::seal_channel@51a64e59665e, maarse-crypto/src/seal.rs::open_channel@8238c448429a,
maarse-crypto/src/seal.rs::seal_chunk@186e214ca461, maarse-crypto/src/seal.rs::open_chunk@af0c97495db5, maarse-crypto/src/ratchet.rs::seal@0788160bdf6b,
maarse-crypto/src/ratchet.rs::seal_compact@f16a7ed14497, maarse-crypto/src/ratchet.rs::open@51e818dcd94f, maarse-crypto/src/ratchet.rs::open_compact@ffa6d0814f4e,
maarse-crypto/src/ratchet.rs::open_fs@2a8139c66050, maarse-crypto/src/ratchet.rs::note_static@b25184020194, maarse-crypto/src/ratchet.rs::reset@9d5f062fc9f6,
maarse-crypto/src/ratchet.rs::replace_session@a3e5bff364ce, maarse-crypto/src/ratchet.rs::session_proven@bc3d2604540b, maarse-crypto/src/ratchet.rs::keep_opened_backup@0544d6f22c59,
maarse-crypto/src/ratchet.rs::Session::seal@f8344166246e, maarse-crypto/src/ratchet.rs::Session::skip_to@59061a5f6bd9, maarse-crypto/src/ratchet.rs::Session::from_bytes@e32b0da44059,
maarse-crypto/src/ratchet.rs::FixedStore::insert@512e545320b1, maarse-crypto/src/person.rs::DeviceCert::verify@248a3e068b99, maarse-crypto/src/person.rs::DeviceList::verify@567bdbd5290c,
maarse-crypto/src/person.rs::DeviceList::removes@1c141e65170e, maarse-crypto/src/person.rs::InboxChain::at@4a96129d1db8, maarse-crypto/src/person.rs::seal_inbox@cdb5affe2446,
maarse-crypto/src/person.rs::open_inbox@8003ceb9e50a, maarse-crypto/src/person.rs::inbox_header@f8f48c80b9b5, maarse-crypto/src/person.rs::backup_seal@9975a5672636,
maarse-crypto/src/recovery.rs::identity_from_phrase@07e90ce53823, maarse-crypto/src/meshcore_access.rs::verify_request@fbeb96ac5799, maarse-crypto/src/files.rs::Incoming::accept@059bc9294eff,
maarse-crypto/src/files.rs::Incoming::on_chunk@6657c539c9d0, maarse-crypto/src/files.rs::Outgoing::tick@548538f25fac, maarse-crypto/src/alert.rs::verify@43956f6febe4,
maarse-crypto/src/alert.rs::verify_cert@8fa714273a00, maarse-crypto/src/alert.rs::ReplayGuard::check@abd5537c817e, maarse-crypto/src/alert.rs::parse@ba1d10fa10eb,
maarse-crypto/src/bulletin.rs::verify@89ecd516cc36, maarse-crypto/src/sealed_box.rs::seal@cf6bcd3268cb, maarse-crypto/src/sealed_box.rs::open@2f7f004d3e36,
maarse-crypto/src/ota.rs::Manifest::parse@eebd02edf0be, maarse-crypto/src/ota.rs::Manifest::check@f341b765a3d4, maarse-crypto/src/ota.rs::valid_release_key@9ecb5be2b905,
maarse-crypto/src/ota.rs::Receiver::begin@ac3f4b154c10, maarse-crypto/src/ota.rs::Receiver::chunk@612d2f4b4a5b, maarse-crypto/src/ota.rs::Receiver::finish@0d16e8dc4f54,
maarse-host/src/node.rs::Node::open_direct@630a5536ffbe, maarse-host/src/node/person.rs::Node::try_open_inbox@55d06aebd337, firmware/common/src/node.rs::FwNode::on_data@07ff43da3d7e,
firmware/common/src/node/mailkey.rs::FwNode::mail_open@ffc518e25439
-->
