/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import org.fcitx.fcitx5.android.data.phrase.PhraseEntry
import org.fcitx.fcitx5.android.data.phrase.PhraseError
import org.fcitx.fcitx5.android.data.phrase.PhraseException
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup
import org.fcitx.fcitx5.android.data.phrase.PhraseGroupSecret
import org.fcitx.fcitx5.android.data.phrase.PhraseLimits
import org.fcitx.fcitx5.android.data.phrase.PhraseRepository
import org.fcitx.fcitx5.android.data.phrase.db.PhraseEntryEntity
import org.fcitx.fcitx5.android.data.phrase.db.PhraseGroupEntity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * [PhraseVaultManager] 的 JVM 行为测试。
 *
 * 使用 fake repository（仅实现管理器使用的加密路径）、[FakePhraseKeyProvider] 与
 * [FakePhraseCrypto]（真实 AES-GCM + 调用记录）覆盖：首次初始化只在认证成功后生成/包装/落库
 * DEK、重启读取 wrappedDek、并发首解串行化且不覆盖 wrappedDek、pending handle 一次性/取消/过期/
 * 状态变化、锁定与 lockAll 清空、lockEpoch 锁定竞态（prepare/lockAll、saveWrappedDek 后、UNWRAP
 * prepare/complete）、统一 60s 超时入口（remainingTtlMs/sweepExpired）、硬件保护转发、handle/输出
 * toString 脱敏、AAD 绑定、条目 roundtrip/篡改 fail-closed、已有条目无 wrapped fail-closed、
 * Activity/IME 共用同一 manager 持有器。
 */
class PhraseVaultManagerTest {

    /** 可手动推进的单调毫秒时钟。 */
    private class FakeClock(var now: Long = 0L) {
        /** 推进时钟 [ms] 毫秒。 */
        fun advance(ms: Long) {
            now += ms
        }
    }

    /** fake 时钟；同时传给 vault 与 manager 以测试会话/pending 过期。 */
    private val clock = FakeClock()

    /** 仅支持加密分组读写路径的内存 fake repository。 */
    private lateinit var repository: FakePhraseRepository

    /** 记录调用与 AAD 的软件 KEK provider。 */
    private lateinit var keyProvider: FakePhraseKeyProvider

    /** 委托真实 AES-GCM 的 crypto fake。 */
    private lateinit var crypto: FakePhraseCrypto

    /** 被测会话。 */
    private lateinit var vault: PhraseVault

    /** 被测管理器。 */
    private lateinit var manager: PhraseVaultManager

    /** 每个测试重置 fake 组件；不初始化 Android 依赖。 */
    @Before
    fun setUp() {
        repository = FakePhraseRepository(clock = clock::now)
        keyProvider = FakePhraseKeyProvider()
        crypto = FakePhraseCrypto()
        vault = PhraseVault(clock = clock::now)
        manager = PhraseVaultManager(
            repository = repository,
            keyProvider = keyProvider,
            crypto = crypto,
            vault = vault,
            clock = clock::now,
        )
    }

    /** 断言 [block] 抛出带指定错误码的 [PhraseException]。 */
    private suspend fun expectPhraseError(expected: PhraseError, block: suspend () -> Unit) {
        val thrown = try {
            block()
            null
        } catch (e: PhraseException) {
            e
        }
        assertTrue("expected PhraseException($expected) but none was thrown", thrown != null)
        assertEquals(expected, thrown!!.error)
    }

    /** 断言 [block] 抛出带指定错误码的 [PhraseVaultException]。 */
    private suspend fun expectVaultError(expected: PhraseVaultError, block: suspend () -> Unit) {
        val thrown = try {
            block()
            null
        } catch (e: PhraseVaultException) {
            e
        }
        assertTrue("expected PhraseVaultException($expected) but none was thrown", thrown != null)
        assertEquals(expected, thrown!!.error)
    }

    /** 断言 [block] 抛出带指定错误码的 [PhraseKeyException]。 */
    private suspend fun expectKeyError(expected: PhraseKeyError, block: suspend () -> Unit) {
        val thrown = try {
            block()
            null
        } catch (e: PhraseKeyException) {
            e
        }
        assertTrue("expected PhraseKeyException($expected) but none was thrown", thrown != null)
        assertEquals(expected, thrown!!.error)
    }

    /** 断言非 suspend 代码块抛出带指定错误码的 [PhraseCryptoException]。 */
    private fun expectCryptoError(expected: PhraseCryptoError, block: () -> Unit) {
        val thrown = try {
            block()
            null
        } catch (e: PhraseCryptoException) {
            e
        }
        assertTrue("expected PhraseCryptoException($expected) but none was thrown", thrown != null)
        assertEquals(expected, thrown!!.error)
    }

    /** 断言 [block] 抛出 [IllegalArgumentException]。 */
    private fun expectIllegalArgument(block: () -> Unit) {
        val thrown = try {
            block()
            false
        } catch (e: IllegalArgumentException) {
            true
        }
        assertTrue("expected IllegalArgumentException", thrown)
    }

    /** 断言 Result 失败且原因是指定 [PhraseVaultError]。 */
    private fun expectVaultFailure(result: Result<Unit>, expected: PhraseVaultError) {
        val error = result.exceptionOrNull()
        assertNotNull("expected failure but was success", error)
        assertTrue("expected PhraseVaultException but was $error", error is PhraseVaultException)
        assertEquals(expected, (error as PhraseVaultException).error)
    }

    /** 解锁指定加密分组；断言认证准备与完成都成功。 */
    private suspend fun unlock(groupId: Long = 1L): PhraseUnlockPrepare.Authenticate {
        val prepared = manager.prepareUnlock(groupId)
        assertTrue("expected Authenticate but was $prepared", prepared is PhraseUnlockPrepare.Authenticate)
        val auth = prepared as PhraseUnlockPrepare.Authenticate
        val result = manager.completeUnlock(groupId, auth.handle, auth.cipher)
        assertTrue("completeUnlock failed: ${result.exceptionOrNull()}", result.isSuccess)
        return auth
    }

    /** 判断字节数组 [this] 中是否包含完整子序列 [needle]。 */
    private fun ByteArray.containsSubarray(needle: ByteArray): Boolean {
        if (needle.isEmpty()) return true
        if (needle.size > size) return false
        outer@ for (start in 0..(size - needle.size)) {
            for (offset in needle.indices) {
                if (this[start + offset] != needle[offset]) continue@outer
            }
            return true
        }
        return false
    }

    /** 首次初始化：认证前不生成/包装/落库 DEK，不建立会话；认证成功后才生成 DEK 并写入包装密钥。 */
    @Test
    fun firstUnlockGeneratesAndPersistsDekOnlyAfterAuthentication() = runBlocking {
        repository.addEncryptedGroup(1L)

        val prepared = manager.prepareUnlock(1L)
        assertTrue(prepared is PhraseUnlockPrepare.Authenticate)
        val auth = prepared as PhraseUnlockPrepare.Authenticate

        // KEK 为构造 CryptoObject 必须提前创建/复用，但 DEK 尚未生成、包装或入库。
        assertEquals(1, keyProvider.createKeyCalls.get())
        assertEquals(0, keyProvider.finishWrapCalls.get())
        assertEquals(0, repository.saveWrappedDekCalls.get())
        assertFalse(manager.isUnlocked(1L))
        assertNull(vault.get(1L))
        val before = repository.getGroupSecret(1L)
        assertNull(before.wrappedDek)
        assertNull(before.wrapNonce)
        assertEquals(PhraseLimits.INITIAL_KEY_VERSION, before.keyVersion)
        assertEquals(1, keyProvider.wrapAads.size)
        assertEquals("phrasedb:v1:group:1:1", keyProvider.wrapAads.single().decodeToString())

        val result = manager.completeUnlock(1L, auth.handle, auth.cipher)
        assertTrue("completeUnlock failed: ${result.exceptionOrNull()}", result.isSuccess)
        assertEquals(1, keyProvider.finishWrapCalls.get())
        assertEquals(1, repository.saveWrappedDekCalls.get())
        assertTrue(manager.isUnlocked(1L))
        val after = repository.getGroupSecret(1L)
        assertEquals(PhraseLimits.MIN_KEY_VERSION, after.keyVersion)
        assertNotNull(after.wrappedDek)
        assertNotNull(after.wrapNonce)
        assertEquals(PhraseCryptoConstants.NONCE_SIZE_BYTES, after.wrapNonce!!.size)
        assertTrue(after.wrappedDek!!.isNotEmpty())
        val dek = vault.get(1L)
        assertNotNull(dek)
        assertEquals(PhraseCryptoConstants.KEY_SIZE_BYTES, dek!!.encoded!!.size)
        assertFalse("wrappedDek must not equal raw DEK", after.wrappedDek!!.contentEquals(dek.encoded))
        assertEquals(0, crypto.encryptCalls.get())
    }

