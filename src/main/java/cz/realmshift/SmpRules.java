package cz.realmshift;

import io.papermc.paper.ban.BanListType;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.entity.SpawnCategory;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.audience.Audience;
import org.bukkit.Location;
import net.kyori.adventure.text.Component;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerCommandSendEvent;
import java.util.List;
import java.util.Locale;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.UUID;

/**
 * The server rules of an Unstable-style SMP (config section "smp"):
 * <ul>
 *   <li>lives: each death costs one; the last one bans you for a while (2 lives = the first death is free),
 *       after the ban you come back with full lives</li>
 *   <li>a death is heard nearby: the wither's spawn sound</li>
 *   <li>few mobs: lower mob caps for monsters and animals</li>
 *   <li>trial chambers without vaults: vaults are removed as their chunks load</li>
 *   <li>proximity chat: only players within 52 blocks (in the same world) read what you write; death messages
 *       reach only that far too, and advancements are not announced</li>
 *   <li>no private messages: /msg, /tell, /w (and their minecraft: forms) are blocked</li>
 * </ul>
 */
final class SmpRules implements Listener {

    private final JavaPlugin plugin;
    private final File livesFile;
    private YamlConfiguration lives;

    SmpRules(JavaPlugin plugin) {
        this.plugin = plugin;
        this.livesFile = new File(plugin.getDataFolder(), "lives.yml");
        this.lives = YamlConfiguration.loadConfiguration(livesFile);
    }

    private ConfigurationSection cfg() {
        ConfigurationSection s = plugin.getConfig().getConfigurationSection("smp");
        return s != null ? s : new YamlConfiguration();
    }

