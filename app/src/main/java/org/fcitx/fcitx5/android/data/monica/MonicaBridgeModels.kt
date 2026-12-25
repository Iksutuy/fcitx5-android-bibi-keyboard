/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.monica

import dev.monicabridge.api.MonicaBridgeContract

/**
 * Monica 密码桥客户端稳定错误码。
 *
 * 只描述失败类别，不携带服务端 message、密码、标题、查询词、token 或签名；UI 层通过
 * `MonicaBridgeMessages` 映射为资源化文案。新增错误码时必须同步补充文案映射。
 */
enum class MonicaBridgeError {
    /** 未安装 `takagi.ru.monica`。 */
    NOT_INSTALLED,

    /** 已安装同包名 Monica，但未发现导出的密码桥服务（通常是官方版）。 */
    OFFICIAL_WITHOUT_BRIDGE,

    /** 服务存在但未导出或服务归属包不正确。 */
    SERVICE_UNTRUSTED,

    /** 安装包签名与构建期 pin 不一致（含空/多签名者/历史证书不匹配）。 */
    SIGNER_MISMATCH,

    /** 当前构建未配置受信任的 Monica 签名证书（release 构建 fail-closed）。 */
    PIN_NOT_CONFIGURED,

    /** 本应用签名身份或 Keystore 身份密钥不可用。 */
    IDENTITY_UNAVAILABLE,

    /** 无法绑定/连接 Monica 密码桥服务。 */
    SERVICE_UNAVAILABLE,

    /** Binder 已死亡或服务连接断开。 */
    SERVICE_DIED,

    /** 服务端协议版本与客户端支持的版本不一致。 */
    PROTOCOL_UNSUPPORTED,

    /** 用户在 Monica 设置中关闭了密码桥。 */
    BRIDGE_DISABLED,

    /** 未加入 Monica 白名单、证书不匹配或用户拒绝授权。 */
    DENIED,

    /** 服务端要求重新配对（尚未配对或配对已撤销）。 */
    PAIRING_REQUIRED,

    /** 当前没有有效授权会话，需要重新请求授权。 */
    AUTH_REQUIRED,

    /** 服务端返回的握手/时间窗/token 过期（通用协议过期）。 */
    EXPIRED,

    /** 一次性 authToken 已过期或尚未签发。 */
    AUTH_EXPIRED,

    /** 本地会话已过期或不存在。 */
    SESSION_EXPIRED,

    /** Monica 保险库尚未解锁，需要用户先在 Monica 内解锁。 */
    UNLOCKED_NEEDED,

    /** 目标条目不存在或搜索无匹配。 */
    NOT_FOUND,

    /** 超出服务端速率/条数限制。 */
    RATE_LIMITED,

    /** 请求或响应签名验证失败。 */
    INVALID_SIGNATURE,

    /** 响应结构/canonical/上下文不合法或验签失败后的通用拒绝。 */
    INVALID_RESPONSE,

    /** 请求被识别为重复/超出时间窗。 */
    REPLAY,

    /** 已记录的 Monica 服务端身份公钥指纹发生变化，需要用户确认重新配对。 */
    SERVER_KEY_CHANGED,

    /** 绑定或调用超时。 */
    TIMEOUT,

    /** 调用被取消或客户端已关闭。 */
    CANCELLED,

    /** 搜索词为空。 */
    QUERY_EMPTY,

    /** 搜索词超过协议 UTF-8 字节上限。 */
    QUERY_TOO_LONG,

    /** 搜索 limit 超出协议允许范围。 */
    INVALID_LIMIT,

    /** 条目 id 为空或超过协议上限。 */
    INVALID_ENTRY_ID,

    /** 请求构造/参数不符合协议，未发送到服务端。 */
    INVALID_REQUEST,

    /** 服务端未授予当前操作所需 scope。 */
    SCOPE_NOT_GRANTED,

    /** 服务端未声明受支持的密码条目类型。 */
    UNSUPPORTED_ENTRY_TYPE,

