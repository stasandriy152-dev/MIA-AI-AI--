"""Builds a wallpaper pose whose lips move with REAL frames of Sofia instead of drawn mouth patches.

Input: a collage of frames of one pose that differ only by the mouth (closed / slightly open / wide open ...),
side by side. Steps:
  1. cut the collage at the seams (column jumps), keep the top of each frame as a 9:16 picture;
  2. upscale every frame x4 with Real-ESRGAN (spandrel + torch, CPU) and scale to WIDTH;
  3. find the face in every frame (MediaPipe) and align each to the base frame on the stable points
     (eyes, nose, forehead), so only the mouth area differs;
  4. paste each frame's lower face into the base with a soft mask;
  5. in-between mouth openings: a landmark morph (warp both ends to the in-between shape, then blend),
     so there are no double lips;
  6. write patches (only the changed pixels, soft alpha, lossy WebP) + portrait.json like make_poses.py.

Usage (python with mediapipe, opencv, numpy, torch, spandrel):
  python3 make_talk_pose.py collage.jpg out_pose_dir face_landmarker.task RealESRGAN_x4plus.pth \
      BASE CLOSED OPEN [SMILE]
  BASE/CLOSED/OPEN/SMILE are frame numbers (0 = leftmost). CLOSED = the least open talking frame,
  OPEN = the widest; SMILE (optional) = a closed-mouth smile frame for the mood smile.
"""
import json, os, sys
import numpy as np, cv2, torch
import mediapipe as mp
from mediapipe.tasks.python import vision, BaseOptions
from spandrel import ModelLoader
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'portrait'))
import make_live_portrait as mlp

WIDTH = 940
MOUTH_STEPS = (0.25, 0.5, 0.75, 1.0)   # morph positions CLOSED -> OPEN, one patch each
SMILE_STEPS = (0.5, 1.0)
STABLE = [33, 133, 362, 263, 1, 4, 6, 168, 197, 195, 5, 98, 327, 234, 454, 10, 151]
LOWER = [2, 98, 327, 205, 425, 61, 291, 57, 287, 212, 432, 202, 422, 210, 430, 169, 394, 148, 176, 152, 400, 377, 149, 378, 17, 0]

collage, out, lm_model, esrgan = sys.argv[1:5]
base_i, closed_i, open_i = map(int, sys.argv[5:8])
smile_i = int(sys.argv[8]) if len(sys.argv) > 8 else None
lmk = vision.FaceLandmarker.create_from_options(vision.FaceLandmarkerOptions(
    base_options=BaseOptions(model_asset_path=lm_model), output_face_blendshapes=True, num_faces=1))
net = ModelLoader().load_from_file(esrgan).model.eval()


def cut(img):
    g = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY).astype(np.float32)
    d = np.abs(np.diff(g, axis=1)).mean(0)
    n = int(round(img.shape[1] / (img.shape[0] * 0.35)))       # frames are ~0.35 as wide as tall
    seams = []
    for x in np.argsort(d)[::-1]:
        if all(abs(x - s) > 40 for s in seams): seams.append(int(x))
        if len(seams) == n - 1: break
    xs = [0] + sorted(seams) + [img.shape[1]]
    # drop 2 px on each side of a seam (blended edge)
    return [img[:, a + (2 if a else 0):b - (1 if b < img.shape[1] else 0)] for a, b in zip(xs, xs[1:])]


def upscale(rgb):
    x = torch.from_numpy(np.ascontiguousarray(rgb)).permute(2, 0, 1).float().div(255)[None]
    H, step, outs = x.shape[2], 220, []
    with torch.no_grad():
        for y in range(0, H, step):
            a, b = max(0, y - 16), min(H, y + step + 16)
            o = net(x[:, :, a:b])
            outs.append(o[:, :, (y - a) * 4:(y - a) * 4 + min(step, H - y) * 4])
    up = (torch.cat(outs, 2)[0].permute(1, 2, 0).clamp(0, 1) * 255).round().byte().numpy()
    return cv2.resize(up, (WIDTH, int(up.shape[0] * WIDTH / up.shape[1])), interpolation=cv2.INTER_AREA)


def detect(rgb):
    r = lmk.detect(mp.Image(image_format=mp.ImageFormat.SRGB, data=np.ascontiguousarray(rgb)))
    if not r.face_landmarks: raise SystemExit('no face found in a frame')
    return np.array([[p.x * rgb.shape[1], p.y * rgb.shape[0]] for p in r.face_landmarks[0]], np.float32)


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


