# 单 Mod + 会话 API（v2，32 工具契约）

状态：2026-12-30，Mindustry v160.8 / `mindustry-agent` 0.8.0。
本版是 **Clean Break**：MCP 与 REST `/actions` 只暴露 32 个 v2 工具名，**不保留旧工具名别名**。
单一事实来源是 `probe-mod/src/ai/probe/OpRegistry.java`（工具、Schema、注解、资源、执行入口）
和 `probe-mod/src/ai/probe/ErrorCatalog.java`（错误分类）。

目标：普通用户只安装一个 Mindustry mod，按需启动一局 AI 会话；不安装 Node、
不常驻 MCP、不安装 skill，也不需要把 MCP 永久配置进 coding harness。

## 1. 使用模型

- Mindustry 和 harness 是两个独立软件。
- AI 是可选功能：不是每局都要用。
- 每局开始时，mod 弹窗给出一段 **session prompt**。
- 用户把 prompt 粘贴到 omp/Claude/Codex 等新会话。
- harness 通过 HTTP 调用游戏内 API，完成本局任务；有 MCP 能力的 host 也可选 `POST /mcp`。
- 关闭游戏/进程退出后，endpoint 和 token 全部失效。
- 不需要跨会话 MCP 配置、skill 或 agent 记忆。

## 2. 组件形态与单一事实来源

```text
Mindustry + mindustry-agent.jar
  ├── OpRegistry（唯一 32 工具 Schema/注解/资源源）
  ├── ErrorCatalog（统一错误分类）
  ├── 游戏内动作实现 / 动作队列
  ├── REST session/control API
  ├── Streamable HTTP POST/DELETE /mcp
  ├── /data 一级只读数据面
  └── 游戏内弹窗（session prompt）

harness / MCP host
  ├── 直接 HTTP（session prompt 路径）
  └── 可选：Node mcp-server 薄 stdio 代理
        ├── HTTP 模式：转发到 Mod /mcp
        └── RAW socket 模式：转发 mcp_meta / mcp_call /
            mcp_read_resource / mcp_get_prompt
MockGameAdapter 仅用于离线协议/工具测试，同样对齐 32 个工具。
```

核心原则：

- **单一事实来源**：`OpRegistry` 定义 32 个工具、输入 Schema、`annotations`、Resource/Prompt；
  REST `/actions`、`/tools`、`POST /mcp` 共用同一份定义。
- **Clean Break**：旧的 40 工具面整体收束为 32 个高内聚工具，旧名称不再作为别名暴露。
- **薄代理**：真实游戏模式下 Node `mcp-server` 不再手工重映射字段或丢弃字段；
  它只做 stdio ↔ `/mcp` 或 raw-socket `mcp_*` 的无损转发。
- **双通道**：常驻上下文保持精简；需要无损/全量数据时走按需资源、专用读工具或 `/data`。

## 3. 网络绑定、认证与握手

默认：

```text
bind: 127.0.0.1
port: 47600
auth: Bearer token
```

启动时枚举非 loopback IPv4；弹窗显示当前可用地址。安全约束：

- 默认只绑定 `127.0.0.1`；局域网需要显式 `PROBE_SESSION_BIND=0.0.0.0`。
- 所有请求必须带 token，不允许匿名访问；token 不放进 URL query。
- 默认不自动做公网端口映射；不可信网络必须使用 WireGuard/Tailscale 等隧道。
- token 不写日志；错误信息不回显 Authorization。
- 测试辅助 op 默认关闭，只有 `PROBE_ENABLE_DEBUG_OPS=1` 才启用；发布 jar 不开启。
- session token 与 raw probe token、只读 data token 是分开的。

### 3.1 一次性握手与 token

每局启动生成一次性 **bootstrap token**；`POST /session` 用 `Authorization: Bearer <bootstrap>`
换取 `sessionToken` 与 `dataToken`：

```json
{
  "sessionToken": "***",
  "dataToken": "***",
  "dataBaseUrl": "http://127.0.0.1:47600/data",
  "dataTokenExpires": 1700000000000,
  "apiVersion": 1,
  "promptVersion": 1,
  "modVersion": "0.8.0",
  "guideVersion": 3,
  "guideTopics": ["build", "economy"],
  "guideBytes": 12345,
  "guideHash": "sha256...",
  "guideFallback": false,
  "endpoint": "http://127.0.0.1:47600",
  "expires": "game-process"
}
```

