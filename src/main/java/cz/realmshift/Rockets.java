package cz.realmshift;

import com.destroystokyo.paper.event.player.PlayerElytraBoostEvent;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

/**
 * Past the first Far Lands (where the Flowery Plains start) and in the Underworld firework rockets don't boost an
 * elytra: those are crossed by walking, or gliding without a boost.
 */
final class Rockets implements Listener {

    private final Plugin plugin;

    Rockets(Plugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBoost(PlayerElytraBoostEvent event) {
        Player p = event.getPlayer();
        int from = plugin.getConfig().getInt("no-elytra-rockets-from", Zones.START.get("flowery_plains"));
        boolean far = from > 0 && p.getWorld().getEnvironment() == World.Environment.NORMAL
                && Zones.distance(p.getX(), p.getZ()) >= from;
        boolean underworld = plugin.getConfig().getBoolean("underworld.no-elytra-rockets", true)
                && Underworld.isUnderworld(p.getLocation());
        if (!far && !underworld) {
            return;
        }
        event.setCancelled(true);
        event.setShouldConsume(false);
        String text = plugin.getConfig().getString("messages.no-rockets", "");
        if (!text.isEmpty()) {
            p.sendActionBar(MiniMessage.miniMessage().deserialize(text));
        }
    }
}
