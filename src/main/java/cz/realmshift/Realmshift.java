package cz.realmshift;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.event.world.WorldInitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Locale;

/**
 * Realmshift: the overworld corrupts ring by ring from 75,000 blocks on (the Amplified, the Mist, the Great Sea,
 * the Far Lands and what lies behind them), and the Underworld lies below the nether's bedrock floor. The terrain
 * comes from the bundled datapack (see {@link RealmshiftBootstrap}); this class adds what a datapack can't do and
 * the server rules.
 */
public final class Realmshift extends JavaPlugin implements Listener {

    private static final List<String> PREVIEW_WORLDS = List.of("overworld", "nether", "underworld");

    private Preview preview;
    private SmpRules smp;
    private Underworld underworld;

    @Override
    public void onEnable() {
        Ruins.load(getLogger());
        saveDefaultConfig();
        preview = new Preview(this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event ->
                event.registrar().register(adminCommand().build(), "Realmshift administration", List.of()));
        new Ambience(this).start();
        new Rockets(this).start();
        HiddenCoords coords = new HiddenCoords(this);
        coords.start();
        getLogger().info("F3 coordinates hidden in the Far Lands and the Underworld: " + (coords.ready() ? "ready" : "not possible on this server"));
        smp = new SmpRules(this);
        smp.start();
        underworld = new Underworld(this);
        underworld.start();
        // the plugin loads before the worlds (load: STARTUP), so the lava drain is there for their first chunks
        getServer().getPluginManager().registerEvents(this, this);
        for (World w : Bukkit.getWorlds()) {
            addDrain(w);
        }
    }

    @EventHandler
    public void onWorldInit(WorldInitEvent event) {
        addDrain(event.getWorld());
    }

    private void addDrain(World world) {
        Drain drain = Drain.of(world);
        if (drain != null && world.getPopulators().stream().noneMatch(p -> p instanceof Drain)) {
            world.getPopulators().add(drain);
        }
    }

    @EventHandler
    public void onServerLoad(ServerLoadEvent event) {
        World nether = Bukkit.getWorld(Underworld.NETHER);
        getLogger().info("Corrupted rings from " + Zones.START.get("amplified") + " blocks, the Void from "
                + Zones.START.get("voidlands") + "; the Underworld "
                + (nether != null && nether.getMinHeight() < Underworld.TOP
                ? "below the nether (y " + nether.getMinHeight() + " to " + Underworld.TOP + ")"
                : "is missing (the nether starts at y " + (nether != null ? nether.getMinHeight() : "?") + ")"));
    }

    // ---------------------------------------------------------------- messages

    private void send(CommandSender to, String key, TagResolver... tags) {
        String text = getConfig().getString("messages." + key);
        if (text == null || text.isEmpty()) {
            return;
        }
        String prefix = getConfig().getString("messages.prefix", "");
        to.sendMessage(MiniMessage.miniMessage().deserialize(prefix + text, TagResolver.resolver(tags)));
    }

    // ---------------------------------------------------------------- /realmshift (admin)

    private static SuggestionProvider<CommandSourceStack> suggest(List<String> values) {
        return (ctx, builder) -> {
            for (String v : values) {
                if (v.startsWith(builder.getRemainingLowerCase())) {
                    builder.suggest(v);
                }
            }
            return builder.buildFuture();
        };
    }

