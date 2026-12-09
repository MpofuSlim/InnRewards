#!/usr/bin/env python3
"""Fail CI on a HIGH or CRITICAL finding in an OSV-Scanner JSON report.

OSV-Scanner has no severity threshold of its own: it fails on any finding. This
script reads its JSON report (run with --all-packages) and fails only on HIGH
or CRITICAL, after checking the governed waiver file.

  python3 osv_gate.py <osv-results.json> <osv-scanner.toml>

Exit 0: nothing HIGH or CRITICAL (lower findings are listed, not failed).
Exit 1: a HIGH/CRITICAL finding, a severity that cannot be read (fails closed),
        a report that scanned too few packages (a broken SBOM must not pass),
        or a waiver entry that breaks the rules in osv-scanner.toml.

Standard library only (tomllib: Python 3.11+, on every GitHub runner).
"""

import datetime
import json
import os
import re
import sys
import tomllib

# A Maven build resolves hundreds of packages. Fewer than this means the SBOM
# or the scan broke, and an empty report would otherwise read as "no findings".
MIN_PACKAGES = 50
GATING_LABELS = {"HIGH", "CRITICAL"}
# An owner handle, then a colon, then the reason: "@mpofuslim: no fix yet ...".
REASON_SHAPE = re.compile(r"^@[A-Za-z0-9][A-Za-z0-9_-]*: .{20,}", re.DOTALL)


def waiver_problems(config):
    """Every IgnoredVulns entry must name an owner, a reason and a review date."""
    problems = []
    for i, entry in enumerate(config.get("IgnoredVulns", [])):
        where = f"IgnoredVulns[{i}] ({entry.get('id', 'no id')})"
        if not str(entry.get("id", "")).strip():
            problems.append(f"{where}: no id")
        until = entry.get("ignoreUntil")
        if not isinstance(until, (datetime.date, datetime.datetime)):
            problems.append(f"{where}: ignoreUntil must be a TOML date (the review date)")
        if not REASON_SHAPE.match(str(entry.get("reason", "")).strip()):
            problems.append(f"{where}: reason must read '@owner: why it is safe or why there is no fix'")
    return problems


def severity(group, vulns_by_id):
    """'CRITICAL' / 'HIGH' / 'MODERATE' / 'LOW', or None when nothing says."""
    score = group.get("max_severity")
    try:
        value = float(score)
    except (TypeError, ValueError):
        value = None
    if value is not None:
        if value >= 9.0:
            return "CRITICAL"
        if value >= 7.0:
            return "HIGH"
        if value >= 4.0:
            return "MODERATE"
        return "LOW"
    labels = set()
    for vid in group.get("ids", []) + group.get("aliases", []):
        label = (vulns_by_id.get(vid, {}).get("database_specific") or {}).get("severity")
        if label:
            labels.add(str(label).upper())
    for label in ("CRITICAL", "HIGH", "MODERATE", "MEDIUM", "LOW"):
        if label in labels:
            return "MODERATE" if label == "MEDIUM" else label
    return None


def findings(report):
    """(package, version, ids, severity, fixed) for every finding, and the package count."""
    out = []
    packages = 0
    for result in report.get("results") or []:
        for pkg in result.get("packages") or []:
            packages += 1
            vulns = {v.get("id"): v for v in pkg.get("vulnerabilities") or []}
            for group in pkg.get("groups") or []:
                fixed = sorted({
                    event["fixed"]
                    for vid in group.get("ids", [])
                    for affected in vulns.get(vid, {}).get("affected", [])
                    for rng in affected.get("ranges", [])
                    for event in rng.get("events", [])
                    if "fixed" in event
                })
                info = pkg.get("package", {})
                out.append((info.get("name"), info.get("version"), group.get("ids", []),
                            severity(group, vulns), ", ".join(fixed) or "none"))
    return out, packages


def main(argv):
    if len(argv) != 3:
        print(__doc__)
        return 2
    report_path, config_path = argv[1], argv[2]
    failed = False

    with open(config_path, "rb") as f:
        problems = waiver_problems(tomllib.load(f))
    for p in problems:
        print(f"::error file={config_path}::{p}")
    failed |= bool(problems)

    if not os.path.isfile(report_path) or os.path.getsize(report_path) == 0:
        print(f"::error::OSV-Scanner wrote no report at {report_path}; the scan failed. See its step.")
        return 1
    with open(report_path, encoding="utf-8") as f:
        rows, packages = findings(json.load(f))

    if packages < MIN_PACKAGES:
        print(f"::error::OSV-Scanner reported only {packages} package(s) (expected at least "
              f"{MIN_PACKAGES}). The SBOM or the scan is broken, so no finding can be trusted.")
        failed = True

    lines = ["## OSV dependency scan", "",
             f"{packages} packages scanned, {len(rows)} finding(s). HIGH and CRITICAL fail the build.", ""]
    if rows:
        lines += ["| Severity | Package | Version | Advisory | Fixed in |", "|---|---|---|---|---|"]
    for name, version, ids, sev, fixed in sorted(rows, key=lambda r: (r[3] or "~", r[0] or "")):
        shown = sev or "UNKNOWN"
        lines.append(f"| {shown} | {name} | {version} | {', '.join(ids)} | {fixed} |")
        if sev is None or sev in GATING_LABELS:
            failed = True
            why = "severity could not be read (fails closed)" if sev is None else sev
            print(f"::error::{name} {version}: {', '.join(ids)} ({why}). Fixed in: {fixed}. "
                  "Raise the version with a pom override, or add a governed entry to osv-scanner.toml.")
        else:
            print(f"::notice::{name} {version}: {', '.join(ids)} ({sev}), not gating. Fixed in: {fixed}.")

    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as f:
            f.write("\n".join(lines) + "\n")
    else:
        print("\n".join(lines))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
