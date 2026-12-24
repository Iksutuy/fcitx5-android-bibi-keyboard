#!/usr/bin/env python3
"""Tests for the M3.1 context/history scenario matrix checker (stdlib only)."""

from __future__ import annotations

import io
import json
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPTS = ROOT / "scripts"
if str(SCRIPTS) not in sys.path:
    sys.path.insert(0, str(SCRIPTS))

import check_pinyin_context_scenario as check  # noqa: E402

SCENARIO_PATH = ROOT / "docs/research/2026-12-24-pinyin-context-scenarios.json"


def valid_cases() -> list[dict]:
    return [
        {
            "id": "hint-shenxian-lingyu",
            "category": "previous_word_hint",
            "description": "身陷 -> 囹圄",
            "lines": ["shenxian\t身陷", "lingyu"],
            "context": ["身陷"],
            "target": "囹圄",
            "expected": ["囹圄"],
            "guardrail": False,
        },
        {
            "id": "harmful-suiyue-yini",
            "category": "harmful_context",
            "description": "岁月 context must not break 旖旎",
            "lines": ["suiyue\t岁月", "yini"],
            "context": ["岁月"],
            "target": "旖旎",
            "expected": ["旖旎"],
            "guardrail": True,
        },
        {
            "id": "repeat-juyu",
            "category": "repeat_selection",
            "description": "repeat 龃龉",
            "lines": ["juyu\t龃龉", "juyu\t龃龉", "juyu"],
            "context": [],
            "target": "龃龉",
            "expected": ["龃龉"],
            "guardrail": False,
        },
    ]


def valid_scenario() -> dict:
    return {
        "schema_version": 1,
        "name": "test-context-scenarios",
        "created": "2026-12-24",
        "split": "probe",
        "description": "small probe set, not held-out",
        "input_domain": "input or input<TAB>selectText; input lowercase ASCII pinyin",
        "categories": {
            "previous_word_hint": "previous word hint",
            "harmful_context": "harmful context guardrail",
            "repeat_selection": "repeated selection long tail",
        },
        "thresholds": {
            "baseline_mode": "baseline",
            "baseline_history_weight": 0.2,
            "history_weights": [0.2, 0.3, 0.4],
            "higher_weights": [0.3, 0.4],
            "min_top1_gain": 2,
            "min_mrr_gain": 0.02,
            "max_guardrail_violations": 0,
        },
        "cases": valid_cases(),
    }


def combo(mode: str, weight: float, top1: int, mrr: float, guardrails: int = 0) -> dict:
    return {
        "mode": mode,
        "history_weight": weight,
        "metrics": {
            "cases": 10,
            "top1_hits": top1,
            "mrr": mrr,
            "guardrail_violations": guardrails,
        },
    }


class ScenarioSchemaTests(unittest.TestCase):
    def test_real_scenario_file_validates(self):
        data = check.load_scenarios(SCENARIO_PATH)
        self.assertEqual(check.validate_scenarios(data), [])
        self.assertGreaterEqual(len(data["cases"]), 9)
        declared = set(data["categories"])
        used = {case["category"] for case in data["cases"]}
        self.assertEqual(used, declared)
        for case in data["cases"]:
            self.assertIn(case["target"], case["expected"])
            self.assertIsInstance(case["guardrail"], bool)

    def test_valid_fixture_passes(self):
        self.assertEqual(check.validate_scenarios(valid_scenario()), [])

    def test_rejects_bad_top_level(self):
        for mutate in (
            lambda d: d.update(schema_version=2),
            lambda d: d.pop("name"),
            lambda d: d.pop("description"),
            lambda d: d.update(categories={}),
            lambda d: d.update(thresholds={}),
            lambda d: d.update(cases=[]),
            lambda d: d.update(cases="not-a-list"),
        ):
            data = valid_scenario()
            mutate(data)
            with self.subTest(data=data):
                self.assertTrue(check.validate_scenarios(data))

    def test_rejects_bad_thresholds(self):
        mutations = [
            lambda t: t.pop("history_weights"),
            lambda t: t.update(history_weights=[0, 0.2, 0.3]),
            lambda t: t.update(history_weights=[0.2, 1.5]),
            lambda t: t.update(history_weights="0.2,0.3"),
            lambda t: t.update(baseline_history_weight=0.5),
            lambda t: t.update(baseline_mode="missing"),
            lambda t: t.update(min_top1_gain=-1),
            lambda t: t.update(min_mrr_gain=-0.01),
            lambda t: t.update(max_guardrail_violations=-1),
            lambda t: t.pop("higher_weights"),
        ]
        for mutate in mutations:
            data = valid_scenario()
            mutate(data["thresholds"])
            with self.subTest(data=data["thresholds"]):
                self.assertTrue(check.validate_scenarios(data))

    def test_rejects_bad_cases(self):
        def case_variant(**changes):
            data = valid_scenario()
            data["cases"][0].update(changes)
            return data

        def duplicate_id():
            data = valid_scenario()
            data["cases"][1]["id"] = data["cases"][0]["id"]
            return data

        def unknown_category():
            data = valid_scenario()
            data["cases"][0]["category"] = "unknown"
            return data

        def invalid_line():
            data = valid_scenario()
            data["cases"][0]["lines"] = ["NOT VALID"]
            return data

        def bad_eval_index():
            data = valid_scenario()
            data["cases"][0]["evaluate_index"] = 99
            return data

        def bad_context():
            data = valid_scenario()
            data["cases"][0]["context"] = [""]
            return data

        def target_not_expected():
            data = valid_scenario()
            data["cases"][0]["expected"] = ["别的"]
            return data

        variants = [
            case_variant(id=""),
            case_variant(lines=[]),
            case_variant(target=""),
            case_variant(expected=[]),
            case_variant(guardrail="yes"),
            case_variant(description=123),
            duplicate_id(),
            unknown_category(),
            invalid_line(),
            bad_eval_index(),
            bad_context(),
            target_not_expected(),
        ]
        for data in variants:
            with self.subTest(case=data["cases"][0]):
                self.assertTrue(check.validate_scenarios(data))


