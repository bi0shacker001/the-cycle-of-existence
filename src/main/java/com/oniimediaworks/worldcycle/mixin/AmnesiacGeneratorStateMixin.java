package com.oniimediaworks.worldcycle.mixin;
import com.oniimediaworks.worldcycle.AmnesiacRuntime;
import net.minecraft.server.level.*;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.RandomState;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
@Mixin(ServerChunkCache.class)
abstract class AmnesiacGeneratorStateMixin {
    @Shadow @Final private ServerLevel level;
    @Inject(method="randomState",at=@At("HEAD"),cancellable=true)
    private void worldCycle$noise(CallbackInfoReturnable<RandomState> callback) {
        var v=AmnesiacRuntime.scoped(level);
        if (v!=null) callback.setReturnValue(v.noise());
    }
    @Inject(method="getGeneratorState",at=@At("HEAD"),cancellable=true)
    private void worldCycle$structures(CallbackInfoReturnable<ChunkGeneratorStructureState> callback) {
        var v=AmnesiacRuntime.scoped(level);
        if (v!=null) callback.setReturnValue(v.structures());
    }
}
