"""Builds the "live photo" Sofia: the reference portrait plus small pre-rendered patches for lips and blinks.

The app draws assets/portrait/base.jpg and, on top, one mouth patch (chosen by the lip-sync level) and one eye
patch (during a blink). Each patch is a crop with a soft alpha edge, so it blends invisibly into the photo.
Nothing is computed per frame on the phone except picking patches and a gentle sway of the whole picture.

Landmarks: MediaPipe Face Landmarker (478 points, pixel coordinates of the reference image), saved in
sofia_landmarks.json next to this script (computed once with @mediapipe/tasks-vision in a browser).
  * lips: the lower lip, chin and jaw are pulled down by a smooth field below the mouth line; the gap between
    the lips is filled with a dark mouth and a soft hint of teeth;
  * smile: the mouth corners and cheeks lifted by two soft fields (closed-lip smile, shown for happy moods);
  * blink: in every column of each eye the upper-lid skin is stretched down over the eye (the lashes travel to
    the closing line), so glasses and brows stay untouched.
Usage: python3 make_live_portrait.py photo.png landmarks.json out_dir [portrait|full]
  portrait: head-and-shoulders photo, sways around the neck, face placed at 42% of the view height.
  full: full-body photo, sways around the feet, picture centred.
"""
import json, math, os, sys
import numpy as np
import cv2

UIN = [78, 191, 80, 81, 82, 13, 312, 311, 310, 415, 308]
LIN = [95, 88, 178, 87, 14, 317, 402, 318, 324]
EYES = [([33, 246, 161, 160, 159, 158, 157, 173, 133], [33, 7, 163, 144, 145, 153, 154, 155, 133]),
        ([263, 466, 388, 387, 386, 385, 384, 398, 362], [263, 249, 390, 373, 374, 380, 381, 382, 362])]
MOUTH_LEVELS = 8           # mouth_1 .. mouth_8: jaw opening 1/8 .. 8/8
BLINK_LEVELS = [0.4, 0.75, 1.0]
SMILE_LEVELS = [0.5, 1.0]


class Face:
    def __init__(self, img, lm):
        self.img = img; self.H, self.W = img.shape[:2]
        self.L = np.array(lm, np.float64)[:468]
        self.mw = np.linalg.norm(self.L[61] - self.L[291])
        self.yy, self.xx = np.mgrid[0:self.H, 0:self.W].astype(np.float32)

    def mouth(self, jaw):
        L, xx, yy, mw = self.L, self.xx, self.yy, self.mw
        D = jaw * mw * 0.13
        m = L[14]; uy = L[13, 1]; s = mw * 0.85
        w = np.exp(-((xx - m[0]) ** 2 + (yy - m[1] - mw * 0.35) ** 2 * 0.6) / (2 * s * s))
        step = 1 / (1 + np.exp(-(yy - uy) / 3.0))
        out = cv2.remap(self.img, xx, (yy - w * step * D).astype(np.float32), cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT)
        if D > 1:
            lo = np.array([[L[i, 0], L[i, 1] + D] for i in LIN[::-1]]); up = np.array([L[i] for i in UIN])
            mk = np.zeros((self.H, self.W), np.uint8); cv2.fillPoly(mk, [np.vstack([up, lo]).astype(np.int32)], 255)
            mk = cv2.GaussianBlur(mk, (5, 5), 0).astype(np.float32)[..., None] / 255
            inner = np.empty_like(out); inner[:] = (0.20, 0.07, 0.08)
            teeth = np.clip(1 - (yy - uy) / (D * 0.45 + 1), 0, 1)[..., None] * 0.75
            inner = inner * (1 - teeth) + np.array((0.86, 0.82, 0.78)) * teeth
            out = out * (1 - mk) + inner * mk
        return out

    def smile(self, amount):
        """Lifts the mouth corners and a little of the cheeks (a soft, closed-lip smile)."""
        L, xx, yy, mw = self.L, self.xx, self.yy, self.mw
        dx = np.zeros_like(xx); dy = np.zeros_like(yy)
        s = mw * 0.32
        for i, side in ((61, -1), (291, 1)):
            g = np.exp(-((xx - L[i, 0]) ** 2 + (yy - L[i, 1]) ** 2) / (2 * s * s))
            dx += g * side * mw * 0.05 * amount
            dy -= g * mw * 0.07 * amount
            c = np.exp(-((xx - L[i, 0] - side * mw * 0.25) ** 2 + (yy - L[i, 1] + mw * 0.45) ** 2) / (2 * (s * 1.6) ** 2))
            dy -= c * mw * 0.025 * amount
        return cv2.remap(self.img, (xx - dx).astype(np.float32), (yy - dy).astype(np.float32), cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT)

    def blink(self, amount, eyes=(0, 1)):
        out = self.img.copy(); src = self.img; H = self.H
        for up, lo in [EYES[e] for e in eyes]:
            U = self.L[up]; Lo = self.L[lo]
            ou = np.argsort(U[:, 0]); ol = np.argsort(Lo[:, 0])
            for x in range(int(U[:, 0].min()), int(U[:, 0].max()) + 1):
                u = np.interp(x, U[ou, 0], U[ou, 1]); l = np.interp(x, Lo[ol, 0], Lo[ol, 1])
                c = u + (l - u) * amount
                if c - u < 0.5: continue
                ys = np.arange(int(u), int(math.ceil(c)) + 1)
                yp = u - (c - ys) * 0.7
                vals = np.stack([np.interp(yp, np.arange(H), src[:, x, k]) for k in range(3)], 1)
                a = np.clip((ys - u + 1) / 2, 0, 1)[:, None] * np.clip((c - ys + 1) / 2 + 0.5, 0, 1)[:, None]
                out[ys, x] = out[ys, x] * (1 - a) + vals * a
        return out


