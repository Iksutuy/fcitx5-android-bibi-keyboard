/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.im

import android.content.Context
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.Preference.SummaryProvider
import androidx.preference.PreferenceScreen
import androidx.preference.TwoStatePreference
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.RawConfig
import org.fcitx.fcitx5.android.ui.main.settings.PreferenceScreenHook
import org.fcitx.fcitx5.android.utils.config.ConfigDescriptor
import org.fcitx.fcitx5.android.utils.config.ConfigDescriptor.ConfigCustom
import org.fcitx.fcitx5.android.utils.toast
import timber.log.Timber

/**
 * Injects the regional fuzzy preset selector into the `Fuzzy` custom config
 * section. It triggers on the section descriptor (name + PRESET_KEYS), not on
 * an input method's `uniqueName`, so pinyin and shuangpin configs both get it.
 */
class FuzzyPresetHook : PreferenceScreenHook {
    private var inserted = false
    private var presets: List<PinyinFuzzyPresets.Preset> = emptyList()
    private var fuzzyConfig: RawConfig? = null
    private var presetList: FuzzyPresetListPreference? = null

    override fun onBeforeCustomPreference(
        context: Context,
        screen: PreferenceScreen,
        cfg: RawConfig?,
        descriptor: ConfigCustom,
        child: ConfigDescriptor<*, *>,
        save: () -> Unit
    ) {
        if (inserted || cfg == null) return
        if (child.name !in PinyinFuzzyPresets.PRESET_KEYS) return
        if (!isFuzzySection(descriptor)) return
        val loaded = loadPresets(context) ?: return
        if (loaded.isEmpty()) return

        inserted = true
        presets = loaded
        fuzzyConfig = cfg

        val listPreference = FuzzyPresetListPreference(context) {
            PinyinFuzzyPresets.detectPreset(cfg, loaded)?.id ?: PinyinFuzzyPresets.CUSTOM_ID
        }.apply {
            key = null
            title = context.getString(R.string.fuzzy_preset_title)
            entries = (loaded.map { resolveLabel(context, it.label) } +
                context.getString(R.string.fuzzy_preset_custom)).toTypedArray()
            entryValues = (loaded.map { it.id } + PinyinFuzzyPresets.CUSTOM_ID).toTypedArray()
            summaryProvider = SummaryProvider<ListPreference> {
                val current = PinyinFuzzyPresets.detectPreset(cfg, loaded)
                val label = current?.let { preset -> resolveLabel(context, preset.label) }
                    ?: context.getString(R.string.fuzzy_preset_custom)
                context.getString(R.string.fuzzy_preset_summary, label)
            }
            setOnPreferenceChangeListener { _, newValue ->
                val id = newValue as? String ?: return@setOnPreferenceChangeListener false
                val preset = loaded.firstOrNull { it.id == id }
                    ?: return@setOnPreferenceChangeListener false
                val enabled = PinyinFuzzyPresets.applyPreset(cfg, preset)
                Timber.i("Fuzzy preset applied: id=${preset.id} flags=${enabled.joinToString(",")}")
                refreshRegionalSwitches(screen)
                refreshPresetList()
                save()
                // Never persist the preset id; only the regional booleans change.
                false
            }
        }
        presetList = listPreference

        val clearPreference = Preference(context).apply {
            key = null
            title = context.getString(R.string.fuzzy_preset_clear_title)
            summary = context.getString(R.string.fuzzy_preset_clear_summary)
            setOnPreferenceClickListener {
                val cleared = PinyinFuzzyPresets.clearRegionalFuzzy(cfg)
                Timber.i(
                    "Fuzzy preset cleared: id=clear flags=${cleared.joinToString(",")}"
                )
                refreshRegionalSwitches(screen)
                refreshPresetList()
                context.toast(R.string.fuzzy_preset_cleared)
                save()
                true
            }
        }

        screen.addPreference(listPreference)
        screen.addPreference(clearPreference)
    }

    override fun onCustomPreferenceChanged(
        context: Context,
        screen: PreferenceScreen,
        descriptor: ConfigCustom
    ) {
        if (!inserted || !isFuzzySection(descriptor)) return
        refreshPresetList()
    }

    private fun isFuzzySection(descriptor: ConfigCustom): Boolean =
        PinyinFuzzyPresets.isFuzzySection(
            descriptor.name,
            descriptor.customTypeDef?.values?.map { it.name } ?: emptyList()
        )

    private fun refreshRegionalSwitches(screen: PreferenceScreen) {
        val cfg = fuzzyConfig ?: return
        PinyinFuzzyPresets.PRESET_KEYS.forEach { key ->
            val preference = screen.findPreference<Preference>(key) ?: return@forEach
            if (preference is TwoStatePreference) {
                preference.isChecked = cfg.findByName(key)?.value
                    ?.equals("True", ignoreCase = true) == true
            }
        }
    }

    private fun refreshPresetList() {
        val list = presetList ?: return
        val cfg = fuzzyConfig ?: return
        val detected = PinyinFuzzyPresets.detectPreset(cfg, presets)?.id
            ?: PinyinFuzzyPresets.CUSTOM_ID
        if (list.value != detected) list.value = detected
        list.refresh()
    }

    private fun resolveLabel(context: Context, resourceName: String): String {
        val id = context.resources.getIdentifier(resourceName, "string", context.packageName)
        return if (id != 0) context.getString(id) else resourceName
    }

    private fun loadPresets(context: Context): List<PinyinFuzzyPresets.Preset>? {
        cachedPresets?.let { return it }
        return try {
            context.resources.openRawResource(R.raw.pinyin_fuzzy_presets)
                .bufferedReader(Charsets.UTF_8)
                .use { reader -> PinyinFuzzyPresets.parsePresets(reader.readText()) }
                .also { cachedPresets = it }
        } catch (e: Exception) {
            Timber.e(e, "Failed to load fuzzy pinyin presets")
            null
        }
    }

    private class FuzzyPresetListPreference(
        context: Context,
        private val currentId: () -> String
    ) : ListPreference(context) {
        fun refresh() {
            notifyChanged()
        }

        override fun onClick() {
            value = currentId()
            super.onClick()
        }
    }

    private companion object {
        @Volatile
        private var cachedPresets: List<PinyinFuzzyPresets.Preset>? = null
    }
}
