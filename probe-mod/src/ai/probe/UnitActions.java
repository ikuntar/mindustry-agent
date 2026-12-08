package ai.probe;

import arc.Events;
import arc.files.Fi;
import arc.Core;
import arc.scene.ui.CheckBox;
import arc.scene.ui.Label;
import arc.scene.ui.TextArea;
import arc.scene.ui.TextField;
import arc.math.Mathf;
import arc.math.geom.Geometry;
import arc.math.geom.Point2;
import arc.math.geom.Position;
import arc.math.geom.Vec2;
import arc.struct.Seq;
import arc.util.Log;
import arc.util.Time;
import arc.util.serialization.Jval;
import mindustry.Vars;
import mindustry.ai.UnitCommand;
import mindustry.ai.UnitStance;
import mindustry.ai.types.CommandAI;
import mindustry.entities.units.BuildPlan;
import mindustry.entities.units.UnitController;
import mindustry.game.EventType;
import mindustry.game.Gamemode;
import mindustry.game.Team;
import mindustry.game.Rules;
import mindustry.ctype.UnlockableContent;
import mindustry.content.Blocks;
import mindustry.content.TechTree;
import mindustry.gen.Building;
import mindustry.gen.BlockUnitc;
import mindustry.gen.Payloadc;
import mindustry.gen.Call;
import mindustry.gen.Groups;
import mindustry.gen.Teamc;
import mindustry.gen.Unit;
import mindustry.mod.Mod;
import mindustry.type.Item;
import mindustry.type.ItemStack;
import mindustry.type.Liquid;
import mindustry.logic.LAccess;
import mindustry.logic.Senseable;
import mindustry.type.LiquidStack;
import mindustry.type.PayloadStack;
import mindustry.type.SectorPreset;
import mindustry.type.UnitType;
import mindustry.type.Weapon;
import mindustry.entities.bullet.BulletType;
import mindustry.ui.dialogs.BaseDialog;
import mindustry.ui.dialogs.SettingsMenuDialog.SettingsTable;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.consumers.ConsumePower;
import mindustry.world.consumers.ConsumeItems;
import mindustry.world.consumers.ConsumeLiquids;
import mindustry.world.consumers.ConsumeLiquid;
import mindustry.world.blocks.power.PowerGenerator;
import mindustry.world.blocks.power.PowerNode;
import mindustry.world.blocks.distribution.Conveyor;
import mindustry.world.blocks.distribution.ItemBridge;
import mindustry.world.blocks.distribution.BufferedItemBridge;
import mindustry.world.blocks.defense.Wall;
import mindustry.world.blocks.defense.turrets.ItemTurret;
import mindustry.world.blocks.defense.turrets.LiquidTurret;
import mindustry.world.blocks.logic.LogicBlock;
import mindustry.world.blocks.production.BeamDrill;
import mindustry.world.blocks.production.BurstDrill;
import mindustry.world.blocks.production.Drill;
import mindustry.world.blocks.production.GenericCrafter;
import mindustry.world.blocks.production.Pump;
import mindustry.world.blocks.production.Separator;
import mindustry.world.blocks.production.WallCrafter;
import mindustry.core.World;
import mindustry.world.Tile;
import mindustry.world.blocks.ConstructBlock;
import mindustry.world.blocks.ControlBlock;
import mindustry.world.blocks.storage.CoreBlock;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustry.world.blocks.defense.turrets.Turret;
import mindustry.world.blocks.payloads.Payload;
import mindustry.world.blocks.payloads.UnitPayload;
import mindustry.world.blocks.power.PowerGraph;
import mindustry.world.blocks.payloads.BuildPayload;
import mindustry.world.blocks.units.UnitFactory;
import mindustry.world.blocks.units.Reconstructor;
import mindustry.world.blocks.units.UnitAssembler;
import mindustry.world.blocks.environment.Floor;
import mindustry.world.modules.ItemModule;
import ai.probe.http.HttpExchange;
import ai.probe.http.HttpServer;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Enumeration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;