- bootstrap token 只能成功使用一次；成功后立即置为 used。
- 后续所有控制面请求使用 `sessionToken`；`/guide`、`/tools` 也接受未使用的 bootstrap 只读访问。
- `sessionToken` 与当前游戏进程绑定，跨 world reload 保留；关闭游戏即失效。
- `dataToken` 默认 1h 过期；用 `POST /session/data-token` 轮换，旧 token 立即 401。
- 重连/重启 harness 时，在游戏 UI 点击 `Refresh token` 生成新 bootstrap 和 prompt。
- 握手失败返回 401，不区分错误/已使用，避免探测；返回体为
  `{code:"session_expired"|"unauthorized", message, bootstrapRequired}`。

### 3.2 游戏内设置

`Settings -> Mindustry Agent` 是一级设置页，直接包含：

- 修改 session 端口（1024–65535）并立即停止/重启 HTTP server
- `0.0.0.0` LAN 复选框（默认 loopback）
- 刷新一次性 bootstrap token
- 编辑、重置、复制 session prompt（编辑只影响复制文本）

端口/LAN 保存到 Mindustry settings；`PROBE_SESSION_PORT` / `PROBE_SESSION_BIND` 在进程启动时优先。
rebind 不改变已有 sessionToken、dataToken 或游戏状态；客户端需要连接新 endpoint。

## 4. 双通道上下文与按需资源

### 4.1 常驻通道

- `initialize.instructions` 压缩到 **< 1.5 KB**，只写入纯 MCP 工作流规则：
  tile / 每秒口径、旋转方向、先 `get_context({detail:"summary"})` + `get_capabilities`、
  7 个异步写工具与 9 个同步写工具、写工具 `idempotencyKey`、暂停门控、按需资源 URI。
- 不再把 36 KB 完整指南、REST 路径或整份 `GAME-GUIDE.md` 塞进初始化上下文。
- `get_context` 的 `detail` 真正分级：`summary` 轻量（不含 units/threats/assistantBodies/完整 rules），
  `normal` 补规则/实体，`full` 补 `contentCounts`/`logic`/完整 `rules.researched` 等。
- 大结果不进入模型上下文：地图/事件/建筑/单位全量走 `/data`，工具只返回摘要、分页或引用。

### 4.2 按需 MCP Resources（4 个）

`resources/list` / `resources/read` 提供 4 个资源：

- `mindustry://guide/quickstart`：开局节奏、单位约定、动作边界与数据面速查
- `mindustry://guide/mechanics`：完整游戏机制指南（`GAME-GUIDE.md`）
- `mindustry://guide/logic`：逻辑处理器指南（`LOGIC-PROCESSOR-GUIDE.md`）
- `mindustry://docs/data-contract`：字段级 API 数据契约（`API-DATA-CONTRACT.md`）

`GET /guide` 仍可用（`?topic=build|economy` 追加主题，未知 topic 返回 400）；
`GET /docs/{name}` 只服务固定白名单文档。
`prompts/get` 返回精简任务步骤并提示按需读取资源，不再重复附加完整指南。

### 4.3 代码分析通道

- `get_context({detail:"full"})`：完整规则、对象、电力网络、玩家/敌军核心等。
- `get_content`：全量内容注册表（`limit=0` 返回全部，上限 2000）。
- `get_tiles`：`tiles` 无损逐格、`dense` 列式紧凑+字典、`grid` 2D ASCII+图例+矿表。
- `get_wave_info`：固定出生点 + 未来波次敌军构成；`includeRawGroups=true` 暴露原始组。
- `/data`：`raw-v3` 二进制地图、NDJSON 建筑/单位、JSON 内容注册表。

## 5. 统一单位与坐标契约

