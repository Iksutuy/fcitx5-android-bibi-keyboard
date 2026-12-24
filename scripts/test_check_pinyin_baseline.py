#!/usr/bin/env python3
"""Unit tests for the fail-closed pinyin benchmark gate."""

from __future__ import annotations

import copy
import json
import tempfile
import unittest
from pathlib import Path

import check_pinyin_baseline as gate


def baseline_data() -> dict:
    return {
        "corpus": {"sha256": "abc", "case_count": 66},
        "harness": {"embedded_source_sha256": gate.embedded_harness_sha256()},
        "metrics": {
            "overall": {
                "cases": 66,
                "top1_hits": 55,
                "top5_hits": 58,
                "mrr": 0.85,
            },
            "categories": {
                "exact": {"top1_hits": 13, "top5_hits": 13, "mrr": 1.0},
                "repeat_delete": {"top1_hits": 9, "top5_hits": 9, "mrr": 1.0},
                "transposition": {"top1_hits": 5, "top5_hits": 5, "mrr": 1.0},
                "neighbor_key": {"top1_hits": 4, "top5_hits": 4, "mrr": 1.0},
                "substitution": {"top1_hits": 1, "top5_hits": 1, "mrr": 1.0},
            },
        },
    }


def report_data() -> dict:
    return {
        "corpus": {"sha256": "abc", "case_count": 66},
        "overall": {
            "cases": 66,
            "top1_hits": 55,
            "top5_hits": 58,
            "mrr": 0.85,
        },
        "categories": copy.deepcopy(
            baseline_data()["metrics"]["categories"]
        ),
        "guardrails": {"total": 7, "violations": []},
    }


class BaselineGateTest(unittest.TestCase):
    def test_passes_matching_report(self):
        self.assertEqual(gate.compare_reports(report_data(), baseline_data()), [])

    def test_missing_guardrails_fails_closed(self):
        report = report_data()
        del report["guardrails"]
        errors = gate.compare_reports(report, baseline_data())
        self.assertIn("report guardrails missing", errors)

    def test_missing_guardrail_violations_field_fails(self):
        report = report_data()
        report["guardrails"] = {"total": 7}
        errors = gate.compare_reports(report, baseline_data())
        self.assertIn("report guardrails.violations missing", errors)

    def test_guardrail_violation_fails(self):
        report = report_data()
        report["guardrails"]["violations"] = [{"id": "negative-jinni"}]
        errors = gate.compare_reports(report, baseline_data())
        self.assertTrue(any("guardrail violations" in e for e in errors))

    def test_missing_baseline_file_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            report_path = tmp_path / "report.json"
            report_path.write_text(json.dumps(report_data()), encoding="utf-8")
            rc = gate.main(
                ["--report", str(report_path), "--baseline", str(tmp_path / "missing.json")]
            )
            self.assertEqual(rc, 1)

    def test_stale_harness_hash_fails(self):
        baseline = baseline_data()
        baseline["harness"]["embedded_source_sha256"] = "old"
        errors = gate.compare_reports(report_data(), baseline)
        self.assertTrue(any("baseline harness hash is stale" in e for e in errors))

    def test_metric_regression_fails(self):
        report = report_data()
        report["overall"]["top1_hits"] = 54
        errors = gate.compare_reports(report, baseline_data())
        self.assertTrue(any("overall top1_hits regressed" in e for e in errors))


if __name__ == "__main__":
    unittest.main()
