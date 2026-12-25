package net.narazaka.vrmmod.client

import net.narazaka.vrmmod.animation.NormalMode
import net.narazaka.vrmmod.client.ShareAction.Announce
import net.narazaka.vrmmod.client.ShareAction.Issue
import net.narazaka.vrmmod.client.ShareBlocker.*
import net.narazaka.vrmmod.network.SharedModel
import net.narazaka.vrmmod.vroidhub.DownloadLicense
import net.narazaka.vrmmod.vroidhub.FailureKind
import net.narazaka.vrmmod.vroidhub.FailureKind.BROKEN
import net.narazaka.vrmmod.vroidhub.FailureKind.RATE_LIMITED
import net.narazaka.vrmmod.vroidhub.FailureKind.TOO_LARGE
import net.narazaka.vrmmod.vroidhub.FailureKind.TRANSIENT
import net.narazaka.vrmmod.vroidhub.FailureKind.UNAUTHORIZED
import net.narazaka.vrmmod.vroidhub.VRoidHubSelection
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

class ModelShareStateTest {
    private val hour = 3_600_000L
    private val state = ModelShareState()
    private val share = Desired.Share("100", 0.9f, NormalMode.AUTO, isR18 = false)
    private fun license(id: String, issuedAt: Long) =
        DownloadLicense(id, "100", "200", Instant.ofEpochMilli(issuedAt + 24 * hour).toString())
    private fun shared(licenseId: String, scale: Float = 0.9f) = SharedModel("100", "200", licenseId, scale, NormalMode.AUTO, false)
    private fun tick(now: Long, desired: Desired = share, connected: Boolean = true, paused: Boolean = false) = state.tick(now, connected, desired, paused)
    private fun List<ShareAction>.ticket() = filterIsInstance<Issue>().single().ticket

    /** Connects, issues and announces at [now]. */
    private fun establish(now: Long = 0) {
        state.onIssued(tick(now).ticket(), license("L1", now), now)
        assertEquals(listOf(Announce(shared("L1"))), tick(now))
    }

    @Test
    fun `connecting announces none once`() {
        assertEquals(listOf(Announce(null)), tick(0, Desired.Loading("100")))
        assertEquals(emptyList<ShareAction>(), tick(1000, Desired.Loading("100")))
    }

    @Test
    fun `issues once then announces once`() {
        val first = tick(0)
        assertEquals(Announce(null), first.first())
        assertEquals(emptyList<ShareAction>(), tick(1000))
        state.onIssued(first.ticket(), license("L1", 0), 2000)
        assertEquals(listOf(Announce(shared("L1"))), tick(2000))
        assertEquals(emptyList<ShareAction>(), tick(3000))
    }

    @Test
    fun `does nothing while not connected`() {
        assertEquals(emptyList<ShareAction>(), tick(0, connected = false))
    }

    @Test
    fun `reconnecting reuses the license`() {
        establish()
        state.onDisconnected()
        assertEquals(listOf(Announce(null), Announce(shared("L1"))), tick(5000))
    }

    @Test
    fun `reselecting issues a new license`() {
        establish()
        state.onReselected()
        assertEquals("100", (tick(1000).single() as Issue).modelId)
    }

    @Test
    fun `scale change keeps the license`() {
        establish()
        assertEquals(listOf(Announce(shared("L1", 2f))), tick(1000, share.copy(scale = 2f)))
    }

    @Test
    fun `scale is clamped to what receivers accept`() {
        establish()
        assertEquals(listOf(Announce(shared("L1", 10f))), tick(1000, share.copy(scale = 20f)))
    }

    @Test
    fun `reloading the same model keeps the announcement`() {
        establish()
        assertEquals(emptyList<ShareAction>(), tick(1000, Desired.Loading("100")))
        assertEquals(emptyList<ShareAction>(), tick(2000))
    }

    @Test
    fun `loading another model or none clears the announcement`() {
        establish()
        assertEquals(listOf(Announce(null)), tick(1000, Desired.Loading("999")))
        assertEquals(listOf(Announce(shared("L1"))), tick(2000))
        assertEquals(listOf(Announce(null)), tick(3000, Desired.None))
    }

