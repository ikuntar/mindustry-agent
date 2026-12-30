# API 数据契约（v2 实体、字段、错误与数据面）

状态：2026-12-30，Mindustry v160.8 / Mindustry Agent 0.7.2。
用途：给 harness 和 LLM 一个**字段级**参考；实际字段随版本可能增加，客户端按字段名读取，
不要把 JSON 顺序、数组长度或未列出字段当作稳定契约。工具/Schema/注解的唯一事实来源是
`probe-mod/src/ai/probe/OpRegistry.java`；错误分类来源是 `ErrorCatalog.java`。
本版 Clean Break，**不保留旧工具名别名**。

## 1. 通用约定

- **坐标、距离、半径、射程、溅射、hitSize**：公开 JSON 一律用 **tile**。
  1 tile = 8 内部像素，换算全部在服务端完成；单位/实体位置可带小数 tile。
  - 查询/动作接口：`get_tile`、`move_to` 精细位置、`build_plan`、`deconstruct`、`configure`、
    `mine`、`get_tiles`、`scan_entities`、`attack` 的目标坐标都是 tile。
  - `get_tiles` 的 `x/y/radius`、`coverage.next`、`cursor` 都是 tile。
  - `scan_entities` 的 `x/y/radius` 和单位/建筑 `x/y` 都是 tile，`tileX/tileY` 是整数原点 tile。
- **功率、流量、射速、产出**：统一 **每秒（`/s`）**。
  - `get_context.power[]` 的 `produced/needed/balance` 已乘 60，并提供
    `producedPerSecond/neededPerSecond/balancePerSecond` 同值别名。
  - `get_flow` 的吞吐是 items/s；`get_content` 用 `usePerSecond`、
    `powerProductionPerSecond`、`itemsPerSecond`、`liquidPerSecond` 等。
- **旋转方向**：逆时针整数 `0=east, 1=north, 2=west, 3=south`。
- **建筑连线坐标**：PowerNode、ItemBridge、MassDriver、LogicBlock 对外统一使用
  **绝对 tile `{x,y}`**；服务端完成 `Point2` 相对偏移或 `Point2.pack` 转换，回读均已解包。
- **时间**：`tick` 是模拟 tick；`time` 是游戏内毫秒（`tick/60*1000`）；`timeMs` 是 wall clock；
  `second/minute` 是游戏内秒/分；`wavetime` 是 tick，`waveSeconds = wavetime/60`。
- **队伍**：`team` 是数字 id，不是名字；需要可读名用 `teamName` 或团队表。
- **空字符串**：`""` 表示无该属性/无内容，不当作名字为空的实体。
- **迷雾**：`hidden=true` 表示当前不可见；`discovered=false` 表示连静态地形都未发现；
  不能从隐藏对象读取 block/team/items/config。
- **大结果**：地图/事件/建筑/单位全量走 `/data`；工具只返回摘要、引用、分页或游标。
- **响应**：成功直接返回业务 JSON（无 `{ok:true,data}` 包装）；失败返回统一错误对象
  （见第 8 节）；异步/同步动作见第 6 节。

## 2. 队伍枚举

| id | name | 说明 |
|---:|---|---|
| 0 | derelict | 中立/废弃 |
| 1 | sharded | Serpulo 玩家默认队伍 |
| 2 | crux | Serpulo 敌方 |
| 3 | malis | 战役/编辑器队伍 |
| 4 | green | 编辑器队伍 |
| 5 | blue | 编辑器队伍 |
| 6 | neoplastic | 特殊队伍 |
| 7+ | team#N | 游戏注册的占位队伍 |

不要硬编码“敌人一定是 2”；战役/PvP 可能改变默认队伍。

## 3. `get_context`

参数：`detail?: "summary"|"normal"|"full"`（默认 `summary`）、`radius?`、`since?`、
`includeEnemies?`、`maxUnits?`（1..64，默认 20）、`maxBytes?`（0..65536，0=不限）。

始终包含的顶层字段：

```text
version, detail, tick, timeMs, time, second, minute, server, client,
map, worldWidth, worldHeight,
wave, wavetime, waveSeconds, waveTimer, enemies,
team, teamName, paused, gameOver, sessionEnded, won, captured, campaign, sector, winWave,
mission, tutorial, power[], eventsSince, eventsPending, eventSummary{total,byType},
assistant{}, control{}, resources{}, resourceCapacity{}, resourcesFull[],
cores[], unitCount, unitCap, unitCountsByType{}, players[], enemyCores[],
enemyCount, bytes
```

`detail` 真正分级：

- `summary`（默认）：轻量摘要；额外有 `activeObjectives[]`、`nearestThreat`/`nearestThreatDistance`
  （当 `includeEnemies` 时）。不含 `units[]`/`threats[]`/`assistantBodies[]`/完整 `rules`。
- `normal`：增加 `objectives[]`、`rules{}`（不含 `researched` 与 `objectives`）、
  `assistantBodies[]`、`units[]`/`unitsTruncated`、`threats[]`/`threatsTruncated`；
  `cores[]` 带 `items{}`。
- `full`：增加 `contentCounts{blocks,units,items,liquids}`、`logic{...}`、完整
  `rules{...researched[]}`；`power[]` 每个网络附 `buildings[]`（最多 64）。

`maxBytes > 0` 时按顺序裁剪：`power[].buildings` → `rules.researched` → `units`（末尾）→
`threats`；仍超预算时 `bytesTruncated=true`。`bytes` 是序列化后大致字节数。

### 3.1 新增与强化的摘要字段

- `players[]`：`{name, team, dead, unitId, unitType, x, y}`（`Groups.player`；同队或可见实体）。
- `unitCap`：`Units.getCap(team)`；`unitCount`：当前单位数；
  `unitCountsByType{}`：`{单位名: 数量}`（只列 >0）。
- `enemyCores[]`：`{id, team, teamName, block, x, y, tileX, tileY, health, maxHealth}`，
  仅返回可见敌方核心。
- `power[]`（每个网络）：

```text
{ team, id, produced, needed, balance, stored, freeCapacity, capacity, satisfaction,
  buildingCount, buildings?[{id, block, team, x, y}] }
```

`produced/needed/balance` 单位是 **/s**（同时给出 `*PerSecond` 别名）；`stored` 是电池当前电量，
`freeCapacity` 是还能充入的电量，`capacity = stored + freeCapacity`；`satisfaction` 0..1，
读取失败为 -1。`buildings[]` 仅在 `detail:"full"` 时附带（最多 64 条/网络、最多 32 个网络）。

- `units[]`（`normal`/`full`）：`{id, type, team, x, y, health, maxHealth, dead, item, itemAmount, isAI}`；
  受 `radius`、`maxUnits`、迷雾限制。`threats[]`（`includeEnemies=true`）最多 16 个，带
  `nearestThreat`/`nearestThreatDistance`（tile）。
- `assistant`：`{id, type, team, x, y, health, maxHealth, dead, isAI, isPlayer, spawnedByCore,
  isHome, possessing, homeBodyId, item, itemAmount, boosting, payloads[], payloadUsed}`。
