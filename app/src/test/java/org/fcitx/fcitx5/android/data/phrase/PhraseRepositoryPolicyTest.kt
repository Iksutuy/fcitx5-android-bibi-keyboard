/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import org.fcitx.fcitx5.android.data.phrase.db.PhraseDao
import org.fcitx.fcitx5.android.data.phrase.db.PhraseEntryEntity
import org.fcitx.fcitx5.android.data.phrase.db.PhraseGroupEntity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

/**
 * [DefaultPhraseRepository] 的策略测试（纯 JVM，使用 fake DAO，不依赖 Android/Room）。
 *
 * 固化计划要求的策略：seed 幂等与初始无 wrappedDek、固定加密组不可改名/删除、唯一加密组、
 * 普通组名 trim 后不区分大小写唯一、条目与分组类型匹配、删除分组级联删除条目、
 * getGroupSecret/saveWrappedDek 的初始状态与 fail-closed 元数据校验、明文组内 LIKE 搜索转义。
 */
class PhraseRepositoryPolicyTest {

    private lateinit var dao: FakePhraseDao
    private lateinit var repository: DefaultPhraseRepository
    private var now = 1_000L

    /** 每个用例使用全新的 fake DAO、仓库与确定性时钟。 */
    @Before
    fun setUp() {
        dao = FakePhraseDao()
        repository = DefaultPhraseRepository(
            dao = dao,
            transactionRunner = FakeTransactionRunner(),
            clock = { now },
        )
    }

    /** 读取当前分组快照。 */
    private suspend fun groups(): List<PhraseGroup> = repository.groups().first()

    /** 读取指定分组的原始条目快照。 */
    private suspend fun rawEntries(groupId: Long): List<PhraseEntryEntity> =
        repository.entriesRaw(groupId).first()

    /** 返回普通种子分组“常用语”的 id。 */
    private suspend fun defaultPlainId(): Long =
        groups().single { it.name == "常用语" && !it.encrypted }.id

    /** 返回固定加密分组“加密分组”的 id。 */
    private suspend fun encryptedId(): Long =
        groups().single { it.name == "加密分组" && it.encrypted }.id