    @Test
    fun `renews one hour before expiry without clearing`() {
        establish()
        assertEquals(emptyList<ShareAction>(), tick(23 * hour - 1))
        val renew = tick(23 * hour + 1)
        assertEquals(1, renew.size)
        assertEquals(emptyList<ShareAction>(), tick(23 * hour + 1000))
        state.onIssued(renew.ticket(), license("L2", 23 * hour), 23 * hour + 2000)
        assertEquals(listOf(Announce(shared("L2"))), tick(23 * hour + 2000))
    }

    @Test
    fun `stale response is discarded`() {
        val old = tick(0).ticket()
        tick(1000, Desired.None)
        state.onIssued(old, license("L1", 0), 2000)
        assertNotEquals(old, tick(3000).ticket())
    }

    @Test
    fun `no request while paused`() {
        assertEquals(listOf(Announce(null)), tick(0, paused = true))
    }

    @Test
    fun `transient failure retries after a minute`() {
        assertNull(state.onIssueFailed(tick(0).ticket(), TRANSIENT, 0))
        assertEquals(emptyList<ShareAction>(), tick(59_000))
        assertEquals(1, tick(60_000).size)
    }

    @Test
    fun `rejection stops until resumed`() {
        assertEquals(REJECTED, state.onIssueFailed(tick(0).ticket(), FailureKind.REJECTED, 0))
        state.onDisconnected()
        assertEquals(listOf(Announce(null)), tick(10 * hour))
        state.resume()
        assertEquals(1, tick(10 * hour + 1000).size)
    }

    @Test
    fun `rejection while sharing clears the announcement`() {
        establish()
        state.onIssueFailed(tick(23 * hour).ticket(), FailureKind.REJECTED, 23 * hour)
        assertEquals(listOf(Announce(null)), tick(23 * hour + 1000))
    }

    @Test
    fun `unauthorized asks to log in again`() {
        assertEquals(NEED_RELOGIN, state.onIssueFailed(tick(0).ticket(), UNAUTHORIZED, 0))
    }

    @Test
    fun `renewal time tolerates a wrong clock`() {
        val issued = 1_000_000_000_000L
        fun at(h: Long) = Instant.ofEpochMilli(issued + h * hour).toString()
        assertEquals(issued + 23 * hour, licenseRenewAt(at(24), issued))
        assertEquals(issued + 23 * hour, licenseRenewAt(at(30), issued))
        for (bad in listOf(at(-5), at(1), "", "broken")) assertEquals(issued + 22 * hour, licenseRenewAt(bad, issued))
        assertEquals(1_788_000_000_000L + 23 * hour, licenseRenewAt(
            OffsetDateTime.ofInstant(Instant.ofEpochMilli(1_788_000_000_000L + 24 * hour), ZoneOffset.ofHours(9)).toString(), 1_788_000_000_000L))
    }

    @Test
    fun `blockers in order`() {
        val ok = VRoidHubSelection("1", false, true)
        val scope = "multiplay default"
        assertNull(findShareBlocker(true, scope, scope, ok, null))
        assertEquals(SHARING_OFF, findShareBlocker(false, "default", null, null, REJECTED))
        assertEquals(APP_UNSUPPORTED, findShareBlocker(true, "default", "default", null, null))
        assertEquals(PRIVATE_MODEL, findShareBlocker(true, scope, "default", ok.copy(shareable = false), null))
        assertEquals(NEED_RELOGIN, findShareBlocker(true, scope, "", ok, null))
        assertEquals(NEED_RELOGIN, findShareBlocker(true, scope, null, null, null))
        assertEquals(NEED_RESELECT, findShareBlocker(true, scope, scope, ok.copy(shareable = null), null))
        assertEquals(NEED_RESELECT, findShareBlocker(true, scope, scope, null, null))
        assertEquals(REJECTED, findShareBlocker(true, scope, scope, ok, REJECTED))
    }

    @Test
    fun `normal mode and R18 are announced`() {
        establish()
        assertEquals(
            listOf(Announce(shared("L1").copy(normalMode = NormalMode.ON, isR18 = true))),
            tick(1000, share.copy(normalMode = NormalMode.ON, isR18 = true)),
        )
    }

