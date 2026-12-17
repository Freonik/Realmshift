package cz.realmshift.perf;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Test-only helper for the CI performance test (never shipped: it lives under .github and is built there). It measures
 * the server's tick times per named phase (and the longest wall time between two ticks, which also catches the main
 * thread blocked outside a tick) and how fast a fixed square of chunks is generated, and logs one "PERF ..."
 * line per result for the test harness to read:
 * <ul>
 *   <li>{@code perf phase <name>}: ends the running phase (logs its numbers) and starts a new one;</li>
 *   <li>{@code perf end}: ends the running phase;</li>
 *   <li>{@code perf gen <overworld|nether> <x> <z> <radius> <label>}: a phase of its own in which every chunk of the square of
 *       (2 radius + 1)^2 chunks around block x z is generated (fully, as a player would get it); logs the time.</li>
 * </ul>
 */
public final class PerfHelper extends JavaPlugin implements Listener {

    private volatile String phase;
    private long phaseStart;
    private final List<Double> ticks = new ArrayList<>();
    private int newChunks;
    /** wall time between two tick ends: also counts what blocks the main thread outside a tick */
    private volatile long lastTickEnd;
    private long maxGap;
    private int stalls;

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        watchMainThread(Thread.currentThread());
    }

    /**
     * Like the server's watchdog, but after one second already: when a tick has been running that long, logs where the
     * main thread is (once per stall), so a stall's cause shows in the log.
     */
    private void watchMainThread(Thread main) {
        Thread watcher = new Thread(() -> {
            long reported = 0;
            while (isEnabled()) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    return;
                }
                long since = lastTickEnd;
                if (phase != null && since != 0 && since != reported && System.nanoTime() - since > 1_000_000_000L) {
                    reported = since;
                    StringBuilder sb = new StringBuilder("PERF STALL in " + phase + ", the main thread:");
                    StackTraceElement[] stack = main.getStackTrace();
                    for (int i = 0; i < Math.min(60, stack.length); i++) {
                        sb.append("\n    at ").append(stack[i]);
                    }
                    getLogger().warning(sb.toString());
                }
            }
        }, "PerfHelper watcher");
        watcher.setDaemon(true);
        watcher.start();
    }

    @EventHandler
    public void onTick(ServerTickEndEvent e) {
        long now = System.nanoTime();
        if (phase != null) {
            ticks.add(e.getTickDuration());
            long gap = (now - lastTickEnd) / 1_000_000;
            if (lastTickEnd != 0) {
                maxGap = Math.max(maxGap, gap);
                stalls += gap > 1000 ? 1 : 0;
            }
        }
        lastTickEnd = now;
    }

    @EventHandler
    public void onChunk(ChunkLoadEvent e) {
        if (e.isNewChunk()) {
            newChunks++;
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 2 && args[0].equals("phase")) {
            end();
            start(args[1]);
            return true;
        }
        if (args.length == 1 && args[0].equals("end")) {
            end();
            return true;
        }
        if (args.length == 6 && args[0].equals("gen")) {
            World.Environment env = args[1].equals("nether") ? World.Environment.NETHER : World.Environment.NORMAL;
            World world = Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == env).findFirst().orElse(null);
            if (world == null) {
                getLogger().warning("PERF no world " + args[1]);
                return true;
            }
            gen(world, Integer.parseInt(args[2]) >> 4, Integer.parseInt(args[3]) >> 4, Integer.parseInt(args[4]), args[5]);
            return true;
        }
        return false;
    }

    private void start(String name) {
        phase = name;
        phaseStart = System.currentTimeMillis();
        ticks.clear();
        newChunks = 0;
        maxGap = 0;
        stalls = 0;
        getLogger().info("PERF START name=" + name + " at=" + phaseStart);
    }

    /** Logs the running phase's tick times: average, median, 95th percentile, worst, ticks over 50 ms. */
    private String end() {
        if (phase == null) {
            return "";
        }
        long now = System.currentTimeMillis();
        double[] t = ticks.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        double avg = Arrays.stream(t).average().orElse(0);
        double seconds = (now - phaseStart) / 1000.0;
        String line = String.format(Locale.ROOT,
                "name=%s start=%d end=%d seconds=%.1f ticks=%d tps=%.2f avg=%.2f p50=%.2f p95=%.2f max=%.1f over50=%d maxgap=%d stalls=%d newchunks=%d",
                phase, phaseStart, now, seconds, t.length, Math.min(20, t.length / Math.max(0.001, seconds)), avg,
                pct(t, 0.5), pct(t, 0.95), t.length == 0 ? 0 : t[t.length - 1],
                Arrays.stream(t).filter(x -> x > 50).count(), maxGap, stalls, newChunks);
        getLogger().info("PERF PHASE " + line);
        phase = null;
        return line;
    }

    private static double pct(double[] sorted, double p) {
        return sorted.length == 0 ? 0 : sorted[Math.min(sorted.length - 1, (int) Math.floor(p * sorted.length))];
    }

    private void gen(World world, int cx, int cz, int radius, String label) {
        end();
        start("gen:" + label);
        long t0 = System.nanoTime();
        AtomicInteger done = new AtomicInteger();
        List<CompletableFuture<Chunk>> all = new ArrayList<>();
        for (int x = cx - radius; x <= cx + radius; x++) {
            for (int z = cz - radius; z <= cz + radius; z++) {
                all.add(world.getChunkAtAsync(x, z, true, false).whenComplete((c, ex) -> done.incrementAndGet()));
            }
        }
        CompletableFuture.allOf(all.toArray(CompletableFuture[]::new)).whenComplete((v, ex) -> {
            // (completed on the main thread)
            double seconds = (System.nanoTime() - t0) / 1e9;
            int fresh = newChunks;
            end();
            getLogger().info(String.format(Locale.ROOT,
                    "PERF GEN label=%s world=%s chunks=%d new=%d seconds=%.2f rate=%.1f%s", label, world.getName(),
                    all.size(), fresh, seconds, all.size() / seconds, ex == null ? "" : " error=" + ex));
        });
    }
}
