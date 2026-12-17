#!/usr/bin/env python3
"""Generates the Realmshift datapack (src/main/resources/datapack/26.3) from the vanilla 26.3 data.

Usage: python3 tools/gen_datapack.py <vanilla-data-dir>
  <vanilla-data-dir> is a checkout of misode/mcmeta at the tag 26.3-data-json (the folder that holds data/ and
  version.json). The exact vanilla biome parameter lists come from tools/vanilla-reports/26.3 (the data
  generator's reports, see .github/workflows/vanilla-reports.yml).

The pack changes the normal worlds instead of adding new ones:

The overworld stays vanilla up to 30,000 blocks from 0,0. Then the Amplified, vanilla again, the Mist (north half) and
the Great Sea (south half), vanilla again, the Far Lands, the strange lands (Flowery Plains, Red Plains, ...) and
finally the Void from 200,000 on (the Decay alone is 10,000 blocks wide); between the far rings up to the Fabric stand 2,000 blocks of Far Lands. Neighbouring rings blend into each other over 50 blocks.

The Nether gets the Underworld below its bedrock floor: the world goes down to y -368 and under the nether's floor
(y 0-4) lies the Underworld, a hilly floor 325 blocks down - at most 10 blocks of ground over the void.

Every ring that is not vanilla terrain gets its own copy of the vanilla terrain functions under its own names.
Minecraft seeds each noise from its name, so a ring built on the overworld's terrain still gets terrain of its own.
"""
import copy
import glob
import heapq
import json
import os
import shutil
import sys

NS = 'realmshift'
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT_ROOT = os.path.join(ROOT, 'src', 'main', 'resources', 'datapack')
REPORTS = os.path.join(ROOT, 'tools', 'vanilla-reports')

VANILLA = None     # data/minecraft of the vanilla data
V = None           # '26.3'
PACK = None        # (major, minor) data pack format
files = {}         # path in the pack -> JSON


def vload(*parts):
    with open(os.path.join(VANILLA, *parts)) as f:
        return json.load(f)


def vexists(*parts):
    return os.path.isfile(os.path.join(VANILLA, *parts))


def put(path, data):
    files[path] = data


# ---------------------------------------------------------------- density functions

def op2(kind, a, b):
    return {'type': f'minecraft:{kind}', 'left': a, 'right': b}


def mx(*fs):
    out = fs[0]
    for f in fs[1:]:
        out = op2('max', out, f)
    return out


def mn(*fs):
    out = fs[0]
    for f in fs[1:]:
        out = op2('min', out, f)
    return out


def add(a, b):
    return op2('add', a, b)


def mul(a, b):
    return op2('mul', a, b)


def sub(a, b):
    return op2('sub', a, b)


def absf(x):
    return {'type': 'minecraft:abs', 'input': x}


def clamp(x, lo, hi):
    return {'type': 'minecraft:clamp', 'input': x, 'min': lo, 'max': hi}


def interp(f, xz=4, y=8):
    return {'type': 'minecraft:interpolated', 'cell_size_xz': xz, 'cell_size_y': y, 'input': f}


def gradient(y0, v0, y1, v1):
    return {'type': 'minecraft:gradient', 'axis': 'y', 'from_coordinate': y0, 'from_value': v0,
            'to_coordinate': y1, 'to_value': v1}


def noise(ident, xz, y):
    return {'type': 'minecraft:noise', 'noise': ident, 'xz_scale': xz, 'y_scale': y}


def range_choice(inp, lo, hi, inside, outside):
    return {'type': 'minecraft:range_choice', 'input': inp, 'min_inclusive': lo, 'max_exclusive': hi,
            'when_in_range': inside, 'when_out_of_range': outside}


BEARDIFIER = {'type': 'minecraft:beardifier'}


def noise_def(base_octave, amplitudes, base_amplitude=1.0):
    return {'amplitude_modifiers': amplitudes, 'base_amplitude': base_amplitude,
            'base_octave': base_octave, 'octave_count': len(amplitudes)}


# ---------------------------------------------------------------- material (surface) rules

def block(state):
    return {'type': 'minecraft:block', 'result_state': state}


def cond(condition, rule):
    return {'type': 'minecraft:condition', 'if_true': condition, 'then_run': rule}


def seq(*rules):
    return {'type': 'minecraft:sequence', 'sequence': list(rules)}


def y_above(y):
    return {'type': 'minecraft:y_above', 'add_stone_depth': False, 'anchor': {'absolute': y},
            'surface_depth_multiplier': 0}


def negate(c):
    return {'type': 'minecraft:not', 'invert': c}


def on_biome(biomes, rule):
    ids = [b if ':' in b else f'{NS}:{b}' for b in ([biomes] if isinstance(biomes, str) else biomes)]
    return cond({'type': 'minecraft:biome', 'biome_is': ids if len(ids) > 1 else ids[0]}, rule)


ON_FLOOR = 'minecraft:on_floor'
UNDER_FLOOR = 'minecraft:under_floor'
ON_CEILING = 'minecraft:on_ceiling'


def surface_noise(lo, hi):
    return {'type': 'minecraft:noise_threshold', 'noise': 'minecraft:surface', 'min_threshold': lo,
            'max_threshold': hi}


# ---------------------------------------------------------------- copying vanilla terrain

def df_path(ident):
    """'minecraft:overworld/depth' -> the vanilla file of that density function, or None."""
    if not isinstance(ident, str) or not ident.startswith('minecraft:'):
        return None
    p = ident[len('minecraft:'):]
    return p if vexists('worldgen', 'density_function', p + '.json') else None


def strip_interpolation(o):
    """Drops the terrain interpolation (4x8 cells) inside a function. The rings' terrain is interpolated once, as a
    whole, so a ring's functions are only computed where that ring is (an interpolated function nested anywhere is
    computed for every chunk of the world)."""
    if isinstance(o, dict):
        if o.get('type') == 'minecraft:interpolated' and o.get('cell_size_y') == 8:
            return strip_interpolation(o['input'])
        return {k: strip_interpolation(v) for k, v in o.items()}
    if isinstance(o, list):
        return [strip_interpolation(v) for v in o]
    return o


def rewire(settings_name, copy_name):
    """A copy of a vanilla noise settings file whose density functions and noises are all the copy's own.

    Returns the settings JSON. Every density function it reaches is copied to realmshift:<copy>/<path> (with the
    terrain interpolation stripped), every noise to realmshift:<copy>/<name>."""
    seen = set()

    def rename_df(ident):
        return f'{NS}:{copy_name}/{df_path(ident)}'

    def walk(o):
        if isinstance(o, dict):
            out = {}
            for k, v in o.items():
                if k == 'noise' and isinstance(v, str) and v.startswith('minecraft:'):
                    out[k] = copy_noise(v)
                else:
                    out[k] = walk(v)
            return out
        if isinstance(o, list):
            return [walk(v) for v in o]
        if df_path(o):
            copy_df(o)
            return rename_df(o)
        return o

    def copy_noise(ident):
        name = ident[len('minecraft:'):]
        put(f'data/{NS}/worldgen/noise/{copy_name}/{name}.json', vload('worldgen', 'noise', name + '.json'))
        return f'{NS}:{copy_name}/{name}'

    def copy_df(ident):
        p = df_path(ident)
        if p in seen:
            return
        seen.add(p)
        put(df_file(copy_name, p), strip_interpolation(walk(vload('worldgen', 'density_function', p + '.json'))))

    settings = vload('worldgen', 'noise_settings', settings_name + '.json')
    rule = settings.pop('material_rule')
    out = walk(settings)
    out['material_rule'] = rule
    return out


def df(copy_name, path):
    return f'{NS}:{copy_name}/{path}'


def df_file(copy_name, path):
    return f'data/{NS}/worldgen/density_function/{copy_name}/{path}.json'


def reshape(copy_name, function, scale, shift):
    """function := function * scale + shift, for one of the copy's terrain functions (continents: more or less sea;
    the biomes and the height of the land both read the one function, so they stay in step)."""
    f = df_file(copy_name, function)
    original = files[f]
    assert original['type'] == 'minecraft:cache', original
    files[f] = {'type': 'minecraft:cache', 'input': add(mul(original['input'], scale), shift)}


def without_beardifier(f):
    assert f['type'] == 'minecraft:add' and f['right'] == BEARDIFIER, f
    return f['left']


# ---------------------------------------------------------------- terrain building blocks

def y_value():
    """The block's own y."""
    return gradient(-1024, -1024.0, 1024, 1024.0)


def band(y0, y1, edge=20):
    """0.5 between y0 and y1, fading to -1 over `edge` blocks outside: keeps a shape between two heights."""
    return mn(gradient(y0 - edge, -1.0, y0, 0.5), gradient(y1, 0.5, y1 + edge, -1.0))


def new_noise(group, name, octave, amplitudes=(1.0, 0.5, 0.25)):
    put(f'data/{NS}/worldgen/noise/{group}/{name}.json', noise_def(octave, list(amplitudes)))
    return f'{NS}:{group}/{name}'


def heightmap(group, name, base, amp, octave=-7):
    """Rolling land: solid below base + amp * noise (in blocks). 0.02 density per block."""
    n = new_noise(group, name, octave)
    k = 0.02
    return add(gradient(-64, (base + 64) * k, 320, (base - 320) * k), mul(noise(n, 1.0, 0.0), amp * k))


def clamp01(x):
    return clamp(x, 0.0, 1.0)


# ---------------------------------------------------------------- the rings

# The rings from the centre outwards. 'vanilla' is the normal world; each other ring starts where the one before it
# ends. The Void goes on forever.
FAR = ['flowery_plains', 'red_plains', 'wavy_lands', 'midnight_forest', 'rainbow_forest', 'ravager_desert',
       'spikes', 'floating', 'sand', 'chunks', 'fabric', 'decay', 'furtherlands', 'voidlands']
