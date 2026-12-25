package net.narazaka.vrmmod.network

import io.netty.buffer.Unpooled
import io.netty.handler.codec.DecoderException
import net.minecraft.network.FriendlyByteBuf
import net.narazaka.vrmmod.animation.NormalMode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SharedModelTest {
    private val model = SharedModel("100", "200", "300-400", 0.9f, NormalMode.ON, isR18 = true)
    private fun roundTrip(m: SharedModel?): SharedModel? {
        val buf = FriendlyByteBuf(Unpooled.buffer())
        SharedModel.write(buf, m)
        return SharedModel.read(buf).also { assertEquals(0, buf.readableBytes()) }
    }

    @Test fun `round trip`() { assertEquals(model, roundTrip(model)); assertNull(roundTrip(null)) }

    @Test fun `too long id is rejected while decoding`() {
        assertThrows(DecoderException::class.java) { roundTrip(model.copy(licenseId = "1".repeat(65))) }
    }

    @Test fun `valid values`() {
        for (m in listOf(model, model.copy(scale = 0.05f), model.copy(scale = 10f), model.copy(licenseId = "a_B-9".padEnd(64, '0'))))
            assertTrue(m.isValid(), "$m")
    }

    @Test fun `invalid values`() {
        for (id in listOf("", "../x", "a/b", "a?b", "a b", "あ", "1".repeat(65))) {
            assertFalse(model.copy(modelId = id).isValid(), id)
            assertFalse(model.copy(versionId = id).isValid(), id)
            assertFalse(model.copy(licenseId = id).isValid(), id)
        }
        for (s in listOf(0f, 0.049f, 10.1f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) assertFalse(model.copy(scale = s).isValid(), "$s")
    }
}
