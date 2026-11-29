#!/usr/bin/env python3
"""Generates the Realmshift datapack (src/main/resources/datapack) from the vanilla 26.3 data.

Usage: python3 tools/gen_datapack.py <vanilla-data-dir>
  <vanilla-data-dir> is a checkout of misode/mcmeta at the tag 26.3-data-json (the folder that holds data/).

Every realm gets its own copy of the vanilla terrain functions under its own names. Minecraft seeds each noise
from its name, so a realm built on the overworld's terrain still gets terrain of its own, not a copy of the
main world. On top of that copy each realm changes what makes it different (the Great Sea's lowered continents,
the Farlands' walls, ...).
"""
import copy
import json
import os
import shutil
import sys

NS = 'realmshift'
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, 'src', 'main', 'resources', 'datapack')
PACK_FORMAT = 121  # 26.3

VANILLA = None     # data/minecraft of the vanilla data
files = {}         # path in the pack -> JSON


def vload(*parts):
    with open(os.path.join(VANILLA, *parts)) as f:
        return json.load(f)


def vexists(*parts):
    return os.path.isfile(os.path.join(VANILLA, *parts))


def put(path, data):
    files[path] = data


def df_path(ident):
    """'minecraft:overworld/depth' -> the vanilla file of that density function, or None."""
    if not isinstance(ident, str) or not ident.startswith('minecraft:'):
        return None
    p = ident[len('minecraft:'):]
    return p if vexists('worldgen', 'density_function', p + '.json') else None


def rewire(settings_name, realm):
    """A copy of a vanilla noise settings file whose density functions and noises are all the realm's own.

    Returns the settings JSON. Every density function it reaches is copied to realmshift:<realm>/<path>,
    every noise to realmshift:<realm>/<name>. Material rules stay vanilla (they only decide the blocks)."""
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
        put(f'data/{NS}/worldgen/density_function/{realm}/{p}.json', walk(vload('worldgen', 'density_function', p + '.json')))

    settings = vload('worldgen', 'noise_settings', settings_name + '.json')
    material = settings.pop('material_rule')
    out = walk(settings)
    out['material_rule'] = material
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
    assert original['type'] == 'minecraft:cache', original
    files[f] = {
        'type': 'minecraft:cache',
        'input': {
            'type': 'minecraft:add',
            'left': {'type': 'minecraft:mul', 'left': original['input'], 'right': scale},
            'right': shift,
        },
    }


def noise_def(base_octave, amplitudes, base_amplitude=1.0):
    return {'amplitude_modifiers': amplitudes, 'base_amplitude': base_amplitude,
            'base_octave': base_octave, 'octave_count': len(amplitudes)}


def gradient(y0, v0, y1, v1):
    return {'type': 'minecraft:gradient', 'axis': 'y', 'from_coordinate': y0, 'from_value': v0,
            'to_coordinate': y1, 'to_value': v1}


def noise(ident, xz, y):
    return {'type': 'minecraft:noise', 'noise': ident, 'xz_scale': xz, 'y_scale': y}


def overworld_type():
    return vload('dimension_type', 'overworld.json')


# ---------------------------------------------------------------- terrain building blocks

def mx(*fs):
    out = fs[0]
    for f in fs[1:]:
        out = {'type': 'minecraft:max', 'left': out, 'right': f}
    return out


def mn(*fs):
    out = fs[0]
    for f in fs[1:]:
        out = {'type': 'minecraft:min', 'left': out, 'right': f}
    return out


def sub(a, b):
    return {'type': 'minecraft:sub', 'left': a, 'right': b}


def mul(a, b):
    return {'type': 'minecraft:mul', 'left': a, 'right': b}


def add(a, b):
    return {'type': 'minecraft:add', 'left': a, 'right': b}


def interp(f):
    return {'type': 'minecraft:interpolated', 'cell_size_xz': 4, 'cell_size_y': 8, 'input': f}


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


