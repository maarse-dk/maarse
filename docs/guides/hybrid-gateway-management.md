# How to manage a hybrid gateway from the server dashboard

> **Type:** how-to + security model · **Status:** server, worker and dashboard built and tested against a fake
> hybrid gateway (`tools/fake_hybrid_gateway.py`) and, locally on Windows, through the real worker. NOT yet run
> against the real Heltec V4 board.
> Source: `maarse-host/src/gateway_manage.rs`, `tools/meshcore-host/app/ConfigClient.h` and `ConfigRpc.h`,
> `maarse-client/server.html`. Radio side and wire format: `docs/maybe/hybrid-repeater/config-over-tunnel.md`.

A hybrid gateway is a Heltec running the Må:rse repeater firmware that reaches the server through the tunnel (KISS
over TLS), as one of the gateways `g1` to `g16`. From the server dashboard (**MeshCore gateways**, pick the gateway,
block **Manage this gateway**) the administrator can edit all its settings, watch its live numbers and type commands
in a terminal. A gateway that is only a plain radio modem answers "not supported" and the block stays hidden.

## What you can do

| Part | What it does |
|---|---|
| **Settings** | Every setting of the radio as a form, built from the radio's own schema (type, group, label, help, allowed values, range, secret, restart needed). One Save button per group. Wi-Fi and server connection changes can be tried first. |
| **Status** | Live numbers in groups with a traffic light: running time, memory and stack, last restart reason, Wi-Fi, server connection, every MQTT broker, radio numbers, packet counters, firmware update state, version, board, MAC. Shown next to the older modem read-outs. |
| **Terminal** | The repeater's command line (`ver`, `get radio`, `set mqtt1.server ...`, `reboot`). Up/down arrows for history, Ctrl+L clears, copy and download the session, quick buttons and templates (including the meshview.dk MQTT preset). |
| **Audit log** | Every command and every settings change: who, when, which gateway, the command with secrets hidden, the result. |

### Setting up MQTT (meshview.dk preset)

In **Terminal**, pick the template one at a time, edit, press Enter:

```
set mqtt1.server wss://mqtt.meshview.dk:443/mqtt
set mqtt1.audience mqtt.meshview.dk
set mqtt1.topic meshcore/{iata}/{device}/{type}
set mqtt.iata CPH
set mqtt.owner <64 hex characters>
```

or use **Settings > MQTT broker 1**, which has the same fields.

### Trying a Wi-Fi or server change safely

A change to `wifi.*` or `tunnel.*` is saved "on trial" (the box is ticked by default). The radio applies it, the
tunnel usually drops, and the radio worker waits for it to come back on the new settings; then it confirms
automatically (`CFG_CONFIRM`). If the radio does not come back, it puts the old values back after 60 seconds. The
yellow banner counts down and has **Keep the change now** and **Undo now**. If the link never drops, the worker
confirms after 20 seconds of normal answers.

## Security model

* **Administrator only.** The routes sit behind the dashboard's admin login, exactly like the other gateway routes;
  changes also need the same origin as the page. A read-only token (MCP) cannot use them.
* **Audit.** `meshcore-nodes/gateway-audit.log` (JSON lines, append only; a log over 4 MB is moved to `.1`). Read it in
  the dashboard or with `GET /api/meshcore/gateway/<id>/audit`.
* **Secrets are write-only.** Values of secret settings (Wi-Fi password, tokens, MQTT passwords, admin and guest
  passwords) are never sent to the browser: the form shows only "set" or "not set" and a "Clear" tick. In the audit
  log and the terminal echo, the value of `set <secret key> ...` and `password ...` is replaced by `***`. The radio
  masks secrets in its own replies as well.
* **Blocked commands.** The server refuses `erase`, `format`, `factory...`, `wipe`, `export`, `import`, `dump`, reading
  anything that looks like a key or a secret, and anything with `prv`/`private` in it, before the command reaches the
  radio. The radio has its own deny list (`erase`, `factoryreset`, `start ota`, `get/set prv.key`, ...). A blocked
  attempt is written to the audit log as "denied".
* **Local-only settings.** `config.pin`, `tunnel.pair`, `ota.allow_remote`, `server_may_set_radio` and `prv.key` can only be
  changed on the gateway itself. Radio keys (`radio`, `tx`, ...) work only when the gateway has
  `server_may_set_radio` switched on.
