"""Author procedural body clips for Sofia's Mixamo-rigged GLB and write a new GLB.

Usage: python3 sofia_clips.py in.glb out.glb
Base pose = first frame of Big_Heart_Gesture (natural standing). New clips are keyed at 30 fps.
World frame: character faces +Z, up +Y, her left = +X.
"""
import json, struct, sys, math
import numpy as np

FPS = 30

# ---------- quaternion helpers (x, y, z, w) ----------
def qmul(a, b):
    ax, ay, az, aw = a; bx, by, bz, bw = b
    return np.array([aw*bx + ax*bw + ay*bz - az*by,
                     aw*by - ax*bz + ay*bw + az*bx,
                     aw*bz + ax*by - ay*bx + az*bw,
                     aw*bw - ax*bx - ay*by - az*bz])
def qconj(q): return np.array([-q[0], -q[1], -q[2], q[3]])
def qaxis(axis, ang):
    a = np.asarray(axis, float); a = a / np.linalg.norm(a); s = math.sin(ang / 2)
    return np.array([a[0]*s, a[1]*s, a[2]*s, math.cos(ang / 2)])
def qnorm(q): return q / np.linalg.norm(q)
def qrot(q, v):
    p = np.array([v[0], v[1], v[2], 0.0]); return qmul(qmul(q, p), qconj(q))[:3]
def qbetween(u, v):
    u = u / np.linalg.norm(u); v = v / np.linalg.norm(v); d = float(np.dot(u, v))
    if d > 0.999999: return np.array([0, 0, 0, 1.0])
    if d < -0.999999:
        ax = np.cross(u, [1, 0, 0]);
        if np.linalg.norm(ax) < 1e-6: ax = np.cross(u, [0, 1, 0])
        return qaxis(ax, math.pi)
    ax = np.cross(u, v); return qnorm(np.array([ax[0], ax[1], ax[2], 1 + d]))

# ---------- GLB io ----------
def read_glb(path):
    d = open(path, 'rb').read()
    jl = struct.unpack('<I', d[12:16])[0]; j = json.loads(d[20:20+jl]); bo = 20 + jl
    bl = struct.unpack('<I', d[bo:bo+4])[0]; b = bytearray(d[bo+8:bo+8+bl]); return j, b

def accessor(j, b, i):
    a = j['accessors'][i]; bv = j['bufferViews'][a['bufferView']]
    n = {'SCALAR': 1, 'VEC3': 3, 'VEC4': 4}[a['type']]; assert a['componentType'] == 5126
    off = bv.get('byteOffset', 0) + a.get('byteOffset', 0)
    return np.frombuffer(bytes(b[off:off + a['count'] * n * 4]), dtype='<f4').reshape(a['count'], n).astype(float)

def write_glb(path, j, b):
    while len(b) % 4: b.append(0)
    j['buffers'][0]['byteLength'] = len(b)
    js = json.dumps(j, separators=(',', ':')).encode()
    while len(js) % 4: js += b' '
    total = 12 + 8 + len(js) + 8 + len(b)
    with open(path, 'wb') as f:
        f.write(struct.pack('<III', 0x46546C67, 2, total)); f.write(struct.pack('<II', len(js), 0x4E4F534A)); f.write(js)
        f.write(struct.pack('<II', len(b), 0x004E4942)); f.write(b)

def add_accessor(j, b, arr, typ, minmax=False):
    arr = np.asarray(arr, dtype='<f4')
    while len(b) % 4: b.append(0)
    off = len(b); b += arr.tobytes()
    j['bufferViews'].append({'buffer': 0, 'byteOffset': off, 'byteLength': arr.nbytes})
    acc = {'bufferView': len(j['bufferViews']) - 1, 'componentType': 5126, 'count': int(arr.shape[0]), 'type': typ}
    if minmax: acc['min'] = [float(arr.min())]; acc['max'] = [float(arr.max())]
    j['accessors'].append(acc); return len(j['accessors']) - 1

