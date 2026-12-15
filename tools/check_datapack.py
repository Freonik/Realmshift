#!/usr/bin/env python3
"""Checks that every id the Realmshift datapacks refer to exists (in the pack or in that version's vanilla data),
that no dimension has a feature order cycle (Minecraft refuses to load one), and that the plugin (Zones.java,
Underworld.java, Drain.java, Ruins.java) has the same rings and Underworld heights as tools/gen_datapack.py.

Usage: python3 tools/check_datapack.py <vanilla-data-dir> [<vanilla-data-dir> ...]
  One vanilla checkout per version (26.3, 26.2); each is checked against src/main/resources/datapack/<version>.
Exits with 1 and lists the problems if something is wrong.
"""
import glob
import json
import re
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PACK_ROOT = os.path.join(ROOT, 'src', 'main', 'resources', 'datapack')
PACK = None
VANILLA = None
OLD = False  # 26.2 format
problems = []
COPIES = ('amplified', 'mist', 'great_sea', 'farlands')


def exists(base, ident, folder):
    ns, path = ident.split(':', 1)
    return os.path.isfile(os.path.join(base, 'data', ns, folder, path + '.json'))


def resolve(ident, folder):
    """Is the id defined in the pack or in vanilla, in that registry folder?"""
    if ':' not in ident:
        ident = 'minecraft:' + ident
    return exists(PACK, ident, folder) or exists(VANILLA, ident, folder)


def refs(o, key=None):
    """(key, string) pairs of all strings in the JSON, with the key they sit under."""
    if isinstance(o, dict):
        for k, v in o.items():
            yield from refs(v, k)
    elif isinstance(o, list):
        for v in o:
            yield from refs(v, key)
    elif isinstance(o, str):
        yield key, o


def check_density(file, data):
    # all strings in a density function or a noise router are other functions, except the noise names
    # (in 26.2 also the 'argument' of shift_a / shift_b, which names a noise)
    shift_noises = set()

    def find_shifts(o):
        if isinstance(o, dict):
            if o.get('type') in ('minecraft:shift_a', 'minecraft:shift_b', 'minecraft:shift') and isinstance(o.get('argument'), str):
                shift_noises.add(o['argument'])
            for v in o.values():
                find_shifts(v)
        elif isinstance(o, list):
            for v in o:
                find_shifts(v)
    find_shifts(data)
    for key, s in refs(data):
        if key == 'type' or ':' not in s:
            continue
        if key == 'noise' or (key == 'argument' and s in shift_noises):
            if not resolve(s, 'worldgen/noise'):
                problems.append(f'{file}: noise {s} does not exist')
        elif not resolve(s, 'worldgen/density_function'):
            problems.append(f'{file}: density function {s} does not exist')


def java_constant(source, name):
    m = re.search(r'static final int ' + name + r' = (-?[0-9]+);', source)
    return int(m.group(1)) if m else None


