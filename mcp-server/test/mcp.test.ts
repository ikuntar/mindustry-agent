import assert from "node:assert/strict";
import test from "node:test";

import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { InMemoryTransport } from "@modelcontextprotocol/sdk/inMemory.js";

import { MockGameAdapter } from "../src/adapters/MockGameAdapter.js";
import { createMcpServer } from "../src/server.js";

interface Connected {
  adapter: MockGameAdapter;
  client: Client;
  close: () => Promise<void>;
}

async function connect(): Promise<Connected> {
  const adapter = new MockGameAdapter({ autoTick: false });
  const server = createMcpServer(adapter);
  const [clientTransport, serverTransport] = InMemoryTransport.createLinkedPair();
  await server.connect(serverTransport);
  const client = new Client({ name: "mcp-test", version: "0.0.0" });
  await client.connect(clientTransport);
  return {
    adapter,
    client,
    close: async () => {
      await client.close();
      await server.close();
      await adapter.close();
    },
  };
}

function parse(result: unknown): { data: any; isError: boolean } {
  const r = result as { content?: { type: string; text?: string }[]; isError?: boolean };
  const text = (r.content ?? []).find((item) => item.type === "text")?.text;
  if (!text) throw new Error("Tool result has no text content");
  return { data: JSON.parse(text), isError: Boolean(r.isError) };
}

test("mcp: exposes exactly the 32 v2 tools with annotations", async () => {
  const c = await connect();
  try {
    const listed = await c.client.listTools();
    assert.equal(listed.tools.length, 32, `expected 32 tools, got ${listed.tools.length}`);
    const names = new Set(listed.tools.map((tool) => tool.name));
    for (const expected of [
      "get_context",
      "get_capabilities",
      "get_content",
      "get_wave_info",
      "get_tech_tree",
      "get_events",
      "get_map_summary",
      "find_resources",
      "list_buildings",
      "get_tiles",
      "get_tile",
      "scan_entities",
      "get_unit",
      "get_config_schema",
      "get_flow",
      "get_action_status",
      "move_to",
      "attack",
      "follow",
      "mine",
      "build_plan",
      "deconstruct",
      "repair",
      "stop_action",
      "build_queue",
      "transfer_items",
      "configure",
      "research",
      "command_units",
      "unit_ability",
      "control",
      "set_game_paused",
    ]) {
      assert.ok(names.has(expected), `missing tool ${expected}`);
    }
    const getCtx = listed.tools.find((t) => t.name === "get_context");
    assert.equal(getCtx?.annotations?.readOnlyHint, true);
    const deconstruct = listed.tools.find((t) => t.name === "deconstruct");
    assert.equal(deconstruct?.annotations?.destructiveHint, true);
  } finally {
    await c.close();
  }
});

test("mcp: context, capabilities, and get_tiles formats work", async () => {
  const c = await connect();
  try {
    const context = parse(await c.client.callTool({ name: "get_context", arguments: { detail: "summary" } }));
    assert.equal(context.isError, false);
    assert.equal(context.data.assistant.type, "alpha");
    assert.equal(context.data.team, 1);

    const caps = parse(await c.client.callTool({ name: "get_capabilities", arguments: {} }));
    assert.equal(caps.isError, false);
    assert.equal(caps.data.canBuild, true);
    assert.ok(caps.data.buildRange > 0);

    const area = parse(
      await c.client.callTool({ name: "get_tiles", arguments: { x: 20, y: 20, radius: 2, format: "tiles" } }),
    );
    assert.equal(area.isError, false);
    assert.equal(area.data.tiles.length, 25);
    assert.equal(area.data.truncated, false);

    const dense = parse(
      await c.client.callTool({ name: "get_tiles", arguments: { x: 20, y: 20, radius: 2, format: "dense" } }),
    );
    assert.equal(dense.isError, false);
    assert.equal(dense.data.format, "dense");
    assert.equal(dense.data.rows.length, 25);

    const grid = parse(
      await c.client.callTool({ name: "get_tiles", arguments: { x: 20, y: 20, radius: 2, format: "grid" } }),
    );
    assert.equal(grid.isError, false);
    assert.equal(grid.data.format, "grid");
  } finally {
    await c.close();
  }
});

