package cz.realmshift;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The corrupted rings of the overworld, by the distance from 0,0 where each one starts. Must match RINGS and ZONES
 * in tools/gen_datapack.py (the smoke test checks the biomes at these distances).
 */
final class Zones {

    /** zone id -> distance where it starts (the vanilla world is everything closer than the first one). */
    static final Map<String, Integer> START = new LinkedHashMap<>();

    static {
        String[] zones = {"amplified", "mist", "great_sea", "classic", "flowery_plains", "red_plains", "wavy_lands",
                "midnight_forest", "rainbow_forest", "ravager_desert", "spikes", "floating", "sand", "chunks", "fabric",
                "decay", "furtherlands", "voidlands"};
        for (int k = 0; k < zones.length; k++) {
            START.put(zones[k], 75000 + 5000 * k);
        }
    }

    /** The zone at a distance from 0,0, or "vanilla". */
    static String at(double distance) {
        String zone = "vanilla";
        for (Map.Entry<String, Integer> e : START.entrySet()) {
            if (distance >= e.getValue()) {
                zone = e.getKey();
            }
        }
        return zone;
    }

    static String name(String zone) {
        String n = zone.replace('_', ' ');
        return n.substring(0, 1).toUpperCase(Locale.ROOT) + n.substring(1);
    }

    private Zones() {
    }
}
