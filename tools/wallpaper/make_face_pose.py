"""Builds a full "living face" pose from a set of real frames of one picture that differ only by the expression
(Стас's 12-tile sheet: calm, blink, wink, 3 mouth openings, O/U, listening, thinking, 2 smiles, surprise).

Every frame is aligned to the base frame on the stable face points (eyes corners, nose, forehead); only one
face area of it is used for each patch, so the rest of the photo never moves:
  blink / wink      - eye area, 3 levels morphed base -> closed (no double lids)
  mouth             - lower face, 6 levels: base -> slightly -> half -> wide, with morphed in-betweens
  think             - eye area of the "thinking" frame (eyes up)
  smile             - light smile (lower face), wide smile (whole face: the eyes squint too)
  surprise          - whole face (brows up, mouth open)
Patches = only the changed pixels, soft alpha, lossy WebP; portrait.json like make_poses.py.

Usage (python with mediapipe, opencv, numpy):
  python3 make_face_pose.py frames_dir out_pose_dir face_landmarker.task [base_photo]
Separate full-size expression photos (photo2.png .. photo12.png in frames_dir, same numbers) are used instead of the
sheet tiles where present: each is fitted on its own (eye corners + nose, the points an expression moves least) and
colour-matched on its own, since every file has its own crop and colours.
base_photo (optional): the full-size photo the sheet was made from. Then it is the base, frame 1 of the sheet is only
used to even out colour/light differences between the sheet and the photo (low-frequency difference added to every
frame), and the expressions are scaled onto the photo's face.
frames_dir holds already upscaled frames named by their number in the sheet: up1.png .. up12.png
(1 calm, 2 blink, 3 wink, 4 slightly open, 5 half open, 6 wide open, 9 thinking, 10 light smile,
11 wide smile, 12 surprise; 7 and 8 are not used: the O/U shape has no place in the loudness-driven lips,
and listening is done by the head tilt).
"""
import json, os, sys
import numpy as np, cv2
import mediapipe as mp
from mediapipe.tasks.python import vision, BaseOptions
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'portrait'))
import make_live_portrait as mlp

STABLE = [33, 133, 362, 263, 1, 4, 6, 168, 197, 195, 5, 98, 327, 234, 454, 10, 151, 109, 338]
# mouth and chin, but not the sides of the jaw (the head turns a little between frames: the jaw line would show twice)
LOWER = [2, 98, 327, 205, 425, 61, 291, 57, 287, 202, 422, 148, 176, 152, 400, 377, 17, 0]
# points around the mouth that don't move when it opens: for a second, local alignment of the mouth frames
MOUTH_ANCHORS = [1, 2, 4, 5, 98, 327, 97, 326, 205, 425, 50, 280, 36, 266, 203, 423]
# both eyes with lids, lashes and brows
EYES = [70, 63, 105, 66, 107, 55, 65, 52, 53, 46, 300, 293, 334, 296, 336, 285, 295, 282, 283, 276,
        33, 7, 163, 144, 145, 153, 154, 155, 133, 173, 157, 158, 159, 160, 161, 246,
        362, 382, 381, 380, 374, 373, 390, 249, 263, 466, 388, 387, 386, 385, 384, 398,
        111, 117, 118, 119, 120, 121, 340, 346, 347, 348, 349, 350, 6, 168]
OVAL = [10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288, 397, 365, 379, 378, 400, 377, 152, 148, 176, 149,
        150, 136, 172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109]

src, out, lm_model = sys.argv[1:4]
base_photo = sys.argv[4] if len(sys.argv) > 4 else None
lmk = vision.FaceLandmarker.create_from_options(vision.FaceLandmarkerOptions(
    base_options=BaseOptions(model_asset_path=lm_model), output_face_blendshapes=True, num_faces=1))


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


def warp(img, src_p, dst_p, tri):
    res = img.copy()
    for t in tri.simplices:
        d = dst_p[t]; x, y, w, h = cv2.boundingRect(d.astype(np.float32))
        if w <= 0 or h <= 0: continue
        M = cv2.getAffineTransform(src_p[t].astype(np.float32), (d - [x, y]).astype(np.float32))
        p = cv2.warpAffine(img, M, (w, h), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT)
        m = np.zeros((h, w), np.float32); cv2.fillConvexPoly(m, np.round(d - [x, y]).astype(np.int32), 1.0, cv2.LINE_AA)
        res[y:y + h, x:x + w] = res[y:y + h, x:x + w] * (1 - m[:, :, None]) + p * m[:, :, None]
    return res


