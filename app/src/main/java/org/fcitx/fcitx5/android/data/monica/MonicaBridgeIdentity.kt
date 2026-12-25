/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.monica

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.monicabridge.api.MonicaBridgeContract
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec

/**
 * 客户端运行时身份密钥的最小接口（测试可注入软件密钥，生产为 Android Keystore）。
 *
 * 安全前提：私钥不可导出；仅暴露 X.509 SPKI 公钥 DER 与签名操作。
 */
interface MonicaBridgeIdentityKey {
    /** X.509 SubjectPublicKeyInfo DER 公钥副本。 */
    val publicKeyDer: ByteArray

    /**
     * 使用 `SHA256withECDSA` 对任意字节签名（DER 输出）。
     *
     * @param data 待签名 canonical 字节。
     * @return DER 编码签名。
     */
    fun sign(data: ByteArray): ByteArray
}

/**
 * 身份密钥存储接口；负责按 alias 获取或首次生成不可导出身份密钥。
 */
interface MonicaBridgeIdentityKeyStore {
    /**
     * 获取或创建 alias 对应的身份密钥。
     *
     * @param alias 协议固定的 Keystore alias。
     * @return 身份密钥适配器。
     * @throws Exception 密钥生成/读取失败时抛出（调用方映射为
     *   [MonicaBridgeError.IDENTITY_UNAVAILABLE]）。
     */
    fun getOrCreate(alias: String): MonicaBridgeIdentityKey
}

/**
 * Fcitx 端每安装 ECDSA P-256 身份密钥（alias `monica_bridge_client_identity_v1`）。
 *
 * 安全边界：
 * - 密钥由 Android Keystore 生成/持有，私钥不可导出、不进入备份/SharedPreferences；
 * - 只用于握手与函数级请求签名；不打印私钥/公钥/签名；
 * - 验签只接受 P-256 公钥与长度合规的 DER 签名，失败返回 false（fail-closed）；
 * - 线程安全：密钥懒加载一次；每次签名新建 `Signature` 实例。
 *
 * @param keyStore 密钥存储实现；生产默认 Android Keystore，单测可注入软件实现。
 * @param alias Keystore alias；协议固定为
 *   [MonicaBridgeContract.CLIENT_IDENTITY_KEY_ALIAS]。
 */
class MonicaBridgeIdentity(
    private val keyStore: MonicaBridgeIdentityKeyStore = AndroidMonicaBridgeIdentityKeyStore(),
    private val alias: String = MonicaBridgeContract.CLIENT_IDENTITY_KEY_ALIAS,
) {
    /** 懒加载身份密钥；失败时映射为稳定错误码，不静默重建已有密钥。 */
    private val key: MonicaBridgeIdentityKey by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        try {
            keyStore.getOrCreate(alias)
        } catch (e: MonicaBridgeException) {
            throw e
        } catch (e: Exception) {
            throw MonicaBridgeException(MonicaBridgeError.IDENTITY_UNAVAILABLE, cause = e)
        }
    }

    /** X.509 SPKI 公钥 DER 的防御性副本。 */
    val publicKeyDer: ByteArray
        get() = key.publicKeyDer.copyOf()

    /**
     * 对 canonical 字节执行 `SHA256withECDSA` 签名。
     *
     * @param data 待签名字节。
     * @return DER 编码签名。
     * @throws MonicaBridgeException Keystore 不可用/签名失败时抛
     *   [MonicaBridgeError.IDENTITY_UNAVAILABLE]。
     */
    fun sign(data: ByteArray): ByteArray {
        val signature = try {
            key.sign(data)
        } catch (e: MonicaBridgeException) {
            throw e
        } catch (e: Exception) {
            throw MonicaBridgeException(MonicaBridgeError.IDENTITY_UNAVAILABLE, cause = e)
        }
        if (signature.isEmpty() || signature.size > MonicaBridgeContract.MAX_SIGNATURE_BYTES) {
            throw MonicaBridgeException(MonicaBridgeError.IDENTITY_UNAVAILABLE)
        }
        return signature
    }

    /**
     * 计算身份公钥 SHA-256 指纹（公钥 DER 的小写十六进制，长度 64）。
     *
     * @return 指纹文本；用于本地配对记录与设置页展示，不用于协议 canonical。
     */
    fun publicKeyFingerprintHex(): String = fingerprintHex(publicKeyDer)

    companion object {
        /** Android Keystore 提供者名。 */
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"

        /**
         * 判断公钥是否为 P-256 EC 公钥。
         *
         * @param publicKey 待检查公钥。
         * @return 曲线字段/阶均为 256 位且 cofactor 为 1 时返回 true。
         */
        fun isP256PublicKey(publicKey: PublicKey): Boolean {
            if (publicKey !is ECPublicKey) return false
            val params = publicKey.params
            val expected = try {
                AlgorithmParameters.getInstance("EC").run {
                    init(ECGenParameterSpec("secp256r1"))
                    getParameterSpec(ECParameterSpec::class.java)
                }
            } catch (_: Exception) {
                return false
            }
            val field = params.curve.field
            val expectedField = expected.curve.field
            if (field !is ECFieldFp || expectedField !is ECFieldFp) return false
            return field.p == expectedField.p &&
                params.curve.a == expected.curve.a &&
                params.curve.b == expected.curve.b &&
                params.generator.affineX == expected.generator.affineX &&
                params.generator.affineY == expected.generator.affineY &&
                params.order == expected.order &&
                params.cofactor == expected.cofactor
        }

        /**
         * 验证 `SHA256withECDSA` DER 签名。
         *
         * @param data 被签名的 canonical 字节。
         * @param signature DER 签名。
         * @param publicKeyDer X.509 SPKI DER 公钥。
         * @return 验签通过返回 true；任何格式/曲线/验签失败返回 false。
         */
        fun verify(data: ByteArray, signature: ByteArray, publicKeyDer: ByteArray): Boolean {
            if (signature.isEmpty() || signature.size > MonicaBridgeContract.MAX_SIGNATURE_BYTES) {
                return false
            }
            if (publicKeyDer.isEmpty() || publicKeyDer.size > MonicaBridgeContract.MAX_PUBLIC_KEY_BYTES) {
                return false
            }
            val publicKey = try {
                KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicKeyDer))
            } catch (_: Exception) {
                return false
            }
            if (!isP256PublicKey(publicKey)) return false
            return try {
                Signature.getInstance(MonicaBridgeContract.SIGNATURE_ALGORITHM).run {
                    initVerify(publicKey)
                    update(data)
                    verify(signature)
                }
            } catch (_: Exception) {
                false
            }
        }

        /**
         * 计算公钥 DER 的 SHA-256 小写十六进制指纹。
         *
         * @param publicKeyDer X.509 SPKI DER 公钥。
         * @return 64 位小写十六进制文本。
         */
        fun fingerprintHex(publicKeyDer: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(publicKeyDer)
            return MonicaBridgeHex.toLowerHex(digest)
        }
    }
}