* **Limits.** Request bodies at most 8 KB, a command at most 200 bytes without control characters, at most 8 settings per
  save, values at most 300 characters, one terminal command at a time per gateway and at most 30 per minute.

## How it works

```
dashboard --HTTPS--> maarse-server (gateway_manage.rs)
   request files  meshcore-nodes/gateway-<id>-rpc/req-*.txt  ->  meshcore-host (worker, one per gateway)
   reply files    rep-*.json                                 <-          |  KISS control 0x0A over the tunnel
   status         meshcore-nodes/hybrid-<id>.json  (every 10 s)          v
   schema cache   meshcore-nodes/gateway-<id>-schema.json           hybrid gateway firmware
```

Files, like the other worker files, because they survive a restart of either side and need no extra port. The worker
(`ConfigClient.h`) sends the subtypes `0x20` schema, `0x21` get, `0x22` set, `0x23` status, `0x24` command line, `0x25`
confirm, `0x26` revert; it reassembles chunked replies, matches request numbers, retries lost ones (not command
lines), asks again on "busy", and never blocks the radio relay. `hybrid-<id>.json` says `hybrid: yes|no|unknown`;
a modem that does not answer three polls is `no`.

### Routes (all under `/api/meshcore/gateway/<id>/`, admin login required)

| Route | What |
|---|---|
| `GET status` | worker/radio link, support (`yes`/`no`/`unknown`), age, the radio's status JSON, trial state, radio-time numbers |
| `GET schema` | the radio's schema (live, or the cached one when the radio does not answer) |
| `GET config[?key=]` | values; secrets are replaced by `secrets: {key: true/false}` |
| `PUT config` | `{"values": {...}, "trial": bool}`, checked against the schema first; answers `needsReboot`, `applied` |
| `POST confirm`, `POST revert` | make a trial change permanent now, or undo it now |
| `POST terminal` | `{"command": "..."}` -> `{"output": "..."}` |
| `GET audit[?limit=]` | the audit entries of this gateway |

Errors: 501 plain modem (`"supported": false`), 503 radio not connected or busy, 504 no answer, 403 blocked command,
429 rate limit.

## Try it locally on Windows (no nj01 needed)

`tools/run_local_gateway_lab.ps1` starts a separate local server (fresh data folder, own ports, never 8080 or 4242),
builds the Windows radio worker when it is missing (git, cmake and the Visual Studio Build Tools), starts the
worker for gateway `g1`, creates the admin login and a pairing code, and stops everything it started when you press Q
or Ctrl+C.

```powershell
# with the real board (Heltec V4 on the same LAN):
powershell -ExecutionPolicy Bypass -File tools\run_local_gateway_lab.ps1 -OpenFirewall      # administrator, opens the gateway port while it runs
# dry run without the board: a fake hybrid gateway speaks the protocol through the real worker
powershell -ExecutionPolicy Bypass -File tools\run_local_gateway_lab.ps1 -FakeGateway
```

It prints the dashboard address (default `http://127.0.0.1:8097/#meshcore`), the admin password, this PC's LAN IP and
the pairing code. On the board open its setup page, paste the code under **Pairing code** and let it restart; the
code carries the PC's LAN IP and the gateway port (4397). Windows Firewall must allow TCP 4397 in (`-OpenFirewall`
does this for the run). Press **P** for a new code (a code works once, for ten minutes).

## Tests

* `cargo test -p maarse-host gateway_manage` and `gateway_management_routes` (routes, masking, deny list, rate limit,
  audit, plain modem, a fake worker).
* `tools/meshcore-host/tests/config_test.cpp` (chunking, retries, busy, denied, trial confirm, plain modem, no link) with
  a fake radio.
* `node tools/gateway_ui_test.mjs <dashboard url> <password> [shots folder]` drives the page in headless Edge at 1400x900
  and 390x844 against a running server with `tools/fake_hybrid_gateway.py` connected.

What has **not** been verified: behaviour against the real firmware on a board (the fake follows
`config-over-tunnel.md`), Linux build of the changed worker (only the Windows build was compiled; the new files use
portable C++17), and the real schema's group and label texts in Danish (they stay English).
