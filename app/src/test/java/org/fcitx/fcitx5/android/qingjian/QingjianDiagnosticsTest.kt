package org.fcitx.fcitx5.android.qingjian

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class QingjianDiagnosticsTest {
    private fun logStatements(source: String): List<String> =
        source.split("FCITX_INFO()", "FCITX_WARN()")
            .drop(1)
            .map { it.substringBefore(";") }

    @Test
    fun nativeDiagnosticsLogSanitizedModelEvents() {
        val connection = File("../lib/qingjian/src/main/cpp/ipc/connection.cpp").readText()
        val engine = File("../lib/qingjian/src/main/cpp/qingjian.cpp").readText()
        for (marker in listOf(
            "Qingjian model config:",
            "Qingjian discovery:",
            "Qingjian model status:",
            "Qingjian in-process bridge started",
        )) {
            assertTrue("missing native diagnostic marker: $marker", connection.contains(marker))
        }
        assertTrue("missing model result marker", engine.contains("Qingjian model result:"))
    }

    @Test
    fun nativeModelBadgeUsesOnlyStarSymbol() {
        val engine = File("../lib/qingjian/src/main/cpp/qingjian.cpp").readText()
        assertTrue(
            "model badge must be rendered as ✦ without the extra 模型 text",
            engine.contains("annotation = \"✦ \" + annotation;"),
        )
        assertFalse("model badge must not render ✦模型", engine.contains("✦模型"))
    }

    @Test
    fun nativeModelLogsNeverReferenceUserText() {
        val sources = listOf(
            File("../lib/qingjian/src/main/cpp/ipc/connection.cpp"),
            File("../lib/qingjian/src/main/cpp/qingjian.cpp"),
        )
        val forbidden = listOf(
            "preedit",
            "surrounding",
            "selectionText",
            "composition",
            "candidate",
            "context",
        )
        for (file in sources) {
            for (line in logStatements(file.readText()).filter { it.contains("Qingjian model") }) {
                for (word in forbidden) {
                    assertFalse("${file.name} diagnostic log may expose $word: $line", line.contains(word))
                }
            }
        }
    }
}
