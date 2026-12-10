#!/usr/bin/env python3
"""Writes the posable armor stand: one model per stand part and per armor layer part, plus bluemap-entities-armor.json.

Small armor stands reuse the same models with vanilla's small-stand pivots and scales.
The geometry comes from upstream's LayerConverter run on vanilla's own layer definitions (tools/build/armorgen/ArmorGen.java,
which reproduces upstream's armor_stand/main.json exactly), the pivots from vanilla's part poses (tools/build/armorgen/Dump.java),
converted the same way: x' = -x, y' = 24 - y, z' = z.

Usage: armor_gen.py <ArmorGen output json> <Dump output json> <minecraft-jar> <resources dir>
"""
import json, os, sys, zipfile

geometry = json.load(open(sys.argv[1]))
layers = json.load(open(sys.argv[2]))
jar = zipfile.ZipFile(sys.argv[3])
resources = sys.argv[4]
model_dir = os.path.join(resources, 'assets/bluemap-entities/models/armor_stand')
Y_OFFSET = geometry['yOffset']

SLOT_LAYER_TYPE = {'head': 'humanoid', 'chest': 'humanoid', 'legs': 'humanoid_leggings', 'feet': 'humanoid'}
# vanilla's armor materials name some equipment assets differently from the item prefix
ITEM_PREFIX_ASSET = {'golden': 'gold', 'turtle': 'turtle_scute'}


def write_model(path, texture, texture_size, elements, tinted):
    out = {'texture_size': texture_size, 'textures': {'0': texture}, 'elements': []}
    for e in elements:
        assert e['rotation'] is None, f'{path}: {e["name"]} is rotated at rest'
        faces = {d: dict({'uv': uv, 'texture': '#0'}, **({'tintindex': 0} if tinted else {})) for d, uv in e['faces'].items()}
        out['elements'].append({'name': e['name'], 'from': e['from'], 'to': e['to'], 'faces': faces})
    full = os.path.join(model_dir, path + '.json')
    os.makedirs(os.path.dirname(full), exist_ok=True)
    with open(full, 'w') as f:
        json.dump(out, f, indent=1)
        f.write('\n')


def parts(layer_geometry):
    # an element belongs to the top-level part it hangs under (head/hat moves with head)
    grouped = {}
    for e in layer_geometry['elements']:
        grouped.setdefault(e['name'].split('/')[0], []).append(e)
    return grouped


def pivots(layer):
    root = layer['mesh']['root']['children']
    return {name: [-p['partPose']['x'], Y_OFFSET - p['partPose']['y'], p['partPose']['z']] for name, p in root.items()}


# stand: vanilla hides the hat part of the armor stand model
stand_parts = parts(geometry['stand'])
del_hat = [e for e in stand_parts['head'] if e['name'] == 'head/hat']
stand_parts['head'] = [e for e in stand_parts['head'] if e['name'] != 'head/hat']
assert len(del_hat) == 1
for name, elements in stand_parts.items():
    write_model(f'stand/{name}', 'minecraft:entity/armorstand/armorstand', geometry['stand']['texture_size'], elements, False)

# armor: one model per (slot, part, texture), textures from the equipment asset layers
slot_parts = {slot: parts(geometry[slot]) for slot in SLOT_LAYER_TYPE}
textures = {}
assets = {}
for name in sorted(jar.namelist()):
    if not name.startswith('assets/minecraft/equipment/') or not name.endswith('.json'):
        continue
    asset = name.split('/')[-1][:-5]
    asset_layers = json.loads(jar.read(name))['layers']
    entry = {}
    for layer_type in ('humanoid', 'humanoid_leggings'):
        if layer_type not in asset_layers:
            continue
        entry[layer_type] = []
        for layer in asset_layers[layer_type]:
            texture = layer['texture'].split(':')[1]
            undyed = layer['dyeable'].get('color_when_undyed') if 'dyeable' in layer else None
            entry[layer_type].append({'texture': texture, 'dyeable': 'dyeable' in layer, 'undyed_color': undyed})
            textures.setdefault(layer_type, {})[texture] = 'dyeable' in layer
    if entry:
        assets['minecraft:' + asset] = entry

for slot, layer_type in SLOT_LAYER_TYPE.items():
    for texture, tinted in textures[layer_type].items():
        for part, elements in slot_parts[slot].items():
            write_model(f'armor/{slot}/{texture}/{part}', f'minecraft:entity/equipment/{layer_type}/{texture}', geometry[slot]['texture_size'], elements, tinted)

items = {}
for name in sorted(jar.namelist()):
    if not name.startswith('assets/minecraft/items/'):
        continue
    item = name.split('/')[-1][:-5]
    for slot, suffix in (('head', '_helmet'), ('chest', '_chestplate'), ('legs', '_leggings'), ('feet', '_boots')):
        if item.endswith(suffix):
            prefix = item[:-len(suffix)]
            asset = 'minecraft:' + ITEM_PREFIX_ASSET.get(prefix, prefix)
            if asset not in assets:
                raise SystemExit(f'{item}: no humanoid equipment asset {asset}')
            items['minecraft:' + item] = asset

def scaled_pivots(layer):
    # small stands keep the cubes and change each part's pivot and scale (vanilla BABY_TRANSFORMER)
    result = {}
    for name, p in layer['mesh']['root']['children'].items():
        pose = p['partPose']
        assert pose['xScale'] == pose['yScale'] == pose['zScale'], f'{name}: non-uniform scale'
        result[name] = [-pose['x'], Y_OFFSET - pose['y'], pose['z'], pose['xScale']]
    return result


data = {
    'stand_parts': sorted(stand_parts),
    'stand_pivots': pivots(layers['stand']),
    'armor_parts': {slot: sorted(p) for slot, p in slot_parts.items()},
    'armor_pivots': pivots(layers['head']),
    'small_stand_pivots': scaled_pivots(layers['small_stand']),
    'small_armor_pivots': scaled_pivots(layers['small_head']),
    'assets': assets,
    'items': items,
}
with open(os.path.join(resources, 'bluemap-entities-armor.json'), 'w') as f:
    json.dump(data, f, indent=1)
    f.write('\n')
print(f'{len(stand_parts)} stand parts, {sum(len(t) for t in textures.values())} armor textures, {len(assets)} equipment assets, {len(items)} armor items')
