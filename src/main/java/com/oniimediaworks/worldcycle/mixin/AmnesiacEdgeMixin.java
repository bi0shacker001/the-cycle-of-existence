package com.oniimediaworks.worldcycle.mixin;
import com.oniimediaworks.worldcycle.AmnesiacRuntime;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
@Mixin(WorldGenRegion.class)
abstract class AmnesiacEdgeMixin {
    @Shadow @Final private ServerLevel level;
    @Inject(method="ensureCanWrite",at=@At("HEAD"),cancellable=true)
    private void worldCycle$edge(BlockPos p,CallbackInfoReturnable<Boolean> callback) {
        if (AmnesiacRuntime.crossesEdge(level,p.getX(),p.getZ())) callback.setReturnValue(false);
    }
}