class MatrixParameterTests(unittest.TestCase):
    def test_default_modes_cover_all_flag_combinations(self):
        modes = list(check.DEFAULT_MODES)
        self.assertEqual(len(modes), 8)
        self.assertEqual(
            {mode.name for mode in modes},
            {
                "baseline",
                "context",
                "learn",
                "carry",
                "context+learn",
                "context+carry",
                "learn+carry",
                "context+learn+carry",
            },
        )
        baseline = next(mode for mode in modes if mode.name == "baseline")
        self.assertFalse(baseline.use_context or baseline.learn or baseline.carry)

    def test_matrix_combinations_are_weight_times_modes(self):
        modes = list(check.DEFAULT_MODES)
        combos = check.matrix_combinations([0.2, 0.3, 0.4], modes)
        self.assertEqual(len(combos), 24)
        self.assertEqual(combos[0][0], 0.2)
        self.assertEqual(combos[0][1].name, "baseline")
        self.assertEqual(combos[-1][0], 0.4)
        self.assertEqual(combos[-1][1].name, "context+learn+carry")

    def test_parse_weights_and_modes(self):
        self.assertEqual(check.parse_weights("0.2,0.3,0.4"), [0.2, 0.3, 0.4])
        for bad in ("", "0.2,abc", "0.2,0", "0.2,1.2", "0.2,0.2"):
            with self.subTest(bad=bad):
                with self.assertRaises(check.ScenarioError):
                    check.parse_weights(bad)
        self.assertEqual(
            [mode.name for mode in check.parse_modes("baseline,context")],
            ["baseline", "context"],
        )
        for bad in ("", "baseline,missing", "learn"):
            with self.subTest(bad=bad):
                with self.assertRaises(check.ScenarioError):
                    # baseline must be present for a valid matrix
                    modes = check.parse_modes(bad)
                    check.require_baseline_mode(modes)


