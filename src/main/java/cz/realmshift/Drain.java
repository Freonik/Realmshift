package cz.realmshift;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.generator.BlockPopulator;
import org.bukkit.generator.LimitedRegion;
import org.bukkit.generator.WorldInfo;

import java.util.Random;

/**
 * Takes out the lava the terrain generator puts into air where it shouldn't. Minecraft fills every open space below
 * y -54 with lava, and in the nether every open space below its lava sea (y 32): without this the Void would have
 * a lava sea at its bottom and the Underworld would be full of lava. Runs once per chunk, while it is generated.
 * The Underworld keeps the lava at its very bottom (below y -112), as lava lakes on its floor - in the Fire up to
 * y -90.
 */
final class Drain extends BlockPopulator {

    /** Below this y the overworld's generator puts lava instead of air. */
    private static final int OVERWORLD_LAVA_TOP = -54;
    /** The far rings (Flowery Plains onwards) have no lava sea at the bottom; minus the blend and a margin. */
    private static final double FAR_RINGS = Zones.START.get("flowery_plains") - 25 - 24;
    /** The Underworld keeps its lava below this y. */
    private static final int UNDERWORLD_LAVA_LAKES = -112;
    private static final int FIRE_LAVA_LAKES = -90;
    private static final NamespacedKey FIRE = new NamespacedKey("realmshift", "underworld_fire");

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
    }
}
