"""Builds Sofia's wardrobe assets: the base colour atlas (assets/wardrobe/wine.jpg) and two masks,
dress_mask.png and hair_mask.png. The app recolours dress and hair on the phone (SofiaWardrobe.decode) with
the same formula as below, multiplying the knit/fold and strand detail onto the new colour, and swaps the
model's baseColorMap at runtime. Prints the reference brightness values used by the app (DRESS_REF, HAIR_REF).
Pass --previews to also write a JPEG per dress colour for checking.

Usage: python3 make_wardrobe.py sofia.glb out_dir
"""
import io, os, sys
import numpy as np
from PIL import Image
sys.path.insert(0, os.path.dirname(__file__))
from enhance_sofia import read_glb
from silk_hair import gblur, hair_mask

OUTFITS = {  # id: mid colour of the fabric (linear-ish sRGB 0..1); None = keep as in the GLB
    'wine': None,
    'black': (0.10, 0.095, 0.11),
    'emerald': (0.05, 0.27, 0.19),
    'navy': (0.08, 0.13, 0.31),
    'rose': (0.66, 0.34, 0.43),
    'white': (0.66, 0.645, 0.63),
}


def main(src, out_dir):
    j, binc = read_glb(src)
    pbr = j['materials'][0]['pbrMetallicRoughness']
    bi = j['textures'][pbr['baseColorTexture']['index']]['source']
    bv = j['bufferViews'][j['images'][bi]['bufferView']]
    raw = bytes(binc[bv.get('byteOffset', 0):bv.get('byteOffset', 0) + bv['byteLength']])
    a = np.asarray(Image.open(io.BytesIO(raw)).convert('RGB')).astype(np.float32) / 255
    r, g, b = a[..., 0], a[..., 1], a[..., 2]
    lum = a.mean(-1)
    wine = ((r > g * 1.5) & (b > g * 1.05) & (a.max(-1) < 0.85)).astype(np.float32)
    big = gblur(wine, 5) > 0.6
    near = gblur(big.astype(np.float32), 8) > 0.03
    dress = np.clip(gblur((near & (wine > 0)).astype(np.float32), 0.8), 0, 1)
    ref = float(np.median(lum[dress > 0.5]))
    hm = hair_mask(a) * (1 - np.clip(dress * 3, 0, 1))
    print('DRESS_REF', ref, 'HAIR_REF', float(np.median(lum[hm > 0.5])))
    os.makedirs(out_dir, exist_ok=True)
    Image.fromarray((dress * 255).astype(np.uint8)).save(os.path.join(out_dir, 'dress_mask.png'), optimize=True)
    Image.fromarray((hm * 255).astype(np.uint8)).save(os.path.join(out_dir, 'hair_mask.png'), optimize=True)
    for oid, mid in OUTFITS.items():
        if mid is not None and '--previews' not in sys.argv:
            continue
        if mid is None:
            out = a
        else:
            col = np.clip(np.array(mid, np.float32) * (lum / ref)[..., None] ** 1.1, 0, 1)
            out = a * (1 - dress[..., None]) + col * dress[..., None]
        Image.fromarray((np.clip(out, 0, 1) * 255 + 0.5).astype(np.uint8)).save(
            os.path.join(out_dir, f'{oid}.jpg'), 'JPEG', quality=88, optimize=True)
        print(oid, os.path.getsize(os.path.join(out_dir, f'{oid}.jpg')))


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2])
