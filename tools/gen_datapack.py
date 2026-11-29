#!/usr/bin/env python3
"""Generates the Realmshift datapacks (src/main/resources/datapack/<version>) from the vanilla data.

Usage: python3 tools/gen_datapack.py <vanilla-data-dir> [<vanilla-data-dir> ...]
  Each <vanilla-data-dir> is a checkout of misode/mcmeta at a tag like 26.3-data-json or 26.2-data-json (the folder
  that holds data/ and version.json). One datapack is written per version; the plugin picks the one that matches
  the server.

Every realm gets its own copy of the vanilla terrain functions under its own names. Minecraft seeds each noise
from its name, so a realm built on the overworld's terrain still gets terrain of its own, not a copy of the
main world. On top of that copy each realm changes what makes it different (the Great Sea's lowered continents,
the Farlands' walls, ...).

26.2 and 26.3 write worldgen differently (26.3 renamed most density functions and fields, moved surface rules
into their own registry and mob spawns into environment attributes). The building blocks below write whichever
format the version needs. 26.2 also has no way to measure the distance from 0,0, so there the Farlands'
zones are huge regions chosen by a very slow noise instead of rings around the centre.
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

VANILLA = None     # data/minecraft of the vanilla data of the version being generated
V = None           # '26.3' or '26.2'
PACK = None        # (major, minor) data pack format of that version
files = {}         # path in the pack -> JSON


def new_format():
    return V != '26.2'


def vload(*parts):
    with open(os.path.join(VANILLA, *parts)) as f:
        return json.load(f)


def vexists(*parts):
    return os.path.isfile(os.path.join(VANILLA, *parts))


def put(path, data):
    files[path] = data


# ---------------------------------------------------------------- density functions, in the version's format

def op2(kind, a, b):
    if new_format():
        return {'type': f'minecraft:{kind}', 'left': a, 'right': b}
    return {'type': f'minecraft:{kind}', 'argument1': a, 'argument2': b}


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
    if new_format():
        return op2('sub', a, b)
    # 26.2 has no subtraction
    return add(a, -b if isinstance(b, (int, float)) else mul(b, -1.0))


def absf(x):
    return {'type': 'minecraft:abs', 'input' if new_format() else 'argument': x}


def interp(f):
    if new_format():
        return {'type': 'minecraft:interpolated', 'cell_size_xz': 4, 'cell_size_y': 8, 'input': f}
    return {'type': 'minecraft:interpolated', 'argument': f}


def gradient(y0, v0, y1, v1):
    if new_format():
        return {'type': 'minecraft:gradient', 'axis': 'y', 'from_coordinate': y0, 'from_value': v0,
                'to_coordinate': y1, 'to_value': v1}
    return {'type': 'minecraft:y_clamped_gradient', 'from_y': y0, 'from_value': v0, 'to_y': y1, 'to_value': v1}


def noise(ident, xz, y):
    return {'type': 'minecraft:noise', 'noise': ident, 'xz_scale': xz, 'y_scale': y}


def cache_2d(f):
    if new_format():
        return {'type': 'minecraft:cache', 'input': f}
    return {'type': 'minecraft:flat_cache', 'argument': f}


def with_beardifier(f):
    """26.3 smooths the terrain around structures with an explicit function; 26.2 does it by itself."""
    return add(f, {'type': 'minecraft:beardifier'}) if new_format() else f


def noise_def(base_octave, amplitudes, base_amplitude=1.0):
    if new_format():
        return {'amplitude_modifiers': amplitudes, 'base_amplitude': base_amplitude,
                'base_octave': base_octave, 'octave_count': len(amplitudes)}
    return {'amplitudes': amplitudes, 'firstOctave': base_octave}


# ---------------------------------------------------------------- surface (material) rules

def block(state):
    return {'type': 'minecraft:block', 'result_state': state if new_format() else {'Name': state}}


def cond(condition, rule):
    return {'type': 'minecraft:condition', 'if_true': condition, 'then_run': rule}


def seq(*rules):
    return {'type': 'minecraft:sequence', 'sequence': list(rules)}


def stone_depth(surface, add_surface_depth):
    if new_format():
        return {('floor', False): 'minecraft:on_floor', ('floor', True): 'minecraft:under_floor',
                ('ceiling', False): 'minecraft:on_ceiling'}[(surface, add_surface_depth)]
    return {'type': 'minecraft:stone_depth', 'add_surface_depth': add_surface_depth, 'offset': 0,
            'secondary_depth_range': 0, 'surface_type': surface}


def on_floor():
    return stone_depth('floor', False)


def under_floor():
    return stone_depth('floor', True)


def on_ceiling():
    return stone_depth('ceiling', False)


def bedrock_floor():
    if new_format():
        return 'minecraft:bedrock_floor'
    return vload('worldgen', 'noise_settings', 'nether.json')['surface_rule']['sequence'][0]


def bedrock_roof():
    if new_format():
        return 'minecraft:bedrock_roof'
    return vload('worldgen', 'noise_settings', 'nether.json')['surface_rule']['sequence'][1]


def overworld_rule():
    if new_format():
        return 'minecraft:overworld'
    return vload('worldgen', 'noise_settings', 'overworld.json')['surface_rule']


def set_surface(settings, realm, rule):
    """26.3: the rule goes to its own file; 26.2: inline in the noise settings."""
    if new_format():
        put(f'data/{NS}/worldgen/material_rule/{realm}.json', rule)
        settings['material_rule'] = f'{NS}:{realm}'
    else:
        settings['surface_rule'] = rule


def surface_noise(lo, hi):
    return {'type': 'minecraft:noise_threshold', 'noise': 'minecraft:surface', 'min_threshold': lo,
            'max_threshold': hi}


def no_aquifers(settings):
    if new_format():
        settings.pop('aquifers')
    else:
        settings['aquifers_enabled'] = False


# ---------------------------------------------------------------- copying vanilla terrain

def df_path(ident):
    """'minecraft:overworld/depth' -> the vanilla file of that density function, or None."""
    if not isinstance(ident, str) or not ident.startswith('minecraft:'):
        return None
    p = ident[len('minecraft:'):]
    return p if vexists('worldgen', 'density_function', p + '.json') else None


def rewire(settings_name, realm):
    """A copy of a vanilla noise settings file whose density functions and noises are all the realm's own.

    Returns the settings JSON. Every density function it reaches is copied to realmshift:<realm>/<path>,
    every noise to realmshift:<realm>/<name>. Surface rules stay vanilla (they only decide the blocks)."""
    seen = set()

    def rename_df(ident):
        return f'{NS}:{realm}/{df_path(ident)}'

    def walk(o):
        if isinstance(o, dict):
            out = {}
            for k, v in o.items():
                if k == 'noise' and isinstance(v, str) and v.startswith('minecraft:'):
                    out[k] = copy_noise(v)
                else:
                    out[rename_df(k) if df_path(k) else k] = walk(v)
            return out
        if isinstance(o, list):
            return [walk(v) for v in o]
        if df_path(o):
            copy_df(o)
            return rename_df(o)
        return o

    def copy_noise(ident):
        name = ident[len('minecraft:'):]
        put(f'data/{NS}/worldgen/noise/{realm}/{name}.json', vload('worldgen', 'noise', name + '.json'))
        return f'{NS}:{realm}/{name}'

    def copy_df(ident):
        p = df_path(ident)
        if p in seen:
            return
        seen.add(p)
        put(df_file(realm, p), walk(vload('worldgen', 'density_function', p + '.json')))

    settings = vload('worldgen', 'noise_settings', settings_name + '.json')
    key = 'material_rule' if 'material_rule' in settings else 'surface_rule'
    rule = settings.pop(key)
    out = walk(settings)
    out[key] = rule
    return out


def df(realm, path):
    return f'{NS}:{realm}/{path}'


def df_file(realm, path):
    return f'data/{NS}/worldgen/density_function/{realm}/{path}.json'


def reshape_continents(realm, scale, shift):
    """continents := continents * scale + shift (more or less sea). The biomes and the height of the land both
    read this one function, so they stay in step."""
    reshape(realm, 'overworld/continents', scale, shift)


def reshape(realm, function, scale, shift):
    """function := function * scale + shift, for one of the realm's copied terrain functions."""
    f = df_file(realm, function)
    original = files[f]
    inner = 'input' if new_format() else 'argument'
    assert original['type'] in ('minecraft:cache', 'minecraft:flat_cache'), original
    files[f] = {'type': original['type'], inner: add(mul(original[inner], scale), shift)}


