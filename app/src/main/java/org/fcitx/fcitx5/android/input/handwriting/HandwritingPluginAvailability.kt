/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.handwriting

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import org.fcitx.fcitx5.android.common.handwriting.HandwritingProtocol

/**
 * 主应用 UI/Controller 层看到的插件 provider 可用性。
 *
 * `lib/common` 的 [org.fcitx.fcitx5.android.common.handwriting.HandwritingModelState] 未区分
 * “插件未安装”和“模式/设备不支持”；应用层通过 [HandwritingPluginAvailabilityProvider] 补充
 * 探测，避免无插件时把 `HandwritingModelState.UNSUPPORTED` 误显示成“不支持设备”。
 * 探测只做 PackageManager intent 查询与包名/导出/permission 声明匹配；完整签名与握手校验仍由
 * provider 客户端/后端负责，探测失败或误判为 AVAILABLE 时由后端错误兜底为不可用提示。
 */
enum class HandwritingPluginAvailability {
    /** 已安装且 service 的包名/导出/permission 声明匹配（签名与握手由后端校验）。 */
    AVAILABLE,

    /** 未找到 provider service（未安装或未启用插件）。 */
    MISSING,

    /** 找到 service 但包名/exported/permission 声明不匹配。 */
    INCOMPATIBLE,

    /** 探测失败（由后端错误兜底）。 */
    UNKNOWN,
}

/**
 * 计算与 [applicationId] 配对的目标插件包名（与 provider 客户端一致：debug 主应用配对 `.debug` 插件）。
 *
 * @param applicationId 主应用 applicationId（debug 构建带 `.debug` 后缀）。
 * @return 期望的插件包名。
 */
internal fun expectedHandwritingPluginPackage(applicationId: String): String =
    if (applicationId.endsWith(".debug")) {
        "${HandwritingProtocol.PLUGIN_PACKAGE_PREFIX}.debug"
    } else {
        HandwritingProtocol.PLUGIN_PACKAGE_PREFIX
    }

/**
 * 判断一个声明了 provider action 的 service 是否符合包名/导出/permission 声明（纯 JVM，可测试）。
 *
 * 签名校验与握手由 provider 客户端负责，探测层只做声明级预判；不匹配时按 INCOMPATIBLE 处理。
 *
 * @param packageName service 所属包名。
 * @param exported service 是否 exported。
 * @param permission service 声明的绑定权限。
 * @param applicationId 主应用 applicationId。
 * @return 声明级可信返回 true。
 */
internal fun isHandwritingPluginDeclarationTrusted(
    packageName: String,
    exported: Boolean,
    permission: String?,
    applicationId: String,
): Boolean = packageName == expectedHandwritingPluginPackage(applicationId) &&
    exported &&
    permission == HandwritingProtocol.pluginPermission(applicationId)

/** 插件 provider 可用性探测接口（纯 JVM 可注入，Android 端由 PackageManager 实现）。 */
fun interface HandwritingPluginAvailabilityProvider {
    /** 返回当前探测结果；实现不应抛异常，异常会被调用方按 [HandwritingPluginAvailability.UNKNOWN] 处理。 */
    fun current(): HandwritingPluginAvailability
}

/**
 * 通过 PackageManager 查询 provider service intent 的探测实现。
 *
 * 只读查询主应用自己的 provider action（`HandwritingProtocol.serviceAction(context.packageName)`），
 * 不绑定服务、不启动插件、不发网络请求；真正的连接与握手仍由 provider 客户端负责。
 *
 * @param context 用于获取 packageManager 与 applicationId 的上下文。
 */
class PackageManagerHandwritingPluginProbe(
    context: Context,
) : HandwritingPluginAvailabilityProvider {

    private val appContext = context.applicationContext ?: context

    @Suppress("DEPRECATION")
    override fun current(): HandwritingPluginAvailability {
        return try {
            val packageManager = appContext.packageManager
            val action = HandwritingProtocol.serviceAction(appContext.packageName)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.queryIntentServices(
                    Intent(action),
                    PackageManager.ResolveInfoFlags.of(0),
                )
            } else {
                packageManager.queryIntentServices(Intent(action), 0)
            }
            val services = resolved.mapNotNull { info -> info.serviceInfo }
            if (services.isEmpty()) {
                HandwritingPluginAvailability.MISSING
            } else {
                val trusted = services.any { info ->
                    isHandwritingPluginDeclarationTrusted(
                        packageName = info.packageName,
                        exported = info.exported,
                        permission = info.permission,
                        applicationId = appContext.packageName,
                    )
                }
                if (trusted) {
                    HandwritingPluginAvailability.AVAILABLE
                } else {
                    HandwritingPluginAvailability.INCOMPATIBLE
                }
            }
        } catch (t: Throwable) {
            HandwritingPluginAvailability.UNKNOWN
        }
    }
}
