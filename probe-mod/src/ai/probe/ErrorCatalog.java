package ai.probe;

// SPDX-License-Identifier: GPL-3.0-only

import arc.util.serialization.Jval;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Single error classification catalog shared by REST session responses and MCP tools.
 */
final class ErrorCatalog {
    static final class Meta {
        final String category;
        final boolean retryable;
        final String hint;

        Meta(String category, boolean retryable, String hint) {
            this.category = category;
            this.retryable = retryable;
            this.hint = hint;
        }
    }

    private static final Set<String> TRANSPORT = new HashSet<>(Arrays.asList(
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
            "probe_closed"
    ));

    private static final Set<String> INPUT = new HashSet<>(Arrays.asList(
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
            "drop_failed"
    ));

    private static final Set<String> RULE = new HashSet<>(Arrays.asList(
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
            "assistant_alive"
    ));

    private static final Set<String> WORLD_NON_RETRYABLE = new HashSet<>(Arrays.asList(
            "game_over",
            "no_game",
            "no_assistant",
            "no_core",
            "assistant_gone",
            "target_gone",
            "build_dropped",
            "deconstruct_dropped",
            "core_not_created"
    ));

    private ErrorCatalog() {
    }

    static Meta classify(String code) {
        if (code == null || code.isEmpty()) return new Meta("internal", false, null);
        if (TRANSPORT.contains(code)) {
            String hint = "execution_unknown".equals(code)
                    ? "Check get_action_status before retrying; reuse the same idempotencyKey."
                    : "op_capacity".equals(code)
                    ? "Wait for active ops to finish or cancel unused ops before retrying."
                    : null;
            return new Meta("transport", !"execution_unknown".equals(code), hint);
        }
        if (INPUT.contains(code)) {
            String hint = "out_of_range".equals(code)
                    ? "Move closer within the reported maxRangeTiles before retrying."
                    : "invalid_placement".equals(code)
                    ? "Inspect get_tile with block/rotation to check placeReason."
                    : null;
            return new Meta("input", false, hint);
        }
        if (RULE.contains(code)) {
            String hint = "block_locked".equals(code)
                    ? "Check get_tech_tree and research prerequisites or choose an unlocked block."
                    : "cannot_repair".equals(code)
                    ? "Current body lacks healing weapons; deconstruct and rebuild or command a healing unit."
                    : null;
            return new Meta("rule", false, hint);
        }
        if ("insufficient_resources".equals(code)) {
            return new Meta("resource", false, "Gather or produce the required items before retrying.");
        }
        if ("game_paused".equals(code)) {
            return new Meta("world", true, "Game is paused; call set_game_paused({paused:false}) if rules allow.");
        }
        if (WORLD_NON_RETRYABLE.contains(code)) {
            return new Meta("world", false, null);
        }
        return new Meta("internal", false, null);
    }

    static Jval enrich(Jval error) {
        if (error == null || !error.isObject()) return error;
        String code = error.getString("code", "internal_error");
        Meta meta = classify(code);
        if (error.get("category") == null) error.put("category", meta.category);
        if (error.get("retryable") == null) error.put("retryable", meta.retryable);
        if (meta.hint != null && error.get("hint") == null) error.put("hint", meta.hint);
        return error;
    }

    static Jval build(String code, String message) {
        return enrich(Jval.newObject()
                .put("code", code)
                .put("message", message));
    }
}
