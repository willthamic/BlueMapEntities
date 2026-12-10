#!/usr/bin/env python3
"""Generates bluemap-entities-banners.json and the banner_textures dummy model.
Flag quad geometry is derived from the banner block-models in resources (which
were themselves generated from vanilla's dumped banner transformations), the
pattern list from the vanilla banner_pattern registry, and dye colors from the
existing blockColors.json dump of DyeColor#textureDiffuseColors.

Usage: python3 banner_gen.py <mcjar_extract_root> <resources_dir>
"""
import json, math, os, sys

MC, RES = sys.argv[1], sys.argv[2]
MODELS = f'{RES}/assets/minecraft/models/block'

FACE_CORNERS = {  # corner order and uv mapping copied from ResourceModelRenderer:
    # DOWN c0,c2,c3,c1 / UP c5,c7,c6,c4 / NORTH c2,c0,c4,c6 / SOUTH c1,c3,c7,c5
    # WEST c0,c1,c5,c4 / EAST c3,c2,c6,c7 with c-index bits = (x<<2|y<<1|z) of from/to
    'down':  [(0, 0, 0), (1, 0, 0), (1, 0, 1), (0, 0, 1)],
    'up':    [(0, 1, 1), (1, 1, 1), (1, 1, 0), (0, 1, 0)],
    'north': [(1, 0, 0), (0, 0, 0), (0, 1, 0), (1, 1, 0)],
    'south': [(0, 0, 1), (1, 0, 1), (1, 1, 1), (0, 1, 1)],
    'west':  [(0, 0, 0), (0, 0, 1), (0, 1, 1), (0, 1, 0)],
    'east':  [(1, 0, 1), (1, 0, 0), (1, 1, 0), (1, 1, 1)],
}
FACE_NORMALS = {'north': (0, 0, -1), 'south': (0, 0, 1), 'west': (-1, 0, 0),
                'east': (1, 0, 0), 'up': (0, 1, 0), 'down': (0, -1, 0)}


def rot_axis(p, origin, axis, deg):
    a = math.radians(deg)
    c, s = math.cos(a), math.sin(a)
    x, y, z = p[0] - origin[0], p[1] - origin[1], p[2] - origin[2]
    if axis == 'x': y, z = y * c - z * s, y * s + z * c
    elif axis == 'y': x, z = x * c + z * s, -x * s + z * c
    else: x, y = x * c - y * s, x * s + y * c
    return (x + origin[0], y + origin[1], z + origin[2])


def flag_faces(model_path):
    m = json.load(open(model_path))
    for e in m['elements']:
        faces = e.get('faces', {})
        if not any(f.get('texture') == '#flag' for f in faces.values()):
            continue
        fr, to = e['from'], e['to']
        rot = e.get('rotation')
        out = []
        # up-face corner order differs between MC uv convention variants; use the
        # model's own uv values verbatim per corner order defined above
        for name, f in faces.items():
            if f.get('texture') != '#flag':
                continue
            corners = []
            for sx, sy, sz in FACE_CORNERS[name]:
                corners.append(((to if sx else fr)[0], (to if sy else fr)[1], (to if sz else fr)[2]))
            n = FACE_NORMALS[name]
            if rot:
                axis = 'x' if rot.get('x') else 'y' if rot.get('y') else 'z'
                ang = rot.get(axis, 0)
                if ang:
                    corners = [rot_axis(c, rot['origin'], axis, ang) for c in corners]
                    n = rot_axis(n, (0, 0, 0), axis, ang)
            u = f['uv']
            uv = [(u[0], u[3]), (u[2], u[3]), (u[2], u[1]), (u[0], u[1])]
            out.append(dict(
                p=[round(v / 16, 6) for c in corners for v in c],
                uv=[round(v / 16, 6) for c in uv for v in c],
                n=[round(v, 6) for v in n],
            ))
        return out
    raise SystemExit(f'no flag element in {model_path}')


# only the unrotated models: the blockstates turn the banner and the renderer turns the patterns with it
orientations = {
    'standing': flag_faces(f'{MODELS}/banner_rot_0.json'),
    'wall': flag_faces(f'{MODELS}/wall_banner_south.json'),
}

patterns = {}
regdir = f'{MC}/data/minecraft/banner_pattern'
for fn in sorted(os.listdir(regdir)):
    d = json.load(open(f'{regdir}/{fn}'))
    key = 'minecraft:' + fn[:-5]
    ns, _, path = d['asset_id'].partition(':')
    tex = f'{ns}:entity/banner/{path}'
    png = f'{MC}/assets/{ns}/textures/entity/banner/{path}.png'
    if not os.path.exists(png):
        raise SystemExit(f'missing texture for {key}: {png}')
    patterns[key] = tex

block_colors = json.load(open(f'{RES}/assets/minecraft/blockColors.json'))
dye_colors = {}
for k, v in block_colors.items():
    name = k.removeprefix('minecraft:').removesuffix('_wall_banner').removesuffix('_banner')
    dye_colors.setdefault(name, int(v[1:], 16))

out = dict(orientations=orientations, patterns=patterns, dye_colors=dye_colors)
json.dump(out, open(f'{RES}/bluemap-entities-banners.json', 'w'), separators=(',', ':'))
print(f'banners.json: {len(orientations)} orientations, {len(patterns)} patterns, {len(dye_colors)} dyes')

dummy = {'textures': {f'p{i}': tex for i, tex in enumerate(sorted(set(patterns.values())))}}
os.makedirs(f'{RES}/assets/bluemap-entities/models', exist_ok=True)
json.dump(dummy, open(f'{RES}/assets/bluemap-entities/models/banner_textures.json', 'w'), indent=2)
print(f'banner_textures.json: {len(dummy["textures"])} textures')