def final_density_of(realm, settings):
    """The realm's copy of the overworld terrain, without the structure smoothing (added once at the end)."""
    if new_format():
        f = files[df_file(realm, 'overworld/final_density')]
        assert f['type'] == 'minecraft:add' and f['right'] == {'type': 'minecraft:beardifier'}, f
        return f['left']
    return settings['noise_router']['final_density']


def overworld_type():
    return vload('dimension_type', 'overworld.json')


# ---------------------------------------------------------------- terrain building blocks

def y_value():
    """The block's own y."""
    return gradient(-64, -64.0, 320, 320.0)


def band(y0, y1, edge=20):
    """0.5 between y0 and y1, fading to -1 over `edge` blocks outside: keeps a shape between two heights."""
    return mn(gradient(y0 - edge, -1.0, y0, 0.5), gradient(y1, 0.5, y1 + edge, -1.0))


def new_noise(realm, name, octave, amplitudes=(1.0, 0.5, 0.25)):
    put(f'data/{NS}/worldgen/noise/{realm}/{name}.json', noise_def(octave, list(amplitudes)))
    return f'{NS}:{realm}/{name}'


def heightmap(realm, name, base, amp, octave=-7):
    """Rolling land: solid below base + amp * noise (in blocks). 0.02 density per block."""
    n = new_noise(realm, name, octave)
    k = 0.02
    return add(gradient(-64, (base + 64) * k, 320, (base - 320) * k), mul(noise(n, 1.0, 0.0), amp * k))