# ---------- skeleton ----------
class Skeleton:
    def __init__(self, j, b):
        self.j = j; self.nodes = j['nodes']
        self.idx = {n.get('name'): i for i, n in enumerate(self.nodes)}
        self.parent = {}
        for i, n in enumerate(self.nodes):
            for c in n.get('children', []): self.parent[c] = i
        self.T = {i: np.array(n.get('translation', [0, 0, 0]), float) for i, n in enumerate(self.nodes)}
        self.R = {i: np.array(n.get('rotation', [0, 0, 0, 1]), float) for i, n in enumerate(self.nodes)}
        self.S = {i: np.array(n.get('scale', [1, 1, 1]), float) for i, n in enumerate(self.nodes)}
        # Base pose = frame 0 of Big_Heart_Gesture.
        anim = next(a for a in j['animations'] if a['name'] == 'Big_Heart_Gesture')
        for ch in anim['channels']:
            s = anim['samplers'][ch['sampler']]; v = accessor(j, b, s['output'])[0]; n = ch['target']['node']
            {'translation': self.T, 'rotation': self.R, 'scale': self.S}[ch['target']['path']][n] = v.copy()
        self.animated = sorted({ch['target']['node'] for ch in anim['channels']})

    def n(self, name): return self.idx['mixamorig:' + name] if 'mixamorig:' + name in self.idx else self.idx[name]

    def world(self, R, T):
        """World rotation/position of every node for local pose (R, T). Scale assumed ~1."""
        WR, WP = {}, {}
        def go(i):
            if i in WR: return
            p = self.parent.get(i)
            if p is None: WR[i] = R[i]; WP[i] = T[i].copy(); return
            go(p); WR[i] = qmul(WR[p], R[i]); WP[i] = WP[p] + qrot(WR[p], T[i])
        for i in range(len(self.nodes)): go(i)
        return WR, WP

class Pose:
    """Mutable pose built on top of the base pose; rotations given about WORLD axes at a bone's pivot."""
    def __init__(self, sk):
        self.sk = sk; self.R = {k: v.copy() for k, v in sk.R.items()}; self.T = {k: v.copy() for k, v in sk.T.items()}
    def rot(self, bone, axis, ang):
        if abs(ang) < 1e-9: return
        i = self.sk.n(bone); WR, _ = self.sk.world(self.R, self.T)
        p = self.sk.parent.get(i); pw = WR[p] if p is not None else np.array([0, 0, 0, 1.0])
        # new_world = q * old_world  ->  new_local = pw^-1 * q * pw * old_local
        self.R[i] = qnorm(qmul(qmul(qmul(qconj(pw), qaxis(axis, ang)), pw), self.R[i]))
    def move(self, bone, delta):
        i = self.sk.n(bone); WR, _ = self.sk.world(self.R, self.T); p = self.sk.parent[i]
        self.T[i] = self.T[i] + qrot(qconj(WR[p]), np.asarray(delta, float))

    def plant_feet(self, base_world):
        """Two-bone IK so both feet stay where they are in the base pose (position and orientation)."""
        BR, BP = base_world
        for side in ('Left', 'Right'):
            up, lo, foot = self.sk.n(side + 'UpLeg'), self.sk.n(side + 'Leg'), self.sk.n(side + 'Foot')
            WR, WP = self.sk.world(self.R, self.T)
            H, K, A = WP[up], WP[lo], WP[foot]; target = BP[foot]
            l1 = np.linalg.norm(K - H); l2 = np.linalg.norm(A - K)
            d = min(np.linalg.norm(target - H), l1 + l2 - 1e-5)
            # Current knee angle and desired one (law of cosines), bend in the current leg plane.
            def ang(a, b, c): return math.acos(np.clip((a*a + b*b - c*c) / (2*a*b), -1, 1))
            cur = math.acos(np.clip(np.dot((H - K) / l1, (A - K) / l2), -1, 1)); want = ang(l1, l2, d)
            axis = np.cross(K - H, A - K)
            if np.linalg.norm(axis) < 1e-8: axis = qrot(WR[up], [1, 0, 0])
            self._rot_world_idx(lo, axis, cur - want)
            WR, WP = self.sk.world(self.R, self.T)
            self._rot_world_idx(up, None, None, q=qbetween(WP[foot] - WP[up], target - WP[up]))
            WR, WP = self.sk.world(self.R, self.T)
            # Restore foot world orientation.
            p = self.sk.parent[foot]; self.R[foot] = qnorm(qmul(qconj(WR[p]), BR[foot]))
    def reach(self, side, offset_from_head, bend_axis_hint):
        """Two-bone IK: put the wrist of `side` arm at head position + offset (world)."""
        up, lo, hand = self.sk.n(side + 'Arm'), self.sk.n(side + 'ForeArm'), self.sk.n(side + 'Hand')
        WR, WP = self.sk.world(self.R, self.T)
        target = WP[self.sk.n('Head')] + np.asarray(offset_from_head, float)
        S, E, W = WP[up], WP[lo], WP[hand]
        l1 = np.linalg.norm(E - S); l2 = np.linalg.norm(W - E); d = min(np.linalg.norm(target - S), l1 + l2 - 1e-4)
        cur = math.acos(np.clip(np.dot((S - E) / l1, (W - E) / l2), -1, 1))
        want = math.acos(np.clip((l1*l1 + l2*l2 - d*d) / (2*l1*l2), -1, 1))
        axis = np.cross(E - S, W - E)
        if np.linalg.norm(axis) < 1e-6: axis = np.asarray(bend_axis_hint, float)
        self._rot_world_idx(lo, axis, cur - want)
        WR, WP = self.sk.world(self.R, self.T)
        self._rot_world_idx(up, None, None, q=qbetween(WP[hand] - WP[up], target - WP[up]))
    def _rot_world_idx(self, i, axis, ang, q=None):
        WR, _ = self.sk.world(self.R, self.T); p = self.sk.parent.get(i)
        pw = WR[p] if p is not None else np.array([0, 0, 0, 1.0]); q = q if q is not None else qaxis(axis, ang)
        self.R[i] = qnorm(qmul(qmul(qmul(qconj(pw), q), pw), self.R[i]))

