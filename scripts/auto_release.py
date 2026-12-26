#!/usr/bin/env python3
"""Compute and apply the next semantic version for this repository.

The repository keeps its release metadata in tracked files:
  - VERSION: current release version (X.Y.Z or four-segment X.Y.Z.M)
  - CHANGELOG.md: Keep a Changelog style history
  - docs/releases/vX.Y.Z.md or docs/releases/vX.Y.Z.M.md: per-release notes
    used as the GitHub Release body

Version rules (conventional commits, commits since the last release tag):
  - `fix:` / `perf:` -> micro bump (`0.4.12` -> `0.4.12.1`,
    `0.4.12.1` -> `0.4.12.2`)
  - `feat:` -> patch bump (`0.4.12.1` -> `0.4.13`, dropping the micro segment)
  - `BREAKING CHANGE:` in the body or `<type>!:` -> major bump
    (while major is 0, a breaking change bumps minor, per SemVer 0.x practice)
  - other types (`docs`, `chore`, `ci`, `test`, `refactor`, `build`) do not
    trigger a release by themselves.

The script is intentionally dependency-free and is shared by both the
BibiKeyboard fork and the SyncClipboard plugin. CI runs it on every push to
master; a conventional commit in a merged PR advances the version and creates
a tag/release, while docs/CI-only changes leave the version untouched.

release-config.json can pin the planner to a maintenance line:
  - `versionLine` (e.g. "0.4") restricts release tags and commit history to
    that major.minor line; the commit that introduced the line starts its
    history (same-line release bumps are not line boundaries);
  - `bumpCeiling` ("micro" / "patch" / "minor" / "major") caps the computed
    bump; the fork pins `versionLine` "0.4" and `bumpCeiling` "patch", so
    features and breaking changes stay on `0.4.x` while fixes ship as
    micro releases.

Tags (`vX.Y.Z` / `vX.Y.Z.M`), VERSION, CHANGELOG.md and the release-notes
path all accept three- and four-segment versions. Android versionCode uses
`major * 10_000_000 + minor * 100_000 + patch * 100 + micro` (times 10 plus
the ABI id, see `version_code`).

Release notes and changelog sections are bilingual (English + Chinese). Every
commit included in a release must carry a `ZH: 中文说明` line in its body
(continuation lines must be indented); the English description comes from the
conventional commit subject. Missing translations fail planning instead of
producing incomplete bilingual notes.

When a same-line release commit exists but its tag is missing, planning either
reuses the tracked release notes (tag-only recovery) or, if commits landed
after the release commit, releases those pending commits as the next release.
Already released history is never re-validated for `ZH:` translations.

`--manual-release-version VERSION` validates a manual re-release: the requested
version must match VERSION, tag `vVERSION` must already exist and point at the
checked-out HEAD. It publishes that tag's existing notes without creating
commits, moving tags, or force-pushing anything.
"""

from __future__ import annotations

import argparse
import datetime as _dt
import json
import os
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CONFIG_FILE = "release-config.json"
SEMVER_RE = re.compile(r"^(\d+)\.(\d+)\.(\d+)(?:\.(\d+))?$")
CONVENTIONAL_RE = re.compile(r"^([A-Za-z]+)(?:\(([^)]*)\))?(!)?:\s*(.+)$")

# Bump levels from low to high: fix/perf -> micro, feat -> patch,
# `<type>!` / BREAKING CHANGE -> major (minor while major is 0).
BUMP_NONE = 0
BUMP_MICRO = 1
BUMP_PATCH = 2
BUMP_MINOR = 3
BUMP_MAJOR = 4
BUMP_NAMES = ["none", "micro", "patch", "minor", "major"]

# versionCode base encoding (X.Y.Z.M): minor 00-99, patch 000-999, micro 00-99.
# Keep in sync with Versions.kt in build-logic (which appends *10 + abi id).
VERSION_CODE_MINOR_MAX = 99
VERSION_CODE_PATCH_MAX = 999
VERSION_CODE_MICRO_MAX = 99
MAX_BASE_VERSION_CODE = 2_147_483_647 // 10

