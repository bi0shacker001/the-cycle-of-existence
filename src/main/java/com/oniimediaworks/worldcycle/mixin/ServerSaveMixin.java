package com.oniimediaworks.worldcycle.mixin;

import com.oniimediaworks.worldcycle.WorldCycle;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MinecraftServer.class)
abstract class ServerSaveMixin {
    @Inject(method = "saveAllChunks(ZZZ)Z", at = @At("RETURN"))
    private void worldCycle$afterSave(boolean suppressLog, boolean flush, boolean forced, CallbackInfoReturnable<Boolean> cir) {
        if (flush && cir.getReturnValueZ()) WorldCycle.checkpoint((MinecraftServer)(Object)this);
    }

    @Inject(method = "reportChunkSaveFailure", at = @At("HEAD"))
    private void worldCycle$saveFailure(Throwable error, RegionStorageInfo storage, ChunkPos pos, CallbackInfo ci) {
        WorldCycle.saveError((MinecraftServer)(Object)this);
    }
}
