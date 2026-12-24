/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.im

import org.fcitx.fcitx5.android.core.RawConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PinyinFuzzyPresetsTest {

    private val fixtureJson = """
        {
          "schema_version": 1,
          "preset_keys": ["L_N", "F_H", "C_CH", "S_SH", "Z_ZH", "AN_ANG", "EN_ENG",
            "IN_ING", "IAN_IANG", "UAN_UANG"],
          "presets": [
            {
              "id": "chuanyu",
              "label": "fuzzy_preset_chuanyu",
              "flags": {"Z_ZH": true, "C_CH": true, "S_SH": true, "L_N": true, "F_H": true,
                "EN_ENG": true, "IN_ING": true}
            },
            {
              "id": "lianghu",
              "label": "fuzzy_preset_lianghu",
              "flags": {"L_N": true, "EN_ENG": true, "IN_ING": true}
            },
            {
              "id": "jiangzhehu",
              "label": "fuzzy_preset_jiangzhehu",
              "flags": {"Z_ZH": true, "C_CH": true, "S_SH": true, "AN_ANG": true,
                "EN_ENG": true, "IN_ING": true}
            },
            {
              "id": "mintai",
              "label": "fuzzy_preset_mintai",
              "flags": {"Z_ZH": true, "C_CH": true, "S_SH": true, "F_H": true,
                "EN_ENG": true, "IN_ING": true}
            },
            {
              "id": "guangdong",
              "label": "fuzzy_preset_guangdong",
              "flags": {"Z_ZH": true, "C_CH": true, "S_SH": true, "L_N": true,
                "EN_ENG": true, "IN_ING": true}
            }
          ]
        }
    """.trimIndent()

    private fun fuzzyOf(vararg entries: Pair<String, String>): RawConfig =
        RawConfig("Fuzzy", entries.map { RawConfig(it.first, it.second) }.toTypedArray())

    private fun smallJson(
        presets: String,
        keys: String = PRESET_KEYS_JSON,
        schemaVersion: Int = 1
    ): String = """
        {
          "schema_version": $schemaVersion,
          "preset_keys": [$keys],
          "presets": [$presets]
        }
    """.trimIndent()

    @Test
    fun fuzzySectionRequiresNameAndPresetKeys() {
        assertTrue(PinyinFuzzyPresets.isFuzzySection("Fuzzy", listOf("V_U", "AN_ANG")))
        assertFalse(PinyinFuzzyPresets.isFuzzySection("Fuzzy", listOf("V_U", "L_R")))
        assertFalse(PinyinFuzzyPresets.isFuzzySection("Other", listOf("AN_ANG")))
    }

    @Test
    fun parsePresetsReadsIdsLabelsAndNormalizesFlags() {
        val presets = PinyinFuzzyPresets.parsePresets(fixtureJson)

        assertEquals(
            listOf("chuanyu", "lianghu", "jiangzhehu", "mintai", "guangdong"),
            presets.map { it.id }
        )
        assertEquals("fuzzy_preset_chuanyu", presets.first().label)
        assertTrue(presets.all { it.label.isNotBlank() })

        val lianghu = presets.first { it.id == "lianghu" }
        assertEquals(PinyinFuzzyPresets.PRESET_KEYS.toSet(), lianghu.flags.keys)
        assertEquals(listOf("L_N", "EN_ENG", "IN_ING"), lianghu.enabledFlags)
        assertTrue(lianghu.flags.getValue("L_N"))
        assertFalse(lianghu.flags.getValue("F_H"))
        assertFalse(lianghu.flags.getValue("IAN_IANG"))
        assertFalse(lianghu.flags.getValue("UAN_UANG"))
    }

    @Test
    fun parsePresetsRejectsInvalidTables() {
        val validPreset = """{"id": "a", "label": "l_a", "flags": {"L_N": true}}"""

        assertThrows(IllegalArgumentException::class.java) {
            PinyinFuzzyPresets.parsePresets(
                smallJson("""$validPreset, {"id": "a", "label": "l_b", "flags": {"F_H": true}}""")
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PinyinFuzzyPresets.parsePresets(
                smallJson("""{"id": "a", "label": "l_a", "flags": {"L_R": true}}""")
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PinyinFuzzyPresets.parsePresets(
                smallJson("""{"id": "a", "label": " ", "flags": {"L_N": true}}""")
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PinyinFuzzyPresets.parsePresets(
                smallJson("""{"id": "a", "label": "l_a", "flags": {"L_N": "yes"}}""")
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PinyinFuzzyPresets.parsePresets(smallJson(validPreset, schemaVersion = 2))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PinyinFuzzyPresets.parsePresets(
                smallJson(validPreset, keys = "\"L_N\"")
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PinyinFuzzyPresets.parsePresets(smallJson(""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PinyinFuzzyPresets.parsePresets(
                smallJson("""{"id": "custom", "label": "l_a", "flags": {"L_N": true}}""")
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            PinyinFuzzyPresets.parsePresets(
                smallJson("""{"id": "a", "label": "l_a", "flags": {"L_N": false}}""")
            )
        }
    }

    @Test
    fun applyPresetWritesAllRegionalKeysAndKeepsUnrelatedOptions() {
        val presets = PinyinFuzzyPresets.parsePresets(fixtureJson)
        val fuzzy = fuzzyOf(
            "L_R" to "True",
            "U_OU" to "True",
            "V_U" to "True",
            "VE_UE" to "True",
            "NG_GN" to "False",
            "LowerCaseMatchLetter" to "True",
            "Inner" to "True",
            "InnerShort" to "False",
            "Correction" to "Qwerty",
            "PartialFinal" to "True",
            "PartialSp" to "False",
            // Residue from another preset plus one key missing from this old config.
            "Z_ZH" to "True",
            "C_CH" to "True",
            "S_SH" to "True",
            "AN_ANG" to "True"
        )

        val enabled = PinyinFuzzyPresets.applyPreset(fuzzy, presets.first { it.id == "lianghu" })

        assertEquals(listOf("L_N", "EN_ENG", "IN_ING"), enabled)
        PinyinFuzzyPresets.PRESET_KEYS.forEach { key ->
            val expected = if (key in enabled) "True" else "False"
            assertEquals("flag $key", expected, fuzzy.findByName(key)?.value)
        }
        assertEquals("True", fuzzy["L_R"].value)
        assertEquals("True", fuzzy["U_OU"].value)
        assertEquals("True", fuzzy["V_U"].value)
        assertEquals("True", fuzzy["VE_UE"].value)
        assertEquals("False", fuzzy["NG_GN"].value)
        assertEquals("True", fuzzy["LowerCaseMatchLetter"].value)
        assertEquals("True", fuzzy["Inner"].value)
        assertEquals("False", fuzzy["InnerShort"].value)
        assertEquals("Qwerty", fuzzy["Correction"].value)
        assertEquals("True", fuzzy["PartialFinal"].value)
        assertEquals("False", fuzzy["PartialSp"].value)
    }

    @Test
    fun everyPresetRoundTripsThroughApplyAndDetect() {
        val presets = PinyinFuzzyPresets.parsePresets(fixtureJson)
        assertEquals(5, presets.size)

        presets.forEach { preset ->
            val fuzzy = fuzzyOf("L_R" to "True", "U_OU" to "True")
            assertEquals(preset.enabledFlags, PinyinFuzzyPresets.applyPreset(fuzzy, preset))
            assertEquals(preset.id, PinyinFuzzyPresets.detectPreset(fuzzy, presets)?.id)
            assertEquals("True", fuzzy["L_R"].value)
            assertEquals("True", fuzzy["U_OU"].value)
        }
    }

    @Test
    fun detectPresetMatchesOnlyRegionalKeys() {
        val presets = PinyinFuzzyPresets.parsePresets(fixtureJson)
        val fuzzy = fuzzyOf()
        PinyinFuzzyPresets.applyPreset(fuzzy, presets.first { it.id == "guangdong" })

        // Unrelated options never participate in detection.
        fuzzy.getOrCreate("L_R").value = "True"
        fuzzy.getOrCreate("U_OU").value = "True"
        fuzzy.getOrCreate("V_U").value = "True"
        fuzzy.getOrCreate("VE_UE").value = "True"
        fuzzy.getOrCreate("TypoCorrection").value = "False"
        assertEquals("guangdong", PinyinFuzzyPresets.detectPreset(fuzzy, presets)?.id)

        // Manually toggling any regional key results in a custom configuration.
        fuzzy.getOrCreate("Z_ZH").value = "False"
        assertNull(PinyinFuzzyPresets.detectPreset(fuzzy, presets))
    }

    @Test
    fun detectPresetHandlesMissingAndOldConfig() {
        val presets = PinyinFuzzyPresets.parsePresets(fixtureJson)

        assertNull(PinyinFuzzyPresets.detectPreset(null, presets))
        assertNull(PinyinFuzzyPresets.detectPreset(fuzzyOf(), presets))

        // Defaults plus unrelated options enabled -> custom, not a preset.
        val defaultWithUnrelated = fuzzyOf(
            "L_R" to "True",
            "U_OU" to "True",
            "V_U" to "True",
            "VE_UE" to "True"
        )
        assertNull(PinyinFuzzyPresets.detectPreset(defaultWithUnrelated, presets))

        // Old config that only stores the enabled regional keys matches the preset.
        val oldConfig = fuzzyOf(
            "L_N" to "True",
            "EN_ENG" to "True",
            "IN_ING" to "True",
            "L_R" to "True"
        )
        assertEquals("lianghu", PinyinFuzzyPresets.detectPreset(oldConfig, presets)?.id)
    }

    @Test
    fun clearRegionalFuzzyTurnsOffOnlyPresetKeys() {
        val fuzzy = fuzzyOf(
            "Z_ZH" to "True",
            "AN_ANG" to "True",
            "L_N" to "True",
            "EN_ENG" to "True",
            "L_R" to "True",
            "U_OU" to "True",
            "V_U" to "True"
        )

        val cleared = PinyinFuzzyPresets.clearRegionalFuzzy(fuzzy)

        assertEquals(listOf("L_N", "Z_ZH", "AN_ANG", "EN_ENG"), cleared)
        PinyinFuzzyPresets.PRESET_KEYS.forEach { key ->
            assertEquals("flag $key", "False", fuzzy.findByName(key)?.value)
        }
        assertEquals("True", fuzzy["L_R"].value)
        assertEquals("True", fuzzy["U_OU"].value)
        assertEquals("True", fuzzy["V_U"].value)
        assertTrue(PinyinFuzzyPresets.clearRegionalFuzzy(fuzzy).isEmpty())
    }

    @Test
    fun applyAndClearAreSafeWithoutFuzzySection() {
        val presets = PinyinFuzzyPresets.parsePresets(fixtureJson)
        val preset = presets.first()

        assertTrue(PinyinFuzzyPresets.applyPreset(null, preset).isEmpty())
        assertTrue(PinyinFuzzyPresets.clearRegionalFuzzy(null).isEmpty())
        assertNull(PinyinFuzzyPresets.detectPreset(null, presets))
    }

    private companion object {
        const val PRESET_KEYS_JSON =
            "\"L_N\", \"F_H\", \"C_CH\", \"S_SH\", \"Z_ZH\", \"AN_ANG\", \"EN_ENG\", " +
                "\"IN_ING\", \"IAN_IANG\", \"UAN_UANG\""
    }
}
