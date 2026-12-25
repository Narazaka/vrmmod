package net.narazaka.vrmmod.network

import net.narazaka.vrmmod.animation.NormalMode
import net.narazaka.vrmmod.network.OtherPlayerModelTracker.*
import net.narazaka.vrmmod.vroidhub.FailureKind
import net.narazaka.vrmmod.vroidhub.FailureKind.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID

class OtherPlayerModelTrackerTest {
    private val a = UUID(0, 1); private val b = UUID(0, 2); private val c = UUID(0, 3); private val d = UUID(0, 4)
    private val on = Settings(showOthers = true, showR18 = false, maxModels = 10, maxMegabytes = 50)
    private val model = SharedModel("1", "1", "L1", 1f, NormalMode.AUTO, false)
    private val tracker = OtherPlayerModelTracker()
    private fun tick(now: Long, vararg nearby: UUID, settings: Settings = on, paused: Boolean = false, outdated: Set<UUID> = emptySet()) =
        tracker.tick(now, nearby.toList(), settings, paused, outdated)
    private fun Plan.players() = fetch.map { it.player }
    private fun Collection<Fetch>.outdated() = filterNot(tracker::isCurrent).map { it.player }.toSet()

    /** Fetches and shows each player's model at [now]. */
    private fun show(now: Long, vararg players: UUID) {
        for (p in players) {
            tracker.update(p, model)
            tracker.onShown(tick(now, p).fetch.single())
        }
    }

    @Test fun `fetches the nearest two first`() {
        for (p in listOf(a, b, c)) tracker.update(p, model)
        val plan = tick(0, c, a, b)
        assertEquals(listOf(c, a), plan.players())
        assertEquals(1f, tracker.onShown(plan.fetch[0]))
        assertEquals(listOf(b), tick(1000, c, a, b).players())
    }

    @Test fun `ignores players who are not nearby`() {
        tracker.update(a, model)
        assertEquals(emptyList<UUID>(), tick(0).players())
    }

    @Test fun `no request while paused`() {
        tracker.update(a, model)
        assertEquals(emptyList<UUID>(), tick(0, a, paused = true).players())
    }

    @Test fun `license renewal keeps the model`() {
        show(0, a)
        assertEquals(Update(false, null), tracker.update(a, model.copy(licenseId = "L2")))
        assertEquals(Plan(emptyList(), emptyList()), tick(60_000, a))
    }

    @Test fun `model, version or normal mode change reloads after the interval`() {
        for ((i, changed) in listOf(model.copy(modelId = "2"), model.copy(versionId = "2"), model.copy(normalMode = NormalMode.ON)).withIndex()) {
            val start = i * 1_000_000L; val p = UUID(1, i.toLong())
            tracker.clear(); show(start, p)
            assertEquals(Update(true, null), tracker.update(p, changed))
            assertEquals(emptyList<UUID>(), tick(start + 29_999, p).players())
            assertEquals(listOf(p), tick(start + 30_000, p).players())
        }
    }

    @Test fun `toggling the announcement does not bypass the interval`() {
        show(0, a)
        assertEquals(Update(true, null), tracker.update(a, null))
        tracker.update(a, model)
        assertEquals(emptyList<UUID>(), tick(1000, a).players())
        assertEquals(listOf(a), tick(30_000, a).players())
    }

    @Test fun `scale change applies without reloading`() {
        show(0, a)
        assertEquals(Update(false, 2f), tracker.update(a, model.copy(scale = 2f)))
        tracker.update(b, model)
        val fetch = tick(0, b).fetch.single()
        assertEquals(Update(false, null), tracker.update(b, model.copy(scale = 3f)))
        assertEquals(3f, tracker.onShown(fetch))
    }

    @Test fun `limit frees the longest unseen player`() {
        val two = on.copy(maxModels = 2)
        show(0, a); show(1000, b); tracker.update(c, model)
        val plan = tick(2000, c, settings = two)
        assertEquals(listOf(a), plan.unload)
        assertEquals(listOf(c), plan.players())
    }

    @Test fun `limit does not swap nearby players`() {
        show(0, a); tracker.update(b, model)
        assertEquals(Plan(emptyList(), emptyList()), tick(1000, b, a, settings = on.copy(maxModels = 1)))
    }

