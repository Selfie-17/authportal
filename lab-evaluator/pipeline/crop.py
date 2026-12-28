"""Find the paper in a page photo and straighten it. CPU only, no OCR, no text correction.

Losing handwriting is worse than keeping background. The photo is cut only at
sides with a clear paper edge. Every other side is kept out to the photo border,
and a page with no clear edge is kept whole and reported as a fallback.

Perspective is corrected only when all four edges are clear. Otherwise the cut is
a plain rectangle, and the page is turned only if the slope of the writing agrees
in its upper and lower halves.
"""
import json
import math
import re
import subprocess
import sys

import cv2
import numpy as np

WORK = 1000          # long edge used for detection only
MIN_AREA = 0.30      # smaller regions are probably not the page
FULL_AREA = 0.97     # the paper already fills the photo
MARGIN = 0.012       # outward safety margin, fraction of the long edge
MIN_CONTRAST = 12    # brightness step (0-255) expected across a real paper edge
MIN_SUPPORT = 0.80   # fraction of each visible side that must show that step
MAX_OUTSIDE = 2      # small tiles outside the crop that may look like writing
DARK = 0.35          # below this share of the paper's brightness it is background
MAX_LOST = 0.01      # share of the bright region that may fall outside the crop
MAX_RENDER = 6000


def native_render(pdf, page):
    """Render one page at the resolution of its largest embedded image."""
    listing = subprocess.run(["/usr/bin/pdfimages", "-list", "-f", str(page), "-l", str(page), "-"],
                             input=pdf, capture_output=True, timeout=60, check=True).stdout.decode()
    best = None
    for line in listing.splitlines()[2:]:
        f = line.split()
        if len(f) >= 14 and f[2] == "image":
            width, height, ppi = int(f[3]), int(f[4]), max(int(f[12]), int(f[13]))
            if best is None or width * height > best[0] * best[1]:
                best = width, height, ppi
    size = subprocess.run(["/usr/bin/pdfinfo", "-f", str(page), "-l", str(page), "-"], input=pdf,
                          capture_output=True, timeout=30, check=True, env={"LC_ALL": "C"}).stdout
    points = re.search(rb"^Page\s+\d+ size:\s+([\d.]+) x ([\d.]+)", size, re.M)
    edge = max(float(points[1]), float(points[2])) / 72 * (best[2] if best else 200)
    edge = int(min(MAX_RENDER, max(512, round(edge))))
    png = subprocess.run(["/usr/bin/pdftoppm", "-png", "-scale-to", str(edge), "-f", str(page),
                          "-l", str(page), "-singlefile", "-"],
                         input=pdf, capture_output=True, timeout=120, check=True).stdout
    image = cv2.imdecode(np.frombuffer(png, np.uint8), cv2.IMREAD_COLOR)
    if image is None:
        raise ValueError("no image")
    return image


def trim_blank(image):
    """Drop only the pure white PDF margin around a placed photo."""
    ink = image.min(axis=2) < 250
    rows, cols = np.flatnonzero(ink.mean(axis=1) > .002), np.flatnonzero(ink.mean(axis=0) > .002)
    if not len(rows) or not len(cols):
        return image
    # Any stray mark outside the box means this is not an empty margin.
    y0, y1, x0, x1 = rows[0], rows[-1] + 1, cols[0], cols[-1] + 1
    outside = ink.sum() - ink[y0:y1, x0:x1].sum()
    return image if outside > 20 else image[y0:y1, x0:x1]


def order(quad):
    quad = np.asarray(quad, np.float32).reshape(4, 2)
    total, diff = quad.sum(axis=1), np.diff(quad, axis=1)[:, 0]
    return np.float32([quad[total.argmin()], quad[diff.argmin()], quad[total.argmax()], quad[diff.argmax()]])


def fit_quads(contour):
    hull = cv2.convexHull(contour)
    length = cv2.arcLength(hull, True)
    for eps in np.linspace(.01, .08, 15):
        poly = cv2.approxPolyDP(hull, eps * length, True)
        if len(poly) == 4:
            yield order(poly)
        if len(poly) <= 4:
            break
    yield order(cv2.boxPoints(cv2.minAreaRect(hull)))


