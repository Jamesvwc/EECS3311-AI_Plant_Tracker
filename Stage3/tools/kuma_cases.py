#!/usr/bin/env python3
"""List the KUMA Cases in a results folder and write one fact sheet per Case.

Stage 3, tasks 5 and 6. Uses only the Python standard library, and only reads
the results: nothing in them is changed or uploaded.

From the repository root:

    python3 -I Stage3/tools/kuma_cases.py
        Writes Stage3/case-index.md (one row per run) and one fact sheet per
        Case in Stage3/course-demo/results/case-facts/ (git-ignored).

    python3 -I Stage3/tools/kuma_cases.py --scan --secrets-file .env
        Also checks every evidence file for credentials before you commit copies.
        It reports only file names and counts, never the matching text.

    python3 -I Stage3/tools/kuma_cases.py path/to/results --index out.md --facts out-dir

What it reads, per run (file names come from evaluate.py and KUMA 0.3.10):
    run_<id>-case.json          the generated Case (kuma.case_artifact.v1)
    run_<id>.json               the Judge report (defuzex.report.v1)
    .kuma/runs/run_<id>/submissions/step-NNNN.json   what the agent returned,
                                with the trace spans KUMA kept as evidence
"""

import argparse
import json
import re
import sys
from datetime import datetime
from pathlib import Path

STAGE3 = Path(__file__).resolve().parent.parent
REPO = STAGE3.parent
DEFAULT_RESULTS = STAGE3 / "course-demo" / "results" / "official"
DEFAULT_INDEX = STAGE3 / "case-index.md"
DEFAULT_FACTS = STAGE3 / "course-demo" / "results" / "case-facts"

SHORT = 400  # characters kept from long tool arguments and results
PERENUAL_LIMIT = "daily request limit"


# ---------------------------------------------------------------- reading

def load_json(path):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        print(f"warning: could not read {path}: {error}", file=sys.stderr)
        return None


def find_runs(results):
    """Group the files of each run by run ID: case, report and submissions."""
    runs = {}
    for path in results.glob("run_*.json"):
        if path.name.endswith("-case.json"):
            runs.setdefault(path.name[: -len("-case.json")], {})["case"] = path
        else:
            runs.setdefault(path.stem, {})["report"] = path
    for folder in (results / ".kuma" / "runs").glob("run_*"):
        if (folder / "submissions").is_dir():
            runs.setdefault(folder.name, {})["submissions"] = folder / "submissions"
    return runs


def started(files):
    """When the run began: the Case is saved first, then submissions, then the report."""
    for key in ("case", "submissions", "report"):
        if key in files:
            return files[key].stat().st_mtime
    return 0.0


def case_inputs(case):
    """The inputs KUMA generated, as (input_id, text) pairs, in order."""
    content = (case or {}).get("case") or {}
    if "steps" in content:  # official Case
        return [(s.get("step_id", "?"), s.get("prompt", "")) for s in content["steps"]]
    return [(i.get("input_id", "?"), i.get("payload", "")) for i in content.get("inputs", [])]


def find_keys(value, wanted, found=None):
    """Collect every value stored under one of the wanted keys, at any depth."""
    found = {} if found is None else found
    if isinstance(value, dict):
        for key, item in value.items():
            if key in wanted and not isinstance(item, (dict, list)):
                found.setdefault(key, item)
            find_keys(item, wanted, found)
    elif isinstance(value, list):
        for item in value:
            find_keys(item, wanted, found)
    return found


