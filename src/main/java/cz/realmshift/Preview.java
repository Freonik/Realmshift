package cz.realmshift;

import org.bukkit.Color;
import org.bukkit.HeightMap;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.plugin.Plugin;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Renders what a piece of a world looks like: a map from above (like a filled map, with hill shading) and a cut
 * through the terrain from the side. In a world with a roof the map shows the first floor below open space,
 * looking down from caveStart (or from just under the roof). Generates the chunks it needs first. The images go to plugins/Realmshift/previews/
 * and a line with numbers (land, water, lava, heights) goes to the console - the build checks those numbers. Under a
 * roof it also measures the ground: how thick it is under the floor, and how low its lowest block lies.
 */
final class Preview {

    private final Plugin plugin;

    Preview(Plugin plugin) {
        this.plugin = plugin;
    }

    record Result(File top, File side, String stats) {
    }

    void render(World world, String id, int radius, int centerX, int centerZ, Integer caveStart,
                Consumer<Result> done, Consumer<String> failed) {
        int chunks = (radius >> 4) + 1;
        int ccx = centerX >> 4;
        int ccz = centerZ >> 4;
        List<CompletableFuture<?>> loads = new ArrayList<>();
        List<int[]> ticketed = new ArrayList<>();
        for (int cx = ccx - chunks; cx < ccx + chunks; cx++) {
            for (int cz = ccz - chunks; cz < ccz + chunks; cz++) {
                final int fx = cx;
                final int fz = cz;
                loads.add(world.getChunkAtAsync(cx, cz, true).thenAccept(c -> {
                    world.addPluginChunkTicket(fx, fz, plugin);
                    ticketed.add(new int[]{fx, fz});
                }));
            }
        }
        CompletableFuture.allOf(loads.toArray(new CompletableFuture[0])).whenComplete((v, error) -> {
            // the futures complete on the main thread, so this does too
            try {
                if (error != null) {
                    failed.accept("chunks could not be generated: " + error.getMessage());
                } else {
                    done.accept(draw(world, id, radius, centerX, centerZ, caveStart));
                }
            } catch (Exception ex) {
                failed.accept(ex.toString());
            } finally {
                for (int[] c : ticketed) {
                    world.removePluginChunkTicket(c[0], c[1], plugin);
                }
            }
        });
    }

