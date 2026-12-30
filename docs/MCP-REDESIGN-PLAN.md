# Mindustry AI MCP 统一重构与信息完整度升级方案

状态：执行中（2026-12-30）
适用版本：Mindustry v160.8 / `mindustry-agent`（Clean Break，不保留旧工具名别名）

---

## 1. 背景与核心目标

旧架构存在以下结构性问题：

1. **两套 MCP 工具面严重漂移**：Mod 内置 `POST /mcp` 缺 `get_capabilities`、`get_content`、`get_events`、`get_map_summary`、`get_action_log` 等核心读工具；Node `mcp-server` 仅暴露 27 个工具，且 `ProbeGameAdapter` 在映射层丢弃了大量字段甚至硬编码错误默认值。
2. **常驻上下文失控 & 空间/脚本双通道不平衡**：`initialize.instructions` 硬塞 36.7 KB 完整指南（且指向 REST 路径）；`get_context` 忽略 `detail` 参数；而 `/data` 数据面缺 `rotation` 图层、`floorMeta`/`blockMeta` 字典、全图建筑/单位快照与即时刷新能力。
3. **单位口径不统一**：`get_context.power` 为 per-tick（差 60 倍）；部分武器/弹药射程与超距报错泄漏世界像素（8 px/tile）；桥链接返回未解包的 `Point2.pack` 整数。
4. **关键游戏信息披露缺口**：缺失波次敌军构成预报、队友玩家状态、单位人口上限、敌方核心、全局矿脉与建筑索引、多类方块消耗（燃烧/放射性/爆炸/冷却液）、能量/激光塔伤害、`Floor` 元数据、`LogicBuild` 明文代码与连线、`CommandAI` 状态、`StatusEffect` 等。
5. **协议与交互体验不足**：`POST /mcp` 缺少 `DELETE /mcp`、协议版本协商、`annotations`、`idempotencyKey`、统一错误分类；异步长动作不支持可选 `waitMs`，同步/异步契约含糊；`attack` 对坐标点进入射程即停火。

---

## 2. 总体架构：单一事实来源

```text
               ┌───────────────────────────────────────┐
               │         Mindustry + probe-mod         │
               │  ┌─────────────────────────────────┐  │
               │  │ OpRegistry (唯一工具/Schema/注解源) │  │
               │  │ ErrorCatalog (统一错误分类表)      │  │
               │  └───────────────┬─────────────────┘  │
               │         ┌────────┴────────┐           │
               │         ▼                 ▼           │
               │   REST Session API    POST/DELETE /mcp │
               │   + /data 一级数据面   (Streamable HTTP)│
               └───────────────────────────┬───────────┘
                                           │
                                           ▼
               ┌───────────────────────────────────────┐
               │  mcp-server (轻薄 stdio↔Mod 代理层)    │
               │  - HTTP /mcp 或本地 TCP mcp_* 透传     │
               │  - MockGameAdapter 仅用于离线协议测试   │
               └───────────────────────────────────────┘
```

### 核心原则

- **单一事实来源**：`OpRegistry` + `SessionApi` 是唯一的工具定义、Schema、注解、资源与执行引擎；Node `mcp-server` 真实游戏模式改为无损透传代理，不再手工重映射字段。
- **不保留旧工具名别名**：MCP 与 REST `/actions` 同步切换至 32 个高内聚工具名，测试、harness、文档一次性对齐。
- **双通道平衡（不盲目低 Token）**：
  - **常驻/高频直读通道**（`initialize.instructions`、`get_context(detail="summary")`）保持轻量清晰，避免无谓消耗上下文。
  - **按需/代码分析通道**（`get_context(detail="full")`、`get_content`、`get_tiles(format="tiles"|"dense")`、`get_wave_info(includeRawGroups=true)`、`/data/*`）优先保证**无损、全量、强类型、易写脚本分析**，绝不为省 Token 阉割结构化字段。
- **统一返回契约**：
  - 成功：直接返回业务 JSON 对象（无额外 `{ok:true,data}` 包裹），`isError: false`。
  - 失败：返回 `{ code, message, category, retryable, detail?, placeReason?, placeDetail? }`，`isError: true`。
  - 异步长动作显式包含 `async: true` 与 `opId`（支持可选 `waitMs: 0..5000`）；同步即时动作显式包含 `async: false`（无需轮询）。

---

## 3. 统一单位与坐标契约

