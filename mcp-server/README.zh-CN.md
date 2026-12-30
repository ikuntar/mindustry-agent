# Mindustry Agent MCP server

[English](README.md) | [简体中文](README.zh-CN.md)

游戏内合作助手的 MCP stdio 接口。MCP host 负责目标和 agent loop；这个 server 暴露无状态的游戏工具面。

本包实现 v2 **32 工具** 契约（16 读 + 7 异步写 + 9 同步写），不保留旧工具名别名。
真实游戏模式下它是**薄 stdio 代理**：

- HTTP 模式（`MINDUSTRY_SESSION_URL`）：转发到 mod 的 `POST /mcp`（Streamable HTTP
  子集），传递 `Mcp-Session-Id`，关闭时调用 `DELETE /mcp`。
- Raw-socket 模式（`MINDUSTRY_AI_ADAPTER=probe` 默认）：读取 probe discovery 文件，
  完成 `hello`（需要时 `claim_writer`/心跳），原样转发 `mcp_meta`、`mcp_call`、
  `mcp_read_resource`、`mcp_get_prompt`；不重映射或丢弃工具 Schema、annotations、错误、
  资源和 Prompt。

`MockGameAdapter` 保留用于离线协议测试，并对齐同一套 32 工具与 v2 响应契约。

## 运行

```bash
npm install
npm run build
npm test
npm run harness          # 默认 mock
```

连接真实游戏时使用仓库 wrapper，确保选中真实代理：

```bash
# raw-socket 模式（通过 probe discovery）
/ABS/PATH/mindustry-agent/scripts/mindustry-mcp --check
# 在 MCP host 中：
/ABS/PATH/mindustry-agent/scripts/mindustry-mcp

# 或 HTTP 模式转发到 mod /mcp
MINDUSTRY_SESSION_URL=http://127.0.0.1:47600 \
MINDUSTRY_BOOTSTRAP_TOKEN=*** \
  /ABS/PATH/mindustry-agent/scripts/mindustry-mcp
```

wrapper 默认 `MINDUSTRY_AI_ADAPTER=probe`；它不会在启动时跑 `npm build`，以保持 MCP
stdout 干净。Claude Code、Claude Desktop、Codex、OpenCode、omp 和 Hermes 的配置示例见
`../docs/HARNESS-INTEGRATION.md`。

### 代理环境变量

- `MINDUSTRY_AI_ADAPTER`：`mock`（默认/离线）或 `probe`（真实游戏代理）
- `MINDUSTRY_SESSION_URL`：启用 HTTP 模式（如 `http://127.0.0.1:47600`）
- `MINDUSTRY_SESSION_TOKEN` / `MINDUSTRY_BOOTSTRAP_TOKEN`：HTTP 鉴权
  （只给一次性 bootstrap 时会先 `POST /session`）
- `PROBE_DISCOVERY`（默认 `/tmp/mindustry-agent-probe/bridge-info.json`）、
  `PROBE_HOST`、`PROBE_PORT`、`PROBE_TOKEN`
- `PROBE_TIMEOUT_MS`、`PROBE_HEARTBEAT_MS`：raw-socket 超时/心跳
- `MCP_ALLOWED_TOOLS`、`MCP_DENIED_TOOLS`、`MCP_WRITE_RATE_LIMIT`：过滤与写工具限流
  （写 = `annotations.readOnlyHint === false`）

## 工具

精确 32 个工具，与 `probe-mod/src/ai/probe/OpRegistry.java` 对齐。协议见
`../docs/MCP-PROTOCOL.md`，完整参数与语义见 `../docs/SESSION-API.md`。

读（16）：

`get_context`, `get_capabilities`, `get_content`, `get_wave_info`, `get_tech_tree`,
`get_events`, `get_map_summary`, `find_resources`, `list_buildings`, `get_tiles`,
`get_tile`, `scan_entities`, `get_unit`, `get_config_schema`, `get_flow`,
`get_action_status`

异步写（7，`async:true`，可选 `waitMs` 0..5000）：

`move_to`, `attack`, `follow`, `mine`, `build_plan`, `deconstruct`, `repair`

同步写（9，`async:false`）：

`stop_action`, `build_queue`, `transfer_items`, `configure`, `research`,
`command_units`, `unit_ability`, `control`, `set_game_paused`

契约要点：

- 统一单位：坐标/距离/半径/射程/溅射/hitSize 用 **tile**；功率/流量/产出用每秒（`/s`）；
  旋转为逆时针 `0..3`；建筑连线用绝对 tile `{x,y}`。
- 成功直接返回业务 JSON（无 `{ok:true,data}` 包装）；失败返回
  `{code,message,category,retryable,detail?,hint?}`（`ErrorCatalog` 分类）。
- 写工具支持只写的 `idempotencyKey`；读工具不缓存。
- `initialize.instructions` < 1.5 KB；完整知识按需读 `mindustry://guide/quickstart`、
  `mindustry://guide/mechanics`、`mindustry://guide/logic`、`mindustry://docs/data-contract`。
- `initialize` 协商 `2025-03-26`（默认）或 `2024-11-05`；工具定义含 `annotations`；
  HTTP 模式 `DELETE /mcp` 关闭 session。
- `/data` 提供 raw-v3 地图（`MND3`/`MNC3`，7 层含 `rotation`，manifest 含
  `floorMeta`/`blockMeta`，`?refresh=1`）以及 `/data/buildings/latest`、
  `/data/units/latest`、`/data/content`（不要把大结果直接塞进上下文）。
- `repair` 只对 `UnitType.canHeal` 的身体可用；Serpulo 的 Alpha/Beta/Gamma builder
  会返回 `cannot_repair`。

## 目录结构

```text
src/
  types.ts                 shared protocol/adapter types
  errors.ts                与 ErrorCatalog 对齐的错误分类
  server.ts                薄代理 MCP server + 32 工具 MockGameAdapter server
  index.ts                 stdio 入口（probe/session 走代理，离线走 mock）
  adapters/
    MockGameAdapter.ts     离线测试用确定性内存 32 工具游戏
    ProbeMcpProxy.ts       无损 stdio <-> Mod /mcp 或 raw-socket mcp_* 代理
test/                      adapter + MCP 协议测试
harness/
  smoke.ts                 mock/probe 完整 stdio 冒烟
  host-smoke.ts            通过 scripts/mindustry-mcp 的通用 host 冒烟
  llm.ts                   OpenAI-compatible 工具循环
  scenario.ts              固定 Fortress 场景
```

## 设计约束

- 助手是独立的单位/队伍，绝不冒充 `Vars.player`。
- 7 个异步写工具返回 `{async:true,opId,...}`，用 `get_action_status`（或 `waitMs`）等待；
  9 个同步写工具立即返回 `{async:false}`。
- `build_plan` 会扣除资源并随时间建造；没有 god-hand `constructFinish`。
- 没有聊天 UI；只提供 harness/MCP host 的工具接口。
- MCP server 不包含长期目标/规划器；那属于 host。
