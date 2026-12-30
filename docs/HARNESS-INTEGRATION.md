# 主流 MCP Harness 接入

目标：让 Claude Code / Claude Desktop / Codex / OpenCode / Hermes / omp 这类已有
agent loop 的 host 直接调用本项目的 MCP server，而不是在本项目里再实现长期目标。

当前实现是 v2（32 工具，Clean Break，无旧工具名别名）：

- Mod 内置 `POST/DELETE /mcp`（Streamable HTTP 子集）是工具/Schema/错误/资源的事实来源。
- Node `mcp-server` 在真实游戏模式下是**薄 stdio 代理**：HTTP 模式转发到 Mod `/mcp`，
  或 raw-socket 模式转发 `mcp_meta`/`mcp_call`/`mcp_read_resource`/`mcp_get_prompt`，
  不重映射字段。`MockGameAdapter` 仅用于离线协议测试，并对齐 32 个工具。
- 会话上下文分双通道：`initialize.instructions` < 1.5 KB；完整知识按需读 4 个 MCP
  Resources（`mindustry://guide/quickstart`、`mindustry://guide/mechanics`、
  `mindustry://guide/logic`、`mindustry://docs/data-contract`）或 `GET /guide`。

## 职责边界

- **Host/harness 负责**：目标、长期计划、重试策略、上下文管理、模型选择。
- **MCP server 负责**：暴露 32 个游戏工具、把调用无损转发到真实游戏 mod、返回有界观测。
- MCP server 不内置 planner、不自动玩游戏、不保存跨会话目标。
- 推荐 host 每一轮只做一个动作或一个短动作序列，然后重新读 `get_context`。

## 前置条件

1. 已构建 MCP server：
   ```bash
   cd mcp-server
   npm install
   npm run build
   ```
2. 已启动带 probe mod 的 Mindustry 服务端：
   ```bash
   /ABS/PATH/mindustry-agent/scripts/start-game-server.sh
   /ABS/PATH/mindustry-agent/scripts/mindustry-mcp --check
   ```
   `start-game-server.sh` 需要先有 `probe-mod/build/mindustry-agent.jar`；停止用
   `scripts/stop-game-server.sh`。`run-fixed-scenario.sh` 是一次性验收，不要和长期 host 共用。
3. Harness 启动的命令必须是 **`scripts/mindustry-mcp`**，不要直接
   `node dist/src/index.js`；直接启动默认是 mock adapter，会得到假游戏。

`scripts/mindustry-mcp` 默认 `MINDUSTRY_AI_ADAPTER=probe`，不会在启动时 `npm build`
（避免污染 MCP stdout）。真实游戏代理参数：

- raw-socket 模式（默认 probe）：读取 `PROBE_DISCOVERY`（默认
  `/tmp/mindustry-agent-probe/bridge-info.json`），连接 `PROBE_HOST`/`PROBE_PORT`
  （`PROBE_PORT` 缺省用 discovery 或 46500）；可选 `PROBE_TOKEN`、`PROBE_TIMEOUT_MS`、
  `PROBE_HEARTBEAT_MS`。执行 `hello`，必要时 `claim_writer`/心跳，关闭时释放 writer。
- HTTP 模式：设置 `MINDUSTRY_SESSION_URL=http://127.0.0.1:47600`，以及
  `MINDUSTRY_SESSION_TOKEN` 或 `MINDUSTRY_BOOTSTRAP_TOKEN`（bootstrap 先 `POST /session`），
  代理转发到 Mod `/mcp`，关闭时调用 `DELETE /mcp`。
- 工具过滤/限流：`MCP_ALLOWED_TOOLS`、`MCP_DENIED_TOOLS`、`MCP_WRITE_RATE_LIMIT`。

## 各 host 配置

把 `/ABS/PATH` 换成实际仓库路径。

### Claude Code

```bash
claude mcp add -s user mindustry -- /ABS/PATH/mindustry-agent/scripts/mindustry-mcp
claude mcp list
```

项目级：

```bash
claude mcp add -s project mindustry -- /ABS/PATH/mindustry-agent/scripts/mindustry-mcp
```

### Claude Desktop

`claude_desktop_config.json`：

```json
{
  "mcpServers": {
    "mindustry": {
      "command": "/ABS/PATH/mindustry-agent/scripts/mindustry-mcp",
      "args": []
    }
  }
}
```

### Codex

```bash
codex mcp add mindustry -- /ABS/PATH/mindustry-agent/scripts/mindustry-mcp
```

或 `~/.codex/config.toml`：

```toml
[mcp_servers.mindustry]
command = "/ABS/PATH/mindustry-agent/scripts/mindustry-mcp"
args = []
startup_timeout_sec = 20
tool_timeout_sec = 120
```

### OpenCode

```bash
opencode mcp add mindustry -- /ABS/PATH/mindustry-agent/scripts/mindustry-mcp
```

或 `opencode.json(c)`（当前 schema 用 `mcp.servers`）：

