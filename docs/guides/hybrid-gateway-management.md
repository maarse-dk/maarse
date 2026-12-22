# How to manage a hybrid gateway from the server dashboard

> **Type:** how-to + security model · **Status:** server, worker and dashboard built and tested against a fake
> hybrid gateway (`tools/fake_hybrid_gateway.py`) and, locally on Windows, through the real worker. Also run
> against a real Heltec V4 (OLED) in the local lab; see **Firmware update** for what was checked there.
> Source: `maarse-host/src/gateway_manage.rs`, `tools/meshcore-host/app/ConfigClient.h` and `ConfigRpc.h`,
> `maarse-client/server.html`. Radio side and wire format: `docs/maybe/hybrid-repeater/config-over-tunnel.md`.

A hybrid gateway is a Heltec running the Må:rse repeater firmware that reaches the server through the tunnel (KISS
over TLS), as one of the gateways `g1` to `g16`. From the server dashboard (**MeshCore gateways**, pick the gateway in
the list, segment **Advanced**, block **Manage this gateway**) the administrator can edit all its settings, watch its
live numbers and type commands in a terminal; the segment **Firmware** updates it. A gateway that is only a plain radio
modem answers "not supported": it gets no management block. Its **Firmware** segment is still there and explains that a
plain modem cannot be updated over the network, shows the version and board when the modem reports them, and says how
to move to the hybrid firmware (flash it once over USB with the [web flasher](https://flash.maarse.dk/), choose the
hybrid repeater, pair again; what happens to the board's settings is in [How to flash a board](flash-a-board.md#meshcore-gateway-and-hybrid-repeater-heltec-v4)). Firmware information always lives under
MeshCore gateways › Firmware; the left-menu **Firmware** page is only for the Må:rse radios on this server.

### The page

* **Gateways**: one row per gateway (name, state, people, radio time of the last hour). **Add gateway** opens a guide:
  name, pairing code, waiting, connected (or "the code ran out" with **Make a new code**). A pairing code (also for
  **Pair this gateway again**) needs the **Gateway terminal** permission and asks for a fresh 2FA code.
* **The selected gateway**: its state, the radio time of the last hour as a bar against the 10 % limit, battery,
  last signal and noise floor when known, and **Pair this gateway** while it is not connected. Under it at most one
  banner (firmware on test, then a settings change on trial, then "restart needed"), then four segments:
  **Overview** (radio worker, connected since, people, radio time in detail, new name, **Remove this gateway**),
  **Radio** (EU narrow preset or own numbers, transmit power, save, restart, radio health),
  **Firmware** (update panel for a hybrid gateway, explanation for a plain modem) and **Advanced** (settings, live status, terminal, audit log, pair again, token and
  manual setup, make a new token).
* **People** and **Server connection** apply to all gateways and have their own cards.
* Remove a gateway, remove a person's access and make a new token ask first in a dialog that names the thing and
  the consequence.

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

## Firmware update

The **Firmware** section updates the gateway over the same tunnel (wire format:
[ota-over-tunnel.md](../maybe/hybrid-repeater/ota-over-tunnel.md)). Boards: `heltec-v4-hybrid` (5) and
`heltec-v4-hybrid-tft` (6); their version is `firmware/meshcore-gateway/HYBRID_VERSION`.

1. Get a signed pair: **Check GitHub for updates** (the latest release), or upload the `.manifest` and `.bin`
   files (at most 4 MB each). The server checks the Ed25519 signature against the release key it was built with,
   the board and the version before it sends anything. A server built without a release key accepts nothing.
2. **Install**. Only a newer version for the gateway's board is offered. One update at a time per server. The
   image is sent in pieces and continues after a dropped tunnel; it can be stopped while it is being sent.
3. The gateway restarts into the new firmware **on test**. When it has reported the new version for 120 seconds
   the server keeps it; **Keep the new firmware** and **Go back** do either at once. Without a keep the gateway
   goes back by itself after its own test time (15 minutes by default; the dashboard shows the countdown).

The radio checks everything again, and `ota.allow_remote = off` on the gateway refuses updates. Every check,
upload, update, keep and go back is written to the audit log.

Verified on a Heltec V4 (OLED) through the local lab: refused same version and `allow off`, stop during sending, an
update with the tunnel dropped on the way, keep (automatic and by hand), **Go back**, and the radio going back by itself
after its test time. About 5 minutes per update. Not verified on a board: the TFT variant, cancelling an image that is
already staged, the restart of a new firmware that hangs, and an update through nj01 (Linux worker).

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
| `GET firmware` | running version and board, files on the server, the current update and the last result |
| `POST firmware/check` | fetch the signed hybrid files of the latest release |
| `POST firmware/upload?name=` | one raw file (manifest or image), at most 4 MB |
| `POST firmware/update` | `{"source": "github"|"local"}` |
| `POST firmware/keep`, `revert`, `stop` | keep the firmware on test, go back, stop sending |

Errors: 501 plain modem (`"supported": false`), 503 radio not connected or busy, 504 no answer, 403 blocked command,
429 rate limit.

## Try it locally on Windows (no nj01 needed)

`tools/run_local_gateway_lab.ps1` starts a separate local server (fresh data folder, own ports, never 8080 or 4242),
builds the Windows radio worker (git, cmake and the Visual Studio Build Tools), starts the worker for gateway `g1`,
signs in as `owner` with two-step login, makes a pairing code, and stops everything it started when you press Q or
Ctrl+C.

```powershell
# with the real board (Heltec V4 on the same LAN):
powershell -ExecutionPolicy Bypass -File tools\run_local_gateway_lab.ps1 -OpenFirewall      # administrator, opens the gateway port while it runs
# dry run without the board: a fake hybrid gateway speaks the protocol through the real worker
powershell -ExecutionPolicy Bypass -File tools\run_local_gateway_lab.ps1 -FakeGateway
```

It prints the dashboard address (default `http://127.0.0.1:8097/#meshcore`), the login name `owner` and password, the
two-step setup key for an authenticator app (press **C** for the code of the moment), this PC's LAN IP and the pairing
code. On the board open its setup page, paste the code under **Pairing code** and let it restart; the
code carries the PC's LAN IP and the gateway port (4397). Windows Firewall must allow TCP 4397 in (`-OpenFirewall`
does this for the run). Press **P** for a new pairing code (a code works once, for ten minutes).

## Tests

* `cargo test -p maarse-host gateway_manage` and `gateway_management_routes` (routes, masking, deny list, rate limit,
  audit, plain modem, a fake worker).
* `cargo test -p maarse-host gateway_firmware` and `tools/meshcore-host/tests/ota_test.cpp` (firmware update).
* `tools/run_local_gateway_lab.ps1 -FakeGateway -FakeArgs --ota-key,<test public key>` for a dry run of an update
  (build the server with the same key in `MAARSE_RELEASE_PUBKEY`; never use the release key).
* `tools/meshcore-host/tests/config_test.cpp` (chunking, retries, busy, denied, trial confirm, plain modem, no link) with
  a fake radio.
* `node tools/gateway_ui_test.mjs <dashboard url> <password> [shots folder]` drives the page in headless Edge at 1400, 390 and
  360 px (set `MAARSE_TOTP_SECRET` to the lab's setup key) against a running server with `tools/fake_hybrid_gateway.py` connected: list, hero, segments and arrow
  keys, one banner, radio preset, add guide and confirm dialog (opened and cancelled), then the management block, no
  sideways scrolling and 48 px controls.

What has **not** been verified: behaviour against the real firmware on a board (the fake follows
`config-over-tunnel.md`), Linux build of the changed worker (only the Windows build was compiled; the new files use
portable C++17), and the real schema's group and label texts in Danish (they stay English).
