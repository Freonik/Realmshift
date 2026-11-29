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


# ---------------------------------------------------------------- the realms

def farlands():
    """The Farlands: the overworld with colossal walls rising out of it - long winding cliffs from the ground to
    y 300, cut through by horizontal gaps, like the broken terrain at the edge of the old worlds."""
    r = 'farlands'
    s = rewire('overworld', r)
    reshape_continents(r, 0.6, 0.35)  # land between the walls, a few lakes
    put(f'data/{NS}/worldgen/noise/{r}/walls.json', noise_def(-8, [1.0, 0.6, 0.3]))
    put(f'data/{NS}/worldgen/noise/{r}/region.json', noise_def(-10, [1.0, 0.5]))
    put(f'data/{NS}/worldgen/noise/{r}/gaps.json', noise_def(-5, [1.0, 0.5, 0.25]))
    put(f'data/{NS}/worldgen/noise/{r}/pillars.json', noise_def(-4, [1.0, 0.4]))
    # thin bands along the zero line of a 2D noise = long winding walls, only where the region noise allows them
    put(f'data/{NS}/worldgen/noise/{r}/walls_b.json', noise_def(-7, [1.0, 0.5]))
    ridge_a = {'type': 'minecraft:sub', 'left': 0.05,
               'right': {'type': 'minecraft:abs', 'input': noise(f'{NS}:{r}/walls', 1.0, 0.0)}}
    ridge_b = {'type': 'minecraft:sub', 'left': 0.04,
               'right': {'type': 'minecraft:abs', 'input': noise(f'{NS}:{r}/walls_b', 1.0, 0.0)}}
    ridge = {'type': 'minecraft:max', 'left': ridge_a, 'right': ridge_b}
    gated = {'type': 'minecraft:range_choice', 'input': noise(f'{NS}:{r}/region', 1.0, 0.0),
             'min_inclusive': -0.15, 'max_exclusive': 1000000.0,
             'when_in_range': ridge, 'when_out_of_range': -1.0}
    # towers: tall square-ish pillars scattered between the walls
    towers = {'type': 'minecraft:sub', 'left': noise(f'{NS}:{r}/pillars', 1.0, 0.0), 'right': 0.5}
    shape = {'type': 'minecraft:max', 'left': gated, 'right': towers}
    # horizontal gaps through the walls: a 3D noise squashed flat, cut away where it peaks
    gaps = {'type': 'minecraft:mul', 'left': 0.9,
            'right': {'type': 'minecraft:max', 'left': 0.0,
                      'right': {'type': 'minecraft:sub', 'left': noise(f'{NS}:{r}/gaps', 0.35, 4.0), 'right': 0.18}}}
    walls = {'type': 'minecraft:sub', 'left': shape, 'right': gaps}
    # the walls fade out between y 270 and 310 and never reach into the bedrock floor
    capped = {'type': 'minecraft:min', 'left': walls, 'right': gradient(270, 0.5, 310, -1.0)}
    walls_df = {'type': 'minecraft:interpolated', 'cell_size_xz': 4, 'cell_size_y': 8, 'input': capped}
    put(df_file(r, 'walls'), walls_df)
    s['noise_router']['final_density'] = {'type': 'minecraft:max',
                                          'left': df(r, 'overworld/final_density'), 'right': df(r, 'walls')}
    put(f'data/{NS}/worldgen/noise_settings/{r}.json', s)
    put(f'data/{NS}/dimension/{r}.json', {
        'type': 'minecraft:overworld',
        'generator': {'type': 'minecraft:noise', 'settings': f'{NS}:{r}',
                      'biome_source': {'type': 'minecraft:multi_noise', 'preset': 'minecraft:overworld'}}})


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
    """The Mist: grey land under a fog so thick you see 40 blocks. One pale biome everywhere, pale oaks with
    creaking hearts, no music - only the wind."""
    r = 'mist'
    s = rewire('overworld', r)
    reshape_continents(r, 0.7, 0.25)  # mostly land, a few lakes and grey seas
    put(f'data/{NS}/worldgen/noise_settings/{r}.json', s)

    pale = vload('worldgen', 'biome', 'pale_garden.json')
    biome = copy.deepcopy(pale)
    a = biome['attributes']
    a['minecraft:visual/fog_color'] = '#9a9a9a'
    a['minecraft:visual/sky_color'] = '#a8a8a8'
    a['minecraft:visual/water_fog_color'] = '#5b6066'
    a['minecraft:visual/ambient_particles'] = {
        'argument': [{'particle': {'type': 'minecraft:white_ash'}, 'probability': 0.004}],
        'modifier': 'append'}
    biome['effects'] = {'dry_foliage_color': '#9c9c96', 'foliage_color': '#8a8f86', 'grass_color': '#7e837c',
                        'water_color': '#6b7480'}
    put(f'data/{NS}/worldgen/biome/the_mist.json', biome)

    t = overworld_type()
    t['attributes']['minecraft:visual/fog_start_distance'] = 0.0
    t['attributes']['minecraft:visual/fog_end_distance'] = 40.0
    t['attributes']['minecraft:visual/cloud_color'] = '#cc9a9a9a'
    put(f'data/{NS}/dimension_type/{r}.json', t)
    put(f'data/{NS}/dimension/{r}.json', {
        'type': f'{NS}:{r}',
        'generator': {'type': 'minecraft:noise', 'settings': f'{NS}:{r}',
                      'biome_source': {'type': 'minecraft:fixed', 'biome': f'{NS}:the_mist'}}})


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


def main():
    global VANILLA
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    VANILLA = os.path.join(sys.argv[1], 'data', 'minecraft')
    for realm in (farlands, great_sea, amplified, mist, underworld):
        realm()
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
