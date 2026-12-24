#!/usr/bin/env python3
"""Tests for scripts/pinyin_benchmark.py and the fixed input corpus (stdlib only)."""

from __future__ import annotations

import argparse
import copy
import io
import json
import os
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPTS = ROOT / "scripts"
if str(SCRIPTS) not in sys.path:
    sys.path.insert(0, str(SCRIPTS))

import pinyin_benchmark as bench  # noqa: E402

CORPUS_PATH = ROOT / "docs/research/2026-12-23-pinyin-fixed-input-set.json"
BASELINE_PATH = ROOT / "docs/research/2026-12-24-pinyin-baseline.json"
DOC_PATH = ROOT / "docs/research/2026-12-23-pinyin-fixed-input-set.md"

REQUIRED_CATEGORIES = {
    "exact",
    "repeat_delete",
    "omission",
    "transposition",
    "neighbor_key",
    "fuzzy",
    "negative",
    "long_tail",
    "substitution",
}
MIN_CASES_PER_CATEGORY = {
    "exact": 8,
    "repeat_delete": 6,
    "omission": 3,
    "transposition": 3,
    "neighbor_key": 3,
    "fuzzy": 8,
    "negative": 8,
    "long_tail": 8,
    "substitution": 1,
}
REQUIRED_INPUTS = {
    "aishangnni",
    "woainni",
    "nihooma",
    "jinni",
    "fannao",
    "nhao",
    "womend",
    "hello",
    "shabi",
    "xian",
    "xi'an",
}


def make_case(
    case_id: str,
    input_value: str,
    category: str,
    expected: list[str],
    **kwargs,
) -> dict:
    case = {
        "id": case_id,
        "input": input_value,
        "category": category,
        "expected": list(expected),
        "must_not_miscorrect": kwargs.pop("must_not_miscorrect", False),
        "expect_passthrough": kwargs.pop("expect_passthrough", False),
        "forbidden": list(kwargs.pop("forbidden", [])),
        "required_fuzzy_flags": list(kwargs.pop("required_fuzzy_flags", [])),
        "tags": list(kwargs.pop("tags", [])),
        "notes": kwargs.pop("notes", ""),
    }
    if kwargs:
        raise TypeError(f"unexpected kwargs: {sorted(kwargs)}")
    return case


def make_corpus(cases: list[dict], *, split: str = "dev") -> dict:
    categories = {}
    for case in cases:
        categories.setdefault(case["category"], "test category")
    return {
        "schema_version": 1,
        "name": "test-fixed-set",
        "created": "2026-12-23",
        "split": split,
        "description": "unit-test corpus",
        "categories": categories,
        "held_out": {
            "status": "reserved",
            "policy": "same schema, kept outside the repo",
        },
        "cases": cases,
    }


def results_text(rows: list[dict]) -> str:
    return "\n".join(json.dumps(row, ensure_ascii=False) for row in rows) + "\n"


def mini_report_fixture() -> tuple[dict, dict]:
    cases = [
        make_case("a", "a", "exact", ["A"]),
        make_case("b", "b", "exact", ["B"]),
        make_case("c", "c", "exact", ["C"]),
        make_case(
            "d", "d", "negative", ["D"], must_not_miscorrect=True, forbidden=["X"]
        ),
        make_case("e", "e", "negative", ["E"], must_not_miscorrect=True),
        make_case("f", "f", "negative", ["F"], must_not_miscorrect=True),
        make_case(
            "hello",
            "hello",
            "negative",
            ["hello"],
            must_not_miscorrect=True,
            expect_passthrough=True,
        ),
    ]
    corpus = make_corpus(cases)
    rows = [
        {
            "input": "a",
            "candidates": ["A", "A", "B"],
            "last_key_ms": 1.0,
            "candidates_ms": 0.5,
            "total_ms": 2.0,
        },
        {
            "input": "b",
            "candidates": ["A", "B"],
            "last_key_ms": 2.0,
            "candidates_ms": 0.5,
            "total_ms": 3.0,
        },
        {
            "input": "c",
            "candidates": ["A"],
            "last_key_ms": 3.0,
            "candidates_ms": 0.5,
            "total_ms": 4.0,
        },
        {
            "input": "d",
            "candidates": ["D", "X"],
            "last_key_ms": 4.0,
            "candidates_ms": 0.5,
            "total_ms": 5.0,
        },
        {
            "input": "e",
            "candidates": ["Z"],
            "last_key_ms": 5.0,
            "candidates_ms": 0.5,
            "total_ms": 6.0,
        },
        {
            "input": "f",
            "candidates": ["F", "Y"],
            "last_key_ms": 6.0,
            "candidates_ms": 0.5,
            "total_ms": 7.0,
        },
        {
            "input": "hello",
            "candidates": ["何鲁丽"],
            "last_key_ms": 7.0,
            "candidates_ms": 0.5,
            "total_ms": 8.0,
        },
    ]
    return corpus, bench.parse_results_text(results_text(rows))


class FixedCorpusTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.corpus = bench.load_corpus(CORPUS_PATH)
        cls.cases = cls.corpus["cases"]

    def test_corpus_validates(self):
        self.assertEqual(bench.validate_corpus(self.corpus), [])

    def test_current_corpus_is_66_cases_in_nine_categories(self):
        counts = {}
        for case in self.cases:
            counts[case["category"]] = counts.get(case["category"], 0) + 1
        self.assertEqual(
            counts,
            {
                "exact": 13,
                "repeat_delete": 9,
                "substitution": 1,
                "omission": 4,
                "transposition": 5,
                "neighbor_key": 4,
                "fuzzy": 10,
                "negative": 8,
                "long_tail": 12,
            },
        )
        self.assertEqual(len(self.cases), 66)
        self.assertEqual(set(self.corpus["categories"]), set(counts))

    def test_hello_is_informational_not_a_guardrail(self):
        hello = next(case for case in self.cases if case["input"] == "hello")
        self.assertFalse(hello["must_not_miscorrect"])
        self.assertFalse(hello["expect_passthrough"])
        self.assertIn("informational", hello["tags"])
        self.assertIn("known-limitation", hello["tags"])
        guardrails = [
            case for case in self.cases if case["must_not_miscorrect"]
        ]
        self.assertEqual(len(guardrails), 7)

    def test_beijin_and_hello_are_documented_known_limitations(self):
        by_input = {case["input"]: case for case in self.cases}
        for input_value in ("beijin", "hello"):
            case = by_input[input_value]
            self.assertFalse(case["must_not_miscorrect"], input_value)
            self.assertIn("known-limitation", case["tags"], input_value)

    def test_required_categories_and_minimum_counts(self):
        counts = {}
        for case in self.cases:
            counts[case["category"]] = counts.get(case["category"], 0) + 1
        self.assertEqual(set(counts), REQUIRED_CATEGORIES)
        for category, minimum in MIN_CASES_PER_CATEGORY.items():
            self.assertGreaterEqual(counts[category], minimum, category)
        self.assertEqual(self.corpus["split"], "dev")
        self.assertEqual(self.corpus["schema_version"], 1)

    def test_required_plan_inputs_are_present(self):
        by_input = {case["input"]: case for case in self.cases}
        missing = REQUIRED_INPUTS - set(by_input)
        self.assertFalse(missing, f"missing required inputs: {sorted(missing)}")
        self.assertEqual(by_input["aishangnni"]["category"], "repeat_delete")
        self.assertEqual(by_input["nihooma"]["category"], "substitution")
        self.assertEqual(by_input["jinni"]["category"], "negative")
        self.assertEqual(by_input["xi'an"]["category"], "negative")
        self.assertTrue(by_input["jinni"]["must_not_miscorrect"])
        self.assertTrue(by_input["fannao"]["must_not_miscorrect"])
        self.assertTrue(by_input["nhao"]["must_not_miscorrect"])
        self.assertTrue(by_input["womend"]["must_not_miscorrect"])
        self.assertFalse(by_input["hello"]["must_not_miscorrect"])
        self.assertTrue(by_input["shabi"]["must_not_miscorrect"])
        self.assertTrue(by_input["xian"]["must_not_miscorrect"])
        self.assertTrue(by_input["xi'an"]["must_not_miscorrect"])
        self.assertFalse(by_input["hello"]["expect_passthrough"])

    def test_expected_targets_for_required_inputs(self):
        by_input = {case["input"]: case for case in self.cases}
        self.assertEqual(by_input["aishangnni"]["expected"], ["爱上你"])
        self.assertEqual(by_input["woainni"]["expected"], ["我爱你"])
        self.assertEqual(by_input["nihooma"]["expected"], ["你好吗"])
        self.assertEqual(by_input["jinni"]["expected"], ["金妮"])
        self.assertEqual(by_input["fannao"]["expected"], ["烦恼"])
        self.assertEqual(by_input["nhao"]["expected"], ["你好"])
        self.assertEqual(by_input["womend"]["expected"], ["我们的"])
        self.assertEqual(by_input["hello"]["expected"], ["hello"])
        self.assertEqual(by_input["shabi"]["expected"], ["傻逼"])
        self.assertEqual(by_input["xi'an"]["expected"], ["西安"])
        self.assertIn("先", by_input["xian"]["expected"])
        self.assertIn("吉妮", by_input["jinni"]["forbidden"])
        self.assertIn("好", by_input["nhao"]["forbidden"])

    def test_every_case_has_the_documented_fields(self):
        required_fields = {
            "id",
            "input",
            "category",
            "expected",
            "must_not_miscorrect",
            "expect_passthrough",
            "forbidden",
            "required_fuzzy_flags",
            "tags",
            "notes",
        }
        for case in self.cases:
            self.assertTrue(required_fields.issubset(case), case.get("id"))
            self.assertTrue(case["notes"].strip(), case["id"])

    def test_fuzzy_cases_declare_known_flags(self):
        fuzzy = [case for case in self.cases if case["category"] == "fuzzy"]
        self.assertTrue(fuzzy)
        for case in fuzzy:
            self.assertTrue(case["required_fuzzy_flags"], case["id"])
            self.assertTrue(
                set(case["required_fuzzy_flags"]) <= bench.KNOWN_FUZZY_FLAGS,
                case["id"],
            )
        self.assertIn(
            "EN_ENG",
            next(case for case in fuzzy if case["input"] == "lenjing")[
                "required_fuzzy_flags"
            ],
        )

    def test_held_out_policy_is_reserved(self):
        held_out = self.corpus["held_out"]
        self.assertEqual(held_out["status"], "reserved")
        self.assertTrue(held_out["policy"].strip())
        self.assertNotEqual(self.corpus["split"], "heldout")

    def test_minimal_pairs_exist(self):
        by_input = {case["input"]: case for case in self.cases}
        pairs = [
            ("aishangni", "aishangnni"),
            ("woaini", "woainni"),
            ("shangni", "shangnni"),
            ("jintian", "jintiann"),
            ("womende", "womend"),
        ]
        for plain, typo in pairs:
            self.assertIn(plain, by_input)
            self.assertIn(typo, by_input)


class CorpusValidationTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.corpus = bench.load_corpus(CORPUS_PATH)

    def assert_invalid(self, mutate, fragment: str):
        data = copy.deepcopy(self.corpus)
        mutate(data)
        errors = bench.validate_corpus(data)
        self.assertTrue(errors, f"expected validation error containing {fragment!r}")
        self.assertTrue(
            any(fragment in error for error in errors),
            f"no error contained {fragment!r}: {errors}",
        )

    def test_bad_schema_version(self):
        self.assert_invalid(lambda d: d.update(schema_version=2), "schema_version")

    def test_empty_cases(self):
        self.assert_invalid(lambda d: d.update(cases=[]), "cases")

    def test_duplicate_id(self):
        self.assert_invalid(
            lambda d: d["cases"][1].update(id=d["cases"][0]["id"]), "duplicate id"
        )

    def test_duplicate_input(self):
        self.assert_invalid(
            lambda d: d["cases"][1].update(input=d["cases"][0]["input"]),
            "duplicate input",
        )

    def test_unknown_category(self):
        self.assert_invalid(
            lambda d: d["cases"][0].update(category="mystery"), "unknown category"
        )

    def test_empty_expected(self):
        self.assert_invalid(lambda d: d["cases"][0].update(expected=[]), "expected")

    def test_invalid_input_characters(self):
        self.assert_invalid(lambda d: d["cases"][0].update(input="Ni Hao"), "input")

    def test_forbidden_overlaps_expected(self):
        def mutate(data):
            case = data["cases"][0]
            case["forbidden"] = [case["expected"][0]]

        self.assert_invalid(mutate, "forbidden")

    def test_unknown_fuzzy_flag(self):
        def mutate(data):
            case = next(c for c in data["cases"] if c["category"] == "fuzzy")
            case["required_fuzzy_flags"] = ["NOT_A_FLAG"]

        self.assert_invalid(mutate, "fuzzy")

    def test_fuzzy_flags_only_on_fuzzy_category(self):
        def mutate(data):
            case = next(c for c in data["cases"] if c["category"] == "exact")
            case["required_fuzzy_flags"] = ["EN_ENG"]

        self.assert_invalid(mutate, "required_fuzzy_flags")

    def test_missing_held_out_policy(self):
        self.assert_invalid(lambda d: d["held_out"].update(policy=""), "held_out")

    def test_non_boolean_must_not_miscorrect(self):
        self.assert_invalid(
            lambda d: d["cases"][0].update(must_not_miscorrect=1),
            "must_not_miscorrect",
        )

    def test_duplicate_expected(self):
        self.assert_invalid(
            lambda d: d["cases"][0].update(expected=["A", "A"]), "expected"
        )

    def test_duplicate_forbidden(self):
        self.assert_invalid(
            lambda d: d["cases"][0].update(forbidden=["X", "X"]), "forbidden"
        )


