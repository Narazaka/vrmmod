package net.narazaka.vrmmod.client

import net.narazaka.vrmmod.client.OwnModelState.Action
import net.narazaka.vrmmod.client.OwnModelState.Action.*
import net.narazaka.vrmmod.vroidhub.FailureKind.*
import net.narazaka.vrmmod.vroidhub.NotLoggedInException
import net.narazaka.vrmmod.vroidhub.VRoidHubException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.UUID

class OwnModelStateTest {
    private val player = UUID(0, 1)
    private val vrm = byteArrayOf(1)
    private var selected: String? = "1"
    private val state = OwnModelState { selected }

    private fun next(now: Long = 0, paused: Boolean = false): Action? = state.next(now, paused)
    private fun load(redownload: Boolean = false, now: Long = 0, paused: Boolean = false): Action? {
        state.load(player, redownload)
        return next(now, paused)
    }
    private fun succeed(modelId: String = "1") = state.onFetched(modelId, Result.success(vrm), 0)
    private fun fail(e: Throwable, now: Long = 0, modelId: String = "1") = state.onFetched(modelId, Result.failure(e), now)
    private fun show() {
        assertEquals(Fetch("1"), load())
        succeed()
        assertEquals(Show(player, "1", vrm), next())
        state.onShown()
        assertIds(loaded = "1", loading = null)
    }
    private fun assertIds(loaded: String?, loading: String?) = assertEquals(loaded to loading, state.loadedModelId to state.loadingModelId)

    @Test
    fun `model is fetched and shown once`() {
        assertIds(loaded = null, loading = null)
        assertEquals(Fetch("1"), load())
        assertIds(loaded = null, loading = "1")
        assertNull(next(3_600_000))
        succeed()
        assertIds(loaded = null, loading = "1")
        assertEquals(Show(player, "1", vrm), next())
        assertIds(loaded = null, loading = "1")
        assertNull(next(3_600_000))
        state.onShown()
        assertIds(loaded = "1", loading = null)
        assertNull(next(3_600_000))
    }

    @Test
    fun `saving the settings does not fetch again`() {
        assertEquals(Fetch("1"), load())
        state.resume()
        assertNull(load())
        succeed()
        assertEquals(Show(player, "1", vrm), next())
        assertEquals(Show(player, "1", vrm), load(paused = true), "Saved while parsing")
        state.onShown()
        assertEquals(Show(player, "1", vrm), load(paused = true), "Saved while shown")
        assertIds(loaded = null, loading = "1")
    }

    @Test
    fun `reselecting the same model fetches it again but not twice at once`() {
        show()
        assertEquals(Fetch("1"), load(redownload = true))
        assertIds(loaded = null, loading = "1")
        assertNull(load(redownload = true))
        succeed()
        assertEquals(Show(player, "1", vrm), next())
    }

    @Test
    fun `reselecting outside a world makes the next world fetch it again`() {
        show()
        state.onQuit()
        state.load(null, redownload = true)
        assertNull(next())
        assertIds(loaded = null, loading = null)
        assertEquals(Fetch("1"), load())
    }

    @Test
    fun `result for a model that is no longer selected is discarded`() {
        assertEquals(Fetch("1"), load())
        selected = "2"
        assertEquals(Fetch("2"), load(redownload = true))
        succeed("1")
        assertNull(next())
        assertIds(loaded = null, loading = "2")
        succeed("2")
        assertEquals(Show(player, "2", vrm), next())
        selected = "1"
        assertEquals(Fetch("1"), load(redownload = true))
        fail(VRoidHubException(403, ""), modelId = "2")
        assertIds(loaded = null, loading = "1")
    }

    @Test
    fun `late result for another model replaces neither the file nor the failure`() {
        for (late in listOf({ succeed("1") }, { fail(IOException(), modelId = "1") })) {
            selected = "1"
            assertEquals(Fetch("1"), load(redownload = true))
            selected = "2"
            assertEquals(Fetch("2"), load(redownload = true))
            succeed("2")
            late()
            assertEquals(Show(player, "2", vrm), next())
            assertEquals(Show(player, "2", vrm), load())

            selected = "1"
            assertEquals(Fetch("1"), load(redownload = true))
            selected = "2"
            assertEquals(Fetch("2"), load(redownload = true))
            fail(VRoidHubException(403, ""), modelId = "2")
            assertEquals(Notify(REJECTED), next())
            late()
            assertNull(next(3_600_000))
        }
    }

    @Test
    fun `returning to a model that is still being fetched does not fetch it twice`() {
        assertEquals(Fetch("1"), load())
        selected = "2"
        assertEquals(Fetch("2"), load(redownload = true))
        selected = "1"
        assertNull(load(redownload = true))
        succeed("2")
        assertNull(next())
        succeed("1")
        assertEquals(Show(player, "1", vrm), next())
    }

    @Test
    fun `switching to a local model stops everything`() {
        assertEquals(Fetch("1"), load())
        selected = null
        assertIds(loaded = null, loading = null)
        succeed()
        assertNull(next(3_600_000))

        selected = "1"
        show()
        selected = null
        assertIds(loaded = null, loading = null)
        assertNull(next(3_600_000))
    }

