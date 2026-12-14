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
 * the server's own classes, found by reflection at the start; if they can't be found, that is logged and the feature
 * stays off.
 */
final class HiddenCoords implements Listener {

    private static final byte REDUCED = 22, FULL = 23;

    private final Plugin plugin;
    /** what each player's client was last told (absent: unknown, e.g. just joined or changed world) */
    private final Map<UUID, Boolean> sent = new HashMap<>();
    /** the server's classes, found once at the start (all null when they can't be: the feature is off then) */
    private Constructor<?> packetConstructor;
    private Method getHandle, send;
    private Field connection;
    private boolean warned;

    HiddenCoords(Plugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        try {
            // CraftPlayer.getHandle() -> ServerPlayer, its public field connection, and that one's send(Packet)
            Class<?> craftPlayer = Class.forName(Bukkit.getServer().getClass().getPackageName() + ".entity.CraftPlayer");
            Class<?> serverPlayer = Class.forName("net.minecraft.server.level.ServerPlayer");
            Class<?> packet = Class.forName("net.minecraft.network.protocol.Packet");
            Method handle = craftPlayer.getMethod("getHandle");
            Field conn = serverPlayer.getField("connection");
            Method sendPacket = conn.getType().getMethod("send", packet);
            Constructor<?> event = Class.forName("net.minecraft.network.protocol.game.ClientboundEntityEventPacket")
                    .getConstructor(Class.forName("net.minecraft.world.entity.Entity"), byte.class);
            getHandle = handle;
            connection = conn;
            send = sendPacket;
            packetConstructor = event;
        } catch (ReflectiveOperationException | RuntimeException e) {
            plugin.getLogger().warning("Can't hide the F3 coordinates on this server version (" + e + "); left as they are.");
            return;
        }
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::check, 20L, 10L);
    }

    /** Were the server's classes found (the smoke test checks it)? */
    boolean ready() {
        return packetConstructor != null;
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

    /** Tells the client; false when that failed (for this player only, e.g. one leaving right now: tried again later). */
    private boolean send(Player p, boolean reduced) {
        try {
            Object handle = getHandle.invoke(p);
            Object conn = connection.get(handle);
            if (conn == null) {
                return false;
            }
            send.invoke(conn, packetConstructor.newInstance(handle, reduced ? REDUCED : FULL));
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (!warned) {
                warned = true;
                plugin.getLogger().warning("Couldn't switch the F3 coordinates for " + p.getName() + " (" + e + "); trying again.");
            }
            return false;
        }
    }
}