- `control`：`{mode:"unit"}` 或 `{mode:"building", buildingId, block, x, y, unitId?, unitType?, aimX?, aimY?}`。
- `assistantBodies[]`（非 summary）：`{id, type, team, x, y, health, dead, isHome, controller}`；
  只列 `ProbeController` 控制的助手身体。
- `cores[]`：`{id, block, x, y, health, maxHealth, itemCapacity, unitType, items{}}`
  （`summary` 不含 `items`）。
- `resources{}`/`resourceCapacity{}`/`resourcesFull[]`：队伍共享库存与容量；达到容量列入
  `resourcesFull`。
- `objectives[]`：`{index, type, text, details, completed, hidden, parents[], flagsAdded[],
  flagsRemoved[], progress?}`；`Timer` 的 `progressAvailable:false`、`current:-1`，用 `display`
  读倒计时文本。
- `rules{}`：

```text
{ modeName, fog, staticFog, mission, waveTimer, waveSending, waves, winWave,
  buildSpeedMultiplier, deconstructRefundMultiplier, buildCostMultiplier,
  infiniteResources, teamInfiniteResources, buildCostCharged, instantBuild,
  blockHealthMultiplier, unitBuildSpeedMultiplier,
  dropZoneRadius, enemyCoreBuildRadius, polygonCoreProtection,
  objectives[]?, objectiveFlags[], researched[]?,
  sector?: { id, name, preset, captureWave, wasCaptured } }
```

`dropZoneRadius`、`enemyCoreBuildRadius` 是 **tile**；`polygonCoreProtection=true` 时实际保护
可能是最近核心多边形，放置前用 `get_tile` 预检。`buildCostCharged=false` 表示沙盒/无限资源，
不能靠库存差判断建造是否扣费。campaign 占领优先看 `captured`/`sector.wasCaptured`。

## 4. Tile、实体与查询结构

### 4.1 `get_tiles`（取代旧区域查询）

参数：`x`, `y`, `radius`（1..24）, `format?: "tiles"|"dense"|"grid"`（默认 `tiles`）,
`maxTiles?`（1..512，默认 256；grid 默认 512）, `cursor?: {x,y}`。

`format:"tiles"` 返回：

```text
{ x, y, radius, tiles[], truncated, coverage:{x0,y0,x1,y1,next?:{x,y,unit:"tile"}} }
```

`tiles[]` 按 row-major 顺序，先按 `maxTiles` 截断再返回 `coverage.next`；把 `coverage.next`
作为 `cursor:{x,y}` 传回可继续扫描。每个 tile：

```text
{ x, y, discovered, hidden, floor, floorAttributes{}, overlay, liquid, drop,
  dropHardness, drillable?, block, team, solid, rotation?,
  items?:[{item,amount}], ammoTotal?,
  blockType?, targetBlock?, constructing?, deconstructing?, constructionProgress? }
```

- 未发现：`discovered:false, hidden:true, block:"hidden", team:-1`。
- 已发现但不可见：仅地形/矿字段，`block:"hidden", team:-1, solid:false`。
- `rotation` 为 0..3（逆时针）。
- `blockType`：`building`、`breakable_prop`、`replaceable_terrain`、`construction`、`terrain`。
- `items` 是 `[{item,amount}]`，不是对象；`ammoTotal` 是折算后的发数；
  `drop` 是地板矿 overlay 名，`""` 表示无矿；`drillable = block==air && drop!=""`。

`format:"dense"` 返回紧凑列式：

```text
{ format:"dense", x, y, radius,
  columns:["x","y","floorIdx","overlayIdx","blockIdx","team","rotation","dropIdx","flags"],
  flagsNote:"bit0=solid, bit1=passable, bit2=synthetic, bit3=breakable, bit4=construction, bit5=discovered",
  dicts:{floors[],overlays[],blocks[],drops[]},
  rows:[[tx,ty,floorIdx,overlayIdx,blockIdx,team,rotation,dropIdx,flags], ...],
  truncated, coverage:{x0,y0,x1,y1} }
```

`format:"grid"` 返回 2D ASCII（顶行为最高 y，内部半径上限 12 tile）：

```text
{ format:"grid", origin:{x,y}, width, height, legend{符号:说明},
  grid:["y=<y>: ...", ...], ores:[{item,hardness,tiles,drillableTiles,center{x,y}}],
  buildings:[{id,block,team,x,y,rotation,efficiency}], truncated }
```

图例包含 `.` 空气/可通行、`#` 固体/墙、`~` 液体、`?` 迷雾、`C`/`D`/`T`/`F`/`P` 核心/钻机/
炮塔/工厂/电力、`>`/`^`/`<`/`v` 传送带朝向、`B` 其他建筑、`*` 施工中。

### 4.2 `get_tile`

参数：`x`, `y`（整数 tile，必需）, `block?`, `rotation?`（可选放置预检）。

返回`tile` 详情，字段包括：

```text
{ x, y, discovered, hidden, floor, floorAttributes{}, overlay, liquid,
  drop, dropHardness, drillable, block, team, solid,
  blockBreakable, destructible, alwaysReplace, replaceable, synthetic,
  blockType, spawnZone:{known,radius,inside,distance,nearestSpawn?,note?},
  canPlace?, placeReason?, placeDetail?,
  health?, maxHealth?, rotation?, outputTile?, efficiency?, progress?, warmup?, enabled?,
  powerNetId?, items?, liquidItems?, ammoTotal?, config?, outputTile?,
  constructing?, deconstructing?, targetBlock?, previousBlock?, constructionProgress?,
  logic?:{code,links[],...}, factory?:{currentPlan,unit,progress,timeTicks,blockedReason},
  linkTile?:{x,y}|null, incomingTiles?:[{x,y}],
  entity{...}, building{...} }
```

- `spawnZone` 来自最近固定出生点；`inside=true` 表示位于敌人出生/空投区，波次开始会被清除。
  `known=false` 时不能据此判断安全。
- `block` 的放置预检失败时 `canPlace=false`；`placeReason` 可能是
  `enemy_core_build_radius`、`occupied`、`solid`、`liquid`、`out_of_range` 等；
  `placeDetail` 提供结构细节。
- `logic`（LogicBlock）：`{code:"明文处理器源码", links:[{x,y,name,valid}]}`，坐标绝对 tile。
- `factory`（UnitFactory）：`{currentPlan, unit, progress, timeTicks, blockedReason}`；
  `blockedReason` 如 `none`/`no_plan`/`missing_items`/`unit_cap_reached`/`exit_blocked`。
- `linkTile`/`incomingTiles`（ItemBridge/MassDriver）：已 unpack 的绝对 tile `{x,y}`；
  未连接为 `null`/空数组。
- `rotation`、`outputTile`：`rotation` 为 0..3；`outputTile` 是当前朝向下一格。
- `powerNetId` 可与 `get_context.power[].id` 对照。
- `liquidItems` 是 `[{liquid,amount,capacity}]`；`items` 是 `[{item,amount}]`。
- `entity` + `building` 为 LAccess 传感器对象（见 4.4）。

