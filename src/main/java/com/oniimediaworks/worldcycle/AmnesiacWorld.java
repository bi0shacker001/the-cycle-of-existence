package com.oniimediaworks.worldcycle;

import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

/** Identity and storage policy for the pack's opt-in ephemeral dimension. */
public final class AmnesiacWorld {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("worldcycle", "amnesiac");

    private AmnesiacWorld() {}

    public static boolean isEphemeral(ResourceKey<Level> dimension) {
        return ID.equals(dimension.location());
    }

    public static long initialTerrainSeed(ResourceKey<Level> dimension, long normalSeed) {
        if (!isEphemeral(dimension)) return normalSeed;
        long seed;
        do { seed = ThreadLocalRandom.current().nextLong(); } while (seed == normalSeed);
        return seed;
    }
}
