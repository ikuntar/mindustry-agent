package ai.probe;

import arc.math.geom.Position;
import arc.math.geom.Vec2;
import arc.util.serialization.Jval;
import mindustry.Vars;
import mindustry.ai.UnitCommand;
import mindustry.ai.UnitStance;
import mindustry.ai.types.CommandAI;
import mindustry.core.World;
import mindustry.gen.Building;
import mindustry.gen.Call;
import mindustry.gen.Payloadc;
import mindustry.gen.Teamc;
import mindustry.gen.Unit;
import mindustry.type.Item;
import mindustry.world.Tile;
import mindustry.world.blocks.ControlBlock;
import mindustry.world.blocks.defense.turrets.Turret;
import mindustry.world.blocks.storage.CoreBlock;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustry.world.meta.BuildVisibility;

import java.util.ArrayList;
import java.util.List;

/** Action handlers split out of the probe command dispatch. */
final class UnitActions {
    private final ProbeMod mod;

    UnitActions(ProbeMod mod) {
        this.mod = mod;
    }

    private boolean requireLiveAssistant(ProbeMod.Command command) {
        if (mod.assistant == null || mod.assistant.dead || !mod.assistant.isValid()) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned or is dead");
            return false;
        }
        return true;
    }

    void handleCommandUnits(ProbeMod.Command command, Jval request, String op) {
        if (!requireLiveAssistant(command)) return;
        String commandName = request.getString("command", "");
        String stanceName = request.getString("stance", "");
        if (commandName.isEmpty() && stanceName.isEmpty()) {
            mod.replyError(command, "bad_request", "command_units requires command, stance, or both");
            return;
        }
        UnitCommand unitCommand = null;
        if (!commandName.isEmpty()) {
            unitCommand = Vars.content.unitCommand(commandName);
            if (unitCommand == null) {
                mod.replyError(command, "bad_request", "Unknown unit command: " + commandName);
                return;
            }
        }
        UnitStance stance = null;
        if (!stanceName.isEmpty()) {
            stance = mod.findStance(stanceName);
            if (stance == null) {
                mod.replyError(command, "bad_request", "Unknown stance: " + stanceName);
                return;
            }
        }
        Jval ids = request.get("unitIds");
        if (ids == null || !ids.isArray()) {
            mod.replyError(command, "bad_request", "Missing unitIds");
            return;
        }
        Jval target = request.get("target");
        boolean queue = request.getBool("queue", false);

        // Pass 1: validate all units and target before mutating any state.
        List<CommandAI> validated = new ArrayList<>();
        List<Integer> validatedIds = new ArrayList<>();
        for (Jval idValue : ids.asArray()) {
            if (idValue == null || !idValue.isNumber()) {
                mod.replyError(command, "bad_request", "unitIds must contain integers");
                return;
            }
            int id = idValue.asInt();
            Unit unit = mindustry.gen.Groups.unit.getByID(id);
            if (unit == null || unit.dead || !mod.unitVisible(unit)) {
                mod.replyError(command, "unit_not_found", "Unit " + id + " not found");
                return;
            }
            if (unit.team != mod.assistant.team) {
                mod.replyError(command, "wrong_team", "Unit " + unit.id + " is not on the assistant's team");
                return;
            }
            if (!(unit.controller() instanceof CommandAI commandAI)) {
                mod.replyError(command, "not_commandable", "Unit " + unit.id + " is not CommandAI");
                return;
            }
            if (unitCommand != null && !unit.type.allowCommand(unit, unitCommand)) {
                mod.replyError(command, "not_commandable", "Unit type does not allow command " + unitCommand.name);
                return;
            }
            validated.add(commandAI);
            validatedIds.add(unit.id);
        }

        Vec2 targetPosition = null;
        Unit targetUnit = null;
        Building targetBuilding = null;
        if (unitCommand != null && target != null && target.isObject()) {
            if (target.get("x") != null && target.get("y") != null) {
                if (!target.get("x").isNumber() || !target.get("y").isNumber()) {
                    mod.replyError(command, "bad_request", "target x/y must be numeric");
                    return;
                }
                float tx = target.get("x").asFloat();
                float ty = target.get("y").asFloat();
                if (Float.isNaN(tx) || Float.isNaN(ty) || Float.isInfinite(tx) || Float.isInfinite(ty)) {
                    mod.replyError(command, "out_of_bounds", "Target position is invalid");
                    return;
                }
                targetPosition = new Vec2(ProbeMod.worldOf(tx), ProbeMod.worldOf(ty));
            } else if (target.get("unitId") != null) {
                targetUnit = mod.findUnit(target);
                if (targetUnit == null || targetUnit.dead) {
                    mod.replyError(command, "target_not_found", "Target unit not found");
                    return;
                }
            } else if (target.get("buildingId") != null) {
                targetBuilding = mod.findBuilding(target);
                if (targetBuilding == null || !targetBuilding.isValid()) {
                    mod.replyError(command, "target_not_found", "Target building not found");
                    return;
                }
            }
        }

        // Pass 2: apply validated commands and/or stance.
        Jval commanded = Jval.newArray();
        for (int i = 0; i < validated.size(); i++) {
            CommandAI commandAI = validated.get(i);
            if (unitCommand != null) {
                commandAI.command(unitCommand);
                if (targetPosition != null) {
                    if (queue) {
                        commandAI.commandQueue(targetPosition.cpy());
                    } else {
                        commandAI.commandPosition(targetPosition.cpy());
                    }
                } else if (targetUnit != null) {
                    commandAI.commandTarget(targetUnit);
                } else if (targetBuilding != null) {
                    commandAI.commandTarget(targetBuilding);
                }
            }
            if (stance != null) {
                commandAI.setStance(stance);
            }
            commanded.add(validatedIds.get(i));
        }
        Jval reply = Jval.newObject().put("commanded", commanded).put("units", commanded);
        if (unitCommand != null) reply.put("command", unitCommand.name);
        if (stance != null) reply.put("stance", stance.name);
        mod.reply(command, reply);
    }

    void handleUnitAbility(ProbeMod.Command command, Jval request, String op) {
        String action = request.getString("action", "");
        if ("boost".equals(action)) {
            handleBoost(command, request, "boost");
        } else if ("pickup_payload".equals(action)) {
            handlePickupPayload(command, request, "pickup_payload");
        } else if ("drop_payload".equals(action)) {
            handleDropPayload(command, request, "drop_payload");
        } else {
            mod.replyError(command, "bad_request", "unit_ability action must be boost, pickup_payload, or drop_payload");
        }
    }

    void handleControl(ProbeMod.Command command, Jval request, String op) {
        String action = request.getString("action", "");
        if ("possess".equals(action)) {
            handlePossess(command, request, "possess");
        } else if ("release".equals(action)) {
            handleRelease(command, request, "release");
        } else if ("respawn".equals(action)) {
            handleRespawn(command, request, "respawn");
        } else if ("control_building".equals(action)) {
            handleControlBuilding(command, request, "control_building");
        } else if ("release_building".equals(action)) {
            handleReleaseBuilding(command, request, "release_building");
        } else {
            mod.replyError(command, "bad_request", "control action must be possess, release, respawn, control_building, or release_building");
        }
    }

    void handleStopAction(ProbeMod.Command command, Jval request, String op) {
        String opId = request.getString("opId", "");
        if (!opId.isEmpty()) {
            handleCancel(command, request, "cancel");
        } else {
            handleStop(command, request, "stop");
        }
    }

    void handleBoost(ProbeMod.Command command, Jval request, String op) {
        if (!requireLiveAssistant(command)) return;
        if (!mod.assistant.type.canBoost) {
            mod.replyError(command, "cannot_boost", "Assistant body type cannot boost");
            return;
        }
        boolean enabled = request.getBool("enabled", true);
        if (mod.controller != null) mod.controller.boosting = enabled;
        mod.assistant.updateBoosting(enabled);
        mod.reply(command, Jval.newObject()
                .put("enabled", enabled)
                .put("canBoost", mod.assistant.type.canBoost));
    }

    void handlePickupPayload(ProbeMod.Command command, Jval request, String op) {
        if (!requireLiveAssistant(command)) return;
        if (!(mod.assistant instanceof Payloadc payloadc)) {
            mod.replyError(command, "not_payload_capable", "Assistant body has no payload controller");
            return;
        }
        Jval target = request.get("target");
        if (target == null) target = request;
        Unit targetUnit = mod.findUnit(target);
        Building targetBuilding = targetUnit == null ? mod.findBuilding(target) : null;
        if (targetUnit == null && targetBuilding == null) {
            mod.replyError(command, "target_not_found", "Payload target not found");
            return;
        }
        if (targetUnit == mod.assistant) {
            mod.replyError(command, "bad_target", "Cannot pick up the assistant's own body");
            return;
        }
        int before = payloadc.payloads().size;
        boolean accepted;
        String kind;
        if (targetUnit != null) {
            if (targetUnit.dead || !targetUnit.isValid()) {
                mod.replyError(command, "target_not_found", "Payload unit is no longer valid");
                return;
            }
            if (targetUnit.team != mod.assistant.team) {
                mod.replyError(command, "wrong_team", "Payload unit is not on the assistant's team");
                return;
            }
            if (!targetUnit.isAI() || !targetUnit.isGrounded()) {
                mod.replyError(command, "cannot_pickup", "Target unit must be a grounded AI unit");
                return;
            }
            float maxPickupUnit = mod.assistant.type.hitSize * 2f;
            if (!targetUnit.within(mod.assistant, maxPickupUnit)) {
                float distTiles = ProbeMod.tileOf((float) Math.hypot(targetUnit.x - mod.assistant.x, targetUnit.y - mod.assistant.y));
                float maxTiles = ProbeMod.tileOf(maxPickupUnit);
                mod.replyErrorWithDetail(command, "out_of_range",
                        String.format("Target unit is outside payload pickup range (distance %.2f tiles, max %.2f tiles)", distTiles, maxTiles),
                        Jval.newObject().put("distanceTiles", distTiles).put("maxRangeTiles", maxTiles));
                return;
            }
            accepted = payloadc.canPickup(targetUnit);
            kind = "unit";
            if (accepted) payloadc.pickup(targetUnit);
        } else {
            if (!targetBuilding.isValid() || targetBuilding.dead) {
                mod.replyError(command, "target_not_found", "Payload building is no longer valid");
                return;
            }
            if (targetBuilding.team != mod.assistant.team) {
                mod.replyError(command, "wrong_team", "Payload building is not on the assistant's team");
                return;
            }
            if (targetBuilding.block.buildVisibility == BuildVisibility.hidden) {
                mod.replyError(command, "cannot_pickup", "Target building cannot be picked up");
                return;
            }
            float maxDist = targetBuilding.block.size * 8f * 1.2f + 40f;
            if (!mod.assistant.within(targetBuilding, maxDist)) {
                float distTiles = ProbeMod.tileOf((float) Math.hypot(targetBuilding.x - mod.assistant.x, targetBuilding.y - mod.assistant.y));
                float maxTiles = ProbeMod.tileOf(maxDist);
                mod.replyErrorWithDetail(command, "out_of_range",
                        String.format("Target building is outside payload pickup range (distance %.2f tiles, max %.2f tiles)", distTiles, maxTiles),
                        Jval.newObject().put("distanceTiles", distTiles).put("maxRangeTiles", maxTiles));
                return;
            }
            accepted = payloadc.canPickup(targetBuilding);
            kind = "building";
            if (accepted) payloadc.pickup(targetBuilding);
        }
        if (!accepted) {
            mod.replyError(command, "cannot_pickup", "Payload cannot be picked up by this body");
            return;
        }
        if (payloadc.payloads().size <= before) {
            mod.replyError(command, "pickup_failed", "Payload was accepted but not added");
            return;
        }
        mod.reply(command, Jval.newObject()
                .put("kind", kind)
                .put("payloads", mod.payloadJson(mod.assistant))
                .put("payloadUsed", payloadc.payloadUsed()));
    }

    void handleDropPayload(ProbeMod.Command command, Jval request, String op) {
        if (!requireLiveAssistant(command)) return;
        if (!(mod.assistant instanceof Payloadc payloadc)) {
            mod.replyError(command, "not_payload_capable", "Assistant body has no payload controller");
            return;
        }
        if (!payloadc.hasPayload()) {
            mod.replyError(command, "no_payload", "Assistant is not carrying a payload");
            return;
        }
        int before = payloadc.payloads().size;
        if (!payloadc.dropLastPayload() || payloadc.payloads().size >= before) {
            mod.replyError(command, "drop_failed", "Payload could not be dropped at the current position");
            return;
        }
        mod.reply(command, Jval.newObject()
                .put("payloads", mod.payloadJson(mod.assistant))
                .put("payloadUsed", payloadc.payloadUsed()));
    }

    void handleSetStance(ProbeMod.Command command, Jval request, String op) {
        if (!requireLiveAssistant(command)) return;
        UnitStance stance = mod.findStance(request.getString("stance", ""));
        if (stance == null) {
            mod.replyError(command, "bad_request", "Unknown stance");
            return;
        }
        Jval ids = request.get("unitIds");
        if (ids == null || !ids.isArray()) {
            mod.replyError(command, "bad_request", "Missing unitIds");
            return;
        }
        List<CommandAI> validated = new ArrayList<>();
        List<Integer> validatedIds = new ArrayList<>();
        for (Jval idValue : ids.asArray()) {
            if (idValue == null || !idValue.isNumber()) {
                mod.replyError(command, "bad_request", "unitIds must contain integers");
                return;
            }
            int id = idValue.asInt();
            Unit unit = mindustry.gen.Groups.unit.getByID(id);
            if (unit == null || unit.dead || !mod.unitVisible(unit)) {
                mod.replyError(command, "unit_not_found", "Unit " + id + " not found");
                return;
            }
            if (unit.team != mod.assistant.team) {
                mod.replyError(command, "wrong_team", "Unit " + unit.id + " is not on the assistant's team");
                return;
            }
            if (!(unit.controller() instanceof CommandAI commandAI)) {
                mod.replyError(command, "not_commandable", "Unit " + unit.id + " is not CommandAI");
                return;
            }
            validated.add(commandAI);
            validatedIds.add(unit.id);
        }
        Jval changed = Jval.newArray();
        for (int i = 0; i < validated.size(); i++) {
            validated.get(i).setStance(stance);
            changed.add(validatedIds.get(i));
        }
        mod.reply(command, Jval.newObject().put("units", changed).put("stance", stance.name));
    }

    void handleStop(ProbeMod.Command command, Jval request, String op) {
        if (mod.controller != null) {
            mod.controller.target = null;
            mod.controller.attackEntity = null;
            mod.controller.attackPosition = null;
            mod.controller.followTarget = null;
            mod.controller.repairTarget = null;
        }
        int cancelled = 0;
        for (ProbeMod.Op result : mod.ops.values()) {
            if ("running".equals(result.status) || "queued".equals(result.status)) {
                result.status = "cancelled";
                result.progress = 0f;
                result.data = Jval.newObject().put("code", "stopped");
                cancelled++;
            }
        }
        if (mod.assistant != null) {
            mod.assistant.clearBuilding();
            mod.assistant.mineTile = null;
            mod.assistant.controlWeapons(false);
            mod.assistant.isShooting = false;
        }
        mod.clearControlledBuildingTargets();
        mod.reply(command, Jval.newObject().put("stopped", true).put("cancelled", cancelled));
    }

    void handlePossess(ProbeMod.Command command, Jval request, String op) {
        if (!requireLiveAssistant(command)) return;
        if (!Vars.state.rules.possessionAllowed) {
            mod.replyError(command, "possession_disabled", "Possession is disabled in the current rules");
            return;
        }
        if (mod.possessing) {
            mod.replyError(command, "already_possessing", "Assistant is already possessing a body");
            return;
        }
        Unit target = mod.findUnit(request);
        if (target == null || target.dead) {
            mod.replyError(command, "unit_not_found", "Target unit not found");
            return;
        }
        if (target == mod.assistant) {
            mod.replyError(command, "bad_target", "Cannot possess the assistant's own body");
            return;
        }
        if (target.team != mod.assistant.team) {
            mod.replyError(command, "wrong_team", "Target unit is not on the assistant's team");
            return;
        }
        if (target.isPlayer() || !target.isAI()) {
            mod.replyError(command, "not_possessable", "Target unit is not an AI body");
            return;
        }
        if (!target.type.playerControllable) {
            mod.replyError(command, "not_possessable", "Target unit type is not player-controllable");
            return;
        }

        Unit oldHome = mod.homeBody;
        mod.savedController = target.controller();
        ProbeMod.ProbeController freshController = new ProbeMod.ProbeController();
        // Detach oldHome from any shared ProbeController before despawning so
        // Unit.remove() -> controller.removed(oldHome) can never null out target.
        if (oldHome != null) {
            oldHome.controller(new ProbeMod.IdleController());
        }
        target.controller(freshController);
        freshController.unit(target);
        mod.controller = freshController;
        mod.assistant = target;
        mod.homeBody = null;
        mod.possessing = true;
        if (oldHome != null && oldHome.isAdded() && !oldHome.dead) {
            Call.unitDespawn(oldHome);
        }
        mod.reply(command, Jval.newObject()
                .put("unitId", target.id)
                .put("type", target.type.name)
                .put("homeBodyRemoved", oldHome == null ? -1 : oldHome.id));
    }

    void handleControlBuilding(ProbeMod.Command command, Jval request, String op) {
        if (!requireLiveAssistant(command)) return;
        if (mod.controllingBuilding && (mod.controlledBuilding == null || !mod.controlledBuilding.isValid() || mod.controlledBuilding.dead)) {
            mod.controlledBuilding = null;
            mod.controllingBuilding = false;
            mod.savedBuildingController = null;
        }
        if (mod.controllingBuilding) {
            mod.replyError(command, "already_controlling_building", "Assistant is already controlling a building");
            return;
        }
        Building building = mod.findBuilding(request);
        if (building == null || !building.isValid() || building.dead) {
            mod.replyError(command, "building_not_found", "No target building");
            return;
        }
        if (building.team != mod.assistant.team) {
            mod.replyError(command, "wrong_team", "Target building is not on the assistant's team");
            return;
        }
        if (!(building instanceof ControlBlock controlBlock)) {
            mod.replyError(command, "not_controllable", "Target block does not implement ControlBlock");
            return;
        }
        if (!controlBlock.canControl()) {
            mod.replyError(command, "not_controllable", "Target block is not player-controllable");
            return;
        }
        Unit pseudo = controlBlock.unit();
        if (pseudo == null) {
            mod.replyError(command, "not_controllable", "ControlBlock did not create a pseudo-unit");
            return;
        }
        mod.controlledBuilding = building;
        mod.controllingBuilding = true;
        mod.savedBuildingController = pseudo.controller();
        mod.reply(command, Jval.newObject()
                .put("mode", "building")
                .put("buildingId", building.id)
                .put("block", building.block.name)
                .put("x", building.tileX())
                .put("y", building.tileY())
                .put("unitId", pseudo.id)
                .put("unitType", pseudo.type == null ? "" : pseudo.type.name));
    }

    void handleReleaseBuilding(ProbeMod.Command command, Jval request, String op) {
        if (!mod.controllingBuilding || mod.controlledBuilding == null) {
            mod.replyError(command, "not_controlling_building", "Assistant is not controlling a building");
            return;
        }
        Building building = mod.controlledBuilding;
        if (building instanceof Turret.TurretBuild turret) {
            turret.target = null;
            turret.targetPos.setZero();
            turret.logicShooting = false;
            turret.logicControlTime = -1f;
            turret.isShooting = false;
        }
        if (building instanceof ControlBlock controlBlock) {
            Unit pseudo = controlBlock.unit();
            if (pseudo != null && mod.savedBuildingController != null) {
                pseudo.controller(mod.savedBuildingController);
            }
        }
        mod.controlledBuilding = null;
        mod.controllingBuilding = false;
        mod.savedBuildingController = null;
        mod.reply(command, Jval.newObject()
                .put("releasedBuildingId", building.id)
                .put("block", building.block.name));
    }

    void handleRelease(ProbeMod.Command command, Jval request, String op) {
        if (!mod.possessing || mod.assistant == null) {
            mod.replyError(command, "not_possessing", "Assistant is not possessing a body");
            return;
        }
        Unit target = mod.assistant;
        if (mod.savedController != null) {
            target.controller(mod.savedController);
        } else {
            target.controller(new ProbeMod.IdleController());
        }
        mod.possessing = false;
        mod.assistant = null;
        mod.homeBody = null;
        mod.controller = null;
        mod.savedController = null;
        mod.ensureAssistant();
        if (mod.assistant == null) {
            mod.replyError(command, "no_core", "Released body but no core is available for a home body");
            return;
        }
        mod.reply(command, Jval.newObject()
                .put("releasedUnitId", target.id)
                .put("homeUnitId", mod.assistant.id)
                .put("homeType", mod.assistant.type.name));
    }

    void handleRespawn(ProbeMod.Command command, Jval request, String op) {
        mod.autoRespawn = true;
        if (!mod.possessing && mod.assistant != null && !mod.assistant.dead) {
            mod.replyError(command, "assistant_alive", "Assistant body is alive");
            return;
        }
        int coreId = request.getInt("coreId", -1);
        CoreBuild requestedCore = coreId < 0 ? null : mod.findTeamCore(coreId);
        if (coreId >= 0 && requestedCore == null) {
            mod.replyError(command, "core_not_found", "No team core with id " + coreId);
            return;
        }
        if (requestedCore != null && !((CoreBlock) requestedCore.block).allowSpawn) {
            mod.replyError(command, "core_cannot_spawn", "Core does not allow spawn");
            return;
        }
        if (mod.possessing) {
            Unit borrowed = mod.assistant;
            if (borrowed != null) {
                if (mod.savedController != null) {
                    borrowed.controller(mod.savedController);
                } else {
                    borrowed.controller(new ProbeMod.IdleController());
                }
            }
            mod.possessing = false;
            mod.savedController = null;
            mod.assistant = null;
            mod.homeBody = null;
            mod.controller = null;
        }
        if (requestedCore != null) {
            mod.spawnAssistantAt(requestedCore);
        } else {
            mod.ensureAssistant();
        }
        if (mod.assistant == null || mod.assistant.dead || !mod.assistant.isValid() || !mod.assistant.isAdded()) {
            mod.replyError(command, "no_core", "No core is available for respawn");
            return;
        }
        mod.reply(command, Jval.newObject()
                .put("unitId", mod.assistant.id)
                .put("type", mod.assistant.type.name)
                .put("health", mod.assistant.health)
                .put("coreId", requestedCore == null ? -1 : requestedCore.id));
    }

    void handleCancel(ProbeMod.Command command, Jval request, String op) {
        String opId = request.getString("opId", "");
        int cancelled = 0;
        for (ProbeMod.Op result : mod.ops.values()) {
            if (!opId.isEmpty() && !opId.equals(result.id)) continue;
            if ("running".equals(result.status) || "queued".equals(result.status)) {
                result.status = "cancelled";
                result.progress = 0f;
                cancelled++;
                if (mod.controller != null) {
                    if ("move".equals(result.kind)) mod.controller.target = null;
                    if ("attack".equals(result.kind)) {
                        mod.controller.attackEntity = null;
                        mod.controller.attackPosition = null;
                        if (mod.assistant != null) {
                            mod.assistant.controlWeapons(false);
                            mod.assistant.isShooting = false;
                        }
                    }
                    if ("follow".equals(result.kind)) mod.controller.followTarget = null;
                    if ("repair".equals(result.kind)) {
                        mod.controller.repairTarget = null;
                        if (mod.assistant != null) {
                            mod.assistant.controlWeapons(false);
                            mod.assistant.isShooting = false;
                        }
                    }
                    if ("mine".equals(result.kind)) {
                        if (mod.assistant != null) mod.assistant.mineTile = null;
                    }
                    if ("build".equals(result.kind) || "deconstruct".equals(result.kind)) {
                        if (mod.assistant != null) mod.assistant.clearBuilding();
                    }
                }
            }
        }
        if (opId.isEmpty()) {
            if (mod.assistant != null) {
                mod.assistant.clearBuilding();
                mod.assistant.mineTile = null;
                mod.assistant.controlWeapons(false);
                mod.assistant.isShooting = false;
            }
            if (mod.controller != null) {
                mod.controller.target = null;
                mod.controller.attackEntity = null;
                mod.controller.attackPosition = null;
                mod.controller.followTarget = null;
                mod.controller.repairTarget = null;
            }
            mod.clearControlledBuildingTargets();
        }
        mod.reply(command, Jval.newObject().put("cancelled", cancelled).put("opId", opId));
    }

    void handleAttack(ProbeMod.Command command, Jval request, String op) {
        if (mod.controllingBuilding) {
            mod.controlBuildingAttack(command, request);
            return;
        }
        if (!requireLiveAssistant(command)) return;
        if (mod.assistant.type.weapons.isEmpty()) {
            mod.replyError(command, "cannot_attack", "Assistant body has no weapons");
            return;
        }
        Jval target = request.get("target");
        Unit targetUnit = null;
        Building targetBuilding = null;
        Position position = null;
        Teamc entity = null;
        String kind = "";
        if (target == null || !target.isObject()) {
            mod.replyError(command, "bad_request", "Missing target");
            return;
        }
        if (target.get("unitId") != null) {
            targetUnit = mod.findUnit(target);
            if (targetUnit == null) {
                mod.replyError(command, "unit_not_found", "Target unit not found");
                return;
            }
            if (targetUnit.team == mod.assistant.team) {
                mod.replyError(command, "wrong_team", "Refusing to attack a unit on the assistant's team");
                return;
            }
            position = targetUnit;
            entity = targetUnit;
            kind = "unit";
        } else if (target.get("buildingId") != null) {
            targetBuilding = mod.findBuilding(target);
            if (targetBuilding == null) {
                mod.replyError(command, "building_not_found", "Target building not found");
                return;
            }
            if (targetBuilding.team == mod.assistant.team) {
                mod.replyError(command, "wrong_team", "Refusing to attack a building on the assistant's team");
                return;
            }
            position = targetBuilding;
            entity = targetBuilding;
            kind = "building";
        } else if (target.get("x") != null && target.get("y") != null) {
            if (!target.get("x").isNumber() || !target.get("y").isNumber()) {
                mod.replyError(command, "bad_request", "Target x/y must be numeric");
                return;
            }
            float txTile = target.get("x").asFloat();
            float tyTile = target.get("y").asFloat();
            float tx = ProbeMod.worldOf(txTile);
            float ty = ProbeMod.worldOf(tyTile);
            if (Float.isNaN(txTile) || Float.isNaN(tyTile) || Float.isInfinite(txTile) || Float.isInfinite(tyTile)
                    || !Vars.world.tiles.in(World.toTile(tx), World.toTile(ty))) {
                mod.replyError(command, "out_of_bounds", "Target is outside the map");
                return;
            }
            position = new Vec2(tx, ty);
            kind = "position";
        } else {
            mod.replyError(command, "bad_request", "Target must contain unitId, buildingId, or x/y");
            return;
        }
        mod.supersedeOps("move", "attack", "follow", "repair");
        mod.controller.target = null;
        mod.controller.followTarget = null;
        mod.controller.repairTarget = null;
        mod.controller.attackEntity = entity;
        mod.controller.attackPosition = new Vec2(position.getX(), position.getY());
        ProbeMod.Op result = mod.newOp("attack");
        result.status = "running";
        int durationTicks = Math.max(1, Math.min(1200, request.getInt("durationTicks", 180)));
        if ("position".equals(kind)) {
            result.attackDurationTicks = durationTicks;
            result.attackInRangeStartTick = -1;
        }
        int timeoutTicks = Math.max(0, Math.min(1200, request.getInt("timeoutTicks", 0)));
        if (timeoutTicks > 0) result.timeoutTick = Vars.state.tick + timeoutTicks;
        result.targetUnit = targetUnit;
        result.targetBuilding = targetBuilding;
        result.targetPosition = new Vec2(position.getX(), position.getY());
        result.data = Jval.newObject()
                .put("kind", kind)
                .put("unitId", targetUnit == null ? -1 : targetUnit.id)
                .put("buildingId", targetBuilding == null ? -1 : targetBuilding.id)
                .put("x", ProbeMod.tileOf(position.getX()))
                .put("y", ProbeMod.tileOf(position.getY()));
        if ("position".equals(kind)) result.data.put("durationTicks", durationTicks);
        mod.reply(command, result.toJson());
    }

    void handleFollow(ProbeMod.Command command, Jval request, String op) {
        if (!requireLiveAssistant(command)) return;
        Unit targetUnit = mod.findUnit(request);
        if (targetUnit == null || targetUnit.dead) {
            mod.replyError(command, "unit_not_found", "Target unit not found");
            return;
        }
        mod.supersedeOps("move", "attack", "follow", "repair");
        mod.controller.target = null;
        mod.controller.attackEntity = null;
        mod.controller.attackPosition = null;
        mod.controller.repairTarget = null;
        mod.assistant.controlWeapons(false);
        mod.assistant.isShooting = false;
        mod.controller.followTarget = targetUnit;
        mod.controller.followDistance = ProbeMod.worldOf(request.getFloat("distance", 6f));
        ProbeMod.Op result = mod.newOp("follow");
        result.status = "running";
        int timeoutTicks = Math.max(0, Math.min(1200, request.getInt("timeoutTicks", 0)));
        if (timeoutTicks > 0) result.timeoutTick = Vars.state.tick + timeoutTicks;
        result.targetUnit = targetUnit;
        result.data = Jval.newObject().put("unitId", targetUnit.id);
        mod.reply(command, result.toJson());
    }

    void handleMine(ProbeMod.Command command, Jval request, String op) {
        if (!requireLiveAssistant(command)) return;
        int x = request.getInt("x", Integer.MIN_VALUE);
        int y = request.getInt("y", Integer.MIN_VALUE);
        Tile tile = Vars.world.tiles.in(x, y) ? Vars.world.tile(x, y) : null;
        if (tile == null) {
            mod.replyError(command, "out_of_bounds", "Tile is outside the map");
            return;
        }
        Item drop = tile.drop();
        if (drop == null || !mod.assistant.canMine(drop)) {
            mod.replyError(command, "not_mineable", "Tile has no mineable item for this body");
            return;
        }
        double mineDistance = Math.hypot(tile.worldx() - mod.assistant.x, tile.worldy() - mod.assistant.y);
        if (mineDistance > mod.assistant.type.mineRange) {
            float distTiles = ProbeMod.tileOf((float) mineDistance);
            float maxTiles = ProbeMod.tileOf(mod.assistant.type.mineRange);
            mod.replyErrorWithDetail(command, "out_of_range",
                    String.format("Tile is outside mineRange (distance %.2f tiles, max %.2f tiles)", distTiles, maxTiles),
                    Jval.newObject().put("distanceTiles", distTiles).put("maxRangeTiles", maxTiles));
            return;
        }
        int targetAmount = Math.max(1, request.getInt("untilAmount", 1));
        boolean untilFull = request.getBool("untilFull", false);
        Jval until = request.get("until");
        if (until != null && !until.isNull()) {
            if (!until.isObject()) {
                mod.replyError(command, "bad_request", "mine.until must be an object");
                return;
            }
            String untilItem = until.getString("item", "");
            if (!untilItem.isEmpty() && !untilItem.equals(drop.name)) {
                mod.replyError(command, "bad_request", "mine.until.item does not match the tile's drop");
                return;
            }
            targetAmount = Math.max(1, until.getInt("amount", 1));
        }
        int startAmount = (mod.assistant.stack != null && mod.assistant.stack.item == drop)
                ? mod.assistant.stack.amount : 0;
        if (untilFull && mod.assistant.stack != null && mod.assistant.stack.item == drop
                && mod.assistant.stack.amount >= mod.assistant.type.itemCapacity) {
            ProbeMod.Op doneOp = mod.newOp("mine");
            doneOp.status = "done";
            doneOp.progress = 1f;
            doneOp.data = Jval.newObject()
                    .put("x", x)
                    .put("y", y)
                    .put("item", drop.name)
                    .put("amount", 0)
                    .put("until", "full")
                    .put("alreadyFull", true);
            mod.reply(command, doneOp.toJson());
            return;
        }
        mod.supersedeOps("move", "attack", "follow", "mine", "repair");
        mod.controller.target = null;
        mod.controller.attackEntity = null;
        mod.controller.attackPosition = null;
        mod.controller.followTarget = null;
        mod.controller.repairTarget = null;
        mod.assistant.controlWeapons(false);
        mod.assistant.isShooting = false;
        mod.assistant.mineTile = tile;
        mod.assistant.mineTimer = 0f;
        ProbeMod.Op result = mod.newOp("mine");
        result.status = "running";
        result.mineStartAmount = startAmount;
        result.mineItem = drop;
        result.mineTile = tile;
        result.mineTargetAmount = targetAmount;
        result.mineUntilFull = untilFull;
        int timeoutTicks = Math.max(0, Math.min(1200, request.getInt("timeoutTicks", 0)));
        if (timeoutTicks > 0) result.timeoutTick = Vars.state.tick + timeoutTicks;
        result.data = Jval.newObject()
                .put("x", x)
                .put("y", y)
                .put("item", drop.name);
        if (result.mineUntilFull) result.data.put("until", "full");
        else result.data.put("until", result.mineTargetAmount);
        mod.reply(command, result.toJson());
    }

    void handleMoveTo(ProbeMod.Command command, Jval request, String op) {
        if (request.get("x") == null || !request.get("x").isNumber()
                || request.get("y") == null || !request.get("y").isNumber()) {
            mod.replyError(command, "bad_request", "Missing numeric x/y");
            return;
        }
        float xTile = request.get("x").asFloat();
        float yTile = request.get("y").asFloat();
        float arriveRadius = ProbeMod.worldOf(request.getFloat("arriveRadius", 1f));
        if (Float.isNaN(xTile) || Float.isNaN(yTile)) {
            mod.replyError(command, "bad_request", "Missing x/y");
            return;
        }
        float x = ProbeMod.worldOf(xTile);
        float y = ProbeMod.worldOf(yTile);
        if (Float.isInfinite(xTile) || Float.isInfinite(yTile) ||
                !Vars.world.tiles.in(World.toTile(x), World.toTile(y))) {
            mod.replyError(command, "out_of_bounds", "Target is outside the map");
            return;
        }
        if (!requireLiveAssistant(command)) return;
        if (!mod.assistant.type.flying) {
            Tile targetTile = Vars.world.tile(World.toTile(x), World.toTile(y));
            if (targetTile == null || targetTile.solid()) {
                mod.replyError(command, "unreachable", "Target tile is solid for a ground unit");
                return;
            }
        }

        mod.supersedeOps("move", "attack", "follow", "repair");
        mod.controller.attackEntity = null;
        mod.controller.attackPosition = null;
        mod.controller.followTarget = null;
        mod.controller.repairTarget = null;
        mod.assistant.controlWeapons(false);
        mod.assistant.isShooting = false;

        ProbeMod.Op result = mod.newOp("move");
        result.arriveRadius = arriveRadius;
        result.moveTarget = new Vec2(x, y);
        result.startDistance = (float) Math.hypot(x - mod.assistant.x, y - mod.assistant.y);
        int timeoutTicks = Math.max(0, Math.min(1200, request.getInt("timeoutTicks", 0)));
        if (timeoutTicks > 0) result.timeoutTick = Vars.state.tick + timeoutTicks;
        result.status = "running";
        mod.controller.target = new Vec2(x, y);
        mod.reply(command, result.toJson());
    }
}