class VerdictTests(unittest.TestCase):
    def thresholds(self) -> dict:
        return valid_scenario()["thresholds"]

    def test_no_go_without_weight_increment(self):
        combos = [
            combo("baseline", 0.2, 1, 0.40),
            combo("learn", 0.2, 3, 0.60),
            combo("learn", 0.3, 3, 0.60),
            combo("learn", 0.4, 3, 0.60),
        ]
        comparison = check.compare_matrix(combos, self.thresholds())
        self.assertTrue(comparison["benefit_met"])
        self.assertFalse(comparison["weight_increment_met"])
        self.assertEqual(comparison["verdict"], "No-Go")
        self.assertTrue(
            any("0.3/0.4" in reason for reason in comparison["reasons"])
        )

    def test_go_with_higher_weight_increment(self):
        combos = [
            combo("baseline", 0.2, 1, 0.40),
            combo("learn", 0.2, 3, 0.60),
            combo("learn", 0.3, 4, 0.65),
            combo("learn", 0.4, 4, 0.65),
        ]
        comparison = check.compare_matrix(combos, self.thresholds())
        self.assertTrue(comparison["benefit_met"])
        self.assertTrue(comparison["weight_increment_met"])
        self.assertEqual(comparison["verdict"], "Go")

    def test_no_go_without_benefit(self):
        combos = [
            combo("baseline", 0.2, 1, 0.40),
            combo("learn", 0.2, 1, 0.40),
            combo("learn", 0.3, 1, 0.40),
        ]
        comparison = check.compare_matrix(combos, self.thresholds())
        self.assertFalse(comparison["benefit_met"])
        self.assertEqual(comparison["verdict"], "No-Go")
        self.assertTrue(any("no combo" in reason for reason in comparison["reasons"]))

    def test_guardrail_violation_blocks_benefit(self):
        combos = [
            combo("baseline", 0.2, 1, 0.40),
            combo("context", 0.2, 5, 0.80, guardrails=1),
            combo("context", 0.3, 5, 0.80, guardrails=1),
        ]
        comparison = check.compare_matrix(combos, self.thresholds())
        self.assertFalse(comparison["benefit_met"])
        self.assertFalse(comparison["guardrail_ok_all"])
        self.assertEqual(comparison["verdict"], "No-Go")
        self.assertTrue(any("guardrail" in reason for reason in comparison["reasons"]))

    def test_go_requires_guardrail_ok_in_every_combo(self):
        combos = [
            combo("baseline", 0.2, 1, 0.40),
            combo("learn", 0.2, 3, 0.60),
            combo("learn", 0.3, 4, 0.65),
            combo("learn", 0.4, 4, 0.65),
            combo("context", 0.2, 1, 0.40, guardrails=1),
        ]
        comparison = check.compare_matrix(combos, self.thresholds())
        self.assertTrue(comparison["benefit_met"])
        self.assertTrue(comparison["weight_increment_met"])
        self.assertFalse(comparison["guardrail_ok_all"])
        self.assertEqual(comparison["verdict"], "No-Go")

    def test_mrr_gain_meets_benefit_threshold(self):
        combos = [
            combo("baseline", 0.2, 1, 0.40),
            combo("context", 0.2, 1, 0.43),
            combo("context", 0.3, 1, 0.43),
        ]
        comparison = check.compare_matrix(combos, self.thresholds())
        self.assertTrue(comparison["benefit_met"])
        self.assertFalse(comparison["weight_increment_met"])
        self.assertEqual(comparison["verdict"], "No-Go")

    def test_missing_baseline_combo_is_an_error(self):
        with self.assertRaises(check.ScenarioError):
            check.compare_matrix([combo("learn", 0.2, 3, 0.6)], self.thresholds())


FAKE_HARNESS = """#!/usr/bin/env python3
import json
import sys

args = sys.argv[1:]
learn = "--learn" in args
carry = "--carry-context" in args
context = []
index = 0
while index < len(args):
    if args[index] == "--context":
        context.append(args[index + 1])
        index += 2
    else:
        index += 1

for line in sys.stdin.read().splitlines():
    if "\\t" in line:
        input_text, select_text = line.split("\\t", 1)
        print(json.dumps({
            "input": input_text,
            "candidates": [select_text, "other"],
            "selected": select_text,
            "selection_found": True,
            "learned": True,
            "last_key_ms": 0.5,
            "candidates_ms": 0.1,
            "final_response_ms": 0.6,
            "total_ms": 1.0,
        }))
        continue
    if line == "lingyu":
        candidates = ["囹圄", "领域"] if (carry or context) else ["领域", "囹圄"]
    elif line == "juyu":
        candidates = ["龃龉", "居于"] if learn else ["居于", "龃龉"]
    elif line == "yini":
        candidates = ["已你", "旖旎"] if (carry or context) else ["旖旎", "已你"]
    else:
        candidates = ["他", "她"]
    print(json.dumps({
        "input": line,
        "candidates": candidates,
        "last_key_ms": 0.5,
        "candidates_ms": 0.1,
        "final_response_ms": 0.6,
        "total_ms": 1.0,
    }))
"""


