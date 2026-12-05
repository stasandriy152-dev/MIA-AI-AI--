"""Restyles Sofia's dress and hair colours in sofia.glb (textures only; mesh, rig and clips untouched).

The dress is found as the large low-saturation grey patches of the base colour atlas (thin dark parts such
as the glasses frames are excluded by size), the hair as the warm dark-brown texels. Fabric folds and hair
strands are kept: only the colour ramp changes, plus a soft sheen (slightly lower roughness) on the dress.

Usage: python3 restyle_sofia.py in.glb out.glb --dress wine|black|emerald|navy|none --hair chestnut|none
"""
import argparse, io, sys
import numpy as np
from PIL import Image, ImageFilter
sys.path.insert(0, __import__('os').path.dirname(__file__))
from enhance_sofia import read_glb, write_glb

DRESS = {  # (shadow colour, light colour, roughness)
    'wine':    ((0.10, 0.015, 0.035), (0.62, 0.12, 0.20), 0.72),
    'black':   ((0.012, 0.010, 0.016), (0.20, 0.18, 0.24), 0.68),
    'emerald': ((0.01, 0.07, 0.05), (0.10, 0.48, 0.34), 0.72),
    'navy':    ((0.01, 0.02, 0.08), (0.16, 0.24, 0.55), 0.72),
}


def soft(m, rad):
    return np.asarray(Image.fromarray((m * 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(rad))).astype(np.float32) / 255


def masks(a):
    r, g, b = a[..., 0], a[..., 1], a[..., 2]
    mx = a.max(-1); mn = a.min(-1); s = (mx - mn) / (mx + 1e-6)
    dress = ((s < 0.22) & (b >= r - 0.02) & (mx > 0.10) & (mx < 0.55)).astype(np.float32)
    big = soft(dress, 6) > 0.72                      # only large fabric patches survive
    near_big = soft(big.astype(np.float32), 8) > 0.03  # grow back to the patch edges (no grey seams)
    loose = (s < 0.40) & (mx < 0.80) & (mx > 0.05) & ((r - b) < 0.05)  # never warm skin
    dress = soft((near_big & loose).astype(np.float32), 0.8)
    hair = ((mx < 0.5) & (r > b + 0.03) & (s > 0.18)).astype(np.float32)
    # Keep away from skin islands: their padding is brown too, and darkening it shows as seams on the legs.
    skin = ((r > g) & (g > b) & (mx > 0.40) & (s > 0.05) & (s < 0.60)).astype(np.float32)
    near_skin = np.clip(soft(skin, 4) * 4, 0, 1)
    hair = soft(hair, 1.0) * (1 - dress) * (1 - near_skin)
    return dress, hair


def ramp(lum, lo, hi):
    t = np.clip(lum, 0, 1)[..., None]
    lo = np.array(lo, np.float32); hi = np.array(hi, np.float32)
    return lo + (hi - lo) * (t ** 0.9)


def main():
    ap = argparse.ArgumentParser(); ap.add_argument('src'); ap.add_argument('dst')
    ap.add_argument('--dress', default='wine'); ap.add_argument('--hair', default='chestnut')
    o = ap.parse_args()
    j, binc = read_glb(o.src)
    blobs = [bytes(binc[bv.get('byteOffset', 0):bv.get('byteOffset', 0) + bv['byteLength']]) for bv in j['bufferViews']]
    pbr = j['materials'][0]['pbrMetallicRoughness']
    bi = j['textures'][pbr['baseColorTexture']['index']]['source']
    mi = j['textures'][pbr['metallicRoughnessTexture']['index']]['source']
    load = lambda i: Image.open(io.BytesIO(blobs[j['images'][i]['bufferView']])).convert('RGB')
    a = np.asarray(load(bi)).astype(np.float32) / 255
    dress, hair = masks(a)
    out = a.copy()
    lum = a.mean(-1)
    if o.dress != 'none':
        lo, hi, _ = DRESS[o.dress]
        # Multiply the knit detail onto the new colour, so folds and the fabric weave stay visible.
        ref = np.median(lum[dress > 0.5]) if (dress > 0.5).any() else 0.3
        mid = (np.array(lo, np.float32) + np.array(hi, np.float32)) * 0.5
        col = np.clip(0.78 * mid * (lum / ref)[..., None] ** 1.15, 0, 1)
        out = out * (1 - dress[..., None]) + col * dress[..., None]
    if o.hair == 'chestnut':
        # Deep chestnut with caramel strands: dark texels go richer, light strands warm highlights.
        t = np.clip(lum / 0.5, 0, 1)
        col = ramp(t, (0.035, 0.016, 0.010), (0.55, 0.33, 0.20))
        detail = a / (lum[..., None] + 1e-4) * lum[..., None]          # keep per-strand variation
        col = col * 0.8 + detail * 0.2
        out = out * (1 - hair[..., None]) + col * hair[..., None]
    base = Image.fromarray((np.clip(out, 0, 1) * 255 + 0.5).astype(np.uint8))
    mr_img = load(mi); mr = np.asarray(mr_img).astype(np.float32) / 255
    size = mr.shape[:2][::-1]
    rs = lambda m: np.asarray(Image.fromarray((m * 255).astype(np.uint8)).resize(size, Image.BILINEAR)).astype(np.float32) / 255
    if o.dress != 'none':
        d = rs(dress); mr[..., 1] = mr[..., 1] * (1 - d) + DRESS[o.dress][2] * d
    for i, im in ((bi, base), (mi, Image.fromarray((np.clip(mr, 0, 1) * 255 + 0.5).astype(np.uint8)))):
        b = io.BytesIO(); im.save(b, 'JPEG', quality=92, optimize=True)
        blobs[j['images'][i]['bufferView']] = b.getvalue()
    write_glb(o.dst, j, blobs)


if __name__ == '__main__':
    main()
