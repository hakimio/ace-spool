"""Builds app/src/main/assets/catalog.tsv from SpoolmanDB (MIT).

Usage: python tools/build_catalog.py filaments.json
Get filaments.json from https://donkie.github.io/SpoolmanDB/filaments.json

Keeps 1.75 mm filaments only (what the ACE takes), one row per colour with the pack size closest
to 1 kg. Where the source has a single recommended temperature, a range around it is written
(nozzle +/-10, bed +/-5), because tags store a minimum and a maximum.
"""
import json
import pathlib
import sys


def span(rng, single, margin):
    if rng:
        return rng[0], rng[-1]
    if single:
        return max(0, single - margin), single + margin
    return "", ""


best = {}
for f in json.load(open(sys.argv[1], encoding="utf-8")):
    if f["diameter"] != 1.75 or not f["weight"]:
        continue
    key = (f["manufacturer"], f["material"], f["name"])
    if key not in best or abs(f["weight"] - 1000) < abs(best[key]["weight"] - 1000):
        best[key] = f

rows = []
for (brand, material, name), f in sorted(best.items(), key=lambda kv: [s.lower() for s in kv[0]]):
    colour = f["color_hex"] or (f["color_hexes"] or [""])[0]
    row = [brand, material, name, colour[:6], round(f["weight"]),
           *span(f["extruder_temp_range"], f["extruder_temp"], 10),
           *span(f["bed_temp_range"], f["bed_temp"], 5)]
    rows.append("\t".join(" ".join(str(v).split()) for v in row))

out = pathlib.Path(__file__).parent.parent / "app/src/main/assets/catalog.tsv"
out.write_text("\n".join(rows) + "\n", encoding="utf-8", newline="\n")
print(len(rows), "filaments,", out.stat().st_size, "bytes")
