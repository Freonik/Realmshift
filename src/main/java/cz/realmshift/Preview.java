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
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Renders what a piece of a world looks like: a map from above (like a filled map, with hill shading) and a cut
 * through the terrain from the side. In a world with a roof the map shows the first floor below open space,
 * looking down from caveStart (or from just under the roof). Generates the chunks it needs first. The images go to plugins/Realmshift/previews/
 * and a line with numbers (land, water, lava, heights) goes to the console - the build checks those numbers.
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
        for (int ix = 0; ix < size; ix++) {
            for (int iz = 0; iz < size; iz++) {
                int x = centerX + ix - radius;
                int z = centerZ + iz - radius;
                Block b = world.hasCeiling() ? caveFloor(world, x, z, start) : world.getHighestBlockAt(x, z, HeightMap.WORLD_SURFACE);
                surface[ix][iz] = b.getType();
                height[ix][iz] = b.getY();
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
        return new Result(topFile, sideFile, stats);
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
