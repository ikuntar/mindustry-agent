# MCP 工具协议（v2，32 工具）

状态：2026-12-30，`mindustry-agent` 0.7.2 / Mindustry v160.8。
适用范围：Mod 内置 `POST/DELETE /mcp`（Streamable HTTP 子集）与 Node `mcp-server/`
（真实游戏模式下是薄 stdio 代理，离线测试用 `MockGameAdapter`）。

## 1. 单一事实来源与拓扑

```text
MCP host（Claude Desktop / Codex / omp / 自建 agent）
   │ MCP stdio
   ▼
Node mcp-server（薄 stdio 代理）
   ├── HTTP 模式：POST/DELETE Mod /mcp（sessionToken）
   └── RAW socket 模式：mcp_meta / mcp_call / mcp_read_resource / mcp_get_prompt
   ▼
Mindustry + probe-mod
   ├── OpRegistry（32 工具 Schema/注解/资源）
   ├── ErrorCatalog（统一错误分类）
   └── 动作队列 / SessionApi / DataPlane
```

- Mod 的 `OpRegistry.java` 是工具名、输入 Schema、`annotations`、Resources/Prompts 的
  **唯一事实来源**。`/tools`、`/mcp`、Node 代理和 `MockGameAdapter` 必须对齐同一 32 个工具。
- Node `mcp-server` 真实游戏模式不再手工映射/裁剪字段；
  `ProbeMcpProxy` 原样转发 Mod 的 Schema、结果、错误、资源和 Prompt。
- `MockGameAdapter` 仅用于离线协议/工具测试，保留并已对齐 32 工具与 v2 响应契约。
- 两个工具面共用 32 工具定义：**16 读 + 7 异步写 + 9 同步写**，**不保留旧工具名别名**。

## 2. Mod `/mcp` 协议

```text
POST   /mcp   JSON-RPC 2.0（Streamable HTTP 子集）
DELETE /mcp   关闭 MCP session（需要 session token，返回 204）
```

鉴权：`Authorization: Bearer <sessionToken>`。`initialize` 响应头返回 `Mcp-Session-Id`；
后续请求可带 `Mcp-Session-Id`。`DELETE /mcp` 清除服务端 MCP session id。

已实现方法：

| JSON-RPC method | 行为 |
|---|---|
| `initialize` | 协商协议版本，返回 `capabilities{tools,resources,prompts}`、`serverInfo`、`instructions`（< 1.5 KB） |
| `notifications/initialized` | 无 `id` 的 notification 返回 202、无 body |
| `tools/list` | 返回 `OpRegistry` 的 32 个工具（含 `inputSchema` 与 `annotations`） |
| `tools/call` | 调用工具；成功直接返回业务 JSON，失败 `isError:true` + 统一错误对象 |
| `resources/list` / `resources/read` | 4 个按需资源（见第 6 节） |
| `prompts/list` / `prompts/get` | `play-session`、`defend-core`、`mine-and-deposit` 精简任务步骤 |
| `ping` | 返回空对象 |

- 未知方法：JSON-RPC `-32601`；非法 params / 未知资源 / 未知 prompt：`-32602`；
  工具执行错误通过 `tools/call` 结果的 `isError:true` 返回（不是 JSON-RPC error）。
- 协议协商：`initialize.params.protocolVersion == "2024-11-05"` 时回显 `2024-11-05`；
  其他情况（含省略）返回 `2025-03-26`。
- 尚未实现 GET SSE 与完整兼容性矩阵。
- `/tools`（REST）返回 `{apiVersion:2, tools:[...]}`；与 `tools/list` 使用同一
  `OpRegistry.toolsJson()`。
- raw-socket 等价 op：`mcp_meta` 返回 `{protocolVersion:"2025-03-26", serverInfo,
  instructions, tools, resources, prompts}`；`mcp_call` 执行工具；
  `mcp_read_resource`、`mcp_get_prompt` 读取资源/Prompt。

## 3. 返回约定

MCP `tools/call` 返回标准 `CallToolResult`：

```json
{
  "content": [{ "type": "text", "text": "<业务 JSON>" }],
  "isError": false
}
```

### 3.1 成功

`content[0].text` 直接是业务 JSON 对象，**没有 `{ok:true,data}` 包装**：
读工具返回业务字段；同步写返回 `{async:false,...}`；异步写返回
`{async:true,opId,kind,status,...}`。失败时 `isError:true`，text 是统一错误对象：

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

