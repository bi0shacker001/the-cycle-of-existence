package com.oniimediaworks.worldcycle.mixin;

import com.oniimediaworks.worldcycle.WorldCycle;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerPlayerGameMode.class)
abstract class InteractionMixin {
    @Inject(method = "useItemOn", at = @At("RETURN"))
    private void worldCycle$afterUse(ServerPlayer player, Level level, ItemStack stack, InteractionHand hand,
                                    BlockHitResult hit, CallbackInfoReturnable<InteractionResult> ci) {
        if (ci.getReturnValue().consumesAction()) WorldCycle.usedBlock(player,level,hit.getBlockPos());
    }
}
