package com.oniimediaworks.worldcycle.mixin;

import com.oniimediaworks.worldcycle.AmnesiacWorld;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StreamTagVisitor;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(IOWorker.class)
abstract class AmnesiacIoWorkerMixin {
    @Shadow public abstract RegionStorageInfo storageInfo();

    @Inject(method = "store", at = @At("HEAD"), cancellable = true)
    private void worldCycle$noPendingWrite(ChunkPos pos, CompoundTag data,
                                            CallbackInfoReturnable<CompletableFuture<Void>> callback) {
        if (AmnesiacWorld.isEphemeral(storageInfo().dimension()))
            callback.setReturnValue(CompletableFuture.completedFuture(null));
    }

    @Inject(method = "loadAsync", at = @At("HEAD"), cancellable = true)
    private void worldCycle$noCachedLoad(ChunkPos pos,
                                         CallbackInfoReturnable<CompletableFuture<Optional<CompoundTag>>> callback) {
        if (AmnesiacWorld.isEphemeral(storageInfo().dimension()))
            callback.setReturnValue(CompletableFuture.completedFuture(Optional.empty()));
    }

    @Inject(method = "scanChunk", at = @At("HEAD"), cancellable = true)
    private void worldCycle$noCachedScan(ChunkPos pos, StreamTagVisitor visitor,
                                         CallbackInfoReturnable<CompletableFuture<Void>> callback) {
        if (AmnesiacWorld.isEphemeral(storageInfo().dimension()))
            callback.setReturnValue(CompletableFuture.completedFuture(null));
    }
}
