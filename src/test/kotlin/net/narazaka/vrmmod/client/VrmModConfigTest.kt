package net.narazaka.vrmmod.client

import com.google.gson.JsonParser
import net.narazaka.vrmmod.vroidhub.VRoidHubSelection
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files

class VrmModConfigTest {
    @TempDir
    lateinit var configDir: File

    private fun load(json: String): VrmModConfig {
        configDir.resolve("vrmmod.json").writeText(json)
        return VrmModConfig.load(configDir)
    }

    @Test
    fun `config from an older version gets defaults`() {
        val config = load("""{"vroidHubModelId":"1"}""")
        assertEquals("1", config.vroidHubModelId)
        assertTrue(config.shareOwnModel)
        assertTrue(config.showOtherPlayerModels)
        assertFalse(config.showR18Models)
        assertEquals(10, config.maxOtherPlayerModels)
        assertEquals(50, config.maxOtherPlayerModelMegabytes)
        assertEquals(emptyMap<String, VRoidHubSelection>(), config.vroidHubSelections)
    }

    @Test
    fun `selections survive save and load`() {
        for (shareable in listOf(true, false, null)) for (isR18 in listOf(true, false)) {
            val config = VrmModConfig(
                vroidHubModelId = "1",
                modelSource = ModelSource.VROID_HUB,
                shareOwnModel = false,
                vroidHubSelections = mapOf("a" to VRoidHubSelection("1", isR18, shareable), "b" to VRoidHubSelection("2")),
            )
            VrmModConfig.save(configDir, config)
            assertEquals(config, VrmModConfig.load(configDir))
        }
    }

    private val shareable = VRoidHubSelection("1", isR18 = false, shareable = true)
    private val notShareable = shareable.copy(shareable = false)
    private val shared = VrmModConfig(vroidHubModelId = "1", modelSource = ModelSource.VROID_HUB, vroidHubSelections = mapOf("a" to shareable))
    private val private = shared.copy(vroidHubSelections = mapOf("a" to notShareable))

    @Test
    fun `selected model is recorded for the account it was judged for`() {
        assertEquals(shared, VrmModConfig().withSelection(shareable, judgedFor = "a", accountId = "a"))
        val both = mapOf("a" to notShareable, "b" to shareable.copy(modelId = "2"))
        val selected = shared.copy(vroidHubSelections = both).withSelection(shareable.copy(modelId = "3"), judgedFor = "b", accountId = "b")
        assertEquals("3", selected.vroidHubModelId)
        assertEquals(mapOf("a" to notShareable, "b" to shareable.copy(modelId = "3")), selected.vroidHubSelections)
        assertEquals(both + ("b" to notShareable), shared.copy(vroidHubSelections = both).withSelection(notShareable, "b", "b").vroidHubSelections)
    }

    @Test
    fun `model is not recorded as shareable if the account changed or is unknown`() {
        val other = VRoidHubSelection("2", isR18 = false, shareable = true)
        val before = VrmModConfig(vroidHubSelections = mapOf("a" to other, "b" to other))
        for ((judgedFor, accountId) in listOf("a" to "b", "" to "b")) {
            val selected = before.withSelection(shareable, judgedFor, accountId)
            assertEquals("1", selected.activeVRoidHubModelId)
            assertEquals(mapOf("a" to other, "b" to VRoidHubSelection("1")), selected.vroidHubSelections)
        }
        for (judgedFor in listOf("a", "")) {
            val selected = before.withSelection(shareable, judgedFor, accountId = "")
            assertEquals("1", selected.activeVRoidHubModelId)
            assertEquals(before.vroidHubSelections, selected.vroidHubSelections)
        }
    }

    @Test
    fun `earlier answer about the model is dropped if the new one cannot be recorded`() {
        val other = VRoidHubSelection("2", isR18 = false, shareable = true)
        val before = VrmModConfig(vroidHubSelections = mapOf("a" to shareable, "b" to other, "c" to shareable))
        for (judgedFor in listOf("a", ""))
            assertEquals(mapOf("b" to other), before.withSelection(notShareable, judgedFor, accountId = "").vroidHubSelections)
        assertEquals(mapOf("b" to VRoidHubSelection("1")), before.withSelection(notShareable, judgedFor = "a", accountId = "b").vroidHubSelections)
    }

    /** Makes saving to [configDir] fail while [block] runs, by a file in place of the directory. */
    private fun <T> whileUnwritable(block: () -> T): T {
        val moved = File(configDir.path + "-moved")
        assertTrue(configDir.renameTo(moved))
        configDir.writeText("")
        try {
            return block()
        } finally {
            configDir.delete()
            assertTrue(moved.renameTo(configDir))
        }
    }