    /** 断言给定挂起代码块抛出带指定错误码的 [PhraseException]。 */
    private suspend fun expectPhraseError(expected: PhraseError, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: PhraseException) {
            assertEquals("unexpected error code", expected, e.error)
            return
        }
        throw AssertionError("expected PhraseException($expected) but no exception was thrown")
    }

    /** 断言字节数组非空且与期望值逐字节相等。 */
    private fun assertBytesEquals(expected: ByteArray, actual: ByteArray?, message: String = "") {
        if (actual == null) {
            throw AssertionError("$message expected ${expected.size} bytes but was null")
        }
        assertArrayEquals(message, expected, actual)
    }

    /** 测试用 16 字节密码盐（内容固定但仅用于断言）。 */
    private val passwordSalt: ByteArray = ByteArray(PhraseLimits.PASSWORD_SALT_SIZE_BYTES) { (it + 1).toByte() }

    /** 测试用密码包装密文（非真实 AES-GCM，仅验证持久层策略）。 */
    private fun passwordWrapped(seed: Int, size: Int = 48): ByteArray = ByteArray(size) { (it + seed).toByte() }

    /** 测试用密码包装 nonce（12 字节）。 */
    private fun passwordNonce(seed: Int): ByteArray = ByteArray(12) { (it + seed).toByte() }

    /** 测试用合法迭代次数。 */
    private val passwordIterations: Int = PhraseLimits.MIN_PASSWORD_ITERATIONS

    /** seed 在空库中创建普通“常用语”与固定加密“加密分组”，重复调用幂等且初始无 wrappedDek。 */
    @Test
    fun seedCreatesBothGroupsIdempotentlyAndEncryptedSecretStartsEmpty() = runBlocking {
        repository.ensureSeedGroups()
        val first = groups()
        assertEquals(listOf("常用语", "加密分组"), first.map { it.name })
        assertFalse(first[0].encrypted)
        assertTrue(first[1].encrypted)
        assertEquals(1, first.count { it.encrypted })

        repository.ensureSeedGroups()
        assertEquals(first, groups())

        val secret = repository.getGroupSecret(first.single { it.encrypted }.id)
        assertNull(secret.wrappedDek)
        assertNull(secret.wrapNonce)
        assertEquals(PhraseLimits.INITIAL_KEY_VERSION, secret.keyVersion)
    }

    /** 已有普通组（尚未 seed）时，ensureSeedGroups 只补加密组，不重复创建、不重置用户数据。 */
    @Test
    fun seedAddsOnlyEncryptedGroupWhenPlainGroupsAlreadyExist() = runBlocking {
        val workId = repository.createGroup("工作")
        repository.ensureSeedGroups()

        val list = groups()
        assertEquals(listOf("工作", "加密分组"), list.map { it.name })
        assertEquals(1, list.count { it.encrypted })
        assertFalse(list.single { it.id == workId }.encrypted)

        repository.ensureSeedGroups()
        assertEquals(2, groups().size)
    }

    /** 用户删除默认普通组后，再次 seed 不会复活“常用语”，但缺失的固定加密组会被补回。 */
    @Test
    fun seedDoesNotRecreateDeletedDefaultPlainGroup() = runBlocking {
        repository.ensureSeedGroups()
        repository.deleteGroup(defaultPlainId())
        repository.createGroup("工作")

        repository.ensureSeedGroups()

        assertEquals(listOf("工作", "加密分组"), groups().map { it.name })
        assertEquals(1, groups().count { it.encrypted })
    }

    /** createGroup 只创建普通组；新组 sortOrder 递增且展示顺序为普通组在前、加密组固定在后。 */
    @Test
    fun createGroupOnlyCreatesPlainGroupsWithIncreasingSortOrder() = runBlocking {
        repository.ensureSeedGroups()
        val workId = repository.createGroup(" 工作 ")
        val studyId = repository.createGroup("学习")

        val list = groups()
        assertEquals(listOf("常用语", "工作", "学习", "加密分组"), list.map { it.name })
        val work = list.single { it.id == workId }
        val study = list.single { it.id == studyId }
        val defaultPlain = list.single { it.name == "常用语" }
        assertFalse(work.encrypted)
        assertFalse(study.encrypted)
        assertTrue(defaultPlain.sortOrder < work.sortOrder)
        assertTrue(work.sortOrder < study.sortOrder)
        assertEquals(1, list.count { it.encrypted })
        assertEquals(now, work.createdAt)
        assertEquals(now, work.updatedAt)
    }

    /** 普通组名 trim 后不区分大小写唯一，并禁止普通组冒用“加密分组”名称。 */
    @Test
    fun createGroupRejectsDuplicateAndReservedNames() = runBlocking {
        repository.ensureSeedGroups()
        repository.createGroup("Work")

        expectPhraseError(PhraseError.DuplicateGroupName) { repository.createGroup(" work ") }
        expectPhraseError(PhraseError.DuplicateGroupName) { repository.createGroup("常用语") }
        expectPhraseError(PhraseError.DuplicateGroupName) { repository.createGroup(" 加密分组 ") }

        assertEquals(3, groups().size)
    }

    /** pre-seed 状态下也禁止普通组使用固定加密组名，避免随后 seed 产生同名普通/加密组。 */
    @Test
    fun createGroupRejectsEncryptedGroupNameBeforeSeed() = runBlocking {
        expectPhraseError(PhraseError.DuplicateGroupName) {
            repository.createGroup("加密分组")
        }
        expectPhraseError(PhraseError.DuplicateGroupName) {
            repository.createGroup("  加密分组  ")
        }
        assertTrue(groups().isEmpty())
    }

    /** 新建普通组先校验名称，空白或超长都抛对应错误且不写入任何数据。 */
    @Test
    fun createGroupValidatesNameBeforeWriting() = runBlocking {
        expectPhraseError(PhraseError.GroupNameEmpty) { repository.createGroup(" \u3000 ") }
        expectPhraseError(PhraseError.GroupNameTooLong) { repository.createGroup("a".repeat(41)) }
        assertTrue(groups().isEmpty())
    }

    /** renameGroup 会 trim 新名称、更新 updatedAt，并保持 createdAt 不变。 */
    @Test
    fun renameGroupTrimsNameAndUpdatesTimestamp() = runBlocking {
        repository.ensureSeedGroups()
        val id = repository.createGroup("工作")
        val created = groups().single { it.id == id }

        now = 2_000L
        repository.renameGroup(id, "  工作 2  ")

        val renamed = groups().single { it.id == id }
        assertEquals("工作 2", renamed.name)
        assertEquals(created.createdAt, renamed.createdAt)
        assertEquals(2_000L, renamed.updatedAt)
    }

    /** 组名只改大小写时不算与自身重复，可以更新。 */
    @Test
    fun renameGroupAllowsCaseOnlyRenameOfSelf() = runBlocking {
        repository.ensureSeedGroups()
        val id = repository.createGroup("Work")

        repository.renameGroup(id, "WORK")

        assertEquals("WORK", groups().single { it.id == id }.name)
    }

    /** renameGroup 拒绝与其它组重复的名称、拒绝不存在分组，且失败时不修改原名。 */
    @Test
    fun renameGroupRejectsDuplicateAndMissingGroup() = runBlocking {
        repository.ensureSeedGroups()
        val workId = repository.createGroup("Work")
        val studyId = repository.createGroup("Study")

        expectPhraseError(PhraseError.DuplicateGroupName) { repository.renameGroup(studyId, " work ") }
        expectPhraseError(PhraseError.DuplicateGroupName) { repository.renameGroup(studyId, "加密分组") }
        expectPhraseError(PhraseError.GroupNotFound) { repository.renameGroup(9_999L, "其他") }

        assertEquals("Work", groups().single { it.id == workId }.name)
        assertEquals("Study", groups().single { it.id == studyId }.name)
    }

    /** pre-seed 状态下把普通组改名为固定加密组名同样必须被拒绝。 */
    @Test
    fun renameGroupRejectsEncryptedGroupNameBeforeSeed() = runBlocking {
        val workId = repository.createGroup("工作")

        expectPhraseError(PhraseError.DuplicateGroupName) {
            repository.renameGroup(workId, "加密分组")
        }
        assertEquals("工作", groups().single { it.id == workId }.name)
    }

    /** 固定加密组不可改名、不可删除，失败后分组保持原状。 */
    @Test
    fun encryptedGroupCannotBeRenamedOrDeleted() = runBlocking {
        repository.ensureSeedGroups()
        val id = encryptedId()
        val before = groups().single { it.id == id }

        expectPhraseError(PhraseError.EncryptedGroupProtected) { repository.renameGroup(id, "明文组") }
        expectPhraseError(PhraseError.EncryptedGroupProtected) { repository.deleteGroup(id) }

        assertEquals(before, groups().single { it.id == id })
    }

    /** 删除普通组会级联删除组内条目，不影响其它组；重复删除抛出 GroupNotFound。 */
    @Test
    fun deleteGroupCascadesEntriesAndLeavesOtherGroupsIntact() = runBlocking {
        repository.ensureSeedGroups()
        val workId = repository.createGroup("工作")
        val commonId = defaultPlainId()
        repository.addPlainEntry(workId, "标题1", "内容1")
        repository.addPlainEntry(workId, "标题2", "内容2")
        val keptEntryId = repository.addPlainEntry(commonId, "保留", "保留内容")
        assertEquals(2, rawEntries(workId).size)

        repository.deleteGroup(workId)

        assertEquals(listOf("常用语", "加密分组"), groups().map { it.name })
        assertTrue(rawEntries(workId).isEmpty())
        assertEquals(listOf(keptEntryId), rawEntries(commonId).map { it.id })
        expectPhraseError(PhraseError.GroupNotFound) { repository.deleteGroup(workId) }
    }

    /** addPlainEntry 校验后保存 trim 标题、原样内容、UUID uid 与递增 sortOrder。 */
    @Test
    fun addPlainEntryStoresTrimmedTitleRawContentAndMetadata() = runBlocking {
        repository.ensureSeedGroups()
        val plainId = defaultPlainId()
        now = 1_234L

        val firstId = repository.addPlainEntry(plainId, "  标题  ", "  内容\n第二行  ")

        val first = rawEntries(plainId).single()
        assertEquals(firstId, first.id)
        assertEquals(plainId, first.groupId)
        assertEquals("标题", first.title)
        assertEquals("  内容\n第二行  ", first.content)
        assertNull(first.payload)
        assertNull(first.nonce)
        assertNull(first.cryptoVersion)
        assertEquals(0, first.sortOrder)
        assertEquals(1_234L, first.createdAt)
        assertEquals(1_234L, first.updatedAt)
        assertNotNull(UUID.fromString(first.uid))

        now = 1_235L
        val secondId = repository.addPlainEntry(plainId, "标题2", "内容2")
        val entries = rawEntries(plainId)
        assertEquals(listOf(firstId, secondId), entries.map { it.id })
        assertEquals(listOf(0, 1), entries.map { it.sortOrder })
        assertNotEquals(entries[0].uid, entries[1].uid)
    }

    /** addPlainEntry 对非法输入与分组类型（加密组/不存在）抛出对应错误且不写入。 */
    @Test
    fun addPlainEntryValidatesInputAndGroupKind() = runBlocking {
        repository.ensureSeedGroups()
        val plainId = defaultPlainId()
        val encrypted = encryptedId()

        expectPhraseError(PhraseError.EmptyTitle) { repository.addPlainEntry(plainId, " ", "内容") }
        expectPhraseError(PhraseError.TitleTooLong) {
            repository.addPlainEntry(plainId, "a".repeat(121), "内容")
        }
        expectPhraseError(PhraseError.EmptyContent) { repository.addPlainEntry(plainId, "标题", "\t\n") }
        expectPhraseError(PhraseError.ContentTooLong) {
            repository.addPlainEntry(plainId, "标题", "a".repeat(8193))
        }
        expectPhraseError(PhraseError.GroupNotPlain) { repository.addPlainEntry(encrypted, "标题", "内容") }
        expectPhraseError(PhraseError.GroupNotFound) { repository.addPlainEntry(9_999L, "标题", "内容") }

        assertTrue(rawEntries(plainId).isEmpty())
        assertTrue(rawEntries(encrypted).isEmpty())
    }

    /** updatePlainEntry 替换标题/内容并更新 updatedAt，保留 uid、分组、排序与 createdAt。 */
    @Test
    fun updatePlainEntryUpdatesFieldsAndPreservesIdentity() = runBlocking {
        repository.ensureSeedGroups()
        val plainId = defaultPlainId()
        val id = repository.addPlainEntry(plainId, "旧标题", "旧内容")
        val before = rawEntries(plainId).single()

        now = 5_000L
        repository.updatePlainEntry(id, " 新标题 ", "新内容\n")

        val after = rawEntries(plainId).single()
        assertEquals("新标题", after.title)
        assertEquals("新内容\n", after.content)
        assertEquals(before.uid, after.uid)
        assertEquals(before.groupId, after.groupId)
        assertEquals(before.sortOrder, after.sortOrder)
        assertEquals(before.createdAt, after.createdAt)
        assertEquals(5_000L, after.updatedAt)
        assertNull(after.payload)
        assertNull(after.nonce)
        assertNull(after.cryptoVersion)

        expectPhraseError(PhraseError.EntryNotFound) {
            repository.updatePlainEntry(9_999L, "标题", "内容")
        }
        expectPhraseError(PhraseError.EmptyTitle) {
            repository.updatePlainEntry(id, "   ", "内容")
        }
        assertEquals("新标题", rawEntries(plainId).single().title)
    }

    /** addEncryptedEntry 只存密文形态（title/content 为 null），对输入做拷贝并校验 crypto 元数据。 */
    @Test
    fun addEncryptedEntryStoresOnlyCiphertextAndValidatesInputs() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        val plainId = defaultPlainId()
        val uid = UUID.randomUUID().toString()
        val payload = byteArrayOf(1, 2, 3, 4)
        val nonce = ByteArray(12) { it.toByte() }
        now = 7_000L

        val id = repository.addEncryptedEntry(encrypted, uid, payload, nonce, 1)
        payload[0] = 9
        nonce[0] = 9

        val raw = rawEntries(encrypted).single()
        assertEquals(id, raw.id)
        assertEquals(uid, raw.uid)
        assertEquals(encrypted, raw.groupId)
        assertNull(raw.title)
        assertNull(raw.content)
        assertBytesEquals(byteArrayOf(1, 2, 3, 4), raw.payload)
        assertBytesEquals(ByteArray(12) { it.toByte() }, raw.nonce)
        assertEquals(1, raw.cryptoVersion)
        assertEquals(0, raw.sortOrder)
        assertEquals(7_000L, raw.createdAt)
        assertEquals(7_000L, raw.updatedAt)

        now = 7_001L
        val secondId = repository.addEncryptedEntry(
            encrypted,
            UUID.randomUUID().toString(),
            byteArrayOf(5),
            byteArrayOf(6),
            1,
        )
        val entries = rawEntries(encrypted)
        assertEquals(listOf(id, secondId), entries.map { it.id })
        assertEquals(listOf(0, 1), entries.map { it.sortOrder })

        expectPhraseError(PhraseError.GroupNotEncrypted) {
            repository.addEncryptedEntry(plainId, uid, payload, nonce, 1)
        }
        expectPhraseError(PhraseError.GroupNotFound) {
            repository.addEncryptedEntry(9_999L, uid, payload, nonce, 1)
        }
        expectPhraseError(PhraseError.InvalidUid) {
            repository.addEncryptedEntry(encrypted, "  ", payload, nonce, 1)
        }
        expectPhraseError(PhraseError.InvalidPayload) {
            repository.addEncryptedEntry(encrypted, uid, ByteArray(0), nonce, 1)
        }
        expectPhraseError(PhraseError.InvalidNonce) {
            repository.addEncryptedEntry(encrypted, uid, payload, ByteArray(0), 1)
        }
        expectPhraseError(PhraseError.InvalidCryptoVersion) {
            repository.addEncryptedEntry(encrypted, uid, payload, nonce, 0)
        }
        assertEquals(2, rawEntries(encrypted).size)
    }

    /** updateEncryptedEntry 替换密文/nonce/version 并保留 uid、排序与创建时间；类型不匹配失败。 */
    @Test
    fun updateEncryptedEntryReplacesCiphertextAndPreservesIdentity() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        val plainId = defaultPlainId()
        val id = repository.addEncryptedEntry(
            encrypted,
            UUID.randomUUID().toString(),
            byteArrayOf(1),
            byteArrayOf(2),
            1,
        )
        val before = rawEntries(encrypted).single()
        val newPayload = byteArrayOf(7, 8)
        val newNonce = ByteArray(12) { (it + 1).toByte() }

        now = 8_000L
        repository.updateEncryptedEntry(id, newPayload, newNonce, 2)
        newPayload[0] = 0
        newNonce[0] = 0

        val after = rawEntries(encrypted).single()
        assertBytesEquals(byteArrayOf(7, 8), after.payload)
        assertBytesEquals(ByteArray(12) { (it + 1).toByte() }, after.nonce)
        assertEquals(2, after.cryptoVersion)
        assertNull(after.title)
        assertNull(after.content)
        assertEquals(before.uid, after.uid)
        assertEquals(before.sortOrder, after.sortOrder)
        assertEquals(before.createdAt, after.createdAt)
        assertEquals(8_000L, after.updatedAt)

        val plainEntryId = repository.addPlainEntry(plainId, "标题", "内容")
        expectPhraseError(PhraseError.EntryNotEncrypted) {
            repository.updateEncryptedEntry(plainEntryId, newPayload, newNonce, 1)
        }
        expectPhraseError(PhraseError.EntryNotPlain) {
            repository.updatePlainEntry(id, "标题", "内容")
        }
        expectPhraseError(PhraseError.EntryNotFound) {
            repository.updateEncryptedEntry(9_999L, newPayload, newNonce, 1)
        }
        expectPhraseError(PhraseError.InvalidPayload) {
            repository.updateEncryptedEntry(id, ByteArray(0), newNonce, 2)
        }
        expectPhraseError(PhraseError.InvalidNonce) {
            repository.updateEncryptedEntry(id, newPayload, ByteArray(0), 2)
        }
        expectPhraseError(PhraseError.InvalidCryptoVersion) {
            repository.updateEncryptedEntry(id, newPayload, newNonce, 0)
        }
        assertBytesEquals(byteArrayOf(7, 8), rawEntries(encrypted).single().payload)
    }

    /** deleteEntry 删除指定条目（普通与加密均可），再次删除抛出 EntryNotFound。 */
    @Test
    fun deleteEntryRemovesOnlyTargetEntry() = runBlocking {
        repository.ensureSeedGroups()
        val plainId = defaultPlainId()
        val encrypted = encryptedId()
        val firstId = repository.addPlainEntry(plainId, "标题1", "内容1")
        val secondId = repository.addPlainEntry(plainId, "标题2", "内容2")
        val encryptedEntryId = repository.addEncryptedEntry(
            encrypted,
            UUID.randomUUID().toString(),
            byteArrayOf(1),
            byteArrayOf(2),
            1,
        )

        repository.deleteEntry(firstId)

        assertEquals(listOf(secondId), rawEntries(plainId).map { it.id })
        expectPhraseError(PhraseError.EntryNotFound) { repository.deleteEntry(firstId) }
        assertNotNull(rawEntries(encrypted).single { it.id == encryptedEntryId })

        repository.deleteEntry(encryptedEntryId)
        assertTrue(rawEntries(encrypted).isEmpty())
    }

    /**
     * getGroupSecret 初始返回 null/null/0，saveWrappedDek 原子写入并返回拷贝；
     * 后续仅允许提升 keyVersion，覆盖同版本或降级被拒绝。
     */
    @Test
    fun groupSecretStartsEmptyThenPersistsWrappedDekWithMonotonicVersion() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        val plainId = defaultPlainId()

        val initial = repository.getGroupSecret(encrypted)
        assertNull(initial.wrappedDek)
        assertNull(initial.wrapNonce)
        assertEquals(0, initial.keyVersion)

        expectPhraseError(PhraseError.GroupNotEncrypted) { repository.getGroupSecret(plainId) }
        expectPhraseError(PhraseError.GroupNotFound) { repository.getGroupSecret(9_999L) }

        val wrapped = ByteArray(32) { (it + 10).toByte() }
        val nonce = ByteArray(12) { it.toByte() }
        now = 9_000L
        repository.saveWrappedDek(encrypted, wrapped, nonce, 1)
        wrapped[0] = 0
        nonce[0] = 0

        val secret = repository.getGroupSecret(encrypted)
        assertBytesEquals(ByteArray(32) { (it + 10).toByte() }, secret.wrappedDek)
        assertBytesEquals(ByteArray(12) { it.toByte() }, secret.wrapNonce)
        assertEquals(1, secret.keyVersion)
        assertEquals(9_000L, groups().single { it.id == encrypted }.updatedAt)

        secret.wrappedDek!![0] = 0
        assertBytesEquals(
            ByteArray(32) { (it + 10).toByte() },
            repository.getGroupSecret(encrypted).wrappedDek,
            "getGroupSecret must return defensive copies",
        )

        val wrapped2 = ByteArray(32) { 1 }
        val nonce2 = ByteArray(12) { 2 }
        now = 10_000L
        repository.saveWrappedDek(encrypted, wrapped2, nonce2, 2)
        assertEquals(2, repository.getGroupSecret(encrypted).keyVersion)

        expectPhraseError(PhraseError.InvalidKeyVersion) {
            repository.saveWrappedDek(encrypted, wrapped2, nonce2, 2)
        }
        expectPhraseError(PhraseError.InvalidKeyVersion) {
            repository.saveWrappedDek(encrypted, wrapped2, nonce2, 1)
        }
    }

    /** saveWrappedDek 校验分组类型、空密文/nonce 与非法 keyVersion，失败时不改变初始状态。 */
    @Test
    fun saveWrappedDekValidatesInputsAndGroupKind() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        val plainId = defaultPlainId()
        val wrapped = ByteArray(32) { 3 }
        val nonce = ByteArray(12) { 4 }

        expectPhraseError(PhraseError.GroupNotEncrypted) {
            repository.saveWrappedDek(plainId, wrapped, nonce, 1)
        }
        expectPhraseError(PhraseError.GroupNotFound) {
            repository.saveWrappedDek(9_999L, wrapped, nonce, 1)
        }
        expectPhraseError(PhraseError.InvalidWrappedDek) {
            repository.saveWrappedDek(encrypted, ByteArray(0), nonce, 1)
        }
        expectPhraseError(PhraseError.InvalidWrapNonce) {
            repository.saveWrappedDek(encrypted, wrapped, ByteArray(0), 1)
        }
        expectPhraseError(PhraseError.InvalidKeyVersion) {
            repository.saveWrappedDek(encrypted, wrapped, nonce, 0)
        }

        val secret = repository.getGroupSecret(encrypted)
        assertNull(secret.wrappedDek)
        assertNull(secret.wrapNonce)
        assertEquals(0, secret.keyVersion)
    }

    /** 已有加密条目但无 wrappedDek 时，首次 saveWrappedDek 必须 fail-closed，避免丢弃既有密文。 */
    @Test
    fun saveWrappedDekFailsClosedWhenEntriesExistWithoutWrappedKey() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        repository.addEncryptedEntry(
            encrypted,
            UUID.randomUUID().toString(),
            byteArrayOf(1),
            byteArrayOf(2),
            1,
        )

        expectPhraseError(PhraseError.KeyStateMismatch) {
            repository.saveWrappedDek(encrypted, ByteArray(32) { 1 }, ByteArray(12) { 2 }, 1)
        }
        assertNull(repository.getGroupSecret(encrypted).wrappedDek)
    }

    /** 加密组包装元数据只写了一半（wrappedDek 与 wrapNonce 不成对、无密钥却非零版本）时 fail-closed。 */
    @Test
    fun getGroupSecretRejectsInconsistentMetadata() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()

        val initial = dao.getGroup(encrypted)!!
        dao.updateGroup(initial.copy(wrapNonce = ByteArray(12) { 1 }))
        expectPhraseError(PhraseError.KeyStateMismatch) { repository.getGroupSecret(encrypted) }

        dao.updateGroup(initial.copy(wrapNonce = null, keyVersion = 1))
        expectPhraseError(PhraseError.KeyStateMismatch) { repository.getGroupSecret(encrypted) }
    }

    /** wrappedDek 或 wrapNonce 为空 BLOB 属于异常元数据，getGroupSecret 必须 fail-closed。 */
    @Test
    fun getGroupSecretRejectsEmptyWrappedBlob() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        val initial = dao.getGroup(encrypted)!!

        dao.updateGroup(
            initial.copy(
                wrappedDek = ByteArray(0),
                wrapNonce = ByteArray(12) { 1 },
                keyVersion = 1,
            )
        )
        expectPhraseError(PhraseError.KeyStateMismatch) { repository.getGroupSecret(encrypted) }

        dao.updateGroup(
            initial.copy(
                wrappedDek = ByteArray(32) { 1 },
                wrapNonce = ByteArray(0),
                keyVersion = 1,
            )
        )
        expectPhraseError(PhraseError.KeyStateMismatch) { repository.getGroupSecret(encrypted) }
    }

    /** 密码包装密文短于 48 字节（32B DEK + 16B tag）或 nonce 非 12 字节时，getGroupSecret fail-closed。 */
    @Test
    fun getGroupSecretRejectsMalformedPasswordWrapLengths() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        val initial = dao.getGroup(encrypted)!!

        dao.updateGroup(
            initial.copy(
                passwordWrappedDek = ByteArray(47) { 1 },
                passwordWrapNonce = ByteArray(12) { 2 },
                passwordSalt = ByteArray(PhraseLimits.PASSWORD_SALT_SIZE_BYTES) { 3 },
                passwordIterations = passwordIterations,
                keyVersion = PhraseLimits.MIN_KEY_VERSION,
            )
        )
        expectPhraseError(PhraseError.KeyStateMismatch) { repository.getGroupSecret(encrypted) }

        dao.updateGroup(
            initial.copy(
                passwordWrappedDek = ByteArray(PhraseLimits.PASSWORD_SALT_SIZE_BYTES * 3) { 1 },
                passwordWrapNonce = ByteArray(11) { 2 },
                passwordSalt = ByteArray(PhraseLimits.PASSWORD_SALT_SIZE_BYTES) { 3 },
                passwordIterations = passwordIterations,
                keyVersion = PhraseLimits.MIN_KEY_VERSION,
            )
        )
        expectPhraseError(PhraseError.KeyStateMismatch) { repository.getGroupSecret(encrypted) }
    }

    /** 已有包装密钥但 keyVersion=0 属于异常元数据，getGroupSecret 必须 fail-closed。 */
    @Test
    fun getGroupSecretRejectsWrappedKeyWithZeroKeyVersion() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        val initial = dao.getGroup(encrypted)!!
        dao.updateGroup(
            initial.copy(
                wrappedDek = ByteArray(32) { 1 },
                wrapNonce = ByteArray(12) { 2 },
                keyVersion = 0,
            )
        )

        expectPhraseError(PhraseError.KeyStateMismatch) { repository.getGroupSecret(encrypted) }
    }

    /** 已有包装密钥但 keyVersion=0 时 saveWrappedDek 不得静默覆盖/升级，必须 fail-closed。 */
    @Test
    fun saveWrappedDekRejectsExistingWrappedKeyWithZeroKeyVersion() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        val initial = dao.getGroup(encrypted)!!
        dao.updateGroup(
            initial.copy(
                wrappedDek = ByteArray(32) { 1 },
                wrapNonce = ByteArray(12) { 2 },
                keyVersion = 0,
            )
        )

        expectPhraseError(PhraseError.KeyStateMismatch) {
            repository.saveWrappedDek(encrypted, ByteArray(32) { 3 }, ByteArray(12) { 4 }, 1)
        }
        val unchanged = dao.getGroup(encrypted)!!
        assertEquals(0, unchanged.keyVersion)
        assertBytesEquals(ByteArray(32) { 1 }, unchanged.wrappedDek)
    }

    /** 已有空 wrappedDek/wrapNonce BLOB 时 saveWrappedDek 必须 fail-closed，不得覆盖异常元数据。 */
    @Test
    fun saveWrappedDekRejectsExistingEmptyWrappedBlob() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        val initial = dao.getGroup(encrypted)!!

        dao.updateGroup(
            initial.copy(
                wrappedDek = ByteArray(0),
                wrapNonce = ByteArray(12) { 2 },
                keyVersion = 1,
            )
        )
        expectPhraseError(PhraseError.KeyStateMismatch) {
            repository.saveWrappedDek(encrypted, ByteArray(32) { 3 }, ByteArray(12) { 4 }, 2)
        }
        assertEquals(1, dao.getGroup(encrypted)!!.keyVersion)

        dao.updateGroup(
            initial.copy(
                wrappedDek = ByteArray(32) { 1 },
                wrapNonce = ByteArray(0),
                keyVersion = 1,
            )
        )
        expectPhraseError(PhraseError.KeyStateMismatch) {
            repository.saveWrappedDek(encrypted, ByteArray(32) { 3 }, ByteArray(12) { 4 }, 2)
        }
    }

    /** 数据库被破坏出第二个加密组时，ensureSeedGroups 必须 fail-closed 而不是继续写入。 */
    @Test
    fun seedFailsClosedWhenMultipleEncryptedGroupsExist() = runBlocking {
        repository.ensureSeedGroups()
        dao.insertGroup(
            PhraseGroupEntity(
                name = "另一个加密组",
                encrypted = true,
                sortOrder = 5,
                createdAt = 1L,
                updatedAt = 1L,
            )
        )

        expectPhraseError(PhraseError.MultipleEncryptedGroups) { repository.ensureSeedGroups() }
    }

    /** 数据库已存在名为“加密分组”的普通组时，seed 不得再插入同名加密组，必须 fail-closed。 */
    @Test
    fun seedFailsClosedWhenPlainGroupUsesEncryptedGroupName() = runBlocking {
        val plainId = dao.insertGroup(
            PhraseGroupEntity(
                name = "加密分组",
                encrypted = false,
                sortOrder = 0,
                createdAt = 1L,
                updatedAt = 1L,
            )
        )

        expectPhraseError(PhraseError.DuplicateGroupName) { repository.ensureSeedGroups() }

        val list = groups()
        assertEquals(listOf(plainId), list.map { it.id })
        assertFalse(list.single().encrypted)
        assertEquals(0, list.count { it.encrypted })
    }

    /** 明文组内搜索匹配 title/content，转义 %、_ 与反斜杠；加密组与不存在组按策略拒绝。 */
    @Test
    fun searchPlainEntriesEscapesLikeWildcardsAndRejectsEncryptedGroup() = runBlocking {
        repository.ensureSeedGroups()
        val plainId = defaultPlainId()
        val encrypted = encryptedId()
        val literalPercent = repository.addPlainEntry(plainId, "密码 100%", "普通内容")
        val literalUnderscore = repository.addPlainEntry(plainId, "其他", "内容含 a_b 片段")
        val underscoreDistractor = repository.addPlainEntry(plainId, "普通", "axb 不应被下划线匹配")

        assertEquals(
            listOf(literalPercent, literalUnderscore, underscoreDistractor),
            repository.searchPlainEntries(plainId, "").map { it.id },
        )
        assertEquals(
            listOf(literalPercent),
            repository.searchPlainEntries(plainId, "100%").map { it.id },
        )
        assertEquals(
            listOf(literalUnderscore),
            repository.searchPlainEntries(plainId, "a_b").map { it.id },
        )
        assertEquals(
            listOf(literalPercent),
            repository.searchPlainEntries(plainId, "密码").map { it.id },
        )
        assertEquals(
            listOf(literalUnderscore),
            repository.searchPlainEntries(plainId, "a_b 片段").map { it.id },
        )
        assertTrue(repository.searchPlainEntries(plainId, "不存在").isEmpty())

        expectPhraseError(PhraseError.GroupNotPlain) { repository.searchPlainEntries(encrypted, "x") }
        expectPhraseError(PhraseError.GroupNotFound) { repository.searchPlainEntries(9_999L, "x") }
    }

    /** 搜索词中的反斜杠按字面量处理，不会被当成转义符吞掉或匹配任意内容。 */
    @Test
    fun searchPlainEntriesTreatsBackslashLiterally() = runBlocking {
        repository.ensureSeedGroups()
        val plainId = defaultPlainId()
        val pathEntry = repository.addPlainEntry(plainId, "路径 C:\\temp\\file", "反斜杠")
        repository.addPlainEntry(plainId, "普通", "无特殊字符")

        assertEquals(listOf(pathEntry), repository.searchPlainEntries(plainId, "\\").map { it.id })
        assertEquals(listOf(pathEntry), repository.searchPlainEntries(plainId, "C:\\temp").map { it.id })
        assertEquals(listOf(pathEntry), repository.searchPlainEntries(plainId, "\\temp\\").map { it.id })
    }

    /** 明文组内存在形态异常条目时，搜索必须校验整组并 fail-closed，不能静默跳过异常行。 */
    @Test
    fun searchPlainEntriesValidatesWholeGroupShape() = runBlocking {
        repository.ensureSeedGroups()
        val plainId = defaultPlainId()
        val validId = repository.addPlainEntry(plainId, "正常条目", "正常内容")
        dao.insertEntry(
            PhraseEntryEntity(
                uid = UUID.randomUUID().toString(),
                groupId = plainId,
                payload = byteArrayOf(1),
                nonce = byteArrayOf(2),
                cryptoVersion = 1,
                sortOrder = 99,
                createdAt = 1L,
                updatedAt = 1L,
            )
        )

        expectPhraseError(PhraseError.EntryNotPlain) {
            repository.searchPlainEntries(plainId, "不存在")
        }
        expectPhraseError(PhraseError.EntryNotPlain) {
            repository.searchPlainEntries(plainId, "正常")
        }
        expectPhraseError(PhraseError.EntryNotPlain) {
            repository.searchPlainEntries(plainId, "")
        }
        assertEquals(listOf(validId), rawEntries(plainId).filter { it.title != null }.map { it.id })
    }

    /** 并发创建同名普通组时事务串行化保证只有一个成功，另一个得到 DuplicateGroupName。 */
    @Test
    fun concurrentCreateGroupWithSameNameCreatesExactlyOne() = runBlocking {
        repository.ensureSeedGroups()
        dao.yieldOnGetGroups = true

        val results = listOf(
            async(Dispatchers.Default) { runCatching { repository.createGroup("并发组") } },
            async(Dispatchers.Default) { runCatching { repository.createGroup("并发组") } },
        ).awaitAll()

        assertEquals(1, results.count { it.isSuccess })
        val failure = results.single { it.isFailure }.exceptionOrNull()
        assertEquals(PhraseError.DuplicateGroupName, (failure as? PhraseException)?.error)
        assertEquals(1, groups().count { it.name == "并发组" })
        assertEquals(3, groups().size)
    }

    /** 并发调用 ensureSeedGroups 时事务串行化保证只产生一个加密组与一个默认普通组。 */
    @Test
    fun concurrentSeedGroupsCreateExactlyOneEncryptedGroup() = runBlocking {
        dao.yieldOnGetGroups = true

        val results = listOf(
            async(Dispatchers.Default) { runCatching { repository.ensureSeedGroups() } },
            async(Dispatchers.Default) { runCatching { repository.ensureSeedGroups() } },
        ).awaitAll()

        assertTrue(results.all { it.isSuccess })
        val list = groups()
        assertEquals(listOf("常用语", "加密分组"), list.map { it.name })
        assertEquals(1, list.count { it.encrypted })
    }

    /** searchPlainEntries 返回的是展示模型（不含密文字段），内容与标题与存储一致。 */
    @Test
    fun searchPlainEntriesReturnsDisplayModel() = runBlocking {
        repository.ensureSeedGroups()
        val plainId = defaultPlainId()
        val id = repository.addPlainEntry(plainId, "问候语", "你好，世界")

        val result = repository.searchPlainEntries(plainId, "你好").single()

        assertEquals(id, result.id)
        assertEquals(plainId, result.groupId)
        assertEquals("问候语", result.title)
        assertEquals("你好，世界", result.content)
        assertEquals(0, result.sortOrder)
        assertNotNull(UUID.fromString(result.uid))
    }

    /** 展示模型与实体的 toString 不得输出标题、内容、密文或包装密钥，避免进入日志/崩溃报告。 */
    @Test
    fun sensitiveModelsRedactSensitiveFieldsInToString() {
        val entry = PhraseEntry(
            id = 1L,
            uid = "uid-1",
            groupId = 2L,
            title = "敏感标题",
            content = "敏感内容",
            sortOrder = 0,
        )
        val entryText = entry.toString()
        assertFalse(entryText.contains("敏感标题"))
        assertFalse(entryText.contains("敏感内容"))

        val secret = PhraseGroupSecret(byteArrayOf(11, 12), byteArrayOf(13, 14), 1)
        assertEquals(
            "PhraseGroupSecret(wrappedDek=<redacted>, wrapNonce=<redacted>, keyVersion=1, passwordWrap=<redacted>)",
            secret.toString(),
        )
        val secretWithPassword = PhraseGroupSecret(
            wrappedDek = null,
            wrapNonce = null,
            keyVersion = 1,
            passwordWrap = PhrasePasswordWrap(
                wrappedDek = byteArrayOf(41, 42),
                wrapNonce = byteArrayOf(43, 44),
                salt = byteArrayOf(45, 46),
                iterations = 10_000,
            ),
        )
        val secretWithPasswordText = secretWithPassword.toString()
        assertFalse(secretWithPasswordText.contains("41, 42"))
        assertFalse(secretWithPasswordText.contains("43, 44"))
        assertFalse(secretWithPasswordText.contains("45, 46"))
        assertEquals(
            "PhrasePasswordWrap(wrappedDek=<redacted>, wrapNonce=<redacted>, salt=<redacted>, iterations=10000)",
            secretWithPassword.passwordWrap!!.toString(),
        )

        val entity = PhraseEntryEntity(
            id = 1L,
            uid = "uid-1",
            groupId = 2L,
            title = "敏感标题",
            content = "敏感内容",
            payload = byteArrayOf(21, 22),
            nonce = byteArrayOf(23, 24),
            cryptoVersion = 1,
            createdAt = 1L,
            updatedAt = 2L,
        )
        val entityText = entity.toString()
        assertFalse(entityText.contains("敏感标题"))
        assertFalse(entityText.contains("敏感内容"))
        assertFalse(entityText.contains("21, 22"))
        assertFalse(entityText.contains("23, 24"))

        val group = PhraseGroupEntity(
            id = 1L,
            name = "常用语",
            encrypted = true,
            wrappedDek = byteArrayOf(31, 32),
            wrapNonce = byteArrayOf(33, 34),
            keyVersion = 1,
            passwordWrappedDek = byteArrayOf(51, 52),
            passwordWrapNonce = byteArrayOf(53, 54),
            passwordSalt = byteArrayOf(55, 56),
            passwordIterations = 10_000,
            sortOrder = 0,
            createdAt = 1L,
            updatedAt = 2L,
        )
        val groupText = group.toString()
        assertFalse(groupText.contains("31, 32"))
        assertFalse(groupText.contains("33, 34"))
        assertFalse(groupText.contains("51, 52"))
        assertFalse(groupText.contains("53, 54"))
        assertFalse(groupText.contains("55, 56"))
        assertTrue(groupText.contains("passwordIterations=10000"))
    }

    /** 包装密钥元数据按字节内容比较与哈希，不依赖 ByteArray 引用相等。 */
    @Test
    fun groupSecretUsesContentEquality() {
        val first = PhraseGroupSecret(byteArrayOf(1, 2), byteArrayOf(3, 4), 1)
        val second = PhraseGroupSecret(byteArrayOf(1, 2), byteArrayOf(3, 4), 1)
        val different = PhraseGroupSecret(byteArrayOf(1, 2), byteArrayOf(3, 5), 1)

        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())
        assertNotEquals(first, different)
        assertNotEquals(first, PhraseGroupSecret(byteArrayOf(1, 2), byteArrayOf(3, 4), 2))

        val wrapFirst = PhrasePasswordWrap(
            wrappedDek = byteArrayOf(5, 6),
            wrapNonce = byteArrayOf(7, 8),
            salt = ByteArray(16) { it.toByte() },
            iterations = 10_000,
        )
        val wrapSecond = PhrasePasswordWrap(
            wrappedDek = byteArrayOf(5, 6),
            wrapNonce = byteArrayOf(7, 8),
            salt = ByteArray(16) { it.toByte() },
            iterations = 10_000,
        )
        val wrapDifferent = wrapSecond.copy(iterations = 10_001)
        assertEquals(wrapFirst, wrapSecond)
        assertEquals(wrapFirst.hashCode(), wrapSecond.hashCode())
        assertNotEquals(wrapFirst, wrapDifferent)
        assertEquals(
            PhraseGroupSecret(null, null, 1, wrapFirst),
            PhraseGroupSecret(null, null, 1, wrapSecond),
        )
        assertNotEquals(
            PhraseGroupSecret(null, null, 1, wrapFirst),
            PhraseGroupSecret(null, null, 1, wrapDifferent),
        )
    }

    /** 空加密组可用 initializePasswordWrap 纯密码初始化；字段持久化且返回防御性拷贝。 */
    @Test
    fun passwordWrapInitializesPasswordOnlyGroupAndPersistsDefensively() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        val wrapped = passwordWrapped(10)
        val nonce = passwordNonce(20)
        now = 5_000L

        repository.initializePasswordWrap(
            groupId = encrypted,
            wrappedDek = wrapped,
            wrapNonce = nonce,
            salt = passwordSalt,
            iterations = passwordIterations,
            keyVersion = PhraseLimits.MIN_KEY_VERSION,
        )
        wrapped[0] = 0
        nonce[0] = 0
        passwordSalt[0] = 0

        val secret = repository.getGroupSecret(encrypted)
        assertNull(secret.wrappedDek)
        assertNull(secret.wrapNonce)
        assertEquals(1, secret.keyVersion)
        val passwordWrap = secret.passwordWrap
        assertNotNull(passwordWrap)
        assertBytesEquals(passwordWrapped(10), passwordWrap!!.wrappedDek)
        assertBytesEquals(passwordNonce(20), passwordWrap.wrapNonce)
        assertBytesEquals(ByteArray(PhraseLimits.PASSWORD_SALT_SIZE_BYTES) { (it + 1).toByte() }, passwordWrap.salt)
        assertEquals(passwordIterations, passwordWrap.iterations)
        assertEquals(5_000L, groups().single { it.id == encrypted }.updatedAt)

        // 返回值必须是拷贝，修改不能影响数据库内容。
        passwordWrap.wrappedDek[0] = 0
        passwordWrap.wrapNonce[0] = 0
        passwordWrap.salt[0] = 0
        val reloaded = repository.getGroupSecret(encrypted).passwordWrap!!
        assertBytesEquals(passwordWrapped(10), reloaded.wrappedDek, "password wrap must be defensive copy")
        assertBytesEquals(passwordNonce(20), reloaded.wrapNonce, "password nonce must be defensive copy")
        assertBytesEquals(
            ByteArray(PhraseLimits.PASSWORD_SALT_SIZE_BYTES) { (it + 1).toByte() },
            reloaded.salt,
            "salt must be defensive copy",
        )

        // 已初始化后不得再次 initialize（避免覆盖已有密码包装或 keyVersion）。
        expectPhraseError(PhraseError.KeyStateMismatch) {
            repository.initializePasswordWrap(
                encrypted,
                passwordWrapped(11),
                passwordNonce(21),
                ByteArray(PhraseLimits.PASSWORD_SALT_SIZE_BYTES) { 9 },
                passwordIterations,
                1,
            )
        }
    }

    /** initializePasswordWrap 校验分组类型、无指纹包装、无条目与参数范围，失败不改变状态。 */
    @Test
    fun initializePasswordWrapFailsClosedOnInvalidArgumentsAndState() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        val plainId = defaultPlainId()

        expectPhraseError(PhraseError.GroupNotEncrypted) {
            repository.initializePasswordWrap(plainId, passwordWrapped(1), passwordNonce(1), passwordSalt, passwordIterations, 1)
        }
        expectPhraseError(PhraseError.GroupNotFound) {
            repository.initializePasswordWrap(9_999L, passwordWrapped(1), passwordNonce(1), passwordSalt, passwordIterations, 1)
        }
        expectPhraseError(PhraseError.InvalidWrappedDek) {
            repository.initializePasswordWrap(encrypted, ByteArray(0), passwordNonce(1), passwordSalt, passwordIterations, 1)
        }
        expectPhraseError(PhraseError.InvalidWrappedDek) {
            repository.initializePasswordWrap(encrypted, passwordWrapped(1, 47), passwordNonce(1), passwordSalt, passwordIterations, 1)
        }
        expectPhraseError(PhraseError.InvalidWrapNonce) {
            repository.initializePasswordWrap(encrypted, passwordWrapped(1), ByteArray(0), passwordSalt, passwordIterations, 1)
        }
        expectPhraseError(PhraseError.InvalidWrapNonce) {
            repository.initializePasswordWrap(encrypted, passwordWrapped(1), ByteArray(11), passwordSalt, passwordIterations, 1)
        }
        expectPhraseError(PhraseError.InvalidPasswordSalt) {
            repository.initializePasswordWrap(encrypted, passwordWrapped(1), passwordNonce(1), ByteArray(15), passwordIterations, 1)
        }
        expectPhraseError(PhraseError.InvalidPasswordIterations) {
            repository.initializePasswordWrap(encrypted, passwordWrapped(1), passwordNonce(1), passwordSalt, 9_999, 1)
        }
        expectPhraseError(PhraseError.InvalidPasswordIterations) {
            repository.initializePasswordWrap(
                encrypted,
                passwordWrapped(1),
                passwordNonce(1),
                passwordSalt,
                PhraseLimits.MAX_PASSWORD_ITERATIONS + 1,
                1,
            )
        }
        expectPhraseError(PhraseError.InvalidKeyVersion) {
            repository.initializePasswordWrap(encrypted, passwordWrapped(1), passwordNonce(1), passwordSalt, passwordIterations, 2)
        }
        expectPhraseError(PhraseError.InvalidKeyVersion) {
            repository.initializePasswordWrap(encrypted, passwordWrapped(1), passwordNonce(1), passwordSalt, passwordIterations, 0)
        }
        assertNull(repository.getGroupSecret(encrypted).passwordWrap)
        assertEquals(0, repository.getGroupSecret(encrypted).keyVersion)

        // 已有条目但无包装密钥：不得纯密码初始化。
        dao.insertEntry(
            PhraseEntryEntity(
                id = 0,
                uid = "uid-1",
                groupId = encrypted,
                payload = byteArrayOf(1),
                nonce = byteArrayOf(2),
                cryptoVersion = 1,
                createdAt = now,
                updatedAt = now,
            )
        )
        expectPhraseError(PhraseError.KeyStateMismatch) {
            repository.initializePasswordWrap(encrypted, passwordWrapped(1), passwordNonce(1), passwordSalt, passwordIterations, 1)
        }
        assertEquals(0, repository.getGroupSecret(encrypted).keyVersion)

        // 已存在指纹包装：不允许 initializePasswordWrap 覆盖/并列新 DEK。
        dao.deleteEntriesInGroup(encrypted)
        repository.saveWrappedDek(encrypted, passwordWrapped(30), passwordNonce(30), 1)
        expectPhraseError(PhraseError.KeyStateMismatch) {
            repository.initializePasswordWrap(encrypted, passwordWrapped(31), passwordNonce(31), passwordSalt, passwordIterations, 1)
        }
        assertNull(repository.getGroupSecret(encrypted).passwordWrap)
    }

    /** 指纹包装组首次设置密码包装、再次修改密码包装都不改变 keyVersion 与指纹包装。 */
    @Test
    fun savePasswordWrapKeepsSharedKeyVersionAndPersistsModification() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        val fingerprintWrapped = passwordWrapped(40, 64)
        val fingerprintNonce = passwordNonce(40)
        repository.saveWrappedDek(encrypted, fingerprintWrapped, fingerprintNonce, 1)

        now = 6_000L
        repository.savePasswordWrap(
            groupId = encrypted,
            wrappedDek = passwordWrapped(41),
            wrapNonce = passwordNonce(41),
            salt = passwordSalt,
            iterations = passwordIterations,
            expectedKeyVersion = 1,
        )
        val first = repository.getGroupSecret(encrypted)
        assertEquals(1, first.keyVersion)
        assertBytesEquals(fingerprintWrapped, first.wrappedDek)
        assertBytesEquals(fingerprintNonce, first.wrapNonce)
        assertBytesEquals(passwordWrapped(41), first.passwordWrap!!.wrappedDek)
        assertEquals(6_000L, groups().single { it.id == encrypted }.updatedAt)

        now = 7_000L
        val salt2 = ByteArray(PhraseLimits.PASSWORD_SALT_SIZE_BYTES) { (it + 9).toByte() }
        repository.savePasswordWrap(
            groupId = encrypted,
            wrappedDek = passwordWrapped(42),
            wrapNonce = passwordNonce(42),
            salt = salt2,
            iterations = passwordIterations + 1,
            expectedKeyVersion = 1,
        )
        val modified = repository.getGroupSecret(encrypted)
        assertEquals(1, modified.keyVersion)
        assertBytesEquals(fingerprintWrapped, modified.wrappedDek)
        assertBytesEquals(passwordWrapped(42), modified.passwordWrap!!.wrappedDek)
        assertBytesEquals(passwordNonce(42), modified.passwordWrap!!.wrapNonce)
        assertBytesEquals(salt2, modified.passwordWrap!!.salt)
        assertEquals(passwordIterations + 1, modified.passwordWrap!!.iterations)

        // 过期 keyVersion 不得写入，避免与指纹包装版本脱节。
        expectPhraseError(PhraseError.KeyStateMismatch) {
            repository.savePasswordWrap(
                encrypted,
                passwordWrapped(43),
                passwordNonce(43),
                salt2,
                passwordIterations,
                expectedKeyVersion = 2,
            )
        }
        assertBytesEquals(passwordWrapped(42), repository.getGroupSecret(encrypted).passwordWrap!!.wrappedDek)
    }

    /** 纯密码组修改密码包装不改 keyVersion；无包装组、普通组与参数错误全部拒绝。 */
    @Test
    fun savePasswordWrapAllowsPasswordOnlyModificationAndRejectsInvalidState() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        repository.initializePasswordWrap(
            encrypted,
            passwordWrapped(50),
            passwordNonce(50),
            passwordSalt,
            passwordIterations,
            1,
        )
        repository.savePasswordWrap(
            encrypted,
            passwordWrapped(51),
            passwordNonce(51),
            passwordSalt,
            passwordIterations + 5,
            expectedKeyVersion = 1,
        )
        val modified = repository.getGroupSecret(encrypted)
        assertEquals(1, modified.keyVersion)
        assertNull(modified.wrappedDek)
        assertBytesEquals(passwordWrapped(51), modified.passwordWrap!!.wrappedDek)
        assertEquals(passwordIterations + 5, modified.passwordWrap!!.iterations)

        // 新空组没有 DEK 包装，不得直接 savePasswordWrap（必须先 initializeWithPassword）。
        val freshId = dao.insertGroup(
            PhraseGroupEntity(
                name = "另一个组",
                encrypted = true,
                sortOrder = 5,
                createdAt = now,
                updatedAt = now,
            )
        )
        expectPhraseError(PhraseError.KeyStateMismatch) {
            repository.savePasswordWrap(freshId, passwordWrapped(52), passwordNonce(52), passwordSalt, passwordIterations, 1)
        }

        val plainId = defaultPlainId()
        expectPhraseError(PhraseError.GroupNotEncrypted) {
            repository.savePasswordWrap(plainId, passwordWrapped(52), passwordNonce(52), passwordSalt, passwordIterations, 1)
        }
        expectPhraseError(PhraseError.GroupNotFound) {
            repository.savePasswordWrap(9_999L, passwordWrapped(52), passwordNonce(52), passwordSalt, passwordIterations, 1)
        }
        expectPhraseError(PhraseError.InvalidPasswordSalt) {
            repository.savePasswordWrap(encrypted, passwordWrapped(52), passwordNonce(52), ByteArray(1), passwordIterations, 1)
        }
        expectPhraseError(PhraseError.InvalidPasswordIterations) {
            repository.savePasswordWrap(encrypted, passwordWrapped(52), passwordNonce(52), passwordSalt, 0, 1)
        }
        expectPhraseError(PhraseError.InvalidWrappedDek) {
            repository.savePasswordWrap(encrypted, ByteArray(0), passwordNonce(52), passwordSalt, passwordIterations, 1)
        }
        expectPhraseError(PhraseError.InvalidWrapNonce) {
            repository.savePasswordWrap(encrypted, passwordWrapped(52), ByteArray(0), passwordSalt, passwordIterations, 1)
        }
    }

    /** clearPasswordWrap 仅允许存在指纹包装的组清除密码包装；纯密码组/不完整状态 fail-closed。 */
    @Test
    fun clearPasswordWrapOnlyWhenFingerprintWrapRemains() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        repository.saveWrappedDek(encrypted, passwordWrapped(60, 64), passwordNonce(60), 1)
        repository.savePasswordWrap(encrypted, passwordWrapped(61), passwordNonce(61), passwordSalt, passwordIterations, 1)
        now = 8_000L

        repository.clearPasswordWrap(encrypted)
        val cleared = repository.getGroupSecret(encrypted)
        assertNull(cleared.passwordWrap)
        assertEquals(1, cleared.keyVersion)
        assertBytesEquals(passwordWrapped(60, 64), cleared.wrappedDek)
        assertEquals(8_000L, groups().single { it.id == encrypted }.updatedAt)

        // 已经清除后再清除：fail-closed，不静默成功。
        expectPhraseError(PhraseError.KeyStateMismatch) { repository.clearPasswordWrap(encrypted) }

        // 只有指纹包装、没有密码包装：不允许“清除”到不一致状态。
        expectPhraseError(PhraseError.KeyStateMismatch) { repository.clearPasswordWrap(encrypted) }

        // 纯密码组：清除会孤立 DEK 与数据，必须拒绝。
        val passwordOnly = dao.insertGroup(
            PhraseGroupEntity(
                name = "纯密码组",
                encrypted = true,
                sortOrder = 6,
                createdAt = now,
                updatedAt = now,
            )
        )
        repository.initializePasswordWrap(
            passwordOnly,
            passwordWrapped(62),
            passwordNonce(62),
            passwordSalt,
            passwordIterations,
            1,
        )
        expectPhraseError(PhraseError.KeyStateMismatch) { repository.clearPasswordWrap(passwordOnly) }
        assertNotNull(repository.getGroupSecret(passwordOnly).passwordWrap)

        val plainId = defaultPlainId()
        expectPhraseError(PhraseError.GroupNotEncrypted) { repository.clearPasswordWrap(plainId) }
        expectPhraseError(PhraseError.GroupNotFound) { repository.clearPasswordWrap(9_999L) }
    }

    /** getGroupSecret 对密码包装的缺字段、空 BLOB、非法盐/迭代次数/版本 fail-closed。 */
    @Test
    fun getGroupSecretRejectsIncompleteOrInvalidPasswordWrap() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        repository.saveWrappedDek(encrypted, passwordWrapped(70, 64), passwordNonce(70), 1)
        val base = dao.getGroup(encrypted)!!

        // 只写入部分密码字段。
        dao.updateGroup(base.copy(passwordWrappedDek = passwordWrapped(71)))
        expectPhraseError(PhraseError.KeyStateMismatch) { repository.getGroupSecret(encrypted) }

        dao.updateGroup(
            base.copy(
                passwordWrappedDek = passwordWrapped(71),
                passwordWrapNonce = passwordNonce(71),
                passwordSalt = passwordSalt,
                passwordIterations = null,
            )
        )
        expectPhraseError(PhraseError.KeyStateMismatch) { repository.getGroupSecret(encrypted) }

        dao.updateGroup(
            base.copy(
                passwordWrappedDek = ByteArray(0),
                passwordWrapNonce = passwordNonce(71),
                passwordSalt = passwordSalt,
                passwordIterations = passwordIterations,
            )
        )
        expectPhraseError(PhraseError.KeyStateMismatch) { repository.getGroupSecret(encrypted) }

        dao.updateGroup(
            base.copy(
                passwordWrappedDek = passwordWrapped(71),
                passwordWrapNonce = ByteArray(0),
                passwordSalt = passwordSalt,
                passwordIterations = passwordIterations,
            )
        )
        expectPhraseError(PhraseError.KeyStateMismatch) { repository.getGroupSecret(encrypted) }

        dao.updateGroup(
            base.copy(
                passwordWrappedDek = passwordWrapped(71),
                passwordWrapNonce = passwordNonce(71),
                passwordSalt = ByteArray(PhraseLimits.PASSWORD_SALT_SIZE_BYTES - 1),
                passwordIterations = passwordIterations,
            )
        )
        expectPhraseError(PhraseError.KeyStateMismatch) { repository.getGroupSecret(encrypted) }

        dao.updateGroup(
            base.copy(
                passwordWrappedDek = passwordWrapped(71),
                passwordWrapNonce = passwordNonce(71),
                passwordSalt = passwordSalt,
                passwordIterations = 0,
            )
        )
        expectPhraseError(PhraseError.KeyStateMismatch) { repository.getGroupSecret(encrypted) }

        dao.updateGroup(
            base.copy(
                passwordWrappedDek = passwordWrapped(71),
                passwordWrapNonce = passwordNonce(71),
                passwordSalt = passwordSalt,
                passwordIterations = PhraseLimits.MAX_PASSWORD_ITERATIONS + 1,
            )
        )
        expectPhraseError(PhraseError.KeyStateMismatch) { repository.getGroupSecret(encrypted) }

        // 密码包装字段完整但 keyVersion 为 0：不一致。
        dao.updateGroup(
            base.copy(
                keyVersion = 0,
                passwordWrappedDek = passwordWrapped(71),
                passwordWrapNonce = passwordNonce(71),
                passwordSalt = passwordSalt,
                passwordIterations = passwordIterations,
            )
        )
        expectPhraseError(PhraseError.KeyStateMismatch) { repository.getGroupSecret(encrypted) }

        // 恢复合法指纹包装组后，密码包装字段完整且版本共享即可读取。
        dao.updateGroup(base)
        repository.savePasswordWrap(encrypted, passwordWrapped(72), passwordNonce(72), passwordSalt, passwordIterations, 1)
        val secret = repository.getGroupSecret(encrypted)
        assertEquals(1, secret.keyVersion)
        assertNotNull(secret.wrappedDek)
        assertNotNull(secret.passwordWrap)
    }

    /** 已有纯密码包装的组不能再通过 saveWrappedDek 写入指纹包装（避免双 DEK/版本错配）。 */
    @Test
    fun saveWrappedDekRejectsPasswordOnlyGroup() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        repository.initializePasswordWrap(
            encrypted,
            passwordWrapped(80),
            passwordNonce(80),
            passwordSalt,
            passwordIterations,
            1,
        )
        expectPhraseError(PhraseError.KeyStateMismatch) {
            repository.saveWrappedDek(encrypted, passwordWrapped(81, 64), passwordNonce(81), 2)
        }
        val secret = repository.getGroupSecret(encrypted)
        assertNull(secret.wrappedDek)
        assertNotNull(secret.passwordWrap)
        assertEquals(1, secret.keyVersion)
    }
}

