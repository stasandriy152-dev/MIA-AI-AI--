"""Builds a wallpaper pose from a SET of real photos of one pose (a grid collage: idle, eyes closed, wink, mouth open...).

Unlike make_talk_pose.py (which pasted only the lower face of a second frame, so it looked like a mouth stuck on the
photo), every state here is the WHOLE face of a real frame: eyes, brows, cheeks and lips all come from the same photo
of Sofia, and the steps in between are a landmark morph of the two real photos (no double lips, no drawn eyelids).

Steps:
  1. cut the grid at the white gutters, pick the tiles of the set;
  2. upscale every tile x4 with Real-ESRGAN (spandrel + torch, CPU) and scale to WIDTH;
  3. find the face in every tile (MediaPipe) and align it to the base tile on the stable points;
  4. blink / wink: the upper face (eyes + brows) morphs into the real closed-eye / wink photo;
     smile: the lower face of the SMILE tile (default: the wink photo, which smiles);
     mouth (talking): the whole face morphs into the real open-mouth photo, 4 steps;
  5. write patches (soft alpha, lossy WebP) + portrait.json for SofiaLivePortrait.

Usage (python with mediapipe, opencv, numpy, torch, spandrel):
  python3 make_frame_set.py collage.png ROWSxCOLS out_pose_dir face_landmarker.task RealESRGAN_x4plus.pth \
      base=0 blink=1 wink=2 open=3 [smile=2]
Tile numbers count row by row from the top left, starting at 0.
"""
import json, os, sys
import numpy as np, cv2, torch
import mediapipe as mp
from mediapipe.tasks.python import vision, BaseOptions
from spandrel import ModelLoader
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'portrait'))
import make_live_portrait as mlp

WIDTH = 940
MOUTH_STEPS = (0.3, 0.55, 0.8, 1.0)
LID_STEPS = (0.35, 0.7, 1.0)
SMILE_STEPS = (0.5, 1.0)
NOSE = [1, 2, 4, 5, 6, 168, 197, 195, 98, 327, 19, 94]
STABLE = [33, 133, 362, 263, 1, 4, 6, 168, 197, 195, 5, 98, 327, 234, 454, 10, 151]
OVAL = [10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288, 397, 365, 379, 378, 400, 377, 152, 148, 176, 149,
        150, 136, 172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109]


def grid_tiles(img, rows, cols):
    """Tiles of a grid collage; the gutters are the (near) white lines between them."""
    g = cv2.cvtColor(img, cv2.COLOR_RGB2GRAY).astype(np.float32)

    def cuts(profile, n):
        white = np.nonzero(profile > 200)[0]
        groups = np.split(white, np.nonzero(np.diff(white) > 1)[0] + 1) if len(white) else []
        groups = [gr for gr in groups if 0 < gr[0] and gr[-1] < len(profile) - 1]
        if len(groups) != n - 1:   # no clean gutters: equal split
            edges = [round(len(profile) * k / n) for k in range(n + 1)]
            return [(a + 2, b - 2) for a, b in zip(edges, edges[1:])]
        bounds = [0] + [v for gr in groups for v in (gr[0], gr[-1] + 1)] + [len(profile)]
        return [(bounds[2 * k] + 2, bounds[2 * k + 1] - 2) for k in range(n)]

    ys, xs = cuts(g.mean(1), rows), cuts(g.mean(0), cols)
    return [img[y0:y1, x0:x1] for y0, y1 in ys for x0, x1 in xs]


def upscale(net, rgb):
    x = torch.from_numpy(np.ascontiguousarray(rgb)).permute(2, 0, 1).float().div(255)[None]
    H, step, outs = x.shape[2], 220, []
    with torch.no_grad():
        for y in range(0, H, step):
            a, b = max(0, y - 16), min(H, y + step + 16)
            o = net(x[:, :, a:b])
            outs.append(o[:, :, (y - a) * 4:(y - a) * 4 + min(step, H - y) * 4])
    up = (torch.cat(outs, 2)[0].permute(1, 2, 0).clamp(0, 1) * 255).round().byte().numpy()
    return cv2.resize(up, (WIDTH, int(up.shape[0] * WIDTH / up.shape[1])), interpolation=cv2.INTER_AREA)