def clamp01(x):
    return {'type': 'minecraft:clamp', 'input': x, 'min': 0.0, 'max': 1.0}


def zone_input(realm):
    """What decides the zone, as a named function (so terrain and biomes read the same, cached).

    26.3: the distance from 0,0 in blocks - the zones are rings. 26.2 can't measure distance, so there it is a
    very slow noise - the zones are regions, always in the same order next to each other (the plugin sends
    players to the nearest classic Far Lands, found by their biomes)."""
    path = 'zone_input'
    if df_file(realm, path) not in files:
        if new_format():
            put(df_file(realm, path), {'type': 'minecraft:cache', 'input': {
                'type': 'minecraft:slice', 'axis': 'y', 'coordinate': 0,
                'input': {'type': 'minecraft:distance_to_point', 'metric': 'euclidean', 'point': [0, 0, 0]}}})
        else:
            put(df_file(realm, path), cache_2d(noise(new_noise(realm, 'zones', -13, (1.0, 0.5)), 1.0, 0.0)))
    return df(realm, path)


def zone_bounds(rings, count):
    """Where one zone ends and the next begins, in the units of zone_input."""
    if new_format():
        return rings
    # regions: split the slow noise's usual range evenly between the zones
    return [round(-0.55 + 1.1 * (i + 1) / count, 4) for i in range(count - 1)]


def transition_width(rings, count):
    """How wide the blend between two zones is: 50 blocks on 26.3; on 26.2 about as much, in noise units."""
    if new_format():
        return 50.0
    return round(1.1 / count * 0.06, 5)


def zone_select(realm, rings, functions):
    """One value per zone, switching sharply at the borders (used for the biomes)."""
    assert len(functions) == len(rings) + 1
    return {'type': 'minecraft:interval_select', 'input': zone_input(realm),
            'thresholds': zone_bounds(rings, len(functions)), 'functions': functions}


def zone_blend(realm, rings, functions):
    """The terrain of each zone, blending smoothly into the next one across a transition strip at each border."""
    assert len(functions) == len(rings) + 1
    bounds = zone_bounds(rings, len(functions))
    half = transition_width(rings, len(functions)) / 2
    thresholds, parts = [], [functions[0]]
    for k, border in enumerate(bounds):
        start = border - half
        t = clamp01(mul(sub(zone_input(realm), start), 1.0 / (2 * half)))
        rest = clamp01(mul(sub(start + 2 * half, zone_input(realm)), 1.0 / (2 * half)))  # 1 - t
        thresholds += [round(start, 5), round(border + half, 5)]
        parts += [add(mul(functions[k], rest), mul(functions[k + 1], t)), functions[k + 1]]
    return {'type': 'minecraft:interval_select', 'input': zone_input(realm), 'thresholds': thresholds,
            'functions': parts}


def zone_value(k):
    """The value the biome source sees for zone k (through the router's weirdness slot)."""
    return round(-1.4 + 0.2 * k, 4)


def entry(biome, w=None, temperature=(-2.0, 2.0), humidity=(-2.0, 2.0), continentalness=(-2.0, 2.0),
          erosion=(-2.0, 2.0)):
    return {'biome': biome, 'parameters': {
        'temperature': list(temperature), 'humidity': list(humidity), 'continentalness': list(continentalness),
        'erosion': list(erosion), 'weirdness': [w, w] if w is not None else [-2.0, 2.0], 'depth': 0.0,
        'offset': 0.0}}


def particles_attr(particle, probability):
    """Ambient particles: 26.3 adds them to the dimension's with a modifier, 26.2 just lists them."""
    entry_ = [{'particle': {'type': particle}, 'probability': probability}]
    return {'argument': entry_, 'modifier': 'append'} if new_format() else entry_


def add_monsters(biome, monsters):
    """monsters: (entity, min, max, weight)."""
    if new_format():
        a = biome['attributes']
        spawns = a.setdefault('minecraft:gameplay/natural_mob_spawns',
                              {'argument': {'spawn_costs': {}, 'spawns_by_category': {}}, 'modifier': 'overlay'})
        lst = spawns['argument']['spawns_by_category'].setdefault('monster', [])
        for e, lo, hi, w in monsters:
            count = lo if lo == hi else {'type': 'minecraft:uniform', 'min_inclusive': lo, 'max_inclusive': hi}
            lst.append({'type': e, 'count': count, 'weight': w})
    else:
        lst = biome.setdefault('spawners', {}).setdefault('monster', [])
        for e, lo, hi, w in monsters:
            lst.append({'type': e, 'maxCount': hi, 'minCount': lo, 'weight': w})


def only_monsters_and_bats(biome):
    """Keeps a biome's monsters (and bats), drops the animals."""
    if new_format():
        cats = biome['attributes']['minecraft:gameplay/natural_mob_spawns']['argument']['spawns_by_category']
        for k in list(cats):
            if k not in ('monster', 'ambient'):
                del cats[k]
    else:
        for k in list(biome['spawners']):
            if k not in ('monster', 'ambient'):
                biome['spawners'][k] = []


