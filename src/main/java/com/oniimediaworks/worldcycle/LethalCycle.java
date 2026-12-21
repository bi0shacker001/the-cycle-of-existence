package com.oniimediaworks.worldcycle;

import com.oniimediaworks.worldcycle.mixin.MiningAccess;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;

final class LethalCycle {
    static final String DEATH_DROP = "worldcycle:cycle_death_drop";
    private final ServerLevel world;
    private final ProtectedAreas protectedAreas;
    private final int useTicks;
    private final Map<UUID,Use> used = new HashMap<>();
    private ServerPlayer dying;
    private DamageSource damage;
    private BlockPos writing;
    private boolean keepInventory;

    LethalCycle(ServerLevel world,ProtectedAreas protectedAreas,int useTicks) {
        this.world=world; this.protectedAreas=protectedAreas; this.useTicks=useTicks;
    }

    private record Use(BlockPos pos,long tick) {}

    void used(ServerPlayer player,BlockPos pos) {
        if (player.canInteractWithBlock(pos,0)) used.put(player.getUUID(),new Use(pos.immutable(),world.getGameTime()));
    }

    void tick() {
        long now = world.getGameTime();
        used.values().removeIf(use -> now - use.tick() > useTicks);
    }

    void beginWrite(BlockPos pos) { writing = pos.immutable(); }
    void endWrite() { writing = null; }

    boolean inDropFootprint(BlockPos pos,ItemEntity item) {
        // The changed block cell and drops actually resting on its top, not its whole column.
        // Positive-volume AABB overlap avoids treating adjacent cells as a match at a face.
        AABB foot = item.getBoundingBox();
        AABB cell = new AABB(pos);
        return foot.intersects(cell) || (foot.minY >= cell.maxY && foot.minY <= cell.maxY + 0.125
            && foot.maxX > cell.minX && foot.minX < cell.maxX && foot.maxZ > cell.minZ && foot.minZ < cell.maxZ);
    }

    List<ServerPlayer> threatened(BlockPos pos,BlockState target,List<ServerPlayer> players) {
        List<ServerPlayer> result = new ArrayList<>();
        long now = world.getGameTime();
        for (ServerPlayer player : players) {
            if (player.level() != world || !player.isAlive() || player.isSpectator()) continue;
            AABB box = player.getBoundingBox();
            boolean covered = false;
            // Permit neighboring-cell overhanging shapes (fences/walls are taller than a block).
            if (box.intersects(new AABB(pos).inflate(1))) {
                var shape = target.getCollisionShape(world,pos,CollisionContext.of(player));
                covered = !shape.isEmpty() && Shapes.joinIsNotEmpty(shape,
                    Shapes.create(box.move(-pos.getX(),-pos.getY(),-pos.getZ())),BooleanOp.AND);
            }
            if (!covered && player.canInteractWithBlock(pos,0)) {
                MiningAccess mine = (MiningAccess)player.gameMode;
                Use use = used.get(player.getUUID());
                covered = (mine.worldCycle$isDestroyingBlock() && pos.equals(mine.worldCycle$destroyPos()))
                    || (mine.worldCycle$hasDelayedDestroy() && pos.equals(mine.worldCycle$delayedDestroyPos()))
                    || (use != null && now - use.tick() <= useTicks && pos.equals(use.pos()));
            }
            if (covered) result.add(player);
        }
        return result;
    }

    void kill(List<ServerPlayer> players) {
        for (ServerPlayer player : players) {
            if (player.level()!=world || !player.isAlive()) continue;
            dying = player;
            damage = world.damageSources().genericKill();
            keepInventory = world.getGameRules().getBoolean(GameRules.RULE_KEEPINVENTORY);
            try {
                // Normal server death/respawn. Scope the existing damage source by player identity and call lifetime.
                player.hurt(damage,Float.MAX_VALUE);
                if (player.isAlive()) throw new IllegalStateException("Cycle death vetoed for " + player.getScoreboardName());
            } finally {
                dying = null;
                damage = null;
                keepInventory = false;
            }
        }
    }

    void drops(LivingDropsEvent event) {
        if (!keepInventory && dying != null && event.getEntity() == dying && event.getSource() == damage) {
            for (ItemEntity drop : event.getDrops()) drop.getPersistentData().putBoolean(DEATH_DROP,true);
            event.getDrops().clear();
            event.setCanceled(true);
        }
    }

    void joining(EntityJoinLevelEvent event) {
        if (event.getLevel() != world || !(event.getEntity() instanceof ItemEntity item)) return;
        // No blanket death radius. Only known ownership or an item created in this exact synchronous write.
        if (!keepInventory && dying != null && item.getOwner() == dying) {
            item.getPersistentData().putBoolean(DEATH_DROP,true);
            event.setCanceled(true);
        } else if (writing != null && !protectedAreas.masked(item.blockPosition()) && inDropFootprint(writing,item)) {
            event.setCanceled(true);
        }
    }
}