def distance_2d():
    """Distance from 0,0 in blocks, ignoring the height."""
    return {'type': 'minecraft:cache', 'input': {
        'type': 'minecraft:slice', 'axis': 'y', 'coordinate': 0,
        'input': {'type': 'minecraft:distance_to_point', 'metric': 'euclidean', 'point': [0, 0, 0]}}}


def zone_select(thresholds, functions):
    """One function per ring around 0,0: functions[0] inside thresholds[0], functions[1] up to thresholds[1], ..."""
    assert len(functions) == len(thresholds) + 1
    return {'type': 'minecraft:interval_select', 'input': distance_2d(), 'thresholds': thresholds,
            'functions': functions}


def zone_value(k):
    """The value the biome source sees for ring k (through the router's weirdness slot)."""
    return round(-0.9 + 0.2 * k, 4)


def entry(biome, w=None, temperature=(-2.0, 2.0), humidity=(-2.0, 2.0), continentalness=(-2.0, 2.0),
          erosion=(-2.0, 2.0)):
    return {'biome': biome, 'parameters': {
        'temperature': list(temperature), 'humidity': list(humidity), 'continentalness': list(continentalness),
        'erosion': list(erosion), 'weirdness': [w, w] if w is not None else [-2.0, 2.0], 'depth': 0.0,
        'offset': 0.0}}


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
        a['minecraft:visual/ambient_particles'] = {'argument': [{'particle': {'type': particles[0]},
                                                                 'probability': particles[1]}], 'modifier': 'append'}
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
        spawns = a.setdefault('minecraft:gameplay/natural_mob_spawns',
                              {'argument': {'spawn_costs': {}, 'spawns_by_category': {}}, 'modifier': 'overlay'})
        spawns['argument']['spawns_by_category'].setdefault('monster', []).extend(extra_monsters)
    return b


def without_beardifier(realm):
    """The realm's copy of the overworld terrain, without the structure smoothing (added once at the end)."""
    f = files[df_file(realm, 'overworld/final_density')]
    assert f['type'] == 'minecraft:add' and f['right'] == {'type': 'minecraft:beardifier'}, f
    return f['left']


def dimension(realm, settings, biome_source, type_id='minecraft:overworld'):
    put(f'data/{NS}/dimension/{realm}.json', {
        'type': type_id,
        'generator': {'type': 'minecraft:noise', 'settings': settings, 'biome_source': biome_source}})


# ---------------------------------------------------------------- the realms

FARLANDS_RINGS = [1500, 2500, 3500, 4500, 5500, 6500, 7500]


def walls(r):
    """Long thin walls and towers from the ground to y 300, with horizontal gaps: the classic Far Lands."""
    walls_a = new_noise(r, 'walls', -8, (1.0, 0.6, 0.3))
    walls_b = new_noise(r, 'walls_b', -7, (1.0, 0.5))
    region = new_noise(r, 'region', -10, (1.0, 0.5))
    gaps_n = new_noise(r, 'gaps', -5)
    pillars = new_noise(r, 'pillars', -4, (1.0, 0.4))
    ridge = mx(sub(0.05, {'type': 'minecraft:abs', 'input': noise(walls_a, 1.0, 0.0)}),
               sub(0.04, {'type': 'minecraft:abs', 'input': noise(walls_b, 1.0, 0.0)}))
    gated = {'type': 'minecraft:range_choice', 'input': noise(region, 1.0, 0.0),
             'min_inclusive': -0.15, 'max_exclusive': 1000000.0, 'when_in_range': ridge, 'when_out_of_range': -1.0}
    shape = mx(gated, sub(noise(pillars, 1.0, 0.0), 0.5))
    gaps = mul(0.9, mx(0.0, sub(noise(gaps_n, 0.35, 4.0), 0.18)))
    put(df_file(r, 'walls'), interp(mn(sub(shape, gaps), gradient(270, 0.5, 310, -1.0))))
    return df(r, 'walls')