def biome_copy(vanilla, sky=None, fog=None, effects=None, particles=None, music=None, extra_vegetation=(),
               no_features=False, extra_monsters=()):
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


def dimension(realm, settings, biome_source, type_id='minecraft:overworld'):
    put(f'data/{NS}/dimension/{realm}.json', {
        'type': type_id,
        'generator': {'type': 'minecraft:noise', 'settings': settings, 'biome_source': biome_source}})


def multi_noise_overworld():
    return {'type': 'minecraft:multi_noise', 'preset': 'minecraft:overworld'}


# ---------------------------------------------------------------- the realms

# The Far Lands, from the centre outwards. On 26.3 each zone is a ring (the first ends at 1500 blocks, the others
# are 700 blocks wide); on 26.2 the same order, as regions.
FARLANDS_ZONES = ['classic', 'flowery_plains', 'red_plains', 'wavy_lands', 'midnight_forest', 'rainbow_forest',
                  'ravager_desert', 'spikes', 'floating', 'sand', 'chunks', 'fabric', 'decay', 'furtherlands',
                  'voidlands']
FARLANDS_RINGS = [1500 + 700 * k for k in range(len(FARLANDS_ZONES) - 1)]


def walls(r):
    """Long thin walls and towers from the ground to y 300, with horizontal gaps: the classic Far Lands."""
    walls_a = new_noise(r, 'walls', -8, (1.0, 0.6, 0.3))
    walls_b = new_noise(r, 'walls_b', -7, (1.0, 0.5))
    region = new_noise(r, 'region', -10, (1.0, 0.5))
    gaps_n = new_noise(r, 'gaps', -5)
    pillars = new_noise(r, 'pillars', -4, (1.0, 0.4))
    ridge = mx(sub(0.05, absf(noise(walls_a, 1.0, 0.0))), sub(0.04, absf(noise(walls_b, 1.0, 0.0))))
    gated = {'type': 'minecraft:range_choice', 'input': noise(region, 1.0, 0.0),
             'min_inclusive': -0.15, 'max_exclusive': 1000000.0, 'when_in_range': ridge, 'when_out_of_range': -1.0}
    shape = mx(gated, sub(noise(pillars, 1.0, 0.0), 0.5))
    gaps = mul(0.9, mx(0.0, sub(noise(gaps_n, 0.35, 4.0), 0.18)))
    put(df_file(r, 'walls'), interp(mn(sub(shape, gaps), gradient(270, 0.5, 310, -1.0))))
    return df(r, 'walls')


def zone_terrain(r, s):
    """The terrain of every zone, as named functions (zone name -> id)."""
    w = walls(r)
    t = {}

    def named(name, f):
        put(df_file(r, 'zone/' + name), f)
        t[name] = df(r, 'zone/' + name)

    named('classic', mx(final_density_of(r, s), w))
    named('flowery_plains', heightmap(r, 'flowery_ground', 72, 5))
    named('red_plains', heightmap(r, 'red_ground', 70, 8))
    ribbons = []
    for k in range(4):
        n = new_noise(r, f'wave_{k}', -5, (1.0, 0.3))
        height = add(mul(noise(n, 1.0, 0.0), 28.0), 90.0 + 38 * k)
        ribbons.append(mul(sub(3.0, absf(sub(y_value(), height))), 0.05))
    named('wavy_lands', mx(heightmap(r, 'wavy_ground', 60, 4), *ribbons))
    named('midnight_forest', heightmap(r, 'midnight_ground', 76, 14, -6))
    named('rainbow_forest', heightmap(r, 'rainbow_ground', 74, 12, -6))
    named('ravager_desert', heightmap(r, 'ravager_dunes', 66, 7, -6))
    spike_n = new_noise(r, 'spikes', -4, (1.0, 0.5))
    named('spikes', interp(mx(heightmap(r, 'spikes_ground', 68, 6),
                              sub(noise(spike_n, 1.0, 0.0), gradient(68, 0.28, 300, 0.95)))))
    isl_n = new_noise(r, 'islands', -6)
    named('floating', interp(mx(heightmap(r, 'floating_ground', 62, 10),
                                mn(sub(noise(isl_n, 1.0, 2.5), 0.3), band(120, 220, 25)))))
    named('sand', mx(heightmap(r, 'sand_ground', 66, 12, -6), w))
    col_n = new_noise(r, 'chunk_columns', -4, (1.0,))
    named('chunks', mx(heightmap(r, 'chunk_floor', 40, 4),
                       mn(heightmap(r, 'chunk_heights', 110, 60, -6), mul(sub(noise(col_n, 1.0, 0.0), -0.1), 3.0))))
    fa = new_noise(r, 'fiber_a', -5, (1.0,))
    fb = new_noise(r, 'fiber_b', -5, (1.0,))
    fibers = mn(sub(0.14, add(absf(noise(fa, 1.0, 1.0)), absf(noise(fb, 1.0, 1.0)))), band(45, 240, 15))
    named('fabric', interp(mx(heightmap(r, 'fabric_floor', 40, 2), fibers)))
    holes_n = new_noise(r, 'decay_holes', -5, (1.0, 0.6, 0.3))
    named('decay', interp(sub(heightmap(r, 'decay_ground', 90, 30),
                              mul(mx(0.0, sub(noise(holes_n, 1.0, 1.0), -0.1)), 3.0))))
    fcol_n = new_noise(r, 'further_columns', -5, (1.0, 0.5))
    fisl_n = new_noise(r, 'further_islands', -5)
    named('furtherlands', interp(mx(heightmap(r, 'further_floor', 8, 6),
                                    mn(heightmap(r, 'further_heights', 150, 70, -6),
                                       mul(sub(noise(fcol_n, 1.0, 0.0), 0.15), 3.0)),
                                    mn(sub(noise(fisl_n, 1.0, 1.5), 0.55), band(130, 250, 20)))))
    void_n = new_noise(r, 'void_islands', -6)
    named('voidlands', interp(mn(sub(noise(void_n, 1.0, 2.0), 0.62), band(60, 180, 20))))
    return t


