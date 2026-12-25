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
import org.fcitx.fcitx5.android.data.phrase.crypto.PhraseCryptoConstants
import org.fcitx.fcitx5.android.data.phrase.db.PhraseDatabase
import org.fcitx.fcitx5.android.data.phrase.db.PhraseGroupEntity
import org.fcitx.fcitx5.android.data.phrase.db.RoomPhraseTransactionRunner
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * `phrasedb` v1 → v2 Room 迁移 instrumented 测试。
 *
 * v1 fixture 不手写 SQL/hash：测试从 `androidTest/assets/schemas/.../1.json` 读取真实 Room 导出
 * 的 v1 schema（`createSql`/`indices`/`setupQueries`），构造数据库并插入明文组、加密组与条目；
 * 随后以 v2 Room + [PhraseDatabase.MIGRATION_1_2] 打开数据库，验证迁移成功、旧数据/密文保留、
 * 新增密码包装列为 NULL，并在迁移后的数据库上执行密码包装写入/清除与纯密码初始化路径。
 *
 * **需要 Android 设备或模拟器运行**；本仓库无本地设备/禁止本地 Gradle，本测试未在本机编译
 * 或运行，需云端 `androidTest` 编译/设备执行验证。CI 另有 KSP 生成 schema 与 git diff 门禁，
 * 以及 JVM 侧静态 schema/迁移断言与 repository 策略测试。
 */
class PhraseDatabaseMigrationTest {

    /** 测试 APK Context（读取 androidTest assets 中的真实 v1 schema）。 */
    private lateinit var testContext: Context

    /** 目标应用 Context（创建/删除测试数据库）。 */
    private lateinit var targetContext: Context

    /** 每用例唯一数据库名，避免并行/残留干扰。 */
    private lateinit var databaseName: String

    /** 每个用例前准备独立数据库名并清理旧文件。 */
    @Before
    fun setUp() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        testContext = instrumentation.context
        targetContext = instrumentation.targetContext
        databaseName = "phrase-migration-test-${System.nanoTime()}.db"
        targetContext.deleteDatabase(databaseName)
    }

    /** 每个用例后删除测试数据库文件。 */
    @After
    fun tearDown() {
        targetContext.deleteDatabase(databaseName)
    }

    /**
     * 使用真实 1.json 构造 v1 数据库并插入既有数据，再打开 v2 Room 触发迁移。
     *
     * 迁移完成后断言分组/条目/密文未丢失、新增 4 个密码包装字段均为 NULL，并验证迁移后的
     * 密码包装 save/clear 与空组纯密码 initialize 路径可在真实 Room 表上运行。
     */
    @Test
    fun migrate1To2PreservesDataAndSupportsPasswordWrites() {
        val schema = loadV1Schema()
        assertEquals(1, schema.getInt("version"))
        val databaseFile = targetContext.getDatabasePath(databaseName)
        databaseFile.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(databaseFile, null)
        try {
            createSchema(raw, schema)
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
            raw.version = schema.getInt("version")
        } finally {
            raw.close()
        }

        val database = Room.databaseBuilder(targetContext, PhraseDatabase::class.java, databaseName)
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

            // 迁移后写密码路径：在既有指纹包装组上 set/clear 密码包装，再在新空组上纯密码初始化。
            val dao = database.phraseDao()
            val repository = DefaultPhraseRepository(
                dao = dao,
                transactionRunner = RoomPhraseTransactionRunner(database),
                clock = { 500L },
            )
            val wrapped = ByteArray(
                PhraseCryptoConstants.KEY_SIZE_BYTES + PhraseCryptoConstants.TAG_SIZE_BITS / 8
            ) { (it + 1).toByte() }
            val nonce = ByteArray(PhraseCryptoConstants.NONCE_SIZE_BYTES) { (it + 2).toByte() }
            val salt = ByteArray(PhraseLimits.PASSWORD_SALT_SIZE_BYTES) { (it + 3).toByte() }
            val iterations = PhraseLimits.MIN_PASSWORD_ITERATIONS
            runBlocking {
                repository.savePasswordWrap(
                    groupId = 2L,
                    wrappedDek = wrapped,
                    wrapNonce = nonce,
                    salt = salt,
                    iterations = iterations,
                    expectedKeyVersion = 1,
                )
                val saved = repository.getGroupSecret(2L)
                assertNotNull(saved.passwordWrap)
                assertArrayEquals(wrapped, saved.passwordWrap!!.wrappedDek)
                assertEquals(1, saved.keyVersion)
                repository.clearPasswordWrap(2L)
                assertNull(repository.getGroupSecret(2L).passwordWrap)

                val freshId = dao.insertGroup(
                    PhraseGroupEntity(
                        name = "迁移后密码组",
                        encrypted = true,
                        sortOrder = 2,
                        createdAt = 200L,
                        updatedAt = 200L,
                    )
                )
                repository.initializePasswordWrap(
                    groupId = freshId,
                    wrappedDek = wrapped,
                    wrapNonce = nonce,
                    salt = salt,
                    iterations = iterations,
                    keyVersion = PhraseLimits.MIN_KEY_VERSION,
                )
                val fresh = repository.getGroupSecret(freshId)
                assertNull(fresh.wrappedDek)
                assertNotNull(fresh.passwordWrap)
                assertEquals(PhraseLimits.MIN_KEY_VERSION, fresh.keyVersion)
            }
        } finally {
            database.close()
        }
    }

    /**
     * 读取 androidTest assets 中的真实 v1 schema（由 Room 导出，随仓库提交）。
     *
     * @return schema 的 `database` JSON 对象（含 version/entities/indices/setupQueries/identityHash）。
     */
    private fun loadV1Schema(): JSONObject {
        val assetPath = "schemas/org.fcitx.fcitx5.android.data.phrase.db.PhraseDatabase/1.json"
        val text = testContext.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
        return JSONObject(text).getJSONObject("database")
    }

    /**
     * 按真实 v1 schema 的 createSql/indices/setupQueries 构造 SQLite 数据库。
     *
     * @param raw 目标 SQLite 数据库。
     * @param schema 真实 v1 schema 的 `database` 对象。
     */
    private fun createSchema(raw: SQLiteDatabase, schema: JSONObject) {
        val entities = schema.getJSONArray("entities")
        for (entityIndex in 0 until entities.length()) {
            val entity = entities.getJSONObject(entityIndex)
            val tableName = entity.getString("tableName")
            raw.execSQL(entity.getString("createSql").replace(TABLE_NAME_PLACEHOLDER, tableName))
            val indices = entity.optJSONArray("indices") ?: continue
            for (indexIndex in 0 until indices.length()) {
                val index = indices.getJSONObject(indexIndex)
                raw.execSQL(index.getString("createSql").replace(TABLE_NAME_PLACEHOLDER, tableName))
            }
        }
        val setupQueries = schema.getJSONArray("setupQueries")
        for (index in 0 until setupQueries.length()) {
            raw.execSQL(setupQueries.getString(index))
        }
    }

    /** Room 导出 schema 中表名占位符。 */
    private companion object {
        const val TABLE_NAME_PLACEHOLDER = "\${TABLE_NAME}"
    }
}
