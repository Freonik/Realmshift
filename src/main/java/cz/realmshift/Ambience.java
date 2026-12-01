package cz.realmshift;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.WeatherType;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * What a datapack can't do on its own: in the Mist it never stops snowing. (How far you see in the Mist, the
 * Midnight Forest and the Fabric is the biomes' own fog, from the datapack - no effect a client mod could hide.) The snow is per player (a real storm would reach the whole
 * world).
 */
final class Ambience {


    private final Plugin plugin;
    private final Set<UUID> snowing = new HashSet<>();

    Ambience(Plugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 40L, 20L);
    }

    private static NamespacedKey biome(Player p) {
        Location l = p.getLocation();
        return p.getWorld().getBiome(l.getBlockX(), l.getBlockY(), l.getBlockZ()).getKey();
    }

    private void tick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            NamespacedKey biome = biome(p);
            boolean ours = biome.getNamespace().equals("realmshift");
            boolean inMist = ours && biome.getKey().startsWith("mist_");
            if (inMist && snowing.add(p.getUniqueId())) {
                p.setPlayerWeather(WeatherType.DOWNFALL);
            } else if (!inMist && snowing.remove(p.getUniqueId())) {
                p.resetPlayerWeather();
            }
        }
        snowing.removeIf(id -> Bukkit.getPlayer(id) == null);
    }
}
