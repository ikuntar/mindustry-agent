# Changelog

[English](CHANGELOG.md) | [简体中文](CHANGELOG.zh-CN.md)

## 0.8.0

- Breaking: the session API and MCP tool surface is a clean break with 32 v2 tools (16 read, 7 async write, 9 sync write) and no legacy aliases. Old names such as `get_area`, `get_spawns`, `query_area`, and `withdraw`/`deposit` are removed; `docs/SESSION-API.md` has the migration table.
- Added `ErrorCatalog`: every failure returns `{code, message, category, retryable, detail?, hint?}` with meaningful HTTP status codes.
- Unified units: coordinates/ranges/radii are tiles, power/flow/production are per second, rotation is counter-clockwise `0..3`, and building links are absolute tile `{x,y}`.
- Added `POST/DELETE /mcp` (Streamable HTTP subset): protocol negotiation (`2024-11-05` / `2025-03-26`), `tools/list` annotations, `tools/call`, four on-demand `mindustry://` resources, three prompts, and `initialize.instructions` under 1.5 KB.
- Added write-only `idempotencyKey`, optional `waitMs` on async writes, and explicit `async:true/false` response shapes; `get_action_status` replaces the old result/log tools.
- Data plane: `raw-v3` map snapshots (`MND3`/`MNC3`, 7 layers including rotation/flags/construction target, `floorMeta`/`blockMeta` dictionaries, `?refresh=1`), plus `/data/buildings/latest`, `/data/units/latest`, and `/data/content`; `mindustry_data` decodes MND1/MND2/MND3.
- `get_context` detail levels are now distinct (`summary`/`normal`/`full`) and include players, unit cap, enemy cores, and per-second power networks.
- New or merged tools: `get_wave_info`, `find_resources`, `list_buildings`, `get_tiles` (`tiles`/`dense`/`grid`), `scan_entities`, `get_config_schema`, `get_flow`, `get_action_status`, `build_queue`, `transfer_items`, `unit_ability`, `control`, `set_game_paused`.
- `mcp-server` is now a thin stdio proxy to the mod (`POST /mcp` or raw-socket `mcp_*`); `MockGameAdapter` remains for offline protocol tests and is aligned to the same 32 tools.

## 0.7.2

- Fixed a crash where a client-supplied string command id (e.g. `"f0"`) was parsed as an integer in session/probe replies; the original JSON id is now echoed verbatim.
- Added a regression check that non-numeric ids do not raise an exception.

## 0.7.1

- Correct drill liquid-boost semantics: `liquidBoostIntensity` is the raw 1.6 factor; normal `Drill` feeds it into both `speed` and `warmup`, so steady-state output is `1.6² = 2.56`. `BurstDrill` remains linear 1.6.
- `/content` `runtimeSpeedMultiplier` / `steadyStateMultiplier` now report the real steady-state multiplier; `coreDatabaseBoost` matches the squared value for normal Drills and is no longer described as UI-only.
- Docs now state that pneumatic-drill titanium output 0.43/s -> 1.11/s is real steady-state output.

## 0.7.0

- `get_flow` now accepts a visible building target `{x,y}` / `{buildingId}`, with on-demand 60-second buckets, `samples/partial/observedSeconds`; team inventory delta is no longer presented as building throughput.
- Building flow exposes accepted in/out/net; conveyors add `insertedPerSecond`/`deliveredPerSecond` queue transitions; drills expose `producedPerSecond`.
- `get_tile.building` now includes bridge runtime fields (`link/incoming/transportTime/transportCounter/warmup/moved/wasMoved`) and buffered-bridge speed/capacity fields.
- Docs clarify that native `ItemModule.getFlowRate` is a single-target short-window UI estimate; stacked bridges should be measured at the sink (item-void or an empty core-shard), not by summing `displayedSpeed`.

## 0.6.0

- 新增 raw-v2 地图数据面：`MND2`，分层 `floor_id/overlay_id/block_id/team/flags/construction_target_id`；flags 含 solid/passable/synthetic/breakable/construction/discovered，施工 tile 可看目标方块。raw-v1 保留兼容。
- 新增 `get_flow {target:"team"|"core", window}`，按队伍库存变化采样 items 的 in/out/net 和 saturated；明确不是逐建筑精确审计。

## 0.5.1

- 同格已有同种 `ConstructBlock` 时，`build` 返回 `constructing/constructionSite/alreadyPresent`，不再误报 `invalid_placement`。

## 0.5.0