def keep_open_sides(quad, clear, width, height):
    """Move every side without a clear edge out to the photo border."""
    border = [((0, 0), (1, 0)), ((width - 1, 0), (0, 1)), ((width - 1, height - 1), (-1, 0)), ((0, height - 1), (0, -1))]
    lines = []
    for i in range(4):
        start, step = (quad[i], quad[(i + 1) % 4] - quad[i]) if clear[i] else border[i]
        lines.append((np.array(start, float), np.array(step, float)))
    corners = []
    for i in range(4):  # corner i joins the previous side and side i
        (p, r), (q, s) = lines[i - 1], lines[i]
        cross = r[0] * s[1] - r[1] * s[0]
        if abs(cross) < 1e-6:
            return None
        corners.append(p + r * (((q - p)[0] * s[1] - (q - p)[1] * s[0]) / cross))
    return np.float32(corners)


def candidates(small):
    lab = cv2.cvtColor(small, cv2.COLOR_BGR2LAB)
    # Closing removes writing and ruled lines, so the paper becomes one blob.
    light = cv2.morphologyEx(lab[:, :, 0], cv2.MORPH_CLOSE, np.ones((25, 25), np.uint8))
    light = cv2.GaussianBlur(light, (7, 7), 0)
    otsu, _ = cv2.threshold(light, 0, 255, cv2.THRESH_BINARY + cv2.THRESH_OTSU)
    # Low levels keep shadowed paper that Otsu alone would treat as background.
    for level in range(max(20, int(otsu) - 100), min(245, int(otsu) + 31), 10):
        mask = (light > level).astype(np.uint8) * 255
        mask = cv2.morphologyEx(mask, cv2.MORPH_OPEN, np.ones((15, 15), np.uint8))
        found, _ = cv2.findContours(mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_NONE)
        if found:
            yield level >= otsu - 10, max(found, key=cv2.contourArea)


def side_support(gray, a, b):
    """How much of side a-b is a sharp step from bright paper to a darker surface.

    A soft shadow darkens gradually, so it has contrast but no sharp step.
    """
    h, w = gray.shape
    d = (b - a) / max(1e-6, np.linalg.norm(b - a))
    normal = np.array([-d[1], d[0]])  # points inward for clockwise corners
    reach = np.arange(-12, 13)
    hits = seen = 0
    for t in np.linspace(.04, .96, 60):
        points = np.round(a + (b - a) * t + normal * reach[:, None]).astype(int)
        x, y = points[:, 0], points[:, 1]
        if x.min() < 0 or y.min() < 0 or x.max() >= w or y.max() >= h:
            continue  # paper runs out of the photo here, so there is no edge to check
        seen += 1
        line = gray[y, x].astype(int)
        hits += (line[4:] - line[:-4]).max() >= MIN_CONTRAST
    return None if seen < 6 else float(hits / seen)