def zone_biomes():
    """Our biomes for the zones that have their own (the others use vanilla ones)."""
    silent = {}
    put(f'data/{NS}/worldgen/biome/flowery_plains.json', biome_copy(
        'sunflower_plains', sky='#8fd0ff', effects={'grass_color': '#7ad45a', 'foliage_color': '#6bc24a'},
        extra_vegetation=['minecraft:flower_flower_forest', 'minecraft:flower_meadow', 'minecraft:forest_flowers']))
    put(f'data/{NS}/worldgen/biome/red_plains.json', biome_copy(
        'plains', sky='#c9645a', fog='#b0473f', particles=('minecraft:crimson_spore', 0.02),
        effects={'grass_color': '#b33a2e', 'foliage_color': '#a3302a', 'water_color': '#a8322b'},
        extra_vegetation=['minecraft:crimson_fungi', 'minecraft:crimson_forest_vegetation']))
    put(f'data/{NS}/worldgen/biome/wavy_lands.json', biome_copy(
        'plains', sky='#86c5ff', effects={'grass_color': '#5fd36a', 'foliage_color': '#4fc05a'}))
    put(f'data/{NS}/worldgen/biome/midnight_forest.json', biome_copy(
        'dark_forest', sky='#000000', fog='#000000', music=silent))
    put(f'data/{NS}/worldgen/biome/rainbow_forest.json', biome_copy(
        'flower_forest', sky='#a6e8ff', effects={'grass_color': '#5cff7a', 'foliage_color': '#ff5ad1'}))
    put(f'data/{NS}/worldgen/biome/ravager_desert.json', biome_copy(
        'desert', sky='#e8c07a', fog='#d9b06a',
        extra_monsters=[('minecraft:ravager', 1, 1, 12), ('minecraft:pillager', 1, 3, 20)]))
    put(f'data/{NS}/worldgen/biome/spikes.json', biome_copy('plains'))
    put(f'data/{NS}/worldgen/biome/sand.json', biome_copy('desert', sky='#f3dca0'))
    put(f'data/{NS}/worldgen/biome/fabric.json', biome_copy(
        'plains', sky='#000000', fog='#000000', music=silent, no_features=True,
        particles=('minecraft:ash', 0.03)))
    put(f'data/{NS}/worldgen/biome/decay.json', biome_copy(
        'plains', sky='#8e8a80', fog='#8a8378', particles=('minecraft:white_ash', 0.01),
        effects={'grass_color': '#7d7a5a', 'foliage_color': '#6f6b4c'}))
    put(f'data/{NS}/worldgen/biome/furtherlands.json', biome_copy(
        'plains', sky='#5d6f8f', fog='#7385a3', effects={'grass_color': '#5f9a6a', 'foliage_color': '#4e8a5c'}))
    put(f'data/{NS}/worldgen/biome/voidlands.json', biome_copy(
        'plains', sky='#05040a', fog='#0b0912', particles=('minecraft:reverse_portal', 0.004),
        effects={'grass_color': '#3c3550', 'foliage_color': '#322b46'}))


ZONE_BIOME = {'floating': 'minecraft:cherry_grove', 'chunks': 'minecraft:meadow'}
CLASSIC_BIOMES = ['snowy_plains', 'snowy_taiga', 'plains', 'taiga', 'forest', 'dark_forest', 'savanna',
                  'birch_forest', 'desert', 'badlands', 'jungle']


