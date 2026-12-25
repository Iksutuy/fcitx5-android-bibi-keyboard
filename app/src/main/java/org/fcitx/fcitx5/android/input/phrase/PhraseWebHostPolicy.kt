/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.phrase

/**
 * 浏览器/WebView 宿主的保守判定策略（纯 JVM，无状态、可单测）。
 *
 * 背景：浏览器/WebView 的密码框可能把 `EditorInfo.inputType` 上报为普通
 * `TYPE_TEXT_VARIATION_PASSWORD` 并提供正 `fieldId`，仅靠 `inputType` 变体无法区分原生密码框
 * 与 Web 页面；同时浏览器会跨页面复用 `InputConnection`。因此除了 `WEB_EDIT_TEXT`/
 * `WEB_PASSWORD` 变体判定外，还按宿主包名做保守拒绝：
 * - 已知主流浏览器包名（Chrome/Firefox/Edge/Opera/Brave/Samsung/UC/QQ/百度/Via/Kiwi/Yandex/
 *   DuckDuckGo/Tor/Bromite/Cromite 等）与 WebView provider 包名；
 * - 包名中包含 `browser`/`webview`，或包名分段为 `browser`/`webview`/`chrome`/`chromium`/
 *   `firefox`/`fenix` 的保守启发式；
 * - `org.chromium.` 前缀（Chromium/WebView 系）。
 *
 * 误判只会把 secret 从自动填充降级为用户显式确认，不会阻止普通明文短语，也不会放宽安全边界；
 * 因此宁可误拒。普通密码应用（包名不含上述特征）不受影响。
 *
 * 局限：任意应用内嵌 WebView 若仍上报普通密码变体且宿主包名无 Web 特征，`EditorInfo` 本身没有
 * 可靠的 WebView 来源标志，无法仅靠包名识别；标准 WebView 的 `WEB_EDIT_TEXT`/`WEB_PASSWORD`
 * 变体由 `PhraseEditorKey.isWebField` 覆盖。此边界记录到真机/安全验收。
 */
object PhraseWebHostPolicy {

    /** 已知浏览器与 WebView provider 包名（小写；保守拒绝 secret 自动填充）。 */
    private val KNOWN_WEB_HOST_PACKAGES: Set<String> = setOf(
        // Chrome / Chromium
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
        "org.chromium.chrome",
        // AOSP / legacy browser
        "com.android.browser",
        "com.google.android.browser",
        // Firefox family
        "org.mozilla.firefox",
        "org.mozilla.firefox_beta",
        "org.mozilla.fenix",
        "org.mozilla.fenix.debug",
        "org.mozilla.focus",
        "org.mozilla.klar",
        "org.mozilla.fennec_fdroid",
        "us.spotco.fennec_dos",
        "io.github.forkmaintainers.iceraven",
        // Edge
        "com.microsoft.emmx",
        "com.microsoft.emmx.beta",
        "com.microsoft.emmx.dev",
        "com.microsoft.emmx.canary",
        // Brave
        "com.brave.browser",
        "com.brave.browser_beta",
        "com.brave.browser_nightly",
        // Opera
        "com.opera.browser",
        "com.opera.browser.beta",
        "com.opera.mini.native",
        "com.opera.mini.native.beta",
        // DuckDuckGo / Samsung / Yandex / Ecosia / Vivaldi
        "com.duckduckgo.mobile.android",
        "com.sec.android.app.sbrowser",
        "com.sec.android.app.sbrowser.beta",
        "com.yandex.browser",
        "com.yandex.browser.beta",
        "com.ecosia.android",
        "com.vivaldi.browser",
        "com.vivaldi.browser.snapshot",
        // 国内浏览器
        "com.uc.browser",
        "com.ucmobile",
        "com.ucmobile.intl",
        "com.tencent.mtt",
        "com.tencent.mtt.hd",
        "com.tencent.mtt.intl",
        "com.baidu.searchbox",
        "com.baidu.searchbox.lite",
        // 轻量/隐私/其他浏览器
        "mark.via",
        "mark.via.gp",
        "com.kiwibrowser.browser",
        "org.torproject.torbrowser",
        "org.torproject.torbrowser_alpha",
        "org.bromite.bromite",
        "org.cromite.cromite",
        "com.aloha.browser",
        "com.cloudmosa.puffin",
        "com.cloudmosa.puffinfree",
        "mobi.mgeek.tunnybrowser",
        "com.mx.browser",
        "com.ghostery.android.browser",
        "com.qwant.liberty",
        "com.waterfox.mobile",
        // WebView provider 包名
        "com.google.android.webview",
        "com.google.android.webview.dev",
        "com.google.android.webview.beta",
        "com.google.android.webview.canary",
        "com.android.webview",
    )

    /** 包名分段中的浏览器/WebView 关键词（保守启发式）。 */
    private val WEB_NAME_SEGMENTS: Set<String> = setOf(
        "browser",
        "webview",
        "chrome",
        "chromium",
        "firefox",
        "fenix",
    )

    /**
     * 判断宿主包名是否应视为浏览器/WebView 来源。
     *
     * @param packageName 宿主应用包名；空串返回 false（由 `isFillable` 另行拒绝）。
     * @return 已知浏览器/WebView 包名、含 `browser`/`webview` 名称、Chromium 前缀或包名分段命中
     * 浏览器关键词时返回 true。
     */
    fun isWebHostPackage(packageName: String): Boolean {
        val normalized = packageName.trim().lowercase()
        if (normalized.isEmpty()) return false
        if (normalized in KNOWN_WEB_HOST_PACKAGES) return true
        if (normalized.startsWith("org.chromium.")) return true
        if (normalized.contains("browser") || normalized.contains("webview")) return true
        return normalized.split('.').any { it in WEB_NAME_SEGMENTS }
    }
}