### 4.3 `scan_entities`（取代旧区域实体查询）

参数：`x`, `y`（必需，tile）, `radius?`（≤32，默认 20）, `includeUnits?`（默认 true）,
`includeBuildings?`（默认 true）, `includeEnemies?`（默认 false）,
`detail?: "summary"|"full"`, `maxUnits?`（1..64，默认 64）,
`maxBuildings?`（1..256，默认 64）, `cursor?: {x,y}`。

返回：

```text
{ x, y, requestedRadius, radius,
  truncated:{ radius, units, buildings, next?:{x,y,unit:"tile"} },
  units:[{id,type,team,x,y,health,maxHealth,dead,entity,unit?}],
  buildings:[{id,block,team,x,y,tileX,tileY,health,maxHealth,rotation,
              itemList?:[{item,amount}], ammoTotal?, blockType,
              targetBlock?, constructing?, deconstructing?, constructionProgress?,
              entity, building?}] }
```

- 半径为 tile 单位，超过 32 被截断且 `truncated.radius=true`。
- `includeEnemies=false` 只返回同队单位/建筑（并受迷雾可见性过滤）。
- 建筑按 tile row-major 扫描；`truncated.next` 是下一批起点，可作为 `cursor` 继续。
- 指定 `maxBuildings` 可到 256；`detail:"full"` 才附带完整 `unit`/`building` 传感器对象。

### 4.4 LAccess 传感器 `entity` / `unit` / `building`

`get_unit` 返回 `entity` + `unit`；`get_tile` 有建筑时返回 `entity` + `building`；
`scan_entities` 每个实体有 `entity`，`detail:"full"` 才附带 `unit`/`building`。

```text
entity: {
  kind:"unit"|"building", id, type, name, team, x, y, health, maxHealth, dead,
  rotation, size, rangeTiles, solid
}

unit: {
  health, maxHealth, x, y, velocityX, velocityY, shootX, shootY, shooting, boosting,
  mining, mineX, mineY, buildX, buildY, speed, ammo, ammoCapacity, armor, shield,
  flag, controlled, payloadCount, totalPayload, payloadCapacity, building?, breaking?,
  payloadType?, controller?, firstItem?, selectedBlock?, selectedRotation?
}

building: {
  id, block, name, team, x, y, tileX, tileY, size, health, maxHealth, rotation,
  solid, dead, rangeTiles, flag?, breaking?,
  lastDrillSpeedPerSecond?, dominantItem?, dominantItems?,
  beltSpeed?, itemsPerSecond?, queueLength?, queue?, blockedReason?,
  totalItems, firstItem?, items?, totalLiquids, liquidItems?, totalPower,
  itemCapacity, liquidCapacity, powerCapacity,
  powerNetIn, powerNetOut, powerNetStored, powerNetCapacity,
  ammo, ammoCapacity, currentAmmoType, memoryCapacity,
  heat, shield, armor, efficiency, progress, timescale, enabled,
  controlled, payloadCount, totalPayload, payloadCapacity, maxUnits,
  buildX, buildY, config?, construction?, targetBlock?, previousBlock?,
  constructing?, deconstructing?, constructionProgress?, payloadType?
}
```

`unit.x/y`、`mineX/Y`、`buildX/Y`、`shootX/Y`、`entity.x/y` 统一为 tile；`unit.shooting/
boosting/mining/solid/dead` 等是逻辑风格 0/1；不暴露 `@client*`、`@links`、`@ipt` 等未支持字段。
`get_unit` 另外返回 `id,type,team,x,y,health,maxHealth,dead,isAI,isPlayer,playerControllable,flying,
controller,item,itemAmount,statuses[],commandAI?`：

```text
commandAI: { command, targetPos:{x,y}|null, targetUnitId, targetBuildingId,
             queueLength, stances[] }
statuses: ["boss", ...]  // 当前生效 StatusEffect 名称
```

### 4.5 迷雾

`rules.fog=true` 时，`get_tile`/`get_tiles` 对未发现/不可见 tile 返回 `discovered:false`/
`hidden:true` 占位；`scan_entities`、`get_context.threats`、`get_unit`、`list_buildings`、
`find_resources` 过滤不可见实体；地图快照只写已发现地形并带 `fog`/`visibility`。
`get_context.rules.fog/staticFog` 可读，但实际对局以返回的 `hidden` 为准。

## 5. 读工具字段契约

### 5.1 `get_capabilities`

无参数。返回当前助手身体：

```text
{ unitId, type, abilities[], controlMode:"unit"|"building",
  health, maxHealth, speed, speedTilesPerSec, transferRangeTiles,
  flying, buildSpeed, buildRange, mineSpeed, mineTier, mineRange,
  itemCapacity, payloadCapacity, canBoost,
  weapons:[{name,range,reloadTicks,damage,dpsEstimate}],
  commands[], canBuild, canHeal, canMine, canAttack, canPossess }
```

`buildRange`/`mineRange`/`weapons[].range`/`transferRangeTiles` 都是 **tile**；
`transferRangeTiles` 约为 27.5 tile（220 世界单位）。`speedTilesPerSec` 是 tile/秒。

### 5.2 `get_content`

参数：`type?: "all"|"blocks"|"units"|"items"|"liquids"`（默认 all）、
`query?`（名称子串）、`role?`（blocks 过滤：drill/pump/turret/core/unit-factory/factory/
power/conveyor/distribution/liquid/storage/wall/logic/effect/block）、`unlockedOnly?`、
`offset?`（≥0）、`limit?`（0..2000；`0` 表示全量，最大 2000）。

响应顶层：

```text
{ blocks[]?, units[]?, items[]?, liquids[]?,
  counts:{blocks,units,items,liquids},
  returned:{blocks,units,items,liquids},
  truncated:{blocks,units,items,liquids},
  offset, nextOffset:{blocks,units,items,liquids} }
```

`counts` 是过滤后、截断前总数；`truncated` 表示 offset/limit 造成未返回；
`nextOffset` 为下一次 offset 或 -1。每个条目含 `name`、`id`、`meta`、`parameters`：

```text
meta: { localizedName, description, details, detailsLocked, databaseCategory,
        databaseTag, unlocked, unlockedNowHost, alwaysUnlocked, banned, hidden,
        hideDatabase, credit }
```

- `blocks[]` 额外：`size, health, armor, requirements[{item,amount}], researched, researchCost`。
- `units[]` 额外：`health, flying, playerControllable, researched, researchCost`（按 id 去重）。
- `items[]`（`parameters`）：`hardness, explosiveness, flammability, radioactivity, charge,
  cost, healthScaling, lowPriority`。
- `liquids[]`（`parameters`）：`gas, flammability, temperature, heatCapacity, viscosity,
  explosiveness, blockReactive, coolant, moveThroughBlocks, incinerable, boilPoint, hidden, effect`。

