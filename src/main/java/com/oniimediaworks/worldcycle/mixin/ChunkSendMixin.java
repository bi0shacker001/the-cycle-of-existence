package com.oniimediaworks.worldcycle.mixin;

import com.oniimediaworks.worldcycle.WorldCycle;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ChunkMap.class)
abstract class ChunkSendMixin {
    @Inject(method = "getChunkToSend(J)Lnet/minecraft/world/level/chunk/LevelChunk;", at = @At("RETURN"), cancellable = true)
    private void worldCycle$holdFirstSend(long key, CallbackInfoReturnable<LevelChunk> cir) {
        LevelChunk chunk = cir.getReturnValue();
        if (chunk != null && WorldCycle.holdNewClientSend(chunk.getLevel(),key)) cir.setReturnValue(null);
    }
}
