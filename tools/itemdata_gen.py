#!/usr/bin/env python3
"""Resolves Minecraft item model definitions (assets/minecraft/items/*.json, 1.21.4+
format) into render classifications for the item-frame renderer:
  flat  -> sprite quad, value = layer0 texture key (parent chain reaches item/generated)
  model -> render as block/3d model, value = model key (has elements, e.g. blocks)
  skip  -> builtin/entity or special renderers (chests, heads, shields, banners, maps)
Emits bluemap-entities-items.json (as shown in item frames and on shelves), a dummy model that force-loads
sprite textures, and bluemap-entities-held.json: the in-hand and on-head model of every item with its
display transforms, for armor stands.

Usage: itemdata_gen.py <minecraft-jar> <out-items-json> <out-dummy-model-json> <out-held-json>
"""
import json, sys, zipfile

jar = zipfile.ZipFile(sys.argv[1])

def read(path):
    try:
        return json.loads(jar.read(path))
    except KeyError:
        return None

def select_case(node, context):
    """The model a select node picks: the case matching the display context, if it selects by one."""
    if node.get('property', '').split(':')[-1] == 'display_context':
        for case in node.get('cases', []):
            when = case.get('when')
            if context == when or (isinstance(when, list) and context in when):
                return case.get('model')
    cases = node.get('cases', [])
    return node.get('fallback') or (cases[0].get('model') if cases else None)

def leaf_model(node, context):
    """Walk the item-model AST to a representative minecraft:model leaf for a display context."""
    while isinstance(node, dict):
        t = node.get('type', 'minecraft:model').split(':')[-1]
        if t == 'model':
            return node.get('model')
        if t == 'special':
            return node  # handled by classify
        if t == 'condition':
            node = node.get('on_false') or node.get('on_true')
        elif t == 'select':
            node = select_case(node, context)
        elif t == 'range_dispatch':
            entries = node.get('entries', [])
            node = node.get('fallback') or (entries[0].get('model') if entries else None)
        elif t == 'composite':
            models = node.get('models', [])
            node = models[0] if models else None
        else:  # special, bundle/selected_item, empty, ...
            return None
    return None

def model_path(model_id):
    ns, _, path = model_id.partition(':')
    if not path:
        ns, path = 'minecraft', ns
    return f'assets/{ns}/models/{path}.json', ns, path

def resolve_texture(var, textures_stack):
    seen = set()
    while isinstance(var, str) and var.startswith('#') and var not in seen:
        seen.add(var)
        name = var[1:]
        var = next((t[name] for t in textures_stack if name in t), None)
    return var if isinstance(var, str) and not var.startswith('#') else None

def classify(model_id):
    """Follow the model parent chain; returns (kind, value)."""
    if isinstance(model_id, dict):  # special node
        sp = model_id.get('model', {})
        st = sp.get('type', '').split(':')[-1]
        if st == 'banner':
            return ('special', 'banner', None, None)
        return ('skip', None, None, None)  # chest/head/shield/...: no geometry yet
    textures_stack = []
    has_elements = False
    cur = model_id
    for _ in range(8):
        file, ns, path = model_path(cur)
        m = read(file)
        if m is None:
            return ('skip', None, None, None)
        if 'textures' in m:
            textures_stack.append(m['textures'])
        if 'elements' in m:
            has_elements = True
        parent = m.get('parent')
        if parent is None:
            break
        p = parent.split(':')[-1]
        if p in ('item/generated', 'item/handheld', 'item/handheld_rod', 'item/handheld_mace'):
            layers = collect_layers(textures_stack)
            if not layers:
                return ('skip', None, None, None)
            return ('flat', layers[0], layers if len(layers) > 1 else None, None)
        if p.startswith('builtin/'):
            return ('skip', None, None, None)
        cur = parent
    if has_elements:
        mid = model_id if ':' in model_id else 'minecraft:' + model_id
        return ('model', mid, None, None)
    layers = collect_layers(textures_stack)
    if layers:
        return ('flat', layers[0], layers if len(layers) > 1 else None, None)
    return ('skip', None, None, None)


def collect_layers(textures_stack):
    layers = []
    for k in range(8):
        tex = resolve_texture(f'#layer{k}', textures_stack)
        if tex is None:
            break
        layers.append(tex if ':' in tex else 'minecraft:' + tex)
    return layers

# vanilla ItemTransform.Deserializer: translation is in pixels and clamped to 5 blocks, scale clamped to 4
def read_transform(t):
    rotation = t.get('rotation', [0, 0, 0])
    translation = [max(-5.0, min(5.0, v / 16)) for v in t.get('translation', [0, 0, 0])]
    scale = [max(-4.0, min(4.0, v)) for v in t.get('scale', [1, 1, 1])]
    return [float(v) for v in rotation + translation + scale]

