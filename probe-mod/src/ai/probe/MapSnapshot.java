package ai.probe;

// SPDX-License-Identifier: GPL-3.0-only

import arc.util.serialization.Jval;
import mindustry.Vars;
import mindustry.type.Item;
import mindustry.world.Block;
import mindustry.world.blocks.environment.Floor;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Immutable raw map snapshot (raw-v1 and raw-v2 encodings).
 *
 * <p>Pure data + codec: capture happens in ProbeMod; this class only stores the
 * layer arrays, slices them into chunks, and builds manifests.
 */
final class MapSnapshot {
    static final int CHUNK_SIZE = 32;
    final long revision;
    final int width;
    final int height;
    final short[] blocks;
    final short[] teams;
    final short[] drops;
    final short[] solids;
    // raw-v2 / raw-v3 layers; raw-v1 accessors keep using the original arrays.
    final short[] floors;
    final short[] overlays;
    final short[] rotations;
    final short[] flags;
    final short[] constructionTargets;
    final boolean fog;

    MapSnapshot(long revision, int width, int height, boolean fog, short[] blocks, short[] teams, short[] drops, short[] solids,
                short[] floors, short[] overlays, short[] rotations, short[] flags, short[] constructionTargets) {
        this.revision = revision;
        this.width = width;
        this.height = height;
        this.fog = fog;
        this.blocks = blocks;
        this.teams = teams;
        this.drops = drops;
        this.solids = solids;
        this.floors = floors;
        this.overlays = overlays;
        this.rotations = rotations;
        this.flags = flags;
        this.constructionTargets = constructionTargets;
    }

    byte[] toBytes() {
        ByteBuffer buffer = ByteBuffer.allocate(16 + width * height * 8).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put((byte) 'M').put((byte) 'N').put((byte) 'D').put((byte) '1');
        buffer.putInt(width);
        buffer.putInt(height);
        buffer.putInt(4);
        for (short value : blocks) buffer.putShort(value);
        for (short value : teams) buffer.putShort(value);
        for (short value : drops) buffer.putShort(value);
        for (short value : solids) buffer.putShort(value);
        return buffer.array();
    }

    byte[] toBytesV2() {
        int cells = width * height;
        ByteBuffer buffer = ByteBuffer.allocate(16 + cells * 12).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put((byte) 'M').put((byte) 'N').put((byte) 'D').put((byte) '2');
        buffer.putInt(width).putInt(height).putInt(6);
        for (short value : floors) buffer.putShort(value);
        for (short value : overlays) buffer.putShort(value);
        for (short value : blocks) buffer.putShort(value);
        for (short value : teams) buffer.putShort(value);
        for (short value : flags) buffer.putShort(value);
        for (short value : constructionTargets) buffer.putShort(value);
        return buffer.array();
    }

    byte[] chunkBytesV2(int cx, int cy) {
        int startX = cx * CHUNK_SIZE;
        int startY = cy * CHUNK_SIZE;
        if (startX < 0 || startY < 0 || startX >= width || startY >= height) return null;
        int chunkWidth = Math.min(CHUNK_SIZE, width - startX);
        int chunkHeight = Math.min(CHUNK_SIZE, height - startY);
        int cells = chunkWidth * chunkHeight;
        ByteBuffer buffer = ByteBuffer.allocate(24 + cells * 12).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put((byte) 'M').put((byte) 'N').put((byte) 'C').put((byte) '2');
        buffer.putInt(cx).putInt(cy).putInt(chunkWidth).putInt(chunkHeight).putInt(6);
        short[][] layers = {floors, overlays, blocks, teams, flags, constructionTargets};
        for (short[] layer : layers) {
            for (int y = 0; y < chunkHeight; y++) {
                for (int x = 0; x < chunkWidth; x++) {
                    buffer.putShort(layer[(startY + y) * width + startX + x]);
                }
            }
        }
        return buffer.array();
    }

    byte[] toBytesV3() {
        int cells = width * height;
        ByteBuffer buffer = ByteBuffer.allocate(16 + cells * 14).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put((byte) 'M').put((byte) 'N').put((byte) 'D').put((byte) '3');
        buffer.putInt(width).putInt(height).putInt(7);
        for (short value : floors) buffer.putShort(value);
        for (short value : overlays) buffer.putShort(value);
        for (short value : blocks) buffer.putShort(value);
        for (short value : teams) buffer.putShort(value);
        for (short value : rotations) buffer.putShort(value);
        for (short value : flags) buffer.putShort(value);
        for (short value : constructionTargets) buffer.putShort(value);
        return buffer.array();
    }