def farlands():
    """The Farlands, in rings that get stranger the further you go from the centre:
    0-1500 the classic walls, then Spikes, Floating (cherry), Sand, Chunks, Decay, Furtherlands and the Void."""
    r = 'farlands'
    s = rewire('overworld', r)
    reshape_continents(r, 0.6, 0.35)
    s['sea_level'] = -64  # no sea level: the void rings stay empty below y 63 instead of filling with water
    s.pop('aquifers')  # and no underground water levels either (they would flood the canyons and the void)
    w = walls(r)

    normal = mx(without_beardifier(r), w)

    spike_n = new_noise(r, 'spikes', -4, (1.0, 0.5))
    spikes = interp(mx(heightmap(r, 'spikes_ground', 68, 6),
                       sub(noise(spike_n, 1.0, 0.0), gradient(68, 0.28, 300, 0.95))))

    isl_n = new_noise(r, 'islands', -6)
    floating = interp(mx(heightmap(r, 'floating_ground', 60, 10),
                         mn(sub(noise(isl_n, 1.0, 2.5), 0.3), band(120, 220, 25))))

    sand = mx(heightmap(r, 'sand_ground', 66, 12, -6), w)

    col_n = new_noise(r, 'chunk_columns', -4, (1.0,))
    chunks = mx(heightmap(r, 'chunk_floor', 24, 4),
                mn(heightmap(r, 'chunk_heights', 110, 60, -6), mul(sub(noise(col_n, 1.0, 0.0), -0.1), 3.0)))

    holes_n = new_noise(r, 'decay_holes', -5, (1.0, 0.6, 0.3))
    decay = interp(sub(heightmap(r, 'decay_ground', 90, 30), mul(mx(0.0, sub(noise(holes_n, 1.0, 1.0), -0.1)), 3.0)))

    fcol_n = new_noise(r, 'further_columns', -5, (1.0, 0.5))
    fisl_n = new_noise(r, 'further_islands', -5)
    further = interp(mx(heightmap(r, 'further_floor', 8, 6),
                        mn(heightmap(r, 'further_heights', 150, 70, -6), mul(sub(noise(fcol_n, 1.0, 0.0), 0.15), 3.0)),
                        mn(sub(noise(fisl_n, 1.0, 1.5), 0.55), band(130, 250, 20))))

    void_n = new_noise(r, 'void_islands', -6)
    void = interp(mn(sub(noise(void_n, 1.0, 2.0), 0.62), band(60, 180, 20)))

    put(df_file(r, 'terrain'), zone_select(FARLANDS_RINGS,
                                           [normal, spikes, floating, sand, chunks, decay, further, void]))
    s['noise_router']['final_density'] = add(df(r, 'terrain'), {'type': 'minecraft:beardifier'})
    put(df_file(r, 'ring'), zone_select(FARLANDS_RINGS, [zone_value(k) for k in range(8)]))
    s['noise_router']['ridges'] = df(r, 'ring')  # the biome source reads the ring through the weirdness slot
    put(f'data/{NS}/worldgen/noise_settings/{r}.json', s)

    put(f'data/{NS}/worldgen/biome/decay.json', biome_copy(
        'plains', sky='#8e8a80', fog='#8a8378', particles=('minecraft:white_ash', 0.01),
        effects={'grass_color': '#7d7a5a', 'foliage_color': '#6f6b4c'}))
    put(f'data/{NS}/worldgen/biome/furtherlands.json', biome_copy(
        'plains', sky='#5d6f8f', fog='#7385a3', effects={'grass_color': '#5f9a6a', 'foliage_color': '#4e8a5c'}))
    put(f'data/{NS}/worldgen/biome/voidlands.json', biome_copy(
        'plains', sky='#05040a', fog='#0b0912', particles=('minecraft:reverse_portal', 0.004),
        effects={'grass_color': '#3c3550', 'foliage_color': '#322b46'}))
    # the first ring keeps the vanilla variety: a grid of temperature x humidity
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
    for k, b in enumerate(['minecraft:plains', 'minecraft:cherry_grove', 'minecraft:desert', 'minecraft:meadow',
                           f'{NS}:decay', f'{NS}:furtherlands', f'{NS}:voidlands'], start=1):
        biomes.append(entry(b, zone_value(k)))
    dimension(r, f'{NS}:{r}', {'type': 'minecraft:multi_noise', 'biomes': biomes})


