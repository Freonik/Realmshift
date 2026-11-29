package cz.realmshift;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;

import java.net.URL;

/**
 * Runs before the worlds load: hands the bundled datapack (the realms' dimensions, terrain and biomes) to the
 * server, so the realms exist from the first start without anyone copying files into the world folder.
 */
public final class RealmshiftBootstrap implements PluginBootstrap {

    @Override
    public void bootstrap(BootstrapContext context) {
        context.getLifecycleManager().registerEventHandler(LifecycleEvents.DATAPACK_DISCOVERY, event -> {
            try {
                URL url = RealmshiftBootstrap.class.getResource("/datapack");
                if (url == null) {
                    context.getLogger().error("The Realmshift datapack is missing from the plugin jar");
                    return;
                }
                // always on: chunks that were generated in a realm need its dimension to stay valid
                event.registrar().discoverPack(url.toURI(), "realmshift", c -> c.autoEnableOnServerStart(true));
            } catch (Exception ex) {
                context.getLogger().error("Could not load the Realmshift datapack: " + ex.getMessage());
            }
        });
    }
}
