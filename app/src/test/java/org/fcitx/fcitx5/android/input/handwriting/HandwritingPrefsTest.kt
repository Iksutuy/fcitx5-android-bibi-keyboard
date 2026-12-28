/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.content.SharedPreferences
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 手写偏好（`AppPrefs.handwriting`）的纯 JVM 测试：默认 enabled=false、wifiOnly=true、
 * language=ChineseSimplified；仅保存这三个配置键，不保存笔迹/候选。
 */
class HandwritingPrefsTest {

    @Test
    fun `defaults match product decision`() {
        val storage = FakeSharedPreferences()
        val prefs = AppPrefs(storage).handwriting
        assertFalse(prefs.enabled.getValue())
        assertTrue(prefs.wifiOnly.getValue())
        assertEquals(HandwritingLanguage.ChineseSimplified, prefs.language.getValue())
        assertEquals(HandwritingLanguage.ChineseSimplified.mode, org.fcitx.fcitx5.android.common.handwriting.HandwritingMode.ChineseSimplified)
        assertTrue(storage.values.isEmpty())
    }

    @Test
    fun `toggle persists enabled wifi only and language without ink`() {
        val storage = FakeSharedPreferences()
        val first = AppPrefs(storage).handwriting
        first.enabled.setValue(true)
        first.wifiOnly.setValue(false)
        first.language.setValue(HandwritingLanguage.ChineseSimplified)
        assertEquals(
            setOf("handwriting_enabled", "handwriting_wifi_only", "handwriting_language"),
            storage.values.keys,
        )

        val second = AppPrefs(storage).handwriting
        assertTrue(second.enabled.getValue())
        assertFalse(second.wifiOnly.getValue())
        assertEquals(HandwritingLanguage.ChineseSimplified, second.language.getValue())
        // 不保存任何笔迹/候选/模型内容
        assertTrue(storage.values.values.all { it is Boolean || it is String })
        assertTrue(storage.values.keys.none { it.contains("ink") || it.contains("stroke") || it.contains("candidate") })
    }

    @Test
    fun `disabling persists false`() {
        val storage = FakeSharedPreferences()
        val prefs = AppPrefs(storage).handwriting
        prefs.enabled.setValue(true)
        prefs.enabled.setValue(false)
        assertFalse(AppPrefs(storage).handwriting.enabled.getValue())
    }
}

/** 测试用最小 SharedPreferences；仅实现本测试用到的读写与编辑接口，编辑在 apply 时生效。 */
private class FakeSharedPreferences : SharedPreferences {
    /** 模拟持久化键值。 */
    val values: MutableMap<String, Any?> = mutableMapOf()

    override fun getAll(): MutableMap<String, *> = values.toMutableMap()

    override fun getString(key: String, defValue: String?): String? =
        values[key] as? String ?: defValue

    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        values[key] as? MutableSet<String> ?: defValues

    override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue

    override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue

    override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue

    override fun getBoolean(key: String, defValue: Boolean): Boolean =
        values[key] as? Boolean ?: defValue

    override fun contains(key: String): Boolean = values.containsKey(key)

    override fun edit(): SharedPreferences.Editor = FakeEditor(values)

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit
}

/** 测试用内存编辑器；put/remove/clear 在 apply/commit 时写入 [values]。 */
private class FakeEditor(private val values: MutableMap<String, Any?>) : SharedPreferences.Editor {
    private val pending = mutableMapOf<String, Any?>()
    private val removals = mutableSetOf<String>()
    private var clearRequested = false

    override fun putString(key: String, value: String?): SharedPreferences.Editor {
        pending[key] = value
        return this
    }

    override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor {
        pending[key] = values
        return this
    }

    override fun putInt(key: String, value: Int): SharedPreferences.Editor {
        pending[key] = value
        return this
    }

    override fun putLong(key: String, value: Long): SharedPreferences.Editor {
        pending[key] = value
        return this
    }

    override fun putFloat(key: String, value: Float): SharedPreferences.Editor {
        pending[key] = value
        return this
    }

    override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor {
        pending[key] = value
        return this
    }

    override fun remove(key: String): SharedPreferences.Editor {
        removals.add(key)
        return this
    }

    override fun clear(): SharedPreferences.Editor {
        clearRequested = true
        return this
    }

    override fun commit(): Boolean {
        apply()
        return true
    }

    override fun apply() {
        if (clearRequested) values.clear()
        removals.forEach { values.remove(it) }
        values.putAll(pending)
    }
}