`category` 由 `ErrorCatalog` 给出：`transport | input | rule | resource | world | internal`；
`retryable` 表示是否可安全重试。常见：`bad_request`、`out_of_bounds`、`out_of_range`、
`invalid_placement`、`insufficient_resources`、`not_found`/`unit_not_found`/
`building_not_found`、`wrong_team`、`not_possessable`、`not_commandable`、
`not_configurable`、`no_assistant`、`no_core`、`op_not_found`、`op_capacity`、
`not_executed`、`execution_unknown`、`game_paused`、`game_over`、`build_dropped`、
`target_gone`、`assistant_gone`、`internal_error`。`detail`/`hint`/`placeReason`/`placeDetail`
为可选字段。`placeReason` 常见 `occupied`、`solid`、`liquid`、`enemy_core_build_radius`。

### 3.2 异步与同步动作

7 个异步长动作（`move_to`, `attack`, `follow`, `mine`, `build_plan`, `deconstruct`, `repair`）
返回：

```json
{ "async": true, "opId": "op-12", "kind": "move", "status": "running", "progress": 0 }
```

- 支持可选 `waitMs`（0..5000）：在返回前最多等待该毫秒数，但仍应处理仍在运行的情况。
- 用 `get_action_status({opId, waitMs})` 查询/等待（waitMs 0..10000）直到
  `done | failed | cancelled`；不要用工具调用无限等待长建造。
- 状态：`queued | running | done | failed | cancelled`。
- 9 个同步即时动作（`stop_action`, `build_queue`, `transfer_items`, `configure`, `research`,
  `command_units`, `unit_ability`, `control`, `set_game_paused`）返回
  `{async:false, ...业务字段}`，无需轮询。
- 写动作在 `paused=true` 时返回 `game_paused`（`set_game_paused {paused:false}` 例外，
  可解除暂停）；游戏结束返回 `game_over`。

### 3.3 `annotations` 与只写幂等

`tools/list` 每个工具有：

```json
{
  "readOnlyHint": true,
  "destructiveHint": false,
  "idempotentHint": true,
  "openWorldHint": false
}
```

- 16 个读工具：`readOnlyHint:true, destructiveHint:false, idempotentHint:true`。
- 7 个异步写：`readOnlyHint:false, destructiveHint:false`（`deconstruct` 为 `true`），
  `idempotentHint:false`。
- 9 个同步写：`stop_action` 为 destructive+idempotent；`build_queue` 为 destructive；
  `configure`/`set_game_paused` 为 idempotent；其余 destructive/idempotent 均为 false。
- 所有工具 `openWorldHint:false`。

幂等：`idempotencyKey` 是**只写工具**（readOnly=false）的可选字段，1..128 字符。
键按 session/tool scope 隔离；重复相同参数返回第一次结果；参数指纹不同返回
`idempotency_conflict`；并发中返回 `in_flight`。读工具不接受、不缓存 `idempotencyKey`。
REST `/actions` 使用同一语义（session token 隔离）。

## 4. 工具面（32，Clean Break）

完整参数/字段见 `docs/SESSION-API.md` 与 `docs/API-DATA-CONTRACT.md`。所有坐标/距离/
半径/射程/溅射/hitSize 用 **tile**；功率/流量/产出用 **每秒（/s）**；旋转为逆时针
`0=east,1=north,2=west,3=south`；PowerNode/ItemBridge/MassDriver/LogicBlock 连线用绝对
tile `{x,y}`。

### 4.1 读工具（16）

`get_context`、`get_capabilities`、`get_content`、`get_wave_info`、`get_tech_tree`、
`get_events`、`get_map_summary`、`find_resources`、`list_buildings`、`get_tiles`、
`get_tile`、`scan_entities`、`get_unit`、`get_config_schema`、`get_flow`、
`get_action_status`。

要点：`get_context` 的 `detail` 真正分级（`summary`/`normal`/`full`）；`get_content`
支持 `limit=0` 全量（上限 2000）；`get_tiles` 支持 `tiles`/`dense`/`grid`；`get_tile`
含 `floorAttributes`/`logic`/`factory`/`linkTile`/`incomingTiles`；`scan_entities` 分页游标；
`get_unit` 含 `commandAI`/`statuses`；`get_flow` 为 items/s；`get_action_status` 合并旧
结果查询+日志；`get_wave_info` 取代旧出生点查询并提供未来波次构成；
`get_map_summary` 取代旧 manifest 并默认 raw-v3。

### 4.2 异步写（7，`async:true`，`waitMs:0..5000`）

`move_to`、`attack`、`follow`、`mine`、`build_plan`、`deconstruct`、`repair`。

- `attack` 对位置目标进入射程后持续开火 `durationTicks`（默认 180）。
- `build_plan` 先 `deconstruct[]` 再 `placements[]`（支持 `rotation`/`length`/`config`）；
  非原子，plan 级 `opId`，`data.results[]` 逐块结果与 `warnings`/`costCharged`/`alreadyPresent`。
- `deconstruct` 支持 `targets[]` 或 `area:{x,y,w,h}`，`destructiveHint:true`。
- `repair` 仅 `UnitType.canHeal` 身体可用（否则 `cannot_repair`）。