    /** 进程重启后从数据库读取 wrappedDek/unwrap，并继续解密既有条目。 */
    @Test
    fun restartUnlocksStoredWrappedDekAndReadsExistingEntries() = runBlocking {
        repository.addEncryptedGroup(1L)
        unlock(1L)
        manager.addEncryptedEntry(1L, "标题", "密码内容")

        val restartedProvider = FakePhraseKeyProvider(initialKek = keyProvider.currentKek)
        val restartedVault = PhraseVault(clock = clock::now)
        val restarted = PhraseVaultManager(
            repository = repository,
            keyProvider = restartedProvider,
            crypto = crypto,
            vault = restartedVault,
            clock = clock::now,
        )
        assertFalse(restarted.isUnlocked(1L))
        val prepared = restarted.prepareUnlock(1L) as PhraseUnlockPrepare.Authenticate
        assertEquals(0, restartedProvider.createKeyCalls.get())
        assertEquals(1, restartedProvider.beginUnwrapCalls.get())
        assertEquals(1, restartedProvider.unwrapAads.size)
        assertEquals("phrasedb:v1:group:1:1", restartedProvider.unwrapAads.single().decodeToString())

        val result = restarted.completeUnlock(1L, prepared.handle, prepared.cipher)
        assertTrue("completeUnlock failed: ${result.exceptionOrNull()}", result.isSuccess)
        assertEquals(1, restartedProvider.finishUnwrapCalls.get())
        assertTrue(restarted.isUnlocked(1L))
        val entries = restarted.entries(1L).first()
        assertEquals(1, entries.size)
        assertEquals("标题", entries.single().title)
        assertEquals("密码内容", entries.single().content)
    }

    /** 已有加密条目但没有 wrappedDek 时必须 fail-closed，且不得创建 KEK、生成新 DEK 或建立会话。 */
    @Test
    fun firstUnlockFailsClosedWhenEntriesExistWithoutWrappedKey() = runBlocking {
        repository.addEncryptedGroup(1L)
        repository.insertRawEncryptedEntry(
            groupId = 1L,
            uid = UUID.randomUUID().toString(),
            payload = ByteArray(32) { 7 },
            nonce = ByteArray(PhraseCryptoConstants.NONCE_SIZE_BYTES) { 3 },
            cryptoVersion = 1,
        )

        expectPhraseError(PhraseError.KeyStateMismatch) { manager.prepareUnlock(1L) }
        assertEquals(0, keyProvider.createKeyCalls.get())
        assertEquals(0, keyProvider.beginWrapCalls.get())
        assertEquals(0, repository.saveWrappedDekCalls.get())
        assertFalse(manager.isUnlocked(1L))
        assertNull(vault.get(1L))
        val secret = repository.getGroupSecret(1L)
        assertNull(secret.wrappedDek)
        assertEquals(0, secret.keyVersion)
    }

    /** 未知 handle、错 cipher、错分组、取消与过期 handle 都必须失败且不建立会话/不写库。 */
    @Test
    fun completeUnlockRejectsInvalidCipherGroupCancelledAndExpiredHandles() = runBlocking {
        repository.addEncryptedGroup(1L)

        val unknownCipher = (manager.prepareUnlock(1L) as PhraseUnlockPrepare.Authenticate).cipher
        expectVaultFailure(manager.completeUnlock(1L, "unknown-handle", unknownCipher), PhraseVaultError.HANDLE_INVALID)

        val first = manager.prepareUnlock(1L) as PhraseUnlockPrepare.Authenticate
        val second = manager.prepareUnlock(1L) as PhraseUnlockPrepare.Authenticate
        expectVaultFailure(manager.completeUnlock(1L, first.handle, second.cipher), PhraseVaultError.HANDLE_INVALID)
        expectVaultFailure(manager.completeUnlock(2L, second.handle, second.cipher), PhraseVaultError.HANDLE_INVALID)
        manager.cancelUnlock(second.handle)
        expectVaultFailure(manager.completeUnlock(1L, second.handle, second.cipher), PhraseVaultError.HANDLE_INVALID)

        val third = manager.prepareUnlock(1L) as PhraseUnlockPrepare.Authenticate
        clock.advance(PhraseVaultPolicy.PENDING_UNLOCK_TIMEOUT_MS)
        expectVaultFailure(manager.completeUnlock(1L, third.handle, third.cipher), PhraseVaultError.HANDLE_EXPIRED)

        manager.cancelUnlock()
        expectVaultFailure(manager.completeUnlock(1L, first.handle, first.cipher), PhraseVaultError.HANDLE_INVALID)

        assertFalse(manager.isUnlocked(1L))
        assertNull(vault.get(1L))
        assertEquals(0, keyProvider.finishWrapCalls.get())
        assertEquals(0, repository.saveWrappedDekCalls.get())
        val secret = repository.getGroupSecret(1L)
        assertNull(secret.wrappedDek)
        assertEquals(0, secret.keyVersion)
    }

    /** pending handle 只能成功消费一次；重复提交同一 handle 必须失败。 */
    @Test
    fun completeUnlockHandleIsOneTime() = runBlocking {
        repository.addEncryptedGroup(1L)
        val auth = unlock(1L)
        assertTrue(manager.isUnlocked(1L))
        expectVaultFailure(manager.completeUnlock(1L, auth.handle, auth.cipher), PhraseVaultError.HANDLE_INVALID)
        assertTrue(manager.isUnlocked(1L))
        assertEquals(1, keyProvider.finishWrapCalls.get())
    }

