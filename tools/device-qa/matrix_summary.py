#!/usr/bin/env python3
"""Aggregate device_qa.py reports from an Android-version matrix run."""

from __future__ import annotations

import csv
import html
import json
import sys
from pathlib import Path

CASE_ORDER = [
    "COMPAT-01",
    "ONBOARD-01",
    "AUTH-01",
    "AUTH-07",
    "ABOUT-01",
    "CREDITS-01",
    "PRIV-02",
    "PRIV-02B",
    "PRIV-07",
    "AUTH-09",
    "HF-04",
    "SRV-02",
    "STOR-05",
    "STOR-04",
    "STOR-02",
    "IMPORT-01",
    "PLUG-05",
    "PLUG-08",
    "PLUG-04",
    "IMG-01",
    "PANIC-04",
    "PANIC-03",
]


def main() -> int:
    if len(sys.argv) < 2:
        print("usage: matrix_summary.py <matrix-output-dir>", file=sys.stderr)
        return 2
    root = Path(sys.argv[1]).resolve()
    api_dirs = sorted(
        [p for p in root.glob("api*") if p.is_dir()],
        key=lambda p: int("".join(ch for ch in p.name if ch.isdigit()) or 0),
    )
    entries = []
    case_ids: list[str] = []
    for d in api_dirs:
        label = d.name.replace("api", "API ")
        exit_file = d / "exit_code.txt"
        exit_code = exit_file.read_text().strip() if exit_file.exists() else "?"
        report_path = d / "results.json"
        if report_path.exists():
            data = json.loads(report_path.read_text(encoding="utf-8"))
            entries.append({"dir": d, "label": label, "exit": exit_code, "data": data})
            for r in data.get("results", []):
                if r["id"] not in case_ids:
                    case_ids.append(r["id"])
        else:
            entries.append({"dir": d, "label": label, "exit": exit_code, "data": None})
    for cid in CASE_ORDER:
        if cid in case_ids:
            case_ids.remove(cid)
    case_ids = CASE_ORDER + case_ids

    summary = {
        "generated_at": __import__("datetime").datetime.now().isoformat(timespec="seconds"),
        "devices": [],
        "cases": case_ids,
    }
    md = ["# ToolNeuron Android Matrix QA", ""]
    md.append("| Device | Android | API | ABI | APK version | PASS | FAIL | SKIP | BLOCKED | Exit |")
    md.append("|---|---|---|---|---|---|---|---|---|---|")
    for e in entries:
        d = e["data"]
        if not d:
            md.append(f"| {e['dir'].name} | — | — | — | — | 0 | 0 | 0 | 0 | {e['exit']} |")
            summary["devices"].append({"label": e["label"], "exit": e["exit"], "report": None})
            continue
        dev = d["device"]
        s = d["summary"]
        md.append(
            f"| {dev['manufacturer']} {dev['model']} | {dev['release']} | {dev['sdk']} | {dev['abi']} | "
            f"{dev['package_version']} | {s['pass']} | {s['fail']} | {s['skip']} | {s['blocked']} | {e['exit']} |"
        )
        summary["devices"].append(
            {
                "label": e["label"],
                "exit": e["exit"],
                "device": dev,
                "summary": s,
                "report_dir": str(e["dir"]),
            }
        )

    md += ["", "## Per-case matrix", ""]
    header = "| Case | " + " | ".join(e["label"] for e in entries) + " |"
    md.append(header)
    md.append("|---|" + "|".join("---" for _ in entries) + "|")
    results_by_dir = {
        e["dir"].name: {r["id"]: r for r in (e["data"] or {}).get("results", [])}
        for e in entries
    }
    for cid in case_ids:
        row = [cid]
        for e in entries:
            r = results_by_dir.get(e["dir"].name, {}).get(cid)
            row.append(r["status"] if r else "—")
        md.append("| " + " | ".join(row) + " |")

    failures = []
    for e in entries:
        for r in (e["data"] or {}).get("results", []):
            if r["status"] in ("FAIL", "BLOCKED"):
                failures.append((e["label"], r))
    if failures:
        md += ["", "## Failures / blocked", ""]
        for label, r in failures:
            md.append(f"- **{label} {r['id']}** ({r['status']}) — {r['title']}: {r['notes'][:300]}")
    else:
        md += ["", "No failures or blocked cases."]

    (root / "matrix_summary.md").write_text("\n".join(md) + "\n", encoding="utf-8")
    summary["results"] = {
        e["dir"].name: (e["data"] or {}).get("results", []) for e in entries
    }
    (root / "matrix_summary.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")

    with (root / "matrix_summary.csv").open("w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(["case"] + [e["label"] for e in entries])
        for cid in case_ids:
            w.writerow([cid] + [
                (results_by_dir.get(e["dir"].name, {}).get(cid) or {}).get("status", "")
                for e in entries
            ])

    rows = []
    for cid in case_ids:
        cells = []
        for e in entries:
            r = results_by_dir.get(e["dir"].name, {}).get(cid)
            st = r["status"] if r else "—"
            cells.append(
                f'<td class="{st.lower()}">{html.escape(st)}</td>'
            )
        rows.append(f"<tr><td><code>{html.escape(cid)}</code></td>{''.join(cells)}</tr>")
    dev_headers = "".join(
        f"<th>{html.escape(e['label'])}<br><small>{html.escape((e['data'] or {}).get('device', {}).get('release', 'missing'))} / API "
        f"{html.escape((e['data'] or {}).get('device', {}).get('sdk', '?'))}</small></th>"
        for e in entries
    )
    html_doc = f"""<!doctype html><html><head><meta charset="utf-8">
<title>ToolNeuron Android Matrix QA</title><style>
body{{font-family:system-ui,sans-serif;margin:24px;color:#111}}
table{{border-collapse:collapse;width:100%;margin-top:12px}} td,th{{border:1px solid #d1d5db;padding:7px 9px;text-align:center}}
th{{background:#1f4e78;color:#fff}} td:first-child,th:first-child{{text-align:left}}
.pass{{background:#dcfce7}} .fail{{background:#fee2e2}} .skip,.blocked{{background:#fef3c7}}
code{{background:#f3f4f6;padding:1px 4px;border-radius:4px}}
</style></head><body><h1>ToolNeuron Android Matrix QA</h1>
<table><thead><tr><th>Case</th>{dev_headers}</tr></thead><tbody>{''.join(rows)}</tbody></table>
<p>Generated {html.escape(summary['generated_at'])}</p></body></html>"""
    (root / "matrix_summary.html").write_text(html_doc, encoding="utf-8")

    try:
        from openpyxl import Workbook  # type: ignore
        from openpyxl.styles import Alignment, Font, PatternFill
        wb = Workbook()
        ws = wb.active
        ws.title = "Matrix"
        ws.append(["ToolNeuron Android Matrix QA", None, None, None, None, None])
        ws["A1"].font = Font(bold=True, size=13)
        ws.append(["Device", "Android", "API", "ABI", "PASS", "FAIL", "SKIP", "BLOCKED", "Exit"])
        for e in entries:
            d = (e["data"] or {}).get("device") or {}
            s = (e["data"] or {}).get("summary") or {}
            ws.append([
                f"{d.get('manufacturer', '')} {d.get('model', e['dir'].name)}".strip(),
                d.get("release", "—"), d.get("sdk", "—"), d.get("abi", "—"),
                s.get("pass", 0), s.get("fail", 0), s.get("skip", 0), s.get("blocked", 0), e["exit"],
            ])
        ws.append([])
        ws.append(["Case"] + [e["label"] for e in entries])
        hrow = ws.max_row
        for c in range(1, len(entries) + 2):
            ws.cell(hrow, c).font = Font(bold=True, color="FFFFFF")
            ws.cell(hrow, c).fill = PatternFill("solid", fgColor="1F4E78")
            ws.cell(hrow, c).alignment = Alignment(horizontal="center")
        for cid in case_ids:
            row = [cid]
            for e in entries:
                r = results_by_dir.get(e["dir"].name, {}).get(cid)
                row.append(r["status"] if r else "—")
            ws.append(row)
            sr = ws.max_row
            for c in range(2, len(entries) + 2):
                val = ws.cell(sr, c).value
                color = {"PASS": "C6EFCE", "FAIL": "FFC7CE", "SKIP": "FFEB9C", "BLOCKED": "FFEB9C"}.get(val, "FFFFFF")
                ws.cell(sr, c).fill = PatternFill("solid", fgColor=color)
        ws.column_dimensions["A"].width = 18
        for c in range(2, len(entries) + 2):
            ws.column_dimensions[ws.cell(hrow, c).column_letter].width = 18
        ws.freeze_panes = f"B{hrow + 1}"
        wb.save(root / "matrix_summary.xlsx")
    except Exception:
        pass

    print((root / "matrix_summary.md").read_text(encoding="utf-8"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