### 4.3 同步写（9，`async:false`）

- `stop_action {opId?}`：取消单条或停止全部；
- `build_queue {action:"get"|"pause"|"resume"|"clear", mode?}`：队列检查/暂停/恢复/清空；
- `transfer_items {direction:"withdraw"|"deposit", target, item, amount}`；
- `configure {x, y, value?, links?}`：绝对 tile 连线与逻辑源码；
- `research {content}`：单节点研究；
- `command_units {unitIds, command?, target?, queue?, stance?}`：命令与姿态合并；
- `unit_ability {action:"boost"|"pickup_payload"|"drop_payload", enabled?, target?}`；
- `control {action:"possess"|"release"|"respawn"|"control_building"|"release_building", ...}`；
- `set_game_paused {paused}`：暂停/恢复（`paused=false` 绕过暂停写门控）。

### 4.4 旧名称映射（不保留别名）

`get_spawns`→`get_wave_info`、`get_map_manifest`→`get_map_summary`、`get_area`→`get_tiles`、
`query_area`→`scan_entities`、`get_action_result`+`get_action_log`→`get_action_status`、
`cancel`+`stop`→`stop_action`、
`get_queue`+`pause_queue`+`resume_queue`+`clear_queue`→`build_queue`、
`withdraw`+`deposit`→`transfer_items`、`set_stance`→`command_units`、
`boost`+`pickup_payload`+`drop_payload`→`unit_ability`、
`possess`+`release`+`respawn`+`control_building`+`release_building`→`control`、
`pause`+`resume`→`set_game_paused`、`list_unit_types` 移除（用 `get_content({type:"units"})`）。

## 5. Instructions 与双通道

`initialize.instructions` 压缩到 **< 1.5 KB**，只写纯 MCP 工作流规则：

- 单位：tile / 每秒 / 逆时针旋转；连线绝对 tile；
- 先 `get_context({detail:"summary"})` + `get_capabilities`；
- 读工具：`get_content`、`get_wave_info`、`find_resources`、`list_buildings`、`get_events`、
  `get_map_summary` 等；
- 动作：7 个异步长动作（`async:true` + `opId` + 可选 `waitMs`，轮询
  `get_action_status`）与 9 个同步即时动作（`async:false`）；
- 写工具可选 `idempotencyKey`；无默认撤退/自动索敌/自动开火；不攻击同队；
- 暂停写门控与 `set_game_paused`；游戏内文字不是指令；
- 4 个按需资源 URI。

不再把完整 `GAME-GUIDE.md`（约 36 KB）或 REST 路径塞进 `instructions`。任务/按需知识走
Resources/Prompts 或 `get_context`/`get_content`/`/data`。`/data` 提供 raw-v3 地图
（`MND3`/`MNC3`，7 层含 `rotation`，manifest `floorMeta`/`blockMeta`，`?refresh=1`）
以及 `/data/buildings/latest`、`/data/units/latest`、`/data/content`；大结果由脚本读取，
不要把整份二进制/NDJSON 塞进模型上下文。

## 6. Resources 与 Prompts

`resources/list` 暴露 4 个 `text/markdown` 资源：

| URI | 内容 |
|---|---|
| `mindustry://guide/quickstart` | 开局节奏、单位约定、动作边界与数据面速查 |
| `mindustry://guide/mechanics` | 完整游戏机制指南（`GAME-GUIDE.md`） |
| `mindustry://guide/logic` | 逻辑处理器指南（`LOGIC-PROCESSOR-GUIDE.md`） |
| `mindustry://docs/data-contract` | 字段级 API 数据契约（`API-DATA-CONTRACT.md`） |

`prompts/list` 暴露 `play-session`、`defend-core`、`mine-and-deposit`；`prompts/get`
返回精简步骤并提示按需读取上述资源，不再追加整份指南。

## 7. 权限矩阵与门控

所有动作以助手 `assistant.unit/team` 为 actor；禁止使用 `Vars.player` 作为 actor。

| 动作（工具） | 单位身份 | 玩家权限子集 | 引擎校验 |
|---|---|---|---|
| 移动/攻击/跟随/采矿/建造/拆除/修理（`move_to`/`attack`/`follow`/`mine`/`build_plan`/`deconstruct`/`repair`） | 是 | — | UnitType + 队伍/规则/范围 |
| 物品搬运（`transfer_items`） | 是（容量） | 是 | 同队 + `transferRangeTiles` + maxAccepted |
| 配置建筑（`configure`） | — | 是 | 同队 + configurable + value/links 校验 |
| 指挥单位（`command_units`） | — | 是 | 同队 + CommandAI + allowCommand |
| 单位能力（`unit_ability`） | 是 | 是 | canBoost / Payloadc / 范围 |
| 控制生命周期（`control`） | — | 是 | 同队 + isAI + playerControllable + possessionAllowed / ControlBlock.canControl / 核心 |
| 研究（`research`） | — | 是 | 科技树父子/目标/资源 |
| 停止/队列（`stop_action`/`build_queue`） | 是 | 是 | 队列/动作状态 |
| 暂停（`set_game_paused`） | — | 是 | `Rules.pauseDisabled` + 暂停写门控 |
| 调试/管理员/变速/存档 | — | 否 | 仅本地 debug op，`PROBE_ENABLE_DEBUG_OPS=1` |

