#!/usr/bin/env python3
"""Refresh the reference effect inventory from a saved official index and the asset manifest."""
import argparse
import csv
from html.parser import HTMLParser
import json
from pathlib import Path
import re
from urllib.parse import urljoin

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/com/aevix/editor"
REFERENCE = "https://guide.alightmotion.com/effects/"


class EffectIndex(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.items = []
        self.href = None
        self.text = []

    def handle_starttag(self, tag, attrs):
        if tag == "a":
            self.href = dict(attrs).get("href")
            self.text = []

    def handle_data(self, data):
        if self.href:
            self.text.append(data.strip())

    def handle_endtag(self, tag):
        if tag == "a":
            name = " ".join(text for text in self.text if text)
            if name and self.href and re.fullmatch(r"[a-z0-9][a-z0-9_-]*", self.href):
                self.items.append((self.href, name))
            self.href = None


def effect_inventory(path, observed):
    parser = EffectIndex()
    parser.feed(path.read_text())
    if not parser.items:
        raise ValueError("No public effect index anchors")
    registry = (SOURCE / "Effects.kt").read_text()
    internal = re.findall(r'spec\((\d+), "([^"]+)", "([^"]+)", "([^"]+)"', registry)
    norm = lambda value: re.sub(r"[^a-z0-9]", "", value.lower().replace("&", "and"))
    matches = {norm(label): (code, slug, group) for code, slug, label, group in internal}
    overrides = {"gaussian-blur": "gaussianblur", "exposure-gamma": "exposureandgamma",
                 "brightness-contrast": "brightnessandcontrast", "saturation-vibrance": "vibrance"}
    used = set()
    with (ROOT / "docs/effects.csv").open("w", newline="") as dump:
        writer = csv.writer(dump)
        writer.writerow(("internal_id", "reference_name", "source_url", "observed_date", "observed_id", "params", "implementation", "status", "fixture", "preview_ms", "notes"))
        for link, name in dict(parser.items).items():
            result = matches.get(overrides.get(link, norm(name)))
            if result is None:
                writer.writerow(("", name, urljoin(REFERENCE, link), observed, "", "", "", "unsupported", "", "", "No verified Aevix mapping"))
            else:
                code, slug, group = result
                used.add(slug)
                writer.writerow((slug, name, urljoin(REFERENCE, link), observed, "", "Effects.kt", f"GLES3 opcode {code}",
                                 "implemented_unverified", "Host original fixture", "", "Reference behavior and XML identity unverified"))
        for code, slug, label, group in internal:
            if slug not in used:
                writer.writerow((slug, "", "", "", "", "Effects.kt", f"GLES3 opcode {code}", "implemented_unverified",
                                 "Host original fixture", "", f"Aevix {label} ({group})"))
    print(f"{len(dict(parser.items))} reference entries, {len(internal)} original effects, {len(used)} candidate semantic matches")


def manifest():
    assets = []

    def add(slug, title, category, media_format, source, preview, **extra):
        assets.append(dict(id=slug, title=title, category=category, tags=[category], version=1,
                           format=media_format, source=source, license="Apache-2.0", provenance="Original Aevix",
                           preview=preview, compatibility="Aevix scene v1", **extra))

    library = (SOURCE / "Library.kt").read_text()
    shape_ids = re.findall(r'AssetShape\("([a-z]+)", "([^"]+)"\)', library)
    shape_ids += [(f"polygon-{n}", {3: "Triangle", 4: "Diamond"}.get(n, f"{n}-sided polygon")) for n in range(3, 16)]
    shape_ids += [(f"star-{n}", f"{n}-point star") for n in range(3, 15)]
    shape_ids += [(f"burst-{n}", f"{n}-ray burst") for n in range(8, 16)]
    for slug, title in shape_ids:
        add(slug, title, "Vector shapes", "Editable path recipe", "VectorTools.kt", "ShapeSample", bundled_bytes=0)
    for slug, title, category in re.findall(r'Template\("([^"]+)", "([^"]+)", "([^"]+)"', library):
        add(slug, title, category, "Scene recipe", "Library.kt", "Editable template in editor", bundled_bytes=0)
    easing_names = re.findall(r'Easing\("([^"]+)"', library)
    easing_names = [name for name in easing_names if '$' not in name]
    easing_names += [f"{name} {direction}" for name in ("Sine", "Quadratic", "Cubic", "Quartic", "Quintic", "Exponential", "Circular", "Back")
                     for direction in ("In", "Out", "In/out")]
    for title in easing_names:
        add(title.lower().replace(" ", "-").replace("/", "-"), title, "Easing", "Cubic Bézier or hold", "Library.kt",
            "Curve panel", bundled_bytes=0)
    for slug, title, voice, milliseconds in re.findall(
            r'SoundEffect\("([^"]+)", "([^"]+)", SoundVoice\.([A-Z]+), (\d+),', (SOURCE / "SoundLibrary.kt").read_text()):
        generated_bytes = 44 + 96 * int(milliseconds)
        add(slug, title, "Sound effects", "48 kHz mono PCM WAV", "SoundLibrary.kt", "Place on timeline and play",
            bundled_bytes=0, rendered_bytes=generated_bytes, voice=voice)
    icon = ROOT / "app/src/main/res/drawable/aevix_mark.xml"
    add("aevix-mark", "Aevix mark", "UI art", "Vector drawable", "aevix_mark.xml", "App launcher",
        bundled_bytes=icon.stat().st_size)
    assert len({asset["id"] for asset in assets}) == len(assets)
    (ROOT / "app/src/main/assets/asset-manifest.json").write_text(json.dumps({"schema": 1, "assets": assets},
                                                                             ensure_ascii=False, indent=2) + "\n")
    print(f"{len(assets)} asset entries")


if __name__ == "__main__":
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--effect-index", type=Path)
    args.add_argument("--observed-date")
    parsed = args.parse_args()
    if parsed.effect_index and not parsed.observed_date:
        args.error("--observed-date is required for a reference inventory")
    if parsed.effect_index:
        effect_inventory(parsed.effect_index, parsed.observed_date)
    manifest()
