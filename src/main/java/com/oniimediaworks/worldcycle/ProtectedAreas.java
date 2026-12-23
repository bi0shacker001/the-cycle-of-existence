package com.oniimediaworks.worldcycle;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

final class ProtectedAreas {
    private final Path directory;
    private final ServerLevel level;
    private final Map<String, Box> boxes;
    private final Map<String, Terrain.Palette> published = new HashMap<>();

    ProtectedAreas(Path directory, Map<String,Box> boxes, ServerLevel level) throws IOException {
        this.directory = directory;
        this.level = level;
        this.boxes = boxes;
        for (var entry : boxes.entrySet()) {
            Box b = entry.getValue();
            if (b.y1() < level.getMinBuildHeight() || b.y2() >= level.getMaxBuildHeight()) {
                throw new IOException("Protected area outside build height: " + entry.getKey());
            }
            Path file = filename(entry.getKey(), "published");
            if (Files.exists(file)) published.put(entry.getKey(), read(file, entry.getKey(),b,level));
        }
    }

    private Path filename(String name,String kind) { return directory.resolve(name + "." + kind + ".nbt"); }

    boolean masked(BlockPos pos) { return wholeChunk(new net.minecraft.world.level.ChunkPos(pos).toLong()) || boxes.values().stream().anyMatch(box -> box.contains(pos)); }
    boolean wholeChunk(long key) { return CycleProtectionRuntime.protectedChunk(level,key); }

    BlockState baseline(BlockPos pos) {
        for (var entry : boxes.entrySet()) if (entry.getValue().contains(pos)) {
            var snapshot = published.get(entry.getKey());
            return snapshot == null ? null : snapshot.get(entry.getValue().index(pos));
        }
        return null;
    }

    private Box require(String name) throws IOException {
        Box box = boxes.get(name);
        if (box == null) throw new IOException("Unknown protected area: " + name);
        return box;
    }

    private Terrain.Palette read(Path path,String name,Box box,ServerLevel level) throws IOException {
        CompoundTag tag = NbtIo.readCompressed(path, NbtAccounter.create(32L * 1024 * 1024));
        if (tag.getInt("format") != 1 || tag.getLong("seed") != level.getSeed() ||
            !tag.getString("area").equals(name) || !Arrays.equals(box.coordinates(),tag.getIntArray("bounds"))) {
            throw new IOException("Protected snapshot provenance/bounds mismatch: " + name);
        }
        return new Terrain.Palette(level,tag.getList("palette",Tag.TAG_COMPOUND),tag.getLongArray("data"),(int)box.volume(),true);
    }

    void capture(String name,ServerLevel level) throws IOException {
        Box b = require(name);
        var cache = level.getChunkSource();
        for (int cz=b.z1()>>4;cz<=b.z2()>>4;cz++) for (int cx=b.x1()>>4;cx<=b.x2()>>4;cx++) {
            if (cache.getChunkNow(cx,cz) == null) throw new IOException("All area chunks must already be loaded");
        }
        Map<BlockState,Integer> indices = new HashMap<>();
        ListTag palette = new ListTag();
        // Slot zero is a hole. Block entities are never captured, instantiated or rolled back here.
        palette.add(new CompoundTag());
        long[] data = new long[((int)b.volume() + 1) / 2];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y=b.y1();y<=b.y2();y++) for (int z=b.z1();z<=b.z2();z++) for (int x=b.x1();x<=b.x2();x++) {
            pos.set(x,y,z);
            LevelChunk chunk = cache.getChunkNow(x>>4,z>>4);
            BlockState state = chunk.getBlockState(pos);
            if (state.hasBlockEntity()) continue;
            int index = indices.computeIfAbsent(state, s -> { palette.add(NbtUtils.writeBlockState(s)); return palette.size()-1; });
            int offset = b.index(pos);
            data[offset / 2] |= (long)index << ((offset & 1)*32);
        }
        CompoundTag tag = new CompoundTag();
        tag.putInt("format",1);
        tag.putLong("seed",level.getSeed());
        tag.putString("area", name);
        tag.putIntArray("bounds", b.coordinates());
        tag.put("palette", palette);
        tag.putLongArray("data", data);
        Path tmp = Files.createTempFile(directory, name + ".", ".tmp");
        try {
            NbtIo.writeCompressed(tag,tmp);
            try (var file = FileChannel.open(tmp, StandardOpenOption.WRITE)) { file.force(true); }
            Files.move(tmp,filename(name,"draft"),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            syncDirectory();
        } finally { Files.deleteIfExists(tmp); }
    }

    void publish(String name,ServerLevel level) throws IOException {
        Box b = require(name);
        Path draft = filename(name,"draft");
        var snapshot = read(draft,name,b,level);
        Files.move(draft,filename(name,"published"),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        syncDirectory();
        published.put(name,snapshot);
    }

    // Target host is Linux, where the directory itself can be forced after atomic rename.
    private void syncDirectory() throws IOException {
        try (var channel = FileChannel.open(directory,StandardOpenOption.READ)) { channel.force(true); }
    }
}
