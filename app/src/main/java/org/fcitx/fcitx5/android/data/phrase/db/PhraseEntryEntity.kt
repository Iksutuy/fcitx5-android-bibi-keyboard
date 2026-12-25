/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * `phrase_entry` 表的 Room 实体。
 *
 * 存储形态约束（由 Repository 事务保证，UI/其它模块不得直接写实体）：
 * - 普通组条目：`title`/`content` 非 null，`payload`/`nonce`/`cryptoVersion` 为 null；
 * - 加密组条目：`title`/`content` 为 null，`payload`/`nonce`/`cryptoVersion` 非 null。
 *
 * 外键 `groupId` 指向 [PhraseGroupEntity.id]，删除分组时数据库级联删除条目（Repository 另行显式
 * 删除以保证策略与可测试性）。`uid` 用于加密 AAD，由调用方生成后不可变。
 *
 * @property id 自增主键，0 表示尚未插入。
 * @property uid 条目 UUID（用于 AAD；普通条目也保存；创建后不可修改）。
 * @property groupId 所属分组 id。
 * @property title 普通组标题（trim 后明文）；加密组为 null。
 * @property content 普通组内容（原文明文）；加密组为 null。
 * @property payload AES-GCM 密文（含认证标签）；普通组为 null。
 * @property nonce AES-GCM 随机 96-bit nonce；普通组为 null。
 * @property cryptoVersion 密文格式版本；普通组为 null，加密组 >= 1。
 * @property sortOrder 组内排序权重。
 * @property createdAt 创建时间（Unix 毫秒，由 Repository 时钟生成）。
 * @property updatedAt 最近更新时间（Unix 毫秒）。
 */
@Entity(
    tableName = PhraseEntryEntity.TABLE_NAME,
    foreignKeys = [
        ForeignKey(
            entity = PhraseGroupEntity::class,
            parentColumns = ["id"],
            childColumns = ["groupId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["groupId"])],
)
data class PhraseEntryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val uid: String,
    val groupId: Long,
    val title: String? = null,
    val content: String? = null,
    val payload: ByteArray? = null,
    val nonce: ByteArray? = null,
    val cryptoVersion: Int? = null,
    val sortOrder: Int = 0,
    val createdAt: Long,
    val updatedAt: Long,
) {
    /**
     * 按字节内容比较密文/nonce（避免 [ByteArray] 默认引用相等）。
     *
     * @param other 待比较对象。
     * @return 所有字段（含字节内容）都相同则为 true。
     */
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PhraseEntryEntity) return false
        return id == other.id &&
            uid == other.uid &&
            groupId == other.groupId &&
            title == other.title &&
            content == other.content &&
            payload.contentEqualsNullable(other.payload) &&
            nonce.contentEqualsNullable(other.nonce) &&
            cryptoVersion == other.cryptoVersion &&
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
        result = 31 * result + uid.hashCode()
        result = 31 * result + groupId.hashCode()
        result = 31 * result + (title?.hashCode() ?: 0)
        result = 31 * result + (content?.hashCode() ?: 0)
        result = 31 * result + payload.contentHashCodeNullable()
        result = 31 * result + nonce.contentHashCodeNullable()
        result = 31 * result + (cryptoVersion?.hashCode() ?: 0)
        result = 31 * result + sortOrder
        result = 31 * result + createdAt.hashCode()
        result = 31 * result + updatedAt.hashCode()
        return result
    }

    /**
     * 返回不包含标题、内容、密文与 nonce 的调试字符串，避免敏感数据进入日志。
     *
     * @return 已脱敏的描述。
     */
    override fun toString(): String =
        "PhraseEntryEntity(id=$id, uid=<redacted>, groupId=$groupId, title=<redacted>, content=<redacted>, " +
            "payload=<redacted>, nonce=<redacted>, cryptoVersion=$cryptoVersion, sortOrder=$sortOrder, " +
            "createdAt=$createdAt, updatedAt=$updatedAt)"

    companion object {
        /** Room 表名；DAO 查询统一引用该常量。 */
        const val TABLE_NAME = "phrase_entry"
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