    @Test
    fun `config that could not be saved is used until the next one is saved`() {
        assertTrue(VrmModConfig.save(configDir, shared))
        assertFalse(whileUnwritable { VrmModConfig.save(configDir, private) })
        assertEquals(private, VrmModConfig.load(configDir))
        assertEquals(private, VrmModConfig.load(File(configDir, "../${configDir.name}")), "Same directory by another path")

        val sharingOff = shared.copy(shareOwnModel = false)
        assertFalse(whileUnwritable { VrmModConfig.save(configDir, sharingOff) })
        assertEquals(sharingOff, VrmModConfig.load(configDir))

        assertTrue(VrmModConfig.save(configDir, private))
        assertEquals(private, VrmModConfig.load(configDir))
        assertEquals("2", load("""{"vroidHubModelId":"2"}""").vroidHubModelId, "The file is read again")
    }

    @Test
    fun `config that could not be saved is not used for another directory`(@TempDir other: File) {
        assertTrue(VrmModConfig.save(other, shared))
        assertFalse(whileUnwritable { VrmModConfig.save(configDir, private) })
        assertEquals(shared, VrmModConfig.load(other))
        assertTrue(VrmModConfig.save(other, shared))
        assertEquals(private, VrmModConfig.load(configDir))
    }

    @Test
    fun `failed save leaves the file as it was`() {
        val file = configDir.resolve("vrmmod.json")
        val temp = configDir.resolve("vrmmod.json.tmp")
        val fullDisk = File("/dev/full").toPath()
        val failures = listOfNotNull(
            { temp.resolve("blocked").mkdirs() },
            { Files.createSymbolicLink(temp.toPath(), fullDisk) }.takeIf { Files.exists(fullDisk) },
        )
        for (makeFail in failures) {
            assertTrue(VrmModConfig.save(configDir, shared))
            val before = file.readText()
            makeFail()
            assertFalse(VrmModConfig.save(configDir, private))
            assertEquals(before, file.readText())
            temp.deleteRecursively()
        }
    }

    @Test
    fun `failed replacement leaves no other file`() {
        configDir.resolve("vrmmod.json/blocked").mkdirs()
        assertFalse(VrmModConfig.save(configDir, private))
        assertEquals(listOf("vrmmod.json"), configDir.list()!!.toList())
        assertEquals(private, VrmModConfig.load(configDir))
    }

    @Test
    fun `saving through a link keeps the link`(@TempDir other: File) {
        val target = other.resolve("shared.json").apply { writeText("{}") }
        val link = configDir.resolve("vrmmod.json").toPath()
        Files.createSymbolicLink(link, target.toPath())
        assertTrue(VrmModConfig.save(configDir, private))
        assertTrue(Files.isSymbolicLink(link))
        assertTrue(target.readText().contains("vroidHubSelections"))
        assertEquals(private, VrmModConfig.load(configDir))
    }

    @Test
    fun `missing part of a selection means R18 and not shareable`() {
        fun selection(json: String) = load("""{"vroidHubSelections":{"a":$json}}""").vroidHubSelections["a"]
        assertEquals(VRoidHubSelection("", isR18 = true, shareable = null), selection("{}"))
        for (json in listOf("""{"modelId":"1"}""", """{"modelId":"1","isR18":null,"shareable":null}"""))
            assertEquals(VRoidHubSelection("1", isR18 = true, shareable = null), selection(json), json)
        assertEquals(VRoidHubSelection("", isR18 = false, shareable = true), selection("""{"modelId":null,"isR18":false,"shareable":true}"""))
        assertNull(selection("null"))
    }

    @Test
    fun `record without an account is ignored`() {
        for (json in listOf("""{"modelId":"1","isR18":false,"shareable":true}""", "\"1\"", "[]", "null")) {
            val config = load("""{"vroidHubModelId":"1","modelSource":"VROID_HUB","vroidHubSelection":$json}""")
            assertEquals(shared.copy(vroidHubSelections = emptyMap()), config, json)
        }
    }

    @Test
    fun `null is the same as a missing value`() {
        assertEquals(VrmModConfig(), load("""{"firstPersonMode":null,"modelSource":null,"shareOwnModel":null,"maxOtherPlayerModels":null,"vroidHubSelections":null}"""))
    }

    @Test
    fun `broken config falls back to defaults`() {
        val brokenSelections = listOf("\"1\"", "1", "true", """{"a":"1"}""", """{"a":1}""", """{"a":[]}""", """{"a":{"modelId":{}}}""")
            .map { """{"vroidHubModelId":"1","modelSource":"VROID_HUB","vroidHubSelections":$it}""" }
        for (json in listOf("", "null", "{", "[]") + brokenSelections)
            assertEquals(VrmModConfig(), load(json), json)
    }

    @Test
    fun `description of a syntax error does not contain account IDs`() {
        fun problem(json: String) = assertThrows(Exception::class.java) { JsonParser.parseString(json) }
        for (json in listOf("""{"vroidHubSelections":{"secretId":""", """{"vroidHubSelections":{"a":{},"secretId":{"modelId":"1",,}}}""")) {
            assertTrue(problem(json).toString().contains("secretId"), problem(json).toString())
            val description = VrmModConfig.describe(problem(json))
            assertFalse(description.contains("secretId"), description)
            assertTrue(description.contains("vroidHubSelections"), description)
        }
        val elsewhere = problem("""{"animationDir":""")
        assertEquals(elsewhere.toString(), VrmModConfig.describe(elsewhere))
    }
}