SPOKELANDS_RINGS = [1200, 2200, 3200, 4200, 5200, 6200]
SPOKELANDS_BIOMES = ['flowery_plains', 'red_plains', 'wavy_lands', 'midnight_forest', 'fabric', 'rainbow_forest',
                     'ravager_desert']


def spokelands():
    """The Spokelands, in bands from the centre: the Flowery Plains, the Red Plains, the Wavy Lands, the Midnight
    Forest, the Fabric, the Rainbow Forest and the Ravager Desert."""
    r = 'spokelands'
    s = rewire('overworld', r)
    s['sea_level'] = -64
    s.pop('aquifers')

    flowery = heightmap(r, 'flowery_ground', 72, 5)
    red = heightmap(r, 'red_ground', 70, 8)
    ribbons = []
    for k in range(4):
        n = new_noise(r, f'wave_{k}', -5, (1.0, 0.3))
        height = add(mul(noise(n, 1.0, 0.0), 28.0), 90.0 + 38 * k)
        ribbons.append(mul(sub(3.0, {'type': 'minecraft:abs', 'input': sub(y_value(), height)}), 0.05))
    wavy = mx(heightmap(r, 'wavy_ground', 48, 4), *ribbons)
    midnight = heightmap(r, 'midnight_ground', 76, 14, -6)
    fa = new_noise(r, 'fiber_a', -5, (1.0,))
    fb = new_noise(r, 'fiber_b', -5, (1.0,))
    fibers = mn(sub(0.14, add({'type': 'minecraft:abs', 'input': noise(fa, 1.0, 1.0)},
                              {'type': 'minecraft:abs', 'input': noise(fb, 1.0, 1.0)})), band(45, 240, 15))
    fabric = interp(mx(heightmap(r, 'fabric_floor', 34, 2), fibers))
    rainbow = heightmap(r, 'rainbow_ground', 74, 12, -6)
    ravager = heightmap(r, 'ravager_dunes', 66, 7, -6)

    put(df_file(r, 'terrain'), zone_select(SPOKELANDS_RINGS,
                                           [flowery, red, wavy, midnight, fabric, rainbow, ravager]))
    s['noise_router']['final_density'] = add(df(r, 'terrain'), {'type': 'minecraft:beardifier'})
    put(df_file(r, 'ring'), zone_select(SPOKELANDS_RINGS, [zone_value(k) for k in range(7)]))
    s['noise_router']['ridges'] = df(r, 'ring')
    s['material_rule'] = f'{NS}:{r}'
    put(f'data/{NS}/worldgen/noise_settings/{r}.json', s)

    def on_biome(biome, rule):
        return {'type': 'minecraft:condition', 'if_true': {'type': 'minecraft:biome', 'biome_is': f'{NS}:{biome}'},
                'then_run': rule}

    def block(b):
        return {'type': 'minecraft:block', 'result_state': b}

    def cond(c, rule):
        return {'type': 'minecraft:condition', 'if_true': c, 'then_run': rule}

    def surface_noise(lo, hi):
        return {'type': 'minecraft:noise_threshold', 'noise': 'minecraft:surface', 'min_threshold': lo,
                'max_threshold': hi}

    # rainbow stripes on the forest floor, with grass between them so the trees still grow
    colours = ['red', 'orange', 'yellow', 'lime', 'light_blue', 'blue', 'purple']
    stripes = []
    lo = -0.9
    for c in colours:
        stripes.append(cond(surface_noise(lo, lo + 0.12), block(f'minecraft:{c}_concrete')))
        lo += 0.26
    put(f'data/{NS}/worldgen/material_rule/{r}.json', {'type': 'minecraft:sequence', 'sequence': [
        'minecraft:bedrock_floor',
        on_biome('fabric', block('minecraft:black_concrete')),
        on_biome('red_plains', {'type': 'minecraft:sequence', 'sequence': [
            cond('minecraft:on_floor', block('minecraft:crimson_nylium')),
            cond('minecraft:under_floor', block('minecraft:netherrack'))]}),
        on_biome('rainbow_forest', cond('minecraft:on_floor', {'type': 'minecraft:sequence', 'sequence': stripes})),
        on_biome('ravager_desert', {'type': 'minecraft:sequence', 'sequence': [
            cond('minecraft:on_floor', block('minecraft:sand')),
            cond('minecraft:under_floor', block('minecraft:sandstone'))]}),
        'minecraft:overworld',
    ]})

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
    put(f'data/{NS}/worldgen/biome/fabric.json', biome_copy(
        'plains', sky='#000000', fog='#000000', music=silent, no_features=True,
        particles=('minecraft:ash', 0.03)))
    put(f'data/{NS}/worldgen/biome/rainbow_forest.json', biome_copy(
        'flower_forest', sky='#a6e8ff', effects={'grass_color': '#5cff7a', 'foliage_color': '#ff5ad1'}))
    put(f'data/{NS}/worldgen/biome/ravager_desert.json', biome_copy(
        'desert', sky='#e8c07a', fog='#d9b06a',
        extra_monsters=[{'type': 'minecraft:ravager', 'count': 1, 'weight': 12},
                        {'type': 'minecraft:pillager', 'count': {'type': 'minecraft:uniform', 'min_inclusive': 1,
                                                                 'max_inclusive': 3}, 'weight': 20}]))
    dimension(r, f'{NS}:{r}', {'type': 'minecraft:multi_noise', 'biomes': [
        entry(f'{NS}:{b}', zone_value(k)) for k, b in enumerate(SPOKELANDS_BIOMES)]})


