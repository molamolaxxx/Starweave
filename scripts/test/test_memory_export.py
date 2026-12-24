import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


class MemoryExportTest(unittest.TestCase):
    def test_export(self):
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp) / "v2"
            destination = Path(tmp) / "v1"
            details = source / "memories"
            details.mkdir(parents=True)
            rows = []
            for i, name in enumerate(("project_旧规则.md", "memory_abc.md")):
                file = details / name
                file.write_text("正文" + str(i), encoding="utf-8")
                rows.append(dict(id=str(i), file=str(file), retention="PINNED", revision=2))
            index = source / "MEMORY_INDEX.json"
            original = json.dumps(dict(version=2, memories=rows, committedBatches=["secret"]))
            index.write_text(original, encoding="utf-8")
            cmd = [sys.executable, str(Path(__file__).resolve().parents[1] / "export-memory-v1.py"),
                   str(source), str(destination)]
            subprocess.run(cmd, check=True)
            self.assertEqual(index.read_text(encoding="utf-8"), original)
            old = json.loads((destination / "MEMORY_INDEX.json").read_text(encoding="utf-8"))
            self.assertEqual(old["version"], 1)
            self.assertNotIn("committedBatches", old)
            self.assertEqual(len(old["memories"]), 2)
            for i, row in enumerate(old["memories"]):
                self.assertEqual(Path(row["file"]).parent, destination / "memories")
                self.assertEqual(Path(row["file"]).read_text(encoding="utf-8"), "正文" + str(i))
            self.assertNotEqual(subprocess.run(cmd, stderr=subprocess.PIPE).returncode, 0)


if __name__ == "__main__":
    unittest.main()