    /** 未归类的失败；不得携带敏感细节。 */
    UNKNOWN,
}

/**
 * Monica 密码桥客户端异常。
 *
 * `message` 只包含稳定错误码名，不包含密码、查询词、标题、token、签名或服务端原始消息；
 * `cause` 仅用于调试定位，生产代码不得把它写入日志/崩溃上报。`status` 为服务端协议状态码
 * （若有）。线程安全：不可变。
 *
 * @property error 稳定错误码。
 * @property status 协议状态码；本地错误为 null。
 * @property cause 可选内部原因（可能含协议字段名，但不含用户数据）。
 */
class MonicaBridgeException(
    val error: MonicaBridgeError,
    val status: Int? = null,
    cause: Throwable? = null,
    /** 服务端返回空上下文 form-2 错误信封：验签通过也不能绑定请求，不得据此改变会话状态。 */
    internal val unboundResponse: Boolean = false,
) : Exception(error.name, cause) {

    /** 脱敏字符串：只输出错误码与状态码，不输出 cause 内容。 */
    override fun toString(): String = "MonicaBridgeException(error=$error, status=$status)"
}

/**
 * 协议 v1 状态码的强类型映射（`STATUS_OK`=0 等），与 `MonicaBridgeContract` 保持一一对应。
 *
 * @property code 协议状态码。
 */
enum class MonicaBridgeStatus(val code: Int) {
    /** 成功。 */
    OK(0),

    /** 缺少有效认证/会话。 */
    AUTH_REQUIRED(1),

    /** 桥在 Monica 设置中关闭。 */
    BRIDGE_DISABLED(2),

    /** 白名单/证书/用户拒绝。 */
    DENIED(3),

    /** 握手/token/会话/时间窗过期。 */
    EXPIRED(4),

    /** 保险库未解锁。 */
    UNLOCKED_NEEDED(5),

    /** 条目不存在。 */
    NOT_FOUND(6),

    /** 速率/条数限制。 */
    RATE_LIMITED(7),

    /** 协议版本不兼容。 */
    UNSUPPORTED_VERSION(8),

    /** 需要重新配对。 */
    PAIRING_REQUIRED(9),

    /** 签名/方法/参数/token 校验失败。 */
    INVALID_SIGNATURE(10),

    /** 重放或超出时间窗。 */
    REPLAY(11);

    /**
     * 将非 OK 状态映射为客户端错误码；OK 返回 [MonicaBridgeError.UNKNOWN]（调用方不应在 OK 时调用）。
     *
     * @return 对应的客户端错误码。
     */
    fun toError(): MonicaBridgeError = when (this) {
        OK -> MonicaBridgeError.UNKNOWN
        AUTH_REQUIRED -> MonicaBridgeError.AUTH_REQUIRED
        BRIDGE_DISABLED -> MonicaBridgeError.BRIDGE_DISABLED
        DENIED -> MonicaBridgeError.DENIED
        EXPIRED -> MonicaBridgeError.EXPIRED
        UNLOCKED_NEEDED -> MonicaBridgeError.UNLOCKED_NEEDED
        NOT_FOUND -> MonicaBridgeError.NOT_FOUND
        RATE_LIMITED -> MonicaBridgeError.RATE_LIMITED
        UNSUPPORTED_VERSION -> MonicaBridgeError.PROTOCOL_UNSUPPORTED
        PAIRING_REQUIRED -> MonicaBridgeError.PAIRING_REQUIRED
        INVALID_SIGNATURE -> MonicaBridgeError.INVALID_SIGNATURE
        REPLAY -> MonicaBridgeError.REPLAY
    }

    companion object {
        /**
         * 按协议状态码查找枚举；未知状态码返回 null（调用方按不可验证失败处理）。
         *
         * @param code 协议状态码。
         * @return 已知状态或 null。
         */
        fun fromCode(code: Int): MonicaBridgeStatus? = entries.firstOrNull { it.code == code }
    }
}