# type -> bilingual heading in changelog/release notes
# Main sections are kept in the user-facing order Added / Changed / Fixed.
TYPE_GROUPS = [
    ("feat", "Added / 新增"),
    ("refactor", "Changed / 变更"),
    ("fix", "Fixed / 修复"),
    ("perf", "Performance / 性能"),
    ("docs", "Documentation / 文档"),
    ("build", "Build / 构建"),
    ("ci", "CI / 持续集成"),
    ("test", "Tests / 测试"),
    ("chore", "Maintenance / 维护"),
]
OTHER_HEADING = "Other / 其他"
ZH_RE = re.compile(r"^\s*ZH\s*[:：]\s*(.*)$")
# Git trailers that end a bare `ZH:` block; ordinary lines such as `Note:` are
# Chinese continuation text, not trailers.
TRAILER_RE = re.compile(
    r"^(?:BREAKING[ -]CHANGE|Co-authored-by|Signed-off-by|Reviewed-by|"
    r"Acked-by|Tested-by|Reported-by|Refs|Change-Id):\s",
    re.IGNORECASE,
)


class MissingTranslationError(RuntimeError):
    """Raised when a commit lacks the Chinese ZH: translation line."""


def load_config() -> dict:
    with open(ROOT / CONFIG_FILE, encoding="utf-8") as f:
        return json.load(f)


