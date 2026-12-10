#!/usr/bin/env python3
"""Writes bluemap-entities-sprite-edges.json: for every flat item sprite the addon draws, the pixel edges where vanilla's
ItemModelGenerator puts a side face when it gives a sprite its one pixel of depth.

Transcribed from ItemModelGenerator.getSideFaces / checkTransition / isTransparent: for each unique animation frame, every
opaque pixel gets a side face toward each neighbor (UP, DOWN, LEFT, RIGHT) that is transparent (alpha 0) or outside the
sprite. Faces from all frames are merged, like vanilla.

Output: {texture: [width, height, face, face, ...]} with face = direction << 16 | y << 8 | x and direction 0 UP, 1 DOWN,
2 LEFT, 3 RIGHT (vanilla's SideDirection order). Width and height are the frame size.

Usage: sprite_edges_gen.py <minecraft-jar> <item_textures.json (the dummy model listing the sprites)> <out json>
Needs Pillow.
"""
import io, json, sys, zipfile
from PIL import Image

jar = zipfile.ZipFile(sys.argv[1])
sprites = sorted(set(json.load(open(sys.argv[2]))['textures'].values()))

# SideDirection: UP (Direction.UP), DOWN (DOWN), LEFT (EAST), RIGHT (WEST); a face exists when the pixel at
# (x - stepX, y - stepY) is transparent
STEPS = [(0, 1), (0, -1), (1, 0), (-1, 0)]

out = {}
for texture in sprites:
    namespace, path = texture.split(':', 1)
    name = f'assets/{namespace}/textures/{path}.png'
    image = Image.open(io.BytesIO(jar.read(name))).convert('RGBA')
    alpha = image.getchannel('A').load()

    meta = {}
    if name + '.mcmeta' in jar.namelist():
        meta = json.loads(jar.read(name + '.mcmeta')).get('animation', {})
    if meta:
        frame_w = meta.get('width', min(image.width, image.height))
        frame_h = meta.get('height', min(image.width, image.height))
    else:
        frame_w, frame_h = image.width, image.height
    per_row = image.width // frame_w
    frame_count = per_row * (image.height // frame_h)
    frames = sorted({f['index'] if isinstance(f, dict) else f for f in meta['frames']}) if 'frames' in meta else range(frame_count)
    assert frame_w < 256 and frame_h < 256, f'{texture}: frame too large for the face encoding'

    faces = set()
    for frame in frames:
        ox, oy = frame % per_row * frame_w, frame // per_row * frame_h

        def transparent(x, y):
            if x < 0 or y < 0 or x >= frame_w or y >= frame_h:
                return True
            return alpha[ox + x, oy + y] == 0

        for y in range(frame_h):
            for x in range(frame_w):
                if transparent(x, y):
                    continue
                for direction, (step_x, step_y) in enumerate(STEPS):
                    if transparent(x - step_x, y - step_y):
                        faces.add(direction << 16 | y << 8 | x)
    out[texture] = [frame_w, frame_h] + sorted(faces)

json.dump(out, open(sys.argv[3], 'w'), separators=(',', ':'), sort_keys=True)
print(f'{len(out)} sprites, {sum(len(v) - 2 for v in out.values())} side faces')
