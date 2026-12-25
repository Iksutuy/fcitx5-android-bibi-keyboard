/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.fcitx.fcitx5.android.data.phrase.db.PhraseDatabase
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * `phrasedb` v1 → v2 Room 迁移 instrumented 测试。
 *
 * 用原生 SQLite 构造 v1 schema（与 `schemas/.../1.json` 一致）并插入明文组、加密组与条目，
 * 随后以 v2 Room + [PhraseDatabase.MIGRATION_1_2] 打开数据库，验证：迁移成功执行、旧分组/条目
 * 与密文保留、新增密码包装列存在且为 NULL（不影响既有指纹加密组）、共享 keyVersion 保留。
 *
 * **需要 Android 设备或模拟器运行**；本仓库无本地设备/禁止本地 Gradle，本测试未在本机编译
 * 或运行，需云端 `androidTest` 编译/设备执行验证。JVM 侧另有静态 schema/迁移断言与
 * repository 策略测试。
 */
class PhraseDatabaseMigrationTest {

    /** 测试目标 Context。 */
    private lateinit var context: Context

    /** 每用例唯一数据库名，避免并行/残留干扰。 */
    private lateinit var databaseName: String

    /** 每个用例前准备独立数据库名并清理旧文件。 */
    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        databaseName = "phrase-migration-test-${System.nanoTime()}.db"
        context.deleteDatabase(databaseName)
    }

    /** 每个用例后删除测试数据库文件。 */
    @After
    fun tearDown() {
        context.deleteDatabase(databaseName)
    }

    /**
     * 构造与 v1 schema 一致的数据库并插入既有数据，再打开 v2 Room 触发迁移。
     *
     * 迁移完成后断言分组/条目/密文未丢失，新增的 4 个密码包装字段均为 NULL。
     */
    @Test
    fun migrate1To2PreservesGroupsEntriesAndCiphertext() {
        val databaseFile = context.getDatabasePath(databaseName)
        databaseFile.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(databaseFile, null)
        try {
            raw.execSQL(V1_CREATE_GROUP)
            raw.execSQL(V1_CREATE_ENTRY)
            raw.execSQL(V1_CREATE_ENTRY_INDEX)
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)"
            )
            raw.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id,identity_hash) " +
                    "VALUES(42, 'bbfeda81dd343218f3c57e5785d7e0bc')"
            )
            raw.execSQL(
                "INSERT INTO phrase_group " +
                    "(id, name, encrypted, wrappedDek, wrapNonce, keyVersion, sortOrder, createdAt, updatedAt) " +
                    "VALUES (1, '常用语', 0, NULL, NULL, 0, 0, 100, 100)"
            )
            raw.execSQL(
                "INSERT INTO phrase_group " +
                    "(id, name, encrypted, wrappedDek, wrapNonce, keyVersion, sortOrder, createdAt, updatedAt) " +
                    "VALUES (2, '加密分组', 1, X'0102', X'0304', 1, 1, 100, 100)"
            )
            raw.execSQL(
                "INSERT INTO phrase_entry " +
                    "(id, uid, groupId, title, content, sortOrder, createdAt, updatedAt) " +
                    "VALUES (1, 'uid-plain', 1, '标题', '内容', 0, 100, 100)"
            )
            raw.execSQL(
                "INSERT INTO phrase_entry " +
                    "(id, uid, groupId, payload, nonce, cryptoVersion, sortOrder, createdAt, updatedAt) " +
                    "VALUES (2, 'uid-secret', 2, X'0A0B', X'0C0D', 1, 0, 100, 100)"
            )
            raw.version = 1
        } finally {
            raw.close()
        }

        val database = Room.databaseBuilder(context, PhraseDatabase::class.java, databaseName)
            .addMigrations(PhraseDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()
        try {
            val groups = runBlocking { database.phraseDao().getGroups() }
            assertEquals(2, groups.size)
            val plainGroup = groups.single { !it.encrypted }
            assertEquals("常用语", plainGroup.name)
            assertNull(plainGroup.wrappedDek)
            assertNull(plainGroup.passwordWrappedDek)
            assertNull(plainGroup.passwordWrapNonce)
            assertNull(plainGroup.passwordSalt)
            assertNull(plainGroup.passwordIterations)

            val encryptedGroup = groups.single { it.encrypted }
            assertEquals("加密分组", encryptedGroup.name)
            assertEquals(1, encryptedGroup.keyVersion)
            assertArrayEquals(byteArrayOf(1, 2), encryptedGroup.wrappedDek!!)
            assertArrayEquals(byteArrayOf(3, 4), encryptedGroup.wrapNonce!!)
            assertNull(encryptedGroup.passwordWrappedDek)
            assertNull(encryptedGroup.passwordWrapNonce)
            assertNull(encryptedGroup.passwordSalt)
            assertNull(encryptedGroup.passwordIterations)

            val plainEntries = runBlocking { database.phraseDao().getEntriesRaw(1L) }
            assertEquals(1, plainEntries.size)
            assertEquals("标题", plainEntries.single().title)
            assertEquals("内容", plainEntries.single().content)
            assertNull(plainEntries.single().payload)

            val encryptedEntries = runBlocking { database.phraseDao().getEntriesRaw(2L) }
            assertEquals(1, encryptedEntries.size)
            val encryptedEntry = encryptedEntries.single()
            assertEquals("uid-secret", encryptedEntry.uid)
            assertNull(encryptedEntry.title)
            assertNull(encryptedEntry.content)
            assertArrayEquals(byteArrayOf(10, 11), encryptedEntry.payload!!)
            assertArrayEquals(byteArrayOf(12, 13), encryptedEntry.nonce!!)
            assertEquals(1, encryptedEntry.cryptoVersion)
        } finally {
            database.close()
        }
    }

    /** 与 `1.json` 一致的 v1 `phrase_group` 建表 SQL。 */
    private companion object {
        const val V1_CREATE_GROUP =
            "CREATE TABLE IF NOT EXISTS `phrase_group` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, " +
                "`encrypted` INTEGER NOT NULL, `wrappedDek` BLOB, `wrapNonce` BLOB, " +
                "`keyVersion` INTEGER NOT NULL, `sortOrder` INTEGER NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)"

        const val V1_CREATE_ENTRY =
            "CREATE TABLE IF NOT EXISTS `phrase_entry` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `uid` TEXT NOT NULL, " +
                "`groupId` INTEGER NOT NULL, `title` TEXT, `content` TEXT, `payload` BLOB, " +
                "`nonce` BLOB, `cryptoVersion` INTEGER, `sortOrder` INTEGER NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                "FOREIGN KEY(`groupId`) REFERENCES `phrase_group`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )"

        const val V1_CREATE_ENTRY_INDEX =
            "CREATE INDEX IF NOT EXISTS `index_phrase_entry_groupId` " +
                "ON `phrase_entry` (`groupId`)"
    }
}
