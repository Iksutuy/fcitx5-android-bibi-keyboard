/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.monica

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import dev.monicabridge.api.BridgeCallerIdentity
import dev.monicabridge.api.BridgeServerIdentity
import dev.monicabridge.api.MonicaBridgeContract
import org.fcitx.fcitx5.android.BuildConfig
import java.security.MessageDigest

/**
 * Monica 密码桥构建期信任配置。
 *
 * - debug 构建只允许本地已知调试证书（[DEBUG_CERT_SHA256]），不读取 release pin；
 * - release 构建必须显式配置 `MONICA_BRIDGE_RELEASE_CERT_SHA256`（Gradle 属性
 *   `monicaBridgeReleaseCertSha256` 或同名环境变量）；缺失/非法时为 null，策略 fail-closed；
 * - 不提供自动 TOFU/首次信任回退。
 *
 * @property debug 当前是否为 debug 构建。
 * @property releasePin release 构建配置的证书 SHA-256 文本；未配置为 null/空串。
 */
data class MonicaBridgeTrustConfig(
    val debug: Boolean,
    val releasePin: String?,
) {
    /**
     * 返回当前构建生效的证书 pin 文本；debug 固定调试证书，release 仅接受合法 SHA-256。
     *
     * @return 证书指纹文本；未配置或非法时为 null。
     */
    fun effectivePinHex(): String? {
        if (debug) return DEBUG_CERT_SHA256
        val raw = releasePin?.trim().orEmpty()
        if (raw.isEmpty()) return null
        return raw.takeIf { MonicaBridgeHex.parseSha256(it) != null }
    }

    companion object {
        /** 本地已知 Fcitx debug 证书 SHA-256（仅 debug 构建允许，不用于 release pin）。 */
        const val DEBUG_CERT_SHA256: String =
            "B9:5C:B7:FF:A8:90:D7:7B:9A:18:84:9F:30:08:CC:DA:" +
                "5C:7D:76:E7:31:95:1C:4F:A4:9D:00:3D:F7:1D:3D:09"

        /**
         * 从 `BuildConfig` 读取当前构建的信任配置。
         *
         * @return 构建配置。
         */
        fun fromBuild(): MonicaBridgeTrustConfig = MonicaBridgeTrustConfig(
            debug = BuildConfig.DEBUG,
            releasePin = BuildConfig.MONICA_BRIDGE_RELEASE_CERT_SHA256,
        )
    }
}

/**
 * 安装包/服务事实（由 `PackageManager` 读取，或测试注入），供纯策略判定使用。
 *
 * @property packageName 事实对应的包名。
 * @property signerSha256 当前签名者证书 DER 的 SHA-256 列表；空列表=无签名者。
 * @property servicePresent 是否存在导出的密码桥服务组件。
 * @property serviceExported 服务组件是否 `exported=true`。
 * @property servicePackageName 服务组件声明的包名；缺失为 null。
 */
data class InstalledMonicaFacts(
    val packageName: String,
    val signerSha256: List<ByteArray>,
    val servicePresent: Boolean,
    val serviceExported: Boolean,
    val servicePackageName: String?,
)

/**
 * 信任判定结果（供 UI/客户端复用，不包含密码）。
 *
 * @property trusted 包名、签名 pin 与服务归属全部通过时为 true。
 * @property error 未通过时的稳定错误码；通过为 null。
 * @property debugBuild 当前是否 debug 构建。
 * @property pinConfigured 当前构建是否配置了合法 pin。
 * @property expectedSignerSha256 期望签名证书摘要；未配置为 null。
 * @property installedSignerSha256 已安装包唯一签名者摘要；缺失/多签名者为 null。
 * @property installedSignerCount 已安装包当前签名者数量。
 * @property packageInstalled 包是否安装且包名匹配期望。
 * @property bridgeServicePresent 是否发现服务组件。
 * @property bridgeServiceExported 服务是否导出。
 * @property serviceOwnedByPackage 服务组件是否声明属于期望包。
 * @property packageName 期望包名。
 */
data class MonicaBridgeTrustState(
    val trusted: Boolean,
    val error: MonicaBridgeError?,
    val debugBuild: Boolean,
    val pinConfigured: Boolean,
    val expectedSignerSha256: ByteArray?,
    val installedSignerSha256: ByteArray?,
    val installedSignerCount: Int,
    val packageInstalled: Boolean,
    val bridgeServicePresent: Boolean,
    val bridgeServiceExported: Boolean,
    val serviceOwnedByPackage: Boolean,
    val packageName: String,
) {
    /** 期望签名证书的冒号大写指纹；未配置为 null。 */
    val expectedSignerFingerprint: String?
        get() = expectedSignerSha256?.let { MonicaBridgeHex.formatSha256(it) }

    /** 已安装包签名证书的冒号大写指纹；无法读取为 null。 */
    val installedSignerFingerprint: String?
        get() = installedSignerSha256?.takeIf { it.size == MonicaBridgeContract.CERT_SHA256_BYTES }
            ?.let { MonicaBridgeHex.formatSha256(it) }
}

