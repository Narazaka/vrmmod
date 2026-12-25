package net.narazaka.vrmmod.client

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
        assertNull(config.vroidHubSelection)
    }

    @Test
    fun `selection survives save and load`() {
        for (shareable in listOf(true, false, null)) for (isR18 in listOf(true, false)) {
            val config = VrmModConfig(
                vroidHubModelId = "1",
                modelSource = ModelSource.VROID_HUB,
                shareOwnModel = false,
                vroidHubSelection = VRoidHubSelection("1", isR18, shareable),
            )
            VrmModConfig.save(configDir, config)
            assertEquals(config, VrmModConfig.load(configDir))
        }
    }

    private val shared = VrmModConfig(
        vroidHubModelId = "1", modelSource = ModelSource.VROID_HUB, vroidHubSelection = VRoidHubSelection("1", isR18 = false, shareable = true),
    )
    private val private = shared.copy(vroidHubSelection = VRoidHubSelection("1", isR18 = false, shareable = false))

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
        assertTrue(target.readText().contains("vroidHubSelection"))
        assertEquals(private, VrmModConfig.load(configDir))
    }

    @Test
    fun `missing part of a selection means R18 and not shareable`() {
        assertEquals(VRoidHubSelection("", isR18 = true, shareable = null), load("""{"vroidHubSelection":{}}""").vroidHubSelection)
        for (json in listOf("""{"modelId":"1"}""", """{"modelId":"1","isR18":null,"shareable":null}"""))
            assertEquals(VRoidHubSelection("1", isR18 = true, shareable = null), load("""{"vroidHubSelection":$json}""").vroidHubSelection, json)
        assertEquals(VRoidHubSelection("", isR18 = false, shareable = true),
            load("""{"vroidHubSelection":{"modelId":null,"isR18":false,"shareable":true}}""").vroidHubSelection)
    }

    @Test
    fun `null is the same as a missing value`() {
        assertEquals(VrmModConfig(), load("""{"firstPersonMode":null,"modelSource":null,"shareOwnModel":null,"maxOtherPlayerModels":null,"vroidHubSelection":null}"""))
    }

    @Test
    fun `broken config falls back to defaults`() {
        for (json in listOf("", "null", "{", "[]", """{"vroidHubModelId":"1","vroidHubSelection":"1"}"""))
            assertEquals(VrmModConfig(), load(json), json)
    }
}
