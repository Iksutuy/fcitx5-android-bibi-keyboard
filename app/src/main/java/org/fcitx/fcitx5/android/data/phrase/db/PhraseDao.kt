/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * 常用语数据库的 Room DAO。
 *
 * 只提供原始持久层操作：不包含策略校验（固定加密组、组名唯一、条目形态等由
 * [org.fcitx.fcitx5.android.data.phrase.DefaultPhraseRepository] 在事务内保证）。
 * 除特别标注外，`suspend` 方法由 Room 在查询线程执行，可在任意协程调度器调用；
 * `Flow` 方法在 Room 查询执行器上发射，收集者需自行切换到合适调度器。
 */
@Dao
interface PhraseDao {
    /**
     * 观察全部分组。
     *
     * 排序：普通组在前，组内按 `sortOrder`、`id` 升序；加密组（`encrypted=1`）固定排在最后。
     *
     * @return 每次 `phrase_group` 表变化后重新查询的 Flow。
     */
    @Query("SELECT * FROM ${PhraseGroupEntity.TABLE_NAME} ORDER BY encrypted ASC, sortOrder ASC, id ASC")
    fun observeGroups(): Flow<List<PhraseGroupEntity>>

    /**
     * 一次性读取全部分组快照（供事务内做唯一性与固定加密组策略检查）。
     *
     * @return 按 `encrypted ASC, sortOrder ASC, id ASC` 排序的全部分组。
     */
    @Query("SELECT * FROM ${PhraseGroupEntity.TABLE_NAME} ORDER BY encrypted ASC, sortOrder ASC, id ASC")
    suspend fun getGroups(): List<PhraseGroupEntity>

    /**
     * 按主键读取分组（含包装密钥元数据）。
     *
     * @param id 分组主键。
     * @return 找到的分组实体；不存在返回 null。
     */
    @Query("SELECT * FROM ${PhraseGroupEntity.TABLE_NAME} WHERE id = :id LIMIT 1")
    suspend fun getGroup(id: Long): PhraseGroupEntity?

    /**
     * 插入新分组。
     *
     * @param group 待插入实体；`id` 应为 0 以使用自增主键。
     * @return Room 生成的新行 id。
     */
    @Insert
    suspend fun insertGroup(group: PhraseGroupEntity): Long

    /**
     * 按主键整体更新已有分组（rename、写入包装密钥元数据时使用）。
     *
     * @param group 含完整字段的实体，`id` 必须已存在。
     */
    @Update
    suspend fun updateGroup(group: PhraseGroupEntity)

    /**
     * 删除分组行本身（不隐式删除条目；外键级联由数据库在删除成功后生效）。
     *
     * @param id 分组主键。
     * @return 实际删除的行数（0 表示不存在）。
     */
    @Query("DELETE FROM ${PhraseGroupEntity.TABLE_NAME} WHERE id = :id")
    suspend fun deleteGroupRow(id: Long): Int

    /**
     * 首次写入备用密码包装并把共享 `keyVersion` 从 0 提升到 1。
     *
     * 仅由 Repository 在事务内完成状态校验后调用；本方法只更新密码包装字段、`keyVersion`
     * 与 `updatedAt`，不触碰指纹包装字段。`passwordWrappedDek`/`passwordWrapNonce`/`salt`
     * 以 BLOB 绑定，调用方负责传入非空字节。
     *
     * @param id 分组主键。
     * @param wrappedDek 密码 KEK 包装后的 DEK 密文。
     * @param wrapNonce 密码包装 nonce。
     * @param salt 密码 KDF 随机盐。
     * @param iterations 密码 KDF 迭代次数。
     * @param keyVersion 新的共享包装密钥版本（首次固定为 1）。
     * @param updatedAt 更新时间（Unix 毫秒）。
     */
    @Query(
        "UPDATE ${PhraseGroupEntity.TABLE_NAME} SET passwordWrappedDek = :wrappedDek, " +
            "passwordWrapNonce = :wrapNonce, passwordSalt = :salt, passwordIterations = :iterations, " +
            "keyVersion = :keyVersion, updatedAt = :updatedAt WHERE id = :id"
    )
    suspend fun initializePasswordWrap(
        id: Long,
        wrappedDek: ByteArray,
        wrapNonce: ByteArray,
        salt: ByteArray,
        iterations: Int,
        keyVersion: Int,
        updatedAt: Long,
    )

    /**
     * 更新备用密码包装（设置或修改），不改变共享 `keyVersion` 与指纹包装字段。
     *
     * @param id 分组主键。
     * @param wrappedDek 密码 KEK 包装后的 DEK 密文。
     * @param wrapNonce 密码包装 nonce。
     * @param salt 密码 KDF 随机盐。
     * @param iterations 密码 KDF 迭代次数。
     * @param updatedAt 更新时间（Unix 毫秒）。
     */
    @Query(
        "UPDATE ${PhraseGroupEntity.TABLE_NAME} SET passwordWrappedDek = :wrappedDek, " +
            "passwordWrapNonce = :wrapNonce, passwordSalt = :salt, passwordIterations = :iterations, " +
            "updatedAt = :updatedAt WHERE id = :id"
    )
    suspend fun updatePasswordWrap(
        id: Long,
        wrappedDek: ByteArray,
        wrapNonce: ByteArray,
        salt: ByteArray,
        iterations: Int,
        updatedAt: Long,
    )

