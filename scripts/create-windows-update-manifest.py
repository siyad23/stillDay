"""Create the Windows release assets (installer, update-windows.json, checksums) from the built MSI."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil

MSI_NAME = "Stillday-windows.msi"
MAX_BYTES = 400 * 1024 * 1024


def create_assets(msi: Path, output: Path, release_tag: str, version_code: int, version_name: str) -> dict:
    if not msi.is_file() or msi.suffix.lower() != ".msi":
        raise ValueError("The MSI does not exist.")
    if not re.fullmatch(r"\d+\.\d+\.\d+", version_name):
        raise ValueError("Windows installers need a MAJOR.MINOR.PATCH version.")
    if release_tag != "v" + version_name:
        raise ValueError("The release tag must match the app versionName: v" + version_name)
    if version_code <= 0:
        raise ValueError("The version code must be positive.")
    size = msi.stat().st_size
    if not 0 < size <= MAX_BYTES:
        raise ValueError("The MSI size is invalid.")
    output.mkdir(parents=True, exist_ok=True)
    target = output / MSI_NAME
    if msi.resolve() != target.resolve():
        shutil.copyfile(msi, target)
    sha = hashlib.sha256(target.read_bytes()).hexdigest()
    manifest = {"schemaVersion": 1, "product": "stillday-windows", "versionCode": version_code, "versionName": version_name,
                "msiName": MSI_NAME, "sizeBytes": target.stat().st_size, "sha256": sha}
    metadata = output / "update-windows.json"
    metadata.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    metadata_sha = hashlib.sha256(metadata.read_bytes()).hexdigest()
    (output / "SHA256SUMS-windows.txt").write_text(sha + "  " + MSI_NAME + "\n" + metadata_sha + "  update-windows.json\n", encoding="utf-8")
    return manifest


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--msi", required=True, type=Path)
    parser.add_argument("--output", default=Path("artifacts/windows"), type=Path)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--version-code", required=True, type=int)
    parser.add_argument("--version-name", required=True)
    args = parser.parse_args()
    print(json.dumps(create_assets(args.msi, args.output, args.tag, args.version_code, args.version_name), indent=2))
