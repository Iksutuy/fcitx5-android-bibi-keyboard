/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.monica

/**
 * Fcitx 进程内 Monica 桥会话/授权/待填充密码状态（Activity 与 IME 共享，不落盘）。
 *
 * 保存内容：握手 id/服务端公钥指纹、一次性 authToken（120 秒）、短期会话（60 秒）、从搜索页
 * 选择后等待强目标校验/显式确认的单条密码（30 秒）。**不持久化**任何 token/密码，进程死亡即
 * 消失；`toString` 不暴露字段（对象本身不重写 `toString`，其数据类成员均脱敏）。
 *
 * 安全/线程语义：
 * - 所有状态在 [lock] 内读写；时间判定使用可注入的 [clock]（测试控制），过期或时钟回拨（`now`
 *   小于记录时间）一律 fail-closed 并清除；
 * - [clearTokens] 清握手/auth/session 但保留 pending secret（用于搜索页完成 secret 交接后
 *   Activity 销毁/关闭连接）；[clearAll] 清全部，用于锁定/屏幕关闭/服务销毁/显式解除；
 * - 任何用户数据（密码/标题/条目 id/token）都不得写入日志、Intent、SavedState 或剪贴板。
 *
 * 生产默认时钟为 `System.currentTimeMillis()`（epoch 毫秒，与服务端 expiresAt 对齐）；仅测试
 * 通过 `resetForTest` 注入时钟。
 */
object MonicaBridgeSession {

    /** 搜索选择后待填充密码的默认 TTL（毫秒），与 `PendingPhraseFill` 30 秒对齐。 */
    const val DEFAULT_PENDING_TTL_MS: Long = 30_000L

    /** 当前时间提供者（epoch 毫秒）；仅测试可替换。 */
    internal var clock: () -> Long = { System.currentTimeMillis() }

    /** 保护全部会话状态的短锁。 */
    private val lock = Any()

    /** 当前握手 id（授权/换会话的 SignedRequest.sessionId）。 */
    private var handshakeIdValue: String? = null

    /** 握手对应服务端身份公钥指纹（仅用于展示/诊断；配对持久化在 PairingStore）。 */
    private var handshakeServerFingerprintValue: String? = null

    /** 握手签发时间。 */
    private var handshakeIssuedAtMs: Long = 0L

    /** 握手过期时间。 */
    private var handshakeExpiresAtMs: Long = 0L

    /** 一次性授权 token 与授权入口描述。 */
    private var pendingAuthorization: MonicaBridgeAuthorization? = null

    /** 授权 token 记录时间（用于时钟回拨检测）。 */
    private var authorizationIssuedAtMs: Long = 0L

    /** 短期会话快照。 */
    private var currentSession: MonicaBridgeSessionSnapshot? = null

    /** 待填充密码交接数据。 */
    private var pendingSecretValue: MonicaBridgePendingSecret? = null

    /** 是否正把一次性授权入口交由外部 Monica 授权页处理（仅此时允许跨外部页面保留握手+authToken）。 */
    private var externalAuthorizationActive: Boolean = false

    /**
     * 写入新的握手上下文；同时清除旧 authToken/会话（新握手使旧 token 语义失效）。
     *
     * @param handshakeId 服务端签发的 32 位小写十六进制握手 id。
     * @param serverPublicKeyFingerprint 服务端身份公钥 SHA-256（小写十六进制）。
     * @param issuedAtMs 客户端记录的握手签发时间（epoch 毫秒）。
     * @param expiresAtMs 服务端握手过期时间（epoch 毫秒）。
     */
    fun setHandshake(
        handshakeId: String,
        serverPublicKeyFingerprint: String,
        issuedAtMs: Long,
        expiresAtMs: Long,
    ) {
        synchronized(lock) {
            handshakeIdValue = handshakeId
            handshakeServerFingerprintValue = serverPublicKeyFingerprint
            handshakeIssuedAtMs = issuedAtMs
            handshakeExpiresAtMs = expiresAtMs
            pendingAuthorization = null
            authorizationIssuedAtMs = 0L
            currentSession = null
            externalAuthorizationActive = false
        }
    }

    /**
     * 读取未过期握手 id；过期/时钟回拨时清除并返回 null。
     *
     * @param nowMs 当前时间。
     * @return 有效握手 id 或 null。
     */
    fun handshakeId(nowMs: Long = clock()): String? {
        synchronized(lock) {
            val id = handshakeIdValue ?: return null
            if (isExpired(nowMs, handshakeIssuedAtMs, handshakeExpiresAtMs)) {
                clearHandshakeLocked()
                return null
            }
            return id
        }
    }

