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
    private static final double FAR_RINGS = Zones.START.get("classic") - 100; // (the borders wobble by ~40)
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
        if (biome.equals(CHUNKS)) {
            long h = (chunkX * 341873128712L + chunkZ * 132897987541L) * 0x5DEECE66DL;
            if (Math.floorMod(h >>> 17, 100) < MISSING_CHUNKS_PERCENT) {
                clear(region, x0, z0, minY, maxY, (x, z) -> true);
            }
        } else if (biome.equals(DECAY)) {
            double d = Math.hypot(x0 + 8, z0 + 8);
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

    // the Decay's blocks
    private static final byte AIR = 0, STONE = 1, DIRT = 2, GRASS = 3, SHORT_GRASS = 4, POPPY = 5, DANDELION = 6,
            CORNFLOWER = 7, LOG = 8, LEAVES = 9, SPAWNER = 10;
    private static final EntityType[] SPAWNER_MOBS = {EntityType.ZOMBIE, EntityType.SKELETON, EntityType.SPIDER,
            EntityType.CAVE_SPIDER};
    /** The Decay's chunks by row (see decay), the most recent ones. */
    private static final java.util.Map<Long, byte[][][]> DECAY_ROWS = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * The chunk a row of the Decay repeats outwards: Far Lands, [along][y - minY][across] - along the way out it never
     * changes, across it goes on like normal terrain, so the rows fit together. Grass and flowers on top; in every
     * third row a mob spawner; in one row in 500 ("legendary") a huge old tree.
     */
    private static byte[][][] decayRow(int row, boolean alongX, int minY, int maxY) {
        long key = ((long) row << 1) | (alongX ? 1 : 0);
        byte[][][] cached = DECAY_ROWS.get(key);
        if (cached != null) {
            return cached;
        }
        if (DECAY_ROWS.size() > 1024) {
            DECAY_ROWS.clear();
        }
        int hash = Math.floorMod(row * 73856093 ^ (alongX ? 19349663 : 83492791), 1 << 20);
        Random r = new Random(20261201L + key);
        org.bukkit.util.noise.SimplexOctaveGenerator n = new org.bukkit.util.noise.SimplexOctaveGenerator(20261201L, 4);
        int h = maxY - minY;
        byte[][][] c = new byte[16][h][16];
        int top = Math.min(maxY - 40, 280);
        for (int a = 0; a < 16; a++) {
            for (int i = 0; i < 16; i++) {
                double across = row * 16 + i;
                for (int y = minY; y < top; y++) {
                    // like the Far Lands: holes and ledges, stretched along the way out
                    double v = n.noise(a * 0.01, y * 0.045, across * 0.09, 0.5, 0.5, true);
                    c[a][y - minY][i] = v > -0.1 ? STONE : AIR;
                }
                for (int y = top - 1, above = 0; y >= minY; y--) {
                    if (c[a][y - minY][i] == AIR) {
                        above = 0;
                    } else {
                        c[a][y - minY][i] = above == 0 ? GRASS : above < 3 ? DIRT : STONE;
                        if (above == 0 && y + 1 < top && r.nextInt(4) == 0) {
                            int p = r.nextInt(10);
                            c[a][y + 1 - minY][i] = p < 6 ? SHORT_GRASS : p < 8 ? POPPY : p < 9 ? DANDELION : CORNFLOWER;
                        }
                        above++;
                    }
                }
            }
        }
        if (hash % 3 == 0) { // a mob spawner on a ledge
            for (int t = 0; t < 200; t++) {
                int a = 2 + r.nextInt(12), i = 2 + r.nextInt(12), y = minY + 70 + r.nextInt(Math.max(1, top - minY - 80));
                if (c[a][y - minY][i] == GRASS && c[a][y + 1 - minY][i] != STONE) {
                    c[a][y + 1 - minY][i] = SPAWNER;
                    break;
                }
            }
        }
        if (hash % 500 == 1) { // the legendary tree (one row in 500): on the highest ground in the middle
            int ground = -1;
            for (int y = top - 1; y >= minY; y--) {
                if (c[8][y - minY][8] == GRASS) {
                    ground = y;
                    break;
                }
            }
            if (ground > 0 && ground + 30 < maxY) {
                int height = 16 + r.nextInt(6);
                for (int y = ground + 1; y <= ground + height; y++) {
                    for (int a = 7; a <= 8; a++) {
                        for (int i = 7; i <= 8; i++) {
                            c[a][y - minY][i] = LOG;
                        }
                    }
                }
                int cy = ground + height;
                for (int a = 1; a < 15; a++) {
                    for (int i = 1; i < 15; i++) {
                        for (int y = cy - 5; y <= cy + 5 && y < maxY; y++) {
                            double da = a - 7.5, di = i - 7.5, dy = (y - cy) * 1.3;
                            if (da * da + dy * dy + di * di <= 42 && c[a][y - minY][i] == AIR) {
                                c[a][y - minY][i] = LEAVES;
                            }
                        }
                    }
                }
            }
        }
        DECAY_ROWS.put(key, c);
        return c;
    }

    /**
     * The Decay: the first chunk of each row (going outwards) is Far Lands, and every chunk further out repeats the one
     * before it - with more of its blocks missing the further out it lies, until only the void is left. Like the Far
     * Lands, the rows run along x where x is the bigger coordinate, elsewhere along z.
     */
    private static void decay(LimitedRegion region, int chunkX, int chunkZ, int minY, int maxY, double progress,
                              Random random) {
        if (progress >= 0.97) {
            return;
        }
        int x0 = chunkX << 4;
        int z0 = chunkZ << 4;
        boolean alongX = Math.abs(x0 + 8) >= Math.abs(z0 + 8);
        byte[][][] c = decayRow(alongX ? chunkZ : chunkX, alongX, minY, maxY);
        double gone = progress * progress * 0.4 + progress * 0.6;
        org.bukkit.block.data.type.Leaves leaves = (org.bukkit.block.data.type.Leaves) Material.OAK_LEAVES.createBlockData();
        leaves.setPersistent(true);
        for (int a = 0; a < 16; a++) {
            for (int i = 0; i < 16; i++) {
                int wx = alongX ? x0 + a : x0 + i;
                int wz = alongX ? z0 + i : z0 + a;
                boolean below = false;
                for (int y = minY; y < maxY; y++) {
                    byte b = c[a][y - minY][i];
                    boolean plant = b >= SHORT_GRASS && b <= CORNFLOWER;
                    if (b == AIR || (plant && !below) || random.nextDouble() < gone) {
                        below = false;
                        continue;
                    }
                    switch (b) {
                        case STONE -> region.setType(wx, y, wz, Material.STONE);
                        case DIRT -> region.setType(wx, y, wz, Material.DIRT);
                        case GRASS -> region.setType(wx, y, wz, Material.GRASS_BLOCK);
                        case SHORT_GRASS -> region.setType(wx, y, wz, Material.SHORT_GRASS);
                        case POPPY -> region.setType(wx, y, wz, Material.POPPY);
                        case DANDELION -> region.setType(wx, y, wz, Material.DANDELION);
                        case CORNFLOWER -> region.setType(wx, y, wz, Material.CORNFLOWER);
                        case LOG -> region.setType(wx, y, wz, Material.OAK_LOG);
                        case LEAVES -> region.setBlockData(wx, y, wz, leaves);
                        case SPAWNER -> {
                            region.setType(wx, y, wz, Material.SPAWNER);
                            if (region.getBlockState(wx, y, wz) instanceof CreatureSpawner spawner) {
                                spawner.setSpawnedType(SPAWNER_MOBS[Math.floorMod(alongX ? chunkZ : chunkX, SPAWNER_MOBS.length)]);
                                spawner.update(true, false);
                            }
                        }
                        default -> {
                        }
                    }
                    below = b != LEAVES;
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

    /** Now and then green crystals on the Underworld's plain and in the maze, very rarely a ruin on the plain. */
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
                ruin(random, x0 + 4, y, z0 + 4, region);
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

    /** A small ruined shrine: a cracked floor, broken pillars and part of an arch. */
    private static void ruin(Random random, int x0, int y, int z0, LimitedRegion region) {
        Material[] stone = {Material.DEEPSLATE_BRICKS, Material.CRACKED_DEEPSLATE_BRICKS, Material.DEEPSLATE_TILES,
                Material.POLISHED_BLACKSTONE_BRICKS, Material.CRACKED_POLISHED_BLACKSTONE_BRICKS};
        for (int x = 0; x < 9; x++) {
            for (int z = 0; z < 9; z++) {
                if (random.nextInt(5) > 0) {
                    set(region, x0 + x, y, z0 + z, stone[random.nextInt(stone.length)]);
                }
            }
        }
        int[][] pillars = {{0, 0}, {8, 0}, {0, 8}, {8, 8}, {4, 0}, {4, 8}};
        for (int[] p : pillars) {
            int height = 2 + random.nextInt(9);
            for (int k = 1; k <= height; k++) {
                set(region, x0 + p[0], y + k, z0 + p[1], stone[random.nextInt(stone.length)]);
            }
        }
        // what is left of an arch between two pillars
        int top = 8 + random.nextInt(3);
        for (int x = 0; x <= 8; x++) {
            if (random.nextInt(3) > 0) {
                set(region, x0 + x, y + top, z0, stone[random.nextInt(stone.length)]);
            }
        }
        for (int k = 1; k < top; k++) {
            set(region, x0, y + k, z0, Material.DEEPSLATE_BRICKS);
            set(region, x0 + 8, y + k, z0, Material.DEEPSLATE_BRICKS);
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
