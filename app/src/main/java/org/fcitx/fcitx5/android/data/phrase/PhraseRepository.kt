/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseCryptoConstants
import org.fcitx.fcitx5.android.data.phrase.db.PhraseDao
import org.fcitx.fcitx5.android.data.phrase.db.PhraseEntryEntity
import org.fcitx.fcitx5.android.data.phrase.db.PhraseGroupEntity
import java.util.Locale
import java.util.UUID

/** 密码包装密文最短长度：32 字节 DEK 明文 + 16 字节 GCM 标签；短于此长度无法是合法包装。 */
private const val PASSWORD_WRAP_MIN_PAYLOAD_BYTES: Int =
    PhraseCryptoConstants.KEY_SIZE_BYTES + PhraseCryptoConstants.TAG_SIZE_BITS / 8

/**
 * 常用语存储与策略入口。
 *
 * 本接口**不做任何加解密**：普通组读写明文，加密组的 `payload`/`nonce`/`cryptoVersion`
 * 由 PhraseVaultManager 生成后通过 [addEncryptedEntry]/[updateEncryptedEntry] 写入，并通过
 * [entriesRaw] 读出密文实体再在内存中解密。`title`/`content` 仅表示已解密的展示数据，
 * 不得把 [PhraseEntryEntity] 直接交给 UI。
 *
 * 策略保证（实现必须在事务内原子完成）：
 * - seed 幂等：普通组“常用语”与固定加密组“加密分组”；
 * - 全表最多一个 `encrypted=true` 组，该组不可改名、不可删除；
 * - 普通组名 trim 后不区分大小写唯一，且不得与固定加密组同名；
 * - 删除普通组时级联删除组内条目；
 * - 分组包装密钥元数据初始为 null/null/0，异常/不完整状态 fail-closed。
 */
interface PhraseRepository {
    /**
     * 观察全部分组（展示模型，不含包装密钥）。
     *
     * 排序：普通组按 `sortOrder`、`id` 升序，固定加密组始终排在最后。
     *
     * @return 分组列表 Flow；集合变化后重新发射。
     */
    fun groups(): Flow<List<PhraseGroup>>

    /**
     * 观察指定分组的原始条目实体（含密文）。
     *
     * **仅供 PhraseVaultManager 使用**：加密组必须解锁后在内存中解密，普通组可直接映射为
     * [PhraseEntry]；任何 UI 不得直接消费本方法的返回值。
     *
     * @param groupId 分组主键。
     * @return 按 `sortOrder`、`id` 升序的原始实体 Flow。
     */
    fun entriesRaw(groupId: Long): Flow<List<PhraseEntryEntity>>

    /**
     * 幂等初始化内置分组：首次初始化创建普通组“常用语”与固定加密组“加密分组”，
     * 加密组的包装密钥字段保持 null/null/0。
     *
     * 已有数据时：若加密组缺失则补建；不会复活用户已删除的普通组；若发现多于一个加密组、
     * 或已有普通组占用固定加密组名时 fail-closed 抛出 [PhraseException]。
     *
     * @throws PhraseException [PhraseError.MultipleEncryptedGroups] 表示数据库出现多个加密组；
     * [PhraseError.DuplicateGroupName] 表示已有普通组使用了固定加密组名（seed 不再插入同名加密组）。
     */
    suspend fun ensureSeedGroups()

    /**
     * 新建普通分组（只允许普通组；加密组固定唯一，不能通过本方法创建）。
     *
     * 固定加密组名始终保留：即使尚未执行 [ensureSeedGroups]，trim 后同名（不区分大小写）也会被拒绝，
     * 避免 pre-seed 状态下建出同名普通组、随后 seed 再插入同名加密组。
     *
     * @param name 原始分组名；校验并 trim 后保存。
     * @return 新分组 id。
     * @throws PhraseException [PhraseError.GroupNameEmpty]/[PhraseError.GroupNameTooLong] 名称非法；
     * [PhraseError.DuplicateGroupName] 与已有分组 trim 后不区分大小写重复，或使用了固定加密组名。
     */
    suspend fun createGroup(name: String): Long

    /**
     * 重命名普通分组；固定加密组不可改名，普通组也不能改名为固定加密组名。
     *
     * @param id 分组主键。
     * @param name 新分组名；校验并 trim 后保存。
     * @throws PhraseException [PhraseError.GroupNotFound] 分组不存在；
     * [PhraseError.EncryptedGroupProtected] 目标是固定加密组；
     * [PhraseError.GroupNameEmpty]/[PhraseError.GroupNameTooLong]/[PhraseError.DuplicateGroupName]。
     */
    suspend fun renameGroup(id: Long, name: String)

    /**
     * 删除普通分组并级联删除组内全部条目；固定加密组不可删除。
     *
     * 组内仍有条目时的“二次确认”由 UI 负责，本方法只做原子级联删除。
     *
     * @param id 分组主键。
     * @throws PhraseException [PhraseError.GroupNotFound] 分组不存在；
     * [PhraseError.EncryptedGroupProtected] 目标是固定加密组。
     */
    suspend fun deleteGroup(id: Long)

    /**
     * 在普通分组内新增明文条目。
     *
     * @param groupId 所属分组；必须是普通组。
     * @param title 原始标题；校验并 trim 后保存。
     * @param content 原始内容；不 trim，保持原样。
     * @return 新条目 id。
     * @throws PhraseException [PhraseError.GroupNotFound] 分组不存在；
     * [PhraseError.GroupNotPlain] 目标是加密组；
     * [PhraseError.EmptyTitle]/[PhraseError.TitleTooLong]/[PhraseError.EmptyContent]/[PhraseError.ContentTooLong]。
     */
    suspend fun addPlainEntry(groupId: Long, title: String, content: String): Long

    /**
     * 更新普通条目的标题与内容。
     *
     * @param entryId 条目主键。
     * @param title 原始标题；校验并 trim 后保存。
     * @param content 原始内容；不 trim，保持原样。
     * @throws PhraseException [PhraseError.EntryNotFound] 条目不存在；
     * [PhraseError.EntryNotPlain] 条目属于加密组或存储形态不是明文条目；
     * 以及标题/内容校验错误。
     */
    suspend fun updatePlainEntry(entryId: Long, title: String, content: String)

