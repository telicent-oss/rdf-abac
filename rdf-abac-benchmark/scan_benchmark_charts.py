#!/usr/bin/env python3
"""Render ScanFilterQueryEngineBenchmark results (JMH JSON, from -rf json) as a self-contained HTML chart report.

Usage: python3 scan_benchmark_charts.py <jmh-results.json> [output.html] [--subtitle "run details"]

The output defaults to the input path with .html. Charts are inline SVG on a log scale (the two engines differ by up
to four orders of magnitude), with hover tooltips, light and dark modes, and a table view of every number.
Standard library only.
"""
import html
import json
import math
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from scan_benchmark_report import load  # noqa: E402

ENGINES = [("view", "View (today)"), ("scan", "Scan engine")]
SINGLE = [("lookup", "Entity lookup", "GRAPH ?g { <e> ?p ?o }"),
          ("twoHop", "Two-hop", "GRAPH ?g { <e> :knows ?x . ?x :name ?n }"),
          ("unionLookup", "Union default graph lookup", "{ <e> ?p ?o }")]
CONCURRENT = "mixedConcurrent16"


def fmt_ms(ms):
    """Human duration from milliseconds"""
    if ms >= 1000:
        return f"{ms / 1000:.2f} s"
    if ms >= 1:
        return f"{ms:.1f} ms" if ms < 100 else f"{ms:.0f} ms"
    return f"{ms * 1000:.0f} µs"


def fmt_tick(ms):
    """Axis tick at a power of ten, in milliseconds"""
    if ms >= 1000:
        return f"{ms / 1000:g} s"
    if ms >= 1:
        return f"{ms:g} ms"
    return f"{ms * 1000:g} µs"


def fmt_x(n):
    return f"{n:,}"


def line_chart(series, title, subtitle, value_label, width=340, height=270, y_domain=None, show_legend=False):
    """series: {engine: [(graphs, ms, extra_tooltip_line), ...]} -> SVG string. Log x and log y."""
    m = {"l": 52, "r": 74, "t": 12, "b": 40}
    pw, ph = width - m["l"] - m["r"], height - m["t"] - m["b"]
    xs = sorted({x for pts in series.values() for x, _, _ in pts})
    ys = [y for pts in series.values() for _, y, _ in pts]
    ylo, yhi = y_domain or (min(ys), max(ys))
    y0, y1 = math.floor(math.log10(ylo)), math.ceil(math.log10(yhi))
    x0, x1 = math.log10(xs[0]), math.log10(xs[-1])

    def px(x):
        return m["l"] + (math.log10(x) - x0) / (x1 - x0) * pw

    def py(y):
        return m["t"] + ph - (math.log10(y) - y0) / (y1 - y0) * ph

    out = [f'<svg viewBox="0 0 {width} {height}" width="{width}" height="{height}" role="img" '
           f'aria-label="{html.escape(title)}: {html.escape(subtitle)}">']
    # Grid and y ticks: one per decade
    for d in range(y0, y1 + 1):
        y = py(10 ** d)
        out.append(f'<line class="grid" x1="{m["l"]}" x2="{m["l"] + pw}" y1="{y:.1f}" y2="{y:.1f}"/>')
        out.append(f'<text class="tick" x="{m["l"] - 8}" y="{y + 4:.1f}" text-anchor="end">{fmt_tick(10 ** d)}</text>')
    out.append(f'<line class="axis" x1="{m["l"]}" x2="{m["l"] + pw}" y1="{m["t"] + ph}" y2="{m["t"] + ph}"/>')
    for x in xs:
        out.append(f'<text class="tick" x="{px(x):.1f}" y="{m["t"] + ph + 18}" text-anchor="middle">{fmt_x(x)}</text>')
    out.append(f'<text class="axis-title" x="{m["l"] + pw / 2}" y="{height - 4}" text-anchor="middle">'
               f'Named graphs (distributions)</text>')
    # Lines, end labels, points
    for i, (engine, name) in enumerate(ENGINES):
        pts = series.get(engine)
        if not pts:
            continue
        d = " ".join(f'{"M" if j == 0 else "L"}{px(x):.1f},{py(y):.1f}' for j, (x, y, _) in enumerate(pts))
        out.append(f'<path class="line s-{engine}" d="{d}"/>')
        lx, ly, _ = pts[-1]
        out.append(f'<text class="end-label" x="{px(lx) + 9:.1f}" y="{py(ly) + 4:.1f}">{fmt_ms(ly)}</text>')
        for x, y, extra in pts:
            tip = f"{name} · {fmt_x(x)} graphs|{value_label}: {fmt_ms(y)}" + (f"|{extra}" if extra else "")
            out.append(f'<circle class="dot s-{engine}" cx="{px(x):.1f}" cy="{py(y):.1f}" r="4"/>'
                       f'<circle class="hit" cx="{px(x):.1f}" cy="{py(y):.1f}" r="12" tabindex="0" '
                       f'data-tip="{html.escape(tip)}"/>')
    out.append("</svg>")
    legend = ""
    if show_legend:
        legend = '<div class="legend">' + "".join(
            f'<span><i class="key s-{e}"></i>{n}</span>' for e, n in ENGINES) + "</div>"
    return (f'<figure class="card"><figcaption><h3>{html.escape(title)}</h3>'
            f'<p>{html.escape(subtitle)}</p></figcaption>{legend}{"".join(out)}</figure>')


