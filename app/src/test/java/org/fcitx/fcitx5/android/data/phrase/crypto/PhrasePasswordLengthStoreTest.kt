/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import android.content.SharedPreferences
import org.fcitx.fcitx5.android.data.phrase.PhraseLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 备用密码长度 UX 元数据存储的 JVM 测试（不触碰真实 Android SharedPreferences）。
 *
 * 覆盖：4–64 范围规范化、记录/覆盖/清理、按分组隔离、非法长度清理旧值、类型被篡改（非 Int）
 * 时忽略、非正分组 id 不写入；验证元数据只保存长度，不涉及密码/密钥。
 */
class PhrasePasswordLengthStoreTest {
    /** 正常化只接受密码策略范围 4–64；null/越界一律返回 null。 */
    @Test
    fun `sanitize accepts only policy password lengths`() {
        for (length in PhraseLimits.MIN_PASSWORD_LENGTH..PhraseLimits.MAX_PASSWORD_LENGTH) {
            assertEquals(length, PhrasePasswordLengthStore.sanitize(length))
        }
        assertNull(PhrasePasswordLengthStore.sanitize(null))
        assertNull(PhrasePasswordLengthStore.sanitize(PhraseLimits.MIN_PASSWORD_LENGTH - 1))
        assertNull(PhrasePasswordLengthStore.sanitize(PhraseLimits.MAX_PASSWORD_LENGTH + 1))
    }

    /** SharedPreferences 实现：记录/覆盖/按分组隔离/非法清理/类型篡改忽略/显式清理。 */
    @Test
    fun `store records updates clears isolates groups and ignores invalid values`() {
        val preferences = FakeSharedPreferences()
        val store = SharedPreferencesPhrasePasswordLengthStore(preferences)
        assertNull(store.lengthOf(1L))

        store.record(1L, 6)
        assertEquals(6, store.lengthOf(1L))
        store.record(1L, 8)
        assertEquals(8, store.lengthOf(1L))
        store.record(2L, 4)
        assertEquals(4, store.lengthOf(2L))
        assertEquals(8, store.lengthOf(1L))

        // 非法长度不写入并清理旧值，避免错误的自动提交时机。
        store.record(1L, PhraseLimits.MAX_PASSWORD_LENGTH + 1)
        assertNull(store.lengthOf(1L))
        assertFalse(preferences.contains(SharedPreferencesPhrasePasswordLengthStore.keyOf(1L)))

        // 键类型被篡改为字符串等非 Int 值时视为未知，不自动提交。
        preferences.values[SharedPreferencesPhrasePasswordLengthStore.keyOf(2L)] = "4"
        assertNull(store.lengthOf(2L))

        // 显式清理后不存在；非正分组 id 不读写。
        store.record(3L, 5)
        store.clear(3L)
        assertNull(store.lengthOf(3L))
        store.record(0L, 5)
        assertNull(store.lengthOf(0L))
        assertFalse(preferences.contains(SharedPreferencesPhrasePasswordLengthStore.keyOf(3L)))
    }
}

/** 测试用最小 SharedPreferences；仅实现本测试用到的读写与编辑接口，编辑在 apply 时生效。 */
private class FakeSharedPreferences : SharedPreferences {
    /** 模拟持久化键值；测试可直接改写以模拟类型篡改。 */
    val values: MutableMap<String, Any?> = mutableMapOf()

    /** 返回快照。 */
    override fun getAll(): MutableMap<String, *> = values.toMutableMap()

    /** 读取字符串（未用）。 */
    override fun getString(key: String, defValue: String?): String? =
        values[key] as? String ?: defValue

    /** 读取字符串集合（未用）。 */
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        values[key] as? MutableSet<String> ?: defValues

    /** 读取整数；非 Int 时返回默认值。 */
    override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue

    /** 读取长整数（未用）。 */
    override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue

    /** 读取浮点数（未用）。 */
    override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue

    /** 读取布尔值（未用）。 */
    override fun getBoolean(key: String, defValue: Boolean): Boolean =
        values[key] as? Boolean ?: defValue

    /** 是否存在键。 */
    override fun contains(key: String): Boolean = values.containsKey(key)

    /** 创建内存编辑器。 */
    override fun edit(): SharedPreferences.Editor = FakeEditor(values)

    /** 监听器注册（未用）。 */
    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    /** 监听器注销（未用）。 */
    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit
}

/** 测试用内存编辑器；put/remove/clear 在 apply/commit 时一次性写入 [values]。 */
private class FakeEditor(private val values: MutableMap<String, Any?>) : SharedPreferences.Editor {
    /** 待提交写入。 */
    private val pending = mutableMapOf<String, Any?>()

    /** 待删除键。 */
    private val removals = mutableSetOf<String>()

    /** 是否请求清空。 */
    private var clearRequested = false

    /** 暂存字符串。 */
    override fun putString(key: String, value: String?): SharedPreferences.Editor {
        pending[key] = value
        return this
    }

    /** 暂存字符串集合。 */
    override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor {
        pending[key] = values
        return this
    }

    /** 暂存整数。 */
    override fun putInt(key: String, value: Int): SharedPreferences.Editor {
        pending[key] = value
        return this
    }

    /** 暂存长整数。 */
    override fun putLong(key: String, value: Long): SharedPreferences.Editor {
        pending[key] = value
        return this
    }

    /** 暂存浮点数。 */
    override fun putFloat(key: String, value: Float): SharedPreferences.Editor {
        pending[key] = value
        return this
    }

    /** 暂存布尔值。 */
    override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor {
        pending[key] = value
        return this
    }

    /** 暂存删除。 */
    override fun remove(key: String): SharedPreferences.Editor {
        removals.add(key)
        return this
    }

    /** 请求清空。 */
    override fun clear(): SharedPreferences.Editor {
        clearRequested = true
        return this
    }

    /** 同步提交。 */
    override fun commit(): Boolean {
        apply()
        return true
    }

    /** 应用暂存变更。 */
    override fun apply() {
        if (clearRequested) values.clear()
        removals.forEach { values.remove(it) }
        values.putAll(pending)
    }
}
