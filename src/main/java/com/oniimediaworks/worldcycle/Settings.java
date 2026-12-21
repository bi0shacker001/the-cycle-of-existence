package com.oniimediaworks.worldcycle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import net.minecraft.core.BlockPos;

record Settings(boolean enabled, long intervalMillis, int blocksPerTick, int chunksCheckedPerTick,
                int saveBatch, Path donor, String donorLevelSha256, Map<String, Box> boxes,
                boolean lethalCycle, int interactionTicks, CycleMode mode, long progressiveQuietMillis,
                int randomPercent, long randomSalt, int flashMaxWrites) {
    static Settings read(Path path) throws IOException {
        Properties p = new Properties();
        if (Files.exists(path)) try (var in = Files.newInputStream(path)) { p.load(in); }
        Map<String, Box> boxes = new TreeMap<>();
        for (String key : p.stringPropertyNames()) {
            if (!key.startsWith("protected.")) continue;
            String name = key.substring(10);
            if (!name.matches("[a-z0-9_-]{1,48}")) throw new IOException("Bad protected area ID: " + name);
            String[] coords = p.getProperty(key).trim().split("\\s*,\\s*");
            if (coords.length != 6) throw new IOException("Expected x1,y1,z1,x2,y2,z2 for " + key);
            int[] v = Arrays.stream(coords).mapToInt(Integer::parseInt).toArray();
            Box box = new Box(Math.min(v[0],v[3]), Math.min(v[1],v[4]), Math.min(v[2],v[5]),
                              Math.max(v[0],v[3]), Math.max(v[1],v[4]), Math.max(v[2],v[5]));
            if (box.volume() > 262144) throw new IOException("Protected area exceeds 262144 blocks: " + key);
            if (boxes.values().stream().anyMatch(box::overlaps)) throw new IOException("Overlapping protected areas");
            boxes.put(name, box);
        }
        if (boxes.size() > 64) throw new IOException("At most 64 protected areas");
        return new Settings(Boolean.parseBoolean(p.getProperty("enabled","false")),
            bounded(p,"intervalMinutes","1440",1,525600)*60000L,
            bounded(p,"blocksPerTick","4096",1,16384),
            bounded(p,"chunksCheckedPerTick","128",1,2048),
            bounded(p,"flushAfterChunks","8",0,512),
            Path.of(p.getProperty("donorWorld","worldcycle-donor")).toAbsolutePath().normalize(),
            p.getProperty("donorLevelSha256","").trim().toLowerCase(Locale.ROOT),
            Collections.unmodifiableMap(boxes), Boolean.parseBoolean(p.getProperty("lethalCycle","false")),
            bounded(p,"lethalUseWindowTicks","2",1,10),
            CycleMode.parse(p.getProperty("mode","protective")),
            bounded(p,"progressiveQuietMinutes","15",1,525600)*60000L,
            bounded(p,"randomCyclicPercent","20",0,100),
            Long.parseLong(p.getProperty("randomSalt","436123523503").trim()),
            bounded(p,"protectiveFlashMaxWrites","4096",1,16384));
    }
    private static int bounded(Properties p, String key, String defaultValue, int min, int max) throws IOException {
        int value = Integer.parseInt(p.getProperty(key,defaultValue));
        if (value < min || value > max) throw new IOException("Out of range: " + key);
        return value;
    }
}

record Box(int x1,int y1,int z1,int x2,int y2,int z2) {
    Box {
        if (x1 < -30_000_000 || x2 > 30_000_000 || z1 < -30_000_000 || z2 > 30_000_000 ||
             y1 < -2048 || y2 > 2047) throw new IllegalArgumentException("Protected area out of bounds");
    }
    long volume() { return (x2 - (long)x1 + 1) * (y2 - (long)y1 + 1) * (z2 - (long)z1 + 1); }
    boolean contains(BlockPos p) {
        return p.getX() >= x1 && p.getX() <= x2 && p.getY() >= y1 && p.getY() <= y2 && p.getZ() >= z1 && p.getZ() <= z2;
    }
    boolean overlaps(Box b) {
        return x1<=b.x2 && x2>=b.x1 && y1<=b.y2 && y2>=b.y1 && z1<=b.z2 && z2>=b.z1;
    }
    int index(BlockPos p) { return ((p.getY()-y1)*(z2-z1+1)+p.getZ()-z1)*(x2-x1+1)+p.getX()-x1; }
    int[] coordinates() { return new int[] {x1,y1,z1,x2,y2,z2}; }
}