# From the spawn outwards: vanilla up to 30,000, the Amplified (10,000), vanilla again (20,000), the Mist in the
# north half and the Great Sea in the south half (10,000), vanilla again (30,000), the Far Lands (10,000), then the
# far rings, 5,000 each with 2,000 blocks of Far Lands ('gap') between each two, and the Void.
# (the Decay is Far Lands itself, breaking apart: no Far Lands before it, and none after it)
FAR_GAP = 2000
NO_GAP_BEFORE = ('decay', 'furtherlands', 'voidlands')
ZONES = ['vanilla', 'amplified', 'vanilla_2', 'split', 'vanilla_3', 'classic', FAR[0]]
for _z in FAR[1:]:
    ZONES += ([] if _z in NO_GAP_BEFORE else ['gap']) + [_z]
VANILLA_ZONES = ('vanilla', 'vanilla_2', 'vanilla_3')
CORRUPTION_START = 30000
RING_WIDTH = 5000
DECAY_WIDTH = 10000  # the Decay takes its time
RINGS = [30000, 40000, 60000, 70000, 100000, 110000]
_at = 110000
for _prev, _z in zip(ZONES[6:], ZONES[7:]):
    _at += FAR_GAP if _prev == 'gap' else DECAY_WIDTH if _prev == 'decay' else RING_WIDTH
    RINGS.append(_at)
TRANSITION = 50.0
FAR_LANDS_START = RINGS[ZONES.index('classic') - 1]
FAR_LANDS_STRETCH = 0.0  # the Far Lands never change on the way out (like the original): every hole runs through
FAR_LANDS_END = RINGS[ZONES.index('classic')]
SHARP_BORDERS = {b: 2.0 for b in RINGS if b >= FAR_LANDS_START}  # from the Far Lands on: sheer cuts, 90 degrees
# the borders are not perfect circles: a slow noise moves them in and out by up to ~this many blocks (corrupted)
BORDER_WARP = 40.0
# from here on (the middle of the vanilla ring before the Far Lands) the rings are squares; the borders' wobble fades
# out over WARP_FADE before it, so the Mist's and the Great Sea's outer border still wobbles in full
SQUARE_FROM = 85000
WARP_FADE = (SQUARE_FROM - 1500.0, SQUARE_FROM - 500.0)
assert len(RINGS) == len(ZONES) - 1

# How the biome source tells the rings apart: every ring with biomes of its own has a temperature outside the
# vanilla range (vanilla's is clamped to -1..1 everywhere else). Its biomes sit at exactly that temperature and
# at 0 on every other climate axis, which the router gives in that ring, so nothing else can be closer there -
# and in the vanilla terrain they are always further away than a vanilla biome.
MIST_TEMPERATURE = 2.0
# (well above anything vanilla's temperature noise reaches, so no ring's biome turns up in the vanilla rings)
FAR_TEMPERATURE = {z: round(1.62 + 0.02 * k, 4) for k, z in enumerate(FAR)}
FAR_TEMPERATURE['classic'] = 1.6  # the Far Lands have one biome of their own too
FAR_TEMPERATURE['gap'] = 1.6
# far rings that use a vanilla biome instead of one of ours
FAR_BIOME = {}


# The Great Sea: about 4 times deeper than a vanilla sea (the floor around y -25) with only small sandy islands.
# Its biomes are the deep oceans: the router gives a deep ocean's continentalness and no warm temperatures.
SEA_LEVEL = 63
GREAT_SEA_FLOOR = -25.0
GREAT_SEA_ROUTER = {'continents': -0.8, 'depth': 0.0}
GREAT_SEA_BIOMES = ['minecraft:deep_frozen_ocean', 'minecraft:deep_cold_ocean', 'minecraft:deep_ocean',
                    'minecraft:deep_lukewarm_ocean']


def great_sea_terrain():
    g = 'great_sea'
    floor = add(GREAT_SEA_FLOOR, mul(noise(new_noise(g, 'sea_floor', -6, (1.0, 0.5)), 1.0, 0.0), 12.0))
    # small round islands, only along the middle of the ring and far apart (about one in 2,000 blocks): the highest
    # tops of a slow, smooth noise rise as gentle domes from the floor to a few blocks above the water - sand, a bit
    # of grass, now and then a tree (the plugin)
    middle = (RINGS[2] + RINGS[3]) / 2
    along = clamp01(mul(sub(250.0, absf(sub(distance(), middle))), 1.0 / 100))
    peaks = mul(mx(0.0, sub(noise(new_noise(g, 'islands', -8, (1.0,)), 1.0, 0.0), 0.72)), along)
    island = mn(SEA_LEVEL + 3.0, add(GREAT_SEA_FLOOR, mul(peaks, 2600.0)))
    put(df_file(g, 'height'), {'type': 'minecraft:cache', 'input': column(mx(floor, island))})
    return mul(sub(df(g, 'height'), y_value()), 0.02)


def distance():
    """The distance from 0,0 in blocks (the zones are rings around the centre), moved in and out a little by a slow
    noise so the borders between the rings wobble - out to the Mist and the Great Sea: from SQUARE_FROM on the rings
    are squares with straight sides (the bigger of |x| and |z|), like the original Far Lands. Every part of it is the same at
    every height; the slice at y 0 says so, so it is computed once per column and cached (it is read for every
    block of the terrain and the biomes)."""
    path = f'data/{NS}/worldgen/density_function/zones/distance.json'
    if path not in files:
        warp = new_noise('zones', 'border_warp', -7, (1.0, 0.5))
        exact = {'type': 'minecraft:slice', 'axis': 'y', 'coordinate': 0,
                 'input': {'type': 'minecraft:distance_to_point', 'metric': 'euclidean', 'point': [0, 0, 0]}}
        fade = clamp01(mul(sub(WARP_FADE[1], exact), 1.0 / (WARP_FADE[1] - WARP_FADE[0])))
        wobbly = add(exact, mul(mul(noise(warp, 1.0, 0.0), fade), BORDER_WARP * 2))
        # from the middle of the vanilla ring before the Far Lands on: squares (the bigger of |x| and |z|), so the
        # Far Lands and every ring after them have straight walls along x and z, like the original
        square = mx(SQUARE_FROM, mx(absf(coordinate('x')), absf(coordinate('z'))))
        put(path, {'type': 'minecraft:cache', 'input': column(range_choice(exact, 0.0, SQUARE_FROM, wobbly, square))})
    return f'{NS}:zones/distance'


def column(f):
    """f taken at y 0: for a function the same at every height (noises with y_scale 0, x and z) this changes no value,
    and it lets the cache keep one value per column instead of one per block."""
    return {'type': 'minecraft:slice', 'axis': 'y', 'coordinate': 0, 'input': f}


def zone_select(rings, functions):
    """One function per ring, switching sharply at the borders (used for the biomes)."""
    assert len(functions) == len(rings) + 1
    return {'type': 'minecraft:interval_select', 'input': distance(), 'thresholds': list(rings),
            'functions': functions}


def zone_blend(rings, functions):
    """The terrain of each ring, blending smoothly into the next one across a 50 block strip at each border (the Far
    Lands rise as a sheer wall instead)."""
    assert len(functions) == len(rings) + 1
    thresholds, parts = [], [functions[0]]
    for k, border in enumerate(rings):
        half = SHARP_BORDERS.get(border, TRANSITION) / 2
        start = border - half
        t = clamp01(mul(sub(distance(), start), 1.0 / (2 * half)))
        rest = clamp01(mul(sub(start + 2 * half, distance()), 1.0 / (2 * half)))  # 1 - t
        thresholds += [start, border + half]
        parts += [add(mul(functions[k], rest), mul(functions[k + 1], t)), functions[k + 1]]
    return {'type': 'minecraft:interval_select', 'input': distance(), 'thresholds': thresholds,
            'functions': parts}


# How far past the end of its blend with the next ring a ring's interpolated terrain is still computed. The
# interpolation reads a block's value from the corners of its cell (4 blocks wide), and the borders wobble by a slow
# noise: across a cell the distance changes by far less than this, so every corner of every cell where a ring's
# terrain is used still gets its true value.
CELL_MARGIN = 256.0


def zone_spans(zones):
    """[(from, to), ...]: the distances where those rings are, merged where they touch (to None: on forever)."""
    starts, spans = [0] + RINGS, []
    for k, z in enumerate(ZONES):
        if z in zones:
            end = RINGS[k] if k < len(RINGS) else None
            if spans and spans[-1][1] == starts[k]:
                spans[-1] = (spans[-1][0], end)
            else:
                spans.append((starts[k], end))
    return spans


def only_in(spans, f):
    """f within the spans (plus the blend with the next ring and CELL_MARGIN), 0 elsewhere: a function that is only
    used there is then not computed anywhere else."""
    pad = TRANSITION / 2 + CELL_MARGIN
    thresholds, inside = [], []
    for a, b in spans:
        if a > 0:
            thresholds.append(a - pad)
            inside.append(0.0)
        inside.append(1.0)
        if b is not None:
            thresholds.append(b + pad)
    if len(inside) == len(thresholds):
        inside.append(0.0)
    assert thresholds == sorted(thresholds) and len(set(thresholds)) == len(thresholds), thresholds
    there = {'type': 'minecraft:interval_select', 'input': distance(), 'thresholds': thresholds, 'functions': inside}
    return range_choice(there, 0.5, 1.5, f, 0.0)


def gate_interpolated(f, gate, copy_name):
    """f with the input of every interpolation in it (also in the vanilla functions it uses) put through gate.

    The interpolation is computed at the corners of every cell of every chunk, wherever its value is used; the
    gate makes it a constant where it isn't. The vanilla functions with an interpolation inside get a gated copy
    named realmshift:<copy_name>/<path> (the same noises, so the same values)."""
    def has_interpolation(o):
        if isinstance(o, dict):
            return o.get('type') == 'minecraft:interpolated' or any(
                has_interpolation(v) for k, v in o.items() if k != 'noise')
        if isinstance(o, list):
            return any(has_interpolation(v) for v in o)
        p = df_path(o)
        return bool(p) and has_interpolation(vload('worldgen', 'density_function', p + '.json'))

    def walk(o):
        if isinstance(o, dict):
            if o.get('type') == 'minecraft:interpolated':
                return dict(o, input=gate(walk(o['input'])))
            return {k: (v if k == 'noise' else walk(v)) for k, v in o.items()}
        if isinstance(o, list):
            return [walk(v) for v in o]
        p = df_path(o)
        if p and has_interpolation(o):
            if df_file(copy_name, p) not in files:
                put(df_file(copy_name, p), walk(vload('worldgen', 'density_function', p + '.json')))
            return df(copy_name, p)
        return o
    return walk(f)


