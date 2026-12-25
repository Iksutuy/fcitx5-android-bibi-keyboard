/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.monica

import dev.monicabridge.api.BridgeCallerIdentity
import dev.monicabridge.api.BridgeCanonicalizer
import dev.monicabridge.api.BridgeRequestParams
import dev.monicabridge.api.BridgeResponseEcho
import dev.monicabridge.api.BridgeResponsePayload
import dev.monicabridge.api.BridgeServerIdentity
import dev.monicabridge.api.ClientHandshake
import dev.monicabridge.api.HandshakeRequest
import dev.monicabridge.api.HandshakeResponse
import dev.monicabridge.api.MonicaBridgeContract
import dev.monicabridge.api.SignedEnvelope
import dev.monicabridge.api.SignedRequest
import java.security.SecureRandom
import kotlin.math.abs

/**
 * 函数级签名/握手签名/响应验签器。
 *
 * 直接复用 MIT `monica-bridge-api` 的 [BridgeCanonicalizer]（不复制 canonical 实现），保证与协议
 * 固定测试向量/服务端 Task 8 完全一致：
 * - 握手客户端签名 = `SHA256withECDSA(canonicalHandshakeClient(...))`；
 * - 函数级请求签名 = `SHA256withECDSA(canonicalRequest(request, params, caller, server))`；
 * - 响应验签 = `canonicalResponse(envelope, payload, echo, caller, server)` + 服务端身份公钥；
 * - 方法名、实参、sessionId、scope、requestId、clientNonce、时间戳均进入 canonical；错误响应
 *   只接受两种冻结 canonical 形式（完整上下文/空上下文 + None）。
 *
 * 安全前提：`serverPublicKeyDer` 必须来自已通过证书 pin 校验的握手响应（不是任意网络公钥）；
 * 本类不打印任何 token/query/entryId/密码/签名；线程安全（每次签名新建 `Signature`）。
 *
 * @param identity 客户端每安装身份密钥（只用于签名）。
 * @param caller 本应用静态身份（UID/包名/证书摘要）。
 * @param server 已 pin 的 Monica 静态身份（包名/证书摘要）。
 * @param nowMs 当前 epoch 毫秒提供者。
 * @param randomBytes 密码学安全随机字节生成器（requestId/nonce/clientId）。
 */
