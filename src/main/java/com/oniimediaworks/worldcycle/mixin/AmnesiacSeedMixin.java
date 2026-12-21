package com.oniimediaworks.worldcycle.mixin;
import com.oniimediaworks.worldcycle.AmnesiacRuntime;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
@Mixin(ServerLevel.class)
abstract class AmnesiacSeedMixin {
    @Inject(method="getSeed",at=@At("HEAD"),cancellable=true)
    private void worldCycle$seed(CallbackInfoReturnable<Long> callback) {
        var value=AmnesiacRuntime.scoped((ServerLevel)(Object)this);
        if (value!=null) callback.setReturnValue(value.seed());
    }
}