def speedup_bars(rows_by_key, xs, width=1100):
    """Horizontal bars: speed-up at the largest graph count, per query"""
    biggest = xs[-1]
    items = []
    for bench, title, _ in SINGLE:
        v, s = rows_by_key.get((bench, biggest, "view")), rows_by_key.get((bench, biggest, "scan"))
        if v and s:
            items.append((title + " (mean)", v["score_ms"] / s["score_ms"], v["score_ms"], s["score_ms"]))
    v, s = rows_by_key.get((CONCURRENT, biggest, "view")), rows_by_key.get((CONCURRENT, biggest, "scan"))
    if v and s and v["p95_ms"] != "":
        items.append(("Mixed load, 16 clients (p95)", v["p95_ms"] / s["p95_ms"], v["p95_ms"], s["p95_ms"]))
    label_w, bar_h, gap, right = 230, 22, 14, 90
    pw = width - label_w - right
    height = len(items) * (bar_h + gap) + 8
    top = max(i[1] for i in items)
    out = [f'<svg viewBox="0 0 {width} {height}" width="100%" role="img" '
           f'aria-label="Speed-up of the scan engine over the view at {fmt_x(biggest)} graphs">']
    for i, (label, ratio, vms, sms) in enumerate(items):
        y = 4 + i * (bar_h + gap)
        w = max(4.0, ratio / top * pw)
        out.append(f'<text class="bar-label" x="{label_w - 12}" y="{y + bar_h / 2 + 5}" text-anchor="end">'
                   f'{html.escape(label)}</text>')
        # 4px rounded data end, square at the baseline
        out.append(f'<path class="bar s-scan" d="M{label_w},{y} h{w - 4:.1f} a4,4 0 0 1 4,4 v{bar_h - 8} '
                   f'a4,4 0 0 1 -4,4 h-{w - 4:.1f} z"/>')
        out.append(f'<text class="bar-value" x="{label_w + w + 8:.1f}" y="{y + bar_h / 2 + 5}">'
                   f'{ratio:,.0f}× faster</text>')
        tip = f"{label} · {fmt_x(biggest)} graphs|View: {fmt_ms(vms)}|Scan: {fmt_ms(sms)}|{ratio:,.0f}× faster"
        out.append(f'<rect class="hit" x="0" y="{y - gap / 2}" width="{width}" height="{bar_h + gap}" tabindex="0" '
                   f'data-tip="{html.escape(tip)}"/>')
    out.append(f'<line class="axis" x1="{label_w}" x2="{label_w}" y1="0" y2="{height}"/>')
    out.append("</svg>")
    return "".join(out)


