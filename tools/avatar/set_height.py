"""Sets Sofia's height by scaling the armature root uniformly (mesh, bones and clips follow; proportions kept).

Usage: python3 set_height.py in.glb out.glb --height 1.80
"""
import argparse, os, sys
import numpy as np
sys.path.insert(0, os.path.dirname(__file__))
from enhance_sofia import read_glb, write_glb


def main():
    ap = argparse.ArgumentParser(); ap.add_argument('src'); ap.add_argument('dst')
    ap.add_argument('--height', type=float, required=True)
    o = ap.parse_args()
    j, binc = read_glb(o.src)
    blobs = [bytes(binc[bv.get('byteOffset', 0):bv.get('byteOffset', 0) + bv['byteLength']]) for bv in j['bufferViews']]
    pos = j['accessors'][j['meshes'][0]['primitives'][0]['attributes']['POSITION']]
    root = j['nodes'][j['scenes'][j.get('scene', 0)]['nodes'][0]]
    cur_scale = root.get('scale', [1, 1, 1])[1]
    cur_h = (pos['max'][1] - pos['min'][1]) * cur_scale
    f = o.height / cur_h * cur_scale
    root['scale'] = [f, f, f]
    print(f"height {cur_h:.3f} m -> {o.height:.3f} m (root scale {f:.4f})")
    write_glb(o.dst, j, blobs)


if __name__ == '__main__':
    main()