/** Action handlers split out of the probe command dispatch. */
final class UnitActions {
    private final ProbeMod mod;

    UnitActions(ProbeMod mod) {
        this.mod = mod;
    }

    void handleCommandUnits(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        UnitCommand unitCommand = Vars.content.unitCommand(request.getString("command", ""));
        if (unitCommand == null) {
            mod.replyError(command, "bad_request", "Unknown unit command");
            return;
        }
        Jval ids = request.get("unitIds");
        if (ids == null || !ids.isArray()) {
            mod.replyError(command, "bad_request", "Missing unitIds");
            return;
        }
        Jval target = request.get("target");
        boolean queue = request.getBool("queue", false);
        Jval commanded = Jval.newArray();
        for (Jval idValue : ids.asArray()) {
            Unit unit = Groups.unit.getByID(idValue.asInt());
            if (unit == null || unit.dead) {
                mod.replyError(command, "unit_not_found", "Unit " + idValue.asInt() + " not found");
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
            if (!unit.type.allowCommand(unit, unitCommand)) {
                mod.replyError(command, "not_commandable", "Unit type does not allow command " + unitCommand.name);
                return;
            }
            commandAI.command(unitCommand);
            if (target != null && target.get("x") != null && target.get("y") != null) {
                Vec2 position = new Vec2(mod.worldOf(target.get("x").asFloat()), mod.worldOf(target.get("y").asFloat()));
                if (queue) {
                    commandAI.commandQueue(position);
                } else {
                    commandAI.commandPosition(position);
                }
            } else if (target != null && target.get("unitId") != null) {
                Unit targetUnit = Groups.unit.getByID(target.get("unitId").asInt());
                if (targetUnit == null || targetUnit.dead) {
                    mod.replyError(command, "target_not_found", "Target unit not found");
                    return;
                }
                commandAI.commandTarget(targetUnit);
            } else if (target != null && target.get("buildingId") != null) {
                Building targetBuilding = mod.findBuilding(target);
                if (targetBuilding == null || !targetBuilding.isValid()) {
                    mod.replyError(command, "target_not_found", "Target building not found");
                    return;
                }
                commandAI.commandTarget(targetBuilding);
            }
            commanded.add(unit.id);
        }
        mod.reply(command, Jval.newObject().put("commanded", commanded));
        return;
    }

    void handleBoost(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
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
        return;
    }

    void handlePickupPayload(ProbeMod.Command command, Jval request, String op) {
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
            accepted = payloadc.canPickup(targetUnit);
            kind = "unit";
            if (accepted) payloadc.pickup(targetUnit);
        } else {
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
        return;
    }

    void handleDropPayload(ProbeMod.Command command, Jval request, String op) {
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
        return;
    }

    void handleSetStance(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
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
        Jval changed = Jval.newArray();
        for (Jval idValue : ids.asArray()) {
            Unit unit = Groups.unit.getByID(idValue.asInt());
            if (unit == null || unit.dead) {
                mod.replyError(command, "unit_not_found", "Unit " + idValue.asInt() + " not found");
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
            commandAI.setStance(stance);
            changed.add(unit.id);
        }
        mod.reply(command, Jval.newObject().put("units", changed).put("stance", stance.name));
        return;
    }

    void handleStop(ProbeMod.Command command, Jval request, String op) {
        if (mod.controller != null) {
            mod.controller.target = null;
            mod.controller.attackEntity = null;
            mod.controller.attackPosition = null;
            mod.controller.followTarget = null;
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
            mod.assistant.isShooting = false;
        }
        mod.clearControlledBuildingTargets();
        mod.reply(command, Jval.newObject().put("stopped", true).put("cancelled", cancelled));
        return;
    }

    void handlePossess(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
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
        target.controller(mod.controller);
        mod.controller.unit(target);
        mod.controller.target = null;
        mod.controller.attackEntity = null;
        mod.controller.attackPosition = null;
        mod.controller.followTarget = null;
        mod.assistant = target;
        mod.homeBody = null;
        mod.possessing = true;
        if (oldHome != null) {
            Call.unitDespawn(oldHome);
        }
        mod.reply(command, Jval.newObject()
                .put("unitId", target.id)
                .put("type", target.type.name)
                .put("homeBodyRemoved", oldHome == null ? -1 : oldHome.id));
        return;
    }

    void handleControlBuilding(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        if (mod.controllingBuilding) {
            mod.replyError(command, "already_controlling_building", "Assistant is already controlling a building");
            return;
        }
        Building building = mod.findBuilding(request);
        if (building == null) {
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
        return;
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
        return;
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
        return;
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
        return;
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
                        if (mod.assistant != null) mod.assistant.isShooting = false;
                    }
                    if ("follow".equals(result.kind)) mod.controller.followTarget = null;
                    if ("mine".equals(result.kind)) {
                        if (mod.assistant != null) mod.assistant.mineTile = null;
                    }
                    if ("build".equals(result.kind) || "deconstruct".equals(result.kind) || "repair".equals(result.kind)) {
                        if (mod.assistant != null) mod.assistant.clearBuilding();
                    }
                }
            }
        }
        if (opId.isEmpty()) {
            if (mod.assistant != null) {
                mod.assistant.clearBuilding();
                mod.assistant.mineTile = null;
                mod.assistant.isShooting = false;
            }
            if (mod.controller != null) {
                mod.controller.target = null;
                mod.controller.attackEntity = null;
                mod.controller.attackPosition = null;
                mod.controller.followTarget = null;
            }
            mod.clearControlledBuildingTargets();
        }
        mod.reply(command, Jval.newObject().put("cancelled", cancelled).put("opId", opId));
        return;
    }

    void handleAttack(ProbeMod.Command command, Jval request, String op) {
        if (mod.controllingBuilding) {
            mod.controlBuildingAttack(command, request);
            return;
        }
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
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
        if (target == null) {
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
            float txTile = target.get("x").asFloat();
            float tyTile = target.get("y").asFloat();
            float tx = mod.worldOf(txTile);
            float ty = mod.worldOf(tyTile);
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
        mod.controller.target = null;
        mod.controller.followTarget = null;
        mod.controller.attackEntity = entity;
        mod.controller.attackPosition = new Vec2(position.getX(), position.getY());
        ProbeMod.Op result = mod.newOp("attack");
        result.status = "running";
        int timeoutTicks = Math.max(0, Math.min(1200, request.getInt("timeoutTicks", 0)));
        if (timeoutTicks > 0) result.timeoutTick = Vars.state.tick + timeoutTicks;
        result.targetUnit = targetUnit;
        result.targetBuilding = targetBuilding;
        result.targetPosition = new Vec2(position.getX(), position.getY());
        result.data = Jval.newObject()
                .put("kind", kind)
                .put("unitId", targetUnit == null ? -1 : targetUnit.id)
                .put("buildingId", targetBuilding == null ? -1 : targetBuilding.id)
                .put("x", mod.tileOf(position.getX()))
                .put("y", mod.tileOf(position.getY()));
        mod.reply(command, result.toJson());
        return;
    }

    void handleFollow(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        Unit targetUnit = mod.findUnit(request);
        if (targetUnit == null || targetUnit.dead) {
            mod.replyError(command, "unit_not_found", "Target unit not found");
            return;
        }
        mod.controller.attackEntity = null;
        mod.controller.attackPosition = null;
        mod.controller.followTarget = targetUnit;
        mod.controller.followDistance = mod.worldOf(request.getFloat("distance", 6f));
        ProbeMod.Op result = mod.newOp("follow");
        result.status = "running";
        int timeoutTicks = Math.max(0, Math.min(1200, request.getInt("timeoutTicks", 0)));
        if (timeoutTicks > 0) result.timeoutTick = Vars.state.tick + timeoutTicks;
        result.targetUnit = targetUnit;
        result.data = Jval.newObject().put("unitId", targetUnit.id);
        mod.reply(command, result.toJson());
        return;
    }

    void handleMine(ProbeMod.Command command, Jval request, String op) {
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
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
        if (Math.hypot(tile.worldx() - mod.assistant.x, tile.worldy() - mod.assistant.y) > mod.assistant.type.mineRange) {
            mod.replyError(command, "out_of_range", "Tile is outside mineRange");
            return;
        }
        mod.controller.target = null;
        mod.controller.attackEntity = null;
        mod.controller.attackPosition = null;
        mod.controller.followTarget = null;
        mod.assistant.mineTile = tile;
        mod.assistant.mineTimer = 0f;
        ProbeMod.Op result = mod.newOp("mine");
        result.status = "running";
        result.mineStartAmount = mod.assistant.stack == null ? 0 : mod.assistant.stack.amount;
        result.mineItem = drop;
        result.mineTile = tile;
        result.mineTargetAmount = Math.max(1, request.getInt("untilAmount", 1));
        result.mineUntilFull = request.getBool("untilFull", false);
        Jval until = request.get("until");
        if (until != null && until.isObject()) {
            String untilItem = until.getString("item", "");
            if (!untilItem.isEmpty() && !untilItem.equals(drop.name)) {
                mod.replyError(command, "bad_request", "mine.until.item does not match the tile's drop");
                return;
            }
            result.mineTargetAmount = Math.max(1, until.getInt("amount", 1));
        }
        int timeoutTicks = Math.max(0, Math.min(1200, request.getInt("timeoutTicks", 0)));
        if (timeoutTicks > 0) result.timeoutTick = Vars.state.tick + timeoutTicks;
        result.data = Jval.newObject()
                .put("x", x)
                .put("y", y)
                .put("item", drop.name);
        if (result.mineUntilFull) result.data.put("until", "full");
        else result.data.put("until", result.mineTargetAmount);
        mod.reply(command, result.toJson());
        return;
    }

    void handleMoveTo(ProbeMod.Command command, Jval request, String op) {
        float xTile = request.getFloat("x", Float.NaN);
        float yTile = request.getFloat("y", Float.NaN);
        float arriveRadius = mod.worldOf(request.getFloat("arriveRadius", 1f));
        if (Float.isNaN(xTile) || Float.isNaN(yTile)) {
            mod.replyError(command, "bad_request", "Missing x/y");
            return;
        }
        float x = mod.worldOf(xTile);
        float y = mod.worldOf(yTile);
        if (Float.isInfinite(xTile) || Float.isInfinite(yTile) ||
                !Vars.world.tiles.in(World.toTile(x), World.toTile(y))) {
            mod.replyError(command, "out_of_bounds", "Target is outside the map");
            return;
        }
        if (mod.assistant == null) {
            mod.replyError(command, "no_assistant", "Assistant is not spawned");
            return;
        }
        if (!mod.assistant.type.flying) {
            Tile targetTile = Vars.world.tile(World.toTile(x), World.toTile(y));
            if (targetTile == null || targetTile.solid()) {
                mod.replyError(command, "unreachable", "Target tile is solid for a ground unit");
                return;
            }
        }

        ProbeMod.Op result = mod.newOp("move");
        result.arriveRadius = arriveRadius;
        result.startDistance = (float) Math.hypot(x - mod.assistant.x, y - mod.assistant.y);
        int timeoutTicks = Math.max(0, Math.min(1200, request.getInt("timeoutTicks", 0)));
        if (timeoutTicks > 0) result.timeoutTick = Vars.state.tick + timeoutTicks;
        result.status = "running";
        mod.controller.target = new Vec2(x, y);
        mod.reply(command, result.toJson());
        return;
    }

}