def great_sea():
    """The Great Sea: an endless ocean. The continents are pushed under water, only their highest parts stay
    above it as islands and archipelagos; most of the sea is deep ocean with monuments and shipwrecks."""
    r = 'great_sea'
    s = rewire('overworld', r)
    reshape_continents(r, 0.6, -0.45)
    put(f'data/{NS}/worldgen/noise_settings/{r}.json', s)
    put(f'data/{NS}/dimension/{r}.json', {
        'type': 'minecraft:overworld',
        'generator': {'type': 'minecraft:noise', 'settings': f'{NS}:{r}',
                      'biome_source': {'type': 'minecraft:multi_noise', 'preset': 'minecraft:overworld'}}})


def amplified():
    """The Amplified: vanilla's amplified terrain - mountains that reach the build limit, deep valleys."""
    r = 'amplified'
    s = rewire('amplified', r)
    reshape_continents(r, 0.5, 0.45)  # the mountains are the point: no oceans, only lakes and rivers
    reshape(r, 'overworld/erosion', 0.6, -0.35)  # low erosion = mountains; flat lowlands become rare
    put(f'data/{NS}/worldgen/noise_settings/{r}.json', s)
    put(f'data/{NS}/dimension/{r}.json', {
        'type': 'minecraft:overworld',
        'generator': {'type': 'minecraft:noise', 'settings': f'{NS}:{r}',
                      'biome_source': {'type': 'minecraft:multi_noise', 'preset': 'minecraft:overworld'}}})


