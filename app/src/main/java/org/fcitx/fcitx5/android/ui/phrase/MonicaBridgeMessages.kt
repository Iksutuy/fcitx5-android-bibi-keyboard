/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.phrase

import android.content.Context
import androidx.annotation.StringRes
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeError
import org.fcitx.fcitx5.android.data.monica.MonicaBridgeTrustState

/**
 * 错误后的推荐操作（UI 只显示对应资源化按钮，不自行拼接文案）。
 */
enum class MonicaBridgeAction {
    /** 打开 Monica 设置/主页（未安装、缺桥、需配对/解锁/白名单拒绝）。 */
    OPEN_MONICA,

    /** 重新连接/重新握手（服务不可用、超时、验签失败、协议错误）。 */
    RETRY_CONNECT,

    /** 重新申请授权并兑换会话。 */
    REAUTHORIZE,

    /** 仅重试当前查询（瞬态错误）。 */
    RETRY,
}

/**
 * Monica 密码桥错误与信任状态的资源化映射。
 *
 * 所有用户可见文案均为 `monica_*` 字符串资源（默认英文 + `values-zh-rCN`）；本对象不包含硬编码
 * 文案、不访问密码/token。新增 [MonicaBridgeError] 时必须同步补充映射与两种语言资源。
 */
object MonicaBridgeMessages {

    /**
     * 映射稳定错误码到字符串资源。
     *
     * @param error 稳定错误码。
     * @return 字符串资源 id。
     */
    @StringRes
    fun errorTextRes(error: MonicaBridgeError): Int = when (error) {
        MonicaBridgeError.NOT_INSTALLED -> R.string.monica_error_not_installed
        MonicaBridgeError.OFFICIAL_WITHOUT_BRIDGE -> R.string.monica_error_official_without_bridge
        MonicaBridgeError.SERVICE_UNTRUSTED -> R.string.monica_error_service_untrusted
        MonicaBridgeError.SIGNER_MISMATCH -> R.string.monica_error_signer_mismatch
        MonicaBridgeError.PIN_NOT_CONFIGURED -> R.string.monica_error_pin_not_configured
        MonicaBridgeError.IDENTITY_UNAVAILABLE -> R.string.monica_error_identity_unavailable
        MonicaBridgeError.SERVICE_UNAVAILABLE -> R.string.monica_error_service_unavailable
        MonicaBridgeError.SERVICE_DIED -> R.string.monica_error_service_died
        MonicaBridgeError.PROTOCOL_UNSUPPORTED -> R.string.monica_error_protocol_unsupported
        MonicaBridgeError.BRIDGE_DISABLED -> R.string.monica_error_bridge_disabled
        MonicaBridgeError.DENIED -> R.string.monica_error_denied
        MonicaBridgeError.PAIRING_REQUIRED -> R.string.monica_error_pairing_required
        MonicaBridgeError.AUTH_REQUIRED -> R.string.monica_error_auth_required
        MonicaBridgeError.EXPIRED -> R.string.monica_error_expired
        MonicaBridgeError.AUTH_EXPIRED -> R.string.monica_error_auth_expired
        MonicaBridgeError.SESSION_EXPIRED -> R.string.monica_error_session_expired
        MonicaBridgeError.UNLOCKED_NEEDED -> R.string.monica_error_unlocked_needed
        MonicaBridgeError.NOT_FOUND -> R.string.monica_error_not_found
        MonicaBridgeError.RATE_LIMITED -> R.string.monica_error_rate_limited
        MonicaBridgeError.INVALID_SIGNATURE -> R.string.monica_error_invalid_signature
        MonicaBridgeError.INVALID_RESPONSE -> R.string.monica_error_invalid_response
        MonicaBridgeError.REPLAY -> R.string.monica_error_replay
        MonicaBridgeError.SERVER_KEY_CHANGED -> R.string.monica_error_server_key_changed
        MonicaBridgeError.TIMEOUT -> R.string.monica_error_timeout
        MonicaBridgeError.CANCELLED -> R.string.monica_error_cancelled
        MonicaBridgeError.QUERY_EMPTY -> R.string.monica_error_query_empty
        MonicaBridgeError.QUERY_TOO_LONG -> R.string.monica_error_query_too_long
        MonicaBridgeError.INVALID_LIMIT -> R.string.monica_error_invalid_limit
        MonicaBridgeError.INVALID_ENTRY_ID -> R.string.monica_error_invalid_entry_id
        MonicaBridgeError.INVALID_REQUEST -> R.string.monica_error_invalid_request
        MonicaBridgeError.SCOPE_NOT_GRANTED -> R.string.monica_error_scope_not_granted
        MonicaBridgeError.UNSUPPORTED_ENTRY_TYPE -> R.string.monica_error_unsupported_entry_type
        MonicaBridgeError.UNKNOWN -> R.string.monica_error_unknown
    }

