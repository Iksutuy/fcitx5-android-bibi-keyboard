/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.monica

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Monica 密码桥的静态接线/隐私回归测试（纯 JVM，不启动 Android）。
 *
 * 校验：Manifest 仅在既有 `<queries>` 增加 `takagi.ru.monica`（无重复 queries、无 INTERNET/
 * QUERY_ALL_PACKAGES/自定义权限）、两个新 Activity 不导出且不进最近任务、备份规则排除配对与设置
 * 偏好、所有 `monica_*` 文案在默认与简体中文资源成对存在且无硬编码文本、Monica 代码不含日志/
 * 网络/剪贴板调用、搜索选择只写 PhraseUiController/PendingPhraseFill、设置与搜索入口已接线。
 *
 * 局限：仅检查源码与 XML 文本，不验证运行时可见性/权限/绑定行为；运行时由云端编译与设备验收覆盖。
 */
class MonicaBridgeWiringTest {

    /** Android 资源命名空间。 */
    private val androidNs = "http://schemas.android.com/apk/res/android"

    /** 从测试工作目录向上查找仓库根目录文件。 */
    private fun repoFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        throw AssertionError("Cannot locate $relativePath from ${System.getProperty("user.dir")}")
    }

    /** 读取仓库内 UTF-8 文本。 */
    private fun repoText(relativePath: String): String = repoFile(relativePath).readText(Charsets.UTF_8)

    /** 解析仓库内 XML（命名空间感知），返回根元素。 */
    private fun parseXml(relativePath: String): Element {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return factory.newDocumentBuilder().parse(repoFile(relativePath)).documentElement
    }

    /** 返回元素下的直接子元素列表（忽略文本/注释节点）。 */
    private fun Element.directChildElements(): List<Element> {
        val result = mutableListOf<Element>()
        for (index in 0 until childNodes.length) {
            val node = childNodes.item(index)
            if (node is Element) result.add(node)
        }
        return result
    }

    /** 返回所有指定标签的后代元素。 */
    private fun Element.descendants(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    /** 读取 `android:` 命名空间属性。 */
    private fun Element.androidAttr(name: String): String = getAttributeNS(androidNs, name)

    /** 解析指定备份节中按 domain 排除的路径集合。 */
    private fun excludedPaths(root: Element, section: String, domain: String): Set<String> {
        val result = mutableSetOf<String>()
        val sections = mutableListOf<Element>()
        if (root.tagName == section) sections.add(root)
        sections.addAll(root.descendants(section))
        for (sectionElement in sections) {
            for (child in sectionElement.directChildElements()) {
                if (child.tagName == "exclude" && child.getAttribute("domain") == domain) {
                    result.add(child.getAttribute("path"))
                }
            }
        }
        return result
    }

    /** 收集 Kotlin 源文件引用的 `monica_*` 字符串名。 */
    private fun referencedStringNames(source: String): Set<String> {
        val result = mutableSetOf<String>()
        val regex = Regex("(?:R\\.string\\.|@string/)(monica_[a-z0-9_]+)")
        regex.findAll(source).forEach { result.add(it.groupValues[1]) }
        return result
    }

    /** 收集资源文件中定义的 `monica_*` 字符串名。 */
    private fun resourceStringNames(relativePath: String): Set<String> {
        val regex = Regex("<string\\s+name=\"(monica_[a-z0-9_]+)\"")
        return regex.findAll(repoText(relativePath)).map { it.groupValues[1] }.toSet()
    }

    @Test
    fun `manifest only adds monica package to existing queries and no new permissions`() {
        val manifest = parseXml("app/src/main/AndroidManifest.xml")
        val permissions = manifest.descendants("uses-permission").map { it.androidAttr("name") }
        assertFalse(permissions.contains("android.permission.INTERNET"))
        assertFalse(permissions.contains("android.permission.QUERY_ALL_PACKAGES"))
        assertFalse(permissions.any { it.contains("MONICA", ignoreCase = true) })

        val queryBlocks = manifest.descendants("queries")
        val queryBlocksWithChildren = queryBlocks.filter { it.directChildElements().isNotEmpty() }
        assertEquals("must not add a second functional <queries> block", 1, queryBlocksWithChildren.size)
        val packages = queryBlocksWithChildren.single().directChildElements()
            .filter { it.tagName == "package" }
            .map { it.androidAttr("name") }
        assertTrue(packages.contains(TEST_SERVER_PACKAGE))
    }

    @Test
    fun `monica activities are private and excluded from recents`() {
        val manifest = parseXml("app/src/main/AndroidManifest.xml")
        val activities = manifest.descendants("activity")
        for (name in listOf(
            ".ui.phrase.MonicaSearchActivity",
            ".ui.phrase.MonicaBridgeAuthHostActivity",
        )) {
            val activity = activities.firstOrNull { it.androidAttr("name") == name }
            assertTrue("missing activity $name", activity != null)
            assertEquals("false", activity!!.androidAttr("exported"))
            assertEquals("true", activity.androidAttr("excludeFromRecents"))
            val label = activity.androidAttr("label")
            assertTrue("$name label must be a string resource: $label", label.startsWith("@string/"))
        }
    }

    @Test
    fun `backup rules exclude monica pairing and settings preferences`() {
        val extraction = parseXml("app/src/main/res/xml/data_extraction_rules.xml")
        val expected = setOf("monica_bridge_pairing.xml", "monica_bridge_settings.xml")
        for (section in listOf("cloud-backup", "device-transfer")) {
            val paths = excludedPaths(extraction, section, "sharedpref")
            for (path in expected) {
                assertTrue("$section/sharedpref must exclude $path, got $paths", path in paths)
            }
        }
        val fullBackup = parseXml("app/src/main/res/xml/full_backup_content.xml")
        val fullPaths = excludedPaths(fullBackup, "full-backup-content", "sharedpref")
        for (path in expected) {
            assertTrue("full-backup-content/sharedpref must exclude $path, got $fullPaths", path in fullPaths)
        }
    }

    @Test
    fun `monica strings exist in default and simplified chinese resources`() {
        val defaultNames = resourceStringNames("app/src/main/res/values/strings.xml")
        val zhNames = resourceStringNames("app/src/main/res/values-zh-rCN/strings.xml")
        assertTrue("monica_* strings missing from default resources", defaultNames.isNotEmpty())
        assertEquals("monica_* default/zh-rCN string sets must match", defaultNames, zhNames)

        val sourceFiles = listOf(
            "app/src/main/java/org/fcitx/fcitx5/android/data/monica/MonicaBridgeTrust.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/data/monica/MonicaBridgeIntegration.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/MonicaBridgeMessages.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/MonicaSearchActivity.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/MonicaBridgeAuthHostActivity.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/MonicaBridgeSettingsFragment.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseSearchActivity.kt",
            "app/src/main/res/layout/activity_monica_search.xml",
            "app/src/main/AndroidManifest.xml",
        )
        for (file in sourceFiles) {
            val referenced = referencedStringNames(repoText(file))
            for (name in referenced) {
                assertTrue("$file references missing default string monica_$name", name in defaultNames)
                assertTrue("$file references missing zh-rCN string monica_$name", name in zhNames)
            }
        }
    }

    @Test
    fun `monica search layout has no hardcoded user visible text`() {
        val layout = repoText("app/src/main/res/layout/activity_monica_search.xml")
        val regex = Regex("android:(?:text|hint|contentDescription)=\"([^\"]*)\"")
        val values = regex.findAll(layout).map { it.groupValues[1] }.toList()
        assertTrue("layout should declare at least one text/hint", values.isNotEmpty())
        for (value in values) {
            assertTrue(
                "hardcoded user-visible text in monica layout: $value",
                value.startsWith("@string/"),
            )
        }
    }

    @Test
    fun `monica production code has no logging network clipboard or secret writes`() {
        val files = listOf(
            "app/src/main/java/org/fcitx/fcitx5/android/data/monica/MonicaBridgeModels.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/data/monica/MonicaBridgeTrust.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/data/monica/MonicaBridgeIdentity.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/data/monica/MonicaBridgePairingStore.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/data/monica/MonicaBridgeSession.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/data/monica/MonicaBridgeSigner.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/data/monica/MonicaBridgeHandshake.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/data/monica/MonicaBridgeClient.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/data/monica/MonicaBridgeIntegration.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/MonicaBridgeMessages.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/MonicaSearchActivity.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/MonicaBridgeAuthHostActivity.kt",
            "app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/MonicaBridgeSettingsFragment.kt",
        )
        val forbidden = listOf(
            "android.util.Log",
            "Timber.",
            "println(",
            "System.out",
            "ClipboardManager",
            "setPrimaryClip",
            "java.net.",
            "HttpURLConnection",
            "OkHttp",
            "Socket(",
        )
        for (file in files) {
            val source = repoText(file)
            for (pattern in forbidden) {
                assertFalse("$file must not contain $pattern", source.contains(pattern))
            }
            assertFalse("$file must not request INTERNET permission", source.contains("INTERNET"))
        }
    }

    @Test
    fun `monica activities are secure and do not pass secrets through intents`() {
        val searchSource = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/MonicaSearchActivity.kt"
        )
        val authHostSource = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/MonicaBridgeAuthHostActivity.kt"
        )
        assertTrue(searchSource.contains("FLAG_SECURE"))
        assertTrue(authHostSource.contains("FLAG_SECURE"))
        assertTrue(searchSource.contains("MonicaBridgeSession.offerPendingSecret"))
        assertTrue(searchSource.contains("PhraseUiController.requestRestore"))
        assertFalse(searchSource.contains("ClipboardManager"))
        assertFalse("search activity must not pass secrets through Intent extras", searchSource.contains("putExtra"))
        assertFalse(authHostSource.contains("getEntrySecret"))
        assertFalse(authHostSource.contains("setContentView"))
    }

    @Test
    fun `monica source gate and fill reuse are wired`() {
        val searchSource = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/PhraseSearchActivity.kt"
        )
        val windowSource = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseWindow.kt"
        )
        val routeSource = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/SettingsRoute.kt"
        )
        val mainSource = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/main/MainFragment.kt"
        )
        val controllerSource = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseSessionController.kt"
        )
        assertTrue(searchSource.contains("MonicaBridgeIntegration.isSourceAvailable"))
        assertTrue(searchSource.contains("MonicaSearchActivity"))
        assertTrue(windowSource.contains("MonicaBridgeSession"))
        assertTrue(windowSource.contains("PhraseFillKind.SECRET"))
        assertTrue(routeSource.contains("MonicaBridge"))
        assertTrue(mainSource.contains("SettingsRoute.MonicaBridge"))
        assertTrue(controllerSource.contains("onSecretsInvalidated"))
    }

    @Test
    fun `bridge api is compiled as an aidl-enabled library module`() {
        val module = repoText("lib/monica-bridge-api/build.gradle.kts")
        assertTrue(module.contains("aidl = true"))
        assertTrue(module.contains("libs/monica-bridge-api/src/main/java"))
        assertTrue(module.contains("libs/monica-bridge-api/src/main/aidl"))
        assertTrue(repoText("app/build.gradle.kts").contains("project(\":lib:monica-bridge-api\")"))
        assertTrue(repoText("settings.gradle.kts").contains("include(\":lib:monica-bridge-api\")"))
    }

    @Test
    fun `monica fill has no current-target fallback and search guards lifecycle races`() {
        val windowSource = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseWindow.kt"
        )
        val monicaFill = windowSource
            .substringAfter("private fun handleMonicaPendingFill()")
            .substringBefore("private fun maybeConsumeRestoredSelection()")
        assertTrue(monicaFill.contains("offerRestoredSelection"))
        assertFalse("monica handoff must not fall back to current target", monicaFill.contains("offerFill"))

        val searchSource = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/phrase/MonicaSearchActivity.kt"
        )
        val onStop = searchSource
            .substringAfter("override fun onStop()")
            .substringBefore("override fun onWindowFocusChanged")
        assertTrue("onStop must reset authInProgress on normal stop", onStop.contains("authInProgress = false"))
        assertTrue(
            "performSearch/startSearch/fetchSecret must guard screenActive/finishing",
            searchSource.contains(
                "if (!screenActive || handedOff || authInProgress || exchanging || fetchingSecret ||"
            ),
        )
        assertTrue(
            "startAuthorization must require active foreground",
            searchSource.contains(
                "if (!screenActive || authInProgress || handedOff || exchanging || isFinishing || isDestroyed)"
            ),
        )
        assertTrue(
            "automatic authorization after auth error must check screenActive",
            searchSource.contains("if (screenActive && !handedOff && !isFinishing && !isDestroyed)"),
        )

        val policySource = repoText(
            "app/src/main/java/org/fcitx/fcitx5/android/input/phrase/PhraseInputPolicies.kt"
        )
        assertTrue(
            "Task 0 gate: automatic panel restore must remain disabled",
            policySource.contains("PHRASE_INPUT_VIEW_RESTORE_ENABLED: Boolean = false"),
        )
    }
}
