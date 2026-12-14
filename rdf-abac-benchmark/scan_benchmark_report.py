#!/usr/bin/env python3
"""Summarise ScanFilterQueryEngineBenchmark results (JMH JSON, from -rf json) as CSV and a markdown table.

Usage: python3 scan_benchmark_report.py <jmh-results.json> [output-prefix]

Writes <prefix>.csv (one row per benchmark, graph count and engine; tidy, for charting) and
<prefix>.md (view vs scan side by side with the speed-up). The prefix defaults to the input path without .json.
Standard library only.
"""
import csv
import json
import sys
from pathlib import Path


def load(path):
    rows = []
    for r in json.loads(Path(path).read_text()):
        name = r["benchmark"].rsplit(".", 1)[-1]
        params = r.get("params", {})
        metric = r["primaryMetric"]
        pct = metric.get("scorePercentiles", {})
        rows.append({
            "benchmark": name,
            "mode": r["mode"],
            "threads": r["threads"],
            "graphs": int(params["graphs"]),
            "engine": params["engine"],
            "score_ms": metric["score"],
            "error_ms": metric["scoreError"] if metric["scoreError"] == metric["scoreError"] else "",  # NaN -> ""
            "p50_ms": pct.get("50.0", ""),
            "p95_ms": pct.get("95.0", ""),
            "p99_ms": pct.get("99.0", ""),
        })
    rows.sort(key=lambda x: (x["benchmark"], x["graphs"], x["engine"] != "view"))
    return rows


def fmt(v):
    if v == "":
        return "-"
    return f"{v:.3f}" if v < 10 else f"{v:.1f}"


def markdown(rows):
    out = []
    by_key = {(r["benchmark"], r["graphs"], r["engine"]): r for r in rows}
    for bench in sorted({r["benchmark"] for r in rows}):
        sample = next(r for r in rows if r["benchmark"] == bench)
        concurrent = sample["mode"] == "sample"
        out.append(f"### {bench} ({sample['threads']} thread{'s' if sample['threads'] > 1 else ''}, "
                   f"{'latency percentiles' if concurrent else 'mean time per query'})\n")
        if concurrent:
            out.append("| Graphs | View p50 | View p95 | Scan p50 | Scan p95 | p95 speed-up |")
            out.append("|---:|---:|---:|---:|---:|---:|")
        else:
            out.append("| Graphs | View (ms) | Scan (ms) | Speed-up |")
            out.append("|---:|---:|---:|---:|")
        for g in sorted({r["graphs"] for r in rows if r["benchmark"] == bench}):
            v, s = by_key.get((bench, g, "view")), by_key.get((bench, g, "scan"))
            if not v or not s:
                continue
            if concurrent:
                out.append(f"| {g:,} | {fmt(v['p50_ms'])} | {fmt(v['p95_ms'])} | {fmt(s['p50_ms'])} | "
                           f"{fmt(s['p95_ms'])} | {v['p95_ms'] / s['p95_ms']:.0f}× |")
            else:
                out.append(f"| {g:,} | {fmt(v['score_ms'])} ± {fmt(v['error_ms'] or 0)} | "
                           f"{fmt(s['score_ms'])} ± {fmt(s['error_ms'] or 0)} | {v['score_ms'] / s['score_ms']:.0f}× |")
        out.append("")
    return "\n".join(out)


def main():
    if len(sys.argv) not in (2, 3):
        sys.exit(__doc__)
    src = Path(sys.argv[1])
    prefix = Path(sys.argv[2]) if len(sys.argv) == 3 else src.with_suffix("")
    rows = load(src)
    with open(prefix.with_suffix(".csv"), "w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
        w.writeheader()
        w.writerows(rows)
    md = markdown(rows)
    prefix.with_suffix(".md").write_text(md)
    print(md)


if __name__ == "__main__":
    main()
