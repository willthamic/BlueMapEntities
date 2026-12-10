#!/usr/bin/env python3
"""Points every entitystate part without a renderer at "bluemap-entities:fixed".
BlueMap's default renderer can't be wrapped by an addon, and the fixed renderer is that same default
renderer inside the addon's filter, so the bluemap-entities.conf categories and the z-fight offset
apply to these entities too. Run again after pulling entitystates from upstream.

Usage: entitystate_patch.py <entitystates-dir>
"""
import json, os, sys

folder = sys.argv[1]
count = 0
for name in sorted(os.listdir(folder)):
    path = os.path.join(folder, name)
    state = json.load(open(path))
    missing = [part for part in state['parts'] if 'renderer' not in part]
    if not missing:
        continue
    for part in missing:
        part['renderer'] = 'bluemap-entities:fixed'
    with open(path, 'w') as f:
        json.dump(state, f, indent=2)
        f.write('\n')
    count += 1
print(f'patched {count} entitystates')
