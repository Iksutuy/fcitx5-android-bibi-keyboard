package org.fcitx.fcitx5.android.qingjian

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class QingjianModelStoreTest {
    private val catalogJson = """
        {"models":[
          {"id":"hanzhang-tongbian","tag":"t1","kind":"tongbian","tier":null,"title":"通变","summary":"s","bytes":10,"sha256":"a",
           "parts":[{"name":"p1","bytes":10,"sha256":"a"}]},
          {"id":"zhiyi-feather","tag":"t2","kind":"zhiyi","tier":"saver","title":"轻量","summary":"s","bytes":20,"sha256":"b",
           "parts":[{"name":"p2","bytes":20,"sha256":"b"}]}
        ]}
    """.trimIndent()

    private fun tempUser(): File = Files.createTempDirectory("qj-store").toFile()

    @Test
    fun catalogParsesAllModelEntries() {
        val catalog = parseQingjianCatalog(catalogJson)
        assertEquals(2, catalog.models.size)
        assertEquals("zhiyi", catalog.models[1].kind)
        assertEquals("saver", catalog.models[1].tier)
    }

    @Test
    fun installedModelRequiresItsRealFiles() {
        val user = tempUser()
        val catalog = parseQingjianCatalog(catalogJson)
        val tongbian = catalog.models[0]
        val zhiyi = catalog.models[1]
        assertFalse(QingjianModelStore.isInstalled(user, tongbian))

        val dir = QingjianModelStore.modelDir(user, tongbian.id)
        dir.mkdirs()
        File(dir, "partial.qjm.part").writeText("x")
        assertFalse(QingjianModelStore.isInstalled(user, tongbian))
        File(dir, "hanzhang-tongbian-small.qjm").writeText("x")
        assertFalse(QingjianModelStore.isInstalled(user, tongbian))
        File(dir, "hanzhang-tongbian-small.qjm").writeBytes(
            "QINGJIAN".toByteArray() + ByteArray(1024 * 1024)
        )
        assertTrue(QingjianModelStore.isInstalled(user, tongbian))

        val zhiyiDir = QingjianModelStore.modelDir(user, zhiyi.id)
        zhiyiDir.mkdirs()
        assertFalse(QingjianModelStore.isInstalled(user, zhiyi))
        File(zhiyiDir, "model.safetensors").writeText("x")
        File(zhiyiDir, "config.json").writeText("{}")
        File(zhiyiDir, "tokenizer.json").writeText("{}")
        assertFalse(QingjianModelStore.isInstalled(user, zhiyi))
        File(zhiyiDir, "unified_vocab.json").writeText("{}")
        assertTrue(QingjianModelStore.isInstalled(user, zhiyi))
    }

    @Test
    fun selectionWritesRouterCompatibleConfig() {
        val user = tempUser()
        val catalog = parseQingjianCatalog(catalogJson)
        QingjianModelStore.writeSelection(user, catalog.models[1])
        val json = File(user, "model.json").readText()
        assertTrue(json.contains("\"name\":\"zhiyi\""))
        assertTrue(json.contains("\"zhiyi_model\":\"zhiyi-feather\""))
        assertTrue(json.contains("\"zhiyi_tier\":\"saver\""))
        val selected = QingjianModelStore.readSelection(user)
        assertEquals("zhiyi", selected?.kind)
        assertEquals("zhiyi-feather", selected?.id)
        assertEquals("saver", selected?.tier)

        QingjianModelStore.writeSelection(user, catalog.models[0])
        val tongbian = File(user, "model.json").readText()
        assertTrue(tongbian.contains("\"name\":\"tongbian\""))

        QingjianModelStore.writeScheme(user, "xiaohe")
        assertEquals("xiaohe", QingjianModelStore.readScheme(user))
        QingjianModelStore.writeSelection(user, catalog.models[1])
        assertEquals("xiaohe", QingjianModelStore.readScheme(user))

        QingjianModelStore.writeSelection(user, null)
        assertNull(QingjianModelStore.readSelection(user))
        assertFalse(File(user, "model.json").readText().contains("zhiyi"))
        assertEquals("xiaohe", QingjianModelStore.readScheme(user))
    }

    @Test
    fun contextMemoryDefaultsAndSurvivesSelectionWrites() {
        val user = tempUser()
        val catalog = parseQingjianCatalog(catalogJson)
        assertEquals(60L, QingjianModelStore.readContextMemorySeconds(user))

        QingjianModelStore.writeContextMemorySeconds(user, 0)
        assertEquals(0L, QingjianModelStore.readContextMemorySeconds(user))
        QingjianModelStore.writeSelection(user, catalog.models[1])
        assertEquals(0L, QingjianModelStore.readContextMemorySeconds(user))

        QingjianModelStore.writeContextMemorySeconds(user, 120)
        QingjianModelStore.writeScheme(user, "xiaohe")
        assertEquals(120L, QingjianModelStore.readContextMemorySeconds(user))
        assertEquals("xiaohe", QingjianModelStore.readScheme(user))
        assertEquals("zhiyi", QingjianModelStore.readSelection(user)?.kind)

        QingjianModelStore.writeSelection(user, null)
        assertEquals(120L, QingjianModelStore.readContextMemorySeconds(user))
        assertNull(QingjianModelStore.readSelection(user))
    }

    @Test
    fun oldModelJsonWithoutContextDefaultsToSixty() {
        val user = tempUser()
        File(user, "model.json").writeText(
            """{"enabled":true,"name":"tongbian","scheme":"pinyin"}"""
        )
        assertEquals(60L, QingjianModelStore.readContextMemorySeconds(user))
        assertEquals("tongbian", QingjianModelStore.readSelection(user)?.kind)
    }

    @Test
    fun deleteModelRemovesFilesAndTemporaryDirectories() {
        val user = tempUser()
        val catalog = parseQingjianCatalog(catalogJson)
        val model = catalog.models[1]
        val dir = QingjianModelStore.modelDir(user, model.id)
        dir.mkdirs()
        File(dir, "model.safetensors").writeText("x")
        File(QingjianModelStore.modelsDir(user), ".${model.id}.old").mkdirs()
        File(QingjianModelStore.modelsDir(user), ".${model.id}.download").mkdirs()
        QingjianModelStore.deleteModel(user, model)
        assertFalse(dir.exists())
        assertFalse(File(QingjianModelStore.modelsDir(user), ".${model.id}.old").exists())
        assertFalse(File(QingjianModelStore.modelsDir(user), ".${model.id}.download").exists())
    }

    @Test
    fun runtimeStatusOnlyMatchesFreshSelectedModel() {
        val user = tempUser()
        val selection = QingjianSelectedModel(kind = "zhiyi", id = "zhiyi-feather", tier = "saver")
        File(user, "model-status.json").writeText(
            """{"version":1,"enabled":true,"name":"zhiyi","zhiyi_model":"zhiyi-feather","zhiyi_tier":"saver","sentence_loaded":false,"generative":false,"choice_loaded":true,"updated_at":1000}"""
        )
        val legacy = QingjianModelStore.readRuntimeStatus(user, selection, nowSeconds = 1005)
        assertNotNull(legacy)
        assertEquals(true, legacy?.choice_loaded)
        assertEquals(0L, legacy?.status_epoch)
        assertFalse(legacy!!.last_model_used)
        assertEquals("none", legacy.last_participation)
        assertNull(legacy.last_error)
        assertEquals(true, QingjianModelStore.readRuntimeStatus(user, selection, nowSeconds = 1060)?.choice_loaded)
        assertNull(QingjianModelStore.readRuntimeStatus(user, selection, nowSeconds = 1061))
        assertNull(QingjianModelStore.readRuntimeStatus(user, selection, nowSeconds = 2000))
        assertNull(
            QingjianModelStore.readRuntimeStatus(
                user,
                selection.copy(id = "zhiyi-flash"),
                nowSeconds = 1005,
            )
        )
        assertNull(QingjianModelStore.readRuntimeStatus(user, null, nowSeconds = 1005))
        File(user, "model-status.json").writeText("not-json")
        assertNull(QingjianModelStore.readRuntimeStatus(user, selection, nowSeconds = 1005))
    }

    @Test
    fun runtimeStatusRejectsWrongOrMissingTier() {
        val user = tempUser()
        val selection = QingjianSelectedModel(kind = "zhiyi", id = "zhiyi-feather", tier = "saver")
        File(user, "model-status.json").writeText(
            """{"version":1,"enabled":true,"name":"zhiyi","zhiyi_model":"zhiyi-feather","zhiyi_tier":"saver","choice_loaded":true,"updated_at":1000}"""
        )
        assertNotNull(QingjianModelStore.readRuntimeStatus(user, selection, nowSeconds = 1005))
        assertNull(
            QingjianModelStore.readRuntimeStatus(
                user,
                selection.copy(tier = "balanced"),
                nowSeconds = 1005,
            )
        )
        // 旧状态缺 zhiyi_tier 时按 balanced 缺省，不能冒充 saver。
        File(user, "model-status.json").writeText(
            """{"version":1,"enabled":true,"name":"zhiyi","zhiyi_model":"zhiyi-feather","choice_loaded":true,"updated_at":1000}"""
        )
        assertNull(QingjianModelStore.readRuntimeStatus(user, selection, nowSeconds = 1005))
        assertNotNull(
            QingjianModelStore.readRuntimeStatus(
                user,
                selection.copy(tier = "balanced"),
                nowSeconds = 1005,
            )
        )
        // tongbian 不看知意档位。
        val tongbian = QingjianSelectedModel(kind = "tongbian", id = "hanzhang-tongbian", tier = null)
        File(user, "model-status.json").writeText(
            """{"version":1,"enabled":true,"name":"tongbian","zhiyi_model":"zhiyi","zhiyi_tier":"accurate","sentence_loaded":true,"updated_at":1000}"""
        )
        assertNotNull(QingjianModelStore.readRuntimeStatus(user, tongbian, nowSeconds = 1005))
    }

    @Test
    fun runtimeStatusValidatesEpochAndParsesParticipation() {
        val user = tempUser()
        val selection = QingjianSelectedModel(kind = "zhiyi", id = "zhiyi-feather", tier = "saver")
        File(user, "model-status.json").writeText(
            """{"version":1,"enabled":true,"name":"zhiyi","zhiyi_model":"zhiyi-feather","zhiyi_tier":"saver","sentence_loaded":false,"generative":false,"choice_loaded":true,"status_epoch":9001,"last_model_used":true,"last_participation":"choice","last_error":null,"model_load_ms":123,"updated_at":1000}"""
        )
        val status = QingjianModelStore.readRuntimeStatus(
            user,
            selection,
            nowSeconds = 1005,
            expectedEpoch = 9001,
        )
        assertNotNull(status)
        assertEquals(9001L, status!!.status_epoch)
        assertTrue(status.last_model_used)
        assertEquals("choice", status.last_participation)
        assertNull(status.last_error)
        assertEquals(123L, status.model_load_ms)
        assertNull(
            QingjianModelStore.readRuntimeStatus(
                user,
                selection,
                nowSeconds = 1005,
                expectedEpoch = 9000,
            )
        )
        // 当前没有模型结果：未参与原因由稳定错误码带出，不包含用户文本。
        File(user, "model-status.json").writeText(
            """{"version":1,"enabled":true,"name":"zhiyi","zhiyi_model":"zhiyi-feather","zhiyi_tier":"saver","choice_loaded":true,"status_epoch":9001,"last_model_used":false,"last_participation":"none","last_error":"input_too_short","updated_at":1000}"""
        )
        val skipped = QingjianModelStore.readRuntimeStatus(
            user,
            selection,
            nowSeconds = 1005,
            expectedEpoch = 9001,
        )
        assertNotNull(skipped)
        assertFalse(skipped!!.last_model_used)
        assertEquals("none", skipped.last_participation)
        assertEquals("input_too_short", skipped.last_error)
    }
}
