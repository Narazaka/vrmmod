package net.narazaka.vrmmod.client

import net.narazaka.vrmmod.vroidhub.VRoidHubSelection
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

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