    /** prepare 与 complete 之间 wrappedDek/keyVersion 发生变化时必须 fail-closed，不得覆盖已有包装密钥。 */
    @Test
    fun completeUnlockRejectsStateChangeBetweenPrepareAndComplete() = runBlocking {
        repository.addEncryptedGroup(1L)
        val staleInit = manager.prepareUnlock(1L) as PhraseUnlockPrepare.Authenticate

        val otherDek = SecretKeySpec(ByteArray(PhraseCryptoConstants.KEY_SIZE_BYTES) { 9 }, PhraseCryptoConstants.KEY_ALGORITHM)
        val wrapped = keyProvider.finishWrap(
            keyProvider.beginWrap(keyProvider.createKey(), PhraseAad.wrap(1L, 1)),
            otherDek,
        )
        repository.saveWrappedDek(1L, wrapped.wrappedDek, wrapped.wrapNonce, 1)
        val before = repository.getGroupSecret(1L)
        val wrapCallsBefore = keyProvider.finishWrapCalls.get()

        expectVaultFailure(manager.completeUnlock(1L, staleInit.handle, staleInit.cipher), PhraseVaultError.STATE_CHANGED)
        assertEquals(wrapCallsBefore, keyProvider.finishWrapCalls.get())
        assertFalse(manager.isUnlocked(1L))
        assertNull(vault.get(1L))
        assertEquals(before, repository.getGroupSecret(1L))

        // 重新解锁成功后再测试 unwrap 路径的版本变化。
        val active = unlock(1L)
        manager.lock(1L)
        val staleUnwrap = manager.prepareUnlock(1L) as PhraseUnlockPrepare.Authenticate
        val newDek = SecretKeySpec(ByteArray(PhraseCryptoConstants.KEY_SIZE_BYTES) { 11 }, PhraseCryptoConstants.KEY_ALGORITHM)
        val wrappedV2 = keyProvider.finishWrap(
            keyProvider.beginWrap(keyProvider.createKey(), PhraseAad.wrap(1L, 2)),
            newDek,
        )
        repository.saveWrappedDek(1L, wrappedV2.wrappedDek, wrappedV2.wrapNonce, 2)

        expectVaultFailure(manager.completeUnlock(1L, staleUnwrap.handle, staleUnwrap.cipher), PhraseVaultError.STATE_CHANGED)
        assertFalse(manager.isUnlocked(1L))
        assertNull(vault.get(1L))
        assertEquals(2, repository.getGroupSecret(1L).keyVersion)
        assertNotNull(active)
    }

    /** 两个并发首解只能有一个成功；wrappedDek 只写一次且不被后完成者覆盖；之后可用存储的 wrappedDek 重新解锁。 */
    @Test
    fun concurrentFirstUnlockSerializesAndDoesNotOverwriteWrappedKey() = runBlocking {
        repository.addEncryptedGroup(1L)
        val first = manager.prepareUnlock(1L) as PhraseUnlockPrepare.Authenticate
        val second = manager.prepareUnlock(1L) as PhraseUnlockPrepare.Authenticate

        val results = coroutineScope {
            val firstResult = async(Dispatchers.Default) {
                manager.completeUnlock(1L, first.handle, first.cipher)
            }
            val secondResult = async(Dispatchers.Default) {
                manager.completeUnlock(1L, second.handle, second.cipher)
            }
            listOf(firstResult.await(), secondResult.await())
        }
        assertEquals(1, results.count { it.isSuccess })
        assertEquals(1, results.count { it.isFailure })
        val failure = results.first { it.isFailure }.exceptionOrNull()
        assertTrue("expected PhraseVaultException but was $failure", failure is PhraseVaultException)
        assertEquals(PhraseVaultError.STATE_CHANGED, (failure as PhraseVaultException).error)
        assertEquals(1, repository.saveWrappedDekCalls.get())
        assertEquals(1, keyProvider.finishWrapCalls.get())
        assertTrue(manager.isUnlocked(1L))

        val stored = repository.getGroupSecret(1L)
        assertEquals(1, stored.keyVersion)
        assertNotNull(stored.wrappedDek)
        assertNotNull(stored.wrapNonce)

        manager.lock(1L)
        assertFalse(manager.isUnlocked(1L))
        val reauth = manager.prepareUnlock(1L) as PhraseUnlockPrepare.Authenticate
        val reauthResult = manager.completeUnlock(1L, reauth.handle, reauth.cipher)
        assertTrue("re-unlock failed: ${reauthResult.exceptionOrNull()}", reauthResult.isSuccess)
        assertTrue(manager.isUnlocked(1L))
        assertEquals(1, repository.saveWrappedDekCalls.get())
    }

    /** 并发 prepareUnlock 必须串行调用仓库读取（不会出现两个首解同时检查初始状态）。 */
    @Test
    fun concurrentPrepareUnlockIsSerialized() = runBlocking {
        repository.addEncryptedGroup(1L)
        repository.getGroupSecretGate = { delay(25) }

        val results = coroutineScope {
            (1..8).map {
                async(Dispatchers.Default) { manager.prepareUnlock(1L) }
            }.awaitAll()
        }
        assertTrue(results.all { it is PhraseUnlockPrepare.Authenticate })
        assertEquals(1, repository.maxConcurrentGetGroupSecret.get())
        assertEquals(8, results.size)
    }

    /** 解锁进行中发生 lockAll：pending 被清、无会话、不生成 DEK、不落库，且 complete 失败。 */
    @Test
    fun lockAllDuringUnlockCancelsPendingAndPreventsPersistenceOrSession() = runBlocking {
        repository.addEncryptedGroup(1L)
        val auth = manager.prepareUnlock(1L) as PhraseUnlockPrepare.Authenticate

        val enteredGate = CompletableDeferred<Unit>()
        val releaseGate = CompletableDeferred<Unit>()
        repository.getGroupSecretGate = {
            enteredGate.complete(Unit)
            releaseGate.await()
        }
        coroutineScope {
            val resultDeferred = async(Dispatchers.Default) {
                manager.completeUnlock(1L, auth.handle, auth.cipher)
            }
            enteredGate.await()
            manager.lockAll()
            releaseGate.complete(Unit)
            val result = resultDeferred.await()
            expectVaultFailure(result, PhraseVaultError.STATE_CHANGED)
        }
        repository.getGroupSecretGate = null

        assertFalse(manager.isUnlocked(1L))
        assertNull(vault.get(1L))
        assertEquals(0, keyProvider.finishWrapCalls.get())
        assertEquals(0, repository.saveWrappedDekCalls.get())
        val secret = repository.getGroupSecret(1L)
        assertNull(secret.wrappedDek)
        assertEquals(0, secret.keyVersion)
    }

    /** 普通组映射为明文条目；加密组锁定返回空、解锁后可新增/读取/更新/删除且只持久化密文。 */
    @Test
    fun entriesRoundTripPlainAndEncryptedGroupsWithoutPlaintextPersistence() = runBlocking {
        repository.addPlainGroup(1L)
        repository.insertPlainEntry(
            groupId = 1L,
            uid = "plain-uid",
            title = "普通标题",
            content = "普通内容",
            sortOrder = 0,
        )
        val plainEntries = manager.entries(1L).first()
        assertEquals(1, plainEntries.size)
        assertEquals("普通标题", plainEntries.single().title)
        assertEquals("普通内容", plainEntries.single().content)

        repository.addEncryptedGroup(2L)
        assertTrue("locked encrypted group must emit empty", manager.entries(2L).first().isEmpty())
        assertFalse(manager.isUnlocked(2L))

        unlock(2L)
        val rawTitle = "  加密标题😀  "
        val rawContent = " 密码：abc123\n第二行 "
        val entryId = manager.addEncryptedEntry(2L, rawTitle, rawContent)
        val raw = repository.entriesOf(2L).single()
        assertEquals(entryId, raw.id)
        assertNull(raw.title)
        assertNull(raw.content)
        assertNotNull(raw.payload)
        assertNotNull(raw.nonce)
        assertEquals(PhraseCryptoConstants.CURRENT_VERSION, raw.cryptoVersion)
        assertEquals(PhraseCryptoConstants.NONCE_SIZE_BYTES, raw.nonce!!.size)
        assertFalse(raw.payload!!.containsSubarray("加密标题".toByteArray(Charsets.UTF_8)))
        assertFalse(raw.payload!!.containsSubarray("密码".toByteArray(Charsets.UTF_8)))
        assertEquals("phrasedb:v1:2:${raw.uid}:1", crypto.encryptAads.last().decodeToString())

        val entries = manager.entries(2L).first()
        assertEquals(1, entries.size)
        assertEquals("加密标题😀", entries.single().title)
        assertEquals(rawContent, entries.single().content)

        manager.updateEncryptedEntry(entryId, "新标题", "新内容")
        val updated = repository.entriesOf(2L).single()
        assertEquals(raw.uid, updated.uid)
        assertFalse(raw.payload!!.contentEquals(updated.payload!!))
        assertEquals("新标题", manager.entries(2L).first().single().title)
        assertEquals("新内容", manager.entries(2L).first().single().content)

        manager.deleteEncryptedEntry(entryId)
        assertTrue(repository.entriesOf(2L).isEmpty())
        assertTrue(manager.entries(2L).first().isEmpty())
    }