X, Y, Z = (1, 0, 0), (0, 1, 0), (0, 0, 1)
TAU = 2 * math.pi
def ease(x): x = min(1, max(0, x)); return x * x * (3 - 2 * x)
def bump(t, a, b, c, d):
    """0 before a, ramps up to 1 at b, holds, ramps down to 0 at d."""
    if t <= a or t >= d: return 0.0
    if t < b: return ease((t - a) / (b - a))
    if t <= c: return 1.0
    return 1 - ease((t - c) / (d - c))

def breathing(p, t, amp=1.0, period=4.2):
    b = math.sin(TAU * t / period) * amp
    p.rot('Spine1', X, -0.010 * b); p.rot('Spine2', X, -0.016 * b)
    p.rot('LeftShoulder', Z, 0.012 * b); p.rot('RightShoulder', Z, -0.012 * b)
    p.rot('Neck', X, 0.012 * b)

def weight_shift(p, t, amp, period):
    s = math.sin(TAU * t / period) * amp
    p.move('Hips', (0.018 * s, -0.004 * abs(s), 0)); p.rot('Hips', Z, -0.035 * s)
    p.rot('Spine', Z, 0.02 * s); p.rot('Spine2', Z, 0.02 * s); p.rot('Neck', Z, -0.015 * s)

def head_drift(p, t, amp=1.0):
    p.rot('Head', Y, amp * 0.05 * math.sin(TAU * t / 7.0 + 0.5) + amp * 0.02 * math.sin(TAU * t / 2.9))
    p.rot('Head', X, amp * 0.025 * math.sin(TAU * t / 5.3 + 1.1))
    p.rot('Head', Z, amp * 0.02 * math.sin(TAU * t / 6.1 + 2.0))

def arm_gesture(p, side, lift, spread, turn):
    """Bend the elbow forward by `lift` (rad), open the forearm outward by `spread`, rotate palm by `turn`."""
    sgn = 1 if side == 'Left' else -1
    p.rot(side + 'Arm', X, -0.22 * min(lift, 1.4))           # upper arm a little forward
    p.rot(side + 'Arm', Z, sgn * 0.03 * spread)                   # slightly away from body
    p.rot(side + 'ForeArm', X, -lift)                             # elbow bend, hand forward/up
    p.rot(side + 'ForeArm', Y, -sgn * 0.12 + sgn * 0.18 * spread) # forearm in front, opening a little
    p.rot(side + 'Hand', Y, sgn * turn)

