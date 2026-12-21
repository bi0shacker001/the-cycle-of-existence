package com.oniimediaworks.worldcycle;
import com.oniimediaworks.worldcycle.api.AmnesiaPolicy;
import com.mojang.logging.LogUtils;
import java.nio.file.*;
import java.util.*;
import java.util.function.Supplier;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.*;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import net.minecraft.world.level.levelgen.*;
import net.minecraft.world.level.storage.LevelResource;

public final class AmnesiacRuntime {
    private static final Map<ServerLevel,Realm> WORLDS=new IdentityHashMap<>();
    private static final ThreadLocal<Scope> ACTIVE=new ThreadLocal<>();
    private static final TicketType<ChunkPos> PIN=TicketType.create("worldcycle_amnesiac_buffer",Comparator.comparingLong(ChunkPos::toLong));
    public record Generation(long epoch,long seed,RandomState noise,ChunkGeneratorStructureState structures) {}
    private record Scope(ServerLevel level,ChunkPos center,Generation generation) {}
    private AmnesiacRuntime() {}

    public static AmnesiaPolicy policy(ServerLevel level) {
        if (!AmnesiacWorld.isEphemeral(level.dimension())) return AmnesiaPolicy.STABLE;
        return realm(level).chaotic ? AmnesiaPolicy.CHAOTIC : AmnesiaPolicy.AMNESIAC;
    }
    private static synchronized Realm realm(ServerLevel level) { return WORLDS.computeIfAbsent(level,Realm::new); }
    public static synchronized void stopped(MinecraftServer server) { WORLDS.keySet().removeIf(l -> l.getServer()==server); }
    public static void tick(ServerLevel l) {
        if (AmnesiacWorld.isEphemeral(l.dimension()) && realm(l).enabled
            && l.getChunkSource().getGenerator().getClass()==NoiseBasedChunkGenerator.class) realm(l).tick();
    }
    public static <T> T generate(WorldGenContext context,ChunkAccess chunk,Supplier<T> run) {
        ServerLevel l=context.level();
        if (!AmnesiacWorld.isEphemeral(l.dimension()) || !realm(l).enabled
            || context.generator().getClass()!=NoiseBasedChunkGenerator.class) return run.get();
        Scope old=ACTIVE.get();
        ACTIVE.set(new Scope(l,chunk.getPos(),realm(l).state((NoiseBasedChunkGenerator)context.generator(),chunk)));
        try { return run.get(); }
        finally { if (old==null) ACTIVE.remove(); else ACTIVE.set(old); }
    }
    public static Generation scoped(ServerLevel l) {
        Scope s=ACTIVE.get();
        return s!=null && s.level()==l ? s.generation() : null;
    }
    public static boolean crossesEdge(ServerLevel l,int x,int z) {
        Scope s=ACTIVE.get();
        return s!=null && s.level()==l && ((x>>4)!=s.center().x || (z>>4)!=s.center().z);
    }

    private static final class Realm {
        final ServerLevel level;
        final boolean enabled,chaotic;
        final AmnesiacEpochPolicy epochs=AmnesiacEpochPolicy.create(now(),1);
        final Map<ChunkAccess,Generation> chunks=new WeakHashMap<>();
        Set<AmnesiacEpochPolicy.Chunk> owned=Set.of();
        Generation latest;

        Realm(ServerLevel l) {
            level=l;
            var f=l.getServer().getWorldPath(LevelResource.ROOT).resolve("worldcycle-amnesiac.properties");
            var properties=new Properties();
            try {
                if (Files.exists(f)) try (var input=Files.newInputStream(f)) { properties.load(input); }
            } catch(Exception e) {
                LogUtils.getLogger().error("Invalid Amnesiac world settings; optional features disabled.",e);
                properties.clear();
            }
            enabled=Boolean.parseBoolean(properties.getProperty("liveRollovers","false"));
            chaotic=Boolean.parseBoolean(properties.getProperty("chaotic","false"));
        }
        private static long now() { return System.nanoTime()/1_000_000L; }
        synchronized Generation state(NoiseBasedChunkGenerator generator,ChunkAccess chunk) {
            return chunks.computeIfAbsent(chunk,unused -> {
                epochs.advance(now());
                var e=epochs.epoch();
                if (latest==null || latest.epoch()!=e.number()) {
                    var access=level.registryAccess();
                    var noise=RandomState.create(generator.generatorSettings().value(),access.lookupOrThrow(Registries.NOISE),e.seed());
                    latest=new Generation(e.number(),e.seed(),noise,generator.createState(access.lookupOrThrow(Registries.STRUCTURE_SET),noise,e.seed()));
                }
                return latest;
            });
        }
        synchronized void tick() {
            epochs.advance(now());
            var next=epochs.replacePlayerPins(level.players().stream().map(player -> {
                var cp=player.chunkPosition();
                return new AmnesiacEpochPolicy.Chunk(cp.x,cp.z);
            }).toList());
            for (var p:next) if (!owned.contains(p)) {
                var cp=new ChunkPos(p.x(),p.z());
                level.getChunkSource().addRegionTicket(PIN,cp,0,cp);
            }
            for (var p:owned) if (!next.contains(p)) {
                var cp=new ChunkPos(p.x(),p.z());
                level.getChunkSource().removeRegionTicket(PIN,cp,0,cp);
            }
            owned=next;
        }
    }
}