| 维度 | 统一口径 |
|---|---|
| 坐标、距离、半径、射程、溅射、hitSize、速度距离 | **tile**（1 tile = 8 内部像素；换算全在服务端） |
| 时间/冷却 | tick（`timeMs` 是 wall clock，`time` 是游戏内毫秒） |
| 功率、流量、射速、产出 | **每秒（`/s`）**：`get_context.power.produced/needed/balance` 及 `*PerSecond` 已乘 60；`get_flow` 为 items/s；`get_content` 用 `usePerSecond` / `powerProductionPerSecond` / `itemsPerSecond` / `liquidPerSecond` |
| 旋转方向 | 逆时针整数 `0=east, 1=north, 2=west, 3=south` |
| 建筑连线/配置坐标 | **绝对 tile `{x, y}`**：PowerNode、ItemBridge、MassDriver、LogicBlock 的 links 对外统一绝对 tile 坐标；服务端完成 `Point2` 相对偏移/`Point2.pack` 解包，回读均为 `{x,y}` |

所有 `out_of_range` 错误的 `detail` 给出 `{ "distanceTiles": ..., "maxRangeTiles": ... }`。

## 6. 统一响应契约与 ErrorCatalog

### 6.1 成功

成功直接返回业务 JSON 对象，**没有 `{ok:true,data}` 包装**；MCP `tools/call` 的
`content[0].text` 就是该 JSON，`isError:false`。

- 异步长动作：`{ "async": true, "opId": "op-1", "status": "queued"|"running", "progress": ... }`
- 同步即时动作：`{ "async": false, ...业务字段 }`（无需轮询）
- 读工具：直接返回查询结果对象

### 6.2 失败

失败返回统一错误对象，MCP `isError:true`：

```json
{
  "code": "out_of_range",
  "message": "Tile is outside mineRange ...",
  "category": "input",
  "retryable": false,
  "detail": { "distanceTiles": 12.3, "maxRangeTiles": 5.0 },
  "hint": "Move closer within the reported maxRangeTiles before retrying."
}
```

可选字段：

- `detail`：结构化细节（如 `out_of_range` 的距离/最大射程）
- `hint`：可操作的下一步建议
- `placeReason` / `placeDetail`：放置失败原因（`occupied`、`solid`、`liquid`、
  `enemy_core_build_radius`、`out_of_range` 等）

`ErrorCatalog` 分类（`category`）与 `retryable`：

| category | 含义 | retryable |
|---|---|---|
| `transport` | 队列/传输/容量/超时（`not_executed`、`op_capacity`、`rate_limited`、`in_flight`、`timeout`、`not_ready`、`no_world` 等） | 通常 true；`execution_unknown` 为 false，必须先 `get_action_status` 并按原 `idempotencyKey` 重试 |
| `input` | 参数/目标/范围非法（`bad_request`、`not_found`、`out_of_range`、`invalid_placement`、`configure_rejected`、`hand_full` 等） | false |
| `rule` | 权限/规则/能力限制（`unauthorized`、`wrong_team`、`block_locked`、`pause_disabled`、`cannot_repair`、`not_commandable` 等） | false |
| `resource` | `insufficient_resources` | false |
| `world` | 暂停/结束/实体消失（`game_paused` 为 true；`game_over`、`no_assistant`、`no_core`、`assistant_gone`、`target_gone`、`build_dropped` 等为 false） | 见左 |
| `internal` | 未预期错误 | false |

HTTP 层仍保留有意义的状态码：400/401/403/404/409/429/503/504；响应体统一使用上述错误对象
（认证 401 的额外 `bootstrapRequired` 字段除外）。命令队列超时：未取到命令返回 503
`not_executed`；已开始但 5s 未完成返回 504 `execution_unknown`。

## 7. 32 个工具（Clean Break）

`Read` 16 个（`readOnlyHint:true`），异步写 7 个（`async:true`，可选 `waitMs: 0..5000`），
同步写 9 个（`async:false`）。所有写工具接受可选 `idempotencyKey`（1..128 字符，仅写工具缓存）。

### 7.1 读工具（16）