class ResultParsingTests(unittest.TestCase):
    def test_parse_skips_blank_and_comment_lines(self):
        text = (
            "\n# meta comment\n"
            + json.dumps({"input": "a", "candidates": ["A"]})
            + "\n\n"
            + json.dumps(
                {
                    "input": "b",
                    "candidates": ["B", "C"],
                    "last_key_ms": 1.5,
                    "candidates_ms": 0.25,
                    "total_ms": 2.0,
                }
            )
        )
        results = bench.parse_results_text(text)
        self.assertEqual(list(results), ["a", "b"])
        self.assertEqual(results["a"]["candidates"], ["A"])
        self.assertEqual(results["b"]["last_key_ms"], 1.5)
        self.assertEqual(results["b"]["total_ms"], 2.0)

    def test_parse_rejects_malformed_json(self):
        with self.assertRaises(bench.BenchmarkError) as ctx:
            bench.parse_results_text("{not json}\n")
        self.assertIn("invalid JSON", str(ctx.exception))

    def test_parse_rejects_missing_candidates(self):
        with self.assertRaises(bench.BenchmarkError) as ctx:
            bench.parse_results_text(json.dumps({"input": "a"}) + "\n")
        self.assertIn("candidates", str(ctx.exception))

    def test_parse_rejects_non_string_candidates(self):
        with self.assertRaises(bench.BenchmarkError) as ctx:
            bench.parse_results_text(
                json.dumps({"input": "a", "candidates": ["A", 3]}) + "\n"
            )
        self.assertIn("candidates", str(ctx.exception))

    def test_parse_rejects_duplicate_input(self):
        text = results_text(
            [
                {"input": "a", "candidates": ["A"]},
                {"input": "a", "candidates": ["B"]},
            ]
        )
        with self.assertRaises(bench.BenchmarkError) as ctx:
            bench.parse_results_text(text)
        self.assertIn("duplicate", str(ctx.exception))

    def test_parse_rejects_non_numeric_timing(self):
        text = results_text([{"input": "a", "candidates": ["A"], "last_key_ms": "1"}])
        with self.assertRaises(bench.BenchmarkError) as ctx:
            bench.parse_results_text(text)
        self.assertIn("timing", str(ctx.exception))

    def test_parse_rejects_negative_timing(self):
        text = results_text([{"input": "a", "candidates": ["A"], "total_ms": -1}])
        with self.assertRaises(bench.BenchmarkError):
            bench.parse_results_text(text)

    def test_parse_rejects_empty_results(self):
        with self.assertRaises(bench.BenchmarkError):
            bench.parse_results_text("\n# only a comment\n")


class EvaluationTests(unittest.TestCase):
    def setUp(self):
        self.corpus, self.results = mini_report_fixture()
        self.report = bench.evaluate(
            self.corpus, self.results, source="<memory>"
        )

    def test_overall_metrics(self):
        overall = self.report["overall"]
        self.assertEqual(overall["cases"], 7)
        self.assertEqual(overall["top1_hits"], 3)
        self.assertAlmostEqual(overall["top1_rate"], 3 / 7)
        self.assertEqual(overall["top5_hits"], 4)
        self.assertAlmostEqual(overall["top5_rate"], 4 / 7)
        self.assertAlmostEqual(overall["mrr"], 3.5 / 7)
        self.assertAlmostEqual(overall["mrr_at_5"], 3.5 / 7)

    def test_non_guardrail_and_guardrail_metrics(self):
        non_guardrail = self.report["non_guardrail"]
        self.assertEqual(non_guardrail["cases"], 3)
        self.assertEqual(non_guardrail["top1_hits"], 1)
        self.assertEqual(non_guardrail["top5_hits"], 2)
        self.assertAlmostEqual(non_guardrail["mrr"], 0.5)
        guardrail = self.report["guardrail_metrics"]
        self.assertEqual(guardrail["cases"], 4)
        self.assertEqual(guardrail["top1_hits"], 2)
        self.assertEqual(guardrail["top5_hits"], 2)
        self.assertAlmostEqual(guardrail["mrr"], 0.5)

    def test_category_breakdown(self):
        categories = self.report["categories"]
        self.assertEqual(list(categories), ["exact", "negative"])
        self.assertEqual(categories["exact"]["cases"], 3)
        self.assertEqual(categories["exact"]["top1_hits"], 1)
        self.assertEqual(categories["negative"]["cases"], 4)
        self.assertEqual(categories["negative"]["top1_hits"], 2)

    def test_guardrail_violations_and_reasons(self):
        guardrails = self.report["guardrails"]
        self.assertEqual(guardrails["total"], 4)
        self.assertEqual(guardrails["violation_count"], 3)
        violated = {v["id"] for v in guardrails["violations"]}
        self.assertEqual(violated, {"d", "e", "hello"})
        by_id = {case["id"]: case for case in guardrails["cases"]}
        self.assertTrue(by_id["d"]["violation"])
        self.assertTrue(by_id["e"]["violation"])
        self.assertTrue(by_id["hello"]["violation"])
        self.assertFalse(by_id["f"]["violation"])
        self.assertTrue(by_id["d"]["forbidden_hits"])

    def test_candidate_dedup_and_top5(self):
        case_a = next(case for case in self.report["cases"] if case["id"] == "a")
        self.assertEqual(case_a["candidates_top5"], ["A", "B"])
        self.assertEqual(case_a["top1"], "A")
        self.assertEqual(case_a["rank"], 1)

    def test_forbidden_hits_report(self):
        hits = self.report["forbidden_hits"]
        self.assertEqual(len(hits), 1)
        self.assertEqual(hits[0]["id"], "d")
        self.assertEqual(hits[0]["candidate"], "X")
        self.assertEqual(hits[0]["rank"], 2)

    def test_top1_misses(self):
        misses = {miss["id"] for miss in self.report["top1_misses"]}
        self.assertEqual(misses, {"b", "c", "e", "hello"})

    def test_latency_stats(self):
        latency = self.report["latency"]
        self.assertTrue(self.report["results"]["latency_available"])
        self.assertEqual(latency["final_key_ms"]["n"], 7)
        self.assertAlmostEqual(latency["final_key_ms"]["p50"], 4.0)
        self.assertAlmostEqual(latency["final_key_ms"]["p95"], 7.0)
        self.assertAlmostEqual(latency["final_key_ms"]["mean"], 4.0)
        self.assertAlmostEqual(latency["final_key_ms"]["max"], 7.0)
        self.assertAlmostEqual(latency["candidate_list_ms"]["p50"], 0.5)
        self.assertAlmostEqual(latency["final_response_ms"]["p50"], 4.5)
        self.assertAlmostEqual(latency["final_response_ms"]["p95"], 7.5)
        self.assertAlmostEqual(latency["typing_total_ms"]["p50"], 5.0)
        self.assertAlmostEqual(latency["typing_total_ms"]["p95"], 8.0)

    def test_missing_results_are_reported(self):
        results = dict(self.results)
        del results["f"]
        report = bench.evaluate(self.corpus, results)
        self.assertEqual(report["results"]["matched"], 6)
        self.assertEqual(report["results"]["total"], 7)
        self.assertEqual(report["results"]["missing_inputs"], ["f"])
        case_f = next(case for case in report["cases"] if case["id"] == "f")
        self.assertEqual(case_f["top1"], None)
        self.assertEqual(case_f["candidates_top5"], [])
        self.assertIsNone(case_f["latency"])

    def test_passthrough_empty_candidates_is_accepted(self):
        corpus = make_corpus(
            [
                make_case(
                    "hello",
                    "hello",
                    "negative",
                    ["hello"],
                    must_not_miscorrect=True,
                    expect_passthrough=True,
                )
            ]
        )
        results = bench.parse_results_text(
            results_text([{"input": "hello", "candidates": []}])
        )
        report = bench.evaluate(corpus, results)
        self.assertEqual(report["overall"]["top1_hits"], 1)
        self.assertEqual(report["guardrails"]["violation_count"], 0)

    def test_forbidden_outside_top5_does_not_violate(self):
        corpus = make_corpus(
            [
                make_case(
                    "d",
                    "d",
                    "negative",
                    ["D"],
                    must_not_miscorrect=True,
                    forbidden=["X"],
                )
            ]
        )
        results = bench.parse_results_text(
            results_text(
                [{"input": "d", "candidates": ["D", "A", "B", "C", "E", "X"]}]
            )
        )
        report = bench.evaluate(corpus, results)
        self.assertEqual(report["guardrails"]["violation_count"], 0)
        self.assertEqual(report["forbidden_hits"], [])

    def test_expected_list_accepts_any_member_and_reports_rank(self):
        corpus = make_corpus([make_case("m", "m", "exact", ["A", "B"])])
        results = bench.parse_results_text(
            results_text([{"input": "m", "candidates": ["X", "B", "A"]}])
        )
        report = bench.evaluate(corpus, results)
        detail = report["cases"][0]
        self.assertEqual(detail["rank"], 2)
        self.assertEqual(report["overall"]["top5_hits"], 1)
        self.assertAlmostEqual(report["overall"]["mrr"], 0.5)

    def test_latency_unavailable_is_not_fabricated(self):
        corpus = make_corpus([make_case("a", "a", "exact", ["A"])])
        results = bench.parse_results_text(
            results_text([{"input": "a", "candidates": ["A"]}])
        )
        report = bench.evaluate(corpus, results)
        self.assertFalse(report["results"]["latency_available"])
        for value in report["latency"].values():
            self.assertIsNone(value)

    def test_elapsed_ms_is_used_when_final_response_absent(self):
        corpus = make_corpus([make_case("a", "a", "exact", ["A"])])
        results = bench.parse_results_text(
            results_text([{"input": "a", "candidates": ["A"], "elapsed_ms": 2.5}])
        )
        report = bench.evaluate(corpus, results)
        self.assertAlmostEqual(report["latency"]["final_response_ms"]["p50"], 2.5)


