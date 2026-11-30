package cz.realmshift;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import io.papermc.paper.command.brigadier.argument.resolvers.selector.PlayerSelectorArgumentResolver;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.util.BiomeSearchResult;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Realmshift: the realms (Farlands, Great Sea, Amplified, Mist, Underworld) as their own dimensions, and the
 * commands to travel there. The dimensions come from the bundled datapack (see {@link RealmshiftBootstrap}).
 */
public final class Realmshift extends JavaPlugin {

    private final Map<String, Realm> realms = new LinkedHashMap<>();
    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Map<String, CompletableFuture<Location>> searching = new HashMap<>();
    private YamlConfiguration spawns;
    private File spawnsFile;
    private SpotFinder finder;
    private Preview preview;
    private NamespacedKey backKey;
    private SmpRules smp;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        backKey = new NamespacedKey(this, "back");
        finder = new SpotFinder(this);
        preview = new Preview(this);
        spawnsFile = new File(getDataFolder(), "spawns.yml");
        spawns = YamlConfiguration.loadConfiguration(spawnsFile);
        loadRealms();
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
            Commands commands = event.registrar();
            commands.register(realmCommand().build(), "Travel to the realms", List.of("realms"));
            commands.register(adminCommand().build(), "Realmshift administration", List.of());
        });
        int loaded = 0;
        for (Realm realm : realms.values()) {
            if (realm.world() != null) {
                loaded++;
            } else {
                getLogger().warning("The realm " + realm.id() + " is not loaded (is the datapack enabled?)");
            }
        }
        getLogger().info("Loaded " + loaded + "/" + realms.size() + " realms");
        new Ambience(this).start();
        smp = new SmpRules(this);
        smp.start();
    }

    private void loadRealms() {
        reloadConfig();
        realms.clear();
        for (String id : Realm.IDS) {
            ConfigurationSection s = getConfig().getConfigurationSection("realms." + id);
            String name = s != null ? s.getString("name", id) : id;
            boolean enabled = s == null || s.getBoolean("enabled", true);
            realms.put(id, new Realm(id, name, enabled));
        }
    }

    // ---------------------------------------------------------------- messages

    private void send(CommandSender to, String key, TagResolver... tags) {
        send(to, key, Map.of(), tags);
    }

    /** raw: text put in before parsing, also inside tag arguments like click commands (ids only, never player text). */
    private void send(CommandSender to, String key, Map<String, String> raw, TagResolver... tags) {
        String text = getConfig().getString("messages." + key);
        if (text == null || text.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> e : raw.entrySet()) {
            text = text.replace("<" + e.getKey() + ">", e.getValue());
        }
        String prefix = getConfig().getString("messages.prefix", "");
        to.sendMessage(MiniMessage.miniMessage().deserialize(prefix + text, TagResolver.resolver(tags)));
    }

    private static TagResolver realmTag(Realm realm) {
        return Placeholder.parsed("realm", realm.name());
    }

    // ---------------------------------------------------------------- /realm

    private SuggestionProvider<CommandSourceStack> realmSuggestions(boolean onlyUsable) {
        return (ctx, builder) -> {
            CommandSender sender = ctx.getSource().getSender();
            for (Realm realm : realms.values()) {
                if (!onlyUsable || canUse(sender, realm)) {
                    if (realm.id().startsWith(builder.getRemainingLowerCase())) {
                        builder.suggest(realm.id());
                    }
                }
            }
            return builder.buildFuture();
        };
    }

    private boolean canUse(CommandSender sender, Realm realm) {
        return realm.enabled() && sender.hasPermission("realmshift.realm." + realm.id());
    }

    private LiteralArgumentBuilder<CommandSourceStack> realmCommand() {
        return Commands.literal("realm")
                .requires(src -> src.getSender().hasPermission("realmshift.use"))
                .executes(ctx -> list(ctx.getSource().getSender()))
                .then(Commands.literal("list").executes(ctx -> list(ctx.getSource().getSender())))
                .then(Commands.literal("back").executes(ctx -> {
                    if (ctx.getSource().getExecutor() instanceof Player p) {
                        back(p);
                    } else {
                        send(ctx.getSource().getSender(), "players-only");
                    }
                    return Command.SINGLE_SUCCESS;
                }))
                .then(Commands.argument("realm", StringArgumentType.word())
                        .suggests(realmSuggestions(true))
                        .executes(ctx -> {
                            CommandSender sender = ctx.getSource().getSender();
                            if (!(ctx.getSource().getExecutor() instanceof Player p)) {
                                send(sender, "players-only");
                                return Command.SINGLE_SUCCESS;
                            }
                            Realm realm = realm(ctx, sender);
                            if (realm == null) {
                                return Command.SINGLE_SUCCESS;
                            }
                            if (!canUse(p, realm)) {
                                send(p, "realm-closed", realmTag(realm));
                                return Command.SINGLE_SUCCESS;
                            }
                            long now = System.currentTimeMillis();
                            long cooldown = getConfig().getLong("cooldown-seconds", 10) * 1000L;
                            Long last = cooldowns.get(p.getUniqueId());
                            if (last != null && now - last < cooldown && !p.hasPermission("realmshift.bypass-cooldown")) {
                                send(p, "cooldown", Placeholder.unparsed("seconds",
                                        String.valueOf((cooldown - (now - last) + 999) / 1000)));
                                return Command.SINGLE_SUCCESS;
                            }
                            cooldowns.put(p.getUniqueId(), now);
                            travel(p, realm);
                            return Command.SINGLE_SUCCESS;
                        }));
    }

    private Realm realm(CommandContext<CommandSourceStack> ctx, CommandSender sender) {
        String id = StringArgumentType.getString(ctx, "realm").toLowerCase(Locale.ROOT);
        Realm realm = realms.get(id);
        if (realm == null) {
            send(sender, "unknown-realm", Placeholder.unparsed("id", id));
        }
        return realm;
    }

    private int list(CommandSender sender) {
        send(sender, "list-header");
        for (Realm realm : realms.values()) {
            if (!canUse(sender, realm)) {
                continue;
            }
            send(sender, realm.world() != null ? "list-entry" : "list-entry-missing", Map.of("id", realm.id()),
                    realmTag(realm));
        }
        return Command.SINGLE_SUCCESS;
    }

    /** Takes a player to a realm, remembering where they came from (unless they come from another realm). */
    void travel(Player p, Realm realm) {
        World world = realm.world();
        if (world == null) {
            send(p, "realm-missing", realmTag(realm));
            return;
        }
        if (p.getWorld().equals(world)) {
            send(p, "already-there", realmTag(realm));
            return;
        }
        Location stored = storedSpawn(realm, world);
        if (stored == null) {
            send(p, "searching", realmTag(realm));
        }
        spawnOf(realm, world).whenComplete((spot, error) -> {
            if (error != null || spot == null) {
                getLogger().warning("No arrival point in " + realm.id() + ": " + error);
                send(p, "realm-missing", realmTag(realm));
                return;
            }
            if (!p.isOnline()) {
                return;
            }
            if (!Realm.isRealm(p.getWorld())) {
                p.getPersistentDataContainer().set(backKey, PersistentDataType.STRING, write(p.getLocation()));
            }
            p.teleportAsync(spot, PlayerTeleportEvent.TeleportCause.PLUGIN).thenAccept(ok -> {
                if (ok) {
                    send(p, "arrived", realmTag(realm));
                }
            });
        });
    }

    private void back(Player p) {
        if (!Realm.isRealm(p.getWorld())) {
            send(p, "not-in-realm");
            return;
        }
        String raw = p.getPersistentDataContainer().get(backKey, PersistentDataType.STRING);
        Location target = raw != null ? read(raw) : null;
        if (target == null) {
            target = Bukkit.getWorlds().getFirst().getSpawnLocation();
        }
        p.teleportAsync(target, PlayerTeleportEvent.TeleportCause.PLUGIN).thenAccept(ok -> {
            if (ok) {
                p.getPersistentDataContainer().remove(backKey);
                send(p, "returned");
            }
        });
    }

    // ---------------------------------------------------------------- arrival points

    /** Where players arrive: the saved point, or one found once and then saved. */
    private CompletableFuture<Location> spawnOf(Realm realm, World world) {
        Location stored = storedSpawn(realm, world);
        if (stored != null) {
            return CompletableFuture.completedFuture(stored);
        }
        // several players asking at once share one search (everything here runs on the main thread)
        CompletableFuture<Location> running = searching.get(realm.id());
        if (running != null) {
            return running;
        }
        int[] centre = searchCentre(realm, world);
        CompletableFuture<Location> search = finder.find(world, centre[0], centre[1]).thenApply(found -> {
            Location spot = found != null ? found : SpotFinder.platform(world);
            saveSpawn(realm, spot);
            getLogger().info("Arrival point of " + realm.id() + " set to " + spot.getBlockX() + " " + spot.getBlockY()
                    + " " + spot.getBlockZ() + (found == null ? " (no safe ground nearby, built a platform)" : ""));
            return spot;
        });
        if (!search.isDone()) {
            searching.put(realm.id(), search);
            search.whenComplete((spot, error) -> searching.remove(realm.id()));
        }
        return search;
    }

    /** The biomes of the classic Far Lands (the first zone); everything else in the Farlands has biomes of its own. */
    private static final List<Biome> CLASSIC_FARLANDS = List.of(Biome.SNOWY_PLAINS, Biome.SNOWY_TAIGA, Biome.PLAINS,
            Biome.TAIGA, Biome.FOREST, Biome.DARK_FOREST, Biome.SAVANNA, Biome.BIRCH_FOREST, Biome.DESERT,
            Biome.BADLANDS, Biome.JUNGLE);

    /**
     * Where the search for an arrival point starts, as a chunk. The Farlands' first zone is around 0,0 on 26.3, but
     * on 26.2 the zones are regions, so there the nearest classic Far Lands are looked up by their biomes.
     */
    private int[] searchCentre(Realm realm, World world) {
        if (!realm.id().equals("farlands")) {
            return new int[]{0, 0};
        }
        BiomeSearchResult found = world.locateNearestBiome(new Location(world, 0, 80, 0), 16000,
                CLASSIC_FARLANDS.toArray(new Biome[0]));
        if (found == null) {
            return new int[]{0, 0};
        }
        Location l = found.getLocation();
        getLogger().info("Nearest classic Far Lands at " + l.getBlockX() + " " + l.getBlockZ());
        return new int[]{l.getBlockX() >> 4, l.getBlockZ() >> 4};
    }

    private Location storedSpawn(Realm realm, World world) {
        ConfigurationSection s = spawns.getConfigurationSection(realm.id());
        if (s == null) {
            return null;
        }
        return new Location(world, s.getDouble("x"), s.getDouble("y"), s.getDouble("z"),
                (float) s.getDouble("yaw"), (float) s.getDouble("pitch"));
    }

    private void saveSpawn(Realm realm, Location spot) {
        spawns.set(realm.id() + ".x", spot.getX());
        spawns.set(realm.id() + ".y", spot.getY());
        spawns.set(realm.id() + ".z", spot.getZ());
        spawns.set(realm.id() + ".yaw", (double) spot.getYaw());
        spawns.set(realm.id() + ".pitch", (double) spot.getPitch());
        try {
            spawns.save(spawnsFile);
        } catch (IOException ex) {
            getLogger().warning("Could not save spawns.yml: " + ex.getMessage());
        }
    }

    private static String write(Location l) {
        return l.getWorld().getKey() + "|" + l.getX() + "|" + l.getY() + "|" + l.getZ() + "|" + l.getYaw() + "|" + l.getPitch();
    }

    private static Location read(String raw) {
        try {
            String[] p = raw.split("\\|");
            NamespacedKey key = NamespacedKey.fromString(p[0]);
            World w = key != null ? Bukkit.getWorld(key) : null;
            if (w == null) {
                return null;
            }
            return new Location(w, Double.parseDouble(p[1]), Double.parseDouble(p[2]), Double.parseDouble(p[3]),
                    Float.parseFloat(p[4]), Float.parseFloat(p[5]));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    // ---------------------------------------------------------------- /realmshift (admin)

    private LiteralArgumentBuilder<CommandSourceStack> adminCommand() {
        return Commands.literal("realmshift")
                .requires(src -> src.getSender().hasPermission("realmshift.admin"))
                .then(Commands.literal("reload").executes(ctx -> {
                    loadRealms();
                    smp.reload();
                    spawns = YamlConfiguration.loadConfiguration(spawnsFile);
                    send(ctx.getSource().getSender(), "reloaded");
                    return Command.SINGLE_SUCCESS;
                }))
                .then(Commands.literal("setspawn").then(Commands.argument("realm", StringArgumentType.word())
                        .suggests(realmSuggestions(false))
                        .executes(ctx -> {
                            CommandSender sender = ctx.getSource().getSender();
                            Realm realm = realm(ctx, sender);
                            if (realm == null) {
                                return Command.SINGLE_SUCCESS;
                            }
                            if (!(ctx.getSource().getExecutor() instanceof Player p) || !p.getWorld().equals(realm.world())) {
                                send(sender, "setspawn-wrong-world", realmTag(realm));
                                return Command.SINGLE_SUCCESS;
                            }
                            saveSpawn(realm, p.getLocation());
                            send(sender, "spawn-set", realmTag(realm));
                            return Command.SINGLE_SUCCESS;
                        })))
                .then(Commands.literal("resetspawn").then(Commands.argument("realm", StringArgumentType.word())
                        .suggests(realmSuggestions(false))
                        .executes(ctx -> {
                            CommandSender sender = ctx.getSource().getSender();
                            Realm realm = realm(ctx, sender);
                            if (realm != null) {
                                spawns.set(realm.id(), null);
                                try {
                                    spawns.save(spawnsFile);
                                } catch (IOException ex) {
                                    getLogger().warning("Could not save spawns.yml: " + ex.getMessage());
                                }
                                send(sender, "spawn-reset", realmTag(realm));
                            }
                            return Command.SINGLE_SUCCESS;
                        })))
                .then(Commands.literal("send").then(Commands.argument("player", ArgumentTypes.player())
                        .then(Commands.argument("realm", StringArgumentType.word())
                                .suggests(realmSuggestions(false))
                                .executes(ctx -> {
                                    CommandSender sender = ctx.getSource().getSender();
                                    Realm realm = realm(ctx, sender);
                                    if (realm == null) {
                                        return Command.SINGLE_SUCCESS;
                                    }
                                    List<Player> targets = ctx.getArgument("player", PlayerSelectorArgumentResolver.class)
                                            .resolve(ctx.getSource());
                                    for (Player target : targets) {
                                        travel(target, realm);
                                    }
                                    send(sender, "sent", realmTag(realm),
                                            Placeholder.unparsed("count", String.valueOf(targets.size())));
                                    return Command.SINGLE_SUCCESS;
                                }))))
                .then(Commands.literal("lives").then(Commands.argument("player", StringArgumentType.word())
                        .executes(ctx -> {
                            OfflinePlayer target = offline(ctx);
                            if (target != null) {
                                send(ctx.getSource().getSender(), "lives-of", Placeholder.unparsed("player", target.getName()),
                                        Placeholder.unparsed("lives", String.valueOf(smp.livesOf(target.getUniqueId()))));
                            }
                            return Command.SINGLE_SUCCESS;
                        })
                        .then(Commands.argument("lives", IntegerArgumentType.integer(1, 100)).executes(ctx -> {
                            OfflinePlayer target = offline(ctx);
                            if (target != null) {
                                int n = IntegerArgumentType.getInteger(ctx, "lives");
                                smp.setLives(target.getUniqueId(), n);
                                send(ctx.getSource().getSender(), "lives-of", Placeholder.unparsed("player", target.getName()),
                                        Placeholder.unparsed("lives", String.valueOf(smp.livesOf(target.getUniqueId()))));
                            }
                            return Command.SINGLE_SUCCESS;
                        }))))
                .then(Commands.literal("unban").then(Commands.argument("player", StringArgumentType.word())
                        .executes(ctx -> {
                            OfflinePlayer target = offline(ctx);
                            if (target != null) {
                                smp.pardon(target);
                                send(ctx.getSource().getSender(), "unbanned", Placeholder.unparsed("player", target.getName()));
                            }
                            return Command.SINGLE_SUCCESS;
                        })))
                .then(Commands.literal("arrival").then(Commands.argument("realm", StringArgumentType.word())
                        .suggests(realmSuggestions(false))
                        .executes(ctx -> {
                            CommandSender sender = ctx.getSource().getSender();
                            Realm realm = realm(ctx, sender);
                            World world = realm != null ? realm.world() : null;
                            if (realm != null && world == null) {
                                send(sender, "realm-missing", realmTag(realm));
                            } else if (world != null) {
                                spawnOf(realm, world).whenComplete((spot, error) -> {
                                    if (spot != null) {
                                        send(sender, "arrival", realmTag(realm), Placeholder.unparsed("pos",
                                                spot.getBlockX() + " " + spot.getBlockY() + " " + spot.getBlockZ()));
                                    } else {
                                        getLogger().warning("No arrival point in " + realm.id() + ": " + error);
                                    }
                                });
                            }
                            return Command.SINGLE_SUCCESS;
                        })))
                .then(Commands.literal("preview").then(Commands.argument("realm", StringArgumentType.word())
                        .suggests(realmSuggestions(false))
                        .executes(ctx -> preview(ctx, 128, 0, 0))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 512))
                                .executes(ctx -> preview(ctx, IntegerArgumentType.getInteger(ctx, "radius"), 0, 0))
                                .then(Commands.argument("x", IntegerArgumentType.integer(-1000000, 1000000))
                                        .then(Commands.argument("z", IntegerArgumentType.integer(-1000000, 1000000))
                                                .executes(ctx -> preview(ctx, IntegerArgumentType.getInteger(ctx, "radius"),
                                                        IntegerArgumentType.getInteger(ctx, "x"),
                                                        IntegerArgumentType.getInteger(ctx, "z"))))))));
    }

    /** A player who has played here before, by name; tells the sender when there is none. */
    private OfflinePlayer offline(CommandContext<CommandSourceStack> ctx) {
        String name = StringArgumentType.getString(ctx, "player");
        OfflinePlayer p = Bukkit.getOfflinePlayerIfCached(name);
        if (p == null || p.getName() == null) {
            send(ctx.getSource().getSender(), "unknown-player", Placeholder.unparsed("player", name));
            return null;
        }
        return p;
    }

    private int preview(CommandContext<CommandSourceStack> ctx, int radius, int x, int z) {
        CommandSender sender = ctx.getSource().getSender();
        Realm realm = realm(ctx, sender);
        if (realm == null) {
            return Command.SINGLE_SUCCESS;
        }
        World world = realm.world();
        if (world == null) {
            send(sender, "realm-missing", realmTag(realm));
            return Command.SINGLE_SUCCESS;
        }
        send(sender, "preview-started", realmTag(realm), Placeholder.unparsed("radius", String.valueOf(radius)));
        String where = x == 0 && z == 0 ? "" : " at " + x + " " + z;
        preview.render(world, realm.id(), radius, x, z, result -> {
            getLogger().info("Preview of " + realm.id() + where + " written: " + result.stats());
            send(sender, "preview-done", realmTag(realm), Placeholder.unparsed("file", result.top().getPath()));
        }, problem -> {
            getLogger().warning("Preview of " + realm.id() + " failed: " + problem);
            send(sender, "preview-failed", realmTag(realm));
        });
        return Command.SINGLE_SUCCESS;
    }
}