    /**
     * 在固定加密分组内新增密文条目。
     *
     * @param groupId 所属分组；必须是加密组。
     * @param uid 条目 UUID（供 AAD 使用；原样保存，调用方不得在校验后修改）。
     * @param payload AES-GCM 密文（含认证标签），非空；实现会拷贝保存。
     * @param nonce AES-GCM nonce，非空；实现会拷贝保存。
     * @param cryptoVersion 密文格式版本，必须 >= [PhraseLimits.MIN_CRYPTO_VERSION]。
     * @return 新条目 id。
     * @throws PhraseException [PhraseError.GroupNotFound]/[PhraseError.GroupNotEncrypted]/[PhraseError.InvalidUid]/
     * [PhraseError.InvalidPayload]/[PhraseError.InvalidNonce]/[PhraseError.InvalidCryptoVersion]。
     */
    suspend fun addEncryptedEntry(
        groupId: Long,
        uid: String,
        payload: ByteArray,
        nonce: ByteArray,
        cryptoVersion: Int,
    ): Long

    /**
     * 更新加密条目的密文、nonce 与版本；`uid`、分组、排序、创建时间保持不变。
     *
     * @param entryId 条目主键。
     * @param payload 新的 AES-GCM 密文，非空。
     * @param nonce 新的 nonce，非空。
     * @param cryptoVersion 新的密文格式版本，>= [PhraseLimits.MIN_CRYPTO_VERSION]。
     * @throws PhraseException [PhraseError.EntryNotFound]/[PhraseError.EntryNotEncrypted]/
     * [PhraseError.InvalidPayload]/[PhraseError.InvalidNonce]/[PhraseError.InvalidCryptoVersion]。
     */
    suspend fun updateEncryptedEntry(
        entryId: Long,
        payload: ByteArray,
        nonce: ByteArray,
        cryptoVersion: Int,
    )

    /**
     * 删除指定条目（普通与加密条目均可；加密条目的解锁校验由调用方负责）。
     *
     * @param entryId 条目主键。
     * @throws PhraseException [PhraseError.EntryNotFound] 条目不存在。
     */
    suspend fun deleteEntry(entryId: Long)

    /**
     * 读取加密分组的包装密钥元数据（不是 DEK 明文）。
     *
     * @param groupId 分组主键；必须是加密组。
     * @return 包装密钥元数据；初始状态为 `wrappedDek=null, wrapNonce=null, keyVersion=0`，
     * 返回值中的字节数组为防御性拷贝。
     * @throws PhraseException [PhraseError.GroupNotFound]/[PhraseError.GroupNotEncrypted]；
     * [PhraseError.KeyStateMismatch] 表示包装元数据不成对、wrappedDek/wrapNonce 为空 BLOB、
     * 无密钥却非零版本、或已有包装密钥但 keyVersion < 1（fail-closed）。
     */
    suspend fun getGroupSecret(groupId: Long): PhraseGroupSecret

    /**
     * 原子保存加密分组的包装 DEK 与 nonce。
     *
     * 仅允许以下情况：首次初始化（原无包装密钥、`keyVersion` 从 0 升至 >=1，且组内无条目），
     * 或提升 `keyVersion` 的重新包装（新版本必须严格大于已有版本）。
     *
     * @param groupId 分组主键；必须是加密组。
     * @param wrappedDek 被 KEK 包装后的 DEK 密文，非空；实现会拷贝保存。
     * @param wrapNonce 包装 nonce，非空；实现会拷贝保存。
     * @param keyVersion 新版本号，>= [PhraseLimits.MIN_KEY_VERSION]。
     * @throws PhraseException [PhraseError.GroupNotFound]/[PhraseError.GroupNotEncrypted]/
     * [PhraseError.InvalidWrappedDek]/[PhraseError.InvalidWrapNonce]/[PhraseError.InvalidKeyVersion]；
     * [PhraseError.KeyStateMismatch] 表示已有条目却无包装密钥、现有元数据不成对/为空 BLOB、
     * 或已有包装密钥但 keyVersion < 1（fail-closed）。
     */
    suspend fun saveWrappedDek(
        groupId: Long,
        wrappedDek: ByteArray,
        wrapNonce: ByteArray,
        keyVersion: Int,
    )

    /**
     * 为空加密组首次写入备用密码包装（纯密码初始化），并提升共享 `keyVersion` 至 1。
     *
     * 仅允许：分组是加密组、不存在任何指纹包装或密码包装、`keyVersion == 0` 且组内没有条目。
     * 任一条件不满足即 fail-closed，不覆盖已有 DEK 或条目。
     *
     * @param groupId 分组主键；必须是加密组。
     * @param wrappedDek 密码 KEK 包装后的 DEK 密文，长度至少为 32 字节 DEK + 16 字节 GCM 标签；
     * 实现会拷贝保存。
     * @param wrapNonce 密码包装 nonce，必须为 12 字节（96-bit GCM nonce）；实现会拷贝保存。
     * @param salt 密码 KDF 随机盐，长度必须为 [PhraseLimits.PASSWORD_SALT_SIZE_BYTES]。
     * @param iterations 密码 KDF 迭代次数，必须在
     * [PhraseLimits.MIN_PASSWORD_ITERATIONS]..[PhraseLimits.MAX_PASSWORD_ITERATIONS] 内。
     * @param keyVersion 共享包装密钥版本，首次必须为 [PhraseLimits.MIN_KEY_VERSION]。
     * @throws PhraseException [PhraseError.GroupNotFound]/[PhraseError.GroupNotEncrypted]/
     * [PhraseError.InvalidWrappedDek]/[PhraseError.InvalidWrapNonce]/[PhraseError.InvalidPasswordSalt]/
     * [PhraseError.InvalidPasswordIterations]/[PhraseError.InvalidKeyVersion]；
     * [PhraseError.KeyStateMismatch] 表示已有包装/条目或 `keyVersion` 非初始值。
     */
    suspend fun initializePasswordWrap(
        groupId: Long,
        wrappedDek: ByteArray,
        wrapNonce: ByteArray,
        salt: ByteArray,
        iterations: Int,
        keyVersion: Int,
    )