def table(rows):
    head = ("<tr><th>Benchmark</th><th>Graphs</th><th>Engine</th><th>Mean</th><th>± error (99.9%)</th>"
            "<th>p50</th><th>p95</th><th>p99</th></tr>")
    body = []
    for r in rows:
        def cell(k):
            return fmt_ms(r[k]) if r[k] != "" else "–"
        body.append(f"<tr><td>{r['benchmark']}</td><td>{fmt_x(r['graphs'])}</td><td>{r['engine']}</td>"
                    f"<td>{cell('score_ms')}</td><td>{cell('error_ms')}</td><td>{cell('p50_ms')}</td>"
                    f"<td>{cell('p95_ms')}</td><td>{cell('p99_ms')}</td></tr>")
    return f'<table><thead>{head}</thead><tbody>{"".join(body)}</tbody></table>'


CSS = """
.viz-root { color-scheme: light;
  --surface-1:#fcfcfb; --page:#f9f9f7; --ink-1:#0b0b0b; --ink-2:#52514e; --muted:#898781;
  --grid:#e1e0d9; --axis:#c3c2b7; --ring:rgba(11,11,11,0.10); --s-view:#eb6834; --s-scan:#2a78d6; }
@media (prefers-color-scheme: dark) { :root:where(:not([data-theme="light"])) .viz-root { color-scheme: dark;
  --surface-1:#1a1a19; --page:#0d0d0d; --ink-1:#f0efec; --ink-2:#c3c2b7; --muted:#898781;
  --grid:#2c2c2a; --axis:#383835; --ring:rgba(255,255,255,0.10); --s-view:#d95926; --s-scan:#3987e5; } }
:root[data-theme="dark"] .viz-root { color-scheme: dark;
  --surface-1:#1a1a19; --page:#0d0d0d; --ink-1:#f0efec; --ink-2:#c3c2b7; --muted:#898781;
  --grid:#2c2c2a; --axis:#383835; --ring:rgba(255,255,255,0.10); --s-view:#d95926; --s-scan:#3987e5; }
body { margin:0; background:var(--page); }
.viz-root { font-family: system-ui, -apple-system, "Segoe UI", sans-serif; color:var(--ink-1); background:var(--page);
  padding:32px; max-width:1200px; margin:0 auto; }
h1 { font-size:24px; font-weight:600; margin:0 0 4px; } h2 { font-size:17px; font-weight:600; margin:32px 0 12px; }
h3 { font-size:14px; font-weight:600; margin:0; } .sub, figcaption p { color:var(--ink-2); font-size:13px; margin:2px 0 0; }
.card { background:var(--surface-1); border-radius:10px; box-shadow:0 0 0 1px var(--ring); padding:16px; margin:0; }
.row > .card { flex:1; min-width:max-content; }
.row { display:flex; gap:16px; flex-wrap:wrap; }
.tiles { display:grid; grid-template-columns:repeat(4, 1fr); gap:16px; margin-top:20px; }
.tile .label { color:var(--ink-2); font-size:13px; } .tile .value { font-size:30px; font-weight:600; margin-top:6px; }
.tile .detail { color:var(--muted); font-size:12px; margin-top:4px; }
.grid { stroke:var(--grid); stroke-width:1; } .axis { stroke:var(--axis); stroke-width:1; }
.tick, .axis-title { fill:var(--muted); font-size:11px; font-variant-numeric:tabular-nums; }
.end-label, .bar-value { fill:var(--ink-2); font-size:12px; } .bar-label { fill:var(--ink-1); font-size:13px; }
.line { fill:none; stroke-width:2; stroke-linejoin:round; stroke-linecap:round; }
.line.s-view { stroke:var(--s-view); } .line.s-scan { stroke:var(--s-scan); }
.dot { stroke:var(--surface-1); stroke-width:2; } .dot.s-view { fill:var(--s-view); } .dot.s-scan { fill:var(--s-scan); }
.bar.s-scan { fill:var(--s-scan); }
.hit { fill:transparent; cursor:default; outline:none; } .hit:focus-visible { stroke:var(--ink-2); stroke-width:1; }
.legend { display:flex; gap:16px; font-size:12px; color:var(--ink-2); margin:10px 0 4px; }
.legend span { display:inline-flex; align-items:center; gap:6px; }
.key { display:inline-block; width:14px; height:2px; border-radius:1px; }
.key.s-view { background:var(--s-view); } .key.s-scan { background:var(--s-scan); }
#tip { position:fixed; pointer-events:none; background:var(--surface-1); color:var(--ink-1); font-size:12px;
  padding:8px 10px; border-radius:8px; box-shadow:0 0 0 1px var(--ring), 0 4px 14px rgba(0,0,0,.12); display:none;
  line-height:1.5; white-space:nowrap; } #tip b { font-weight:600; }
details { margin-top:32px; } summary { cursor:pointer; font-weight:600; font-size:15px; }
table { border-collapse:collapse; font-size:12px; margin-top:12px; width:100%; background:var(--surface-1); }
th, td { text-align:right; padding:5px 10px; border-bottom:1px solid var(--grid); font-variant-numeric:tabular-nums; }
th:nth-child(-n+3), td:nth-child(-n+3) { text-align:left; } th { color:var(--ink-2); font-weight:600; }
.note { color:var(--ink-2); font-size:12px; margin-top:24px; line-height:1.6; }
@media (max-width:900px) { .tiles { grid-template-columns:repeat(2, 1fr); } }
"""

