#!/usr/bin/env python3
"""Turns the ruins' Litematica schematics (tools/ruins/*.litematic) into the plugin's own simple format
(src/main/resources/ruins/): per ruin a text file - the size, the block palette, then one character per block
(y, then z, then x) - and an index of them. Needs nbtlib (pip install nbtlib). Entities in the schematics (a
stray bat) and the chests' contents (empty) are left out."""
import glob, math, os, sys
import nbtlib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, 'tools', 'ruins')
OUT = os.path.join(ROOT, 'src', 'main', 'resources', 'ruins')
ALPHABET = '0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ+/'


def load(path):
    region = list(nbtlib.load(path)['Regions'].values())
    if len(region) != 1:
        sys.exit(f'{path}: one region expected, not {len(region)}')
    r = region[0]
    ax, ay, az = (abs(int(r['Size'][k])) for k in 'xyz')
    palette = []
    for p in r['BlockStatePalette']:
        name = str(p['Name'])
        props = p.get('Properties')
        if props:
            name += '[' + ','.join(f'{k}={v}' for k, v in sorted(props.items())) + ']'
        palette.append(name)
    if len(palette) > len(ALPHABET):
        sys.exit(f'{path}: too many kinds of block ({len(palette)})')
    bits = max(2, math.ceil(math.log2(len(palette))))
    longs = [int(v) & ((1 << 64) - 1) for v in r['BlockStates']]
    mask = (1 << bits) - 1
    data = []
    for i in range(ax * ay * az):  # (y * az + z) * ax + x, packed across longs
        start = i * bits
        li, off = start >> 6, start & 63
        v = longs[li] >> off
        if off + bits > 64:
            v |= longs[li + 1] << (64 - off)
        data.append(ALPHABET[v & mask])
    return (ax, ay, az), palette, ''.join(data)


def main():
    os.makedirs(OUT, exist_ok=True)
    for old in glob.glob(os.path.join(OUT, '*.txt')):
        os.remove(old)
    names = []
    for path in sorted(glob.glob(os.path.join(SRC, '*.litematic'))):
        name = os.path.basename(path)[:-len('.litematic')]
        (ax, ay, az), palette, data = load(path)
        with open(os.path.join(OUT, name + '.txt'), 'w') as f:
            f.write(f'{ax} {ay} {az}\n{len(palette)}\n' + '\n'.join(palette) + '\n' + data + '\n')
        names.append(name)
        print(f'{name}: {ax}x{ay}x{az}, {len(palette)} kinds of block')
    with open(os.path.join(OUT, 'index.txt'), 'w') as f:
        f.write('\n'.join(names) + '\n')


if __name__ == '__main__':
    main()