def check_java():
    """The plugin knows the rings and the Underworld's heights too (Zones.java, Underworld.java, Drain.java,
    Ruins.java): its numbers and names must be the generator's."""
    import gen_datapack as gen
    src = os.path.join(ROOT, 'src', 'main', 'java', 'cz', 'realmshift')

    def read(name):
        with open(os.path.join(src, name)) as f:
            return f.read()
    zones = read('Zones.java')

    def differ(what, java, python):
        if java != python:
            problems.append(f'Zones.java and gen_datapack.py disagree on {what}: {java} (Java) vs {python} (Python)')
    starts = dict(zip(gen.ZONES, [0] + gen.RINGS))
    far = re.search(r'FAR = List\.of\(([^)]*)\)', zones)
    far = re.findall(r'"([a-z_]+)"', far.group(1)) if far else None
    differ('the far rings', far, gen.FAR)
    differ('the far rings\' width', java_constant(zones, 'RING'), gen.RING_WIDTH)
    differ('the Far Lands between the far rings', java_constant(zones, 'GAP'), gen.FAR_GAP)
    differ('the Decay\'s width', java_constant(zones, 'DECAY'), gen.DECAY_WIDTH)
    differ('where the rings turn square', java_constant(zones, 'SQUARE_FROM'), gen.SQUARE_FROM)
    gapless = re.search(r'boolean hasGapBefore\(String zone\) \{([^}]*)\}', zones)
    differ('the far rings with no Far Lands before them',
           sorted(re.findall(r'"([a-z_]+)"', gapless.group(1))) if gapless else None, sorted(gen.NO_GAP_BEFORE))
    put = {k: int(v) for k, v in re.findall(r'START\.put\("([a-z_]+)", (-?[0-9]+)\)', zones)}
    first_far = re.search(r'int at = ([0-9]+);', zones)
    differ('the starts of the inner rings', put, {'amplified': starts['amplified'], 'mist': starts['split'],
                                                   'great_sea': starts['split'], 'classic': starts['classic']})
    differ('the start of the far rings', int(first_far.group(1)) if first_far else None, starts[gen.FAR[0]])
    vanilla = [[int(a), int(b)] for a, b in re.findall(r'\{([0-9]+), ([0-9]+)\}', zones)]
    differ('the vanilla rings', vanilla, [[a, b] for a, b in gen.zone_spans(('vanilla_2', 'vanilla_3'))])
    # the far rings' starts as the plugin works them out (the static block of Zones.java), and its Far Lands strips
    if far and None not in (java_constant(zones, 'RING'), java_constant(zones, 'GAP'), java_constant(zones, 'DECAY')):
        at, java_starts = int(first_far.group(1)), {}
        for k, z in enumerate(far):
            if k > 0:
                at += (java_constant(zones, 'DECAY') if far[k - 1] == 'decay' else java_constant(zones, 'RING')) \
                      + (java_constant(zones, 'GAP') if z not in gen.NO_GAP_BEFORE else 0)
            java_starts[z] = at
        differ('the starts of the far rings', java_starts, {z: starts[z] for z in gen.FAR})
    # the squares start between the Mist / Great Sea ring and the Far Lands: the Mist's and the Great Sea's outer
    # border still wobbles in full, the wobble is gone before the squares, and the Far Lands' wall is straight
    split_end = starts['vanilla_3']
    if not (split_end + gen.BORDER_WARP <= gen.WARP_FADE[0] < gen.WARP_FADE[1] <= gen.SQUARE_FROM
            < gen.FAR_LANDS_START):
        problems.append(f'SQUARE_FROM ({gen.SQUARE_FROM}, the wobble fading out over {gen.WARP_FADE}) must lie between '
                        f'the end of the Mist and the Great Sea ({split_end}, +{gen.BORDER_WARP} wobble) and the Far '
                        f'Lands ({gen.FAR_LANDS_START})')
    # by default no elytra rockets from the first far ring on (past the first Far Lands)
    with open(os.path.join(ROOT, 'src', 'main', 'resources', 'config.yml')) as f:
        rockets = re.search(r'^no-elytra-rockets-from: ([0-9]+)', f.read(), re.M)
    if not rockets or int(rockets.group(1)) != starts[gen.FAR[0]]:
        problems.append(f'config.yml: no-elytra-rockets-from ({rockets and rockets.group(1)}) must be where the first '
                        f'far ring starts ({starts[gen.FAR[0]]})')
    # the Underworld
    differ('the top of the Underworld (Underworld.TOP)', java_constant(read('Underworld.java'), 'TOP'),
           gen.UNDERWORLD_TOP)
    drain = read('Drain.java')
    differ('the bottom of the Underworld (Drain.UNDERWORLD_LAVA_LAKES)', java_constant(drain, 'UNDERWORLD_LAVA_LAKES'),
           gen.NETHER_MIN_Y)
    differ('the top of the Fire\'s lava lakes (Drain.FIRE_LAVA_LAKES, the first y without lava)',
           java_constant(drain, 'FIRE_LAVA_LAKES'), gen.FIRE_LAVA_TOP + 1)
    foundation = java_constant(read('Ruins.java'), 'FOUNDATION')
    if foundation is None or foundation > gen.GROUND:
        problems.append(f'Ruins.FOUNDATION ({foundation}) must not build deeper than the Underworld\'s ground is thick '
                        f'({gen.GROUND})')
    search = java_constant(drain, 'FLOOR_SEARCH')
    if search is None or not (search > gen.FLOOR_Y + gen.HILLS and search - 50 < gen.FLOOR_Y - gen.HILLS):
        problems.append(f'Drain.FLOOR_SEARCH ({search}) must search the Underworld\'s whole floor (y {gen.FLOOR_Y} '
                        f'+-{gen.HILLS}, from FLOOR_SEARCH down 50 blocks)')


