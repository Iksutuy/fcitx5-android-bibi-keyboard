/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.phrase.crypto

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.phrase.PhraseEntry
import org.fcitx.fcitx5.android.data.phrase.PhraseError
import org.fcitx.fcitx5.android.data.phrase.PhraseException
import org.fcitx.fcitx5.android.data.phrase.PhraseGroup
import org.fcitx.fcitx5.android.data.phrase.PhraseLimits
import org.fcitx.fcitx5.android.data.phrase.PhrasePasswordWrap
import org.fcitx.fcitx5.android.data.phrase.PhraseRepository
import org.fcitx.fcitx5.android.data.phrase.PhraseValidationResult
import org.fcitx.fcitx5.android.data.phrase.PhraseValidator
import org.fcitx.fcitx5.android.data.phrase.db.PhraseEntryEntity
import org.fcitx.fcitx5.android.data.phrase.db.PhraseRepositories
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * [PhraseVaultManager.prepareUnlock] 的结果。
 *
 * [AlreadyUnlocked] 表示会话仍有效，无需认证；[Authenticate] 携带一次性 pending `handle` 与必须
 * 放入 `BiometricPrompt.CryptoObject` 的 [Cipher]。`handle` 只应保存在内存中，不得写入 Intent、
 * 日志或持久化存储。
 */
sealed class PhraseUnlockPrepare {
    /** 加密分组已处于解锁会话中，不需要再次认证。 */
    data object AlreadyUnlocked : PhraseUnlockPrepare()

    /**
     * 需要用户认证。
     *
     * @property handle 一次性 pending 解锁 handle；`completeUnlock` 成功或失败后即失效。
     * @property cipher 已初始化且绑定本次操作（首次包装或解包）的 Cipher；必须交给
     * `BiometricPrompt.CryptoObject`，认证成功后原样传给 `completeUnlock`。
     */
    data class Authenticate(val handle: String, val cipher: Cipher) : PhraseUnlockPrepare() {
        /**
         * 返回不包含 handle/Cipher 细节的调试字符串，避免 handle 进入日志或崩溃报告。
         *
         * @return 已脱敏描述。
         */
        override fun toString(): String = "Authenticate(handle=<redacted>, cipher=<redacted>)"
    }
}

/**
 * 解密后的条目标题/内容。
 *
 * 仅存在于内存中；[toString] 已脱敏，避免标题/内容进入日志或崩溃报告。
 *
 * @property title 标题（已按 [PhraseValidator] trim 校验）。
 * @property content 内容（保留首尾空白/换行）。
 */
data class PhraseEntryContent(
    val title: String,
    val content: String,
) {
    /**
     * 返回不包含标题/内容的调试字符串。
     *
     * @return 已脱敏描述。
     */
    override fun toString(): String = "PhraseEntryContent(title=<redacted>, content=<redacted>)"
}

/**
 * 加密条目 payload 的稳定二进制序列化格式。
 *
 * 格式（大端）：`PHR1` 魔数（4 字节）+ 标题 UTF-8 长度（int32）+ 标题 UTF-8 + 内容 UTF-8 长度
 * （int32）+ 内容 UTF-8。标题/内容在编解码时都按 [PhraseValidator] 校验：标题 trim 后 1..120
 * 码点，内容不 trim、非纯空白、1..8192 码点；严格拒绝非法 UTF-8、负长度、超限长度与尾随字节。
 * 格式版本由密文 `cryptoVersion` 与 AAD 绑定，本对象不重复携带版本。
 *
 * 无状态、线程安全；编码/解码失败不返回部分内容，异常不含标题/内容明文。
 */
object PhraseEntryPayload {
    /** payload 魔数，用于快速拒绝明显损坏的数据。 */
    private val MAGIC: ByteArray = byteArrayOf('P'.code.toByte(), 'H'.code.toByte(), 'R'.code.toByte(), '1'.code.toByte())

    /** 长度字段字节数（int32）。 */
    private const val LENGTH_FIELD_BYTES: Int = 4

    /** 标题 UTF-8 最大字节数（每码点最多 4 字节）。 */
    private const val MAX_TITLE_BYTES: Int = PhraseLimits.MAX_TITLE_LENGTH * 4

    /** 内容 UTF-8 最大字节数（每码点最多 4 字节）。 */
    private const val MAX_CONTENT_BYTES: Int = PhraseLimits.MAX_CONTENT_LENGTH * 4

    /**
     * 把标题/内容编码为稳定二进制 payload。
     *
     * @param title 原始标题；校验后 trim。
     * @param content 原始内容；保留首尾空白。
     * @return 编码后的明文字节；调用方负责用后清零。
     * @throws IllegalArgumentException 标题/内容未通过 [PhraseValidator] 校验或编码后超限时抛出；
     * 异常信息不含输入内容。
     */
    fun encode(title: String, content: String): ByteArray {
        val normalizedTitle = when (val result = PhraseValidator.validateTitle(title)) {
            is PhraseValidationResult.Valid -> result.value
            is PhraseValidationResult.Invalid -> throw IllegalArgumentException("Invalid phrase title")
        }
        val normalizedContent = when (val result = PhraseValidator.validateContent(content)) {
            is PhraseValidationResult.Valid -> result.value
            is PhraseValidationResult.Invalid -> throw IllegalArgumentException("Invalid phrase content")
        }
        val titleBytes = normalizedTitle.toByteArray(Charsets.UTF_8)
        val contentBytes = normalizedContent.toByteArray(Charsets.UTF_8)
        try {
            if (titleBytes.size > MAX_TITLE_BYTES || contentBytes.size > MAX_CONTENT_BYTES) {
                throw IllegalArgumentException("Phrase payload too large")
            }
            val buffer = ByteBuffer.allocate(
                MAGIC.size + LENGTH_FIELD_BYTES + titleBytes.size + LENGTH_FIELD_BYTES + contentBytes.size
            )
            buffer.put(MAGIC)
            buffer.putInt(titleBytes.size)
            buffer.put(titleBytes)
            buffer.putInt(contentBytes.size)
            buffer.put(contentBytes)
            return buffer.array()
        } finally {
            titleBytes.fill(0)
            contentBytes.fill(0)
        }
    }

    /**
     * 解码并校验条目 payload。
     *
     * @param bytes 解密后的明文字节（由调用方在之后清零）。
     * @return 校验通过的标题/内容。
     * @throws PhraseCryptoException [PhraseCryptoError.INVALID_PAYLOAD] 表示魔数/长度/UTF-8 非法、
     * 尾随字节或标题/内容未通过校验；异常不含明文内容。
     */
    fun decode(bytes: ByteArray): PhraseEntryContent {
        if (bytes.size < MAGIC.size + LENGTH_FIELD_BYTES) {
            throw PhraseCryptoException(PhraseCryptoError.INVALID_PAYLOAD)
        }
        val buffer = ByteBuffer.wrap(bytes)
        val magic = ByteArray(MAGIC.size)
        buffer.get(magic)
        if (!magic.contentEquals(MAGIC)) {
            throw PhraseCryptoException(PhraseCryptoError.INVALID_PAYLOAD)
        }
        val titleBytes = readLengthPrefixed(buffer, MAX_TITLE_BYTES)
        val contentBytes = readLengthPrefixed(buffer, MAX_CONTENT_BYTES)
        if (buffer.hasRemaining()) {
            titleBytes.fill(0)
            contentBytes.fill(0)
            throw PhraseCryptoException(PhraseCryptoError.INVALID_PAYLOAD)
        }
        try {
            val title = decodeUtf8(titleBytes)
            val content = decodeUtf8(contentBytes)
            val normalizedTitle = when (val result = PhraseValidator.validateTitle(title)) {
                is PhraseValidationResult.Valid -> result.value
                is PhraseValidationResult.Invalid -> throw PhraseCryptoException(PhraseCryptoError.INVALID_PAYLOAD)
            }
            val normalizedContent = when (val result = PhraseValidator.validateContent(content)) {
                is PhraseValidationResult.Valid -> result.value
                is PhraseValidationResult.Invalid -> throw PhraseCryptoException(PhraseCryptoError.INVALID_PAYLOAD)
            }
            return PhraseEntryContent(normalizedTitle, normalizedContent)
        } finally {
            titleBytes.fill(0)
            contentBytes.fill(0)
        }
    }

    /**
     * 从缓冲区读取一个长度前缀字段并校验边界。
     *
     * @param buffer 当前缓冲区。
     * @param maxBytes 该字段允许的最大字节数。
     * @return 读取出的字节数组。
     * @throws PhraseCryptoException 长度字段不足、为负、超限或超出剩余字节时抛出。
     */
    private fun readLengthPrefixed(buffer: ByteBuffer, maxBytes: Int): ByteArray {
        if (buffer.remaining() < LENGTH_FIELD_BYTES) {
            throw PhraseCryptoException(PhraseCryptoError.INVALID_PAYLOAD)
        }
        val length = buffer.int
        if (length < 0 || length > maxBytes || length > buffer.remaining()) {
            throw PhraseCryptoException(PhraseCryptoError.INVALID_PAYLOAD)
        }
        val result = ByteArray(length)
        buffer.get(result)
        return result
    }

    /**
     * 严格 UTF-8 解码；遇到非法字节序列立即失败，不使用替换字符掩盖损坏。
     *
     * @param bytes 待解码字节。
     * @return 解码后的字符串。
     * @throws PhraseCryptoException 非法 UTF-8 时抛出 [PhraseCryptoError.INVALID_PAYLOAD]。
     */
    private fun decodeUtf8(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (e: CharacterCodingException) {
        throw PhraseCryptoException(PhraseCryptoError.INVALID_PAYLOAD, e)
    }
}

/**
 * 进程级 [PhraseVaultManager] 持有器。
 *
 * Activity、IME、面板必须通过同一持有器（生产为 `PhraseVaultManager.getInstance(context)`）
 * 获取唯一 manager，避免各自持有 Cipher/DEK/明文；[getOrCreate] 线程安全，工厂最多执行一次。
 * 仅持有内存引用，进程死亡后随进程消失；不持久化任何密钥/明文。
 */
class PhraseVaultManagerHolder {
    /** 唯一 manager 实例；双重检查锁 + volatile 保证可见性。 */
    @Volatile
    private var instance: PhraseVaultManager? = null