    /** 条目密文与 AAD 绑定 group/uid/cryptoVersion；错组、错 uid、错版本、篡改 payload/uid/版本均 fail-closed。 */
    @Test
    fun entriesFailClosedOnAadMismatchTamperWrongKeyAndWrongVersion() = runBlocking {
        repository.addEncryptedGroup(1L)
        unlock(1L)
        val entryId = manager.addEncryptedEntry(1L, "标题", "内容")
        val raw = repository.entriesOf(1L).single()
        val dek = vault.get(1L)
        assertNotNull(dek)

        val realCrypto = AesGcmPhraseCrypto()
        val ciphertext = PhraseCiphertext(raw.nonce!!, raw.payload!!, raw.cryptoVersion!!)
        val plaintext = realCrypto.decrypt(dek!!, ciphertext, PhraseAad.entry(1L, raw.uid, 1))
        assertTrue(plaintext.isNotEmpty())
        plaintext.fill(0)
        expectCryptoError(PhraseCryptoError.AUTHENTICATION_FAILED) {
            realCrypto.decrypt(dek, ciphertext, PhraseAad.entry(2L, raw.uid, 1))
        }
        expectCryptoError(PhraseCryptoError.AUTHENTICATION_FAILED) {
            realCrypto.decrypt(dek, ciphertext, PhraseAad.entry(1L, "other-uid", 1))
        }
        expectCryptoError(PhraseCryptoError.AUTHENTICATION_FAILED) {
            realCrypto.decrypt(dek, ciphertext, PhraseAad.entry(1L, raw.uid, 2))
        }

        val original = raw
        repository.mutateEntry(entryId) { entry ->
            entry.copy(payload = entry.payload!!.copyOf().also { it[0] = (it[0].toInt() xor 0x01).toByte() })
        }
        val tamperedResult = runCatching { manager.entries(1L).first() }.exceptionOrNull()
        assertTrue("expected PhraseCryptoException but was $tamperedResult", tamperedResult is PhraseCryptoException)
        assertEquals(PhraseCryptoError.AUTHENTICATION_FAILED, (tamperedResult as PhraseCryptoException).error)
        repository.mutateEntry(entryId) { original }

        repository.mutateEntry(entryId) { it.copy(uid = "tampered-uid") }
        val uidResult = runCatching { manager.entries(1L).first() }.exceptionOrNull()
        assertTrue("expected PhraseCryptoException but was $uidResult", uidResult is PhraseCryptoException)
        assertEquals(PhraseCryptoError.AUTHENTICATION_FAILED, (uidResult as PhraseCryptoException).error)
        repository.mutateEntry(entryId) { original }

        repository.mutateEntry(entryId) { it.copy(cryptoVersion = 2) }
        val versionResult = runCatching { manager.entries(1L).first() }.exceptionOrNull()
        assertTrue("expected PhraseCryptoException but was $versionResult", versionResult is PhraseCryptoException)
        assertEquals(PhraseCryptoError.UNSUPPORTED_VERSION, (versionResult as PhraseCryptoException).error)
        repository.mutateEntry(entryId) { original }

        repository.mutateEntry(entryId) { it.copy(title = "leak") }
        expectPhraseError(PhraseError.EntryNotEncrypted) { manager.entries(1L).first() }
        repository.mutateEntry(entryId) { original }

        val wrongDek = SecretKeySpec(
            ByteArray(PhraseCryptoConstants.KEY_SIZE_BYTES) { index -> (index + 77).toByte() },
            PhraseCryptoConstants.KEY_ALGORITHM,
        )
        vault.put(1L, wrongDek)
        val wrongKeyResult = runCatching { manager.entries(1L).first() }.exceptionOrNull()
        assertTrue("expected PhraseCryptoException but was $wrongKeyResult", wrongKeyResult is PhraseCryptoException)
        assertEquals(PhraseCryptoError.AUTHENTICATION_FAILED, (wrongKeyResult as PhraseCryptoException).error)
    }

    /** 未解锁/锁屏/超时后新增、更新、删除都必须拒绝；锁定期间 entries 为空；解锁过期后会话不返回 key。 */
    @Test
    fun encryptedEntryOperationsRequireUnlockAndExpireAfterTimeout() = runBlocking {
        repository.addEncryptedGroup(1L)
        expectVaultError(PhraseVaultError.NOT_UNLOCKED) {
            manager.addEncryptedEntry(1L, "标题", "内容")
        }
        unlock(1L)
        val entryId = manager.addEncryptedEntry(1L, "标题", "内容")
        manager.lock(1L)
        assertFalse(manager.isUnlocked(1L))
        assertNull(vault.get(1L))
        assertTrue(manager.entries(1L).first().isEmpty())
        expectVaultError(PhraseVaultError.NOT_UNLOCKED) {
            manager.addEncryptedEntry(1L, "另一个", "内容")
        }
        expectVaultError(PhraseVaultError.NOT_UNLOCKED) {
            manager.updateEncryptedEntry(entryId, "改标题", "改内容")
        }
        expectVaultError(PhraseVaultError.NOT_UNLOCKED) {
            manager.deleteEncryptedEntry(entryId)
        }
        assertEquals(1, repository.entriesOf(1L).size)

        unlock(1L)
        clock.advance(PhraseVaultPolicy.SESSION_TIMEOUT_MS)
        assertFalse(manager.isUnlocked(1L))
        assertNull(vault.get(1L))
        assertTrue(manager.entries(1L).first().isEmpty())
        expectVaultError(PhraseVaultError.NOT_UNLOCKED) {
            manager.addEncryptedEntry(1L, "超时后", "内容")
        }
    }

    /** 分组/条目类型错误映射为明确的数据层错误，不误报为未解锁或密钥错误。 */
    @Test
    fun groupAndEntryTypeErrorsAreReportedExplicitly() = runBlocking {
        repository.addPlainGroup(1L)
        repository.insertPlainEntry(
            groupId = 1L,
            uid = "plain-uid",
            title = "普通标题",
            content = "普通内容",
            sortOrder = 0,
        )
        val plainEntryId = repository.entriesOf(1L).single().id
        expectPhraseError(PhraseError.GroupNotEncrypted) {
            manager.addEncryptedEntry(1L, "标题", "内容")
        }
        expectPhraseError(PhraseError.GroupNotFound) {
            manager.addEncryptedEntry(999L, "标题", "内容")
        }
        expectPhraseError(PhraseError.GroupNotFound) {
            manager.entries(999L).first()
        }

        repository.addEncryptedGroup(2L)
        unlock(2L)
        expectPhraseError(PhraseError.EntryNotEncrypted) {
            manager.updateEncryptedEntry(plainEntryId, "标题", "内容")
        }
        expectPhraseError(PhraseError.EntryNotEncrypted) {
            manager.deleteEncryptedEntry(plainEntryId)
        }
        expectPhraseError(PhraseError.EntryNotFound) {
            manager.updateEncryptedEntry(9999L, "标题", "内容")
        }
        expectPhraseError(PhraseError.EntryNotFound) {
            manager.deleteEncryptedEntry(9999L)
        }
    }