class Delaunay:
    def __init__(self, P):
        x0, y0 = P.min(0) - 5; x1, y1 = P.max(0) + 5
        sd = cv2.Subdiv2D((int(x0), int(y0), int(x1 - x0) + 1, int(y1 - y0) + 1))
        for p in P: sd.insert((float(p[0]), float(p[1])))
        tris = []
        for t in sd.getTriangleList():
            ii = []
            for q in t.reshape(3, 2):
                dist = np.abs(P - q).sum(1); j = int(dist.argmin())
                if dist[j] > 0.5: break
                ii.append(j)
            if len(ii) == 3: tris.append(ii)
        self.simplices = np.array(tris)


def warp(img, src, dst, tri):
    out = img.copy()
    for t in tri.simplices:
        d = dst[t]; x, y, w, h = cv2.boundingRect(d.astype(np.float32))
        if w <= 0 or h <= 0: continue
        M = cv2.getAffineTransform(src[t].astype(np.float32), (d - [x, y]).astype(np.float32))
        p = cv2.warpAffine(img, M, (w, h), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT)
        m = np.zeros((h, w), np.float32); cv2.fillConvexPoly(m, np.round(d - [x, y]).astype(np.int32), 1.0, cv2.LINE_AA)
        out[y:y + h, x:x + w] = out[y:y + h, x:x + w] * (1 - m[:, :, None]) + p * m[:, :, None]
    return out


def morph(A, pa, B, pb, a, t=None):
    """A (landmarks pa) -> B (landmarks pb) at a; B's face lands on the shape t (default pb)."""
    t = pb if t is None else t
    H, W = A.shape[:2]
    both = np.r_[pa, pb, t]; x0, y0 = np.maximum(both.min(0) - 80, 0); x1, y1 = np.minimum(both.max(0) + 80, [W - 1, H - 1])
    border = np.array([[x, y] for x in np.linspace(x0, x1, 6) for y in (y0, y1)] +
                      [[x, y] for y in np.linspace(y0, y1, 6)[1:-1] for x in (x0, x1)], np.float32)
    PA, PB, PT = np.r_[pa, border], np.r_[pb, border], np.r_[t, border]
    P = PA * (1 - a) + PT * a; tri = Delaunay(P)
    return warp(A, PA, P, tri) * (1 - a) + warp(B, PB, P, tri) * a


