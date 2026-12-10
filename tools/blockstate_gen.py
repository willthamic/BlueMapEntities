#!/usr/bin/env python3
"""Writes the sign, shelf and banner blockstates.
Signs and shelves are the vanilla blockstate with a "renderer" added, so the addon can draw sign text
and shelf items on top of the normal block model. Signs get the renderer on every model. Shelves only
on the four facing-only entries, so the items render once per block and not again for each
powered/side-connection overlay.
Banners use the addon's own two banner models (vanilla's banner block model has no geometry), turned
by the blockstate: 22.5 degrees per rotation step, and walls authored facing south.

Usage: blockstate_gen.py <minecraft-jar> <out-blockstates-dir>
"""
import json, os, re, sys, zipfile

jar = zipfile.ZipFile(sys.argv[1])
out = sys.argv[2]
PREFIX = 'assets/minecraft/blockstates/'

def add_renderer(model, key):
    model = dict(model)
    model['renderer'] = key
    return model

def sign(state):
    return {'variants': {k: add_renderer(v, 'bluemap-entities:sign') for k, v in state['variants'].items()}}

def shelf(state):
    parts = []
    for part in state['multipart']:
        if set(part['when']) == {'facing'}:
            part = dict(part, apply=add_renderer(part['apply'], 'bluemap-entities:shelf'))
        parts.append(part)
    return {'multipart': parts}

def banner(standing):
    if standing:
        variants = {f'rotation={r}': dict({'model': 'minecraft:block/banner_rot_0'}, **({'y': r * 22.5} if r else {})) for r in range(16)}
    else:
        wall_y = {'south': 0, 'west': 90, 'north': 180, 'east': 270}
        variants = {f'facing={f}': dict({'model': 'minecraft:block/wall_banner_south'}, **({'y': y} if y else {})) for f, y in wall_y.items()}
    return {'variants': {k: add_renderer(v, 'bluemap-entities:banner') for k, v in variants.items()}}

names = sorted(n[len(PREFIX):] for n in jar.namelist() if n.startswith(PREFIX))
count = 0
for name in names:
    if re.fullmatch(r'\w+_(wall_)?(hanging_)?sign\.json', name):
        result = sign(json.loads(jar.read(PREFIX + name)))
    elif re.fullmatch(r'\w+_shelf\.json', name) and name != 'shelf_mushroom.json':
        result = shelf(json.loads(jar.read(PREFIX + name)))
    elif re.fullmatch(r'\w+_wall_banner\.json', name):
        result = banner(False)
    elif re.fullmatch(r'\w+_banner\.json', name):
        result = banner(True)
    else:
        continue
    with open(os.path.join(out, name), 'w') as f:
        json.dump(result, f, indent=2)
        f.write('\n')
    count += 1
print(f'wrote {count} blockstates')