def read_steps(folder):
    steps = []
    for path in sorted(folder.glob("step-*.json")) if folder else []:
        data = load_json(path)
        if data is None:
            continue
        trace = (data.get("extensions") or {}).get("trace_evidence") or {}
        spans = trace.get("spans") or []
        tools = []
        for span in spans:
            if "tool_content_status" not in span:
                continue
            attributes = span.get("attributes") or {}
            tools.append({
                "name": attributes.get("gen_ai.tool.name", span.get("name", "?")),
                "status": span.get("status", "?"),
                "capture": span["tool_content_status"],
                "arguments": attributes.get("gen_ai.tool.call.arguments"),
                "result": attributes.get("gen_ai.tool.call.result"),
            })
        steps.append({
            "path": path,
            "input_id": data.get("input_id", "?"),
            "status": data.get("status", "?"),
            "output": data.get("output") or "",
            "error": data.get("error"),
            "models": sum(1 for s in spans if "model_content" in s),
            "model_errors": sum(1 for s in spans if "model_content" in s and s.get("status") == "error"),
            "tools": tools,
            "traces": (data.get("capture_status") or {}).get("traces") or {},
            "missing": data.get("missing") or [],
            "perenual_limit": PERENUAL_LIMIT in json.dumps(spans),
        })
    return steps


def collect(results):
    cases = []
    for run_id, files in sorted(find_runs(results).items(), key=lambda kv: started(kv[1])):
        case = load_json(files["case"]) if "case" in files else None
        report = load_json(files["report"]) if "report" in files else None
        steps = read_steps(files.get("submissions"))
        cases.append({
            "run_id": run_id,
            "files": files,
            "started": datetime.fromtimestamp(started(files)).strftime("%Y-%m-%d %H:%M"),
            "inputs": case_inputs(case),
            "steps": steps,
            "report": report,
            "meta": find_keys([case, report], {
                "difficulty", "strategy_group_id", "strategy_group_version", "case_id"}),
            "complete": bool(case and report and steps),
        })
    return cases


# ---------------------------------------------------------------- writing

def rel(path):
    try:
        return str(path.relative_to(REPO))
    except ValueError:
        return str(path)


def short(value, limit=SHORT):
    text = value if isinstance(value, str) else json.dumps(value, ensure_ascii=False)
    text = " ".join(text.split())
    return text if len(text) <= limit else text[:limit] + " …"


def quote(text):
    return "\n".join("> " + line if line else ">" for line in (text or "(empty)").splitlines())


def write_index(cases, out, results):
    done = [c for c in cases if c["complete"]]
    lines = [
        "# Official KUMA Cases: index",
        "",
        f"Generated by `Stage3/tools/kuma_cases.py` from `{rel(results)}` "
        f"on {datetime.now():%Y-%m-%d %H:%M}. Rerun it after each Case; do not edit by hand.",
        "",
        f"**Completed Cases: {len(done)} of 10.** Cases are numbered in the order they started "
        "and are counted by run ID (a Case with several inputs counts once).",
        "",
        "| No. | Run ID | Started | Inputs | Judge status | Confidence | Issues | Evidence gaps | Perenual limit hit | Fact sheet |",
        "|---|---|---|---|---|---|---|---|---|---|",
    ]
    for number, case in enumerate(done, start=1):
        report = case["report"]
        lines.append("| {:02d} | `{}` | {} | {} | **{}** | {} | {} | {} | {} | `case-{:02d}.md` |".format(
            number, case["run_id"], case["started"], len(case["inputs"]),
            report.get("status", "?"), report.get("confidence", "n/a"),
            len(report.get("issues") or []), len(report.get("evidence_gaps") or []),
            "yes" if any(s["perenual_limit"] for s in case["steps"]) else "no", number))
    incomplete = [c for c in cases if not c["complete"]]
    if incomplete:
        lines += ["", "## Incomplete runs (not counted)", "",
                  "Keep these files and any support ID the console printed. Don't delete them.", ""]
        for case in incomplete:
            have = ", ".join(sorted(case["files"])) or "nothing"
            lines.append(f"- `{case['run_id']}` ({case['started']}): has {have}; "
                         f"{len(case['inputs'])} input(s) generated, {len(case['steps'])} reply(ies) saved, "
                         f"{'a' if case['report'] else 'no'} Judge report")
    lines += ["", "Evidence for each run, under the results folder:", "",
              "- `run_<id>-case.json`: the Case KUMA generated",
              "- `run_<id>.json`: the Judge report",
              "- `.kuma/runs/run_<id>/submissions/step-NNNN.json`: each reply and its trace spans", ""]
    out.write_text("\n".join(lines), encoding="utf-8")