def morph(A, pa, B, pb, a):
    """The in-between of two aligned frames: both warped to the in-between face shape, then blended."""
    if a <= 0: return A
    if a >= 1: return B
    H, W = A.shape[:2]
    both = np.r_[pa, pb]; x0, y0 = np.maximum(both.min(0) - 60, 0); x1, y1 = np.minimum(both.max(0) + 60, [W - 1, H - 1])
    border = np.array([[x, y] for x in np.linspace(x0, x1, 6) for y in (y0, y1)] +
                      [[x, y] for y in np.linspace(y0, y1, 6)[1:-1] for x in (x0, x1)], np.float32)
    PA, PB = np.r_[pa, border], np.r_[pb, border]
    P = PA * (1 - a) + PB * a; tri = Delaunay(P)
    return warp(A, PA, P, tri) * (1 - a) + warp(B, PB, P, tri) * a


base = cv2.cvtColor(cv2.imread(base_photo or os.path.join(src, 'up1.png')), cv2.COLOR_BGR2RGB).astype(np.float32)
H, W = base.shape[:2]
pb = detect(base.astype(np.uint8))
face_w = float(np.ptp(pb[:468, 0]))
frames = {1: (base, pb)}
# All sheet tiles are the same shot: the head has the same size in each. Fitting the scale per tile makes a laughing
# face (cheeks up, eyes shut) come out ~10% bigger, so: one transform sheet -> photo from the calm tile, and each
# other tile only shifted onto the calm tile (median of the stable points).
p1 = detect(cv2.cvtColor(cv2.imread(os.path.join(src, 'up1.png')), cv2.COLOR_BGR2RGB))
M1, _ = cv2.estimateAffinePartial2D(p1[STABLE], pb[STABLE])
PHOTO_ANCHORS = [33, 133, 362, 263, 168, 6, 197, 195, 1, 4, 5, 98, 327]
separate = set()
for n in ((1,) if base_photo else ()) + (2, 3, 4, 5, 6, 9, 10, 11, 12):
    photo = os.path.join(src, f'photo{n}.png')
    f = photo if (n != 1 and os.path.exists(photo)) else os.path.join(src, f'up{n}.png')
    if not os.path.exists(f): continue
    im = cv2.cvtColor(cv2.imread(f), cv2.COLOR_BGR2RGB)
    p = detect(im)
    if f == photo:
        separate.add(n)
        M, _ = cv2.estimateAffinePartial2D(p[PHOTO_ANCHORS], pb[PHOTO_ANCHORS])
    else:
        shift = np.median(p1[STABLE] - p[STABLE], axis=0)
        M = M1.copy(); M[:, 2] += M1[:, :2] @ shift
    w = cv2.warpAffine(im, M, (W, H), flags=cv2.INTER_CUBIC, borderMode=cv2.BORDER_REPLICATE).astype(np.float32)
    pw = (np.c_[p, np.ones(len(p))] @ M.T).astype(np.float32)
    frames[n if not (base_photo and n == 1) else 0] = (w, pw)
    print('frame', n, 'aligned, error px', round(float(np.abs(pw[STABLE] - pb[STABLE]).mean()), 1))
if base_photo and 0 in frames:
    # sheet vs photo: same picture, different colour/light -> match each channel (mean, contrast) on the skin of the
    # face (a spatial difference would bring hair/background edges onto the cheeks)
    skin = np.zeros((H, W), np.uint8)
    cv2.fillConvexPoly(skin, cv2.convexHull(pb[OVAL].astype(np.int32)), 255)
    skin = cv2.erode(skin, np.ones((int(face_w * 0.08) | 1,) * 2, np.uint8)) > 0
    ref = base[skin]
    def match(img, src_px):
        g = ref.std(0) / np.maximum(src_px.std(0), 1e-3); o = ref.mean(0) - src_px.mean(0) * g
        return np.clip(img * g + o, 0, 255), g, o
    s1 = frames[0][0][skin]
    for n in list(frames):
        if n in (0, 1): continue
        if n in separate:
            # its own colours: matched on its own (aligned) face skin
            fs = np.zeros((H, W), np.uint8)
            cv2.fillConvexPoly(fs, cv2.convexHull(frames[n][1][OVAL].astype(np.int32)), 255)
            fs = (cv2.erode(fs, np.ones((int(face_w * 0.08) | 1,) * 2, np.uint8)) > 0) & skin
            img, g, o = match(frames[n][0], frames[n][0][fs])
        else:
            img, g, o = match(frames[n][0], s1)
        frames[n] = (img, frames[n][1])
        print('frame', n, 'separate photo' if n in separate else 'sheet tile', 'colour gain', g.round(2))


LEFT_EYE = [33, 7, 163, 144, 145, 153, 154, 155, 133, 173, 157, 158, 159, 160, 161, 246]
RIGHT_EYE = [362, 382, 381, 380, 374, 373, 390, 249, 263, 466, 388, 387, 386, 385, 384, 398]


