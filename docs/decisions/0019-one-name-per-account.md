# 0019: One name per account

- **Status:** accepted; built in the working copy (host, PC web client, Android app, MeshCore access on the server)
- **Date:** 2026-12-22

## Context

Every device had its own name and announced it, and each also sent it to the server as the name of the account's one
MeshCore identity. A phone's MeshCore messages could be signed "FullTurtlePC" because the PC had connected last.

## Options

1. Keep a name per device. The MeshCore name keeps flipping.
2. One account name, changed only on the main device (signed with the account key). That device may be off.
3. One account name that any linked device may change; the newest change wins.

## Decision

Option 3. The owner also accepted that computers and Home Assistant then show the person's name publicly. Details,
wire format and rules: [design](../maybe/account-name-design.md) and [protocol](../protocol-spec.md).

## Consequences

- Contacts, chats and MeshCore show one name for all devices; device names are only for the person.
- A stolen linked device can rename the account until it is removed; it could already write as the account.
  Versions more than a day ahead of the clock are refused, so it cannot pin a name beyond that.
- The server ignores a rename older than the last one, so it has to be updated before the clients (the old one
  refuses the longer operation).
- Existing accounts change nothing until the person confirms a name.

## Evidence

Unit tests (`maarse-host/src/node/names/tests.rs`, `meshcore_access.rs`) and `tools/linked_devices_test.py` with
local hosts. Not run over LoRa; the airtime in the design is calculated, not measured.
