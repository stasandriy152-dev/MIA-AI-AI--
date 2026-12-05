"""Makes Sofia's hair look silkier (textures only).

The Meshy bake paints hair as a speckled, bead-like pattern. Here every hair texel is averaged along its
local strand direction (found with a structure tensor, i.e. along the lines of equal brightness), which
turns the dots into continuous strands while keeping strand edges. Then a soft contrast curve and a
slightly lower roughness give a gentle sheen. Skin, eyes, glasses and the dress are not touched.

Usage: python3 silk_hair.py in.glb out.glb [--length 7]
"""
import argparse, io, os, sys
import numpy as np
from PIL import Image, ImageFilter
sys.path.insert(0, os.path.dirname(__file__))
from enhance_sofia import read_glb, write_glb


def gblur(a, r):
    """Separable Gaussian blur of a float image (numpy only)."""
    k = np.arange(-int(3 * r + 1), int(3 * r + 1) + 1, dtype=np.float32)
    k = np.exp(-0.5 * (k / r) ** 2); k /= k.sum()
    n = len(k) // 2
    p = np.pad(a, ((n, n), (0, 0)), mode='edge')
    a = sum(k[i] * p[i:i + a.shape[0]] for i in range(len(k)))
    p = np.pad(a, ((0, 0), (n, n)), mode='edge')
    return sum(k[i] * p[:, i:i + a.shape[1]] for i in range(len(k))).astype(np.float32)


def hair_mask(a):
    r, g, b = a[..., 0], a[..., 1], a[..., 2]
    mx = a.max(-1); mn = a.min(-1); s = (mx - mn) / (mx + 1e-6)
    hair = ((mx < 0.62) & (r > b + 0.02) & (g >= b) & (s > 0.15)).astype(np.float32)
    skin = ((r > g) & (g > b) & (mx > 0.55) & (s < 0.5)).astype(np.float32)
    near_skin = np.clip(gblur(skin, 3) * 3, 0, 1)
    return np.clip(gblur(hair, 1.0), 0, 1) * (1 - near_skin)


def main():
    ap = argparse.ArgumentParser(); ap.add_argument('src'); ap.add_argument('dst')
    ap.add_argument('--length', type=int, default=7)
    o = ap.parse_args()
    j, binc = read_glb(o.src)
    blobs = [bytes(binc[bv.get('byteOffset', 0):bv.get('byteOffset', 0) + bv['byteLength']]) for bv in j['bufferViews']]
    pbr = j['materials'][0]['pbrMetallicRoughness']
    bi = j['textures'][pbr['baseColorTexture']['index']]['source']
    mi = j['textures'][pbr['metallicRoughnessTexture']['index']]['source']
    load = lambda i: Image.open(io.BytesIO(blobs[j['images'][i]['bufferView']])).convert('RGB')
    a = np.asarray(load(bi)).astype(np.float32) / 255
    H, W = a.shape[:2]
    lum = a.mean(-1)
    gy, gx = np.gradient(gblur(lum, 0.8))
    jxx, jyy, jxy = gblur(gx * gx, 3), gblur(gy * gy, 3), gblur(gx * gy, 3)
    theta = 0.5 * np.arctan2(2 * jxy, jxx - jyy) + np.pi / 2       # along the strands
    dx, dy = np.cos(theta), np.sin(theta)
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    acc = np.zeros_like(a); wsum = 0.0
    for t in range(-o.length, o.length + 1):
        w = np.exp(-0.5 * (t / (o.length * 0.6)) ** 2)
        sx = np.clip((xx + t * dx + 0.5).astype(np.int32), 0, W - 1)
        sy = np.clip((yy + t * dy + 0.5).astype(np.int32), 0, H - 1)
        acc += a[sy, sx] * w; wsum += w
    silk = acc / wsum
    # Bring back some strand contrast and a soft highlight on the lighter strands.
    m_l = silk.mean(-1, keepdims=True)
    loc = gblur(m_l[..., 0], 4)[..., None]
    silk = np.clip(silk + (m_l - loc) * 0.6, 0, 1)
    silk = np.clip(silk * (1 + 0.25 * np.clip((m_l - 0.18) / 0.3, 0, 1)), 0, 1)
    hm = hair_mask(a)[..., None]
    out = a * (1 - hm) + silk * hm
    base = Image.fromarray((np.clip(out, 0, 1) * 255 + 0.5).astype(np.uint8))
    mr = np.asarray(load(mi)).astype(np.float32) / 255
    hmr = np.asarray(Image.fromarray((hm[..., 0] * 255).astype(np.uint8)).resize(mr.shape[1::-1], Image.BILINEAR)).astype(np.float32) / 255
    mr[..., 1] = mr[..., 1] * (1 - hmr) + 0.5 * hmr
    for i, im in ((bi, base), (mi, Image.fromarray((np.clip(mr, 0, 1) * 255 + 0.5).astype(np.uint8)))):
        bb = io.BytesIO(); im.save(bb, 'JPEG', quality=92, optimize=True)
        blobs[j['images'][i]['bufferView']] = bb.getvalue()
    write_glb(o.dst, j, blobs)


if __name__ == '__main__':
    main()