/**
 * 内存 fake [PhraseDao]：模拟 Room 自增主键、查询排序、Flow 重新发射、LIKE 匹配与删除级联所需的显式操作。
 *
 * 不模拟外键（级联由仓库显式调用 [deleteEntriesInGroup] 完成，另有 Room instrumented 测试验证）；
 * 仅用于 JVM 策略测试，所有调用都在测试协程中串行执行。
 */
private class FakePhraseDao : PhraseDao {
    private val groups = LinkedHashMap<Long, PhraseGroupEntity>()
    private val entries = LinkedHashMap<Long, PhraseEntryEntity>()
    private var nextGroupId = 1L
    private var nextEntryId = 1L
    private val groupsFlow = MutableStateFlow<List<PhraseGroupEntity>>(emptyList())
    private val entriesFlow = MutableStateFlow<List<PhraseEntryEntity>>(emptyList())

    /**
     * 测试钩子：为 true 时 [getGroups] 在读取前 `yield()`，放大“读-判-写”竞态，
     * 用于验证仓库把检查与写入放在同一事务执行器内。
     */
    var yieldOnGetGroups = false

    /** 按 DAO 查询排序生成分组快照：普通组在前，组内 sortOrder/id 升序。 */
    private fun sortedGroups(): List<PhraseGroupEntity> =
        groups.values.sortedWith(compareBy({ it.encrypted }, { it.sortOrder }, { it.id }))

