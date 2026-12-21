package com.oniimediaworks.worldcycle;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/**
 * Volatile planning only. Advance, snapshot players, and authorize publication on the server
 * thread. Workers receive an immutable Lease; this policy never acquires tickets or evicts chunks.
 */
public final class AmnesiacEpochPolicy {
    public static final int MIN_EPOCH_MS = 15_000;
    public static final int MAX_EPOCH_MS = 30_000;
    public static final int PLAYER_BUFFER_RADIUS = 1;

    public record Chunk(int x,int z) {
        public static Chunk atBlock(int x,int z) { return new Chunk(Math.floorDiv(x,16),Math.floorDiv(z,16)); }
    }
    public record Epoch(long number,long seed,long startsAt,long changesAt) {}
    public enum Retention { PLAYER_BUFFER, ENGINE_HOLD, GENERATING, CURRENT_EPOCH, MAY_UNLOAD }

    public static final class Lease {
        private final Chunk chunk;
        private final Epoch epoch;
        private Lease(Chunk chunk,Epoch epoch) { this.chunk=chunk; this.epoch=epoch; }
        public Chunk chunk() { return chunk; }
        public Epoch epoch() { return epoch; }
    }

    private final LongSupplier randomSeeds;
    private final IntSupplier randomDurations;
    private final int maxInFlight;
    private final Map<Chunk,Lease> jobs = new HashMap<>();
    private Set<Chunk> pinned = Set.of();
    private Epoch epoch;

    public static AmnesiacEpochPolicy create(long monotonicNowMs,int maxInFlight) {
        return new AmnesiacEpochPolicy(monotonicNowMs,maxInFlight,
            () -> ThreadLocalRandom.current().nextLong(),
            () -> ThreadLocalRandom.current().nextInt(MIN_EPOCH_MS,MAX_EPOCH_MS+1));
    }

    // Separate sources permit deterministic, dependency-free tests with no persisted seed.
    AmnesiacEpochPolicy(long monotonicNowMs,int maxInFlight,LongSupplier seeds,IntSupplier durations) {
        if (maxInFlight < 1) throw new IllegalArgumentException("maxInFlight must be positive");
        this.maxInFlight=maxInFlight;
        this.randomSeeds=Objects.requireNonNull(seeds);
        this.randomDurations=Objects.requireNonNull(durations);
        epoch = nextEpoch(monotonicNowMs);
    }

    public Epoch epoch() { return epoch; }

    /** Elapsed monotonic time. After a stall, roll once rather than replaying missed epochs. */
    public boolean advance(long monotonicNowMs) {
        if (monotonicNowMs < epoch.changesAt()) return false;
        epoch = nextEpoch(monotonicNowMs);
        return true;
    }

    private Epoch nextEpoch(long now) {
        int duration = randomDurations.getAsInt();
        if (duration < MIN_EPOCH_MS || duration > MAX_EPOCH_MS) throw new IllegalArgumentException("Epoch duration outside 15–30 seconds");
        long newSeed = randomSeeds.getAsLong();
        for (int retries=0; epoch!=null && newSeed==epoch.seed(); retries++) {
            if (retries==63) throw new IllegalStateException("Epoch seed source repeats");
            newSeed = randomSeeds.getAsLong();
        }
        return new Epoch(epoch==null ? 0 : Math.addExact(epoch.number(),1),newSeed,now,Math.addExact(now,duration));
    }

    /** All supplied positions must be current players physically in this dimension. */
    public Set<Chunk> replacePlayerPins(Collection<Chunk> occupied) {
        Set<Chunk> next = new HashSet<>();
        for (Chunk center : occupied) {
            for (int dz=-PLAYER_BUFFER_RADIUS;dz<=PLAYER_BUFFER_RADIUS;dz++)
            for (int dx=-PLAYER_BUFFER_RADIUS;dx<=PLAYER_BUFFER_RADIUS;dx++) {
                long x=(long)center.x()+dx, z=(long)center.z()+dz;
                if (x>=Integer.MIN_VALUE && x<=Integer.MAX_VALUE && z>=Integer.MIN_VALUE && z<=Integer.MAX_VALUE) {
                    next.add(new Chunk((int)x,(int)z));
                }
            }
        }
        pinned = Set.copyOf(next);
        return pinned;
    }

    public Set<Chunk> playerPins() { return pinned; }

    /**
     * MAY_UNLOAD is permission to consider normal release, never an instruction to remove a holder.
     * Engine hold includes any watcher, ticket, generation neighbor, ticking, lighting or unload fence.
     * An unknown epoch is conservatively held. This policy does not prohibit unrelated normal engine unload.
     */
    public Retention retention(Chunk chunk,long residentEpoch,boolean engineHold) {
        if (pinned.contains(chunk)) return Retention.PLAYER_BUFFER;
        if (engineHold || residentEpoch < 0 || residentEpoch > epoch.number()) return Retention.ENGINE_HOLD;
        if (jobs.containsKey(chunk)) return Retention.GENERATING;
        return residentEpoch == epoch.number() ? Retention.CURRENT_EPOCH : Retention.MAY_UNLOAD;
    }

    public Optional<Lease> begin(Chunk chunk,boolean alreadyResident) {
        Objects.requireNonNull(chunk);
        if (alreadyResident || jobs.size()>=maxInFlight || jobs.containsKey(chunk)) return Optional.empty();
        Lease lease = new Lease(chunk,epoch);
        jobs.put(chunk,lease);
        return Optional.of(lease);
    }

    /**
     * Consume an actual finished worker's lease. A cross-epoch, self-contained job needed by a
     * current player may finish, but even that job may not replace any existing chunk.
     * The runtime must independently validate dependencies and publish in the same server-thread action.
     */
    public boolean authorizeFinished(Lease lease,boolean alreadyResident) {
        Objects.requireNonNull(lease);
        if (jobs.get(lease.chunk()) != lease) return false;
        jobs.remove(lease.chunk());
        return !alreadyResident && (lease.epoch()==epoch || pinned.contains(lease.chunk()));
    }

    /** Call only after the worker really stopped using its dependencies. */
    public boolean finishedWithoutResult(Lease lease) {
        Objects.requireNonNull(lease);
        return jobs.remove(lease.chunk(),lease);
    }

    public int inFlight() { return jobs.size(); }
}