    /**
     * 返回当前唯一 manager；不存在时调用一次 [factory] 创建。
     *
     * @param factory 创建 manager 的工厂；只在首次调用时执行，不得返回 null。
     * @return 进程内唯一 manager。
     * @throws Exception [factory] 抛出的任何异常；失败时不缓存半初始化实例，后续调用可重试。
     */
    fun getOrCreate(factory: () -> PhraseVaultManager): PhraseVaultManager {
        instance?.let { return it }
        return synchronized(this) {
            instance ?: factory().also { instance = it }
        }
    }

    /**
     * 读取已创建的 manager，但不触发 [getOrCreate] 工厂。
     *
     * 用途：IME 会话控制器在用户尚未使用常用语功能时避免无谓初始化仓库/Keystore；锁定时若无
     * 会话则无需创建 manager。只读快照，不修改状态。
     *
     * @return 已创建的唯一 manager；尚未创建返回 null。
     */
    fun peek(): PhraseVaultManager? = instance
}

/**
 * 加密分组备用密码包装的状态（供解锁页决定展示哪条路径）。
 *
 * 状态只反映元数据组合，不包含密码、DEK 或密文；查询方法对不一致状态 fail-closed。
 */
enum class PhrasePasswordFallbackState {
    /** 无指纹包装、无密码包装且组内没有条目：可调用 `initializeWithPassword` 纯密码初始化。 */
    NOT_CONFIGURED_EMPTY,

    /** 已有指纹包装但无密码包装：需先通过指纹/系统认证解锁，再调用 `setPasswordFallback`。 */
    NOT_CONFIGURED_FINGERPRINT,

    /** 同时存在指纹包装与密码包装：可用指纹或备用密码解锁。 */
    CONFIGURED_FINGERPRINT,

