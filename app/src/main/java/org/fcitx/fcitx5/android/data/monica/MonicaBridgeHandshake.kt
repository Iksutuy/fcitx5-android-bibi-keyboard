/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.monica

import dev.monicabridge.api.ClientHandshake
import dev.monicabridge.api.ConfirmResult
import dev.monicabridge.api.HandshakeRequest
import dev.monicabridge.api.HandshakeResponse
import dev.monicabridge.api.HandshakeResult
import dev.monicabridge.api.MonicaBridgeContract
import kotlin.math.abs

/**
 * 双向握手所需的传输接口（由 `MonicaBridgeClient` 的 transport 实现/测试 fake 实现）。
 */
interface MonicaBridgeHandshakeTransport {
    /**
     * 发送 `beginHandshake` 请求。
     *
     * @param request 客户端握手请求。
     * @return 服务端握手结果（可能为 null，调用方按无效响应处理）。
     */
    fun beginHandshake(request: HandshakeRequest): HandshakeResult?

    /**
     * 发送 `confirmHandshake` 请求。
     *
     * @param request 客户端确认签名。
     * @return 服务端确认结果（含已签名信封；可能为 null）。
     */
    fun confirmHandshake(request: ClientHandshake): ConfirmResult?
}

/**
 * 已完成双向握手的结果（只含协议上下文，不含密码）。
 *
 * @property request 本方握手请求（含一次性 clientNonce/身份公钥）。
 * @property response 服务端握手响应（含 handshakeId/serverNonce/服务端身份公钥/签名）。
 * @property serverPublicKeyFingerprintHex 已验证服务端身份公钥的 SHA-256（小写十六进制）。
 * @property clientPublicKeyFingerprintHex 本应用身份公钥的 SHA-256（小写十六进制）。
 */
data class MonicaBridgeHandshakeOutcome(
    val request: HandshakeRequest,
    val response: HandshakeResponse,
    val serverPublicKeyFingerprintHex: String,
    val clientPublicKeyFingerprintHex: String,
)

/**
 * 协议 v1 双向握手流程（`beginHandshake` → 校验服务端签名 → 校验配对 → `confirmHandshake` → 校验
 * 已签名确认结果 → 记录配对）。
 *
 * 安全语义：
 * - 握手有效期 120 秒；响应必须落在允许时钟偏差内且未过期；nonce 一次性由客户端每次随机生成；
 * - 服务端签名必须覆盖完整 transcript，且公钥必须是 P-256（由 `MonicaBridgeIdentity.verify` 校验）；
 * - 本地已记录服务端身份公钥指纹与当前响应不一致时抛 [MonicaBridgeError.SERVER_KEY_CHANGED]，
 *   不发送客户端确认、不覆盖配对，由用户显式解除/重新配对；
 * - 仅在确认结果验签通过后才记录配对（证书 pin 已由上层 Trust 校验）；
 * - 不打印任何 nonce/公钥/签名。
 *
 * 线程安全：无共享可变状态（每次 `perform` 独立）；配对存储与签名器线程安全。
 *
 * @param signer 客户端签名器（含身份、双方静态身份与 canonical 封装）。
 * @param pairingStore 本地配对存储。
 * @param nowMs 当前 epoch 毫秒提供者。
 */
class MonicaBridgeHandshake(
    private val signer: MonicaBridgeSigner,
    private val pairingStore: MonicaBridgePairingStore,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    /**
     * 执行完整双向握手。
     *
     * @param transport 已绑定且信任校验通过的传输。
     * @return 握手结果。
     * @throws MonicaBridgeException 协议拒绝/过期/签名失败/配对公钥变化时抛出对应错误；调用方必须
     *   断开并 fail-closed，不得继续敏感方法。
     */
    fun perform(transport: MonicaBridgeHandshakeTransport): MonicaBridgeHandshakeOutcome {
        val request = signer.newHandshakeRequest()
        val beginResult = transport.beginHandshake(request)
            ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val beginStatus = MonicaBridgeStatus.fromCode(beginResult.status)
            ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        if (beginStatus != MonicaBridgeStatus.OK) {
            throw MonicaBridgeException(beginStatus.toError(), beginResult.status)
        }
        val response = beginResult.response
            ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val serverPublicKey = response.serverIdentityPublicKey
            ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val now = nowMs()
        val responseIssuedAt = response.issuedAt
        val responseExpiresAt = response.expiresAt
        if (responseIssuedAt <= 0L ||
            abs(now - responseIssuedAt) > MonicaBridgeContract.CLOCK_SKEW_TOLERANCE_MS
        ) {
            throw MonicaBridgeException(MonicaBridgeError.EXPIRED)
        }
        if (responseExpiresAt <= now) {
            throw MonicaBridgeException(MonicaBridgeError.EXPIRED)
        }
        if (responseExpiresAt - responseIssuedAt > MonicaBridgeContract.HANDSHAKE_TTL_MS) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        }
        signer.verifyHandshakeServerSignature(request, response)
        val serverFingerprint = MonicaBridgeIdentity.fingerprintHex(serverPublicKey)
        val decision = pairingStore.evaluateServerKey(serverFingerprint)
        if (decision == MonicaBridgePairingDecision.CHANGED) {
            throw MonicaBridgeException(MonicaBridgeError.SERVER_KEY_CHANGED)
        }
        val confirmation = signer.signHandshakeClient(request, response)
        val confirmResult = transport.confirmHandshake(confirmation)
            ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val envelope = confirmResult.envelope
            ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        val confirmStatus = MonicaBridgeStatus.fromCode(envelope.status)
            ?: throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        if (confirmStatus == MonicaBridgeStatus.OK) {
            signer.verifyConfirmSuccess(request, response, envelope, serverPublicKey)
        } else {
            signer.verifyConfirmError(request, response, envelope, serverPublicKey)
            throw MonicaBridgeException(confirmStatus.toError(), envelope.status)
        }
        val clientFingerprint = signer.clientIdentityFingerprintHex()
        if (!pairingStore.recordAfterHandshake(serverFingerprint, clientFingerprint, now)) {
            throw MonicaBridgeException(MonicaBridgeError.SERVER_KEY_CHANGED)
        }
        return MonicaBridgeHandshakeOutcome(
            request = request,
            response = response,
            serverPublicKeyFingerprintHex = serverFingerprint,
            clientPublicKeyFingerprintHex = clientFingerprint,
        )
    }
}
