"""Check the signed store extensions once. AI is off by default."""

import argparse
from datetime import datetime, timezone
import getpass
import json
import os
from pathlib import Path
import sys
import tempfile
import warnings

from playwright.sync_api import Error as BrowserError, sync_playwright

from . import Packages, RELEASES, ROOT, SITES
from .checks import check_source
from .diagnosis import FIELDS, cases_for, diagnose
from ..tool_cache import default_cache


KEY_ENV = "TACHIMANGA_OPENAI_API_KEY"
NETWORK_LABELS = {"dns": "DNS lookup failed", "tls": "TLS error", "connection": "connection failed"}


def exit_code(sources):
    states = {row["status"] for result in sources.values() for row in result["checks"].values()}
    if "review" in states:
        return 2
    return 0 if states == {"pass"} else 1


def summary(slug, report):
    def line(stage, row):
        reason = row.get("reason", "")
        extra = row.get("count") or row.get("format") or NETWORK_LABELS.get(reason, reason.replace("_", " "))
        if row.get("reason") == "count_drop":
            extra = f"{row['count']} now, previously {row['previous']}"
        if row.get("reason") == "release_change":
            extra = f"{row['missing']} of {row['previous']} previous release links missing"
        if row.get("http") and row["status"] != "pass":
            extra += f" HTTP {row['http']}"
        if row.get("retry_at"):
            extra += " until " + datetime.fromtimestamp(row["retry_at"]).astimezone().strftime("%Y-%m-%d %H:%M:%S %z")
        return f"{stage} {row['status']}" + (f" ({extra})" if extra else "")
    title = SITES[slug]["name"] + " " + report["version"]
    checks = " | ".join(line(stage, row) for stage, row in report["checks"].items())
    lines = [title, "  " + checks]
    if "working_mirror" in report:
        lines.append("  All five checks passed on " + report["working_mirror"] +
                     ". Choose it under Comix domain if needed. No migration is required.")
    elif report.get("mirrors"):
        waits = [(domain, stage, row) for domain, checks in report["mirrors"].items()
                 for stage, row in checks.items() if row.get("reason") == "rate_limit"]
        if waits:
            for domain, stage, row in waits:
                lines.append("  " + domain + " " + line(stage, row))
        else:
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


def prompt_for_key():
    if sys.stdin is None or not sys.stdin.isatty():
        return None
    try:
        # Never fall back to an echoed password on an unsupported terminal.
        with warnings.catch_warnings():
            warnings.simplefilter("error", getpass.GetPassWarning)
            return getpass.getpass("Checker API key (hidden, Enter to skip): ").strip()
    except (EOFError, OSError, getpass.GetPassWarning):
        return None


def request_advice(sources, provider, api_key):
    label = "OpenAI" if provider == "openai" else "Gemma"
    if not any(cases_for(sources)):
        print(f"No findings need advice. {label} was not contacted.")
        return {"status": "not_needed"}
    if provider == "openai":
        print("OpenAI advice uses one billable request for up to three findings. No changes will be applied.",
              flush=True)
        if not api_key:
            api_key = prompt_for_key()
    else:
        print("Asking local Gemma for a repair suggestion. No changes will be applied.", flush=True)
    feedback = diagnose(sources, provider=provider, api_key=api_key)
    if feedback["status"] == "unavailable":
        if provider == "gemma":
            print("No validated local suggestion. Check Ollama and the installed Gemma 4 26B model.")
        elif feedback.get("reason") == "missing_key":
            print(f"No valid checker key. OpenAI was not contacted. Run interactively or set {KEY_ENV}.")
        elif "http" in feedback:
            print(f"OpenAI returned HTTP {feedback['http']}. No retry was attempted.")
        else:
            print("No validated OpenAI suggestion. No retry was attempted.")
    for item in feedback.get("suggestions", []):
        print(f"{label} suggestion for {SITES[item['source']]['name']} ({item['stage']})")
        for key in FIELDS:
            print("  " + item[key])
    return feedback


def run(args, api_key=None):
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
    if args.provider:
        report[args.provider] = request_advice(sources, args.provider, api_key)
        save(report)
    print("Local report saved to", path)
    return status


def main():
    parser = argparse.ArgumentParser(prog="check.cmd", description=__doc__, allow_abbrev=False)
    parser.add_argument("--offline", action="store_true", help="Use test pages and no external network.")
    parser.add_argument("--source", default="all", choices=["all", *SITES], help="Check a single extension.")
    model = parser.add_mutually_exclusive_group()
    model.add_argument("--gemma", dest="provider", action="store_const", const="gemma",
                       help="Ask local Gemma only about parser failures.")
    model.add_argument("--openai", dest="provider", action="store_const", const="openai",
                       help="Ask OpenAI about live parser failures only. Uses one paid request. "
                            f"Enter a key when prompted or set {KEY_ENV}.")
    parser.add_argument("--cache", type=Path, default=default_cache(ROOT),
                        help="Directory prepared by build.ps1 (default: build/tool-cache).")
    args = parser.parse_args()
    if args.offline and args.provider == "openai":
        parser.error("--offline cannot be combined with --openai")
    # Keep keys out of the browser and Java child processes. Never use a general API key.
    key = os.environ.pop(KEY_ENV, None)
    os.environ.pop("OPENAI_API_KEY", None)
    try:
        return run(args, key if args.provider == "openai" else None)
    except (OSError, ValueError, RuntimeError, BrowserError) as problem:
        # Never print a browser exception that could contain a signed media URL.
        explanation = str(problem) if type(problem) is RuntimeError else type(problem).__name__
        print(f"Check setup failed ({explanation}). See docs/MAINTENANCE.md.", file=sys.stderr)
        return 3


if __name__ == "__main__":
    sys.exit(main())