    /** 按 DAO 查询排序生成条目快照：sortOrder/id 升序。 */
    private fun sortedEntries(): List<PhraseEntryEntity> =
        entries.values.sortedWith(compareBy({ it.sortOrder }, { it.id }))

    /** 将内存表快照推送给 Flow 观察者，模拟 Room 在写入后重新查询。 */
    private fun publish() {
        groupsFlow.value = sortedGroups()
        entriesFlow.value = sortedEntries()
    }

    /** 观察全部分组。 */
    override fun observeGroups(): Flow<List<PhraseGroupEntity>> = groupsFlow

    /** 读取分组快照；测试钩子开启时先让出执行权以放大并发竞态。 */
    override suspend fun getGroups(): List<PhraseGroupEntity> {
        if (yieldOnGetGroups) {
            yield()
        }
        return sortedGroups()
    }

    /** 按 id 读取分组。 */
    override suspend fun getGroup(id: Long): PhraseGroupEntity? = groups[id]

    /** 插入分组并分配自增 id。 */
    override suspend fun insertGroup(group: PhraseGroupEntity): Long {
        val id = if (group.id != 0L) group.id else nextGroupId++
        if (id >= nextGroupId) nextGroupId = id + 1
        groups[id] = group.copy(id = id)
        publish()
        return id
    }