`blocks[].parameters` 稳定子集（缺字段表示该类型无此能力，不等于 0）：

```text
{ role, category, buildVisibility, buildCostMultiplier, breakable, alwaysReplace, solid,
  rotate, update,
  functional:{hasItems,hasLiquids,hasPower,consumesPower,outputsPower,requiresOre,
              requiresLiquidFloor,configurable},
  buildTimeTicks, itemCapacity, liquidCapacity, floating, fogRadius, placeableLiquid,
  requiresWater, unitCapModifier, absorbLasers, insulated,
  floor?: {name,itemDrop,dropHardness,liquidDrop,liquidMultiplier,wallOre,isLiquid,
           isDeep,drownTime,speedMultiplier,attributes},
  inputs?:[{item?,liquid?,amount,amountPerSecond?,optional,booster,kind?,
            minFlammability?,minRadioactivity?,minExplosiveness?,maxTemp?,
            maxFlammability?,allowLiquid?,allowGas?,validItems?}],
  outputs?:[{item,amount,chance?,weight?}],
  liquidOutputs?:[{liquid,amount,perSecond}],
  drillTier?, drillTimeTicks?, hardnessDrillMultiplier?, coverageTiles?,
  boostMultiplier?, runtimeSpeedMultiplier?, steadyStateMultiplier?, coreDatabaseBoost?,
  liquidBoostIntensity?, blockedItems?[],
  drillSpeeds?:[{floor,item,hardness,drillTier,drillTimeTicks,speedMultiplier,
                 secondsPerItem,itemsPerSecond,coverageTiles,boostMultiplier,
                 runtimeSpeedMultiplier,steadyStateMultiplier,coreDatabaseBoost,
                 liquidBoostIntensity,presentInWorld}],
  pumpAmountPerTick?, liquidPerSecond?, liquidSource?,
  power?:{usagePerTick,usePerSecond,capacity,buffered},
  powerProductionPerSecond?, powerNode?:{laserRangeTiles,maxNodes}?,
  turret?:{maxAmmo,ammoPerShot,reloadTicks,range,minRange,targetAir,targetGround,
           ammoTypes?:[{item?,liquid?,ammoMultiplier,ammoPerItem,reloadMultiplier,
                        rangeChange,damage,splashDamage,lifetime,speed,collidesAir,
                        collidesGround,bullet}]},
  rangeTiles?, reloadTicks?, beltSpeed?, itemsPerSecond?, speedTicks?, speed?,
  attribute?, baseEfficiency?, minEfficiency?,
  healPercent?, phaseBoost?, phaseRangeBoostTiles?, radiusTiles?, shieldHealth?,
  phaseRadiusBoostTiles?, phaseShieldBoost?, speedBoost?, speedBoostPhase?,
  heatRequirement?, heatOutput?, craftTimeTicks?, craftsPerSecond?,
  plans?:[{unit,timeTicks,timeSeconds,requirements,...}], upgrades?:[{from,to}],
  constructTimeTicks?, constructTimeSeconds?, unitType?, armor?, chanceDeflect? }
```

消耗 покрывает `ConsumeItems`、`ConsumeItemFlammable`、`ConsumeItemRadioactive`、
`ConsumeItemExplosive`、`ConsumeLiquids`、`ConsumeLiquid`、`ConsumeLiquidFlammable`、
`ConsumeCoolant`（含 `amountPerSecond`）。能量/激光/持续炮塔以 `ammoTypes[]` 的
`energy/power` 条目表示 `shootType`，并带 `inaccuracy`/`shots` 等武器信息。
`power.usePerSecond = usagePerTick * 60`；`powerProductionPerSecond = powerProduction * 60`；
钻头 `runtimeSpeedMultiplier` 反映普通 Drill 的 warmup 平方效应，BurstDrill 为线性倍率。

`units[].parameters`：

```text
{ weapons:[{name,reloadTicks,display,controllable,rotate,inaccuracy,shootCone,
            range,shotsPerSecond,dpsEstimate,damage,
            bullet:{type,damage,splashDamage,splashDamageRadius,speed,lifetimeTicks,
                    range,hitSize,pierce,pierceCap}}],
  abilities[], flying, playerControllable, health, armor, speed, buildSpeed,
  buildRange, canHeal, targetAir, targetGround, naval, hovering, canDrown,
  hitSize, fogRadius, mineSpeed, mineTier, mineRange, itemCapacity,
  payloadCapacity, canBoost }
```

武器/子弹的 `range`、`splashDamageRadius`、`bullet.hitSize`、`buildRange`、`mineRange`、
`hitSize` 都是 **tile**；`hitSize` 是 tile，不是像素。`weapons[].range` 是武器原始射程，
`entity.rangeTiles` 是 `UnitType.range`（游戏会减 4 world px = 0.5 tile 余量）。

### 5.3 `get_wave_info`（取代旧出生点查询）

参数：`fromWave?`（≥1，默认当前波）、`count?`（1..20，默认 5）、`includeRawGroups?`。

返回：

```text
{ currentWave, waveTimer, waveSeconds,
  spawns:[{x,y,team,teamName,overlay,discovered,visible,hidden}],
  count, returned, total, hidden,
  showSpawns, hideSpawns, fog, waveTeam, waveTeamName,
  dropZoneRadius, enemyCoreBuildRadius, polygonCoreProtection,
  upcomingWaves:[{ wave, totalUnits, hasAir, hasGround, hasGuardian,
    groups:[{unit,count,flying,targetAir,targetGround,health,shield,effect,guardian,
             spawnTile?:{x,y}}] }],
  unit:"tile", source:"WaveSpawner.getSpawns+Rules.spawns",
  coordinateNote, rawGroups?:[{unit,begin,end,spacing,unitAmount,unitScaling,max,
                               shields,shieldScaling,effect,spawn}] }
```

`x/y`、`dropZoneRadius`、`enemyCoreBuildRadius` 都是 tile。`spawns` 是固定地图出生点，
不是当前敌人位置；`upcomingWaves` 按波次展开 `SpawnGroup.canSpawn/getSpawned/getShield`，
`guardian` 对应 `StatusEffects.boss`。迷雾下只暴露可见/规则允许显示的出生点与 `spawnTile`；
`hidden` 是省略点数。

### 5.4 `find_resources`

参数：`item?`, `liquid?`, `attribute?`（如 heat/water/oil/spores/steam）,
`x?`, `y?`（参考 tile；默认助手位置/核心）, `maxClusters?`（1..128，默认 16）,
`includeWallOre?`（默认 false）。

返回：

```text
{ reference:{x,y},
  presentOres[], presentLiquids[], presentAttributes[],
  totalClusters,
  clusters:[{ kind:"ore"|"wall_ore"|"liquid"|"attribute", resource,
              center:{x,y}, sampleTile:{x,y},
              bounds:{x0,y0,x1,y1}, totalTiles, drillableTiles, distance,
              dropHardness?, attributeAvg? }] }
```