def walls(g):
    """Long thin walls and towers from the ground to y 300, with horizontal gaps: the classic Far Lands."""
    walls_a = new_noise(g, 'walls', -8, (1.0, 0.6, 0.3))
    walls_b = new_noise(g, 'walls_b', -7, (1.0, 0.5))
    region = new_noise(g, 'region', -10, (1.0, 0.5))
    gaps_n = new_noise(g, 'gaps', -5)
    pillars = new_noise(g, 'pillars', -4, (1.0, 0.4))
    ridge = mx(sub(0.05, absf(noise(walls_a, 1.0, 0.0))), sub(0.04, absf(noise(walls_b, 1.0, 0.0))))
    gated = range_choice(noise(region, 1.0, 0.0), -0.15, 1000000.0, ridge, -1.0)
    shape = mx(gated, sub(noise(pillars, 1.0, 0.0), 0.56))
    gaps = mul(0.9, mx(0.0, sub(noise(gaps_n, 0.35, 4.0), 0.18)))
    put(df_file(g, 'walls'), mn(sub(shape, gaps), gradient(270, 0.5, 310, -1.0)))
    return df(g, 'walls')


def coordinate(axis):
    """The block's own x or z."""
    return {'type': 'minecraft:gradient', 'axis': axis, 'from_coordinate': -1000000, 'from_value': -1000000.0,
            'to_coordinate': 1000000, 'to_value': 1000000.0}


WALLS = {}  # the Far Lands walls made so far: id -> (bias, top)


def far_lands_wall(g, name='far_lands', bias=0.04, top=318):
    """The real Far Lands: a wall of stone from the bottom to the top of the world, full of holes and ledges, that runs on and on
    outwards. Like in old Minecraft, its pattern only changes across the way out and up, never along it: where x is
    the bigger coordinate it is stretched along x, elsewhere along z (where they meet, the corners).

    One function per wall (realmshift:<g>/<name>_wall), cached, however many rings use it. The world generator
    computes it in every chunk of the overworld, not only where it is used, and a noise moved by a shift is computed
    point by point - the performance test found these walls to be most of the time a Realmshift chunk takes. So:
    one noise per wall, whose shift picks the coordinate it runs across, instead of two noises (one stretched along
    x, one along z) and a choice between them; at every point the noise is read at the same place as before, so the
    walls are block for block the same."""
    ident = df(g, f'{name}_wall')
    if ident in WALLS:
        assert WALLS[ident] == (bias, top), f'{name}: one wall, one shape'
        return ident
    WALLS[ident] = (bias, top)
    n = new_noise(g, name, -4, (1.0, 0.8, 0.6, 0.4))
    x, z = coordinate('x'), coordinate('z')
    x_bigger = sub(absf(x), absf(z))   # >= 0: x is the bigger coordinate, the wall runs along x

    def pick(when_x_bigger, otherwise):
        return range_choice(x_bigger, 0.0, 1000000.0, when_x_bigger, otherwise)
    # sized after a re-run of Beta 1.7.3's terrain generator at the edge (a little more stone: ~60:40); holes
    # some 6-12 blocks wide and 1.5-2 times as tall, rough, with the straight edges the 4x8 cells give them
    pattern = {'type': 'minecraft:noise', 'noise': n, 'xz_scale': 0.0, 'y_scale': 1.0,
               'shift_x': mul(pick(z, x), 3.4),                    # across the way out
               'shift_z': mul(pick(x, z), FAR_LANDS_STRETCH)}      # along it
    put(df_file(g, f'{name}_wall'), {'type': 'minecraft:cache',
                                      'input': mn(add(pattern, bias), gradient(top - 6, 1.0, top, -1.0))})  # flat top
    return ident


def far_terrain(g):
    """The terrain of the classic Far Lands and the rings behind them, as named functions (ring -> id)."""
    t = {}

    def named(name, f):
        if isinstance(f, str):  # already a function of its own (a Far Lands wall, shared by several rings)
            t[name] = f
            return
        put(df_file(g, 'zone/' + name), f)
        t[name] = df(g, 'zone/' + name)

    # the Far Lands: the wall rises sheer right at the border, from the bottom of the world to the top
    named('classic', far_lands_wall(g))
    named('gap', far_lands_wall(g))  # the Far Lands between the far rings
    named('flowery_plains', heightmap(g, 'flowery_ground', 72, 5))
    named('red_plains', heightmap(g, 'red_ground', 70, 8))
    # the Wavy Lands: ribbons of grass and dirt stacked from the top of the world down to the void, no ground
    ribbons = []
    for k in range(10):
        n = new_noise(g, f'wave_{k}', -5, (1.0, 0.3))
        height = add(mul(noise(n, 1.0, 0.0), 24.0), -40.0 + 34 * k)
        ribbons.append(mul(sub(3.0, absf(sub(y_value(), height))), 0.05))
    named('wavy_lands', mx(*ribbons))
    named('midnight_forest', heightmap(g, 'midnight_ground', 76, 14, -6))
    named('rainbow_forest', heightmap(g, 'rainbow_ground', 74, 12, -6))
    named('ravager_desert', heightmap(g, 'ravager_dunes', 66, 7, -6))
    # the Spikes: many thin stone spikes up to the top of the world
    spike_n = new_noise(g, 'spikes', -3, (1.0, 0.4))
    named('spikes', mx(heightmap(g, 'spikes_ground', 66, 4),
                       mn(sub(noise(spike_n, 1.0, 0.0), gradient(66, 0.05, 318, 0.75)), gradient(300, 1.0, 318, -1.0))))
    # the floating islands: from the top of the world down to the void, no ground
    isl_n = new_noise(g, 'islands', -6)
    named('floating', mn(sub(noise(isl_n, 1.0, 2.5), 0.32), band(-50, 300, 10)))
    # the Sand Far Lands: Far Lands of sand and sandstone
    named('sand', far_lands_wall(g, 'sand_far_lands', 0.04, 260))
    # the Chunks: land down to the bottom of the world; the plugin takes whole chunks out (Drain.java)
    named('chunks', heightmap(g, 'chunk_ground', 70, 10, -6))
    fa = new_noise(g, 'fiber_a', -5, (1.0,))
    fb = new_noise(g, 'fiber_b', -5, (1.0,))
    fibers = mn(sub(0.14, add(absf(noise(fa, 1.0, 1.0)), absf(noise(fb, 1.0, 1.0)))), band(45, 240, 15))
    named('fabric', mx(heightmap(g, 'fabric_floor', 40, 2), fibers))
    # the Decay: the Far Lands' wall (unchanging along the way out, so it repeats chunk by chunk), which the plugin
    # takes apart block by block into the void (Drain.java)
    named('decay', far_lands_wall(g))
    # the Furtherlands, like the Unstable SMP's: a broken landscape - separate columns of land rising from a much
    # lower floor (about y 5) to between y 80 and 300, and steep islands floating between them
    k = 0.02
    further_floor = heightmap(g, 'further_floor', 5, 10, -6)
    cn = new_noise(g, 'further_columns', -4, (1.0, 0.3))
    tn = new_noise(g, 'further_tops', -6, (1.0,))
    columns = mn(mul(sub(noise(cn, 1.0, 0.0), 0.3), 3.0),
                 add(gradient(-64, (190 + 64) * k, 320, (190 - 320) * k), mul(noise(tn, 1.0, 0.0), 110 * k)))
    isl = new_noise(g, 'further_islands', -5, (1.0, 0.5))
    islands = mn(sub(noise(isl, 1.0, 1.6), 0.55), band(160, 250, 20))
    named('furtherlands', mx(further_floor, columns, islands))
    # the Void: empty; now and then a small floating island with a tree (Drain.java)
    named('voidlands', -1.0)
    return t


# ---------------------------------------------------------------- biomes

def fog_attributes(start, end):
    """A thick fog of the biome's own (the server sends it with the world; nothing to switch off like an effect)."""
    return {'minecraft:visual/fog_start_distance': start, 'minecraft:visual/fog_end_distance': end,
            'minecraft:visual/sky_fog_end_distance': end}


def particles_attr(particle, probability):
    return {'argument': [{'particle': {'type': particle}, 'probability': probability}], 'modifier': 'append'}


def add_monsters(biome, monsters):
    """monsters: (entity, min, max, weight)."""
    a = biome['attributes']
    spawns = a.setdefault('minecraft:gameplay/natural_mob_spawns',
                          {'argument': {'spawn_costs': {}, 'spawns_by_category': {}}, 'modifier': 'overlay'})
    lst = spawns['argument']['spawns_by_category'].setdefault('monster', [])
    for e, lo, hi, w in monsters:
        count = lo if lo == hi else {'type': 'minecraft:uniform', 'min_inclusive': lo, 'max_inclusive': hi}
        lst.append({'type': e, 'count': count, 'weight': w})


def biome_copy(vanilla, sky=None, fog=None, effects=None, particles=None, music=None, extra_vegetation=(),
               no_features=False, extra_monsters=(), attributes=None):
    """A biome of ours made from a vanilla one: its features and mobs, with other colours and moods."""
    b = copy.deepcopy(vload('worldgen', 'biome', vanilla + '.json'))
    a = b['attributes']
    if sky:
        a['minecraft:visual/sky_color'] = sky
    if fog:
        a['minecraft:visual/fog_color'] = fog
    if particles:
        a['minecraft:visual/ambient_particles'] = particles_attr(particles[0], particles[1])
    if music is not None:
        a['minecraft:audio/background_music'] = music
    if attributes:
        a.update(attributes)
    if effects:
        b['effects'].update(effects)
    if no_features:
        b['features'] = [[] for _ in b['features']]
        b['carvers'] = []
    for f in extra_vegetation:
        b['features'][9].append(f)
    if extra_monsters:
        add_monsters(b, extra_monsters)
    return b


