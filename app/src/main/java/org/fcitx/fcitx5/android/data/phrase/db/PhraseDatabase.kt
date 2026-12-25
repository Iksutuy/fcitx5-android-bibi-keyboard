/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import org.fcitx.fcitx5.android.data.phrase.DefaultPhraseRepository
import org.fcitx.fcitx5.android.data.phrase.PhraseRepository
import org.fcitx.fcitx5.android.data.phrase.PhraseTransactionRunner

/**
 * 常用语独立 Room 数据库（`phrasedb`，version = 2）。
 *
 * 与剪贴板数据库 `clipdb` 完全隔离：不修改 [org.fcitx.fcitx5.android.data.clipboard.db.ClipboardDatabase]
 * 或剪贴板数据路径，不把加密条目写入 quickphrase 明文文件。Schema 通过 KSP 导出到
 * `app/schemas/`；不启用破坏性迁移，避免升级时静默清空本地密码。v1→v2 仅向 `phrase_group`
 * 追加备用密码包装字段（可空 BLOB/INTEGER），既有分组、条目与密文保持不变。首次打开由
 * [getInstance] 惰性触发，不在 `Application.onCreate` 初始化。
 */
@Database(
    entities = [PhraseGroupEntity::class, PhraseEntryEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class PhraseDatabase : RoomDatabase() {
    /**
     * 返回常用语 DAO。
     *
     * @return 本数据库对应的 [PhraseDao]。
     */
    abstract fun phraseDao(): PhraseDao

    companion object {
        /** 独立数据库文件名（位于应用私有数据库目录，不进入自动备份由后续备份排除规则保证）。 */
        const val DATABASE_NAME = "phrasedb"

        /**
         * v1 → v2 迁移：向 `phrase_group` 追加 4 个可空备用密码包装字段。
         *
         * 使用 `ALTER TABLE ... ADD COLUMN` 保留全部已有分组与条目；新列全部可空，已有指纹加密组
         * 的 `passwordWrappedDek` 等字段为 NULL，不能仅凭新密码解锁，必须先通过既有认证方式解锁
         * 后设置备用密码。纯密码新组由 PhraseVaultManager 初始化时写入这些字段。
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            /**
             * 执行迁移 SQL。
             *
             * @param db 待迁移的 SQLite 数据库。
             */
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE ${PhraseGroupEntity.TABLE_NAME} ADD COLUMN passwordWrappedDek BLOB"
                )
                db.execSQL(
                    "ALTER TABLE ${PhraseGroupEntity.TABLE_NAME} ADD COLUMN passwordWrapNonce BLOB"
                )
                db.execSQL(
                    "ALTER TABLE ${PhraseGroupEntity.TABLE_NAME} ADD COLUMN passwordSalt BLOB"
                )
                db.execSQL(
                    "ALTER TABLE ${PhraseGroupEntity.TABLE_NAME} ADD COLUMN passwordIterations INTEGER"
                )
            }
        }

        @Volatile
        private var instance: PhraseDatabase? = null

        /**
         * 获取进程内共享的数据库单例；首次调用时通过 [Room.databaseBuilder] 惰性打开 `phrasedb`。
         *
         * 线程安全：双检锁；首次打开可能进行磁盘 IO，不应在主线程首次调用（Room 默认禁止主线程查询）。
         *
         * @param context 任意 Context；内部使用 applicationContext，避免泄漏 Activity。
         * @return 进程内共享的 [PhraseDatabase]。
         */
        fun getInstance(context: Context): PhraseDatabase {
            instance?.let { return it }
            synchronized(this) {
                instance?.let { return it }
                val appContext = context.applicationContext
                return Room.databaseBuilder(appContext, PhraseDatabase::class.java, DATABASE_NAME)
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { instance = it }
            }
        }
    }
}

/**
 * 基于 Room [withTransaction] 的 [PhraseTransactionRunner] 实现。
 *
 * 事务内代码在 Room 的事务线程执行，抛出异常时由 Room 回滚；同一数据库的写事务串行执行。
 *
 * @param database 与 DAO 对应的同一 [PhraseDatabase] 实例；不得传入其它数据库。
 */
class RoomPhraseTransactionRunner(
    private val database: PhraseDatabase,
) : PhraseTransactionRunner {
    /**
     * 在单个 Room 事务中执行 [block] 并返回结果。
     *
     * @param block 事务内代码。
     * @return [block] 的返回值。
     * @throws Exception [block] 抛出的异常（事务回滚）。
     */
    override suspend fun <T> runInTransaction(block: suspend () -> T): T =
        database.withTransaction { block() }
}

/**
 * 进程级常用语仓库入口，供 Activity、IME 与 PhraseVaultManager 共享同一数据库连接。
 *
 * 首次调用时惰性打开 `phrasedb` 并创建 [DefaultPhraseRepository]；仓库本身不持有可变状态，
 * 共享单例保证所有调用方经过同一事务执行器。线程安全：双检锁 + `@Volatile`。
 */
object PhraseRepositories {
    @Volatile
    private var instance: PhraseRepository? = null

    /**
     * 获取进程内共享的 [PhraseRepository]。
     *
     * 首次调用可能进行磁盘 IO，不应在主线程首次调用；调用方负责在合适协程调度器上使用
     * 返回仓库的挂起方法。
     *
     * @param context 任意 Context；内部使用 applicationContext。
     * @return 进程内共享的常用语仓库。
     */
    fun getInstance(context: Context): PhraseRepository {
        instance?.let { return it }
        synchronized(this) {
            instance?.let { return it }
            val database = PhraseDatabase.getInstance(context)
            return DefaultPhraseRepository(
                dao = database.phraseDao(),
                transactionRunner = RoomPhraseTransactionRunner(database),
            ).also { instance = it }
        }
    }
}