- 建造/拆除队列模型：新增 `get_queue`、`pause_queue`、`resume_queue`、`clear_queue`；清空队列默认只清计划，保留半成品 `ConstructBlock` 并返回 `abandonedConstructions`。
- `get_tile`/`get_area`/`query_area` 增加 `blockType:"construction"`、`targetBlock`、`previousBlock`、`constructionProgress`、`constructing/deconstructing`。
- 资源不足时建造保持 `running + blockedReason=insufficient_resources`，不再立即 failed；`build` 不再在入队前拒绝资源不足。
- `deconstruct` 支持 `area:{x,y,w,h}`，按 `Build.validBreak` 自动选可拆对象并报告 skipped。

## 0.4.8

- `get_tile` 的 `canPlace=false` 和 `build`/`build_plan` 的 `invalid_placement` 增加 `placeDetail`，给出具体方块、液体、矿硬度/tier 或敌方核心保护原因。
- 文档说明 `weapons[].range` 与 `entity.rangeTiles` 的 0.5 tile 差异来自游戏固定 4 world-px 射程余量。

## 0.4.7

- `build_plan` 有成功子项时返回 plan 级 `opId`/`planOpId`；`get_action_result` 会聚合全部 placement 的最终 `data.results[]`，不再只保留最后一格。
- `query_area` 增加 `truncated.next` 与 `cursor` 续扫，建筑上限可由 64 提到 256；row-major 扫描不重复、不漏格。
- 目标格已有同种建筑物时返回 `alreadyPresent:true`，重复 build 不再被当作失败。

## 0.4.6

- 401 响应改为 JSON `{code,message,bootstrapRequired}`，不再只有状态码。
- `get_context.rules` 暴露 `infiniteResources`、`teamInfiniteResources`、`buildCostCharged`、`instantBuild`；建造结果增加 `data.costCharged`，沙盒不再让客户端误以为扣库存。
- `get_tile.building` 对传送带返回 `beltSpeed/itemsPerSecond/queueLength/queue/blockedReason`；队首在前，可直接定位头位阻塞。
- `/content` 增加方块 `armor/category/buildVisibility/buildCostMultiplier/breakable/alwaysReplace/solid/rotate/update`，单位增加 `abilities/flying/playerControllable`。

## 0.4.5

- 区分游戏内“核心数据库”显示值与运行时值：新增 `coreDatabaseBoost`（显示值，机械钻 2.56、爆破钻 3.24）、`runtimeSpeedMultiplier`（实际更新倍率，1.6/1.8），并保留 `liquidBoostIntensity`。
- 钻头运行时增加 `lastDrillSpeedPerSecond`、`dominantItem`、`dominantItems`，可直接验证实际产出，不再只依赖静态参数。

## 0.4.4

- `get_tile.building` / `query_area detail:full` 补齐建筑运行时字段：位置、尺寸、
  血量、旋转、阵营、range、flag、库存逐项列表；`get_tile.items` 仍保留汇总。
- `/content` 补齐核心数据库参数：单元工厂 `plans`（单位、时间、需求）、
  `Reconstructor` 升级对、`UnitAssembler` 计划、核心 `unitType`、墙体 `armor`。
- 钻头增加 `liquidBoostIntensity` 别名；`mechanical-drill` / `laser-drill` 当前均为
  `1.6`，不再只有笼统的 `boostMultiplier`。

## 0.4.3

- Make `build` idempotent for an already-present same block and add
  `alreadyPresent`; accept action targets on any tile covered by a multi-tile building.
- Support top-level `withdraw`/`deposit` targets and split error codes:
  `target_not_found`, `item_not_found`, `hand_busy`, `hand_full`, `item_not_carried`,
  `receiver_rejects`, `out_of_range`.
- Add `liquidItems`, `powerNetId`, `drillable`, `drillSpeeds.coverageTiles/boostMultiplier`,
  turret `range/minRange`, unit `armor`, weapon `damage` and conveyor `beltSpeed`.
- Support `bridge-conveyor.length`; expose `ore_too_hard`; omit `blockedReason` for
  unblocked tech nodes; fix guide's repair/withdraw conflict and event pagination limits.

## 0.4.2

- Put the mod's port, LAN and session-prompt controls directly in the
  `Settings -> Mindustry Agent` category instead of an extra "Open settings" button/dialog.
- Size settings and session-dialog content from `Core.graphics` with `growX` and
  scroll-safe widths so narrow/mobile windows do not overflow.

