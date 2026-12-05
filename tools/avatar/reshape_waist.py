"""Widens Sofia's waist a little (the Meshy body has an unnaturally narrow waist).

Torso vertices (dress and skin texels, found through their UVs; hair strands are left alone) between the
hips and the bust are pushed out from the torso centre of their height slice. The push is a smooth bell
curve: strongest at the narrowest point, zero at the hips and the bust, so the silhouette stays smooth.
Works on the bind pose, so the rig, weights and every animation stay valid.

Usage: python3 reshape_waist.py in.glb out.glb [--amount 0.20] [--center 1.09] [--width 0.085]
       [--butt-amount 0.12]   (rear of the hips flatter; use --amount 0 on an already reshaped GLB)
"""
import argparse, io, sys, os
import numpy as np
from PIL import Image
sys.path.insert(0, os.path.dirname(__file__))
from enhance_sofia import read_glb, write_glb


def main():
    ap = argparse.ArgumentParser(); ap.add_argument('src'); ap.add_argument('dst')
    ap.add_argument('--amount', type=float, default=0.20)
    ap.add_argument('--center', type=float, default=1.09)   # metres, narrowest waist height in bind pose
    ap.add_argument('--width', type=float, default=0.085)
    ap.add_argument('--butt-amount', type=float, default=0.0)  # 0.12 = rear of the hips 12% flatter
    ap.add_argument('--butt-center', type=float, default=0.0)  # 0 = find the fullest point automatically
    ap.add_argument('--butt-width', type=float, default=0.07)
    ap.add_argument('--hips-amount', type=float, default=0.0)  # 0.08 = hips 8% narrower at the sides
    ap.add_argument('--hips-center', type=float, default=0.86)
    ap.add_argument('--hips-width', type=float, default=0.06)
    ap.add_argument('--profile', action='store_true')
    o = ap.parse_args()
    j, binc = read_glb(o.src)
    blobs = [bytes(binc[bv.get('byteOffset', 0):bv.get('byteOffset', 0) + bv['byteLength']]) for bv in j['bufferViews']]
    prim = j['meshes'][0]['primitives'][0]

    def acc(name):
        a = j['accessors'][prim['attributes'][name]]
        n = {'VEC2': 2, 'VEC3': 3}[a['type']]
        raw = blobs[a['bufferView']]
        off = a.get('byteOffset', 0)
        return a, np.frombuffer(raw[off:off + a['count'] * n * 4], np.float32).reshape(-1, n).copy()

    pa, P = acc('POSITION')
    _, UV = acc('TEXCOORD_0')
    pbr = j['materials'][0]['pbrMetallicRoughness']
    bi = j['textures'][pbr['baseColorTexture']['index']]['source']
    T = np.asarray(Image.open(io.BytesIO(blobs[j['images'][bi]['bufferView']])).convert('RGB')).astype(np.float32) / 255
    H, W = T.shape[:2]
    c = T[np.clip((UV[:, 1] * H).astype(int), 0, H - 1), np.clip((UV[:, 0] * W).astype(int), 0, W - 1)]
    r, g, b = c[:, 0], c[:, 1], c[:, 2]
    lum = c.max(1)
    skin = (r > g) & (g > b) & (lum > 0.4) & ((r - b) > 0.06)
    # Recoloured dress (run after restyle_sofia.py): wine/emerald/navy all have blue above green, hair never does.
    fabric = (b >= g * 1.05) & (lum > 0.05)
    seed = (skin | fabric)
    # Seam vertices (UVs on grey padding) take the class of their mesh neighbours, so no holes open;
    # hair strands only touch the body at the scalp, so they keep their own class.
    ia = j['accessors'][prim['indices']]
    idt = {5125: np.uint32, 5123: np.uint16}[ia['componentType']]
    raw_i = blobs[ia['bufferView']]; io_ = ia.get('byteOffset', 0)
    I = np.frombuffer(raw_i[io_:io_ + ia['count'] * np.dtype(idt).itemsize], idt).astype(np.int64).reshape(-1, 3)
    _, weld = np.unique(np.round(P, 5), axis=0, return_inverse=True)   # UV-split copies share a position
    weld = weld.reshape(-1); nw = weld.max() + 1
    e = np.concatenate([I[:, [0, 1]], I[:, [1, 2]], I[:, [2, 0]]]); e = weld[e]
    e = np.concatenate([e, e[:, ::-1]])
    w = np.zeros(nw); np.maximum.at(w, weld, seed.astype(float))
    deg = np.zeros(nw); np.add.at(deg, e[:, 0], 1)
    for _ in range(4):
        acc_ = np.zeros(nw); np.add.at(acc_, e[:, 0], w[e[:, 1]])
        w = np.maximum(w, acc_ / np.maximum(deg, 1))
    body = w[weld] > 0.5
    torso = body & (np.abs(P[:, 0]) < 0.3)

    lo, hi = o.center - 3 * o.width, o.center + 3 * o.width
    moved = 0
    step = 0.01
    for y in np.arange(lo, hi, step):
        m = torso & (P[:, 1] >= y) & (P[:, 1] < y + step)
        if m.sum() < 20: continue
        s = P[m]
        cx = (np.percentile(s[:, 0], 2) + np.percentile(s[:, 0], 98)) / 2
        cz = (np.percentile(s[:, 2], 2) + np.percentile(s[:, 2], 98)) / 2
        f = 1 + o.amount * np.exp(-0.5 * ((s[:, 1] - o.center) / o.width) ** 2)
        s[:, 0] = cx + (s[:, 0] - cx) * f
        s[:, 2] = cz + (s[:, 2] - cz) * f
        P[m] = s; moved += int(m.sum())
    if o.profile or o.butt_amount:
        prof = []
        for y in np.arange(0.6, 1.0, step):
            m = body & (P[:, 1] >= y) & (P[:, 1] < y + step) & (np.abs(P[:, 0]) < 0.25)
            if m.sum() < 20: continue
            s_ = P[m]
            prof.append((y, np.percentile(s_[:, 2], 1), np.percentile(s_[:, 2], 99)))
            if o.profile: print(round(y, 2), 'back', round(prof[-1][1], 3), 'front', round(prof[-1][2], 3))
        if o.butt_amount:
            bc = o.butt_center or min(prof, key=lambda t: t[1])[0] + step / 2
            print('butt centre', round(bc, 3))
            for y, zb, zf in prof:
                m = body & (P[:, 1] >= y) & (P[:, 1] < y + step) & (np.abs(P[:, 0]) < 0.3)
                s_ = P[m]
                cz = (zb + zf) / 2
                k = o.butt_amount * np.exp(-0.5 * ((s_[:, 1] - bc) / o.butt_width) ** 2)
                behind = s_[:, 2] < cz
                s_[behind, 2] = cz + (s_[behind, 2] - cz) * (1 - k[behind])
                # and a touch narrower at the back
                s_[behind, 0] = s_[behind, 0] * (1 - 0.3 * k[behind])
                P[m] = s_; moved += int(m.sum())
    if o.hips_amount:
        for y in np.arange(o.hips_center - 3 * o.hips_width, o.hips_center + 3 * o.hips_width, step):
            m = body & (P[:, 1] >= y) & (P[:, 1] < y + step) & (np.abs(P[:, 0]) < 0.3)
            if m.sum() < 20: continue
            s_ = P[m]
            cx = (np.percentile(s_[:, 0], 2) + np.percentile(s_[:, 0], 98)) / 2
            k = o.hips_amount * np.exp(-0.5 * ((s_[:, 1] - o.hips_center) / o.hips_width) ** 2)
            s_[:, 0] = cx + (s_[:, 0] - cx) * (1 - k)
            P[m] = s_; moved += int(m.sum())
    pa['min'] = P.min(0).tolist(); pa['max'] = P.max(0).tolist()
    raw = bytearray(blobs[pa['bufferView']]); off = pa.get('byteOffset', 0)
    raw[off:off + P.nbytes] = P.astype(np.float32).tobytes()
    blobs[pa['bufferView']] = bytes(raw)
    write_glb(o.dst, j, blobs)
    print('moved vertices:', moved)


if __name__ == '__main__':
    main()