```json
{
  "$schema": "https://opencode.ai/config.json",
  "mcp": {
    "servers": {
      "mindustry": {
        "type": "local",
        "command": ["/ABS/PATH/mindustry-agent/scripts/mindustry-mcp"],
        "timeout": 120000
      }
    }
  }
}
```

### omp (oh-my-pi)

不要把 Mindustry MCP 配置放进代码仓库的 `.omp/mcp.json`：omp 会在该仓库的每次会话
都加载 32 个游戏工具，写代码时也会被污染。使用独立游戏目录的 launcher：

```bash
cd /ABS/PATH/mindustry-agent
scripts/omp-mindustry
```

launcher 把配置写到 `~/.mindustry-omp/.omp/mcp.json`（可用
`MINDUSTRY_OMP_WORKDIR` 改路径），再在该目录启动 omp；MCP command 使用仓库绝对路径。
这样：

- 在仓库里直接运行 `omp` 不会加载游戏 MCP；
- 游戏会话配置独立于代码会话；
- omp 退出后 stdio MCP 子进程一起退出，没有常驻 MCP daemon；
- 不会安装或加载 mindustry skill。

等价配置：

```json
{
  "mcpServers": {
    "mindustry": {
      "type": "stdio",
      "command": "/ABS/PATH/mindustry-agent/scripts/mindustry-mcp",
      "env": { "MINDUSTRY_AI_ADAPTER": "probe" }
    }
  }
}
```

### Hermes

`~/.hermes/config.yaml`：

```yaml
mcp_servers:
  mindustry:
    command: "/ABS/PATH/mindustry-agent/scripts/mindustry-mcp"
    args: []
    timeout: 120
```

Hermes 会把工具注册为 `mcp_mindustry_*`，重启后生效。

## 推荐的 host system prompt

```text
You are operating a Mindustry co-op assistant through MCP tools.
The game server and probe are already running. The MCP server is stateless:
you own the current goal and the loop.

Conventions:
- All coordinates, distances, radii, ranges, splash, hitSize are TILE units.
- Power, flow, and production rates are PER SECOND (/s).
- Rotation is counter-clockwise: 0=east, 1=north, 2=west, 3=south.
- Building links (PowerNode/ItemBridge/MassDriver/LogicBlock) use absolute tile {x,y}.
- Success returns the JSON object directly (no {ok:true,data}); errors return
  {code,message,category,retryable,detail?,hint?}.

Loop:
1. Call get_context with detail="summary" and get_capabilities.
2. Choose one action that advances the goal; inspect content/wave/resource data
   with get_content, get_wave_info, find_resources, list_buildings, get_tiles,
   get_tile, scan_entities, get_flow.
3. The 7 async write tools (move_to, attack, follow, mine, build_plan, deconstruct,
   repair) return {async:true, opId} and accept optional waitMs (0..5000); poll
   get_action_status until done/failed.
4. The 9 sync write tools (stop_action, build_queue, transfer_items, configure,
   research, command_units, unit_ability, control, set_game_paused) return
   {async:false} immediately.
5. Re-read context; read code/category/retryable/hint before retrying.
6. Do not use mock state. Do not invent units, buildings, or map tiles.
7. Use get_map_summary for the read-only /data plane (raw-v3 map, buildings,
   units, content); never dump full binary/NDJSON into context.

You are the assistant unit, not the human player. Use control for
possess/release/respawn/control_building/release_building. This server does not
plan long-term goals.

Action policy: no default retreat, idle targeting, or auto-fire. Movement,
attack, follow, build, and mine happen only through explicit actions.
```

## 工具使用约定

- 先 `get_context({detail:"summary"})` + `get_capabilities`；需要细节用
  `get_tiles`/`get_tile`/`scan_entities`/`list_buildings`/`find_resources`/
  `get_wave_info`/`get_content`/`get_flow`。
- 写工具：7 个长动作返回 `{async:true,opId,...}`，用 `waitMs`（0..5000）或
  `get_action_status({opId,waitMs})` 轮询到 `done/failed`；9 个即时动作返回
  `{async:false,...}` 无需轮询。
- `move_to`/`attack`/`follow`/`mine`/`build_plan`/`deconstruct`/`repair` 支持
  `timeoutTicks`；超时返回 `failed` + `data.code=timeout`。
- 写工具可用 `idempotencyKey`（1..128 字符，只写生效）；host 重试同一动作时复用 key，
  避免重复执行。
- 不确定错误时先看 `error.code/category/retryable/hint/detail`，不要盲目重试；
  `out_of_range` 带 `detail.distanceTiles/maxRangeTiles`。
- 暂停时写动作返回 `game_paused`；如规则允许用
  `set_game_paused({paused:false})` 恢复。`stop_action` 取消/停止当前动作。
- 目标较长时由 host 拆成子目标；mcp server 不保存计划。

## 模型选择（测试与长流程）

