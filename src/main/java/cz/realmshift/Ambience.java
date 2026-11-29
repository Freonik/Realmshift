package cz.realmshift;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.WeatherType;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * What a datapack can't do on its own: in the Spokelands' Midnight Forest and Fabric the light dies (Darkness,
 * so even torches reach less far), and in the Mist it never stops snowing. The snow is
 * per player (the realms share their weather with the main world, so a real storm would reach it too).
 */
final class Ambience {

    private static final Set<String> DARK_BIOMES = Set.of("midnight_forest", "fabric");
    private static final NamespacedKey MIST = new NamespacedKey("realmshift", "mist");
    private static final NamespacedKey SPOKELANDS = new NamespacedKey("realmshift", "spokelands");

    private final Plugin plugin;
    private final Set<UUID> snowing = new HashSet<>();

    Ambience(Plugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::darkness, 40L, 30L);
        Bukkit.getScheduler().runTaskTimer(plugin, this::snow, 20L, 20L);
    }

    private void darkness() {
        World world = Bukkit.getWorld(SPOKELANDS);
        if (world == null) {
            return;
        }
        for (Player p : world.getPlayers()) {
            NamespacedKey biome = world.getBiome(p.getLocation().getBlockX(), p.getLocation().getBlockY(),
                    p.getLocation().getBlockZ()).getKey();
            if (biome.getNamespace().equals("realmshift") && DARK_BIOMES.contains(biome.getKey())) {
                p.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, 60, 0, true, false, false));
            }
        }
    }

    private void snow() {
        World mist = Bukkit.getWorld(MIST);
        for (Player p : Bukkit.getOnlinePlayers()) {
            boolean inMist = mist != null && p.getWorld().equals(mist);
            if (inMist && snowing.add(p.getUniqueId())) {
                p.setPlayerWeather(WeatherType.DOWNFALL);
            } else if (!inMist && snowing.remove(p.getUniqueId())) {
                p.resetPlayerWeather();
            }
        }
        snowing.removeIf(id -> Bukkit.getPlayer(id) == null);
    }
}