    /**
     * 设置或修改备用密码包装（不改变共享 `keyVersion` 与指纹包装）。
     *
     * 仅允许：分组是加密组、`keyVersion == expectedKeyVersion >= 1`，且已存在指纹包装或已有
     * 完整密码包装（纯密码组修改）。首次设置要求指纹包装完整；`expectedKeyVersion` 必须与库中
     * 当前值一致，避免与指纹包装版本脱节。
     *
     * @param groupId 分组主键；必须是加密组。
     * @param wrappedDek 密码 KEK 包装后的 DEK 密文，非空；实现会拷贝保存。
     * @param wrapNonce 密码包装 nonce，非空；实现会拷贝保存。
     * @param salt 密码 KDF 随机盐，长度必须为 [PhraseLimits.PASSWORD_SALT_SIZE_BYTES]。
     * @param iterations 密码 KDF 迭代次数，必须在合法范围内。
     * @param expectedKeyVersion 期望的当前共享 `keyVersion`（>= 1）。
     * @throws PhraseException 参数非法、分组不存在/非加密组，或状态/版本不一致时抛出。
     */
    suspend fun savePasswordWrap(
        groupId: Long,
        wrappedDek: ByteArray,
        wrapNonce: ByteArray,
        salt: ByteArray,
        iterations: Int,
        expectedKeyVersion: Int,
    )

    /**
     * 清除备用密码包装字段，保留共享 `keyVersion` 与指纹包装。
     *
     * 仅允许：分组是加密组、已有完整指纹包装且已有完整密码包装。纯密码组（无指纹包装）清除后
     * 将无法恢复 DEK/条目，因此 fail-closed；不完整字段同样拒绝。
     *
     * @param groupId 分组主键；必须是加密组。
     * @throws PhraseException [PhraseError.GroupNotFound]/[PhraseError.GroupNotEncrypted]；
     * [PhraseError.KeyStateMismatch] 表示缺少指纹包装、缺少密码包装或字段不完整。
     */
    suspend fun clearPasswordWrap(groupId: Long)

    /**
     * 在普通分组内按标题或内容做明文搜索（不参与加密组搜索；加密组由 PhraseVaultManager
     * 解锁后在内存中过滤）。
     *
     * 查询里的 `%`、`_`、`\` 会按字面量转义后再做 LIKE；空查询返回组内全部合法条目。
     * 搜索前会读取并校验组内**全部**条目形态，任一异常即 fail-closed，不会静默跳过异常行。
     *
     * @param groupId 分组主键；必须是普通组。
     * @param query 用户输入的关键词；不会修改大小写。
     * @return 匹配的已解密展示模型，按 `sortOrder`、`id` 升序；不会返回密文字段。
     * @throws PhraseException [PhraseError.GroupNotFound]/[PhraseError.GroupNotPlain]；
     * [PhraseError.EntryNotPlain] 表示组内存在形态异常的明文条目（整组 fail-closed）。
     */
    suspend fun searchPlainEntries(groupId: Long, query: String): List<PhraseEntry>
}

/**
 * 事务执行器抽象，把“读-判-写”策略放入同一事务执行。
 *
 * 生产实现使用 Room 事务（见 `RoomPhraseTransactionRunner`）；JVM 测试可注入互斥 fake。
 * 实现必须保证同一事务内代码块串行执行，并在抛出异常时回滚。
 */
interface PhraseTransactionRunner {
    /**
     * 在单个事务中执行 [block] 并返回其结果。
     *
     * @param block 事务内代码；可调用 DAO 的 `suspend` 方法。
     * @return [block] 的返回值。
     * @throws Exception [block] 抛出的任何异常；实现应回滚事务。
     */
    suspend fun <T> runInTransaction(block: suspend () -> T): T
}

/**
 * [PhraseRepository] 的默认实现：只负责持久化与策略，不接触 Android UI，不做加解密。
 *
 * 所有“先读后写”的操作都在 [PhraseTransactionRunner] 事务内执行，从而保证固定加密组唯一、
 * 组名唯一与条目级联一致。本类不持有明文缓存、不写日志，异常信息不含用户输入；
 * 线程安全依赖 DAO 与事务执行器，可在任意协程调度器上调用。
 *
 * @param dao 常用语 DAO；调用方不应绕过本仓库直接写实体。
 * @param transactionRunner 事务执行器；生产使用 Room 事务。
 * @param clock Unix 毫秒时钟，用于生成 `createdAt`/`updatedAt`；测试可注入确定性时钟。
 */
