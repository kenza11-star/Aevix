#!/usr/bin/env python3
"""Write a deterministic source ZIP with paths relative to the project root."""
import argparse
import hashlib
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

ROOT = Path(__file__).absolute().parents[1]
DIRECTORIES = (".agents", ".github", "app/src", "docs", "gradle/wrapper", "scripts")
FILES = (".gitignore", "AGENTS.md", "LICENSE", "THIRD_PARTY_NOTICES.md", "PROGRESS.md", "README.md",
         "build.gradle.kts", "settings.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat", "app/build.gradle.kts")
ALLOW = {".jar": "gradle/wrapper/gradle-wrapper.jar"}
BLOCK = {".git", ".gradle", ".kotlin", ".idea", "build", ".cxx", "__pycache__", "local.properties", ".env"}
BLOCK_SUFFIX = {".apk", ".aab", ".jks", ".keystore", ".zip", ".so", ".class", ".key", ".pem", ".pfx"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    options = parser.parse_args()
    target = options.output.absolute()
    if target.name != "Aevix-Source.zip":
        parser.error("Output must be named Aevix-Source.zip")
    paths = {ROOT / name for name in FILES}
    for directory in DIRECTORIES:
        paths.update(file for file in (ROOT / directory).rglob("*") if file.is_file())
    target.parent.mkdir(parents=True, exist_ok=True)
    with ZipFile(target, "w", ZIP_DEFLATED, compresslevel=9) as archive:
        for source in sorted(paths):
            relative = source.relative_to(ROOT)
            name = relative.as_posix()
            if set(relative.parts) & BLOCK or (source.suffix in ALLOW and ALLOW[source.suffix] != name):
                continue
            if source.suffix in BLOCK_SUFFIX:
                continue
            if any(path.is_symlink() for path in (source, *source.parents) if path != ROOT and ROOT in path.parents):
                raise ValueError(f"Symlink in source selection: {name}")
            info = ZipInfo(name, (2026, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = (0o100755 if name == "gradlew" or name.startswith("scripts/") else 0o100644) << 16
            archive.writestr(info, source.read_bytes(), ZIP_DEFLATED, compresslevel=9)
    with ZipFile(target) as archive:
        assert archive.testzip() is None
        assert set(FILES).issubset(archive.namelist())
        assert ".github/workflows/android-build.yml" in archive.namelist()
        assert "gradle/wrapper/gradle-wrapper.jar" in archive.namelist()
    digest = hashlib.sha256(target.read_bytes()).hexdigest()
    print(f"{target}: {target.stat().st_size} bytes, SHA-256 {digest}")


if __name__ == "__main__":
    main()
