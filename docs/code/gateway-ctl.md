# gateway-ctl: what the server may do over the tunnel

<!-- relies:
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/ControlService.cpp::maarse::ctl::ControlService::onControl@99f4589a08e4,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/ControlService.cpp::maarse::ctl::ControlService::run@264f81b48359,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/ControlService.cpp::maarse::ctl::ControlService::doGet@095118f2f2b2,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/ControlService.cpp::maarse::ctl::ControlService::doSet@67e052f42e82,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/ControlService.cpp::maarse::ctl::ControlService::doCli@4160ac715f29,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/ControlService.cpp::maarse::ctl::ControlService::startReply@4f594ced5b81,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/ControlService.cpp::maarse::ctl::ControlService::sendChunk@a6106e739c26,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/ControlService.cpp::maarse::ctl::ControlService::pump@35a383827a73,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/ControlService.cpp::maarse::ctl::ControlService::sendError@6485debf71d3,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/CtlPolicy.cpp::maarse::ctl::consoleLine@d2f8b6d126d1,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/CtlPolicy.cpp::maarse::ctl::classifyCli@fe8e1575e43f,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/CtlPolicy.cpp::maarse::ctl::keyAllowed@8de07c2bf09b,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/CtlPolicy.cpp::maarse::ctl::isTrialKey@d8aebae54e79,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/CtlPolicy.cpp::maarse::ctl::isSecretKey@6df58e025010,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/CtlPolicy.cpp::maarse::ctl::maskReply@e1b0b84f898a,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/TrialChange.cpp::maarse::ctl::TrialChange::start@a5737878fad2,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/TrialChange.cpp::maarse::ctl::TrialChange::onBoot@4500627b8756,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/TrialChange.cpp::maarse::ctl::TrialChange::confirm@bbe8558ccbe1,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/TrialChange.cpp::maarse::ctl::TrialChange::revert@74c635f66240,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/TrialChange.cpp::maarse::ctl::TrialChange::tick@077a31ef698b,
firmware/meshcore-gateway/firmware/maarse_repeater/ctl/TrialChange.cpp::maarse::ctl::TrialChange::restore@56c44dd6ba43,
firmware/meshcore-gateway/firmware/maarse_repeater/glue/Glue.cpp::maarse::glue::begin@1b52c28f0dae,
firmware/meshcore-gateway/firmware/maarse_repeater/glue/Glue.cpp::maarse::glue::loopTick@2f23a85cc1ea,
firmware/meshcore-gateway/firmware/maarse_repeater/glue/Glue.cpp::maarse::glue::localConsole@c169cb8e7bc8,
firmware/meshcore-gateway/firmware/maarse_repeater/glue/Glue.cpp::maarse::glue::CtlGlueEnv::meshCommand@703846207420,
firmware/meshcore-gateway/firmware/maarse_repeater/glue/Glue.cpp::maarse::glue::CtlGlueEnv::secretValues@eb2340241aec
-->

## Purpose

The hybrid gateway (the Må:rse repeater firmware on a Heltec) keeps a tunnel to a
backbone server. This component answers the server's control frames: read and
change settings, read status, run a console line, and confirm or undo a risky
network change. It also decides what the server is not allowed to do and hides
secrets in what goes back. Wire format:
`docs/maybe/hybrid-repeater/config-over-tunnel.md`.

## Files

All under `firmware/meshcore-gateway/`.

| File | Content |
|---|---|
| `firmware/maarse_repeater/ctl/ControlService.h`, `.cpp` | Frame handling, chunked replies, the device interface `CtlEnv` |
| `firmware/maarse_repeater/ctl/CtlPolicy.h`, `.cpp` | Deny list, radio and local-only keys, secret masking |
| `firmware/maarse_repeater/ctl/TrialChange.h`, `.cpp` | Wi-Fi and tunnel changes that revert unless confirmed |
| `tests/ctl/test_ctl.cpp`, `build_and_run.bat` | Native tests (MSVC, no MeshCore checkout) |

## Frames

Request: subtype, request id, data. `ControlService::onControl` answers a frame
without a request id with a length error; otherwise `ControlService::run` does
the work.

| Subtype | Name | Data and effect |
|---|---|---|
| 0x20 | SCHEMA | the settings schema |
| 0x21 | GET | empty = all settings; or one key of at most 80 bytes (`doGet`) |
| 0x22 | SET | JSON of 1 to 380 bytes (`doSet`) |
| 0x23 | STATUS | the status object |
| 0x24 | CLI | one UTF-8 console line of 1 to 200 bytes |
| 0x25 | CONFIRM | keep a pending trial |
| 0x26 | REVERT | undo a pending trial |

Work on settings or the mesh runs on the main loop through `CtlEnv::onMain`,
which waits 3000 ms for reads and 9000 ms for writes. If the loop does not take
the job, the answer is the busy error.

