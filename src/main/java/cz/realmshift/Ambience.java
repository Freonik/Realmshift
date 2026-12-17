package cz.realmshift;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.WeatherType;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.Ravager;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.plugin.Plugin;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * What a datapack can't do on its own: in the Mist it never stops snowing. (How far you see in the Mist, the
 * Midnight Forest and the Fabric is the biomes' own fog, from the datapack - no effect a client mod could hide.) The snow is per player (a real storm would reach the whole
 * world). In the Ravager Desert ravagers keep coming, day and night, until a player has enough of them around.
 */
final class Ambience {


    private final Plugin plugin;
    private final Set<UUID> snowing = new HashSet<>();
    private int ticks;

    Ambience(Plugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 40L, 20L);
    }

    /**
     * The biome the player stands in, or null while their chunk isn't loaded (just after a teleport or a respawn far
     * away): asking the world there would make the main thread wait until that chunk is generated - seconds, in new
     * terrain (the user's watchdog dump: a teleport into the Amplified froze the server in ServerChunkCache.syncLoad
     * at the "biomes" status).
     */
    private static NamespacedKey biome(Player p) {
        Location l = p.getLocation();
        if (!p.getWorld().isChunkLoaded(l.getBlockX() >> 4, l.getBlockZ() >> 4)) {
            return null;
        }
        return p.getWorld().getBiome(l.getBlockX(), l.getBlockY(), l.getBlockZ()).getKey();
    }

    private void tick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            NamespacedKey biome = biome(p);
            if (biome == null) {
                continue;  // asked again in a second, once the chunk is there
            }
            boolean ours = biome.getNamespace().equals("realmshift");
            boolean inMist = ours && biome.getKey().startsWith("mist_");
            // (asked each time: a player who logs out and back in within the second comes back without it)
            if (inMist && (snowing.add(p.getUniqueId()) || p.getPlayerWeather() != WeatherType.DOWNFALL)) {
                p.setPlayerWeather(WeatherType.DOWNFALL);
            } else if (!inMist && snowing.remove(p.getUniqueId())) {
                p.resetPlayerWeather();
            }
        }
        snowing.removeIf(id -> Bukkit.getPlayer(id) == null);
        if (++ticks % 4 == 0) {
            ravagers();
        }
    }

    /** Every 4 seconds: a player in the Ravager Desert with fewer than that many ravagers within 64 blocks gets one
     * more, 24-48 blocks away (out of the light rules monsters have, so by day too). */
    private void ravagers() {
        int wanted = plugin.getConfig().getInt("ravager-desert-ravagers", 6);
        if (wanted <= 0) {
            return;
        }
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getGameMode() == GameMode.SPECTATOR || !RAVAGER_DESERT.equals(biome(p))) {
                continue;
            }
            World w = p.getWorld();
            if (w.getNearbyEntitiesByType(Ravager.class, p.getLocation(), 64).size() >= wanted) {
                continue;
            }
            double angle = r.nextDouble(Math.PI * 2), dist = r.nextDouble(24, 48);
            int x = (int) Math.floor(p.getX() + Math.cos(angle) * dist), z = (int) Math.floor(p.getZ() + Math.sin(angle) * dist);
            if (!w.isChunkLoaded(x >> 4, z >> 4)) {
                continue;
            }
            int y = w.getHighestBlockYAt(x, z);
            if (y <= w.getMinHeight() || !w.getBlockAt(x, y, z).getType().isSolid()
                    || !w.getBiome(x, y + 1, z).getKey().equals(RAVAGER_DESERT)) {
                continue;
            }
            w.spawnEntity(new Location(w, x + 0.5, y + 1, z + 0.5), EntityType.RAVAGER, CreatureSpawnEvent.SpawnReason.DEFAULT);
        }
    }

    private static final NamespacedKey RAVAGER_DESERT = new NamespacedKey("realmshift", "ravager_desert");
}
