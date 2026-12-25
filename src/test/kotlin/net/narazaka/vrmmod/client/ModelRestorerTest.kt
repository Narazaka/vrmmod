package net.narazaka.vrmmod.client

import net.narazaka.vrmmod.vroidhub.VRoidHubSelection
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ModelRestorerTest {
    private val restorer = ModelRestorer()
    private val config = VrmModConfig(
        vroidHubModelId = "1", modelSource = ModelSource.VROID_HUB,
        vroidHubSelections = mapOf("a" to VRoidHubSelection("1"), "b" to VRoidHubSelection("2"), "broken" to VRoidHubSelection("")),
    )

    @Test
    fun `model of the account is restored once after a login`() {
        restorer.onLoggedIn()
        assertEquals(config.copy(vroidHubModelId = "2"), restorer.restore(config, "b"))
        assertFalse(restorer.isPending)
        assertNull(restorer.restore(config, "b"), "Changed by hand")
        restorer.onLoggedIn()
        assertEquals("2", restorer.restore(config, "b")!!.vroidHubModelId)
    }

    @Test
    fun `nothing is restored without a login`() {
        assertNull(restorer.restore(config, "b"))
    }

    @Test
    fun `restoring waits until the account is known`() {
        restorer.onLoggedIn()
        assertNull(restorer.restore(config, ""))
        assertTrue(restorer.isPending)
        assertEquals("2", restorer.restore(config, "b")!!.vroidHubModelId)
    }

    @Test
    fun `model is kept if it is the same or the account has no record`() {
        for (accountId in listOf("a", "c", "broken")) {
            restorer.onLoggedIn()
            assertNull(restorer.restore(config, accountId), accountId)
            assertFalse(restorer.isPending, accountId)
        }
    }

    @Test
    fun `model selected after the login is kept`() {
        restorer.onLoggedIn()
        restorer.onReselected()
        assertFalse(restorer.isPending)
        assertNull(restorer.restore(config, "b"))
    }

    @Test
    fun `local model stays in use`() {
        restorer.onLoggedIn()
        val local = config.copy(modelSource = ModelSource.LOCAL)
        assertEquals(local.copy(vroidHubModelId = "2"), restorer.restore(local, "b"))
    }
}