/**
 * 使用 Android Keystore 的生产身份密钥存储。
 *
 * alias 已存在但密钥/证书缺失或非 P-256 时 fail-closed（抛出异常，不删除/重建密钥，避免静默
 * 改变配对身份）。密钥生成参数：EC P-256、`SHA256withECDSA`、`PURPOSE_SIGN|VERIFY`、不需要每次
 * 用户认证、不可导出，不写入备份。
 */
class AndroidMonicaBridgeIdentityKeyStore : MonicaBridgeIdentityKeyStore {

    /** Keystore 提供者名。 */
    private val provider = "AndroidKeyStore"

    /**
     * 获取或首次生成 Keystore 身份密钥。
     *
     * @param alias 协议固定 alias。
     * @return 身份密钥适配器。
     * @throws IllegalStateException alias 存在但密钥/证书不完整或曲线不符时抛出。
     */
    override fun getOrCreate(alias: String): MonicaBridgeIdentityKey {
        val keyStore = KeyStore.getInstance(provider)
        keyStore.load(null)
        val existingPrivate = keyStore.getKey(alias, null) as? PrivateKey
        val existingPublic = keyStore.getCertificate(alias)?.publicKey
        if (existingPrivate != null && existingPublic != null) {
            if (!MonicaBridgeIdentity.isP256PublicKey(existingPublic)) {
                throw IllegalStateException("existing identity key is not P-256")
            }
            return AndroidIdentityKey(existingPrivate, existingPublic)
        }
        if (keyStore.containsAlias(alias)) {
            throw IllegalStateException("existing identity alias is incomplete")
        }
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, provider)
        generator.initialize(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
            )
                .setAlgorithmParameterSpec(ECGenParameterSpec(MonicaBridgeContract.ECDSA_CURVE))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(false)
                .build()
        )
        val keyPair = generator.generateKeyPair()
        val privateKey = keyPair.private as? PrivateKey
            ?: throw IllegalStateException("generated identity key is not private")
        if (!MonicaBridgeIdentity.isP256PublicKey(keyPair.public)) {
            throw IllegalStateException("generated identity key is not P-256")
        }
        return AndroidIdentityKey(privateKey, keyPair.public)
    }
}

/**
 * Android Keystore 私钥的签名适配器。
 *
 * 每次签名新建 `Signature` 并同步调用，避免并发使用共享 `Signature` 实例；公钥 DER 返回副本。
 *
 * @property privateKey 不可导出的 Keystore 私钥。
 * @property publicKey Keystore 公钥。
 */
private class AndroidIdentityKey(
    private val privateKey: PrivateKey,
    private val publicKey: PublicKey,
) : MonicaBridgeIdentityKey {

    /** 公钥 SPKI DER 副本。 */
    override val publicKeyDer: ByteArray
        get() = publicKey.encoded.copyOf()

    /**
     * 使用私钥签名。
     *
     * @param data 待签名 canonical 字节。
     * @return DER 签名。
     */
    @Synchronized
    override fun sign(data: ByteArray): ByteArray =
        Signature.getInstance(MonicaBridgeContract.SIGNATURE_ALGORITHM).run {
            initSign(privateKey)
            update(data)
            sign()
        }
}
