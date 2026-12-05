"""Makes Sofia's shoulders a little wider by lengthening both clavicle (Shoulder) bones.

The LeftArm/RightArm joints move outward along the clavicle by --amount metres; every vertex follows by its
skin weight to the arm chain (and half its weight to the clavicle), the inverse bind matrices of the arm
chain are shifted to match, and the arm translation keys of every clip are lengthened the same way, so all
animations stay correct.

Usage: python3 widen_shoulders.py in.glb out.glb [--amount 0.015]
"""
import argparse, os, struct, sys
import numpy as np
sys.path.insert(0, os.path.dirname(__file__))
from enhance_sofia import read_glb, write_glb


def main():
    ap = argparse.ArgumentParser(); ap.add_argument('src'); ap.add_argument('dst')
    ap.add_argument('--amount', type=float, default=0.015)
    o = ap.parse_args()
    j, binc = read_glb(o.src)
    blobs = [bytearray(binc[bv.get('byteOffset', 0):bv.get('byteOffset', 0) + bv['byteLength']]) for bv in j['bufferViews']]

    def view(idx, dtype, n):
        a = j['accessors'][idx]; off = a.get('byteOffset', 0)
        cnt = a['count'] * n
        return a, np.frombuffer(bytes(blobs[a['bufferView']][off:off + cnt * np.dtype(dtype).itemsize]), dtype).reshape(-1, n).copy()

    def store(idx, arr):
        a = j['accessors'][idx]; off = a.get('byteOffset', 0)
        raw = arr.astype(np.float32).tobytes()
        blobs[a['bufferView']][off:off + len(raw)] = raw
        if 'min' in a: a['min'] = arr.min(0).tolist(); a['max'] = arr.max(0).tolist()

    nodes = j['nodes']; skin = j['skins'][0]; joints = skin['joints']
    byname = {n.get('name'): i for i, n in enumerate(nodes)}
    _, IBM = view(skin['inverseBindMatrices'], np.float32, 16)
    IBM = IBM.reshape(-1, 4, 4).transpose(0, 2, 1).copy()              # column-major -> row-major
    jindex = {nid: k for k, nid in enumerate(joints)}
    bindpos = lambda nid: np.linalg.inv(IBM[jindex[nid]])[:3, 3]

    prim = j['meshes'][0]['primitives'][0]
    pacc = prim['attributes']['POSITION']
    _, P = view(pacc, np.float32, 3)
    ja = j['accessors'][prim['attributes']['JOINTS_0']]
    jdt = {5121: np.uint8, 5123: np.uint16}[ja['componentType']]
    _, J = view(prim['attributes']['JOINTS_0'], jdt, 4)
    wa = j['accessors'][prim['attributes']['WEIGHTS_0']]
    wdt = {5126: np.float32, 5121: np.uint8, 5123: np.uint16}[wa['componentType']]
    _, Wt = view(prim['attributes']['WEIGHTS_0'], wdt, 4)
    Wt = Wt.astype(np.float32)
    if wdt is not np.float32: Wt /= np.iinfo(wdt).max

    def chain(nid):
        out = [nid]
        for c in nodes[nid].get('children', []): out += chain(c)
        return out

    for side in ('Left', 'Right'):
        sh = byname[f'mixamorig:{side}Shoulder']; arm = byname[f'mixamorig:{side}Arm']
        d_vec = bindpos(arm) - bindpos(sh)
        length = np.linalg.norm(d_vec)
        delta = d_vec / length * o.amount
        arm_chain = [n for n in chain(arm) if n in jindex]
        arm_k = np.array([jindex[n] for n in arm_chain])
        w_arm = (Wt * np.isin(J, arm_k)).sum(1)
        w_sh = (Wt * (J == jindex[sh])).sum(1)
        P += np.outer(np.clip(w_arm + 0.5 * w_sh, 0, 1), delta)
        T = np.eye(4); T[:3, 3] = -delta
        for k in arm_k: IBM[k] = IBM[k] @ T
        f = 1 + o.amount / length
        nodes[arm]['translation'] = (np.array(nodes[arm].get('translation', [0, 0, 0])) * f).tolist()
        for anim in j['animations']:
            for ch in anim['channels']:
                if ch['target']['node'] == arm and ch['target']['path'] == 'translation':
                    out = anim['samplers'][ch['sampler']]['output']
                    _, V = view(out, np.float32, 3)
                    store(out, V * f)
        print(side, 'clavicle', round(float(length), 4), '->', round(float(length + o.amount), 4), 'delta', delta.round(4))
    store(pacc, P)
    raw = IBM.transpose(0, 2, 1).reshape(-1, 16).astype(np.float32).tobytes()
    a = j['accessors'][skin['inverseBindMatrices']]; off = a.get('byteOffset', 0)
    blobs[a['bufferView']][off:off + len(raw)] = raw
    write_glb(o.dst, j, [bytes(b) for b in blobs])


if __name__ == '__main__':
    main()
