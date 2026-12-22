/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.fcitx.fcitx5.android.ui.main.settings.qingjian

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.qingjian.parseQingjianCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

class QingjianModelDescriptionsTest {
    @Test
    fun everyCatalogModelIdHasAStableIdDescription() {
        val catalog = parseQingjianCatalog(
            projectFile("app/src/main/res/raw/qingjian_models.json").readText(),
        )
        val catalogIds = catalog.models.map { it.id }
        assertEquals(
            setOf("hanzhang-tongbian", "zhiyi-feather", "zhiyi-flash", "zhiyi-pumpkin"),
            catalogIds.toSet(),
        )
        assertEquals(catalogIds.toSet(), QingjianModelDescriptions.ids)
        for (model in catalog.models) {
            val description = QingjianModelDescriptions.descriptionFor(model.id)
            assertNotNull("missing description for ${model.id}", description)
            val slug = model.id.replace('-', '_')
            assertEquals(
                "qingjian_model_purpose_$slug",
                stringResourceName(description!!.purposeRes),
            )
            assertEquals(
                "qingjian_model_limits_$slug",
                stringResourceName(description.limitsRes),
            )
            assertEquals(
                "qingjian_model_help_$slug",
                stringResourceName(description.helpRes),
            )
        }
    }

    @Test
    fun everyRequiredStringExistsInBothLocalesWithMatchingPlaceholders() {
        val english = readStrings("app/src/main/res/values/strings.xml")
        val chinese = readStrings("app/src/main/res/values-zh-rCN/strings.xml")
        val requiredNames = QingjianModelDescriptions.requiredStringResIds.map(::stringResourceName) +
            rowStatusResourceNames
        for (name in requiredNames.distinct()) {
            val enText = english[name]
            val zhText = chinese[name]
            assertTrue("$name missing from values/strings.xml", !enText.isNullOrBlank())
            assertTrue("$name missing from values-zh-rCN/strings.xml", !zhText.isNullOrBlank())
            assertEquals(
                "format placeholders differ between locales for $name",
                placeholderIndexes(enText!!),
                placeholderIndexes(zhText!!),
            )
        }
    }

    @Test
    fun rowSummaryTemplateAlwaysCarriesStatusPurposeSizeAndLimits() {
        for (path in listOf(
            "app/src/main/res/values/strings.xml",
            "app/src/main/res/values-zh-rCN/strings.xml",
        )) {
            val strings = readStrings(path)
            val template = strings.getValue("qingjian_model_row_summary")
            assertEquals(listOf(1, 2, 3, 4), placeholderIndexes(template))
            val rendered = String.format(
                Locale.ROOT,
                template,
                "STATUS",
                "PURPOSE",
                "SIZE",
                "LIMITS",
            )
            assertTrue("$path row summary lost status: $rendered", rendered.contains("STATUS"))
            assertTrue("$path row summary lost purpose: $rendered", rendered.contains("PURPOSE"))
            assertTrue("$path row summary lost size: $rendered", rendered.contains("SIZE"))
            assertTrue("$path row summary lost limits: $rendered", rendered.contains("LIMITS"))
            assertFalse(
                "$path row summary must not be a plain status string",
                template == "%1\$s",
            )
        }
    }

    @Test
    fun helpEntryTemplateCarriesTitleSizePurposeLimitsAndHelp() {
        for (path in listOf(
            "app/src/main/res/values/strings.xml",
            "app/src/main/res/values-zh-rCN/strings.xml",
        )) {
            val strings = readStrings(path)
            val template = strings.getValue("qingjian_model_help_entry")
            assertEquals(listOf(1, 2, 3, 4, 5), placeholderIndexes(template))
            val rendered = String.format(
                Locale.ROOT,
                template,
                "TITLE",
                "SIZE",
                "PURPOSE",
                "LIMITS",
                "HELP",
            )
            for (part in listOf("TITLE", "SIZE", "PURPOSE", "LIMITS", "HELP")) {
                assertTrue("$path help entry lost $part: $rendered", rendered.contains(part))
            }
        }
    }

    @Test
    fun modelRowsAndHelpUseDescriptionHelperWithoutCatalogSummaryFallback() {
        val source = projectFile(
            "app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/qingjian/" +
                "QingjianSettingsFragment.kt",
        ).readText()
        assertTrue(
            "model rows must render through QingjianModelDescriptions.rowSummary",
            Regex("""preference\.summary\s*=\s*QingjianModelDescriptions\.rowSummary\(""")
                .containsMatchIn(source),
        )
        assertTrue(
            "help dialog must render through QingjianModelDescriptions.helpMessage",
            source.contains("QingjianModelDescriptions.helpMessage("),
        )
        assertFalse(
            "model rows must not overwrite purpose with a status-only when-branch",
            Regex("""preference\.summary\s*=\s*when\b""").containsMatchIn(source),
        )
        assertFalse(
            "catalog's Chinese-only summary must not be shown in the UI",
            source.contains("model.summary"),
        )
    }

    private val rowStatusResourceNames = listOf(
        "qingjian_models_selected",
        "qingjian_models_selected_missing",
        "qingjian_models_installed",
        "qingjian_models_download",
        "qingjian_models_downloading",
        "qingjian_models_failed",
        "qingjian_download_cancelled",
    )

    private fun stringResourceName(id: Int): String =
        R.string::class.java.fields.firstOrNull { it.getInt(null) == id }?.name
            ?: error("string resource id $id is missing from R.string")

    private fun placeholderIndexes(text: String): List<Int> =
        Regex("""%(\d+)\$[sd]""")
            .findAll(text)
            .map { it.groupValues[1].toInt() }
            .sorted()
            .toList()

    private fun readStrings(relativePath: String): Map<String, String> {
        val document = DocumentBuilderFactory.newInstance()
            .newDocumentBuilder()
            .parse(projectFile(relativePath))
        val nodes = document.getElementsByTagName("string")
        return (0 until nodes.length).associate { index ->
            val element = nodes.item(index) as Element
            element.getAttribute("name") to element.textContent
        }
    }

    private fun projectFile(relativePath: String): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (true) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile ?: error("cannot locate $relativePath")
        }
    }
}
