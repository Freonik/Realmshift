package cz.realmshift;

import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Finds a safe place to arrive in a realm: solid ground, two free blocks above it, no lava or water. Looks
 * around a starting point (usually the world's centre) in a widening spiral and generates the chunks it needs on the way (asynchronously,
 * one chunk at a time, so the server never freezes). Worlds with a roof (the Underworld) are searched from the
 * bottom up, the others on their surface.
 */
final class SpotFinder {

    /** Ground that hurts or that you fall through. */
    private static final Set<Material> BAD_GROUND = EnumSet.of(
            Material.LAVA, Material.WATER, Material.MAGMA_BLOCK, Material.CACTUS, Material.FIRE, Material.SOUL_FIRE,
            Material.CAMPFIRE, Material.SOUL_CAMPFIRE, Material.POWDER_SNOW, Material.SWEET_BERRY_BUSH,
            Material.POINTED_DRIPSTONE, Material.WITHER_ROSE, Material.BEDROCK, Material.SCULK_SENSOR,
            Material.CALIBRATED_SCULK_SENSOR, Material.SCULK_SHRIEKER);

    private static final int STEP = 3;      // chunks between two tries
    private static final int RINGS = 10;    // tries reach 10 * 3 = 30 chunks (480 blocks) from the centre

    private final Plugin plugin;

    SpotFinder(Plugin plugin) {
        this.plugin = plugin;
    }

    /** Completes with a safe location near the chunk cx, cz, or with null when there is none within reach. */
    CompletableFuture<Location> find(World world, int centreChunkX, int centreChunkZ) {
        List<int[]> chunks = spiral();
        for (int[] c : chunks) {
            c[0] += centreChunkX;
            c[1] += centreChunkZ;
        }
        CompletableFuture<Location> result = new CompletableFuture<>();
        tryNext(world, chunks, 0, result);
        return result;
    }

    private void tryNext(World world, List<int[]> chunks, int index, CompletableFuture<Location> result) {
        if (index >= chunks.size()) {
            result.complete(null);
            return;
        }
        int cx = chunks.get(index)[0];
        int cz = chunks.get(index)[1];
        world.getChunkAtAsync(cx, cz, true).whenComplete((chunk, error) -> {
            if (error != null || !plugin.isEnabled()) {
                result.complete(null);
                return;
            }
            Location found = searchChunk(world, cx, cz);
            if (found != null) {
                result.complete(found);
            } else {
                tryNext(world, chunks, index + 1, result);
            }
        });
    }

    /** The chunk around the centre first, then rings further and further out. */
    private static List<int[]> spiral() {
        List<int[]> out = new ArrayList<>();
        out.add(new int[]{0, 0});
        for (int ring = 1; ring <= RINGS; ring++) {
            for (int i = -ring; i <= ring; i++) {
                out.add(new int[]{i * STEP, -ring * STEP});
                out.add(new int[]{i * STEP, ring * STEP});
            }
            for (int i = -ring + 1; i <= ring - 1; i++) {
                out.add(new int[]{-ring * STEP, i * STEP});
                out.add(new int[]{ring * STEP, i * STEP});
            }
        }
        return out;
    }

    /** A few columns of one (loaded) chunk. */
    private static Location searchChunk(World world, int cx, int cz) {
        int[][] offsets = {{8, 8}, {3, 3}, {12, 12}, {3, 12}, {12, 3}};
        for (int[] o : offsets) {
            int x = (cx << 4) + o[0];
            int z = (cz << 4) + o[1];
            Location spot = world.hasCeiling() ? searchCave(world, x, z) : searchSurface(world, x, z);
            if (spot != null) {
                return spot;
            }
        }
        return null;
    }

    /** Nobody wants to arrive on top of a Farlands wall or a mountain peak. */
    private static final int MAX_SURFACE_Y = 160;

    private static Location searchSurface(World world, int x, int z) {
        int y = world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
        if (y <= world.getMinHeight() || y >= Math.min(world.getMaxHeight() - 3, MAX_SURFACE_Y)) {
            return null;
        }
        return isSafe(world, x, y, z) ? arrival(world, x, y, z) : null;
    }

    private static Location searchCave(World world, int x, int z) {
        int top = world.getMinHeight() + world.getLogicalHeight() - 4;
        // above the lava seas, below the roof
        for (int y = world.getMinHeight() + 30; y < top; y++) {
            if (isSafe(world, x, y, z)) {
                return arrival(world, x, y, z);
            }
        }
        return null;
    }

    /** Ground at y, free at y+1 and y+2, and no lava right next to the feet. */
    static boolean isSafe(World world, int x, int y, int z) {
        Block ground = world.getBlockAt(x, y, z);
        if (!ground.getType().isSolid() || BAD_GROUND.contains(ground.getType())) {
            return false;
        }
        for (int dy = 1; dy <= 2; dy++) {
            Block b = world.getBlockAt(x, y + dy, z);
            if (!b.isPassable() || b.isLiquid() || b.getType() == Material.FIRE || b.getType() == Material.SOUL_FIRE
                    || b.getType() == Material.POWDER_SNOW || b.getType() == Material.SWEET_BERRY_BUSH) {
                return false;
            }
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = 0; dy <= 2; dy++) {
                    if (world.getBlockAt(x + dx, y + dy, z + dz).getType() == Material.LAVA) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static Location arrival(World world, int x, int y, int z) {
        return new Location(world, x + 0.5, y + 1, z + 0.5);
    }

    /** Last resort (an open sea, say): a small platform of stone on the surface at the centre. */
    static Location platform(World world) {
        int y = world.hasCeiling()
                ? world.getMinHeight() + world.getLogicalHeight() / 2
                : Math.max(world.getSeaLevel(), world.getHighestBlockYAt(0, 0, HeightMap.WORLD_SURFACE));
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                world.getBlockAt(dx, y, dz).setType(Material.STONE_BRICKS);
                for (int dy = 1; dy <= 3; dy++) {
                    world.getBlockAt(dx, y + dy, dz).setType(Material.AIR);
                }
            }
        }
        return new Location(world, 0.5, y + 1, 0.5);
    }
}
