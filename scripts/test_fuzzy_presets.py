#!/usr/bin/env python3
"""Validation tests for the fuzzy pinyin preset data table.

The JSON table is the single source of truth for the Android preset UI and the
host benchmark. These tests are pure Python (stdlib only): they read the tracked
files directly instead of relying on Android resource compilation.
"""

from __future__ import annotations

import json
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
PRESETS_JSON = REPO_ROOT / "app/src/main/res/raw/pinyin_fuzzy_presets.json"
KOTLIN_PRESETS = (
    REPO_ROOT
    / "app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/im/PinyinFuzzyPresets.kt"
)
STRINGS_FILES = (
    REPO_ROOT / "app/src/main/res/values/strings.xml",
    REPO_ROOT / "app/src/main/res/values-zh-rCN/strings.xml",
)
KEEP_XML = REPO_ROOT / "app/src/main/res/raw/keep.xml"

# Keep in sync with PinyinFuzzyPresets.PRESET_KEYS.
PRESET_KEYS = [
    "L_N",
    "F_H",
    "C_CH",
    "S_SH",
    "Z_ZH",
    "AN_ANG",
    "EN_ENG",
    "IN_ING",
    "IAN_IANG",
    "UAN_UANG",
]

# Initial regional mappings approved for M1.1. Enabled keys not listed here are
# false; non-PRESET_KEYS (L_R/U_OU/V_U/...) are deliberately absent.
EXPECTED_PRESETS = {
    "chuanyu": {"Z_ZH", "C_CH", "S_SH", "L_N", "F_H", "EN_ENG", "IN_ING"},
    "lianghu": {"L_N", "EN_ENG", "IN_ING"},
    "jiangzhehu": {"Z_ZH", "C_CH", "S_SH", "AN_ANG", "EN_ENG", "IN_ING"},
    "mintai": {"Z_ZH", "C_CH", "S_SH", "F_H", "EN_ENG", "IN_ING"},
    "guangdong": {"Z_ZH", "C_CH", "S_SH", "L_N", "EN_ENG", "IN_ING"},
}

UI_STRINGS = {
    "fuzzy_preset_title",
    "fuzzy_preset_custom",
    "fuzzy_preset_summary",
    "fuzzy_preset_clear_title",
    "fuzzy_preset_clear_summary",
    "fuzzy_preset_cleared",
}


def load_presets() -> dict:
    return json.loads(PRESETS_JSON.read_text(encoding="utf-8"))


def read_strings(path: Path) -> dict[str, str]:
    root = ET.parse(path).getroot()
    strings: dict[str, str] = {}
    for element in root.findall("string"):
        name = element.attrib.get("name")
        if name:
            strings[name] = element.text or ""
    return strings


class FuzzyPresetsDataTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.data = load_presets()
        cls.presets = cls.data["presets"]
        cls.presets_by_id = {preset["id"]: preset for preset in cls.presets}
        cls.strings = {path.parent.name: read_strings(path) for path in STRINGS_FILES}

    def test_schema_version_and_key_contract(self) -> None:
        self.assertEqual(1, self.data.get("schema_version"))
        self.assertEqual(PRESET_KEYS, self.data.get("preset_keys"))
        self.assertIsInstance(self.presets, list)
        self.assertTrue(self.presets)

    def test_preset_ids_and_flags(self) -> None:
        ids = [preset["id"] for preset in self.presets]
        self.assertEqual(len(ids), len(set(ids)), f"duplicate preset ids: {ids}")
        self.assertEqual(set(EXPECTED_PRESETS), set(self.presets_by_id))

        for preset in self.presets:
            preset_id = preset["id"]
            self.assertRegex(preset_id, r"^[a-z][a-z0-9_]*$")
            self.assertTrue(preset["label"].strip(), f"{preset_id}: empty label key")
            flags = preset["flags"]
            self.assertIsInstance(flags, dict, f"{preset_id}: flags must be an object")
            self.assertTrue(flags, f"{preset_id}: flags must enable at least one switch")
            unknown = set(flags) - set(PRESET_KEYS)
            self.assertFalse(unknown, f"{preset_id}: unknown flags {sorted(unknown)}")
            self.assertTrue(
                all(isinstance(value, bool) for value in flags.values()),
                f"{preset_id}: flag values must be booleans",
            )

        for preset_id, expected in EXPECTED_PRESETS.items():
            flags = self.presets_by_id[preset_id]["flags"]
            enabled = {key for key, value in flags.items() if value}
            self.assertEqual(expected, enabled, f"{preset_id}: mapping drifted")
            self.assertNotIn("IAN_IANG", enabled)
            self.assertNotIn("UAN_UANG", enabled)

    def test_labels_resolve_to_android_strings(self) -> None:
        labels = [preset["label"] for preset in self.presets]
        self.assertEqual(len(labels), len(set(labels)))

        for locale, strings in self.strings.items():
            for key in sorted(UI_STRINGS):
                self.assertIn(key, strings, f"{key} missing from {locale}/strings.xml")
                self.assertTrue(strings[key].strip(), f"{key} is empty in {locale}/strings.xml")
            for label in labels:
                self.assertIn(label, strings, f"{label} missing from {locale}/strings.xml")
                self.assertTrue(strings[label].strip(), f"{label} is empty in {locale}/strings.xml")
            self.assertIn("%1$s", strings["fuzzy_preset_summary"])

    def test_preset_labels_are_kept_by_resource_shrinker(self) -> None:
        root = ET.parse(KEEP_XML).getroot()
        keep = root.attrib.get("{http://schemas.android.com/tools}keep", "")
        kept_patterns = {item.strip() for item in keep.split(",") if item.strip()}
        self.assertIn("@string/fuzzy_preset_*", kept_patterns)
        for preset in self.presets:
            self.assertTrue(
                preset["label"].startswith("fuzzy_preset_"),
                f"{preset['id']}: label {preset['label']} not covered by keep.xml",
            )

    def test_kotlin_preset_keys_match_data_table(self) -> None:
        source = KOTLIN_PRESETS.read_text(encoding="utf-8")
        match = re.search(
            r"val\s+PRESET_KEYS\s*:\s*List<String>\s*=\s*listOf\((.*?)\)",
            source,
            re.S,
        )
        self.assertIsNotNone(match, "PinyinFuzzyPresets.PRESET_KEYS declaration not found")
        assert match is not None
        kotlin_keys = re.findall(r'"([A-Z0-9_]+)"', match.group(1))
        self.assertEqual(PRESET_KEYS, kotlin_keys)


if __name__ == "__main__":
    unittest.main()