/**
 * 纯 JVM 的 Monica 信任策略（不访问 Android API，可单测）。
 *
 * 判定顺序：pin 配置 → 包安装 → 单签名者精确匹配 → 服务存在/导出/归属。任何一步失败返回
 * 对应错误码，绝不自动信任（无 TOFU）。
 *
 * @param config 构建期信任配置。
 */
class MonicaBridgeTrustPolicy(private val config: MonicaBridgeTrustConfig) {

    /**
     * 读取期望签名摘要（32 字节防御性副本）。
     *
     * @return 期望摘要；未配置/非法 pin 时为 null。
     */
    fun expectedSignerSha256(): ByteArray? =
        MonicaBridgeHex.parseSha256(config.effectivePinHex())?.copyOf()

    /**
     * 对安装事实做完整信任判定。
     *
     * @param facts 已安装包与服务事实；未安装传 null。
     * @return 信任状态（`trusted=true` 时才允许绑定）。
     */
    fun evaluate(facts: InstalledMonicaFacts?): MonicaBridgeTrustState {
        val expected = expectedSignerSha256()
        val packageName = MonicaBridgeTrust.MONICA_PACKAGE
        val debugBuild = config.debug
        val pinConfigured = expected != null
        if (expected == null) {
            return MonicaBridgeTrustState(
                trusted = false,
                error = MonicaBridgeError.PIN_NOT_CONFIGURED,
                debugBuild = debugBuild,
                pinConfigured = false,
                expectedSignerSha256 = null,
                installedSignerSha256 = facts?.signerSha256?.singleOrNull()?.copyOf(),
                installedSignerCount = facts?.signerSha256?.size ?: 0,
                packageInstalled = facts != null && facts.packageName == packageName,
                bridgeServicePresent = facts?.servicePresent ?: false,
                bridgeServiceExported = facts?.serviceExported ?: false,
                serviceOwnedByPackage = facts?.servicePackageName == packageName,
                packageName = packageName,
            )
        }
        if (facts == null || facts.packageName != packageName) {
            return MonicaBridgeTrustState(
                trusted = false,
                error = MonicaBridgeError.NOT_INSTALLED,
                debugBuild = debugBuild,
                pinConfigured = true,
                expectedSignerSha256 = expected,
                installedSignerSha256 = null,
                installedSignerCount = 0,
                packageInstalled = false,
                bridgeServicePresent = false,
                bridgeServiceExported = false,
                serviceOwnedByPackage = false,
                packageName = packageName,
            )
        }
        val singleSigner = facts.signerSha256.singleOrNull()
        val signerMatches = singleSigner != null &&
            singleSigner.size == MonicaBridgeContract.CERT_SHA256_BYTES &&
            singleSigner.contentEquals(expected)
        val serviceOwned = facts.servicePackageName == packageName
        val base = MonicaBridgeTrustState(
            trusted = false,
            error = null,
            debugBuild = debugBuild,
            pinConfigured = true,
            expectedSignerSha256 = expected,
            installedSignerSha256 = singleSigner?.copyOf(),
            installedSignerCount = facts.signerSha256.size,
            packageInstalled = true,
            bridgeServicePresent = facts.servicePresent,
            bridgeServiceExported = facts.serviceExported,
            serviceOwnedByPackage = serviceOwned,
            packageName = packageName,
        )
        if (!signerMatches) {
            return base.copy(error = MonicaBridgeError.SIGNER_MISMATCH)
        }
        if (!facts.servicePresent) {
            return base.copy(error = MonicaBridgeError.OFFICIAL_WITHOUT_BRIDGE)
        }
        if (!facts.serviceExported || !serviceOwned) {
            return base.copy(error = MonicaBridgeError.SERVICE_UNTRUSTED)
        }
        return base.copy(trusted = true, error = null)
    }
}

/**
 * 授权入口描述符的纯校验策略（不访问 Android）。
 *
 * 三个字段必须精确等于协议冻结值：action=`ACTION_AUTHORIZE`、componentPackage=已 pin 的
 * 服务端包名、componentClass=`AUTH_ACTIVITY_CLASS`。
 */
object MonicaBridgeAuthIntentPolicy {

