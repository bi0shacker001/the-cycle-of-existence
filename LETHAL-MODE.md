# Lethal cycle mode (source alpha)

`lethalCycle=false` by default. When enabled in an isolated supported test, the home Overworld applies lethal rules only after a differing **unprotected** block is successfully restored. Equal/no-op cells, neighboring chunks, other dimensions, and protected city cells are not lethal from the cycle. The mode does not change normal falling, suffocation, or respawn elsewhere.

| Condition at the changed cell | Result |
| --- | --- |
| Player bounding box positively overlaps the restored collision shape (including partial blocks) | A server-side death, not a teleport. |
| Currently or delayed-finish breaking the exact target, or a successful use of the exact target within `lethalUseWindowTicks` (default two ticks); must still be within server block interaction range | Death even if airborne. Crosshair hover, idle old menus, stale/canceled uses and merely being close do not qualify. |
| Player standing on support that disappears, but not overlapping newly restored collision and not using/mining it | No direct kill; ordinary falling. |
| An item entity overlaps that edited block cell or rests immediately above its top | Delete it, including dropped block stacks. Item entities outside this footprint and in protected space are not swept. Unprotected world blocks follow the donor diff. Protected city blocks never receive direct automatic cycle writes. |
| Direct cycle death with `keepInventory=true` | Honor vanilla's preservation; pre-existing ground items in reset cells still disappear. |
| Direct cycle death with `keepInventory=false` | Suppress that death's captured drop collection; persistently mark those entity instances so delayed insertion of the same drop entities is canceled. Suppress directly attributed synchronous extra item spawns. This does not touch unrelated deaths, inventories, or player files. |

## Pack compatibility is a release blocker

The archived Lost Worlds alpha override records **Corail Tombstone 9.5.6**, mod ID `tombstone`, and **Curios API 9.6.1**, mod ID `curios`. The Tombstone override allows Overworld graves and separately enables player recovery and backups on death. An empty/suppressed vanilla drop list alone does not prove that its independent grave code, keys, recovery record, or later spawning code cannot recover the inventory. Curios also owns non-vanilla equipment slots. Arbitrary mods can create untagged, delayed item entities without any reliable association to the original death.

The mod therefore refuses **all terrain resets** if lethal mode is requested with those or another known unmanaged death/recovery handler. Tracking remains active and `/worldcycle status` and the server log identify the blocker. It does not quietly run an ordinary or partially lethal reset, and does not uninstall/disarm pack mods, disable ordinary deaths' recovery, change gamerules, or change pack configs. For this exact pack, lethal mode is not usable until death-scoped adapters have been implemented and passed the dedicated fixture. Existing player graves in changed unprotected cells follow the ordinary terrain diff; they are not mass-deleted from other cells. There is no version-verified Corail adapter for newly queued grave placement/recovery yet. Unknown mod and datapack death handlers cannot be reliably identified by mod ID alone.

Adapter acceptance requires the actual version's pre-persistence hooks to suppress grave, keys, item restoration, and backups specifically for these deaths (including after restart), while preserving unrelated deaths, and a Curios rule that does not keep items when vanilla `keepInventory=false` or drop them when true. Do not change the pack's global grave rules as a shortcut.

## Dedicated acceptance (not yet run)

- With lethal OFF, repeat the original fixture and ensure no direct deaths or special ground cleanup.
- On a recovery-mod-free NeoForge test fixture with lethal ON, fill the space containing a player, sample a partial collision shape, hover adjacent, stand above removed support, actively mine the exact target then abort, successfully use it within and outside the short window, try a canceled use, and use a nearby unchanged block. Confirm only resolved cell overlap or qualifying use/mining causes direct death. Confirm partial slab gaps, spectators, and protected boundaries. Check that a vetoed terrain write causes no lethal kill.
- Count ordinary and block-stack item entities touching changed cells, resting immediately above, sitting in an adjacent unaffected cell, and in a protected city. Confirm deletion is scoped. Check both KeepInventory settings, an unrelated simultaneous death, ordinary player inventory after respawn, and delayed re-insertion of a drop marked by the cycle across chunk reload. Re-test separate normal falling deaths to ensure no erroneous cycle attribution.
- With the actual pack or each unsupported recovery mod loaded, verify lethal mode reports blocked before any restore/death/deletion and tracking still records edits. Once adapters exist, additionally verify no death grave, backup, key, retained Curio, independently delayed drop, or corpse can restore the cycle inventory; repeat after restart, and confirm a normal death still behaves as configured.

Mapped entry points: [server game mode](https://mappings.dev/1.21.1/net/minecraft/server/level/ServerPlayerGameMode.html), [NeoForge drop event](https://raw.githubusercontent.com/neoforged/NeoForge/1.21.1/src/main/java/net/neoforged/neoforge/event/entity/living/LivingDropsEvent.java), [Corail Tombstone project](https://www.curseforge.com/minecraft/mc-mods/corail-tombstone).