    /** 整体替换已有分组。 */
    override suspend fun updateGroup(group: PhraseGroupEntity) {
        groups[group.id] = group
        publish()
    }

    /** 初始化密码包装并写入共享 keyVersion。 */
    override suspend fun initializePasswordWrap(
        id: Long,
        wrappedDek: ByteArray,
        wrapNonce: ByteArray,
        salt: ByteArray,
        iterations: Int,
        keyVersion: Int,
        updatedAt: Long,
    ) {
        val current = groups[id] ?: return
        groups[id] = current.copy(
            passwordWrappedDek = wrappedDek.copyOf(),
            passwordWrapNonce = wrapNonce.copyOf(),
            passwordSalt = salt.copyOf(),
            passwordIterations = iterations,
            keyVersion = keyVersion,
            updatedAt = updatedAt,
        )
        publish()
    }

    /** 更新密码包装（不改变 keyVersion）。 */
    override suspend fun updatePasswordWrap(
        id: Long,
        wrappedDek: ByteArray,
        wrapNonce: ByteArray,
        salt: ByteArray,
        iterations: Int,
        updatedAt: Long,
    ) {
        val current = groups[id] ?: return
        groups[id] = current.copy(
            passwordWrappedDek = wrappedDek.copyOf(),
            passwordWrapNonce = wrapNonce.copyOf(),
            passwordSalt = salt.copyOf(),
            passwordIterations = iterations,
            updatedAt = updatedAt,
        )
        publish()
    }