CLIPS = {}
def clip(name, dur, loop=True, bones=None, plant=False):
    def deco(fn): CLIPS[name] = dict(fn=fn, dur=dur, loop=loop, bones=bones, plant=plant); return fn
    return deco

HEAD = ['Neck', 'Head']
UPPER = ['Spine', 'Spine1', 'Spine2', 'Neck', 'Head']

@clip('Idle', 8.4, plant=True)
def _(p, t):
    breathing(p, t); weight_shift(p, t, 0.35, 8.4); head_drift(p, t, 0.6)

@clip('Idle_WeightShift', 12.0, plant=True)
def _(p, t):
    breathing(p, t)
    s = bump(t, 0.5, 2.5, 5.0, 7.0) - 0.8 * bump(t, 6.5, 8.5, 10.5, 11.8)
    p.move('Hips', (0.035 * s, -0.008 * abs(s), 0)); p.rot('Hips', Z, -0.07 * s)
    p.rot('Spine', Z, 0.035 * s); p.rot('Spine2', Z, 0.035 * s); p.rot('Neck', Z, -0.03 * s)
    p.rot('LeftArm', Z, 0.04 * s); p.rot('RightArm', Z, 0.04 * s)
    head_drift(p, t, 0.6)

@clip('Talking', 7.2, plant=True)
def _(p, t):
    breathing(p, t, 0.8); weight_shift(p, t, 0.25, 7.2); head_drift(p, t, 0.8)
    r = 0.55 + 0.35 * math.sin(TAU * t / 2.4) * bump(t, 0.3, 1.2, 5.8, 6.9)
    l = 0.45 + 0.3 * math.sin(TAU * t / 1.8 + 1.3) * bump(t, 1.5, 2.5, 4.5, 6.0)
    arm_gesture(p, 'Right', 1.05 + 0.3 * math.sin(TAU * t / 3.6), r, 0.4 * math.sin(TAU * t / 2.4))
    arm_gesture(p, 'Left', 0.75 + 0.4 * bump(t, 1.5, 2.5, 4.5, 6.0) * (0.6 + 0.4 * math.sin(TAU * t / 1.8)), l, 0.3 * math.sin(TAU * t / 1.8 + 1.3))
    p.rot('Head', X, 0.03 * math.sin(TAU * t / 1.2))

@clip('Listening', 8.0, plant=True)
def _(p, t):
    breathing(p, t); weight_shift(p, t, 0.25, 8.0)
    p.rot('Neck', X, 0.04); p.rot('Head', Z, -0.08 - 0.02 * math.sin(TAU * t / 8.0)); head_drift(p, t, 0.4)

@clip('Thinking', 8.0, plant=True)
def _(p, t):
    breathing(p, t, 0.8); weight_shift(p, t, 0.3, 8.0)
    p.rot('Head', Y, 0.22); p.rot('Head', X, -0.12); p.rot('Head', Z, 0.07 + 0.02 * math.sin(TAU * t / 4.0))
    # Right hand up to the chin, left arm folded under it.
    p.rot('RightArm', X, -0.5); p.rot('RightForeArm', X, -1.2)   # pre-bend so the elbow points down/out
    p.reach('Right', (-0.02, -0.125, 0.135), (1, 0, 0))
    p.rot('RightHand', X, -0.5); p.rot('RightHand', Z, 0.3)
    p.rot('LeftArm', X, -0.2); p.rot('LeftArm', Y, 0.25)
    p.rot('LeftForeArm', X, -1.35); p.rot('LeftForeArm', Y, -0.85)

