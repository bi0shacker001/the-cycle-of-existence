package com.oniimediaworks.worldcycle.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayerGameMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ServerPlayerGameMode.class)
public interface MiningAccess {
    @Accessor("isDestroyingBlock") boolean worldCycle$isDestroyingBlock();
    @Accessor("destroyPos") BlockPos worldCycle$destroyPos();
    @Accessor("hasDelayedDestroy") boolean worldCycle$hasDelayedDestroy();
    @Accessor("delayedDestroyPos") BlockPos worldCycle$delayedDestroyPos();
}