| 维度 | 统一口径 | 说明 |
|---|---|---|
| 坐标、距离、半径、射程、溅射、碰撞 | **tile** | 1 tile = 8 内部像素，换算全部在服务端完成；所有 `out_of_range` 报错均给出 `detail: { distanceTiles, maxRangeTiles }` |
| 功率、流量、射速、产出 | **每秒（`/s`）** | `get_context.power` 的 `produced`/`needed`/`balance` 及 `*PerSecond` 均已乘 `60` |
| 旋转方向 | 逆时针整数 `0..3` | `0=east, 1=north, 2=west, 3=south` |
| 建筑连线/配置坐标 | **绝对 tile `{x, y}`** | `PowerNode`、`ItemBridge`、`MassDriver`、`LogicBlock` 对外统一使用绝对 tile 坐标，由服务端完成 `Point2` 相对偏移或 `Point2.pack` 转换；回读均已解包 |

---

## 4. 目标 32 工具目录（Clean Break）

### 4.1 观测与查询工具（16 个，`readOnlyHint: true`）

| # | 工具名 | 替代/合并来源 | 核心参数与能力 |
|---|---|---|---|
| 1 | `get_context` | `get_context` | `detail?: "summary"\|"normal"\|"full"`（真正分级）、`radius?`、`includeEnemies?`、`since?`、`maxUnits?`、`maxBytes?`；补齐 `players[]`、`unitCap`、`unitCountsByType`、`enemyCores[]`、每秒电网聚合 |
| 2 | `get_capabilities` | 补回 `/mcp` | 当前助手身体能力，全量 tile 单位，新增 `speedTilesPerSec`、`transferRangeTiles` |
| 3 | `get_content` | 补回 `/mcp` | `type`, `query?`, `role?`, `unlockedOnly?`, `offset?`, `limit?`（`0` 表示全量，上限 `2000`）；补全 `Floor`、全部消耗、能量/激光塔、物流/电力/热力/投射器/墙与完整单位参数 |
| 4 | `get_wave_info` | 取代 `get_spawns` | `fromWave?`, `count?` (1..20), `includeRawGroups?`；固定出生点 + 保护半径 + 未来 N 波敌军构成展开（`hasAir`/`hasGround`/`hasGuardian`/护盾/状态） |
| 5 | `get_tech_tree` | `get_tech_tree` | 保持分支或 `flat=true` 全量科技树图查询 |
| 6 | `get_events` | 补回 `/mcp` | `since?`, `limit?`, `types?`, `summary?`, `waitMs?` (0..10000) 内置可选长轮询 |
| 7 | `get_map_summary` | 取代 `get_map_manifest` | `format?: "raw-v3"\|"raw-v2"\|"raw-v1"`, `refresh?: boolean`；返回地图尺寸、迷雾、探索率、`presentOres[]`、manifest 与全部 `/data/*` 端点索引 |
| 8 | `find_resources` | 新增 | `item?`, `liquid?`, `attribute?`, `x?`, `y?`, `maxClusters?`, `includeWallOre?`；基于 `Vars.indexer` + 迷雾过滤，8×8 网格桶聚类全图矿脉/液池/属性地板 |
| 9 | `list_buildings` | 新增 | `team?: "ally"\|"enemy"\|"all"`, `block?`, `role?`, `filter?: "all"\|"damaged"\|"low_ammo"\|"stalled"\|"constructing"`, `x?`, `y?`, `offset?`, `limit?` |
| 10 | `get_tiles` | 取代 `get_area` | `x`, `y`, `radius` (≤24), `format?: "tiles"\|"dense"\|"grid"`（默认 `"tiles"` 无损逐格；`"dense"` 列式紧凑+字典；`"grid"` 2D ASCII+图例+稀疏表）, `maxTiles?`, `cursor?` |
| 11 | `get_tile` | `get_tile` | 单格详情与放置预检；补齐 `floorAttributes`、`LogicBuild` 明文 `code`+`links`、`UnitFactory` 停产原因、`ItemBridge` 解包 `linkTile`/`incomingTiles` |
| 12 | `scan_entities` | 取代 `query_area` | `x`, `y`, `radius` (≤32), `includeUnits?`, `includeBuildings?`, `includeEnemies?`, `detail?`, `maxUnits?`, `maxBuildings?`, `cursor?` |
| 13 | `get_unit` | `get_unit` | 单位详情；补齐 `commandAI`（命令/目标/队列/stances）与 `statuses[]` |
| 14 | `get_config_schema` | `get_config_schema` | 基于 `block.configurable` 与类层次动态生成，覆盖全部可配置方块 |
| 15 | `get_flow` | `get_flow` | 队伍/核心/建筑滚动吞吐流量采样 |
| 16 | `get_action_status` | 合并 `get_action_result` + `get_action_log` | 传 `opId` 查单条并可 `waitMs: 0..10000`；省略返回最近动作日志（`limit`） |

