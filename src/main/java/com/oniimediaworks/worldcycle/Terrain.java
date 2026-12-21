package com.oniimediaworks.worldcycle;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.zip.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

final class Terrain {
    private static final int DATA_VERSION = 3955;
    private static final int MAX_NBT = 32 * 1024 * 1024;
    private final Path root, liveRegion;

    Terrain(Path donor, Path live, long seed, String levelHash) throws Exception {
        root = donor.toRealPath();
        Path actualLive = live.toRealPath();
        liveRegion = actualLive.resolve("region");
        Path donorRegion = root.resolve("region");
        if (root.startsWith(actualLive) || actualLive.startsWith(root) || Files.isSymbolicLink(donorRegion) ||
            (Files.exists(liveRegion) && Files.isSameFile(donorRegion,liveRegion))) {
            throw new IOException("Donor must be a separate generated world with distinct region storage");
        }
        Path levelDat = root.resolve("level.dat");
        if (!levelHash.matches("[a-f0-9]{64}") || Files.size(levelDat) > MAX_NBT ||
            !HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(levelDat))).equals(levelHash)) {
            throw new IOException("Donor level.dat is not pinned or changed");
        }
        CompoundTag data = NbtIo.readCompressed(levelDat, NbtAccounter.create(MAX_NBT)).getCompound("Data");
        CompoundTag generator = data.getCompound("WorldGenSettings");
        if (data.getInt("DataVersion") != DATA_VERSION || !generator.contains("seed", Tag.TAG_LONG) ||
            generator.getLong("seed") != seed) throw new IOException("Donor world version or seed does not match");
        CompoundTag liveData = NbtIo.readCompressed(actualLive.resolve("level.dat"), NbtAccounter.create(MAX_NBT)).getCompound("Data");
        CompoundTag donorOverworld = generator.getCompound("dimensions").getCompound("minecraft:overworld");
        CompoundTag liveOverworld = liveData.getCompound("WorldGenSettings").getCompound("dimensions").getCompound("minecraft:overworld");
        if (donorOverworld.isEmpty() || !donorOverworld.equals(liveOverworld) ||
            !data.getCompound("DataPacks").getList("Enabled",Tag.TAG_STRING)
                 .equals(liveData.getCompound("DataPacks").getList("Enabled",Tag.TAG_STRING))) {
            throw new IOException("Donor and live Overworld generator settings/enabled datapacks differ");
        }
        if (!Files.isDirectory(root.resolve("region"))) throw new IOException("Donor has no region directory");
    }

    CompoundTag read(int cx, int cz) throws IOException {
        Path region = root.resolve("region");
        Path path = region.resolve("r." + (cx >> 5) + "." + (cz >> 5) + ".mca");
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("No donor region at " + cx + "," + cz);
        Path liveFile = liveRegion.resolve(path.getFileName());
        if (Files.exists(liveFile) && Files.isSameFile(path,liveFile)) throw new IOException("Donor region is linked to live terrain");
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(),"r")) {
            file.seek((((cz & 31) * 32) + (cx & 31)) * 4L);
            int location = file.readInt();
            int sectors = location & 255;
            int offset = location >>> 8;
            if (offset < 2 || sectors == 0 || (offset + (long) sectors) * 4096 > file.length()) {
                throw new IOException("Donor chunk absent or corrupt at " + cx + "," + cz);
            }
            file.seek(offset * 4096L);
            int length = file.readInt();
            if (length < 1 || length > sectors * 4096 - 4) throw new IOException("Invalid donor chunk length");
            int codec = file.readUnsignedByte();
            byte[] payload;
            if ((codec & 128) != 0) {
                Path external = region.resolve("c." + cx + "." + cz + ".mcc");
                if (!Files.isRegularFile(external, LinkOption.NOFOLLOW_LINKS) || Files.size(external) > MAX_NBT) {
                    throw new IOException("Invalid external donor chunk");
                }
                Path liveExternal = liveRegion.resolve(external.getFileName());
                if (Files.exists(liveExternal) && Files.isSameFile(external,liveExternal)) throw new IOException("External donor chunk is linked to live terrain");
                payload = Files.readAllBytes(external);
            } else {
                payload = new byte[length - 1];
                file.readFully(payload);
            }
            InputStream in = new ByteArrayInputStream(payload);
            if ((codec & 127) == 1) in = new GZIPInputStream(in);
            else if ((codec & 127) == 2) in = new InflaterInputStream(in);
            else if ((codec & 127) != 3) throw new IOException("Unsupported donor compression codec");
            try (DataInputStream stream = new DataInputStream(in)) {
                CompoundTag chunk = NbtIo.read(stream, NbtAccounter.create(MAX_NBT));
                if (chunk == null || chunk.getInt("DataVersion") != DATA_VERSION ||
                    !("minecraft:full".equals(chunk.getString("Status")) || "full".equals(chunk.getString("Status"))) ||
                    chunk.getInt("xPos") != cx || chunk.getInt("zPos") != cz ||
                    !chunk.contains("sections", Tag.TAG_LIST)) {
                    throw new IOException("Donor chunk wrong version, position, or not fully generated");
                }
                return chunk;
            }
        }
    }

    static final class Palette {
        private final BlockState[] states;
        private final long[] data;
        private final int stride, bits, mask;

        Palette(ServerLevel level, ListTag tags, long[] data, int size, boolean allowMasks) throws IOException {
            if (tags.isEmpty() || tags.size() > size + (allowMasks ? 1 : 0)) throw new IOException("Invalid state palette size");
            states = new BlockState[tags.size()];
            for (int i = 0; i < states.length; i++) {
                CompoundTag tag = tags.getCompound(i);
                if (allowMasks && tag.isEmpty()) continue;
                states[i] = NbtUtils.readBlockState(level.registryAccess().lookupOrThrow(Registries.BLOCK), tag);
                if (!NbtUtils.writeBlockState(states[i]).equals(tag)) throw new IOException("Unrecognized or noncanonical block state: " + tag);
            }
            int needed = Math.max(1, 32 - Integer.numberOfLeadingZeros(states.length - 1));
            bits = allowMasks ? 32 : Math.max(4, needed);
            stride = 64 / bits;
            mask = bits == 32 ? -1 : (1 << bits) - 1;
            this.data = data;
            if ((!allowMasks && states.length == 1 && data.length == 0)) return;
            if (data.length != (size + stride - 1) / stride) throw new IOException("Malformed palette data length");
            for (int i = 0; i < size; i++) {
                int idx = paletteIndex(i);
                if (idx < 0 || idx >= states.length) throw new IOException("Invalid block state index");
            }
        }
        private int paletteIndex(int i) {
            if (data.length == 0) return 0;
            return (int)(data[i / stride] >>> ((i % stride) * bits)) & mask;
        }
        BlockState get(int i) { return states[paletteIndex(i)]; }
    }

    record ChunkImage(Map<Integer, Palette> sections, int bottomSection) {
        static ChunkImage decode(ServerLevel level, CompoundTag tag) throws IOException {
            int bottom = Math.floorDiv(level.getMinBuildHeight(),16), top = Math.floorDiv(level.getMaxBuildHeight()-1,16);
            // A mismatched dimension height is not a reason to fill omitted sections with air.
            if (!tag.contains("yPos",Tag.TAG_INT) || tag.getInt("yPos") != bottom) throw new IOException("Donor bottom section mismatch");
            Map<Integer, Palette> sections = new HashMap<>();
            for (Tag raw : tag.getList("sections",Tag.TAG_COMPOUND)) {
                CompoundTag sec = (CompoundTag)raw;
                int y = sec.getByte("Y");
                if (y < bottom || y > top) continue;
                if (!sec.contains("block_states",Tag.TAG_COMPOUND)) continue;
                CompoundTag states = sec.getCompound("block_states");
                if (sections.put(y, new Palette(level, states.getList("palette",Tag.TAG_COMPOUND), states.getLongArray("data"),4096,false)) != null)
                    throw new IOException("Duplicate donor section");
            }
            for (int y=bottom;y<=top;y++) if (!sections.containsKey(y)) {
                // Standard full saves serialize each build-height section with at least an air palette.
                throw new IOException("Incomplete donor chunk sections: " + y);
            }
            return new ChunkImage(Map.copyOf(sections), bottom);
        }
        BlockState get(BlockPos pos) {
            Palette section = sections.get(pos.getY() >> 4);
            return section == null ? Blocks.AIR.defaultBlockState() :
                section.get(((pos.getY() & 15) << 8) | ((pos.getZ() & 15) << 4) | (pos.getX() & 15));
        }
    }
}
