import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("windows_assets", Path(__file__).with_name("create-windows-update-manifest.py"))
windows_assets = importlib.util.module_from_spec(spec)
spec.loader.exec_module(windows_assets)


class WindowsReleaseAssetsTest(unittest.TestCase):
    def test_manifest_matches_the_installer(self):
        with tempfile.TemporaryDirectory() as folder:
            msi = Path(folder) / "Stillday-1.0.32.msi"
            msi.write_bytes(b"installer bytes")
            manifest = windows_assets.create_assets(msi, Path(folder) / "out", "v1.0.32", 34, "1.0.32")
            out = Path(folder) / "out"
            self.assertEqual(manifest["sha256"], hashlib.sha256(b"installer bytes").hexdigest())
            self.assertEqual(json.loads((out / "update-windows.json").read_text()), manifest)
            self.assertEqual((out / "Stillday-windows.msi").read_bytes(), b"installer bytes")
            self.assertIn("Stillday-windows.msi", (out / "SHA256SUMS-windows.txt").read_text())

    def test_tag_and_version_must_agree(self):
        with tempfile.TemporaryDirectory() as folder:
            msi = Path(folder) / "a.msi"
            msi.write_bytes(b"x")
            with self.assertRaises(ValueError):
                windows_assets.create_assets(msi, Path(folder), "v1.0.33", 34, "1.0.32")
            with self.assertRaises(ValueError):
                windows_assets.create_assets(msi, Path(folder), "v1.0", 34, "1.0")


if __name__ == "__main__":
    unittest.main()