JS = """
const tip = document.getElementById('tip');
function show(el, x, y) {
  const [head, ...lines] = el.dataset.tip.split('|');
  tip.innerHTML = '<b>' + head + '</b><br>' + lines.join('<br>');
  tip.style.display = 'block';
  const w = tip.offsetWidth, h = tip.offsetHeight;
  tip.style.left = Math.min(x + 14, innerWidth - w - 8) + 'px';
  tip.style.top = Math.max(8, y - h - 10) + 'px';
}
document.querySelectorAll('.hit').forEach(el => {
  el.addEventListener('mousemove', e => show(el, e.clientX, e.clientY));
  el.addEventListener('mouseleave', () => tip.style.display = 'none');
  el.addEventListener('focus', () => { const r = el.getBoundingClientRect(); show(el, r.right, r.top); });
  el.addEventListener('blur', () => tip.style.display = 'none');
});
"""


def main():
    args = [a for a in sys.argv[1:]]
    subtitle = ""
    if "--subtitle" in args:
        i = args.index("--subtitle")
        subtitle = args[i + 1]
        del args[i:i + 2]
    if len(args) not in (1, 2):
        sys.exit(__doc__)
    src = Path(args[0])
    dest = Path(args[1]) if len(args) == 2 else src.with_suffix(".html")
    rows = load(src)
    by_key = {(r["benchmark"], r["graphs"], r["engine"]): r for r in rows}
    xs = sorted({r["graphs"] for r in rows})
    biggest, smallest = xs[-1], xs[0]

    # One shared y-domain across the single-thread small multiples, so they compare at a glance
    single_vals = [r["score_ms"] for r in rows if r["benchmark"] in {b for b, _, _ in SINGLE}]
    domain = (min(single_vals), max(single_vals))
    multiples = []
    for i, (bench, title, pattern) in enumerate(SINGLE):
        series = {e: [(x, by_key[(bench, x, e)]["score_ms"],
                       f"± {fmt_ms(by_key[(bench, x, e)]['error_ms'])}" if by_key[(bench, x, e)]["error_ms"] != "" else "")
                      for x in xs if (bench, x, e) in by_key] for e, _ in ENGINES}
        multiples.append(line_chart(series, title, pattern, "Mean", y_domain=domain, show_legend=(i == 0)))

    conc = {e: [(x, by_key[(CONCURRENT, x, e)]["p95_ms"],
                 f"p50: {fmt_ms(by_key[(CONCURRENT, x, e)]['p50_ms'])} · p99: {fmt_ms(by_key[(CONCURRENT, x, e)]['p99_ms'])}")
                for x in xs if (CONCURRENT, x, e) in by_key] for e, _ in ENGINES}
    conc_chart = line_chart(conc, "Mixed load, 16 concurrent clients",
                            "p95 latency, lookup / two-hop / union lookup at random", "p95",
                            width=560, height=300, show_legend=True)

    lk_v, lk_s = by_key[("lookup", biggest, "view")], by_key[("lookup", biggest, "scan")]
    lk_s0 = by_key[("lookup", smallest, "scan")]
    cv, cs = by_key.get((CONCURRENT, biggest, "view")), by_key.get((CONCURRENT, biggest, "scan"))
    tiles = [
        ("Entity lookup, " + fmt_x(biggest) + " graphs", fmt_ms(lk_s["score_ms"]),
         f"was {fmt_ms(lk_v['score_ms'])} · {lk_v['score_ms'] / lk_s['score_ms']:,.0f}× faster"),
        ("p95 under 16 clients, " + fmt_x(biggest) + " graphs", fmt_ms(cs["p95_ms"]) if cs else "–",
         f"was {fmt_ms(cv['p95_ms'])}" if cv else ""),
        (f"Scan lookup, {fmt_x(smallest)} → {fmt_x(biggest)} graphs",
         f"{fmt_ms(lk_s0['score_ms'])} → {fmt_ms(lk_s['score_ms'])}",
         f"flat: {fmt_x(biggest // smallest)}× the graphs, {lk_s['score_ms'] / lk_s0['score_ms']:.1f}× the time"),
        (f"View lookup, {fmt_x(smallest)} → {fmt_x(biggest)} graphs",
         f"{lk_v['score_ms'] / by_key[('lookup', smallest, 'view')]['score_ms']:,.0f}× slower",
         f"{fmt_ms(by_key[('lookup', smallest, 'view')]['score_ms'])} → {fmt_ms(lk_v['score_ms'])}: grows with the graphs"),
    ]
    tiles_html = "".join(f'<div class="card tile"><div class="label">{html.escape(a)}</div>'
                         f'<div class="value">{html.escape(b)}</div><div class="detail">{html.escape(c)}</div></div>'
                         for a, b, c in tiles)

    page = f"""<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>ABAC scan engine: SPARQL latency vs named graphs</title><style>{CSS}</style></head>
<body><div class="viz-root">
<h1>ABAC in the scan: SPARQL latency as distributions grow</h1>
<p class="sub">Today's filtered view gets slower as named graphs grow; with ABAC applied inside TDB2's index scans,
latency stays flat. {html.escape(subtitle)}</p>
<div class="tiles">{tiles_html}</div>
<h2>Single queries: mean time per query</h2>
<div class="row">{"".join(multiples)}</div>
<h2>Under concurrent load, and the speed-up at {fmt_x(biggest)} graphs</h2>
<div class="row">{conc_chart}
<figure class="card" style="flex:1;min-width:420px"><figcaption><h3>Scan engine speed-up at {fmt_x(biggest)} graphs</h3>
<p>View time ÷ scan time</p></figcaption>{speedup_bars(by_key, xs, width=520)}</figure></div>
<p class="note">Log scales: each gridline is ten times the one below. Each point is a JMH result; hover or tab to a point
for its value and error. Each named graph holds 20 entities (80 quads); one graph in four is labelled so the
benchmark user can't see it; union default graph routing is on; every query builds a fresh ABAC request dataset.
Before measuring, every trial checks the intended engine was chosen and that both engines return identical answers.</p>
<details><summary>Table view: every result</summary>{table(rows)}</details>
<div id="tip" role="tooltip"></div>
</div><script>{JS}</script></body></html>"""
    dest.write_text(page)
    print(dest)


if __name__ == "__main__":
    main()
