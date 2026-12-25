/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android

import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 校验本地常用语数据库的 Android 备份排除规则。
 *
 * 解析 `data_extraction_rules.xml` 与 `full_backup_content.xml`，确认 Room 主库
 * `phrasedb` 及其 WAL/SHM/journal 伴生文件在云备份、设备迁移与旧版全量备份中
 * 均以 `domain="database"` 明确排除。测试只读取 XML，不依赖 Android 运行时。
 */
class PhraseBackupRulesTest {

    /** Room 常用语数据库会生成的主库与伴生文件；四个文件名缺一不可。 */
    private val phraseDatabasePaths = listOf(
        "phrasedb",
        "phrasedb-wal",
        "phrasedb-shm",
        "phrasedb-journal",
    )

    /**
     * 在 Gradle 模块目录或仓库根目录运行测试时定位资源文件。
     *
     * @param relativePath 相对 `app/` 或仓库根目录的 XML 路径。
     * @return 实际存在的配置文件。
     * @throws IllegalStateException 候选位置均不存在时抛出。
     */
    private fun resourceFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("app/$relativePath"),
            File("../$relativePath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Cannot find $relativePath from ${File("").absolutePath}")
    }

    /**
     * 解析 XML 配置文件并返回根元素。
     *
     * @param relativePath 相对 `app/` 或仓库根目录的 XML 路径。
     * @return 文档根元素。
     */
    private fun parseXml(relativePath: String): Element {
        val factory = DocumentBuilderFactory.newInstance()
        val document = factory.newDocumentBuilder().parse(resourceFile(relativePath))
        return document.documentElement
    }

    /**
     * 收集指定元素下 `domain` 匹配的 `<exclude>` 路径。
     *
     * @param element 备份规则的节元素或根元素。
     * @param domain 备份域，常用语数据库必须为 `database`。
     * @return 该域下所有被排除的路径集合。
     */
    private fun directExcludedPaths(element: Element, domain: String): Set<String> {
        val result = mutableSetOf<String>()
        val excludes = element.getElementsByTagName("exclude")
        for (i in 0 until excludes.length) {
            val exclude = excludes.item(i) as Element
            if (exclude.getAttribute("domain") == domain) {
                result.add(exclude.getAttribute("path"))
            }
        }
        return result
    }

    /**
     * 断言备份规则节存在，并返回该节 `database` 域排除的路径。
     *
     * @param root 备份规则文档根元素。
     * @param section 备份节名称，如 `cloud-backup`、`device-transfer`。
     * @return 该节内 `database` 域排除的路径集合。
     */
    private fun excludedDatabasePaths(root: Element, section: String): Set<String> {
        val sections = root.getElementsByTagName(section)
        assertTrue("$section section must exist", sections.length > 0)
        val result = mutableSetOf<String>()
        for (i in 0 until sections.length) {
            result.addAll(directExcludedPaths(sections.item(i) as Element, "database"))
        }
        return result
    }

    /**
     * 云备份与设备迁移都必须排除常用语数据库的四个文件。
     *
     * 缺少任意一项即失败，避免 Room 数据库或其 WAL/SHM/journal 伴生文件
     * 进入 Android 自动备份。
     */
    @Test
    fun dataExtractionRulesExcludePhraseDatabaseFiles() {
        val root = parseXml("src/main/res/xml/data_extraction_rules.xml")
        for (section in listOf("cloud-backup", "device-transfer")) {
            val excluded = excludedDatabasePaths(root, section)
            for (path in phraseDatabasePaths) {
                assertTrue(
                    "$section/database must exclude $path, got $excluded",
                    path in excluded,
                )
            }
        }
    }

    /**
     * 旧版全量备份规则（API 30 以下使用）同样必须排除常用语数据库的四个文件。
     */
    @Test
    fun fullBackupContentExcludesPhraseDatabaseFiles() {
        val root = parseXml("src/main/res/xml/full_backup_content.xml")
        val excluded = directExcludedPaths(root, "database")
        for (path in phraseDatabasePaths) {
            assertTrue(
                "database must exclude $path, got $excluded",
                path in excluded,
            )
        }
    }
}