class ReportFormatTests(unittest.TestCase):
    def test_human_report_contains_required_sections(self):
        corpus, results = mini_report_fixture()
        report = bench.evaluate(corpus, results)
        text = bench.format_report(report)
        for fragment in [
            "Top-1",
            "Top-5",
            "MRR",
            "Category breakdown",
            "Guardrail (must_not_miscorrect) report",
            "FAIL d",
            "FAIL hello",
            "Latency",
            "Top-1 misses",
        ]:
            self.assertIn(fragment, text)

    def test_report_is_json_serializable(self):
        corpus, results = mini_report_fixture()
        report = bench.evaluate(corpus, results)
        encoded = json.dumps(report, ensure_ascii=False)
        self.assertIn("top1_rate", encoded)


class CliTests(unittest.TestCase):
    def run_cli(self, argv: list[str]) -> tuple[int, str, str]:
        out = io.StringIO()
        err = io.StringIO()
        with redirect_stdout(out), redirect_stderr(err):
            code = bench.main(argv)
        return code, out.getvalue(), err.getvalue()

    def test_validate_ok(self):
        code, out, err = self.run_cli(["validate", "--corpus", str(CORPUS_PATH)])
        self.assertEqual(code, 0, err)
        self.assertIn("OK:", out)
        self.assertIn("repeat_delete", out)

    def test_validate_error(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "bad.json"
            data = bench.load_corpus(CORPUS_PATH)
            data["schema_version"] = 99
            path.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
            code, out, err = self.run_cli(["validate", "--corpus", str(path)])
        self.assertEqual(code, 1)
        self.assertIn("schema_version", err)

    def test_report_json_and_json_out(self):
        corpus, results = mini_report_fixture()
        with tempfile.TemporaryDirectory() as tmp:
            corpus_path = Path(tmp) / "corpus.json"
            results_path = Path(tmp) / "results.jsonl"
            json_out = Path(tmp) / "report.json"
            corpus_path.write_text(
                json.dumps(corpus, ensure_ascii=False), encoding="utf-8"
            )
            results_path.write_text(
                results_text(
                    [
                        {"input": key, "candidates": value["candidates"]}
                        for key, value in results.items()
                    ]
                ),
                encoding="utf-8",
            )
            code, out, err = self.run_cli(
                [
                    "report",
                    "--corpus",
                    str(corpus_path),
                    "--results",
                    str(results_path),
                    "--json",
                    "--json-out",
                    str(json_out),
                ]
            )
            self.assertEqual(code, 0, err)
            parsed = json.loads(out)
            self.assertEqual(parsed["overall"]["top1_hits"], 3)
            self.assertTrue(json_out.is_file())
            self.assertEqual(
                json.loads(json_out.read_text(encoding="utf-8"))["overall"],
                parsed["overall"],
            )
            self.assertEqual(len(parsed["corpus"]["sha256"]), 64)

    def test_report_malformed_results(self):
        corpus, _ = mini_report_fixture()
        with tempfile.TemporaryDirectory() as tmp:
            corpus_path = Path(tmp) / "corpus.json"
            results_path = Path(tmp) / "results.jsonl"
            corpus_path.write_text(
                json.dumps(corpus, ensure_ascii=False), encoding="utf-8"
            )
            results_path.write_text("not json\n", encoding="utf-8")
            code, out, err = self.run_cli(
                ["report", "--corpus", str(corpus_path), "--results", str(results_path)]
            )
        self.assertEqual(code, 1)
        self.assertIn("error:", err)

    def test_run_with_fake_harness(self):
        cases = [
            make_case("a", "a", "exact", ["a"]),
            make_case("b", "b", "exact", ["b"]),
        ]
        corpus = make_corpus(cases)
        fake = """#!/usr/bin/env python3
import json
import sys

print("meta: fake harness", file=sys.stderr)
for line in sys.stdin.read().splitlines():
    print(json.dumps({
        "input": line,
        "candidates": [line],
        "last_key_ms": 1.0,
        "candidates_ms": 0.25,
        "total_ms": 1.25,
    }))
"""
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            corpus_path = tmp_path / "corpus.json"
            harness = tmp_path / "fake_harness.py"
            results_out = tmp_path / "harness.jsonl"
            corpus_path.write_text(
                json.dumps(corpus, ensure_ascii=False), encoding="utf-8"
            )
            harness.write_text(fake, encoding="utf-8")
            harness.chmod(0o755)
            code, out, err = self.run_cli(
                [
                    "run",
                    "--corpus",
                    str(corpus_path),
                    "--harness",
                    str(harness),
                    "--dict",
                    "unused-sc.dict",
                    "--lm",
                    "unused.lm",
                    "--results-out",
                    str(results_out),
                ]
            )
            self.assertEqual(code, 0, err)
            self.assertIn("Top-1=100.0%", out)
            self.assertIn("Latency", out)
            self.assertTrue(results_out.is_file())
            parsed = bench.parse_results_text(
                results_out.read_text(encoding="utf-8")
            )
            self.assertEqual(set(parsed), {"a", "b"})
            self.assertIn("meta", err)

    def test_run_fails_when_harness_misses_inputs(self):
        cases = [
            make_case("a", "a", "exact", ["a"]),
            make_case("b", "b", "exact", ["b"]),
        ]
        corpus = make_corpus(cases)
        fake = """#!/usr/bin/env python3
import json
import sys

for line in sys.stdin.read().splitlines()[:1]:
    print(json.dumps({"input": line, "candidates": [line]}))
"""
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            corpus_path = tmp_path / "corpus.json"
            harness = tmp_path / "fake_harness.py"
            corpus_path.write_text(
                json.dumps(corpus, ensure_ascii=False), encoding="utf-8"
            )
            harness.write_text(fake, encoding="utf-8")
            harness.chmod(0o755)
            code, out, err = self.run_cli(
                [
                    "run",
                    "--corpus",
                    str(corpus_path),
                    "--harness",
                    str(harness),
                    "--dict",
                    "unused",
                    "--lm",
                    "unused",
                ]
            )
        self.assertEqual(code, 1)
        self.assertIn("missing", err.lower())

    def test_run_rejects_non_executable_harness(self):
        corpus = make_corpus([make_case("a", "a", "exact", ["a"])])
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            corpus_path = tmp_path / "corpus.json"
            harness = tmp_path / "not_executable"
            corpus_path.write_text(
                json.dumps(corpus, ensure_ascii=False), encoding="utf-8"
            )
            harness.write_text("#!/bin/sh\n", encoding="utf-8")
            code, out, err = self.run_cli(
                [
                    "run",
                    "--corpus",
                    str(corpus_path),
                    "--harness",
                    str(harness),
                    "--dict",
                    "unused",
                    "--lm",
                    "unused",
                ]
            )
        self.assertEqual(code, 1)
        self.assertIn("executable", err.lower())

    def test_harness_build_command_contract(self):
        cmd = bench.harness_build_command(
            "g++",
            Path("/tmp/build/pinyin_harness.cpp"),
            Path("/tmp/build/pinyin_harness"),
            Path("/opt/libime"),
            Path("/opt/fcitx"),
        )
        self.assertEqual(cmd[0], "g++")
        self.assertIn("-I/opt/libime/include/LibIME", cmd)
        self.assertIn("-I/opt/fcitx/include/Fcitx5/Utils", cmd)
        self.assertIn("-L/opt/libime/lib", cmd)
        self.assertIn("-lIMEPinyin", cmd)
        self.assertIn("-lIMECore", cmd)
        self.assertIn("-lFcitx5Utils", cmd)
        self.assertIn("-Wl,-rpath,/opt/libime/lib", cmd)
        self.assertEqual(cmd[-2:], ["-o", "/tmp/build/pinyin_harness"])

    def test_baseline_harness_hash_matches_current_embedded_source(self):
        baseline = json.loads(
            (bench.ROOT / "docs/research/2026-12-24-pinyin-baseline.json").read_text(
                encoding="utf-8"
            )
        )
        import hashlib

        expected = hashlib.sha256(bench.HARNESS_SOURCE.encode("utf-8")).hexdigest()
        self.assertEqual(baseline["harness"]["embedded_source_sha256"], expected)
        self.assertEqual(baseline["harness"]["built_source_sha256"], expected)

    def test_fuzzy_preset_maps_to_harness_flag_list(self):
        parser = bench.build_parser()
        base = ["run", "--harness", "h", "--dict", "d", "--lm", "l"]
        args = parser.parse_args([*base, "--fuzzy-preset", "chuanyu"])
        cmd = bench.harness_arguments(args)
        self.assertIn("--fuzzy-preset-flags", cmd)
        flags = cmd[cmd.index("--fuzzy-preset-flags") + 1]
        self.assertEqual(
            set(flags.split(",")),
            {"Z_ZH", "C_CH", "S_SH", "L_N", "F_H", "EN_ENG", "IN_ING"},
        )

        with self.assertRaises(bench.BenchmarkError):
            bench.harness_arguments(parser.parse_args([*base, "--fuzzy-preset", "missing"]))

    def test_harness_arguments_include_typo_switch(self):
        parser = bench.build_parser()
        base = ["run", "--harness", "h", "--dict", "d", "--lm", "l"]
        args = parser.parse_args(base)
        cmd = bench.harness_arguments(args)
        self.assertIn("--typo", cmd)
        self.assertEqual(cmd[cmd.index("--typo") + 1], "default")

        args_off = parser.parse_args([*base, "--typo", "off"])
        cmd_off = bench.harness_arguments(args_off)
        self.assertIn("--typo", cmd_off)
        self.assertEqual(cmd_off[cmd_off.index("--typo") + 1], "off")

        with self.assertRaises(SystemExit):
            parser.parse_args([*base, "--typo", "bogus"])

    def test_harness_arguments_include_typo_two_edit_switch(self):
        parser = bench.build_parser()
        base = ["run", "--harness", "h", "--dict", "d", "--lm", "l"]
        default_cmd = bench.harness_arguments(parser.parse_args(base))
        self.assertNotIn("--typo-two-edit", default_cmd)

        cmd = bench.harness_arguments(parser.parse_args([*base, "--typo-two-edit"]))
        self.assertIn("--typo-two-edit", cmd)

        scenario_args = parser.parse_args(
            [
                "scenario",
                "--harness",
                "h",
                "--dict",
                "d",
                "--lm",
                "l",
                "--scenario-file",
                "s.tsv",
                "--typo-two-edit",
            ]
        )
        self.assertIn("--typo-two-edit", bench.harness_arguments(scenario_args))

        self.assertIn("--typo-two-edit", bench.HARNESS_SOURCE)
        self.assertIn("PinyinFuzzyFlag::TypoCorrectionTwoEdit", bench.HARNESS_SOURCE)
        self.assertIn(
            "ime.fuzzyFlags().test(PinyinFuzzyFlag::TypoCorrectionTwoEdit)",
            bench.HARNESS_SOURCE,
        )


class MemoryScenarioTests(unittest.TestCase):
    def parse_run_args(self, *extra):
        parser = bench.build_parser()
        argv = [
            "run",
            "--harness",
            "harness",
            "--dict",
            "sc.dict",
            "--lm",
            "zh_CN.lm",
            *extra,
        ]
        return parser.parse_args(argv)

    def test_memory_flags_default_off_and_opt_in(self):
        default_args = self.parse_run_args()
        self.assertEqual(
            bench.harness_arguments(default_args),
            [
                "--dict",
                "sc.dict",
                "--lm",
                "zh_CN.lm",
                "--fuzzy",
                "default",
                "--correction",
                "qwerty",
                "--typo",
                "default",
                "--nbest",
                "2",
                "--word-limit",
                "15",
                "--long-word-limit",
                "4",
                "--max-candidates",
                "15",
            ],
        )
        enabled = self.parse_run_args(
            "--selection-memory", "--typo-alias-memory"
        )
        harness_args = bench.harness_arguments(enabled)
        self.assertIn("--selection-memory", harness_args)
        self.assertIn("--typo-alias-memory", harness_args)

    def test_parse_scenario_allows_repeated_inputs_and_validates_fields(self):
        records = bench.parse_scenario_text(
            '{"input":"kaifa","candidates":["开发","楷法"],"selected":"楷法",'
            '"selection_found":true,"learned":true,"scores":[-12.1,-6.1]}\n'
            '{"input":"kaifa","candidates":["开发","楷法"],"selected":"开法",'
            '"selection_found":true,"learned":true}\n'
            '{"input":"kaifa","candidates":["开发","开法"]}\n'
        )
        self.assertEqual(len(records), 3)
        self.assertTrue(records[0]["learned"])
        self.assertEqual(records[0]["scores"], [-12.1, -6.1])
        self.assertEqual(records[1]["selected"], "开法")
        self.assertNotIn("selected", records[2])

    def test_parse_scenario_rejects_malformed_records(self):
        for text in [
            "",
            "not json\n",
            '{"candidates":["a"]}\n',
            '{"input":"a","candidates":"a"}\n',
            '{"input":"a","candidates":["a"],"learned":"yes"}\n',
            '{"input":"a","candidates":["a"],"selected":1}\n',
            '{"input":"a","candidates":["a"],"scores":["bad"]}\n',
        ]:
            with self.subTest(text=text):
                with self.assertRaises(bench.BenchmarkError):
                    bench.parse_scenario_text(text)

    def test_scenario_cli_runs_harness_with_repeated_lines(self):
        fake = """#!/usr/bin/env python3
import json
import sys

for line in sys.stdin.read().splitlines():
    if "\\t" in line:
        input_text, select_text = line.split("\\t", 1)
        print(json.dumps({
            "input": input_text,
            "candidates": [select_text, "other"],
            "selected": select_text,
            "selection_found": True,
            "learned": True,
        }))
    else:
        print(json.dumps({"input": line, "candidates": ["other", "x"]}))
"""
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            harness = tmp_path / "fake_harness.py"
            scenario_file = tmp_path / "scenario.tsv"
            json_out = tmp_path / "scenario.json"
            harness.write_text(fake, encoding="utf-8")
            harness.chmod(0o755)
            scenario_file.write_text(
                "# repeated selection lines are allowed\n"
                "kaifa\t开法\n"
                "kaifa\t开法\n"
                "kaifa\n",
                encoding="utf-8",
            )
            out = io.StringIO()
            err = io.StringIO()
            with redirect_stdout(out), redirect_stderr(err):
                code = bench.main(
                    [
                        "scenario",
                        "--harness",
                        str(harness),
                        "--dict",
                        "unused.dict",
                        "--lm",
                        "unused.lm",
                        "--scenario-file",
                        str(scenario_file),
                        "--selection-memory",
                        "--typo-alias-memory",
                        "--json-out",
                        str(json_out),
                    ]
                )
            self.assertEqual(code, 0, err.getvalue())
            records = json.loads(out.getvalue())
            self.assertEqual(len(records), 3)
            self.assertTrue(records[0]["learned"])
            self.assertTrue(records[1]["learned"])
            self.assertEqual(records[2]["candidates"], ["other", "x"])
            self.assertEqual(json.loads(json_out.read_text(encoding="utf-8")), records)

    def test_scenario_cli_fails_when_selection_or_learn_fails(self):
        fake = """#!/usr/bin/env python3
import json
import sys

for line in sys.stdin.read().splitlines():
    input_text, select_text = line.split("\\t", 1)
    print(json.dumps({
        "input": input_text,
        "candidates": ["other"],
        "selected": select_text,
        "selection_found": False,
        "learned": False,
    }))
"""
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            harness = tmp_path / "fake_harness.py"
            scenario_file = tmp_path / "scenario.tsv"
            harness.write_text(fake, encoding="utf-8")
            harness.chmod(0o755)
            scenario_file.write_text("kaifa\t开法\n", encoding="utf-8")
            out = io.StringIO()
            err = io.StringIO()
            with redirect_stdout(out), redirect_stderr(err):
                code = bench.main(
                    [
                        "scenario",
                        "--harness",
                        str(harness),
                        "--dict",
                        "unused.dict",
                        "--lm",
                        "unused.lm",
                        "--scenario-file",
                        str(scenario_file),
                    ]
                )
        self.assertEqual(code, 1)
        self.assertIn("scenario selection/learn failed", err.getvalue())


class ContextHarnessTests(unittest.TestCase):
    def parse_run_args(self, *extra):
        parser = bench.build_parser()
        argv = [
            "run",
            "--harness",
            "harness",
            "--dict",
            "sc.dict",
            "--lm",
            "zh_CN.lm",
            *extra,
        ]
        return parser.parse_args(argv)

    def legacy_namespace(self):
        return argparse.Namespace(
            dict="sc.dict",
            lm="zh_CN.lm",
            extra=[],
            fuzzy="default",
            correction="qwerty",
            typo="default",
            nbest=2,
            word_limit=15,
            long_word_limit=4,
            max_candidates=15,
            selection_memory=False,
            typo_alias_memory=False,
            fuzzy_preset=None,
            harness_arg=[],
        )

    def test_context_flags_default_off_and_opt_in(self):
        default_args = self.parse_run_args()
        default_cmd = bench.harness_arguments(default_args)
        for flag in (
            "--history-weight",
            "--context",
            "--learn",
            "--carry-context",
            "--user-dict",
        ):
            self.assertNotIn(flag, default_cmd)

        args = self.parse_run_args(
            "--history-weight",
            "0.3",
            "--context",
            "谁",
            "--context",
            "风光",
            "--learn",
            "--carry-context",
            "--user-dict",
            "/tmp/user.dict",
        )
        cmd = bench.harness_arguments(args)
        self.assertEqual(cmd[cmd.index("--history-weight") + 1], "0.3")
        contexts = [
            cmd[index + 1]
            for index, item in enumerate(cmd)
            if item == "--context"
        ]
        self.assertEqual(contexts, ["谁", "风光"])
        self.assertIn("--learn", cmd)
        self.assertIn("--carry-context", cmd)
        self.assertEqual(cmd[cmd.index("--user-dict") + 1], "/tmp/user.dict")

    def test_explicit_default_history_weight_is_emitted(self):
        args = self.parse_run_args("--history-weight", "0.2")
        cmd = bench.harness_arguments(args)
        self.assertEqual(cmd[cmd.index("--history-weight") + 1], "0.2")

    def test_history_weight_rejects_out_of_range(self):
        for value in ("0", "-0.1", "1.1", "nan", "inf", "abc"):
            with self.subTest(value=value):
                with self.assertRaises(SystemExit):
                    self.parse_run_args("--history-weight", value)
        with self.assertRaises(bench.BenchmarkError):
            bench.harness_arguments(
                argparse.Namespace(**{**vars(self.legacy_namespace()),
                                      "history_weight": 0.0})
            )

    def test_harness_arguments_accepts_legacy_namespace(self):
        cmd = bench.harness_arguments(self.legacy_namespace())
        self.assertEqual(cmd[0:2], ["--dict", "sc.dict"])
        for flag in (
            "--history-weight",
            "--context",
            "--learn",
            "--carry-context",
            "--user-dict",
        ):
            self.assertNotIn(flag, cmd)

    def test_scenario_parser_accepts_context_flags(self):
        parser = bench.build_parser()
        args = parser.parse_args(
            [
                "scenario",
                "--harness",
                "h",
                "--dict",
                "d",
                "--lm",
                "l",
                "--scenario-file",
                "scenario.tsv",
                "--history-weight",
                "0.4",
                "--context",
                "谁",
                "--learn",
                "--carry-context",
                "--user-dict",
                "user.dict",
            ]
        )
        cmd = bench.harness_arguments(args)
        self.assertEqual(cmd[cmd.index("--history-weight") + 1], "0.4")
        self.assertEqual(cmd[cmd.index("--context") + 1], "谁")
        self.assertIn("--learn", cmd)
        self.assertIn("--carry-context", cmd)
        self.assertEqual(cmd[cmd.index("--user-dict") + 1], "user.dict")

    def test_parse_scenario_preserves_timing_fields(self):
        records = bench.parse_scenario_text(
            '{"input":"kaifa","candidates":["开发","开法"],"selected":"开法",'
            '"selection_found":true,"learned":true,"scores":[-12.0,-6.0],'
            '"last_key_ms":1.2,"candidates_ms":0.3,"final_response_ms":1.5,'
            '"total_ms":4.0}\n'
        )
        record = records[0]
        self.assertEqual(record["last_key_ms"], 1.2)
        self.assertEqual(record["candidates_ms"], 0.3)
        self.assertEqual(record["final_response_ms"], 1.5)
        self.assertEqual(record["total_ms"], 4.0)
        for bad in (
            '{"input":"a","candidates":["x"],"last_key_ms":-1}\n',
            '{"input":"a","candidates":["x"],"final_response_ms":"fast"}\n',
        ):
            with self.subTest(bad=bad):
                with self.assertRaises(bench.BenchmarkError):
                    bench.parse_scenario_text(bad)


class BaselineFileTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.baseline = json.loads(BASELINE_PATH.read_text(encoding="utf-8"))
        cls.corpus = bench.load_corpus(CORPUS_PATH)
        cls.cases = cls.corpus["cases"]

    def test_baseline_file_records_current_corpus(self):
        self.assertEqual(self.baseline["schema_version"], 1)
        self.assertEqual(self.baseline["name"], "qingjian-pinyin-baseline")
        corpus_meta = self.baseline["corpus"]
        self.assertEqual(
            (ROOT / corpus_meta["path"]).resolve(), CORPUS_PATH.resolve()
        )
        self.assertEqual(corpus_meta["sha256"], bench.corpus_sha256(CORPUS_PATH))
        self.assertEqual(corpus_meta["case_count"], len(self.cases))
        self.assertEqual(len(self.cases), 66)
        counts = {}
        for case in self.cases:
            counts[case["category"]] = counts.get(case["category"], 0) + 1
        self.assertEqual(corpus_meta["category_counts"], counts)
        self.assertEqual(set(corpus_meta["category_counts"]), REQUIRED_CATEGORIES)
        self.assertEqual(
            set(self.baseline["metrics"]["categories"]), set(counts)
        )
        for category, aggregate in self.baseline["metrics"]["categories"].items():
            self.assertEqual(aggregate["cases"], counts[category], category)

    def test_baseline_git_and_harness_metadata(self):
        git = self.baseline["git"]
        for key in ("head", "origin_master", "upstream_sync"):
            self.assertRegex(git[key], r"^[0-9a-f]{40}$", key)
        submodules = git["submodules"]
        self.assertTrue(
            submodules["libime"]["worktree_commit"].startswith("2303028")
        )
        self.assertTrue(
            submodules["fcitx5-chinese-addons"]["worktree_commit"].startswith(
                "082fbd4"
            )
        )
        self.assertEqual(
            submodules["libime"]["worktree_commit"],
            submodules["libime"]["gitlink_commit"],
        )
        for name in ("libime", "fcitx5-chinese-addons", "fcitx5"):
            self.assertRegex(
                submodules[name]["worktree_commit"], r"^[0-9a-f]{40}$", name
            )

        harness = self.baseline["harness"]
        self.assertEqual(harness["status"], "rebuilt")
        self.assertEqual(harness["build_exit_code"], 0)
        self.assertEqual(
            harness["embedded_source_sha256"],
            harness["built_source_sha256"],
        )
        self.assertRegex(harness["binary_sha256"], r"^[0-9a-f]{64}$")
        self.assertTrue(harness["binary"])
        flags = harness["flags"]
        self.assertEqual(flags["fuzzy"], "default")
        self.assertFalse(flags["partial_final"])
        self.assertNotIn("PartialFinal", flags["fuzzy_flags"])
        self.assertEqual(
            flags["fuzzy_flags"],
            ["VE_UE", "CommonTypo", "AdvancedTypo", "Letter", "Inner", "InnerShort"],
        )
        self.assertTrue(flags["typo_correction"])
        self.assertFalse(flags["typo_two_edit"])
        self.assertTrue(harness["two_edit_flags_cli"])
        self.assertEqual(flags["correction"], "qwerty")
        self.assertEqual(flags["history_weight"], 0.2)
        self.assertTrue(harness["context_cli"])
        self.assertTrue(harness["learn_cli"])
        self.assertTrue(harness["carry_context_cli"])
        self.assertTrue(harness["user_dict_cli"])

    def test_baseline_metrics_and_guardrails(self):
        metrics = self.baseline["metrics"]
        overall = metrics["overall"]
        self.assertEqual(overall["cases"], 66)
        self.assertEqual(overall["top1_hits"], 55)
        self.assertEqual(overall["top5_hits"], 58)
        self.assertAlmostEqual(overall["mrr"], 0.8535, places=4)
        self.assertAlmostEqual(overall["top1_rate"], 55 / 66, places=6)
        self.assertEqual(metrics["guardrails"]["total"], 7)
        self.assertEqual(metrics["guardrails"]["violation_count"], 0)
        self.assertEqual(metrics["guardrails"]["violations"], [])
        self.assertEqual(metrics["guardrail_metrics"]["cases"], 7)
        self.assertEqual(metrics["guardrail_metrics"]["top1_hits"], 7)
        self.assertEqual(metrics["guardrail_metrics"]["top5_hits"], 7)
        for category, aggregate in metrics["categories"].items():
            self.assertLessEqual(aggregate["top1_hits"], aggregate["top5_hits"], category)
            self.assertLessEqual(aggregate["top5_hits"], aggregate["cases"], category)

        misses = metrics["top1_misses"]
        self.assertEqual(len(misses), 66 - 55)
        by_input = {case["input"]: case for case in self.cases}
        for miss in misses:
            self.assertIn(miss["input"], by_input)
            self.assertEqual(miss["expected"], by_input[miss["input"]]["expected"])
            self.assertNotEqual(miss["top1"], miss["expected"][0], miss["input"])

    def test_baseline_records_two_consistent_runs_and_latency(self):
        run_meta = self.baseline["run"]
        runs = run_meta["runs"]
        self.assertEqual([item["run"] for item in runs], [1, 2])
        self.assertTrue(run_meta["metrics_identical_across_runs"])
        self.assertTrue(run_meta["candidate_order_notes"])
        for item in runs:
            self.assertEqual(item["exit_code"], 0)
            self.assertRegex(item["results_sha256"], r"^[0-9a-f]{64}$")
            self.assertRegex(item["report_sha256"], r"^[0-9a-f]{64}$")
            for field in (
                "final_key_ms",
                "candidate_list_ms",
                "final_response_ms",
                "typing_total_ms",
            ):
                latency = item["latency"][field]
                self.assertEqual(latency["n"], 66, field)
                self.assertGreater(latency["p50"], 0, field)
                self.assertGreaterEqual(latency["p95"], latency["p50"], field)

    def test_baseline_documents_known_limitations(self):
        by_id = {
            item["id"]: item
            for item in self.baseline["known_limitations"]
            if "id" in item
        }
        self.assertEqual(by_id["omission-beijin"]["status"], "known-limitation")
        self.assertEqual(by_id["omission-beijin"]["input"], "beijin")
        self.assertEqual(by_id["negative-hello"]["status"], "informational")
        self.assertEqual(by_id["negative-hello"]["input"], "hello")
        corpus_ids = {case["id"] for case in self.cases}
        for case_id in (
            "omission-beijin",
            "negative-hello",
            "longtail-pianxian",
            "longtail-ganzhemequ",
        ):
            self.assertIn(case_id, corpus_ids)
            self.assertIn(case_id, by_id)

    def test_baseline_records_history_weight_sweep(self):
        sweep = self.baseline["history_weight_sweep"]
        self.assertEqual(sweep["weights"], [0.2, 0.3, 0.4])
        self.assertEqual(len(sweep["runs"]), 3)
        for item in sweep["runs"]:
            self.assertEqual(item["exit_code"], 0)
            overall = item["metrics"]["overall"]
            self.assertEqual(overall["top1_hits"], 55)
            self.assertEqual(overall["top5_hits"], 58)
            self.assertAlmostEqual(overall["mrr"], 0.8535, places=4)
            self.assertEqual(
                item["metrics"]["guardrails"]["violation_count"], 0
            )
            self.assertRegex(item["results_sha256"], r"^[0-9a-f]{64}$")
        self.assertTrue(sweep["candidate_order_notes"])

    def test_docs_record_current_corpus_and_baseline(self):
        text = DOC_PATH.read_text(encoding="utf-8")
        self.assertIn("66 条 / 9 类", text)
        self.assertNotIn("66 条 / 8 类", text)
        for fragment in (
            "Top-1 55/66",
            "Top-5 58/66",
            "MRR 0.8535",
            "护栏 7/7",
            "must_not_miscorrect=false",
            "beijin",
            "hello",
            "docs/research/2026-12-24-pinyin-baseline.json",
        ):
            self.assertIn(fragment, text, fragment)


class EmbeddedHarnessSourceTests(unittest.TestCase):
    def test_source_contains_android_defaults_and_json_contract(self):
        source = bench.HARNESS_SOURCE
        for fragment in [
            "PinyinCorrectionProfile",
            "BuiltinPinyinCorrectionProfile::Qwerty",
            "PinyinFuzzyFlag::VE_UE",
            "PinyinFuzzyFlag::CommonTypo",
            "PinyinFuzzyFlag::AdvancedTypo",
            "PinyinFuzzyFlag::Letter",
            "PinyinFuzzyFlag::Inner",
            "PinyinFuzzyFlag::InnerShort",
            "PinyinFuzzyFlag::Correction",
            "PinyinFuzzyFlag::TypoCorrection",
            'if (opt.typo == "default")',
            "--typo",
            "setScoreFilter(1.0F)",
            "setMaxSentenceLength(35)",
            "setNBest",
            "setWordCandidateLimit",
            "setPartialLongWordLimit",
            "addEmptyDict",
            "setTrie",
            "candidatesToCursor",
            "last_key_ms",
            "candidates_ms",
            "final_response_ms",
            "total_ms",
            "--dict",
            "--extra",
            "--lm",
            "--selection-memory",
            "--typo-alias-memory",
            "selectionMemory().setEnabled",
            "typoAliasMemory().setEnabled",
            "selectText",
            "selection_found",
            "context.selectCandidatesToCursor",
            "context.learnMemory()",
            "context.learn()",
            "setContextWords",
            "setContextWordsWithPinyin",
            "appendContextWordsWithPinyin",
            "selectedWordsWithPinyin",
            "setHistoryWeight",
            "PinyinDictionary::UserDict",
            "--history-weight",
            "--context",
            "--learn",
            "--carry-context",
            "--user-dict",
            "0 < w <= 1",
            "history_weight=",
            "learned",
        ]:
            self.assertIn(fragment, source, fragment)

    def test_default_fuzzy_flags_exclude_partial_final(self):
        source = bench.HARNESS_SOURCE
        start = source.index('if (opt.fuzzy == "default") {')
        end = source.index(
            "// Fcitx5 Pinyin's separate typoCorrection option", start
        )
        default_block = source[start:end]
        for flag in (
            "VE_UE",
            "CommonTypo",
            "AdvancedTypo",
            "Letter",
            "Inner",
            "InnerShort",
        ):
            self.assertIn(f"flags |= PinyinFuzzyFlag::{flag};", default_block, flag)
        self.assertNotIn("PartialFinal", default_block)
        self.assertNotIn("flags |= PinyinFuzzyFlag::PartialFinal", source)

    def test_fuzzy_cli_choices_preserved(self):
        parser = bench.build_parser()
        base = ["run", "--harness", "h", "--dict", "d", "--lm", "l"]
        args = parser.parse_args(base)
        cmd = bench.harness_arguments(args)
        self.assertEqual(args.fuzzy, "default")
        self.assertEqual(cmd[cmd.index("--fuzzy") + 1], "default")

        args_none = parser.parse_args([*base, "--fuzzy", "none"])
        cmd_none = bench.harness_arguments(args_none)
        self.assertEqual(args_none.fuzzy, "none")
        self.assertEqual(cmd_none[cmd_none.index("--fuzzy") + 1], "none")

        with self.assertRaises(SystemExit):
            parser.parse_args([*base, "--fuzzy", "bogus"])

    def test_run_help_documents_partial_final_default_off(self):
        parser = bench.build_parser()
        out = io.StringIO()
        with redirect_stdout(out):
            with self.assertRaises(SystemExit) as ctx:
                parser.parse_args(["run", "--help"])
        self.assertEqual(ctx.exception.code, 0)
        help_text = out.getvalue()
        self.assertIn("PartialFinal", help_text)
        self.assertIn("off", help_text.lower())

    def test_default_corpus_path(self):
        self.assertEqual(bench.DEFAULT_CORPUS.resolve(), CORPUS_PATH.resolve())


if __name__ == "__main__":
    unittest.main()