    @Test
    fun `model fetched after leaving the world is shown in the next one`() {
        assertEquals(Fetch("1"), load())
        state.onQuit()
        assertIds(loaded = null, loading = null)
        succeed()
        assertNull(next())
        assertEquals(Show(player, "1", vrm), load(paused = true))
    }

    @Test
    fun `entering another world while fetching does not fetch twice`() {
        assertEquals(Fetch("1"), load())
        state.onQuit()
        assertNull(load())
        assertIds(loaded = null, loading = "1")
        succeed()
        assertEquals(Show(player, "1", vrm), next())
    }

    @Test
    fun `leaving the world while parsing or showing keeps the file`() {
        assertEquals(Fetch("1"), load())
        succeed()
        assertEquals(Show(player, "1", vrm), next())
        state.onQuit()
        assertNull(next())
        assertEquals(Show(player, "1", vrm), load(paused = true))
        state.onShown()
        state.onQuit()
        assertIds(loaded = null, loading = null)
        assertEquals(Show(player, "1", vrm), load(paused = true))
    }

    @Test
    fun `transient failure is retried after a minute`() {
        for (e in listOf(VRoidHubException(503, ""), IOException())) {
            load(redownload = true)
            fail(e)
            assertIds(loaded = null, loading = "1")
            assertNull(next(59_999))
            assertEquals(Fetch("1"), next(60_000))
            assertNull(next(120_000))
            succeed()
        }
    }

    @Test
    fun `retry waits for a world and keeps the interval across worlds`() {
        load()
        fail(IOException())
        state.onQuit()
        assertNull(next(60_000))
        assertEquals(Fetch("1"), load(now = 60_000))
        fail(IOException(), now = 61_000)
        state.onQuit()
        assertNull(load(now = 62_000))
        assertEquals(Fetch("1"), next(121_000))
    }

    @Test
    fun `automatic requests wait while paused`() {
        assertNull(load(paused = true))
        assertIds(loaded = null, loading = "1")
        assertNull(next(299_000, paused = true))
        assertEquals(Fetch("1"), next(300_000))
        fail(VRoidHubException(429, ""), now = 300_000)
        assertIds(loaded = null, loading = "1")
        assertNull(next(301_000, paused = true))
        assertEquals(Fetch("1"), next(600_000))
    }

    @Test
    fun `reselecting does not wait for the retry`() {
        load()
        fail(IOException())
        assertEquals(Fetch("1"), load(redownload = true, now = 1000))
    }

    @Test
    fun `changed clock neither blocks nor repeats retries`() {
        val before = 1_000_000_000_000L
        for (after in listOf(before - 86_400_000, before + 86_400_000)) {
            load(redownload = true, now = before)
            fail(IOException(), now = before)
            assertEquals(Fetch("1"), next(after))
            fail(IOException(), now = after)
            assertNull(next(after + 1000))
            assertNull(next(after + 59_000))
            assertEquals(Fetch("1"), next(after + 60_000))
            succeed()
        }
    }

    @Test
    fun `other failures stop until the user acts`() {
        val failures = mapOf(
            NotLoggedInException() to UNAUTHORIZED, VRoidHubException(401, "") to UNAUTHORIZED,
            VRoidHubException(403, "") to REJECTED, VRoidHubException(404, "") to REJECTED, IllegalStateException() to BROKEN,
        )
        for ((e, kind) in failures) {
            load(redownload = true)
            fail(e)
            assertIds(loaded = null, loading = null)
            assertEquals(Notify(kind), next())
            assertNull(next(3_600_000))
            state.onQuit()
            assertNull(load(now = 3_600_000), "Reconnecting must neither fetch nor notify")

            state.resume()
            assertIds(loaded = null, loading = "1")
            assertEquals(Fetch("1"), next())
            fail(e)
            assertEquals(Notify(kind), next(), "Notified again after a retry by the user")
            assertEquals(Fetch("1"), load(redownload = true))
            succeed()
        }
    }

    @Test
    fun `failure outside a world is notified in the next one`() {
        load()
        state.onQuit()
        fail(NotLoggedInException())
        assertNull(next())
        assertEquals(Notify(UNAUTHORIZED), load())
    }

    @Test
    fun `stop applies only to the model that failed`() {
        load()
        fail(VRoidHubException(404, ""))
        selected = "2"
        assertEquals(Fetch("2"), load())
    }

    @Test
    fun `model that cannot be shown stops until the user acts`() {
        load()
        succeed()
        assertEquals(Show(player, "1", vrm), next())
        state.onShowFailed(0)
        assertIds(loaded = null, loading = null)
        assertEquals(Notify(BROKEN), next())
        assertNull(next(3_600_000))
        assertNull(load())
        state.resume()
        assertEquals(Show(player, "1", vrm), next())
        state.onShowFailed(0)
        assertEquals(Fetch("1"), load(redownload = true))
    }
}
