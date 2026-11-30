package cz.realmshift;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.TreeType;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.generator.BlockPopulator;
import org.bukkit.generator.LimitedRegion;
import org.bukkit.generator.WorldInfo;

import java.util.Random;

/**
 * Finishes the generated chunks. Takes out the lava the terrain generator puts into air where it shouldn't. Minecraft fills every open space below
 * y -54 with lava, and in the nether every open space below its lava sea (y 32): without this the Void would have
 * a lava sea at its bottom and the Underworld would be full of lava. Runs once per chunk, while it is generated.
 * The Underworld keeps lava only in the Fire, as lava lakes on its floor (up to
 * y -101).
 */
final class Drain extends BlockPopulator {

    /** Below this y the overworld's generator puts lava instead of air. */
    private static final int OVERWORLD_LAVA_TOP = -54;
    /** The far rings (Flowery Plains onwards) have no lava sea at the bottom; minus the blend and a margin. */
    private static final double FAR_RINGS = Zones.START.get("flowery_plains") - 25 - 24;
    /** The Underworld keeps its lava below this y. */
    private static final int UNDERWORLD_LAVA_LAKES = -128;
    private static final int FIRE_LAVA_LAKES = -101;
    private static final NamespacedKey FIRE = new NamespacedKey("realmshift", "underworld_fire");
    private static final NamespacedKey FROST = new NamespacedKey("realmshift", "underworld_frost");
    /** The Underworld's floor lies below this. */
    private static final int FLOOR_SEARCH = -70;

    private final boolean nether;

    private Drain(boolean nether) {
        this.nether = nether;
    }

    /** The populator for a world, or null when the world needs none. */
    static Drain of(World world) {
        if (world.getKey().equals(NamespacedKey.minecraft("overworld"))) {
            return new Drain(false);
        }
        if (world.getKey().equals(Underworld.NETHER)) {
            return new Drain(true);
        }
        return null;
    }

    @Override
    public void populate(WorldInfo info, Random random, int chunkX, int chunkZ, LimitedRegion region) {
        int x0 = chunkX << 4;
        int z0 = chunkZ << 4;
        int from;
        int to;
        if (nether) {
            from = Math.max(info.getMinHeight(), UNDERWORLD_LAVA_LAKES);
            to = Underworld.TOP - 1;
            if (info.getMinHeight() >= Underworld.TOP) {
                return; // no Underworld in this nether
            }
        } else {
            double nearest = Math.hypot(Math.max(0, Math.abs(x0 + 8) - 8), Math.max(0, Math.abs(z0 + 8) - 8));
            if (nearest < FAR_RINGS) {
                return;
            }
            from = info.getMinHeight();
            to = OVERWORLD_LAVA_TOP;
        }
        for (int x = x0; x < x0 + 16; x++) {
            for (int z = z0; z < z0 + 16; z++) {
                int start = from;
                if (nether && region.getBiome(x, FIRE_LAVA_LAKES, z).getKey().equals(FIRE)) {
                    start = FIRE_LAVA_LAKES;
                }
                for (int y = start; y <= to; y++) {
                    if (region.getType(x, y, z) == Material.LAVA) {
                        region.setType(x, y, z, Material.AIR);
                    }
                }
            }
        }
        if (nether) {
            frost(random, x0, z0, region);
        }
    }

    /**
     * The Frost's spruces (now and then a giant one) and stone boulders. Placed here, not by the datapack: when the
     * datapack's features are placed, the Underworld is still full of lava.
     */
    private static void frost(Random random, int x0, int z0, LimitedRegion region) {
        for (int i = 0; i < 4; i++) {
            int x = x0 + 2 + random.nextInt(12);
            int z = z0 + 2 + random.nextInt(12);
            if (!region.getBiome(x, FLOOR_SEARCH - 30, z).getKey().equals(FROST)) {
                return;
            }
            int y = floor(region, x, z);
            if (y == Integer.MIN_VALUE || region.getType(x, y, z) != Material.SNOW_BLOCK) {
                continue;
            }
            if (i < 3) {
                TreeType type = random.nextInt(6) == 0 ? TreeType.MEGA_REDWOOD
                        : random.nextBoolean() ? TreeType.REDWOOD : TreeType.TALL_REDWOOD;
                region.generateTree(new Location(null, x, y + 1, z), random, type);
            } else if (random.nextInt(3) == 0) {
                boulder(random, x, y, z, region);
            }
        }
    }

    /** The first solid block below the open space under the nether's floor, or MIN_VALUE. */
    private static int floor(LimitedRegion region, int x, int z) {
        for (int y = FLOOR_SEARCH; y > FLOOR_SEARCH - 50; y--) {
            Material m = region.getType(x, y, z);
            if (!m.isAir()) {
                return m.isSolid() ? y : Integer.MIN_VALUE;
            }
        }
        return Integer.MIN_VALUE;
    }

    private static void boulder(Random random, int cx, int cy, int cz, LimitedRegion region) {
        int r = 1 + random.nextInt(2);
        for (int x = -r; x <= r; x++) {
            for (int y = 0; y <= r + 1; y++) {
                for (int z = -r; z <= r; z++) {
                    if (x * x + (y - 1) * (y - 1) + z * z <= r * r + 1 && region.isInRegion(cx + x, cy + y, cz + z)
                            && region.getType(cx + x, cy + y, cz + z).isAir()) {
                        region.setType(cx + x, cy + y, cz + z,
                                random.nextInt(4) == 0 ? Material.MOSSY_COBBLESTONE : Material.COBBLESTONE);
                    }
                }
            }
        }
    }
}