基于 `Vars.indexer` + 已发现 tile，全图按 8×8 tile 桶聚类并按到参考点距离排序；
`drillableTiles` 仅统计可见且无建筑阻挡的格。省略全部过滤条件为概览（每种资源最多 3 簇）。

### 5.5 `list_buildings`

参数：`team?: "ally"|"enemy"|"all"`（默认 ally）、`block?`（子串）、`role?`、
`filter?: "all"|"damaged"|"low_ammo"|"stalled"|"constructing"`（默认 all）、
`x?`, `y?`（距离排序参考点，tile）、`offset?`、`limit?`（1..500，默认 100）。

返回：

```text
{ buildings:[{id,block,role,team,x,y,tileX,tileY,rotation,health,maxHealth,
              efficiency,enabled, ammoTotal?, maxAmmo?, targetBlock?,
              constructionProgress?, factory?}],
  count, total, offset, nextOffset, truncated, byBlock{blockName:count} }
```

`x/y` 是建筑中心（可小数 tile），`tileX/tileY` 是原点 tile；`rotation` 为 0..3。
`filter` 语义：damaged 血量低于最大；low_ammo 炮塔总弹药 ≤25% maxAmmo；
stalled 非墙/核心/存储/逻辑且 `update`、效率 <0.05；constructing 是 `ConstructBlock`。
受迷雾可见性过滤；`byBlock` 是过滤后完整结果的汇总（不受分页影响）。

### 5.6 `get_tech_tree`

参数：`content?`（省略返回根）、`flat?`、`offset?`、`limit?`（1..500，默认 128）。
返回 `{nodes[],count,returned,total,offset,nextOffset,truncated}`；
node：

```text
{ content, name, depth, planet, sector, parent, children[], requirements[],
  objectives[], requiresUnlock, researched, unlocked, blockedReason? }
```

`flat=true` 用 `TechTree.all`；`researched` 与 `unlocked` 不是同一状态；`blockedReason`
只在真被阻塞时出现。只接受有 TechNode 的方块/单位；物品没有 tech node（返回
`not_in_tech_tree`/`not_found`）。

### 5.7 `get_config_schema`

参数：`block`（必需）。返回：

```text
{ block, configurable, configReadable, fields[], plans[], note }
```

动态覆盖：

- Sorter/Unloader/ItemSource：`value` 类型 `item`，`values[]` 全部物品名，
  `writeShape:'{"item":"<name>"} or a plain item name, or null to clear'`。
- LiquidSource：`value` 类型 `liquid`，`writeShape:'{"liquid":"<name>"} or null to clear'`。
- SwitchBlock：`enabled` boolean；MessageBlock：`text` string。
- LogicBlock：`code` string + `links` object `{add?:[{x,y}], remove?:[{x,y}], set?:[{x,y}]}`
  （绝对 tile）；`note` 给出 range tile 并指向 `get_tile.logic`。
- PowerNode：`value` 类型 `point`，绝对 tile `{x,y}` 切换 link 或 `[{x,y},...]` 替换全部。
- ItemBridge/MassDriver：`value` 类型 `point`，绝对目标 tile `{x,y}`，`null` 解链。
- UnitFactory：`value` 类型 `integer`，`values` 是 `plans[]`，`value` 是 `plans[].index`；
  `plans[]` 项为 `{index,unit,requirements,time,available}`。
- Reconstructor：`plans[]` 为 `{base,upgrade,available}`；不是可选择生产方案。
- UnitAssembler：`plans[]` 为 `{unit,requirements,payloadRequirements,liquids,time}`。
- 其他 configurable：fallback `value` type `unknown`。

### 5.8 `get_flow`

参数：`target` 为 `"team"`/`"core"` 或对象 `{x,y}`/`{buildingId}`；
`window?`（1..60 秒，默认 5）。

team/core：

```text
{ target, windowSeconds, samples, partial, observedSeconds,
  source:"team-item-delta", reliable,
  items:{copper:{in,out,net},...}, saturated[] }
```

建筑：

```text
{ target:{x,y,buildingId}, block, windowSeconds, samples, partial, observedSeconds,
  trackingSinceTick, source, items:{...},
  acceptedInPerSecond, acceptedOutPerSecond, netPerSecond,
  capacityFull, saturated[],
  conveyor?:{insertedPerSecond,deliveredPerSecond,queueLength,blockedReason},
  drill?:{producedPerSecond},
  bridge?:{link,incoming,transportTime,transportCounter,warmup,
           bufferCapacity?,speed?,displayedSpeed?} }
```

所有流量单位 **items/s**；首次查询建筑从注册时开始采样，未满窗口 `partial=true`。
满仓时 `acceptedInPerSecond=0` 合法，不代表上游停产；测叠桥应测终点。

### 5.9 `get_events`

参数：`since?`（≥0）、`limit?`（1..200，默认 50）、`summary?`、`types?: string[]`、
`waitMs?`（0..10000，可选长轮询）。

- `summary=false`：`{events[], next, dropped, hasMore}`；
- `summary=true`：`{summary:{total,byType{},}, next, dropped, ref, hasMore, bytes}`；
- 长轮询（`waitMs>0`）：额外 `timedOut`、`worldReloaded` 等；`timedOut=true` 不是失败。
事件信封：`{id, type, tick, timeMs, data{}}`。事件类型与 data：

| type | data |
|---|---|
| `unit_create` | `unitId,type,team,x,y` |
| `unit_destroy` | `unitId,type,team,x,y` |
| `unit_damage` | `unitId,health,x,y` |
| `block_destroy` | `x,y,block,team` |
| `block_build_end` | `x,y,block,team,breaking` |
| `build_damage` | `buildingId,x,y,health` |
| `game_pause` / `game_resume` | `paused,tick,source?` |
| `wave_start` | `wave,enemies,winWave,tick` |
| `wave_end` | `wave,next,tick` |
| `test` | 调试发送的任意对象 |

事件日志有 FIFO 上限（512），`unit_damage`/`build_damage` 另有 192 条上限；使用
`since`/`types`/`next` 分页，不要假设一次全量。`wave_start.data.enemies` 是事件时刻
`waveTeam` 的敌军单位数。

### 5.10 `get_map_summary`

参数：`format?: "raw-v3"|"raw-v2"|"raw-v1"`（默认 raw-v3），`refresh?`。
返回 manifest 对象（不返回 tile 矩阵），主要包括：

```text
{ ref:"obs://map/rev/<rev>", revision, kind:"map", format:"raw-v3", fog, visibility,
  schema:{ width, height, layers[], dtype:"int16-le", coord:"tile",
           rotation:"-1=none/hidden; 0=east, 1=north, 2=west, 3=south",
           flags, construction_target_id,
           blocks:{blockName:blockId}, floorIds{}, overlayIds{},
           floorMeta:{floorId:{...}}, blockMeta:{blockId:{...}}, chunkSize:32 },
  bytes, endpoints:{manifest,map,buildings,units,content,events},
  access:{mode:"http-readonly", baseUrl, readOnly:true, expires},
  presentOres[], exploredRatio }
```

