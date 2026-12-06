"""Builds the pose set of Sofia's live wallpaper (assets/wallpaper/poses/<id>/).

For every photo in a folder: finds the face (MediaPipe Face Landmarker), crops to 9:16 keeping the face in the upper
part, caps the width at 1080 px, and pre-renders the same small patches as the live photo (blink, wink, closed-lip
smile; no lips - the wallpaper doesn't talk) with tools/portrait/make_live_portrait.py.
Eyes already closed/winking or a mouth that is open/covered in the photo: those patches are skipped (they would
look wrong), which poses.json records as flags.

Usage (Python with mediapipe, opencv, numpy):
  python3 make_poses.py photos_dir out_dir face_landmarker.task
Photo file name = pose id; the prefix before the first '_' is the group (poses of one group are frames of
one scene, so the wallpaper changes between them softly and more often).
"""
import json, os, sys, glob
import numpy as np, cv2
import mediapipe as mp
from mediapipe.tasks.python import vision, BaseOptions
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'portrait'))
import make_live_portrait as mlp

src, out, model = sys.argv[1:4]
opts = vision.FaceLandmarkerOptions(base_options=BaseOptions(model_asset_path=model), num_faces=1,
                                    output_face_blendshapes=True)
lmk = vision.FaceLandmarker.create_from_options(opts)


NO_SMILE = {'b_sweater_shy'}   # mouth hidden behind the sleeve: a smile patch would bend the sweater


def detect(rgb):
    r = lmk.detect(mp.Image(image_format=mp.ImageFormat.SRGB, data=np.ascontiguousarray(rgb)))
    if not r.face_landmarks: return None, None
    h, w = rgb.shape[:2]
    pts = [[p.x * w, p.y * h] for p in r.face_landmarks[0]]
    bs = {c.category_name: c.score for c in r.face_blendshapes[0]}
    return np.array(pts), bs


def patch(base, frame, name, d, thr):
    """Like make_live_portrait.patch, but ignores changes below thr (keeps the smile patches small)."""
    keep = np.abs(frame - base).max(2, keepdims=True) > thr / 255
    return mlp.patch(base, np.where(keep, frame, base), name, d)


