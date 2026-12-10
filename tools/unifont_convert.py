#!/usr/bin/env python3
"""Converts Minecraft's unifont hex data into texture atlases + glyph metrics
for the sign-text renderer, replicating the vanilla UnihexProvider exactly:
  width  = right - left + 1  (empty glyph: left=0, right=bitWidth)
  left   = numberOfLeadingZeros(mask), right = 31 - numberOfTrailingZeros(mask)
  advance = width / 2 + 1  (float), rendered height 8 (16px data, oversample 2)
  bearingTop default 7 -> ascent 7, boldOffset 0.5
Codepoints already covered by the bitmap/space providers are skipped
(provider priority: space > include/default > unifont).

Usage:
  python3 unifont_convert.py <unifont.zip|.hex> [more zips/hex, priority order] \
      --provider-json include/unifont.json \
      --font-json src/main/resources/bluemap-entities-font.json \
      --out-textures src/main/resources/assets/bluemap-entities/textures/font \
      --dummy-model src/main/resources/assets/bluemap-entities/models/font_textures.json
"""
import argparse, io, json, sys, zipfile
from PIL import Image

ATLAS_W = 4096
CELL_H = 16

def nlz(x): return 32 if x == 0 else 32 - x.bit_length()
def ntz(x): return 32 if x == 0 else (x & -x).bit_length() - 1

def parse_hex_stream(data, glyphs):
    for line in data.decode('ascii', 'replace').splitlines():
        line = line.strip()
        if not line or line.startswith('#'):
            continue
        cp_s, _, bits = line.partition(':')
        if not bits:
            continue
        cp = int(cp_s, 16)
        if cp in glyphs:
            continue  # first definition wins within/between files
        n = len(bits)
        if n not in (32, 64, 96, 128):
            print(f'  ! skipping u+{cp:04x}: bad data length {n}', file=sys.stderr)
            continue
        bit_width = n // 4
        rows, digits = [], n // 16
        for r in range(16):
            v = int(bits[r * digits:(r + 1) * digits], 16)
            rows.append(v << (32 - bit_width))  # left-align at bit 31, like vanilla
        glyphs[cp] = (bit_width, rows)

def load_overrides(provider_json):
    ranges = []
    if not provider_json:
        return ranges
    doc = json.load(open(provider_json))
    for p in doc.get('providers', []):
        if p.get('type') != 'unihex' or p.get('filter'):
            continue
        for o in p.get('size_overrides', []):
            ranges.append((ord(o['from']), ord(o['to']), o['left'], o['right']))
    return ranges

def dims(bit_width, rows, overrides, cp):
    for lo, hi, left, right in overrides:
        if lo <= cp <= hi:
            return left, right
    mask = 0
    for r in rows:
        mask |= r
    if mask == 0:
        return 0, bit_width
    return nlz(mask), 31 - ntz(mask)

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('inputs', nargs='+')
    ap.add_argument('--provider-json')
    ap.add_argument('--font-json', required=True)
    ap.add_argument('--out-textures', required=True)
    ap.add_argument('--dummy-model', required=True)
    ap.add_argument('--texture-key-prefix', default='bluemap-entities:font/unifont_')
    args = ap.parse_args()

    glyphs = {}
    for path in args.inputs:
        if path.endswith('.zip'):
            with zipfile.ZipFile(path) as z:
                for name in sorted(z.namelist()):
                    if name.endswith('.hex'):
                        print(f'reading {path}!{name}')
                        parse_hex_stream(z.read(name), glyphs)
        else:
            print(f'reading {path}')
            parse_hex_stream(open(path, 'rb').read(), glyphs)
    print(f'{len(glyphs)} unifont glyphs parsed')

    overrides = load_overrides(args.provider_json)
    print(f'{len(overrides)} size-override ranges')

    font = json.load(open(args.font_json))
    covered = {ord(k[0]) if len(k) == 1 else int.from_bytes(k.encode('utf-32-be')[-4:], 'big')
               for k in font['glyphs']}

    todo = sorted(cp for cp in glyphs if cp not in covered)
    print(f'{len(todo)} glyphs to pack (rest shadowed by bitmap/space providers)')

    tex_base = len(font['textures'])
    atlases, entries = [], {}
    img, px, x, y, tex_i = None, None, 0, 0, -1

    def new_atlas():
        nonlocal img, px, x, y, tex_i
        if img is not None:
            atlases.append(img)
        img = Image.new('RGBA', (ATLAS_W, ATLAS_W), (0, 0, 0, 0))
        px = img.load()
        x, y, tex_i = 0, 0, tex_i + 1
    new_atlas()

    def place(w_store):
        nonlocal x, y
        if x + w_store > ATLAS_W:
            x, y = 0, y + CELL_H
            if y + CELL_H > ATLAS_W:
                new_atlas()
        px0, py0 = x, y
        x += w_store
        return px0, py0

    # vanilla missing glyph: 5x8 white outline box, advance 6, drawn at native 1x
    mx, my = place(5)
    for j in range(8):
        for i in range(5):
            if i == 0 or i == 4 or j == 0 or j == 7:
                px[mx + i, my + j] = (255, 255, 255, 255)
    font['missing'] = {'tex': tex_base + tex_i, 'u': mx, 'v': my, 'w': 5, 'h': 8,
                       'texW': ATLAS_W, 'texH': ATLAS_W, 'height': 8, 'ascent': 7,
                       'advance': 6}

    for cp in todo:
        bit_width, rows = glyphs[cp]
        left, right = dims(bit_width, rows, overrides, cp)
        width = right - left + 1
        w_blit = min(width, bit_width - left) if left < bit_width else 0
        gx, gy = place(max(width, 1))
        for r in range(16):
            bits = rows[r]
            for c in range(w_blit):
                if bits >> (31 - (left + c)) & 1:
                    px[gx + c, gy + r] = (255, 255, 255, 255)
        entries[chr(cp)] = {'tex': tex_base + tex_i, 'u': gx, 'v': gy, 'w': width, 'h': 16,
                            'texW': ATLAS_W, 'texH': ATLAS_W, 'height': 8, 'ascent': 7,
                            'advance': width / 2 + 1, 'boldOffset': 0.5}
    atlases.append(img)

    # crop last atlas to used height and fix texH on its glyph entries
    used_h = y + CELL_H
    atlases[-1] = atlases[-1].crop((0, 0, ATLAS_W, used_h))
    last_tex = tex_base + tex_i
    for e in entries.values():
        if e['tex'] == last_tex:
            e['texH'] = used_h
    if font.get('missing', {}).get('tex') == last_tex:
        font['missing']['texH'] = used_h

    import os
    os.makedirs(args.out_textures, exist_ok=True)
    tex_keys = []
    for i, a in enumerate(atlases):
        out = f'{args.out_textures}/unifont_{i}.png'
        a.save(out, optimize=True)
        tex_keys.append(f'{args.texture_key_prefix}{i}')
        print(f'wrote {out} ({a.width}x{a.height})')

    font['textures'].extend(tex_keys)
    font['glyphs'].update(entries)
    json.dump(font, open(args.font_json, 'w'), ensure_ascii=False, separators=(',', ':'))
    print(f'updated {args.font_json}: {len(font["glyphs"])} glyphs, {len(font["textures"])} textures')

    dummy = json.load(open(args.dummy_model))
    for i, k in enumerate(tex_keys):
        dummy['textures'][f'unifont_{i}'] = k
    json.dump(dummy, open(args.dummy_model, 'w'), indent=2)
    print(f'updated {args.dummy_model}')

if __name__ == '__main__':
    main()