def display_transforms(model_id):
    """Per display context, the transform of the nearest model in the parent chain that defines it.
    Within one model file a missing thirdperson_lefthand copies thirdperson_righthand, like vanilla."""
    found = {}
    cur = model_id
    for _ in range(16):
        file, _, _ = model_path(cur)
        m = read(file)
        if m is None:
            break
        display = dict(m.get('display', {}))
        if 'thirdperson_lefthand' not in display and 'thirdperson_righthand' in display:
            display['thirdperson_lefthand'] = display['thirdperson_righthand']
        for context in ('thirdperson_righthand', 'thirdperson_lefthand', 'head'):
            if context not in found and context in display:
                found[context] = read_transform(display[context])
        cur = m.get('parent')
        if cur is None:
            break
    return found

IDENTITY = [0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 1.0]

def item_entry(node, kind, value, layers):
    entry = {'kind': kind, 'value': value}
    if layers:
        entry['layers'] = layers
        # per-tintindex default colors from the item definition's tints array
        tints = (node.get('tints') if isinstance(node, dict) else None) or []
        entry['tints'] = [t.get('default') for t in tints]
    return entry

def walk_tinted(node, context):
    """The minecraft:model node (not only its model id) the walk ends on, which carries the tints."""
    while isinstance(node, dict):
        t = node.get('type', 'minecraft:model').split(':')[-1]
        if t == 'model' or t == 'special':
            return node
        if t == 'condition':
            node = node.get('on_false') or node.get('on_true')
        elif t == 'select':
            node = select_case(node, context)
        elif t == 'range_dispatch':
            entries = node.get('entries', [])
            node = node.get('fallback') or (entries[0].get('model') if entries else None)
        elif t == 'composite':
            models = node.get('models', [])
            node = models[0] if models else None
        else:
            return None
    return None

transforms = []
transform_index = {}

def transform_id(t):
    key = tuple(t)
    if key not in transform_index:
        transform_index[key] = len(transforms)
        transforms.append(t)
    return transform_index[key]

held = {}
items = {}
sprites = set()
counts = {'flat': 0, 'model': 0, 'skip': 0, 'special': 0}
for entry in jar.namelist():
    if not entry.startswith('assets/minecraft/items/') or not entry.endswith('.json'):
        continue
    item_id = 'minecraft:' + entry.rsplit('/', 1)[1][:-5]
    definition = json.loads(jar.read(entry))

    # held items: one model for the hands (vanilla can pick a different one per hand, no 26.3 item does),
    # and the head's own
    held_entry = {}
    for context, key in (('thirdperson_righthand', 'hand'), ('head', 'head')):
        leaf = leaf_model(definition.get('model'), context)
        kind, value, layers, _ = classify(leaf) if leaf else ('skip', None, None, None)
        if kind not in ('flat', 'model'):
            continue
        if context == 'thirdperson_righthand' and leaf != leaf_model(definition.get('model'), 'thirdperson_lefthand'):
            raise SystemExit(f'{item_id}: different models per hand')
        model_entry = item_entry(walk_tinted(definition.get('model'), context), kind, value, layers)
        found = display_transforms(leaf)
        if key == 'hand':
            model_entry['right'] = transform_id(found.get('thirdperson_righthand', IDENTITY))
            model_entry['left'] = transform_id(found.get('thirdperson_lefthand', IDENTITY))
        else:
            model_entry['transform'] = transform_id(found.get('head', IDENTITY))
        held_entry[key] = model_entry
        if kind == 'flat':
            sprites.update(layers or [value])
    if held_entry:
        held[item_id] = held_entry

    leaf = leaf_model(definition.get('model'), 'fixed')
    kind, value, layers, _ = classify(leaf) if leaf else ('skip', None, None, None)
    counts[kind] += 1
    if kind == 'skip':
        continue
    items[item_id] = item_entry(walk_tinted(definition.get('model'), 'fixed'), kind, value, layers)
    if kind == 'flat':
        sprites.update(layers or [value])

json.dump(items, open(sys.argv[2], 'w'), separators=(',', ':'), sort_keys=True)
dummy = {'textures': {t.rsplit('/', 1)[-1] + f'_{i}': t for i, t in enumerate(sorted(sprites))}}
json.dump(dummy, open(sys.argv[3], 'w'), separators=(',', ':'))
json.dump({'transforms': transforms, 'items': held}, open(sys.argv[4], 'w'), separators=(',', ':'), sort_keys=True)
print(f"items: {counts} | held items: {len(held)}, {len(transforms)} distinct transforms | sprite textures: {len(sprites)}")