def farlands():
    """The Farlands: the classic walls around the centre, then the strange lands behind them - the Flowery and Red
    Plains, the Wavy Lands, the Midnight and Rainbow Forests, the Ravager Desert - then the Far Lands breaking
    apart: Spikes, Floating islands, Sand, Chunks, the Fabric, Decay, the Furtherlands and finally the Void.
    Neighbouring zones blend into each other over about 50 blocks."""
    r = 'farlands'
    s = rewire('overworld', r)
    reshape_continents(r, 0.6, 0.35)
    s['sea_level'] = -64  # no sea level: the void zones stay empty below y 63 instead of filling with water
    no_aquifers(s)        # and no underground water levels either (they would flood the canyons and the void)
    terrain = zone_terrain(r, s)

    put(df_file(r, 'terrain'), zone_blend(r, FARLANDS_RINGS, [terrain[z] for z in FARLANDS_ZONES]))
    s['noise_router']['final_density'] = with_beardifier(df(r, 'terrain'))
    put(df_file(r, 'ring'), zone_select(r, FARLANDS_RINGS, [zone_value(k) for k in range(len(FARLANDS_ZONES))]))
    s['noise_router']['ridges'] = df(r, 'ring')  # the biome source reads the zone through the weirdness slot

    def on_biome(biome, rule):
        return cond({'type': 'minecraft:biome', 'biome_is': f'{NS}:{biome}'}, rule)

    # rainbow stripes on the forest floor, with grass between them so the trees still grow
    stripes = []
    lo = -0.9
    for c in ['red', 'orange', 'yellow', 'lime', 'light_blue', 'blue', 'purple']:
        stripes.append(cond(surface_noise(lo, lo + 0.12), block(f'minecraft:{c}_concrete')))
        lo += 0.26
    s.pop('material_rule', None)
    s.pop('surface_rule', None)
    set_surface(s, r, seq(
        bedrock_floor(),
        on_biome('fabric', block('minecraft:black_concrete')),
        on_biome('red_plains', seq(cond(on_floor(), block('minecraft:crimson_nylium')),
                                   cond(under_floor(), block('minecraft:netherrack')))),
        on_biome('rainbow_forest', cond(on_floor(), seq(*stripes))),
        on_biome('ravager_desert', seq(cond(on_floor(), block('minecraft:sand')),
                                       cond(under_floor(), block('minecraft:sandstone')))),
        on_biome('sand', seq(cond(on_floor(), block('minecraft:sand')),
                             cond(under_floor(), block('minecraft:sandstone')))),
        overworld_rule()))
    # the classic zone's biomes as a tag (the plugin and the test use them to find the classic Far Lands)
    put(f'data/{NS}/tags/worldgen/biome/classic_farlands.json',
        {'values': [f'minecraft:{b}' for b in CLASSIC_BIOMES]})
    put(f'data/{NS}/worldgen/noise_settings/{r}.json', s)

    zone_biomes()
    # the classic zone keeps the vanilla variety: a grid of temperature x humidity
    biomes = []
    v0 = zone_value(0)
    grid = [((-2.0, -0.45), [((-2.0, 0.0), 'minecraft:snowy_plains'), ((0.0, 2.0), 'minecraft:snowy_taiga')]),
            ((-0.45, -0.15), [((-2.0, 0.0), 'minecraft:plains'), ((0.0, 2.0), 'minecraft:taiga')]),
            ((-0.15, 0.2), [((-2.0, -0.1), 'minecraft:plains'), ((-0.1, 0.3), 'minecraft:forest'),
                            ((0.3, 2.0), 'minecraft:dark_forest')]),
            ((0.2, 0.55), [((-2.0, 0.0), 'minecraft:savanna'), ((0.0, 2.0), 'minecraft:birch_forest')]),
            ((0.55, 2.0), [((-2.0, 0.0), 'minecraft:desert'), ((0.0, 0.3), 'minecraft:badlands'),
                           ((0.3, 2.0), 'minecraft:jungle')])]
    for t, hs in grid:
        for h, b in hs:
            biomes.append(entry(b, v0, temperature=t, humidity=h))
    for k, z in enumerate(FARLANDS_ZONES[1:], start=1):
        biomes.append(entry(ZONE_BIOME.get(z, f'{NS}:{z}'), zone_value(k)))
    dimension(r, f'{NS}:{r}', {'type': 'minecraft:multi_noise', 'biomes': biomes})


def great_sea():
    """The Great Sea: an endless ocean. The continents are pushed under water, only their highest parts stay
    above it as islands and archipelagos; most of the sea is deep ocean with monuments and shipwrecks."""
    r = 'great_sea'
    s = rewire('overworld', r)
    reshape_continents(r, 0.6, -0.45)
    put(f'data/{NS}/worldgen/noise_settings/{r}.json', s)
    dimension(r, f'{NS}:{r}', multi_noise_overworld())


def amplified():
    """The Amplified: vanilla's amplified terrain - mountains that reach the build limit, deep valleys."""
    r = 'amplified'
    s = rewire('amplified', r)
    reshape_continents(r, 0.5, 0.45)  # the mountains are the point: no oceans, only lakes and rivers
    reshape(r, 'overworld/erosion', 0.6, -0.35)  # low erosion = mountains; flat lowlands become rare
    put(f'data/{NS}/worldgen/noise_settings/{r}.json', s)
    dimension(r, f'{NS}:{r}', multi_noise_overworld())