class DefaultPhraseRepository(
    private val dao: PhraseDao,
    private val transactionRunner: PhraseTransactionRunner,
    private val clock: () -> Long = System::currentTimeMillis,
) : PhraseRepository {

    /**
     * 观察全部分组，按普通组在前、加密组在后映射为展示模型。
     *
     * @return 分组展示模型 Flow。
     */
    override fun groups(): Flow<List<PhraseGroup>> =
        dao.observeGroups().map { entities ->
            entities.sortedWith(GROUP_ORDER).map { it.toModel() }
        }

    /**
     * 观察指定分组的原始条目实体（含密文），按 `sortOrder`、`id` 排序。
     *
     * @param groupId 分组主键。
     * @return 原始实体 Flow；仅供 PhraseVaultManager 使用。
     */
    override fun entriesRaw(groupId: Long): Flow<List<PhraseEntryEntity>> =
        dao.observeEntriesRaw(groupId).map { entities ->
            entities.sortedWith(ENTRY_ORDER)
        }

    /**
     * 事务内初始化内置分组；插入加密组前检查固定加密组名未被普通组占用。
     *
     * @throws PhraseException 数据库出现多个加密组时抛出 [PhraseError.MultipleEncryptedGroups]；
     * 已有普通组使用固定加密组名时抛出 [PhraseError.DuplicateGroupName] 并保持数据库不变。
     */
    override suspend fun ensureSeedGroups() {
        transactionRunner.runInTransaction {
            val existing = dao.getGroups()
            val encryptedGroups = existing.filter { it.encrypted }
            if (encryptedGroups.size > 1) {
                throw PhraseException(PhraseError.MultipleEncryptedGroups)
            }
            if (encryptedGroups.isEmpty()) {
                existing.ensureEncryptedNameAvailable()
            }
            val now = clock()
            if (existing.isEmpty()) {
                dao.insertGroup(
                    PhraseGroupEntity(
                        name = PhraseDefaults.DEFAULT_PLAIN_GROUP_NAME,
                        encrypted = false,
                        sortOrder = PhraseDefaults.DEFAULT_PLAIN_GROUP_SORT_ORDER,
                        createdAt = now,
                        updatedAt = now,
                    )
                )
                dao.insertGroup(
                    PhraseGroupEntity(
                        name = PhraseDefaults.ENCRYPTED_GROUP_NAME,
                        encrypted = true,
                        sortOrder = PhraseDefaults.ENCRYPTED_GROUP_SORT_ORDER,
                        createdAt = now,
                        updatedAt = now,
                    )
                )
            } else if (encryptedGroups.isEmpty()) {
                dao.insertGroup(
                    PhraseGroupEntity(
                        name = PhraseDefaults.ENCRYPTED_GROUP_NAME,
                        encrypted = true,
                        sortOrder = PhraseDefaults.ENCRYPTED_GROUP_SORT_ORDER,
                        createdAt = now,
                        updatedAt = now,
                    )
                )
            }
        }
    }

    /**
     * 事务内校验重名并创建普通分组。
     *
     * @param name 原始分组名。
     * @return 新分组 id。
     * @throws PhraseException 名称非法或重复时抛出对应 [PhraseError]。
     */
    override suspend fun createGroup(name: String): Long {
        val normalizedName = PhraseValidator.validateGroupName(name).valueOrThrow()
        return transactionRunner.runInTransaction {
            val existing = dao.getGroups()
            existing.ensureNameAvailable(normalizedName, ignoreId = null)
            val now = clock()
            val sortOrder = (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1
            dao.insertGroup(
                PhraseGroupEntity(
                    name = normalizedName,
                    encrypted = false,
                    sortOrder = sortOrder,
                    createdAt = now,
                    updatedAt = now,
                )
            )
        }
    }

    /**
     * 事务内校验并重命名普通分组；固定加密组被拒绝。
     *
     * @param id 分组主键。
     * @param name 新分组名。
     * @throws PhraseException 分组不存在、目标是加密组、名称非法或重复时抛出。
     */
    override suspend fun renameGroup(id: Long, name: String) {
        val normalizedName = PhraseValidator.validateGroupName(name).valueOrThrow()
        transactionRunner.runInTransaction {
            val group = dao.getGroup(id) ?: throw PhraseException(PhraseError.GroupNotFound)
            if (group.encrypted) {
                throw PhraseException(PhraseError.EncryptedGroupProtected)
            }
            dao.getGroups().ensureNameAvailable(normalizedName, ignoreId = id)
            dao.updateGroup(group.copy(name = normalizedName, updatedAt = clock()))
        }
    }

    /**
     * 事务内删除普通分组并显式级联删除条目；固定加密组被拒绝。
     *
     * @param id 分组主键。
     * @throws PhraseException 分组不存在或目标是加密组时抛出。
     */
    override suspend fun deleteGroup(id: Long) {
        transactionRunner.runInTransaction {
            val group = dao.getGroup(id) ?: throw PhraseException(PhraseError.GroupNotFound)
            if (group.encrypted) {
                throw PhraseException(PhraseError.EncryptedGroupProtected)
            }
            dao.deleteEntriesInGroup(id)
            if (dao.deleteGroupRow(id) == 0) {
                throw PhraseException(PhraseError.GroupNotFound)
            }
        }
    }

    /**
     * 事务内校验分组类型与输入后写入普通条目；标题 trim、内容原样保存。
     *
     * @param groupId 普通分组 id。
     * @param title 原始标题。
     * @param content 原始内容。
     * @return 新条目 id。
     * @throws PhraseException 分组/输入校验失败时抛出。
     */
    override suspend fun addPlainEntry(groupId: Long, title: String, content: String): Long {
        val normalizedTitle = PhraseValidator.validateTitle(title).valueOrThrow()
        val normalizedContent = PhraseValidator.validateContent(content).valueOrThrow()
        return transactionRunner.runInTransaction {
            val group = dao.getGroup(groupId) ?: throw PhraseException(PhraseError.GroupNotFound)
            if (group.encrypted) {
                throw PhraseException(PhraseError.GroupNotPlain)
            }
            val now = clock()
            val sortOrder = (dao.maxEntrySortOrder(groupId) ?: -1) + 1
            dao.insertEntry(
                PhraseEntryEntity(
                    uid = UUID.randomUUID().toString(),
                    groupId = groupId,
                    title = normalizedTitle,
                    content = normalizedContent,
                    sortOrder = sortOrder,
                    createdAt = now,
                    updatedAt = now,
                )
            )
        }
    }

    /**
     * 事务内校验条目形态与输入后更新普通条目，保留 uid/分组/排序/创建时间。
     *
     * @param entryId 条目主键。
     * @param title 原始标题。
     * @param content 原始内容。
     * @throws PhraseException 条目不存在/类型不符/输入非法时抛出。
     */
    override suspend fun updatePlainEntry(entryId: Long, title: String, content: String) {
        val normalizedTitle = PhraseValidator.validateTitle(title).valueOrThrow()
        val normalizedContent = PhraseValidator.validateContent(content).valueOrThrow()
        transactionRunner.runInTransaction {
            val entry = dao.getEntry(entryId) ?: throw PhraseException(PhraseError.EntryNotFound)
            val group = dao.getGroup(entry.groupId) ?: throw PhraseException(PhraseError.GroupNotFound)
            val isPlainShape = entry.payload == null &&
                entry.nonce == null &&
                entry.cryptoVersion == null &&
                entry.title != null &&
                entry.content != null
            if (group.encrypted || !isPlainShape) {
                throw PhraseException(PhraseError.EntryNotPlain)
            }
            dao.updateEntry(
                entry.copy(
                    title = normalizedTitle,
                    content = normalizedContent,
                    payload = null,
                    nonce = null,
                    cryptoVersion = null,
                    updatedAt = clock(),
                )
            )
        }
    }

    /**
     * 事务内校验分组类型与密文字段后写入加密条目；不执行加解密。
     *
     * @param groupId 加密分组 id。
     * @param uid 条目 UUID（AAD 绑定，原样保存）。
     * @param payload 密文（非空，保存拷贝）。
     * @param nonce nonce（非空，保存拷贝）。
     * @param cryptoVersion 密文版本（>= [PhraseLimits.MIN_CRYPTO_VERSION]）。
     * @return 新条目 id。
     * @throws PhraseException 分组/密文参数校验失败时抛出。
     */
    override suspend fun addEncryptedEntry(
        groupId: Long,
        uid: String,
        payload: ByteArray,
        nonce: ByteArray,
        cryptoVersion: Int,
    ): Long {
        validateEncryptedFields(uid, payload, nonce, cryptoVersion)
        val payloadCopy = payload.copyOf()
        val nonceCopy = nonce.copyOf()
        return transactionRunner.runInTransaction {
            val group = dao.getGroup(groupId) ?: throw PhraseException(PhraseError.GroupNotFound)
            if (!group.encrypted) {
                throw PhraseException(PhraseError.GroupNotEncrypted)
            }
            val now = clock()
            val sortOrder = (dao.maxEntrySortOrder(groupId) ?: -1) + 1
            dao.insertEntry(
                PhraseEntryEntity(
                    uid = uid,
                    groupId = groupId,
                    payload = payloadCopy,
                    nonce = nonceCopy,
                    cryptoVersion = cryptoVersion,
                    sortOrder = sortOrder,
                    createdAt = now,
                    updatedAt = now,
                )
            )
        }
    }

    /**
     * 事务内校验条目形态与密文字段后更新加密条目，保留 uid/分组/排序/创建时间。
     *
     * @param entryId 条目主键。
     * @param payload 新密文（非空，保存拷贝）。
     * @param nonce 新 nonce（非空，保存拷贝）。
     * @param cryptoVersion 新密文版本。
     * @throws PhraseException 条目不存在/类型不符/密文参数非法时抛出。
     */
    override suspend fun updateEncryptedEntry(
        entryId: Long,
        payload: ByteArray,
        nonce: ByteArray,
        cryptoVersion: Int,
    ) {
        validateEncryptedFields(uid = null, payload = payload, nonce = nonce, cryptoVersion = cryptoVersion)
        val payloadCopy = payload.copyOf()
        val nonceCopy = nonce.copyOf()
        transactionRunner.runInTransaction {
            val entry = dao.getEntry(entryId) ?: throw PhraseException(PhraseError.EntryNotFound)
            val group = dao.getGroup(entry.groupId) ?: throw PhraseException(PhraseError.GroupNotFound)
            val isEncryptedShape = entry.title == null &&
                entry.content == null &&
                entry.payload != null &&
                entry.nonce != null &&
                entry.cryptoVersion != null
            if (!group.encrypted || !isEncryptedShape) {
                throw PhraseException(PhraseError.EntryNotEncrypted)
            }
            dao.updateEntry(
                entry.copy(
                    title = null,
                    content = null,
                    payload = payloadCopy,
                    nonce = nonceCopy,
                    cryptoVersion = cryptoVersion,
                    updatedAt = clock(),
                )
            )
        }
    }

    /**
     * 事务内删除条目；不存在时抛出 [PhraseError.EntryNotFound]。
     *
     * @param entryId 条目主键。
     * @throws PhraseException 条目不存在时抛出。
     */
    override suspend fun deleteEntry(entryId: Long) {
        transactionRunner.runInTransaction {
            dao.getEntry(entryId) ?: throw PhraseException(PhraseError.EntryNotFound)
            if (dao.deleteEntryRow(entryId) == 0) {
                throw PhraseException(PhraseError.EntryNotFound)
            }
        }
    }

    /**
     * 读取加密分组包装密钥元数据并做 fail-closed 一致性校验。
     *
     * @param groupId 加密分组 id。
     * @return 包装元数据的防御性拷贝；初始为 null/null/0。
     * @throws PhraseException 分组不存在/非加密组/元数据不成对或初始版本异常时抛出。
     */
    override suspend fun getGroupSecret(groupId: Long): PhraseGroupSecret {
        val group = dao.getGroup(groupId) ?: throw PhraseException(PhraseError.GroupNotFound)
        if (!group.encrypted) {
            throw PhraseException(PhraseError.GroupNotEncrypted)
        }
        val passwordWrap = group.readPasswordWrap()
        val wrappedDek = group.wrappedDek
        val wrapNonce = group.wrapNonce
        if (wrappedDek == null && wrapNonce == null) {
            // 无指纹包装：要么是未初始化的空组（keyVersion=0 且无密码包装），要么是纯密码组
            // （keyVersion>=1 且密码包装完整）。其余组合一律视为状态不一致。
            if (passwordWrap == null && group.keyVersion != PhraseLimits.INITIAL_KEY_VERSION) {
                throw PhraseException(PhraseError.KeyStateMismatch)
            }
            return PhraseGroupSecret(
                wrappedDek = null,
                wrapNonce = null,
                keyVersion = group.keyVersion,
                passwordWrap = passwordWrap,
            )
        }
        if (wrappedDek == null || wrapNonce == null) {
            throw PhraseException(PhraseError.KeyStateMismatch)
        }
        if (wrappedDek.isEmpty() || wrapNonce.isEmpty()) {
            throw PhraseException(PhraseError.KeyStateMismatch)
        }
        if (group.keyVersion < PhraseLimits.MIN_KEY_VERSION) {
            throw PhraseException(PhraseError.KeyStateMismatch)
        }
        return PhraseGroupSecret(
            wrappedDek = wrappedDek.copyOf(),
            wrapNonce = wrapNonce.copyOf(),
            keyVersion = group.keyVersion,
            passwordWrap = passwordWrap,
        )
    }

    /**
     * 事务内保存包装 DEK 元数据；拒绝覆盖/降级已有版本，并在已有条目但无包装密钥时 fail-closed。
     *
     * @param groupId 加密分组 id。
     * @param wrappedDek 包装后的 DEK 密文（非空）。
     * @param wrapNonce 包装 nonce（非空）。
     * @param keyVersion 新版本号（>= 1）。
     * @throws PhraseException 分组/参数校验失败或元数据状态不一致时抛出。
     */
    override suspend fun saveWrappedDek(
        groupId: Long,
        wrappedDek: ByteArray,
        wrapNonce: ByteArray,
        keyVersion: Int,
    ) {
        if (wrappedDek.size < PASSWORD_WRAP_MIN_PAYLOAD_BYTES) {
            throw PhraseException(PhraseError.InvalidWrappedDek)
        }
        if (wrapNonce.size != PhraseCryptoConstants.NONCE_SIZE_BYTES) {
            throw PhraseException(PhraseError.InvalidWrapNonce)
        }
        if (keyVersion < PhraseLimits.MIN_KEY_VERSION) {
            throw PhraseException(PhraseError.InvalidKeyVersion)
        }
        val wrappedCopy = wrappedDek.copyOf()
        val nonceCopy = wrapNonce.copyOf()
        transactionRunner.runInTransaction {
            val group = dao.getGroup(groupId) ?: throw PhraseException(PhraseError.GroupNotFound)
            if (!group.encrypted) {
                throw PhraseException(PhraseError.GroupNotEncrypted)
            }
            val existingWrapped = group.wrappedDek
            val existingNonce = group.wrapNonce
            if (existingWrapped == null && existingNonce == null) {
                if (group.keyVersion != PhraseLimits.INITIAL_KEY_VERSION) {
                    throw PhraseException(PhraseError.KeyStateMismatch)
                }
                if (dao.countEntriesInGroup(groupId) > 0) {
                    throw PhraseException(PhraseError.KeyStateMismatch)
                }
            } else {
                if (existingWrapped == null || existingNonce == null) {
                    throw PhraseException(PhraseError.KeyStateMismatch)
                }
                if (existingWrapped.isEmpty() || existingNonce.isEmpty()) {
                    throw PhraseException(PhraseError.KeyStateMismatch)
                }
                if (group.keyVersion < PhraseLimits.MIN_KEY_VERSION) {
                    throw PhraseException(PhraseError.KeyStateMismatch)
                }
                if (keyVersion <= group.keyVersion) {
                    throw PhraseException(PhraseError.InvalidKeyVersion)
                }
            }
            dao.updateGroup(
                group.copy(
                    wrappedDek = wrappedCopy,
                    wrapNonce = nonceCopy,
                    keyVersion = keyVersion,
                    updatedAt = clock(),
                )
            )
        }
    }

    /**
     * 事务内首次写入备用密码包装；拒绝已有包装/条目、非加密组与非法参数。
     *
     * @param groupId 加密分组 id。
     * @param wrappedDek 密码包装后的 DEK 密文（至少 32 字节 DEK + 16 字节 GCM 标签）。
     * @param wrapNonce 密码包装 nonce（必须为 12 字节 GCM nonce）。
     * @param salt 密码 KDF 随机盐（16 字节）。
     * @param iterations 密码 KDF 迭代次数（合法范围）。
     * @param keyVersion 首次版本（固定为 1）。
     * @throws PhraseException 参数非法或状态不一致时抛出。
     */
    override suspend fun initializePasswordWrap(
        groupId: Long,
        wrappedDek: ByteArray,
        wrapNonce: ByteArray,
        salt: ByteArray,
        iterations: Int,
        keyVersion: Int,
    ) {
        requirePasswordWrapArgs(wrappedDek, wrapNonce, salt, iterations)
        if (keyVersion != PhraseLimits.MIN_KEY_VERSION) {
            throw PhraseException(PhraseError.InvalidKeyVersion)
        }
        val wrappedCopy = wrappedDek.copyOf()
        val nonceCopy = wrapNonce.copyOf()
        val saltCopy = salt.copyOf()
        transactionRunner.runInTransaction {
            val group = dao.getGroup(groupId) ?: throw PhraseException(PhraseError.GroupNotFound)
            if (!group.encrypted) {
                throw PhraseException(PhraseError.GroupNotEncrypted)
            }
            // readPasswordWrap 会拒绝不完整字段；返回非 null 表示已有密码包装。
            if (group.readPasswordWrap() != null ||
                group.wrappedDek != null ||
                group.wrapNonce != null ||
                group.keyVersion != PhraseLimits.INITIAL_KEY_VERSION
            ) {
                throw PhraseException(PhraseError.KeyStateMismatch)
            }
            if (dao.countEntriesInGroup(groupId) > 0) {
                throw PhraseException(PhraseError.KeyStateMismatch)
            }
            dao.initializePasswordWrap(
                id = groupId,
                wrappedDek = wrappedCopy,
                wrapNonce = nonceCopy,
                salt = saltCopy,
                iterations = iterations,
                keyVersion = keyVersion,
                updatedAt = clock(),
            )
        }
    }

    /**
     * 事务内设置/修改备用密码包装；不改变共享 keyVersion，要求已有指纹包装或完整密码包装。
     *
     * @param groupId 加密分组 id。
     * @param wrappedDek 密码包装后的 DEK 密文（至少 32 字节 DEK + 16 字节 GCM 标签）。
     * @param wrapNonce 密码包装 nonce（必须为 12 字节 GCM nonce）。
     * @param salt 密码 KDF 随机盐（16 字节）。
     * @param iterations 密码 KDF 迭代次数（合法范围）。
     * @param expectedKeyVersion 期望的当前共享版本（>= 1）。
     * @throws PhraseException 参数非法、分组类型不符或状态/版本不一致时抛出。
     */
    override suspend fun savePasswordWrap(
        groupId: Long,
        wrappedDek: ByteArray,
        wrapNonce: ByteArray,
        salt: ByteArray,
        iterations: Int,
        expectedKeyVersion: Int,
    ) {
        requirePasswordWrapArgs(wrappedDek, wrapNonce, salt, iterations)
        if (expectedKeyVersion < PhraseLimits.MIN_KEY_VERSION) {
            throw PhraseException(PhraseError.InvalidKeyVersion)
        }
        val wrappedCopy = wrappedDek.copyOf()
        val nonceCopy = wrapNonce.copyOf()
        val saltCopy = salt.copyOf()
        transactionRunner.runInTransaction {
            val group = dao.getGroup(groupId) ?: throw PhraseException(PhraseError.GroupNotFound)
            if (!group.encrypted) {
                throw PhraseException(PhraseError.GroupNotEncrypted)
            }
            val existingPassword = group.readPasswordWrap()
            val fingerprintAny = group.wrappedDek != null || group.wrapNonce != null
            val fingerprintComplete = group.wrappedDek != null &&
                group.wrapNonce != null &&
                group.wrappedDek.isNotEmpty() &&
                group.wrapNonce.isNotEmpty()
            if (fingerprintAny && !fingerprintComplete) {
                throw PhraseException(PhraseError.KeyStateMismatch)
            }
            if (group.keyVersion < PhraseLimits.MIN_KEY_VERSION ||
                group.keyVersion != expectedKeyVersion
            ) {
                throw PhraseException(PhraseError.KeyStateMismatch)
            }
            if (!fingerprintComplete && existingPassword == null) {
                throw PhraseException(PhraseError.KeyStateMismatch)
            }
            dao.updatePasswordWrap(
                id = groupId,
                wrappedDek = wrappedCopy,
                wrapNonce = nonceCopy,
                salt = saltCopy,
                iterations = iterations,
                updatedAt = clock(),
            )
        }
    }

    /**
     * 事务内清除备用密码包装；仅当指纹包装完整且密码包装完整时允许。
     *
     * @param groupId 加密分组 id。
     * @throws PhraseException 分组类型不符、缺少指纹包装或密码包装字段不完整时抛出。
     */
    override suspend fun clearPasswordWrap(groupId: Long) {
        transactionRunner.runInTransaction {
            val group = dao.getGroup(groupId) ?: throw PhraseException(PhraseError.GroupNotFound)
            if (!group.encrypted) {
                throw PhraseException(PhraseError.GroupNotEncrypted)
            }
            group.readPasswordWrap() ?: throw PhraseException(PhraseError.KeyStateMismatch)
            val fingerprintComplete = group.wrappedDek != null &&
                group.wrapNonce != null &&
                group.wrappedDek.isNotEmpty() &&
                group.wrapNonce.isNotEmpty()
            if (!fingerprintComplete) {
                throw PhraseException(PhraseError.KeyStateMismatch)
            }
            dao.clearPasswordWrap(id = groupId, updatedAt = clock())
        }
    }

    /**
     * 读取并校验密码包装字段；缺字段、空 BLOB、非法盐/迭代次数/版本时 fail-closed。
     *
     * @return 密码包装元数据（防御性拷贝）；所有字段均为 null 时返回 null。
     * @throws PhraseException 字段不完整或内容非法时抛出 [PhraseError.KeyStateMismatch]。
     */
    private fun PhraseGroupEntity.readPasswordWrap(): PhrasePasswordWrap? {
        val wrapped = passwordWrappedDek
        val nonce = passwordWrapNonce
        val salt = passwordSalt
        val iterations = passwordIterations
        if (wrapped == null && nonce == null && salt == null && iterations == null) {
            return null
        }
        if (wrapped == null || nonce == null || salt == null || iterations == null) {
            throw PhraseException(PhraseError.KeyStateMismatch)
        }
        if (wrapped.size < PASSWORD_WRAP_MIN_PAYLOAD_BYTES ||
            nonce.size != PhraseCryptoConstants.NONCE_SIZE_BYTES ||
            salt.size != PhraseLimits.PASSWORD_SALT_SIZE_BYTES ||
            iterations !in PhraseLimits.MIN_PASSWORD_ITERATIONS..PhraseLimits.MAX_PASSWORD_ITERATIONS ||
            keyVersion < PhraseLimits.MIN_KEY_VERSION
        ) {
            throw PhraseException(PhraseError.KeyStateMismatch)
        }
        return PhrasePasswordWrap(
            wrappedDek = wrapped.copyOf(),
            wrapNonce = nonce.copyOf(),
            salt = salt.copyOf(),
            iterations = iterations,
        )
    }

    /**
     * 校验写入密码包装的参数范围（不读取数据库）。
     *
     * @throws PhraseException 密文短于最小长度、nonce 非 12 字节、盐长度非 16 或迭代次数越界时抛出。
     */
    private fun requirePasswordWrapArgs(
        wrappedDek: ByteArray,
        wrapNonce: ByteArray,
        salt: ByteArray,
        iterations: Int,
    ) {
        if (wrappedDek.isEmpty()) {
            throw PhraseException(PhraseError.InvalidWrappedDek)
        }
        if (wrapNonce.isEmpty()) {
            throw PhraseException(PhraseError.InvalidWrapNonce)
        }
        if (salt.size != PhraseLimits.PASSWORD_SALT_SIZE_BYTES) {
            throw PhraseException(PhraseError.InvalidPasswordSalt)
        }
        if (iterations !in PhraseLimits.MIN_PASSWORD_ITERATIONS..PhraseLimits.MAX_PASSWORD_ITERATIONS) {
            throw PhraseException(PhraseError.InvalidPasswordIterations)
        }
    }

    /**
     * 事务内确认分组为普通组、校验组内全部条目形态后执行转义 LIKE 搜索，并映射为展示模型。
     *
     * @param groupId 普通分组 id。
     * @param query 原始搜索词。
     * @return 匹配的明文条目展示模型。
     * @throws PhraseException 分组不存在/非普通组/组内任一条目形态异常时抛出（整组 fail-closed）。
     */
    override suspend fun searchPlainEntries(groupId: Long, query: String): List<PhraseEntry> {
        val pattern = buildLikePattern(query)
        return transactionRunner.runInTransaction {
            val group = dao.getGroup(groupId) ?: throw PhraseException(PhraseError.GroupNotFound)
            if (group.encrypted) {
                throw PhraseException(PhraseError.GroupNotPlain)
            }
            dao.getEntriesRaw(groupId).forEach { it.toPlainModel() }
            dao.searchPlainEntries(groupId, pattern)
                .sortedWith(ENTRY_ORDER)
                .map { it.toPlainModel() }
        }
    }

    /**
     * 校验加密条目公共字段：uid（仅新增时）、密文、nonce 与版本。
     *
     * @param uid 新增时的 uid；更新时为 null 表示不校验。
     * @param payload 密文。
     * @param nonce nonce。
     * @param cryptoVersion 密文版本。
     * @throws PhraseException 字段非法时抛出对应 [PhraseError]。
     */
    private fun validateEncryptedFields(
        uid: String?,
        payload: ByteArray,
        nonce: ByteArray,
        cryptoVersion: Int,
    ) {
        if (uid != null && uid.isBlank()) {
            throw PhraseException(PhraseError.InvalidUid)
        }
        if (payload.isEmpty()) {
            throw PhraseException(PhraseError.InvalidPayload)
        }
        if (nonce.isEmpty()) {
            throw PhraseException(PhraseError.InvalidNonce)
        }
        if (cryptoVersion < PhraseLimits.MIN_CRYPTO_VERSION) {
            throw PhraseException(PhraseError.InvalidCryptoVersion)
        }
    }

    /**
     * 校验候选普通组名可用：无条件拒绝固定加密组名（即使尚未 seed），再检查现有分组重名。
     *
     * @param candidate 已 trim 的候选组名。
     * @param ignoreId 重命名时忽略自身 id；新建传 null。
     * @throws PhraseException 冲突或使用保留名称时抛出 [PhraseError.DuplicateGroupName]。
     */
    private fun List<PhraseGroupEntity>.ensureNameAvailable(candidate: String, ignoreId: Long?) {
        val normalizedCandidate = normalizeGroupName(candidate)
        if (normalizedCandidate == normalizeGroupName(PhraseDefaults.ENCRYPTED_GROUP_NAME)) {
            throw PhraseException(PhraseError.DuplicateGroupName)
        }
        val duplicate = any { group ->
            group.id != ignoreId && normalizeGroupName(group.name) == normalizedCandidate
        }
        if (duplicate) {
            throw PhraseException(PhraseError.DuplicateGroupName)
        }
    }

    /**
     * 校验 seed 即将插入的固定加密组名未被任何现有分组占用（trim 后不区分大小写）。
     *
     * @throws PhraseException 已有同名普通组时抛出 [PhraseError.DuplicateGroupName]，seed fail-closed。
     */
    private fun List<PhraseGroupEntity>.ensureEncryptedNameAvailable() {
        val reserved = normalizeGroupName(PhraseDefaults.ENCRYPTED_GROUP_NAME)
        if (any { normalizeGroupName(it.name) == reserved }) {
            throw PhraseException(PhraseError.DuplicateGroupName)
        }
    }

    /**
     * 将分组实体映射为不暴露包装密钥的展示模型。
     *
     * @return 分组展示模型。
     */
    private fun PhraseGroupEntity.toModel(): PhraseGroup = PhraseGroup(
        id = id,
        name = name,
        encrypted = encrypted,
        sortOrder = sortOrder,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    /**
     * 将明文条目实体映射为展示模型；遇到形态异常（缺标题/内容或混入密文字段）时 fail-closed。
     *
     * @return 已解密展示模型。
     * @throws PhraseException 条目形态异常时抛出 [PhraseError.EntryNotPlain]。
     */
    private fun PhraseEntryEntity.toPlainModel(): PhraseEntry {
        val plainTitle = title
        val plainContent = content
        val isPlainShape = payload == null &&
            nonce == null &&
            cryptoVersion == null &&
            plainTitle != null &&
            plainContent != null
        if (!isPlainShape) {
            throw PhraseException(PhraseError.EntryNotPlain)
        }
        return PhraseEntry(
            id = id,
            uid = uid,
            groupId = groupId,
            title = plainTitle,
            content = plainContent,
            sortOrder = sortOrder,
        )
    }
}

/**
 * 分组展示排序：普通组在前（按 sortOrder、id 升序），固定加密组始终最后。
 */
private val GROUP_ORDER: Comparator<PhraseGroupEntity> =
    compareBy<PhraseGroupEntity>({ it.encrypted }, { it.sortOrder }, { it.id })

/**
 * 条目排序：组内按 sortOrder、id 升序。
 */
private val ENTRY_ORDER: Comparator<PhraseEntryEntity> =
    compareBy<PhraseEntryEntity>({ it.sortOrder }, { it.id })

/**
 * 组名规范化：trim 后按 [Locale.ROOT] 小写，用于唯一性比较（不用于存储）。
 *
 * @param name 原始或已存储的组名。
 * @return 用于比较的规范化名称。
 */
private fun normalizeGroupName(name: String): String = name.trim().lowercase(Locale.ROOT)

/**
 * 取出校验值；失败时抛出带对应错误码的 [PhraseException]。
 *
 * @return 校验通过后的规范化文本。
 * @throws PhraseException 校验失败时抛出。
 */
private fun PhraseValidationResult<String>.valueOrThrow(): String = when (this) {
    is PhraseValidationResult.Valid -> value
    is PhraseValidationResult.Invalid -> throw PhraseException(error)
}

/**
 * 把用户搜索词转换为转义后的 LIKE 模式：转义 `\`、`%`、`_` 后用 `%` 包裹。
 *
 * @param query 原始搜索词。
 * @return 可安全传给 `LIKE ... ESCAPE '\'` 的模式。
 */
private fun buildLikePattern(query: String): String {
    val escaped = buildString {
        for (ch in query) {
            if (ch == '\\' || ch == '%' || ch == '_') {
                append('\\')
            }
            append(ch)
        }
    }
    return "%$escaped%"
}