    /**
     * 清除备用密码包装字段（置 NULL），保留共享 `keyVersion` 与指纹包装。
     *
     * @param id 分组主键。
     * @param updatedAt 更新时间（Unix 毫秒）。
     */
    @Query(
        "UPDATE ${PhraseGroupEntity.TABLE_NAME} SET passwordWrappedDek = NULL, " +
            "passwordWrapNonce = NULL, passwordSalt = NULL, passwordIterations = NULL, " +
            "updatedAt = :updatedAt WHERE id = :id"
    )
    suspend fun clearPasswordWrap(id: Long, updatedAt: Long)

    /**
     * 读取当前所有分组中最大的 `sortOrder`。
     *
     * @return 最大排序值；表为空时返回 null。
     */
    @Query("SELECT MAX(sortOrder) FROM ${PhraseGroupEntity.TABLE_NAME}")
    suspend fun maxGroupSortOrder(): Int?

    /**
     * 统计指定分组下的条目数量（删除分组前/首次包装密钥前的一致性判断）。
     *
     * @param groupId 分组主键。
     * @return 条目数量。
     */
    @Query("SELECT COUNT(*) FROM ${PhraseEntryEntity.TABLE_NAME} WHERE groupId = :groupId")
    suspend fun countEntriesInGroup(groupId: Long): Int

    /**
     * 观察指定分组的原始条目（含密文，仅供 PhraseVaultManager 解密使用，不得直接交给 UI）。
     *
     * @param groupId 分组主键。
     * @return 按 `sortOrder ASC, id ASC` 排序的原始实体 Flow；分组不存在时发射空列表。
     */
    @Query(
        "SELECT * FROM ${PhraseEntryEntity.TABLE_NAME} WHERE groupId = :groupId " +
            "ORDER BY sortOrder ASC, id ASC"
    )
    fun observeEntriesRaw(groupId: Long): Flow<List<PhraseEntryEntity>>

    /**
     * 一次性读取指定分组的原始条目（含密文），供 Repository 搜索前校验整组条目形态。
     *
     * @param groupId 分组主键。
     * @return 按 `sortOrder ASC, id ASC` 排序的原始条目；分组不存在时返回空列表。
     */
    @Query(
        "SELECT * FROM ${PhraseEntryEntity.TABLE_NAME} WHERE groupId = :groupId " +
            "ORDER BY sortOrder ASC, id ASC"
    )
    suspend fun getEntriesRaw(groupId: Long): List<PhraseEntryEntity>

    /**
     * 按主键读取原始条目。
     *
     * @param id 条目主键。
     * @return 找到的条目实体；不存在返回 null。
     */
    @Query("SELECT * FROM ${PhraseEntryEntity.TABLE_NAME} WHERE id = :id LIMIT 1")
    suspend fun getEntry(id: Long): PhraseEntryEntity?

    /**
     * 插入新条目。
     *
     * @param entry 待插入实体；`id` 应为 0 以使用自增主键。
     * @return Room 生成的新行 id。
     */
    @Insert
    suspend fun insertEntry(entry: PhraseEntryEntity): Long

    /**
     * 按主键整体更新已有条目（替换密文或明文内容时使用）。
     *
     * @param entry 含完整字段的实体，`id` 必须已存在。
     */
    @Update
    suspend fun updateEntry(entry: PhraseEntryEntity)

    /**
     * 删除单条条目。
     *
     * @param id 条目主键。
     * @return 实际删除的行数（0 表示不存在）。
     */
    @Query("DELETE FROM ${PhraseEntryEntity.TABLE_NAME} WHERE id = :id")
    suspend fun deleteEntryRow(id: Long): Int

    /**
     * 删除指定分组下的全部条目（分组级联规则的显式实现）。
     *
     * @param groupId 分组主键。
     * @return 实际删除的条目数量。
     */
    @Query("DELETE FROM ${PhraseEntryEntity.TABLE_NAME} WHERE groupId = :groupId")
    suspend fun deleteEntriesInGroup(groupId: Long): Int

    /**
     * 读取指定分组内最大的条目 `sortOrder`。
     *
     * @param groupId 分组主键。
     * @return 最大排序值；组内无条目时返回 null。
     */
    @Query("SELECT MAX(sortOrder) FROM ${PhraseEntryEntity.TABLE_NAME} WHERE groupId = :groupId")
    suspend fun maxEntrySortOrder(groupId: Long): Int?

    /**
     * 在普通组内按标题或内容做明文 LIKE 搜索。
     *
     * 只应由仓库在确认分组为普通组后调用；加密组条目 `title/content` 为 null，不参与 LIKE，
     * 也不会触发密文解密。`pattern` 必须已由调用方转义 `\`、`%`、`_` 并用 `%` 包裹，
     * 查询使用 `ESCAPE '\'`。SQLite LIKE 对 ASCII 大小写不敏感。
     *
     * @param groupId 分组主键。
     * @param pattern 已转义并包裹的 LIKE 模式。
     * @return 匹配的原始条目，按 `sortOrder ASC, id ASC` 排序。
     */
    @Query(
        "SELECT * FROM ${PhraseEntryEntity.TABLE_NAME} WHERE groupId = :groupId " +
            "AND (title LIKE :pattern ESCAPE '\\' OR content LIKE :pattern ESCAPE '\\') " +
            "ORDER BY sortOrder ASC, id ASC"
    )
    suspend fun searchPlainEntries(groupId: Long, pattern: String): List<PhraseEntryEntity>
}
