import fs from "node:fs";

import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StdioClientTransport } from "@modelcontextprotocol/sdk/client/stdio.js";

const probeMode = (process.env.MINDUSTRY_AI_ADAPTER ?? "mock").toLowerCase() === "probe";
const seed = process.env.PROBE_SEED ? JSON.parse(fs.readFileSync(process.env.PROBE_SEED, "utf8")) : undefined;
const childEnv = Object.fromEntries(
  Object.entries(process.env).filter((entry): entry is [string, string] => entry[1] !== undefined),
);

const transport = new StdioClientTransport({
  command: process.execPath,
  args: ["dist/src/index.js"],
  cwd: process.cwd(),
  env: childEnv,
  stderr: "inherit",
});

const client = new Client({ name: "mindustry-agent-smoke", version: "0.2.0" });

function parse(result: unknown): { data: any; isError: boolean } {
  const r = result as { content?: { type: string; text?: string }[]; isError?: boolean };
  const content = r.content ?? [];
  const text = content.find((item) => item.type === "text")?.text;
  if (!text) throw new Error("Tool result has no text content");
  try {
    return { data: JSON.parse(text), isError: Boolean(r.isError) };
  } catch {
    return {
      data: { code: "tool_error", message: text, category: "internal", retryable: false },
      isError: true,
    };
  }
}

function resultErrorCode(result: { data: any; isError: boolean }): string | undefined {
  if (result.isError) return result.data?.code ?? "error";
  const rows = result.data?.data?.results;
  if (result.data?.status === "failed" || (Array.isArray(rows) && rows.some((row: any) => row?.ok === false || row?.error))) {
    const failedRow = Array.isArray(rows)
      ? rows.find((row: any) => row?.ok === false || row?.error)
      : undefined;
    return failedRow?.error?.code ?? result.data?.code ?? "failed";
  }
  return undefined;
}

function extractBuilt(result: { data: any; isError: boolean }): { x: number; y: number } | undefined {
  if (result.isError) return undefined;
  const response = result.data;
  const rows = response?.data?.results;
  if (Array.isArray(rows)) {
    const row =
      rows.find((entry: any) => entry?.ok !== false && typeof entry?.x === "number" && typeof entry?.y === "number") ??
      rows.find((entry: any) => typeof entry?.x === "number" && typeof entry?.y === "number");
    if (row) return { x: Number(row.x), y: Number(row.y) };
  }
  if (typeof response?.data?.x === "number" && typeof response?.data?.y === "number") {
    return { x: Number(response.data.x), y: Number(response.data.y) };
  }
  return undefined;
}

