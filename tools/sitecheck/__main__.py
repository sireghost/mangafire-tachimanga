"""Check the signed store extensions once. No account, scheduled job or signing key is needed."""

import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import sys
import tempfile

from playwright.sync_api import Error as BrowserError, sync_playwright

from . import Packages, RELEASES, ROOT, SITES
from .checks import check_source
from .diagnosis import diagnose


def exit_code(sources):
    states = {row["status"] for result in sources.values() for row in result["checks"].values()}
    if "review" in states:
        return 2
    return 0 if states == {"pass"} else 1


def summary(slug, report):
    def line(stage, row):
        extra = row.get("count") or row.get("format") or row.get("reason", "").replace("_", " ")
        if row.get("reason") == "count_drop":
            extra = f"{row['count']} now, previously {row['previous']}"
        if row.get("http") and row["status"] != "pass":
            extra += f" HTTP {row['http']}"
        return f"{stage} {row['status']}" + (f" ({extra})" if extra else "")
    title = SITES[slug]["name"] + " " + report["version"]
    checks = " | ".join(line(stage, row) for stage, row in report["checks"].items())
    lines = [title, "  " + checks]
    if "working_mirror" in report:
        lines.append("  All five checks passed on " + report["working_mirror"] +
                     ". Choose it under Comix domain if needed. No migration is required.")
    elif report.get("mirrors"):
        lines.append("  No alternative Comix domain was fully verified.")
    return "\n".join(lines)


def save(report):
    folder = ROOT / "build" / "sitecheck"
    folder.mkdir(exist_ok=True, parents=True)
    suffix = "-" + next(iter(report["sources"])) if len(report["sources"]) == 1 else ""
    target = folder / (report["mode"] + suffix + ".json")
    # Keep one complete result for each mode, even if a run is interrupted.
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=folder, delete=False) as out:
        json.dump(report, out, ensure_ascii=False, indent=2)
        out.write("\n")
    os.replace(out.name, target)
    return target


def run(args):
    mode = "offline" if args.offline else "live"
    selected = list(RELEASES) if args.source == "all" else [args.source]
    print("Offline samples. Image checks validate addresses only." if args.offline else
          "Live public samples. Cover and reader image checks read up to 64 bytes each.")
    sources = {}
    report = {"mode": mode, "started": datetime.now(timezone.utc).isoformat(), "sources": sources}
    shared = {}
    with Packages(args.cache, selected) as packages, sync_playwright() as runtime:
        browser = runtime.webkit.launch(headless=True)
        report["webkit"] = browser.version
        try:
            for slug in selected:
                result = check_source(browser, packages, slug, shared, args.offline)
                sources[slug] = result
                print(summary(slug, result), flush=True)
        finally:
            browser.close()
    report["finished"] = datetime.now(timezone.utc).isoformat()
    path = save(report)
    status = exit_code(sources)
    if status == 1:
        print("Some checks could not finish. An access block or outage does not confirm a broken extension.")
    if status == 2:
        print("Review the flagged results before changing an extension. No files have been published.")
    if args.gemma:
        if status == 2:
            print("Asking local Gemma for a repair suggestion. No changes will be applied.", flush=True)
        report["gemma"] = feedback = diagnose(sources)
        if feedback["status"] == "unavailable":
            print("No validated local suggestion. Check Ollama and the installed Gemma 4 26B model.")
        if feedback["status"] == "not_needed":
            print("No parser failure to review. Gemma was not loaded.")
        for item in feedback.get("suggestions", []):
            print(f"Gemma suggestion for {SITES[item['source']]['name']} ({item['stage']})")
            for key in ("diagnosis", "repair", "test"):
                print("  " + item[key])
        save(report)
    print("Local report saved to", path)
    return status


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--offline", action="store_true", help="Use test pages and no external network.")
    parser.add_argument("--source", default="all", choices=["all", *SITES], help="Check a single extension.")
    parser.add_argument("--gemma", action="store_true", help="Ask local Gemma only about parser failures.")
    parser.add_argument("--cache", type=Path, default=Path(tempfile.gettempdir()) / "tachimanga-mf-build")
    args = parser.parse_args()
    try:
        return run(args)
    except (OSError, ValueError, RuntimeError, BrowserError) as problem:
        # Never print a browser exception that could contain a signed media URL.
        explanation = str(problem) if type(problem) is RuntimeError else type(problem).__name__
        print(f"Check setup failed ({explanation}). See docs/MAINTENANCE.md.", file=sys.stderr)
        return 3


if __name__ == "__main__":
    sys.exit(main())
