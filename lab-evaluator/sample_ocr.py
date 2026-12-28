"""Interactive, local OCR for one anonymous record. Never log source metadata."""
import getpass
import json
import os
from pathlib import Path
import resource
import secrets
import stat
import sys

from pipeline.ingest import BASE, LIMIT, directory
from pipeline.ocr import extract
from pipeline.paddle_engine import guard, preflight, PaddleEngine


def choose(folder):
    """Reservoir sample regular PDFs in a folder of handwritten records."""
    choice = None
    count = 0
    for parent, dirs, names, fd in os.fwalk(folder, follow_symlinks=False):
        for name in names:
            if not name.lower().endswith(".pdf"):
                continue
            info = os.stat(name, dir_fd=fd, follow_symlinks=False)
            if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
                continue
            count += 1
            if secrets.randbelow(count) == 0:
                choice = Path(parent) / name, info
    if choice is None:
        raise ValueError
    return read_pdf(*choice)


def read_pdf(path, info):
    if not stat.S_ISREG(info.st_mode) or not 0 < info.st_size <= LIMIT:
        raise ValueError
    with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as stream:
        if not os.path.samestat(info, os.fstat(stream.fileno())):
            raise ValueError
        data = stream.read(LIMIT + 1)
    if not data.startswith(b"%PDF-") or len(data) > LIMIT:
        raise ValueError
    return data


def sample(folder, base=BASE, attachment=False):
    source = folder.resolve(strict=True)
    if source == base or source in base.parents or base in source.parents:
        raise ValueError
    guard(preflight())
    work = directory(directory(base / "work", True) / "v2", True)
    inputs = directory(base / "input", True)
    if attachment:
        if folder.is_symlink() or source.suffix.lower() != ".pdf":
            raise ValueError
        data = read_pdf(source, source.lstat())
        run = "attachment-" + secrets.token_hex(12)
        inputs = directory(inputs / run, True)
    else:
        run = "sample"
    out = directory(work / run, True) / "SAMPLE01"
    dest = inputs / "SAMPLE01"
    if os.path.lexists(dest) or os.path.lexists(out):
        raise ValueError
    if not attachment:
        data = choose(source)
    dest.mkdir(mode=0o700)
    out.mkdir(mode=0o700)
    with (dest / "report.pdf").open("xb") as stream:
        os.fchmod(stream.fileno(), 0o600)
        stream.write(data)
    doc, _ = extract(data, out, PaddleEngine(), force=True, page_timeout=120)
    return dict(page_count=doc["page_count"],
                failed_or_empty=[p["page"] for p in doc["pages"] if p["status"] != "ok"],
                seconds_per_page=[p["seconds"] for p in doc["pages"]],
                peak_gpu_mib=doc["peak_gpu_mib"])


def private_run(folder, base=BASE, attachment=False):
    # Native libraries can bypass Python logging. Discard both output descriptors
    # in the child and pass only numeric metrics through a separate pipe.
    reader, writer = os.pipe()
    child = os.fork()
    if child == 0:
        os.close(reader)
        with open(os.devnull, "r+b") as null:
            for fd in (0, 1, 2):
                os.dup2(null.fileno(), fd)
        try:
            resource.setrlimit(resource.RLIMIT_CORE, (0, 0))
            os.umask(0o077)
            result = sample(folder, base, attachment)
        except BaseException as exc:
            result = {"error_type": type(exc).__name__}
        try:
            with os.fdopen(writer, "w") as sink:
                json.dump(result, sink, allow_nan=False)
        except BaseException:
            os._exit(1)
        os._exit(0)
    os.close(writer)
    with os.fdopen(reader) as pipe:
        data = pipe.read()
    _, status = os.waitpid(child, 0)
    if status:
        return None
    return json.loads(data)


def main():
    attachment = sys.argv[1:] == ["--attachment"]
    if (len(sys.argv) != 1 and not attachment) or not sys.stdin.isatty():
        return 2
    folder = getpass.getpass("Attachment (hidden): " if attachment else "Folder containing only handwritten PDFs (hidden): ")
    if not folder.strip() or input("Approve one local OCR run? Type OK: ") != "OK":
        return 2
    report = private_run(Path(folder).expanduser(), attachment=attachment)
    if report is None or "error_type" in report:
        print(report["error_type"] if report else "WorkerError")
        return 1
    print(json.dumps(report))
    return int(bool(report["failed_or_empty"]))


if __name__ == "__main__":
    try:
        status = main()
    except BaseException:
        status = 1
    sys.exit(status)