    private Result draw(World world, String id, int radius, int centerX, int centerZ, Integer caveStart)
            throws IOException {
        int start = caveStart != null ? caveStart : world.getMinHeight() + world.getLogicalHeight() - 8;
        int size = radius * 2;
        BufferedImage top = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        int[][] height = new int[size][size];
        long land = 0, water = 0, lava = 0, snow = 0, empty = 0, sum = 0;
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        Material[][] surface = new Material[size][size];
        int[][] bed = new int[size][size];
        int[][] lowest = new int[size][size];
        for (int ix = 0; ix < size; ix++) {
            for (int iz = 0; iz < size; iz++) {
                int x = centerX + ix - radius;
                int z = centerZ + iz - radius;
                Block b = world.hasCeiling() ? caveFloor(world, x, z, start) : world.getHighestBlockAt(x, z, HeightMap.WORLD_SURFACE);
                surface[ix][iz] = b.getType();
                height[ix][iz] = b.getY();
                if (caveStart != null) {
                    bed[ix][iz] = bed(world, b);
                    lowest[ix][iz] = lowest(world, x, z, b.getY());
                }
                Material m = b.getType();
                if (m == Material.WATER || m == Material.ICE || m == Material.KELP_PLANT || m == Material.SEAGRASS
                        || m == Material.TALL_SEAGRASS || m == Material.KELP) {
                    water++;
                } else if (m == Material.LAVA) {
                    lava++;
                } else if (m.isAir() || b.getY() <= world.getMinHeight()) {
                    empty++;
                } else {
                    land++;
                }
                if (m == Material.SNOW || m == Material.SNOW_BLOCK || m == Material.POWDER_SNOW || m == Material.ICE
                        || m == Material.PACKED_ICE || m == Material.BLUE_ICE) {
                    snow++;
                }
                sum += b.getY();
                min = Math.min(min, b.getY());
                max = Math.max(max, b.getY());
            }
        }
        for (int ix = 0; ix < size; ix++) {
            for (int iz = 0; iz < size; iz++) {
                int rgb = color(surface[ix][iz]);
                // shading like a map: brighter when higher than the block to the north, darker when lower
                int north = iz > 0 ? height[ix][iz - 1] : height[ix][iz];
                double shade = height[ix][iz] > north ? 1.12 : height[ix][iz] < north ? 0.80 : 1.0;
                top.setRGB(ix, iz, scale(rgb, shade));
            }
        }

        // the side cut through the centre (along x), from the bottom of the world to the top, one pixel per block
        int minY = world.getMinHeight();
        int h = world.getMaxHeight() - minY;
        BufferedImage side = new BufferedImage(size, h, BufferedImage.TYPE_INT_RGB);
        int air = world.hasCeiling() ? 0x140c18 : 0x9cc4ff;
        long solid = 0;
        for (int ix = 0; ix < size; ix++) {
            for (int y = minY; y < world.getMaxHeight(); y++) {
                Material m = world.getBlockAt(centerX + ix - radius, y, centerZ).getType();
                int rgb = m.isAir() ? air : color(m);
                if (!m.isAir()) {
                    solid++;
                }
                side.setRGB(ix, h - 1 - (y - minY), rgb);
            }
        }

        // and a cut across it (along z), one pixel per block
        BufferedImage front = new BufferedImage(size, h, BufferedImage.TYPE_INT_RGB);
        for (int iz = 0; iz < size; iz++) {
            for (int y = minY; y < world.getMaxHeight(); y++) {
                Material m = world.getBlockAt(centerX, y, centerZ + iz - radius).getType();
                front.setRGB(iz, h - 1 - (y - minY), m.isAir() ? air : color(m));
            }
        }

        File dir = new File(plugin.getDataFolder(), "previews");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("can't create " + dir);
        }
        String name = centerX == 0 && centerZ == 0 ? id : id + "_" + centerX + "_" + centerZ;
        File topFile = new File(dir, name + "-top.png");
        File sideFile = new File(dir, name + "-side.png");
        ImageIO.write(top, "png", topFile);
        ImageIO.write(side, "png", sideFile);
        ImageIO.write(front, "png", new File(dir, name + "-front.png"));
        long all = (long) size * size;
        String stats = String.format("land %d%% water %d%% lava %d%% void %d%% snow %d%% height min %d avg %d max %d"
                        + " solid-in-cut %d%%", land * 100 / all, water * 100 / all, lava * 100 / all, empty * 100 / all,
                snow * 100 / all, min, sum / all, max, solid * 100 / ((long) size * h));
        if (caveStart != null) {
            stats += ground(bed, lowest, world.getMinHeight());
        }
        return new Result(topFile, sideFile, stats);
    }

    /** How far around a column the ground's surface is looked for (what stands on it is narrower). */
    private static final int AROUND = 8;
    /**
     * The blocks of the Underworld's maze walls (walls_mix in tools/gen_datapack.py): they stand on the ground, which
     * has none of them - but the Rift's ground has deepslate bricks.
     */
    private static final Set<Material> WALLS = EnumSet.of(Material.CRACKED_DEEPSLATE_BRICKS,
            Material.DEEPSLATE_BRICKS, Material.DEEPSLATE_TILES, Material.POLISHED_BLACKSTONE_BRICKS);

    /**
     * The ground under the floor: " ground-depth D lowest L". D is the most blocks from the ground's surface down to
     * the lowest block of a column, for every column with a floor; the ground's surface there is the lowest floor
     * (under fluids and walls: their bed) within AROUND blocks, so trees, ruins and crystals standing on the ground
     * don't count. L is the lowest block of all of them.
     */
    private static String ground(int[][] bed, int[][] lowest, int minY) {
        int size = bed.length;
        int none = Integer.MAX_VALUE;
        int[][] rows = new int[size][size];
        for (int ix = 0; ix < size; ix++) {
            for (int iz = 0; iz < size; iz++) {
                int m = none;
                for (int j = Math.max(0, ix - AROUND); j <= Math.min(size - 1, ix + AROUND); j++) {
                    if (bed[j][iz] > minY) {
                        m = Math.min(m, bed[j][iz]);
                    }
                }
                rows[ix][iz] = m;
            }
        }
        int depth = 0;
        int low = Integer.MAX_VALUE;
        int deepX = 0;
        int deepZ = 0;
        for (int ix = 0; ix < size; ix++) {
            for (int iz = 0; iz < size; iz++) {
                if (bed[ix][iz] <= minY) {
                    continue;  // no floor here
                }
                int m = none;
                for (int j = Math.max(0, iz - AROUND); j <= Math.min(size - 1, iz + AROUND); j++) {
                    m = Math.min(m, rows[ix][j]);
                }
                if (m - lowest[ix][iz] + 1 > depth) {
                    depth = m - lowest[ix][iz] + 1;
                    deepX = ix;
                    deepZ = iz;
                }
                low = Math.min(low, lowest[ix][iz]);
            }
        }
        return String.format(" ground-depth %d lowest %d (deepest %d %d into the picture)", depth,
                low == Integer.MAX_VALUE ? minY : low, deepX, deepZ);
    }

    /**
     * The first solid block from a floor down that isn't a wall (the floor itself, or the bed under a fluid or a maze
     * wall), or the world's bottom.
     */
    private static int bed(World world, Block floor) {
        boolean rift = world.getBiome(floor.getX(), floor.getY(), floor.getZ()).getKey().getKey()
                .startsWith("underworld_rift");
        for (int y = floor.getY(); y > world.getMinHeight(); y--) {
            Material m = world.getBlockAt(floor.getX(), y, floor.getZ()).getType();
            if (m.isSolid() && (rift || !WALLS.contains(m))) {
                return y;
            }
        }
        return world.getMinHeight();
    }

    /** The lowest block of a column (below the top), or the top itself. */
    private static int lowest(World world, int x, int z, int top) {
        for (int y = world.getMinHeight(); y < top; y++) {
            if (!world.getBlockAt(x, y, z).getType().isAir()) {
                return y;
            }
        }
        return top;
    }

    /** In a world with a roof: the first floor below open space, looking down from the middle of the world. */
    private static Block caveFloor(World world, int x, int z, int start) {
        boolean open = false;
        for (int y = start; y > world.getMinHeight(); y--) {
            Block b = world.getBlockAt(x, y, z);
            if (b.getType().isAir()) {
                open = true;
            } else if (open) {
                return b;
            }
        }
        return world.getBlockAt(x, world.getMinHeight(), z);
    }

    /**
     * A picture of what a player would see standing at x y z looking along yaw/pitch (Minecraft's angles), drawn
     * by casting a ray per pixel through the blocks. Loads the chunks ahead first.
     */
    void view(World world, String name, double x, double y, double z, float yaw, float pitch, Consumer<File> done,
              Consumer<String> failed) {
        double yr = Math.toRadians(yaw);
        double dirX = -Math.sin(yr);
        double dirZ = Math.cos(yr);
        List<CompletableFuture<?>> loads = new ArrayList<>();
        List<int[]> ticketed = new ArrayList<>();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (int d = 0; d <= VIEW_DISTANCE; d += 8) {
            int wide = (int) (d * 0.75) + 16; // what the camera can see at this distance
            for (int side = -wide; side <= wide; side += 8) {
                int bx = (int) Math.floor(x + dirX * d - dirZ * side);
                int bz = (int) Math.floor(z + dirZ * d + dirX * side);
                int cx = bx >> 4;
                int cz = bz >> 4;
                if (seen.add(((long) cx << 32) ^ (cz & 0xffffffffL))) {
                    loads.add(world.getChunkAtAsync(cx, cz, true).thenAccept(c -> {
                        world.addPluginChunkTicket(cx, cz, plugin);
                        ticketed.add(new int[]{cx, cz});
                    }));
                }
            }
        }
        CompletableFuture.allOf(loads.toArray(new CompletableFuture[0])).whenComplete((v, error) -> {
            try {
                if (error != null) {
                    failed.accept("chunks could not be generated: " + error.getMessage());
                } else {
                    done.accept(drawView(world, name, x, y, z, yaw, pitch));
                }
            } catch (Exception ex) {
                failed.accept(ex.toString());
            } finally {
                for (int[] c : ticketed) {
                    world.removePluginChunkTicket(c[0], c[1], plugin);
                }
            }
        });
    }

    private static final int VIEW_DISTANCE = 240;

    private File drawView(World world, String name, double ox, double oy, double oz, float yaw, float pitch)
            throws IOException {
        // standing inside blocks: up to the first open space
        while (oy < world.getMaxHeight() - 2 && !world.getBlockAt((int) Math.floor(ox), (int) Math.floor(oy),
                (int) Math.floor(oz)).getType().isAir()) {
            oy += 1;
        }
        int w = 480;
        int h = 270;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        double yr = Math.toRadians(yaw);
        double pr = Math.toRadians(pitch);
        // camera axes
        double fx = -Math.sin(yr) * Math.cos(pr), fy = -Math.sin(pr), fz = Math.cos(yr) * Math.cos(pr);
        double rx = -Math.cos(yr), ry = 0, rz = -Math.sin(yr);           // right
        double ux = ry * fz - rz * fy, uy = rz * fx - rx * fz, uz = rx * fy - ry * fx;  // up = right x forward
        if (uy < 0) {
            ux = -ux;
            uy = -uy;
            uz = -uz;
        }
        double tan = Math.tan(Math.toRadians(35));
        int sky = 0x9cc4ff;
        java.util.Map<Material, Integer> colors = new java.util.HashMap<>();
        int minY = world.getMinHeight();
        int maxY = world.getMaxHeight();
        for (int py = 0; py < h; py++) {
            for (int px = 0; px < w; px++) {
                double sx = (2.0 * (px + 0.5) / w - 1) * tan * w / h;
                double sy = (1 - 2.0 * (py + 0.5) / h) * tan;
                double dx = fx + rx * sx + ux * sy, dy = fy + ry * sx + uy * sy, dz = fz + rz * sx + uz * sy;
                double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
                dx /= len;
                dy /= len;
                dz /= len;
                int bx = (int) Math.floor(ox), by = (int) Math.floor(oy), bz = (int) Math.floor(oz);
                int stepX = dx > 0 ? 1 : -1, stepY = dy > 0 ? 1 : -1, stepZ = dz > 0 ? 1 : -1;
                double tdx = Math.abs(1 / dx), tdy = Math.abs(1 / dy), tdz = Math.abs(1 / dz);
                double tx = (dx > 0 ? bx + 1 - ox : ox - bx) * tdx;
                double ty = (dy > 0 ? by + 1 - oy : oy - by) * tdy;
                double tz = (dz > 0 ? bz + 1 - oz : oz - bz) * tdz;
                int rgb = sky;
                int face = 1;
                double t = 0;
                while (t < VIEW_DISTANCE) {
                    if (tx < ty && tx < tz) {
                        bx += stepX;
                        t = tx;
                        tx += tdx;
                        face = 0;
                    } else if (ty < tz) {
                        by += stepY;
                        t = ty;
                        ty += tdy;
                        face = 1;
                    } else {
                        bz += stepZ;
                        t = tz;
                        tz += tdz;
                        face = 2;
                    }
                    if (by < minY || by >= maxY) {
                        if ((by < minY && dy < 0) || (by >= maxY && dy > 0)) {
                            break;
                        }
                        continue;
                    }
                    Material m = world.getBlockAt(bx, by, bz).getType();
                    if (m.isAir() || (!m.isSolid() && m != Material.WATER && m != Material.LAVA)) {
                        continue;
                    }
                    int c = colors.computeIfAbsent(m, Preview::color);
                    double light = face == 1 ? (dy < 0 ? 1.0 : 0.55) : face == 0 ? 0.8 : 0.68;
                    double fog = Math.min(1, t / VIEW_DISTANCE);
                    fog = fog * fog * 0.7;
                    rgb = mix(scale(c, light), sky, fog);
                    break;
                }
                img.setRGB(px, py, rgb);
            }
        }
        File dir = new File(plugin.getDataFolder(), "previews");
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("can't create " + dir);
        }
        File out = new File(dir, name + "-view.png");
        ImageIO.write(img, "png", out);
        return out;
    }

    private static int mix(int a, int b, double f) {
        int r = (int) (((a >> 16) & 0xff) * (1 - f) + ((b >> 16) & 0xff) * f);
        int g = (int) (((a >> 8) & 0xff) * (1 - f) + ((b >> 8) & 0xff) * f);
        int bl = (int) ((a & 0xff) * (1 - f) + (b & 0xff) * f);
        return (r << 16) | (g << 8) | bl;
    }

    private static int color(Material m) {
        if (m == Material.WATER) {
            return 0x3f6fe0;
        }
        if (m == Material.LAVA) {
            return 0xff6a00;
        }
        Color c = m.createBlockData().getMapColor();
        int rgb = c.asRGB();
        return rgb == 0 ? 0x7f7f7f : rgb;
    }

    private static int scale(int rgb, double f) {
        int r = Math.min(255, (int) (((rgb >> 16) & 0xff) * f));
        int g = Math.min(255, (int) (((rgb >> 8) & 0xff) * f));
        int b = Math.min(255, (int) ((rgb & 0xff) * f));
        return (r << 16) | (g << 8) | b;
    }
}