@clip('Idle_HandsBehind', 9.0, plant=True)
def _(p, t):
    # Standing straight, hands clasped behind the back, head tilted a little towards the user.
    breathing(p, t); weight_shift(p, t, 0.2, 9.0)
    for side, sgn in (('Left', 1), ('Right', -1)):
        p.rot(side + 'Shoulder', X, 0.06)
        p.rot(side + 'Arm', X, 0.32); p.rot(side + 'Arm', Z, sgn * 0.05)
        p.rot(side + 'ForeArm', X, 0.95); p.rot(side + 'ForeArm', Y, sgn * 0.95)
        p.rot(side + 'Hand', Y, sgn * 0.3)
    p.rot('Spine2', X, -0.03)
    p.rot('Head', Z, 0.11 + 0.015 * math.sin(TAU * t / 9.0)); p.rot('Head', X, 0.07); head_drift(p, t, 0.4)

def blend_from(p, before, bones, a):
    """Slerp-ish blend (nlerp) of the given bones from `before` rotations to the current pose by factor a."""
    for b in bones:
        i = p.sk.n(b); q0 = before[i]; q1 = p.R[i]
        if np.dot(q0, q1) < 0: q1 = -q1
        p.R[i] = qnorm(q0 * (1 - a) + q1 * a)

@clip('Nod', 1.3, loop=False, bones=HEAD)
def _(p, t):
    a = 0.16 * bump(t, 0.0, 0.25, 0.3, 0.6) + 0.11 * bump(t, 0.55, 0.8, 0.85, 1.25)
    p.rot('Neck', X, 0.35 * a); p.rot('Head', X, a)

@clip('HeadTilt', 2.6, loop=False, bones=HEAD)
def _(p, t):
    a = bump(t, 0.0, 0.6, 1.9, 2.6); p.rot('Head', Z, 0.16 * a); p.rot('Head', Y, -0.05 * a); p.rot('Neck', Z, 0.04 * a)

@clip('LookAround', 5.0, loop=False, bones=['Spine2', 'Neck', 'Head'])
def _(p, t):
    a = 0.4 * bump(t, 0.0, 0.8, 1.6, 2.4) - 0.4 * bump(t, 2.2, 3.0, 3.8, 5.0)
    p.rot('Spine2', Y, 0.25 * a); p.rot('Neck', Y, 0.35 * a); p.rot('Head', Y, 0.6 * a); p.rot('Head', X, -0.04 * abs(a))

for nm, sgn in (('TurnLeft', 1), ('TurnRight', -1)):
    def mk(sgn):
        def f(p, t):
            a = sgn * bump(t, 0.0, 0.7, 1.9, 2.8)
            p.rot('Spine', Y, 0.12 * a); p.rot('Spine1', Y, 0.12 * a); p.rot('Spine2', Y, 0.14 * a)
            p.rot('Neck', Y, 0.12 * a); p.rot('Head', Y, 0.15 * a)
        return f
    clip(nm, 2.8, loop=False, bones=UPPER)(mk(sgn))

@clip('Shy', 3.2, loop=False, bones=UPPER + ['LeftShoulder', 'RightShoulder'])
def _(p, t):
    a = bump(t, 0.0, 0.6, 2.4, 3.2)
    p.rot('Head', X, 0.17 * a); p.rot('Head', Y, -0.2 * a); p.rot('Head', Z, 0.08 * a)
    p.rot('LeftShoulder', Z, 0.06 * a); p.rot('RightShoulder', Z, -0.06 * a); p.rot('Spine2', X, 0.03 * a)

@clip('Laugh', 2.6, loop=False, bones=UPPER + ['LeftShoulder', 'RightShoulder'])
def _(p, t):
    a = bump(t, 0.0, 0.3, 2.0, 2.6); k = math.sin(TAU * t * 4.2) * a
    p.rot('Head', X, -0.12 * a + 0.03 * k); p.rot('Spine2', X, -0.03 * a + 0.015 * k)
    p.rot('LeftShoulder', Z, 0.03 * k); p.rot('RightShoulder', Z, -0.03 * k)

RENAME = {'Wave_for_Help_1': 'Wave', 'Big_Heart_Gesture': 'Gesture_Heart', 'Hand_on_Hip_Gesture': 'Gesture_HandOnHip',
          'Walking': 'Walking', 'walking_2': 'Walking_2'}
DROP = {'Running', 'Phone_Call_Gesture'}