    /** 仅存在密码包装（纯密码新组）：只能用备用密码解锁。 */
    CONFIGURED_PASSWORD_ONLY,
}

/**
 * 常用语本地加密分组的唯一入口（进程级单例）。
 *
 * 封装 [PhraseRepository]（只存密文/元数据）、[PhraseKeyProvider]（Keystore KEK 包装 DEK）、
 * [PhraseCrypto]（AES-256-GCM 条目加解密）与 [PhraseVault]（内存会话，TTL 由设置动态决定，
 * 默认“直到熄屏”即无限 TTL；未注入设置时兜底 60 秒）。Activity、IME、
 * 面板必须共用 [getInstance] 返回的同一实例，禁止各自 new Cipher 或缓存 DEK/明文。
 *
 * 首次初始化流程：`prepareUnlock` 检测无 wrappedDek → 检查是否有异常遗留条目（有则
 * fail-closed）→ 复用/创建 KEK（仅用于初始化 auth-per-use CryptoObject，此时不生成 DEK）并返回
 * 绑定包装 AAD 的 Cipher → 用户认证成功 → `completeUnlock` 重读数据库状态、生成随机 DEK、包装并
 * 原子写入 wrappedDek/wrapNonce/keyVersion → 同一 DEK 入会话。即 KEK 可能早于认证被创建/复用，
 * 但 DEK 只在认证成功后生成、包装、落库；DEK 绝不持久化/导出/记录。
 *
 * 安全边界：
 * - 不信任调用方布尔：`completeUnlock` 只接受一次性 handle + 原 Cipher，并重读
 *   wrappedDek/keyVersion 决定 wrap/unwrap；认证由 auth-per-use Cipher 的 Keystore 授权保证；
 * - 已有条目但无 wrappedDek、元数据不一致、wrapped/版本变化、密钥失效一律 fail-closed；
 * - 锁定/取消/超时清除 pending 与 DEK 引用；加密组锁定期间 `entries` 发射空列表；
 * - 不记录标题/内容/密码/密钥/密文/查询词，不写剪贴板/网络/Intent。
 *
 * 线程模型：`prepareUnlock`/`completeUnlock` 由 [operationMutex] 串行化（跨 suspend 的“读-判-写”
 * 不会并发覆盖 wrappedDek）；pending 表、[lockEpoch] 与入会话提交由 [stateLock] 保护；[PhraseVault]
 * 自身线程安全。非 suspend 的 `lock`/`lockAll` 可在任意线程调用并递增 [lockEpoch]：`prepareUnlock`
 * 开始时记录纪元，登记 pending 或 complete 提交前发现纪元变化一律 fail-closed（STATE_CHANGED），
 * 确保锁定事件后不会登记新 pending 或复活会话（包括 saveWrappedDek 已落库、UNWRAP 解包中）。
 *
 * 锁定/超时清理契约：manager 本身不保存明文；`lock`/`lockAll` 清空 pending 与 DEK 引用，`sweepExpired`
 * 清理过期 pending/DEK，`remainingTtlMs(groupId)` 返回剩余 TTL（0=未解锁/已过期）。Task 3/5 必须在
 * 面板关闭/IME 隐藏/锁屏/屏幕关闭时调用 `lockAll()`，在用 `remainingTtlMs`/`sweepExpired` 发现超时或
 * `isUnlocked` 为 false 时清空 adapter、输入框等界面明文（`entries` 在锁定/过期时只发空列表）。
 * `isKeyHardwareBacked()` 转发 provider 查询，供 Task 4 在软件 Keystore 设备上展示警告。
 *
 * 加密组搜索必须由调用方在解锁后使用 `entries` 的内存结果过滤，禁止对密文做 LIKE。
 *
 * @param repository 常用语存储与策略入口。
 * @param keyProvider KEK/DEK 包装提供者。
 * @param crypto 条目加解密实现。
 * @param vault 进程内会话表。
 * @param clock 单调毫秒时钟（同时用于 pending 过期判断）；生产传 `SystemClock::elapsedRealtime`。
 * @param secureRandom 生成 DEK、密码盐与 pending handle 的随机源；生产默认系统安全随机源。
 * @param passwordIterations 新建/修改密码包装时写入的 PBKDF2-HMAC-SHA256 迭代次数；必须在
 * `PhraseLimits.MIN_PASSWORD_ITERATIONS..PhraseLimits.MAX_PASSWORD_ITERATIONS` 内，生产默认
 * `PhraseLimits.DEFAULT_PASSWORD_ITERATIONS`（210000）。解锁时始终使用数据库中已存的迭代次数。
 */
class PhraseVaultManager(
    private val repository: PhraseRepository,
    private val keyProvider: PhraseKeyProvider,
    private val crypto: PhraseCrypto,
    private val vault: PhraseVault,
    private val clock: () -> Long,
    private val secureRandom: SecureRandom = SecureRandom(),
    private val passwordIterations: Int = PhraseLimits.DEFAULT_PASSWORD_ITERATIONS,
    private val passwordLengthStore: PhrasePasswordLengthStore = PhrasePasswordLengthStore.None,
) {
    init {
        require(passwordIterations in PhraseLimits.MIN_PASSWORD_ITERATIONS..PhraseLimits.MAX_PASSWORD_ITERATIONS) {
            "passwordIterations out of range"
        }
    }

    /** 串行化 prepare/complete 的互斥锁；不用于非 suspend 的 lock/lockAll。 */
    private val operationMutex = Mutex()

    /**
     * 备用密码失败次数与冷却（仅内存）。
     *
     * 仅成功的密码解锁/纯密码初始化清零（[PhrasePasswordThrottle.recordSuccess]）；指纹/设备凭据
     * 解锁成功、设置/修改/移除备用密码、锁定与进程重启均不清零（避免用其他路径绕过密码节流）。
     */
    private val passwordThrottle = PhrasePasswordThrottle(clock)

    /** 保护 [pendingUnlocks]、[lockEpoch] 与“提交会话”临界区的短锁；不跨 suspend 持有。 */
    private val stateLock = Any()

    /** handle -> 未完成的解锁上下文；一次性使用，认证失败/取消/锁定/过期即移除。 */
    private val pendingUnlocks = mutableMapOf<String, PendingUnlock>()

    /**
     * 锁定纪元：每次 `lock`/`lockAll`（以及全局 `cancelUnlock(null)`）在 [stateLock] 内递增。
     *
     * `prepareUnlock` 开始时记录纪元；`registerPending` 与 complete 的 pending 校验/提交都要求纪元
     * 未变化，否则说明期间发生过锁定/全局取消，必须 fail-closed（STATE_CHANGED），不得在锁定后
     * 登记 pending 或建立会话。`lock(groupId)` 也递增全局纪元：锁定任一加密组会保守地使全部在途
     * pending 失效（最多让用户重新认证一次，换取锁定语义简单可靠）。
     */
    private var lockEpoch: Long = 0L

    /**
     * 当前 pending 解锁的用途。
     */
    private enum class UnlockMode {
        /** 首次初始化：认证成功后生成并包装 DEK。 */
        INITIALIZE,

        /** 已有 wrappedDek：认证成功后解包 DEK。 */
        UNWRAP,
    }

    /**
     * 一次性 pending 解锁上下文。
     *
     * @property handle 随机 handle。
     * @property groupId 目标加密分组。
     * @property mode 首次包装或解包。
     * @property keyVersion 本次包装目标版本（首次为 1）或当前解包版本。
     * @property cipher 与 handle 绑定的 Cipher；complete 必须传入同一实例。
     * @property wrappedDek 解包模式下 prepare 时读取的 wrapped 数据副本，用于检测状态变化。
     * @property createdAtMs pending 创建时间（单调毫秒）。
     * @property lockEpoch 创建该 pending 时的 [PhraseVaultManager.lockEpoch]；complete 校验/提交前
     * 必须与当前纪元一致，否则说明发生锁定/全局取消，必须 fail-closed（STATE_CHANGED）。
     */
    private class PendingUnlock(
        val handle: String,
        val groupId: Long,
        val mode: UnlockMode,
        val keyVersion: Int,
        val cipher: Cipher,
        val wrappedDek: WrappedDek?,
        val createdAtMs: Long,
        val lockEpoch: Long,
    ) {
        /**
         * 返回不包含 handle/Cipher/wrappedDek 细节的调试字符串，避免敏感值进入日志。
         *
         * @return 已脱敏描述。
         */
        override fun toString(): String =
            "PendingUnlock(handle=<redacted>, groupId=$groupId, mode=$mode, keyVersion=$keyVersion, " +
                "wrappedDek=<redacted>, createdAtMs=$createdAtMs, lockEpoch=$lockEpoch)"
    }

    /**
     * 判断指定加密分组当前是否处于未过期解锁会话。
     *
     * 只读检查，不续期、不触发认证。
     *
     * @param groupId 加密分组 id。
     * @return 已解锁且未过期返回 true。
     */
    fun isUnlocked(groupId: Long): Boolean = vault.isUnlocked(groupId)

    /**
     * 刷新指定加密分组的会话活动时间（用户交互续期）。
     *
     * @param groupId 加密分组 id。
     */
    fun touch(groupId: Long) {
        vault.touch(groupId)
    }

    /**
     * 查询备用密码包装状态（只读元数据，不触发认证/KDF）。
     *
     * 使用 [operationMutex] 与正在进行的解锁/写入串行，确保读取到一致状态；只校验元数据，
     * 不读取密码、不生成 DEK。无包装但已有条目或字段不完整时 fail-closed。
     *
     * @param groupId 加密分组 id。
     * @return [PhrasePasswordFallbackState]。
     * @throws PhraseException 分组不存在/非加密组/元数据不一致时抛出。
     * @throws PhraseVaultException 元数据状态不一致时抛出 [PhraseVaultError.KEY_STATE_MISMATCH]。
     */
    suspend fun passwordFallbackState(groupId: Long): PhrasePasswordFallbackState = operationMutex.withLock {
        val secret = repository.getGroupSecret(groupId)
        val passwordWrap = secret.passwordWrap
        if (passwordWrap != null) {
            return@withLock if (secret.wrappedDek != null) {
                PhrasePasswordFallbackState.CONFIGURED_FINGERPRINT
            } else {
                PhrasePasswordFallbackState.CONFIGURED_PASSWORD_ONLY
            }
        }
        if (secret.wrappedDek != null) {
            return@withLock PhrasePasswordFallbackState.NOT_CONFIGURED_FINGERPRINT
        }
        if (secret.keyVersion != PhraseLimits.INITIAL_KEY_VERSION) {
            throw PhraseException(PhraseError.KeyStateMismatch)
        }
        if (repository.entriesRaw(groupId).first().isNotEmpty()) {
            throw PhraseException(PhraseError.KeyStateMismatch)
        }
        PhrasePasswordFallbackState.NOT_CONFIGURED_EMPTY
    }

    /**
     * 读取指定分组的密码失败节流状态（同步、仅内存；供 UI 展示剩余次数/冷却）。
     *
     * @param groupId 加密分组 id。
     * @return 失败次数与剩余冷却毫秒的快照。
     */
    fun passwordThrottleState(groupId: Long): PhrasePasswordThrottleState =
        passwordThrottle.state(groupId)

    /**
     * 读取分组的备用密码长度 UX 元数据（仅用于面板内“输入完整长度自动提交”，不参与认证）。
     *
     * 读取失败/元数据缺失/类型或范围异常统一降级为 null（不自动提交且不阻塞解锁页）；本方法
     * 绝不访问密码、KDF、密钥或密文。
     *
     * @param groupId 加密分组 id。
     * @return 已知的 4–64 密码长度；未知或读取异常返回 null。
     */
    fun passwordLengthHint(groupId: Long): Int? = try {
        passwordLengthStore.lengthOf(groupId)
    } catch (_: RuntimeException) {
        null
    }

    /**
     * 使用备用密码解锁加密分组。
     *
     * 流程（[operationMutex] 内串行）：记录锁定纪元 → 校验密码格式 → 读取并校验密码包装元数据
     * → 检查冷却 → 在后台线程执行 PBKDF2-HMAC-SHA256 并用派生 KEK 解包 DEK（AAD 绑定
     * groupId+keyVersion）→ 重新读取元数据校验未变化 → 在 [stateLock] 内确认纪元未变化后写入
     * 会话并 touch。错误密码不泄露具体原因，只返回 [PhraseVaultError.WRONG_PASSWORD] 并累计失败
     * 次数/冷却；冷却期间直接返回 [PhraseVaultError.PASSWORD_COOLDOWN]，不执行 KDF。
     *
     * 密码字符数组在返回前（成功、错误、取消）一律清零；派生 KEK 只保留局部引用，不写入数据库、
     * 日志、Intent 或 SharedPreferences。KDF/解密期间发生 `lock`/`lockAll` 时返回
     * [PhraseVaultError.STATE_CHANGED]，不建立会话且不计为错误密码。
     *
     * @param groupId 加密分组 id。
     * @param password 用户输入的密码字符数组；本方法消费并清零该数组，调用方不得复用。
     * @throws PhraseVaultException 密码格式非法、未设置密码、错误密码、冷却中、锁定竞态或状态不一致。
     * @throws PhraseException 分组不存在/非加密组/存储元数据不一致。
     */
    suspend fun unlockWithPassword(groupId: Long, password: CharArray) {
        try {
            validatePasswordOrThrow(password)
            operationMutex.withLock {
                val epochAtStart = synchronized(stateLock) { lockEpoch }
                val secret = repository.getGroupSecret(groupId)
                val wrap = secret.passwordWrap
                    ?: throw PhraseVaultException(PhraseVaultError.PASSWORD_NOT_CONFIGURED)
                if (secret.keyVersion < PhraseLimits.MIN_KEY_VERSION) {
                    throw PhraseVaultException(PhraseVaultError.KEY_STATE_MISMATCH)
                }
                if (passwordThrottle.state(groupId).isCoolingDown) {
                    throw PhraseVaultException(PhraseVaultError.PASSWORD_COOLDOWN)
                }
                ensureEpochCurrent(epochAtStart)
                currentCoroutineContext().ensureActive()
                val dek = withContext(Dispatchers.Default) {
                    unwrapDekWithPassword(groupId, wrap, secret.keyVersion, password)
                }
                // withContext 返回后可能已被取消（尤其 KDF 在 Default 线程完成而 UI 已离开）：
                // 在计数/比较/提交会话前必须重新检查协程活性。
                currentCoroutineContext().ensureActive()
                if (dek == null) {
                    ensureEpochCurrent(epochAtStart)
                    passwordThrottle.recordFailure(groupId)
                    throw PhraseVaultException(PhraseVaultError.WRONG_PASSWORD)
                }
                ensureEpochCurrent(epochAtStart)
                val latest = repository.getGroupSecret(groupId)
                // 重读元数据期间也可能被取消；提交会话前再次检查，避免 KDF 后取消仍提交会话。
                currentCoroutineContext().ensureActive()
                if (latest.keyVersion != secret.keyVersion || latest.passwordWrap != wrap) {
                    throw PhraseVaultException(PhraseVaultError.STATE_CHANGED)
                }
                synchronized(stateLock) {
                    if (lockEpoch != epochAtStart) {
                        throw PhraseVaultException(PhraseVaultError.STATE_CHANGED)
                    }
                    vault.put(groupId, dek)
                    vault.touch(groupId)
                }
                passwordThrottle.recordSuccess(groupId)
                recordPasswordLengthBestEffort(groupId, passwordCodePointLength(password))
            }
        } finally {
            password.fill('\u0000')
        }
    }

    /**
     * 为新空加密分组设置备用密码并建立纯密码解锁会话。
     *
     * 仅允许无任何包装、`keyVersion == 0` 且组内没有条目的加密组；生成随机 AES-256 DEK 与
     * 16 字节随机盐，派生密码 KEK 包装 DEK（AAD 绑定 groupId+keyVersion=1），原子写入密码包装
     * 字段（`keyVersion` 升至 1），成功后将同一 DEK 写入会话。不创建/依赖 Android Keystore KEK，
     * 因此纯密码组没有指纹包装；`prepareUnlock` 对该组会 fail-closed，不会生成第二个 DEK。
     *
     * @param groupId 目标加密分组 id。
     * @param password 备用密码字符数组；本方法消费并清零该数组。
     * @throws PhraseVaultException 密码格式非法、已有包装/条目、锁定竞态或存储失败。
     * @throws PhraseException 分组不存在/非加密组/存储状态不一致。
     */
    suspend fun initializeWithPassword(groupId: Long, password: CharArray) {
        try {
            validatePasswordOrThrow(password)
            operationMutex.withLock {
                val epochAtStart = synchronized(stateLock) { lockEpoch }
                val secret = repository.getGroupSecret(groupId)
                if (secret.wrappedDek != null ||
                    secret.wrapNonce != null ||
                    secret.passwordWrap != null ||
                    secret.keyVersion != PhraseLimits.INITIAL_KEY_VERSION
                ) {
                    throw PhraseVaultException(PhraseVaultError.KEY_STATE_MISMATCH)
                }
                if (repository.entriesRaw(groupId).first().isNotEmpty()) {
                    throw PhraseVaultException(PhraseVaultError.KEY_STATE_MISMATCH)
                }
                ensureEpochCurrent(epochAtStart)
                currentCoroutineContext().ensureActive()
                val dek = generateDek()
                val salt = generatePasswordSalt()
                val keyVersion = PhraseLimits.MIN_KEY_VERSION
                val ciphertext = withContext(Dispatchers.Default) {
                    wrapDekWithPassword(groupId, dek, password, salt, passwordIterations, keyVersion)
                }
                currentCoroutineContext().ensureActive()
                ensureEpochCurrent(epochAtStart)
                repository.initializePasswordWrap(
                    groupId = groupId,
                    wrappedDek = ciphertext.payload,
                    wrapNonce = ciphertext.nonce,
                    salt = salt,
                    iterations = passwordIterations,
                    keyVersion = keyVersion,
                )
                // 密码包装已落库即同步长度元数据（在取消/锁定检查之前）：后续即使取消，包装与长度
                // 也保持一致；记录失败会尽力清理旧值，不残留过期长度。
                recordPasswordLengthBestEffort(groupId, passwordCodePointLength(password))
                // 写库后、提交会话前再次检查取消/锁定；取消时密码包装可留待下次解锁，但不得建立会话。
                currentCoroutineContext().ensureActive()
                ensureEpochCurrent(epochAtStart)
                synchronized(stateLock) {
                    if (lockEpoch != epochAtStart) {
                        throw PhraseVaultException(PhraseVaultError.STATE_CHANGED)
                    }
                    vault.put(groupId, dek)
                    vault.touch(groupId)
                }
                passwordThrottle.recordSuccess(groupId)
            }
        } finally {
            password.fill('\u0000')
        }
    }

    /**
     * 为当前已解锁的加密分组设置或修改备用密码。
     *
     * 必须当前会话有效（通过指纹/系统认证或密码解锁）；使用会话中的同一 DEK 与新的随机盐重新
     * 派生密码 KEK 包装，写入密码包装字段，**不改变**共享 `keyVersion` 与指纹包装（避免破坏
     * 既有指纹包装 AAD）。已有密码包装时覆盖（修改）；纯密码组也可修改密码。锁定/过期时拒绝。
     * 写入后不改变会话，只 touch 续期。
     *
     * @param groupId 目标加密分组 id。
     * @param password 新备用密码字符数组；本方法消费并清零该数组。
     * @throws PhraseVaultException 会话未解锁/已过期、密码格式非法、状态不一致或锁定竞态。
     * @throws PhraseException 分组不存在/非加密组/存储状态不一致。
     */
    suspend fun setPasswordFallback(groupId: Long, password: CharArray) {
        try {
            validatePasswordOrThrow(password)
            operationMutex.withLock {
                val epochAtStart = synchronized(stateLock) { lockEpoch }
                val dek = vault.get(groupId)
                    ?: throw PhraseVaultException(PhraseVaultError.NOT_UNLOCKED)
                val secret = repository.getGroupSecret(groupId)
                if (secret.keyVersion < PhraseLimits.MIN_KEY_VERSION) {
                    throw PhraseVaultException(PhraseVaultError.KEY_STATE_MISMATCH)
                }
                val hasFingerprint = secret.wrappedDek != null && secret.wrapNonce != null
                val hasPassword = secret.passwordWrap != null
                if (!hasFingerprint && !hasPassword) {
                    throw PhraseVaultException(PhraseVaultError.KEY_STATE_MISMATCH)
                }
                if (!PhraseCryptoConstants.isAes256Key(dek)) {
                    throw PhraseVaultException(PhraseVaultError.KEY_STATE_MISMATCH)
                }
                ensureEpochCurrent(epochAtStart)
                currentCoroutineContext().ensureActive()
                val salt = generatePasswordSalt()
                val ciphertext = withContext(Dispatchers.Default) {
                    wrapDekWithPassword(groupId, dek, password, salt, passwordIterations, secret.keyVersion)
                }
                currentCoroutineContext().ensureActive()
                ensureEpochCurrent(epochAtStart)
                if (!vault.isUnlocked(groupId)) {
                    throw PhraseVaultException(PhraseVaultError.NOT_UNLOCKED)
                }
                repository.savePasswordWrap(
                    groupId = groupId,
                    wrappedDek = ciphertext.payload,
                    wrapNonce = ciphertext.nonce,
                    salt = salt,
                    iterations = passwordIterations,
                    expectedKeyVersion = secret.keyVersion,
                )
                // 新密码包装已落库即同步长度元数据（在取消/锁定检查之前）：即使随后取消，旧长度也
                // 不会残留；记录失败会尽力清理旧值，避免自动提交按错误长度触发。
                recordPasswordLengthBestEffort(groupId, passwordCodePointLength(password))
                currentCoroutineContext().ensureActive()
                ensureEpochCurrent(epochAtStart)
                if (vault.isUnlocked(groupId)) {
                    vault.touch(groupId)
                }
            }
        } finally {
            password.fill('\u0000')
        }
    }

    /**
     * 清除当前已解锁加密分组的备用密码包装（仅当指纹包装仍在时允许）。
     *
     * 纯密码组（无指纹包装）清除后会丢失 DEK 访问路径，因此 Repository/Manager 一律拒绝；需要
     * 当前会话有效。清除不改变共享 `keyVersion`、指纹包装与会话 DEK，指纹解锁路径保持可用。
     *
     * @param groupId 目标加密分组 id。
     * @throws PhraseVaultException 未解锁/已过期、纯密码组、未设置密码包装、状态不一致或锁定竞态。
     * @throws PhraseException 分组不存在/非加密组/存储状态不一致。
     */
    suspend fun clearPasswordFallback(groupId: Long) {
        operationMutex.withLock {
            val epochAtStart = synchronized(stateLock) { lockEpoch }
            if (vault.get(groupId) == null) {
                throw PhraseVaultException(PhraseVaultError.NOT_UNLOCKED)
            }
            val secret = repository.getGroupSecret(groupId)
            if (secret.wrappedDek == null || secret.wrapNonce == null || secret.passwordWrap == null) {
                throw PhraseVaultException(PhraseVaultError.KEY_STATE_MISMATCH)
            }
            currentCoroutineContext().ensureActive()
            ensureEpochCurrent(epochAtStart)
            repository.clearPasswordWrap(groupId)
            clearPasswordLengthBestEffort(groupId)
            currentCoroutineContext().ensureActive()
            ensureEpochCurrent(epochAtStart)
            if (vault.isUnlocked(groupId)) {
                vault.touch(groupId)
            }
        }
    }

    /**
     * 计算与 [PhrasePasswordPolicy] 一致的密码长度（Unicode 码点数，而非 UTF-16 Char 数）。
     *
     * 面板安全键盘仅产生 ASCII（Char 数与码点数相同），但完整解锁页/管理页允许补充平面字符；
     * 统一按码点计数可避免含 emoji 的密码在面板自动提交时使用错误长度。
     *
     * @param password 密码字符数组（不修改内容）。
     * @return Unicode 码点数。
     */
    private fun passwordCodePointLength(password: CharArray): Int =
        Character.codePointCount(password, 0, password.size)

    /**
     * 尽力记录密码长度 UX 元数据；元数据仅影响自动提交时机，写入失败不得改变解锁/设置密码结果。
     *
     * 写入失败时尽力清理该分组的旧长度：旧值可能来自上一版密码，保留会让自动提交在错误长度
     * 触发；清理后至多退化为手动提交，直到下次成功解锁/设置密码重新记录。
     *
     * @param groupId 加密分组 id。
     * @param length 已通过策略校验的密码长度（Unicode 码点数）。
     */
    private fun recordPasswordLengthBestEffort(groupId: Long, length: Int) {
        try {
            passwordLengthStore.record(groupId, length)
        } catch (_: RuntimeException) {
            try {
                passwordLengthStore.clear(groupId)
            } catch (_: RuntimeException) {
                // 元数据清理也失败时无法进一步处理；残留长度仅影响自动提交时机，无法绕过密码验证。
            }
        }
    }

    /**
     * 尽力清理密码长度 UX 元数据；清理失败不得改变清除密码包装的结果。
     *
     * @param groupId 加密分组 id。
     */
    private fun clearPasswordLengthBestEffort(groupId: Long) {
        try {
            passwordLengthStore.clear(groupId)
        } catch (_: RuntimeException) {
            // 残留元数据只影响自动提交时机，无法绕过密码验证。
        }
    }

    /**
     * 校验密码格式并映射为稳定的解锁错误码。
     *
     * @param password 待校验密码字符数组。
     * @throws PhraseVaultException 长度/空白不符合策略时抛出。
     */
    private fun validatePasswordOrThrow(password: CharArray) {
        when (val result = PhrasePasswordPolicy.validate(password)) {
            PhrasePasswordValidation.Valid -> Unit
            is PhrasePasswordValidation.Invalid -> throw PhraseVaultException(
                when (result.error) {
                    PhrasePasswordError.TOO_SHORT -> PhraseVaultError.PASSWORD_TOO_SHORT
                    PhrasePasswordError.TOO_LONG -> PhraseVaultError.PASSWORD_TOO_LONG
                    PhrasePasswordError.CONTAINS_WHITESPACE -> PhraseVaultError.PASSWORD_CONTAINS_WHITESPACE
                    PhrasePasswordError.INVALID_CHARACTER -> PhraseVaultError.PASSWORD_INVALID_CHARACTER
                }
            )
        }
    }

    /**
     * 用密码派生 KEK 包装 DEK（同步、CPU 密集；调用方在后台调度器执行）。
     *
     * @param groupId 加密分组 id（AAD 绑定）。
     * @param dek 会话 DEK。
     * @param password 密码字符数组（不修改；由外层清理）。
     * @param salt 16 字节随机盐。
     * @param iterations PBKDF2 迭代次数。
     * @param keyVersion 共享包装密钥版本。
     * @return 密码包装密文（nonce 12 字节、payload 非空、版本为当前条目密文版本）。
     * @throws PhraseVaultException 密钥非法或加密失败时抛出；异常不含密码/密钥。
     */
    private fun wrapDekWithPassword(
        groupId: Long,
        dek: SecretKey,
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
        keyVersion: Int,
    ): PhraseCiphertext {
        if (!PhraseCryptoConstants.isAes256Key(dek)) {
            throw PhraseVaultException(PhraseVaultError.KEY_STATE_MISMATCH)
        }
        val dekBytes = dek.encoded ?: throw PhraseVaultException(PhraseVaultError.KEY_STATE_MISMATCH)
        if (dekBytes.size != PhraseCryptoConstants.KEY_SIZE_BYTES) {
            dekBytes.fill(0)
            throw PhraseVaultException(PhraseVaultError.KEY_STATE_MISMATCH)
        }
        try {
            val kek = PhrasePasswordKdf.deriveKek(password, salt, iterations)
            val ciphertext = try {
                crypto.encrypt(kek, dekBytes, PhraseAad.passwordWrap(groupId, keyVersion))
            } catch (e: PhraseCryptoException) {
                throw PhraseVaultException(PhraseVaultError.INTERNAL_ERROR, e)
            }
            if (ciphertext.version != PhraseCryptoConstants.CURRENT_VERSION ||
                ciphertext.nonce.size != PhraseCryptoConstants.NONCE_SIZE_BYTES ||
                ciphertext.payload.isEmpty()
            ) {
                throw PhraseVaultException(PhraseVaultError.INTERNAL_ERROR)
            }
            return ciphertext
        } finally {
            dekBytes.fill(0)
        }
    }

    /**
     * 用密码派生 KEK 解包 DEK（同步、CPU 密集；调用方在后台调度器执行）。
     *
     * @param groupId 加密分组 id（AAD 绑定）。
     * @param wrap 密码包装元数据。
     * @param keyVersion 共享包装密钥版本。
     * @param password 密码字符数组（不修改）。
     * @return 解包得到的 AES-256 DEK；密码错误/认证标签失败返回 null。
     * @throws PhraseVaultException 包装密文格式非法、明文长度非法或元数据状态不一致时抛出。
     */
    private fun unwrapDekWithPassword(
        groupId: Long,
        wrap: PhrasePasswordWrap?,
        keyVersion: Int,
        password: CharArray,
    ): SecretKey? {
        val passwordWrap = wrap ?: throw PhraseVaultException(PhraseVaultError.PASSWORD_NOT_CONFIGURED)
        val ciphertext = PhraseCiphertext(
            nonce = passwordWrap.wrapNonce,
            payload = passwordWrap.wrappedDek,
            version = PhraseCryptoConstants.CURRENT_VERSION,
        )
        val kek = PhrasePasswordKdf.deriveKek(password, passwordWrap.salt, passwordWrap.iterations)
        val plaintext = try {
            crypto.decrypt(kek, ciphertext, PhraseAad.passwordWrap(groupId, keyVersion))
        } catch (e: PhraseCryptoException) {
            if (e.error == PhraseCryptoError.AUTHENTICATION_FAILED) {
                return null
            }
            throw PhraseVaultException(PhraseVaultError.KEY_STATE_MISMATCH, e)
        }
        try {
            if (plaintext.size != PhraseCryptoConstants.KEY_SIZE_BYTES) {
                throw PhraseVaultException(PhraseVaultError.KEY_STATE_MISMATCH)
            }
            val dek = SecretKeySpec(plaintext, PhraseCryptoConstants.KEY_ALGORITHM)
            if (!PhraseCryptoConstants.isAes256Key(dek)) {
                throw PhraseVaultException(PhraseVaultError.KEY_STATE_MISMATCH)
            }
            return dek
        } finally {
            plaintext.fill(0)
        }
    }

    /**
     * 生成 16 字节随机密码盐。
     *
     * @return 新的随机盐字节数组。
     */
    private fun generatePasswordSalt(): ByteArray =
        ByteArray(PhraseLimits.PASSWORD_SALT_SIZE_BYTES).also { secureRandom.nextBytes(it) }

    /**
     * 查询指定加密分组剩余会话 TTL（统一超时感知入口，TTL 跟随设置动态变化）。
     *
     * 只读、不续期；0 表示未解锁或已过期。Task 3/5 控制器可据此在每次渲染/定时检查时判断是否
     * 需要清空 adapter、输入框等界面明文并调用 [lock]/[lockAll]；manager 本身不保存明文，DEK 在
     * 查询到 0 时由 [PhraseVault] 移除。会话活动时间只在解锁成功或调用 [touch] 时更新。
     *
     * @param groupId 加密分组 id。
     * @return 剩余毫秒，范围 `[0, 当前生效 TTL]`（由设置动态决定，默认“直到熄屏”即无限 TTL）；0 表示锁定/过期。
     */
    fun remainingTtlMs(groupId: Long): Long = vault.remainingTtlMs(groupId)

    /**
     * 清理已过期的解锁会话与 pending 解锁上下文。
     *
     * 可在任意线程调用；幂等、不影响未过期会话。用于 Task 3/5 在面板恢复/定时检查时统一清理
     * 超时状态（TTL 来自设置，默认“直到熄屏”即无限 TTL，未注入设置时兜底 60 秒）：过期 DEK 与 pending handle 会被移除，之后
     * `isUnlocked`/`remainingTtlMs` 返回
     * 锁定态。调用方观察到超时后仍必须清空界面明文（manager 不持有明文，`entries` 只在下次发射时
     * 检查会话；不会主动重发）。
     */
    fun sweepExpired() {
        sweepExpiredPending()
        vault.sweepExpired()
    }

    /**
     * 查询当前 KEK 是否由安全硬件（TEE/StrongBox）保护（转发 provider）。
     *
     * 用于 Task 4 在软件 Keystore/无 TEE 设备上展示明确警告；KEK 尚未创建、读取失败或仅软件保护
     * 时返回 false。只查询元数据，不返回/记录密钥内容，不触发认证。
     *
     * @return 当前 KEK 位于安全硬件时返回 true；否则 false。
     */
    fun isKeyHardwareBacked(): Boolean = keyProvider.isKeyHardwareBacked()

    /**
     * 准备解锁加密分组。
     *
     * 流程（在 [operationMutex] 内串行执行）：
     * 0. 在 `stateLock` 内记录当前 [lockEpoch]；
     * 1. 清理过期 pending；若会话仍有效返回 [PhraseUnlockPrepare.AlreadyUnlocked]；
     * 2. 读取 `wrappedDek/wrapNonce/keyVersion`（失败/不一致由仓库 fail-closed）；
     * 3. 无 wrappedDek：若组内已有条目则抛 [PhraseError.KeyStateMismatch]（不生成 KEK/DEK）；
     * 4. 无 wrappedDek：复用/创建 KEK 并 `beginWrap`；登记 pending 并返回一次性 handle + 包装 Cipher；
     * 5. 有 wrappedDek：`beginUnwrap`；登记 pending 并返回一次性 handle + 解包 Cipher。
     *
     * 锁定竞态：若 prepare 期间发生 `lock`/`lockAll`/`cancelUnlock(null)`（[lockEpoch] 递增），
     * 在 `registerPending` 前（以及 KEK/Cipher 准备前后）检测到纪元变化即抛
     * `PhraseVaultException(STATE_CHANGED)`，不会在锁定后登记 pending 或返回可用 Cipher；调用方应
     * 视为锁定/取消，不再拉起认证。失败时不会生成/包装/落库 DEK。
     *
     * 认证成功前不会生成/包装/落库 DEK；pending handle 由 `completeUnlock`、`cancelUnlock`、
     * `lock`/`lockAll` 或超时清理，不写入磁盘。
     *
     * @param groupId 目标加密分组 id。
     * @return [PhraseUnlockPrepare.Authenticate]（需要认证）或 [PhraseUnlockPrepare.AlreadyUnlocked]。
     * @throws PhraseException 分组不存在/非加密组/已有条目但无 wrappedDek/元数据不一致时抛出。
     * @throws PhraseKeyException KEK 失效、缺失或不兼容时抛出；不会自动重建已失效 KEK。
     * @throws PhraseVaultException 状态在内部检查间变化时的 fail-closed 错误。
     */
    suspend fun prepareUnlock(groupId: Long): PhraseUnlockPrepare = operationMutex.withLock {
        val epochAtStart = synchronized(stateLock) { lockEpoch }
        sweepExpiredPending()
        if (vault.isUnlocked(groupId)) {
            return@withLock PhraseUnlockPrepare.AlreadyUnlocked
        }
        val secret = repository.getGroupSecret(groupId)
        val wrappedDek = secret.wrappedDek
        val wrapNonce = secret.wrapNonce
        if (wrappedDek == null) {
            if (wrapNonce != null || secret.keyVersion != PhraseLimits.INITIAL_KEY_VERSION) {
                throw PhraseException(PhraseError.KeyStateMismatch)
            }
            if (repository.entriesRaw(groupId).first().isNotEmpty()) {
                throw PhraseException(PhraseError.KeyStateMismatch)
            }
            ensureEpochCurrent(epochAtStart)
            val keyVersion = PhraseLimits.MIN_KEY_VERSION
            val kek = keyProvider.createKey()
            ensureEpochCurrent(epochAtStart)
            val cipher = keyProvider.beginWrap(kek, PhraseAad.wrap(groupId, keyVersion))
            registerPending(
                groupId = groupId,
                mode = UnlockMode.INITIALIZE,
                keyVersion = keyVersion,
                cipher = cipher,
                wrappedDek = null,
                expectedEpoch = epochAtStart,
            )
        } else {
            if (wrapNonce == null || secret.keyVersion < PhraseLimits.MIN_KEY_VERSION) {
                throw PhraseException(PhraseError.KeyStateMismatch)
            }
            ensureEpochCurrent(epochAtStart)
            val wrapped = WrappedDek(wrappedDek.copyOf(), wrapNonce.copyOf())
            val cipher = keyProvider.beginUnwrap(wrapped, PhraseAad.wrap(groupId, secret.keyVersion))
            registerPending(
                groupId = groupId,
                mode = UnlockMode.UNWRAP,
                keyVersion = secret.keyVersion,
                cipher = cipher,
                wrappedDek = wrapped,
                expectedEpoch = epochAtStart,
            )
        }
    }

    /**
     * 用户认证成功后完成解锁。
     *
     * 只接受 `prepareUnlock` 返回的一次性 [handle] 与同一 [cipher] 实例；不信任任何调用方布尔值。
     * 在 [operationMutex] 内重新读取 `wrappedDek/wrapNonce/keyVersion`，与 prepare 时状态比较：
     * - 首次初始化：必须仍为初始状态；认证成功后生成随机 DEK、`finishWrap`、`saveWrappedDek`
     *   （事务内再次校验无条目/无 wrapped），再在 [stateLock] 内确认 pending 仍有效后入会话；
     * - 解包：wrapped/keyVersion 必须未变化；`finishUnwrap` 成功且 DEK 为 AES-256 后入会话。
     *
     * handle 无论成功失败都会被消费（一次性）；过期、被取消、被锁定清理、锁定纪元变化
     * （`lockEpoch`，见 [lock]/[lockAll]）或 cipher/group 不匹配时返回失败且不建立会话。
     * 若在写库后、提交会话前发生锁定（含 `saveWrappedDek` 已成功返回、UNWRAP 解包过程中），
     * 提交前会检测到纪元/pending 变化而失败，不会加入会话（已持久化的 wrappedDek 可导致下次需
     * 重新解锁，但不会泄露明文/DEK）。
     *
     * @param groupId 目标加密分组 id（必须与 pending 匹配）。
     * @param handle `prepareUnlock` 返回的一次性 handle。
     * @param cipher `prepareUnlock` 返回且已通过 `BiometricPrompt.CryptoObject` 认证的同一 Cipher。
     * @return 成功为 `Result.success(Unit)`；失败为 [PhraseVaultException]（HANDLE_INVALID/
     * HANDLE_EXPIRED/STATE_CHANGED）、[PhraseKeyException]、[PhraseException] 或底层异常。
     * 协程取消会重新抛出 [CancellationException]，不会伪装成普通失败。
     */
    suspend fun completeUnlock(groupId: Long, handle: String, cipher: Cipher): Result<Unit> =
        operationMutex.withLock {
            val pending = synchronized(stateLock) { pendingUnlocks[handle] }
                ?: return@withLock Result.failure(PhraseVaultException(PhraseVaultError.HANDLE_INVALID))
            if (synchronized(stateLock) { pending.lockEpoch != lockEpoch }) {
                removePending(handle, pending)
                return@withLock Result.failure(PhraseVaultException(PhraseVaultError.STATE_CHANGED))
            }
            if (pending.groupId != groupId || pending.cipher !== cipher) {
                removePending(handle, pending)
                return@withLock Result.failure(PhraseVaultException(PhraseVaultError.HANDLE_INVALID))
            }
            if (isPendingExpired(pending, clock())) {
                removePending(handle, pending)
                return@withLock Result.failure(PhraseVaultException(PhraseVaultError.HANDLE_EXPIRED))
            }
            try {
                when (pending.mode) {
                    UnlockMode.INITIALIZE -> completeInitialize(pending, cipher)
                    UnlockMode.UNWRAP -> completeUnwrap(pending, cipher)
                }
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                removePending(handle, pending)
            }
        }

    /**
     * 取消一个或全部未完成的 pending 解锁上下文。
     *
     * 仅清 pending（丢弃 Cipher 引用），不会锁定已解锁会话；锁定请调用 [lock]/[lockAll]。
     * 取消后对应 handle 的 `completeUnlock` 将失败。`handle == null` 表示全局取消：同时递增
     * [lockEpoch]，使进行中的 `prepareUnlock` 在登记 pending 前失败（STATE_CHANGED），避免取消后
     * 又出现新的待认证上下文；定向取消单个 handle 不影响其它 pending 或会话。
     *
     * @param handle 要取消的 handle；null 表示清空全部 pending 并阻止进行中的 prepare 登记。
     */
    fun cancelUnlock(handle: String? = null) {
        synchronized(stateLock) {
            if (handle == null) {
                lockEpoch++
                pendingUnlocks.clear()
            } else {
                pendingUnlocks.remove(handle)
            }
        }
    }

    /**
     * 观察指定分组的条目。
     *
     * - 普通组：直接读取原始实体并校验明文形态后映射为 [PhraseEntry]；
     * - 加密组：会话未解锁/已过期时发射空列表并结束；解锁时在内存中逐条解密（失败 fail-closed
     *   抛 [PhraseCryptoException]）；若收集期间会话过期，则下一次发射为空。
     *
     * 注意：加密组锁定期间本 Flow 不会自行感知后续解锁/锁定/超时事件（不会重新发射），控制器必须
     * 在解锁/锁定后重新收集或清空适配器，并在用户交互时调用 [touch] 续期；用 [remainingTtlMs] 或
     * [sweepExpired] 统一感知 TTL 超时（默认“直到熄屏”即无限 TTL，可随设置变化），超时/锁定时清空 adapter、
     * 输入框等界面明文。绝不返回密文
     * 字段。
     *
     * @param groupId 分组 id。
     * @return [PhraseEntry] Flow；分组不存在抛 [PhraseException]。
     */
    fun entries(groupId: Long): Flow<List<PhraseEntry>> = flow {
        val group = repository.groups().first().firstOrNull { it.id == groupId }
            ?: throw PhraseException(PhraseError.GroupNotFound)
        if (!group.encrypted) {
            emitAll(repository.entriesRaw(groupId).map { entities -> entities.map { it.toPlainEntry() } })
            return@flow
        }
        if (!vault.isUnlocked(groupId)) {
            emit(emptyList())
            return@flow
        }
        emitAll(
            repository.entriesRaw(groupId).map { entities -> decryptEntries(groupId, entities) }
        )
    }

    /**
     * 在加密分组内新增条目。
     *
     * 校验标题/内容（内容不 trim），生成随机 uid，使用当前解锁 DEK 加密（AAD 绑定
     * groupId/uid/cryptoVersion），通过仓库事务写入密文实体；不持久化明文。
     *
     * @param groupId 目标加密分组 id。
     * @param title 原始标题；校验后 trim。
     * @param content 原始内容；保留首尾空白。
     * @return 新条目 id。
     * @throws PhraseVaultException [PhraseVaultError.NOT_UNLOCKED] 会话未解锁/已过期。
     * @throws PhraseException 分组不存在/非加密组或标题/内容校验失败。
     * @throws PhraseCryptoException 加密失败时抛出。
     */
    suspend fun addEncryptedEntry(groupId: Long, title: String, content: String): Long {
        requireEncryptedGroup(groupId)
        val dek = requireUnlockedDek(groupId)
        val (normalizedTitle, normalizedContent) = validateEntryText(title, content)
        val uid = UUID.randomUUID().toString()
        val ciphertext = encryptEntry(groupId, uid, normalizedTitle, normalizedContent, dek)
        val entryId = repository.addEncryptedEntry(
            groupId = groupId,
            uid = uid,
            payload = ciphertext.payload,
            nonce = ciphertext.nonce,
            cryptoVersion = ciphertext.version,
        )
        vault.touch(groupId)
        return entryId
    }

    /**
     * 更新加密条目。
     *
     * 重新读取并校验原条目（uid/分组不可变），保留 uid 重新加密 title/content 并更新密文；
     * 不修改普通条目。
     *
     * @param entryId 条目 id。
     * @param title 新标题（校验后 trim）。
     * @param content 新内容（保留首尾空白）。
     * @throws PhraseVaultException [PhraseVaultError.NOT_UNLOCKED] 目标加密组未解锁。
     * @throws PhraseException 条目/分组不存在、条目不是密文条目或输入非法。
     * @throws PhraseCryptoException 原条目版本不支持或重新加密失败。
     */
    suspend fun updateEncryptedEntry(entryId: Long, title: String, content: String) {
        val (group, entry) = findEntryLocation(entryId)
        if (!group.encrypted) {
            throw PhraseException(PhraseError.EntryNotEncrypted)
        }
        requireEncryptedEntryShape(entry)
        if (entry.cryptoVersion != PhraseCryptoConstants.CURRENT_VERSION) {
            throw PhraseCryptoException(PhraseCryptoError.UNSUPPORTED_VERSION)
        }
        val dek = requireUnlockedDek(group.id)
        val (normalizedTitle, normalizedContent) = validateEntryText(title, content)
        val ciphertext = encryptEntry(group.id, entry.uid, normalizedTitle, normalizedContent, dek)
        repository.updateEncryptedEntry(
            entryId = entryId,
            payload = ciphertext.payload,
            nonce = ciphertext.nonce,
            cryptoVersion = ciphertext.version,
        )
        vault.touch(group.id)
    }

    /**
     * 删除加密条目。
     *
     * 仅允许删除已解锁加密分组内的条目；普通条目请走普通组路径。删除前不要求能解密原条目，
     * 以便清理损坏数据。
     *
     * @param entryId 条目 id。
     * @throws PhraseVaultException [PhraseVaultError.NOT_UNLOCKED] 所属加密组未解锁。
     * @throws PhraseException 条目/分组不存在或条目不属于加密组。
     */
    suspend fun deleteEncryptedEntry(entryId: Long) {
        val (group, _) = findEntryLocation(entryId)
        if (!group.encrypted) {
            throw PhraseException(PhraseError.EntryNotEncrypted)
        }
        requireUnlockedDek(group.id)
        repository.deleteEntry(entryId)
        vault.touch(group.id)
    }

    /**
     * 立即锁定指定加密分组：清空其 pending 解锁上下文与会话 DEK，并递增 [lockEpoch]。
     *
     * `lockEpoch` 递增使所有在途 `prepareUnlock`/`completeUnlock` 在登记/提交前 fail-closed
     * （STATE_CHANGED），避免锁定后重新建立 pending 或会话（含 UNWRAP 解包与 saveWrappedDek 后
     * 的提交窗口）。manager 不持有明文；调用方还须清空 adapter/输入框等界面明文。
     *
     * @param groupId 加密分组 id。
     */
    fun lock(groupId: Long) {
        synchronized(stateLock) {
            lockEpoch++
            val iterator = pendingUnlocks.values.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().groupId == groupId) {
                    iterator.remove()
                }
            }
            vault.lock(groupId)
        }
    }

    /**
     * 立即锁定全部加密分组：清空所有 pending 解锁上下文与会话 DEK，并递增 [lockEpoch]。
     *
     * 用于面板关闭、键盘隐藏、屏幕关闭、设备锁定、用户主动锁定与认证失败；可在任意线程调用。
     * `lockEpoch` 递增使进行中的 `prepareUnlock`（登记前）/`completeUnlock`（提交前）fail-closed
     * （STATE_CHANGED），即使锁定发生在 prepare 的仓库读取、`saveWrappedDek` 已落库之后或 UNWRAP
     * 解包过程中，也不会在锁定后登记 pending 或复活会话。
     *
     * 锁定会丢弃 DEK 引用并清空 pending；manager 不保存明文，调用方必须同时清空 adapter/输入框/
     * 搜索框等界面明文，并停止把旧列表当作已解锁数据展示。
     */
    fun lockAll() {
        synchronized(stateLock) {
            lockEpoch++
            pendingUnlocks.clear()
            vault.lockAll()
        }
    }

    /**
     * 首次初始化完成路径：重读状态、认证成功后生成 DEK、包装并落库，最后提交会话。
     *
     * @param pending 当前 pending 上下文（INITIALIZE）。
     * @param cipher 已认证的包装 Cipher。
     * @throws PhraseVaultException 状态变化/锁定/过期时抛出。
     * @throws PhraseKeyException 包装失败/DEK 非法时抛出。
     * @throws PhraseException 仓库状态不一致时抛出。
     */
    private suspend fun completeInitialize(pending: PendingUnlock, cipher: Cipher) {
        val secret = repository.getGroupSecret(pending.groupId)
        if (secret.wrappedDek != null ||
            secret.wrapNonce != null ||
            secret.keyVersion != PhraseLimits.INITIAL_KEY_VERSION
        ) {
            throw PhraseVaultException(PhraseVaultError.STATE_CHANGED)
        }
        ensurePendingActive(pending)
        val dek = generateDek()
        val wrapped = keyProvider.finishWrap(cipher, dek)
        if (wrapped.wrappedDek.isEmpty() ||
            wrapped.wrapNonce.size != PhraseCryptoConstants.NONCE_SIZE_BYTES
        ) {
            throw PhraseKeyException(PhraseKeyError.INVALID_WRAPPED_DEK)
        }
        ensurePendingActive(pending)
        repository.saveWrappedDek(
            groupId = pending.groupId,
            wrappedDek = wrapped.wrappedDek,
            wrapNonce = wrapped.wrapNonce,
            keyVersion = pending.keyVersion,
        )
        synchronized(stateLock) {
            ensurePendingActiveLocked(pending)
            pendingUnlocks.remove(pending.handle)
            vault.put(pending.groupId, dek)
            vault.touch(pending.groupId)
        }
    }

    /**
     * 解包完成路径：重读 wrapped/keyVersion 并校验未变化，认证成功后解包 DEK 并提交会话。
     *
     * @param pending 当前 pending 上下文（UNWRAP）。
     * @param cipher 已认证的解包 Cipher。
     * @throws PhraseVaultException 元数据/版本变化、锁定或过期时抛出。
     * @throws PhraseKeyException 解包认证失败/DEK 非法时抛出。
     */
    private suspend fun completeUnwrap(pending: PendingUnlock, cipher: Cipher) {
        val secret = repository.getGroupSecret(pending.groupId)
        val wrappedDek = secret.wrappedDek
        val wrapNonce = secret.wrapNonce
        if (wrappedDek == null ||
            wrapNonce == null ||
            secret.keyVersion < PhraseLimits.MIN_KEY_VERSION ||
            secret.keyVersion != pending.keyVersion
        ) {
            throw PhraseVaultException(PhraseVaultError.STATE_CHANGED)
        }
        val expected = pending.wrappedDek ?: throw PhraseVaultException(PhraseVaultError.STATE_CHANGED)
        if (!wrappedDek.contentEquals(expected.wrappedDek) || !wrapNonce.contentEquals(expected.wrapNonce)) {
            throw PhraseVaultException(PhraseVaultError.STATE_CHANGED)
        }
        ensurePendingActive(pending)
        val dek = keyProvider.finishUnwrap(cipher, WrappedDek(wrappedDek, wrapNonce))
        if (!PhraseCryptoConstants.isAes256Key(dek)) {
            throw PhraseKeyException(PhraseKeyError.INVALID_DEK)
        }
        synchronized(stateLock) {
            ensurePendingActiveLocked(pending)
            pendingUnlocks.remove(pending.handle)
            vault.put(pending.groupId, dek)
            vault.touch(pending.groupId)
        }
    }

    /**
     * 清理过期的 pending 解锁上下文。
     *
     * 线程安全（内部短持 [stateLock]），可被 `prepareUnlock` 与公开的 `sweepExpired` 调用；
     * 不递增 [lockEpoch]，不改变有效 pending/会话。
     */
    private fun sweepExpiredPending() {
        val now = clock()
        synchronized(stateLock) {
            val iterator = pendingUnlocks.entries.iterator()
            while (iterator.hasNext()) {
                if (isPendingExpired(iterator.next().value, now)) {
                    iterator.remove()
                }
            }
        }
    }

    /**
     * 创建并登记 pending 解锁上下文，返回一次性 handle 与 Cipher。
     *
     * 在 [stateLock] 内再次校验 [lockEpoch] 未变化：若 prepare 开始后发生过 `lock`/`lockAll`/
     * 全局取消，则 fail-closed 抛 `PhraseVaultException(STATE_CHANGED)`，不登记 pending。
     *
     * @param expectedEpoch prepare 开始时记录的锁定纪元。
     * @return [PhraseUnlockPrepare.Authenticate]。
     * @throws PhraseVaultException 纪元已变化（STATE_CHANGED）时抛出。
     */
    private fun registerPending(
        groupId: Long,
        mode: UnlockMode,
        keyVersion: Int,
        cipher: Cipher,
        wrappedDek: WrappedDek?,
        expectedEpoch: Long,
    ): PhraseUnlockPrepare.Authenticate {
        val handle: String
        synchronized(stateLock) {
            if (lockEpoch != expectedEpoch) {
                throw PhraseVaultException(PhraseVaultError.STATE_CHANGED)
            }
            var candidate = newRandomHandle()
            while (pendingUnlocks.containsKey(candidate)) {
                candidate = newRandomHandle()
            }
            handle = candidate
            pendingUnlocks[handle] = PendingUnlock(
                handle = handle,
                groupId = groupId,
                mode = mode,
                keyVersion = keyVersion,
                cipher = cipher,
                wrappedDek = wrappedDek,
                createdAtMs = clock(),
                lockEpoch = expectedEpoch,
            )
        }
        return PhraseUnlockPrepare.Authenticate(handle, cipher)
    }

    /**
     * 校验当前 [lockEpoch] 仍等于 prepare 开始时记录的纪元。
     *
     * @param expectedEpoch prepare 开始时记录的锁定纪元。
     * @throws PhraseVaultException 纪元已变化（期间发生锁定/全局取消）时抛出 STATE_CHANGED。
     */
    private fun ensureEpochCurrent(expectedEpoch: Long) {
        synchronized(stateLock) {
            if (lockEpoch != expectedEpoch) {
                throw PhraseVaultException(PhraseVaultError.STATE_CHANGED)
            }
        }
    }

    /**
     * 检查 pending 仍存在、纪元未变化且未过期；供非 suspend 提交前使用。
     *
     * @throws PhraseVaultException pending 已被取消/锁定清除、纪元变化（STATE_CHANGED）或
     * 已过期（HANDLE_EXPIRED）时抛出。
     */
    private fun ensurePendingActive(pending: PendingUnlock) {
        synchronized(stateLock) { ensurePendingActiveLocked(pending) }
    }

    /**
     * 在已持 [stateLock] 时检查 pending 仍存在、纪元未变化且未过期。
     *
     * 先检查 [lockEpoch]：锁定时会同时清 pending 并递增纪元，若纪元变化一律返回 STATE_CHANGED
     * （即使 pending 已被移除，与锁定竞态的期望错误码一致）；定向取消不改纪元，走 pending 缺失
     * 分支同样返回 STATE_CHANGED。
     *
     * @throws PhraseVaultException pending 已被取消/锁定清除、纪元变化或已过期时抛出。
     */
    private fun ensurePendingActiveLocked(pending: PendingUnlock) {
        if (lockEpoch != pending.lockEpoch) {
            throw PhraseVaultException(PhraseVaultError.STATE_CHANGED)
        }
        if (pendingUnlocks[pending.handle] !== pending) {
            throw PhraseVaultException(PhraseVaultError.STATE_CHANGED)
        }
        if (isPendingExpired(pending, clock())) {
            throw PhraseVaultException(PhraseVaultError.HANDLE_EXPIRED)
        }
    }

    /**
     * 移除指定 pending（仅当 map 中仍是同一对象时）；可重复调用。
     *
     * @param handle pending handle。
     * @param pending 期望的 pending 对象。
     */
    private fun removePending(handle: String, pending: PendingUnlock) {
        synchronized(stateLock) {
            if (pendingUnlocks[handle] === pending) {
                pendingUnlocks.remove(handle)
            }
        }
    }

    /**
     * 判断 pending 是否已超过解锁认证等待时限。
     *
     * @param pending pending 上下文。
     * @param now 当前单调毫秒。
     * @return 已过期返回 true。
     */
    private fun isPendingExpired(pending: PendingUnlock, now: Long): Boolean =
        PhraseVaultPolicy.remainingTtlMs(
            nowMs = now,
            lastActivityMs = pending.createdAtMs,
            timeoutMs = PhraseVaultPolicy.PENDING_UNLOCK_TIMEOUT_MS,
        ) == 0L

    /**
     * 生成 32 字节随机 handle 的十六进制字符串表示。
     *
     * @return 64 字符小写十六进制 handle；不记录到日志。
     */
    private fun newRandomHandle(): String {
        val bytes = ByteArray(HANDLE_SIZE_BYTES)
        try {
            secureRandom.nextBytes(bytes)
            val builder = StringBuilder(bytes.size * 2)
            for (byte in bytes) {
                val value = byte.toInt() and 0xFF
                builder.append(HEX_DIGITS[value ushr 4])
                builder.append(HEX_DIGITS[value and 0x0F])
            }
            return builder.toString()
        } finally {
            bytes.fill(0)
        }
    }

    /**
     * 生成随机 32 字节 AES-256 DEK。
     *
     * 仅由 `completeInitialize` 在认证成功后调用；临时字节数组在构造 [SecretKeySpec]（内部复制）后清零。
     *
     * @return 新的 AES-256 DEK。
     */
    private fun generateDek(): SecretKey {
        val bytes = ByteArray(PhraseCryptoConstants.KEY_SIZE_BYTES)
        try {
            secureRandom.nextBytes(bytes)
            return SecretKeySpec(bytes, PhraseCryptoConstants.KEY_ALGORITHM)
        } finally {
            bytes.fill(0)
        }
    }

    /**
     * 校验标题/内容并返回规范化结果。
     *
     * @param title 原始标题（trim 后校验）。
     * @param content 原始内容（不 trim）。
     * @return 规范化后的标题与内容。
     * @throws PhraseException 校验失败时抛出对应 [PhraseError]。
     */
    private fun validateEntryText(title: String, content: String): Pair<String, String> {
        val normalizedTitle = when (val result = PhraseValidator.validateTitle(title)) {
            is PhraseValidationResult.Valid -> result.value
            is PhraseValidationResult.Invalid -> throw PhraseException(result.error)
        }
        val normalizedContent = when (val result = PhraseValidator.validateContent(content)) {
            is PhraseValidationResult.Valid -> result.value
            is PhraseValidationResult.Invalid -> throw PhraseException(result.error)
        }
        return normalizedTitle to normalizedContent
    }

    /**
     * 校验目标分组存在且为加密组。
     *
     * @param groupId 分组 id。
     * @return 分组展示模型。
     * @throws PhraseException 分组不存在或不是加密组。
     */
    private suspend fun requireEncryptedGroup(groupId: Long): PhraseGroup {
        val group = repository.groups().first().firstOrNull { it.id == groupId }
            ?: throw PhraseException(PhraseError.GroupNotFound)
        if (!group.encrypted) {
            throw PhraseException(PhraseError.GroupNotEncrypted)
        }
        return group
    }

    /**
     * 查找条目及其所属分组（必要时扫描所有分组；加密组优先）。
     *
     * @param entryId 条目 id。
     * @return 分组展示模型与原始条目实体。
     * @throws PhraseException 条目不存在时抛出 [PhraseError.EntryNotFound]。
     */
    private suspend fun findEntryLocation(entryId: Long): Pair<PhraseGroup, PhraseEntryEntity> {
        val groups = repository.groups().first()
        val ordered = groups.sortedBy { if (it.encrypted) 0 else 1 }
        for (group in ordered) {
            val entry = repository.entriesRaw(group.id).first().firstOrNull { it.id == entryId }
            if (entry != null) {
                return group to entry
            }
        }
        throw PhraseException(PhraseError.EntryNotFound)
    }

    /**
     * 获取加密分组的已解锁 DEK；未解锁/过期时拒绝。
     *
     * @param groupId 加密分组 id。
     * @return 当前会话 DEK。
     * @throws PhraseVaultException [PhraseVaultError.NOT_UNLOCKED]。
     */
    private fun requireUnlockedDek(groupId: Long): SecretKey =
        vault.get(groupId) ?: throw PhraseVaultException(PhraseVaultError.NOT_UNLOCKED)

    /**
     * 将加密条目实体校验为密文形态（普通/加密字段不得混杂）。
     *
     * @param entry 原始实体。
     * @throws PhraseException 形态不符时抛出 [PhraseError.EntryNotEncrypted]。
     */
    private fun requireEncryptedEntryShape(entry: PhraseEntryEntity) {
        val payload = entry.payload
        val nonce = entry.nonce
        val cryptoVersion = entry.cryptoVersion
        if (entry.title != null ||
            entry.content != null ||
            payload == null ||
            nonce == null ||
            cryptoVersion == null ||
            entry.uid.isBlank() ||
            payload.isEmpty() ||
            nonce.isEmpty() ||
            cryptoVersion < PhraseLimits.MIN_CRYPTO_VERSION
        ) {
            throw PhraseException(PhraseError.EntryNotEncrypted)
        }
    }

    /**
     * 校验普通条目实体形态并映射为展示模型。
     *
     * @return [PhraseEntry]。
     * @throws PhraseException 字段混杂或缺少明文时抛出 [PhraseError.EntryNotPlain]。
     */
    private fun PhraseEntryEntity.toPlainEntry(): PhraseEntry {
        if (payload != null || nonce != null || cryptoVersion != null) {
            throw PhraseException(PhraseError.EntryNotPlain)
        }
        val plainTitle = title ?: throw PhraseException(PhraseError.EntryNotPlain)
        val plainContent = content ?: throw PhraseException(PhraseError.EntryNotPlain)
        return PhraseEntry(
            id = id,
            uid = uid,
            groupId = groupId,
            title = plainTitle,
            content = plainContent,
            sortOrder = sortOrder,
        )
    }

    /**
     * 解密一组加密条目实体。
     *
     * 若当前无会话/已过期返回空列表（不泄密）；整组中任一条目形态/解密/载荷异常即抛异常，
     * 不返回部分结果。解密完成后再次检查会话，锁定则丢弃明文列表。
     *
     * @param groupId 加密分组 id。
     * @param entities 原始实体列表。
     * @return 已解密展示模型列表或空列表。
     * @throws PhraseException 条目形态非法。
     * @throws PhraseCryptoException 版本不支持、认证失败或载荷非法。
     */
    private fun decryptEntries(groupId: Long, entities: List<PhraseEntryEntity>): List<PhraseEntry> {
        if (entities.isEmpty()) return emptyList()
        val dek = vault.get(groupId) ?: return emptyList()
        val decrypted = entities.map { entity -> decryptEntry(entity, dek) }
        return if (vault.isUnlocked(groupId)) decrypted else emptyList()
    }

    /**
     * 解密单个加密条目实体并解析 payload。
     *
     * @param entry 原始实体；必须为密文形态且版本为当前版本。
     * @param dek 会话 DEK。
     * @return 解密后的 [PhraseEntry]。
     * @throws PhraseException 形态非法。
     * @throws PhraseCryptoException 版本不支持、认证失败或载荷非法。
     */
    private fun decryptEntry(entry: PhraseEntryEntity, dek: SecretKey): PhraseEntry {
        requireEncryptedEntryShape(entry)
        val cryptoVersion = entry.cryptoVersion ?: throw PhraseException(PhraseError.EntryNotEncrypted)
        if (cryptoVersion != PhraseCryptoConstants.CURRENT_VERSION) {
            throw PhraseCryptoException(PhraseCryptoError.UNSUPPORTED_VERSION)
        }
        val nonce = entry.nonce ?: throw PhraseException(PhraseError.EntryNotEncrypted)
        val payload = entry.payload ?: throw PhraseException(PhraseError.EntryNotEncrypted)
        val ciphertext = PhraseCiphertext(nonce = nonce, payload = payload, version = cryptoVersion)
        val aad = PhraseAad.entry(entry.groupId, entry.uid, cryptoVersion)
        val plaintext = crypto.decrypt(dek, ciphertext, aad)
        try {
            val content = PhraseEntryPayload.decode(plaintext)
            return PhraseEntry(
                id = entry.id,
                uid = entry.uid,
                groupId = entry.groupId,
                title = content.title,
                content = content.content,
                sortOrder = entry.sortOrder,
            )
        } finally {
            plaintext.fill(0)
        }
    }

    /**
     * 加密已校验的标题/内容为条目密文。
     *
     * @param groupId 所属加密分组 id（AAD 绑定）。
     * @param uid 条目 uid（AAD 绑定）。
     * @param title 已规范化标题。
     * @param content 已规范化内容。
     * @param dek 会话 DEK。
     * @return 当前版本的密文对象。
     * @throws PhraseCryptoException 加密失败或实现返回非法版本/nonce/payload。
     */
    private fun encryptEntry(
        groupId: Long,
        uid: String,
        title: String,
        content: String,
        dek: SecretKey,
    ): PhraseCiphertext {
        val plaintext = PhraseEntryPayload.encode(title, content)
        try {
            val aad = PhraseAad.entry(groupId, uid, PhraseCryptoConstants.CURRENT_VERSION)
            val ciphertext = crypto.encrypt(dek, plaintext, aad)
            if (ciphertext.version != PhraseCryptoConstants.CURRENT_VERSION) {
                throw PhraseCryptoException(PhraseCryptoError.UNSUPPORTED_VERSION)
            }
            if (ciphertext.nonce.size != PhraseCryptoConstants.NONCE_SIZE_BYTES ||
                ciphertext.payload.isEmpty()
            ) {
                throw PhraseCryptoException(PhraseCryptoError.INVALID_CIPHERTEXT)
            }
            return ciphertext
        } finally {
            plaintext.fill(0)
        }
    }

    /** 进程级单例与随机 handle 常量。 */
    companion object {
        /** pending handle 随机字节数（256-bit）。 */
        private const val HANDLE_SIZE_BYTES: Int = 32

        /** 十六进制字符表。 */
        private const val HEX_DIGITS: String = "0123456789abcdef"

        /** 进程级 manager 持有器；不依赖 Application.onCreate 初始化。 */
        private val holder = PhraseVaultManagerHolder()

        /**
         * 获取进程级唯一 [PhraseVaultManager]。
         *
         * 首次调用时惰性创建：仓库通过 `PhraseRepositories.getInstance` 打开 `phrasedb`，密钥提供者
         * 使用 [AndroidPhraseKeyProvider]，加解密使用 [AesGcmPhraseCrypto]，会话使用
         * [PhraseVault]（TTL 动态读取设置中的“解锁后自动锁定”，默认“直到熄屏”即无限 TTL）。不得在
         * `Application.onCreate`/direct-boot 中提前调用；Activity、IME、
         * 面板共用该实例。
         *
         * @param context 任意 Context；内部使用 applicationContext。
         * @return 进程内唯一 manager。
         */
        fun getInstance(context: Context): PhraseVaultManager = holder.getOrCreate {
            val appContext = context.applicationContext ?: context
            PhraseVaultManager(
                repository = PhraseRepositories.getInstance(appContext),
                keyProvider = AndroidPhraseKeyProvider(appContext),
                crypto = AesGcmPhraseCrypto(),
                vault = PhraseVault(
                    clock = SystemClock::elapsedRealtime,
                    // 动态读取设置页“解锁后自动锁定”：设置在 IME 同进程内即时生效，
                    // 当前会话按 lastActivity 重新计算，新会话直接采用新 TTL。
                    // 默认“直到熄屏”返回 NO_TIMEOUT_MS（无限），不按时间过期。
                    timeoutMsProvider = {
                        AppPrefs.getInstance().phrase.autoLockTimeout.getValue().timeoutMs
                    },
                ),
                clock = SystemClock::elapsedRealtime,
                // 独立非敏感元数据文件：仅记录备用密码长度用于面板内自动提交，不存密码/密钥。
                passwordLengthStore = SharedPreferencesPhrasePasswordLengthStore(
                    appContext.getSharedPreferences(
                        SharedPreferencesPhrasePasswordLengthStore.PREFS_NAME,
                        Context.MODE_PRIVATE,
                    )
                ),
            )
        }

        /**
         * 读取已创建的进程级 [PhraseVaultManager]，不触发惰性创建。
         *
         * 供 IME 会话控制器在未初始化常用语数据层时安全地执行锁定/清理（无实例即无会话），避免
         * 仅因键盘生命周期事件就打开 `phrasedb`/Keystore。只读快照，线程安全。
         *
         * @return 已创建实例；尚未创建返回 null。
         */
        fun peekInstance(): PhraseVaultManager? = holder.peek()
    }
}