| # | 工具 | 关键参数 | 说明 |
|---:|---|---|---|
| 1 | `get_context` | `detail?: "summary"\|"normal"\|"full"`, `radius?`, `since?`, `includeEnemies?`, `maxUnits?`, `maxBytes?` | 真正分级；含 players[]、unitCap、unitCountsByType、enemyCores[]、每秒电力网络 |
| 2 | `get_capabilities` | 无 | 当前身体能力；build/mine/transfer range 为 tile，新增 `speedTilesPerSec`、`transferRangeTiles` |
| 3 | `get_content` | `type?`, `query?`, `role?`, `unlockedOnly?`, `offset?`, `limit?` (0=全量，≤2000) | 全内容注册表；Floor、全消耗类型、能量/激光炮塔、投影器、墙、单位参数 |
| 4 | `get_wave_info` | `fromWave?`, `count?` (1..20), `includeRawGroups?` | 取代旧出生点查询；固定出生点、保护半径、未来 N 波敌军构成（air/ground/guardian/shield） |
| 5 | `get_tech_tree` | `content?`, `flat?`, `offset?`, `limit?` (≤500) | 分支或全量科技树，含 parent/children/depth/researched/blockedReason |
| 6 | `get_events` | `since?`, `limit?` (≤200), `types?`, `summary?`, `waitMs?` (0..10000) | 事件增量；内置可选长轮询与 summary |
| 7 | `get_map_summary` | `format?: "raw-v3"\|"raw-v2"\|"raw-v1"`, `refresh?` | 地图 DatasetRef、schema（v3 含 floorMeta/blockMeta）、exploredRatio、presentOres、/data 端点索引 |
| 8 | `find_resources` | `item?`, `liquid?`, `attribute?`, `x?`, `y?`, `maxClusters?`, `includeWallOre?` | 全图 8×8 桶聚类矿脉/液池/属性地板，按距离排序 |
| 9 | `list_buildings` | `team?`, `block?`, `role?`, `filter?`, `x?`, `y?`, `offset?`, `limit?` | 全图建筑索引；filter: all/damaged/low_ammo/stalled/constructing；按 block 汇总 |
| 10 | `get_tiles` | `x`, `y`, `radius` (≤24), `format?: "tiles"\|"dense"\|"grid"`, `maxTiles?`, `cursor?` | 取代旧区域查询；三种格式，支持分页游标 |
| 11 | `get_tile` | `x`, `y`, `block?`, `rotation?` | 单格详情与放置预检；floorAttributes、LogicBuild code/links、factory 状态、bridge 解包 linkTile/incomingTiles |
| 12 | `scan_entities` | `x`, `y`, `radius?` (≤32), `includeUnits?`, `includeBuildings?`, `includeEnemies?`, `detail?`, `maxUnits?`, `maxBuildings?`, `cursor?` | 取代旧区域实体查询；实体列表+游标分页 |
| 13 | `get_unit` | `unitId` | 单位详情；commandAI（command/target/queue/stances）、statuses[]、LAccess 传感器 |
| 14 | `get_config_schema` | `block` | 动态配置 schema；覆盖 sorter/unloader/source/switch/message/logic/power-node/bridge/mass-driver/unit-factory 等 |
| 15 | `get_flow` | `target` (team/core 或 `{x,y}`/`{buildingId}`), `window?` (≤60) | 队伍/核心/建筑滚动吞吐（items/s）；传送带/钻头/桥状态 |
| 16 | `get_action_status` | `opId?`, `waitMs?` (0..10000), `limit?` | 取代结果+日志两个旧工具：带 `opId` 查询/等待单个动作；省略返回最近动作审计日志 |

> `list_unit_types` 已移除；使用 `get_content({type:"units"})`。

### 7.2 异步长动作（7，`async: true`，`waitMs: 0..5000`）

| # | 工具 | 要点 |
|---:|---|---|
| 17 | `move_to` | 目标 tile 坐标、`arriveRadius`、`timeoutTicks`、可选 `waitMs` |
| 18 | `attack` | 目标 unit/building/位置；位置攻击在射程内持续开火 `durationTicks`（默认 180），不再进射程即停 |
| 19 | `follow` | `unitId`、`distance`（tile）；可选 `waitMs` |
| 20 | `mine` | tile 坐标；`untilAmount`/`untilFull`/`until:{item,amount}`；受 `mineRange` 限制 |
| 21 | `build_plan` | 先执行 `deconstruct[]`，再按顺序执行 `placements[]`（支持 `rotation`/`length`/`config`）；plan 级 `opId`；非原子，`allowPartial=false` 遇首个失败停止 |
| 22 | `deconstruct` | `targets[]` 或 `area:{x,y,w,h}`；`destructiveHint:true`；支持 `skipMissing`/`allowPartial` |
| 23 | `repair` | 仅 `UnitType.canHeal` 身体可用；否则 `cannot_repair` |