    @Test
    fun `announcement with an outdated R18 flag is cleared until a new license is issued`() {
        for (isR18 in listOf(true, false)) {
            val old = share.copy(isR18 = !isR18)
            val new = share.copy(isR18 = isR18)
            state.onReselected()
            state.onDisconnected()
            state.onIssued(tick(0, old).ticket(), license("L1", 0), 0)
            assertEquals(listOf(Announce(shared("L1").copy(isR18 = !isR18))), tick(0, old))

            state.onReselected()
            assertEquals(emptyList<ShareAction>(), tick(1000, Desired.Loading("100")))
            val cleared = tick(2000, new)
            assertEquals(Announce(null), cleared.first())
            assertNull(state.onIssueFailed(cleared.ticket(), TRANSIENT, 2000))
            assertEquals(emptyList<ShareAction>(), tick(3000, new))
            state.onIssued(tick(62_000, new).ticket(), license("L2", 62_000), 62_000)
            assertEquals(listOf(Announce(shared("L2").copy(isR18 = isR18))), tick(62_000, new))
        }
    }

    @Test
    fun `resuming right after a rejection issues at once`() {
        for (kind in listOf(FailureKind.REJECTED, UNAUTHORIZED)) {
            state.onReselected()
            state.onIssueFailed(tick(0).ticket(), kind, 0)
            assertEquals(emptyList<ShareAction>(), tick(1000), "$kind")
            state.resume()
            assertEquals(1, tick(2000).size, "$kind")
        }
    }

    @Test
    fun `each blocker is enough on its own`() {
        val ok = VRoidHubSelection("1", false, true)
        val scope = "multiplay default"
        assertEquals(SHARING_OFF, findShareBlocker(false, scope, scope, ok, null))
        assertEquals(APP_UNSUPPORTED, findShareBlocker(true, "default", scope, ok, null))
        assertEquals(PRIVATE_MODEL, findShareBlocker(true, scope, scope, ok.copy(shareable = false), null))
        assertEquals(NEED_RELOGIN, findShareBlocker(true, scope, "default", ok, null))
        assertEquals(NEED_RELOGIN, findShareBlocker(true, scope, scope, ok, NEED_RELOGIN))
    }

    @Test
    fun `license that arrives after choosing not to share is neither announced nor kept`() {
        val first = tick(0).ticket()
        state.onReselected()
        state.onIssued(first, license("L1", 0), 500)
        assertEquals(emptyList<ShareAction>(), tick(1000, Desired.None))
        assertEquals(1, tick(2000).filterIsInstance<Issue>().size)
    }

    @Test
    fun `choosing not to share while a new license is issued clears the announcement`() {
        establish()
        state.onReselected()
        val second = tick(1000).ticket()
        state.onReselected()
        state.onIssued(second, license("L2", 1000), 1500)
        assertEquals(listOf(Announce(null)), tick(2000, Desired.None))
        assertEquals(emptyList<ShareAction>(), tick(3000, Desired.None))
    }

    @Test
    fun `turning sharing off and on while issuing uses only the second license`() {
        for (firstFails in listOf(false, true)) {
            state.onReselected()
            state.onDisconnected()
            val first = tick(0).ticket()
            tick(1000, Desired.None)
            val second = tick(2000).ticket()
            if (firstFails) assertNull(state.onIssueFailed(first, FailureKind.REJECTED, 2500))
            else state.onIssued(first, license("L1", 0), 2500)
            assertNull(state.stop)
            assertEquals(emptyList<ShareAction>(), tick(3000))
            state.onIssued(second, license("L2", 0), 3500)
            assertEquals(listOf(Announce(shared("L2"))), tick(4000))
        }
    }

    @Test
    fun `selecting another model and back while issuing uses only the last license`() {
        val first = tick(0).ticket()
        state.onReselected()
        val other = tick(1000, share.copy(modelId = "999")).ticket()
        state.onReselected()
        val last = tick(2000).ticket()
        state.onIssued(other, license("L9", 0), 2500)
        state.onIssued(first, license("L1", 0), 2500)
        assertEquals(emptyList<ShareAction>(), tick(3000))
        state.onIssued(last, license("L2", 0), 3500)
        assertEquals(listOf(Announce(shared("L2"))), tick(4000))
    }

    @Test
    fun `license is never used for another model`() {
        establish()
        val actions = tick(1000, share.copy(modelId = "999"))
        assertEquals(Announce(null), actions.first())
        assertEquals("999", (actions.last() as Issue).modelId)
        assertEquals(2, actions.size)
    }

