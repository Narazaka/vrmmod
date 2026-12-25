package net.narazaka.vrmmod.network

import net.narazaka.vrmmod.animation.NormalMode
import net.narazaka.vrmmod.network.SharedModelRegistry.Delivery
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID

class SharedModelRegistryTest {
    private val a = UUID(0, 1); private val b = UUID(0, 2); private val c = UUID(0, 3)
    private val model = SharedModel("1", "1", "L1", 1f, NormalMode.AUTO, false)
    private val registry = SharedModelRegistry()

    @Test fun `newcomer without a model still receives existing models`() {
        registry.announce(a, null); registry.announce(a, model); registry.announce(b, null)
        assertEquals(listOf(Delivery(c, a, model)), registry.announce(c, null))
    }

    @Test fun `changes go only to players who announced`() {
        registry.announce(a, null); registry.announce(b, null)
        assertEquals(listOf(Delivery(b, a, model)), registry.announce(a, model))
        assertEquals(listOf(Delivery(b, a, null)), registry.announce(a, null))
    }

    @Test fun `same announcement is not delivered again`() {
        registry.announce(a, null); registry.announce(b, null); registry.announce(a, model)
        assertEquals(emptyList<Delivery>(), registry.announce(a, model))
    }

    @Test fun `invalid model is treated as none`() {
        registry.announce(a, null); registry.announce(b, null); registry.announce(a, model)
        assertEquals(listOf(Delivery(b, a, null)), registry.announce(a, model.copy(licenseId = "../x")))
    }

    @Test fun `quit clears the model for others`() {
        registry.announce(a, model); registry.announce(b, null)
        assertEquals(listOf(Delivery(b, a, null)), registry.quit(a))
        assertEquals(emptyList<Delivery>(), registry.quit(c))
    }

    @Test fun `clear makes the next announcement the first one`() {
        registry.announce(a, model); registry.announce(b, null); registry.clear()
        registry.announce(a, model)
        assertEquals(listOf(Delivery(b, a, model)), registry.announce(b, null))
    }
}