    void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        for (World w : Bukkit.getWorlds()) {
            applySpawnLimits(w);
        }
        ConfigurationSection c = cfg();
        if (c.getBoolean("enabled", true)) {
            plugin.getLogger().info("SMP rules on: " + (c.getBoolean("death-ban", true) ? maxLives() + " lives, ban "
                    + c.getLong("ban-hours", 48) + " h" : "no death bans") + ", mob caps "
                    + c.getInt("spawn-limits.monsters", 5) + "/" + c.getInt("spawn-limits.animals", 2)
                    + (c.getBoolean("remove-vaults", true) ? ", no vaults" : "")
                    + (c.getBoolean("proximity-chat.enabled", true)
                    ? ", chat within " + c.getInt("proximity-chat.radius", 52) + " blocks" : "")
                    + (c.getBoolean("proximity-deaths", true) ? ", deaths nearby only" : "")
                    + (c.getBoolean("hide-advancements", true) ? ", hidden advancements" : "")
                    + (c.getBoolean("block-private-messages.enabled", true) ? ", no private messages" : ""));
        }
    }

    void reload() {
        lives = YamlConfiguration.loadConfiguration(livesFile);
        for (World w : Bukkit.getWorlds()) {
            applySpawnLimits(w);
        }
    }

    // ---------------------------------------------------------------- lives and death bans

    int maxLives() {
        return Math.max(1, cfg().getInt("lives", 2));
    }

    int livesOf(UUID id) {
        return lives.getInt(id.toString(), maxLives());
    }

    void setLives(UUID id, int value) {
        lives.set(id.toString(), value >= maxLives() ? null : value);
        try {
            lives.save(livesFile);
        } catch (IOException ex) {
            plugin.getLogger().warning("Could not save lives.yml: " + ex.getMessage());
        }
    }

    /** (A death another plugin cancelled - a second chance, a minigame - costs nothing.) */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Player p = event.getEntity();
        ConfigurationSection c = cfg();
        if (!c.getBoolean("enabled", true)) {
            return;
        }
        if (c.getBoolean("death-sound", true)) {
            // as far as the death messages reach (everyone, when proximity-deaths is off)
            boolean everywhere = !c.getBoolean("proximity-deaths", true);
            double radius = c.getDouble("proximity-chat.radius", 52);
            for (Player other : Bukkit.getOnlinePlayers()) {
                if (everywhere || (other.getWorld().equals(p.getWorld())
                        && other.getLocation().distanceSquared(p.getLocation()) <= radius * radius)) {
                    other.playSound(other.getLocation(), Sound.ENTITY_WITHER_SPAWN, SoundCategory.MASTER, 0.6f, 1.0f);
                }
            }
        }
        if (!c.getBoolean("death-ban", true) || p.hasPermission("realmshift.deathban.bypass")) {
            return;
        }
        int left = livesOf(p.getUniqueId()) - 1;
        if (left > 0) {
            setLives(p.getUniqueId(), left);
            send(p, "life-lost", "lives", String.valueOf(left));
            return;
        }
        long hours = Math.max(1, c.getLong("ban-hours", 48));
        setLives(p.getUniqueId(), maxLives());  // back with full lives once the ban is over
        String reason = plugin.getConfig().getString("messages.ban-reason", "You ran out of lives.");
        plugin.getLogger().info(p.getName() + " ran out of lives, banned for " + hours + " h");
        nearby(p.getLocation(), eliminated(p.getName(), hours));
        // a second later, so the death screen and the sound get through first
        Bukkit.getScheduler().runTaskLater(plugin, () ->
                p.ban(reason, Duration.ofHours(hours), "Realmshift", true), 20L);
    }

    /** Lifts a death ban and gives full lives back. */
    void pardon(OfflinePlayer target) {
        Bukkit.getBanList(BanListType.PROFILE).pardon(Bukkit.createProfile(target.getUniqueId(), target.getName()));
        setLives(target.getUniqueId(), maxLives());
    }

    private void send(Player p, String key, String tag, String value) {
        String text = plugin.getConfig().getString("messages." + key);
        if (text != null && !text.isEmpty()) {
            p.sendMessage(MiniMessage.miniMessage().deserialize(plugin.getConfig().getString("messages.prefix", "") + text,
                    Placeholder.unparsed(tag, value)));
        }
    }

    private Component eliminated(String player, long hours) {
        String text = plugin.getConfig().getString("messages.eliminated");
        if (text == null || text.isEmpty()) {
            return null;
        }
        return MiniMessage.miniMessage().deserialize(text, Placeholder.unparsed("player", player),
                Placeholder.unparsed("hours", String.valueOf(hours)));
    }

    /** To the console, and to the players near a spot (everyone, when proximity is off). */
    private void nearby(Location at, Component message) {
        ConfigurationSection c = cfg();
        nearby(at, message, c.getBoolean("proximity-deaths", true) ? c.getDouble("proximity-chat.radius", 52) : 0);
    }

    /** To the console, and to the players within radius blocks of a spot (everyone, when radius is 0 or less). */
    private void nearby(Location at, Component message, double radius) {
        if (message == null) {
            return;
        }
        Bukkit.getConsoleSender().sendMessage(message);
        boolean everywhere = radius <= 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (everywhere || p.hasPermission("realmshift.chat.spy") || (p.getWorld().equals(at.getWorld())
                    && p.getLocation().distanceSquared(at) <= radius * radius)) {
                p.sendMessage(message);
            }
        }
    }

    /** "X joined the game" reaches only the players within the server's view distance of where they appear. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onJoinMessage(org.bukkit.event.player.PlayerJoinEvent event) {
        double radius = joinQuitRadius();
        if (radius > 0) {
            Component message = event.joinMessage();
            event.joinMessage(null);
            nearby(event.getPlayer().getLocation(), message, radius);
        }
    }

    /** ... and "X left the game" only those near where they left. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onQuitMessage(org.bukkit.event.player.PlayerQuitEvent event) {
        double radius = joinQuitRadius();
        if (radius > 0) {
            Component message = event.quitMessage();
            event.quitMessage(null);
            Player leaving = event.getPlayer();
            Location at = leaving.getLocation();
            if (message != null) {
                Bukkit.getConsoleSender().sendMessage(message);
                for (Player p : Bukkit.getOnlinePlayers()) {
                    if (p != leaving && (p.hasPermission("realmshift.chat.spy") || (p.getWorld().equals(at.getWorld())
                            && p.getLocation().distanceSquared(at) <= radius * radius))) {
                        p.sendMessage(message);
                    }
                }
            }
        }
    }

    private double joinQuitRadius() {
        ConfigurationSection c = cfg();
        return c.getBoolean("enabled", true) ? c.getDouble("proximity-join-quit", 224) : 0;
    }

    /** Death messages reach only the players nearby (the dead player too: they stand at the spot). */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeathMessage(PlayerDeathEvent event) {
        ConfigurationSection c = cfg();
        if (!c.getBoolean("enabled", true) || !c.getBoolean("proximity-deaths", true)) {
            return;
        }
        Component message = event.deathMessage();
        event.deathMessage(null);
        nearby(event.getEntity().getLocation(), message);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onAdvancement(PlayerAdvancementDoneEvent event) {
        ConfigurationSection c = cfg();
        if (c.getBoolean("enabled", true) && c.getBoolean("hide-advancements", true)) {
            event.message(null);
        }
    }

    // ---------------------------------------------------------------- proximity chat

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        ConfigurationSection c = cfg();
        if (!c.getBoolean("enabled", true) || !c.getBoolean("proximity-chat.enabled", true)) {
            return;
        }
        Player sender = event.getPlayer();
        double radius = c.getDouble("proximity-chat.radius", 52);
        Location from = sender.getLocation();
        int heard = 0;
        for (var it = event.viewers().iterator(); it.hasNext(); ) {
            Audience viewer = it.next();
            if (!(viewer instanceof Player p) || p.equals(sender)) {
                continue;  // the console and the writer always see it
            }
            boolean near = p.getWorld().equals(from.getWorld()) && p.getLocation().distanceSquared(from) <= radius * radius;
            if (near) {
                heard++;
            } else if (!p.hasPermission("realmshift.chat.spy")) {
                it.remove();
            }
        }
        if (heard == 0) {
            String text = plugin.getConfig().getString("messages.nobody-heard");
            if (text != null && !text.isEmpty()) {
                sender.sendMessage(MiniMessage.miniMessage().deserialize(text));
            }
        }
    }

    // ---------------------------------------------------------------- no private messages

    private List<String> blockedCommands() {
        ConfigurationSection c = cfg();
        if (!c.getBoolean("enabled", true) || !c.getBoolean("block-private-messages.enabled", true)) {
            return List.of();
        }
        List<String> list = c.getStringList("block-private-messages.commands");
        if (list.isEmpty()) {  // a config without the list still blocks the usual ones
            list = List.of("msg", "tell", "w", "teammsg", "tm",
                    "minecraft:msg", "minecraft:tell", "minecraft:w", "minecraft:teammsg", "minecraft:tm");
        }
        return list.stream().map(x -> x.toLowerCase(Locale.ROOT)).toList();
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        if (event.getPlayer().hasPermission("realmshift.msg.bypass")) {
            return;
        }
        String label = event.getMessage().substring(1).split(" ", 2)[0].toLowerCase(Locale.ROOT);
        if (blockedCommands().contains(label)) {
            event.setCancelled(true);
            String text = plugin.getConfig().getString("messages.no-private-messages");
            if (text != null && !text.isEmpty()) {
                event.getPlayer().sendMessage(MiniMessage.miniMessage().deserialize(text));
            }
        }
    }

    /** The blocked commands don't show up in tab completion either. */
    @EventHandler
    public void onCommandList(PlayerCommandSendEvent event) {
        if (!event.getPlayer().hasPermission("realmshift.msg.bypass")) {
            event.getCommands().removeAll(blockedCommands());
        }
    }

    // ---------------------------------------------------------------- fewer mobs

    @EventHandler
    public void onWorldLoad(WorldLoadEvent event) {
        applySpawnLimits(event.getWorld());
    }

    /** Once everything has loaded (Paper applies its own world settings while worlds load), once more - and say so. */
    @EventHandler
    public void onServerLoad(ServerLoadEvent event) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            StringBuilder caps = new StringBuilder();
            for (World w : Bukkit.getWorlds()) {
                applySpawnLimits(w);
                caps.append(caps.isEmpty() ? "" : ", ").append(w.getName()).append(' ')
                        .append(w.getSpawnLimit(SpawnCategory.MONSTER)).append('/')
                        .append(w.getSpawnLimit(SpawnCategory.ANIMAL));
            }
            if (cfg().getBoolean("enabled", true)) {
                plugin.getLogger().info("Mob caps in force: " + caps);
            }
        }, 20L);
    }

    /**
     * The world's mob cap is shared out per player and scales with the loaded chunks, so on top of it: no new
     * monster (or animal) spawns by itself where that many of its kind are already within 64 blocks.
     */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onNaturalSpawn(CreatureSpawnEvent event) {
        if (event.getSpawnReason() != CreatureSpawnEvent.SpawnReason.NATURAL) {
            return;  // (the animals new chunks come with are thinned out by the datapack's biomes)
        }
        ConfigurationSection c = cfg();
        if (!c.getBoolean("enabled", true)) {
            return;
        }
        SpawnCategory category = event.getEntity().getSpawnCategory();
        int limit = category == SpawnCategory.MONSTER ? c.getInt("spawn-limits.monsters", 5)
                : category == SpawnCategory.ANIMAL ? c.getInt("spawn-limits.animals", 2) : -1;
        if (limit < 0) {
            return;
        }
        // within 64 blocks across, at any height (the Far Lands are one tall wall of dark tunnels)
        if (nearby(event.getLocation(), category, event.getEntity()) >= limit) {
            event.setCancelled(true);
            capped++;
        } else {
            allowed++;
        }
    }

    /** natural spawns let through / stopped by the area limit since the start */
    long allowed, capped;

    /** How many living entities of that category are within 64 blocks across of l, at any height. */
    static int nearby(Location l, SpawnCategory category, Entity except) {
        int n = 0;
        for (Entity e : l.getWorld().getNearbyLivingEntities(l, 64, 512)) {
            if (e != except && e.getSpawnCategory() == category) {
                n++;
            }
        }
        return n;
    }

    private void applySpawnLimits(World w) {
        ConfigurationSection c = cfg();
        if (!c.getBoolean("enabled", true)) {
            return;
        }
        int monsters = c.getInt("spawn-limits.monsters", 5);
        int animals = c.getInt("spawn-limits.animals", 2);
        if (monsters >= 0) {
            w.setSpawnLimit(SpawnCategory.MONSTER, monsters);
        }
        if (animals >= 0) {
            w.setSpawnLimit(SpawnCategory.ANIMAL, animals);
        }
    }

    // ---------------------------------------------------------------- no vaults

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        ConfigurationSection c = cfg();
        if (!c.getBoolean("enabled", true) || !c.getBoolean("remove-vaults", true)) {
            return;
        }
        var vaults = event.getChunk().getTileEntities(b -> b.getType() == Material.VAULT, false);
        if (vaults.isEmpty()) {
            return;
        }
        // not while the chunk is still loading: a tick later
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!event.getChunk().isLoaded()) {
                return;  // unloaded again already: reading its blocks would load it; done when it next loads
            }
            int removed = 0;
            for (BlockState state : vaults) {
                if (state.getBlock().getType() == Material.VAULT) {
                    state.getBlock().setType(Material.AIR, false);
                    removed++;
                }
            }
            plugin.getLogger().info("Removed " + removed + " vault(s) in chunk " + event.getChunk().getX() + " "
                    + event.getChunk().getZ() + " of " + event.getWorld().getName());
        });
    }
}