def mask(region, *pts):
    m = np.zeros((H, W), np.uint8)
    # eyes: each eye on its own, tight, so the glasses' rims (which sit a little differently in every frame) stay
    # the photo's own and don't show twice
    parts = [LEFT_EYE, RIGHT_EYE] if region is EYES else [LEFT_EYE, RIGHT_EYE, LOWER] if region is OVAL else [region]
    for part in parts:
        for q in pts:
            hull = cv2.convexHull(q[part].astype(np.int32))
            if part is not LOWER:   # grow the eye a bit up and down (lids, lashes)
                c = q[part].mean(0); hull = ((hull - c) * [1.15, 1.6] + c).astype(np.int32)
            cv2.fillConvexPoly(m, hull, 255)
    k = max(3, int(face_w * (0.02 if region is EYES else 0.03))) | 1
    m = cv2.GaussianBlur(cv2.dilate(m, np.ones((k, k), np.uint8)), (k * 2 + 1, k * 2 + 1), 0)
    return m.astype(np.float32)[:, :, None] / 255


os.makedirs(out, exist_ok=True)
img = base / 255
cv2.imwrite(os.path.join(out, 'base.jpg'), cv2.cvtColor(base.astype(np.uint8), cv2.COLOR_RGB2BGR), [cv2.IMWRITE_JPEG_QUALITY, 88])


def write(key, k, fr):
    keep = np.abs(fr - img).max(2, keepdims=True) > 4 / 255
    p = mlp.patch(img, np.where(keep, fr, img), f'{key}_{k}.png', out)
    png = os.path.join(out, p['file']); im = cv2.imread(png, cv2.IMREAD_UNCHANGED)
    p['file'] = p['file'].replace('.png', '.webp')
    cv2.imwrite(os.path.join(out, p['file']), im, [cv2.IMWRITE_WEBP_QUALITY, 85]); os.remove(png)
    return p


def local(n):
    """Frame n aligned once more on the points around the mouth (the whole-face alignment can be a few px off there)."""
    im, p = frames[n]
    if n == 1: return im, p
    # only a shift (a scale fitted on a smiling face would blow the mouth up)
    M = np.float32([[1, 0, 0], [0, 1, 0]]); M[:, 2] = np.median(pb[MOUTH_ANCHORS] - p[MOUTH_ANCHORS], axis=0)
    return (cv2.warpAffine(im, M, (W, H), flags=cv2.INTER_CUBIC, borderMode=cv2.BORDER_REPLICATE),
            (np.c_[p, np.ones(len(p))] @ M.T).astype(np.float32))


def step(key, k, a_id, b_id, t, region):
    """Patch k of key: t of the way from frame a_id to frame b_id, only inside region."""
    (A, pa), (B, pq) = (local(a_id), local(b_id)) if region is LOWER else (frames[a_id], frames[b_id])
    m = mask(region, pb, pa, pq)
    fr = img * (1 - m) + morph(A, pa[:468], B, pq[:468], t) / 255 * m
    return write(key, k, fr)


meta = {'width': W, 'height': H, 'blink': [], 'wink': [], 'mouth': [], 'smile': [], 'think': [], 'surprise': [],
        'real_mouth': True}
if 2 in frames: meta['blink'] = [step('blink', i + 1, 1, 2, t, EYES) for i, t in enumerate((0.4, 0.75, 1.0))]
if 3 in frames: meta['wink'] = [step('wink', i + 1, 1, 3, t, EYES) for i, t in enumerate((0.4, 0.75, 1.0))]
chain = [(1, 4, 0.5), (1, 4, 1.0), (4, 5, 0.5), (4, 5, 1.0), (5, 6, 0.5), (5, 6, 1.0)]
if all(n in frames for n in (4, 5, 6)):
    meta['mouth'] = [step('mouth', i + 1, a, b, t, LOWER) for i, (a, b, t) in enumerate(chain)]
if 9 in frames: meta['think'] = [step('think', 1, 1, 9, 1.0, EYES)]
if 10 in frames: meta['smile'].append(step('smile', 1, 1, 10, 1.0, LOWER))
if 11 in frames: meta['smile'].append(step('smile', 2, 1, 11, 1.0, OVAL))
if 12 in frames: meta['surprise'] = [step('surprise', 1, 1, 12, 1.0, OVAL)]
xs, ys = pb[:468, 0], pb[:468, 1]
meta.update({
    'pivot': [float(pb[152, 0]), float(pb[152, 1])],
    'focus': [float(xs.mean()), float(ys.mean())], 'focus_at': 0.36,
    'face': [float(xs.min() - 0.15 * np.ptp(xs)), float(ys.min() - 0.35 * np.ptp(ys)),
             float(xs.max() + 0.15 * np.ptp(xs)), float(ys.max() + 0.1 * np.ptp(ys))],
})
json.dump(meta, open(os.path.join(out, 'portrait.json'), 'w'), indent=1)
print('done', out, {k: len(v) for k, v in meta.items() if isinstance(v, list) and k not in ('pivot', 'focus', 'face')})