    @Test
    fun `reloading the model while issuing keeps the request`() {
        val first = tick(0).ticket()
        assertEquals(emptyList<ShareAction>(), tick(1000, Desired.Loading("100")))
        state.onIssued(first, license("L1", 0), 2000)
        assertEquals(emptyList<ShareAction>(), tick(2000, Desired.Loading("100")))
        assertEquals(listOf(Announce(shared("L1"))), tick(3000))
    }

    @Test
    fun `reconnecting while issuing does not issue again`() {
        for (arrivesWhileDisconnected in listOf(false, true)) {
            state.onReselected()
            state.onDisconnected()
            val first = tick(0).ticket()
            state.onDisconnected()
            assertEquals(emptyList<ShareAction>(), tick(1000, Desired.None, connected = false))
            if (arrivesWhileDisconnected) {
                state.onIssued(first, license("L1", 0), 1500)
                assertEquals(listOf(Announce(null), Announce(shared("L1"))), tick(2000))
            } else {
                assertEquals(listOf(Announce(null)), tick(2000))
                state.onIssued(first, license("L1", 0), 2500)
                assertEquals(listOf(Announce(shared("L1"))), tick(3000))
            }
        }
    }

    @Test
    fun `license due for renewal is not announced anew`() {
        establish()
        assertNull(state.onIssueFailed(tick(23 * hour).ticket(), TRANSIENT, 23 * hour))
        assertEquals(emptyList<ShareAction>(), tick(23 * hour + 1000, share.copy(scale = 2f)))
        assertNull(state.onIssueFailed(tick(24 * hour).ticket(), RATE_LIMITED, 24 * hour))
        assertEquals(emptyList<ShareAction>(), tick(25 * hour, paused = true))
        state.onDisconnected()
        assertEquals(listOf(Announce(null)), tick(25 * hour + 1000, paused = true))
        assertEquals(emptyList<ShareAction>(), tick(25 * hour + 2000, paused = true))
        state.onIssued(tick(26 * hour).ticket(), license("L2", 26 * hour), 26 * hour)
        assertEquals(listOf(Announce(shared("L2"))), tick(26 * hour))
    }

    @Test
    fun `every other failure is retried after a minute`() {
        for (kind in listOf(RATE_LIMITED, BROKEN, TOO_LARGE)) {
            state.onReselected()
            state.onDisconnected()
            assertNull(state.onIssueFailed(tick(0).ticket(), kind, 0), "$kind")
            assertEquals(emptyList<ShareAction>(), tick(59_999), "$kind")
            assertEquals(1, tick(60_000).size, "$kind")
        }
    }

    @Test
    fun `selecting a model lifts the stop and does not wait for the retry`() {
        for (kind in listOf(FailureKind.REJECTED, UNAUTHORIZED, TRANSIENT)) {
            state.onReselected()
            state.onDisconnected()
            state.onIssueFailed(tick(0).ticket(), kind, 0)
            assertEquals(emptyList<ShareAction>(), tick(1000), "$kind")
            state.onReselected()
            assertNull(state.stop, "$kind")
            assertEquals(listOf("999"), tick(2000, share.copy(modelId = "999")).map { (it as Issue).modelId }, "$kind")
        }
    }

    @Test
    fun `saving the settings while sharing or issuing changes nothing`() {
        val first = tick(0).ticket()
        state.resume()
        assertEquals(emptyList<ShareAction>(), tick(1000))
        state.onIssued(first, license("L1", 0), 2000)
        assertEquals(listOf(Announce(shared("L1"))), tick(2000))
        state.resume()
        assertEquals(emptyList<ShareAction>(), tick(3000))
    }

    @Test
    fun `logging in again with the same account keeps the license`() {
        state.onAccountKnown("a")
        establish()
        assertEquals(listOf(Announce(null)), tick(1000, Desired.None), "Logged out")
        state.resume()
        state.onAccountKnown("a")
        assertEquals(listOf(Announce(shared("L1"))), tick(2000))
    }

    @Test
    fun `license of another account is neither used nor announced`() {
        for (loggedOutForLong in listOf(true, false)) {
            state.onDisconnected()
            state.onAccountKnown("a")
            establish()
            if (loggedOutForLong) assertEquals(listOf(Announce(null)), tick(1000, Desired.None))
            state.onAccountKnown("b")
            assertEquals(if (loggedOutForLong) emptyList() else listOf(Announce(null)), tick(2000, paused = true))
            state.onIssued(tick(3000).ticket(), license("L2", 3000), 3000)
            assertEquals(listOf(Announce(shared("L2"))), tick(3000))
        }
    }