- `manifest.schema.blocks` 是 `{blockName: blockId}` 映射，和 `items`/`dropIds` 一样用于解码
  `block_id`；不要用数组下标推断 block id。`/content?type=blocks` 的每项有同一个 `id`。
- `manifest.schema.floorMeta` 键为 floor id 字符串：
  `{name,itemDrop,dropHardness,liquidDrop,liquidMultiplier,wallOre,isLiquid,isDeep,
  drownTime,speedMultiplier,attributes}`。
- `manifest.schema.blockMeta` 键为 block id 字符串：
  `{name,size,solid,role,category,breakable,floating}`。
- `presentOres` 来自 `Vars.indexer`；`exploredRatio` 是已发现 tile 比例（flags bit5）。
- `refresh=true` 会触发快照重采样（最小节流 10 tick）。

### 5.11 `get_action_status`

参数：`opId?`、`waitMs?`（0..10000）、`limit?`（1..128，默认 50）。

- 有 `opId`：返回该 op 的结果对象（可轮询至完成）：
  `{opId, kind, async:true, status, progress, data?, paused}`；
  状态 `queued | running | done | failed | cancelled`。
- 省略 `opId`：返回 `{actions:[{...op, createdTick}], count}`（最近动作审计日志）。
- `opId` 不存在/已过期返回 `op_not_found`。

## 6. 动作响应契约与 32 工具行为

### 6.1 异步与同步

| 类别 | 工具 | 返回 |
|---|---|---|
| 读（16） | 见 5 节与 `SESSION-API.md` | 业务 JSON 直接返回 |
| 异步长动作（7） | `move_to`, `attack`, `follow`, `mine`, `build_plan`, `deconstruct`, `repair` | `{async:true, opId, kind, status, progress, data?, paused?}`；可选 `waitMs: 0..5000`；仍应轮询 `get_action_status` 至 `done|failed` |
| 同步即时动作（9） | `stop_action`, `build_queue`, `transfer_items`, `configure`, `research`, `command_units`, `unit_ability`, `control`, `set_game_paused` | `{async:false, ...业务字段}` 立即完成 |

写工具接受可选 `idempotencyKey`（1..128 字符）；键按 session + 工具隔离，重复相同参数返回
第一次结果，参数指纹不同返回 `idempotency_conflict`，并发中返回 `in_flight`。
读工具不接收/不缓存 `idempotencyKey`。

### 6.2 异步动作

- `move_to`：`{x, y, arriveRadius?=1, timeoutTicks?≤1200}`；tile 坐标；到达半径 tile；
  目标在地面单位不可通行格返回 `unreachable`，越界 `out_of_bounds`。
- `attack`：`{target:{unitId?|buildingId?|x,y}, durationTicks?=180, timeoutTicks?}`；
  对位置/建筑/单位攻击；位置攻击进入射程后持续开火 `durationTicks`（默认 180），
  不再“进射程即停火”；禁止攻击同队目标（`wrong_team`）。
- `follow`：`{unitId, distance?=6, timeoutTicks?}`；`distance` 是 tile。
- `mine`：`{x, y, untilAmount?=1, untilFull?, until?:{item,amount}, timeoutTicks?}`；
  必须可采且在 `mineRange`；`until.item` 与 tile `drop` 不符返回 `bad_request`；
  超出范围返回 `out_of_range`（带 `detail.distanceTiles/maxRangeTiles`）。
- `build_plan`：`{placements?:[{block,x,y,rotation?,length?,config?}], deconstruct?:[{x,y}],
  allowPartial?, timeoutTicks?}`。
  - 先执行 `deconstruct[]`，再按顺序执行 `placements[]`；不是原子事务，
    `allowPartial=false` 只表示遇到首个失败就停止，失败前的成功已生效。
  - `placements` / `deconstruct` 各上限 256；`placements` 必填 `block/x/y`；`rotation`
    逆时针 0..3；`length` 用于 bridge（tile）；`config` 为初始配置。
  - 返回 `{async:true, status:"queued"|"failed", data:{results[]}, paused, allowPartial,
    opId?, planOpId?}`。有成功子项时 `opId` 是 plan 级 op，轮询它得到全部 placement 最终
    `data.results[]`；失败且无成功子项可能没有 `opId`。
  - 每项成功：`{ok:true, x, y, block, data:{...}, warnings?[]}`；失败：
    `{ok:false, x, y, block, error:{code,message,...}}`。
    建造成功项 `data.costCharged` 表示实际是否扣库存；目标格已有同种方块
    `alreadyPresent:true` 是幂等成功；传送带 warnings 可能有
    `output_blocked`/`output_faces_air`/`output_faces_back`/`output_out_of_bounds`。
- `deconstruct`：`{targets?:[{x,y}], area?:{x,y,w,h}, allowPartial?, skipMissing?, timeoutTicks?}`；
  `area` 最大 64×64/4096 格；只拆 `Build.validBreak` 允许的建筑/道具，逐格不可拆项进
  `data.skipped[]`，多格建筑归并到 origin；`data` 含 `targets[]`、`skipped[]`、`requested`、
  `areaSelection`；`data.targets[]` 的 `status` 只有 `done|pending`。
- `repair`：`{buildingId?|x,y, timeoutTicks?}`；同队受损建筑；仅 `UnitType.canHeal`
  身体可用，否则 `cannot_repair`；超出 repair 范围 `out_of_range`。

### 6.3 同步动作

- `stop_action`：`{opId?}`；传 `opId` 取消单条运行/排队动作，省略停止全部移动/武器/采矿/队列；
  返回 `{cancelled, opId?}` / `{stopped:true, cancelled}`。`destructiveHint:true`,
  `idempotentHint:true`。
- `build_queue`：`{action:"get"|"pause"|"resume"|"clear", mode?:"all"|"build"|"deconstruct"}`。
  - `get` 返回 `{paused, build[], deconstruct[], constructionSites[]}`；条目字段含
    `x,y,mode,block,state,progress,constructionSite,blockedReason?,missing?,targetBlock?,
    constructing?,deconstructing?`。
  - `pause`/`resume` 只暂停/恢复建造队列，不影响游戏暂停；返回队列对象并带 `paused`。
  - `clear` 返回 `{cleared[], clearedCount, abandonedConstructions[], keptCount,
    removePartial:false, paused}`；不删除已开始的 `ConstructBlock`、不退款；
    需要删除半成品必须显式 `deconstruct`；传入 `removePartial` 返回 `bad_request`。
- `transfer_items`：`{direction:"withdraw"|"deposit", target:{buildingId?|x,y}, item, amount≥1}`。
  - 同队建筑且在 `transferRangeTiles` 内；助手一次只携带一种 stack；
    `withdraw` 时手上有其他物品返回 `hand_busy`，无空间返回 `hand_full`；
    `deposit` 时未携带该物品返回 `item_not_carried`，建筑拒绝返回 `receiver_rejects`。
  - 成功返回 `{item, amount}`，`amount` 是实际转移数量（deposit 可能部分接收）。