def mist():
    """The Mist: frozen land under a fog so thick you see 36 blocks. Only snowy biomes - snowy plains and taiga,
    ice spikes, groves, frozen peaks and frozen seas - and it never stops snowing (the plugin makes it snow)."""
    r = 'mist'
    s = rewire('overworld', r)
    reshape_continents(r, 0.7, 0.25)  # mostly land, a few frozen seas
    put(f'data/{NS}/worldgen/noise_settings/{r}.json', s)

    t = overworld_type()
    t['attributes']['minecraft:visual/fog_start_distance'] = 0.0
    t['attributes']['minecraft:visual/fog_end_distance'] = 36.0
    t['attributes']['minecraft:visual/fog_color'] = '#cdd5de'
    t['attributes']['minecraft:visual/cloud_color'] = '#ccd8dde3'
    put(f'data/{NS}/dimension_type/{r}.json', t)
    land = (-0.19, 2.0)
    dimension(r, f'{NS}:{r}', {'type': 'minecraft:multi_noise', 'biomes': [
        entry('minecraft:deep_frozen_ocean', continentalness=(-2.0, -0.455)),
        entry('minecraft:frozen_ocean', continentalness=(-0.455, -0.19)),
        entry('minecraft:frozen_peaks', continentalness=land, erosion=(-2.0, -0.6)),
        entry('minecraft:snowy_slopes', continentalness=land, erosion=(-0.6, -0.35)),
        entry('minecraft:grove', continentalness=land, erosion=(-0.35, -0.2)),
        entry('minecraft:ice_spikes', continentalness=land, erosion=(-0.2, 2.0), humidity=(-2.0, -0.35)),
        entry('minecraft:snowy_plains', continentalness=land, erosion=(-0.2, 2.0), humidity=(-0.35, 0.1)),
        entry('minecraft:snowy_taiga', continentalness=land, erosion=(-0.2, 2.0), humidity=(0.1, 2.0)),
    ]}, type_id=f'{NS}:{r}')


