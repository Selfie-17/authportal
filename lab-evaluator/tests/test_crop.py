"""Artificial photos only. Corner markers prove that no writing was cut off."""
import io
import json
import os
from pathlib import Path
import tempfile
import unittest

from PIL import Image

try:
    import cv2
    import numpy as np
except ImportError:
    cv2 = None

MARKS = [(60, 60), (740, 60), (740, 1060), (60, 1060)]
COLOURS = [(0, 0, 200), (0, 140, 0), (200, 0, 0), (160, 0, 160)]  # BGR


def paper():
    page = np.full((1120, 800, 3), 238, np.uint8)
    for y in range(120, 1100, 36):
        cv2.line(page, (0, y), (799, y), (215, 190, 170), 1)
    for i, y in enumerate(range(150, 1050, 72)):
        cv2.putText(page, f"if x > {i}: print(a / b)", (110, y), cv2.FONT_HERSHEY_SCRIPT_SIMPLEX, 1.1, (120, 50, 20), 2)
    for (x, y), colour in zip(MARKS, COLOURS):
        cv2.circle(page, (x, y), 16, colour, -1)
    return page


def photo(corners, background=70, size=(1075, 1500), shadow=0):
    rng = np.random.default_rng(5)
    w, h = size
    base = np.clip(rng.normal(background, 6, (h, w, 3)), 0, 255).astype(np.uint8)
    base = cv2.GaussianBlur(base, (5, 5), 0)
    page = paper()
    m = cv2.getPerspectiveTransform(np.float32([[0, 0], [799, 0], [799, 1119], [0, 1119]]), np.float32(corners))
    mask = cv2.warpPerspective(np.full(page.shape[:2], 255, np.uint8), m, (w, h))
    shot = np.where(mask[..., None] > 0, cv2.warpPerspective(page, m, (w, h)), base)
    if shadow:
        ramp = 1 - .6 / (1 + np.exp(-(np.arange(w) - w * .55) / shadow))
        shot = (shot * ramp[None, :, None]).astype(np.uint8)
    return shot


def marks_found(image):
    hsv = image.astype(int)
    result = []
    for colour in COLOURS:
        result.append(int((np.abs(hsv - np.array(colour)).max(axis=2) < 60).sum()) > 80)
    return result


