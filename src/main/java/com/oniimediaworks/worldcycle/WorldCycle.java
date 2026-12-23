package com.oniimediaworks.worldcycle;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.oniimediaworks.wwlprotection.ChunkProtectionAuthority;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;

@Mod("worldcycle")
public final class WorldCycle {
    private static final Logger LOG = LogUtils.getLogger();
    private static volatile Engine current;

    public WorldCycle() {
        NeoForge.EVENT_BUS.addListener(this::start);
        NeoForge.EVENT_BUS.addListener(this::stop);
        NeoForge.EVENT_BUS.addListener(this::tick);
        NeoForge.EVENT_BUS.addListener(this::load);
        NeoForge.EVENT_BUS.addListener(this::commands);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, true, this::cycleDrops);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, this::cycleDrops);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, true, this::cycleItemJoin);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, true, this::cycleItemJoin);
    }

    private void start(ServerStartedEvent event) {
        MinecraftServer server = event.getServer();
        try {
            Path root = server.getWorldPath(LevelResource.ROOT);
            Settings settings = Settings.read(root.resolve("worldcycle.properties"));
            if (!settings.enabled()) {
                LOG.info("The Cycle of Existence is disabled. See worldcycle.properties in the world folder.");
                return;
            }
            if (settings.mode() == CycleMode.AMNESIAC) {
                LOG.error("Amnesiac requires a separate non-persistent world implementation; refusing persistent reset.");
                return;
            }
            CycleProtectionRuntime.loadExisting(server.overworld());
            current = new Engine(server,settings,root);
        } catch (Exception e) {
            LOG.error("The Cycle of Existence could not initialize; no terrain will be changed.",e);
        }
    }

    private void stop(ServerStoppedEvent event) {
        AmnesiacRuntime.stopped(event.getServer());
        Engine e = current;
        if (e != null && e.server == event.getServer()) {
            current = null;
            e.reader.shutdownNow();
            try { e.journal.close(); } catch (IOException failure) { LOG.error("Could not close cycle journal",failure); }
        }
        try { CycleProtectionRuntime.close(event.getServer()); } catch (IOException failure) { LOG.error("Could not close Cycle protection registry",failure); }
    }

    private void tick(ServerTickEvent.Pre event) {
        for (ServerLevel level : event.getServer().getAllLevels()) AmnesiacRuntime.tick(level);
        Engine e = current;
        if (e != null && e.server == event.getServer()) e.tick();
    }

    private void load(ChunkEvent.Load event) {
        Engine e = current;
        if (e != null && event.getLevel() == e.world) e.queueLoaded(event.getChunk().getPos().toLong());
    }

    private void cycleDrops(LivingDropsEvent event) {
        Engine e = current;
        if (e != null && e.lethal != null && e.server.isSameThread()) e.lethal.drops(event);
    }

    private void cycleItemJoin(EntityJoinLevelEvent event) {
        if (event.getLevel() instanceof ServerLevel level && level.dimension() == Level.OVERWORLD
            && event.getEntity() instanceof ItemEntity item && item.getPersistentData().getBoolean(LethalCycle.DEATH_DROP)) {
            event.setCanceled(true);
            return;
        }
        Engine e = current;
        if (e != null && e.lethal != null && e.server.isSameThread()) e.lethal.joining(event);
    }

    /** Fresh seed planner proposes actual city/wall/terrain chunk envelope.
     * Cycle resolves configured exterior padding and returns planning-only
     * mask. No region is persisted until successful same-run adoption. */
    public static int startupProtectionPaddingBlocks(MinecraftServer server,String activeRulesSha256) throws IOException {
        return CycleProtectionRuntime.startupPadding(server,activeRulesSha256);
    }
    public static String proposeStartupProtection(MinecraftServer server,String activeRulesSha256,int[] geometryChunkBounds) throws IOException {
        if(current!=null)throw new IOException("startup protection proposal requires pre-level planning");
        return CycleProtectionRuntime.proposeStartup(server,activeRulesSha256,geometryChunkBounds).exportProposalJson();
    }
    public static String adoptStartupProtection(MinecraftServer server,String activeRulesSha256,String proposalDigest) throws IOException {
        if(current!=null)throw new IOException("startup protection adoption requires pre-level planning");
        return CycleProtectionRuntime.adoptStartup(server,activeRulesSha256,proposalDigest).exportRuntimeJson();
    }

    /** Pre-level NeoForge/Youer startup. Native server world data and
     * LevelStem provide actual seed/height, Cycle rules supply exact region.
     * Existing registry binds same physical world when ServerLevel loads. */
    public static String reserveConfiguredStartupProtection(MinecraftServer server,String activeRulesSha256) throws IOException {
        return CycleProtectionRuntime.reserveStartup(server,activeRulesSha256).exportRuntimeJson();
    }

    /** Trusted WWL generator API; call on actual Overworld server thread
     * before authoring any reserved chunks. Chunk set is monotonic, exact,
     * and persisted before returning exported authority JSON. */
    public static String reserveProtectedChunks(ServerLevel world,String activeRulesSha256,
                Collection<ChunkProtectionAuthority.Chunk> additions) throws IOException {
        Engine e=current;
        if(e!=null&&e.world==world&&e.applying!=null)
            throw new IOException("cannot change Cycle authority inside reset callback");
        var snapshot=CycleProtectionRuntime.reserve(world,activeRulesSha256,additions);
        if(e!=null&&e.world==world){
            try{e.pruneProtected();}catch(IOException failure){e.pause(failure);throw failure;}
        }
        return snapshot.exportRuntimeJson();
    }

    /** Loader-neutral bridge for cross-module calls without a shared Java
     * Chunk record dependency. Values are native ChunkPos.toLong keys. */
    public static String reserveProtectedChunkKeys(ServerLevel world,String activeRulesSha256,long[] keys) throws IOException {
        if(keys.length>1_000_000)throw new IOException("protection chunk cap exceeded");
        var chunks=new ArrayList<ChunkProtectionAuthority.Chunk>(keys.length);
        for(long key:keys){ChunkPos p=new ChunkPos(key);chunks.add(new ChunkProtectionAuthority.Chunk(p.x,p.z));}
        return reserveProtectedChunks(world,activeRulesSha256,chunks);
    }

    /** Thread-confined immutable read lease for actual native publication.
     * Acquire and close on the same generation worker; extensions use a
     * nonblocking write lock so the server thread cannot deadlock. */
    public static final class ProtectionLease implements AutoCloseable {
        private final String snapshot; private final java.util.concurrent.locks.Lock lock; private boolean closed;
        ProtectionLease(String snapshot,java.util.concurrent.locks.Lock lock){this.snapshot=snapshot;this.lock=lock;}
        public String activeSnapshotJson(){if(closed)throw new IllegalStateException("closed Cycle lease");return snapshot;}
        @Override public void close(){if(!closed){lock.unlock();closed=true;}}
    }
    public static ProtectionLease acquireProtectedChunkLease(ServerLevel world,String activeRulesSha256) throws IOException {
        return CycleProtectionRuntime.acquire(world,activeRulesSha256);
    }

    public static String protectedChunkSnapshot(ServerLevel world,String activeRulesSha256) throws IOException {
        return CycleProtectionRuntime.snapshot(world,activeRulesSha256).exportRuntimeJson();
    }

    public static void usedBlock(ServerPlayer player,Level level,BlockPos pos) {
        Engine e = current;
        if (e != null && e.lethal != null && level == e.world && e.server.isSameThread()) e.lethal.used(player,pos);
    }

    public static boolean tracks(Level level) {
        Engine e = current;
        return e != null && level == e.world;
    }

    public static boolean blocksResetCascade(Level level,BlockPos pos) {
        Engine e = current;
        return e != null && level == e.world && e.server.isSameThread() && e.applying != null && e.areas.masked(pos);
    }

    public static void markBlock(Level level,BlockPos pos,BlockState intended) {
        Engine e = current;
        if (e == null || level != e.world || e.areas.masked(pos)) return;
        if (e.server.isSameThread() && pos.equals(e.applying) && intended == e.target) return;
        e.mark(new ChunkPos(pos).toLong());
    }

    public static void markEntity(Level level,BlockPos pos) {
        Engine e = current;
        if (e == null || level != e.world || e.areas.masked(pos)) return;
        if (e.server.isSameThread() && pos.equals(e.applying)) return;
        e.mark(new ChunkPos(pos).toLong());
    }

    public static boolean holdNewClientSend(Level level,long key) {
        Engine e = current;
        if (e == null || level != e.world || e.paused || e.terrain == null || e.lethalBlocker != null ||
            !e.server.isSameThread() || e.areas.wholeChunk(key) || !e.journal.pending.contains(key) ||
            e.needsFlush.contains(key) || e.retryAfter.containsKey(key)) return false;
        e.sendPriority.add(key);
        return true;
    }

    public static void checkpoint(MinecraftServer server) {
        Engine e = current;
        if (e != null && e.server == server && server.isSameThread()) e.checkpoint();
    }

    public static void saveError(MinecraftServer server) {
        Engine e = current;
        if (e != null && e.server == server) e.storageFailure.set(true);
    }

    private void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("worldcycle").requires(source -> source.hasPermission(4))
            .then(Commands.literal("status").executes(ctx -> operate(ctx.getSource(),"status","")))
            .then(Commands.literal("cycle").executes(ctx -> operate(ctx.getSource(),"cycle","")))
            .then(Commands.literal("cyclic").executes(ctx -> operate(ctx.getSource(),"cyclic","")))
            .then(Commands.literal("retry").executes(ctx -> operate(ctx.getSource(),"retry","")))
            .then(Commands.literal("capture").then(Commands.argument("area",StringArgumentType.word())
                .executes(ctx -> operate(ctx.getSource(),"capture",StringArgumentType.getString(ctx,"area")))))
            .then(Commands.literal("publish").then(Commands.argument("area",StringArgumentType.word())
                .executes(ctx -> operate(ctx.getSource(),"publish",StringArgumentType.getString(ctx,"area"))))));
    }

    private static int operate(CommandSourceStack source,String op,String name) {
        Engine e = current;
        if (e == null || e.server != source.getServer()) {
            source.sendFailure(Component.literal("The Cycle of Existence is disabled or failed to initialize; see server log."));
            return 0;
        }
        try {
            String message = switch (op) {
                case "status" -> "Mode=" + e.settings.mode() + ", dirty=" + e.journal.dirty.size() + ", pending=" + e.journal.pending.size() +
                    ", awaiting flush=" + e.needsFlush.size() + ", blocked donor chunks=" + e.retryAfter.size() +
                    (e.paused ? ", PAUSED (check log)" : "") +
                    (e.lethalBlocker != null ? ", lethal blocked: " + e.lethalBlocker : e.lethal != null ? ", lethal armed" : ", lethal off") +
                    (e.storageFailure.get() ? ", save failure: acknowledgments held until restart" : "");
                case "cyclic" -> {
                    if (source.getLevel() != e.world || e.settings.mode() != CycleMode.RANDOM)
                        throw new IOException("Cyclic membership is available only in the random Overworld.");
                    ChunkPos chunk = new ChunkPos(BlockPos.containing(source.getPosition()));
                    yield chunk + " cyclic=" + e.selected(chunk.toLong());
                }
                case "cycle" -> { if (e.paused || e.terrain == null || e.lethalBlocker != null) throw new IOException("Mutation is paused; check status."); e.begin(); yield "Cycle queued; pending=" + e.journal.pending.size(); }
                case "retry" -> { e.retryAfter.clear(); yield "Donor retry cooldowns cleared."; }
                case "capture" -> {
                    if (e.active != null || e.reading != null) throw new IOException("Wait for the active reset before capturing.");
                    e.areas.capture(name,e.world);
                    yield "Draft captured: " + name + ". Review it before /worldcycle publish " + name + ".";
                }
                case "publish" -> {
                    if (e.active != null || e.reading != null) throw new IOException("Wait for the active reset before publishing.");
                    e.areas.publish(name,e.world);
                    yield "Protected baseline published: " + name;
                }
                default -> throw new IOException("Unknown operation");
            };
            source.sendSuccess(() -> Component.literal(message),false);
            return 1;
        } catch (Exception x) {
            source.sendFailure(Component.literal("World Cycle: " + x.getMessage()));
            return 0;
        }
    }

    private static final class Engine {
        final MinecraftServer server;
        final ServerLevel world;
        final Settings settings;
        final Journal journal;
        final ProtectedAreas areas;
        final Terrain terrain;
        final LethalCycle lethal;
        final String lethalBlocker;
        private static final Set<String> UNMANAGED_DEATH_MODS = Set.of(
            "tombstone","gravestone","corpse","youre_grave_danger","curios","accessories","playerrevive",
            "soulbound","inventorybackup","deathbackup","keepinventory","universal_graves","universalgraves",
            "simple_graves","graves","corpsecomplex");
        final ExecutorService reader = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r,"worldcycle-donor-reader");
            thread.setDaemon(true);
            return thread;
        });
        final Queue<Long> roundRobin = new ArrayDeque<>();
        final Queue<Long> justLoaded = new ConcurrentLinkedQueue<>();
        final Set<Long> sendPriority = new LinkedHashSet<>();
        final Set<Long> needsFlush = new LinkedHashSet<>();
        final Map<Long,Long> retryAfter = new HashMap<>();
        final AtomicBoolean storageFailure = new AtomicBoolean();
        volatile boolean paused;
        BlockPos applying;
        BlockState target;
        long nextCycle, readingKey, lastFlushAttempt;
        CompletableFuture<Terrain.ChunkImage> reading;
        volatile Work active;
        private record Due(long key,long at) {}
        final NavigableSet<Due> due = new TreeSet<>(Comparator.comparingLong(Due::at).thenComparingLong(Due::key));
        final Map<Long,Due> dueByKey = new HashMap<>();
        private final long openedAt = System.currentTimeMillis();

        Engine(MinecraftServer server,Settings settings,Path root) throws IOException {
            this.server = server;
            this.world = server.overworld();
            this.settings = settings;
            Path data = root.resolve("worldcycle");
            Files.createDirectories(data);
            areas = new ProtectedAreas(data,settings.boxes(),world);
            Terrain candidate;
            try { candidate = new Terrain(settings.donor(),root,world.getSeed(),settings.donorLevelSha256()); }
            catch (Exception x) { candidate = null; LOG.warn("World Cycle donor unavailable: tracking only; no terrain resets.",x); }
            terrain = candidate;
            List<String> deathMods = settings.lethalCycle() ? UNMANAGED_DEATH_MODS.stream()
                .filter(ModList.get()::isLoaded).sorted().toList() : List.of();
            lethalBlocker = deathMods.isEmpty() ? null : "unverified death/recovery handler(s): " + String.join(", ",deathMods);
            lethal = settings.lethalCycle() && lethalBlocker == null ? new LethalCycle(world,areas,settings.interactionTicks()) : null;
            if (lethalBlocker != null) LOG.error("World Cycle: {}; tracking only, no resets.",lethalBlocker);
            journal = new Journal(data.resolve("dirty.wal"));
            try {
                bindMode(data);
                pruneProtected();
                roundRobin.addAll(journal.pending);
                if (settings.mode() == CycleMode.PROGRESSIVE) journal.dirty.forEach(this::scheduleQuiet);
                else if (journal.lastCycle == 0) journal.cadence(openedAt);
                nextCycle = journal.lastCycle + settings.intervalMillis();
            } catch (IOException | RuntimeException x) {
                journal.close();
                throw x;
            }
            LOG.info("The Cycle of Existence: mode={}, dirty={}, pending={}, donorReady={}",settings.mode(),journal.dirty.size(), journal.pending.size(),terrain != null);
        }

        // Pending keys belong to the policy that admitted them. Do not reinterpret them silently.
        private void bindMode(Path data) throws IOException {
            Path lock = data.resolve("mode.policy");
            String configured = settings.mode().name() + (settings.mode() == CycleMode.RANDOM
                ? ":" + settings.randomPercent() + ":" + settings.randomSalt() : "");
            String previous = Files.exists(lock) ? Files.readString(lock).trim() : CycleMode.PROTECTIVE.name();
            if (!configured.equals(previous) && !journal.pending.isEmpty()) {
                throw new IOException("Pending chunks still belong to mode " + previous + "; restore that configuration and drain them before switching.");
            }
            if (!Files.exists(lock) || !configured.equals(previous)) {
                Path tmp = Files.createTempFile(data,"mode.",".tmp");
                try {
                    Files.writeString(tmp,configured + "\n");
                    try (var channel = java.nio.channels.FileChannel.open(tmp,StandardOpenOption.WRITE)) { channel.force(true); }
                    Files.move(tmp,lock,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                    try (var channel = java.nio.channels.FileChannel.open(data,StandardOpenOption.READ)) { channel.force(true); }
                } finally { Files.deleteIfExists(tmp); }
            }
        }

        boolean selected(long key) {
            return !areas.wholeChunk(key) && settings.mode().includes(world.getSeed(),settings.randomSalt(),key,settings.randomPercent());
        }

        private void scheduleQuiet(long key) {
            if(areas.wholeChunk(key))return;
            Due old = dueByKey.remove(key);
            if (old != null) due.remove(old);
            if (!journal.pending.contains(key)) {
                long recorded = journal.timestamps.getOrDefault(key,openedAt);
                Due entry = new Due(key,recorded + settings.progressiveQuietMillis());
                due.add(entry);
                dueByKey.put(key,entry);
            }
        }

        synchronized void queueLoaded(long key) {
            if (terrain != null && !paused && !areas.wholeChunk(key) && journal.pending.contains(key)) justLoaded.offer(key);
        }

        synchronized void mark(long key) {
            if(areas.wholeChunk(key))return;
            // Journal before the write. If I/O fails, disable resets (world gameplay continues).
            Work running = active;
            if (running != null && running.key == key && settings.mode() == CycleMode.PROTECTIVE) running.revision.incrementAndGet();
            try {
                if (settings.mode() == CycleMode.PROGRESSIVE) {
                    if (journal.markAt(key,CycleMode.conservativeStamp(System.currentTimeMillis()))) scheduleQuiet(key);
                } else journal.mark(key);
            } catch (IOException e) { pause(e); }
        }

        // Existing WAL operation semantics: clear protected pending and
        // dirty entries without donor writes. Protection is already durable;
        // crashes between ACK/QUEUE/ACK safely repeat this cleanup on startup.
        synchronized void pruneProtected() throws IOException {
            CycleProtectionRuntime.requireHealthy();
            var keys=new HashSet<Long>(journal.pending);keys.addAll(journal.dirty);
            for(long key:keys)if(areas.wholeChunk(key)){
                CycleProtectionRuntime.requireHealthy();
                if(active!=null&&active.key==key)active=null;
                journal.ack(key);
                if(journal.queue(key))journal.ack(key);
                needsFlush.remove(key);retryAfter.remove(key);sendPriority.remove(key);
                Due old=dueByKey.remove(key);if(old!=null)due.remove(old);
            }
        }

        synchronized void begin() throws IOException {
            long now = System.currentTimeMillis();
            try {
                pruneProtected();
                switch (settings.mode()) {
                    case PROGRESSIVE -> { admitQuiet(now); return; }
                    case RANDOM -> journal.selectiveCycle(now,this::selected);
                    case PROTECTIVE -> journal.cycle(now);
                    default -> throw new IOException("Non-persistent mode cannot use the terrain journal.");
                }
            } catch (IOException x) { pause(x); throw x; }
            roundRobin.clear();
            roundRobin.addAll(journal.pending);
            nextCycle = now + settings.intervalMillis();
        }

        private synchronized void admitQuiet(long now) throws IOException {
            // Bounded synchronous WAL acknowledgments in the quiet-time scheduler.
            for (int n=0; n<4 && !due.isEmpty() && due.first().at()<=now; n++) {
                Due first = due.pollFirst();
                dueByKey.remove(first.key());
                if (!areas.wholeChunk(first.key()) && journal.queue(first.key())) roundRobin.offer(first.key());
            }
        }

        synchronized void checkpoint() {
            // Vanilla returns success if a level was saved. A separately reported chunk
            // save failure is not safe to acknowledge, even if the top-level return is true.
            if (paused || storageFailure.get()) return;
            try {
                for (long key : needsFlush) {
                    journal.ack(key);
                    if (settings.mode() == CycleMode.PROGRESSIVE && journal.dirty.contains(key)) scheduleQuiet(key);
                }
                needsFlush.clear();
            } catch (IOException x) { pause(x); }
        }

        private void pause(Throwable failure) {
            if (!paused) LOG.error("World Cycle paused. Outstanding resets will not be acknowledged.",failure);
            paused = true;
        }

        void tick() {
            if (paused || terrain == null || lethalBlocker != null) return;
            try {
                CycleProtectionRuntime.requireHealthy();
                if (lethal != null) lethal.tick();
                long now = System.currentTimeMillis();
                if (settings.mode() == CycleMode.PROGRESSIVE) admitQuiet(now);
                else if (now >= nextCycle) begin();
                if (active == null && reading != null && reading.isDone()) {
                    try {
                        Terrain.ChunkImage image = reading.join();
                        LevelChunk live = loaded(readingKey);
                        if (live != null && !areas.wholeChunk(readingKey)) active = new Work(readingKey,live,image);
                    } catch (CompletionException x) {
                        retryAfter.put(readingKey,now + 60_000);
                        LOG.warn("World Cycle donor chunk {} blocked: {}",new ChunkPos(readingKey),x.getCause().toString());
                    } finally { reading = null; }
                }
                if (active != null) {
                    if (areas.wholeChunk(active.key) || loaded(active.key) != active.chunk) active = null;
                    else {
                        try {
                            if (active.advance(settings.blocksPerTick())) {
                                needsFlush.add(active.key);
                                active = null;
                            }
                        } catch (FlashLimit blocked) {
                            retryAfter.put(active.key,now + 300_000);
                            LOG.warn("{}; chunk remains pending without changes.",blocked.getMessage());
                            active = null;
                        }
                    }
                }
                if (reading == null && active == null) select(now);
                if (!needsFlush.isEmpty() && !storageFailure.get() && settings.saveBatch() > 0 &&
                    now - lastFlushAttempt > 30_000 &&
                    (needsFlush.size() >= settings.saveBatch() || reading == null && active == null)) {
                    lastFlushAttempt = now;
                    server.saveAllChunks(true,true,true);
                }
            } catch (Exception x) { pause(x); }
        }

        private LevelChunk loaded(long key) {
            ChunkPos pos = new ChunkPos(key);
            return world.getChunkSource().getChunkNow(pos.x,pos.z);
        }
        private void select(long now) {
            for (int i=0; i<settings.chunksCheckedPerTick(); i++) {
                Long key = null;
                if (!sendPriority.isEmpty()) {
                    var priorities = sendPriority.iterator();
                    key = priorities.next();
                    priorities.remove();
                }
                if (key == null) key = justLoaded.poll();
                if (key == null) {
                    key = roundRobin.poll();
                    if (key == null) return;
                    if (journal.pending.contains(key)) roundRobin.offer(key);
                }
                if (areas.wholeChunk(key) || !journal.pending.contains(key) || needsFlush.contains(key) ||
                    retryAfter.getOrDefault(key,0L)>now || loaded(key)==null) continue;
                retryAfter.remove(key);
                readingKey = key;
                ChunkPos pos = new ChunkPos(key);
                reading = CompletableFuture.supplyAsync(() -> {
                    try { return Terrain.ChunkImage.decode(world,terrain.read(pos.x,pos.z)); }
                    catch (IOException x) { throw new CompletionException(x); }
                },reader);
                return;
            }
        }

        private static final class FlashLimit extends IOException {
            FlashLimit(String message) { super(message); }
        }

        private final class Work {
            final long key; final LevelChunk chunk; final Terrain.ChunkImage image;
            int cursor;
            final AtomicLong revision = new AtomicLong();
            final List<Integer> flash = new ArrayList<>();
            long scannedRevision;
            boolean changed;
            final BlockPos.MutableBlockPos position = new BlockPos.MutableBlockPos();
            final int minY = world.getMinBuildHeight();
            final int cells = (world.getMaxBuildHeight()-minY)*256;

            Work(long key,LevelChunk chunk,Terrain.ChunkImage image) { this.key=key; this.chunk=chunk; this.image=image; }

            private Map<Long,List<ItemEntity>> droppedByCell(ChunkPos cp) {
                Map<Long,List<ItemEntity>> index = new HashMap<>();
                AABB bounds = new AABB(cp.getMinBlockX(),minY,cp.getMinBlockZ(),
                    cp.getMinBlockX()+16,world.getMaxBuildHeight()+1,cp.getMinBlockZ()+16);
                for (ItemEntity item : world.getEntitiesOfClass(ItemEntity.class,bounds)) {
                    AABB bb = item.getBoundingBox();
                    for (int x=(int)Math.floor(bb.minX);x<=Math.floor(bb.maxX);x++)
                    for (int y=(int)Math.floor(bb.minY-0.125);y<=Math.floor(bb.maxY);y++)
                    for (int z=(int)Math.floor(bb.minZ);z<=Math.floor(bb.maxZ);z++) {
                        index.computeIfAbsent(BlockPos.asLong(x,y,z),key -> new ArrayList<>()).add(item);
                    }
                }
                return index;
            }

            private BlockState differingAt(ChunkPos cp,int index) {
                position.set(cp.getMinBlockX() + (index & 15), minY + (index >> 8), cp.getMinBlockZ() + ((index >> 4)&15));
                if (areas.masked(position)) return null;
                BlockState old = chunk.getBlockState(position);
                BlockState state = image.get(position);
                return state == old ? null : state;
            }

            boolean advance(int budget) throws IOException {
                ChunkPos cp = chunk.getPos();
                if (settings.mode() == CycleMode.PROTECTIVE) {
                    long rev = revision.get();
                    if (scannedRevision != rev) {
                        cursor = 0;
                        flash.clear();
                        scannedRevision = rev;
                    }
                    for (int i=0; i<budget && cursor<cells; i++,cursor++) {
                        if (differingAt(cp,cursor) == null) continue;
                        if (flash.size() >= settings.flashMaxWrites()) {
                            throw new FlashLimit("Protective flash limit reached for " + cp +
                                " (" + settings.flashMaxWrites() + " writes; increase the cap deliberately or reduce the diff)");
                        }
                        flash.add(cursor);
                    }
                    if (cursor < cells || scannedRevision != revision.get() || paused) return false;
                    if (!flash.isEmpty()) {
                        List<ServerPlayer> players = lethal == null ? List.of() : world.players();
                        Map<Long,List<ItemEntity>> ground = lethal == null ? Map.of() : droppedByCell(cp);
                        for (int index : flash) {
                            if (paused) return false;
                            BlockState state = differingAt(cp,index);
                            if (state != null) applyCell(state,players,ground);
                        }
                    }
                } else {
                    List<ServerPlayer> players = lethal == null ? List.of() : world.players();
                    Map<Long,List<ItemEntity>> ground = lethal == null ? Map.of() : droppedByCell(cp);
                    for (int i=0; i<budget && cursor<cells; i++,cursor++) {
                        if (paused) return false;
                        BlockState state = differingAt(cp,cursor);
                        if (state != null) applyCell(state,players,ground);
                    }
                }
                if (cursor != cells) return false;
                if (changed) chunk.setUnsaved(true);
                return true;
            }

            private void applyCell(BlockState state,List<ServerPlayer> players,Map<Long,List<ItemEntity>> ground) throws IOException {
                if(areas.masked(position))return;
                BlockState old = chunk.getBlockState(position);
                boolean lethalCell = lethal != null && !areas.masked(position);
                applying = position.immutable();
                target = state;
                if (lethalCell) lethal.beginWrite(position);
                try {
                    if (old.hasBlockEntity()) chunk.removeBlockEntity(position);
                    int flags = Block.UPDATE_CLIENTS | Block.UPDATE_SUPPRESS_DROPS;
                    if (!world.setBlock(position,state,flags) || chunk.getBlockState(position) != state) {
                        throw new IOException("Block write vetoed/changed by another mod at " + position);
                    }
                    changed = true;
                } finally {
                    applying = null;
                    target = null;
                    if (lethalCell) lethal.endWrite();
                }
                if (lethalCell) {
                    for (ItemEntity item : ground.getOrDefault(position.asLong(),List.of())) {
                        if (!item.isRemoved() && !areas.masked(item.blockPosition()) && lethal.inDropFootprint(position,item)) item.discard();
                    }
                    lethal.kill(lethal.threatened(position,state,players));
                }
            }
        }
    }
}