    /** 清除密码包装字段（保留 keyVersion 与指纹包装）。 */
    override suspend fun clearPasswordWrap(id: Long, updatedAt: Long) {
        val current = groups[id] ?: return
        groups[id] = current.copy(
            passwordWrappedDek = null,
            passwordWrapNonce = null,
            passwordSalt = null,
            passwordIterations = null,
            updatedAt = updatedAt,
        )
        publish()
    }

    /** 只删除分组行，不级联条目（级联由仓库显式执行）。 */
    override suspend fun deleteGroupRow(id: Long): Int {
        val removed = groups.remove(id) != null
        publish()
        return if (removed) 1 else 0
    }

    /** 返回当前最大分组 sortOrder。 */
    override suspend fun maxGroupSortOrder(): Int? = groups.values.maxOfOrNull { it.sortOrder }

    /** 统计组内条目数。 */
    override suspend fun countEntriesInGroup(groupId: Long): Int =
        entries.values.count { it.groupId == groupId }

    /** 观察指定分组的原始条目。 */
    override fun observeEntriesRaw(groupId: Long): Flow<List<PhraseEntryEntity>> =
        entriesFlow.map { list -> list.filter { it.groupId == groupId } }

    /** 一次性读取指定分组的原始条目快照。 */
    override suspend fun getEntriesRaw(groupId: Long): List<PhraseEntryEntity> =
        sortedEntries().filter { it.groupId == groupId }

