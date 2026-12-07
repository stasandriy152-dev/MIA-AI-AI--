"""Adds lip patches (mouth_1..6.webp: jaw opening 1/6 .. 6/6) to the wallpaper poses, so Sofia's lips move with
her voice on the home screen. Works on the finished pose folders (base.jpg as it is, retouches included), so run
it after make_poses.py and any raise_neck.py fixes. Poses whose mouth is hidden or open in the photo
(smile=false in poses.json) get none and are marked talk=false.

Usage (Python with mediapipe, opencv, numpy): python3 add_mouths.py poses_dir face_landmarker.task
"""
import json, os, sys
import numpy as np, cv2
import mediapipe as mp
from mediapipe.tasks.python import vision, BaseOptions
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'portrait'))
import make_live_portrait as mlp

LEVELS = 6


def mouth(face, jaw):
    """Like make_live_portrait.Face.mouth, tuned for these photos: smaller opening, dark soft mouth, faint teeth."""
    L, xx, yy, mw = face.L, face.xx, face.yy, face.mw
    D = jaw * mw * 0.085
    m = L[14]; uy = L[13, 1]; sg = mw * 0.85
    w = np.exp(-((xx - m[0]) ** 2 + (yy - m[1] - mw * 0.35) ** 2 * 0.6) / (2 * sg * sg))
    step = 1 / (1 + np.exp(-(yy - uy) / 3.0))
    out = cv2.remap(face.img, xx, (yy - w * step * D).astype(np.float32), cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT)
    if D > 1:
        lo = np.array([[L[i, 0], L[i, 1] + D] for i in mlp.LIN[::-1]]); up = np.array([L[i] for i in mlp.UIN])
        mk = np.zeros((face.H, face.W), np.uint8); cv2.fillPoly(mk, [np.vstack([up, lo]).astype(np.int32)], 255)
        mk = cv2.GaussianBlur(mk, (9, 9), 0).astype(np.float32)[..., None] / 255
        inner = np.empty_like(out); inner[:] = (0.16, 0.05, 0.06)
        # faint upper teeth: only near the upper lip and the middle of the mouth, soft on every side
        cx = (L[78, 0] + L[308, 0]) / 2; hw = max(abs(L[308, 0] - L[78, 0]) / 2, 1)
        across = np.clip(np.cos(np.clip((xx - cx) / hw, -1, 1) * np.pi / 2), 0, 1) ** 1.5
        down = np.clip(1 - (yy - uy) / (D * 0.45 + 1), 0, 1)
        teeth = (across * down * 0.28)[..., None]
        inner = inner * (1 - teeth) + np.array((0.80, 0.70, 0.66)) * teeth
        out = out * (1 - mk) + inner * mk
    return out
root, model = sys.argv[1:3]
lmk = vision.FaceLandmarker.create_from_options(
    vision.FaceLandmarkerOptions(base_options=BaseOptions(model_asset_path=model), num_faces=1))
index = json.load(open(os.path.join(root, 'poses.json')))
for pose in index['poses']:
    d = os.path.join(root, pose['id']); meta_path = os.path.join(d, 'portrait.json')
    meta = json.load(open(meta_path))
    for old in meta.get('mouth', []):
        if os.path.exists(os.path.join(d, old['file'])): os.remove(os.path.join(d, old['file']))
    meta['mouth'] = []
    pose['talk'] = False
    if pose.get('smile'):
        rgb = cv2.cvtColor(cv2.imread(os.path.join(d, 'base.jpg')), cv2.COLOR_BGR2RGB)
        r = lmk.detect(mp.Image(image_format=mp.ImageFormat.SRGB, data=np.ascontiguousarray(rgb)))
        if r.face_landmarks:
            h, w = rgb.shape[:2]
            face = mlp.Face(rgb.astype(np.float32) / 255, [[p.x * w, p.y * h] for p in r.face_landmarks[0]])
            for i in range(LEVELS):
                fr = mouth(face, (i + 1) / LEVELS)
                keep = np.abs(fr - face.img).max(2, keepdims=True) > 4 / 255   # drop invisible changes: smaller patch
                p = mlp.patch(face.img, np.where(keep, fr, face.img), f'mouth_{i + 1}.png', d)
                png = os.path.join(d, p['file']); im = cv2.imread(png, cv2.IMREAD_UNCHANGED)
                p['file'] = p['file'].replace('.png', '.webp')
                cv2.imwrite(os.path.join(d, p['file']), im, [cv2.IMWRITE_WEBP_QUALITY, 82]); os.remove(png)
                meta['mouth'].append(p)
            pose['talk'] = True
    json.dump(meta, open(meta_path, 'w'), indent=1)
    print(pose['id'], 'talks' if pose['talk'] else 'no lips')
json.dump(index, open(os.path.join(root, 'poses.json'), 'w'), indent=1)