    /** 密钥永久失效时保持锁定并上报 KEY_INVALIDATED，不自动重建 KEK/DEK、不覆盖包装密钥。 */
    @Test
    fun invalidatedKekFailsClosedWithoutAutoReset() = runBlocking {
        repository.addEncryptedGroup(1L)
        unlock(1L)
        manager.addEncryptedEntry(1L, "标题", "内容")
        manager.lockAll()

        keyProvider.invalidated = true
        expectKeyError(PhraseKeyError.KEY_INVALIDATED) { manager.prepareUnlock(1L) }
        assertFalse(manager.isUnlocked(1L))
        assertNull(vault.get(1L))
        assertNotNull(repository.getGroupSecret(1L).wrappedDek)
        assertEquals(1, repository.saveWrappedDekCalls.get())
        assertEquals(0, keyProvider.invalidateCalls.get())

        repository.addEncryptedGroup(2L)
        expectKeyError(PhraseKeyError.KEY_INVALIDATED) { manager.prepareUnlock(2L) }
        assertFalse(manager.isUnlocked(2L))
        val secondSecret = repository.getGroupSecret(2L)
        assertNull(secondSecret.wrappedDek)
        assertEquals(0, secondSecret.keyVersion)
        assertEquals(1, repository.saveWrappedDekCalls.get())
    }

    /** 活跃会话时 prepareUnlock 返回 AlreadyUnlocked；会话超时后重新要求认证。 */
    @Test
    fun prepareUnlockReturnsAlreadyUnlockedUntilSessionExpires() = runBlocking {
        repository.addEncryptedGroup(1L)
        unlock(1L)
        assertEquals(PhraseUnlockPrepare.AlreadyUnlocked, manager.prepareUnlock(1L))
        assertTrue(manager.isUnlocked(1L))

        manager.touch(1L)
        clock.advance(PhraseVaultPolicy.SESSION_TIMEOUT_MS)
        assertFalse(manager.isUnlocked(1L))
        val prepared = manager.prepareUnlock(1L)
        assertTrue("expected re-authentication after expiry but was $prepared", prepared is PhraseUnlockPrepare.Authenticate)
    }

    /** Activity 与 IME 通过共享持有器拿到同一 manager 实例，并共享解锁会话/条目状态。 */
    @Test
    fun managerHolderSharesSingleManagerAndSessionAcrossCallers() = runBlocking {
        repository.addEncryptedGroup(1L)
        val holder = PhraseVaultManagerHolder()
        val activityManager = holder.getOrCreate { manager }
        val imeManager = holder.getOrCreate { throw AssertionError("factory must not be called twice") }
        assertSame(manager, activityManager)
        assertSame(activityManager, imeManager)

        val auth = activityManager.prepareUnlock(1L) as PhraseUnlockPrepare.Authenticate
        assertTrue(activityManager.completeUnlock(1L, auth.handle, auth.cipher).isSuccess)
        assertTrue(imeManager.isUnlocked(1L))

        val id = activityManager.addEncryptedEntry(1L, "共享标题", "共享内容")
        val entries = imeManager.entries(1L).first()
        assertEquals(1, entries.size)
        assertEquals(id, entries.single().id)
        assertEquals("共享标题", entries.single().title)
        assertEquals("共享内容", entries.single().content)
    }

    /** 共享持有器在并发首次获取时只调用一次工厂。 */
    @Test
    fun managerHolderCreatesExactlyOneInstanceUnderConcurrency() = runBlocking {
        val holder = PhraseVaultManagerHolder()
        val factoryCalls = AtomicInteger()
        val instances = coroutineScope {
            (1..8).map {
                async(Dispatchers.Default) {
                    holder.getOrCreate {
                        factoryCalls.incrementAndGet()
                        manager
                    }
                }
            }.awaitAll()
        }
        assertEquals(1, factoryCalls.get())
        assertTrue(instances.all { it === instances.first() })
    }

    /** 首次初始化 prepare 期间发生 lockAll：纪元变化使 prepare fail-closed，不登记 pending/不生成 DEK。 */
    @Test
    fun lockAllDuringPrepareRejectsStateChangeAndRegistersNoPending() = runBlocking {
        repository.addEncryptedGroup(1L)
        val enteredGate = CompletableDeferred<Unit>()
        val releaseGate = CompletableDeferred<Unit>()
        repository.getGroupSecretGate = {
            enteredGate.complete(Unit)
            releaseGate.await()
        }
        // supervisorScope：prepare 预期抛出的 STATE_CHANGED 不得取消测试作用域，必须由 await() 捕获断言。
        supervisorScope {
            val prepareDeferred = async(Dispatchers.Default) { manager.prepareUnlock(1L) }
            enteredGate.await()
            manager.lockAll()
            releaseGate.complete(Unit)
            val thrown = runCatching { prepareDeferred.await() }.exceptionOrNull()
            assertTrue("expected PhraseVaultException but was $thrown", thrown is PhraseVaultException)
            assertEquals(PhraseVaultError.STATE_CHANGED, (thrown as PhraseVaultException).error)
        }
        repository.getGroupSecretGate = null

        assertFalse(manager.isUnlocked(1L))
        assertNull(vault.get(1L))
        assertEquals(0, keyProvider.createKeyCalls.get())
        assertEquals(0, keyProvider.beginWrapCalls.get())
        assertEquals(0, keyProvider.finishWrapCalls.get())
        assertEquals(0, repository.saveWrappedDekCalls.get())
        val secret = repository.getGroupSecret(1L)
        assertNull(secret.wrappedDek)
        assertEquals(0, secret.keyVersion)
    }

    /** UNWRAP prepare 期间发生 lockAll：纪元变化使 prepare fail-closed，不登记 pending/不调用 beginUnwrap。 */
    @Test
    fun lockAllDuringUnwrapPrepareRejectsStateChange() = runBlocking {
        repository.addEncryptedGroup(1L)
        unlock(1L)
        manager.lock(1L)
        val enteredGate = CompletableDeferred<Unit>()
        val releaseGate = CompletableDeferred<Unit>()
        repository.getGroupSecretGate = {
            enteredGate.complete(Unit)
            releaseGate.await()
        }
        // supervisorScope：prepare 预期抛出的 STATE_CHANGED 不得取消测试作用域，必须由 await() 捕获断言。
        supervisorScope {
            val prepareDeferred = async(Dispatchers.Default) { manager.prepareUnlock(1L) }
            enteredGate.await()
            manager.lockAll()
            releaseGate.complete(Unit)
            val thrown = runCatching { prepareDeferred.await() }.exceptionOrNull()
            assertTrue("expected PhraseVaultException but was $thrown", thrown is PhraseVaultException)
            assertEquals(PhraseVaultError.STATE_CHANGED, (thrown as PhraseVaultException).error)
        }
        repository.getGroupSecretGate = null

        assertFalse(manager.isUnlocked(1L))
        assertNull(vault.get(1L))
        assertEquals(0, keyProvider.beginUnwrapCalls.get())
        assertEquals(1, repository.saveWrappedDekCalls.get())
        assertNotNull(repository.getGroupSecret(1L).wrappedDek)
    }