def far_copy(vanilla, **kw):
    """A far ring's biome: a vanilla one without lakes, springs and caves (the far rings have no water or lava)."""
    b = biome_copy(vanilla, **kw)
    for step in (1, 8):  # lakes, fluid springs
        b['features'][step] = []
    b['carvers'] = []
    return b


def big_tree(name, log, leaves, counts=((0, 3), (1, 2)), base_height=None):
    """A big tree (the fancy oak's shape) of other blocks, placed now and then (counts: (trees per chunk, weight))."""
    tree = vload('worldgen', 'feature', 'fancy_oak.json')
    tree['trunk_provider'] = {'id': log, 'properties': {'axis': 'y'}}
    if base_height is not None:
        tree['trunk_placer']['base_height'] = base_height
    tree['foliage_provider'] = {'id': leaves} if leaves.endswith('_block') else \
        {'id': leaves, 'properties': {'distance': '7', 'persistent': 'false', 'waterlogged': 'false'}}
    put(f'data/{NS}/worldgen/feature/far/{name}.json', tree)
    put(f'data/{NS}/worldgen/placed_feature/far/{name}.json', {'feature': f'{NS}:far/{name}', 'placement': [
        {'type': 'minecraft:count', 'count': {'type': 'minecraft:weighted_list', 'distribution': [
            {'data': n, 'weight': w} for n, w in counts]}},
        {'type': 'minecraft:in_square'},
        {'type': 'minecraft:heightmap', 'heightmap': 'OCEAN_FLOOR'},
        {'type': 'minecraft:biome'}]})
    return f'{NS}:far/{name}'


def far_biomes():
    """Our biomes for the Far Lands and the rings behind them."""
    silent = {}
    # the Far Lands: grass, flowers and a few trees on top; no ores, springs, lakes or caves
    far_lands = biome_copy('plains')
    far_lands['features'] = [[] for _ in far_lands['features']]  # no plants or trees (and no structures: ours)
    far_lands['carvers'] = []
    put(f'data/{NS}/worldgen/biome/far_lands.json', far_lands)
    put(f'data/{NS}/worldgen/biome/flowery_plains.json', far_copy(
        'sunflower_plains', sky='#8fd0ff', effects={'grass_color': '#7ad45a', 'foliage_color': '#6bc24a'},
        extra_vegetation=['minecraft:flower_flower_forest', 'minecraft:flower_meadow', 'minecraft:forest_flowers']))
    put(f'data/{NS}/worldgen/biome/red_plains.json', far_copy(
        'plains', sky='#c9645a', fog='#b0473f', particles=('minecraft:crimson_spore', 0.02),
        # bright red grass under a forest of tall white trees (birch trunks, leaves tinted pale grey)
        effects={'grass_color': '#e01c24', 'foliage_color': '#dcdcdc', 'water_color': '#a8322b'},
        extra_vegetation=[big_tree('red_tree', 'minecraft:birch_log', 'minecraft:oak_leaves',
                                   counts=((1, 1), (2, 2), (3, 2)), base_height=9)]))
    put(f'data/{NS}/worldgen/biome/wavy_lands.json', far_copy(
        'plains', sky='#86c5ff', effects={'grass_color': '#5fd36a', 'foliage_color': '#4fc05a'}))
    put(f'data/{NS}/worldgen/biome/midnight_forest.json', far_copy(
        'dark_forest', sky='#000000', fog='#000000', music=silent, attributes=fog_attributes(-4.0, 12.0)))
    put(f'data/{NS}/worldgen/biome/rainbow_forest.json', far_copy(
        'flower_forest', sky='#a6e8ff', effects={'grass_color': '#5cff7a', 'foliage_color': '#ff5ad1'}))
    ravager = far_copy('desert', sky='#e8c07a', fog='#d9b06a',
                       extra_vegetation=[big_tree('desert_tree', 'minecraft:acacia_log', 'minecraft:acacia_leaves')])
    # mostly ravagers
    ravager['attributes']['minecraft:gameplay/natural_mob_spawns']['argument']['spawns_by_category']['monster'] = []
    add_monsters(ravager, [('minecraft:ravager', 1, 2, 80), ('minecraft:pillager', 1, 3, 15), ('minecraft:husk', 1, 2, 10)])
    put(f'data/{NS}/worldgen/biome/ravager_desert.json', ravager)
    # the Spikes: snowing, snow on top of the stone; nothing else
    spikes = far_copy('snowy_plains')
    spikes['features'] = [step if i == 10 else [] for i, step in enumerate(spikes['features'])]
    put(f'data/{NS}/worldgen/biome/spikes.json', spikes)
    put(f'data/{NS}/worldgen/biome/floating.json', far_copy('cherry_grove'))
    put(f'data/{NS}/worldgen/biome/sand.json', far_copy('desert', sky='#f3dca0'))
    put(f'data/{NS}/worldgen/biome/chunks.json', far_copy('meadow'))
    put(f'data/{NS}/worldgen/biome/fabric.json', biome_copy(
        'plains', sky='#000000', fog='#000000', music=silent, no_features=True,
        particles=('minecraft:ash', 0.03), attributes=fog_attributes(-4.0, 12.0)))
    # the Decay: looks like the Far Lands it falls apart from, and like them has no ores or anything else (its grass,
    # flowers, dungeons and tree are the plugin's)
    put(f'data/{NS}/worldgen/biome/decay.json', biome_copy('plains', no_features=True))
    put(f'data/{NS}/worldgen/biome/furtherlands.json', biome_copy('plains', no_features=True))
    put(f'data/{NS}/worldgen/biome/voidlands.json', biome_copy('plains', no_features=True))  # (its islands: the plugin's)


# The Mist's biomes: the snowy vanilla ones under a thick fog. (vanilla biome, humidity, continentalness, erosion)
LAND = (-0.19, 2.0)
MIST_BIOMES = [
    ('deep_frozen_ocean', (-2.0, 2.0), (-2.0, -0.455), (-2.0, 2.0)),
    ('frozen_ocean', (-2.0, 2.0), (-0.455, -0.19), (-2.0, 2.0)),
    ('frozen_peaks', (-2.0, 2.0), LAND, (-2.0, -0.6)),
    ('snowy_slopes', (-2.0, 2.0), LAND, (-0.6, -0.35)),
    ('grove', (-2.0, 2.0), LAND, (-0.35, -0.2)),
    ('ice_spikes', (-2.0, -0.35), LAND, (-0.2, 2.0)),
    ('snowy_plains', (-0.35, 0.1), LAND, (-0.2, 2.0)),
    ('snowy_taiga', (0.1, 2.0), LAND, (-0.2, 2.0)),
]
MIST_FOG = '#eef1f4'  # white


def mist_biomes():
    for b, _, _, _ in MIST_BIOMES:
        attrs = dict(fog_attributes(0.0, 44.0), **{'minecraft:visual/cloud_color': '#ccf2f4f6'})
        put(f'data/{NS}/worldgen/biome/mist_{b}.json', biome_copy(b, sky=MIST_FOG, fog=MIST_FOG, attributes=attrs))


def point(v):
    return [v, v]


ANY = (-2.0, 2.0)


def entry(biome, temperature, humidity=0.0, continentalness=0.0, erosion=0.0, weirdness=0.0, depth=0.0):
    def p(v):
        return list(v) if isinstance(v, (tuple, list)) else point(v)
    return {'biome': biome, 'parameters': {
        'temperature': p(temperature), 'humidity': p(humidity), 'continentalness': p(continentalness),
        'erosion': p(erosion), 'weirdness': p(weirdness), 'depth': p(depth), 'offset': 0.0}}


def vanilla_biome_parameters(dimension):
    with open(os.path.join(REPORTS, V, dimension + '.json')) as f:
        return json.load(f)['biomes']


# ---------------------------------------------------------------- the overworld

