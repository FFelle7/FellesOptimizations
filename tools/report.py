"""Check the archived combat measurements and redraw the README figure."""
import csv
import json
from pathlib import Path
from statistics import mean

DOCS = Path(__file__).resolve().parents[1] / "docs"
DATA = DOCS / "data"
runs = json.loads((DATA / "combat.json").read_text())
rows = []
for name in ("off-a", "on-a", "on-b", "off-b"):
    run = runs[name]
    with (DATA / f"{name}.csv").open() as f:
        ticks = list(csv.DictReader(f))
    times = sorted(int(t["ns"]) / 1e6 for t in ticks)
    p95 = times[284]  # nearest rank, ceil(300 * 0.95)
    stats = run["workload"]
    if ([int(t["tick"]) for t in ticks] != list(range(1, 301))
            or p95 != stats["p95_ms"]
            or abs(mean(times) - stats["mean_ms"]) > 0.000001
            or int(ticks[-1]["hits"]) != stats["hits"]):
        raise ValueError(f"Inconsistent tick data in {name}")
    gb = run["equipment_stats"]["bytes"] / 1e9
    rows.append((name, gb, p95))
    print(f"{name:6}  {gb:.3f} GB  mean {mean(times):.3f} ms  p95 {p95:.3f} ms")

off = mean(r[1] for r in rows if r[0].startswith("off"))
on = mean(r[1] for r in rows if r[0].startswith("on"))
print(f"Reduction in average allocated bytes: {100 * (1 - on / off):.2f}%")

svg = ['<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1060 338" width="1060" height="338">',
       '<rect width="1060" height="338" rx="14" fill="#101d2a"/>',
       '<g font-family="Segoe UI, sans-serif" fill="#f3f6fa">']


def label(x, y, value, size=19, color="#f3f6fa"):
    svg.append(f'<text x="{x}" y="{y}" fill="{color}" font-size="{size}">{value}</text>')


label(34, 43, "500 bots   /   300 ticks per run", 24)
label(142, 89, "Server thread allocation · GB", 18, "#b0c5d9")
label(610, 89, "95th percentile tick · ms", 18, "#b0c5d9")
for i, (name, gb, p95) in enumerate(rows):
    y = 110 + 48 * i
    color = "#57dcc3" if name.startswith("on") else "#91a9c5"
    label(34, y + 18, name.replace("-", " ").upper(), 17, color)
    for x, val, scale in [(142, gb, 10), (610, p95, 100)]:
        width = 315 * val / scale
        svg.append(f'<rect x="{x}" y="{y}" width="{width:.2f}" height="22" rx="3" fill="{color}"/>')
        label(x + 325, y + 18, f"{val:.3f}", 17)
label(34, 316, "Run order shown   /   Lower is better on both axes   /   Both scales start at zero", 16, "#b0c5d9")
(DOCS / "images/combat.svg").write_text("\n".join(svg + ["</g></svg>"]) + "\n", encoding="utf-8")
