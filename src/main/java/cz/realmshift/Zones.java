package cz.realmshift;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The corrupted rings of the overworld, by the distance from 0,0 where each one starts. Must match RINGS and ZONES
 * in tools/gen_datapack.py: tools/check_datapack.py compares the numbers and names here with the generator's (and the
 * smoke test checks the biomes at these distances).
 */
final class Zones {

    /** zone id -> distance where it starts. The Mist and the Great Sea share their ring: north and south half. */
    static final Map<String, Integer> START = new LinkedHashMap<>();
    /** where the vanilla terrain comes back: start -> end */
    private static final int[][] VANILLA = {{40000, 60000}, {70000, 100000}};
    /** the far rings are this wide, with this much Far Lands between each two */
    static final int RING = 5000;
    static final int GAP = 2000;
    /** the Decay alone is this wide */
    static final int DECAY = 10000;
    /** the rings behind the Far Lands, from the inside out */
    private static final List<String> FAR = List.of("flowery_plains", "red_plains", "wavy_lands", "midnight_forest",
            "rainbow_forest", "ravager_desert", "spikes", "floating", "sand", "chunks", "fabric", "decay", "furtherlands",
            "voidlands");

    static {
        START.put("amplified", 30000);
        START.put("mist", 60000);
        START.put("great_sea", 60000);
        START.put("classic", 100000);
        int at = 110000;
        for (int k = 0; k < FAR.size(); k++) {
            if (k > 0) {
                at += (FAR.get(k - 1).equals("decay") ? DECAY : RING) + (hasGapBefore(FAR.get(k)) ? GAP : 0);
            }
            START.put(FAR.get(k), at);
        }
    }

    /** The middle of the Mist's and the Great Sea's ring (it ends where the second vanilla ring there starts). */
    static double splitMiddle() {
        return (START.get("great_sea") + VANILLA[1][0]) / 2.0;
    }

    /** Far Lands stand before each far ring but these (the Decay is Far Lands itself, falling apart). */
    static boolean hasGapBefore(String zone) {
        return !zone.equals("decay") && !zone.equals("furtherlands") && !zone.equals("voidlands");
    }

    /** Up to the middle of the vanilla ring before the Far Lands the rings are circles; from there on squares, like the
     * original Far Lands (whose walls are straight lines at x and z = 12,550,821). */
    static final int SQUARE_FROM = 85000;

    /** How far x z is in the rings' terms: the distance from 0,0 inside, the bigger of |x| and |z| outside. */
    static double distance(double x, double z) {
        double d = Math.hypot(x, z);
        return d < SQUARE_FROM ? d : Math.max(SQUARE_FROM, Math.max(Math.abs(x), Math.abs(z)));
    }

    /** The zone at x z, or "vanilla". */
    static String at(double x, double z) {
        double d = distance(x, z);
        for (int[] v : VANILLA) {
            if (d >= v[0] && d < v[1]) {
                return "vanilla";
            }
        }
        String zone = "vanilla";
        for (Map.Entry<String, Integer> e : START.entrySet()) {
            if (d >= e.getValue()) {
                zone = e.getKey();
            }
        }
        int k = FAR.indexOf(zone);
        if (k >= 0 && k + 1 < FAR.size() && hasGapBefore(FAR.get(k + 1)) && d >= START.get(zone) + RING) {
            return "classic"; // the Far Lands between this far ring and the next
        }
        if (zone.equals("mist") || zone.equals("great_sea")) {
            return z < 0 ? "mist" : "great_sea";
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