- `configure`：`{x, y, value?, links?}`。
  - 同队、`block.configurable`；`value` 写入形状见 9.1；回读匹配才成功，否则
    `configure_rejected`；逻辑/桥/质量驱动器返回回读的 `config`/`logic`/`linkTile`。
  - PowerNode 的 `value` 为绝对 tile `{x,y}` 切换 link 或 `[{x,y},...]` 替换全部；
    ItemBridge/MassDriver 的 `value` 为绝对 tile `{x,y}` 或 `null` 解链；
    LogicBuild 支持 `value` 明文源码（字符串或 `{code}`）与
    `links:{add:[{x,y}], remove:[{x,y}], set:[{x,y}]}`（全部绝对 tile）；`set` 优先替换。
  - 返回 `{block, x, y, config, logic?, linkTile?}`。
- `research`：`{content}`（方块或单位名）；消耗核心资源逐节点解锁，无队列；返回
  `{content, researched, spent[], parentsUnlocked}`；错误含 `not_researchable`、
  `already_unlocked`、`parent_locked`、`objectives_incomplete`、`objectives_unknown`、
  `no_research_cost`、`insufficient_resources`。
- `command_units`：`{unitIds[], command?, target?, queue?, stance?}`；`command` 与 `stance`
  至少给一个。`command` 枚举：`move|attack|repair|rebuild|assist|mine|enterPayload|loadUnits|
  loadBlocks|unloadPayload|loopPayload`；`stance` 枚举：`stop|holdFire|pursueTarget|patrol|ram|
  boost|holdPosition|mineAuto`。目标单位必须同队、`CommandAI`、命令被 `allowCommand` 允许；
  先整体校验再应用。返回 `{commanded[], units[], command?, stance?}`。
- `unit_ability`：`{action:"boost"|"pickup_payload"|"drop_payload", enabled?, target?}`。
  - `boost` 需 `canBoost`；返回 `{enabled, canBoost}`。
  - `pickup_payload` 需 `Payloadc`，同队 payload 建筑/单位且在范围；返回
    `{kind, payloads[], payloadUsed}`；失败 `cannot_pickup`/`out_of_range`/`pickup_failed`。
  - `drop_payload` 需带 payload；返回 `{payloads[], payloadUsed}`；无 payload `no_payload`。
- `control`：`{action:"possess"|"release"|"respawn"|"control_building"|"release_building"}`。
  - `possess {unitId}`：同队 AI 可附身单位（需 `possessionAllowed`、非玩家/非自己）；
    返回 `{unitId,type,homeBodyRemoved}`。
  - `release {}`：仅在附身时；返回借体归还算力并生成新 home body：
    `{releasedUnitId, homeUnitId, homeType}`。
  - `respawn {coreId?}`：助手死亡/附身时从核心重生；返回 `{unitId,type,health,coreId}`；
    活着且未附身时 `assistant_alive`。
  - `control_building {buildingId?|x,y}`：同队 `ControlBlock` 且 `canControl()`；返回
    `{mode:"building", buildingId, block, x, y, unitId, unitType}`。
  - `release_building {}`：释放建筑控制；返回 `{releasedBuildingId, block}`。
- `set_game_paused`：`{paused:boolean}`；返回 `{paused, changed}`；受 `Rules.pauseDisabled`
  约束（`pause_disabled`）；`paused=false` 可在暂停状态执行，其他写动作在暂停时返回
  `game_paused`。

## 7. 旧工具名到新工具名（Clean Break）

`get_spawns`→`get_wave_info`、`get_map_manifest`→`get_map_summary`、
`get_area`→`get_tiles`、`query_area`→`scan_entities`、
`get_action_result`+`get_action_log`→`get_action_status`、
`cancel`+`stop`→`stop_action`、
`get_queue`+`pause_queue`+`resume_queue`+`clear_queue`→`build_queue`、
`withdraw`+`deposit`→`transfer_items`、`set_stance`→`command_units`、
`boost`+`pickup_payload`+`drop_payload`→`unit_ability`、
`possess`+`release`+`respawn`+`control_building`+`release_building`→`control`、
`pause`+`resume`→`set_game_paused`、`list_unit_types` 移除（用 `get_content({type:"units"})`）。
不保留旧名别名；旧名称不会出现在 `/tools`、`/mcp` 或 `/actions` 白名单。

## 8. 错误码与门控

统一错误结构：`{code, message, category, retryable, detail?, hint?, placeReason?, placeDetail?}`。
`ErrorCatalog` 分类：

- `transport`：`not_executed`, `execution_unknown`, `op_capacity`, `rate_limited`,
  `in_flight`, `timeout`, `map_not_ready`, `no_world`, `not_ready`, `probe_unavailable`,
  `probe_closed`；除 `execution_unknown` 外 `retryable:true`。
- `input`：`bad_request`, `not_found`, `unit_not_found`, `building_not_found`,
  `core_not_found`, `target_not_found`, `op_not_found`, `out_of_bounds`, `out_of_range`,
  `bad_target`, `bad_block`, `unreachable`, `invalid_placement`, `invalid_deconstruct`,
  `occupied`, `configure_rejected`, `configure_failed`, `not_configurable`, `not_mineable`,
  `not_researchable`, `not_in_tech_tree`, `unsupported_target`, `item_not_found`,
  `item_not_carried`, `receiver_rejects`, `hand_busy`, `hand_full`, `no_payload`,
  `pickup_failed`, `drop_failed`；`retryable:false`。
- `rule`：`unauthorized`, `session_expired`, `forbidden`, `debug_disabled`, `writes_disabled`,
  `writer_required`, `writer_held`, `wrong_team`, `block_locked`, `already_unlocked`,
  `parent_locked`, `objectives_incomplete`, `objectives_unknown`, `no_research_cost`,
  `possession_disabled`, `not_possessable`, `not_commandable`, `not_controllable`,
  `pause_disabled`, `core_cannot_spawn`, `cannot_build`, `cannot_repair`, `cannot_attack`,
  `cannot_boost`, `cannot_pickup`, `not_payload_capable`, `already_possessing`,
  `not_possessing`, `already_controlling_building`, `not_controlling_building`,
  `already_full`, `assistant_alive`；`retryable:false`。
- `resource`：`insufficient_resources`；`retryable:false`。
- `world`：`game_paused`（`retryable:true`），`game_over`, `no_game`, `no_assistant`, `no_core`,
  `assistant_gone`, `target_gone`, `build_dropped`, `deconstruct_dropped`,
  `core_not_created`（`retryable:false`）。
- `internal`：未预期错误，`retryable:false`。

HTTP 状态码：400/401/403/404/409/429/503/504；401 返回
`{code:"session_expired"|"unauthorized", message, bootstrapRequired}`；403 是 session
白名单拒绝；413 请求过大；429 `rate_limited`；503 `no_world`/`op_capacity`/`not_executed`；
504 `execution_unknown`。