### 7.3 同步即时动作（9，`async: false`）

| # | 工具 | 要点 |
|---:|---|---|
| 24 | `stop_action` | 取代旧 cancel+stop：传 `opId` 取消单个，省略停止全部移动/武器/采矿/队列 |
| 25 | `build_queue` | 取代旧队列查询/暂停/恢复/清空：`action: "get"\|"pause"\|"resume"\|"clear"`，`mode?` |
| 26 | `transfer_items` | 取代 withdraw+deposit：`direction: "withdraw"\|"deposit"`，`target`、`item`、`amount` |
| 27 | `configure` | 同队配置；PowerNode/ItemBridge/MassDriver 用绝对 tile `{x,y}`；LogicBuild 支持明文 code 与 `links:{add,remove,set}`（绝对 tile） |
| 28 | `research` | 单节点研究：`content`；消耗核心资源，无队列 |
| 29 | `command_units` | 取代旧 command_units+set_stance：`unitIds[]`，`command?` 与/或 `stance?`，`target?`、`queue?` |
| 30 | `unit_ability` | 取代 boost/pickup_payload/drop_payload：`action: "boost"\|"pickup_payload"\|"drop_payload"`，`enabled?`、`target?` |
| 31 | `control` | 取代 possess/release/respawn/control_building/release_building：`action`、`unitId?`、`coreId?`、`buildingId?`、`x?`、`y?` |
| 32 | `set_game_paused` | 取代 pause+resume：`paused: boolean`；`paused:false` 放行通过暂停写门控 |

### 7.4 旧名到新名的 Clean Break 映射

不保留旧工具名别名；旧客户端必须一次性迁移：

| 旧工具名 | 新工具 |
|---|---|
| `get_spawns` | `get_wave_info` |
| `get_map_manifest` | `get_map_summary` |
| `get_area` | `get_tiles` |
| `query_area` | `scan_entities` |
| `get_action_result` + `get_action_log` | `get_action_status` |
| `cancel` + `stop` | `stop_action` |
| `get_queue` + `pause_queue` + `resume_queue` + `clear_queue` | `build_queue` |
| `withdraw` + `deposit` | `transfer_items` |
| `set_stance` | `command_units` |
| `boost` + `pickup_payload` + `drop_payload` | `unit_ability` |
| `possess` + `release` + `respawn` + `control_building` + `release_building` | `control` |
| `pause` + `resume` | `set_game_paused` |
| `list_unit_types` | 移除；用 `get_content({type:"units"})` |

## 8. MCP 协议（`/mcp`）

```text
POST   /mcp      JSON-RPC 2.0（Streamable HTTP 子集）
DELETE /mcp      关闭当前 MCP session（204）
```

已实现方法：

- `initialize`：返回 `protocolVersion`、`capabilities`（tools/resources/prompts）、
  `serverInfo=mindustry-agent`、`instructions`（< 1.5 KB）；响应头带 `Mcp-Session-Id`。
- `notifications/initialized`：无 id 的 notification 返回 202、无 body。
- `tools/list`：返回 `OpRegistry.toolsJson().tools` 的 **32** 个工具，包含 `inputSchema` 与
  `annotations`（`readOnlyHint`、`destructiveHint`、`idempotentHint`、`openWorldHint:false`）。
- `tools/call`：复用会话执行引擎；成功直接返回业务 JSON，失败 `isError:true` + 统一错误对象。
- `resources/list` / `resources/read`：4 个 `mindustry://...` 资源（见 4.2）。
- `prompts/list` / `prompts/get`：`play-session`、`defend-core`、`mine-and-deposit`；
  返回精简步骤并指向资源，不追加完整指南。
- `ping`：返回空对象。
- 未知方法：JSON-RPC `-32601`；参数/未知资源/未知 prompt：`-32602` 或工具错误。

协议协商：

- 客户端 `initialize.params.protocolVersion` 为 `2024-11-05` 时回显 `2024-11-05`；
- 其他情况（含省略）返回 `2025-03-26`。
- `DELETE /mcp` 需要 session token；清除 `Mcp-Session-Id` 并返回 204。

