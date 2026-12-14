package cz.realmshift;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.structure.StructureRotation;
import org.bukkit.generator.LimitedRegion;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.logging.Logger;

/**
 * The Underworld's ruins: built schematics (tools/ruins, turned into resources/ruins by tools/convert_ruins.py),
 * set down on the floor turned any of four ways. Their bottom layer is ground (soul sand, soul soil, mud) and
 * replaces the floor's top; where the floor drops away under it, ground goes down to meet it (not where it drops into
 * a ravine or the void: the Underworld's ground is only a few blocks thick, with nothing under it).
 */
final class Ruins {

    private static final String ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ+/";
    private static final StructureRotation[] TURNS = {StructureRotation.NONE, StructureRotation.CLOCKWISE_90,
            StructureRotation.CLOCKWISE_180, StructureRotation.COUNTERCLOCKWISE_90};
    /** how far ground is built down under a ruin to the floor below it, at most (the Underworld's ground is at most
     * 10 blocks thick: a deeper drop is a ravine or the edge of the void) */
    private static final int FOUNDATION = 10;

    private record Ruin(String name, int sx, int sy, int sz, BlockData[] palette, byte[] blocks) {
        BlockData at(int x, int y, int z) {
            return palette[blocks[(y * sz + z) * sx + x]];
        }
    }

    private static final List<Ruin> RUINS = new ArrayList<>();

    private Ruins() {
    }

    /** Reads the ruins from the plugin's resources; logs how many and any block this server doesn't know. */
    static void load(Logger log) {
        RUINS.clear();
        int unknown = 0;
        try (BufferedReader index = reader("ruins/index.txt")) {
            String name;
            while ((name = index.readLine()) != null) {
                if (name.isBlank()) {
                    continue;
                }
                try (BufferedReader in = reader("ruins/" + name.trim() + ".txt")) {
                    String[] size = in.readLine().trim().split(" ");
                    int sx = Integer.parseInt(size[0]), sy = Integer.parseInt(size[1]), sz = Integer.parseInt(size[2]);
                    BlockData[] palette = new BlockData[Integer.parseInt(in.readLine().trim())];
                    for (int i = 0; i < palette.length; i++) {
                        String state = in.readLine().trim();
                        try {
                            palette[i] = Bukkit.createBlockData(state);
                        } catch (IllegalArgumentException e) {
                            log.warning("Ruin " + name + ": unknown block " + state + " (left out)");
                            palette[i] = Material.AIR.createBlockData();
                            unknown++;
                        }
                    }
                    String data = in.readLine().trim();
                    byte[] blocks = new byte[sx * sy * sz];
                    for (int i = 0; i < blocks.length; i++) {
                        blocks[i] = (byte) ALPHABET.indexOf(data.charAt(i));
                    }
                    RUINS.add(new Ruin(name.trim(), sx, sy, sz, palette, blocks));
                }
            }
        } catch (IOException | RuntimeException e) {
            log.severe("Couldn't read the Underworld's ruins: " + e);
        }
        log.info("Underworld ruins: " + RUINS.size() + " loaded, " + unknown + " unknown blocks");
    }

    private static BufferedReader reader(String path) throws IOException {
        InputStream in = Ruins.class.getClassLoader().getResourceAsStream(path);
        if (in == null) {
            throw new IOException(path + " is missing");
        }
        return new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
    }

    /** Sets a random ruin down centred on cx cz, its ground layer at floor (the floor's top block there). */
    static void place(Random random, int cx, int floor, int cz, LimitedRegion region) {
        if (RUINS.isEmpty()) {
            return;
        }
        Ruin ruin = RUINS.get(random.nextInt(RUINS.size()));
        int turn = random.nextInt(4);
        boolean sideways = turn % 2 == 1;
        int wx = sideways ? ruin.sz : ruin.sx, wz = sideways ? ruin.sx : ruin.sz;
        int x0 = cx - wx / 2, z0 = cz - wz / 2;
        for (int y = 0; y < ruin.sy; y++) {
            for (int z = 0; z < ruin.sz; z++) {
                for (int x = 0; x < ruin.sx; x++) {
                    // where (x, z) ends up once the ruin is turned clockwise `turn` times
                    int rx, rz;
                    switch (turn) {
                        case 1 -> { rx = ruin.sz - 1 - z; rz = x; }
                        case 2 -> { rx = ruin.sx - 1 - x; rz = ruin.sz - 1 - z; }
                        case 3 -> { rx = z; rz = ruin.sx - 1 - x; }
                        default -> { rx = x; rz = z; }
                    }
                    int px = x0 + rx, py = floor + y, pz = z0 + rz;
                    if (!region.isInRegion(px, py, pz)) {
                        continue;
                    }
                    BlockData data = ruin.at(x, y, z);
                    if (y == 0 && data.getMaterial().isAir()) {
                        continue;  // the ground layer's gaps keep the floor as it is
                    }
                    data = data.clone();
                    if (turn != 0) {
                        data.rotate(TURNS[turn]);
                    }
                    region.setBlockData(px, py, pz, data);
                    if (y == 0) {
                        foundation(region, px, py, pz, data.getMaterial());
                    }
                }
            }
        }
    }

    /** Ground under a ruin's ground layer, down to the floor where that drops away - if it meets the floor at all. */
    private static void foundation(LimitedRegion region, int x, int y, int z, Material top) {
        int depth = 1;
        while (depth <= FOUNDATION && region.isInRegion(x, y - depth, z)
                && !region.getType(x, y - depth, z).isSolid()) {
            depth++;
        }
        if (depth > FOUNDATION || !region.isInRegion(x, y - depth, z)) {
            return;  // no floor below: nothing to stand on
        }
        Material fill = top.isOccluding() ? top : Material.MUD;
        for (int k = 1; k < depth; k++) {
            region.setType(x, y - k, z, fill);
        }
    }
}