    /**
     * 校验授权入口字段是否合法。
     *
     * @param action 授权页 action。
     * @param componentPackage 授权 Activity 包名。
     * @param componentClass 授权 Activity 全限定类名。
     * @param expectedPackage 已 pin 的服务端包名。
     * @return 全部精确匹配时返回 true。
     */
    fun isValid(
        action: String?,
        componentPackage: String?,
        componentClass: String?,
        expectedPackage: String?,
    ): Boolean = action == MonicaBridgeContract.ACTION_AUTHORIZE &&
        componentPackage == expectedPackage &&
        componentClass == MonicaBridgeContract.AUTH_ACTIVITY_CLASS
}

/** 读取安装包签名摘要的 API 分支。 */
internal enum class SignerApi {
    /** API 28+：`PackageManager.GET_SIGNING_CERTIFICATES` / `apkContentsSigners`。 */
    SIGNING_CERTIFICATES,

    /** API 23–27：`PackageManager.GET_SIGNATURES` 回退。 */
    SIGNATURES,
}

/**
 * 根据 API 级别选择签名读取方式（纯函数）。
 *
 * @param apiLevel `Build.VERSION.SDK_INT`。
 * @return API 28+ 用签名证书集，23–27 用旧签名数组。
 */
internal fun signerApiFor(apiLevel: Int): SignerApi =
    if (apiLevel >= Build.VERSION_CODES.P) SignerApi.SIGNING_CERTIFICATES else SignerApi.SIGNATURES

/**
 * 根据 API 级别选择签名摘要列表（纯函数，便于单测回退逻辑）。
 *
 * @param apiLevel API 级别。
 * @param modern API 28+ 读取结果。
 * @param legacy API 23–27 读取结果。
 * @return 被选中的摘要列表；对应读取失败时为 null。
 */
internal fun selectSignerDigests(
    apiLevel: Int,
    modern: List<ByteArray>?,
    legacy: List<ByteArray>?,
): List<ByteArray>? = if (signerApiFor(apiLevel) == SignerApi.SIGNING_CERTIFICATES) modern else legacy

/**
 * Fcitx 端 Monica 信任与 Android 读取入口。
 *
 * 只绑定 `ComponentName("takagi.ru.monica", "takagi.ru.monica.imebridge.MonicaImeBridgeService")`；
 * 读取包签名时 API 28+ 使用 `GET_SIGNING_CERTIFICATES` 的 `apkContentsSigners`，API 23–27 回退
 * `GET_SIGNATURES`；两者都拒绝空/多签名者与历史证书。不记录日志、不访问网络。
 */
object MonicaBridgeTrust {

    /** 期望的 Monica fork 包名（与协议白名单一致）。 */
    const val MONICA_PACKAGE: String = "takagi.ru.monica"

    /** 期望的密码桥服务类名（Task 8 冻结实现；与协议契约一致）。 */
    const val SERVICE_CLASS: String = "takagi.ru.monica.imebridge.MonicaImeBridgeService"

    /**
     * 读取当前构建的信任策略。
     *
     * @return 信任策略实例。
     */
    fun policy(): MonicaBridgeTrustPolicy = MonicaBridgeTrustPolicy(MonicaBridgeTrustConfig.fromBuild())

    /**
     * 返回唯一允许绑定的服务组件。
     *
     * @return 显式 `ComponentName`。
     */
    fun serviceComponent(): ComponentName = ComponentName(MONICA_PACKAGE, SERVICE_CLASS)

    /**
     * 读取已安装包与桥服务事实；包不存在或不可见时返回 null。
     *
     * @param context 任意 Context。
     * @return 安装事实或 null。
     */
    fun readInstalledFacts(context: Context): InstalledMonicaFacts? {
        val appContext = context.applicationContext ?: context
        val packageManager = appContext.packageManager
        val signers = readSignerDigests(packageManager, MONICA_PACKAGE) ?: return null
        val (present, exported, servicePackage) = readServiceFacts(packageManager)
        return InstalledMonicaFacts(
            packageName = MONICA_PACKAGE,
            signerSha256 = signers,
            servicePresent = present,
            serviceExported = exported,
            servicePackageName = servicePackage,
        )
    }

    /**
     * 对当前安装状态做信任判定（读取 PackageManager 后应用策略）。
     *
     * @param context 任意 Context。
     * @return 信任状态。
     */
    fun inspect(context: Context): MonicaBridgeTrustState =
        policy().evaluate(readInstalledFacts(context))