def overworld():
    """The vanilla overworld, corrupting ring by ring from 30,000 blocks on."""
    vanilla = vload('worldgen', 'noise_settings', 'overworld.json')
    vr = vanilla['noise_router']
    v_final = without_beardifier(vload('worldgen', 'density_function', 'overworld', 'final_density.json'))

    # the copies of the vanilla terrain the rings are built on
    amp = rewire('amplified', 'amplified')
    reshape('amplified', 'overworld/continents', 0.5, 0.45)   # the mountains are the point: no oceans
    reshape('amplified', 'overworld/erosion', 0.6, -0.35)     # low erosion = mountains; flat lowlands become rare
    mist = rewire('overworld', 'mist')
    reshape('mist', 'overworld/continents', 0.7, 0.25)        # mostly land, a few frozen seas
    sea = rewire('overworld', 'great_sea')
    # (the Great Sea keeps only the climate of its copy: its sea floor and islands are its own, below)
    copies = {'amplified': amp, 'mist': mist, 'great_sea': sea}

    def final(c):
        return without_beardifier(files[df_file(c, 'overworld_amplified/final_density' if c == 'amplified'
                                                else 'overworld/final_density')])

    z_axis = coordinate('z')
    big = 1000000.0

    def by_side(north, south):
        """The Mist's value in the north half (z < 0), the Great Sea's in the south half."""
        return range_choice(z_axis, -big, 0.0, north, south)

    side = clamp01(mul(add(z_axis, TRANSITION / 2), 1.0 / TRANSITION))  # 0 north .. 1 south, over 50 blocks
    put(df_file('mist', 'terrain'), final('mist'))
    mist_terrain, sea_terrain = df('mist', 'terrain'), great_sea_terrain()
    # the Mist and the Great Sea blend across the 50 blocks around z 0; north of them side is exactly 0 and the blend
    # exactly the Mist's terrain, south of them side is 1 and the blend the Great Sea's, so there only that one is
    # computed (the Mist's is a whole vanilla terrain, caves and all)
    half = TRANSITION / 2
    terrain = {'amplified': final('amplified'),
               'split': range_choice(z_axis, -big, -half, mist_terrain, range_choice(
                   z_axis, half + 1.0, big, sea_terrain,
                   add(mul(mist_terrain, sub(1.0, side)), mul(sea_terrain, side))))}
    terrain.update(far_terrain('farlands'))

    # The corrupted terrain, interpolated as a whole: where the terrain is vanilla it is a constant and costs nothing.
    # Next to a vanilla ring it already is the corrupted ring's terrain, so the two can blend across the border.
    thresholds, parts = [], [0.0]
    for k, border in enumerate(RINGS):
        a, b = ZONES[k], ZONES[k + 1]
        fa = None if a in VANILLA_ZONES else terrain[a]
        fb = None if b in VANILLA_ZONES else terrain[b]
        if fa is None:
            thresholds.append(border - TRANSITION)
            parts.append(fb)
        elif fb is None:
            thresholds.append(border + TRANSITION)
            parts.append(0.0)
        else:
            half = SHARP_BORDERS.get(border, TRANSITION) / 2
            start = border - half
            t = clamp01(mul(sub(distance(), start), 1.0 / (2 * half)))
            rest = clamp01(mul(sub(start + 2 * half, distance()), 1.0 / (2 * half)))
            thresholds += [start, border + half]
            parts += [add(mul(fa, rest), mul(fb, t)), fb]
    put(f'data/{NS}/worldgen/density_function/zones/corrupted.json',
        interp({'type': 'minecraft:interval_select', 'input': distance(), 'thresholds': thresholds,
                'functions': parts}))
    corrupted = f'{NS}:zones/corrupted'
    # The vanilla terrain, computed only in the vanilla rings (and next to them): its interpolated parts would
    # otherwise be computed in every chunk of the world, the far rings too, and then thrown away.
    put(df_file('zones', 'vanilla'),
        gate_interpolated(v_final, lambda f: only_in(zone_spans(VANILLA_ZONES), f), 'zones/vanilla'))
    kind_borders = [border for k, border in enumerate(RINGS)
                    if (ZONES[k] in VANILLA_ZONES) != (ZONES[k + 1] in VANILLA_ZONES)]
    assert zone_spans(VANILLA_ZONES) == [(0, kind_borders[0])] + list(zip(kind_borders[1::2], kind_borders[2::2])), \
        'the vanilla terrain is used outside the vanilla rings'
    kinds = [df('zones', 'vanilla') if (i % 2 == 0) else corrupted for i in range(len(kind_borders) + 1)]
    final_density = add(zone_blend(kind_borders, kinds), BEARDIFIER)

    def zone_value(z, key):
        """One router function's value in one ring."""
        if z in VANILLA_ZONES or z == 'amplified':
            v = vr[key] if z in VANILLA_ZONES else copies['amplified']['noise_router'][key]
            return clamp(v, -1.0, 1.0) if key == 'temperature' else v
        if z == 'split':
            north = {'temperature': MIST_TEMPERATURE, 'ridges': 0.0, 'depth': 0.0}.get(
                key, copies['mist']['noise_router'][key])
            if key == 'temperature':
                south = clamp(copies['great_sea']['noise_router'][key], -1.0, 0.5)  # no warm oceans (not deep)
            else:
                south = GREAT_SEA_ROUTER.get(key, copies['great_sea']['noise_router'][key])
            return by_side(north, south)
        if z == 'floating':
            # the Floating Islands carry every vanilla land biome: vanilla's climate, but always inland (no oceans
            # or beaches) and at the surface (no cave biomes up in the sky)
            if key == 'temperature':
                return clamp(vr[key], -1.0, 1.0)
            if key == 'continents':
                return mx(vr[key], 0.2)
            return 0.0 if key == 'depth' else vr[key]
        # the Far Lands and the rings behind: their own biome each, picked by temperature alone
        return FAR_TEMPERATURE[z] if key == 'temperature' else 0.0

    def router(key):
        return zone_select(RINGS, [zone_value(z, key) for z in ZONES])

    def surface_of(z, far):
        if z in VANILLA_ZONES:
            return vanilla['aquifers']['surface_level']
        if z == 'amplified':
            return copies['amplified']['aquifers']['surface_level']
        if z == 'split':
            return by_side(copies['mist']['aquifers']['surface_level'], f'{NS}:great_sea/height')
        return far

    s = copy.deepcopy(vanilla)
    r = s['noise_router']
    r['final_density'] = final_density
    for key in ('temperature', 'vegetation', 'continents', 'erosion', 'ridges', 'depth'):
        r[key] = router(key)
    assert vr['chunk_surface_level'] == 'minecraft:overworld/chunk_surface_level'
    # (from the Far Lands on: every ledge and island gets its surface)
    r['chunk_surface_level'] = interp(zone_select(RINGS, [surface_of(z, -64.0) for z in ZONES]), 16, 1)
    # The far rings stay dry: their aquifers are never flooded and lie under a surface far above them, so no sea
    # fills the void below y 63 (the sea level is the same everywhere in a world). Below y -54 the generator puts
    # lava into every open space; the plugin takes it out of the far rings (Drain.java). The Great Sea is flooded
    # everywhere below the sea level, so its deep water has no dry pockets.
    aq = s['aquifers']
    flood = aq['fluid_level_floodedness']
    aq['fluid_level_floodedness'] = zone_select(RINGS, [
        flood if z in VANILLA_ZONES or z == 'amplified' else by_side(flood, 1.0) if z == 'split' else -1.0
        for z in ZONES])
    aq['surface_level'] = zone_select(RINGS, [surface_of(z, 1000.0) for z in ZONES])
    s['material_rule'] = f'{NS}:overworld'
    put('data/minecraft/worldgen/noise_settings/overworld.json', s)

    # blocks: the far rings' own surfaces, then vanilla's
    stripes = []
    lo = -0.9
    for c in ['red', 'orange', 'yellow', 'lime', 'light_blue', 'blue', 'purple']:
        stripes.append(cond(surface_noise(lo, lo + 0.12), block(f'minecraft:{c}_concrete')))
        lo += 0.26
    grassy = seq(cond(ON_FLOOR, block('minecraft:grass_block')), cond(UNDER_FLOOR, block('minecraft:dirt')),
                 block('minecraft:stone'))
    sandy = seq(cond(ON_FLOOR, block('minecraft:sand')), cond(UNDER_FLOOR, block('minecraft:sandstone')))
    put(f'data/{NS}/worldgen/material_rule/overworld.json', seq(
        'minecraft:bedrock_floor',
        on_biome('fabric', block('minecraft:black_concrete')),
        on_biome('wavy_lands', seq(cond(ON_FLOOR, block('minecraft:grass_block')), block('minecraft:dirt'))),
        on_biome('rainbow_forest', cond(ON_FLOOR, seq(*stripes, block('minecraft:grass_block')))),
        on_biome('ravager_desert', sandy),
        on_biome('sand', seq(cond(ON_FLOOR, block('minecraft:sand')), cond(UNDER_FLOOR, block('minecraft:sand')),
                             block('minecraft:sandstone'))),
        on_biome('spikes', seq(cond(ON_FLOOR, block('minecraft:snow_block')), block('minecraft:stone'))),
        on_biome(['mist_frozen_peaks', 'mist_snowy_slopes'], cond(ON_FLOOR, block('minecraft:snow_block'))),
        # the Far Lands: stone, with grass and dirt on every ledge (no deepslate, no ore veins, no sand - sand is the
        # Sand Far Lands')
        on_biome('far_lands', grassy),
        # the Decay: bare stone like the Unstable SMP's, no grass anywhere
        on_biome('decay', block('minecraft:stone')),
        on_biome(['flowery_plains', 'red_plains', 'midnight_forest', 'floating', 'chunks', 'voidlands'],
                 seq(cond(ON_FLOOR, block('minecraft:grass_block')), cond(UNDER_FLOOR, block('minecraft:dirt')))),
        # the Great Sea's islands: sand, with a patch of grass on top (a deep ocean never has land this high
        # otherwise)
        on_biome(GREAT_SEA_BIOMES, cond(y_above(SEA_LEVEL - 6), seq(
            cond(y_above(SEA_LEVEL + 2), cond(ON_FLOOR, cond(surface_noise(0.25, 1.7976931348623157e308),
                                                              block('minecraft:grass_block')))),
            cond(ON_FLOOR, block('minecraft:sand')), cond(UNDER_FLOOR, block('minecraft:sand')),
            block('minecraft:sandstone')))),
        'minecraft:overworld'))

    far_biomes()
    mist_biomes()
    put(f'data/{NS}/tags/worldgen/biome/mist.json', {'values': [f'{NS}:mist_{b}' for b, _, _, _ in MIST_BIOMES]})
    biomes = list(vanilla_biome_parameters('overworld'))
    # Our biomes match whatever the other parameters are (only the temperature the router gives a ring picks
    # them), so no vanilla biome - with its trees and animals - turns up in a ring, at any height.
    for b, h, c, e in MIST_BIOMES:
        biomes.append(entry(f'{NS}:mist_{b}', MIST_TEMPERATURE, humidity=h, continentalness=c, erosion=e,
                            weirdness=ANY, depth=ANY))
    biomes.append(entry(f'{NS}:far_lands', FAR_TEMPERATURE['classic'], *[ANY] * 5))
    for z in FAR:
        biomes.append(entry(FAR_BIOME.get(z, f'{NS}:{z}'), FAR_TEMPERATURE[z], *[ANY] * 5))
    put('data/minecraft/dimension/overworld.json', {
        'type': 'minecraft:overworld',
        'generator': {'type': 'minecraft:noise', 'settings': 'minecraft:overworld',
                      'biome_source': {'type': 'minecraft:multi_noise', 'biomes': biomes}}})


# ---------------------------------------------------------------- the nether and the underworld