def mist():
    """The Mist: frozen land under a fog so thick you see 36 blocks. Only snowy biomes - snowy plains and taiga,
    ice spikes, groves, frozen peaks and frozen seas - and it never stops snowing (the plugin keeps the storm)."""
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
    nether = vload('worldgen', 'noise_settings', 'nether.json')
    shape = {'type': 'minecraft:old_blended_noise', 'smear_scale_multiplier': 8.0, 'xz_factor': 90.0,
             'xz_scale': 0.3, 'y_factor': 70.0, 'y_scale': 0.375}
    put(df_file(r, 'base_3d_noise'), shape)
    density = {
        'type': 'minecraft:add',
        'left': {'type': 'minecraft:squeeze', 'input': {
            'type': 'minecraft:interpolated', 'cell_size_xz': 4, 'cell_size_y': 8, 'input': {
                'type': 'minecraft:mul',
                'left': {'type': 'minecraft:blend_density', 'input': {
                    'type': 'minecraft:lerp', 'alpha': gradient(-8, 0.0, 40, 1.0), 'first': 2.5,
                    'second': {'type': 'minecraft:lerp', 'alpha': gradient(200, 1.0, 256, 0.0), 'first': 0.9375,
                               'second': df(r, 'base_3d_noise')}}},
                'right': 0.64}}},
        'right': {'type': 'minecraft:beardifier'}}
    put(df_file(r, 'final_density'), density)
    put(f'data/{NS}/worldgen/noise/{r}/temperature.json', vload('worldgen', 'noise', 'nether', 'temperature.json'))
    put(f'data/{NS}/worldgen/noise/{r}/vegetation.json', vload('worldgen', 'noise', 'nether', 'vegetation.json'))
    router = dict(nether['noise_router'])
    router['final_density'] = df(r, 'final_density')
    router['temperature'] = noise(f'{NS}:{r}/temperature', 0.25, 0.0)
    router['vegetation'] = noise(f'{NS}:{r}/vegetation', 0.25, 0.0)
    put(f'data/{NS}/worldgen/noise_settings/{r}.json', {
        'debug_functions': [{'function': df(r, 'final_density'), 'label': 'N'}],
        'default_block': 'minecraft:deepslate',
        'default_fluid': 'minecraft:lava',
        'disable_mob_generation': False,
        'legacy_random_source': False,
        'material_rule': f'{NS}:{r}',
        'noise': {'height': 256, 'min_y': 0},
        'noise_router': router,
        'sea_level': 24,
        'spawn_target': [],
    })
    put(f'data/{NS}/worldgen/material_rule/{r}.json', {
        'type': 'minecraft:sequence',
        'sequence': [
            'minecraft:bedrock_floor',
            'minecraft:bedrock_roof',
            {'type': 'minecraft:condition', 'if_true': 'minecraft:on_floor', 'then_run': {
                'type': 'minecraft:sequence', 'sequence': [
                    {'type': 'minecraft:condition',
                     'if_true': {'type': 'minecraft:noise_threshold', 'noise': 'minecraft:surface',
                                 'min_threshold': 0.25, 'max_threshold': 1.7976931348623157e308},
                     'then_run': {'type': 'minecraft:block', 'result_state': 'minecraft:sculk'}},
                    {'type': 'minecraft:condition',
                     'if_true': {'type': 'minecraft:noise_threshold', 'noise': 'minecraft:surface',
                                 'min_threshold': -1.7976931348623157e308, 'max_threshold': -0.3},
                     'then_run': {'type': 'minecraft:block', 'result_state': 'minecraft:tuff'}},
                ]}},
            {'type': 'minecraft:condition', 'if_true': 'minecraft:on_ceiling', 'then_run': {
                'type': 'minecraft:block', 'result_state': 'minecraft:blackstone'}},
        ]})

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
    features = [[], [], ['minecraft:amethyst_geode'], ['minecraft:monster_room'], [], [], ores,
                [capped_copy('sculk_vein'), capped_copy('sculk_patch_deep_dark')], [], ['minecraft:glow_lichen'], []]
    plains = vload('worldgen', 'biome', 'plains.json')
    monsters = copy.deepcopy(plains['attributes']['minecraft:gameplay/natural_mob_spawns'])
    monsters['argument']['spawns_by_category'] = {
        'monster': plains['attributes']['minecraft:gameplay/natural_mob_spawns']['argument']['spawns_by_category']['monster']
        + [{'type': 'minecraft:wither_skeleton', 'count': 2, 'weight': 15}],
        'ambient': [{'type': 'minecraft:bat', 'count': 8, 'weight': 10}]}
    put(f'data/{NS}/worldgen/biome/underworld.json', {
        'attributes': {
            'minecraft:audio/background_music': {'default': {'max_delay': 24000, 'min_delay': 12000,
                                                             'sound': 'minecraft:music.overworld.deep_dark'}},
            'minecraft:gameplay/natural_mob_spawns': monsters,
            'minecraft:visual/fog_color': '#1d1024',
            'minecraft:visual/ambient_particles': {
                'argument': [{'particle': {'type': 'minecraft:ash'}, 'probability': 0.02}], 'modifier': 'append'},
        },
        'carvers': ['minecraft:cave', 'minecraft:cave_extra_underground'],
        'downfall': 0.0,
        'effects': {'water_color': '#3f2a52'},
        'features': features,
        'has_precipitation': False,
        'temperature': 0.9,
    })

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
    put(f'data/{NS}/dimension/{r}.json', {
        'type': f'{NS}:{r}',
        'generator': {'type': 'minecraft:noise', 'settings': f'{NS}:{r}',
                      'biome_source': {'type': 'minecraft:fixed', 'biome': f'{NS}:underworld'}}})


