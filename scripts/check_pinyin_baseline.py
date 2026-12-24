#!/usr/bin/env python3
"""Fail-closed gate comparing a benchmark report with the frozen baseline.

The CI job must not pass when the baseline is missing, malformed, or does not
describe the current embedded harness. Exit status: 0 pass, 1 gate failure,
2 usage/input error.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import sys
from pathlib import Path

import pinyin_benchmark as bench

REQUIRED_CATEGORIES = (
    "exact",
    "repeat_delete",
    "transposition",
    "neighbor_key",
    "substitution",
)


class BaselineError(RuntimeError):
    """Invalid or missing benchmark baseline/report input."""


def embedded_harness_sha256() -> str:
    return hashlib.sha256(bench.HARNESS_SOURCE.encode("utf-8")).hexdigest()


def load_json(path: Path | str, label: str) -> dict:
    file_path = Path(path)
    if not file_path.is_file():
        raise BaselineError(f"{label} not found: {file_path}")
    try:
        data = json.loads(file_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise BaselineError(f"cannot read {label} {file_path}: {exc}") from exc
    if not isinstance(data, dict):
        raise BaselineError(f"{label} must be a JSON object")
    return data


def compare_reports(report: dict, baseline: dict) -> list[str]:
    """Return gate errors; caller exits non-zero when non-empty."""
    errors: list[str] = []
    base = baseline.get("metrics", baseline)
    if not isinstance(base, dict):
        return ["baseline metrics must be an object"]
    base_overall = base.get("overall")
    base_categories = base.get("categories")
    if not isinstance(base_overall, dict) or not isinstance(base_categories, dict):
        return ["baseline must expose metrics.overall and metrics.categories"]

    for field in ("cases", "top1_hits", "top5_hits", "mrr"):
        if field not in base_overall:
            errors.append(f"baseline metrics.overall missing {field}")
    if errors:
        return errors

    harness = baseline.get("harness")
    if not isinstance(harness, dict) or not harness.get("embedded_source_sha256"):
        errors.append("baseline harness.embedded_source_sha256 is missing")
    elif harness["embedded_source_sha256"] != embedded_harness_sha256():
        errors.append(
            "baseline harness hash is stale: "
            f"baseline={harness['embedded_source_sha256']} "
            f"current={embedded_harness_sha256()}"
        )

    base_sha = baseline.get("corpus", {}).get("sha256")
    current_sha = report.get("corpus", {}).get("sha256")
    if not base_sha or not current_sha:
        errors.append("corpus sha256 missing in baseline or report")
    elif base_sha != current_sha:
        errors.append(
            f"corpus sha256 changed: baseline={base_sha} current={current_sha}"
        )
    base_count = baseline.get("corpus", {}).get("case_count")
    current_count = report.get("corpus", {}).get("case_count")
    if base_count is None or current_count is None:
        errors.append("corpus case_count missing in baseline or report")
    elif base_count != current_count:
        errors.append(f"corpus case_count differs: {current_count} != {base_count}")

    current_overall = report.get("overall")
    if not isinstance(current_overall, dict):
        errors.append("report overall missing")
        current_overall = {}
    for field in ("cases", "top1_hits", "top5_hits", "mrr"):
        if field not in current_overall:
            errors.append(f"report overall missing {field}")
    if not errors:
        for field in ("top1_hits", "top5_hits"):
            if current_overall[field] < base_overall[field]:
                errors.append(
                    f"overall {field} regressed: "
                    f"{current_overall[field]} < {base_overall[field]}"
                )
        if current_overall["mrr"] + 1e-9 < base_overall["mrr"]:
            errors.append(
                f"overall mrr regressed: "
                f"{current_overall['mrr']} < {base_overall['mrr']}"
            )

    current_categories = report.get("categories")
    if not isinstance(current_categories, dict):
        errors.append("report categories missing")
        current_categories = {}
    for category in REQUIRED_CATEGORIES:
        base_cat = base_categories.get(category)
        cur_cat = current_categories.get(category)
        if not isinstance(base_cat, dict) or not isinstance(cur_cat, dict):
            errors.append(f"missing category in baseline/report: {category}")
            continue
        missing_fields = [
            field
            for field in ("top1_hits", "top5_hits", "mrr")
            if field not in base_cat or field not in cur_cat
        ]
        if missing_fields:
            errors.append(f"{category} missing metric fields: {missing_fields}")
            continue
        for field in ("top1_hits", "top5_hits"):
            if cur_cat[field] < base_cat[field]:
                errors.append(
                    f"{category} {field} regressed: "
                    f"{cur_cat[field]} < {base_cat[field]}"
                )
        if cur_cat["mrr"] + 1e-9 < base_cat["mrr"]:
            errors.append(
                f"{category} mrr regressed: {cur_cat['mrr']} < {base_cat['mrr']}"
            )

    guardrails = report.get("guardrails")
    if not isinstance(guardrails, dict):
        errors.append("report guardrails missing")
    elif not isinstance(guardrails.get("violations"), list):
        errors.append("report guardrails.violations missing")
    elif guardrails["violations"]:
        ids = [item.get("id") if isinstance(item, dict) else item for item in guardrails["violations"]]
        errors.append(f"guardrail violations: {len(ids)} {ids}")

    return errors


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--report", required=True, type=Path)
    parser.add_argument("--baseline", required=True, type=Path)
    args = parser.parse_args(argv)
    try:
        report = load_json(args.report, "report")
        baseline = load_json(args.baseline, "baseline")
        errors = compare_reports(report, baseline)
    except BaselineError as exc:
        print(f"::error::{exc}", file=sys.stderr)
        return 1
    if errors:
        for error in errors:
            print(f"::error::{error}", file=sys.stderr)
        return 1
    base = baseline.get("metrics", baseline)
    print(
        "benchmark gate passed: "
        f"Top-1 {report['overall']['top1_hits']}/{report['overall']['cases']}, "
        f"Top-5 {report['overall']['top5_hits']}/{report['overall']['cases']}, "
        f"MRR {report['overall']['mrr']:.4f}, guardrail violations 0 "
        f"(baseline Top-1 {base['overall']['top1_hits']}/{base['overall']['cases']})"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
