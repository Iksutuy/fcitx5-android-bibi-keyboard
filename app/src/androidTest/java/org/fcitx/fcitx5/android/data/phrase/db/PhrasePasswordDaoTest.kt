/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.db

import android.content.Context
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.fcitx.fcitx5.android.data.phrase.PhraseLimits
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseCryptoConstants
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * Room DAO 备用密码写方法运行时覆盖：`initializePasswordWrap`、`updatePasswordWrap`、
 * `clearPasswordWrap`。
 *
 * 使用内存 Room 数据库验证 targeted UPDATE 的列写入、`updatedAt` 更新、`keyVersion` 共享语义、
 * 清除时保留指纹包装字段，以及清空密码包装后不再影响普通字段。
 *
 * **需要 Android 设备或模拟器运行**；禁止本地 Gradle 且无设备，本测试未在本机编译/运行，
 * 仅作为 androidTest 编译与设备验证用例。
 */
class PhrasePasswordDaoTest {

    /** 目标 Context。 */
    private lateinit var context: Context

    /** 内存数据库。 */
    private lateinit var database: PhraseDatabase

    /** 被测 DAO。 */
    private lateinit var dao: PhraseDao

    /** 每个用例创建独立内存数据库。 */
    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, PhraseDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.phraseDao()
    }

    /** 每个用例关闭内存数据库。 */
    @After
    fun tearDown() {
        database.close()
    }

    /**
     * 空加密组初始化、更新、清除密码包装：验证 4 列与 keyVersion/updatedAt 精确变化。
     */
    @Test
    fun passwordWrapDaoMethodsWriteUpdateAndClear() = runBlocking {
        val groupId = dao.insertGroup(
            PhraseGroupEntity(
                name = "密码组",
                encrypted = true,
                createdAt = 1L,
                updatedAt = 1L,
            )
        )
        val wrapped1 = ByteArray(PhraseCryptoConstants.KEY_SIZE_BYTES + 16) { (it + 1).toByte() }
        val nonce1 = ByteArray(PhraseCryptoConstants.NONCE_SIZE_BYTES) { (it + 2).toByte() }
        val salt1 = ByteArray(PhraseLimits.PASSWORD_SALT_SIZE_BYTES) { (it + 3).toByte() }

        dao.initializePasswordWrap(
            id = groupId,
            wrappedDek = wrapped1,
            wrapNonce = nonce1,
            salt = salt1,
            iterations = PhraseLimits.MIN_PASSWORD_ITERATIONS,
            keyVersion = PhraseLimits.MIN_KEY_VERSION,
            updatedAt = 11L,
        )
        val initialized = dao.getGroup(groupId)!!
        assertArrayEquals(wrapped1, initialized.passwordWrappedDek!!)
        assertArrayEquals(nonce1, initialized.passwordWrapNonce!!)
        assertArrayEquals(salt1, initialized.passwordSalt!!)
        assertEquals(PhraseLimits.MIN_PASSWORD_ITERATIONS, initialized.passwordIterations)
        assertEquals(PhraseLimits.MIN_KEY_VERSION, initialized.keyVersion)
        assertNull(initialized.wrappedDek)
        assertNull(initialized.wrapNonce)
        assertEquals(11L, initialized.updatedAt)

        val wrapped2 = ByteArray(PhraseCryptoConstants.KEY_SIZE_BYTES + 16) { (it + 21).toByte() }
        val nonce2 = ByteArray(PhraseCryptoConstants.NONCE_SIZE_BYTES) { (it + 22).toByte() }
        val salt2 = ByteArray(PhraseLimits.PASSWORD_SALT_SIZE_BYTES) { (it + 23).toByte() }
        dao.updatePasswordWrap(
            id = groupId,
            wrappedDek = wrapped2,
            wrapNonce = nonce2,
            salt = salt2,
            iterations = PhraseLimits.MIN_PASSWORD_ITERATIONS + 5,
            updatedAt = 22L,
        )
        val updated = dao.getGroup(groupId)!!
        assertArrayEquals(wrapped2, updated.passwordWrappedDek!!)
        assertArrayEquals(nonce2, updated.passwordWrapNonce!!)
        assertArrayEquals(salt2, updated.passwordSalt!!)
        assertEquals(PhraseLimits.MIN_PASSWORD_ITERATIONS + 5, updated.passwordIterations)
        assertEquals(PhraseLimits.MIN_KEY_VERSION, updated.keyVersion)
        assertEquals(22L, updated.updatedAt)

        dao.clearPasswordWrap(id = groupId, updatedAt = 33L)
        val cleared = dao.getGroup(groupId)!!
        assertNull(cleared.passwordWrappedDek)
        assertNull(cleared.passwordWrapNonce)
        assertNull(cleared.passwordSalt)
        assertNull(cleared.passwordIterations)
        assertEquals(PhraseLimits.MIN_KEY_VERSION, cleared.keyVersion)
        assertEquals(33L, cleared.updatedAt)
    }

    /**
     * 指纹+密码双包装组：`clearPasswordWrap` 只清密码 4 列，保留指纹包装与共享 keyVersion。
     */
    @Test
    fun clearPasswordWrapPreservesFingerprintWrapAndKeyVersion() = runBlocking {
        val groupId = dao.insertGroup(
            PhraseGroupEntity(
                name = "双包装组",
                encrypted = true,
                wrappedDek = byteArrayOf(9, 8, 7),
                wrapNonce = byteArrayOf(6, 5, 4),
                keyVersion = PhraseLimits.MIN_KEY_VERSION,
                createdAt = 1L,
                updatedAt = 1L,
            )
        )
        val wrapped = ByteArray(PhraseCryptoConstants.KEY_SIZE_BYTES + 16) { (it + 31).toByte() }
        val nonce = ByteArray(PhraseCryptoConstants.NONCE_SIZE_BYTES) { (it + 32).toByte() }
        val salt = ByteArray(PhraseLimits.PASSWORD_SALT_SIZE_BYTES) { (it + 33).toByte() }
        dao.updatePasswordWrap(
            id = groupId,
            wrappedDek = wrapped,
            wrapNonce = nonce,
            salt = salt,
            iterations = PhraseLimits.MIN_PASSWORD_ITERATIONS,
            updatedAt = 41L,
        )
        dao.clearPasswordWrap(id = groupId, updatedAt = 42L)

        val cleared = dao.getGroup(groupId)!!
        assertArrayEquals(byteArrayOf(9, 8, 7), cleared.wrappedDek!!)
        assertArrayEquals(byteArrayOf(6, 5, 4), cleared.wrapNonce!!)
        assertEquals(PhraseLimits.MIN_KEY_VERSION, cleared.keyVersion)
        assertNull(cleared.passwordWrappedDek)
        assertNull(cleared.passwordWrapNonce)
        assertNull(cleared.passwordSalt)
        assertNull(cleared.passwordIterations)
        assertEquals(42L, cleared.updatedAt)
    }
}