def feature_order():
    """One order of all features that every vanilla overworld biome (and the crimson forest) agrees with.
    Minecraft refuses a dimension whose biomes list the same features in different orders, so the biomes we
    make get their features sorted by this."""
    import glob
    edges = {}
    first_seen = {}
    names = sorted(glob.glob(os.path.join(VANILLA, 'worldgen', 'biome', '*.json')))
    for path in names:
        b = os.path.basename(path)[:-5]
        biome = vload('worldgen', 'biome', b + '.json')
        tags = vload('tags', 'worldgen', 'biome', 'is_overworld.json')['values'] if vexists(
            'tags', 'worldgen', 'biome', 'is_overworld.json') else []
        if b != 'crimson_forest' and f'minecraft:{b}' not in tags and not b.endswith('ocean') and b not in (
                'river', 'frozen_river', 'beach', 'snowy_beach', 'stony_shore', 'mushroom_fields'):
            continue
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
    import heapq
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
        if '/worldgen/biome/' not in path:
            continue
        for i, step in enumerate(data['features']):
            unique = list(dict.fromkeys(step))
            data['features'][i] = sorted(unique, key=lambda f: order.get((i, f), 10 ** 6 + unique.index(f)))


def main():
    global VANILLA
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    VANILLA = os.path.join(sys.argv[1], 'data', 'minecraft')
    for realm in (farlands, great_sea, amplified, mist, underworld, spokelands):
        realm()
    sort_features(feature_order())
    put('pack.mcmeta', {'pack': {'description': 'Realmshift: the realms', 'pack_format': PACK_FORMAT,
                                 'min_format': [PACK_FORMAT, 0], 'max_format': [PACK_FORMAT, 0]}})
    if os.path.isdir(OUT):
        shutil.rmtree(OUT)
    for path, data in sorted(files.items()):
        target = os.path.join(OUT, path)
        os.makedirs(os.path.dirname(target), exist_ok=True)
        with open(target, 'w') as f:
            json.dump(data, f, indent=2)
            f.write('\n')
    print(f'{len(files)} files written to {os.path.relpath(OUT, ROOT)}')


if __name__ == '__main__':
    main()