async function main(): Promise<void> {
  await client.connect(transport);

  const listed = await client.listTools();
  console.log(`tools: ${listed.tools.length}`);
  console.log(listed.tools.map((tool) => tool.name).join(", "));

  const context = parse(
    await client.callTool({ name: "get_context", arguments: { detail: probeMode ? "full" : "summary" } }),
  );
  console.log("context:", JSON.stringify(context.data, null, 2));

  const mapSummary = parse(await client.callTool({ name: "get_map_summary", arguments: {} }));
  console.log("map summary:", mapSummary.data);

  const earlyEventSummary = parse(
    await client.callTool({
      name: "get_events",
      arguments: { since: 0, summary: true, types: ["unit_destroy", "build_damage"] },
    }),
  );
  console.log("event summary:", earlyEventSummary.data);

  const core = context.data.cores?.[0];
  const moveTarget = probeMode && core
    ? { x: core.x + 24, y: core.y }
    : { x: 25, y: 20 };
  const moved = parse(await client.callTool({ name: "move_to", arguments: moveTarget }));
  console.log("move queued:", moved.data);
  const moveResult = parse(
    await client.callTool({ name: "get_action_status", arguments: { opId: moved.data?.opId, waitMs: 1500 } }),
  );
  console.log("move result:", moveResult.data);

  let planned: { data: any; isError: boolean };
  if (probeMode && core) {
    planned = { data: undefined, isError: true };
    const baseX = Math.floor(core.x);
    const baseY = Math.floor(core.y);
    const offsets = [[4, 0], [-4, 0], [0, 4], [0, -4], [5, 0], [-5, 0], [0, 5], [0, -5], [4, 4], [-4, 4], [4, -4], [-4, -4]];
    for (const [dx, dy] of offsets) {
      const candidate = [{ block: "sorter", x: baseX + dx, y: baseY + dy }];
      const attempt = parse(
        await client.callTool({ name: "build_plan", arguments: { placements: candidate } }),
      );
      const failure = resultErrorCode(attempt);
      if (!failure) {
        planned = attempt;
        break;
      }
      console.log(`placement ${baseX + dx},${baseY + dy} rejected:`, failure);
    }
    if (planned.isError) throw new Error("no valid placement near core");
  } else {
    const placements = [
      { block: "conveyor", x: 20, y: 21 },
      { block: "router", x: 21, y: 21 },
    ];
    planned = parse(await client.callTool({ name: "build_plan", arguments: { placements } }));
    if (planned.isError) throw new Error(`build_plan failed: ${JSON.stringify(planned.data)}`);
  }
  console.log("build queued:", planned.data);
  const buildResult = parse(
    await client.callTool({ name: "get_action_status", arguments: { opId: planned.data?.opId, waitMs: 1500 } }),
  );
  console.log("build result:", buildResult.data);

  if (probeMode) {
    const built = extractBuilt(buildResult);
    if (!built) throw new Error("probe build returned no data");
    let found: any;
    for (let attempt = 0; attempt < 12 && !found; attempt++) {
      const area = parse(
        await client.callTool({
          name: "scan_entities",
          arguments: { x: built.x, y: built.y, radius: 12, includeBuildings: true },
        }),
      );
      found = area.data?.buildings?.find(
        (building: { tileX: number; tileY: number }) => building.tileX === built.x && building.tileY === built.y,
      );
      if (!found) await new Promise((resolve) => setTimeout(resolve, 250));
    }
    if (!found) throw new Error(`build was not visible in scan_entities at ${built.x},${built.y}`);
    console.log("verified building:", found);

    const coreId = core?.id;
    if (!coreId) throw new Error("probe context has no core");
    const withdrawn = parse(
      await client.callTool({
        name: "transfer_items",
        arguments: { direction: "withdraw", target: { buildingId: coreId }, item: "copper", amount: 5 },
      }),
    );
    console.log("withdraw:", withdrawn.data);
    const afterWithdraw = parse(await client.callTool({ name: "get_context", arguments: { detail: "summary" } }));
    console.log("carry after withdraw:", afterWithdraw.data.assistant.item, afterWithdraw.data.assistant.itemAmount);

    const deposited = parse(
      await client.callTool({
        name: "transfer_items",
        arguments: { direction: "deposit", target: { buildingId: coreId }, item: "copper", amount: 5 },
      }),
    );
    console.log("deposit:", deposited.data);

    await new Promise((resolve) => setTimeout(resolve, 300));
    const configured = parse(
      await client.callTool({
        name: "configure",
        arguments: { x: built.x, y: built.y, value: { item: "copper" } },
      }),
    );
    console.log("configure:", configured.data);
    const stopped = parse(await client.callTool({ name: "stop_action", arguments: {} }));
    console.log("stop:", stopped.data);

    const nearbyUnits = context.data.units ?? context.data.nearby?.units ?? [];
    const ally = nearbyUnits.find((unit: { id: number }) => unit.id !== context.data.assistant.id);
    if (ally) {
      const commanded = parse(
        await client.callTool({
          name: "command_units",
          arguments: {
            unitIds: [ally.id],
            command: "move",
            target: { x: ally.x + 32, y: ally.y },
          },
        }),
      );
      console.log("command_units:", commanded.data);
      await new Promise((resolve) => setTimeout(resolve, 800));
      const afterCommand = parse(
        await client.callTool({ name: "get_context", arguments: { detail: "full" } }),
      );
      const afterUnits = afterCommand.data.units ?? afterCommand.data.nearby?.units ?? [];
      const allyAfter = afterUnits.find((unit: { id: number }) => unit.id === ally.id);
      console.log("ally after command:", allyAfter);

      const stance = parse(
        await client.callTool({
          name: "command_units",
          arguments: { unitIds: [ally.id], stance: "holdPosition" },
        }),
      );
      console.log("stance:", stance.data);

      const possessed = parse(
        await client.callTool({ name: "control", arguments: { action: "possess", unitId: ally.id } }),
      );
      console.log("possess:", possessed.data);
      const afterPossess = parse(
        await client.callTool({ name: "get_context", arguments: { detail: "summary" } }),
      );
      console.log("after possess:", afterPossess.data.assistant);

      const released = parse(
        await client.callTool({ name: "control", arguments: { action: "release" } }),
      );
      console.log("release:", released.data);
      const afterRelease = parse(
        await client.callTool({ name: "get_context", arguments: { detail: "summary" } }),
      );
      console.log("after release:", afterRelease.data.assistant);

      const respawnAlive = parse(
        await client.callTool({ name: "control", arguments: { action: "respawn" } }),
      );
      console.log("respawn while alive (expected error):", respawnAlive.data);
    } else {
      console.log("no ally found for command test");
    }

    if (seed?.enemyBuilding || seed?.enemy) {
      const target = seed.enemyBuilding
        ? {
            buildingId: seed.enemyBuilding.buildingId,
            x: seed.enemyBuilding.x,
            y: seed.enemyBuilding.y,
          }
        : { unitId: seed.enemy.id };
      const attacked = parse(
        await client.callTool({ name: "attack", arguments: { target } }),
      );
      console.log("attack:", attacked.data);
      let attackResult: { data: any; isError: boolean } = attacked;
      for (let attempt = 0; attempt < 20; attempt++) {
        attackResult = parse(
          await client.callTool({ name: "get_action_status", arguments: { opId: attacked.data?.opId, waitMs: 500 } }),
        );
        const health = attackResult.data?.data?.targetHealth;
        if (attackResult.data?.status !== "running" || health === 0) break;
        await new Promise((resolve) => setTimeout(resolve, 300));
      }
      console.log("attack result:", attackResult.data);

      if (seed.enemyBuilding) {
        const positionTarget = {
          x: seed.enemyBuilding.x,
          y: seed.enemyBuilding.y,
        };
        const positionAttack = parse(
          await client.callTool({ name: "attack", arguments: { target: positionTarget } }),
        );
        console.log("position attack:", positionAttack.data);
        let positionResult = positionAttack;
        if (!positionAttack.isError) {
          for (let attempt = 0; attempt < 12; attempt++) {
            positionResult = parse(
              await client.callTool({
                name: "get_action_status",
                arguments: { opId: positionAttack.data?.opId, waitMs: 500 },
              }),
            );
            if (positionResult.data?.status !== "running") break;
            await new Promise((resolve) => setTimeout(resolve, 250));
          }
        }
        console.log("position attack result:", positionResult.data);
      }
    }

    if (seed?.ore) {
      const oreCenter = { x: seed.ore.x, y: seed.ore.y };
      const oreMove = parse(await client.callTool({ name: "move_to", arguments: oreCenter }));
      await client.callTool({ name: "get_action_status", arguments: { opId: oreMove.data?.opId, waitMs: 5000 } });
      const mined = parse(
        await client.callTool({ name: "mine", arguments: { x: seed.ore.x, y: seed.ore.y } }),
      );
      console.log("mine:", mined.data);
      let mineResult = mined;
      if (!mined.isError) {
        for (let attempt = 0; attempt < 12; attempt++) {
          mineResult = parse(
            await client.callTool({ name: "get_action_status", arguments: { opId: mined.data?.opId, waitMs: 500 } }),
          );
          if (mineResult.data?.status !== "running") break;
          await new Promise((resolve) => setTimeout(resolve, 300));
        }
      }
      console.log("mine result:", mineResult.data);
      const afterMine = parse(await client.callTool({ name: "get_context", arguments: { detail: "summary" } }));
      console.log("carry after mine:", afterMine.data.assistant.item, afterMine.data.assistant.itemAmount);
    }

    if (built) {
      const builtCenter = { x: built.x, y: built.y };
      const toBuilt = parse(await client.callTool({ name: "move_to", arguments: builtCenter }));
      await client.callTool({ name: "get_action_status", arguments: { opId: toBuilt.data?.opId, waitMs: 5000 } });
      const deconstructed = parse(
        await client.callTool({ name: "deconstruct", arguments: { targets: [{ x: built.x, y: built.y }] } }),
      );
      console.log("deconstruct:", deconstructed.data);
      let deconstructResult = deconstructed;
      for (let attempt = 0; attempt < 12; attempt++) {
        deconstructResult = parse(
          await client.callTool({
            name: "get_action_status",
            arguments: { opId: deconstructed.data?.opId, waitMs: 500 },
          }),
        );
        if (deconstructResult.data?.status !== "running") break;
        await new Promise((resolve) => setTimeout(resolve, 300));
      }
      console.log("deconstruct result:", deconstructResult.data);
      const afterDeconstruct = parse(
        await client.callTool({
          name: "scan_entities",
          arguments: { x: built.x, y: built.y, radius: 12, includeBuildings: true },
        }),
      );
      const remains = afterDeconstruct.data?.buildings?.some(
        (building: { tileX: number; tileY: number }) => building.tileX === built.x && building.tileY === built.y,
      );
      console.log("building remains after deconstruct:", remains);
    }

    if (ally) {
      const followed = parse(await client.callTool({ name: "follow", arguments: { unitId: ally.id, distance: 32 } }));
      console.log("follow:", followed.data);
      await new Promise((resolve) => setTimeout(resolve, 800));
      const followedContext = parse(
        await client.callTool({ name: "get_context", arguments: { detail: "summary" } }),
      );
      console.log("assistant after follow:", followedContext.data.assistant);
      const cancelled = parse(await client.callTool({ name: "stop_action", arguments: {} }));
      console.log("stop follow:", cancelled.data);
    }
  }

  const events = parse(await client.callTool({ name: "get_events", arguments: { since: 0, limit: 20 } }));
  console.log("events:", events.data.events.map((event: { type: string }) => event.type));

  if (!probeMode) {
    const possessed = parse(
      await client.callTool({ name: "control", arguments: { action: "possess", unitId: 200 } }),
    );
    console.log("possess:", possessed.data);
    const released = parse(
      await client.callTool({ name: "control", arguments: { action: "release" } }),
    );
    console.log("release:", released.data);
  } else {
    console.log("probe mode: possess/release covered above when an ally is present");
  }

  await client.close();
}

main().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