> 移除冗余工具 `list_unit_types`（由 `get_content({type:"units"})` 完全覆盖）。

### 4.2 异步长动作（7 个，`async: true`，全部支持可选 `waitMs?: 0..5000`）

| # | 工具名 | 关键改动 |
|---|---|---|
| 17 | `move_to` | 新增可选 `waitMs`、`async: true` |
| 18 | `attack` | 修复对坐标点 `{x,y}` 进射程即停火 Bug，新增 `durationTicks`（默认 `180`） |
| 19 | `follow` | 新增可选 `waitMs`、`async: true` |
| 20 | `mine` | 保留 `untilAmount`/`untilFull`/`until` + `waitMs` |
| 21 | `build_plan` | Schema 补齐 `placements[].config`、`placements[].length`；统一先 `deconstruct` 再 `placements`；plan 级 `opId` |
| 22 | `deconstruct` | `destructiveHint: true`；支持 `targets[]` 或 `area` |
| 23 | `repair` | 仅 `UnitType.canHeal` 单位可用 |

### 4.3 同步即时动作（9 个，`async: false`，无需轮询）

| # | 工具名 | 替代/合并来源 | 核心参数 |
|---|---|---|---|
| 24 | `stop_action` | 合并 `cancel` + `stop` | `opId?`（传则取消单条，省略停止全部） |
| 25 | `build_queue` | 合并 `get_queue`/`pause_queue`/`resume_queue`/`clear_queue` | `action: "get"\|"pause"\|"resume"\|"clear"`, `mode?: "all"\|"build"\|"deconstruct"` |
| 26 | `transfer_items` | 合并 `withdraw` + `deposit` | `direction: "withdraw"\|"deposit"`, `target`, `item`, `amount` |
| 27 | `configure` | 升级 `configure` | `x`, `y`, `value?`, `links?`（支持绝对 tile 连线与 `LogicBuild` `add`/`remove`/`set`） |
| 28 | `research` | 精简 `research` | `content`（单节点研究） |
| 29 | `command_units` | 合并 `command_units` + `set_stance` | `unitIds[]`, `command?` (enum), `target?`, `queue?`, `stance?` (enum) |
| 30 | `unit_ability` | 合并 `boost`/`pickup_payload`/`drop_payload` | `action: "boost"\|"pickup_payload"\|"drop_payload"`, `enabled?`, `target?` |
| 31 | `control` | 合并 `possess`/`release`/`respawn`/`control_building`/`release_building` | `action`, `unitId?`, `coreId?`, `buildingId?`, `x?`, `y?` |
| 32 | `set_game_paused` | 合并 `pause` + `resume` | `paused: boolean`（`false` 放行通过暂停写门控） |

---

## 5. MCP Resources 与精简 Instructions

- `initialize.instructions` 压缩到 **< 1.5 KB**，仅包含纯 MCP 工作流规则（tile / 每秒口径、先 `get_context(summary)` + `get_capabilities`、7 个异步工具 vs 9 个同步工具、按需读资源与 `/data` 数据面指引），不再内嵌 REST 路径或整份 `GAME-GUIDE.md`。
- `resources/list` 拆分为 4 个按需资源：
  - `mindustry://guide/quickstart`：开局节奏、边界与工具约定精简版
  - `mindustry://guide/mechanics`：完整游戏机制指南（`GAME-GUIDE.md`）
  - `mindustry://guide/logic`：逻辑处理器指南（`LOGIC-PROCESSOR-GUIDE.md`）
  - `mindustry://docs/data-contract`：字段级 API 数据契约（`API-DATA-CONTRACT.md`）
- `prompts/get` 返回精简任务步骤并提示按需读取对应资源，不再重复附加 36.7 KB 完整指南。

---

## 6. `/data` 一级代码分析数据面升级

1. **地图二进制快照 `raw-v3`（`MND3` / chunk `MNC3`）**（兼容保留 `raw-v1`/`raw-v2`）：
   - 7 个 `int16-le` 图层：`floor_id`、`overlay_id`、`block_id`、`team`、`rotation`（0..3，无建筑 `-1`）、`flags`、`construction_target_id`。
   - `manifestV3` 新增 `floorMeta`（`name/itemDrop/dropHardness/liquidDrop/liquidMultiplier/wallOre/isLiquid/isDeep/drownTime/speedMultiplier/attributes`）与 `blockMeta`（`name/size/solid/role/category/breakable/floating`）。
   - 支持 `?refresh=1`（最小节流 10 tick）。