## 0.4.1

- Fix `repair`: it no longer grants direct building healing to Alpha/Beta/Gamma
  builder bodies. The action now requires `UnitType.canHeal` and returns
  `cannot_repair` for ordinary Serpulo builders; `get_capabilities` exposes `canHeal`.

## 0.4.0

- **Breaking:** all public coordinates and radii now use tile units; `move_to`,
  `get_area`, `query_area`, attack positions, entity positions, spawn points, and
  rule radii no longer return world pixels. Fractional tile values are allowed for
  continuous positions.
- Allow `deconstruct` to target static props that the game permits breaking, and expose
  `blockType`/`blockBreakable`/`destructible`/`alwaysReplace` on `get_tile`.
- Add `build_plan` conveyor warnings for blocked/air/back-facing outputs.
- Retain a `lastSnapshot` of wave/resources/cores when `gameOver` is reached.

## 0.3.1

- Include `get_area` in the paused read-only operation whitelist.
- Accept item-name strings for sorter `configure` values, return `not_found` for unknown
  content references, and document the config write shape.
- Add `id` to `/content` blocks/units, deduplicate unit ids, reject unknown content
  types, and expose `counts`/`returned`/`truncated`.
- Add `manifest.schema.blocks` so `/data` `block_id` can be decoded offline.
- Add `/guide` and `/tools` HEAD/ETag/304 support; remove the false
  `Accept-Ranges` claim from the control plane.
- Bump the guide format version and expose `guideTopics`; reject unknown `/guide` topics.
- Clarify `build_plan` initial `data.results[]` versus the last child `opId`, and add
  a guide table of contents plus a docs consistency CI check.
- Add `error.placeReason` to failed builds and `untilAmount`/`untilFull`/`until` to `mine`.
- Return `game_over` for write actions after core destruction and expose `sessionEnded`.
- Add `query_area.radiusTiles`, `get_tile.breakable/replaceable/outputTile`, and compact
  enemy fields (`enemyCount`, `nearestThreat`, `nearestThreatDistance`).

## 0.3.0

- Rename the project, mod id, display name, discovery directory, and release
  artifact from `mindustry-ai`/`ai-probe` to `mindustry-agent`/`Mindustry Agent`.
- Old saves using the previous mod id are not migrated; this is an intentional
  breaking rename for a project that is still pre-1.0.
- Add the in-game settings panel for session port/LAN binding, bootstrap-token
  refresh, and editable/copyable session prompt.
- Shorten the generated session prompt to state what the API is and the minimum
  handshake/usage steps; detailed rules remain in `/guide`.
- Rewrite discovery after the session port/bind are resolved; previously the
  first discovery write advertised the default port until a world load.
- Make world-load bootstrap rotation unconditional; the old bootstrap is always
  invalid after a map load, while a live sessionToken survives.
- Expose `dropZoneRadius`, `enemyCoreBuildRadius`, and `polygonCoreProtection` in
  rules/spawn data; `get_tile` preflight now reports `enemy_core_build_radius`.
- Add an explicit action-policy line to the initial and MCP task prompts so a
  harness does not infer default movement, targeting, or auto-fire.
- Keep the Java package `ai.probe` and repository folder `probe-mod` for now;
  neither is part of the user-facing mod identity.

## 0.2.0

- Add `get_spawns` for fixed wave spawn points (`WaveSpawner.getSpawns()`), with
  tile and pixel coordinates, visibility, wave team, drop-zone radius, and fog
  filtering.
- Add shared `entity`/`unit`/`building` sensor objects backed by
  `Senseable.sense(LAccess)`; `query_area detail:"full"` exposes the same
  fields.
- Add `context.logic` aliases and `get_context.time/second/minute/waveSeconds/
  server/client/contentCounts`.
- Add `LOGIC-PROCESSOR-GUIDE.md` and bundle it in the mod jar at
  `/docs/LOGIC-PROCESSOR-GUIDE.md`.
- Change the default session bind to loopback (`127.0.0.1`); LAN access now
  requires `PROBE_SESSION_BIND=0.0.0.0`.
- Disable test/debug operations unless `PROBE_ENABLE_DEBUG_OPS=1`; fixture
  scripts opt in explicitly.
- Add an in-game settings panel for session port/LAN binding, bootstrap-token
  refresh, and editable/copyable session prompt.
- Add GPL-3.0 license, security policy, CI, reproducible Mindustry fetch, and
  local release/checksum scripts.
