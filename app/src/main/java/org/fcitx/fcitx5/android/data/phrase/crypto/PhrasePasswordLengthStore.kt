/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import android.content.SharedPreferences
import org.fcitx.fcitx5.android.data.phrase.PhraseLimits

/**
 * 备用密码长度的非敏感 UX 元数据存储（仅用于面板内自动提交时机，不参与任何认证）。
 *
 * 只保存 4–64 的密码 Unicode 码点数，**不保存密码、密码哈希、盐、密钥或密文**。元数据缺失、
 * 越界或类型异常时统一返回 null（退化为手动点“解锁”）。即使被改写为其他合法长度，最坏是
 * 在错误时机（例如偏短的前缀）触发**一次**真实 KDF/AES-GCM 校验并累计一次失败；失败后自动
 * 提交会被解除并切回手动提示，不会循环自动提交；仍受失败次数/冷却约束，无法绕过密码验证。
 */
interface PhrasePasswordLengthStore {
    /**
     * 读取分组的已知备用密码长度。
     *
     * @param groupId 加密分组 id。
     * @return 4–64 的长度；未知/非法/非正分组 id 返回 null。
     */
    fun lengthOf(groupId: Long): Int?

    /**
     * 记录（或更新）分组的备用密码长度。
     *
     * @param groupId 加密分组 id；非正数不写入。
     * @param length 密码 Unicode 码点数；不在 4–64 范围内时清理该分组旧值（不写入非法长度）。
     */
    fun record(groupId: Long, length: Int)

    /**
     * 清理分组的密码长度元数据（清除/重置密码后调用）。
     *
     * @param groupId 加密分组 id。
     */
    fun clear(groupId: Long)

    /** 不保存任何元数据的空实现：未接线调用方或单元测试默认，不启用自动提交。 */
    object None : PhrasePasswordLengthStore {
        override fun lengthOf(groupId: Long): Int? = null
        override fun record(groupId: Long, length: Int) = Unit
        override fun clear(groupId: Long) = Unit
    }

    companion object {
        /**
         * 把持久化值规范化为合法密码长度。
         *
         * @param length 读取到的原始值；null 表示未知。
         * @return 4–64 内返回原值，否则返回 null。
         */
        fun sanitize(length: Int?): Int? = length?.takeIf {
            it in PhraseLimits.MIN_PASSWORD_LENGTH..PhraseLimits.MAX_PASSWORD_LENGTH
        }
    }
}

/**
 * 基于独立 SharedPreferences（默认文件 [PREFS_NAME]）的密码长度元数据实现。
 *
 * 每个分组一个整型键 `password_length_<groupId>`；读取时仅接受 Int 且经
 * [PhrasePasswordLengthStore.sanitize] 校验，类型被篡改（如字符串）或越界时视为未知，不自动
 * 提交。写入/清理使用 `apply()`，不阻塞主线程；不保存任何密码派生材料。
 *
 * 线程：SharedPreferences 自身线程安全；本类无可变字段。
 *
 * @param preferences 元数据专用 SharedPreferences（不得与密码/密钥共用文件）。
 */
class SharedPreferencesPhrasePasswordLengthStore(
    private val preferences: SharedPreferences,
) : PhrasePasswordLengthStore {
    /** 读取合法长度；缺失、类型异常或越界返回 null。 */
    override fun lengthOf(groupId: Long): Int? {
        if (groupId <= 0L) return null
        val raw = preferences.all[keyOf(groupId)] as? Int ?: return null
        return PhrasePasswordLengthStore.sanitize(raw)
    }

    /** 写入合法长度；非法长度会清理旧值，避免在错误时机自动提交。 */
    override fun record(groupId: Long, length: Int) {
        val sanitized = PhrasePasswordLengthStore.sanitize(length)
        if (groupId <= 0L || sanitized == null) {
            clear(groupId)
            return
        }
        preferences.edit().putInt(keyOf(groupId), sanitized).apply()
    }

    /** 删除分组长度键；不触碰其他键。 */
    override fun clear(groupId: Long) {
        if (groupId <= 0L) return
        preferences.edit().remove(keyOf(groupId)).apply()
    }

    companion object {
        /** 密码长度元数据专用 SharedPreferences 文件名（与普通设置、密码/密钥分离）。 */
        const val PREFS_NAME: String = "phrase_unlock_metadata"

        /** 单个分组长度键前缀。 */
        private const val KEY_PREFIX: String = "password_length_"

        /**
         * 拼接分组长度键。
         *
         * @param groupId 加密分组 id。
         * @return SharedPreferences 键名。
         */
        fun keyOf(groupId: Long): String = KEY_PREFIX + groupId
    }
}
