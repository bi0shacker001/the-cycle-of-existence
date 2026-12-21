package com.oniimediaworks.worldcycle.mixin;

import com.oniimediaworks.worldcycle.WorldCycle;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
abstract class LevelChunkMixin {
    @Shadow @Final private Level level;

    @Inject(method = "setBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Z)Lnet/minecraft/world/level/block/state/BlockState;", at = @At("HEAD"), cancellable = true)
    private void worldCycle$beforeWrite(BlockPos pos, BlockState state, boolean moving, CallbackInfoReturnable<BlockState> ci) {
        if (WorldCycle.blocksResetCascade(level,pos)) {
            ci.setReturnValue(null);
            return;
        }
        if (WorldCycle.tracks(level) && ((LevelChunk)(Object)this).getBlockState(pos) != state) {
            WorldCycle.markBlock(level, pos, state);
        }
    }
}
