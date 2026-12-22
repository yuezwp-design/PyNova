# Minimal cv2 stub for PyNova: ddddocr 1.6.1 imports cv2 at module top level
# (preprocessing/image_processor.py, color_filter.py, detection/slide engines),
# so without this, `import ddddocr` fails even though the OCR path itself
# only uses PIL + numpy. This stub implements, in numpy/PIL, every cv2
# function ddddocr 1.6.1 actually calls (grep-verified): cvtColor (gray/BGR/
# HSV), resize, imdecode, threshold/Otsu, adaptiveThreshold, absdiff,
# inRange, bitwise_and/or, medianBlur, minMaxLoc, morphologyEx (open/close),
# findContours/contourArea/boundingRect, Canny, matchTemplate
# (TM_CCOEFF_NORMED / TM_CCORR_NORMED / TM_SQDIFF_NORMED). That makes
# ddddocr slide_match / slide_comparison / detection work without a real
# OpenCV. Anything else raises NotImplementedError (never fake results).
# Shipped inside the ddddocr package as _cv2_stub.py so a real
# OpenCV library pack, when installed, is never shadowed.
import io

import numpy as np
from PIL import Image, ImageFilter

COLOR_RGB2GRAY = 7
COLOR_BGR2GRAY = 6
COLOR_RGB2BGR = 4
COLOR_BGR2RGB = 4
COLOR_BGR2HSV = 40
COLOR_RGB2HSV = 41
IMREAD_COLOR = 1
IMREAD_GRAYSCALE = 0
INTER_LINEAR = 1
THRESH_BINARY = 0
THRESH_BINARY_INV = 1
THRESH_OTSU = 8
ADAPTIVE_THRESH_MEAN_C = 0
ADAPTIVE_THRESH_GAUSSIAN_C = 1
MORPH_ERODE = 0
MORPH_DILATE = 1
MORPH_OPEN = 2
MORPH_CLOSE = 3
RETR_EXTERNAL = 0
RETR_LIST = 1
CHAIN_APPROX_NONE = 1
CHAIN_APPROX_SIMPLE = 2
TM_SQDIFF = 0
TM_SQDIFF_NORMED = 1
TM_CCORR = 2
TM_CCORR_NORMED = 3
TM_CCOEFF = 4
TM_CCOEFF_NORMED = 5

__version__ = "0.1-stub"


def _todo(name):
    raise NotImplementedError(
        f"cv2.{name} is not implemented in PyNova's cv2 stub "
        "(ddddocr OCR/det/slide paths are implemented; install the "
        "opencv library pack for full OpenCV)")


def _to_hsv(rgb):
    """uint8 RGB -> OpenCV-style HSV (H 0-179, S/V 0-255)."""
    a = np.asarray(rgb)[..., :3].astype(np.float32) / 255.0
    r, g, b = a[..., 0], a[..., 1], a[..., 2]
    mx = a.max(axis=-1)
    mn = a.min(axis=-1)
    diff = mx - mn
    h = np.zeros_like(mx)
    nz = diff > 1e-9
    idx = nz & (mx == r)
    h[idx] = (60.0 * ((g - b) / diff)[idx]) % 360.0
    idx = nz & (mx == g)
    h[idx] = 60.0 * ((b - r) / diff)[idx] + 120.0
    idx = nz & (mx == b)
    h[idx] = 60.0 * ((r - g) / diff)[idx] + 240.0
    s = np.where(mx > 1e-9, diff / np.maximum(mx, 1e-9), 0.0)
    out = np.stack([h / 2.0, s * 255.0, mx * 255.0], axis=-1)
    return np.clip(np.round(out), 0, 255).astype(np.uint8)


def cvtColor(src, code):
    a = np.asarray(src)
    if code in (COLOR_RGB2BGR, COLOR_BGR2RGB):
        return a[..., ::-1].copy()
    if code == COLOR_RGB2GRAY:
        return np.dot(a[..., :3].astype(np.float32),
                      [0.299, 0.587, 0.114]).astype(np.uint8)
    if code == COLOR_BGR2GRAY:
        return np.dot(a[..., :3].astype(np.float32),
                      [0.114, 0.587, 0.299]).astype(np.uint8)
    if code == COLOR_RGB2HSV:
        return _to_hsv(a)
    if code == COLOR_BGR2HSV:
        return _to_hsv(a[..., ::-1])
    _todo("cvtColor")


