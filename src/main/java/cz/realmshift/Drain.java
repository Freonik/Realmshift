package cz.realmshift;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.TreeType;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.entity.EntityType;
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
 * y -329).
 */
final class Drain extends BlockPopulator {

    /** Below this y the overworld's generator puts lava instead of air. */
    private static final int OVERWORLD_LAVA_TOP = -54;
    /** From the Far Lands outwards there is no lava at the bottom (minus a margin). */
    private static final double FAR_RINGS = Zones.START.get("classic") - 100;
    private static final NamespacedKey CHUNKS = new NamespacedKey("realmshift", "chunks");
    private static final NamespacedKey DECAY = new NamespacedKey("realmshift", "decay");
    private static final NamespacedKey FURTHERLANDS = new NamespacedKey("realmshift", "furtherlands");
    private static final NamespacedKey VOID = new NamespacedKey("realmshift", "voidlands");
    /** In the Void, one chunk in this many gets a small floating island with a tree. */
    private static final int VOID_ISLAND_CHUNKS = 50;
    /** In the Chunks, this share of chunks is missing. */
    private static final int MISSING_CHUNKS_PERCENT = 40;
    /** The Underworld keeps its lava below this y. */
    private static final int UNDERWORLD_LAVA_LAKES = -368;
    private static final int FIRE_LAVA_LAKES = -329;
    private static final NamespacedKey FIRE = new NamespacedKey("realmshift", "underworld_fire");
    private static final NamespacedKey FROST = new NamespacedKey("realmshift", "underworld_frost");
    /** The Underworld's floor lies below this. */
    private static final int FLOOR_SEARCH = -295;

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
            islandTree(random, x0, z0, region);
            double nearest = Zones.distance(Math.max(0, Math.abs(x0 + 8) - 8), Math.max(0, Math.abs(z0 + 8) - 8));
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
            decorate(random, x0, z0, region);
        } else {
            farRings(info, chunkX, chunkZ, region);
        }
    }

    /**
     * What a density function can't do, because it needs whole chunks: the Chunks lose whole chunks down to the
     * void, the Decay repeats one chunk of Far Lands that falls apart block by block, and the Furtherlands get their
     * building.
     */
    /** The Great Sea's islands (south half, along the middle of its ring): very rarely a tree. */
    private static void islandTree(Random random, int x0, int z0, LimitedRegion region) {
        double d = Math.hypot(x0 + 8, z0 + 8);
        double middle = Zones.START.get("great_sea") + 2500;
        if (z0 < 0 || Math.abs(d - middle) > 400 || random.nextInt(30) != 0) {
            return;
        }
        for (int i = 0; i < 6; i++) {
            int x = x0 + 3 + random.nextInt(10);
            int z = z0 + 3 + random.nextInt(10);
            for (int y = 70; y >= 64; y--) {
                Material m = region.getType(x, y, z);
                if (m == Material.GRASS_BLOCK) {
                    region.generateTree(new Location(null, x, y + 1, z), random, TreeType.TREE);
                    return;
                }
                if (!m.isAir()) {
                    break;
                }
            }
        }
    }

    private static void farRings(WorldInfo info, int chunkX, int chunkZ, LimitedRegion region) {
        int x0 = chunkX << 4;
        int z0 = chunkZ << 4;
        NamespacedKey biome = region.getBiome(x0 + 8, 100, z0 + 8).getKey();
        int minY = info.getMinHeight();
        int maxY = info.getMaxHeight();
        if (Zones.at(x0 + 8, z0 + 8).equals("floating")) {
            // the Floating Islands carry vanilla's biomes, lakes and springs too: no water or lava up there
            for (int x = x0; x < x0 + 16; x++) {
                for (int z = z0; z < z0 + 16; z++) {
                    for (int y = minY; y < maxY; y++) {
                        Material m = region.getType(x, y, z);
                        if (m == Material.WATER || m == Material.LAVA) {
                            region.setType(x, y, z, Material.AIR);
                        }
                    }
                }
            }
        } else if (biome.equals(CHUNKS)) {
            long h = (chunkX * 341873128712L + chunkZ * 132897987541L) * 0x5DEECE66DL;
            if (Math.floorMod(h >>> 17, 100) < MISSING_CHUNKS_PERCENT) {
                clear(region, x0, z0, minY, maxY, (x, z) -> true);
            }
        } else if (biome.equals(DECAY)) {
            double d = Zones.distance(x0 + 8, z0 + 8);
            double start = Zones.START.get("decay");
            decay(region, chunkX, chunkZ, minY, maxY, Math.min(1, Math.max(0, (d - start) / Zones.DECAY)),
                    new Random(chunkX * 341873128712L + chunkZ * 132897987541L));
        } else if (biome.equals(VOID)) {
            Random r = new Random(chunkX * 341873128712L + chunkZ * 132897987541L + 7);
            if (r.nextInt(VOID_ISLAND_CHUNKS) == 0) {
                voidIsland(region, x0 + 8, 70 + r.nextInt(90), z0 + 8, r);
            }
        } else if (biome.equals(FURTHERLANDS)) {
            building(region, x0, z0, minY, maxY);
        }
    }

    // the Decay
    private static final EntityType[] SPAWNER_MOBS = {EntityType.ZOMBIE, EntityType.SKELETON, EntityType.SPIDER,
            EntityType.CAVE_SPIDER};
    private static final Material[] PLANTS = {Material.SHORT_GRASS, Material.SHORT_GRASS, Material.SHORT_GRASS,
            Material.SHORT_GRASS, Material.SHORT_GRASS, Material.SHORT_GRASS, Material.POPPY, Material.POPPY,
            Material.DANDELION, Material.CORNFLOWER};
    /** from this far into the Decay (0-1) a sea lies under what is left of it */
    private static final double DECAY_SEA_FROM = 0.6;
    private static final int SEA_LEVEL = 63;
    /** the grass is only on the wall's top (the datapack's surface) */
    private static final int DECAY_TOP_FROM = 290;

    /**
     * The Decay: the Far Lands' wall (the datapack makes it, and like the Far Lands' it never changes along the way
     * out, so every chunk of a row going outwards is the same) falling apart block by block: the further out, the more
     * of its blocks are gone and the more of the rest is bedrock, until only scattered blocks hang in the void. On the
     * row's top grass and flowers; in every third row a dungeon in the wall, in one row in 500 a huge old tree - all of it the
     * same in every chunk of the row, so it repeats outwards with the wall. Like the Far Lands, the rows run along x
     * where x is the bigger coordinate, elsewhere along z.
     */
    private static void decay(LimitedRegion region, int chunkX, int chunkZ, int minY, int maxY, double progress,
                              Random random) {
        int x0 = chunkX << 4;
        int z0 = chunkZ << 4;
        boolean sea = progress >= DECAY_SEA_FROM;
        if (progress >= 0.97) {
            clear(region, x0, z0, minY, maxY, (x, z) -> true);
            if (sea) {
                flood(region, x0, z0, minY);
            }
            return;
        }
        boolean alongX = Math.abs(x0 + 8) >= Math.abs(z0 + 8);
        int row = alongX ? chunkZ : chunkX;
        int hash = Math.floorMod(row * 73856093 ^ (alongX ? 19349663 : 83492791), 1 << 20);
        // what lies on the row: it depends only on the position across and the height, so it repeats along the row
        for (int a = 0; a < 16; a++) {
            for (int i = 0; i < 16; i++) {
                int wx = alongX ? x0 + a : x0 + i, wz = alongX ? z0 + i : z0 + a;
                int across = alongX ? wz : wx;
                for (int y = maxY - 2; y >= DECAY_TOP_FROM; y--) {
                    if (region.getType(wx, y, wz) == Material.GRASS_BLOCK) {
                        long h = (across * 341873128712L + y * 132897987541L) * 0x5DEECE66DL;
                        if (Math.floorMod(h >>> 17, 4) == 0 && region.getType(wx, y + 1, wz).isAir()) {
                            region.setType(wx, y + 1, wz, PLANTS[Math.floorMod(h >>> 23, PLANTS.length)]);
                        }
                        break;
                    }
                }
            }
        }
        if (hash % 3 == 0) {  // a dungeon in the wall, the same spot in every chunk of the row
            int i = 4 + (hash / 3) % 8;
            int y = minY + 60 + (hash / 41) % Math.max(1, DECAY_TOP_FROM - minY - 90);
            int cx = alongX ? x0 + 8 : x0 + i, cz = alongX ? z0 + i : z0 + 8;
            dungeon(region, cx, y, cz, SPAWNER_MOBS[Math.floorMod(row, SPAWNER_MOBS.length)], new Random(hash));
        }
        if (hash % 500 == 1) {  // the legendary tree, on the top in the middle of the row
            legendaryTree(region, alongX, x0, z0, maxY, new Random(20261201L + row));
        }
        // falling apart: blocks gone, some of the rest bedrock; plants go with the block they stood on
        double t = Math.max(0, (progress - 0.06) / 0.91);
        double gone = Math.min(1, Math.pow(t, 1.3));
        double bedrock = Math.min(1, Math.max(0, (progress - 0.4) / 0.5)) * 0.3;
        if (gone <= 0) {
            return;
        }
        for (int x = x0; x < x0 + 16; x++) {
            for (int z = z0; z < z0 + 16; z++) {
                boolean below = false;
                for (int y = minY; y < maxY; y++) {
                    Material m = region.getType(x, y, z);
                    if (m.isAir()) {
                        below = false;
                    } else if (!m.isSolid() && !below && m != Material.OAK_LEAVES) {
                        region.setType(x, y, z, Material.AIR);  // a plant whose ground is gone
                        below = false;
                    } else if (random.nextDouble() < gone) {
                        region.setType(x, y, z, Material.AIR);
                        below = false;
                    } else {
                        if (m.isSolid() && m != Material.SPAWNER && random.nextDouble() < bedrock) {
                            region.setType(x, y, z, Material.BEDROCK);
                        }
                        below = true;
                    }
                }
            }
        }
        if (sea) {
            flood(region, x0, z0, minY);
        }
    }

    /** A dungeon like vanilla's: a cobblestone room (mossy here and there) with a mob spawner and two chests. */
    private static void dungeon(LimitedRegion region, int cx, int y, int cz, EntityType mob, Random r) {
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (int dy = 0; dy <= 4; dy++) {
                    int x = cx + dx, z = cz + dz, py = y + dy;
                    if (!region.isInRegion(x, py, z)) {
                        continue;
                    }
                    boolean shell = Math.abs(dx) == 3 || Math.abs(dz) == 3 || dy == 0 || dy == 4;
                    region.setType(x, py, z, !shell ? Material.AIR
                            : (dy == 0 && r.nextInt(3) > 0) || r.nextInt(4) == 0 ? Material.MOSSY_COBBLESTONE
                            : Material.COBBLESTONE);
                }
            }
        }
        region.setType(cx, y + 1, cz, Material.SPAWNER);
        if (region.getBlockState(cx, y + 1, cz) instanceof CreatureSpawner spawner) {
            spawner.setSpawnedType(mob);
            spawner.update(true, false);
        }
        int[][] chests = {{-2, 0}, {2, 0}, {0, -2}, {0, 2}};
        for (int k = 0; k < 2; k++) {
            int[] c = chests[(k * 2 + r.nextInt(2)) % 4];
            int x = cx + c[0], z = cz + c[1];
            region.setType(x, y + 1, z, Material.CHEST);
            if (region.getBlockState(x, y + 1, z) instanceof org.bukkit.block.Chest chest) {
                chest.setLootTable(org.bukkit.loot.LootTables.SIMPLE_DUNGEON.getLootTable(),
                        r.nextLong() ^ (x * 341873128712L + z * 132897987541L));  // (other loot in each copy)
                chest.update(true, false);
            }
        }
    }

    /** Further out the Decay falls apart into a sea: everything below sea level that isn't a block is water. */
    private static void flood(LimitedRegion region, int x0, int z0, int minY) {
        for (int x = x0; x < x0 + 16; x++) {
            for (int z = z0; z < z0 + 16; z++) {
                for (int y = minY; y < SEA_LEVEL; y++) {
                    if (region.getType(x, y, z).isAir()) {
                        region.setType(x, y, z, Material.WATER);
                    }
                }
            }
        }
    }

    /** A huge old oak: a 2x2 trunk 16-21 high under a ball of leaves, on the highest grass in the chunk's middle. */
    private static void legendaryTree(LimitedRegion region, boolean alongX, int x0, int z0, int maxY, Random r) {
        int ground = -1;
        for (int y = maxY - 2; y >= DECAY_TOP_FROM; y--) {
            if (region.getType(x0 + 8, y, z0 + 8) == Material.GRASS_BLOCK) {
                ground = y;
                break;
            }
        }
        if (ground < 0) {
            return;
        }
        int height = 16 + r.nextInt(6);
        int cy = ground + height;
        org.bukkit.block.data.type.Leaves leaves = (org.bukkit.block.data.type.Leaves) Material.OAK_LEAVES.createBlockData();
        leaves.setPersistent(true);
        for (int a = 1; a < 15; a++) {
            for (int i = 1; i < 15; i++) {
                for (int y = cy - 5; y <= cy + 5 && y < maxY; y++) {
                    double da = a - 7.5, di = i - 7.5, dy = (y - cy) * 1.3;
                    if (da * da + dy * dy + di * di <= 42 && region.getType(x0 + a, y, z0 + i).isAir()) {
                        region.setBlockData(x0 + a, y, z0 + i, leaves);
                    }
                }
            }
        }
        for (int y = ground + 1; y <= ground + height && y < maxY; y++) {
            for (int a = 7; a <= 8; a++) {
                for (int i = 7; i <= 8; i++) {
                    region.setType(x0 + a, y, z0 + i, Material.OAK_LOG);
                }
            }
        }
    }

    /** A small floating island: a rounded clump of stone and dirt under grass, with one tree on it. */
    private static void voidIsland(LimitedRegion region, int cx, int cy, int cz, Random r) {
        int radius = 4 + r.nextInt(3);
        for (int x = -radius; x <= radius; x++) {
            for (int z = -radius; z <= radius; z++) {
                double edge = Math.sqrt(x * x + z * z);
                if (edge > radius + 0.3) {
                    continue;
                }
                int depth = (int) Math.round((radius - edge) * 1.3) + 1; // deeper in the middle
                for (int k = 0; k < depth; k++) {
                    Material m = k == 0 ? Material.GRASS_BLOCK : k < 3 ? Material.DIRT : Material.STONE;
                    set(region, cx + x, cy - k, cz + z, m);
                }
            }
        }
        region.generateTree(new Location(null, cx, cy + 1, cz), r, TreeType.TREE);
    }

    private interface Columns {
        boolean test(int x, int z);
    }

    private static void clear(LimitedRegion region, int x0, int z0, int minY, int maxY, Columns which) {
        for (int x = x0; x < x0 + 16; x++) {
            for (int z = z0; z < z0 + 16; z++) {
                if (!which.test(x, z)) {
                    continue;
                }
                for (int y = minY; y < maxY; y++) {
                    if (!region.getType(x, y, z).isAir()) {
                        region.setType(x, y, z, Material.AIR);
                    }
                }
            }
        }
    }

    /** A huge empty building standing in the void: floors every 40 blocks with wide openings, on a grid of pillars. */
    private static void building(LimitedRegion region, int x0, int z0, int minY, int maxY) {
        for (int x = x0; x < x0 + 16; x++) {
            for (int z = z0; z < z0 + 16; z++) {
                int gx = Math.floorMod(x, 32);
                int gz = Math.floorMod(z, 32);
                boolean pillar = gx < 3 && gz < 3;
                boolean opening = gx >= 10 && gx < 22 && gz >= 10 && gz < 22;
                for (int y = minY + 24; y < maxY - 16; y++) {
                    int level = Math.floorMod(y, 40);
                    Material m = null;
                    if (pillar) {
                        m = Material.POLISHED_ANDESITE;
                    } else if (level < 2 && !opening) {
                        m = level == 0 ? Material.STONE_BRICKS : Material.SMOOTH_STONE;
                    } else if (level == 2 && (gx == 3 || gz == 3) && !opening) {
                        m = Material.STONE_BRICK_WALL;
                    }
                    if (m != null) {
                        region.setType(x, y, z, m);
                    }
                }
            }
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

    private static final NamespacedKey PLAIN = new NamespacedKey("realmshift", "underworld");
    private static final NamespacedKey MAZE = new NamespacedKey("realmshift", "underworld_maze");
    /** One chunk in this many gets green crystals, one in this many a ruin (on the plain only). */
    private static final int CRYSTAL_CHUNKS = 90;
    private static final int RUIN_CHUNKS = 2500;

    /** Now and then green crystals on the Underworld's plain and in the maze, very rarely a ruin (one of the built ones) on the plain. */
    private static void decorate(Random random, int x0, int z0, LimitedRegion region) {
        NamespacedKey biome = region.getBiome(x0 + 8, FLOOR_SEARCH - 30, z0 + 8).getKey();
        boolean plain = biome.equals(PLAIN);
        if (!plain && !biome.equals(MAZE)) {
            return;
        }
        if (random.nextInt(CRYSTAL_CHUNKS) == 0) {
            int x = x0 + 4 + random.nextInt(8);
            int z = z0 + 4 + random.nextInt(8);
            int y = floor(region, x, z);
            if (y != Integer.MIN_VALUE) {
                crystals(random, x, y + 1, z, region);
            }
        }
        if (plain && random.nextInt(RUIN_CHUNKS) == 0) {
            int y = floor(region, x0 + 8, z0 + 8);
            if (y != Integer.MIN_VALUE) {
                Ruins.place(random, x0 + 8, y, z0 + 8, region);
            }
        }
    }

    /** A cluster of leaning green glass spikes. */
    private static void crystals(Random random, int bx, int by, int bz, LimitedRegion region) {
        int spikes = 3 + random.nextInt(4);
        for (int i = 0; i < spikes; i++) {
            double dx = (random.nextDouble() - 0.5) * 0.8;
            double dz = (random.nextDouble() - 0.5) * 0.8;
            int length = 6 + random.nextInt(14);
            double x = bx + random.nextInt(5) - 2;
            double z = bz + random.nextInt(5) - 2;
            int thick = length > 12 ? 1 : 0;
            for (int k = 0; k < length; k++) {
                int r = k < length * 2 / 3 ? thick : 0;
                for (int ox = -r; ox <= r; ox++) {
                    for (int oz = -r; oz <= r; oz++) {
                        int px = (int) Math.floor(x + dx * k) + ox;
                        int pz = (int) Math.floor(z + dz * k) + oz;
                        int py = by - 1 + k;
                        if (region.isInRegion(px, py, pz) && region.getType(px, py, pz).isAir()) {
                            region.setType(px, py, pz, random.nextInt(3) == 0
                                    ? Material.GREEN_STAINED_GLASS : Material.LIME_STAINED_GLASS);
                        }
                    }
                }
            }
        }
    }

    private static void set(LimitedRegion region, int x, int y, int z, Material m) {
        if (region.isInRegion(x, y, z)) {
            region.setType(x, y, z, m);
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