- 长流程/真正多步任务：优先用 `deepseek-v4.1-flash`（OpenAI-compatible 端点）；
  它更适合多轮工具调用。
- 本地测试：优先 `lfm3`，再试 `qwen3.5:4b`；两者都要限制工具集做冒烟。
- 显存：本地只常驻一个模型；先确认 `nvidia-smi` 显存余量，跑完卸载再换模型。
  不要并行加载多个 4B/7B 模型。
- 仓库不写 API key；通过 host/provider 的环境变量注入。
- `LLM_TOOL_FILTER`/`LLM_TOOL_CHOICE` 只用于本项目 LLM harness 冒烟，
  主流 host 应使用自己的工具选择和审批机制。

## 战役模式（Ground Zero）

专用服务端没有原生 `campaign` 命令，只有 `host <map> [mode]`。仓库通过
`scripts/start-ground-zero-server.sh` 做了 campaign-like fixture：

- 从 jar 载入内嵌 `maps/serpulo/groundZero.msav`
- `host groundZero survival`
- 设置 `rules.sector = SectorPresets.groundZero.sector`
- `rules.winWave = captureWave`（本版本为 10）
- 给队伍 150 copper / 50 lead，`waveSpacing=30`

启动：

```bash
scripts/start-ground-zero-server.sh
scripts/mindustry-mcp --check
```

`get_context` 会返回 `campaign/sector/won/gameOver/winWave`，host 可据此判断是否停止。
omp 实测到达 `wave=10`、核心存活、`winWave=10`，但 `won=false`；专用服随后自动切到
下一张地图，且没有客户端战役的 objectives/存档归属。因此：

- 能验证“omp 通过 MCP 在 Ground Zero 地图上持续观察/行动到终点波次”；
- **不能**声称完成了原版战役第一关的正式结算；
- 真正战役胜利需要客户端 host campaign，或在 probe mod 里补战役目标/结算支持。

## 验收

```bash
# 1) wrapper 的通用 MCP host 启动路径（mock，不需要游戏）
cd mcp-server && npm run host-smoke
# 期望：{"ok":true,"tools":32,"adapter":"mock","moveStatus":"done"}

# 2) 真实游戏（先启动 probe 服务端）
/ABS/PATH/mindustry-agent/scripts/start-game-server.sh
/ABS/PATH/mindustry-agent/scripts/mindustry-mcp --check
cd mcp-server && MINDUSTRY_AI_ADAPTER=probe npm run harness
# wrapper + 真实 probe 的通用 host 冒烟（32 tools, move done）
cd mcp-server && MINDUSTRY_AI_ADAPTER=probe npm run host-smoke
/ABS/PATH/mindustry-agent/scripts/stop-game-server.sh

# 3) 固定地图回归
/ABS/PATH/mindustry-agent/scripts/run-fixed-scenario.sh

# 4) Mod HTTP MCP 冒烟（32 tools）
node scripts/mcp-http-smoke.mjs
```

真实 host 上应能看到 **32** 个工具；调用 `get_context` 返回真实 `Fortress` 地图和
助手单位，而不是 mock 的 `20,20`。若看到 mock 数据，检查 host 的 command 是否指向了
`dist/src/index.js` 而没有设置 `MINDUSTRY_AI_ADAPTER=probe`，或检查代理的 session URL/
discovery 配置。

## 故障排查

- `discovery missing`：游戏服务端没启动、probe mod 没加载，或 `PROBE_DISCOVERY` 路径错误。
- `probe_not_running` / `probe_unavailable` / connection refused：先启动游戏再重试；
  raw-socket 模式下检查 `PROBE_PORT`/`PROBE_TOKEN`。
- `probe_incompatible`：probe 协议版本不是 1，mod 与 mcp-server 版本不匹配。
- HTTP 模式 `unauthorized`：`MINDUSTRY_SESSION_URL` 需要配 `MINDUSTRY_SESSION_TOKEN` 或
  未使用的 `MINDUSTRY_BOOTSTRAP_TOKEN`；bootstrap 是一次性的，重启用新 prompt/token。
- host 只显示部分工具：检查 `MCP_ALLOWED_TOOLS`/`MCP_DENIED_TOOLS` 是否为代理设置。
- 写动作被拒绝：检查 `PROBE_REQUIRE_WRITER=1` 时代理是否已 claim writer，
  以及 `MCP_WRITE_RATE_LIMIT`。
- 工具卡住/失败：用 `stop_action` 停止当前动作，或 `timeoutTicks`/`waitMs` 控制等待；
  `execution_unknown` 先 `get_action_status` 再决定是否用同一 `idempotencyKey` 重试。
- `game_paused`：规则允许时用 `set_game_paused({paused:false})`；`pause_disabled` 表示
  当前规则禁止暂停。
- stdout 出现构建日志：不要让 host 执行 `npm run build`；先手动构建，wrapper 只运行
  `node dist/src/index.js`。