def tiles(a):
    h, w = (n // 40 * 40 for n in a.shape)
    return a[:h, :w].reshape(h // 40, 40, w // 40, 40).mean(axis=(1, 3))


def stroke_maps(small):
    gray = cv2.cvtColor(small, cv2.COLOR_BGR2GRAY)
    paper = cv2.GaussianBlur(cv2.morphologyEx(gray, cv2.MORPH_CLOSE, np.ones((15, 15), np.uint8)), (9, 9), 0)
    strokes = ((paper.astype(np.float32) - gray) / np.maximum(paper, 20) > .12).astype(np.float32)
    return tiles(strokes), tiles(gray.astype(np.float32))


def writing_outside(maps, shape, quad):
    """Count tiles outside the quad that carry strokes like those on the paper.

    Tiles are used because a few lines of lost writing vanish in a page average.
    Tiles far darker than the paper are background texture, not shadowed paper.
    """
    density, light = maps
    inside = np.zeros(shape, np.uint8)
    cv2.fillConvexPoly(inside, np.int32(np.round(quad)), 1)
    core = tiles(cv2.erode(inside, np.ones((25, 25), np.uint8), borderValue=1).astype(np.float32)) == 1
    beyond = tiles(1 - cv2.dilate(inside, np.ones((25, 25), np.uint8)).astype(np.float32)) == 1
    if not core.any():
        return 999
    written = density[core & (density > .01)]
    level = max(.01, .35 * np.median(written)) if len(written) else .01
    return int((beyond & (density > level) & (light > DARK * np.median(light[core]))).sum())


def dark_beyond(gray, quad, cut):
    """True when the surface just past every cut side is far darker than paper."""
    h, w = gray.shape
    inside = np.zeros(gray.shape, np.uint8)
    cv2.fillConvexPoly(inside, np.int32(np.round(quad)), 1)
    paper = np.median(gray[inside == 1])
    for i in range(4):
        if not cut[i]:
            continue
        a, b = quad[i], quad[(i + 1) % 4]
        d = (b - a) / np.linalg.norm(b - a)
        normal = np.array([d[1], -d[0]])
        points = np.concatenate([a + (b - a) * t + normal * np.arange(10, 36, 3)[:, None]
                                 for t in np.linspace(.04, .96, 60)]).round().astype(int)
        ok = (points[:, 0] >= 0) & (points[:, 1] >= 0) & (points[:, 0] < w) & (points[:, 1] < h)
        band = gray[points[ok, 1], points[ok, 0]]
        # Most of the band must be dark, so half-shadowed paper does not pass.
        if len(band) < 50 or np.percentile(band, 80) > DARK * paper:
            return False
    return True


def lost_paper(contour, quad, shape):
    region, inside = np.zeros(shape, np.uint8), np.zeros(shape, np.uint8)
    cv2.drawContours(region, [contour], -1, 1, -1)
    cv2.fillConvexPoly(inside, np.int32(np.round(quad)), 1)
    return float((region & (1 - inside)).sum() / max(1, region.sum()))


def page_shaped(quad, shape):
    if quad is None or not cv2.isContourConvex(quad):
        return False
    for i in range(4):
        u, v = quad[i - 1] - quad[i], quad[(i + 1) % 4] - quad[i]
        lengths = np.linalg.norm(u), np.linalg.norm(v)
        if min(lengths) < .3 * min(shape):
            return False
        if not 65 <= math.degrees(math.acos(np.clip(u @ v / (lengths[0] * lengths[1]), -1, 1))) <= 115:
            return False
    return True


def widen(quad, amount, clear):
    """Move each clear side outward. Open sides already sit on the photo border."""
    moved = []
    for i in range(4):
        a, b = quad[i].astype(float), quad[(i + 1) % 4].astype(float)
        d = (b - a) / np.linalg.norm(b - a)
        shift = np.array([d[1], -d[0]]) * (amount if clear[i] else 0)
        moved.append((a + shift, d))
    corners = []
    for i in range(4):
        (p, r), (q, s) = moved[i - 1], moved[i]
        corners.append(p + r * (((q - p)[0] * s[1] - (q - p)[1] * s[0]) / (r[0] * s[1] - r[1] * s[0])))
    return np.float32(corners)


def detect(image):
    """Return (quad in image coordinates or None, reason, metrics)."""
    scale = min(1, WORK / max(image.shape[:2]))
    small = cv2.resize(image, None, fx=scale, fy=scale, interpolation=cv2.INTER_AREA)
    shape = small.shape[:2]
    total = shape[0] * shape[1]
    gray = cv2.morphologyEx(cv2.cvtColor(small, cv2.COLOR_BGR2GRAY), cv2.MORPH_CLOSE, np.ones((9, 9), np.uint8))
    maps = stroke_maps(small)
    reason, valid = "no_page_region", []
    for bright, contour in candidates(small):
        area = cv2.contourArea(contour) / total
        if area < MIN_AREA:
            continue
        if area >= FULL_AREA:
            # Very low levels always fill the photo, so they prove nothing.
            if bright and reason == "no_page_region":
                reason = "fills_photo"
            continue
        for quad in fit_quads(contour):
            if not page_shaped(quad, shape):
                reason = "not_page_shaped"
                continue
            support = [side_support(gray, quad[i], quad[(i + 1) % 4]) for i in range(4)]
            clear = [s is not None and s >= MIN_SUPPORT for s in support]
            if not any(clear):
                reason = "unclear_edge"
                continue
            quad = keep_open_sides(quad, clear, shape[1], shape[0])
            if not page_shaped(quad, shape):
                reason = "not_page_shaped"
                continue
            dark = dark_beyond(gray, quad, clear)
            quad = widen(quad, MARGIN * max(shape), clear)
            kept = cv2.contourArea(quad) / total
            if lost_paper(contour, quad, shape) > MAX_LOST:
                reason = "would_cut_paper"
            elif (outside := writing_outside(maps, shape, quad)) > MAX_OUTSIDE and not dark:
                reason = "writing_outside"
            elif kept < FULL_AREA:
                weakest = min(s for s, c in zip(support, clear) if c)
                valid.append((sum(clear), kept, weakest, quad, clear, dark, outside))
    if not valid:
        return None, reason, {}
    # Most clear edges first. Then the sharpest edges among outlines that keep
    # nearly as much as the largest one, so a shadow line cannot win.
    most = max(v[0] for v in valid)
    valid = [v for v in valid if v[0] == most]
    largest = max(v[1] for v in valid)
    _, kept, weakest, quad, clear, dark, outside = max(
        (v for v in valid if v[1] >= .92 * largest), key=lambda v: (round(v[2], 2), v[1]))
    return (quad / scale).astype(np.float32), "cropped", dict(
        kept_percent=round(float(100 * kept), 1),
        cut_sides=[n for n, c in zip(("top", "right", "bottom", "left"), clear) if c],
        weakest_edge=round(weakest, 2), dark_background=dark, tiles_outside=outside)


def slope(gray):
    """Angle that makes rows of writing and ruled lines sharpest, in degrees."""
    paper = cv2.morphologyEx(gray, cv2.MORPH_CLOSE, np.ones((15, 15), np.uint8)).astype(np.float32)
    strokes = ((paper - gray) / np.maximum(paper, 20) > .12).astype(np.float32)
    h, w = gray.shape
    if strokes.mean() < .003:
        return None

    def sharpness(angle):
        turn = cv2.getRotationMatrix2D((w / 2, h / 2), angle, 1)
        rows = cv2.warpAffine(strokes, turn, (w, h))[:, w // 6:-(w // 6)].mean(axis=1)
        return float((np.diff(rows) ** 2).sum())
    coarse = max(np.arange(-12, 12.1, 1), key=sharpness)
    best = max(np.arange(coarse - 1, coarse + 1.1, .25), key=sharpness)
    return None if abs(best) > 11 else float(best)


def writing_slope(image):
    """Return (angle to turn, note). Zero unless both halves of the page agree."""
    r = min(1, WORK / max(image.shape[:2]))
    gray = cv2.cvtColor(cv2.resize(image, None, fx=r, fy=r, interpolation=cv2.INTER_AREA), cv2.COLOR_BGR2GRAY)
    h = len(gray)
    upper, lower = slope(gray[int(.08 * h):h // 2]), slope(gray[h // 2:int(.92 * h)])
    if upper is None or lower is None or abs(upper - lower) > 1.5:
        return 0.0, "unsure"
    angle = (upper + lower) / 2
    return (angle, "turned") if abs(angle) >= .75 else (0.0, "level")


def straighten(image, quad, clear=(True,) * 4):
    """Cut, correct and turn in one resampling step. Return (image, angle, note)."""
    h, w = image.shape[:2]
    fill = tuple(float(v) for v in np.median(image[h // 4:3 * h // 4, w // 4:3 * w // 4].reshape(-1, 3), axis=0))

    def warp(matrix, size):
        return cv2.warpPerspective(image, matrix, size, flags=cv2.INTER_CUBIC,
                                   borderMode=cv2.BORDER_CONSTANT, borderValue=fill)
    if quad is None:
        base, width, height = np.eye(3), w, h
    elif all(clear):
        sides = [np.linalg.norm(quad[i] - quad[(i + 1) % 4]) for i in range(4)]
        width, height = int(round(max(sides[0], sides[2]))), int(round(max(sides[1], sides[3])))
        base = cv2.getPerspectiveTransform(quad, np.float32(
            [[0, 0], [width - 1, 0], [width - 1, height - 1], [0, height - 1]])).astype(float)
    else:
        x0, y0 = np.maximum(np.floor(quad.min(axis=0)), 0).astype(int)
        x1, y1 = np.minimum(np.ceil(quad.max(axis=0)).astype(int) + 1, (w, h))
        base, width, height = np.array([[1., 0, -x0], [0, 1, -y0], [0, 0, 1]]), int(x1 - x0), int(y1 - y0)
    flat = warp(base, (width, height))
    angle, note = writing_slope(flat)
    if not angle:
        return flat, 0.0, note
    turn = np.vstack([cv2.getRotationMatrix2D((width / 2, height / 2), angle, 1), [0, 0, 1]])
    c, s = abs(math.cos(math.radians(angle))), abs(math.sin(math.radians(angle)))
    wide, tall = math.ceil(width * c + height * s), math.ceil(width * s + height * c)
    turn[0, 2] += (wide - width) / 2  # a larger canvas, so turning cuts nothing off
    turn[1, 2] += (tall - height) / 2
    return warp(turn @ base, (wide, tall)), angle, note


def shrink(image, edge):
    """Resize down to the long edge. Never enlarge: that adds no detail."""
    ratio = edge / max(image.shape[:2])
    if ratio >= 1:
        return image
    return cv2.resize(image, None, fx=ratio, fy=ratio, interpolation=cv2.INTER_AREA)


def crop_page(page, edge=1800):
    """Return (final image, side-by-side check image, metrics)."""
    photo = trim_blank(page)
    quad, reason, metrics = detect(photo)
    cut = [name in metrics.get("cut_sides", ()) for name in ("top", "right", "bottom", "left")]
    straight, angle, note = straighten(photo, quad, cut)
    final = shrink(straight, edge)
    before = edge / max(page.shape[:2])
    after = final.shape[1] / straight.shape[1]
    info = dict(status="cropped" if quad is not None else
                "already_full" if reason == "fills_photo" else "fallback",
                reason=reason, photo=[photo.shape[1], photo.shape[0]],
                output=[final.shape[1], final.shape[0]],
                text_scale_gain=round(after / min(1, before), 2),
                turned_degrees=round(angle, 2), slope=note, **metrics)
    shown = photo.copy()
    if quad is not None:
        cv2.polylines(shown, [np.int32(np.round(quad))], True, (0, 0, 255), max(3, max(photo.shape) // 300))
    panels = []
    for panel in (shown, final):
        r = 1400 / panel.shape[0]
        panels.append(cv2.resize(panel, None, fx=r, fy=r, interpolation=cv2.INTER_AREA if r < 1 else cv2.INTER_LINEAR))
    gap = np.full((panels[0].shape[0], 30, 3), 90, np.uint8)
    return final, np.hstack([panels[0], gap, panels[1]]), info


def main():
    """Child process used by crop_render: PDF on stdin, one JSON line and a PNG on stdout."""
    page, edge = int(sys.argv[1]), int(sys.argv[2])
    cv2.setNumThreads(2)
    final, _, info = crop_page(native_render(sys.stdin.buffer.read(), page), edge)
    sys.stdout.buffer.write(json.dumps(info).encode() + b"\n" + cv2.imencode(".png", final)[1].tobytes())


if __name__ == "__main__":
    main()
