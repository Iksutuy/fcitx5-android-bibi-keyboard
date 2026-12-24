#!/usr/bin/env python3
"""Regression check for M2.1 memory scenarios against the real host harness.

Runs the same scenario lines with selection/typo-alias memory off and on:

1. Every scenario line must report selection_found/learned true.
2. The memory-off run must be identical across repeated lines, proving
   learnMemory() does not touch UserDict/history.
3. The memory-on run must keep the candidate set and, once count >= 2, add
   exactly the fixed +0.5 score (0.5 * log2(2)) to the selected candidate while
   never demoting it below its memory-off rank.
"""

from __future__ import annotations

import argparse
import json
import math
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import pinyin_benchmark as bench  # noqa: E402

SCENARIOS = (
    {
        "name": "selection_memory",
        "lines": ["kaifa\t开法", "kaifa\t开法", "kaifa\t开法"],
        "flag": "selection_memory",
        "target": "开法",
    },
    {
        "name": "typo_alias_memory",
        "lines": [
            "aishangnni\t爱上你",
            "aishangnni\t爱上你",
            "aishangnni\t爱上你",
        ],
        "flag": "typo_alias_memory",
        "target": "爱上你",
    },
)


class ScenarioCheckError(RuntimeError):
    pass


def harness_args(args: argparse.Namespace, memory_flag: str | None) -> list[str]:
    ns = argparse.Namespace(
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
        selection_memory=memory_flag == "selection_memory",
        typo_alias_memory=memory_flag == "typo_alias_memory",
        fuzzy_preset=None,
        harness_arg=[],
    )
    return bench.harness_arguments(ns)


def assert_close(lhs: float, rhs: float, label: str) -> None:
    if not math.isclose(lhs, rhs, rel_tol=0.0, abs_tol=1e-4):
        raise ScenarioCheckError(f"{label}: {lhs} != {rhs}")


def assert_same_records(
    off_record: dict, on_record: dict, label: str
) -> None:
    if off_record["candidates"] != on_record["candidates"]:
        raise ScenarioCheckError(f"{label}: candidate order changed")
    if len(off_record["scores"]) != len(on_record["scores"]):
        raise ScenarioCheckError(f"{label}: score count changed")
    for index, (off_score, on_score) in enumerate(
        zip(off_record["scores"], on_record["scores"])
    ):
        assert_close(on_score, off_score, f"{label} score[{index}]")


def check_scenario(args: argparse.Namespace, scenario: dict) -> dict:
    name = scenario["name"]
    lines = scenario["lines"]
    target = scenario["target"]
    off_args = harness_args(args, None)
    off_records, _, _ = bench.run_scenario(args.harness, lines, off_args)
    on_args = harness_args(args, scenario["flag"])
    on_records, _, _ = bench.run_scenario(args.harness, lines, on_args)
    if len(off_records) != len(lines) or len(on_records) != len(lines):
        raise ScenarioCheckError(f"{name}: expected {len(lines)} records")

    for label, records in (("off", off_records), ("on", on_records)):
        for index, record in enumerate(records):
            if record.get("selection_found") is not True:
                raise ScenarioCheckError(
                    f"{name} {label}[{index}]: selection_found != true"
                )
            if record.get("learned") is not True:
                raise ScenarioCheckError(
                    f"{name} {label}[{index}]: learned != true"
                )
            if "scores" not in record:
                raise ScenarioCheckError(
                    f"{name} {label}[{index}]: missing scores"
                )

    # Memory-off must not change candidates or history across lines.
    for index, record in enumerate(off_records[1:], 1):
        assert_same_records(off_records[0], record, f"{name} off[{index}]")

    # First two selections: count 0 -> 1 and 1 -> below threshold 2, so the
    # pre-selection candidate lists must match the memory-off run.
    for index in (0, 1):
        assert_same_records(
            off_records[index], on_records[index], f"{name} on[{index}]"
        )

    # Third line sees count == 2: same candidate set, selected target boosted
    # by exactly +0.5 and never ranked lower than the memory-off run.
    off_third = off_records[2]
    on_third = on_records[2]
    if set(off_third["candidates"]) != set(on_third["candidates"]):
        raise ScenarioCheckError(f"{name}: third-line candidate set changed")
    if target not in off_third["candidates"] or target not in on_third["candidates"]:
        raise ScenarioCheckError(f"{name}: target {target} missing")
    off_index = off_third["candidates"].index(target)
    on_index = on_third["candidates"].index(target)
    if on_index > off_index:
        raise ScenarioCheckError(
            f"{name}: target rank regressed {off_index} -> {on_index}"
        )
    off_score = off_third["scores"][off_index]
    on_score = on_third["scores"][on_index]
    assert_close(on_score, off_score + 0.5, f"{name} third-line boost")
    return {
        "name": name,
        "target": target,
        "off_index": off_index,
        "on_index": on_index,
        "off_score": off_score,
        "on_score": on_score,
        "boost": on_score - off_score,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--harness", required=True)
    parser.add_argument("--dict", required=True)
    parser.add_argument("--lm", required=True)
    parser.add_argument("--extra", action="append", default=[])
    parser.add_argument("--nbest", type=int, default=2)
    parser.add_argument("--word-limit", type=int, default=15)
    parser.add_argument("--long-word-limit", type=int, default=4)
    parser.add_argument("--max-candidates", type=int, default=15)
    parser.add_argument("--json-out")
    args = parser.parse_args(argv)
    try:
        results = [check_scenario(args, scenario) for scenario in SCENARIOS]
    except (ScenarioCheckError, bench.BenchmarkError, OSError) as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 1
    text = json.dumps(results, ensure_ascii=False, indent=2) + "\n"
    if args.json_out:
        out_path = Path(args.json_out)
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(text, encoding="utf-8")
    print(text, end="")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
