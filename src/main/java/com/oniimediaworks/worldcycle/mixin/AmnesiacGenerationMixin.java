package com.oniimediaworks.worldcycle.mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.oniimediaworks.worldcycle.AmnesiacRuntime;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.*;
import org.spongepowered.asm.mixin.Mixin;
@Mixin(ChunkStep.class)
abstract class AmnesiacGenerationMixin {
    @WrapMethod(method="apply")
    private CompletableFuture<ChunkAccess> worldCycle$epoch(WorldGenContext ctx,
        StaticCache2D<GenerationChunkHolder> neighbors,ChunkAccess chunk,Operation<CompletableFuture<ChunkAccess>> original) {
        return AmnesiacRuntime.generate(ctx,chunk,() -> original.call(ctx,neighbors,chunk));
    }
}