class MatrixRunTests(unittest.TestCase):
    def make_harness(self, directory: Path, source: str = FAKE_HARNESS) -> Path:
        harness = directory / "fake_harness.py"
        harness.write_text(source, encoding="utf-8")
        harness.chmod(0o755)
        return harness

    def write_scenario(self, directory: Path, data: dict | None = None) -> Path:
        path = directory / "scenarios.json"
        path.write_text(
            json.dumps(data if data is not None else valid_scenario(), ensure_ascii=False),
            encoding="utf-8",
        )
        return path

    def run_main(self, argv: list[str]) -> tuple[int, str, str]:
        out = io.StringIO()
        err = io.StringIO()
        with redirect_stdout(out), redirect_stderr(err):
            code = check.main(argv)
        return code, out.getvalue(), err.getvalue()

    def test_run_matrix_end_to_end_with_fake_harness(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            harness = self.make_harness(tmp_path)
            scenario_path = self.write_scenario(tmp_path)
            code, out, err = self.run_main(
                [
                    "--scenarios",
                    str(scenario_path),
                    "--harness",
                    str(harness),
                    "--dict",
                    "unused.dict",
                    "--lm",
                    "unused.lm",
                    "--weights",
                    "0.2,0.3",
                    "--modes",
                    "baseline,context,learn,learn+carry",
                    "--json",
                ]
            )
            self.assertEqual(code, 0, err)
            result = json.loads(out)
            self.assertEqual(result["weights"], [0.2, 0.3])
            self.assertEqual(len(result["combos"]), 8)
            self.assertEqual(result["comparison"]["verdict"], "No-Go")
            baseline = result["combos"][0]
            self.assertEqual(baseline["mode"], "baseline")
            self.assertEqual(baseline["metrics"]["cases"], 3)
            self.assertEqual(baseline["metrics"]["guardrail_violations"], 0)
            self.assertIn("latency", baseline["metrics"])
            self.assertIsNotNone(baseline["metrics"]["latency"]["final_response_ms"]["p95"])
            learn_carry = next(
                item
                for item in result["combos"]
                if item["mode"] == "learn+carry" and item["history_weight"] == 0.2
            )
            self.assertEqual(learn_carry["metrics"]["top1_hits"], 2)
            self.assertEqual(learn_carry["metrics"]["guardrail_violations"], 1)
            self.assertIn("text", result)

    def test_json_out_and_text_output(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            harness = self.make_harness(tmp_path)
            scenario_path = self.write_scenario(tmp_path)
            json_out = tmp_path / "out.json"
            code, out, err = self.run_main(
                [
                    "--scenarios",
                    str(scenario_path),
                    "--harness",
                    str(harness),
                    "--dict",
                    "unused.dict",
                    "--lm",
                    "unused.lm",
                    "--weights",
                    "0.2",
                    "--modes",
                    "baseline,learn",
                    "--json-out",
                    str(json_out),
                ]
            )
            self.assertEqual(code, 0, err)
            self.assertIn("verdict: No-Go", out)
            self.assertEqual(json.loads(json_out.read_text(encoding="utf-8"))["comparison"]["verdict"], "No-Go")

    def test_reports_invalid_schema(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            harness = self.make_harness(tmp_path)
            bad = valid_scenario()
            bad["cases"][0]["expected"] = ["别的"]
            scenario_path = self.write_scenario(tmp_path, bad)
            code, out, err = self.run_main(
                [
                    "--scenarios",
                    str(scenario_path),
                    "--harness",
                    str(harness),
                    "--dict",
                    "d",
                    "--lm",
                    "l",
                ]
            )
            self.assertEqual(code, 1)
            self.assertIn("invalid context scenarios", err)

    def test_reports_harness_failure(self):
        failing = "#!/usr/bin/env python3\nimport sys\nsys.stderr.write('boom\\n')\nsys.exit(3)\n"
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            harness = self.make_harness(tmp_path, failing)
            scenario_path = self.write_scenario(tmp_path)
            code, out, err = self.run_main(
                [
                    "--scenarios",
                    str(scenario_path),
                    "--harness",
                    str(harness),
                    "--dict",
                    "d",
                    "--lm",
                    "l",
                    "--weights",
                    "0.2",
                    "--modes",
                    "baseline",
                ]
            )
            self.assertEqual(code, 1)
            self.assertIn("harness exited with status 3", err)

    def test_reports_selection_failure(self):
        failing = FAKE_HARNESS.replace('"selection_found": True', '"selection_found": False')
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            harness = self.make_harness(tmp_path, failing)
            scenario_path = self.write_scenario(tmp_path)
            code, out, err = self.run_main(
                [
                    "--scenarios",
                    str(scenario_path),
                    "--harness",
                    str(harness),
                    "--dict",
                    "d",
                    "--lm",
                    "l",
                    "--weights",
                    "0.2",
                    "--modes",
                    "baseline,learn",
                ]
            )
            self.assertEqual(code, 1)
            self.assertIn("scenario selection", err)

    def test_require_go_returns_one_for_no_go(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            harness = self.make_harness(tmp_path)
            scenario_path = self.write_scenario(tmp_path)
            code, out, err = self.run_main(
                [
                    "--scenarios",
                    str(scenario_path),
                    "--harness",
                    str(harness),
                    "--dict",
                    "d",
                    "--lm",
                    "l",
                    "--weights",
                    "0.2,0.3",
                    "--modes",
                    "baseline,learn",
                    "--require-go",
                ]
            )
            self.assertEqual(code, 1)
            self.assertIn("verdict: No-Go", out)

    def test_weight_must_include_baseline(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            harness = self.make_harness(tmp_path)
            scenario_path = self.write_scenario(tmp_path)
            code, out, err = self.run_main(
                [
                    "--scenarios",
                    str(scenario_path),
                    "--harness",
                    str(harness),
                    "--dict",
                    "d",
                    "--lm",
                    "l",
                    "--weights",
                    "0.3,0.4",
                ]
            )
            self.assertEqual(code, 1)
            self.assertIn("baseline", err)


if __name__ == "__main__":
    unittest.main()