    byte[] chunkBytesV3(int cx, int cy) {
        int startX = cx * CHUNK_SIZE;
        int startY = cy * CHUNK_SIZE;
        if (startX < 0 || startY < 0 || startX >= width || startY >= height) return null;
        int chunkWidth = Math.min(CHUNK_SIZE, width - startX);
        int chunkHeight = Math.min(CHUNK_SIZE, height - startY);
        int cells = chunkWidth * chunkHeight;
        ByteBuffer buffer = ByteBuffer.allocate(24 + cells * 14).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put((byte) 'M').put((byte) 'N').put((byte) 'C').put((byte) '3');
        buffer.putInt(cx).putInt(cy).putInt(chunkWidth).putInt(chunkHeight).putInt(7);
        short[][] layers = {floors, overlays, blocks, teams, rotations, flags, constructionTargets};
        for (short[] layer : layers) {
            for (int y = 0; y < chunkHeight; y++) {
                for (int x = 0; x < chunkWidth; x++) {
                    buffer.putShort(layer[(startY + y) * width + startX + x]);
                }
            }
        }
        return buffer.array();
    }

    Jval manifestV3(String baseUrl) {
        Jval blocksMap = Jval.newObject();
        Jval floorsMap = Jval.newObject();
        Jval overlaysMap = Jval.newObject();
        Jval floorMeta = Jval.newObject();
        Jval blockMeta = Jval.newObject();
        for (Block block : Vars.content.blocks()) {
            blocksMap.put(block.name, block.id);
            blockMeta.put(String.valueOf(block.id), Jval.newObject()
                    .put("name", block.name)
                    .put("size", block.size)
                    .put("solid", block.solid)
                    .put("role", ProbeMod.blockRoleStatic(block))
                    .put("category", block.category == null ? "" : block.category.name())
                    .put("breakable", block.breakable)
                    .put("floating", block.floating));
            if (block instanceof Floor floor) {
                floorsMap.put(floor.name, floor.id);
                overlaysMap.put(floor.name, floor.id);
                floorMeta.put(String.valueOf(floor.id), ProbeMod.floorMetaJson(floor));
            }
        }
        return Jval.newObject()
                .put("ref", "obs://map/rev/" + revision)
                .put("revision", revision)
                .put("kind", "map")
                .put("format", "raw-v3")
                .put("fog", fog)
                .put("visibility", "assistant-team")
                .put("schema", Jval.newObject()
                        .put("width", width)
                        .put("height", height)
                        .put("layers", Jval.newArray()
                                .add("floor_id").add("overlay_id").add("block_id")
                                .add("team").add("rotation").add("flags").add("construction_target_id"))
                        .put("dtype", "int16-le")
                        .put("coord", "tile")
                        .put("rotation", "-1=none/hidden; 0=east, 1=north, 2=west, 3=south")
                        .put("flags", "bit0=solid, bit1=passable, bit2=synthetic, bit3=breakable, bit4=construction, bit5=discovered; hidden/undiscovered layers are zero (rotation=-1)")
                        .put("construction_target_id", "0=none; target block id for build1/build2 otherwise")
                        .put("blocks", blocksMap)
                        .put("floorIds", floorsMap)
                        .put("overlayIds", overlaysMap)
                        .put("floorMeta", floorMeta)
                        .put("blockMeta", blockMeta)
                        .put("chunkSize", CHUNK_SIZE))
                .put("bytes", 16 + width * height * 14)
                .put("endpoints", Jval.newObject()
                        .put("manifest", baseUrl + "/manifest/" + revision + "?format=raw-v3")
                        .put("map", baseUrl + "/map/" + revision + "?format=raw-v3")
                        .put("buildings", baseUrl + "/buildings/latest")
                        .put("units", baseUrl + "/units/latest")
                        .put("content", baseUrl + "/content")
                        .put("events", baseUrl + "/events/latest"))
                .put("access", Jval.newObject()
                        .put("mode", "http-readonly")
                        .put("baseUrl", baseUrl)
                        .put("readOnly", true)
                        .put("expires", System.currentTimeMillis() + 3600000L));
    }