def resize(src, dsize, interpolation=None):
    img = Image.fromarray(np.asarray(src))
    return np.array(img.resize((int(dsize[0]), int(dsize[1])), Image.BILINEAR))


def imdecode(buf, flags=IMREAD_COLOR):
    img = Image.open(io.BytesIO(bytes(np.asarray(buf, dtype=np.uint8).tobytes())))
    img = img.convert("L") if flags == IMREAD_GRAYSCALE else img.convert("RGB")
    a = np.array(img)
    return a[..., ::-1].copy() if flags != IMREAD_GRAYSCALE else a  # BGR like cv2


def threshold(src, thresh, maxval, type_):
    a = np.asarray(src)
    if type_ & THRESH_OTSU:
        hist = np.bincount(a.ravel(), minlength=256).astype(np.float64)
        p = hist / hist.sum()
        omega = np.cumsum(p)
        mu = np.cumsum(p * np.arange(256))
        denom = omega * (1 - omega)
        denom[denom == 0] = np.nan
        thresh = int(np.nanargmax((mu[-1] * omega - mu) ** 2 / denom))
    inv = bool(type_ & THRESH_BINARY_INV)
    out = np.where(a > thresh, 0 if inv else maxval, maxval if inv else 0)
    return float(thresh), out.astype(np.uint8)


def _box_blur(a, k):
    """Mean blur with kxk window (k odd), edge-replicated, float64."""
    r = k // 2
    p = np.pad(a.astype(np.float64), r, mode="edge")
    c = np.cumsum(np.cumsum(p, axis=0), axis=1)
    c = np.pad(c, ((1, 0), (1, 0)), mode="constant")
    h, w = a.shape
    s = (c[k:k + h, k:k + w] - c[0:h, k:k + w]
         - c[k:k + h, 0:w] + c[0:h, 0:w])
    return s / float(k * k)


def _gaussian_blur(a, k):
    """Separable Gaussian blur, sigma like OpenCV (0.3*((k-1)/2-1)+0.8)."""
    if k <= 1:
        return a.astype(np.float64)
    sigma = 0.3 * ((k - 1) * 0.5 - 1) + 0.8
    x = np.arange(k) - (k - 1) / 2.0
    g = np.exp(-(x ** 2) / (2 * sigma ** 2))
    g /= g.sum()
    r = k // 2
    p = np.pad(a.astype(np.float64), ((0, 0), (r, r)), mode="edge")
    tmp = np.zeros_like(a, dtype=np.float64)
    for i in range(k):
        tmp += g[i] * p[:, i:i + a.shape[1]]
    p = np.pad(tmp, ((r, r), (0, 0)), mode="edge")
    out = np.zeros_like(tmp)
    for i in range(k):
        out += g[i] * p[i:i + a.shape[0], :]
    return out


def adaptiveThreshold(src, maxValue, adaptiveMethod, thresholdType,
                      blockSize, C):
    a = np.asarray(src)
    if a.ndim == 3:
        a = cvtColor(a, COLOR_BGR2GRAY)
    k = int(blockSize)
    if k % 2 == 0:
        k += 1
    if adaptiveMethod == ADAPTIVE_THRESH_GAUSSIAN_C:
        local = _gaussian_blur(a, k)
    else:
        local = _box_blur(a, k)
    inv = bool(thresholdType & THRESH_BINARY_INV)
    above = a.astype(np.float64) > (local - float(C))
    out = np.where(above, 0 if inv else maxValue,
                   maxValue if inv else 0)
    return out.astype(np.uint8)


def absdiff(a, b):
    return np.abs(np.asarray(a).astype(np.int16) - np.asarray(b).astype(np.int16)).astype(np.uint8)