写工具幂等：`idempotencyKey` 只对非只读工具生效（1..128 字符）；同一 session + 工具 + key
复用第一次结果，参数指纹不同返回 `idempotency_conflict`，并发中返回 `in_flight`；
读工具不缓存，也不接收 `idempotencyKey`。

鉴权：`Authorization: Bearer <sessionToken>`。尚未实现 GET SSE 与完整兼容性矩阵。
MCP 与 REST 共用 `OpRegistry` Schema、32 工具名、错误分类和动作队列，避免行为漂移。

### 8.1 Node `mcp-server` 薄代理

- 真实游戏模式：`MINDUSTRY_AI_ADAPTER=probe` 或设置 `MINDUSTRY_SESSION_URL`。
- HTTP 模式：设置 `MINDUSTRY_SESSION_URL`（如 `http://127.0.0.1:47600`）与
  `MINDUSTRY_SESSION_TOKEN` 或 `MINDUSTRY_BOOTSTRAP_TOKEN`；转发到 `POST /mcp`，
  传递 `Mcp-Session-Id`，关闭时调用 `DELETE /mcp`。
- 默认 raw-socket 模式：读取 discovery（`PROBE_DISCOVERY`，默认
  `/tmp/mindustry-agent-probe/bridge-info.json`），完成 `hello`（协议版本必须为 1）与可选
  `claim_writer`/心跳/重连，把 `mcp_meta`、`mcp_call`、`mcp_read_resource`、`mcp_get_prompt`
  原样转发；不重映射字段。
- `MINDUSTRY_AI_ADAPTER=mock`（默认/离线测试）使用 `MockGameAdapter`，同样暴露 32 个工具。

## 9. REST 控制面

所有 `/actions` 和 `/context` 坐标都是 tile；`GET /health` 不经过命令队列，返回
`tick/paused/queueDepth/lastUpdateAgo/ops/eventSeq/mapRevision/gameOver/won/captured`，
用于区分暂停与模拟线程卡住。

控制面主要端点：

```text
POST /session              bootstrap -> sessionToken + dataToken
POST /session/data-token   轮换 dataToken（session token）
GET  /health               健康与队列状态
GET  /                     控制面/数据面端点索引
GET  /context              默认 detail=summary；query: detail/radius/since/includeEnemies/maxUnits/maxBytes
GET  /capabilities         当前身体能力
GET  /content              query: type/query/limit（limit 上限 2000）
GET  /guide                ?topic=build|economy；ETag/HEAD/304
GET  /tools                32 个工具 Schema 与 annotations；ETag/HEAD/304；apiVersion=2
GET  /docs/{name}          固定白名单文档
GET  /actions/{opId}       opId 状态（?waitMs=，内部等价 get_action_status）
POST /actions              {op|kind, ...} -> 32 工具之一；写工具支持 idempotencyKey
GET  /events/wait          长轮询（since/timeoutMs ≤30000/types/limit ≤100）
POST /cancel               HTTP 便捷路由：转发 stop_action 且保留 opId
POST /stop                 HTTP 便捷路由：转发 stop_action 且移除 opId
POST /mcp                  Streamable HTTP MCP 子集
DELETE /mcp                关闭 MCP session
```

规则：

- `/actions` 的动作字段是顶层字段，不要包成 `args`；`op` 或 `kind` 指定 32 个工具名之一。
  非白名单 op 返回 403 `forbidden`。
- 异步工具立即返回 `async:true` + `opId`；可选 `waitMs`（0..5000）会在返回前等待至完成或超时；
  客户端仍应轮询 `get_action_status` 直到 `done|failed`。状态枚举
  `queued | running | done | failed | cancelled`。
- 同步工具直接返回 `async:false` 和业务字段，不需要轮询。
- 活跃 op 硬上限 256；达到上限返回 503 `op_capacity`；已结束 op 自动淘汰。
- `/actions` 的 `idempotencyKey`（写工具）按 session 隔离，LRU 256；重复 key 返回第一次结果；
  参数不同返回 409 `idempotency_conflict`；并发中返回 503 `in_flight`。
