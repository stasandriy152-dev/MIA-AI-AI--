"""Polishes Sofia's materials inside sofia.glb without touching the mesh, rig or animations.

What it changes (all in the textures / material, so it is fully reversible from git):
  * base colour: edge-aware smoothing of skin (removes the blotchy, scaly look of the Meshy bake
    while keeping eyes, lips, brows and the glasses sharp), a slightly warmer, healthier skin tone,
    a touch of blush on the cheeks/lips area via saturation, richer darker hair, a little global contrast;
  * roughness: skin 0.6 (soft sheen), hair 0.58 (soft glints), dress stays matte ~0.8;
  * normal map strength 0.55 (the baked normals exaggerate pores and fabric noise).

Usage: python3 enhance_sofia.py in.glb out.glb
"""
import io, json, struct, sys
import numpy as np
from PIL import Image, ImageFilter


def read_glb(path):
    d = open(path, 'rb').read()
    jl = struct.unpack('<I', d[12:16])[0]
    j = json.loads(d[20:20 + jl])
    b0 = 20 + jl + 8
    bl = struct.unpack('<I', d[20 + jl:24 + jl])[0]
    return j, bytearray(d[b0:b0 + bl])


def write_glb(path, j, blobs):
    # Re-pack every bufferView sequentially (images replaced by new bytes).
    out = bytearray()
    for i, bv in enumerate(j['bufferViews']):
        while len(out) % 4: out.append(0)
        data = blobs[i]
        bv['byteOffset'] = len(out); bv['byteLength'] = len(data)
        out += data
    while len(out) % 4: out.append(0)
    j['buffers'] = [{'byteLength': len(out)}]
    js = json.dumps(j, separators=(',', ':')).encode()
    js += b' ' * ((4 - len(js) % 4) % 4)
    total = 12 + 8 + len(js) + 8 + len(out)
    with open(path, 'wb') as f:
        f.write(struct.pack('<III', 0x46546C67, 2, total))
        f.write(struct.pack('<II', len(js), 0x4E4F534A)); f.write(js)
        f.write(struct.pack('<II', len(out), 0x004E4942)); f.write(out)


def hsv(a):
    mx = a.max(-1); mn = a.min(-1); d = mx - mn + 1e-6
    s = d / (mx + 1e-6)
    return mx, s


def masks(rgb):
    r, g, b = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    v, s = hsv(rgb)
    # Skin: warm, light, moderately saturated (r > g > b).
    skin = ((r > g) & (g > b) & (v > 0.40) & (s > 0.05) & (s < 0.60) & ((r - b) > 0.06)).astype(np.float32)
    # Hair: warm dark brown.
    hair = ((v < 0.45) & (r >= b) & (s > 0.18) & ~(skin > 0)).astype(np.float32)
    soft = lambda m, rad: np.asarray(Image.fromarray((m * 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(rad))).astype(np.float32) / 255
    return soft(skin, 3), soft(hair, 2)


def blur(rgb, rad):
    im = Image.fromarray((np.clip(rgb, 0, 1) * 255).astype(np.uint8))
    return np.asarray(im.filter(ImageFilter.GaussianBlur(rad))).astype(np.float32) / 255


def enhance_base(img):
    rgb = np.asarray(img.convert('RGB')).astype(np.float32) / 255
    skin, hair = masks(rgb)
    # Edge-aware skin smoothing: blend toward blur only where the local difference is small.
    bl = blur(rgb, 3.5)
    diff = np.abs(rgb - bl).max(-1)
    keep_detail = np.clip((diff - 0.06) / 0.06, 0, 1)          # eyes, lips, brows stay crisp
    w = (skin * (1 - keep_detail) * 0.9)[..., None]
    out = rgb * (1 - w) + bl * w
    # Warm, healthy skin: lift a little, more red/peach, less grey.
    warm = np.array([1.04, 0.995, 0.955], np.float32)
    lum = out.mean(-1, keepdims=True)
    skin_col = np.clip((lum + (out - lum) * 1.12) * warm * 0.97, 0, 1)
    out = out * (1 - skin[..., None]) + skin_col * skin[..., None]
    # Hair: a bit deeper and richer (chestnut), keeping strand detail.
    lum = out.mean(-1, keepdims=True)
    hair_col = np.clip((lum + (out - lum) * 1.25) * np.array([1.0, 0.94, 0.9], np.float32) * 0.93, 0, 1)
    out = out * (1 - hair[..., None]) + hair_col * hair[..., None]
    # Gentle global S-curve for depth.
    out = np.clip(out, 0, 1)
    out = out + 0.06 * np.sin((out - 0.5) * np.pi) * 0.5
    return Image.fromarray((np.clip(out, 0, 1) * 255 + 0.5).astype(np.uint8)), skin, hair


def enhance_mr(img, skin, hair):
    mr = np.asarray(img.convert('RGB')).astype(np.float32) / 255
    size = mr.shape[:2]
    rs = lambda m: np.asarray(Image.fromarray((m * 255).astype(np.uint8)).resize(size[::-1], Image.BILINEAR)).astype(np.float32) / 255
    s, h = rs(skin), rs(hair)
    rough = mr[..., 1]
    rough = rough * (1 - s) + 0.6 * s
    rough = rough * (1 - h) + 0.58 * h
    mr[..., 1] = rough
    mr[..., 2] = np.minimum(mr[..., 2], 0.02)                     # nothing on her is metal
    return Image.fromarray((np.clip(mr, 0, 1) * 255 + 0.5).astype(np.uint8))


def main(src, dst):
    j, binc = read_glb(src)
    blobs = [bytes(binc[bv.get('byteOffset', 0):bv.get('byteOffset', 0) + bv['byteLength']]) for bv in j['bufferViews']]
    mat = j['materials'][0]
    base_i = j['textures'][mat['pbrMetallicRoughness']['baseColorTexture']['index']]['source']
    mr_i = j['textures'][mat['pbrMetallicRoughness']['metallicRoughnessTexture']['index']]['source']
    load = lambda i: Image.open(io.BytesIO(blobs[j['images'][i]['bufferView']]))
    base, skin, hair = enhance_base(load(base_i))
    mr = enhance_mr(load(mr_i), skin, hair)
    for i, im in ((base_i, base), (mr_i, mr)):
        b = io.BytesIO(); im.save(b, 'JPEG', quality=92, optimize=True)
        blobs[j['images'][i]['bufferView']] = b.getvalue()
        j['images'][i]['mimeType'] = 'image/jpeg'
    mat['normalTexture']['scale'] = 0.55
    mat['pbrMetallicRoughness']['metallicFactor'] = 0.0
    write_glb(dst, j, blobs)


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2])