def main():
    collage, grid, out, lm_model, esrgan = sys.argv[1:6]
    rows, cols = map(int, grid.lower().split('x'))
    roles = dict(a.split('=') for a in sys.argv[6:]); roles = {k: int(v) for k, v in roles.items()}
    roles.setdefault('smile', roles.get('wink'))
    lmk = vision.FaceLandmarker.create_from_options(vision.FaceLandmarkerOptions(
        base_options=BaseOptions(model_asset_path=lm_model), num_faces=1))
    net = ModelLoader().load_from_file(esrgan).model.eval()

    def detect(rgb):
        r = lmk.detect(mp.Image(image_format=mp.ImageFormat.SRGB, data=np.ascontiguousarray(rgb)))
        if not r.face_landmarks: raise SystemExit('no face found in a tile')
        return np.array([[p.x * rgb.shape[1], p.y * rgb.shape[0]] for p in r.face_landmarks[0]], np.float32)[:468]

    tiles = grid_tiles(cv2.cvtColor(cv2.imread(collage), cv2.COLOR_BGR2RGB), rows, cols)
    up = {}
    for i in sorted({v for v in roles.values() if v is not None}):
        up[i] = upscale(net, tiles[i]); print('upscaled tile', i, up[i].shape, flush=True)
    bi = roles['base']
    base = up[bi].astype(np.float32); H = base.shape[0]; pb = detect(up[bi])
    aligned = {bi: (base, pb)}
    for i in up:
        if i == bi: continue
        p = detect(up[i])
        M, _ = cv2.estimateAffinePartial2D(p[STABLE], pb[STABLE])
        w = cv2.warpAffine(up[i], M, (WIDTH, H), flags=cv2.INTER_CUBIC, borderMode=cv2.BORDER_REPLICATE).astype(np.float32)
        pw = (np.c_[p, np.ones(len(p))] @ M.T).astype(np.float32)
        aligned[i] = (w, pw)
        print('aligned tile', i, 'error px', round(float(np.abs(pw[STABLE] - pb[STABLE]).mean()), 1), flush=True)

    os.makedirs(out, exist_ok=True)
    img = base / 255
    cv2.imwrite(os.path.join(out, 'base.jpg'), cv2.cvtColor(base.astype(np.uint8), cv2.COLOR_RGB2BGR), [cv2.IMWRITE_JPEG_QUALITY, 90])
    nose_y = float(pb[2, 1]) + 0.01 * float(np.ptp(pb[:, 1]))   # upper face = everything above the upper lip
    face_h = float(np.ptp(pb[:, 1]))

    def region(pts_list, part):
        m = np.zeros((H, WIDTH), np.uint8)
        for q in pts_list:
            # the face without its sides (hair falls over them differently on every photo), a bit taller at the top
            # for the brows
            o = q[OVAL].copy(); c = q[:, 0].mean()
            o[:, 0] = c + (o[:, 0] - c) * 0.8
            cy = q[:, 1].mean(); o[:, 1] = np.where(o[:, 1] > cy, cy + (o[:, 1] - cy) * 0.93, o[:, 1])   # stay above the chin line
            cv2.fillConvexPoly(m, cv2.convexHull(o.astype(np.int32)), 255)
            o[:, 1] -= 0.06 * face_h
            cv2.fillConvexPoly(m, cv2.convexHull(o.astype(np.int32)), 255)
        if part == 'upper': m[int(nose_y):] = 0
        if part == 'lower': m[:int(nose_y - 0.02 * face_h)] = 0
        return cv2.GaussianBlur(m, (61, 61), 0).astype(np.float32)[:, :, None] / 255

    upper_oval = [i for i in OVAL if pb[i, 1] < nose_y]

    def patches(key, to, steps, part):
        (A, pa), (B, pq) = aligned[bi], aligned[to]
        # Keep the head where it is on the base photo (the outline of the face and the nose are the base's), only
        # the expression comes from the other photo: so the glasses and the edges of the patch don't double.
        t = pq.copy(); t[OVAL + NOSE] = pa[OVAL + NOSE]
        if part == 'all':   # talking: the chin goes down a little with the open mouth, not as far as on the photo
            low = [i for i in OVAL if i not in upper_oval]
            t[low] = pa[low] + 0.35 * (pq[low] - pa[low])
        m = region((pb, t), part)
        res = []
        for k, a in enumerate(steps):
            fr = img * (1 - m) + morph(A, pa, B, pq, a, t) / 255 * m
            p = mlp.patch(img, fr, f'{key}_{k + 1}.png', out)
            png = os.path.join(out, p['file']); im = cv2.imread(png, cv2.IMREAD_UNCHANGED)
            p['file'] = p['file'].replace('.png', '.webp')
            cv2.imwrite(os.path.join(out, p['file']), im, [cv2.IMWRITE_WEBP_QUALITY, 88]); os.remove(png)
            res.append(p)
        print('patches', key, len(res), flush=True)
        return res

    xs, ys = pb[:, 0], pb[:, 1]
    meta = {'width': WIDTH, 'height': H,
            'pivot': [float(pb[152, 0]), float(pb[152, 1])],
            'focus': [float(xs.mean()), float(ys.mean())], 'focus_at': 0.36,
            'face': [float(xs.min() - 0.15 * np.ptp(xs)), float(ys.min() - 0.35 * np.ptp(ys)),
                     float(xs.max() + 0.15 * np.ptp(xs)), float(ys.max() + 0.1 * np.ptp(ys))],
            'blink': patches('blink', roles['blink'], LID_STEPS, 'upper') if 'blink' in roles else [],
            'wink': patches('wink', roles['wink'], LID_STEPS, 'upper') if 'wink' in roles else [],
            'mouth': patches('mouth', roles['open'], MOUTH_STEPS, 'all') if 'open' in roles else [],
            'smile': patches('smile', roles['smile'], SMILE_STEPS, 'lower') if roles.get('smile') is not None else [],
            'real_mouth': True}
    json.dump(meta, open(os.path.join(out, 'portrait.json'), 'w'), indent=1)
    print('done', out)


if __name__ == '__main__':
    main()
