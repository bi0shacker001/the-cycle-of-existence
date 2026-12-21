package com.oniimediaworks.worldcycle.mixin;

import com.oniimediaworks.worldcycle.AmnesiacWorld;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StreamTagVisitor;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Covers vanilla region, entities and POI storage, including flush and shutdown. */
@Mixin(RegionFileStorage.class)
abstract class AmnesiacRegionMixin {
    @Shadow @Final private RegionStorageInfo info;

    @Inject(method = "read", at = @At("HEAD"), cancellable = true)
    private void worldCycle$neverLoad(ChunkPos pos, CallbackInfoReturnable<CompoundTag> callback) {
        if (AmnesiacWorld.isEphemeral(info.dimension())) callback.setReturnValue(null);
    }

    @Inject(method = "write", at = @At("HEAD"), cancellable = true)
    private void worldCycle$neverStore(ChunkPos pos, CompoundTag data, CallbackInfo callback) {
        if (AmnesiacWorld.isEphemeral(info.dimension())) callback.cancel();
    }

    @Inject(method = "scanChunk", at = @At("HEAD"), cancellable = true)
    private void worldCycle$neverScan(ChunkPos pos, StreamTagVisitor visitor, CallbackInfo callback) {
        if (AmnesiacWorld.isEphemeral(info.dimension())) callback.cancel();
    }
}