def patch(base, frame, name, out_dir):
    """Crops the changed area of frame, with a soft alpha edge; returns its placement."""
    diff = np.abs(frame - base).max(2)
    mk = (diff > 2 / 255).astype(np.uint8) * 255
    mk = cv2.dilate(mk, np.ones((9, 9), np.uint8))
    mk = cv2.GaussianBlur(mk, (11, 11), 0)
    ys, xs = np.nonzero(mk)
    x0, x1, y0, y1 = xs.min(), xs.max() + 1, ys.min(), ys.max() + 1
    rgba = np.dstack([(np.clip(frame[y0:y1, x0:x1], 0, 1) * 255).astype(np.uint8), mk[y0:y1, x0:x1]])
    cv2.imwrite(os.path.join(out_dir, name), cv2.cvtColor(rgba, cv2.COLOR_RGBA2BGRA), [cv2.IMWRITE_PNG_COMPRESSION, 9])
    return {'file': name, 'x': int(x0), 'y': int(y0)}


def main(ref, lm_path, out_dir, kind='portrait'):
    os.makedirs(out_dir, exist_ok=True)
    img = cv2.cvtColor(cv2.imread(ref), cv2.COLOR_BGR2RGB).astype(np.float32) / 255
    f = Face(img, json.load(open(lm_path)))
    wink_eye = 0 if f.L[EYES[0][0][0], 0] > f.L[EYES[1][0][0], 0] else 1
    cv2.imwrite(os.path.join(out_dir, 'base.jpg'), cv2.cvtColor((img * 255).astype(np.uint8), cv2.COLOR_RGB2BGR), [cv2.IMWRITE_JPEG_QUALITY, 92])
    meta = {'width': f.W, 'height': f.H,
            # point the gentle sway turns around (neck for a portrait, feet for a full-body photo), the point the
            # view keeps in sight and where on the view's height it goes
            'pivot': [float(f.L[152, 0]), float(f.L[152, 1])] if kind == 'portrait' else [float(f.L[:, 0].mean()), float(f.H)],
            'focus': [float(f.L[:, 0].mean()), float(f.L[:, 1].mean())] if kind == 'portrait' else [float(f.L[:, 0].mean()), f.H / 2],
            'focus_at': 0.42 if kind == 'portrait' else 0.5,
            'mouth': [patch(img, f.mouth((i + 1) / MOUTH_LEVELS), f'mouth_{i + 1}.png', out_dir) for i in range(MOUTH_LEVELS)],
            'blink': [patch(img, f.blink(b), f'blink_{i + 1}.png', out_dir) for i, b in enumerate(BLINK_LEVELS)],
            # the eye on the right of the picture alone, closed: a wink
            'wink': [patch(img, f.blink(b, eyes=(wink_eye,)), f'wink_{i + 1}.png', out_dir) for i, b in enumerate(BLINK_LEVELS)],
            'smile': [patch(img, f.smile(a), f'smile_{i + 1}.png', out_dir) for i, a in enumerate(SMILE_LEVELS)]}
    json.dump(meta, open(os.path.join(out_dir, 'portrait.json'), 'w'), indent=1)
    print(json.dumps(meta)[:400])


if __name__ == '__main__':
    main(*sys.argv[1:5])