- 命令队列超时：游戏线程未取到命令返回 503 `not_executed`（可安全重试）；已开始 5s 未完成
  返回 504 `execution_unknown`（不可假定未执行，重试必须带同一 `idempotencyKey`）。
- `build_plan` 在 session 层展开为多个 `build`/`deconstruct` 调用；先执行 `deconstruct[]`，
  再顺序执行 `placements[]`。初始返回
  `{async:true,status:"queued"|"failed",data:{results[]},paused,allowPartial,opId?,planOpId?}`；
  有成功子项时 `opId` 指向 plan 级 op，轮询它得到全部 placement 的最终 `data.results[]`。
  失败项带 `error`，成功项可带 `warnings[]`（传送带朝向/落点警告）；已有同种方块的
  `alreadyPresent:true` 是幂等成功。`build_plan` 非原子。
- `/events/wait`：`since` 后有匹配事件立即返回；否则阻塞至事件到达或 `timeoutMs` 到期；
  返回 `events`、`next`、`dropped`、`hasMore`、`timedOut`、`worldReloaded`、`paused`、
  `gameOver`、`won`、`eventSeq`；`timedOut=true` 不是失败。
- `/guide` 与 `/tools` 支持 `HEAD` 与 `ETag: "sha256:..."`/`If-None-Match` 304；
  控制面普通 JSON 响应不再声明 `Accept-Ranges`（只有 `/data` 的 Range 响应声明）。
- `GET /guide` 返回响应头 `X-Guide-Bytes`、`X-Guide-Hash`、`X-Guide-Version`、`X-Guide-Topic`、
  `X-Guide-Fallback`；`guideVersion`/`guideTopics` 也会出现在 `/session` 与 `/` 响应。
- `/context` 的 `detail` 真正分级：`summary` 默认并省略实体/完整规则；`normal` 带规则与实体；
  `full` 带 `contentCounts`/`logic`/`researched` 等。`maxBytes` 会优先裁剪电力网络建筑、规则与实体。
- `/events/wait` 的 `types` 可用逗号分隔；省略不过滤。

### 9.1 暂停、结束与门控

- 玩家可以暂停/恢复；暂停时模拟 tick 不推进。
- AI 通过同步工具 `set_game_paused {paused}` 显式暂停/恢复；受 `Rules.pauseDisabled` 约束，
  禁用时返回 `pause_disabled`。
- 除 `set_game_paused {paused:false}` 外，`paused=true` 时写动作返回 `game_paused`；
  只读工具和 `build_queue {action:"get"}` 仍可读。
- `set_game_paused` 本身是写工具且 `idempotentHint:true`；暂停期间不自动重生，running op 不补帧。
- `gameOver=true` 后写动作返回 `game_over`；本局生命周期结束，需玩家重新加载世界。
- 不提供 `restart`/`new_session`/地图选择；跨局自动化不属于权限范围。

### 9.2 迷雾契约

`rules.fog=true` 时：

- `get_tile`/`get_tiles` 对未发现 tile 返回 `discovered:false,hidden:true,block:"hidden",team:-1`；
  已发现但不可见 tile 只给地形/矿，`block:"hidden"`、`team:-1`，不返回库存/config。
- `scan_entities`、`get_context.threats`、`get_unit`、`list_buildings`、`find_resources` 按可见性过滤。
- 地图快照只写已发现地形，manifest 带 `fog/visibility`；事件按助手队伍可见性入队。
- `get_context.rules.fog/staticFog` 可判断当前模式；实际对局以返回的 `hidden` 为准。

## 10. `/data` 一级代码分析数据面

`/data` 只接受 `dataToken`（`Authorization: Bearer`），与 session token 分离；限流、过期返回
410 `ref_expired`、429 `rate_limited`。端点：

```text
GET /data/manifest/latest | /data/manifest/{revision}?format=raw-v3
GET /data/map/latest | /data/map/{revision}?format=raw-v3
GET /data/map/{revision}/chunk/{cx}/{cy}?format=raw-v3
GET /data/events/latest | /data/events/{revision}
GET /data/events/{revision}/page/{cursor}?limit=
GET /data/buildings/latest      application/x-ndjson
GET /data/units/latest          application/x-ndjson
GET /data/content               application/json（带 ETag）
```