def main():
    global VANILLA, PACK, OLD
    for vanilla in sys.argv[1:]:
        with open(os.path.join(vanilla, 'version.json')) as f:
            version = '.'.join(json.load(f)['id'].split('.')[:2])
        VANILLA = vanilla
        PACK = os.path.join(PACK_ROOT, version)
        OLD = version == '26.2'
        before = len(problems)
        check_pack()
        # nothing generates in the Far Lands, the Decay and the Void but what the terrain and the plugin make: no ores
        for b in ('far_lands', 'decay', 'voidlands', 'furtherlands'):
            with open(os.path.join(PACK, 'data', 'realmshift', 'worldgen', 'biome', b + '.json')) as f:
                biome = json.load(f)
            if any(biome['features']) or biome.get('carvers'):
                problems.append(f'{b}: has features or carvers (ores, plants...): it must have none')
        if len(problems) == before:
            print(f'{version}: datapack OK')
        else:
            problems.insert(before, f'--- {version}')
    before = len(problems)
    check_java()
    if len(problems) == before:
        print('The plugin agrees with the generator on the rings and the Underworld')
    if problems:
        print('\n'.join(problems))
        sys.exit(1)


def check_pack():
    data_dir = os.path.join(PACK, 'data')
    for f in sorted(glob.glob(os.path.join(data_dir, '**', '*.json'), recursive=True)):
        rel = os.path.relpath(f, data_dir)
        with open(f) as h:
            try:
                data = json.load(h)
            except json.JSONDecodeError as e:
                problems.append(f'{rel}: broken JSON: {e}')
                continue
        if '/tags/' in '/' + rel:
            for v in data['values']:
                if not resolve(v, rel.split('/tags/')[1].rsplit('/', 1)[0]):
                    problems.append(f'{rel}: {v} does not exist')
            continue
        if '/worldgen/density_function/' in '/' + rel:
            check_density(rel, data)
        elif '/worldgen/noise_settings/' in '/' + rel:
            check_density(rel, data['noise_router'])
            for entry in data.get('debug_functions', []):
                check_density(rel, entry['function'])
            check_density(rel, data.get('aquifers', {}))
            if OLD and 'surface_rule' not in data:
                problems.append(f'{rel}: no surface_rule')
            for target in data.get('spawn_target', []):
                for k in target:
                    if ':' in k and not resolve(k, 'worldgen/density_function'):  # 26.2 names climate parameters
                        problems.append(f'{rel}: spawn target {k} does not exist')
            if not OLD and not resolve(data['material_rule'], 'worldgen/material_rule'):
                problems.append(f'{rel}: material rule {data["material_rule"]} does not exist')
            if OLD:
                for key, s2 in refs(data['surface_rule']):
                    if key == 'biome_is' and not resolve(s2, 'worldgen/biome'):
                        problems.append(f'{rel}: biome {s2} does not exist')
            if data['noise']['height'] % 16 or data['noise']['min_y'] % 16:
                problems.append(f'{rel}: height and min_y must be multiples of 16')
        elif '/worldgen/biome/' in '/' + rel:
            for step in data['features']:
                for feat in step:
                    if not resolve(feat, 'worldgen/placed_feature'):
                        problems.append(f'{rel}: placed feature {feat} does not exist')
            for carver in data.get('carvers', []):
                if not resolve(carver, 'worldgen/configured_carver' if OLD else 'worldgen/carver'):
                    problems.append(f'{rel}: carver {carver} does not exist')
        elif '/worldgen/placed_feature/' in '/' + rel:
            if not resolve(data['feature'], 'worldgen/configured_feature' if OLD else 'worldgen/feature'):
                problems.append(f'{rel}: feature {data["feature"]} does not exist')
        elif '/worldgen/material_rule/' in '/' + rel:
            for key, s in refs(data):
                if key is None and ':' in s and not (resolve(s, 'worldgen/material_rule') or resolve(s, 'worldgen/material_condition')):
                    problems.append(f'{rel}: material rule/condition {s} does not exist')
                if key == 'noise' and not resolve(s, 'worldgen/noise'):
                    problems.append(f'{rel}: noise {s} does not exist')
                if key == 'biome_is' and not resolve(s, 'worldgen/biome'):
                    problems.append(f'{rel}: biome {s} does not exist')
        elif '/dimension/' in '/' + rel:
            if not resolve(data['type'], 'dimension_type'):
                problems.append(f'{rel}: dimension type {data["type"]} does not exist')
            gen = data['generator']
            if not resolve(gen['settings'], 'worldgen/noise_settings'):
                problems.append(f'{rel}: noise settings {gen["settings"]} do not exist')
            src = gen['biome_source']
            if 'biome' in src and not resolve(src['biome'], 'worldgen/biome'):
                problems.append(f'{rel}: biome {src["biome"]} does not exist')
            for e in src.get('biomes', []):
                if not resolve(e['biome'], 'worldgen/biome'):
                    problems.append(f'{rel}: biome {e["biome"]} does not exist')
                for k in ('temperature', 'humidity', 'continentalness', 'erosion', 'weirdness', 'depth', 'offset'):
                    if k not in e['parameters']:
                        problems.append(f'{rel}: {e["biome"]} has no {k}')
                    else:
                        v = e['parameters'][k]
                        for x in (v if isinstance(v, list) else [v]):
                            if not -2.0 <= x <= 2.0:
                                problems.append(f'{rel}: {e["biome"]} {k} {x} is outside -2..2')
            if 'preset' in src and not resolve(src['preset'], 'worldgen/multi_noise_biome_source_parameter_list'):
                problems.append(f'{rel}: biome preset {src["preset"]} does not exist')
        elif '/dimension_type/' in '/' + rel:
            t = data
            if t['height'] % 16 or t['min_y'] % 16 or t['logical_height'] > t['height']:
                problems.append(f'{rel}: bad height/min_y/logical_height')
        # no copy of the vanilla terrain may still point at a vanilla overworld terrain function (it would share
        # its terrain with the vanilla world)
        if any(rel.startswith(f'realmshift/worldgen/density_function/{c}/') for c in COPIES):
            for key, s in refs(data):
                if s.startswith('minecraft:overworld/') or s.startswith('minecraft:overworld_amplified/'):
                    problems.append(f'{rel}: still uses the vanilla {s}')
    # Minecraft's feature order check: within one dimension, the biomes' features (flattened over the steps) must
    # never be listed in contradicting orders
    for f in sorted(glob.glob(os.path.join(data_dir, '*', 'dimension', '*.json'))):
        with open(f) as h:
            src = json.load(h)['generator']['biome_source']
        ids = [e['biome'] for e in src.get('biomes', [])] or ([src['biome']] if 'biome' in src else [])
        if not ids:
            continue  # vanilla presets are consistent
        edges = {}
        for ident in set(ids):
            ns, path = ident.split(':', 1)
            base = PACK if os.path.isfile(os.path.join(PACK, 'data', ns, 'worldgen', 'biome', path + '.json')) else VANILLA
            with open(os.path.join(base, 'data', ns, 'worldgen', 'biome', path + '.json')) as h:
                b = json.load(h)
            flat = [(i, feat) for i, step in enumerate(b['features']) for feat in step]
            for a, c in zip(flat, flat[1:]):
                edges.setdefault(a, set()).add(c)
        state = {}

        def cyclic(n):
            state[n] = 1
            for c in edges.get(n, ()):
                if state.get(c) == 1 or (state.get(c) is None and cyclic(c)):
                    return True
            state[n] = 2
            return False
        import sys as _s
        _s.setrecursionlimit(100000)
        if any(state.get(n) is None and cyclic(n) for n in list(edges)):
            problems.append(f'{os.path.basename(f)}: feature order cycle between its biomes')
    # Minecraft refuses range bounds beyond +-1,000,000
    for f in glob.glob(os.path.join(data_dir, '**', '*.json'), recursive=True):
        with open(f) as h:
            text = h.read()
        for m in re.finditer(r'"(min_inclusive|max_exclusive)": (-?[0-9.e+]+)', text):
            if abs(float(m.group(2))) > 1000000:
                problems.append(f'{os.path.relpath(f, data_dir)}: {m.group(1)} {m.group(2)} is beyond +-1000000')
    # block states written out as objects take 'id' and 'properties' in 26.3 (not 'Name'/'Properties')
    for f in glob.glob(os.path.join(data_dir, '**', '*.json'), recursive=True):
        with open(f) as h:
            if '"Name":' in h.read():
                problems.append(f'{os.path.relpath(f, data_dir)}: a block state with "Name" (26.3 wants "id")')
    # the pack must change the overworld and the nether
    for need in ('minecraft/dimension/overworld.json', 'minecraft/dimension/the_nether.json',
                 'minecraft/dimension_type/the_nether.json', 'minecraft/worldgen/noise_settings/overworld.json',
                 'minecraft/worldgen/noise_settings/nether.json'):
        if not os.path.isfile(os.path.join(data_dir, need)):
            problems.append(f'{need} is missing')
    # exactly one structure smoothing per terrain
    for name in ('overworld', 'nether'):
        with open(os.path.join(data_dir, 'minecraft', 'worldgen', 'noise_settings', name + '.json')) as h:
            n = json.dumps(json.load(h)['noise_router']['final_density']).count('minecraft:beardifier')
        if n != 1:
            problems.append(f'{name}: {n} beardifiers in the final density')



if __name__ == '__main__':
    main()