    /**
     * 读取当前握手对应的服务端身份公钥指纹；握手无效时返回 null。
     *
     * @param nowMs 当前时间。
     * @return 64 位小写十六进制指纹或 null。
     */
    fun handshakeServerFingerprint(nowMs: Long = clock()): String? {
        if (handshakeId(nowMs) == null) return null
        return synchronized(lock) { handshakeServerFingerprintValue }
    }

    /** 清除握手上下文（不改变 authToken/会话状态；用于兑换会话后）。 */
    fun clearHandshake() {
        synchronized(lock) {
            clearHandshakeLocked()
            externalAuthorizationActive = false
        }
    }

    /**
     * 保存一次性授权 token 与显式授权入口；清除旧会话。
     *
     * 只应在 `requestAuthorization` 响应验签通过后调用。
     *
     * @param authorization 已校验的授权快照。
     * @param nowMs 当前时间。
     */
    fun beginAuthorization(authorization: MonicaBridgeAuthorization, nowMs: Long = clock()) {
        synchronized(lock) {
            pendingAuthorization = authorization
            authorizationIssuedAtMs = nowMs
            currentSession = null
            externalAuthorizationActive = false
        }
    }

    /**
     * 读取未过期的授权快照；过期/时钟回拨时清除并返回 null。
     *
     * @param nowMs 当前时间。
     * @return 授权快照或 null。
     */
    fun authorization(nowMs: Long = clock()): MonicaBridgeAuthorization? {
        synchronized(lock) {
            val auth = pendingAuthorization ?: return null
            if (isExpired(nowMs, authorizationIssuedAtMs, auth.expiresAtMs)) {
                pendingAuthorization = null
                authorizationIssuedAtMs = 0L
                return null
            }
            return auth
        }
    }

    /** 清除一次性授权 token（取消授权/兑换成功/销毁时）。 */
    fun clearAuthorization() {
        synchronized(lock) {
            pendingAuthorization = null
            authorizationIssuedAtMs = 0L
            externalAuthorizationActive = false
        }
    }

    /**
     * 安装由 `getAuthorizationState` 签发的短期会话；同时清除已消费的 authToken。
     *
     * @param session 已验签的会话快照。
     * @param nowMs 当前时间。
     */
    fun installSession(session: MonicaBridgeSessionSnapshot, nowMs: Long = clock()) {
        synchronized(lock) {
            pendingAuthorization = null
            authorizationIssuedAtMs = 0L
            externalAuthorizationActive = false
            if (isExpired(nowMs, session.issuedAtMs, session.expiresAtMs)) {
                currentSession = null
                return
            }
            currentSession = session
        }
    }

    /**
     * 读取未过期会话；过期/时钟回拨时清除并返回 null。
     *
     * @param nowMs 当前时间。
     * @return 会话快照或 null。
     */
    fun session(nowMs: Long = clock()): MonicaBridgeSessionSnapshot? {
        synchronized(lock) {
            val session = currentSession ?: return null
            if (isExpired(nowMs, session.issuedAtMs, session.expiresAtMs)) {
                currentSession = null
                return null
            }
            return session
        }
    }

    /** 清除短期会话（不改变 pending secret）。 */
    fun clearSession() {
        synchronized(lock) { currentSession = null }
    }

    /**
     * 记录搜索页验签成功后选中的单条密码，等待 IME 强目标校验/显式确认。
     *
     * 覆盖旧 pending；密码允许空字符串。只存储在进程内存，TTL 到期/消费/清理后立即丢弃。
     *
     * @param secret 密码明文（允许空串）。
     * @param title 条目标题（确认对话框展示）。
     * @param entryId 条目 id（不打印）。
     * @param ttlMs 有效期（毫秒），必须为正。
     * @param nowMs 当前时间。
     */
    fun offerPendingSecret(
        secret: String,
        title: String,
        entryId: String,
        ttlMs: Long = DEFAULT_PENDING_TTL_MS,
        nowMs: Long = clock(),
    ) {
        require(ttlMs > 0L) { "pending TTL 必须为正" }
        synchronized(lock) {
            pendingSecretValue = MonicaBridgePendingSecret(
                secret = secret,
                title = title,
                entryId = entryId,
                issuedAtMs = nowMs,
                expiresAtMs = nowMs + ttlMs,
            )
        }
    }

    /**
     * 读取未过期待填充密码但不清除；过期/时钟回拨时清除并返回 null。
     *
     * @param nowMs 当前时间。
     * @return 待填充密码记录或 null。
     */
    fun peekPendingSecret(nowMs: Long = clock()): MonicaBridgePendingSecret? {
        synchronized(lock) {
            val pending = pendingSecretValue ?: return null
            if (isExpired(nowMs, pending.issuedAtMs, pending.expiresAtMs)) {
                pendingSecretValue = null
                return null
            }
            return pending
        }
    }

