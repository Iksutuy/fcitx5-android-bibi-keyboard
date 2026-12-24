/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.im

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.fcitx.fcitx5.android.core.RawConfig

/**
 * Regional fuzzy pinyin presets backed by `res/raw/pinyin_fuzzy_presets.json`.
 *
 * The functions here are pure (no Android resource or logging dependencies) so
 * the mapping and config-rewrite rules can be covered by JVM unit tests.
 * All writes are restricted to [PRESET_KEYS]; unrelated options such as
 * `L_R`, `U_OU`, `V_U`, `VE_UE` or `TypoCorrection` are never touched.
 */
object PinyinFuzzyPresets {
    const val SCHEMA_VERSION = 1
    const val SECTION_NAME = "Fuzzy"
    const val CUSTOM_ID = "custom"

    val PRESET_KEYS: List<String> = listOf(
        "L_N",
        "F_H",
        "C_CH",
        "S_SH",
        "Z_ZH",
        "AN_ANG",
        "EN_ENG",
        "IN_ING",
        "IAN_IANG",
        "UAN_UANG"
    )

    val PRESET_KEY_SET: Set<String> = PRESET_KEYS.toSet()

    /**
     * @property id stable preset identifier, also used by script tooling
     * @property label Android string resource name for the display label
     * @property flags normalized map containing every key in [PRESET_KEYS]
     */
    data class Preset(
        val id: String,
        val label: String,
        val flags: Map<String, Boolean>
    ) {
        val enabledFlags: List<String>
            get() = PinyinFuzzyPresets.PRESET_KEYS.filter { flags[it] == true }
    }

    @Serializable
    private data class PresetFile(
        @SerialName("schema_version")
        val schemaVersion: Int,
        @SerialName("preset_keys")
        val presetKeys: List<String>,
        val presets: List<PresetDef>
    )

    @Serializable
    private data class PresetDef(
        val id: String,
        val label: String,
        val flags: Map<String, Boolean>
    )

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Whether a custom config section is the pinyin `Fuzzy` section that
     * exposes regional fuzzy options. Uses section name and keys, never the
     * input method's `uniqueName`.
     */
    fun isFuzzySection(sectionName: String, optionNames: Collection<String>): Boolean =
        sectionName == SECTION_NAME && optionNames.any { it in PRESET_KEY_SET }

    /**
     * Parse and validate the preset table. Missing flags default to `false`.
     *
     * @throws IllegalArgumentException if the JSON is malformed, the schema is
     * unsupported, preset keys do not match [PRESET_KEYS], ids are duplicated or
     * labels/flags are invalid.
     */
    fun parsePresets(jsonText: String): List<Preset> {
        val file = try {
            json.decodeFromString<PresetFile>(jsonText)
        } catch (e: SerializationException) {
            throw IllegalArgumentException("Invalid fuzzy presets JSON", e)
        }
        require(file.schemaVersion == SCHEMA_VERSION) {
            "Unsupported fuzzy presets schema_version=${file.schemaVersion}"
        }
        require(file.presetKeys == PRESET_KEYS) {
            "fuzzy presets preset_keys must match ${PRESET_KEYS}"
        }
        require(file.presets.isNotEmpty()) { "fuzzy presets must not be empty" }

        val seenIds = HashSet<String>()
        return file.presets.map { preset ->
            require(preset.id.isNotBlank()) { "fuzzy preset id must not be blank" }
            require(preset.id != CUSTOM_ID) { "fuzzy preset id must not be '${CUSTOM_ID}'" }
            require(seenIds.add(preset.id)) { "Duplicate fuzzy preset id: ${preset.id}" }
            require(preset.label.isNotBlank()) {
                "Fuzzy preset ${preset.id} must have a label string resource name"
            }
            val unknown = preset.flags.keys - PRESET_KEY_SET
            require(unknown.isEmpty()) {
                "Fuzzy preset ${preset.id} has unknown flags: ${unknown.sorted()}"
            }
            val normalized = PRESET_KEYS.associateWith { key -> preset.flags[key] ?: false }
            require(normalized.values.any { it }) {
                "Fuzzy preset ${preset.id} must enable at least one PRESET_KEY"
            }
            Preset(preset.id, preset.label, normalized)
        }
    }

    /**
     * Write every key in [PRESET_KEYS] to the explicit value from [preset],
     * creating missing options for old configs. Other keys are untouched.
     *
     * @param fuzzyConfig the `Fuzzy` config section; `null` means the section is
     * absent, in which case nothing is written.
     * @return enabled regional flags after applying the preset
     */
    fun applyPreset(fuzzyConfig: RawConfig?, preset: Preset): List<String> {
        if (fuzzyConfig == null) return emptyList()
        PRESET_KEYS.forEach { key ->
            fuzzyConfig.getOrCreate(key).value = if (preset.flags[key] == true) "True" else "False"
        }
        return preset.enabledFlags
    }

    /**
     * Detect the preset whose regional flags match the current config exactly.
     * Only [PRESET_KEYS] participate; missing options count as `false`.
     *
     * @return the matching preset, or `null` for default/custom/missing configs
     */
    fun detectPreset(fuzzyConfig: RawConfig?, presets: List<Preset>): Preset? {
        if (fuzzyConfig == null) return null
        return presets.firstOrNull { preset ->
            PRESET_KEYS.all { key ->
                isEnabled(fuzzyConfig.findByName(key)) == (preset.flags[key] == true)
            }
        }
    }

    /**
     * Turn off all regional fuzzy flags, leaving unrelated options untouched.
     *
     * @param fuzzyConfig the `Fuzzy` config section; `null` is a no-op
     * @return regional keys that were enabled before clearing
     */
    fun clearRegionalFuzzy(fuzzyConfig: RawConfig?): List<String> {
        if (fuzzyConfig == null) return emptyList()
        val cleared = PRESET_KEYS.filter { key -> isEnabled(fuzzyConfig.findByName(key)) }
        PRESET_KEYS.forEach { key ->
            fuzzyConfig.getOrCreate(key).value = "False"
        }
        return cleared
    }

    private fun isEnabled(config: RawConfig?): Boolean =
        config?.value?.equals("True", ignoreCase = true) == true
}