def underworld():
    """The Underworld: a closed world of huge deepslate caverns under a bedrock roof. Lava seas, sculk on the
    floors, no sky and no daylight - wherever there is no torch, monsters spawn."""
    r = 'underworld'
    put(df_file(r, 'base_3d_noise'), {'type': 'minecraft:old_blended_noise', 'smear_scale_multiplier': 8.0,
                                      'xz_factor': 90.0, 'xz_scale': 0.3, 'y_factor': 70.0, 'y_scale': 0.375})
    # caverns, a solid floor fading in below y 40 and a solid roof above y 216
    caves = mx(df(r, 'base_3d_noise'), gradient(0, 2.5, 40, -1.5), gradient(216, -1.5, 256, 2.5))
    put(df_file(r, 'final_density'), with_beardifier(interp(caves)))
    put(f'data/{NS}/worldgen/noise/{r}/temperature.json', vload('worldgen', 'noise', 'nether', 'temperature.json'))
    put(f'data/{NS}/worldgen/noise/{r}/vegetation.json', vload('worldgen', 'noise', 'nether', 'vegetation.json'))
    s = vload('worldgen', 'noise_settings', 'nether.json')
    s.pop('material_rule', None)
    s.pop('surface_rule', None)
    s['noise_router']['final_density'] = df(r, 'final_density')
    s['noise_router']['temperature'] = noise(f'{NS}:{r}/temperature', 0.25, 0.0)
    s['noise_router']['vegetation'] = noise(f'{NS}:{r}/vegetation', 0.25, 0.0)
    if 'debug_functions' in s:
        s['debug_functions'] = [{'function': df(r, 'final_density'), 'label': 'N'}]
    s['default_block'] = 'minecraft:deepslate' if new_format() else {'Name': 'minecraft:deepslate'}
    s['default_fluid'] = 'minecraft:lava' if new_format() else {'Name': 'minecraft:lava', 'Properties': {'level': '0'}}
    s['legacy_random_source'] = False
    s['noise']['height'] = 256
    s['noise']['min_y'] = 0
    s['sea_level'] = 24
    s['spawn_target'] = []
    set_surface(s, r, seq(
        bedrock_floor(),
        bedrock_roof(),
        cond(on_floor(), seq(cond(surface_noise(0.25, 1.7976931348623157e308), block('minecraft:sculk')),
                             cond(surface_noise(-1.7976931348623157e308, -0.3), block('minecraft:tuff')))),
        cond(on_ceiling(), block('minecraft:blackstone'))))
    put(f'data/{NS}/worldgen/noise_settings/{r}.json', s)

    # features: no surface vegetation (it would land on the bedrock roof), sculk kept inside the world
    def capped_copy(name):
        placed = vload('worldgen', 'placed_feature', name + '.json')
        for p in placed['placement']:
            if p['type'] == 'minecraft:height_range':
                p['height']['max_inclusive'] = {'below_top': 6}
        put(f'data/{NS}/worldgen/placed_feature/{r}/{name}.json', placed)
        return f'{NS}:{r}/{name}'
    ores = ['minecraft:ore_tuff', 'minecraft:ore_coal_upper', 'minecraft:ore_coal_lower', 'minecraft:ore_iron_upper',
            'minecraft:ore_iron_middle', 'minecraft:ore_iron_small', 'minecraft:ore_gold', 'minecraft:ore_gold_lower',
            'minecraft:ore_redstone', 'minecraft:ore_redstone_lower', 'minecraft:ore_diamond',
            'minecraft:ore_diamond_medium', 'minecraft:ore_diamond_large', 'minecraft:ore_diamond_buried',
            'minecraft:ore_lapis', 'minecraft:ore_lapis_buried', 'minecraft:ore_copper']
    sculk = [capped_copy('sculk_vein')]
    if new_format():
        # on 26.2 Paper reports the sculk patches (catalysts, sensors) as unsafe reads into the next chunks -
        # the vanilla deep dark does it too, but with patches all over the Underworld the log would fill up
        sculk.append(capped_copy('sculk_patch_deep_dark'))
    biome = copy.deepcopy(vload('worldgen', 'biome', 'plains.json'))
    only_monsters_and_bats(biome)
    add_monsters(biome, [('minecraft:wither_skeleton', 2, 2, 15)])
    a = biome['attributes']
    a.pop('minecraft:visual/sky_color', None)
    a['minecraft:audio/background_music'] = {'default': {'max_delay': 24000, 'min_delay': 12000,
                                                         'sound': 'minecraft:music.overworld.deep_dark'}}
    a['minecraft:visual/fog_color'] = '#1d1024'
    a['minecraft:visual/ambient_particles'] = particles_attr('minecraft:ash', 0.02)
    biome['carvers'] = ['minecraft:cave', 'minecraft:cave_extra_underground']
    biome['downfall'] = 0.0
    biome['effects'] = {'water_color': '#3f2a52'}
    biome['features'] = [[], [], ['minecraft:amethyst_geode'], ['minecraft:monster_room'], [], [], ores,
                         sculk, [],
                         ['minecraft:glow_lichen'], []]
    biome['has_precipitation'] = False
    biome['temperature'] = 0.9
    put(f'data/{NS}/worldgen/biome/underworld.json', biome)

    t = vload('dimension_type', 'the_nether.json')
    t['coordinate_scale'] = 1.0
    t['height'] = 256
    t['logical_height'] = 256
    t['min_y'] = 0
    t['infiniburn'] = '#minecraft:infiniburn_overworld'
    # torches keep monsters away like in the overworld (in the nether any light level 7 spot spawns them)
    ow = overworld_type()
    t['monster_spawn_block_light_limit'] = ow['monster_spawn_block_light_limit']
    t['monster_spawn_light_level'] = ow['monster_spawn_light_level']
    t.pop('cardinal_light', None)  # the nether's own side shading; the default is the overworld's
    a = t['attributes']
    for k in ('minecraft:gameplay/piglins_zombify', 'minecraft:gameplay/water_evaporates', 'minecraft:gameplay/fast_lava'):
        a.pop(k, None)
    a['minecraft:visual/fog_start_distance'] = 8.0
    a['minecraft:visual/fog_end_distance'] = 80.0
    a['minecraft:visual/ambient_light_color'] = '#1a1420'
    put(f'data/{NS}/dimension_type/{r}.json', t)
    dimension(r, f'{NS}:{r}', {'type': 'minecraft:fixed', 'biome': f'{NS}:underworld'}, type_id=f'{NS}:{r}')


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

def generate(vanilla_dir):
    global VANILLA, V, PACK, files
    with open(os.path.join(vanilla_dir, 'version.json')) as f:
        info = json.load(f)
    V = '.'.join(info['id'].split('.')[:2])
    PACK = (info['data_pack_version'], info.get('data_pack_version_minor', 0))
    VANILLA = os.path.join(vanilla_dir, 'data', 'minecraft')
    files = {}
    for realm in (farlands, great_sea, amplified, mist, underworld):
        realm()
    sort_features(feature_order())
    put('pack.mcmeta', {'pack': {'description': f'Realmshift: the realms ({V})', 'pack_format': PACK[0],
                                 'min_format': [PACK[0], PACK[1]], 'max_format': [PACK[0], PACK[1]]}})
    out = os.path.join(OUT_ROOT, V)
    if os.path.isdir(out):
        shutil.rmtree(out)
    for path, data in sorted(files.items()):
        target = os.path.join(out, path)
        os.makedirs(os.path.dirname(target), exist_ok=True)
        with open(target, 'w') as f:
            json.dump(data, f, indent=2)
            f.write('\n')
    print(f'{V}: {len(files)} files written to {os.path.relpath(out, ROOT)}')


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    if os.path.isdir(OUT_ROOT):
        shutil.rmtree(OUT_ROOT)
    for d in sys.argv[1:]:
        generate(d)


if __name__ == '__main__':
    main()