def morph(A, pa, B, pb, a):
    H, W = A.shape[:2]
    both = np.r_[pa, pb]; x0, y0 = np.maximum(both.min(0) - 80, 0); x1, y1 = np.minimum(both.max(0) + 80, [W - 1, H - 1])
    border = np.array([[x, y] for x in np.linspace(x0, x1, 6) for y in (y0, y1)] +
                      [[x, y] for y in np.linspace(y0, y1, 6)[1:-1] for x in (x0, x1)], np.float32)
    PA, PB = np.r_[pa, border], np.r_[pb, border]
    P = PA * (1 - a) + PB * a; tri = Delaunay(P)
    return warp(A, PA, P, tri) * (1 - a) + warp(B, PB, P, tri) * a


frames = cut(cv2.cvtColor(cv2.imread(collage), cv2.COLOR_BGR2RGB))
need = sorted({base_i, closed_i, open_i} | ({smile_i} if smile_i is not None else set()))
up = {}
for i in need:
    f = frames[i]
    f = f[:min(f.shape[0], int(f.shape[1] * 16 / 9) + 8)]   # the top of the frame, a bit more than 9:16
    up[i] = upscale(f); print('upscaled frame', i, flush=True)
H = int(WIDTH * 16 / 9)
base = up[base_i][:H].astype(np.float32); pb = detect(base.astype(np.uint8))
aligned = {base_i: (base, pb)}
for i in need:
    if i == base_i: continue
    p = detect(up[i])
    M, _ = cv2.estimateAffinePartial2D(p[STABLE], pb[STABLE])
    w = cv2.warpAffine(up[i], M, (WIDTH, H), flags=cv2.INTER_CUBIC, borderMode=cv2.BORDER_REPLICATE).astype(np.float32)
    pw = (np.c_[p, np.ones(len(p))] @ M.T).astype(np.float32)
    m = np.zeros((H, WIDTH), np.uint8)
    for q in (pb, pw): cv2.fillConvexPoly(m, cv2.convexHull(q[LOWER].astype(np.int32)), 255)
    m = cv2.GaussianBlur(cv2.dilate(m, np.ones((10, 10), np.uint8)), (21, 21), 0).astype(np.float32)[:, :, None] / 255
    aligned[i] = (base * (1 - m) + w * m, pw)
    print('aligned frame', i, 'error px', round(float(np.abs(pw[STABLE] - pb[STABLE]).mean()), 1))

os.makedirs(out, exist_ok=True)
img = base / 255
cv2.imwrite(os.path.join(out, 'base.jpg'), cv2.cvtColor(base.astype(np.uint8), cv2.COLOR_RGB2BGR), [cv2.IMWRITE_JPEG_QUALITY, 88])


def patches(key, frm, to, steps):
    (A, pa), (B, pq) = aligned[frm], aligned[to]
    # only the lower face may change (the morph also smooths pixels around it a little)
    m = np.zeros((H, WIDTH), np.uint8)
    for q in (pb, pa, pq): cv2.fillConvexPoly(m, cv2.convexHull(q[LOWER].astype(np.int32)), 255)
    m = cv2.GaussianBlur(cv2.dilate(m, np.ones((10, 10), np.uint8)), (21, 21), 0).astype(np.float32)[:, :, None] / 255
    res = []
    for k, a in enumerate(steps):
        fr = img * (1 - m) + morph(A, pa[:468], B, pq[:468], a) / 255 * m
        keep = np.abs(fr - img).max(2, keepdims=True) > 4 / 255
        p = mlp.patch(img, np.where(keep, fr, img), f'{key}_{k + 1}.png', out)
        png = os.path.join(out, p['file']); im = cv2.imread(png, cv2.IMREAD_UNCHANGED)
        p['file'] = p['file'].replace('.png', '.webp')
        cv2.imwrite(os.path.join(out, p['file']), im, [cv2.IMWRITE_WEBP_QUALITY, 85]); os.remove(png)
        res.append(p)
    return res


xs, ys = pb[:468, 0], pb[:468, 1]
meta = {'width': WIDTH, 'height': H,
        'pivot': [float(pb[152, 0]), float(pb[152, 1])],
        'focus': [float(xs.mean()), float(ys.mean())], 'focus_at': float(ys.mean() / H),
        'face': [float(xs.min() - 0.15 * np.ptp(xs)), float(ys.min() - 0.35 * np.ptp(ys)),
                 float(xs.max() + 0.15 * np.ptp(xs)), float(ys.max() + 0.1 * np.ptp(ys))],
        'blink': [], 'wink': [],
        'mouth': patches('mouth', closed_i, open_i, MOUTH_STEPS),
        'smile': patches('smile', base_i, smile_i, SMILE_STEPS) if smile_i is not None else [],
        'real_mouth': True}
json.dump(meta, open(os.path.join(out, 'portrait.json'), 'w'), indent=1)
print('done', out)
