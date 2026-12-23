# WWL permanent whole-chunk protection (feature branch)
Actual persistent Overworld Cycle resets load the existing durable registry
before constructing the Engine. Legacy protected cuboids remain compatible;
whole chunks are an additional exact mask, not a reinterpretation of cuboids
or the Amnesiac player-pin region. Missing/mismatched/corrupt protected registry
fails closed; rule migration is explicit. No default live config changed.

Trusted WWL loader integration, on actual Overworld server thread:
- derive the normal whole-city planning footprint and Cycle protected extent
  from actual seed and settings, before any authored native writes;
- call `WorldCycle.reserveProtectedChunkKeys(ServerLevel,String,long[])`
  using the active shared rules SHA and explicit native ChunkPos.toLong keys
  of the authorized region. No fixed prebuilt fixture, radius inference or
  certificate. It loads/creates a persistent world UUID, checks loaded world's
  actual seed and build height, persists monotonic chunk additions before
  returning the current snapshot JSON. It refuses disabled/Amnesiac mode.
- `WorldCycle.protectedChunkSnapshot(ServerLevel,String)` returns same
  current identity/rules/revision exact mask before publication. Changes
  trigger ordinary consistency replan, not an external approval gate.

At engine startup, load checks independently persisted per-world UID and actual
seed. The recorded rules identity remains authoritative for already-protected
chunks; a new rules digest cannot silently remove or reinterpret those chunks.
Before generation, generator must present current shared rules SHA. On changing
rules, explicit migration is necessary.

Persistent Cycle donor comparison, direct write/neighbor callback guard,
tracking, loaded-chunk send gating and scheduling all read the same mask.
Newly permanent-protected outstanding dirty and pending journal entries use
existing ACK/QUEUE/ACK sequence after the registry is persisted. Restart
retries cleanup if interrupted rather than re-authorizing reset. No WAL format
change. Failed registry health prevents journal pruning and terrain reset.

Hosted CI compiles NeoForge and Java 21, tests registry persistence and
identity, and uses disposable actual server smoke to test loaded protected
negative chunk and adjacent unprotected reset, chest preservation, restart
and legacy box coexistence. Not a production deploy. Actual dynamic generator
call and native wall/trail emission are still companion-engine integration
work; not advertised as a complete playable feature before these tests.

The native worker can call `WorldCycle.acquireProtectedChunkLease(world,rules)`
and hold its immutable `activeSnapshotJson()` through each physical generation
or publication commit. Close on the acquiring thread. Registry extension takes
a nonblocking write lock: if another worker has a lease, the server-thread
caller must retry at a safe tick before authoring, avoiding server-thread
deadlock. This is consistency across actual active state, not a generation
certificate. No cross-world lease, no implicit mask removal.

Youer plans before ServerLevel creation. On actual `ServerAboutToStartEvent`,
call `WorldCycle.reserveConfiguredStartupProtection(MinecraftServer,rules)`.
It derives the seed from the actual server WorldData and height from actual
Overworld LevelStem. It loads the existing durable registry or persists the
explicit Cycle-owned configured chunk regions. Example configuration syntax
(not a default or arbitrary world extent): `wwlProtectedRegion.starting-city=
cx1,cz1,cx2,cz2`, inclusive native chunk coordinates. The server operator
or explicit Cycle region planner chooses the bounds, including suitable
exploration land. No configured region and no existing registry is refused.
Later actual ServerLevel join checks actual server/seed/height and binds
the same store. Native workers can lease the exact same snapshot before
the persistent reset engine starts. Existing masks are never shrunk.

## Automatic fresh city region transaction
Normal new-world planning uses Cycle's `wwlProtectionExteriorBlocks` rule
(default 128, valid range 100–1024; rounded upward to whole chunks). This is
the actual configured Cycle-owned padding, not a path generator's guessed
radius. `startupProtectionPaddingBlocks(server,rules)` exposes it only for
native survey coverage; exact ownership is still resolved by Cycle.
`proposeStartupProtection(server,rules,geometryChunkBounds)` consumes exact
same-run city terrain + wall + gate/bridge footprint bounds in native chunk
coordinates. It returns a **proposed-runtime**, planning-only snapshot.
The proposal is held in memory; rejected candidates do not create registry
files or permanent chunks. The native loader calls
`adoptStartupProtection(server,rules,proposalDigest)` only after successful
same-run geometry/native preflight. Cycle validates its own pending proposal,
unchanged policy, actual world/rules identity, and base registry revision, then
durably persists the exact monotonic chunk set before returning an
**active-runtime** snapshot with identical semantic digest. No native writes
are permitted on proposed status. The explicit rectangle configuration is
an operator/test override, not a prerequisite for automatic generation.