/**
 * 协议 v1 的十六进制/指纹编码工具（无状态、线程安全）。
 *
 * 只做格式转换，不做信任判定；所有解析失败返回 null，不做静默截断。不使用 `java.util.Base64`
 * 以兼容 minSdk 23。
 */
internal object MonicaBridgeHex {

    /** 小写十六进制字符表。 */
    private const val HEX = "0123456789abcdef"

    /**
     * 将字节数组编码为小写十六进制字符串。
     *
     * @param bytes 任意字节数组。
     * @return 长度为 `bytes.size * 2` 的十六进制文本。
     */
    fun toLowerHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (index in bytes.indices) {
            val value = bytes[index].toInt() and 0xFF
            out[index * 2] = HEX[value ushr 4]
            out[index * 2 + 1] = HEX[value and 0x0F]
        }
        return String(out)
    }

    /**
     * 解析 SHA-256 指纹文本（64 位十六进制，可含冒号/空白、大小写不敏感）。
     *
     * @param input 指纹文本。
     * @return 32 字节摘要；格式非法时返回 null。
     */
    fun parseSha256(input: String?): ByteArray? {
        if (input == null) return null
        val cleaned = buildString {
            for (ch in input) {
                if (ch != ':' && !ch.isWhitespace()) append(ch)
            }
        }
        if (cleaned.length != MonicaBridgeContract.CERT_SHA256_BYTES * 2) return null
        val out = ByteArray(MonicaBridgeContract.CERT_SHA256_BYTES)
        for (index in out.indices) {
            val hi = Character.digit(cleaned[index * 2], 16)
            val lo = Character.digit(cleaned[index * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[index] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    /**
     * 将 32 字节 SHA-256 摘要格式化为冒号分隔的大写十六进制指纹（展示/提示用）。
     *
     * @param bytes 32 字节摘要。
     * @return 形如 `B9:5C:...` 的文本。
     * @throws IllegalArgumentException 长度不是 32 字节时抛出。
     */
    fun formatSha256(bytes: ByteArray): String {
        require(bytes.size == MonicaBridgeContract.CERT_SHA256_BYTES) {
            "SHA-256 摘要必须为 ${MonicaBridgeContract.CERT_SHA256_BYTES} 字节"
        }
        val builder = StringBuilder(bytes.size * 3 - 1)
        for (index in bytes.indices) {
            if (index > 0) builder.append(':')
            val value = bytes[index].toInt() and 0xFF
            val hi = HEX[value ushr 4]
            val lo = HEX[value and 0x0F]
            builder.append(hi.uppercaseChar()).append(lo.uppercaseChar())
        }
        return builder.toString()
    }

    /**
     * 判断文本是否为 32 位小写十六进制 id（handshakeId/sessionId/requestId 格式）。
     *
     * @param value 待检查文本。
     * @return 符合格式返回 true。
     */
    fun isLowercaseHexId(value: String?): Boolean {
        if (value == null || value.length != MonicaBridgeContract.HEX_ID_LENGTH) return false
        return value.all { it in '0'..'9' || it in 'a'..'f' }
    }

    /**
     * 判断文本是否为 64 位小写十六进制 SHA-256 指纹。
     *
     * @param value 待检查文本。
     * @return 符合格式返回 true。
     */
    fun isSha256Hex(value: String?): Boolean {
        if (value == null || value.length != MonicaBridgeContract.CERT_SHA256_BYTES * 2) return false
        return value.all { it in '0'..'9' || it in 'a'..'f' }
    }
}

/**
 * 查询/条目参数的前置校验（只做形状/长度验证，不访问存储/网络）。
 *
 * 与协议 canonical 规则一致：空查询/超长查询在客户端直接拒绝，不发送到服务端；limit 必须在
 * `MIN_SEARCH_LIMIT..MAX_SEARCH_LIMIT`；entryId 非空且 UTF-8 字节数不超过 `MAX_ENTRY_ID_BYTES`。
 */
internal object MonicaBridgeInputPolicy {

    /** UI 默认搜索返回条数；位于协议允许范围内。 */
    const val DEFAULT_SEARCH_LIMIT: Int = 20

    /**
     * 去除搜索词首尾空白（仅用于搜索；不修改服务端协议语义）。
     *
     * @param raw 用户原始输入。
     * @return 去除首尾空白后的文本。
     */
    fun normalizeQuery(raw: String): String = raw.trim()

    /**
     * 校验并规范化搜索词。
     *
     * @param raw 用户原始输入。
     * @return 合法查询词（已去除首尾空白）。
     * @throws MonicaBridgeException 空查询抛 [MonicaBridgeError.QUERY_EMPTY]，超长抛
     *   [MonicaBridgeError.QUERY_TOO_LONG]。
     */
    fun requireSearchQuery(raw: String): String {
        val query = normalizeQuery(raw)
        if (query.isEmpty()) throw MonicaBridgeException(MonicaBridgeError.QUERY_EMPTY)
        if (query.toByteArray(Charsets.UTF_8).size > MonicaBridgeContract.MAX_QUERY_BYTES) {
            throw MonicaBridgeException(MonicaBridgeError.QUERY_TOO_LONG)
        }
        return query
    }

    /**
     * 校验搜索 limit。
     *
     * @param limit 请求条数上限。
     * @return 原值。
     * @throws MonicaBridgeException 超出 `1..50` 时抛 [MonicaBridgeError.INVALID_LIMIT]。
     */
    fun requireSearchLimit(limit: Int): Int {
        if (limit < MonicaBridgeContract.MIN_SEARCH_LIMIT || limit > MonicaBridgeContract.MAX_SEARCH_LIMIT) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_LIMIT)
        }
        return limit
    }

    /**
     * 校验条目 id。
     *
     * @param entryId 来自搜索结果的条目 id。
     * @return 原值。
     * @throws MonicaBridgeException 空/全空白或超过 UTF-8 字节上限时抛
     *   [MonicaBridgeError.INVALID_ENTRY_ID]。
     */
    fun requireEntryId(entryId: String): String {
        if (entryId.isBlank()) throw MonicaBridgeException(MonicaBridgeError.INVALID_ENTRY_ID)
        if (entryId.toByteArray(Charsets.UTF_8).size > MonicaBridgeContract.MAX_ENTRY_ID_BYTES) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_ENTRY_ID)
        }
        return entryId
    }
}

