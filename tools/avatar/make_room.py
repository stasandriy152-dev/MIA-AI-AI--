"""Builds room.glb: the "cosy room" scene around Sofia (the user's pick from the realism previews).

* Floor: a lit, slightly glossy dark-wood plane 14 m x 14 m. It receives the key light's real shadow.
* Back wall 3 m behind her: an unlit picture of an evening room (warm lamps, a window with blue evening
  light, a sofa silhouette), pre-blurred like a portrait lens would blur it, so the phone does not have
  to render depth of field.
* A faint contact shadow under her feet, which still grounds her where shadows are switched off.
Usage: python3 make_room.py out.glb
"""
import io, json, struct, sys
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

sys.path.insert(0, __import__('os').path.dirname(__file__))
from make_stage import plane, radial


def lamp(img, x, y, r, rgb, alpha):
    """Additive soft glow, like an out-of-focus light bulb."""
    yy, xx = np.mgrid[0:img.shape[0], 0:img.shape[1]].astype(np.float32)
    d = np.sqrt((xx - x) ** 2 + (yy - y) ** 2) / r
    a = (np.clip(1 - d, 0, 1) * alpha)[..., None]
    img[:] = img * (1 - a) + np.array(rgb, np.float32)[None, None] * a


def wall_texture():
    w, h = 1024, 512
    top, bottom = np.array([0x2b, 0x1d, 0x17], np.float32), np.array([0x4a, 0x30, 0x24], np.float32)
    t = np.linspace(0, 1, h, dtype=np.float32)[:, None, None]
    img = np.broadcast_to(top * (1 - t) + bottom * t, (h, w, 3)).copy()
    pil = Image.fromarray(img.astype(np.uint8)); d = ImageDraw.Draw(pil)
    d.rectangle([560, 190, 760, 420], fill=(0x2e, 0x3f, 0x52))            # window, evening blue
    d.rectangle([655, 190, 665, 420], fill=(0x2b, 0x1d, 0x17)); d.rectangle([560, 300, 760, 310], fill=(0x2b, 0x1d, 0x17))
    d.rectangle([300, 400, 560, 512], fill=(0x21, 0x15, 0x0f))            # sofa / shelf silhouette
    img = np.asarray(pil).astype(np.float32)
    lamp(img, 230, 300, 190, (255, 170, 90), 0.85)                       # floor lamp
    lamp(img, 230, 300, 45, (255, 235, 200), 1.0)
    lamp(img, 880, 330, 120, (255, 170, 90), 0.6)                        # table lamp
    for i in range(14):                                                  # string lights
        lamp(img, 60 + i * 70, 150 + (i % 3) * 10, 14, (255, 210, 150), 0.95)
    pil = Image.fromarray(np.clip(img, 0, 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(14))
    out = io.BytesIO(); pil.save(out, 'JPEG', quality=90, optimize=True); return out.getvalue()


def main(out):
    floor = plane((0, 0, 0), (7, 0, 0), (0, 0, -7))
    wall = plane((0, 1.5, -3.0), (3.0, 0, 0), (0, 1.5, 0))
    shadow = plane((0, 0.003, 0.02), (0.5, 0, 0), (0, 0, -0.38))
    j = {'asset': {'version': '2.0', 'generator': 'sofia make_room.py'}, 'extensionsUsed': ['KHR_materials_unlit'],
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

    def image(data, mime):
        j['images'].append({'bufferView': view(data), 'mimeType': mime})
        j['textures'].append({'source': len(j['images']) - 1, 'sampler': 0}); return len(j['textures']) - 1

    def add(name, geom, material):
        pos, nor, uv, idx = geom
        j['materials'].append(dict(name=name, **material))
        prim = {'attributes': {'POSITION': acc(pos, 'VEC3', 5126, 34962), 'NORMAL': acc(nor, 'VEC3', 5126, 34962),
                               'TEXCOORD_0': acc(uv, 'VEC2', 5126, 34962)},
                'indices': acc(idx, 'SCALAR', 5123, 34963), 'material': len(j['materials']) - 1}
        j['meshes'].append({'name': name, 'primitives': [prim]})
        j['nodes'].append({'name': name, 'mesh': len(j['meshes']) - 1}); j['scenes'][0]['nodes'].append(len(j['nodes']) - 1)

    # Lit floor (receives the shadow). Colour 0x3a2618 in linear space.
    lin = lambda c: (c / 255) ** 2.2
    add('Floor', floor, {'pbrMetallicRoughness': {'baseColorFactor': [lin(0x3a), lin(0x26), lin(0x18), 1],
                                                  'metallicFactor': 0, 'roughnessFactor': 0.7}})
    add('Wall', wall, {'pbrMetallicRoughness': {'baseColorTexture': {'index': image(wall_texture(), 'image/jpeg')},
                                                'metallicFactor': 0, 'roughnessFactor': 1},
                       'extensions': {'KHR_materials_unlit': {}}})
    add('FloorShadow', shadow, {'alphaMode': 'BLEND', 'doubleSided': True,
                                'pbrMetallicRoughness': {'baseColorTexture': {'index': image(radial(128, (0, 0, 0), 0.35, 1.4), 'image/png')},
                                                         'metallicFactor': 0, 'roughnessFactor': 1},
                                'extensions': {'KHR_materials_unlit': {}}})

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
