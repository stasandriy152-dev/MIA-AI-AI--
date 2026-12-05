"""Builds stage.glb: a soft glowing backdrop behind Sofia and a contact shadow under her feet.

Both are unlit (KHR_materials_unlit) alpha-blended planes, so they fade into any theme background.
Usage: python3 make_stage.py out.glb
"""
import io, json, math, struct, sys
import numpy as np
from PIL import Image

def radial(size, color, alpha_center, power, glow_y=0.5):
    y, x = np.mgrid[0:size, 0:size].astype(np.float32) / (size - 1)
    r = np.sqrt((x - 0.5) ** 2 + ((y - glow_y) * 1.0) ** 2) / 0.5
    a = np.clip(1 - r, 0, 1) ** power * alpha_center
    img = np.zeros((size, size, 4), np.uint8)
    img[..., 0], img[..., 1], img[..., 2] = color
    img[..., 3] = (a * 255).astype(np.uint8)
    out = io.BytesIO(); Image.fromarray(img, 'RGBA').save(out, 'PNG', optimize=True); return out.getvalue()

def plane(center, u, v):
    c = np.array(center, np.float32); u = np.array(u, np.float32); v = np.array(v, np.float32)
    pos = np.array([c - u - v, c + u - v, c + u + v, c - u + v], np.float32)
    uv = np.array([[0, 1], [1, 1], [1, 0], [0, 0]], np.float32)
    n = np.cross(u, v); n = n / np.linalg.norm(n)
    nor = np.tile(n, (4, 1)).astype(np.float32)
    idx = np.array([0, 1, 2, 0, 2, 3], np.uint16)
    return pos, nor, uv, idx

def main(out):
    # Backdrop 3.6 m x 3.6 m, 0.7 m behind her, glow centred at chest height. Floor shadow 1.1 m wide.
    parts = [
        ('Backdrop', plane((0, 1.15, -0.7), (1.8, 0, 0), (0, 1.8, 0)), radial(256, (170, 90, 230), 0.55, 1.6, glow_y=0.42)),
        ('FloorShadow', plane((0, 0.002, 0.02), (0.55, 0, 0), (0, 0, -0.42)), radial(128, (0, 0, 0), 0.6, 1.4)),
        ('FloorGlow', plane((0, 0.001, 0.0), (1.1, 0, 0), (0, 0, -0.8)), radial(128, (190, 110, 255), 0.18, 2.0)),
    ]
    j = {'asset': {'version': '2.0', 'generator': 'sofia make_stage.py'}, 'extensionsUsed': ['KHR_materials_unlit'],
         'scene': 0, 'scenes': [{'nodes': []}], 'nodes': [], 'meshes': [], 'materials': [], 'textures': [], 'images': [],
         'samplers': [{'magFilter': 9729, 'minFilter': 9987, 'wrapS': 33071, 'wrapT': 33071}],
         'accessors': [], 'bufferViews': [], 'buffers': [{}]}
    b = bytearray()
    def view(data, target=None):
        while len(b) % 4: b.append(0)
        off = len(b); b.extend(data)
        bv = {'buffer': 0, 'byteOffset': off, 'byteLength': len(data)}
        if target: bv['target'] = target
        j['bufferViews'].append(bv); return len(j['bufferViews']) - 1
    def acc(arr, typ, comp, target):
        a = {'bufferView': view(arr.tobytes(), target), 'componentType': comp, 'count': len(arr), 'type': typ}
        if typ == 'VEC3': a['min'] = arr.min(0).tolist(); a['max'] = arr.max(0).tolist()
        j['accessors'].append(a); return len(j['accessors']) - 1
    for i, (name, (pos, nor, uv, idx), png) in enumerate(parts):
        j['images'].append({'bufferView': view(png), 'mimeType': 'image/png'})
        j['textures'].append({'source': i, 'sampler': 0})
        j['materials'].append({'name': name, 'alphaMode': 'BLEND', 'doubleSided': True,
                               'pbrMetallicRoughness': {'baseColorTexture': {'index': i}, 'metallicFactor': 0, 'roughnessFactor': 1},
                               'extensions': {'KHR_materials_unlit': {}}})
        prim = {'attributes': {'POSITION': acc(pos, 'VEC3', 5126, 34962), 'NORMAL': acc(nor, 'VEC3', 5126, 34962),
                               'TEXCOORD_0': acc(uv, 'VEC2', 5126, 34962)},
                'indices': acc(idx, 'SCALAR', 5123, 34963), 'material': i}
        j['meshes'].append({'name': name, 'primitives': [prim]})
        j['nodes'].append({'name': name, 'mesh': i}); j['scenes'][0]['nodes'].append(i)
    while len(b) % 4: b.append(0)
    j['buffers'][0]['byteLength'] = len(b)
    js = json.dumps(j, separators=(',', ':')).encode()
    while len(js) % 4: js += b' '
    with open(out, 'wb') as f:
        f.write(struct.pack('<III', 0x46546C67, 2, 28 + len(js) + len(b)))
        f.write(struct.pack('<II', len(js), 0x4E4F534A)); f.write(js)
        f.write(struct.pack('<II', len(b), 0x004E4942)); f.write(b)

if __name__ == '__main__':
    main(sys.argv[1])
