package com.oniimediaworks.worldcycle.mixin;

import com.oniimediaworks.worldcycle.AmnesiacWorld;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(ChunkMap.class)
abstract class AmnesiacChunkMapMixin {
    // In 1.21.1 this single read feeds both the generator's RandomState and structure state.
    @Redirect(method = "<init>", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/level/ServerLevel;getSeed()J"), require = 1, allow = 1)
    private long worldCycle$volatileGenerationSeed(ServerLevel level) {
        return AmnesiacWorld.initialTerrainSeed(level.dimension(), level.getSeed());
    }
}
