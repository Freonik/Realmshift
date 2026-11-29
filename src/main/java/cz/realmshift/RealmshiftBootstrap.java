package cz.realmshift;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;

import java.net.URL;

/**
 * Runs before the worlds load: hands the bundled datapack (the realms' dimensions, terrain and biomes) to the
 * server, so the realms exist from the first start without anyone copying files into the world folder. The jar
 * holds one pack per Minecraft version (the worldgen format differs); the one matching the server is used.
 */
public final class RealmshiftBootstrap implements PluginBootstrap {

    @Override
    public void bootstrap(BootstrapContext context) {
        context.getLifecycleManager().registerEventHandler(LifecycleEvents.DATAPACK_DISCOVERY, event -> {
            try {
                String version = packVersion();
                URL url = RealmshiftBootstrap.class.getResource("/datapack/" + version);
                if (url == null) {
                    context.getLogger().error("Realmshift has no realms for Minecraft " + version + " - it needs Paper 26.3");
                    return;
                }
                context.getLogger().info("Using the realms datapack for Minecraft " + version);
                // always on: chunks that were generated in a realm need its dimension to stay valid
                event.registrar().discoverPack(url.toURI(), "realmshift", c -> c.autoEnableOnServerStart(true));
            } catch (Exception ex) {
                context.getLogger().error("Could not load the Realmshift datapack: " + ex.getMessage());
            }
        });
    }

    /**
     * Which of the bundled datapacks fits this server. Only 26.3 is bundled (older versions write worldgen in another
     * format); anything newer gets it too.
     */
    static String packVersion() {
        String mc;
        try {
            mc = io.papermc.paper.ServerBuildInfo.buildInfo().minecraftVersionId();
        } catch (Throwable t) {
            mc = "";
        }
        return mc.startsWith("26.2") || mc.startsWith("26.1") ? mc : "26.3";
    }
}