    /** 按 id 读取条目。 */
    override suspend fun getEntry(id: Long): PhraseEntryEntity? = entries[id]

    /** 插入条目并分配自增 id。 */
    override suspend fun insertEntry(entry: PhraseEntryEntity): Long {
        val id = if (entry.id != 0L) entry.id else nextEntryId++
        if (id >= nextEntryId) nextEntryId = id + 1
        entries[id] = entry.copy(id = id)
        publish()
        return id
    }

    /** 整体替换已有条目。 */
    override suspend fun updateEntry(entry: PhraseEntryEntity) {
        entries[entry.id] = entry
        publish()
    }

    /** 删除单条条目。 */
    override suspend fun deleteEntryRow(id: Long): Int {
        val removed = entries.remove(id) != null
        publish()
        return if (removed) 1 else 0
    }

    /** 删除组内全部条目，返回删除数量。 */
    override suspend fun deleteEntriesInGroup(groupId: Long): Int {
        val ids = entries.values.filter { it.groupId == groupId }.map { it.id }
        ids.forEach { entries.remove(it) }
        publish()
        return ids.size
    }

    /** 返回组内最大条目 sortOrder。 */
    override suspend fun maxEntrySortOrder(groupId: Long): Int? =
        entries.values.filter { it.groupId == groupId }.maxOfOrNull { it.sortOrder }

