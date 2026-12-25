/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase

/**
 * 常用语数据层的内置常量。
 *
 * [DEFAULT_PLAIN_GROUP_NAME] 与 [ENCRYPTED_GROUP_NAME] 是首次 seed 时写入数据库的持久化数据，
 * 不是 UI 资源字符串；界面必须从数据库读取分组名展示，不要重复硬编码。种子只在首次初始化
 * 或固定加密组缺失时写入，不会覆盖/复活用户已修改或删除的普通组。
 * 本对象只包含编译期常量，无状态、线程安全。
 */
object PhraseDefaults {
    /** 首次初始化创建的普通分组名。 */
    const val DEFAULT_PLAIN_GROUP_NAME = "常用语"

    /** 固定加密分组名；普通组不得使用同名（trim 后不区分大小写），避免伪装成加密组。 */
    const val ENCRYPTED_GROUP_NAME = "加密分组"

    /** 默认普通分组的初始 sortOrder。 */
    const val DEFAULT_PLAIN_GROUP_SORT_ORDER = 0

    /** 固定加密分组的 sortOrder；[PhraseRepository.groups] 仍保证加密组始终排在普通组之后。 */
    const val ENCRYPTED_GROUP_SORT_ORDER = 1
}

/**
 * 常用语分组的展示模型（不含包装密钥等敏感元数据）。
 *
 * @property id 分组主键。
 * @property name 分组名（明文；加密组固定为“加密分组”）。
 * @property encrypted 是否为固定加密分组；true 时条目在持久层 `title`/`content` 为 null，
 * 密文只存于 `payload`/`nonce`（`cryptoVersion` 记录密文版本）。
 * @property sortOrder 展示排序权重；展示时加密组固定排在普通组之后。
 * @property createdAt 创建时间（Unix 毫秒）。
 * @property updatedAt 最近更新时间（Unix 毫秒）。
 */
data class PhraseGroup(
    val id: Long,
    val name: String,
    val encrypted: Boolean,
    val sortOrder: Int,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * 常用语条目的已解密展示模型。
 *
 * 普通组可直接由持久层映射；加密组只有 PhraseVault 解锁后由 PhraseVaultManager 解密产出，
 * 绝不能把 [org.fcitx.fcitx5.android.data.phrase.db.PhraseEntryEntity] 直接交给 UI。
 *
 * @property id 条目主键。
 * @property uid 条目 UUID（生成时确定，用于加密 AAD；普通条目也保存以便统一处理）。
 * @property groupId 所属分组 id。
 * @property title 标题（已 trim 的明文）。
 * @property content 内容（原始明文，保留首尾空白）。
 * @property sortOrder 组内排序权重。
 */
data class PhraseEntry(
    val id: Long,
    val uid: String,
    val groupId: Long,
    val title: String,
    val content: String,
    val sortOrder: Int,
) {
    /**
     * 返回不含标题/内容明文的调试字符串，避免敏感数据进入日志或崩溃报告。
     *
     * @return 已脱敏的描述。
     */
    override fun toString(): String =
        "PhraseEntry(id=$id, uid=$uid, groupId=$groupId, title=<redacted>, content=<redacted>, sortOrder=$sortOrder)"
}

/**
 * 备用密码包装 DEK 的元数据（不是 DEK 明文，也不包含密码或派生 KEK）。
 *
 * [wrappedDek] 为密码 KEK 以 AES-GCM 包装的 DEK 密文，[wrapNonce] 为 96-bit 随机 nonce，
 * [salt] 为 PBKDF2 随机 128-bit 盐，[iterations] 为 PBKDF2-HMAC-SHA256 迭代次数。数组按内容
 * 比较，[toString] 已脱敏；不得写入日志、崩溃报告、Intent 或备份。
 *
 * @property wrappedDek 密码 KEK 包装后的 DEK 密文（非空）。
 * @property wrapNonce 包装用 96-bit nonce（12 字节）。
 * @property salt 密码 KDF 随机盐（[PhraseLimits.PASSWORD_SALT_SIZE_BYTES] 字节）。
 * @property iterations 密码 KDF 迭代次数（[PhraseLimits.MIN_PASSWORD_ITERATIONS]..[PhraseLimits.MAX_PASSWORD_ITERATIONS]）。
 */
data class PhrasePasswordWrap(
    val wrappedDek: ByteArray,
    val wrapNonce: ByteArray,
    val salt: ByteArray,
    val iterations: Int,
) {
    /**
     * 按字节内容比较两个密码包装元数据（避免 [ByteArray] 默认引用相等）。
     *
     * @param other 待比较对象。
     * @return 所有字段内容都相同时返回 true。
     */
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PhrasePasswordWrap) return false
        return wrappedDek.contentEquals(other.wrappedDek) &&
            wrapNonce.contentEquals(other.wrapNonce) &&
            salt.contentEquals(other.salt) &&
            iterations == other.iterations
    }

    /**
     * 与 [equals] 一致的哈希值。
     *
     * @return 组合哈希。
     */
    override fun hashCode(): Int {
        var result = wrappedDek.contentHashCode()
        result = 31 * result + wrapNonce.contentHashCode()
        result = 31 * result + salt.contentHashCode()
        result = 31 * result + iterations
        return result
    }

    /**
     * 返回不包含密钥/盐字节的调试字符串。
     *
     * @return 已脱敏描述。
     */
    override fun toString(): String =
        "PhrasePasswordWrap(wrappedDek=<redacted>, wrapNonce=<redacted>, salt=<redacted>, iterations=$iterations)"
}