    /**
     * 读取错误文案。
     *
     * @param context 任意 Context。
     * @param error 稳定错误码。
     * @return 本地化错误文案。
     */
    fun errorText(context: Context, error: MonicaBridgeError): String =
        context.getString(errorTextRes(error))

    /**
     * 映射信任状态到状态文案资源；通过时显示“信任校验通过”，失败时复用错误文案。
     *
     * @param state 信任状态。
     * @return 字符串资源 id。
     */
    @StringRes
    fun trustStatusRes(state: MonicaBridgeTrustState): Int = when {
        state.trusted -> R.string.monica_bridge_status_trusted
        state.error != null -> errorTextRes(state.error)
        else -> R.string.monica_error_unknown
    }

    /**
     * 根据错误码决定主操作按钮类型。
     *
     * @param error 稳定错误码。
     * @return 推荐操作；无明确操作时为 null（例如参数校验错误只需修改输入）。
     */
    fun primaryAction(error: MonicaBridgeError): MonicaBridgeAction? = when (error) {
        MonicaBridgeError.NOT_INSTALLED,
        MonicaBridgeError.OFFICIAL_WITHOUT_BRIDGE,
        MonicaBridgeError.SERVICE_UNTRUSTED,
        MonicaBridgeError.SIGNER_MISMATCH,
        MonicaBridgeError.BRIDGE_DISABLED,
        MonicaBridgeError.DENIED,
        MonicaBridgeError.PAIRING_REQUIRED,
        MonicaBridgeError.UNLOCKED_NEEDED,
        MonicaBridgeError.UNSUPPORTED_ENTRY_TYPE,
        -> MonicaBridgeAction.OPEN_MONICA
        MonicaBridgeError.SERVICE_UNAVAILABLE,
        MonicaBridgeError.SERVICE_DIED,
        MonicaBridgeError.TIMEOUT,
        MonicaBridgeError.INVALID_SIGNATURE,
        MonicaBridgeError.INVALID_RESPONSE,
        MonicaBridgeError.REPLAY,
        MonicaBridgeError.PROTOCOL_UNSUPPORTED,
        -> MonicaBridgeAction.RETRY_CONNECT
        MonicaBridgeError.AUTH_REQUIRED,
        MonicaBridgeError.AUTH_EXPIRED,
        MonicaBridgeError.SESSION_EXPIRED,
        MonicaBridgeError.EXPIRED,
        MonicaBridgeError.SCOPE_NOT_GRANTED,
        -> MonicaBridgeAction.REAUTHORIZE
        MonicaBridgeError.NOT_FOUND,
        MonicaBridgeError.RATE_LIMITED,
        -> MonicaBridgeAction.RETRY
        MonicaBridgeError.PIN_NOT_CONFIGURED,
        MonicaBridgeError.IDENTITY_UNAVAILABLE,
        MonicaBridgeError.SERVER_KEY_CHANGED,
        MonicaBridgeError.CANCELLED,
        MonicaBridgeError.QUERY_EMPTY,
        MonicaBridgeError.QUERY_TOO_LONG,
        MonicaBridgeError.INVALID_LIMIT,
        MonicaBridgeError.INVALID_ENTRY_ID,
        MonicaBridgeError.INVALID_REQUEST,
        MonicaBridgeError.UNKNOWN,
        -> null
    }

    /**
     * 返回主操作按钮的文案资源。
     *
     * @param action 推荐操作。
     * @return 字符串资源 id。
     */
    @StringRes
    fun actionLabelRes(action: MonicaBridgeAction): Int = when (action) {
        MonicaBridgeAction.OPEN_MONICA -> R.string.monica_search_open_monica
        MonicaBridgeAction.RETRY_CONNECT -> R.string.monica_search_retry_connect
        MonicaBridgeAction.REAUTHORIZE -> R.string.monica_search_reauth
        MonicaBridgeAction.RETRY -> R.string.monica_search_retry
    }
}