def run_git(*args: str, check: bool = True) -> str:
    result = subprocess.run(
        ["git", *args],
        cwd=str(ROOT),
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    if check and result.returncode != 0:
        raise RuntimeError(f"git {' '.join(args)} failed: {result.stderr.strip()}")
    return result.stdout.strip()


def parse_semver(text: str) -> tuple[int, int, int, int]:
    """Parse X.Y.Z or X.Y.Z.M into (major, minor, patch, micro).

    A three-segment version has micro 0. Segment ranges are validated so every
    version maps to a distinct versionCode (see version_code).
    """
    match = SEMVER_RE.match(text.strip().lstrip("vV"))
    if not match:
        raise ValueError(f"not a semantic version: {text!r}")
    major, minor, patch, micro = match.groups()
    values = (int(major), int(minor), int(patch), int(micro or 0))
    if (
        values[1] > VERSION_CODE_MINOR_MAX
        or values[2] > VERSION_CODE_PATCH_MAX
        or values[3] > VERSION_CODE_MICRO_MAX
    ):
        raise ValueError(f"semantic version segment out of range: {text!r}")
    return values


def format_version(version: tuple[int, int, int, int]) -> str:
    """Render a parsed version, omitting a zero micro segment."""
    major, minor, patch, micro = version
    if micro:
        return f"{major}.{minor}.{patch}.{micro}"
    return f"{major}.{minor}.{patch}"


def version_code(version: str) -> int:
    """Monotonic Android versionCode base (ABI suffix is added by callers).

    Accepts X.Y.Z and four-segment X.Y.Z.M (micro defaults to 0). The base code
    is major * 10_000_000 + minor * 100_000 + patch * 100 + micro, so
    three-segment releases keep micro 0 and micro releases stay distinguishable:
    0.4.12 -> 401200, 0.4.12.1 -> 401201, 0.4.12.2 -> 401202,
    0.4.13 -> 401300, 0.5.0 -> 500000, 1.0.0 -> 10000000. Every three-segment
    version is above its legacy code (0.4.12 was 103012). The maximum base is
    Int.MAX_VALUE // 10 (214,748,364) so base * 10 + abi_id (max 4) fits in a
    32-bit signed int; out-of-range segments raise ValueError instead of
    silently colliding. Keep in sync with Versions.kt in build-logic (which
    appends *10 + abiId).
    """
    major, minor, patch, micro = parse_semver(version)
    code = major * 10_000_000 + minor * 100_000 + patch * 100 + micro
    if code > MAX_BASE_VERSION_CODE:
        raise ValueError(f"versionCode base out of range for {version!r}: {code}")
    return code


def _resolve_commit(rev: str) -> str | None:
    out = run_git("rev-parse", "--verify", f"{rev}^{{commit}}", check=False)
    return out.strip() or None


def _is_ancestor(ancestor: str, descendant: str) -> bool:
    result = subprocess.run(
        ["git", "merge-base", "--is-ancestor", ancestor, descendant],
        cwd=str(ROOT),
        capture_output=True,
        text=True,
    )
    return result.returncode == 0


def parse_commits(raw: str) -> list[dict]:
    commits: list[dict] = []
    for record in raw.split("\x1e"):
        record = record.strip("\n")
        if not record:
            continue
        parts = record.split("\x1f")
        full_hash = parts[0].strip()
        subject = parts[1].strip() if len(parts) > 1 else ""
        body = parts[2].strip() if len(parts) > 2 else ""
        if not full_hash or not subject:
            continue
        commits.append(
            {"hash": full_hash, "subject": subject, "body": body}
        )
    return commits


def commit_type(subject: str) -> tuple[str | None, str | None, bool, str]:
    """Return (type, scope, breaking_bang, description)."""
    match = CONVENTIONAL_RE.match(subject.strip())
    if not match:
        return None, None, False, subject.strip()
    return (
        match.group(1).lower(),
        match.group(2),
        bool(match.group(3)),
        match.group(4).strip(),
    )


def is_release_commit(subject: str) -> bool:
    lowered = subject.strip().lower()
    return lowered.startswith("chore(release):") or lowered.startswith("chore: release")


def compute_bump(commits: list[dict]) -> int:
    """0 = none, 1 = micro, 2 = patch, 3 = minor, 4 = major."""
    level = BUMP_NONE
    for commit in commits:
        subject = commit["subject"].strip()
        if is_release_commit(subject):
            continue
        ctype, _scope, bang, _desc = commit_type(subject)
        body = commit.get("body", "") or ""
        breaking = bang or "BREAKING CHANGE:" in body or "BREAKING-CHANGE:" in body
        if breaking:
            level = max(level, BUMP_MAJOR)
        elif ctype == "feat":
            level = max(level, BUMP_PATCH)
        elif ctype in ("fix", "perf"):
            level = max(level, BUMP_MICRO)
    return level


def apply_bump(version: str, level: int) -> str:
    """Apply a bump level to a three- or four-segment version.

    0 keeps the canonical version, 1 bumps micro (0.4.12 -> 0.4.12.1,
    0.4.12.1 -> 0.4.12.2), 2 bumps patch and drops micro (0.4.12.1 -> 0.4.13),
    3 bumps minor, and 4 bumps major (or minor while major is 0, per SemVer
    0.x practice).
    """
    major, minor, patch, micro = parse_semver(version)
    if level >= BUMP_MAJOR:
        if major == 0:
            return f"0.{minor + 1}.0"
        return f"{major + 1}.0.0"
    if level == BUMP_MINOR:
        return f"{major}.{minor + 1}.0"
    if level == BUMP_PATCH:
        return f"{major}.{minor}.{patch + 1}"
    if level == BUMP_MICRO:
        return format_version((major, minor, patch, micro + 1))
    return format_version((major, minor, patch, micro))


def merged_release_tags(prefix: str = "v") -> list[str]:
    out = run_git("tag", "--merged", "HEAD", "--list", f"{prefix}*", check=False)
    tags = []
    for line in out.splitlines():
        tag = line.strip()
        if not tag.startswith(prefix):
            continue
        try:
            parse_semver(tag[len(prefix):])
        except ValueError:
            continue
        tags.append(tag)
    return tags


def _version_line(version: str) -> str:
    major, minor, _patch, _micro = parse_semver(version)
    return f"{major}.{minor}"


def latest_release_tag(prefix: str = "v", version_line: str | None = None) -> str | None:
    tags = merged_release_tags(prefix)
    if version_line:
        wanted = version_line.strip().lstrip("vV")
        tags = [tag for tag in tags if _version_line(tag[len(prefix):]) == wanted]
    if not tags:
        return None
    return max(tags, key=lambda t: parse_semver(t[len(prefix):]))


def nearest_tag(prefix: str = "v", version_line: str | None = None) -> str | None:
    args = ["describe", "--tags", "--abbrev=0"]
    if version_line:
        wanted = version_line.strip().lstrip("vV")
        args.extend(["--match", f"{prefix}{wanted}.*"])
    out = run_git(*args, check=False)
    return out.strip() or None


def _version_changes(version_file: str) -> list[dict]:
    """Return first-parent commits that actually changed VERSION, newest first.

    Whitespace-only edits and identical values are skipped. Each entry carries
    the commit hash, subject, normalized current VERSION and parent VERSION.
    """
    out = run_git(
        "log",
        "--first-parent",
        "--format=%H%x1f%s",
        "--",
        version_file,
        check=False,
    )
    changes: list[dict] = []
    for line in out.splitlines():
        commit, _sep, subject = line.partition("\x1f")
        commit = commit.strip()
        if not commit:
            continue
        current = run_git("show", f"{commit}:{version_file}", check=False).strip()
        parent = run_git("show", f"{commit}^1:{version_file}", check=False).strip()
        if current == parent:
            continue
        changes.append(
            {
                "hash": commit,
                "subject": subject.strip(),
                "version": current,
                "parent_version": parent,
            }
        )
    return changes


def version_commit_baseline(version_file: str) -> str | None:
    """Return the commit that introduced the current release line.

    Walk the first-parent VERSION history and pick the newest commit that
    established the line: a line change (including a rollback such as 0.5.1 ->
    0.4.0), a same-line downgrade, or the commit that introduced VERSION.
    Same-line version advances (release commits or hand bumps such as 0.4.0 ->
    0.4.1) are not line boundaries, so they cannot hide pending commits. A
    whitespace-only edit is not a change either.
    """
    for change in _version_changes(version_file):
        current = change["version"]
        parent = change["parent_version"]
        if not current or not parent:
            return change["hash"]
        try:
            current_version = parse_semver(current)
            parent_version = parse_semver(parent)
        except ValueError:
            return change["hash"]
        if (
            _version_line(current) != _version_line(parent)
            or current_version < parent_version
        ):
            return change["hash"]
    return None


BUMP_CEILINGS = {
    "micro": BUMP_MICRO,
    "patch": BUMP_PATCH,
    "minor": BUMP_MINOR,
    "major": BUMP_MAJOR,
}


def bump_ceiling_for(config: dict) -> int | None:
    value = config.get("bumpCeiling")
    if value is None:
        return BUMP_PATCH if config.get("versionLine") else None
    key = str(value).strip().lower()
    if key not in BUMP_CEILINGS:
        raise SystemExit(f"invalid bumpCeiling in {CONFIG_FILE}: {value!r}")
    return BUMP_CEILINGS[key]


def commits_since(base_tag: str | None) -> list[dict]:
    revision = f"{base_tag}..HEAD" if base_tag else "HEAD"
    raw = run_git("log", revision, "--no-merges", "--format=%H%x1f%s%x1f%b%x1e", check=False)
    commits = parse_commits(raw)
    return [c for c in commits if not is_release_commit(c["subject"])]


def strip_prefix(subject: str) -> str:
    _type, _scope, _bang, desc = commit_type(subject)
    return desc or subject.strip()


def extract_zh_parts(body: str) -> list[str]:
    """Extract each Chinese `ZH: ...` line/block as a separate paragraph.

    A body may contain several ZH lines and indented continuation lines. Each
    ZH line/block becomes one entry so release notes can render them as separate
    bullets instead of one long line. Continuation lines are joined with spaces
    inside their own block.
    """
    lines = (body or "").splitlines()
    parts: list[str] = []
    index = 0
    while index < len(lines):
        match = ZH_RE.match(lines[index])
        if not match:
            index += 1
            continue
        chunk = [match.group(1).strip()]
        index += 1
        bare_marker = not chunk[0]
        while index < len(lines):
            line = lines[index]
            if not line.strip() or ZH_RE.match(line) or TRAILER_RE.match(line):
                break
            if not bare_marker and line[0] not in (" ", "\t"):
                break
            chunk.append(line.strip())
            index += 1
        text = " ".join(piece for piece in chunk if piece).strip()
        if text:
            parts.append(text)
    return parts


def extract_zh(body: str) -> str | None:
    """Extract the Chinese `ZH: ...` line(s) from a commit body.

    Kept for translation-presence checks and compatibility: all ZH blocks are
    joined with a single space. Release-note rendering uses
    :func:`extract_zh_parts` so each ZH block stays its own bullet.
    """
    parts = extract_zh_parts(body)
    return " ".join(parts) if parts else None


def require_translations(
    commits: list[dict], translation_overrides: dict[str, str] | None = None
) -> None:
    overrides = translation_overrides or {}
    missing: list[dict] = []
    seen_hash: set[str] = set()
    for commit in commits:
        subject = commit["subject"].strip()
        if is_release_commit(subject) or commit["hash"] in seen_hash:
            continue
        seen_hash.add(commit["hash"])
        if not extract_zh(commit.get("body", "")) and not overrides.get(commit["hash"]):
            missing.append(commit)
    if missing:
        details = "\n".join(
            f"  - {commit['hash'][:7]} {commit['subject']}" for commit in missing
        )
        raise MissingTranslationError(
            "missing ZH: translation in commit body for:\n"
            f"{details}\n"
            "Add a 'ZH: 中文说明' line to each commit message body "
            "(continuation lines must be indented)."
        )


def group_commits(
    commits: list[dict],
    repo: str,
    translation_overrides: dict[str, str] | None = None,
) -> list[tuple[str, list[str]]]:
    require_translations(commits, translation_overrides)
    overrides = translation_overrides or {}
    grouped: dict[str, list[str]] = {heading: [] for _, heading in TYPE_GROUPS}
    grouped[OTHER_HEADING] = []
    seen_hash: set[str] = set()
    for commit in commits:
        if commit["hash"] in seen_hash:
            continue
        seen_hash.add(commit["hash"])
        subject = commit["subject"].strip()
        if is_release_commit(subject):
            continue
        ctype, _scope, _bang, _desc = commit_type(subject)
        heading = dict(TYPE_GROUPS).get(ctype or "", OTHER_HEADING)
        short = commit["hash"][:7]
        zh_parts = extract_zh_parts(commit.get("body", ""))
        if not zh_parts:
            override = overrides.get(commit["hash"])
            if override:
                zh_parts = [override]
        entry = [
            f"- {strip_prefix(subject)} ([{short}](https://github.com/{repo}/commit/{commit['hash']}))"
        ]
        # One bullet per ZH block: keeps bilingual notes readable instead of
        # squeezing every Chinese paragraph into a single line.
        entry.extend(f"  - 中文：{part}" for part in zh_parts)
        grouped[heading].append("\n".join(entry))
    order = [heading for _, heading in TYPE_GROUPS] + [OTHER_HEADING]
    return [(heading, grouped[heading]) for heading in order if grouped[heading]]


def render_release_notes(
    version: str,
    date: str,
    groups: list[tuple[str, list[str]]],
    repo: str,
) -> str:
    lines = [f"# v{version} — {date}", "", f"Repository: [{repo}](https://github.com/{repo})", ""]
    if not groups:
        lines.append(
            "No user-facing changes were recorded for this release. / "
            "本次发布未记录面向用户的变更。"
        )
        lines.append("")
    for heading, items in groups:
        lines.append(f"## {heading}")
        lines.append("")
        lines.extend(items)
        lines.append("")
    return "\n".join(lines).rstrip() + "\n"


def render_changelog_section(version: str, date: str, groups: list[tuple[str, list[str]]]) -> str:
    lines = [f"## [{version}] - {date}", ""]
    if not groups:
        lines.append("- No user-facing changes. / 无面向用户的变更。")
        lines.append("")
    for heading, items in groups:
        lines.append(f"### {heading}")
        lines.append("")
        lines.extend(items)
        lines.append("")
    return "\n".join(lines).rstrip() + "\n"


def insert_changelog(text: str, section: str, version: str) -> str:
    # Replace an existing section for this version (idempotent re-runs).
    existing = re.compile(
        rf"^## \[{re.escape(version)}\][^\n]*\n.*?(?=^## \[|\Z)",
        re.MULTILINE | re.DOTALL,
    )
    text = existing.sub("", text).rstrip() + "\n"
    marker = "## [Unreleased]"
    idx = text.find(marker)
    if idx >= 0:
        line_end = text.find("\n", idx)
        if line_end < 0:
            return text.rstrip() + "\n\n" + section
        return text[: line_end + 1].rstrip() + "\n\n" + section + "\n" + text[line_end + 1 :].lstrip("\n")
    # No Unreleased marker: insert after the first heading block.
    first_section = re.search(r"^## \[", text, re.MULTILINE)
    if first_section:
        return text[: first_section.start()].rstrip() + "\n\n" + section + "\n" + text[first_section.start() :].lstrip("\n")
    return text.rstrip() + "\n\n" + section


def update_plugin_build(text: str, version: str) -> str:
    updated = re.sub(r"versionCode\s*=\s*\d+", f"versionCode = {version_code(version)}", text, count=1)
    updated = re.sub(r'versionName\s*=\s*"[^"]+"', f'versionName = "{version}"', updated, count=1)
    return updated


def read_version(path: Path) -> str:
    if not path.is_file():
        return ""
    return path.read_text(encoding="utf-8").strip()


def set_github_output(**values: str) -> None:
    target = os.environ.get("GITHUB_OUTPUT")
    if not target:
        return
    with open(target, "a", encoding="utf-8") as f:
        for key, value in values.items():
            f.write(f"{key}={value}\n")


def plan(config: dict, date: str) -> dict | None:
    current = read_version(ROOT / config["versionFile"])
    if current and not SEMVER_RE.match(current):
        raise SystemExit(f"invalid {config['versionFile']} contents: {current!r}")
    prefix = config.get("tagPrefix", "v")
    version_line = config.get("versionLine")
    wanted = version_line.strip().lstrip("vV") if version_line else None
    repo = config["repository"]
    if version_line:
        if not current:
            raise SystemExit(
                f"{config['versionFile']} is required when versionLine is configured"
            )
        if _version_line(current) != wanted:
            raise SystemExit(
                f"{config['versionFile']} {current!r} is outside versionLine {version_line!r}"
            )

    release_tag = latest_release_tag(prefix, version_line)
    preserve_notes_path: Path | None = None
    if version_line:
        baseline = version_commit_baseline(config["versionFile"])
        if not baseline:
            raise SystemExit(
                f"cannot determine the commit that introduced versionLine {version_line!r}"
            )
        effective_base = baseline
        if release_tag:
            tag_commit = _resolve_commit(f"refs/tags/{release_tag}")
            if tag_commit:
                if tag_commit == baseline:
                    effective_base = tag_commit
                elif _is_ancestor(tag_commit, baseline):
                    # A line reset (for example a rollback) landed after the
                    # tag: start at that reset instead of pulling pre-reset
                    # history into the release notes.
                    effective_base = baseline
                else:
                    effective_base = tag_commit

        version_changes = _version_changes(config["versionFile"])
        last_change = version_changes[0] if version_changes else None
        pending_after_release = False
        current_ahead = bool(
            current
            and (
                not release_tag
                or parse_semver(current) > parse_semver(release_tag[len(prefix):])
            )
        )
        if (
            last_change
            and last_change["hash"] != effective_base
            and current_ahead
        ):
            same_line_advance = False
            try:
                if last_change["parent_version"]:
                    same_line_advance = (
                        _version_line(last_change["version"])
                        == _version_line(last_change["parent_version"])
                        and parse_semver(last_change["version"])
                        > parse_semver(last_change["parent_version"])
                    )
            except ValueError:
                same_line_advance = False
            if (
                same_line_advance
                and _version_line(last_change["version"]) == wanted
            ):
                previous_base = effective_base
                if len(version_changes) > 1:
                    previous_change = version_changes[1]["hash"]
                    if (
                        previous_change != effective_base
                        and _is_ancestor(effective_base, previous_change)
                    ):
                        previous_base = previous_change
                if is_release_commit(last_change["subject"]):
                    after = commits_since(last_change["hash"])
                    if after:
                        # New work landed after a release commit whose tag
                        # never made it out: release that work as the next
                        # version instead of re-validating released history.
                        effective_base = last_change["hash"]
                        pending_after_release = True
                    else:
                        notes_candidate = (
                            ROOT
                            / config.get("releasesDir", "docs/releases")
                            / f"v{current}.md"
                        )
                        if notes_candidate.is_file():
                            # Tag push failed after the release commit: reuse
                            # the tracked notes instead of regenerating them
                            # from older commits that predate bilingual notes.
                            preserve_notes_path = notes_candidate
                        else:
                            effective_base = previous_base
                else:
                    # Manual VERSION bump: only pending commits after the
                    # previous version boundary belong to this release.
                    effective_base = previous_base

        commits = commits_since(effective_base)
        # A hand VERSION bump (chore) is release housekeeping, not a
        # user-facing entry and not something that needs a ZH: line.
        housekeeping_hashes = {
            change["hash"]
            for change in version_changes
            if commit_type(change["subject"])[0] == "chore"
        }
        commits = [c for c in commits if c["hash"] not in housekeeping_hashes]
        bump = compute_bump(commits)
        ceiling = bump_ceiling_for(config)
        if ceiling is not None:
            bump = min(bump, ceiling)

        if preserve_notes_path is not None:
            base_tag = release_tag
            commits = []
            new_version = current
            bump = 0
            reason = (
                f"preserve existing release notes for untagged "
                f"{config['versionFile']} {current}"
            )
        elif release_tag:
            base_tag = release_tag
            base_version = release_tag[len(prefix):]
            if pending_after_release:
                if bump == 0:
                    print(
                        f"no release: no feat/fix/breaking commits after "
                        f"untagged release commit for {current}"
                    )
                    return None
                while (
                    bump > 1
                    and _version_line(apply_bump(current, bump)) != wanted
                ):
                    bump -= 1
                new_version = apply_bump(current, bump)
                reason = (
                    f"{config['versionFile']} {current} + "
                    f"{BUMP_NAMES[bump]} after "
                    f"untagged release commit (base {base_tag})"
                )
            elif current and parse_semver(current) > parse_semver(base_version):
                # VERSION is already ahead of the latest tag: a release
                # commit exists but its tag push failed, or VERSION was bumped
                # by hand. Publish pending commits under that version instead
                # of dropping them because the baseline moved.
                if not commits:
                    print(
                        f"no release: {config['versionFile']} {current} is ahead of "
                        f"{base_tag} but there are no commits to publish"
                    )
                    return None
                new_version = current
                bump = bump or 1
                reason = (
                    f"pending {config['versionFile']} {current} ahead of "
                    f"{base_tag} (untagged release)"
                )
            else:
                if bump == 0:
                    print(
                        f"no release: no feat/fix/breaking commits since {effective_base}"
                    )
                    return None
                while bump > 1 and _version_line(apply_bump(base_version, bump)) != wanted:
                    bump -= 1
                computed = apply_bump(base_version, bump)
                new_version = max(current, computed, key=parse_semver)
                reason = f"{base_tag} + {BUMP_NAMES[bump]}"
        else:
            base_tag = None
            # A release line with no prior tag starts at the current VERSION;
            # do not scan unrelated history from other lines.
            if bump == 0:
                print(
                    f"no release: no feat/fix/breaking commits since {effective_base}"
                )
                return None
            new_version = current
            reason = f"first release on {version_line} line (base {effective_base})"
        if _version_line(new_version) != wanted:
            raise SystemExit(
                f"planned version {new_version} is outside versionLine {version_line!r}; "
                f"check {config['versionFile']!r} and release-config.json"
            )
    elif release_tag:
        base_tag = release_tag
        base_version = release_tag[len(prefix):]
        commits = commits_since(base_tag)
        bump = compute_bump(commits)
        if bump == 0:
            print(f"no release: no feat/fix/breaking commits since {base_tag}")
            return None
        computed = apply_bump(base_version, bump)
        new_version = current if current and parse_semver(current) > parse_semver(computed) else computed
        reason = f"{base_tag} + {BUMP_NAMES[bump]}"
    else:
        base_tag = nearest_tag(prefix)
        commits = commits_since(base_tag)
        bump = compute_bump(commits)
        if bump == 0:
            print(f"no release: no feat/fix/breaking commits since {base_tag or 'repository start'}")
            return None
        new_version = current
        if not new_version:
            raise SystemExit(
                f"{config['versionFile']} is required for the first release (base tag: {base_tag or 'none'})"
            )
        reason = f"first release (base {base_tag or 'none'})"

    release_version = new_version
    if preserve_notes_path is not None:
        groups: list[tuple[str, list[str]]] = []
        notes = preserve_notes_path.read_text(encoding="utf-8")
        section = ""
    else:
        try:
            groups = group_commits(
                commits, repo, config.get("translationOverrides")
            )
        except MissingTranslationError as exc:
            raise SystemExit(
                f"cannot plan release {prefix}{release_version}: {exc}"
            ) from exc
        notes = render_release_notes(release_version, date, groups, repo)
        section = render_changelog_section(release_version, date, groups)
    result = {
        "version": release_version,
        "tag": prefix + release_version,
        "date": date,
        "base_tag": base_tag,
        "bump": bump,
        "reason": reason,
        "groups": groups,
        "notes": notes,
        "section": section,
        "commits": commits,
        "repo": repo,
    }
    if preserve_notes_path is not None:
        result["preserve_existing"] = True
    return result


def apply_plan(config: dict, result: dict) -> None:
    if result.get("preserve_existing"):
        return
    root = ROOT
    (root / config["versionFile"]).write_text(result["version"] + "\n", encoding="utf-8")

    changelog_path = root / config["changelogFile"]
    old_changelog = changelog_path.read_text(encoding="utf-8") if changelog_path.is_file() else "# Changelog\n\n"
    changelog_path.write_text(
        insert_changelog(old_changelog, result["section"], result["version"]),
        encoding="utf-8",
    )

    releases_dir = root / config.get("releasesDir", "docs/releases")
    releases_dir.mkdir(parents=True, exist_ok=True)
    (releases_dir / f"v{result['version']}.md").write_text(result["notes"], encoding="utf-8")

    build_file = config.get("buildFile")
    if build_file:
        build_path = root / build_file
        if not build_path.is_file():
            raise SystemExit(f"configured buildFile does not exist: {build_file}")
        build_path.write_text(
            update_plugin_build(build_path.read_text(encoding="utf-8"), result["version"]),
            encoding="utf-8",
        )


def verify_manual_release(config: dict, requested: str) -> dict:
    """Validate a manual re-release without moving tags or committing.

    A manual re-release may only rebuild an existing release from its tagged
    commit: VERSION must match the requested version and tag `vVERSION` must
    already exist and point at HEAD. This prevents attaching HEAD artifacts to
    an old tag or force-overwriting tags.
    """
    version = requested.strip().lstrip("vV")
    try:
        parse_semver(version)
    except ValueError as exc:
        raise SystemExit(f"invalid manual release version: {requested!r}") from exc
    prefix = config.get("tagPrefix", "v")
    version_line = config.get("versionLine")
    if version_line:
        wanted = version_line.strip().lstrip("vV")
        if _version_line(version) != wanted:
            raise SystemExit(
                f"manual release version {version} is outside versionLine {version_line!r}"
            )
    current = read_version(ROOT / config["versionFile"])
    if current != version:
        raise SystemExit(
            f"manual re-release {version} does not match {config['versionFile']} "
            f"{current!r}; check out the release commit/tag instead of building "
            "the current HEAD"
        )
    tag = prefix + version
    tag_commit = _resolve_commit(f"refs/tags/{tag}")
    if not tag_commit:
        raise SystemExit(
            f"manual re-release requires an existing tag {tag}; "
            "refusing to create it from HEAD"
        )
    head = run_git("rev-parse", "HEAD")
    if tag_commit != head:
        raise SystemExit(
            f"manual re-release must build from tag {tag} ({tag_commit[:7]}); "
            f"checked-out HEAD is {head[:7]}"
        )
    notes_path = ROOT / config.get("releasesDir", "docs/releases") / f"v{version}.md"
    notes = notes_path.read_text(encoding="utf-8") if notes_path.is_file() else ""
    return {
        "version": version,
        "tag": tag,
        "date": _dt.date.today().isoformat(),
        "base_tag": tag,
        "bump": "manual",
        "mode": "manual",
        "reason": f"manual re-release of tag {tag}",
        "groups": [],
        "notes": notes,
        "section": "",
        "commits": [],
        "repo": config["repository"],
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dry-run", action="store_true", help="print the plan without writing files")
    parser.add_argument(
        "--manual-release-version",
        metavar="VERSION",
        help=(
            "re-release an existing tag from the checked-out tagged commit; "
            "requires VERSION and tag vVERSION to match HEAD"
        ),
    )
    args = parser.parse_args(argv)

    config = load_config()
    if args.manual_release_version:
        result = verify_manual_release(config, args.manual_release_version)
        print(f"manual re-release {result['tag']} ({result['reason']})")
        if args.dry_run:
            print(result["notes"])
            return 0
        set_github_output(
            released="true",
            version=result["version"],
            tag=result["tag"],
            bump="manual",
            mode="manual",
        )
        return 0

    date = _dt.date.today().isoformat()
    result = plan(config, date)
    if result is None:
        set_github_output(released="false")
        return 0

    print(
        f"release {result['tag']} ({result['reason']}): "
        f"{len(result['commits'])} commit(s), {len(result['groups'])} group(s)"
    )
    if args.dry_run:
        print(result["notes"])
        return 0

    apply_plan(config, result)
    set_github_output(
        released="true",
        version=result["version"],
        tag=result["tag"],
        bump=result["bump"],
        mode="auto",
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
