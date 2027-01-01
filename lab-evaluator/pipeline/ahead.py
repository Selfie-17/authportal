"""The next page of a record is prepared while the model reads this one. Finding and straightening the paper takes about three seconds."""
from concurrent.futures import ThreadPoolExecutor

from .crop_render import crop_render
from .crop_short import half_render
from .ingest import pdf_pages
from .ocr import images


def with_halves(pdf, page, edge, renderer, row, cut=half_render):
    """The page as always. When the reader gets stuck: its two halves, and then the other images of images(), so no page loses a chance."""
    views = images(pdf, page, edge, renderer, row)
    yield next(views)
    # On a stuck page nothing may be missing, so the photo is used when the paper was cut out of it.
    if both := cut(pdf, page, edge, row.get("crop", {}).get("status") == "cropped"):
        yield both, "two halves"
    yield from views


class Ahead:
    """A renderer for extract(). It gives exactly the pictures of crop_render."""

    def __init__(self, ready=lambda: True, renderer=crop_render, edge=1800):
        self.edge = edge  # a second try asks for another size, and must not disturb the page that is waiting
        self.ready, self.renderer = ready, renderer  # ready: whether the process of the model runs. It is never started next to a busy thread
        self.pool, self.waiting = ThreadPoolExecutor(1), (None, None)

    def __call__(self, pdf, page, edge):
        (mine, coming), self.waiting = self.waiting, (None, None) if self.waiting[0] == (pdf, page, edge) else self.waiting
        image = coming.result() if mine == (pdf, page, edge) else self.renderer(pdf, page, edge)
        if edge == self.edge and self.waiting[0] != (pdf, page + 1, edge) and self.ready() and page < pdf_pages(pdf):
            self.waiting = (pdf, page + 1, edge), self.pool.submit(self.renderer, pdf, page + 1, edge)
        return image

    def close(self):
        self.pool.shutdown(wait=True, cancel_futures=True)
        self.waiting = None, None
