#!/usr/bin/env python3
"""Check project creation and first layer editing on a test emulator."""
import argparse
from pathlib import Path
import re
import subprocess
import time
from xml.etree import ElementTree


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--screenshots", type=Path)
    args = parser.parse_args()

    def adb(*command):
        return subprocess.check_output([args.adb, "-e", *command], timeout=35)

    def find(*labels):
        seen = set()
        for _ in range(6):
            try:
                adb("shell", "uiautomator", "dump", "--compressed", hierarchy)
                root = ElementTree.fromstring(adb("exec-out", "cat", hierarchy))
                for node in root.iter("node"):
                    tags = {node.get("text", ""), node.get("content-desc", "")}
                    seen.update(tags - {""})
                    if tags.intersection(labels):
                        return node
            except (subprocess.SubprocessError, ElementTree.ParseError):
                pass
            time.sleep(1)
        raise AssertionError(f"Missing {labels}. Displayed labels: {sorted(seen)}")

    def tap(node):
        assert node.get("enabled") == "true", node.attrib
        left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds", "")))
        assert 0 <= left < right <= 720 and 0 <= top < bottom <= 1640, node.attrib
        adb("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))

    def capture(name):
        if args.screenshots:
            args.screenshots.mkdir(parents=True, exist_ok=True)
            adb("emu", "screenrecord", "screenshot", str((args.screenshots / name).resolve()))

    dimensions = adb("shell", "wm", "size").decode().strip().splitlines()[-1]
    assert dimensions.endswith("720x1640"), f"Expected a 720x1640 test viewport, got {dimensions}"
    hierarchy = "/data/local/tmp/aevix-create-smoke.xml"
    package = "com.aevix.editor"
    try:
        adb("shell", "am", "force-stop", package)
        adb("shell", "am", "start", "-n", f"{package}/.MainActivity")
        tap(find("Create new", "Buat baru"))
        create = find("Create", "Buat")
        capture("02-create.png")
        tap(create)
        add_layer = find("Add layer")
        print("Create opened the editor without scrolling", flush=True)
        capture("03-empty-editor.png")
        tap(add_layer)
        rectangle = find("Rectangle")
        capture("04-add-shapes.png")
        tap(rectangle)
        find("Transform")
        capture("05-selected-layer.png")
        print("Rectangle opened the selected-layer tools", flush=True)
    finally:
        adb("shell", "rm", "-f", hierarchy)


if __name__ == "__main__":
    main()