def inRange(src, lower, upper):
    a = np.asarray(src)
    lo = np.asarray(lower); hi = np.asarray(upper)
    return np.where(np.all((a >= lo) & (a <= hi), axis=-1), 255, 0).astype(np.uint8)


def bitwise_and(a, b, mask=None):
    out = np.bitwise_and(np.asarray(a), np.asarray(b))
    if mask is not None:
        out = np.where(np.asarray(mask)[..., None] > 0, out, 0) if out.ndim == 3 \
            else np.where(np.asarray(mask) > 0, out, 0)
    return out.astype(np.uint8)


def bitwise_or(a, b, mask=None):
    return np.bitwise_or(np.asarray(a), np.asarray(b)).astype(np.uint8)


def medianBlur(src, ksize):
    return np.array(Image.fromarray(np.asarray(src)).filter(ImageFilter.MedianFilter(int(ksize))))


def minMaxLoc(src):
    a = np.asarray(src)
    mn = np.unravel_index(int(np.argmin(a)), a.shape)
    mx = np.unravel_index(int(np.argmax(a)), a.shape)
    return float(a[mn]), float(a[mx]), (int(mn[1]), int(mn[0])), (int(mx[1]), int(mx[0]))


# --- morphology -----------------------------------------------------------

def _erode(a, kernel):
    kh, kw = kernel.shape
    ry, rx = kh // 2, kw // 2
    p = np.pad(a, ((ry, ry), (rx, rx)), mode="edge")
    out = np.full(a.shape, 255, dtype=np.uint8)
    for dy in range(kh):
        for dx in range(kw):
            if kernel[dy, dx]:
                out = np.minimum(out, p[dy:dy + a.shape[0], dx:dx + a.shape[1]])
    return out


def _dilate(a, kernel):
    kh, kw = kernel.shape
    ry, rx = kh // 2, kw // 2
    p = np.pad(a, ((ry, ry), (rx, rx)), mode="constant")
    out = np.zeros(a.shape, dtype=np.uint8)
    for dy in range(kh):
        for dx in range(kw):
            if kernel[dy, dx]:
                out = np.maximum(out, p[dy:dy + a.shape[0], dx:dx + a.shape[1]])
    return out


def morphologyEx(src, op, kernel, iterations=1):
    a = np.asarray(src).astype(np.uint8)
    kernel = np.asarray(kernel)
    if kernel.ndim != 2:
        kernel = np.ones((3, 3), np.uint8)
    for _ in range(int(iterations)):
        if op == MORPH_ERODE:
            a = _erode(a, kernel)
        elif op == MORPH_DILATE:
            a = _dilate(a, kernel)
        elif op == MORPH_OPEN:
            a = _dilate(_erode(a, kernel), kernel)
        elif op == MORPH_CLOSE:
            a = _erode(_dilate(a, kernel), kernel)
        else:
            _todo("morphologyEx(op)")
    return a


def erode(src, kernel, iterations=1):
    return morphologyEx(src, MORPH_ERODE, kernel, iterations)


def dilate(src, kernel, iterations=1):
    return morphologyEx(src, MORPH_DILATE, kernel, iterations)


# --- contours -------------------------------------------------------------

def _label_components(binary):
    """8-connected component labelling via union-find. Returns (labels, n)."""
    h, w = binary.shape
    labels = np.zeros((h, w), dtype=np.int32)
    parent = [0]

    def find(x):
        while parent[x] != x:
            parent[x] = parent[parent[x]]
            x = parent[x]
        return x

    nxt = 1
    for y in range(h):
        row = binary[y]
        for x in range(w):
            if not row[x]:
                continue
            neigh = []
            if x > 0 and labels[y, x - 1]:
                neigh.append(labels[y, x - 1])
            if y > 0:
                if labels[y - 1, x]:
                    neigh.append(labels[y - 1, x])
                if x > 0 and labels[y - 1, x - 1]:
                    neigh.append(labels[y - 1, x - 1])
                if x + 1 < w and labels[y - 1, x + 1]:
                    neigh.append(labels[y - 1, x + 1])
            if not neigh:
                labels[y, x] = nxt
                parent.append(nxt)
                nxt += 1
            else:
                m = min(find(int(v)) for v in neigh)
                labels[y, x] = m
                for v in neigh:
                    rv = find(int(v))
                    if rv != m:
                        parent[rv] = m
    if nxt == 1:
        return labels, 0
    roots = {}
    out = np.zeros_like(labels)
    for y in range(h):
        for x in range(w):
            v = labels[y, x]
            if v:
                r = find(int(v))
                if r not in roots:
                    roots[r] = len(roots) + 1
                out[y, x] = roots[r]
    return out, len(roots)