    /** saveWrappedDek 已落库但会话尚未提交时 lockAll：complete 失败、不建会话，wrapped 仍可后续解锁。 */
    @Test
    fun lockAllAfterSaveWrappedDekRejectsSessionButKeepsRecoverableWrappedState() = runBlocking {
        repository.addEncryptedGroup(1L)
        val auth = manager.prepareUnlock(1L) as PhraseUnlockPrepare.Authenticate
        val enteredGate = CompletableDeferred<Unit>()
        val releaseGate = CompletableDeferred<Unit>()
        repository.afterSaveWrappedDekGate = {
            enteredGate.complete(Unit)
            releaseGate.await()
        }
        coroutineScope {
            val completeDeferred = async(Dispatchers.Default) {
                manager.completeUnlock(1L, auth.handle, auth.cipher)
            }
            enteredGate.await()
            // saveWrappedDek 已写完 wrappedDek，但 complete 尚未提交会话；此时锁定。
            val midSecret = repository.getGroupSecret(1L)
            assertNotNull(midSecret.wrappedDek)
            assertEquals(1, midSecret.keyVersion)
            manager.lockAll()
            releaseGate.complete(Unit)
            val result = completeDeferred.await()
            expectVaultFailure(result, PhraseVaultError.STATE_CHANGED)
        }
        repository.afterSaveWrappedDekGate = null

        assertFalse(manager.isUnlocked(1L))
        assertNull(vault.get(1L))
        assertEquals(1, keyProvider.finishWrapCalls.get())
        assertEquals(1, repository.saveWrappedDekCalls.get())
        val secret = repository.getGroupSecret(1L)
        assertNotNull(secret.wrappedDek)
        assertEquals(1, secret.keyVersion)

        // 已持久化的 wrappedDek 仍可用于后续解锁（锁定不会破坏数据）。
        val reauth = manager.prepareUnlock(1L) as PhraseUnlockPrepare.Authenticate
        assertTrue(manager.completeUnlock(1L, reauth.handle, reauth.cipher).isSuccess)
        assertTrue(manager.isUnlocked(1L))
    }

    /** UNWRAP complete 的仓库读取期间发生 lockAll：纪元变化使 complete 失败，不调用 finishUnwrap/不建会话。 */
    @Test
    fun lockAllDuringUnwrapCompleteRejectsSession() = runBlocking {
        repository.addEncryptedGroup(1L)
        unlock(1L)
        manager.lockAll()
        val auth = manager.prepareUnlock(1L) as PhraseUnlockPrepare.Authenticate
        val enteredGate = CompletableDeferred<Unit>()
        val releaseGate = CompletableDeferred<Unit>()
        repository.getGroupSecretGate = {
            enteredGate.complete(Unit)
            releaseGate.await()
        }
        coroutineScope {
            val completeDeferred = async(Dispatchers.Default) {
                manager.completeUnlock(1L, auth.handle, auth.cipher)
            }
            enteredGate.await()
            manager.lockAll()
            releaseGate.complete(Unit)
            val result = completeDeferred.await()
            expectVaultFailure(result, PhraseVaultError.STATE_CHANGED)
        }
        repository.getGroupSecretGate = null

        assertFalse(manager.isUnlocked(1L))
        assertNull(vault.get(1L))
        assertEquals(0, keyProvider.finishUnwrapCalls.get())
        assertEquals(1, repository.saveWrappedDekCalls.get())
        assertNotNull(repository.getGroupSecret(1L).wrappedDek)
    }

    /** manager 暴露统一 60s 超时入口：remainingTtlMs 查询剩余时间，sweepExpired 清理过期 pending/DEK。 */
    @Test
    fun remainingTtlAndSweepExpiredExposeUnifiedTimeoutState() = runBlocking {
        repository.addEncryptedGroup(1L)
        assertEquals(0L, manager.remainingTtlMs(1L))
        unlock(1L)
        assertEquals(PhraseVaultPolicy.SESSION_TIMEOUT_MS, manager.remainingTtlMs(1L))

        clock.advance(20_000)
        assertEquals(40_000L, manager.remainingTtlMs(1L))
        assertTrue(manager.isUnlocked(1L))
        manager.touch(1L)
        assertEquals(60_000L, manager.remainingTtlMs(1L))
        clock.advance(60_000)
        assertEquals(0L, manager.remainingTtlMs(1L))
        assertFalse(manager.isUnlocked(1L))
        assertNull(vault.get(1L))

        // 过期 pending 由公开 sweepExpired 清理（不必等下一次 prepare）。
        val auth = manager.prepareUnlock(1L) as PhraseUnlockPrepare.Authenticate
        clock.advance(PhraseVaultPolicy.PENDING_UNLOCK_TIMEOUT_MS)
        manager.sweepExpired()
        val expiredResult = manager.completeUnlock(1L, auth.handle, auth.cipher)
        expectVaultFailure(expiredResult, PhraseVaultError.HANDLE_INVALID)
        assertFalse(manager.isUnlocked(1L))

        // sweepExpired 不得清理仍有效的会话；超过 60s 后再次 sweep 才清理。
        unlock(1L)
        clock.advance(30_000)
        manager.sweepExpired()
        assertTrue(manager.isUnlocked(1L))
        clock.advance(30_000)
        manager.sweepExpired()
        assertFalse(manager.isUnlocked(1L))
        assertNull(vault.get(1L))
    }

    /** manager 转发 provider 的硬件保护查询，Task 4 可据此提示软件 Keystore 风险。 */
    @Test
    fun managerForwardsKeyHardwareBackedFromProvider() {
        keyProvider.hardwareBacked = false
        assertFalse(manager.isKeyHardwareBacked())
        keyProvider.hardwareBacked = true
        assertTrue(manager.isKeyHardwareBacked())
        keyProvider.hardwareBacked = false
        assertFalse(manager.isKeyHardwareBacked())
    }

    /** PhraseUnlockPrepare.Authenticate 的 toString 必须脱敏 handle/Cipher，避免进入日志。 */
    @Test
    fun unlockPrepareToStringRedactsHandle() = runBlocking {
        repository.addEncryptedGroup(1L)
        val auth = manager.prepareUnlock(1L) as PhraseUnlockPrepare.Authenticate
        val text = auth.toString()
        assertTrue(text.contains("<redacted>"))
        assertFalse(text.contains(auth.handle))
        assertTrue(text.contains("cipher=<redacted>"))
    }

    /** 条目载荷编解码：保留内容空白/换行/emoji，标题按校验规则 trim，拒绝畸形字节。 */
    @Test
    fun entryPayloadCodecRoundTripsAndRejectsMalformedBytes() {
        val encoded = PhraseEntryPayload.encode("  标题😀  ", "  第一行\n第二行  ")
        val decoded = PhraseEntryPayload.decode(encoded)
        assertEquals("标题😀", decoded.title)
        assertEquals("  第一行\n第二行  ", decoded.content)

        val maxContent = "字".repeat(PhraseLimits.MAX_CONTENT_LENGTH)
        val maxDecoded = PhraseEntryPayload.decode(PhraseEntryPayload.encode("长标题", maxContent))
        assertEquals(maxContent, maxDecoded.content)

        expectIllegalArgument { PhraseEntryPayload.encode("   ", "内容") }
        expectIllegalArgument { PhraseEntryPayload.encode("标题", "   ") }

        expectCryptoError(PhraseCryptoError.INVALID_PAYLOAD) { PhraseEntryPayload.decode(ByteArray(0)) }
        expectCryptoError(PhraseCryptoError.INVALID_PAYLOAD) { PhraseEntryPayload.decode(encoded.copyOf(encoded.size - 1)) }
        expectCryptoError(PhraseCryptoError.INVALID_PAYLOAD) { PhraseEntryPayload.decode(encoded + byteArrayOf(0)) }
        expectCryptoError(PhraseCryptoError.INVALID_PAYLOAD) {
            PhraseEntryPayload.decode(encoded.copyOf().also { it[0] = 0 })
        }
        expectCryptoError(PhraseCryptoError.INVALID_PAYLOAD) {
            PhraseEntryPayload.decode(
                byteArrayOf(
                    'P'.code.toByte(), 'H'.code.toByte(), 'R'.code.toByte(), '1'.code.toByte(),
                    0, 0, 0, 1, 0xFF.toByte(),
                    0, 0, 0, 1, 'a'.code.toByte(),
                )
            )
        }
        expectCryptoError(PhraseCryptoError.INVALID_PAYLOAD) {
            PhraseEntryPayload.decode(
                byteArrayOf(
                    'P'.code.toByte(), 'H'.code.toByte(), 'R'.code.toByte(), '1'.code.toByte(),
                    0, 0, 0, 2, ' '.code.toByte(), ' '.code.toByte(),
                    0, 0, 0, 1, 'a'.code.toByte(),
                )
            )
        }
    }