    Jval manifestV2(String baseUrl) {
        Jval blocksMap = Jval.newObject();
        Jval floorsMap = Jval.newObject();
        Jval overlaysMap = Jval.newObject();
        for (Block block : Vars.content.blocks()) {
            blocksMap.put(block.name, block.id);
            if (block instanceof Floor floor) {
                floorsMap.put(floor.name, floor.id);
                overlaysMap.put(floor.name, floor.id);
            }
        }
        return Jval.newObject()
                .put("ref", "obs://map/rev/" + revision)
                .put("revision", revision)
                .put("kind", "map")
                .put("format", "raw-v2")
                .put("fog", fog)
                .put("visibility", "assistant-team")
                .put("schema", Jval.newObject()
                        .put("width", width)
                        .put("height", height)
                        .put("layers", Jval.newArray()
                                .add("floor_id").add("overlay_id").add("block_id")
                                .add("team").add("flags").add("construction_target_id"))
                        .put("dtype", "int16-le")
                        .put("coord", "tile")
                        .put("flags", "bit0=solid, bit1=passable, bit2=synthetic, bit3=breakable, bit4=construction, bit5=discovered; hidden/undiscovered layers are zero")
                        .put("construction_target_id", "0=none; target block id for build1/build2 otherwise")
                        .put("blocks", blocksMap)
                        .put("floorIds", floorsMap)
                        .put("overlayIds", overlaysMap)
                        .put("chunkSize", CHUNK_SIZE))
                .put("bytes", 16 + width * height * 12)
                .put("access", Jval.newObject()
                        .put("mode", "http-readonly")
                        .put("baseUrl", baseUrl)
                        .put("readOnly", true)
                        .put("expires", System.currentTimeMillis() + 3600000L));
    }

    byte[] chunkBytes(int cx, int cy) {
        int startX = cx * CHUNK_SIZE;
        int startY = cy * CHUNK_SIZE;
        if (startX < 0 || startY < 0 || startX >= width || startY >= height) return null;
        int chunkWidth = Math.min(CHUNK_SIZE, width - startX);
        int chunkHeight = Math.min(CHUNK_SIZE, height - startY);
        int cells = chunkWidth * chunkHeight;
        ByteBuffer buffer = ByteBuffer.allocate(24 + cells * 8).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put((byte) 'M').put((byte) 'N').put((byte) 'C').put((byte) '1');
        buffer.putInt(cx);
        buffer.putInt(cy);
        buffer.putInt(chunkWidth);
        buffer.putInt(chunkHeight);
        buffer.putInt(4);
        for (int y = 0; y < chunkHeight; y++) {
            for (int x = 0; x < chunkWidth; x++) {
                buffer.putShort(blocks[(startY + y) * width + startX + x]);
            }
        }
        for (int y = 0; y < chunkHeight; y++) {
            for (int x = 0; x < chunkWidth; x++) {
                buffer.putShort(teams[(startY + y) * width + startX + x]);
            }
        }
        for (int y = 0; y < chunkHeight; y++) {
            for (int x = 0; x < chunkWidth; x++) {
                buffer.putShort(drops[(startY + y) * width + startX + x]);
            }
        }
        for (int y = 0; y < chunkHeight; y++) {
            for (int x = 0; x < chunkWidth; x++) {
                buffer.putShort(solids[(startY + y) * width + startX + x]);
            }
        }
        return buffer.array();
    }

    Jval manifest(String baseUrl) {
        Jval items = Jval.newObject();
        Jval dropIds = Jval.newObject();
        Jval blocks = Jval.newObject();
        for (Item item : Vars.content.items()) {
            items.put(item.name, item.id);
            dropIds.put(item.name, item.id + 1);
        }
        for (Block block : Vars.content.blocks()) {
            blocks.put(block.name, block.id);
        }
        return Jval.newObject()
                .put("ref", "obs://map/rev/" + revision)
                .put("revision", revision)
                .put("kind", "map")
                .put("format", "raw-v1")
                .put("fog", fog)
                .put("visibility", "assistant-team")
                .put("schema", Jval.newObject()
                        .put("width", width)
                        .put("height", height)
                        .put("layers", Jval.newArray().add("block_id").add("team").add("drop_id").add("solid"))
                        .put("dtype", "int16-le")
                        .put("coord", "tile")
                        .put("drop_id", "0=none, item.id+1 otherwise; see dropIds")
                        .put("items", items)
                        .put("dropIds", dropIds)
                        .put("blocks", blocks)
                        .put("chunkSize", CHUNK_SIZE))
                .put("bytes", 16 + width * height * 8)
                .put("access", Jval.newObject()
                        .put("mode", "http-readonly")
                        .put("baseUrl", baseUrl)
                        .put("readOnly", true)
                        .put("expires", System.currentTimeMillis() + 3600000L));
    }
}
