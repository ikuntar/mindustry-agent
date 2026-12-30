# Mindustry Agent MCP server

[English](README.md) | [简体中文](README.zh-CN.md)

MCP stdio interface for the in-game co-op assistant. The MCP host owns goals and
the agent loop; this server exposes the stateless game tool surface.

This package implements the v2 **32-tool** contract (16 read + 7 async write +
9 sync write) with no legacy aliases. In real-game mode it is a **thin stdio proxy**:

- HTTP mode (`MINDUSTRY_SESSION_URL`): forwards to the mod's `POST /mcp`
  (Streamable HTTP subset), passes `Mcp-Session-Id`, and calls `DELETE /mcp` on close.
- Raw-socket mode (default for `MINDUSTRY_AI_ADAPTER=probe`): reads the probe
  discovery file, performs `hello` (+ writer lease/heartbeat when required), and
  forwards `mcp_meta`, `mcp_call`, `mcp_read_resource`, and `mcp_get_prompt`
  verbatim. Tool schemas, annotations, errors, resources, and prompts are not
  re-mapped or dropped.

`MockGameAdapter` is kept for offline protocol tests and is aligned to the same
32 tools and v2 response contract.

## Run

```bash
npm install
npm run build
npm test
npm run harness          # mock by default
```

For a real game, use the repository wrapper so the real proxy is selected:

```bash
# raw-socket mode via probe discovery
/ABS/PATH/mindustry-agent/scripts/mindustry-mcp --check
# in an MCP host:
/ABS/PATH/mindustry-agent/scripts/mindustry-mcp

# or HTTP mode to the mod /mcp endpoint
MINDUSTRY_SESSION_URL=http://127.0.0.1:47600 \
MINDUSTRY_BOOTSTRAP_TOKEN=*** \
  /ABS/PATH/mindustry-agent/scripts/mindustry-mcp
```

The wrapper defaults to `MINDUSTRY_AI_ADAPTER=probe`; it never runs `npm build`,
so MCP stdout stays clean. See `../docs/HARNESS-INTEGRATION.md` for Claude Code,
Claude Desktop, Codex, OpenCode, omp, and Hermes configuration.

### Proxy environment

- `MINDUSTRY_AI_ADAPTER`: `mock` (default/offline) or `probe` (real game proxy)
- `MINDUSTRY_SESSION_URL`: enables HTTP mode (e.g. `http://127.0.0.1:47600`)
- `MINDUSTRY_SESSION_TOKEN` / `MINDUSTRY_BOOTSTRAP_TOKEN`: HTTP auth
  (`POST /session` is called once when only the single-use bootstrap token is given)
- `PROBE_DISCOVERY` (default `/tmp/mindustry-agent-probe/bridge-info.json`),
  `PROBE_HOST`, `PROBE_PORT`, `PROBE_TOKEN`
- `PROBE_TIMEOUT_MS`, `PROBE_HEARTBEAT_MS`: raw-socket timeout/heartbeat
- `MCP_ALLOWED_TOOLS`, `MCP_DENIED_TOOLS`, `MCP_WRITE_RATE_LIMIT`: filtering and
  write-tool rate limiting (write = `annotations.readOnlyHint === false`)

## Tools

Exactly 32 tools, matching `probe-mod/src/ai/probe/OpRegistry.java`. See
`../docs/MCP-PROTOCOL.md` for the protocol and `../docs/SESSION-API.md` for full
parameters and semantics.

Read (16):
`get_context`, `get_capabilities`, `get_content`, `get_wave_info`, `get_tech_tree`,
`get_events`, `get_map_summary`, `find_resources`, `list_buildings`, `get_tiles`,
`get_tile`, `scan_entities`, `get_unit`, `get_config_schema`, `get_flow`,
`get_action_status`

Async write (7, `async:true`, optional `waitMs` 0..5000):
`move_to`, `attack`, `follow`, `mine`, `build_plan`, `deconstruct`, `repair`

Sync write (9, `async:false`):
`stop_action`, `build_queue`, `transfer_items`, `configure`, `research`,
`command_units`, `unit_ability`, `control`, `set_game_paused`

Contract notes:

- Unified units: coordinates/distances/radii/ranges/splash/hitSize are **tile**;
  power/flow/production are per second (`/s`); rotation is counter-clockwise
  `0..3`; building links use absolute tile `{x,y}`.
- Success returns the business JSON directly (no `{ok:true,data}` wrapper); errors
  return `{code,message,category,retryable,detail?,hint?}` via `ErrorCatalog`.
- Write tools accept a write-only `idempotencyKey`; read tools do not cache it.
- `initialize.instructions` is under 1.5 KB; full knowledge is available on demand
  via `mindustry://guide/quickstart`, `mindustry://guide/mechanics`,
  `mindustry://guide/logic`, and `mindustry://docs/data-contract`.
- `initialize` negotiates `2025-03-26` (default) or `2024-11-05`; tool definitions
  include `annotations`; `DELETE /mcp` closes HTTP-mode sessions.
- `/data` (read by tools/harness, not dumped into context) provides raw-v3 maps
  (`MND3`/`MNC3`, 7 layers including `rotation`, manifest `floorMeta`/`blockMeta`,
  `?refresh=1`) plus `/data/buildings/latest`, `/data/units/latest`, and
  `/data/content`.
- `repair` is only available to bodies with `UnitType.canHeal`; Alpha/Beta/Gamma
  builder bodies on Serpulo return `cannot_repair`.

## Layout

```text
src/
  types.ts                 shared protocol/adapter types
  errors.ts                ErrorCatalog-aligned error classification
  server.ts                thin proxy MCP server + 32-tool MockGameAdapter server
  index.ts                 stdio entry (proxy for probe/session, mock offline)
  adapters/
    MockGameAdapter.ts     deterministic in-memory 32-tool game for offline tests
    ProbeMcpProxy.ts       lossless stdio <-> Mod /mcp or raw-socket mcp_* proxy
test/                      adapter + MCP protocol tests
harness/
  smoke.ts                 full stdio smoke against mock/probe
  host-smoke.ts            generic MCP host launch through scripts/mindustry-mcp
  llm.ts                   OpenAI-compatible tool loop
  scenario.ts              fixed Fortress scenario
```

## Design constraints

- The assistant acts as its own unit/team; never as `Vars.player`.
- 7 async write tools return `{async:true,opId,...}`; poll with
  `get_action_status` (or pass `waitMs`). 9 sync write tools return `{async:false}`
  immediately.
- `build_plan` pays resources and builds over time; no god-hand
  `constructFinish`.
- No chat UI; tool-only interface for a harness/MCP host.
- The MCP server has no long-term goal/planner; that belongs to the host.