    @Test fun `lowering the limit unloads the farthest`() {
        show(0, a, b)
        assertEquals(listOf(b), tick(1000, a, b, settings = on.copy(maxModels = 1)).unload)
        assertEquals(listOf(a), tick(2000, a, b, settings = on.copy(maxModels = 0)).unload)
    }

    @Test fun `turning display off unloads and on refetches`() {
        show(0, a)
        assertEquals(listOf(a), tick(1000, a, settings = on.copy(showOthers = false)).unload)
        assertEquals(listOf(a), tick(30_000, a).players())
    }

    @Test fun `R18 models follow the setting`() {
        val r18 = on.copy(showR18 = true)
        tracker.update(a, model.copy(isR18 = true))
        assertEquals(emptyList<UUID>(), tick(0, a).players())
        tracker.onShown(tick(1000, a, settings = r18).fetch.single())
        assertEquals(listOf(a), tick(2000, a).unload)
    }

    private fun failed(kind: FailureKind): Fetch {
        tracker.update(a, model)
        return tick(0, a).fetch.single().also { tracker.onFailed(it, kind, 0) }
    }

    @Test fun `transient failure retries after a minute`() {
        failed(TRANSIENT)
        assertEquals(emptyList<UUID>(), tick(59_999, a).players())
        assertEquals(listOf(a), tick(60_000, a).players())
    }

    @Test fun `rate limited fetch is retried later`() {
        failed(RATE_LIMITED)
        assertEquals(listOf(a), tick(300_000, a).players())
    }

    @Test fun `rejected license waits for a new one`() {
        for (kind in listOf(REJECTED, UNAUTHORIZED, BROKEN, TOO_LARGE)) {
            tracker.clear(); failed(kind)
            assertEquals(emptyList<UUID>(), tick(3_600_000, a).players(), "$kind")
            tracker.update(a, model.copy(licenseId = "L2"))
            assertEquals(listOf(a), tick(3_601_000, a).players(), "$kind")
        }
    }

    @Test fun `too large model is retried when the limit changes`() {
        failed(TOO_LARGE)
        assertEquals(listOf(a), tick(30_000, a, settings = on.copy(maxMegabytes = 100)).players())
    }

    @Test fun `failure of an outdated license does not stop retries`() {
        tracker.update(a, model)
        val fetch = tick(0, a).fetch.single()
        tracker.update(a, model.copy(licenseId = "L2"))
        assertTrue(tracker.isCurrent(fetch))
        tracker.onFailed(fetch, REJECTED, 1000)
        assertEquals("L2", tick(30_000, a).fetch.single().model.licenseId)
    }

    @Test fun `outdated result is ignored`() {
        tracker.update(a, model)
        val fetch = tick(0, a).fetch.single()
        tracker.update(a, null)
        assertFalse(tracker.isCurrent(fetch))
        assertNull(tracker.onShown(fetch))
    }

    @Test fun `model that changes while it is fetched or parsed is discarded`() {
        for (changed in listOf(null, model.copy(modelId = "2"), model.copy(versionId = "2"), model.copy(normalMode = NormalMode.ON))) {
            tracker.clear()
            tracker.update(a, model)
            val old = tick(0, a).fetch.single()
            assertEquals(Update(true, null), tracker.update(a, changed))
            tracker.update(a, changed ?: model)
            val new = tick(30_000, a).fetch.single()
            assertEquals(changed ?: model, new.model)
            assertFalse(tracker.isCurrent(old))
            assertNull(tracker.onShown(old))
            tracker.onFailed(old, REJECTED, 30_000)
            assertEquals(1f, tracker.onShown(new))
            assertNull(tracker.onShown(old))
            tick(100_000_000)
        }
    }

    @Test fun `turning display off and on while fetching discards the result and keeps the interval`() {
        tracker.update(a, model)
        val old = tick(0, a).fetch.single()
        assertEquals(Plan(listOf(a), emptyList()), tick(1000, a, settings = on.copy(showOthers = false)))
        assertEquals(Plan(emptyList(), emptyList()), tick(2000, a))
        assertFalse(tracker.isCurrent(old))
        assertNull(tracker.onShown(old))
        assertEquals(listOf(a), tick(30_000, a).players())
        assertFalse(tracker.isCurrent(old))
    }