@unittest.skipUnless(cv2, "OpenCV is only in the OCR environment")
class Crop(unittest.TestCase):
    clear = [(170, 160), (930, 210), (900, 1330), (120, 1270)]

    def check(self, image, statuses):
        from pipeline.crop import crop_page
        final, side, info = crop_page(image)
        self.assertIn(info["status"], statuses, info)
        self.assertEqual(marks_found(final), [True] * 4, info)
        self.assertLessEqual(max(final.shape[:2]), 1800)
        return final, info

    def test_tilted_page_is_cropped_and_straight(self):
        from pipeline.crop import detect
        image = photo(self.clear)
        quad, reason, _ = detect(image)
        self.assertEqual(reason, "cropped")
        for corner in self.clear:  # never cut into the paper
            self.assertGreater(cv2.pointPolygonTest(quad, tuple(map(float, corner)), True), 0)
        # The safety margin may only move corners outward, by at most 3% of the long edge.
        self.assertLess(np.abs(quad - np.float32(self.clear)).max(), 45)
        final, info = self.check(image, {"cropped"})
        dark = cv2.cvtColor(final, cv2.COLOR_BGR2GRAY)
        self.assertGreater((dark > 150).mean(), .85)  # background is gone
        # The top markers must be level again.
        ys = [np.argwhere(np.abs(final.astype(int) - np.array(c)).max(axis=2) < 60)[:, 0].mean() for c in COLOURS[:2]]
        self.assertLess(abs(ys[0] - ys[1]), 12)

    def test_unclear_edges_keep_the_whole_photo(self):
        image = photo(self.clear, background=236)
        final, info = self.check(image, {"fallback", "already_full"})
        self.assertTrue(all(a >= b for a, b in zip(final.shape, image.shape)))  # nothing cut

    def shadows(self, backgrounds):
        """Colours change in shadow, so check where the four markers really are."""
        from pipeline.crop import detect
        m = cv2.getPerspectiveTransform(np.float32([[0, 0], [799, 0], [799, 1119], [0, 1119]]), np.float32(self.clear))
        marks = cv2.perspectiveTransform(np.float32([MARKS]), m)[0]
        for width in (1, 5, 15, 30, 60, 120):  # hard to soft
            for background in backgrounds:
                with self.subTest(width=width, background=background):
                    quad, reason, info = detect(photo(self.clear, background, shadow=width))
                    if quad is not None:
                        inside = [cv2.pointPolygonTest(quad, tuple(map(float, p)), True) > 20 for p in marks]
                        self.assertEqual(inside, [True] * 4, info)

    def test_writing_slope_is_corrected_without_cutting(self):
        from pipeline.crop import writing_slope
        for degrees in (-4, 3):
            turn = cv2.getRotationMatrix2D((400, 560), degrees, 1)
            image = cv2.warpAffine(paper(), turn, (800, 1120), borderValue=(238, 238, 238))
            with self.subTest(degrees=degrees):
                self.assertAlmostEqual(writing_slope(image)[0], -degrees, delta=.5)
                self.check(image, {"already_full", "fallback"})
        half = paper()
        half[560:] = cv2.warpAffine(half[560:], cv2.getRotationMatrix2D((400, 280), 6, 1), (800, 560), borderValue=(238,) * 3)
        self.assertEqual(writing_slope(half), (0.0, "unsure"))
        self.assertEqual(writing_slope(np.full((1000, 700, 3), 230, np.uint8))[1], "unsure")

    def test_shadow_on_dark_table(self):
        self.shadows((40, 70))

    def test_shadow_on_light_table(self):
        self.shadows((110, 150, 190))

    def test_only_top_and_bottom_edges_visible(self):
        """Like a tall phone photo: textured dark table above and below, paper past both sides."""
        size = (1075, 2388)
        corners = [(-60, 420), (1130, 380), (1140, 2010), (-70, 2050)]
        image = photo(corners, background=45, size=size)
        rng = np.random.default_rng(1)
        table = np.zeros(size[::-1], np.uint8)
        cv2.fillConvexPoly(table, np.int32(corners), 1)
        weave = cv2.GaussianBlur(rng.normal(0, 60, (*size[::-1], 1)).astype(np.float32), (0, 0), 2)[..., None] * 3
        image = np.where(table[..., None] == 1, image, np.clip(image + weave, 0, 90)).astype(np.uint8)
        _, info = self.check(image, {"cropped"})
        self.assertEqual(info["cut_sides"], ["top", "bottom"])
        self.assertLess(info["kept_percent"], 80)

    def test_page_running_out_of_the_photo(self):
        self.check(photo([(-15, 150), (1090, 170), (1085, 1390), (-10, 1360)]), {"cropped", "fallback"})

    def test_page_filling_the_photo(self):
        _, info = self.check(photo([(-4, -4), (1079, -4), (1079, 1504), (-4, 1504)]), {"already_full", "fallback"})

    def test_blank_page_and_small_card(self):
        from pipeline.crop import crop_page
        blank = np.full((1200, 900, 3), 255, np.uint8)
        self.assertNotEqual(crop_page(blank)[2]["status"], "cropped")
        small = photo([(400, 500), (650, 500), (650, 850), (400, 850)])
        self.assertEqual(crop_page(small)[2]["reason"], "no_page_region")

    def test_experiment_on_a_synthetic_pdf(self):
        from ocr_experiment import crop
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            folder = base / "input/SAMPLE01"
            folder.mkdir(parents=True)
            (base / "work").mkdir()
            a4 = Image.new("RGB", (1654, 2339), "white")  # photo placed on a white A4 page
            shot = Image.fromarray(cv2.cvtColor(photo(self.clear), cv2.COLOR_BGR2RGB))
            a4.paste(shot, (290, 400))
            a4.save(folder / "report.pdf", "PDF", resolution=200, quality=95)
            old = os.umask(0o077)
            try:
                summary = crop("t1", base)
                with self.assertRaises(FileExistsError):
                    crop("t1", base)
            finally:
                os.umask(old)
            (page,), = summary.values()
            self.assertEqual(page["status"], "cropped", page)
            out = base / "work/v2/experiments/t1/sample-1p"
            image = cv2.imread(str(out / "crops/page-01.png"))
            self.assertEqual(marks_found(image), [True] * 4)
            self.assertTrue((out / "check/page-01.jpg").is_file())
            self.assertEqual((out / "crops/page-01.png").stat().st_mode & 0o777, 0o600)
            self.assertEqual(json.loads((out / "metrics.json").read_text()), [page])

    def test_batch_ocr_crops_by_default(self):
        """The real --ocr path with a fake model: crop, timeout, every page, reuse."""
        from pipeline.batch_ocr import process
        from pipeline.ingest import KIT, ingest
        from tests.test_ingest import blank_pdf

        class Engine:
            settings = {"model": "fake"}

            def recognize(self, image):
                self.metrics = {}
                h, w = cv2.imdecode(np.frombuffer(image, np.uint8), cv2.IMREAD_COLOR).shape[:2]
                return f"{w}x{h}"

        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            student = base / "input/W01/DEMO01"
            student.mkdir(parents=True)
            shots = [Image.fromarray(cv2.cvtColor(photo(c), cv2.COLOR_BGR2RGB)) for c in
                     (self.clear, [(-4, -4), (1079, -4), (1079, 1504), (-4, 1504)])]
            shots[0].save(student / "r.pdf", "PDF", resolution=150, save_all=True, append_images=shots[1:])
            (student / "a.c").write_text("int x;")
            (base / "input/W01/manual.pdf").write_bytes(blank_pdf())
            (base / "input/W01/week.json").write_text(json.dumps(
                {"lab_profile": "data_structures_lab", "experiment_ids": ["Exp 1"]}))

            def run(**kwargs):
                results = process("W01", KIT / "prompts", ingest("W01", base=base), Engine(), base=base, **kwargs)
                self.assertEqual(results, {"DEMO01": "complete"})
                return json.loads((base / "work/v2/W01/DEMO01/ocr.json").read_text())
            doc = run()
            self.assertEqual([p["page"] for p in doc["pages"]], [1, 2])
            self.assertEqual(doc["pages"][0]["crop"]["status"], "cropped")
            self.assertNotEqual(doc["pages"][1]["crop"]["status"], "cropped")
            seconds = [p["seconds"] for p in doc["pages"]]
            self.assertEqual([p["seconds"] for p in run()["pages"]], seconds)  # reused
            self.assertNotIn("crop", run(crop=False)["pages"][0])  # full page is a different result

    def test_failed_crop_keeps_the_full_page(self):
        from unittest.mock import patch
        from pipeline import crop_render
        from tests.test_ingest import blank_pdf
        with patch.object(crop_render.sys, "executable", "/bin/false"):
            png, info = crop_render.crop_render(blank_pdf(), 1, 1800)
        self.assertTrue(png.startswith(b"\x89PNG"))
        self.assertEqual(info, {"status": "fallback", "reason": "crop_failed"})