    private LiteralArgumentBuilder<CommandSourceStack> adminCommand() {
        return Commands.literal("realmshift")
                .requires(src -> src.getSender().hasPermission("realmshift.admin"))
                .then(Commands.literal("reload").executes(ctx -> {
                    reloadConfig();
                    smp.reload();
                    underworld.reload();
                    send(ctx.getSource().getSender(), "reloaded");
                    return Command.SINGLE_SUCCESS;
                }))
                .then(Commands.literal("zone").executes(ctx -> {
                    Location l = ctx.getSource().getLocation();
                    String zone = Underworld.isUnderworld(l) ? "underworld"
                            : l.getWorld().getEnvironment() == World.Environment.NORMAL
                            ? Zones.at(l.getX(), l.getZ()) : "vanilla";
                    send(ctx.getSource().getSender(), "zone", Placeholder.unparsed("zone", Zones.name(zone)),
                            Placeholder.unparsed("distance", String.valueOf((long) Math.hypot(l.getX(), l.getZ()))));
                    return Command.SINGLE_SUCCESS;
                }))
                .then(Commands.literal("mobs").executes(ctx -> {
                    // what the mob caps see here: the world's limits, what is around, what the area limit stopped
                    Location l = ctx.getSource().getLocation();
                    World w = l.getWorld();
                    ctx.getSource().getSender().sendMessage(net.kyori.adventure.text.Component.text(
                            "Mob caps in " + w.getName() + ": monsters " + w.getSpawnLimit(org.bukkit.entity.SpawnCategory.MONSTER)
                                    + ", animals " + w.getSpawnLimit(org.bukkit.entity.SpawnCategory.ANIMAL)
                                    + ". Within 64 blocks (any height): monsters "
                                    + SmpRules.nearby(l, org.bukkit.entity.SpawnCategory.MONSTER, null)
                                    + ", animals " + SmpRules.nearby(l, org.bukkit.entity.SpawnCategory.ANIMAL, null)
                                    + ". Natural spawns since the start: " + smp.allowed + " let through, "
                                    + smp.capped + " stopped by the area limit."));
                    return Command.SINGLE_SUCCESS;
                }))
                .then(Commands.literal("goto").then(Commands.argument("zone", StringArgumentType.word())
                        .suggests(suggest(List.copyOf(Zones.START.keySet())))
                        .executes(this::gotoZone)))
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
                .then(Commands.literal("view").then(Commands.argument("name", StringArgumentType.word())
                        .then(Commands.argument("x", IntegerArgumentType.integer(-1000000, 1000000))
                        .then(Commands.argument("y", IntegerArgumentType.integer(-128, 320))
                        .then(Commands.argument("z", IntegerArgumentType.integer(-1000000, 1000000))
                        .then(Commands.argument("yaw", IntegerArgumentType.integer(-360, 360))
                        .then(Commands.argument("pitch", IntegerArgumentType.integer(-90, 90)).executes(ctx -> {
                            String name = StringArgumentType.getString(ctx, "name");
                            World world = Bukkit.getWorlds().getFirst();
                            preview.view(world, name, IntegerArgumentType.getInteger(ctx, "x") + 0.5,
                                    IntegerArgumentType.getInteger(ctx, "y") + 1.6,
                                    IntegerArgumentType.getInteger(ctx, "z") + 0.5,
                                    IntegerArgumentType.getInteger(ctx, "yaw"), IntegerArgumentType.getInteger(ctx, "pitch"),
                                    file -> getLogger().info("View " + name + " written: " + file.getPath()),
                                    problem -> getLogger().warning("View " + name + " failed: " + problem));
                            return Command.SINGLE_SUCCESS;
                        }))))))))
                .then(Commands.literal("preview").then(Commands.argument("world", StringArgumentType.word())
                        .suggests(suggest(PREVIEW_WORLDS))
                        .executes(ctx -> preview(ctx, 128, 0, 0))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 512))
                                .executes(ctx -> preview(ctx, IntegerArgumentType.getInteger(ctx, "radius"), 0, 0))
                                .then(Commands.argument("x", IntegerArgumentType.integer(-1000000, 1000000))
                                        .then(Commands.argument("z", IntegerArgumentType.integer(-1000000, 1000000))
                                                .executes(ctx -> preview(ctx, IntegerArgumentType.getInteger(ctx, "radius"),
                                                        IntegerArgumentType.getInteger(ctx, "x"),
                                                        IntegerArgumentType.getInteger(ctx, "z"))))))));
    }

    /** Takes the admin into a ring, 300 blocks past its start (east of 0,0, at the same z as now). */
    private int gotoZone(CommandContext<CommandSourceStack> ctx) {
        CommandSender sender = ctx.getSource().getSender();
        String zone = StringArgumentType.getString(ctx, "zone").toLowerCase(Locale.ROOT);
        Integer start = Zones.START.get(zone);
        if (start == null) {
            send(sender, "unknown-zone", Placeholder.unparsed("zone", zone));
            return Command.SINGLE_SUCCESS;
        }
        if (!(ctx.getSource().getExecutor() instanceof Player p)) {
            send(sender, "players-only");
            return Command.SINGLE_SUCCESS;
        }
        World world = Bukkit.getWorlds().getFirst();
        // east of 0 0; the Mist lies north, the Great Sea south
        int x = zone.equals("mist") || zone.equals("great_sea") ? 0 : start + 300;
        int z = zone.equals("mist") ? -(start + 300) : zone.equals("great_sea") ? start + 300 : 0;
        world.getChunkAtAsync(x >> 4, z >> 4, true).thenAccept(chunk -> {
            int y = world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
            Location to = new Location(world, x + 0.5, y <= world.getMinHeight() ? 120 : y + 1, z + 0.5);
            p.teleportAsync(to, PlayerTeleportEvent.TeleportCause.COMMAND).thenAccept(ok -> {
                if (ok) {
                    send(p, "zone", Placeholder.unparsed("zone", Zones.name(zone)),
                            Placeholder.unparsed("distance", String.valueOf((long) Math.hypot(x, z))));
                }
            });
        });
        return Command.SINGLE_SUCCESS;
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
        String what = StringArgumentType.getString(ctx, "world").toLowerCase(Locale.ROOT);
        World world = what.equals("overworld") ? Bukkit.getWorlds().getFirst() : Bukkit.getWorld(Underworld.NETHER);
        if (!PREVIEW_WORLDS.contains(what) || world == null) {
            send(sender, "unknown-world", Placeholder.unparsed("world", what));
            return Command.SINGLE_SUCCESS;
        }
        Integer caveStart = what.equals("underworld") ? Underworld.TOP - 20 : null;
        send(sender, "preview-started", Placeholder.unparsed("world", what),
                Placeholder.unparsed("radius", String.valueOf(radius)));
        String where = x == 0 && z == 0 ? "" : " at " + x + " " + z;
        long started = System.nanoTime();
        preview.render(world, what, radius, x, z, caveStart, result -> {
            // (how long the chunks took to generate and the images to draw: the build compares it between versions)
            getLogger().info("Preview of " + what + where + " written: " + result.stats()
                    + String.format(Locale.ROOT, " (%.1f s)", (System.nanoTime() - started) / 1e9));
            send(sender, "preview-done", Placeholder.unparsed("world", what),
                    Placeholder.unparsed("file", result.top().getPath()));
        }, problem -> {
            getLogger().warning("Preview of " + what + " failed: " + problem);
            send(sender, "preview-failed", Placeholder.unparsed("world", what));
        });
        return Command.SINGLE_SUCCESS;
    }
}
