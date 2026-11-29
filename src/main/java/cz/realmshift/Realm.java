package cz.realmshift;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.World;

import java.util.List;

/** One realm: a dimension from the bundled datapack. */
public record Realm(String id, String name, boolean enabled) {

    /** The realms the datapack defines, in the order they are listed. */
    public static final List<String> IDS = List.of("farlands", "great_sea", "amplified", "mist", "underworld", "spokelands");

    public NamespacedKey key() {
        return new NamespacedKey("realmshift", id);
    }

    /** The loaded world of the realm, or null when the datapack isn't loaded. */
    public World world() {
        return Bukkit.getWorld(key());
    }

    /** Is this world one of the realms? */
    public static boolean isRealm(World world) {
        return world.getKey().getNamespace().equals("realmshift");
    }
}