    @Test fun `model that becomes R18 while fetching or shown is unloaded`() {
        for (isShown in listOf(false, true)) {
            tracker.clear()
            tracker.update(a, model)
            val fetch = tick(0, a).fetch.single()
            if (isShown) tracker.onShown(fetch)
            assertEquals(Update(false, null), tracker.update(a, model.copy(isR18 = true)))
            assertEquals(Plan(listOf(a), emptyList()), tick(1000, a))
            assertNull(tracker.onShown(fetch))
            assertEquals(Plan(emptyList(), emptyList()), tick(60_000, a))
            tracker.update(a, model)
            assertEquals(listOf(a), tick(61_000, a).players())
            tick(100_000_000)
        }
    }

    @Test fun `nothing is fetched while the limit is zero`() {
        val none = on.copy(maxModels = 0)
        tracker.update(a, model); tracker.update(b, model)
        assertEquals(Plan(emptyList(), emptyList()), tick(0, a, b, settings = none))
        val fetch = tick(1000, a, b).fetch.first()
        assertEquals(Plan(listOf(b, a), emptyList()), tick(2000, a, b, settings = none))
        assertFalse(tracker.isCurrent(fetch))
        assertEquals(Plan(emptyList(), emptyList()), tick(100_000, a, b, settings = none))
        assertEquals(listOf(a, b), tick(101_000, a, b).players())
    }

    @Test fun `player who keeps toggling the announcement is fetched once per interval`() {
        val fetched = (0L until 300_000 step 1000).filter { now ->
            tracker.update(a, null)
            tracker.update(a, model.copy(licenseId = "L$now"))
            tick(now, a).players().isNotEmpty()
        }
        assertEquals((0L until 300_000 step 30_000).toList(), fetched)
    }

    @Test fun `changed clock neither blocks nor repeats fetches`() {
        val before = 1_000_000_000_000L
        for (after in listOf(before - 86_400_000, before - 1, before + 86_400_000)) {
            tracker.clear(); show(before, a)
            tracker.update(a, model.copy(modelId = "2"))
            val first = (0L..60_000 step 1000).first { tick(after + it, a).players().isNotEmpty() }
            assertTrue(first <= 30_000, "$after: $first")
            tracker.update(a, model.copy(modelId = "3"))
            assertEquals(emptyList<UUID>(), tick(after + first + 29_999, a).players(), "$after")
            assertEquals(listOf(a), tick(after + first + 30_000, a).players(), "$after")
            tick(before + 1_000_000_000)
        }
    }

    @Test fun `changed clock neither blocks nor repeats retries`() {
        val before = 1_000_000_000_000L
        for (after in listOf(before - 86_400_000, before + 86_400_000)) {
            tracker.clear(); tracker.update(a, model)
            tracker.onFailed(tick(before, a).fetch.single(), TRANSIENT, before)
            tracker.onFailed(tick(after, a).fetch.single(), TRANSIENT, after)
            assertEquals(emptyList<UUID>(), tick(after + 59_999, a).players(), "$after")
            assertEquals(listOf(a), tick(after + 60_000, a).players(), "$after")
            tick(before + 1_000_000_000)
        }
    }

    @Test fun `model fetched after the player left is kept until its place is needed`() {
        val one = on.copy(maxModels = 1)
        tracker.update(a, model)
        val fetch = tick(0, a, settings = one).fetch.single()
        assertEquals(Plan(emptyList(), emptyList()), tick(1000, settings = one))
        assertEquals(1f, tracker.onShown(fetch))
        assertEquals(Plan(emptyList(), emptyList()), tick(60_000, a, settings = one))
        tracker.update(b, model)
        val plan = tick(61_000, b, settings = one)
        assertEquals(listOf(a), plan.unload)
        assertEquals(listOf(b), plan.players())
    }

    @Test fun `lowering the limit unloads players who are not nearby first`() {
        show(0, a); show(1000, b); show(2000, c)
        assertEquals(listOf(b, c), tick(3000, a, settings = on.copy(maxModels = 1)).unload)
    }

    @Test fun `player who came back is not the longest unseen`() {
        show(0, a); show(1000, b); tick(2000, a); tracker.update(c, model)
        assertEquals(listOf(b), tick(3000, c, settings = on.copy(maxModels = 2)).unload)
    }