    /** 模拟 SQLite LIKE（%/_、反斜杠转义、ASCII 大小写不敏感、% 可跨行）的明文搜索。 */
    override suspend fun searchPlainEntries(groupId: Long, pattern: String): List<PhraseEntryEntity> {
        val regex = likePatternToRegex(pattern)
        return sortedEntries().filter { entry ->
            entry.groupId == groupId && (
                entry.title?.let { regex.matches(it) } == true ||
                    entry.content?.let { regex.matches(it) } == true
                )
        }
    }

    /** 将 LIKE 模式转换为等价正则，仅用于 fake 与仓库转义逻辑的 JVM 测试。 */
    private fun likePatternToRegex(pattern: String): Regex {
        val regex = StringBuilder()
        var index = 0
        while (index < pattern.length) {
            val ch = pattern[index]
            when {
                ch == '\\' && index + 1 < pattern.length -> {
                    regex.append(Regex.escape(pattern[index + 1].toString()))
                    index += 2
                }
                ch == '\\' -> {
                    regex.append(Regex.escape("\\"))
                    index += 1
                }
                ch == '%' -> {
                    regex.append(".*")
                    index += 1
                }
                ch == '_' -> {
                    regex.append('.')
                    index += 1
                }
                else -> {
                    regex.append(Regex.escape(ch.toString()))
                    index += 1
                }
            }
        }
        return Regex(
            regex.toString(),
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )
    }
}

/**
 * JVM fake 事务执行器：用 [Mutex] 串行化事务代码块，模拟 Room 事务的互斥语义。
 *
 * 不模拟异常回滚；仓库在写入前完成全部校验，测试仅验证互斥与策略。
 */
private class FakeTransactionRunner : PhraseTransactionRunner {
    private val mutex = Mutex()

    /** 在互斥锁内执行给定代码块。 */
    override suspend fun <T> runInTransaction(block: suspend () -> T): T = mutex.withLock { block() }
}