写动作门控：暂停时除 `set_game_paused {paused:false}`、`build_queue {action:"get"}` 和只读工具外
返回 `game_paused`；游戏结束返回 `game_over`；`Rules.pauseDisabled` 时暂停/恢复返回
`pause_disabled`。

## 9. Config/枚举速查

### 9.1 `get_tile.config` 与 `configure.value`

读回形状：

| 游戏类型 | JSON |
|---|---|
| Item / UnlockableContent | 内容名字符串 |
| Point2 | `{x,y}`（绝对 tile） |
| Point2[]（电力节点连线） | `[{x,y}, ...]` |
| byte[]（处理器代码） | 小写 hex 字符串 |
| Number / Boolean / String | 原类型 |
| Object[] | 递归数组 |
| 未知类型 | `{type:"完整类名", value:"摘要"}` |

写入形状：

```text
item     -> {"item":"copper"}   （sorter 也接受裸字符串 "copper"）
liquid   -> {"liquid":"water"}
block    -> {"block":"conveyor"}
unit     -> {"unit":"dagger"}
point    -> {"x":12,"y":34}     （绝对 tile；PowerNode/ItemBridge/MassDriver 同理）
boolean/number/string/null -> 原类型
```

逻辑处理器：`value` 可传明文源码字符串或 `{"code":"..."}`，并可配合
`links:{"add":[...],"remove":[...],"set":[...]}`（绝对 tile）。读回 `get_tile.config`
是名字字符串，不能不经包装直接回写；未知 item/liquid/block/unit 返回 `not_found`。
`configure` 对 PowerNode 的 `value` 也支持 `[{x,y},...]` 替换全部 links。

### 9.2 枚举

- rotation：`0 east / 1 north / 2 west / 3 south`
- detail：`summary | normal | full`
- content type：`all | blocks | units | items | liquids`
- content role：`drill | pump | turret | core | unit-factory | factory | power | conveyor |
  distribution | liquid | storage | wall | logic | effect | block`
- get_tiles format：`tiles | dense | grid`
- list_buildings team：`ally | enemy | all`；filter：`all | damaged | low_ammo | stalled | constructing`
- control.mode：`unit | building`
- payload.type：`unit | block | payload`
- action.status：`queued | running | done | failed | cancelled`
- build_queue action：`get | pause | resume | clear`；mode：`all | build | deconstruct`
- transfer_items direction：`withdraw | deposit`
- unit_ability action：`boost | pickup_payload | drop_payload`
- control action：`possess | release | respawn | control_building | release_building`
- stance：`stop | holdFire | pursueTarget | patrol | ram | boost | holdPosition | mineAuto`
- command：`move | stop | attack | repair | rebuild | assist | mine | enterPayload | loadUnits |
  loadBlocks | unloadPayload | loopPayload`

## 10. `/data` 一级数据面契约

`/data` 只接受 `dataToken`（`Authorization: Bearer`），独立于控制面 session token；
支持 `HEAD`、`ETag`/`If-None-Match` 304；地图支持 `Range` 206/`Content-Range`；
限流 429、过期 410 `ref_expired`。

```text
GET /data/manifest/latest | /data/manifest/{revision}?format=raw-v3
GET /data/map/latest | /data/map/{revision}?format=raw-v3
GET /data/map/{revision}/chunk/{cx}/{cy}?format=raw-v3
GET /data/events/latest | /data/events/{revision}
GET /data/events/{revision}/page/{cursor}?limit=
GET /data/buildings/latest      application/x-ndjson
GET /data/units/latest          application/x-ndjson
GET /data/content               application/json
```

- `?refresh=1`（或 `refresh=true`）在 `manifest`/`map` 触发重采样，最小节流 10 tick。
- `format` 支持 `raw-v3`（主格式）、`raw-v2`、`raw-v1`；`get_map_summary` 默认 raw-v3，
  `/data/...` 未给 `format` 时仍默认 raw-v1，脚本应显式传 `?format=raw-v3`。

### 10.1 `raw-v3` 编码

完整地图 magic `MND3`；chunk magic `MNC3`；chunk 大小 32×32 tile。
头：

```text
全图：4B magic "MND3" + int32-le width + int32-le height + int32-le layerCount(7) = 16B
chunk：4B magic "MNC3" + int32-le cx + int32-le cy + int32-le width + int32-le height
       + int32-le layerCount(7) = 24B
```

随后每图 7 个 `int16-le` 图层，行优先、按图层连续排列：

| 顺序 | 层 | 含义 |
|---:|---|---|
| 1 | `floor_id` | Floor block id |
| 2 | `overlay_id` | 地表 overlay/矿物 id |
| 3 | `block_id` | 当前 block id |
| 4 | `team` | 队伍 id |
| 5 | `rotation` | `-1`=无建筑/隐藏；`0..3`=逆时针朝向 |
| 6 | `flags` | bit0 solid、bit1 passable、bit2 synthetic、bit3 breakable、bit4 construction、bit5 discovered |
| 7 | `construction_target_id` | 施工 tile 目标 block id，0=无 |

隐藏/未发现 tile 的层为 0 且 `rotation=-1`；`block_id` 为 `build1`/`build2` 时看
`construction_target_id`。`raw-v2`（`MND2`/`MNC2`）为 6 层（无 `rotation`）；
`raw-v1`（`MND1`）为 4 层（`block_id, team, drop_id, solid`），`drop_id` 编码
`0=无矿, item.id+1`。

`raw-v3` manifest 的 `schema.floorIds/overlayIds/blocks` 用作 id→name 字典；
`floorMeta`/`blockMeta` 以 id 字符串为键，供脚本无需再查 `/content` 即可解码地形与方块属性。
`bytes` 为 `16 + width*height*14`。

### 10.2 NDJSON 与内容端点

- `/data/buildings/latest`：每行一个可见建筑的 `building` 对象（同 4.4），另含
  `powerNetId`、`logic:{code,links}`（LogicBlock）、`factory:{...}`（UnitFactory）。
- `/data/units/latest`：每行一个可见单位：

```text
{ id, type, team, x, y, health, maxHealth, dead, isAI, isPlayer, flying,
  item, itemAmount, controller, unit:{LAccess...}, statuses[],
  payloads[], commandAI?:{command,targetPos,targetUnitId,targetBuildingId,
                          queueLength,stances} }
```

- `/data/content`：等同 `get_content({type:"all",limit:0})` 的 JSON（`blocks/units/items/liquids`，
  带 counts/returned/truncated/offset/nextOffset），响应 `ETag` 为内容哈希/世界版本标识。
- `mindustry_data` Python 客户端：`open_dataset(ref, format=None, refresh=False)` 默认
  `raw-v3`，支持 `MND1/MND2/MND3` 解码；`open_buildings()`/`open_units()` 解析 NDJSON；
  `open_content()` 解析 JSON。环境变量 `MINDUSTRY_DATA_DISCOVERY`、`MINDUSTRY_DATA_BASE`、
  `MINDUSTRY_DATA_TOKEN` 可覆盖 discovery 文件。