2. **新增只读实体与内容端点**（受 `dataToken`、限流与迷雾过滤保护）：
   - `GET /data/buildings/latest`（`application/x-ndjson`）
   - `GET /data/units/latest`（`application/x-ndjson`）
   - `GET /data/content`（`application/json`，带 `ETag`）
3. **升级 `mindustry_data/__init__.py`**：支持 `MND1`/`MND2`/`MND3` 解码，新增 `open_buildings()`、`open_units()`、`open_content()`。

---

## 7. Mindustry v160.8 信息披露补齐明细（全部基于公开 API，零运行时反射）

- **`get_context`**：`players[]`（`Groups.player`）、`unitCap`（`Units.getCap(team)`）、`unitCountsByType`（`team.data().countType(ut)`）、`enemyCores[]`（`Vars.state.teams.active`）。
- **`get_wave_info`**：`Vars.state.rules.spawns`（`SpawnGroup.canSpawn`/`getSpawned`/`getShield`、`StatusEffects.boss`）。
- **`/content` 消耗类型**：`ConsumeItemFlammable`、`ConsumeItemRadioactive`、`ConsumeItemExplosive`、`ConsumeLiquidFlammable`、`ConsumeCoolant`。
- **`/content` 炮塔类型**：`PowerTurret`、`LaserTurret`、`ContinuousTurret` 的 `shootType`，补充 `inaccuracy`、`shots`、`heatRequirement`。
- **`/content` 方块与地形**：`Floor` 元数据、`liquidCapacity`、`floating`、`fogRadius`、`placeableLiquid`、`requiresWater`、`unitCapModifier`、`absorbLasers`、`insulated`、`PowerNode.maxNodes`、`ItemBridge.range`、`MassDriver.range`（转 tile）、`Duct.speed`、`StackConveyor.speed`、`AttributeCrafter`/`ThermalGenerator`/`SolidPump`、`MendProjector`/`ForceProjector`/`OverdriveProjector`、`Wall`、`HeatCrafter`/`HeatProducer`。
- **`/content` 单位**：`buildRange`（tile）、`canHeal`、`targetAir`、`targetGround`、`naval`、`hovering`、`canDrown`、`hitSize`（tile）、`fogRadius`。
- **运行态实体**：`LogicBuild.code` + `links`（明文绝对坐标）、`UnitFactoryBuild` 当前方案/单位/停产原因、`ItemBridgeBuild` 解包 `linkTile`/`incomingTiles`、`CommandAI` 状态与 `stances`、`Statusc.hasEffect` 状态效果。

---

## 8. 分阶段实施路线与验收标准

| 阶段 | 主要内容 | 验收标准 |
|---|---|---|
| **Phase 1（P0）** | `ErrorCatalog`；`POST`/`DELETE /mcp` 协议升级、补齐读工具、`idempotencyKey`（仅写）、`annotations`、精简 `instructions` + 4 Resources；`get_context` 真正分级；电力 60× 与像素→tile 与桥坐标解包修复 | `probe-mod/build.sh` 通过；`instructions < 2 KB`；`get_context(summary)` 轻量无冗余；单位口径一致 |
| **Phase 2（P0）** | `get_wave_info`、`find_resources`、`list_buildings`、`players[]`/`unitCap`/`enemyCores[]`、`/content` 全量字段与 `Floor`、`get_config_schema` 动态化与 `configure` 绝对坐标+逻辑连线、`raw-v3` + `/data/buildings`/`/data/units`/`/data/content` + `mindustry_data` | 真实服务器验证波次预报、找矿、建筑筛选、发电机/能量塔/逻辑处理器/迷雾零泄漏、`MND3` 解码 |
| **Phase 3（P1）** | 32 工具干净收束（无旧别名）；`get_tiles` 的 `tiles\|dense\|grid`；异步工具 `waitMs` + `async` 标记；`attack` 位置持续开火修复；4 个 raw-socket `mcp_*` 桥接 op | `OpRegistry` 精确暴露 32 个 `SESSION` 工具；同步/异步行为清晰可测 |
| **Phase 4** | Node `mcp-server` 收敛为薄代理（保留 `MockGameAdapter` 对齐 32 工具）；同步更新全部测试、harness、smoke 脚本与文档 | `npm test`、`host-smoke`（mock+probe）、`check-docs.mjs`、`session-api-smoke.mjs`、`mcp-http-smoke.mjs`、`mindustry_data/test_data_plane.py` 全绿 |
