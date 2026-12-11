"""Preview of the launcher icon: a close software rendering of the vector drawables.

Usage, from the project folder: .venv/bin/python tools/render_icon_preview.py docs/app-icon-preview.png
"""
import sys
import cv2
import numpy as np

K = 10
N = 108 * K
yy, xx = np.mgrid[0:N, 0:N].astype(np.float32) / K


def rgba(h):
    h = h.lstrip('#')
    a, r, g, b = (int(h[i:i + 2], 16) / 255 for i in (0, 2, 4, 6))
    return np.array([b, g, r], np.float32) * 255, a


def mask_poly(pts):
    m = np.zeros((N, N), np.uint8)
    cv2.fillPoly(m, [np.round(np.array(pts) * K).astype(np.int32)], 255, cv2.LINE_AA)
    return m.astype(np.float32) / 255


def mask_ellipse(c, ax, th=None):
    m = np.zeros((N, N), np.uint8)
    cv2.ellipse(m, (int(c[0] * K), int(c[1] * K)), (int(ax[0] * K), int(ax[1] * K)), 0, 0, 360, 255,
                -1 if th is None else int(th * K), cv2.LINE_AA)
    return m.astype(np.float32) / 255


def lin(stops, x0, y0, x1, y1):
    d = np.array([x1 - x0, y1 - y0]); L = (d ** 2).sum()
    t = np.clip(((xx - x0) * d[0] + (yy - y0) * d[1]) / L, 0, 1)
    return grad(stops, t)


def rad(stops, cx, cy, r):
    return grad(stops, np.clip(np.hypot(xx - cx, yy - cy) / r, 0, 1))


def grad(stops, t):
    cols = np.zeros((N, N, 3), np.float32); alp = np.zeros((N, N), np.float32)
    for (o0, c0), (o1, c1) in zip(stops, stops[1:]):
        (rgb0, a0), (rgb1, a1) = rgba(c0), rgba(c1)
        sel = (t >= o0) & (t <= o1); f = ((t - o0) / max(o1 - o0, 1e-6))[sel]
        cols[sel] = rgb0 + (rgb1 - rgb0) * f[:, None]; alp[sel] = a0 + (a1 - a0) * f
    return cols, alp


img = np.zeros((N, N, 3), np.float32)


def paint(mask, fill):
    global img
    if isinstance(fill, str):
        rgb, a = rgba(fill); a = mask * a; img = img * (1 - a[..., None]) + rgb * a[..., None]
    else:
        rgb, al = fill; a = mask * al; img = img * (1 - a[..., None]) + rgb * a[..., None]


full = np.ones((N, N), np.float32)
paint(full, rad([(0, '#FF1F7A60'), (0.45, '#FF0E3D31'), (1, '#FF04120E')], 58, 44, 72))
for pts, s, e, c in [([(61, 41.5), (63.4, 43.3), (82, 25)], (62, 42.4), (82, 25), ('#E64CC3FF', '#004CC3FF')),
                     ([(68.5, 46.6), (71.3, 48.7), (88, 32)], (69.9, 47.6), (88, 32), ('#FF7FD6FF', '#007FD6FF')),
                     ([(75, 52.6), (77.4, 54.4), (89, 44)], (76.2, 53.5), (89, 44), ('#CC4CC3FF', '#004CC3FF'))]:
    paint(mask_poly(pts), lin([(0, c[0]), (1, c[1])], *s, *e))
paint(mask_poly([(14, 72.4), (94, 72.4), (94, 79.6), (14, 79.6)]), '#4D4CC3FF')
paint(mask_poly([(14, 74.7), (94, 74.7), (94, 77.3), (14, 77.3)]), '#FFF2F7F5')
paint(mask_ellipse((50, 76), (7, 2.4)), '#664CC3FF')
paint(mask_ellipse((50, 76), (13, 4.2), 1.6), '#FF4CC3FF')
skirt = [(55.44, 68.08), (77.2, 54.4), (70.5, 52.5), (67.7, 45.4), (60.1, 44.7), (56.4, 38.8), (49.36, 63.52)]
paint(mask_poly(skirt), lin([(0, '#FFFFFFFF'), (0.6, '#FFF1F6F4'), (1, '#FFC9D9D3')], 52, 45, 72, 63))
for a, b in [((51.5, 64.6), (56.4, 38.8)), ((52.4, 65.8), (67.7, 45.4)), ((54.2, 66.9), (77.2, 54.4))]:
    m = np.zeros((N, N), np.uint8); cv2.line(m, (int(a[0] * K), int(a[1] * K)), (int(b[0] * K), int(b[1] * K)), 255, int(0.7 * K), cv2.LINE_AA)
    paint(m.astype(np.float32) / 255, '#FF9DB4AC')
m = np.zeros((N, N), np.uint8); cv2.line(m, (int(50.6 * K), int(58.3 * K)), (int(61.2 * K), int(63.8 * K)), 255, int(1.4 * K), cv2.LINE_AA)
paint(m.astype(np.float32) / 255, '#FF7E978E')
paint(mask_ellipse((50, 69), (5.2, 5.2)), rad([(0, '#FFFFF4D9'), (0.7, '#FFE5C68C'), (1, '#FFC9A363')], 48.2, 67, 7))
paint(mask_ellipse((47.6, 66.6), (1.6, 1.2)), '#80FFFFFF')

out = np.clip(img, 0, 255).astype(np.uint8)
c0 = 18 * K; crop = out[c0:N - c0, c0:N - c0]; s = crop.shape[0]
circle = np.zeros((s, s), np.uint8); cv2.circle(circle, (s // 2, s // 2), s // 2, 255, -1, cv2.LINE_AA)
squircle = np.zeros((s, s), np.uint8); cv2.rectangle(squircle, (0, 0), (s - 1, s - 1), 255, -1)
squircle = cv2.GaussianBlur(squircle, (0, 0), 1)
bg = np.full_like(crop, (18, 14, 15))
def shaped(mask):
    m = (mask / 255.0)[..., None]; return (crop * m + bg * (1 - m)).astype(np.uint8)
r = 160; rr = np.zeros((s, s), np.uint8)
cv2.rectangle(rr, (r, 0), (s - r, s), 255, -1); cv2.rectangle(rr, (0, r), (s, s - r), 255, -1)
for cx, cy in [(r, r), (s - r, r), (r, s - r), (s - r, s - r)]: cv2.circle(rr, (cx, cy), r, 255, -1, cv2.LINE_AA)
big = cv2.resize(shaped(circle), (420, 420), interpolation=cv2.INTER_AREA)
sq = cv2.resize(shaped(rr), (200, 200), interpolation=cv2.INTER_AREA)
small = cv2.resize(shaped(circle), (96, 96), interpolation=cv2.INTER_AREA)
canvas = np.full((450, 760, 3), (18, 14, 15), np.uint8)
canvas[15:435, 15:435] = big; canvas[40:240, 480:680] = sq; canvas[300:396, 530:626] = small
cv2.imwrite(sys.argv[1], canvas)
print('saved', sys.argv[1])