def main(src, dst, only=None):
    j, b = read_glb(src)
    sk = Skeleton(j, b)
    base_world = sk.world(sk.R, sk.T)
    j['animations'] = [dict(a, name=RENAME.get(a['name'], a['name'])) for a in j['animations'] if a['name'] not in DROP]
    for name, c in CLIPS.items():
        if only and name not in only: continue
        n = int(round(c['dur'] * FPS)) + 1
        times = np.linspace(0, c['dur'], n)
        bones = [sk.n(x) for x in c['bones']] if c['bones'] else sk.animated
        rot = {i: [] for i in bones}; tr = {i: [] for i in bones}
        for t in times:
            tt = t % c['dur'] if c['loop'] and t >= c['dur'] - 1e-9 else t
            p = Pose(sk); c['fn'](p, tt)
            if c['plant']: p.plant_feet(base_world)
            for i in bones: rot[i].append(p.R[i]); tr[i].append(p.T[i])
        tacc = add_accessor(j, b, times.reshape(-1, 1), 'SCALAR', minmax=True)
        samplers, channels = [], []
        for i in bones:
            r = np.array(rot[i])
            for k in range(1, len(r)):  # keep quaternion hemisphere continuous
                if np.dot(r[k], r[k - 1]) < 0: r[k] = -r[k]
            samplers.append({'input': tacc, 'output': add_accessor(j, b, r, 'VEC4'), 'interpolation': 'LINEAR'})
            channels.append({'sampler': len(samplers) - 1, 'target': {'node': i, 'path': 'rotation'}})
            if c['bones'] is None or i == sk.n('Hips'):
                samplers.append({'input': tacc, 'output': add_accessor(j, b, np.array(tr[i]), 'VEC3'), 'interpolation': 'LINEAR'})
                channels.append({'sampler': len(samplers) - 1, 'target': {'node': i, 'path': 'translation'}})
        j['animations'].append({'name': name, 'samplers': samplers, 'channels': channels})
        print('clip', name, c['dur'], 's', len(channels), 'channels')
    # Drop buffer views no longer referenced (removed clips) by rebuilding the buffer.
    used_acc = set()
    for a in j['animations']:
        for s in a['samplers']: used_acc |= {s['input'], s['output']}
    for m in j['meshes']:
        for pr in m['primitives']:
            used_acc |= set(pr['attributes'].values()); used_acc.add(pr.get('indices', -1))
    for s in j.get('skins', []): used_acc.add(s.get('inverseBindMatrices', -1))
    used_acc.discard(-1)
    acc_map = {old: new for new, old in enumerate(sorted(used_acc))}
    new_acc = [j['accessors'][o] for o in sorted(used_acc)]
    used_bv = sorted({a['bufferView'] for a in new_acc} | {im['bufferView'] for im in j.get('images', [])})
    bv_map = {old: new for new, old in enumerate(used_bv)}
    nb = bytearray(); new_bv = []
    for o in used_bv:
        v = dict(j['bufferViews'][o]); data = b[v.get('byteOffset', 0):v.get('byteOffset', 0) + v['byteLength']]
        while len(nb) % 4: nb.append(0)
        v['byteOffset'] = len(nb); nb += data; new_bv.append(v)
    for a in new_acc: a['bufferView'] = bv_map[a['bufferView']]
    for im in j.get('images', []): im['bufferView'] = bv_map[im['bufferView']]
    for a in j['animations']:
        for s in a['samplers']: s['input'] = acc_map[s['input']]; s['output'] = acc_map[s['output']]
    for m in j['meshes']:
        for pr in m['primitives']:
            pr['attributes'] = {k: acc_map[v] for k, v in pr['attributes'].items()}
            if 'indices' in pr: pr['indices'] = acc_map[pr['indices']]
    for s in j.get('skins', []):
        if 'inverseBindMatrices' in s: s['inverseBindMatrices'] = acc_map[s['inverseBindMatrices']]
    j['accessors'] = new_acc; j['bufferViews'] = new_bv
    write_glb(dst, j, nb)
    print('animations:', [a['name'] for a in j['animations']])

if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2], set(sys.argv[3].split(',')) if len(sys.argv) > 3 else None)