/**
 * 搜索条目的元数据模型（不含密码）。
 *
 * `toString` 不输出 id、标题或用户名；用于 UI 展示与待确认对话框。
 *
 * @property id 条目稳定标识（不透明；不用于权限判定）。
 * @property title 条目标题；可为 null。
 * @property username 用户名；可为 null。
 * @property website 网站；可为 null。
 * @property appName 应用名；可为 null。
 * @property sourceLabel 来源标签；可为 null。
 */
data class MonicaBridgeEntrySummary(
    val id: String,
    val title: String?,
    val username: String?,
    val website: String?,
    val appName: String?,
    val sourceLabel: String?,
) {
    /** 脱敏字符串：不输出条目元数据。 */
    override fun toString(): String = "MonicaBridgeEntrySummary(<redacted>)"
}

/**
 * 连接/握手成功后的能力信息（不含解锁状态或任何秘密）。
 *
 * @property protocolVersion 服务端协议版本（已校验等于 v1）。
 * @property bridgeEnabled 服务端密码桥开关（已校验为 true）。
 * @property entryTypes 服务端支持的条目类型列表。
 * @property serverPublicKeyFingerprintHex 已记录/展示用的服务端身份公钥 SHA-256（小写十六进制）。
 */
data class MonicaBridgeConnectionInfo(
    val protocolVersion: Int,
    val bridgeEnabled: Boolean,
    val entryTypes: List<Int>,
    val serverPublicKeyFingerprintHex: String,
)

