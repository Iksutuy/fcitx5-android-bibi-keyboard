#!/usr/bin/env python3
"""Stdlib-only guardrails for release branch routing in GitHub Actions.

The fcitx5-qingjian branch owns 0.5.x releases; master must never receive an
automatic release trigger or a release tag/metadata push.
"""

from __future__ import annotations

import re
import unittest
from pathlib import Path

WORKFLOWS = Path(__file__).resolve().parent.parent / ".github" / "workflows"
AUTO_RELEASE = WORKFLOWS / "auto-release.yml"
BUILD_ARM64 = WORKFLOWS / "build-arm64.yml"
CI = WORKFLOWS / "ci.yml"
RELEASE_BRANCH = "fcitx5-qingjian"


def _indent(line: str) -> int:
    return len(line) - len(line.lstrip(" "))


def _block(lines: list[str], key: str) -> list[str] | None:
    """Return the indented body lines of the first mapping entry named ``key``."""
    pattern = re.compile(rf"^(\s*)['\"]?{re.escape(key)}['\"]?:\s*(?:#.*)?$")
    for index, line in enumerate(lines):
        match = pattern.match(line)
        if not match:
            continue
        indent = len(match.group(1))
        body: list[str] = []
        for child in lines[index + 1 :]:
            if not child.strip():
                continue
            if _indent(child) <= indent:
                break
            body.append(child)
        return body
    return None


def _list_values(block: list[str]) -> list[str]:
    values = []
    for line in block:
        stripped = line.strip()
        if stripped.startswith("- "):
            values.append(stripped[2:].strip().strip("'\""))
    return values


def _push_branches(path: Path) -> list[str]:
    lines = path.read_text(encoding="utf-8").splitlines()
    on_block = _block(lines, "on")
    if on_block is None:
        raise AssertionError(f"{path.name} has no on: block")
    push_block = _block(on_block, "push")
    if push_block is None:
        return []
    branches_block = _block(push_block, "branches")
    if branches_block is None:
        return []
    return _list_values(branches_block)


def _has_trigger(path: Path, trigger: str) -> bool:
    lines = path.read_text(encoding="utf-8").splitlines()
    on_block = _block(lines, "on")
    if on_block is None:
        return False
    return any(
        re.match(rf"^\s*['\"]?{re.escape(trigger)}['\"]?:\s*$", line)
        for line in on_block
    )


def _push_commands(path: Path) -> list[str]:
    return [
        line.strip()
        for line in path.read_text(encoding="utf-8").splitlines()
        if re.search(r"\bgit push\b", line)
    ]


def _release_workflows() -> list[Path]:
    return [
        path
        for path in sorted(WORKFLOWS.glob("*.yml"))
        if "softprops/action-gh-release" in path.read_text(encoding="utf-8")
    ]


class AutoReleaseRoutingTests(unittest.TestCase):
    def test_push_trigger_is_only_release_branch(self):
        self.assertEqual(_push_branches(AUTO_RELEASE), [RELEASE_BRANCH])

    def test_manual_dispatch_is_kept(self):
        self.assertTrue(_has_trigger(AUTO_RELEASE, "workflow_dispatch"))

    def test_branch_push_targets_release_branch(self):
        branch_pushes = [
            cmd for cmd in _push_commands(AUTO_RELEASE) if "refs/tags/" not in cmd
        ]
        self.assertTrue(branch_pushes, "expected a branch push command")
        for cmd in branch_pushes:
            self.assertIn(f"HEAD:{RELEASE_BRANCH}", cmd)

    def test_no_master_push_target(self):
        for cmd in _push_commands(AUTO_RELEASE):
            self.assertNotRegex(cmd, r"(^|\s|:|\")master(\s|\"|$)")

    def test_master_is_not_an_auto_release_trigger(self):
        self.assertNotIn("master", _push_branches(AUTO_RELEASE))

    def test_release_is_prerelease_and_clearly_labeled(self):
        text = AUTO_RELEASE.read_text(encoding="utf-8")
        self.assertIn("prerelease: true", text)
        self.assertIn("name: v${{ steps.plan.outputs.version }} — fcitx5-qingjian 0.5.x (pre-release)", text)
        self.assertIn(
            'git tag -f -a "$TAG" -m "$TAG — fcitx5-qingjian 0.5.x pre-release"',
            text,
        )


class BuildWorkflowTests(unittest.TestCase):
    def test_arm64_build_runs_on_release_branch(self):
        self.assertIn(RELEASE_BRANCH, _push_branches(BUILD_ARM64))


class RepositoryWorkflowTests(unittest.TestCase):
    def test_release_publishing_workflows_never_trigger_on_master_push(self):
        release_workflows = _release_workflows()
        self.assertTrue(release_workflows, "expected at least one release workflow")
        for path in release_workflows:
            self.assertNotIn("master", _push_branches(path), str(path.name))
            for cmd in _push_commands(path):
                self.assertNotRegex(
                    cmd,
                    r"(^|\s|:|\")master(\s|\"|$)",
                    f"{path.name} must not push to master: {cmd}",
                )

    def test_ci_runs_release_branch_guardrails(self):
        self.assertIn("scripts/test_release_branch.py", CI.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