    /** 载荷模型 toString 必须脱敏，避免标题/内容进入日志。 */
    @Test
    fun entryPayloadToStringIsRedacted() {
        val content = PhraseEntryContent("秘密标题", "秘密内容")
        val text = content.toString()
        assertTrue(text.contains("<redacted>"))
        assertFalse(text.contains("秘密标题"))
        assertFalse(text.contains("秘密内容"))
    }
}

/**
 * 仅覆盖 [PhraseVaultManager] 使用的加密路径的内存 fake repository。
 *
 * 行为与 Task 1 [PhraseRepository] 的包装密钥/密文校验保持一致，并额外提供测试注入
 * （原始条目、篡改、并发 gate）。未使用的普通组写操作显式抛出 [UnsupportedOperationException]，
 * 避免测试误以为它们已被验证。
 *
 * @param clock 生成条目/分组时间戳的时钟。
 */
private class FakePhraseRepository(
    private val clock: () -> Long = { 0L },
) : PhraseRepository {

    /** 保护内存 map 与调用计数的锁。 */
    private val lock = Any()

    /** 分组 id -> 实体。 */
    private val groups = LinkedHashMap<Long, PhraseGroupEntity>()

    /** 条目 id -> 实体。 */
    private val entries = LinkedHashMap<Long, PhraseEntryEntity>()

    /** 下一个分组 id。 */
    private var nextGroupId = 1L

    /** 下一个条目 id。 */
    private var nextEntryId = 1L

    /** saveWrappedDek 成功写入次数。 */
    val saveWrappedDekCalls = AtomicInteger()

    /** getGroupSecret 调用次数。 */
    val getGroupSecretCalls = AtomicInteger()

    /** 并发执行 getGroupSecret 时的最大同时进入数（用于验证 prepareUnlock 串行化）。 */
    val maxConcurrentGetGroupSecret = AtomicInteger()

    /** 当前同时处于 getGroupSecret 内的调用数。 */
    private val activeGetGroupSecret = AtomicInteger()

    /** 测试注入的 getGroupSecret 挂起 gate；用于制造并发/锁定竞态。 */
    @Volatile
    var getGroupSecretGate: (suspend () -> Unit)? = null

    /** 测试注入的“saveWrappedDek 已写入后”挂起 gate；用于制造锁定发生在写库后/提交会话前的竞态。 */
    @Volatile
    var afterSaveWrappedDekGate: (suspend () -> Unit)? = null

    /**
     * 添加一个加密分组。
     *
     * @param id 指定分组 id。
     * @return 分组 id。
     */
    fun addEncryptedGroup(id: Long): Long = synchronized(lock) {
        groups[id] = PhraseGroupEntity(
            id = id,
            name = "加密分组",
            encrypted = true,
            sortOrder = 1,
            createdAt = clock(),
            updatedAt = clock(),
        )
        nextGroupId = maxOf(nextGroupId, id + 1)
        id
    }

    /**
     * 添加一个普通分组。
     *
     * @param id 指定分组 id。
     * @return 分组 id。
     */
    fun addPlainGroup(id: Long): Long = synchronized(lock) {
        groups[id] = PhraseGroupEntity(
            id = id,
            name = "普通分组-$id",
            encrypted = false,
            sortOrder = 0,
            createdAt = clock(),
            updatedAt = clock(),
        )
        nextGroupId = maxOf(nextGroupId, id + 1)
        id
    }

    /**
     * 直接插入普通条目（绕过 repository 策略，仅用于测试 fixtures）。
     *
     * @return 条目 id。
     */
    fun insertPlainEntry(groupId: Long, uid: String, title: String, content: String, sortOrder: Int): Long =
        synchronized(lock) {
            val id = nextEntryId++
            entries[id] = PhraseEntryEntity(
                id = id,
                uid = uid,
                groupId = groupId,
                title = title,
                content = content,
                sortOrder = sortOrder,
                createdAt = clock(),
                updatedAt = clock(),
            )
            id
        }

    /**
     * 直接插入密文条目（绕过 repository 策略，用于 fail-closed 测试）。
     *
     * @return 条目 id。
     */
    fun insertRawEncryptedEntry(
        groupId: Long,
        uid: String,
        payload: ByteArray,
        nonce: ByteArray,
        cryptoVersion: Int = 1,
    ): Long = synchronized(lock) {
        val id = nextEntryId++
        entries[id] = PhraseEntryEntity(
            id = id,
            uid = uid,
            groupId = groupId,
            payload = payload.copyOf(),
            nonce = nonce.copyOf(),
            cryptoVersion = cryptoVersion,
            sortOrder = entries.values.count { it.groupId == groupId },
            createdAt = clock(),
            updatedAt = clock(),
        )
        id
    }

    /**
     * 读取某分组条目实体快照（防御性拷贝数组）。
     *
     * @param groupId 分组 id。
     * @return 按 sortOrder、id 升序的实体列表。
     */
    fun entriesOf(groupId: Long): List<PhraseEntryEntity> = synchronized(lock) {
        entries.values
            .filter { it.groupId == groupId }
            .sortedWith(compareBy({ it.sortOrder }, { it.id }))
            .map { it.copy(payload = it.payload?.copyOf(), nonce = it.nonce?.copyOf()) }
    }

    /**
     * 原地修改一个条目（用于模拟数据库被篡改/损坏）。
     *
     * @param entryId 条目 id。
     * @param transform 变换函数。
     */
    fun mutateEntry(entryId: Long, transform: (PhraseEntryEntity) -> PhraseEntryEntity) {
        synchronized(lock) {
            val current = entries[entryId] ?: throw AssertionError("entry $entryId missing")
            entries[entryId] = transform(current)
        }
    }

    /** 映射分组实体为展示模型。 */
    override fun groups(): Flow<List<PhraseGroup>> = flowOf(
        synchronized(lock) {
            groups.values
                .sortedWith(compareBy({ it.encrypted }, { it.sortOrder }, { it.id }))
                .map { group ->
                    PhraseGroup(
                        id = group.id,
                        name = group.name,
                        encrypted = group.encrypted,
                        sortOrder = group.sortOrder,
                        createdAt = group.createdAt,
                        updatedAt = group.updatedAt,
                    )
                }
        }
    )

    /** 返回分组原始条目 Flow 快照。 */
    override fun entriesRaw(groupId: Long): Flow<List<PhraseEntryEntity>> = flowOf(entriesOf(groupId))

    /** 读取并校验包装密钥元数据（与 Task 1 策略一致）。 */
    override suspend fun getGroupSecret(groupId: Long): PhraseGroupSecret {
        getGroupSecretCalls.incrementAndGet()
        val active = activeGetGroupSecret.incrementAndGet()
        maxConcurrentGetGroupSecret.updateAndGet { maxOf(it, active) }
        try {
            getGroupSecretGate?.invoke()
            return synchronized(lock) { readSecretLocked(groupId) }
        } finally {
            activeGetGroupSecret.decrementAndGet()
        }
    }

    /** 事务化保存包装密钥元数据（与 Task 1 策略一致）。 */
    override suspend fun saveWrappedDek(
        groupId: Long,
        wrappedDek: ByteArray,
        wrapNonce: ByteArray,
        keyVersion: Int,
    ) {
        if (wrappedDek.isEmpty()) throw PhraseException(PhraseError.InvalidWrappedDek)
        if (wrapNonce.isEmpty()) throw PhraseException(PhraseError.InvalidWrapNonce)
        if (keyVersion < PhraseLimits.MIN_KEY_VERSION) throw PhraseException(PhraseError.InvalidKeyVersion)
        val wrappedCopy = wrappedDek.copyOf()
        val nonceCopy = wrapNonce.copyOf()
        synchronized(lock) {
            val group = groups[groupId] ?: throw PhraseException(PhraseError.GroupNotFound)
            if (!group.encrypted) throw PhraseException(PhraseError.GroupNotEncrypted)
            val existingWrapped = group.wrappedDek
            val existingNonce = group.wrapNonce
            if (existingWrapped == null && existingNonce == null) {
                if (group.keyVersion != PhraseLimits.INITIAL_KEY_VERSION) {
                    throw PhraseException(PhraseError.KeyStateMismatch)
                }
                if (entries.values.any { it.groupId == groupId }) {
                    throw PhraseException(PhraseError.KeyStateMismatch)
                }
            } else {
                if (existingWrapped == null || existingNonce == null ||
                    existingWrapped.isEmpty() || existingNonce.isEmpty() ||
                    group.keyVersion < PhraseLimits.MIN_KEY_VERSION
                ) {
                    throw PhraseException(PhraseError.KeyStateMismatch)
                }
                if (keyVersion <= group.keyVersion) {
                    throw PhraseException(PhraseError.InvalidKeyVersion)
                }
            }
            groups[groupId] = group.copy(
                wrappedDek = wrappedCopy,
                wrapNonce = nonceCopy,
                keyVersion = keyVersion,
                updatedAt = clock(),
            )
            saveWrappedDekCalls.incrementAndGet()
        }
        // 写入已完成但尚未返回；测试可在此挂起并注入 lockAll，覆盖“saveWrappedDek 后、提交会话前”竞态。
        afterSaveWrappedDekGate?.invoke()
    }

    /** 新增密文条目（校验参数与分组类型）。 */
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
        return synchronized(lock) {
            val group = groups[groupId] ?: throw PhraseException(PhraseError.GroupNotFound)
            if (!group.encrypted) throw PhraseException(PhraseError.GroupNotEncrypted)
            val id = nextEntryId++
            val now = clock()
            entries[id] = PhraseEntryEntity(
                id = id,
                uid = uid,
                groupId = groupId,
                payload = payloadCopy,
                nonce = nonceCopy,
                cryptoVersion = cryptoVersion,
                sortOrder = entries.values.filter { it.groupId == groupId }.maxOfOrNull { it.sortOrder }?.plus(1) ?: 0,
                createdAt = now,
                updatedAt = now,
            )
            id
        }
    }

    /** 更新密文条目，保留 uid/分组/排序/创建时间。 */
    override suspend fun updateEncryptedEntry(
        entryId: Long,
        payload: ByteArray,
        nonce: ByteArray,
        cryptoVersion: Int,
    ) {
        validateEncryptedFields(null, payload, nonce, cryptoVersion)
        val payloadCopy = payload.copyOf()
        val nonceCopy = nonce.copyOf()
        synchronized(lock) {
            val entry = entries[entryId] ?: throw PhraseException(PhraseError.EntryNotFound)
            val group = groups[entry.groupId] ?: throw PhraseException(PhraseError.GroupNotFound)
            if (!group.encrypted) throw PhraseException(PhraseError.EntryNotEncrypted)
            if (entry.title != null || entry.content != null || entry.payload == null || entry.nonce == null) {
                throw PhraseException(PhraseError.EntryNotEncrypted)
            }
            entries[entryId] = entry.copy(
                payload = payloadCopy,
                nonce = nonceCopy,
                cryptoVersion = cryptoVersion,
                updatedAt = clock(),
            )
        }
    }

    /** 删除条目。 */
    override suspend fun deleteEntry(entryId: Long) {
        synchronized(lock) {
            entries.remove(entryId) ?: throw PhraseException(PhraseError.EntryNotFound)
        }
    }

    /** seed 不由本 fake 覆盖（测试直接注入分组）。 */
    override suspend fun ensureSeedGroups() {
        throw UnsupportedOperationException("not used by PhraseVaultManager tests")
    }

    /** 普通组创建不由本 fake 覆盖。 */
    override suspend fun createGroup(name: String): Long {
        throw UnsupportedOperationException("not used by PhraseVaultManager tests")
    }

    /** 普通组改名不由本 fake 覆盖。 */
    override suspend fun renameGroup(id: Long, name: String) {
        throw UnsupportedOperationException("not used by PhraseVaultManager tests")
    }

    /** 普通组删除不由本 fake 覆盖。 */
    override suspend fun deleteGroup(id: Long) {
        throw UnsupportedOperationException("not used by PhraseVaultManager tests")
    }

    /** 普通条目新增不由本 fake 覆盖。 */
    override suspend fun addPlainEntry(groupId: Long, title: String, content: String): Long {
        throw UnsupportedOperationException("not used by PhraseVaultManager tests")
    }

    /** 普通条目更新不由本 fake 覆盖。 */
    override suspend fun updatePlainEntry(entryId: Long, title: String, content: String) {
        throw UnsupportedOperationException("not used by PhraseVaultManager tests")
    }

    /** 明文搜索不由本 fake 覆盖。 */
    override suspend fun searchPlainEntries(groupId: Long, query: String): List<PhraseEntry> {
        throw UnsupportedOperationException("not used by PhraseVaultManager tests")
    }

    /** 读取并校验包装密钥元数据，与 Task 1 fail-closed 规则一致。 */
    private fun readSecretLocked(groupId: Long): PhraseGroupSecret {
        val group = groups[groupId] ?: throw PhraseException(PhraseError.GroupNotFound)
        if (!group.encrypted) throw PhraseException(PhraseError.GroupNotEncrypted)
        val wrapped = group.wrappedDek
        val nonce = group.wrapNonce
        if (wrapped == null && nonce == null) {
            if (group.keyVersion != PhraseLimits.INITIAL_KEY_VERSION) {
                throw PhraseException(PhraseError.KeyStateMismatch)
            }
            return PhraseGroupSecret(wrappedDek = null, wrapNonce = null, keyVersion = group.keyVersion)
        }
        if (wrapped == null || nonce == null || wrapped.isEmpty() || nonce.isEmpty() ||
            group.keyVersion < PhraseLimits.MIN_KEY_VERSION
        ) {
            throw PhraseException(PhraseError.KeyStateMismatch)
        }
        return PhraseGroupSecret(wrappedDek = wrapped.copyOf(), wrapNonce = nonce.copyOf(), keyVersion = group.keyVersion)
    }

    /** 校验密文字段参数（与 Task 1 repository 相同的最小约束）。 */
    private fun validateEncryptedFields(
        uid: String?,
        payload: ByteArray,
        nonce: ByteArray,
        cryptoVersion: Int,
    ) {
        if (uid != null && uid.isBlank()) throw PhraseException(PhraseError.InvalidUid)
        if (payload.isEmpty()) throw PhraseException(PhraseError.InvalidPayload)
        if (nonce.isEmpty()) throw PhraseException(PhraseError.InvalidNonce)
        if (cryptoVersion < PhraseLimits.MIN_CRYPTO_VERSION) throw PhraseException(PhraseError.InvalidCryptoVersion)
    }
}
