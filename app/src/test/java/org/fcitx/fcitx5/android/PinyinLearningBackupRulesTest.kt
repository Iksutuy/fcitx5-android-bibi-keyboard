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

class PinyinLearningBackupRulesTest {

    private val learningPaths = listOf(
        "data/pinyin/user.dict",
        "data/pinyin/user.history",
        "data/pinyin/user.selection",
        "data/pinyin/user.typo_alias",
    )

    private fun resourceFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("app/$relativePath"),
            File("../$relativePath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Cannot find $relativePath from ${File("").absolutePath}")
    }

    private fun parseXml(relativePath: String): Element {
        val factory = DocumentBuilderFactory.newInstance()
        val document = factory.newDocumentBuilder().parse(resourceFile(relativePath))
        return document.documentElement
    }

    private fun excludedPaths(root: Element, section: String, domain: String): Set<String> {
        val result = mutableSetOf<String>()
        val sections = root.getElementsByTagName(section)
        for (i in 0 until sections.length) {
            val sectionElement = sections.item(i) as Element
            result.addAll(directExcludedPaths(sectionElement, domain))
        }
        return result
    }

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

    @Test
    fun dataExtractionRulesExcludeAllLearningFiles() {
        val root = parseXml("src/main/res/xml/data_extraction_rules.xml")
        for (section in listOf("cloud-backup", "device-transfer")) {
            for (domain in listOf("external", "file", "device_file")) {
                val excluded = excludedPaths(root, section, domain)
                for (path in learningPaths) {
                    assertTrue(
                        "$section/$domain must exclude $path, got $excluded",
                        path in excluded,
                    )
                }
            }
        }
    }

    @Test
    fun fullBackupContentExcludesAllLearningFiles() {
        val root = parseXml("src/main/res/xml/full_backup_content.xml")
        for (domain in listOf("external", "file", "device_file")) {
            val excluded = directExcludedPaths(root, domain)
            for (path in learningPaths) {
                assertTrue(
                    "$domain must exclude $path, got $excluded",
                    path in excluded,
                )
            }
        }
    }

    @Test
    fun clearLearningStringsExistInEnglishAndChinese() {
        val required = listOf(
            "pinyin_clear_learning_data",
            "pinyin_clear_learning_data_confirm_title",
            "pinyin_clear_learning_data_confirm_message",
            "pinyin_clear_learning_data_done",
            "pinyin_clear_learning_data_failed",
        )
        for (path in listOf("src/main/res/values/strings.xml", "src/main/res/values-zh-rCN/strings.xml")) {
            val root = parseXml(path)
            val strings = root.getElementsByTagName("string")
            val byName = mutableMapOf<String, String>()
            for (i in 0 until strings.length) {
                val element = strings.item(i) as Element
                byName[element.getAttribute("name")] = element.textContent.trim()
            }
            for (name in required) {
                assertTrue("$path missing $name", byName.containsKey(name))
                assertTrue("$path has empty $name", !byName[name].isNullOrEmpty())
            }
        }
    }
}