    @Test fun `failed models do not take a place`() {
        val one = on.copy(maxModels = 1)
        for (kind in listOf(REJECTED, TRANSIENT)) {
            tracker.clear(); failed(kind); tracker.update(b, model)
            assertEquals(listOf(b), tick(1000, a, b, settings = one).players(), "$kind")
            tick(100_000_000)
        }
    }

    @Test fun `too large model is retried when the limit was changed while fetching`() {
        tracker.update(a, model)
        val fetch = tick(0, a).fetch.single()
        val larger = on.copy(maxMegabytes = 100)
        tick(1000, a, settings = larger)
        tracker.onFailed(fetch, TOO_LARGE, 2000)
        val retry = tick(30_000, a, settings = larger).fetch.single()
        tracker.onFailed(retry, TOO_LARGE, 31_000)
        assertEquals(emptyList<UUID>(), tick(3_600_000, a, settings = larger).players())
    }

    @Test fun `new license after a failure does not bypass the interval`() {
        failed(REJECTED)
        tracker.update(a, model.copy(licenseId = "L2"))
        assertEquals(emptyList<UUID>(), tick(29_999, a).players())
        assertEquals(listOf(a), tick(30_000, a).players())
    }

    @Test fun `failed model is retried when the model changes`() {
        for (changed in listOf(model.copy(modelId = "2"), model.copy(versionId = "2"))) {
            tracker.clear(); failed(BROKEN)
            assertEquals(Update(false, null), tracker.update(a, changed))
            assertEquals(changed, tick(30_000, a).fetch.single().model)
            tick(100_000_000)
        }
    }

    @Test fun `scale or R18 change does not retry a failed model`() {
        failed(REJECTED)
        assertEquals(Update(false, null), tracker.update(a, model.copy(scale = 2f, isR18 = true)))
        assertEquals(emptyList<UUID>(), tick(3_600_000, a, settings = on.copy(showR18 = true)).players())
    }

    @Test fun `outdated fetches count towards the two at once`() {
        for (p in listOf(a, b, c)) tracker.update(p, model)
        assertEquals(emptyList<UUID>(), tick(0, a, b, c, outdated = setOf(d, UUID(0, 5))).players())
        assertEquals(listOf(a), tick(1000, a, b, c, outdated = setOf(d)).players())
        assertEquals(emptyList<UUID>(), tick(2000, a, b, c, outdated = setOf(d)).players())
        assertEquals(listOf(b), tick(3000, a, b, c).players())
    }

    @Test fun `next fetch of a player waits until the outdated one ends`() {
        for (changed in listOf(null, model.copy(modelId = "2"))) {
            tracker.clear(); tracker.update(a, model)
            val old = tick(0, a).fetch.single()
            tracker.update(a, changed); tracker.update(a, changed ?: model)
            assertEquals(setOf(a), listOf(old).outdated())
            assertEquals(emptyList<UUID>(), tick(30_000, a, outdated = setOf(a)).players())
            tracker.update(b, model)
            assertEquals(listOf(b), tick(90_000, a, b, outdated = setOf(a)).players())
            assertEquals(listOf(a), tick(91_000, a, b).players())
            tick(100_000_000)
        }
    }

    @Test fun `player who keeps changing the model does not keep others waiting`() {
        for (seconds in listOf(20, 59, 60, 90, 300)) {
            tracker.clear(); tick(100_000_000)
            tracker.update(b, model); tracker.update(c, model)
            val running = mutableMapOf<Fetch, Long>()
            val fetchedAt = mutableMapOf<UUID, MutableList<Long>>()
            for (second in 0L until 3600) {
                tracker.update(a, model.copy(modelId = "$second"))
                running.filterValues { it + seconds <= second }.keys.forEach {
                    running -= it
                    tracker.onShown(it)
                }
                val nearby = if (second < 60) arrayOf(a) else arrayOf(a, b, c)
                for (fetch in tick(second * 1000, *nearby, outdated = running.keys.outdated()).fetch) {
                    running[fetch] = second
                    fetchedAt.getOrPut(fetch.player) { mutableListOf() } += second
                }
                assertTrue(running.size <= 2)
            }
            assertEquals(listOf(60L), fetchedAt[b], "$seconds")
            assertEquals(1, fetchedAt[c]?.size, "$seconds")
            assertTrue(fetchedAt.getValue(a).size >= 3600 / maxOf(seconds, 30) - 1, "$seconds")
        }
    }