UNDERWORLD_TOP = 0     # the nether's bedrock floor starts here; the Underworld is everything below
NETHER_MIN_Y = -368
FLOOR_Y = -325         # the Underworld's floor: 325 blocks of air below the nether's bedrock
FLOOR = float(FLOOR_Y)
GROUND = 10            # at most this many blocks of ground under the floor's surface (and under all that stands on it),
                       # the void below
CUT = GROUND - 1.0     # the ground's bottom, this far below the surface: 9 blocks of ground (10 at the foot of the maze
                       # walls, where the interpolation rounds the ground up by a block)
RIFT_GROUND = 3.5      # ... and at the Rift's outer end this far: its slabs thin out into the void
TRAP_FLOOR = 3         # the trap ravines leave this much of the ground at their bottom
FIRE_LAVA_TOP = -330   # the Fire's lava lakes: lava up to this y (the plugin drains the rest, see Drain.java)
HILLS = 16.0         # how strong the hills of the floor are (the noise mostly stays within +-0.4: about 6 blocks up and down)
# from 0,0 outwards: the plain, a ring of maze, the ring of the Frost and the Fire (in quadrants, with maze between
# them), a ring of maze, the plain breaking apart, the void
MAZE_IN = 11000.0
LANDS_IN = 12000.0
LANDS_OUT = 14000.0
PLAIN_END = 15000.0   # the maze ends here; from here the plain breaks apart ...
VOID_START = 20000.0  # ... until only the void is left
STRIP = 150.0         # the maze between the quadrants: this far either side of the x and z axes
CELL_ROWS = 16.0      # two cells of the interpolation (8 blocks high): the nether's and the Underworld's terrain
                      # are each computed this far past the border between them
MAZE_WALLS = 75.0     # how high the maze walls are, above the floor
UNDERWORLD_FOG = '#2a6b68'  # a teal fog


