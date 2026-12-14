package cz.realmshift;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.SpawnCategory;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Tameable;
import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;

/**
 * The Underworld (the nether below its bedrock floor, y < 0) can't be changed: no breaking or placing blocks, no
 * explosions, fire, pistons or spreading sculk - and nothing spawns there. Players with
 * realmshift.underworld.bypass (nobody by default) can still build.
 */
final class Underworld implements Listener {

    static final NamespacedKey NETHER = NamespacedKey.minecraft("the_nether");
    static final int TOP = 0;

    private final JavaPlugin plugin;
    private boolean enabled;
    private boolean animalsOff;

    Underworld(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        reload();
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    void reload() {
        enabled = plugin.getConfig().getBoolean("underworld.protect", true);
        animalsOff = plugin.getConfig().getBoolean("far-lands-without-animals", true);
    }

    static boolean isUnderworld(World world, int y) {
        return y < TOP && world.getKey().equals(NETHER);
    }

    static boolean isUnderworld(Location l) {
        return l.getWorld() != null && isUnderworld(l.getWorld(), l.getBlockY());
    }

    private boolean locked(Block b) {
        return enabled && isUnderworld(b.getWorld(), b.getY());
    }

    private boolean locked(Block b, Player p) {
        return locked(b) && (p == null || !p.hasPermission("realmshift.underworld.bypass"));
    }

    private boolean anyLocked(List<Block> blocks) {
        for (Block b : blocks) {
            if (locked(b)) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- players

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        cancelIf(e, locked(e.getBlock(), e.getPlayer()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        boolean locked = locked(e.getBlock(), e.getPlayer());
        if (!locked && e instanceof BlockMultiPlaceEvent multi) {
            for (BlockState s : multi.getReplacedBlockStates()) {
                locked |= locked(s.getBlock(), e.getPlayer());
            }
        }
        cancelIf(e, locked);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent e) {
        cancelIf(e, locked(e.getBlock(), e.getPlayer()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent e) {
        cancelIf(e, locked(e.getBlock(), e.getPlayer()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onHangingPlace(HangingPlaceEvent e) {
        cancelIf(e, locked(e.getBlock(), e.getPlayer()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onHangingBreak(HangingBreakEvent e) {
        cancelIf(e, enabled && isUnderworld(e.getEntity().getLocation()));
    }

    // ---------------------------------------------------------------- the world itself

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        e.blockList().removeIf(this::locked);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        e.blockList().removeIf(this::locked);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) {
        cancelIf(e, locked(e.getBlock()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent e) {
        cancelIf(e, locked(e.getBlock(), e.getPlayer()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent e) {
        cancelIf(e, locked(e.getBlock()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onForm(BlockFormEvent e) {
        cancelIf(e, locked(e.getBlock()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onFade(BlockFadeEvent e) {
        cancelIf(e, locked(e.getBlock()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) {
        cancelIf(e, locked(e.getToBlock()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onLeaves(LeavesDecayEvent e) {
        cancelIf(e, locked(e.getBlock()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        // where the head and every pushed block go (with slime blocks they aren't one line in front of the piston)
        boolean into = locked(e.getBlock().getRelative(e.getDirection()));
        for (Block b : e.getBlocks()) {
            into |= locked(b.getRelative(e.getDirection()));
        }
        cancelIf(e, into || locked(e.getBlock()) || anyLocked(e.getBlocks()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        cancelIf(e, locked(e.getBlock()) || anyLocked(e.getBlocks()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent e) {
        cancelIf(e, locked(e.getBlock()));
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onGrow(StructureGrowEvent e) {
        e.getBlocks().removeIf(s -> locked(s.getBlock()));
    }

    /** No nether portal may be built into the Underworld (a portal there could not be broken again). */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPortal(PortalCreateEvent e) {
        for (BlockState s : e.getBlocks()) {
            if (locked(s.getBlock())) {
                e.setCancelled(true);
                return;
            }
        }
    }

    // ---------------------------------------------------------------- nothing spawns

    /** From the Far Lands outwards no animals spawn by themselves (natural spawns and with new chunks), and in the
     * Far Lands themselves (and their strips between the rings) no monsters either. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onAnimalSpawn(CreatureSpawnEvent e) {
        Location l = e.getLocation();
        if (!animalsOff || l.getWorld().getEnvironment() != World.Environment.NORMAL) {
            return;
        }
        SpawnCategory category = e.getEntity().getSpawnCategory();
        boolean off = category == SpawnCategory.ANIMAL
                ? Zones.distance(l.getX(), l.getZ()) >= Zones.START.get("classic")
                : category == SpawnCategory.MONSTER && Zones.at(l.getX(), l.getZ()).equals("classic");
        if (!off) {
            return;
        }
        switch (e.getSpawnReason()) {
            case NATURAL, CHUNK_GEN, DEFAULT -> e.setCancelled(true);
            default -> {
            }
        }
    }

    /** Whatever got past the spawn events: an animal from the Far Lands on, or a monster in the Far Lands' own
     * strips, that came by itself (spawned or with its chunk) is taken away as it enters the world - also the ones
     * from before, when their chunk loads. Named and tamed ones stay. */
    @EventHandler
    public void onAdd(EntityAddToWorldEvent e) {
        Entity en = e.getEntity();
        if (!animalsOff || en.getWorld().getEnvironment() != World.Environment.NORMAL || en.customName() != null
                || en instanceof Tameable t && t.isTamed()) {
            return;
        }
        CreatureSpawnEvent.SpawnReason reason = en.getEntitySpawnReason();
        if (reason != CreatureSpawnEvent.SpawnReason.NATURAL && reason != CreatureSpawnEvent.SpawnReason.CHUNK_GEN) {
            return;
        }
        SpawnCategory category = en.getSpawnCategory();
        Location l = en.getLocation();
        boolean gone = category == SpawnCategory.ANIMAL
                ? Zones.distance(l.getX(), l.getZ()) >= Zones.START.get("classic")
                : category == SpawnCategory.MONSTER && Zones.at(l.getX(), l.getZ()).equals("classic");
        if (gone) {
            Bukkit.getScheduler().runTask(plugin, en::remove);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent e) {
        if (!enabled || !isUnderworld(e.getLocation())) {
            return;
        }
        switch (e.getSpawnReason()) {
            case COMMAND, CUSTOM -> {
                // admins and other plugins still can
            }
            default -> e.setCancelled(true);
        }
    }

    private static void cancelIf(Cancellable e, boolean cancel) {
        if (cancel) {
            e.setCancelled(true);
        }
    }
}