test("mcp: move_to is async and observable through get_action_status", async () => {
  const c = await connect();
  try {
    const moved = parse(await c.client.callTool({ name: "move_to", arguments: { x: 25, y: 20 } }));
    assert.equal(moved.isError, false);
    assert.equal(moved.data.async, true);
    assert.equal(moved.data.status, "queued");
    const opId = moved.data.opId as string;

    for (let i = 0; i < 10; i++) c.adapter.advance(50);
    const result = parse(await c.client.callTool({ name: "get_action_status", arguments: { opId } }));
    assert.equal(result.isError, false);
    assert.equal(result.data.status, "done");
  } finally {
    await c.close();
  }
});

test("mcp: build_plan, events and resources work end to end", async () => {
  const c = await connect();
  try {
    const before = 500;
    const planned = parse(
      await c.client.callTool({
        name: "build_plan",
        arguments: {
          placements: [
            { block: "conveyor", x: 20, y: 21 },
            { block: "conveyor", x: 21, y: 21 },
          ],
        },
      }),
    );
    assert.equal(planned.isError, false);
    assert.equal(planned.data.status, "running");
    assert.equal(c.adapter.resources.copper, before - 20);

    for (let i = 0; i < 10; i++) c.adapter.advance(50);
    const result = parse(
      await c.client.callTool({ name: "get_action_status", arguments: { opId: planned.data.opId } }),
    );
    assert.equal(result.data.status, "done");

    const events = parse(await c.client.callTool({ name: "get_events", arguments: { since: 0, limit: 50 } }));
    assert.equal(events.isError, false);
    assert.ok(events.data.events.some((event: { type: string }) => event.type === "build_complete"));
  } finally {
    await c.close();
  }
});

test("mcp: transfer_items, configure, command_units, and control work", async () => {
  const c = await connect();
  try {
    const withdrawn = parse(
      await c.client.callTool({
        name: "transfer_items",
        arguments: { direction: "withdraw", target: { buildingId: 1000 }, item: "copper", amount: 30 },
      }),
    );
    assert.equal(withdrawn.isError, false);
    assert.equal(withdrawn.data.async, false);

    const configured = parse(
      await c.client.callTool({ name: "configure", arguments: { x: 16, y: 15, value: { item: "copper" } } }),
    );
    assert.equal(configured.isError, false);

    const commanded = parse(
      await c.client.callTool({
        name: "command_units",
        arguments: { unitIds: [200], command: "attack", stance: "pursueTarget", target: { unitId: 500 } },
      }),
    );
    assert.equal(commanded.isError, false);

    const possessed = parse(await c.client.callTool({ name: "control", arguments: { action: "possess", unitId: 200 } }));
    assert.equal(possessed.isError, false);
    let context = parse(await c.client.callTool({ name: "get_context", arguments: { detail: "summary" } }));
    assert.equal(context.data.assistant.type, "dagger");
    assert.equal(context.data.assistant.possessing, true);

    const released = parse(await c.client.callTool({ name: "control", arguments: { action: "release" } }));
    assert.equal(released.isError, false);
    context = parse(await c.client.callTool({ name: "get_context", arguments: { detail: "summary" } }));
    assert.equal(context.data.assistant.type, "alpha");
    assert.equal(context.data.assistant.isHome, true);

    c.adapter.killAssistant();
    const respawned = parse(await c.client.callTool({ name: "control", arguments: { action: "respawn", coreId: 1001 } }));
    assert.equal(respawned.isError, false);
    context = parse(await c.client.callTool({ name: "get_context", arguments: { detail: "summary" } }));
    assert.equal(context.data.assistant.x, 30);
    assert.equal(context.data.assistant.y, 30);
  } finally {
    await c.close();
  }
});

test("mcp: invalid actions return structured categorized errors", async () => {
  const c = await connect();
  try {
    const result = parse(await c.client.callTool({ name: "control", arguments: { action: "possess", unitId: 500 } }));
    assert.equal(result.isError, true);
    assert.equal(result.data.code, "wrong_team");
    assert.equal(result.data.category, "rule");
    assert.equal(result.data.retryable, false);
  } finally {
    await c.close();
  }
});