def nether():
    """The Nether as vanilla, with the Underworld below its bedrock floor.

    The Underworld: from the underside of the nether's bedrock 325 blocks of open air down to a hilly floor of mud,
    deepslate, tuff and soul soil, at most 10 blocks thick with the void below it (no bedrock), cut by ravines - some
    are traps a few blocks deep, some go down into the void. Where the nether's temperature noise is cold lies the Frost
    (snow, boulders, spruces and powder snow that leads into the void), where it is hot the Fire (lava lakes,
    volcanoes, red crystals). Both are reached through a maze. Nothing spawns there and its blocks can't be broken
    (the plugin)."""
    g = 'underworld'
    vanilla = vload('worldgen', 'noise_settings', 'nether.json')
    v_final = without_beardifier(vanilla['noise_router']['final_density'])

    # the parts of the Underworld, by the distance from 0,0 (and the side, x): the Frost (west) and the Fire (east)
    # in the middle, walled in by the maze; around it the plain out to 20,000 blocks; then it breaks apart until
    # only the void is left from 30,000 on. The Frost, the Fire and the maze are there only once.
    d = distance()
    big = 1000000.0
    x, z = coordinate('x'), coordinate('z')
    in_lands = range_choice(d, LANDS_IN, LANDS_OUT, 1.0, 0.0)
    off_axes = mn(range_choice(absf(x), STRIP, big, 1.0, 0.0), range_choice(absf(z), STRIP, big, 1.0, 0.0))
    # the Frost where x and z have the same sign, the Fire where they don't
    same_sign = range_choice(x, 0.0, big, range_choice(z, 0.0, big, 1.0, 0.0), range_choice(z, 0.0, big, 0.0, 1.0))
    lands = mul(in_lands, off_axes)
    core_fire = mul(lands, sub(1.0, same_sign))
    k = 0.1  # density per block

    def flat_at(height):
        """Solid below `height` (a function or a number), air above."""
        return add(gradient(NETHER_MIN_Y, -NETHER_MIN_Y * k, 0, 0.0), mul(height, k)) if not isinstance(height, float) \
            else gradient(NETHER_MIN_Y, (height - NETHER_MIN_Y) * k, 0, height * k)

    hills = new_noise(g, 'hills', -6, (1.0, 0.5))
    lakes = new_noise(g, 'lava_lakes', -5, (1.0, 0.5))
    volcanoes = new_noise(g, 'volcanoes', -6, (1.0, 0.3))
    # gentle hills, like plains
    plain = add(FLOOR, mul(noise(hills, 1.0, 0.0), HILLS))
    height = plain
    # the Fire: hollows for the lava lakes and volcano cones
    height = sub(height, mul(core_fire, mul(clamp01(mul(sub(noise(lakes, 1.0, 0.0), 0.25), 8.0)), 5.0)))
    # the ground's top without what stands on it (the volcanoes): its bottom lies CUT blocks below (see below)
    ground = height
    put(df_file(g, 'ground_top'), {'type': 'minecraft:cache', 'input': column(ground)})
    height = add(height, mul(core_fire, mul(mx(0.0, sub(noise(volcanoes, 1.0, 0.0), 0.4)), 260.0)))
    floor = flat_at(height)
    # ravines in the plain: thin lines of a noise, here and there (a slower noise gates them)
    gate_n = new_noise(g, 'ravine_gate', -7, (1.0,))
    no_ravines = range_choice(d, MAZE_IN - 50, PLAIN_END + 50, 1000.0, 0.0)  # not in the maze, the Frost or the Fire

    def ravine(name, octave, width):
        n = new_noise(g, name, octave, (1.0, 0.5))
        return add(add(mul(sub(absf(noise(n, 1.0, 0.0)), width), 40.0),
                       mul(mx(0.0, sub(0.15, noise(gate_n, 1.0, 0.0))), 100.0)), no_ravines)
    floor = mn(floor, ravine('void_ravines', -6, 0.035))                       # down into the void
    floor = mn(floor, mx(ravine('trap_ravines', -5, 0.03),                     # traps, TRAP_FLOOR blocks left
                         flat_at(sub(ground, CUT - TRAP_FLOOR))))
    # the maze, rings either side of the Frost and the Fire and strips between their quadrants: walls 75 blocks
    # high (no way over them) with openings; closed walls around each part, each with a few gaps
    # (slow noises, so the corridors between the walls are 10 blocks wide and more; the walls are either there or
    # not, so they stand straight)
    wa, wb, doors = (new_noise(g, n, o, (1.0,)) for n, o in (('maze_a', -6), ('maze_b', -6), ('maze_doors', -5)))
    ridge = mn(absf(noise(wa, 1.0, 0.0)), absf(noise(wb, 1.0, 0.0)))
    wall = range_choice(ridge, 0.0, 0.06, 1.0, -1.0)
    wall = range_choice(noise(doors, 1.0, 0.0), 0.35, big, -1.0, wall)  # openings
    in_maze = range_choice(d, MAZE_IN, PLAIN_END, sub(1.0, lands), 0.0)
    inside = sub(wall, mul(sub(1.0, in_maze), 100.0))
    gaps = new_noise(g, 'maze_gates', -4, (1.0,))

    def gapped(wall):
        return range_choice(noise(gaps, 1.0, 0.0), 0.45, big, -1.0, wall)

    def thick(dist):
        return range_choice(dist, -3.0, 3.0, 1.0, -1.0)
    rings = [gapped(thick(sub(d, r))) for r in (MAZE_IN, LANDS_IN, LANDS_OUT, PLAIN_END)]
    sides = mul(in_lands, mx(thick(sub(absf(x), STRIP)), thick(sub(absf(z), STRIP))))
    maze = mn(mx(inside, *rings, gapped(sub(sides, mul(sub(1.0, in_lands), 100.0)))),
              sub(add(plain, MAZE_WALLS), y_value()))  # straight up to a sharp top
    # the edge: from 20,000 blocks the Underworld breaks apart - holes, then pieces - and from 30,000 there is
    # only the void
    # cracks run through the ground and open up wider outwards, until the pieces between them float apart as ever
    # thinner slabs
    decay = clamp01(mul(sub(d, PLAIN_END), 1.0 / (VOID_START - PLAIN_END)))
    crack_a, crack_b = new_noise(g, 'cracks_a', -5, (1.0,)), new_noise(g, 'cracks_b', -5, (1.0,))
    cracks = mn(absf(noise(crack_a, 1.0, 0.0)), absf(noise(crack_b, 1.0, 0.0)))
    opened = mul(sub(cracks, mul(decay, 0.16)), 40.0)                       # air where the cracks have opened
    # (the slabs were cut thinner here: that is now the ground's bottom below, but this still shapes the surface of
    # the outermost slabs, which stays as it was)
    crust = mul(sub(y_value(), sub(height, add(6.0, mul(sub(1.0, decay), 80.0)))), k)
    crumble = range_choice(d, PLAIN_END, big, mn(opened, crust), 1000.0)
    crumble = range_choice(d, VOID_START, big, -1.0, crumble)
    # the ground's bottom: CUT blocks under the ground's top, thinning to RIFT_GROUND through the Rift; the void below.
    # Interpolated apart from the terrain above (a min inside one interpolation would move the surface where its
    # cells reach the bottom) but in the same cells, so the bottom follows the surface exactly.
    bottom = mul(sub(y_value(), sub(df(g, 'ground_top'), sub(CUT, mul(decay, CUT - RIFT_GROUND)))), k)
    # (interpolated over the Underworld only, see split: above it, the nether's terrain is used)
    put(df_file(g, 'final_density'), mn(
        interp(range_choice(y_value(), -big, UNDERWORLD_TOP + CELL_ROWS, mn(mx(floor, maze), crumble), 0.0)),
        interp(range_choice(y_value(), -big, UNDERWORLD_TOP + CELL_ROWS, bottom, 0.0))))
    # the biome source: the part of the Underworld by a temperature code (the nether's own noise above y 0)
    zone = range_choice(d, MAZE_IN, PLAIN_END,
                        add(-0.8, mul(lands, add(-0.8, mul(sub(1.0, same_sign), 3.2)))),  # maze -0.8, Frost -1.6, Fire 1.6
                        range_choice(d, PLAIN_END, big, add(0.5, mul(decay, 0.6)), 0.0))  # the Rift: 0.5 to 1.1
    below = (-1000000.0, float(UNDERWORLD_TOP))

    def split(underworld, nether_):
        return range_choice(y_value(), below[0], below[1], underworld, nether_)

    # The two terrains are interpolated, computed at the corners of every cell from the bottom of the world to the
    # top: each only where it is used (and a cell or two beyond, for the cells across the border), so the nether's is
    # no longer computed all the way down through the Underworld (nearly four times its own height).
    v_final = gate_interpolated(v_final, lambda f: range_choice(y_value(), UNDERWORLD_TOP - CELL_ROWS, big, f, 0.0),
                                'nether')

    s = copy.deepcopy(vanilla)
    s['noise']['min_y'] = NETHER_MIN_Y
    s['noise']['height'] = 128 - NETHER_MIN_Y
    r = s['noise_router']
    r['final_density'] = add(split(df(g, 'final_density'), v_final), BEARDIFIER)
    # the biome source tells the Underworld apart by depth and weirdness (0 in the whole nether)
    r['depth'] = split(2.0, 0.0)
    r['temperature'] = split(zone, r['temperature'])
    r['ridges'] = split(2.0, 0.0)
    # (the nether's generator fills every open space below its lava sea with lava, the Underworld too: the plugin
    # takes that lava out again while the chunk is generated, except in the Fire's lakes, see Drain.java)
    s['material_rule'] = f'{NS}:nether'
    put('data/minecraft/worldgen/noise_settings/nether.json', s)

    # the nether's roof (127) and floor at y 0-4 as before (the same pattern), then the Underworld, then vanilla's
    # nether. No bedrock at the Underworld's bottom: the ravines lead into the void.
    nether_floor = cond({'type': 'minecraft:vertical_gradient', 'random_name': 'minecraft:bedrock_floor',
                         'true_at_and_below': {'absolute': UNDERWORLD_TOP},
                         'false_at_and_above': {'absolute': UNDERWORLD_TOP + 5}}, block('minecraft:bedrock'))
    huge = 1.7976931348623157e308

    def floor_mix(*blocks):
        """Floor blocks in patches, by the surface noise: [(min, max, block), ...]."""
        return seq(*[cond(surface_noise(lo, hi), block(b)) for lo, hi, b in blocks])
    pits = new_noise(g, 'powder_pits', -4, (1.0, 0.5))
    # (the floor's top is found by its height, not by the stone above it: when the surface is built, the Underworld
    # is still full of lava - the plugin drains it later - and lava doesn't count as open space)
    def floor_top(rule, depth=3):
        """The top `depth` blocks of the hills. Found from the hills' own noise, slice by slice: the stone above
        can't tell (when the surface is built, the Underworld is still full of lava, which doesn't count as open)."""
        lo, hi = FLOOR_Y - int(HILLS) - 2, FLOOR_Y + int(HILLS) + 2
        slices = [cond(y_above(hi), rule)]
        for h in range(lo, hi):
            top = {'type': 'minecraft:noise_threshold', 'noise': hills, 'min_threshold': -huge,
                   'max_threshold': (h + depth - FLOOR_Y) / HILLS}
            slices.append(cond(y_above(h), cond(negate(y_above(h + 1)), cond(top, rule))))
        return seq(*slices)
    # the maze's walls: deepslate bricks in vertical streaks of cracked bricks, tiles and blackstone bricks
    walls_mix = floor_mix((-huge, -0.55, 'minecraft:cracked_deepslate_bricks'),
                          (-0.55, 0.25, 'minecraft:deepslate_bricks'),
                          (0.25, 0.5, 'minecraft:deepslate_tiles'),
                          (0.5, 0.7, 'minecraft:polished_blackstone_bricks'),
                          (0.7, huge, 'minecraft:deepslate_bricks'))
    # the ground: mostly mud, with deepslate, tuff, packed mud and patches of soul soil (no packed mud in the Rift)
    ground_mix = floor_mix((-huge, -0.5, 'minecraft:tuff'), (-0.5, 0.15, 'minecraft:mud'),
                           (0.15, 0.3, 'minecraft:packed_mud'), (0.3, 0.55, 'minecraft:deepslate'),
                           (0.55, 0.7, 'minecraft:soul_soil'), (0.7, huge, 'minecraft:mud'))
    underworld_stone = seq(
        # the Fire: magma, blackstone and basalt; basalt volcanoes
        on_biome('underworld_fire', seq(
            cond(y_above(FLOOR_Y + int(HILLS) + 3), block('minecraft:basalt')),
            floor_top(floor_mix((-huge, -0.2, 'minecraft:magma_block'), (-0.2, 0.3, 'minecraft:blackstone'),
                                (0.3, huge, 'minecraft:basalt'))),
            block('minecraft:blackstone'))),
        # everything that stands above the ground is a maze wall
        floor_top(walls_mix, -1),
        # the Frost: snow; powder snow pits down to the void
        on_biome('underworld_frost', seq(
            cond({'type': 'minecraft:noise_threshold', 'noise': pits, 'min_threshold': 0.42, 'max_threshold': huge},
                 block('minecraft:powder_snow')),
            floor_top(block('minecraft:snow_block')),
            block('minecraft:deepslate'))),
        # the Rift: mud, tuff, deepslate and bricks, cracks lit with magenta and light blue glass over veins of
        # froglights
        on_biome(['underworld_rift', 'underworld_rift_deep', 'underworld_rift_end'], seq(
            # (glass on top, froglight veins below it)
            *[cond({'type': 'minecraft:noise_threshold', 'noise': c, 'min_threshold': -0.02, 'max_threshold': 0.02},
                   seq(floor_top(seq(cond(surface_noise(0.0, huge), block('minecraft:magenta_stained_glass')),
                                     block('minecraft:light_blue_stained_glass')), 1),
                       floor_top(seq(cond(surface_noise(0.0, huge),
                                          block({'id': 'minecraft:pearlescent_froglight', 'properties': {'axis': 'y'}})),
                                     block({'id': 'minecraft:verdant_froglight', 'properties': {'axis': 'y'}})), 7)))
              for c in (crack_a, crack_b)],
            floor_top(floor_mix((-huge, -0.3, 'minecraft:tuff'), (-0.3, 0.2, 'minecraft:mud'),
                                (0.2, 0.5, 'minecraft:deepslate_bricks'), (0.5, huge, 'minecraft:deepslate'))),
            block('minecraft:deepslate_bricks'))),
        floor_top(ground_mix),
        cond(surface_noise(0.45, huge), block('minecraft:blackstone')),
        block('minecraft:deepslate'))
    put(f'data/{NS}/worldgen/material_rule/nether.json', seq(
        'minecraft:bedrock_roof',
        cond(y_above(UNDERWORLD_TOP), nether_floor),
        cond(negate(y_above(UNDERWORLD_TOP)), underworld_stone),
        'minecraft:nether'))

    # (the Frost's spruces and boulders are placed by the plugin, after it drained the lava: see Drain.java)
    # the Fire: red crystals, geodes of red glass in the floor - smaller than amethyst geodes, so they fit into the
    # ground: their shell reaches at most 4 blocks below and above their points (outer_wall_distance 4-5 blocks from
    # where they are placed, here 6 below the floor's surface), so it stays inside the ground and stands up to 3 blocks
    # out of it
    geode = vload('worldgen', 'feature', 'amethyst_geode.json')
    geode['distribution_points'] = 3
    geode['outer_wall_distance'] = {'type': 'minecraft:uniform', 'min_inclusive': 4, 'max_inclusive': 5}
    geode['layers'] = {'filling': 0.92, 'inner_layer': 0.59, 'middle_layer': 1.1, 'outer_layer': 1.7}
    geode['noise_multiplier'] = 0.02
    geode['blocks'].update({
        'inner_layer_provider': {'id': 'minecraft:red_stained_glass'},
        'alternate_inner_layer_provider': {'id': 'minecraft:redstone_block'},
        'inner_placements': ['minecraft:red_stained_glass'],
        'middle_layer_provider': {'id': 'minecraft:blackstone'},
        'outer_layer_provider': {'id': 'minecraft:basalt'}})
    geode['crack']['generate_crack_chance'] = 1.0
    put(f'data/{NS}/worldgen/feature/{g}/red_crystals.json', geode)
    crystals = vload('worldgen', 'placed_feature', 'amethyst_geode.json')
    crystals['feature'] = f'{NS}:{g}/red_crystals'
    crystals['placement'][0]['chance'] = 3
    # found on the floor: from above its hills straight down to the first solid block (when the features are placed,
    # the open Underworld is still full of lava: not solid) under the points' column, but only above the lakes' lava
    scan_from = FLOOR_Y + int(HILLS) + 4
    assert crystals['placement'][2]['type'] == 'minecraft:height_range'
    crystals['placement'][2]['height'] = {'type': 'minecraft:uniform', 'min_inclusive': {'absolute': scan_from},
                                          'max_inclusive': {'absolute': scan_from}}
    solid = {'type': 'minecraft:solid'}
    crystals['placement'][3:3] = [
        {'type': 'minecraft:offset', 'x': 4, 'y': 0, 'z': 4},
        {'type': 'minecraft:environment_scan', 'direction_of_search': 'down',
         'max_steps': scan_from - FIRE_LAVA_TOP - 1, 'target_condition': solid, 'allowed_search_condition': {'type': 'minecraft:not', 'predicate': solid}},
        {'type': 'minecraft:offset', 'x': -4, 'y': -6, 'z': -4}]
    put(f'data/{NS}/worldgen/placed_feature/{g}/red_crystals.json', crystals)

    def underworld_biome(name, fog, particle, decoration=(), underground=()):
        biome = copy.deepcopy(vload('worldgen', 'biome', 'plains.json'))
        a = biome['attributes']
        a.pop('minecraft:gameplay/natural_mob_spawns', None)  # nothing spawns
        a.pop('minecraft:visual/sky_color', None)
        a['minecraft:audio/background_music'] = {'default': {'max_delay': 24000, 'min_delay': 12000,
                                                             'sound': 'minecraft:music.overworld.deep_dark'}}
        a['minecraft:visual/fog_color'] = fog
        a['minecraft:visual/fog_start_distance'] = 0.0
        a['minecraft:visual/fog_end_distance'] = 110.0
        a['minecraft:visual/ambient_particles'] = particles_attr(particle[0], particle[1])
        biome['carvers'] = []
        biome['downfall'] = 0.0
        biome['effects'] = {'water_color': '#3f2a52'}
        biome['features'] = [[], [], list(underground), [], [], [], [], [], [], list(decoration), []]
        biome['has_precipitation'] = False
        biome['temperature'] = 0.9
        put(f'data/{NS}/worldgen/biome/{name}.json', biome)

    underworld_biome('underworld', UNDERWORLD_FOG, ('minecraft:ash', 0.02))
    # the Rift: the fog turns from violet to magenta to red the further out
    for name, fog in (('underworld_rift', '#5b4a72'), ('underworld_rift_deep', '#7a1f5e'),
                      ('underworld_rift_end', '#8c1111')):
        underworld_biome(name, fog, ('minecraft:crimson_spore', 0.01))
    underworld_biome('underworld_maze', UNDERWORLD_FOG, ('minecraft:ash', 0.01))
    underworld_biome('underworld_frost', '#9fb4c8', ('minecraft:snowflake', 0.01))
    underworld_biome('underworld_fire', '#4a120a', ('minecraft:lava', 0.004), underground=[f'{NS}:{g}/red_crystals'])
    put(f'data/{NS}/tags/worldgen/biome/underworld.json', {'values': [
        f'{NS}:underworld', f'{NS}:underworld_maze', f'{NS}:underworld_frost', f'{NS}:underworld_fire',
        f'{NS}:underworld_rift', f'{NS}:underworld_rift_deep', f'{NS}:underworld_rift_end']})

    biomes = list(vanilla_biome_parameters('nether'))
    # the Underworld's parts by the nether's temperature noise: the Frost where it is cold, the Fire where hot
    for name, t in (('underworld_frost', (-2.0, -1.2)), ('underworld_maze', (-1.2, -0.4)),
                    ('underworld', (-0.4, 0.4)), ('underworld_rift', (0.4, 0.7)), ('underworld_rift_deep', (0.7, 0.9)),
                    ('underworld_rift_end', (0.9, 1.2)), ('underworld_fire', (1.2, 2.0))):
        biomes.append(entry(f'{NS}:{name}', t, humidity=(-2.0, 2.0), continentalness=(-2.0, 2.0),
                            erosion=(-2.0, 2.0), weirdness=2.0, depth=2.0))
    put('data/minecraft/dimension/the_nether.json', {
        'type': 'minecraft:the_nether',
        'generator': {'type': 'minecraft:noise', 'settings': 'minecraft:nether',
                      'biome_source': {'type': 'minecraft:multi_noise', 'biomes': biomes}}})

    t = vload('dimension_type', 'the_nether.json')
    t['min_y'] = NETHER_MIN_Y
    t['height'] = 256 - NETHER_MIN_Y          # the space above the roof stays
    t['logical_height'] = 128 - NETHER_MIN_Y  # portals and chorus fruit still reach up to the roof (y 127)
    put('data/minecraft/dimension_type/the_nether.json', t)


