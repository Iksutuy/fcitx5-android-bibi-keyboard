/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.monica

import android.content.Context
import android.content.SharedPreferences

/**
 * 配对存储的最小键值接口（生产为 SharedPreferences，单测为内存实现）。
 */
interface MonicaBridgePairingStorage {
    /** 读取字符串键；不存在返回 null。 */
    fun getString(key: String): String?

    /** 写入字符串键。 */
    fun putString(key: String, value: String)

    /** 删除字符串键。 */
    fun remove(key: String)
}

/**
 * 基于 `SharedPreferences` 的配对存储适配；只保存公开指纹/时间，不保存任何私钥或 token。
 *
 * @param preferences 私有偏好文件。
 */
class SharedPreferencesPairingStorage(
    private val preferences: SharedPreferences,
) : MonicaBridgePairingStorage {
    override fun getString(key: String): String? = preferences.getString(key, null)

    override fun putString(key: String, value: String) {
        preferences.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        preferences.edit().remove(key).apply()
    }
}

/**
 * 本地配对判定结果（仅比较服务端身份公钥指纹，不做静默更新）。
 */
enum class MonicaBridgePairingDecision {
    /** 首次记录（本地尚无服务端身份公钥）。 */
    FIRST,

    /** 与已记录指纹一致。 */
    UNCHANGED,

    /** 与已记录指纹不一致：必须用户显式确认解除/重新配对。 */
    CHANGED,
}

/**
 * Fcitx 端 Monica 身份配对存储。
 *
 * 保存：已配对的 Monica 服务端身份公钥 SHA-256 指纹、本应用客户端身份公钥指纹与配对时间；
 * **不保存**客户端/服务端私钥、authToken、sessionToken 或密码。文件
 * `monica_bridge_pairing` 在备份规则中排除，不进入 Android 自动备份/设备迁移。
 *
 * 安全语义：
 * - 首次记录只允许在证书 pin + 服务端握手签名 + 客户端确认全部通过后调用
 *   [recordAfterHandshake]；
 * - 已记录指纹与当前服务端不一致时 [evaluateServerKey] 返回 [MonicaBridgePairingDecision.CHANGED]，
 *   客户端必须 fail-closed，由用户显式解除/重新配对，禁止静默覆盖；
 * - 解除配对仅清除本地记录；Monica 侧配对/白名单仍需用户在 Monica 设置中移除。
 *
 * @param storage 键值存储；生产使用私有 SharedPreferences。
 */
class MonicaBridgePairingStore(
    private val storage: MonicaBridgePairingStorage,
) {
    companion object {
        /** 配对偏好文件名（备份规则按 `monica_bridge_pairing.xml` 排除）。 */
        const val PREFS_NAME: String = "monica_bridge_pairing"

        /** 服务端身份公钥指纹键。 */
        private const val KEY_SERVER_FINGERPRINT = "server_identity_fingerprint"

        /** 客户端身份公钥指纹键。 */
        private const val KEY_CLIENT_FINGERPRINT = "client_identity_fingerprint"

        /** 配对时间键（epoch 毫秒）。 */
        private const val KEY_PAIRED_AT_MS = "paired_at_ms"

        /**
         * 从 Context 构造生产配对存储。
         *
         * @param context 任意 Context（内部使用 applicationContext）。
         * @return 绑定私有偏好文件的存储。
         */
        fun from(context: Context): MonicaBridgePairingStore {
            val appContext = context.applicationContext ?: context
            val preferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return MonicaBridgePairingStore(SharedPreferencesPairingStorage(preferences))
        }
    }

    /**
     * 是否存在任何本地配对记录（包括损坏记录，便于 UI 提供解除入口）。
     *
     * @return 存储中存在服务端指纹键时返回 true。
     */
    fun hasPairing(): Boolean = storage.getString(KEY_SERVER_FINGERPRINT) != null

    /**
     * 读取合法的服务端身份公钥指纹（小写十六进制）；记录损坏时返回 null。
     *
     * @return 64 位小写十六进制指纹或 null。
     */
    fun serverFingerprintHex(): String? =
        storage.getString(KEY_SERVER_FINGERPRINT)?.takeIf { MonicaBridgeHex.isSha256Hex(it) }

    /**
     * 读取合法的客户端身份公钥指纹；记录缺失/损坏时返回 null。
     *
     * @return 64 位小写十六进制指纹或 null。
     */
    fun clientFingerprintHex(): String? =
        storage.getString(KEY_CLIENT_FINGERPRINT)?.takeIf { MonicaBridgeHex.isSha256Hex(it) }

    /**
     * 读取配对时间。
     *
     * @return epoch 毫秒；缺失/非法/非正数返回 null。
     */
    fun pairedAtMs(): Long? =
        storage.getString(KEY_PAIRED_AT_MS)?.toLongOrNull()?.takeIf { it > 0L }

    /**
     * 比较当前服务端身份公钥指纹与本地记录。
     *
     * @param fingerprintHex 当前服务端身份公钥 SHA-256（小写十六进制）。
     * @return 首次/一致/变化。
     * @throws IllegalArgumentException 指纹格式非法时抛出（调用方应已校验）。
     */
    fun evaluateServerKey(fingerprintHex: String): MonicaBridgePairingDecision {
        require(MonicaBridgeHex.isSha256Hex(fingerprintHex)) { "服务端身份指纹格式非法" }
        val stored = storage.getString(KEY_SERVER_FINGERPRINT)
        return when {
            stored == null -> MonicaBridgePairingDecision.FIRST
            stored == fingerprintHex -> MonicaBridgePairingDecision.UNCHANGED
            else -> MonicaBridgePairingDecision.CHANGED
        }
    }

    /**
     * 在握手验证通过后记录配对（首次写入或更新客户端指纹/时间）。
     *
     * 若本地已有不同服务端指纹，拒绝写入并返回 false；调用方必须按公钥变化处理，禁止静默覆盖。
     *
     * @param serverFingerprintHex 已验证的服务端身份公钥指纹（64 位小写十六进制）。
     * @param clientFingerprintHex 本应用身份公钥指纹（64 位小写十六进制）。
     * @param nowMs 当前 epoch 毫秒。
     * @return 写入成功返回 true；已有不同服务端指纹或参数非法返回 false。
     */
    fun recordAfterHandshake(
        serverFingerprintHex: String,
        clientFingerprintHex: String,
        nowMs: Long,
    ): Boolean {
        if (!MonicaBridgeHex.isSha256Hex(serverFingerprintHex) ||
            !MonicaBridgeHex.isSha256Hex(clientFingerprintHex)
        ) {
            return false
        }
        val stored = storage.getString(KEY_SERVER_FINGERPRINT)
        if (stored != null && stored != serverFingerprintHex) return false
        storage.putString(KEY_SERVER_FINGERPRINT, serverFingerprintHex)
        storage.putString(KEY_CLIENT_FINGERPRINT, clientFingerprintHex)
        storage.putString(KEY_PAIRED_AT_MS, nowMs.toString())
        return true
    }

    /**
     * 解除本地配对（清除服务端/客户端指纹与时间）。
     *
     * 不访问网络、不修改 Monica 侧配对/白名单；设置页应提示用户同时在 Monica 设置中移除。
     */
    fun clearAll() {
        storage.remove(KEY_SERVER_FINGERPRINT)
        storage.remove(KEY_CLIENT_FINGERPRINT)
        storage.remove(KEY_PAIRED_AT_MS)
    }
}