os.makedirs(out, exist_ok=True)
poses = []
for f in sorted(glob.glob(os.path.join(src, '*.png')) + glob.glob(os.path.join(src, '*.jpg'))):
    pid = os.path.splitext(os.path.basename(f))[0]
    rgb = cv2.cvtColor(cv2.imread(f), cv2.COLOR_BGR2RGB)
    L, _ = detect(rgb)
    H, W = rgb.shape[:2]
    # no face found (e.g. covered by a sleeve): assume it is at the top centre, the pose gets no patches
    fx, fy = (L[:, 0].mean(), L[:, 1].mean()) if L is not None else (W / 2, H * 0.17)
    # 9:16 crop: as wide as possible, face at ~28% of the height (or as close as the photo allows)
    cw = min(W, int(H * 9 / 16)); ch = int(cw * 16 / 9)
    if ch > H: ch = H; cw = int(ch * 9 / 16)
    x0 = int(np.clip(fx - cw / 2, 0, W - cw)); y0 = int(np.clip(fy - ch * 0.28, 0, H - ch))
    crop = rgb[y0:y0 + ch, x0:x0 + cw]
    if cw > 1080: crop = cv2.resize(crop, (1080, int(round(ch * 1080 / cw))), interpolation=cv2.INTER_AREA)
    L, bs = detect(crop)
    d = os.path.join(out, pid); os.makedirs(d, exist_ok=True)
    fh, fw = crop.shape[:2]
    if L is None:
        cv2.imwrite(os.path.join(d, 'base.jpg'), cv2.cvtColor(crop, cv2.COLOR_RGB2BGR), [cv2.IMWRITE_JPEG_QUALITY, 85])
        json.dump({'width': fw, 'height': fh, 'pivot': [fw / 2, fh * 0.3], 'focus': [fw / 2, fh * 0.2], 'focus_at': 0.2,
                   'face': [fw * 0.25, 0, fw * 0.75, fh * 0.35], 'blink': [], 'wink': [], 'smile': [], 'mouth': []},
                  open(os.path.join(d, 'portrait.json'), 'w'), indent=1)
        poses.append({'id': pid, 'group': pid.split('_')[0], 'blink': False, 'smile': False})
        print(pid, fw, fh, 'face hidden: no patches'); continue
    img = crop.astype(np.float32) / 255
    face = mlp.Face(img, L.tolist())
    bl, br = bs.get('eyeBlinkLeft', 0), bs.get('eyeBlinkRight', 0)
    eyes_open = max(bl, br) < 0.25 and abs(bl - br) < 0.2        # a wink in the photo: no extra blinks
    mouth_free = bs.get('jawOpen', 0) < 0.12 and bs.get('mouthPucker', 0) < 0.85 and pid not in NO_SMILE
    cv2.imwrite(os.path.join(d, 'base.jpg'), cv2.cvtColor(crop, cv2.COLOR_RGB2BGR), [cv2.IMWRITE_JPEG_QUALITY, 85])
    xs, ys = L[:468, 0], L[:468, 1]
    meta = {'width': fw, 'height': fh,
            'pivot': [float(L[152, 0]), float(L[152, 1])],
            'focus': [float(xs.mean()), float(ys.mean())], 'focus_at': float(ys.mean() / fh),
            # where a tap counts as "on her face" (with a margin for the hair)
            'face': [float(xs.min() - 0.15 * np.ptp(xs)), float(ys.min() - 0.35 * np.ptp(ys)),
                     float(xs.max() + 0.15 * np.ptp(xs)), float(ys.max() + 0.1 * np.ptp(ys))],
            'blink': [], 'wink': [], 'smile': [], 'mouth': []}
    if eyes_open:
        wink_eye = 0 if face.L[mlp.EYES[0][0][0], 0] > face.L[mlp.EYES[1][0][0], 0] else 1
        meta['blink'] = [mlp.patch(img, face.blink(b), f'blink_{i + 1}.png', d) for i, b in enumerate(mlp.BLINK_LEVELS)]
        meta['wink'] = [mlp.patch(img, face.blink(b, eyes=(wink_eye,)), f'wink_{i + 1}.png', d) for i, b in enumerate(mlp.BLINK_LEVELS)]
    if mouth_free:
        meta['smile'] = [patch(img, face.smile(a), f'smile_{i + 1}.png', d, 5) for i, a in enumerate(mlp.SMILE_LEVELS)]
    # lossy WebP with alpha: ~10x smaller than PNG, decoded by BitmapFactory on every supported Android
    for key in ('blink', 'wink', 'smile'):
        for p in meta[key]:
            png = os.path.join(d, p['file']); im = cv2.imread(png, cv2.IMREAD_UNCHANGED)
            p['file'] = p['file'].replace('.png', '.webp')
            cv2.imwrite(os.path.join(d, p['file']), im, [cv2.IMWRITE_WEBP_QUALITY, 88]); os.remove(png)
    json.dump(meta, open(os.path.join(d, 'portrait.json'), 'w'), indent=1)
    poses.append({'id': pid, 'group': pid.split('_')[0], 'blink': eyes_open, 'smile': mouth_free})
    print(pid, fw, fh, 'blink' if eyes_open else 'no-blink', 'smile' if mouth_free else 'no-smile',
          {k: round(v, 2) for k, v in bs.items() if k in ('eyeBlinkLeft', 'eyeBlinkRight', 'jawOpen', 'mouthSmileLeft', 'mouthPucker')})
json.dump({'poses': poses}, open(os.path.join(out, 'poses.json'), 'w'), indent=1)
