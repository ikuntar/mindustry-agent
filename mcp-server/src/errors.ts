import type { ActionError, ErrorCategory } from "./types.js";

const TRANSPORT = new Set([
  "not_executed",
  "execution_unknown",
  "op_capacity",
  "rate_limited",
  "in_flight",
  "timeout",
  "map_not_ready",
  "no_world",
  "not_ready",
  "probe_unavailable",
  "probe_closed",
  "probe_timeout",
  "probe_incompatible",
]);

const INPUT = new Set([
  "bad_request",
  "not_found",
  "unit_not_found",
  "building_not_found",
  "core_not_found",
  "target_not_found",
  "op_not_found",
  "out_of_bounds",
  "out_of_range",
  "bad_target",
  "bad_block",
  "unreachable",
  "invalid_placement",
  "invalid_deconstruct",
  "occupied",
  "configure_rejected",
  "configure_failed",
  "not_configurable",
  "not_mineable",
  "not_researchable",
  "not_in_tech_tree",
  "unsupported_target",
  "item_not_found",
  "item_not_carried",
  "receiver_rejects",
  "hand_busy",
  "hand_full",
  "no_payload",
  "pickup_failed",
  "drop_failed",
]);

const RULE = new Set([
  "unauthorized",
  "session_expired",
  "forbidden",
  "debug_disabled",
  "writes_disabled",
  "writer_required",
  "writer_held",
  "wrong_team",
  "block_locked",
  "already_unlocked",
  "parent_locked",
  "objectives_incomplete",
  "objectives_unknown",
  "no_research_cost",
  "possession_disabled",
  "not_possessable",
  "not_commandable",
  "not_controllable",
  "pause_disabled",
  "core_cannot_spawn",
  "cannot_build",
  "cannot_repair",
  "cannot_attack",
  "cannot_boost",
  "cannot_pickup",
  "not_payload_capable",
  "already_possessing",
  "not_possessing",
  "already_controlling_building",
  "not_controlling_building",
  "already_full",
  "assistant_alive",
]);

const WORLD_NON_RETRYABLE = new Set([
  "game_over",
  "no_game",
  "no_assistant",
  "no_core",
  "assistant_gone",
  "target_gone",
  "build_dropped",
  "deconstruct_dropped",
  "core_not_created",
]);

export function classifyError(code: string): { category: ErrorCategory; retryable: boolean; hint?: string } {
  if (TRANSPORT.has(code)) {
    const hint =
      code === "execution_unknown"
        ? "Check get_action_status before retrying; reuse the same idempotencyKey."
        : code === "op_capacity"
          ? "Wait for active ops to finish or cancel unused ops before retrying."
          : undefined;
    return { category: "transport", retryable: code !== "execution_unknown", ...(hint ? { hint } : {}) };
  }
  if (INPUT.has(code)) {
    const hint =
      code === "out_of_range"
        ? "Move closer within the reported maxRangeTiles before retrying."
        : code === "invalid_placement"
          ? "Inspect get_tile with block/rotation to check placeReason."
          : undefined;
    return { category: "input", retryable: false, ...(hint ? { hint } : {}) };
  }
  if (RULE.has(code)) {
    const hint =
      code === "block_locked"
        ? "Check get_tech_tree and research prerequisites or choose an unlocked block."
        : code === "cannot_repair"
          ? "Current body lacks healing weapons; deconstruct and rebuild or command a healing unit."
          : undefined;
    return { category: "rule", retryable: false, ...(hint ? { hint } : {}) };
  }
  if (code === "insufficient_resources") {
    return { category: "resource", retryable: false, hint: "Gather or produce the required items before retrying." };
  }
  if (code === "game_paused") {
    return {
      category: "world",
      retryable: true,
      hint: "Game is paused; call set_game_paused({paused:false}) if rules allow.",
    };
  }
  if (WORLD_NON_RETRYABLE.has(code)) {
    return { category: "world", retryable: false };
  }
  if (code === "stuck") {
    return { category: "world", retryable: true };
  }
  return { category: "internal", retryable: false };
}

export function structuredError(code: string, message: string): ActionError & { hint?: string } {
  return { code, message, ...classifyError(code) };
}