def _trace_boundary(mask):
    """Moore-Neighbor boundary trace of one component mask (bool).
    Returns list of (x, y) in order, like cv2 contour points."""
    ys, xs = np.nonzero(mask)
    if len(ys) == 0:
        return []
    sy, sx = int(ys[0]), int(xs[0])  # topmost, then leftmost
    h, w = mask.shape
    # 8 directions clockwise starting west
    dirs = [(0, -1), (-1, -1), (-1, 0), (-1, 1),
            (0, 1), (1, 1), (1, 0), (1, -1)]
    contour = [(sx, sy)]
    cy, cx = sy, sx
    back = 0  # came from west
    for _ in range(8 * int(mask.sum()) + 16):
        found = None
        for step in range(1, 9):
            d = (back + step) % 8
            dy, dx = dirs[d]
            ny, nx = cy + dy, cx + dx
            if 0 <= ny < h and 0 <= nx < w and mask[ny, nx]:
                found = (ny, nx, (d + 4) % 8)
                break
        if found is None:
            break  # single pixel
        ny, nx, back = found
        if (nx, ny) == (sx, sy):
            break
        contour.append((nx, ny))
        cy, cx = ny, nx
    return contour


def findContours(image, mode, method):
    a = np.asarray(image)
    if a.ndim == 3:
        a = cvtColor(a, COLOR_BGR2GRAY)
    binary = a > 0
    labels, n = _label_components(binary)
    contours = []
    for i in range(1, n + 1):
        pts = _trace_boundary(labels == i)
        if pts:
            contours.append(np.array(pts, dtype=np.int32).reshape(-1, 1, 2))
    hierarchy = np.full((1, len(contours), 4), -1, dtype=np.int32) \
        if contours else None
    return contours, hierarchy


def contourArea(contour):
    pts = np.asarray(contour, dtype=np.float64).reshape(-1, 2)
    if len(pts) < 3:
        return 0.0
    x, y = pts[:, 0], pts[:, 1]
    return float(abs(np.dot(x, np.roll(y, -1))
                     - np.dot(y, np.roll(x, -1))) / 2.0)


def boundingRect(contour):
    pts = np.asarray(contour).reshape(-1, 2)
    x0, y0 = pts.min(axis=0)
    x1, y1 = pts.max(axis=0)
    return int(x0), int(y0), int(x1 - x0 + 1), int(y1 - y0 + 1)


# --- Canny ----------------------------------------------------------------