`startReply` cuts a reply at 96 KB and sends the first chunk of at most 380 bytes
at once. `pump` sends up to 4 more per pass. A new request drops the unsent rest.
`sendError` cuts the error text at 60 bytes.

## Flow: CFG_SET

1. `doSet` parses the object. The member `trial` is a flag, not a setting. A
   `null` value is skipped for MeshCore settings and means "" otherwise.
2. `keyAllowed` checks every key. One refused key refuses the whole request.
3. With `trial` and at least one trial key (`isTrialKey`: `wifi.*` and
   `tunnel.*`, not `tunnel.pair`) the batch goes to `TrialChange::start`,
   otherwise to `ConfigService::apply`.
4. `CtlEnv::applied` reloads what changed. Errors come back as JSON with
   `ok: false`, not as an error frame.

## Flow: CLI

1. `run` checks length and UTF-8, then calls `classifyCli` on the trimmed line.
2. **Deny** gives error 6. **Reboot** answers `OK - rebooting` and schedules a
   restart 1000 ms later.
3. **Run**: `doCli` tries, in this order, `localConsole` (`maarse.status`,
   `maarse.ota`, `maarse.portal`), the Må:rse front end
   (`cfg::SerialFront::handle`), and `CtlGlueEnv::meshCommand`, which calls the
   upstream `MyMesh::handleCommand` with sender time 0, like the USB console.
4. `maskReply` hides secrets, and the text is cut at 2000 bytes.

`classifyCli` reads the line as the parsers will (`consoleLine`: blanks trimmed,
every `XX|` tag removed) and decides:

- Refused by case-insensitive prefix: `erase`, `format`, `factory`, `start ota`,
  `ota`, `poweroff`, `shutdown`, `clkreboot`, `log erase`, `get prv.key`,
  `set prv.key`, `prv.key`.
- A line starting with `reboot` is a reboot.
- `tempradio`, `maarse.radio.trial`, `.confirm` and `.revert` need
  `server_may_set_radio` = `on`.
- `maarse.ota` and `maarse.portal` are allowed alone or with `status` only.
- The keys of `set`, `maarse.set` and `maarse.apply` go through `keyAllowed`.
- `get` or `maarse.get` of `prv.key` is refused.

Everything else runs. That includes `password`, `setperm` and `region` commands,
so the list is a block list, not an allow list.

## Policy

- Local only (never from the server): `config.pin`, `tunnel.pair`,
  `ota.allow_remote`, `server_may_set_radio`, `prv.key`.
- Radio keys (only with `server_may_set_radio` = `on`): `radio`, `tx`,
  `radio.rxgain`, `radio.fem.rxgain`, `freq`, `bw`, `sf`, `cr`, `extra.sf`.
- Secret keys (`isSecretKey`): `password`, `guest.password`, `ro.password`,
  `bridge.secret`, `prv.key`, and every setting marked secret in the registry.
- `maskReply`: a `get` of a secret key returns only the mask. Otherwise the value
  typed on a `set` or `password` line, and every stored secret from
  `CtlGlueEnv::secretValues`, are replaced when 4 characters or longer.

## Flow: trial

- `TrialChange::start` stores the previous values in `/maarse_trial.json` before
  applying. If they cannot be stored, nothing is applied.
- The window is 60 s. `confirm` keeps the new values; `revert`, or `tick` after
  the window, restores the old ones (`restore`).
- After a reboot `onBoot` restarts the window once. A second boot without a
  confirm restores at once.
- A second trial while one is pending keeps the first previous values.

## Callers outside the component

- `glue::begin` (`glue/Glue.cpp`) builds `TrialChange`, calls `onBoot` before the
  network starts, builds `ControlService` and registers it with
  `NetTask::setCtlHandler`.
- `net/NetTask.cpp` calls `onControl` (through `net/KissShim.cpp`), `pump` while
  the tunnel is up and `linkDown` when it drops. `onControl` runs on the network
  task.
- `glue::loopTick` calls `TrialChange::tick`; the status object includes
  `ControlService::countersJson`.
- The sending side is `tools/meshcore-host/app/ConfigClient.h` in the server's
  radio worker, driven by `maarse-host/src/gateway_manage.rs`. The dashboard has
  its own refusal list (`denied`); the firmware does not depend on it.

## Limits and known gaps

Open items are in `docs/maybe/code-review/findings.md`. Two rules matter for anyone
relying on this filter:

- Upstream matches `get` keys by prefix, so `maskReply` masks any `get` whose
  key starts with an upstream secret.
- The upstream CLI has fixed buffers (132 and 160 bytes), so `meshCommand`
  passes it at most `kMaxUpstreamLine` (140) characters (`fitsUpstream`).