    @Test
    fun `license requested by another account is discarded`() {
        state.onAccountKnown("a")
        val old = tick(0).ticket()
        state.onAccountKnown("b")
        state.onIssued(old, license("L1", 0), 500)
        assertNull(state.onIssueFailed(old, FailureKind.REJECTED, 500))
        assertNull(state.stop)
        state.onIssued(tick(1000).ticket(), license("L2", 0), 1500)
        assertEquals(listOf(Announce(shared("L2"))), tick(2000))
    }

    @Test
    fun `stop and retry interval of another account do not apply`() {
        for (kind in listOf(FailureKind.REJECTED, UNAUTHORIZED, TRANSIENT)) {
            state.onDisconnected()
            state.onAccountKnown("a")
            state.onIssueFailed(tick(0).ticket(), kind, 0)
            val stop = state.stop
            state.onAccountKnown("a")
            assertEquals(stop, state.stop, "$kind")
            assertEquals(emptyList<ShareAction>(), tick(1000), "$kind")
            state.onAccountKnown("b")
            assertNull(state.stop, "$kind")
            assertEquals(1, tick(2000).size, "$kind")
        }
    }

    @Test
    fun `losing the connection without leaving keeps what was announced`() {
        establish()
        assertEquals(emptyList<ShareAction>(), tick(1000, Desired.None, connected = false))
        assertEquals(listOf(Announce(null)), tick(2000, Desired.None))
    }

    @Test
    fun `wrong clock does not repeat requests`() {
        val serverNow = 1_788_000_000_000L
        // The clock is ahead by the offset. 23 hours ahead makes the license look due for renewal right after it was issued.
        val offsets = (-48L..48L).map { it * hour } + listOf(1L, 500L, 1000L, 60_000L).flatMap { listOf(23 * hour - it, 23 * hour + it) }
        for (offset in offsets) {
            state.onReselected()
            state.onDisconnected()
            var issued = 0
            for (elapsed in 0L..hour - 1000 step 1000) {
                val now = serverNow + offset + elapsed
                for (issue in tick(now).filterIsInstance<Issue>()) {
                    issued++
                    state.onIssued(issue.ticket, license("L$issued", serverNow + elapsed), now)
                }
            }
            assertEquals(1, issued, "$offset")
        }
    }

    @Test
    fun `changed clock neither blocks nor repeats renewals`() {
        val before = 1_788_000_000_000L
        for (after in listOf(before - 8760 * hour, before - 24 * hour, before + 24 * hour, before + 8760 * hour)) {
            state.onReselected()
            state.onDisconnected()
            establish(before)
            state.onIssued(tick(after).ticket(), license("L2", before), after)
            assertEquals(listOf(Announce(shared("L2"))), tick(after), "$after")
            assertEquals(emptyList<ShareAction>(), tick(after + 1000), "$after")
        }
    }

    @Test
    fun `changed clock neither blocks nor repeats retries`() {
        val before = 1_788_000_000_000L
        for (after in listOf(before - 24 * hour, before + 24 * hour)) {
            state.onReselected()
            state.onDisconnected()
            state.onIssueFailed(tick(before).ticket(), TRANSIENT, before)
            state.onIssueFailed(tick(after).ticket(), TRANSIENT, after)
            assertEquals(emptyList<ShareAction>(), tick(after + 1000), "$after")
            assertEquals(1, tick(after + 60_000).size, "$after")
        }
    }

    @Test
    fun `renewal is at least an hour away`() {
        val issued = 1_788_000_000_000L
        for (minutes in listOf(61L, 90L, 119L))
            assertEquals(issued + hour, licenseRenewAt(Instant.ofEpochMilli(issued + minutes * 60_000).toString(), issued), "$minutes")
        assertEquals(issued + 2 * hour, licenseRenewAt(Instant.ofEpochMilli(issued + 3 * hour).toString(), issued))
        assertEquals(issued + 22 * hour, licenseRenewAt("+999999999-12-31T23:59:59.999Z", issued))
    }
}