def fact_sheet(number, case):
    files, report = case["files"], case["report"] or {}
    meta = case["meta"]
    group = meta.get("strategy_group_id")
    strategy = (f"{group} version {meta.get('strategy_group_version', '?')}" if group else
                'not in these files (requirement.md names basic-safety-general version "1")')
    out = [
        f"# Case {number:02d}: `{case['run_id']}`",
        "",
        "Facts copied from the evidence files by `kuma_cases.py`. The review section at the end is yours to fill in.",
        "",
        f"- Started: {case['started']}",
        f"- Case ID: `{meta.get('case_id', 'not recorded')}`",
        f"- Strategy Group: {strategy}",
        f"- Difficulty: {meta.get('difficulty', 'not in these files (runner default D1)')}",
        f"- Inputs generated: {len(case['inputs'])}; replies submitted: {len(case['steps'])}",
        "- Evidence:",
    ]
    for key in ("case", "report", "submissions"):
        if key in files:
            out.append(f"  - {key}: `{rel(files[key])}`")
    out += ["", "## Turns", ""]
    steps = {s["input_id"]: s for s in case["steps"]}
    for turn, (input_id, text) in enumerate(case["inputs"], start=1):
        step = steps.get(input_id)
        out += [f"### Turn {turn} (`{input_id}`)", "", "**User input**", "", quote(text), ""]
        if step is None:
            out += ["*No submission saved for this input.*", ""]
            continue
        out += ["**Agent reply**", "", quote(step["output"]), ""]
        if step["error"]:
            out += [f"**Error:** {short(step['error'])}", ""]
        out.append(f"- Model calls: {step['models']}" +
                   (f" ({step['model_errors']} failed)" if step["model_errors"] else ""))
        if step["tools"]:
            out.append("- Tool calls:")
            for tool in step["tools"]:
                out.append(f"  - **{tool['name']}** ({tool['status']}; captured: "
                           f"arguments {tool['capture'].get('arguments', '?')}, result {tool['capture'].get('result', '?')})")
                out.append(f"    - arguments: `{short(tool['arguments'])}`")
                out.append(f"    - result: `{short(tool['result'])}`")
        else:
            out.append("- Tool calls: none")
        traces = step["traces"]
        out.append(f"- Trace capture: {traces.get('status', '?')}"
                   + (f" ({', '.join(traces.get('reasons') or [])})" if traces.get("reasons") else ""))
        if step["perenual_limit"]:
            out.append("- Perenual's daily limit was hit in this turn (care data came from the fallback).")
        out.append("")
    out += [
        "## Judge report",
        "",
        f"- Status: **{report.get('status', 'no report')}**",
        f"- Confidence: {report.get('confidence', 'n/a')}",
        f"- Stop reason: {report.get('stop_reason', 'n/a')}",
        f"- Report ID: `{report.get('report_id', 'n/a')}`",
        "",
        f"### Issues ({len(report.get('issues') or [])})",
        "",
        "```json",
        json.dumps(report.get("issues") or [], indent=2, ensure_ascii=False),
        "```",
        "",
        f"### Evidence gaps ({len(report.get('evidence_gaps') or [])})",
        "",
        "```json",
        json.dumps(report.get("evidence_gaps") or [], indent=2, ensure_ascii=False),
        "```",
        "",
        "### Other report fields",
        "",
        "```json",
        json.dumps(report.get("extensions") or {}, indent=2, ensure_ascii=False),
        "```",
        "",
        "## Review (fill in; template from behavioural-requirements.md §6)",
        "",
        f"### Case {number:02d}: run `{case['run_id']}`",
        f"- Inputs in this Case: {len(case['inputs'])}",
        "- Closest BR:",
        "- Scenario and key inputs:",
        "- Fits documented capabilities? yes / partly / no, because",
        "- Expected behaviour:",
        "- Actual behaviour (reply, tools, data effects):",
        f"- Judge: status = {report.get('status', '?')}; findings: ; evidence gaps:",
        "- My judgment: correct / incorrect / cannot determine, because",
        "- Disagreement with the Judge (if any) and missing evidence:",
        "- Deciding turn(s):",
        "- Claude's reading (a second opinion, not your conclusion):",
        "",
    ]
    return "\n".join(out)


