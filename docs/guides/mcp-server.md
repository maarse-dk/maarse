# How to ask the backbone questions with the MCP server

> **Type:** how-to · **Status:** built and tried against nj01 on 2026-12-12 (from 0.9.23).
> Source: `tools/maarse-mcp/maarse_mcp.py`.

The MCP server lets Claude Code (or any MCP client) look at a running maarse-server: nodes, routes, floods, the
journey of a message, the traffic events. It is **read-only** and shows **metadata only** (no message text, no keys).

## 1. Make a read-only token

Dashboard, **People and access**, **API tokens**, **Make a token** (scope *Read*). It is shown once. The token may `GET` only `/api/telemetry`, `/api/debug/snapshot`, `/api/debug/events`, `/api/debug/log`,
`/api/service/status` and `/api/service/log`. Everything else answers 403, a wrong token 401. Only its SHA-256 is
kept (`accounts.json` in the data folder). The first use from an address (and then once an hour) is noted in
the admin events.

Save the token in `~/.maarse-mcp-token` (or set `MAARSE_MCP_TOKEN`).

## 2. Register it in Claude Code

```
claude mcp add maarse -e MAARSE_MCP_URL=http://127.0.0.1:18080 -e MAARSE_MCP_SSH=root@<server> \
  -e MAARSE_MCP_SSH_KEY=~/.ssh/<key> -- python tools/maarse-mcp/maarse_mcp.py
```

With `MAARSE_MCP_SSH` the program opens an SSH tunnel to port 8080 on the server by itself and closes it on exit, so
the token never crosses the network in clear text. Without it, point `MAARSE_MCP_URL` at the server directly, with
`https://`. For the server's own certificate, download `https://<server>:8080/dashboard-ca.crt`, compare its
fingerprint with the one in the server's start messages, and give the file in `MAARSE_MCP_CA_FILE`. The program
follows no redirects, so the token stays with the address you gave. The two trail tools are refused over plain
`http://` from another computer.

## Tools

| Tool | Answers |
| --- | --- |
| `network_overview` | nodes by role, packets by type, delivery and latency, links, router counters, modems |
| `list_nodes`, `get_node` | the nodes heard and where one appears in the tables |
| `get_paths` | how a destination is reached, what the router waits for |
| `recent_events` | the latest traffic events, filtered by kind or text |
| `flood_report` | floods in a window: by type and link, duplicates, why links were skipped |
| `explain_delivery` | the journeys of a message or destination, the events of one packet |
| `search_activity` | route searches, DHT lookups, sends and acks for a destination |
| `server_health` | version, uptime, links, warnings, log tail |
| `time_series` | per-minute traffic |
| `trail_search` | the stored history of 14 days: who delivered traffic for an address, name or packet id, from which link, how often, since when |
| `trail_summary` | the same for one address as totals: links, per hour, per day |

### The two trail tools need their own permission

They show personal data, so they are off. To use them:

1. Update the server and this program (`tools/maarse-mcp/maarse_mcp.py`); restart the MCP client.
2. On the dashboard, **API tokens**, press **Allow trail search** on the token the program uses. You need to manage
   API tokens and see personal data, and you are asked for a 2FA code. So must the person who made the token.
3. Ask, for example, "who delivered traffic for 7a1e5c02 this week?".

IP addresses in the answers are always shortened, there is no message text, and every use is in the audit log (repeated
calls as a count per 15 minutes). One search runs at a time, at most 30 a minute for each token.
**Stop trail search** or **Revoke** ends it at once. Details and limits: [trail](../reference/trail.md#for-programs-the-mcp-tools-trail_search-and-trail_summary).

At most 500 rows and 200 KB per answer, at most five requests a second. Positions of mobile nodes are removed.