    /**
     * 读取本应用调用方静态身份（uid/包名/签名证书摘要）。
     *
     * @param context 任意 Context。
     * @return 身份；无法读取本应用签名时返回 null。
     */
    fun readOwnCallerIdentity(context: Context): BridgeCallerIdentity? {
        val appContext = context.applicationContext ?: context
        val packageManager = appContext.packageManager
        val digest = readSignerDigests(packageManager, appContext.packageName)?.singleOrNull()
            ?: return null
        return try {
            BridgeCallerIdentity(Process.myUid(), appContext.packageName, digest)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /**
     * 校验授权入口是否可安全启动。
     *
     * 校验：描述符字段精确匹配、token 形状/未过期、当前包信任校验通过、授权 Activity 可解析且
     * 导出。任何失败返回 false，调用方不得启动授权页。
     *
     * @param context 任意 Context。
     * @param authorization 由已签名 `AuthResult` 构造的授权描述符。
     * @param nowMs 当前 epoch 毫秒。
     * @return 可启动返回 true。
     */
    fun validateAuthIntent(
        context: Context,
        authorization: MonicaBridgeAuthorization,
        nowMs: Long,
    ): Boolean {
        if (!MonicaBridgeAuthIntentPolicy.isValid(
                authorization.action,
                authorization.componentPackage,
                authorization.componentClass,
                MONICA_PACKAGE,
            )
        ) {
            return false
        }
        if (authorization.expiresAtMs <= nowMs) return false
        if (!MonicaBridgeContract.isAuthToken(authorization.authToken)) return false
        val state = inspect(context)
        if (!state.trusted) return false
        val appContext = context.applicationContext ?: context
        val component = ComponentName(authorization.componentPackage, authorization.componentClass)
        val intent = Intent(authorization.action).setComponent(component)
        return try {
            val resolved = appContext.packageManager.resolveActivity(intent, 0)
                ?: return false
            val activityInfo = resolved.activityInfo ?: return false
            activityInfo.exported && activityInfo.packageName == MONICA_PACKAGE
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 构造显式指向 Monica 授权页的 Intent；校验失败返回 null。
     *
     * authToken 通过协议规定的 `EXTRA_AUTH_TOKEN` 传给 Monica 授权页（一次性 token，不是密码），
     * 不附带其他 extras；调用方不得自行构造隐式 Intent。
     *
     * @param context 任意 Context。
     * @param authorization 由已签名 `AuthResult` 构造的授权描述符。
     * @param nowMs 当前 epoch 毫秒。
     * @return 显式授权 Intent；校验失败为 null。
     */
    fun buildAuthIntent(
        context: Context,
        authorization: MonicaBridgeAuthorization,
        nowMs: Long = System.currentTimeMillis(),
    ): Intent? {
        if (!validateAuthIntent(context, authorization, nowMs)) return null
        return Intent(authorization.action).apply {
            setComponent(ComponentName(authorization.componentPackage, authorization.componentClass))
            putExtra(MonicaBridgeContract.EXTRA_AUTH_TOKEN, authorization.authToken)
        }
    }

    /**
     * 读取指定包当前签名者证书摘要列表。
     *
     * @param packageManager 系统 PackageManager。
     * @param packageName 目标包名。
     * @return 摘要列表；包不存在/不可见时为 null；安装包存在但无签名者时为空列表。
     */
    @Suppress("DEPRECATION")
    private fun readSignerDigests(
        packageManager: PackageManager,
        packageName: String,
    ): List<ByteArray>? {
        val packageInfo = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
            }
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        } catch (_: SecurityException) {
            return null
        }
        val modern: List<ByteArray>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.signingInfo?.apkContentsSigners?.map { sha256(it.toByteArray()) } ?: emptyList()
        } else {
            null
        }
        val legacy: List<ByteArray>? = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            packageInfo.signatures?.map { sha256(it.toByteArray()) } ?: emptyList()
        } else {
            null
        }
        return selectSignerDigests(Build.VERSION.SDK_INT, modern, legacy)
    }

    /** 读取显式桥服务组件的事实（是否存在、是否导出、归属包）。 */
    private fun readServiceFacts(
        packageManager: PackageManager,
    ): Triple<Boolean, Boolean, String?> {
        return try {
            @Suppress("DEPRECATION")
            val serviceInfo = packageManager.getServiceInfo(serviceComponent(), 0)
            Triple(true, serviceInfo.exported, serviceInfo.packageName)
        } catch (_: PackageManager.NameNotFoundException) {
            Triple(false, false, null)
        } catch (_: SecurityException) {
            Triple(false, false, null)
        }
    }

    /** 计算证书 DER 的 SHA-256 摘要（每次新建 MessageDigest，线程安全）。 */
    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)
}