/**
 * `requestAuthorization` 返回的授权入口描述（authToken 是一次性 token，不是密码）。
 *
 * 只保存在进程内 `MonicaBridgeSession` 与内存对象中，不写 Intent/SharedPreferences/日志；
 * `toString` 不输出 token。AuthActivity 启动 Intent 时由 `MonicaBridgeTrust.buildAuthIntent`
 * 将 token 作为协议 `EXTRA_AUTH_TOKEN` 传给 Monica 授权页。
 *
 * @property authToken 一次性授权 token（`mib1.auth.` 前缀）。
 * @property action 授权页 action（必须等于 `ACTION_AUTHORIZE`）。
 * @property componentPackage 授权 Activity 包名（必须等于 pin 的服务端包名）。
 * @property componentClass 授权 Activity 类名（必须等于 `AUTH_ACTIVITY_CLASS`）。
 * @property expiresAtMs token 过期时间（epoch 毫秒）。
 * @property grantedScopeMask 服务端实际授予的 scope 位图。
 */
data class MonicaBridgeAuthorization(
    val authToken: String,
    val action: String,
    val componentPackage: String,
    val componentClass: String,
    val expiresAtMs: Long,
    val grantedScopeMask: Int,
) {
    /** 脱敏字符串：不输出 token 或组件细节。 */
    override fun toString(): String = "MonicaBridgeAuthorization(<redacted>)"
}

/**
 * 由 `getAuthorizationState` 签发的短期会话快照（token 不落盘、不打印）。
 *
 * @property sessionId 新会话 id（后续签名请求使用）。
 * @property sessionToken 会话 token（`mib1.session.` 前缀）。
 * @property scopeMask 会话 scope 位图（由服务端授予）。
 * @property issuedAtMs 客户端记录签发时间（epoch 毫秒）。
 * @property expiresAtMs 服务端会话过期时间（epoch 毫秒）。
 */
data class MonicaBridgeSessionSnapshot(
    val sessionId: String,
    val sessionToken: String,
    val scopeMask: Int,
    val issuedAtMs: Long,
    val expiresAtMs: Long,
) {
    /** 脱敏字符串：不输出 token。 */
    override fun toString(): String = "MonicaBridgeSessionSnapshot(<redacted>)"
}

/**
 * 从搜索页选择后、等待 IME 强目标校验/显式确认的单条密码交接数据（进程内、短 TTL）。
 *
 * 仅在 `MonicaSearchActivity` 验签成功后写入 `MonicaBridgeSession`；不写 Intent/剪贴板/日志，
 * 锁定/切后台/换目标/面板关闭/超时或消费后立即清除。`toString` 不输出密码、标题或条目 id。
 *
 * @property secret 密码明文（允许空字符串表示空密码）。
 * @property title 条目标题（仅用于确认对话框展示）。
 * @property entryId 条目 id（仅用于诊断/绑定，不打印）。
 * @property issuedAtMs 写入时间。
 * @property expiresAtMs 过期时间（与 PendingPhraseFill 30 秒 TTL 对齐）。
 */
data class MonicaBridgePendingSecret(
    val secret: String,
    val title: String,
    val entryId: String,
    val issuedAtMs: Long,
    val expiresAtMs: Long,
) {
    /** 脱敏字符串：不输出密码/标题/条目 id。 */
    override fun toString(): String = "MonicaBridgePendingSecret(<redacted>)"
}

/**
 * 将协议层条目元数据映射为客户端展示模型。
 *
 * @return 条目 id 缺失时返回 null（调用方按无效响应处理）。
 */
internal fun dev.monicabridge.api.MonicaBridgeEntry.toSummaryOrNull(): MonicaBridgeEntrySummary? {
    val entryId = id ?: return null
    return MonicaBridgeEntrySummary(
        id = entryId,
        title = title,
        username = username,
        website = website,
        appName = appName,
        sourceLabel = sourceLabel,
    )
}
