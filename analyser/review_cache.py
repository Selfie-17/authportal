"""Private, short-lived workstation checkpoints, never part of a portal export."""
import hashlib
import json
import logging
import os
from pathlib import Path
import tempfile
import time

TTL = 24 * 3600
log = logging.getLogger("evaluation")


def directory():
    path = os.getenv("RGUKT_REVIEW_CACHE")
    if not path:
        return None
    root = Path(path)
    root.mkdir(mode=0o700, parents=True, exist_ok=True)
    if root.is_symlink() or root.stat().st_uid != os.getuid() or root.stat().st_mode & 0o077:
        raise PermissionError("Private evaluator cache required")
    return root


def expire(root):
    if root:
        for path in root.glob("review-*"):
            if path.is_file() and time.time() - path.stat().st_mtime > TTL:
                path.unlink(missing_ok=True)


def cached(stage, key, build):
    root = directory()
    if root is None:
        return build()
    digest = hashlib.sha256(json.dumps([stage, key], sort_keys=True).encode()).hexdigest()
    path = root / ("review-" + digest)
    if path.is_file() and time.time() - path.stat().st_mtime < TTL:
        try:
            value = json.loads(path.read_text())
            log.info("stage=%s checkpoint=hit", stage)
            return value
        except (ValueError, OSError):
            path.unlink(missing_ok=True)
    value = build()
    if value is not None:
        with tempfile.NamedTemporaryFile(mode="w", dir=root, prefix="review-", delete=False) as temp:
            json.dump(value, temp, allow_nan=False)
        os.replace(temp.name, path)
    return value