class MonicaBridgeSigner(
    private val identity: MonicaBridgeIdentity,
    val caller: BridgeCallerIdentity,
    val server: BridgeServerIdentity,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val randomBytes: (Int) -> ByteArray = DEFAULT_RANDOM,
) {
    companion object {
        /** 默认随机源：每次调用使用线程安全 `SecureRandom`。 */
        private val DEFAULT_RANDOM: (Int) -> ByteArray = { size ->
            ByteArray(size).also { SecureRandom().nextBytes(it) }
        }
    }

    /**
     * 构造新的握手请求（一次性 clientNonce 与随机 clientId）。
     *
     * @return 未签名的 `HandshakeRequest`；客户端身份公钥为 X.509 SPKI DER。
     */
    fun newHandshakeRequest(): HandshakeRequest {
        val nonce = randomBytes(MonicaBridgeContract.NONCE_BYTES)
        val issuedAt = nowMs()
        val clientId = "fcitx-" + MonicaBridgeHex.toLowerHex(randomBytes(MonicaBridgeContract.REQUEST_ID_BYTES))
        return HandshakeRequest().apply {
            protocolVersion = MonicaBridgeContract.PROTOCOL_VERSION
            clientNonce = nonce
            clientIdentityPublicKey = identity.publicKeyDer
            this.issuedAt = issuedAt
            this.clientId = clientId
        }
    }

    /**
     * 对服务端握手响应计算客户端确认签名。
     *
     * @param request 本方握手请求。
     * @param response 已通过服务端签名校验的握手响应。
     * @return 带客户端 DER 签名的 `ClientHandshake`。
     * @throws MonicaBridgeException canonical 校验失败抛 [MonicaBridgeError.INVALID_REQUEST]；
     *   身份密钥不可用抛 [MonicaBridgeError.IDENTITY_UNAVAILABLE]。
     */
    fun signHandshakeClient(request: HandshakeRequest, response: HandshakeResponse): ClientHandshake {
        val confirmation = ClientHandshake().apply {
            handshakeId = response.handshakeId
            issuedAt = nowMs()
        }
        val canonical = try {
            BridgeCanonicalizer.canonicalHandshakeClient(request, response, confirmation, caller, server)
        } catch (e: Exception) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_REQUEST, cause = e)
        }
        confirmation.clientSignature = identity.sign(canonical)
        return confirmation
    }

    /**
     * 校验服务端握手响应签名（`serverSignature` 覆盖完整握手 transcript）。
     *
     * @param request 本方握手请求。
     * @param response 服务端握手响应（含服务端身份公钥/签名）。
     * @throws MonicaBridgeException canonical 非法抛 [MonicaBridgeError.INVALID_RESPONSE]；签名
     *   校验失败抛 [MonicaBridgeError.INVALID_SIGNATURE]。
     */
    fun verifyHandshakeServerSignature(request: HandshakeRequest, response: HandshakeResponse) {
        val canonical = try {
            BridgeCanonicalizer.canonicalHandshakeServer(request, response, caller, server)
        } catch (e: Exception) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE, cause = e)
        }
        val signature: ByteArray? = response.serverSignature
        val publicKey: ByteArray? = response.serverIdentityPublicKey
        if (signature == null || publicKey == null ||
            !MonicaBridgeIdentity.verify(canonical, signature, publicKey)
        ) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_SIGNATURE)
        }
    }

    /**
     * 构造并签名函数级 `SignedRequest`。
     *
     * requestId 为 32 位小写十六进制（128-bit 随机），clientNonce 为 16 字节随机；`issuedAt` 为
     * 当前客户端时间。签名覆盖方法名、sessionId、scope、requestId、nonce、时间、双方身份摘要及
     * 实际参数。任何 canonical 校验失败都按 [MonicaBridgeError.INVALID_REQUEST] 拒绝且不返回
     * 未签名请求。
     *
     * @param method 精确 AIDL 方法名（必须属于已签名方法 allowlist）。
     * @param sessionId 授权/换会话为 handshakeId；搜索/取密码/关闭为 sessionId。
     * @param scopeMask 请求 scope 位图（必须非零且满足方法要求）。
     * @param params 实际 AIDL 参数（与 method 必须匹配）。
     * @return 已签名请求。
     * @throws MonicaBridgeException 参数/canonical 非法抛 [MonicaBridgeError.INVALID_REQUEST]。
     */
    fun createSignedRequest(
        method: String,
        sessionId: String,
        scopeMask: Int,
        params: BridgeRequestParams,
    ): SignedRequest {
        val request = SignedRequest().apply {
            this.sessionId = sessionId
            this.scopeMask = scopeMask
            requestId = MonicaBridgeHex.toLowerHex(randomBytes(MonicaBridgeContract.REQUEST_ID_BYTES))
            clientNonce = randomBytes(MonicaBridgeContract.NONCE_BYTES)
            issuedAt = nowMs()
            this.method = method
        }
        val canonical = try {
            BridgeCanonicalizer.canonicalRequest(request, params, caller, server)
        } catch (e: Exception) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_REQUEST, cause = e)
        }
        request.signature = identity.sign(canonical)
        return request
    }

    /**
     * 验证成功响应的上下文、canonical 与服务端签名。
     *
     * 调用方必须先用已验签结果构造与状态匹配的 `payload`（Auth/Session/Search/Secret/Close）；
     * 任一上下文不匹配、响应过期/时间偏差过大、canonical 非法或验签失败都会抛异常，调用方必须
     * 丢弃全部响应字段（尤其 secret）且不得进入 pending。
     *
     * @param request 本方发出的已签名请求。
     * @param params 本方实际传入的 AIDL 参数。
     * @param envelope 服务端响应信封。
     * @param payload 类型化成功 payload。
     * @param serverPublicKeyDer 已 pin 的握手响应服务端身份公钥 SPKI DER。
     * @throws MonicaBridgeException 响应过期抛 [MonicaBridgeError.EXPIRED]；上下文/canonical
     *   非法抛 [MonicaBridgeError.INVALID_RESPONSE]；验签失败抛
     *   [MonicaBridgeError.INVALID_SIGNATURE]。
     */
    fun verifySuccessResponse(
        request: SignedRequest,
        params: BridgeRequestParams,
        envelope: SignedEnvelope,
        payload: BridgeResponsePayload,
        serverPublicKeyDer: ByteArray,
    ) {
        requireFreshEnvelope(envelope)
        try {
            BridgeCanonicalizer.requireResponseMatchesRequest(request, params, envelope)
        } catch (e: Exception) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE, cause = e)
        }
        val echo = try {
            BridgeCanonicalizer.responseEchoFor(request, params)
        } catch (e: Exception) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE, cause = e)
        }
        verifyCanonicalResponse(envelope, payload, echo, serverPublicKeyDer)
    }

    /**
     * 验证错误响应的两种冻结 canonical 形式与服务端签名。
     *
     * 完整上下文 + 方法专属回显可正常返回（调用方读取 status）；空上下文 + None 回显仅用于
     * 确认服务端签名有效，随后统一抛 `INVALID_RESPONSE`（`unboundResponse = true`），不得使用
     * 其中的 status 映射具体错误或清理状态；其他形态一律拒绝。
     *
     * @param request 本方发出的已签名请求（用于匹配完整上下文）。
     * @param params 本方实际传入参数（用于构造回显）。
     * @param envelope 服务端错误信封（status 非 OK）。
     * @param serverPublicKeyDer 服务端身份公钥 SPKI DER。
     * @throws MonicaBridgeException 过期/上下文/canonical/验签失败或空上下文 form-2 时抛出。
     */
    fun verifyErrorResponse(
        request: SignedRequest,
        params: BridgeRequestParams,
        envelope: SignedEnvelope,
        serverPublicKeyDer: ByteArray,
    ) {
        requireFreshEnvelope(envelope)
        if (envelope.status == MonicaBridgeContract.STATUS_OK) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        }
        val payload = BridgeResponsePayload.Error(envelope.status)
        val echo = try {
            BridgeCanonicalizer.responseEchoFor(request, params)
        } catch (_: Exception) {
            null
        }
        if (echo != null) {
            val matches = runCatching {
                BridgeCanonicalizer.requireResponseMatchesRequest(request, params, envelope)
            }.isSuccess
            if (matches) {
                verifyCanonicalResponse(envelope, payload, echo, serverPublicKeyDer)
                return
            }
        }
        if (isUnparseableErrorEnvelope(envelope)) {
            // 空上下文 form-2 即使签名有效也无法绑定到本请求：只确认签名有效，随后按无效响应
            // 拒绝；调用方不得使用 envelope.status 映射具体错误或清理 token/会话。
            verifyCanonicalResponse(envelope, payload, BridgeResponseEcho.None, serverPublicKeyDer)
            throw MonicaBridgeException(
                MonicaBridgeError.INVALID_RESPONSE,
                status = envelope.status,
                unboundResponse = true,
            )
        }
        throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
    }

    /**
     * 验证确认握手成功信封（method=confirmHandshake、requestId=sessionId=handshakeId、scopeMask=0）。
     *
     * @param request 本方握手请求。
     * @param handshakeResponse 本方已校验的服务端握手响应。
     * @param envelope 确认结果信封（status=OK）。
     * @param serverPublicKeyDer 服务端身份公钥 SPKI DER。
     * @throws MonicaBridgeException 校验失败时抛出。
     */
    fun verifyConfirmSuccess(
        request: HandshakeRequest,
        handshakeResponse: HandshakeResponse,
        envelope: SignedEnvelope,
        serverPublicKeyDer: ByteArray,
    ) {
        requireFreshEnvelope(envelope)
        try {
            BridgeCanonicalizer.requireConfirmResponseMatchesHandshake(request, handshakeResponse, envelope)
        } catch (e: Exception) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE, cause = e)
        }
        verifyCanonicalResponse(
            envelope,
            BridgeResponsePayload.Confirm,
            BridgeResponseEcho.None,
            serverPublicKeyDer,
        )
    }

    /**
     * 验证确认握手错误信封（仍必须由服务端签名；完整上下文可返回，空上下文 form-2 验签后统一
     * 抛 `INVALID_RESPONSE` + `unboundResponse = true`，不得使用其 status）。
     *
     * @param request 本方握手请求。
     * @param handshakeResponse 本方已校验的服务端握手响应。
     * @param envelope 确认错误信封（status 非 OK）。
     * @param serverPublicKeyDer 服务端身份公钥 SPKI DER。
     * @throws MonicaBridgeException 校验失败时抛出。
     */
    fun verifyConfirmError(
        request: HandshakeRequest,
        handshakeResponse: HandshakeResponse,
        envelope: SignedEnvelope,
        serverPublicKeyDer: ByteArray,
    ) {
        requireFreshEnvelope(envelope)
        if (envelope.status == MonicaBridgeContract.STATUS_OK) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
        }
        val payload = BridgeResponsePayload.Error(envelope.status)
        val matches = runCatching {
            BridgeCanonicalizer.requireConfirmResponseMatchesHandshake(request, handshakeResponse, envelope)
        }.isSuccess
        if (matches) {
            verifyCanonicalResponse(envelope, payload, BridgeResponseEcho.None, serverPublicKeyDer)
            return
        }
        if (isUnparseableErrorEnvelope(envelope)) {
            verifyCanonicalResponse(envelope, payload, BridgeResponseEcho.None, serverPublicKeyDer)
            throw MonicaBridgeException(
                MonicaBridgeError.INVALID_RESPONSE,
                status = envelope.status,
                unboundResponse = true,
            )
        }
        throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE)
    }

    /**
     * 返回本应用身份公钥指纹（用于本地配对记录/设置展示）。
     *
     * @return 64 位小写十六进制指纹。
     */
    fun clientIdentityFingerprintHex(): String = identity.publicKeyFingerprintHex()

    /** 校验响应签发时间在允许时钟偏差内；否则按过期 fail-closed。 */
    private fun requireFreshEnvelope(envelope: SignedEnvelope) {
        val issuedAt = envelope.issuedAt
        val now = nowMs()
        if (issuedAt <= 0L || abs(now - issuedAt) > MonicaBridgeContract.CLOCK_SKEW_TOLERANCE_MS) {
            throw MonicaBridgeException(MonicaBridgeError.EXPIRED)
        }
    }

    /** 计算响应 canonical 并用服务端身份公钥验签。 */
    private fun verifyCanonicalResponse(
        envelope: SignedEnvelope,
        payload: BridgeResponsePayload,
        echo: BridgeResponseEcho,
        serverPublicKeyDer: ByteArray,
    ) {
        val canonical = try {
            BridgeCanonicalizer.canonicalResponse(envelope, payload, echo, caller, server)
        } catch (e: Exception) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_RESPONSE, cause = e)
        }
        val signature: ByteArray? = envelope.serverSignature
        if (signature == null ||
            !MonicaBridgeIdentity.verify(canonical, signature, serverPublicKeyDer)
        ) {
            throw MonicaBridgeException(MonicaBridgeError.INVALID_SIGNATURE)
        }
    }

    /** 判断错误信封是否为“完全不可解析”的空上下文形式。 */
    private fun isUnparseableErrorEnvelope(envelope: SignedEnvelope): Boolean {
        val requestId = envelope.requestId
        val sessionId = envelope.sessionId
        val clientNonce = envelope.clientNonce
        return requestId.isNullOrEmpty() &&
            sessionId.isNullOrEmpty() &&
            envelope.scopeMask == 0 &&
            (clientNonce == null || clientNonce.isEmpty())
    }
}