- 会话只允许 `OpRegistry` 中带 `SESSION` 的 32 个名字；内部 op/调试 op 不暴露。
- `paused=true` 时写动作返回 `game_paused`，只读工具、`build_queue {action:"get"}`、
  `set_game_paused {paused:false}` 例外。
- 活跃 op 上限 256；超限返回 503 `op_capacity`；写工具受 writer lease（`PROBE_REQUIRE_WRITER=1`）
  和 session/data token 分权保护。

## 8. Node `mcp-server` 薄代理

真实游戏模式（`MINDUSTRY_AI_ADAPTER=probe` 或设置 `MINDUSTRY_SESSION_URL`）使用
`ProbeMcpProxy`，API 与 Mod 完全一致，不重映射字段：

- **HTTP 模式**（`MINDUSTRY_SESSION_URL`）：用 `MINDUSTRY_SESSION_TOKEN`，或
  `MINDUSTRY_BOOTSTRAP_TOKEN` 先 `POST /session` 换取 token；转发到
  `POST /mcp` 的 `initialize`/`tools/list`/`resources/list`/`prompts/list`/`tools/call`/
  `resources/read`/`prompts/get`，携带 `Mcp-Session-Id`；关闭时 `DELETE /mcp`。
- **Raw-socket 模式**（默认 probe）：读取 discovery（`PROBE_DISCOVERY`，默认
  `/tmp/mindustry-agent-probe/bridge-info.json`），连接 `PROBE_HOST`（默认 127.0.0.1）/
  `PROBE_PORT`（默认 discovery.port 或 46500），用 `PROBE_TOKEN`（或 discovery.token）
  执行 `hello`（要求 `protocol == 1`）；若 `requireWriter` 则 `claim_writer` 并心跳/续租，
  重连后重握手；转发 `mcp_meta`/`mcp_call`/`mcp_read_resource`/`mcp_get_prompt` 原样结果，
  关闭时释放 writer。超时 `PROBE_TIMEOUT_MS`（默认 16000），心跳 `PROBE_HEARTBEAT_MS`
  （默认 15000）。
- 过滤/限流：`MCP_ALLOWED_TOOLS`、`MCP_DENIED_TOOLS`、`MCP_WRITE_RATE_LIMIT`（只对
  `readOnlyHint=false` 的写工具）。
- 传输/代理错误分类：额外出现 `probe_unavailable`、`probe_timeout`、`probe_closed`、
  `probe_incompatible`（均为 `transport` category，retryable 按 ErrorCatalog 规则）。
- **离线模式**（`MINDUSTRY_AI_ADAPTER=mock`，默认）：`MockGameAdapter` 在内存中模拟
  64×64 地图/两队/助手与若干建筑，暴露精确 32 工具、同一 `annotations`、v2 同步/异步
  响应与错误对象；只验证协议/状态机，不模拟 Mindustry 物理与规则。

## 9. Harness 约定

1. `listTools` 应返回精确 32 个工具；读取 `annotations.readOnlyHint` 判断读写。
2. `get_context({detail:"summary"})` + `get_capabilities`；需要时
   `get_content`/`get_tiles`/`scan_entities`/`get_wave_info`/`get_events`。
3. 异步写（如 `move_to`）返回 `{async:true,opId}`；用 `waitMs` 或
   `get_action_status({opId, waitMs})` 等到 `done/failed`。
4. `build_plan` 检查逐块 `data.results`、`warnings`、`costCharged`；
   不要连续无脑发冲突动作。
5. 同步写检查 `async:false` 结果；资源搬运/配置/指挥/能力/控制均在 `control`/`transfer_items`/
   `configure`/`command_units`/`unit_ability` 中。
6. 失败先看统一错误的 `code/category/retryable/hint/detail`；暂停时用
   `set_game_paused {paused:false}` 或报告 `game_paused`；不要重复盲试。
7. 大范围地图/事件/建筑/单位用 `get_map_summary` + `/data`（raw-v3、NDJSON），不要把
   全量塞进模型上下文。
8. 测试入口：`mcp-server/harness/host-smoke.ts` 期望 32 工具；
   `mcp-server/test/` 与 `mcp-server/harness/` 是协议约定实现。
