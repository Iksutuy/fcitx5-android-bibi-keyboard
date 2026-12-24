#!/usr/bin/env python3
"""M3.1 context/history scenario matrix checker.

Runs the frozen probe scenarios (docs/research/2026-12-24-pinyin-context-scenarios.json)
through the host harness for every history weight (0.2/0.3/0.4) and every
combination of the context / learn / carry-context flags, then aggregates
Top-1, MRR, p95 latency and guardrail violations and emits a Go/No-Go verdict.

The scenario set is a small frozen probe set, not a held-out set and not a
replacement for the 66-case fixed input set.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import statistics
import sys
from dataclasses import dataclass
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parent
ROOT = SCRIPTS.parent
if str(SCRIPTS) not in sys.path:
    sys.path.insert(0, str(SCRIPTS))

import pinyin_benchmark as bench  # noqa: E402

DEFAULT_SCENARIOS = (
    ROOT / "docs/research/2026-12-24-pinyin-context-scenarios.json"
)


class ScenarioError(RuntimeError):
    """Invalid context scenario data or matrix request."""


@dataclass(frozen=True)
class Mode:
    name: str
    use_context: bool = False
    learn: bool = False
    carry: bool = False


DEFAULT_MODES = (
    Mode("baseline"),
    Mode("context", use_context=True),
    Mode("learn", learn=True),
    Mode("carry", carry=True),
    Mode("context+learn", use_context=True, learn=True),
    Mode("context+carry", use_context=True, carry=True),
    Mode("learn+carry", learn=True, carry=True),
    Mode("context+learn+carry", use_context=True, learn=True, carry=True),
)


def _nonempty_str(value) -> bool:
    return isinstance(value, str) and bool(value.strip())


def _valid_weight(value) -> bool:
    return (
        isinstance(value, (int, float))
        and not isinstance(value, bool)
        and math.isfinite(float(value))
        and 0.0 < float(value) <= 1.0
    )


def _number(value) -> bool:
    return (
        isinstance(value, (int, float))
        and not isinstance(value, bool)
        and math.isfinite(float(value))
    )


def load_scenarios(path: Path | str = DEFAULT_SCENARIOS) -> dict:
    scenario_path = Path(path)
    try:
        text = scenario_path.read_text(encoding="utf-8")
    except OSError as exc:
        raise ScenarioError(f"cannot read scenarios {scenario_path}: {exc}") from exc
    try:
        data = json.loads(text)
    except json.JSONDecodeError as exc:
        raise ScenarioError(f"invalid JSON in {scenario_path}: {exc}") from exc
    if not isinstance(data, dict):
        raise ScenarioError(f"scenarios {scenario_path} must be a JSON object")
    return data


def scenario_sha256(path: Path | str = DEFAULT_SCENARIOS) -> str:
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def _validate_thresholds(thresholds, errors: list[str]) -> None:
    if not isinstance(thresholds, dict):
        errors.append("thresholds must be an object")
        return
    baseline_mode = thresholds.get("baseline_mode")
    if not isinstance(baseline_mode, str) or baseline_mode not in {
        mode.name for mode in DEFAULT_MODES
    }:
        errors.append("thresholds.baseline_mode must name a known mode")
    baseline_weight = thresholds.get("baseline_history_weight")
    if not _valid_weight(baseline_weight):
        errors.append("thresholds.baseline_history_weight must satisfy 0 < w <= 1")
    weights = thresholds.get("history_weights")
    if not isinstance(weights, list) or not weights:
        errors.append("thresholds.history_weights must be a non-empty list")
    else:
        if not all(_valid_weight(weight) for weight in weights):
            errors.append("thresholds.history_weights entries must satisfy 0 < w <= 1")
        elif len({float(weight) for weight in weights}) != len(weights):
            errors.append("thresholds.history_weights must not contain duplicates")
        elif _valid_weight(baseline_weight) and not any(
            math.isclose(float(weight), float(baseline_weight), abs_tol=1e-9)
            for weight in weights
        ):
            errors.append(
                "thresholds.history_weights must include baseline_history_weight"
            )
    higher = thresholds.get("higher_weights")
    if not isinstance(higher, list):
        errors.append("thresholds.higher_weights must be a list")
    else:
        if not all(_valid_weight(weight) for weight in higher):
            errors.append("thresholds.higher_weights entries must satisfy 0 < w <= 1")
        elif isinstance(weights, list) and any(
            not any(math.isclose(float(item), float(weight), abs_tol=1e-9)
                    for weight in weights if _valid_weight(weight))
            for item in higher
        ):
            errors.append("thresholds.higher_weights must be a subset of history_weights")
        if _valid_weight(baseline_weight) and any(
            _valid_weight(item)
            and math.isclose(float(item), float(baseline_weight), abs_tol=1e-9)
            for item in higher
        ):
            errors.append(
                "thresholds.higher_weights must not contain baseline_history_weight"
            )
    for key in ("min_top1_gain", "min_mrr_gain"):
        value = thresholds.get(key)
        if not _number(value) or value < 0:
            errors.append(f"thresholds.{key} must be a non-negative number")
    max_guardrail = thresholds.get("max_guardrail_violations")
    if (
        isinstance(max_guardrail, bool)
        or not isinstance(max_guardrail, int)
        or max_guardrail < 0
    ):
        errors.append("thresholds.max_guardrail_violations must be a non-negative integer")


def _validate_case(case, index: int, categories: dict, errors: list[str]) -> None:
    label = f"cases[{index}]"
    if not isinstance(case, dict):
        errors.append(f"{label} must be an object")
        return
    case_id = case.get("id")
    if not _nonempty_str(case_id):
        errors.append(f"{label}.id must be a non-empty string")
    else:
        label = f"case {case_id!r}"
    category = case.get("category")
    if not isinstance(category, str) or category not in categories:
        errors.append(f"{label}.category must be one of the declared categories")
    if not _nonempty_str(case.get("description")):
        errors.append(f"{label}.description must be a non-empty string")
    lines = case.get("lines")
    if not isinstance(lines, list) or not lines:
        errors.append(f"{label}.lines must be a non-empty list")
    else:
        for line_index, line in enumerate(lines):
            line_label = f"{label}.lines[{line_index}]"
            if not _nonempty_str(line):
                errors.append(f"{line_label} must be a non-empty string")
                continue
            input_part = line.split("\t", 1)[0]
            if not bench.INPUT_RE.fullmatch(input_part):
                errors.append(f"{line_label} input must be lowercase pinyin")
            if "\t" in line and not line.split("\t", 1)[1].strip():
                errors.append(f"{line_label} selection text must be non-empty")
    evaluate_index = case.get("evaluate_index", -1)
    if isinstance(evaluate_index, bool) or not isinstance(evaluate_index, int):
        errors.append(f"{label}.evaluate_index must be an integer")
    elif isinstance(lines, list) and lines and not (
        -len(lines) <= evaluate_index < len(lines)
    ):
        errors.append(f"{label}.evaluate_index is out of range")
    context = case.get("context")
    if not isinstance(context, list) or not all(
        _nonempty_str(word) for word in context
    ):
        errors.append(f"{label}.context must be a list of non-empty strings")
    target = case.get("target")
    if not _nonempty_str(target):
        errors.append(f"{label}.target must be a non-empty string")
    expected = case.get("expected")
    if (
        not isinstance(expected, list)
        or not expected
        or not all(_nonempty_str(item) for item in expected)
    ):
        errors.append(f"{label}.expected must be a non-empty list of strings")
    elif _nonempty_str(target) and target not in expected:
        errors.append(f"{label}.target must be included in expected")
    if "guardrail" in case and not isinstance(case["guardrail"], bool):
        errors.append(f"{label}.guardrail must be boolean")


def validate_scenarios(data) -> list[str]:
    errors: list[str] = []
    if not isinstance(data, dict):
        return ["scenario root must be an object"]
    if data.get("schema_version") != 1:
        errors.append("scenario schema_version must be 1")
    for key in ("name", "description"):
        if not _nonempty_str(data.get(key)):
            errors.append(f"scenario {key} must be a non-empty string")
    categories = data.get("categories")
    if not isinstance(categories, dict) or not categories:
        errors.append("scenario categories must be a non-empty object")
        categories = {}
    else:
        for name, description in categories.items():
            if not _nonempty_str(name) or not _nonempty_str(description):
                errors.append("scenario categories entries must be non-empty strings")
    _validate_thresholds(data.get("thresholds"), errors)
    cases = data.get("cases")
    if not isinstance(cases, list) or not cases:
        errors.append("scenario cases must be a non-empty list")
        return errors
    seen_ids: set[str] = set()
    used_categories: set[str] = set()
    for index, case in enumerate(cases):
        _validate_case(case, index, categories, errors)
        if isinstance(case, dict):
            case_id = case.get("id")
            if isinstance(case_id, str) and case_id in seen_ids:
                errors.append(f"duplicate case id {case_id!r}")
            elif isinstance(case_id, str):
                seen_ids.add(case_id)
            category = case.get("category")
            if isinstance(category, str):
                used_categories.add(category)
    for name in categories:
        if name not in used_categories:
            errors.append(f"declared category {name!r} has no cases")
    return errors


def parse_weights(text: str) -> list[float]:
    parts = [part.strip() for part in text.split(",") if part.strip()]
    if not parts:
        raise ScenarioError("weights list is empty")
    weights: list[float] = []
    for part in parts:
        try:
            weight = float(part)
        except ValueError as exc:
            raise ScenarioError(f"invalid history weight {part!r}") from exc
        if not _valid_weight(weight):
            raise ScenarioError(
                f"history weight {part!r} must satisfy 0 < w <= 1"
            )
        if any(math.isclose(weight, existing, abs_tol=1e-9) for existing in weights):
            raise ScenarioError(f"duplicate history weight {part!r}")
        weights.append(weight)
    return weights


def parse_modes(text: str) -> list[Mode]:
    parts = [part.strip() for part in text.split(",") if part.strip()]
    if not parts:
        raise ScenarioError("modes list is empty")
    by_name = {mode.name: mode for mode in DEFAULT_MODES}
    modes: list[Mode] = []
    for name in parts:
        if name not in by_name:
            raise ScenarioError(
                f"unknown mode {name!r}; expected one of "
                + ", ".join(sorted(by_name))
            )
        mode = by_name[name]
        if mode in modes:
            raise ScenarioError(f"duplicate mode {name!r}")
        modes.append(mode)
    return modes


def require_baseline_mode(modes: list[Mode], baseline_mode: str = "baseline") -> None:
    if not any(mode.name == baseline_mode for mode in modes):
        raise ScenarioError(
            f"baseline mode {baseline_mode!r} must be included in the matrix"
        )


def require_baseline_weight(weights: list[float], thresholds: dict) -> None:
    baseline = float(thresholds.get("baseline_history_weight", 0.2))
    if not any(math.isclose(float(weight), baseline, abs_tol=1e-9) for weight in weights):
        raise ScenarioError(
            f"weights must include baseline_history_weight {baseline:g}"
        )


def matrix_combinations(
    weights: list[float], modes: list[Mode]
) -> list[tuple[float, Mode]]:
    return [(float(weight), mode) for weight in weights for mode in modes]


def _latency_stats(values: list[float]) -> dict | None:
    if not values:
        return None
    ordered = sorted(values)
    p95_index = max(0, math.ceil(0.95 * len(ordered)) - 1)
    return {
        "n": len(ordered),
        "p50": round(statistics.median(ordered), 3),
        "p95": round(ordered[p95_index], 3),
        "mean": round(statistics.fmean(ordered), 3),
        "max": round(ordered[-1], 3),
    }


def _latency_value(record: dict) -> float | None:
    for field in ("final_response_ms", "elapsed_ms"):
        value = record.get(field)
        if (
            isinstance(value, (int, float))
            and not isinstance(value, bool)
            and math.isfinite(float(value))
            and value >= 0
        ):
            return float(value)
    return None


def evaluate_records(case: dict, records: list[dict]) -> dict:
    lines = case["lines"]
    if len(records) != len(lines):
        raise ScenarioError(
            f"case {case['id']!r}: expected {len(lines)} records, got {len(records)}"
        )
    for index, record in enumerate(records):
        if record.get("selection_found") is False or record.get("learned") is False:
            raise ScenarioError(
                f"case {case['id']!r}: scenario selection/learn failed on line {index + 1}"
            )
    record = records[case.get("evaluate_index", -1)]
    candidates: list[str] = []
    seen: set[str] = set()
    for candidate in record.get("candidates", []):
        if candidate not in seen:
            seen.add(candidate)
            candidates.append(candidate)
    expected = set(case["expected"])
    rank = next(
        (
            position
            for position, candidate in enumerate(candidates, 1)
            if candidate in expected
        ),
        None,
    )
    top1 = candidates[0] if candidates else None
    guardrail = bool(case.get("guardrail", False))
    return {
        "id": case["id"],
        "category": case["category"],
        "target": case["target"],
        "expected": list(case["expected"]),
        "guardrail": guardrail,
        "top1": top1,
        "rank": rank,
        "top1_hit": rank == 1,
        "mrr": 1.0 / rank if rank else 0.0,
        "top5_candidates": candidates[:5],
        "guardrail_violation": guardrail and rank != 1,
        "final_response_ms": _latency_value(record),
    }


def compute_metrics(details: list[dict]) -> dict:
    cases = len(details)
    top1_hits = sum(1 for detail in details if detail["top1_hit"])
    top5_hits = sum(
        1 for detail in details if detail["rank"] is not None and detail["rank"] <= 5
    )
    mrr = sum(detail["mrr"] for detail in details) / cases if cases else 0.0
    latencies = [
        detail["final_response_ms"]
        for detail in details
        if detail["final_response_ms"] is not None
    ]
    return {
        "cases": cases,
        "top1_hits": top1_hits,
        "top1_rate": top1_hits / cases if cases else 0.0,
        "top5_hits": top5_hits,
        "top5_rate": top5_hits / cases if cases else 0.0,
        "mrr": mrr,
        "guardrail_total": sum(1 for detail in details if detail["guardrail"]),
        "guardrail_violations": sum(
            1 for detail in details if detail["guardrail_violation"]
        ),
        "latency": {"final_response_ms": _latency_stats(latencies)},
    }


def _find_combo(combos: list[dict], mode: str, weight: float) -> dict | None:
    for combo in combos:
        if combo["mode"] == mode and math.isclose(
            float(combo["history_weight"]), float(weight), abs_tol=1e-9
        ):
            return combo
    return None


def compare_matrix(combos: list[dict], thresholds: dict) -> dict:
    baseline = _find_combo(
        combos,
        thresholds["baseline_mode"],
        thresholds["baseline_history_weight"],
    )
    if baseline is None:
        raise ScenarioError(
            "matrix is missing baseline mode/history weight combination"
        )
    base_metrics = baseline["metrics"]
    min_top1 = float(thresholds["min_top1_gain"])
    min_mrr = float(thresholds["min_mrr_gain"])
    max_guardrail = int(thresholds["max_guardrail_violations"])
    baseline_weight = float(thresholds["baseline_history_weight"])

    comparisons: list[dict] = []
    qualifying: list[dict] = []
    guardrail_violations: list[dict] = []
    for combo in combos:
        if combo is baseline:
            continue
        metrics = combo["metrics"]
        top1_gain = metrics["top1_hits"] - base_metrics["top1_hits"]
        mrr_gain = metrics["mrr"] - base_metrics["mrr"]
        meets_gain = top1_gain >= min_top1 - 1e-9 or mrr_gain >= min_mrr - 1e-9
        guardrail_ok = metrics["guardrail_violations"] <= max_guardrail
        entry = {
            "mode": combo["mode"],
            "history_weight": combo["history_weight"],
            "top1_gain": top1_gain,
            "mrr_gain": mrr_gain,
            "meets_gain": meets_gain,
            "guardrail_ok": guardrail_ok,
        }
        comparisons.append(entry)
        if meets_gain and guardrail_ok:
            qualifying.append(entry)
        if not guardrail_ok:
            guardrail_violations.append(
                {
                    "mode": combo["mode"],
                    "history_weight": combo["history_weight"],
                    "guardrail_violations": metrics["guardrail_violations"],
                }
            )

    weights = sorted({float(combo["history_weight"]) for combo in combos})
    higher_weights = [
        weight
        for weight in weights
        if not math.isclose(weight, baseline_weight, abs_tol=1e-9)
    ]
    weight_evidence: list[dict] = []
    for combo in combos:
        if math.isclose(
            float(combo["history_weight"]), baseline_weight, abs_tol=1e-9
        ):
            continue
        base_weight_combo = _find_combo(combos, combo["mode"], baseline_weight)
        if base_weight_combo is None:
            continue
        metrics = combo["metrics"]
        base_weight_metrics = base_weight_combo["metrics"]
        improved = (
            metrics["top1_hits"] > base_weight_metrics["top1_hits"]
            or metrics["mrr"] > base_weight_metrics["mrr"] + 1e-9
        )
        if improved and metrics["guardrail_violations"] <= max_guardrail:
            weight_evidence.append(
                {
                    "mode": combo["mode"],
                    "history_weight": combo["history_weight"],
                    "top1_gain_vs_baseline_weight": (
                        metrics["top1_hits"] - base_weight_metrics["top1_hits"]
                    ),
                    "mrr_gain_vs_baseline_weight": (
                        metrics["mrr"] - base_weight_metrics["mrr"]
                    ),
                }
            )

    benefit_met = bool(qualifying)
    weight_increment_met = bool(weight_evidence)
    guardrail_ok_all = all(
        combo["metrics"]["guardrail_violations"] <= max_guardrail
        for combo in combos
    )
    verdict = (
        "Go"
        if benefit_met and weight_increment_met and guardrail_ok_all
        else "No-Go"
    )

    reasons: list[str] = []
    if qualifying:
        best = max(
            qualifying,
            key=lambda item: (item["top1_gain"], item["mrr_gain"]),
        )
        reasons.append(
            "benefit met by "
            f"{len(qualifying)} combo(s); best {best['mode']}@{best['history_weight']:g}: "
            f"top1_gain={best['top1_gain']:+d}, mrr_gain={best['mrr_gain']:+.4f}"
        )
    else:
        reasons.append(
            f"no combo reached Top-1 +{min_top1:g} or MRR +{min_mrr:g} "
            "over baseline without guardrail violations"
        )
    if weight_evidence:
        best_weight = max(
            weight_evidence,
            key=lambda item: (
                item["top1_gain_vs_baseline_weight"],
                item["mrr_gain_vs_baseline_weight"],
            ),
        )
        reasons.append(
            "higher-weight increment: "
            f"{best_weight['mode']}@{best_weight['history_weight']:g} "
            f"top1_gain={best_weight['top1_gain_vs_baseline_weight']:+d}, "
            f"mrr_gain={best_weight['mrr_gain_vs_baseline_weight']:+.4f} "
            f"vs {baseline_weight:g}"
        )
    else:
        weight_text = "/".join(f"{weight:g}" for weight in higher_weights) or "higher"
        reasons.append(
            f"weights {weight_text} add no Top-1/MRR increment over "
            f"{baseline_weight:g}"
        )
    if guardrail_violations:
        reasons.append(
            "guardrail violations: "
            + ", ".join(
                f"{item['mode']}@{item['history_weight']:g}"
                f"={item['guardrail_violations']}"
                for item in guardrail_violations
            )
        )
    if verdict == "No-Go":
        reasons.append(
            "No-Go for a new HistoryWeight hook/config; keep the existing "
            "history/context behaviour."
        )

    return {
        "baseline": {
            "mode": baseline["mode"],
            "history_weight": baseline["history_weight"],
            "top1_hits": base_metrics["top1_hits"],
            "mrr": base_metrics["mrr"],
            "guardrail_violations": base_metrics["guardrail_violations"],
        },
        "comparisons": comparisons,
        "benefit_met": benefit_met,
        "qualifying_combos": qualifying,
        "weight_increment_met": weight_increment_met,
        "weight_increment_evidence": weight_evidence,
        "guardrail_ok_all": guardrail_ok_all,
        "guardrail_violations": guardrail_violations,
        "verdict": verdict,
        "reasons": reasons,
    }


def _base_namespace(
    args: argparse.Namespace, weight: float, mode: Mode, context_words: list[str]
) -> argparse.Namespace:
    return argparse.Namespace(
        dict=args.dict,
        lm=args.lm,
        extra=args.extra or [],
        fuzzy="default",
        correction="qwerty",
        typo="default",
        nbest=args.nbest,
        word_limit=args.word_limit,
        long_word_limit=args.long_word_limit,
        max_candidates=args.max_candidates,
        typo_two_edit=False,
        selection_memory=False,
        typo_alias_memory=False,
        fuzzy_preset=None,
        harness_arg=[],
        history_weight=weight,
        context=list(context_words) if mode.use_context else [],
        learn=mode.learn,
        carry_context=mode.carry,
        user_dict=getattr(args, "user_dict", None),
    )


def format_text(result: dict) -> str:
    lines = [
        "M3.1 context scenario matrix",
        (
            f"cases={result['scenarios']['case_count']} "
            f"weights={','.join(f'{weight:g}' for weight in result['weights'])} "
            f"modes={','.join(result['modes'])}"
        ),
        "mode                     weight  top1      mrr    guardrail  p95_ms",
    ]
    for combo in result["combos"]:
        metrics = combo["metrics"]
        latency = metrics.get("latency", {}).get("final_response_ms")
        p95 = f"{latency['p95']:.3f}" if latency else "n/a"
        lines.append(
            f"{combo['mode']:<24} {combo['history_weight']:>6g}  "
            f"{metrics['top1_hits']:>2}/{metrics['cases']:<3}  "
            f"{metrics['mrr']:.4f}  "
            f"{metrics['guardrail_violations']}/{metrics['guardrail_total']:<7}  "
            f"{p95}"
        )
    comparison = result["comparison"]
    lines.append(f"verdict: {comparison['verdict']}")
    lines.append("reasons:")
    for reason in comparison["reasons"]:
        lines.append(f"  - {reason}")
    return "\n".join(lines) + "\n"


def run_matrix(
    args: argparse.Namespace,
    scenarios: dict,
    scenario_path: Path | str,
    weights: list[float],
    modes: list[Mode],
) -> dict:
    cases = scenarios["cases"]
    thresholds = scenarios["thresholds"]
    require_baseline_mode(modes, thresholds["baseline_mode"])
    require_baseline_weight(weights, thresholds)
    combos: list[dict] = []
    for weight, mode in matrix_combinations(weights, modes):
        details: list[dict] = []
        for case in cases:
            namespace = _base_namespace(args, weight, mode, case.get("context", []))
            harness_args = bench.harness_arguments(namespace)
            records, _stdout, _stderr = bench.run_scenario(
                args.harness, case["lines"], harness_args
            )
            details.append(evaluate_records(case, records))
        combos.append(
            {
                "mode": mode.name,
                "history_weight": weight,
                "metrics": compute_metrics(details),
                "details": details,
            }
        )
    comparison = compare_matrix(combos, thresholds)
    category_counts: dict[str, int] = {}
    for case in cases:
        category_counts[case["category"]] = category_counts.get(case["category"], 0) + 1
    result = {
        "schema_version": 1,
        "name": "qingjian-pinyin-context-matrix",
        "created": scenarios.get("created"),
        "scenarios": {
            "path": str(Path(scenario_path)),
            "sha256": scenario_sha256(scenario_path),
            "case_count": len(cases),
            "category_counts": category_counts,
        },
        "weights": weights,
        "modes": [mode.name for mode in modes],
        "thresholds": thresholds,
        "combos": combos,
        "comparison": comparison,
    }
    result["text"] = format_text(result)
    return result


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--scenarios", default=str(DEFAULT_SCENARIOS))
    parser.add_argument("--harness", required=True)
    parser.add_argument("--dict", required=True)
    parser.add_argument("--lm", required=True)
    parser.add_argument("--extra", action="append", default=[])
    parser.add_argument("--user-dict")
    parser.add_argument("--nbest", type=int, default=2)
    parser.add_argument("--word-limit", type=int, default=15)
    parser.add_argument("--long-word-limit", type=int, default=4)
    parser.add_argument("--max-candidates", type=int, default=15)
    parser.add_argument(
        "--weights",
        help="comma-separated history weights; defaults to thresholds.history_weights",
    )
    parser.add_argument(
        "--modes",
        help="comma-separated matrix modes; defaults to all 8 context/learn/carry combinations",
    )
    parser.add_argument("--json", action="store_true", help="print the JSON result")
    parser.add_argument("--json-out", help="write the JSON result to this path")
    parser.add_argument(
        "--require-go",
        action="store_true",
        help="exit 1 when the matrix verdict is No-Go",
    )
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    try:
        scenarios = load_scenarios(args.scenarios)
        errors = validate_scenarios(scenarios)
        if errors:
            raise ScenarioError(
                "invalid context scenarios: " + "; ".join(errors[:8])
            )
        weights = (
            parse_weights(args.weights)
            if args.weights
            else [float(weight) for weight in scenarios["thresholds"]["history_weights"]]
        )
        modes = parse_modes(args.modes) if args.modes else list(DEFAULT_MODES)
        result = run_matrix(args, scenarios, args.scenarios, weights, modes)
    except (ScenarioError, bench.BenchmarkError, OSError) as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 1
    text = json.dumps(result, ensure_ascii=False, indent=2) + "\n"
    if args.json_out:
        out_path = Path(args.json_out)
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(text, encoding="utf-8")
    if args.json:
        print(text, end="")
    else:
        print(result["text"], end="")
    if args.require_go and result["comparison"]["verdict"] != "Go":
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