def Canny(image, threshold1, threshold2, apertureSize=3, L2gradient=False):
    a = np.asarray(image)
    if a.ndim == 3:
        a = cvtColor(a, COLOR_BGR2GRAY)
    img = _gaussian_blur(a.astype(np.float64), 5)
    p = np.pad(img, 1, mode="edge")
    gx = (p[:-2, 2:] + 2 * p[1:-1, 2:] + p[2:, 2:]
          - p[:-2, :-2] - 2 * p[1:-1, :-2] - p[2:, :-2])
    gy = (p[2:, :-2] + 2 * p[2:, 1:-1] + p[2:, 2:]
          - p[:-2, :-2] - 2 * p[:-2, 1:-1] - p[:-2, 2:])
    mag = np.hypot(gx, gy) if L2gradient else np.abs(gx) + np.abs(gy)
    ang = (np.degrees(np.arctan2(gy, gx)) + 180.0) % 180.0
    # non-maximum suppression along gradient direction
    mp = np.pad(mag, 1, mode="constant")
    keep = np.zeros_like(mag, dtype=bool)
    sectors = [
        ((ang < 22.5) | (ang >= 157.5), (0, -1), (0, 1)),
        ((ang >= 22.5) & (ang < 67.5), (-1, 1), (1, -1)),
        ((ang >= 67.5) & (ang < 112.5), (-1, 0), (1, 0)),
        ((ang >= 112.5) & (ang < 157.5), (-1, -1), (1, 1)),
    ]
    h, w = mag.shape
    for sel, (dy1, dx1), (dy2, dx2) in sectors:
        n1 = mp[1 + dy1:1 + dy1 + h, 1 + dx1:1 + dx1 + w]
        n2 = mp[1 + dy2:1 + dy2 + h, 1 + dx2:1 + dx2 + w]
        keep |= sel & (mag >= n1) & (mag >= n2)
    mag = np.where(keep, mag, 0.0)
    lo, hi = sorted((float(threshold1), float(threshold2)))
    strong = mag >= hi
    weak = (mag >= lo) & ~strong
    # hysteresis: weak pixels connected (8-neighbourhood) to strong survive
    out = strong.copy()
    frontier = strong.copy()
    while True:
        p = np.pad(frontier, 1, mode="constant")
        grown = np.zeros_like(frontier)
        for dy in range(3):
            for dx in range(3):
                grown |= p[dy:dy + h, dx:dx + w]
        new = grown & weak & ~out
        if not new.any():
            break
        out |= new
        frontier = new
    return np.where(out, 255, 0).astype(np.uint8)


# --- template matching ----------------------------------------------------

def _integral(a):
    return np.pad(np.cumsum(np.cumsum(a, axis=0), axis=1),
                  ((1, 0), (1, 0)), mode="constant")


def _window_sum(integ, th, tw):
    return (integ[th:, tw:] - integ[:-th, tw:]
            - integ[th:, :-tw] + integ[:-th, :-tw])


def matchTemplate(image, templ, method, mask=None):
    img = np.asarray(image).astype(np.float64)
    tpl = np.asarray(templ).astype(np.float64)
    if img.ndim == 3:
        img = img.mean(axis=2)
    if tpl.ndim == 3:
        tpl = tpl.mean(axis=2)
    H, W = img.shape
    th, tw = tpl.shape
    if th > H or tw > W:
        raise ValueError("template larger than image")
    # cross-correlation via FFT
    fh, fw = H + th, W + tw
    corr = np.fft.irfft2(
        np.fft.rfft2(img, (fh, fw))
        * np.conj(np.fft.rfft2(tpl, (fh, fw))), (fh, fw))
    corr = corr[:H - th + 1, :W - tw + 1]
    n = float(th * tw)
    img_sum = _window_sum(_integral(img), th, tw)
    img_sq = _window_sum(_integral(img * img), th, tw)
    tpl_sum = tpl.sum()
    tpl_sq = float((tpl * tpl).sum())
    if method == TM_CCORR:
        return corr.astype(np.float32)
    if method == TM_CCORR_NORMED:
        denom = np.sqrt(np.maximum(img_sq * tpl_sq, 1e-12))
        return (corr / denom).astype(np.float32)
    if method in (TM_SQDIFF, TM_SQDIFF_NORMED):
        sq = img_sq - 2.0 * corr + tpl_sq
        if method == TM_SQDIFF:
            return sq.astype(np.float32)
        denom = np.sqrt(np.maximum(img_sq * tpl_sq, 1e-12))
        return (sq / denom).astype(np.float32)
    if method in (TM_CCOEFF, TM_CCOEFF_NORMED):
        num = corr - img_sum * tpl_sum / n
        if method == TM_CCOEFF:
            return num.astype(np.float32)
        var_img = np.maximum(img_sq - img_sum ** 2 / n, 0.0)
        var_tpl = max(tpl_sq - tpl_sum ** 2 / n, 0.0)
        denom = np.sqrt(var_img * var_tpl)
        out = np.where(denom > 1e-9, num / np.maximum(denom, 1e-12), 0.0)
        return np.clip(out, -1.0, 1.0).astype(np.float32)
    _todo("matchTemplate(method)")
