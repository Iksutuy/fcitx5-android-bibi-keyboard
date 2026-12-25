/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * `phrase_group` 表的 Room 实体。
 *
 * 加密组最多一个（`encrypted = true`）由 Repository 事务保证：**不**对 `encrypted` 建唯一索引，
 * 也不依赖 Room 的部分索引；全表数据只由 [org.fcitx.fcitx5.android.data.phrase.DefaultPhraseRepository]
 * 写入，UI 不得直接操作实体。
 *
 * @property id 自增主键，0 表示尚未插入。
 * @property name 明文分组名（普通组保存 trim 后的名字；加密组固定为“加密分组”）。
 * @property encrypted 是否为固定加密分组。
 * @property wrappedDek 被 KEK 包装后的 DEK 密文；初始为 null，首次解锁时由 PhraseVaultManager 写入。
 * @property wrapNonce 包装 DEK 的随机 nonce；与 [wrappedDek] 必须同时为 null 或同时非 null。
 * @property keyVersion 包装密钥版本；0 表示尚未生成 DEK，首次包装后 >= 1；指纹包装与密码包装共享。
 * @property passwordWrappedDek 备用密码 KEK 包装后的 DEK 密文；未设置时为 null。
 * @property passwordWrapNonce 密码包装使用的 96-bit nonce；与 [passwordWrappedDek] 等字段必须同时为 null 或同时非 null。
 * @property passwordSalt 密码 KDF 随机盐（16 字节）；未设置时为 null。
 * @property passwordIterations 密码 KDF 迭代次数；未设置时为 null。
 * @property sortOrder 展示排序权重；普通组递增，加密组展示时固定排后。
 * @property createdAt 创建时间（Unix 毫秒，由 Repository 时钟生成）。
 * @property updatedAt 最近更新时间（Unix 毫秒）。
 */
@Entity(tableName = PhraseGroupEntity.TABLE_NAME)
data class PhraseGroupEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val encrypted: Boolean,
    val wrappedDek: ByteArray? = null,
    val wrapNonce: ByteArray? = null,
    val keyVersion: Int = 0,
    val passwordWrappedDek: ByteArray? = null,
    val passwordWrapNonce: ByteArray? = null,
    val passwordSalt: ByteArray? = null,
    val passwordIterations: Int? = null,
    val sortOrder: Int = 0,
    val createdAt: Long,
    val updatedAt: Long,
) {
    /**
     * 按字节内容比较包装密钥（避免 [ByteArray] 默认引用相等）。
     *
     * @param other 待比较对象。
     * @return 所有字段（含字节内容）都相同则为 true。
     */
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PhraseGroupEntity) return false
        return id == other.id &&
            name == other.name &&
            encrypted == other.encrypted &&
            wrappedDek.contentEqualsNullable(other.wrappedDek) &&
            wrapNonce.contentEqualsNullable(other.wrapNonce) &&
            keyVersion == other.keyVersion &&
            passwordWrappedDek.contentEqualsNullable(other.passwordWrappedDek) &&
            passwordWrapNonce.contentEqualsNullable(other.passwordWrapNonce) &&
            passwordSalt.contentEqualsNullable(other.passwordSalt) &&
            passwordIterations == other.passwordIterations &&
            sortOrder == other.sortOrder &&
            createdAt == other.createdAt &&
            updatedAt == other.updatedAt
    }

    /**
     * 与 [equals] 一致的哈希值。
     *
     * @return 组合哈希。
     */
    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + encrypted.hashCode()
        result = 31 * result + wrappedDek.contentHashCodeNullable()
        result = 31 * result + wrapNonce.contentHashCodeNullable()
        result = 31 * result + keyVersion
        result = 31 * result + passwordWrappedDek.contentHashCodeNullable()
        result = 31 * result + passwordWrapNonce.contentHashCodeNullable()
        result = 31 * result + passwordSalt.contentHashCodeNullable()
        result = 31 * result + (passwordIterations?.hashCode() ?: 0)
        result = 31 * result + sortOrder
        result = 31 * result + createdAt.hashCode()
        result = 31 * result + updatedAt.hashCode()
        return result
    }

    /**
     * 返回不包含包装密钥字节的调试字符串，避免密钥元数据进入日志。
     *
     * @return 已脱敏的描述。
     */
    override fun toString(): String =
        "PhraseGroupEntity(id=$id, name=$name, encrypted=$encrypted, wrappedDek=<redacted>, wrapNonce=<redacted>, " +
            "keyVersion=$keyVersion, passwordWrappedDek=<redacted>, passwordWrapNonce=<redacted>, " +
            "passwordSalt=<redacted>, passwordIterations=$passwordIterations, sortOrder=$sortOrder, " +
            "createdAt=$createdAt, updatedAt=$updatedAt)"

    companion object {
        /** Room 表名；DAO 查询统一引用该常量。 */
        const val TABLE_NAME = "phrase_group"
    }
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
