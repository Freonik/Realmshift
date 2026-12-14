package cz.realmshift;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * In the Far Lands (and everything past them) and in the Underworld the F3 screen shows no coordinates: the player's
 * client is switched to reduced debug info there (the same as the reduced_debug_info game rule, but for that player
 * only) and back outside. Paper has no API for it, so the entity event that does it (22 on, 23 off) is sent through
 * the server's own classes, found by reflection; if that ever fails, it is logged once and the feature stays off.
 */
final class HiddenCoords implements Listener {

    private static final byte REDUCED = 22, FULL = 23;

    private final Plugin plugin;
    /** what each player's client was last told (absent: unknown, e.g. just joined or changed world) */
    private final Map<UUID, Boolean> sent = new HashMap<>();
    private boolean broken;
    private Constructor<?> packetConstructor;
    private Method getHandle, send;
    private Field connection;

    HiddenCoords(Plugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::check, 20L, 10L);
    }

    private boolean hidden(Player p) {
        if (!plugin.getConfig().getBoolean("hide-coordinates", true)) {
            return false;
        }
        boolean far = p.getWorld().getEnvironment() == World.Environment.NORMAL
                && Zones.distance(p.getX(), p.getZ()) >= Zones.START.get("classic");
        return far || Underworld.isUnderworld(p.getLocation());
    }

    private void check() {
        if (broken) {
            return;
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            boolean want = hidden(p);
            Boolean was = sent.get(p.getUniqueId());
            // the client starts out with the world's game rule; tell it only when that isn't what we want
            boolean rule = Boolean.TRUE.equals(p.getWorld().getGameRuleValue(org.bukkit.GameRules.REDUCED_DEBUG_INFO));
            if (was == null ? want != rule : was != want) {
                if (send(p, want || rule)) {
                    sent.put(p.getUniqueId(), want);
                }
            }
        }
    }

    /** The server re-sends the world's game rule on these: start over. */
    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        sent.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        sent.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onWorld(PlayerChangedWorldEvent e) {
        sent.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        sent.remove(e.getPlayer().getUniqueId());
    }

    private boolean send(Player p, boolean reduced) {
        try {
            if (packetConstructor == null) {
                Class<?> packet = Class.forName("net.minecraft.network.protocol.game.ClientboundEntityEventPacket");
                Class<?> entity = Class.forName("net.minecraft.world.entity.Entity");
                packetConstructor = packet.getConstructor(entity, byte.class);
                getHandle = p.getClass().getMethod("getHandle");
            }
            Object handle = getHandle.invoke(p);
            if (connection == null) {
                connection = handle.getClass().getField("connection");
            }
            Object conn = connection.get(handle);
            if (conn == null) {
                return false;
            }
            if (send == null) {
                Class<?> packetType = Class.forName("net.minecraft.network.protocol.Packet");
                send = conn.getClass().getMethod("send", packetType);
            }
            send.invoke(conn, packetConstructor.newInstance(handle, reduced ? REDUCED : FULL));
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            broken = true;
            plugin.getLogger().warning("Can't hide the F3 coordinates on this server version (" + e + "); left as they are.");
            return false;
        }
    }

    /** For the smoke test: can it reach the server's classes? */
    boolean ready() {
        try {
            Class.forName("net.minecraft.network.protocol.game.ClientboundEntityEventPacket")
                    .getConstructor(Class.forName("net.minecraft.world.entity.Entity"), byte.class);
            Class.forName("net.minecraft.network.protocol.Packet");
            return true;
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }
}