    @Test fun `fetch discarded in the same tick still counts towards the two at once`() {
        val one = on.copy(maxModels = 1)
        tracker.update(a, model); tracker.update(b, model); tracker.update(c, model); tracker.update(d, model)
        assertEquals(listOf(a, b), tick(0, a, b).players())
        assertEquals(Plan(listOf(a, b), emptyList()), tick(1000, c, d, settings = on.copy(maxModels = 0)))
        tracker.clear(); tick(100_000_000)

        for (p in listOf(a, b, c)) tracker.update(p, model)
        assertEquals(listOf(a, b), tick(200_000_000, a, b).players())
        val plan = tick(200_001_000, c, settings = one)
        assertEquals(emptyList<UUID>(), plan.players())
        assertEquals(1, plan.unload.size)
    }

    @Test fun `never more than two run at once and never more than the limit are active`() {
        val players = List(12) { UUID(2, it.toLong()) }
        val random = kotlin.random.Random(1)
        val running = mutableListOf<Fetch>()
        val shown = mutableSetOf<UUID>()
        val startedAt = mutableMapOf<UUID, Long>()
        var fetches = 0
        for (now in 0L until 7_200_000 step 1000) {
            repeat(random.nextInt(3)) {
                val p = players.random(random)
                val shared = model.copy(modelId = "${random.nextInt(2)}", licenseId = "${random.nextInt(3)}", isR18 = random.nextInt(4) == 0)
                if (tracker.update(p, shared.takeIf { random.nextInt(4) != 0 }).unload) shown -= p
            }
            running.filter { random.nextInt(30) == 0 }.forEach {
                running -= it
                val isCurrent = tracker.isCurrent(it)
                if (random.nextInt(3) == 0) tracker.onFailed(it, FailureKind.entries.random(random), now)
                else if (tracker.onShown(it) != null) shown += it.player
                else assertFalse(isCurrent)
            }
            val settings = Settings(random.nextInt(50) != 0, random.nextBoolean(), if (random.nextInt(20) == 0) random.nextInt(5) else 4, 50)
            val nearby = players.shuffled(random).take(random.nextInt(9))
            val plan = tick(now, *nearby.toTypedArray(), settings = settings, outdated = running.outdated())
            shown -= plan.unload.toSet()
            for (fetch in plan.fetch) {
                fetches++
                running += fetch
                assertTrue(fetch.player in nearby && settings.showOthers && (settings.showR18 || !fetch.model.isR18))
                startedAt.put(fetch.player, now)?.let { assertTrue(now - it >= 30_000) }
            }
            assertTrue(running.size <= 2)
            assertEquals(running.size, running.distinctBy { it.player }.size)
            val current = running.filter(tracker::isCurrent).map { it.player }
            assertEquals(emptySet<UUID>(), shown intersect current.toSet())
            assertTrue(shown.size + current.size <= settings.maxModels)
        }
        assertTrue(fetches > 100, "$fetches")
    }

    @Test fun `clear returns what to unload and discards running fetches but keeps the interval`() {
        show(0, a)
        tracker.update(b, model); tracker.update(c, model)
        val fetch = tick(1000, b).fetch.single()
        assertEquals(setOf(a, b), tracker.clear().toSet())
        assertFalse(tracker.isCurrent(fetch))
        assertEquals(emptyList<UUID>(), tracker.clear())
        assertEquals(Plan(emptyList(), emptyList()), tick(2000, a, b, c))
        tracker.update(a, model); tracker.update(b, model); tracker.update(c, model)
        assertEquals(listOf(c), tick(3000, a, b, c).players())
        assertEquals(listOf(a), tick(30_000, a, b, c).players())
        assertFalse(tracker.isCurrent(fetch))
    }

    @Test fun `player listed twice counts once`() {
        show(0, a, b)
        assertEquals(Plan(emptyList(), emptyList()), tick(1000, a, a, b, b, settings = on.copy(maxModels = 2)))
        tracker.update(c, model)
        assertEquals(listOf(c), tick(2000, c, c).players())
    }
}