    /**
     * 一次性消费待填充密码；过期/时钟回拨时清除并返回 null。
     *
     * @param nowMs 当前时间。
     * @return 待填充密码记录或 null；返回后共享状态已清空。
     */
    fun consumePendingSecret(nowMs: Long = clock()): MonicaBridgePendingSecret? {
        synchronized(lock) {
            val pending = pendingSecretValue ?: return null
            pendingSecretValue = null
            if (isExpired(nowMs, pending.issuedAtMs, pending.expiresAtMs)) return null
            return pending
        }
    }

    /**
     * 是否存在未过期待填充密码。
     *
     * @param nowMs 当前时间。
     * @return 存在返回 true。
     */
    fun hasPendingSecret(nowMs: Long = clock()): Boolean = peekPendingSecret(nowMs) != null

    /** 清除待填充密码（取消/拒绝/锁定/面板关闭/交接完成）。 */
    fun clearPendingSecret() {
        synchronized(lock) { pendingSecretValue = null }
    }

    /**
     * 清除握手、authToken 与会话，但保留 pending secret。
     *
     * 用于搜索页成功交接密码后销毁 Activity/关闭连接：密码仍等待 IME 消费，token 立即失效。
     */
    fun clearTokens() {
        synchronized(lock) {
            clearHandshakeLocked()
            pendingAuthorization = null
            authorizationIssuedAtMs = 0L
            currentSession = null
            externalAuthorizationActive = false
        }
    }

    /**
     * 标记“一次性授权入口已交给外部 Monica 授权页”。
     *
     * 仅授权页位于前台期间为 true；此期间的普通锁事件（应用切后台/IME 会话变化）用
     * [clearForExternalActivityLock] 保留握手与一次性 authToken，锁屏/熄屏/服务销毁仍由调用方
     * 使用 [clearAll] 强制清空。
     */
    fun beginExternalAuthorization() {
        synchronized(lock) { externalAuthorizationActive = true }
    }

    /** 结束外部授权状态（授权页返回、取消、失败或页面销毁时）。 */
    fun endExternalAuthorization() {
        synchronized(lock) { externalAuthorizationActive = false }
    }

    /** 当前是否处于外部 Monica 授权页等待期。 */
    fun isExternalAuthorizationActive(): Boolean =
        synchronized(lock) { externalAuthorizationActive }

    /**
     * 会话控制器锁事件使用的清理入口。
     *
     * 始终清除 pending secret；仅当外部授权期仍有效且握手/authToken 都存在时保留二者用于返回后
     * 兑换会话（同时清掉旧会话）。其他情况按 [clearAll] 全清。锁屏/熄屏/服务销毁由调用方强制
     * 调用 [clearAll]，不经过此方法。
     */
    fun clearForExternalActivityLock() {
        synchronized(lock) {
            pendingSecretValue = null
            if (externalAuthorizationActive &&
                pendingAuthorization != null &&
                handshakeIdValue != null
            ) {
                currentSession = null
            } else {
                clearAllLocked()
            }
        }
    }

    /** 清除全部状态（含 pending secret）并复位外部授权标志；用于锁定/屏幕关闭/服务销毁/显式解除。 */
    fun clearAll() {
        synchronized(lock) { clearAllLocked() }
    }

    /**
     * 仅测试：清空全部状态并替换时钟。
     *
     * 生产代码不得调用。
     *
     * @param clock 新的时间提供者；默认恢复系统时钟。
     */
    internal fun resetForTest(clock: () -> Long = { System.currentTimeMillis() }) {
        clearAll()
        this.clock = clock
    }

    /** 判断记录是否过期/时钟回拨；调用方必须持有 [lock]。 */
    private fun isExpired(nowMs: Long, issuedAtMs: Long, expiresAtMs: Long): Boolean =
        nowMs < issuedAtMs || nowMs >= expiresAtMs

    /** 无条件清除全部状态；调用方必须持有 [lock]。 */
    private fun clearAllLocked() {
        clearHandshakeLocked()
        pendingAuthorization = null
        authorizationIssuedAtMs = 0L
        currentSession = null
        pendingSecretValue = null
        externalAuthorizationActive = false
    }

    /** 清除握手字段；调用方必须持有 [lock]。 */
    private fun clearHandshakeLocked() {
        handshakeIdValue = null
        handshakeServerFingerprintValue = null
        handshakeIssuedAtMs = 0L
        handshakeExpiresAtMs = 0L
    }
}
