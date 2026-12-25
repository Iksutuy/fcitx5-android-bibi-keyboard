/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.fcitx.fcitx5.android.data.phrase.db.PhraseDao
import org.fcitx.fcitx5.android.data.phrase.db.PhraseDatabase
import org.fcitx.fcitx5.android.data.phrase.db.PhraseEntryEntity
import org.fcitx.fcitx5.android.data.phrase.db.PhraseGroupEntity
import org.fcitx.fcitx5.android.data.phrase.db.RoomPhraseTransactionRunner
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

/**
 * `phrasedb` 的 Room 内存数据库 instrumented 测试。
 *
 * 验证实体/索引/外键真实 Schema、Repository 事务策略、Flow 重新查询、LIKE 转义、
 * 密文条目存储形态与包装密钥元数据。**需要 Android 设备或模拟器运行**；
 * JVM 策略测试见 `PhraseRepositoryPolicyTest`。
 */
class PhraseDaoTest {
    private lateinit var database: PhraseDatabase
    private lateinit var dao: PhraseDao
    private lateinit var repository: DefaultPhraseRepository
    private var now = 1_000L

    /** 为每个用例创建独立的内存数据库与仓库，避免用例间状态泄漏。 */
    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, PhraseDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.phraseDao()
        repository = DefaultPhraseRepository(
            dao = dao,
            transactionRunner = RoomPhraseTransactionRunner(database),
            clock = { now },
        )
    }

    /** 关闭内存数据库，释放 Room 查询执行器。 */
    @After
    fun tearDown() {
        database.close()
    }

    /** 读取当前分组展示列表。 */
    private suspend fun groups(): List<PhraseGroup> = repository.groups().first()

    /** 返回固定加密分组 id。 */
    private suspend fun encryptedId(): Long = groups().single { it.encrypted }.id

    /** 返回普通种子分组“常用语”id。 */
    private suspend fun defaultPlainId(): Long = groups().single { it.name == "常用语" }.id

    /** 断言代码块抛出带指定错误码的 [PhraseException]。 */
    private suspend fun expectPhraseError(expected: PhraseError, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: PhraseException) {
            assertEquals(expected, e.error)
            return
        }
        throw AssertionError("expected PhraseException($expected) but no exception was thrown")
    }

    /** seed 幂等，Room 中仅两行分组，加密组包装密钥初始为 null/null/0。 */
    @Test
    fun seedIsIdempotentAndEncryptedSecretStartsEmpty() = runBlocking {
        repository.ensureSeedGroups()
        repository.ensureSeedGroups()

        val list = groups()
        assertEquals(listOf("常用语", "加密分组"), list.map { it.name })
        assertFalse(list[0].encrypted)
        assertTrue(list[1].encrypted)
        assertEquals(2, dao.getGroups().size)

        val secret = repository.getGroupSecret(list[1].id)
        assertNull(secret.wrappedDek)
        assertNull(secret.wrapNonce)
        assertEquals(PhraseLimits.INITIAL_KEY_VERSION, secret.keyVersion)
    }

    /** 固定加密组不可改名/删除；普通组名 trim 后不区分大小写唯一且不能用加密组名。 */
    @Test
    fun encryptedGroupIsProtectedAndPlainGroupNamesAreUnique() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()

        expectPhraseError(PhraseError.EncryptedGroupProtected) {
            repository.renameGroup(encrypted, "普通分组")
        }
        expectPhraseError(PhraseError.EncryptedGroupProtected) {
            repository.deleteGroup(encrypted)
        }

        repository.createGroup("Work")
        expectPhraseError(PhraseError.DuplicateGroupName) { repository.createGroup(" work ") }
        expectPhraseError(PhraseError.DuplicateGroupName) { repository.createGroup("加密分组") }
        assertEquals(listOf("常用语", "Work", "加密分组"), groups().map { it.name })
    }

    /** 普通条目通过 Room 落库，DAO Flow 按排序发射，LIKE 搜索转义 `%` 与 `_`。 */
    @Test
    fun plainEntriesPersistAndSearchEscapesLikeWildcards() = runBlocking {
        repository.ensureSeedGroups()
        val plain = defaultPlainId()
        val percentEntry = repository.addPlainEntry(plain, "折扣 100%", "a_b 内容")
        val otherEntry = repository.addPlainEntry(plain, "其他", "普通内容")

        assertEquals(
            listOf(percentEntry, otherEntry),
            dao.observeEntriesRaw(plain).first().map { it.id },
        )
        assertEquals(
            listOf(percentEntry),
            repository.searchPlainEntries(plain, "100%").map { it.id },
        )
        assertEquals(
            listOf(percentEntry),
            repository.searchPlainEntries(plain, "a_b").map { it.id },
        )

        val stored = dao.getEntry(percentEntry)!!
        assertEquals("折扣 100%", stored.title)
        assertEquals("a_b 内容", stored.content)
        assertNull(stored.payload)
        assertNull(stored.nonce)
        assertNull(stored.cryptoVersion)
        assertEquals(0, stored.sortOrder)
        assertEquals(1, dao.getEntry(otherEntry)!!.sortOrder)
        assertNotNull(UUID.fromString(stored.uid))
    }

    /** 搜索词中的反斜杠按字面量匹配；真实 SQLite ESCAPE 行为与 JVM fake 一致。 */
    @Test
    fun searchPlainEntriesTreatsBackslashLiterally() = runBlocking {
        repository.ensureSeedGroups()
        val plain = defaultPlainId()
        val pathEntry = repository.addPlainEntry(plain, "路径 C:\\temp\\file", "反斜杠")
        repository.addPlainEntry(plain, "普通", "无特殊字符")

        assertEquals(listOf(pathEntry), repository.searchPlainEntries(plain, "\\").map { it.id })
        assertEquals(listOf(pathEntry), repository.searchPlainEntries(plain, "C:\\temp").map { it.id })
        assertEquals(listOf(pathEntry), repository.searchPlainEntries(plain, "\\temp\\").map { it.id })
    }

    /** 普通组内存在形态异常条目（直接 DAO 写入）时，搜索校验整组并 fail-closed。 */
    @Test
    fun searchPlainEntriesFailsClosedOnMalformedGroupRow() = runBlocking {
        repository.ensureSeedGroups()
        val plain = defaultPlainId()
        repository.addPlainEntry(plain, "正常条目", "正常内容")
        dao.insertEntry(
            PhraseEntryEntity(
                uid = UUID.randomUUID().toString(),
                groupId = plain,
                payload = byteArrayOf(1),
                nonce = byteArrayOf(2),
                cryptoVersion = 1,
                createdAt = 1L,
                updatedAt = 1L,
            )
        )

        expectPhraseError(PhraseError.EntryNotPlain) {
            repository.searchPlainEntries(plain, "不存在")
        }
        expectPhraseError(PhraseError.EntryNotPlain) {
            repository.searchPlainEntries(plain, "")
        }
    }

    /** pre-seed 状态下也拒绝普通组使用固定加密组名。 */
    @Test
    fun createGroupRejectsEncryptedGroupNameBeforeSeed() = runBlocking {
        expectPhraseError(PhraseError.DuplicateGroupName) {
            repository.createGroup("加密分组")
        }
        assertTrue(groups().isEmpty())
    }

    /** 加密条目只存密文/nonce/版本，不能按明文更新；包装密钥保存后可读回。 */
    @Test
    fun encryptedEntriesStoreOnlyCiphertextAndPersistWrappedSecret() = runBlocking {
        repository.ensureSeedGroups()
        val encrypted = encryptedId()
        val uid = UUID.randomUUID().toString()
        val payload = ByteArray(48) { (it * 7).toByte() }
        val nonce = ByteArray(12) { (it + 1).toByte() }

        val entryId = repository.addEncryptedEntry(encrypted, uid, payload, nonce, 1)

        val stored = dao.getEntry(entryId)!!
        assertEquals(uid, stored.uid)
        assertNull(stored.title)
        assertNull(stored.content)
        assertArrayEquals(payload, stored.payload)
        assertArrayEquals(nonce, stored.nonce)
        assertEquals(1, stored.cryptoVersion)

        expectPhraseError(PhraseError.EntryNotPlain) {
            repository.updatePlainEntry(entryId, "标题", "内容")
        }
        expectPhraseError(PhraseError.GroupNotEncrypted) {
            repository.addEncryptedEntry(defaultPlainId(), uid, payload, nonce, 1)
        }

        val wrapped = ByteArray(60) { 3 }
        val wrapNonce = ByteArray(12) { 4 }
        repository.saveWrappedDek(encrypted, wrapped, wrapNonce, 1)
        val secret = repository.getGroupSecret(encrypted)
        assertArrayEquals(wrapped, secret.wrappedDek)
        assertArrayEquals(wrapNonce, secret.wrapNonce)
        assertEquals(1, secret.keyVersion)
        expectPhraseError(PhraseError.InvalidKeyVersion) {
            repository.saveWrappedDek(encrypted, wrapped, wrapNonce, 1)
        }
    }

    /** 已有加密条目但无 wrappedDek 时首次保存包装密钥必须 fail-closed。 */
    @Test
    fun savingWrappedSecretFailsClosedWhenEntriesExistWithoutKey() = runBlocking {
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
    }

    /** 删除普通组时仓库显式级联删除条目；直接删除父行时 SQLite 外键级联同样生效。 */
    @Test
    fun deletingGroupCascadesEntriesViaRepositoryAndForeignKey() = runBlocking {
        repository.ensureSeedGroups()
        val work = repository.createGroup("工作")
        val common = defaultPlainId()
        val workEntry = repository.addPlainEntry(work, "工作标题", "工作内容")
        val keptEntry = repository.addPlainEntry(common, "保留", "保留内容")

        repository.deleteGroup(work)

        assertNull(dao.getEntry(workEntry))
        assertEquals(listOf(keptEntry), dao.observeEntriesRaw(common).first().map { it.id })

        val parentId = dao.insertGroup(
            PhraseGroupEntity(
                name = "父组",
                encrypted = false,
                createdAt = 1L,
                updatedAt = 1L,
            )
        )
        val childId = dao.insertEntry(
            PhraseEntryEntity(
                uid = UUID.randomUUID().toString(),
                groupId = parentId,
                title = "标题",
                content = "内容",
                createdAt = 1L,
                updatedAt = 1L,
            )
        )
        assertEquals(1, dao.deleteGroupRow(parentId))
        assertNull(dao.getEntry(childId))
    }

    /** Room 事务在代码块抛异常时回滚已执行的写入。 */
    @Test
    fun roomTransactionRollsBackOnException() = runBlocking {
        val runner = RoomPhraseTransactionRunner(database)
        runCatching {
            runner.runInTransaction {
                dao.insertGroup(
                    PhraseGroupEntity(
                        name = "回滚组",
                        encrypted = false,
                        createdAt = 1L,
                        updatedAt = 1L,
                    )
                )
                throw IllegalStateException("force rollback")
            }
        }
        assertTrue(dao.getGroups().none { it.name == "回滚组" })
    }

    /** 写入后 groups()/entriesRaw() Flow 重新发射最新数据（增删改均可观察）。 */
    @Test
    fun flowsEmitLatestGroupsAndEntriesAfterMutations() = runBlocking {
        repository.ensureSeedGroups()
        val plain = defaultPlainId()
        assertEquals(listOf("常用语", "加密分组"), repository.groups().first().map { it.name })

        val entryId = repository.addPlainEntry(plain, "标题", "内容")
        assertEquals(listOf(entryId), repository.entriesRaw(plain).first().map { it.id })

        repository.updatePlainEntry(entryId, "新标题", "新内容")
        assertEquals("新标题", repository.entriesRaw(plain).first().single().title)

        repository.deleteEntry(entryId)
        assertTrue(repository.entriesRaw(plain).first().isEmpty())
    }

    /** 不存在分组/条目的操作统一 fail-closed 抛出明确错误码。 */
    @Test
    fun missingGroupsAndEntriesFailClosed() = runBlocking {
        expectPhraseError(PhraseError.GroupNotFound) { repository.getGroupSecret(12_345L) }
        expectPhraseError(PhraseError.GroupNotFound) { repository.deleteGroup(12_345L) }
        expectPhraseError(PhraseError.EntryNotFound) { repository.deleteEntry(12_345L) }
        expectPhraseError(PhraseError.GroupNotFound) {
            repository.searchPlainEntries(12_345L, "关键词")
        }
    }
}