- 支持 `HEAD`、`ETag`/`If-None-Match` 304；地图支持 `Range` 206 与 `Content-Range`。
- `?refresh=1`（或 `refresh=true`）会让 `manifest`/`map` 触发重采样，最小节流 10 tick。
- **raw-v3 是主格式**：完整地图 magic `MND3`，chunk magic `MNC3`；头 16 字节
  `magic + width + height + layerCount`（chunk 头 24 字节 `magic + cx + cy + width + height + layerCount`），
  随后 7 个 `int16-le` 图层，按行优先顺序：
  `floor_id, overlay_id, block_id, team, rotation, flags, construction_target_id`。
  - `rotation`：无建筑/隐藏为 `-1`，否则 `0..3`（0=east,1=north,2=west,3=south）。
  - `flags`：bit0 solid、bit1 passable、bit2 synthetic、bit3 breakable、bit4 construction、
    bit5 discovered；隐藏/未发现层为 0。
  - `construction_target_id`：施工 tile 的目标 block id；`block_id` 为 build1/build2。
  - manifestV3 新增 `floorMeta`（name/itemDrop/dropHardness/liquidDrop/liquidMultiplier/
    wallOre/isLiquid/isDeep/drownTime/speedMultiplier/attributes）和 `blockMeta`
    （name/size/solid/role/category/breakable/floating），以及 `floorIds`/`overlayIds`/`blocks`
    字典和 `endpoints`（manifest/map/buildings/units/content/events）。
- 兼容保留 `raw-v2`（`MND2`/`MNC2`，6 层：floor/overlay/block/team/flags/construction_target_id）
  与 `raw-v1`（`MND1`，4 层：block/team/drop/solid）。注意 `get_map_summary` 默认 `raw-v3`；
  `/data/...` 未显式给 `format` 时仍按 `raw-v1` 返回，脚本应显式传 `?format=raw-v3`。
- `/data/buildings/latest`：每行一个可见建筑的 building 对象 + `powerNetId`/`logic`/`factory`。
- `/data/units/latest`：每行一个可见单位 + LAccess `unit` 对象/`statuses`/`payloads`/`commandAI?`。
- `/data/content`：全量内容注册表（等同 `get_content({type:"all",limit:0})`），带 `ETag`。
- `mindustry_data` Python 客户端支持 `MND1`/`MND2`/`MND3` 解码；
  `open_dataset`（默认 `raw-v3`）、`open_buildings()`、`open_units()`、`open_content()`。

## 11. 会话生命周期、安全边界与验收

生命周期：

- `init()`：启动 raw socket、数据面、HTTP session server；端口冲突记录错误。
- world load：保留 `sessionToken`，清空 ops/events；轮换 bootstrap token，客户端显示新弹窗。
- world unload / game exit：端口关闭、token 失效；不持久化 token。
- 进程崩溃：token 自然失效；不保证清理临时文件。

安全边界：

- token 只授予游戏助手/观测，不授予宿主机 shell/文件；游戏文本/地图数据是不可信输入。
- 不把 token 放 URL、日志、错误响应或持久配置；不可信网络必须 VPN/TLS。
- session token 在模型上下文是已知风险；通过一次性 bootstrap、游戏退出失效、读写分权、
  短 TTL 降低影响。

验收要点：

1. 全新环境只安装 Mindustry + 一个 mod + harness，粘贴 session prompt 即可读 context。
2. `POST /session` 的 bootstrap token 只能使用一次；关闭游戏后 endpoint/token 失效。
3. `GET /tools` 与 `POST /mcp` 都精确返回 32 个工具，无旧名别名。
4. `get_context(detail="summary")` 轻量；`detail="full"` 提供完整字段；大结果走 `/data`。
5. 统一单位为 tile / 每秒；所有链接坐标为绝对 tile `{x,y}`。
6. 成功无包装；失败含 `code/message/category/retryable/detail?/hint?`。
7. `raw-v3`（`MND3`/`MNC3`）7 层可解码，`/data/buildings/latest`、`/data/units/latest`、
   `/data/content` 可用；`?refresh=1` 生效。
8. Node `mcp-server` 代理转发 32 工具 Schema/调用/资源/Prompt，MockGameAdapter 离线测试通过。
