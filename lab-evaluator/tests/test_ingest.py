import json
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile

from pipeline.ingest import BASE, KIT, digest, ingest


def blank_pdf():
    pdf = bytearray(b"%PDF-1.4\n")
    xref = b"0000000000 65535 f \n"
    for i, body in enumerate([
        "/Type /Catalog /Pages 2 0 R",
        "/Type /Pages /Kids [3 0 R] /Count 1",
        "/Type /Page /Parent 2 0 R /MediaBox [0 0 300 300] /Resources << >>",
    ], 1):
        xref += f"{len(pdf):010} 00000 n \n".encode()
        pdf += f"{i} 0 obj\n<< {body} >>\nendobj\n".encode()
    offset = len(pdf)
    pdf += b"xref\n0 4\n" + xref
    pdf += f"trailer\n<< /Size 4 /Root 1 0 R >>\nstartxref\n{offset}\n%%EOF\n".encode()
    return bytes(pdf)


class PhaseOne(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name)
        self.week = self.base / "input/W01"
        self.student = self.week / "DEMO01"
        self.student.mkdir(parents=True)
        self.settings = self.week / "week.json"
        self.config = {"lab_profile": "data_structures_lab", "experiment_ids": ["Exp 1"]}
        self.settings.write_text(json.dumps(self.config))
        (self.week / "manual.pdf").write_bytes(blank_pdf())
        (self.student / "report.pdf").write_bytes(blank_pdf())
        (self.student / "main.c").write_text("int main(void){return 0;}")
        self.out = self.base / "work/v2/W01/DEMO01/ingest.json"

    def batch(self, **kwargs):
        return ingest("W01", base=self.base, **kwargs)

    def test_kit_unchanged(self):
        source = KIT.parent / "lab_evaluator_v2.zip"
        self.assertEqual(digest(source.read_bytes()), "5931df051b0a3162a3dc9cdd5cce928f2d3e04d916843f26ebfb426ed98fe374")
        with ZipFile(source) as z:
            self.assertEqual(len(z.namelist()), 46)
            for name in z.namelist():
                self.assertEqual(z.read(name), (KIT / name).read_bytes())

    def test_cli(self):
        shutil.copy(BASE / "evaluate.py", self.base)
        shutil.copytree(BASE / "pipeline", self.base / "pipeline")
        for args, expected, status in [
            ([], "DEMO01 ingested", 0), ([], "DEMO01 skipped", 0),
            (["DEMO01", "--force"], "DEMO01 ingested", 0),
            (["UNKNOWN"], "", 2),
        ]:
            r = subprocess.run([sys.executable, str(self.base / "evaluate.py"),
                                "W01", *args, "--prompts-dir", str(KIT / "prompts")],
                               capture_output=True, text=True)
            self.assertEqual(r.returncode, status, r.stderr)
            self.assertEqual(r.stdout.strip(), expected)
            if status == 0:
                print("CLI:", r.stdout.strip())

    def test_private_inventory(self):
        (self.week / "students.csv").write_text("id,email\nDEMO01,example@example.org\n")
        self.assertEqual(self.batch(), {"DEMO01": "ingested"})
        data = json.loads(self.out.read_text())
        self.assertEqual(data["manual"]["pages"], 1)
        self.assertEqual(data["files"][1]["pages"], 1)
        self.assertNotIn("@", self.out.read_text())
        self.assertNotIn("int main", self.out.read_text())
        self.assertEqual(self.out.stat().st_mode & 0o777, 0o600)
        self.assertEqual(self.out.parent.stat().st_mode & 0o777, 0o700)

    def test_rerun_and_changes(self):
        self.batch()
        old = self.out.stat().st_ino
        self.assertEqual(self.batch()["DEMO01"], "skipped")
        self.assertEqual(self.out.stat().st_ino, old)
        for path in [self.student/"main.c", self.student/"report.pdf", self.week/"manual.pdf"]:
            path.write_bytes(path.read_bytes() + b"\n")
            self.assertEqual(self.batch()["DEMO01"], "ingested")
        self.config["experiment_ids"].append("Exp 2")
        self.settings.write_text(json.dumps(self.config))
        self.assertEqual(self.batch()["DEMO01"], "ingested")

    def test_batch_isolation_and_selection(self):
        (self.week / "A").mkdir()
        (self.week / "students.csv").write_text("id,email\nABSENT,a@example.org\n")
        self.assertEqual(self.batch(selected=["DEMO01"]), {"DEMO01":"ingested"})
        self.assertEqual(self.batch(), {"A":"needs_review", "ABSENT":"needs_review", "DEMO01":"skipped"})

    def test_bad_week_and_profile(self):
        for key, value in [("lab_profile", "unknown_python"), ("lab_profile", "../v2"),
                           ("experiment_ids", []), ("experiment_ids", ["A", "A"])]:
            self.settings.write_text(json.dumps({**self.config, key:value}))
            with self.assertRaises(ValueError):
                self.batch()
        self.assertFalse(self.out.exists())

    def test_bad_manual_or_roster(self):
        csv = self.week / "students.csv"
        csv.write_text("id,email\nA,a@example.org\nA,b@example.org\n")
        with self.assertRaises(ValueError):
            self.batch()
        csv.unlink()
        (self.week / "manual.pdf").write_bytes(b"%PDF-broken")
        with self.assertRaises(ValueError):
            self.batch()

    def test_paths_and_links(self):
        with self.assertRaises(ValueError):
            ingest("../../", base=self.base)
        with self.assertRaises(ValueError):
            self.batch(selected=["../DEMO01"])
        link = self.student / "link.py"
        link.symlink_to(self.settings)
        self.assertEqual(self.batch()["DEMO01"], "needs_review")
        link.unlink()
        self.out.unlink()
        self.out.symlink_to(self.settings)
        self.assertEqual(self.batch()["DEMO01"], "write_failed")
        self.assertEqual(json.loads(self.settings.read_text()), self.config)

    def test_bad_report_and_recovery(self):
        self.batch()
        report = self.student / "report.pdf"
        report.write_bytes(b"%PDF-broken")
        self.assertEqual(self.batch()["DEMO01"], "needs_review")
        self.assertEqual(json.loads(self.out.read_text())["status"], "needs_review")
        report.write_bytes(blank_pdf())
        self.assertEqual(self.batch()["DEMO01"], "ingested")
        (self.student / "other.pdf").write_bytes(blank_pdf())
        self.assertEqual(self.batch()["DEMO01"], "needs_review")

    def test_notebook_and_sources_never_executed(self):
        code = self.student / "src"
        code.mkdir()
        marker = self.base / "executed"
        text = f"open({str(marker)!r}, 'w').close()"
        for ext in ("py", "java", "html", "js", "css"):
            (code / ("test." + ext)).write_text(text)
        notebook = code / "lab.ipynb"
        notebook.write_text("{}")
        self.assertEqual(self.batch()["DEMO01"], "needs_review")
        notebook.write_text(json.dumps({"cells":[{"cell_type":"code","source":[text],"outputs":[]}]}))
        self.assertEqual(self.batch()["DEMO01"], "ingested")
        self.assertFalse(marker.exists())

    def test_custom_kit(self):
        other = self.base / "demo"
        shutil.copytree(KIT, other)
        prompts = other / "prompts"
        self.batch(prompts=prompts)
        self.assertTrue((self.base / "work/demo/W01/DEMO01/ingest.json").exists())
        self.assertFalse(self.out.exists())
        (prompts / "data_structures_lab/evaluator.md").write_text("synthetic change")
        self.assertEqual(self.batch(prompts=prompts)["DEMO01"], "ingested")

    def test_bad_folder_name_does_not_interrupt_batch(self):
        (self.week / "invalid name").mkdir()
        self.assertEqual(self.batch(), {"[invalid-entry-1]": "needs_review", "DEMO01": "ingested"})
        self.assertEqual(self.batch(selected=["DEMO01"]), {"DEMO01": "skipped"})