# ---------------------------------------------------------------- feature order

def feature_order():
    """One order of all features that every vanilla overworld biome (and the crimson forest) agrees with.
    Minecraft refuses a dimension whose biomes list the same features in different orders, so the biomes we
    make get their features sorted by this."""
    edges = {}
    first_seen = {}
    tags = vload('tags', 'worldgen', 'biome', 'is_overworld.json')['values']
    for path in sorted(glob.glob(os.path.join(VANILLA, 'worldgen', 'biome', '*.json'))):
        b = os.path.basename(path)[:-5]
        if b != 'crimson_forest' and f'minecraft:{b}' not in tags and not b.endswith('ocean') and b not in (
                'river', 'frozen_river', 'beach', 'snowy_beach', 'stony_shore', 'mushroom_fields'):
            continue
        biome = vload('worldgen', 'biome', b + '.json')
        flat = [(i, f) for i, step in enumerate(biome['features']) for f in step]
        for n in flat:
            first_seen.setdefault(n, len(first_seen))
            edges.setdefault(n, set())
        for a, c in zip(flat, flat[1:]):
            edges[a].add(c)
    indegree = {n: 0 for n in edges}
    for a in edges:
        for c in edges[a]:
            indegree[c] += 1
    ready = [(first_seen[n], n) for n, d in indegree.items() if d == 0]
    heapq.heapify(ready)
    order = {}
    while ready:
        _, n = heapq.heappop(ready)
        order[n] = len(order)
        for c in edges[n]:
            indegree[c] -= 1
            if indegree[c] == 0:
                heapq.heappush(ready, (first_seen[c], c))
    assert len(order) == len(edges), 'the vanilla biomes disagree on the feature order'
    return order


def sort_features(order):
    """Sorts the features of every biome of ours by the shared order (no duplicates)."""
    for path, data in files.items():
        if not path.startswith(f'data/{NS}/worldgen/biome/'):
            continue
        for i, step in enumerate(data['features']):
            unique = list(dict.fromkeys(step))
            data['features'][i] = sorted(unique, key=lambda f: order.get((i, f), 10 ** 6 + unique.index(f)))


# ---------------------------------------------------------------- main

def drop_unused():
    """Leaves out our density functions and noises that nothing uses (the parts of the vanilla copies the rings
    don't need: their caves when only their climate is used, their aquifers, ...)."""
    kinds = {f'data/{NS}/worldgen/density_function/', f'data/{NS}/worldgen/noise/'}

    def own(path):
        return next((k for k in kinds if path.startswith(k)), None)
    used = set()

    def walk(o):
        if isinstance(o, dict):
            for v in o.values():
                walk(v)
        elif isinstance(o, list):
            for v in o:
                walk(v)
        elif isinstance(o, str) and o.startswith(NS + ':'):
            for k in kinds:
                path = k + o[len(NS) + 1:] + '.json'
                if path in files and path not in used:
                    used.add(path)
                    walk(files[path])
    for path, data in files.items():
        if not own(path):
            walk(data)
    for path in [p for p in files if own(p) and p not in used]:
        del files[path]


# The far rings' biomes: no animals at all (and the Far Lands' own: no mobs at all). Everywhere else in the overworld: a tenth of the herds new chunks
# come with (the mob cap keeps the ones spawning later down to a few).
FAR_BIOMES = ('far_lands', 'flowery_plains', 'red_plains', 'wavy_lands', 'midnight_forest', 'rainbow_forest',
              'ravager_desert', 'spikes', 'floating', 'sand', 'chunks', 'fabric', 'decay', 'furtherlands', 'voidlands')
ANIMAL_HERDS = 0.1  # times vanilla's chance of a chunk coming with animals
CREATURE_CHANCE = 'minecraft:gameplay/creature_world_gen_spawn_probability'
NOT_OVERWORLD = ('nether_wastes', 'soul_sand_valley', 'crimson_forest', 'warped_forest', 'basalt_deltas',
                 'the_end', 'end_highlands', 'end_midlands', 'small_end_islands', 'end_barrens', 'the_void')


def fewer_animals():
    def thin(b, factor):
        a = b['attributes']
        if factor == 0:
            spawns = a.get('minecraft:gameplay/natural_mob_spawns')
            if spawns:
                spawns['argument']['spawns_by_category'].pop('creature', None)
        a[CREATURE_CHANCE] = round(a.get(CREATURE_CHANCE, 0.1) * factor, 4)
        return b
    for path in list(files):
        if path.startswith(f'data/{NS}/worldgen/biome/'):
            name = path.rsplit('/', 1)[1][:-5]
            if name in FAR_BIOMES:
                thin(files[path], 0)
                if name == 'far_lands':  # nothing at all spawns in the Far Lands themselves
                    files[path]['attributes'].pop('minecraft:gameplay/natural_mob_spawns', None)
            elif name.startswith('mist_'):
                thin(files[path], ANIMAL_HERDS)
    for f in sorted(os.listdir(os.path.join(VANILLA, 'worldgen', 'biome'))):
        name = f[:-5]
        if name not in NOT_OVERWORLD:
            put(f'data/minecraft/worldgen/biome/{f}', thin(vload('worldgen', 'biome', f), ANIMAL_HERDS))
    missing = set(FAR_BIOMES) - {p.rsplit('/', 1)[1][:-5] for p in files if p.startswith(f'data/{NS}/worldgen/biome/')}
    assert not missing, f'no such biomes of ours: {missing}'


def main():
    global VANILLA, V, PACK, files
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    vanilla_dir = sys.argv[1]
    with open(os.path.join(vanilla_dir, 'version.json')) as f:
        info = json.load(f)
    V = '.'.join(info['id'].split('.')[:2])
    if V != '26.3':
        sys.exit(f'Realmshift is made for 26.3, not {V}')
    PACK = (info['data_pack_version'], info.get('data_pack_version_minor', 0))
    VANILLA = os.path.join(vanilla_dir, 'data', 'minecraft')
    files = {}
    overworld()
    nether()
    fewer_animals()
    sort_features(feature_order())
    drop_unused()
    put('pack.mcmeta', {'pack': {'description': f'Realmshift: the corrupted rings and the Underworld ({V})',
                                 'pack_format': PACK[0], 'min_format': [PACK[0], PACK[1]],
                                 'max_format': [PACK[0], PACK[1]]}})
    if os.path.isdir(OUT_ROOT):
        shutil.rmtree(OUT_ROOT)
    out = os.path.join(OUT_ROOT, V)
    for path, data in sorted(files.items()):
        target = os.path.join(out, path)
        os.makedirs(os.path.dirname(target), exist_ok=True)
        with open(target, 'w') as f:
            json.dump(data, f, indent=2 if 'dimension/' not in path else None)
            f.write('\n')
    print(f'{V}: {len(files)} files written to {os.path.relpath(out, ROOT)}')


if __name__ == '__main__':
    main()