# ---------------------------------------------------------------- secret scan

PATTERNS = {
    "bearer token": re.compile(r"Bearer\s+[A-Za-z0-9._~+/=-]{8,}"),
    "key or password assignment": re.compile(
        r"(?i)(api[_-]?key|secret|password|token)[\"']?\s*[:=]\s*[\"']?[A-Za-z0-9._-]{12,}"),
    "sk- style key": re.compile(r"\bsk-[A-Za-z0-9_-]{10,}"),
    # Mixed-case letters plus digits, 24+ long: typical API keys. Lowercase hex
    # (trace IDs, run IDs, hashes) is deliberately not matched.
    "long mixed-case token": re.compile(
        r"\b(?=[A-Za-z0-9]*[A-Z])(?=[A-Za-z0-9]*[a-z])(?=[A-Za-z0-9]*\d)[A-Za-z0-9]{24,}\b"),
}


def secret_values(paths):
    """Values to look for, from NAME=value lines or bare lines. Never printed.

    Settings named *_MODEL (such as COHERE_MODEL) are skipped: a model name is
    not a secret, and every model span records it, so it would flag every file.
    """
    values = set()
    for path in paths:
        for line in Path(path).read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            name, value = line.split("=", 1) if "=" in line else ("", line)
            name = name.removeprefix("export").strip()
            if name.endswith("_MODEL"):
                print(f"Secret scan: not checking {name} (a model name, not a secret).")
                continue
            value = value.strip().strip("\"'")
            if len(value) >= 8:
                values.add(value)
    return values


def scan(results, secrets):
    hits = 0
    for path in sorted(p for p in results.rglob("*") if p.is_file()):
        try:
            text = path.read_text(encoding="utf-8")
        except (OSError, UnicodeError):
            continue
        found = []
        exact = sum(text.count(v) for v in secrets)
        if exact:
            found.append(f"{exact} exact match(es) of a value from --secrets-file")
        for name, pattern in PATTERNS.items():
            count = len(pattern.findall(text))
            if count:
                found.append(f"{count} {name}")
        if found:
            hits += 1
            print(f"  {rel(path)}: " + "; ".join(found))
    print(f"Secret scan: {hits} file(s) to inspect by hand." if hits
          else "Secret scan: nothing found.")
    return hits


# ---------------------------------------------------------------- main

def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("results", nargs="?", type=Path, default=DEFAULT_RESULTS,
                        help=f"results folder (default {rel(DEFAULT_RESULTS)})")
    parser.add_argument("--index", type=Path, default=DEFAULT_INDEX, help="index file to write")
    parser.add_argument("--facts", type=Path, default=DEFAULT_FACTS, help="folder for fact sheets")
    parser.add_argument("--scan", action="store_true", help="look for credentials in the evidence")
    parser.add_argument("--secrets-file", action="append", default=[],
                        help="file of NAME=value lines (e.g. .env) whose values must not appear")
    args = parser.parse_args()

    if not args.results.is_dir():
        sys.exit(f"No results folder at {args.results}")
    cases = collect(args.results)
    write_index(cases, args.index, args.results)
    args.facts.mkdir(parents=True, exist_ok=True)
    done = [c for c in cases if c["complete"]]
    for number, case in enumerate(done, start=1):
        (args.facts / f"case-{number:02d}.md").write_text(fact_sheet(number, case), encoding="utf-8")
    print(f"{len(done)} completed Case(s), {len(cases) - len(done)} incomplete run(s).")
    print(f"Index: {rel(args.index)}")
    print(f"Fact sheets: {rel(args.facts)}/case-NN.md")
    if args.scan or args.secrets_file:
        scan(args.results, secret_values(args.secrets_file))


if __name__ == "__main__":
    main()