/**
 * 加密分组的包装密钥元数据（不是 DEK 明文）。
 *
 * `wrappedDek` 与 `wrapNonce`（指纹/系统认证 KEK 包装）在首次解锁前均为 null；由
 * PhraseVaultManager 认证成功后写入，UI 不得直接读取或修改。`passwordWrap` 为可选的备用密码
 * 包装（独立 AAD domain，共享 [keyVersion]）；为 null 表示未设置备用密码。`keyVersion` 为 0
 * 表示尚未生成/包装 DEK；只要存在任一包装即 >= 1。
 *
 * @property wrappedDek 被 KEK 以 AES-GCM 包装后的 DEK 密文；不得记录到日志。
 * @property wrapNonce 包装 DEK 使用的随机 nonce；不得记录到日志。
 * @property keyVersion 包装密钥版本；0 表示初始未初始化状态，指纹包装与密码包装共享。
 * @property passwordWrap 备用密码包装元数据；null 表示未设置。
 */
data class PhraseGroupSecret(
    val wrappedDek: ByteArray?,
    val wrapNonce: ByteArray?,
    val keyVersion: Int,
    val passwordWrap: PhrasePasswordWrap? = null,
) {
    /**
     * 按内容比较两个包装密钥元数据（避免 [ByteArray] 默认引用相等）。
     *
     * @param other 待比较对象。
     * @return 字节内容、版本与密码包装都相同则为 true。
     */
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PhraseGroupSecret) return false
        return wrappedDek.contentEqualsNullable(other.wrappedDek) &&
            wrapNonce.contentEqualsNullable(other.wrapNonce) &&
            keyVersion == other.keyVersion &&
            passwordWrap == other.passwordWrap
    }

    /**
     * 与 [equals] 一致的哈希值。
     *
     * @return 组合哈希。
     */
    override fun hashCode(): Int {
        var result = wrappedDek.contentHashCodeNullable()
        result = 31 * result + wrapNonce.contentHashCodeNullable()
        result = 31 * result + keyVersion
        result = 31 * result + (passwordWrap?.hashCode() ?: 0)
        return result
    }

    /**
     * 返回不包含密钥字节的调试字符串，避免包装密钥进入日志。
     *
     * @return 已脱敏的描述。
     */
    override fun toString(): String =
        "PhraseGroupSecret(wrappedDek=<redacted>, wrapNonce=<redacted>, keyVersion=$keyVersion, " +
            "passwordWrap=<redacted>)"
}

/**
 * 可空字节数组按内容比较；两者都为 null 才算相等。
 *
 * @param other 另一个字节数组。
 * @return 内容相等则为 true。
 */
private fun ByteArray?.contentEqualsNullable(other: ByteArray?): Boolean =
    if (this == null || other == null) this == null && other == null else contentEquals(other)

/**
 * 可空字节数组的内容哈希；null 返回 0。
 *
 * @return 内容哈希。
 */
private fun ByteArray?.contentHashCodeNullable(): Int = this?.contentHashCode() ?: 0
